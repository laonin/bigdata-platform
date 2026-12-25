package com.bdp.flink.sink;

import com.bdp.common.domain.ChangeKind;
import com.bdp.common.dto.flink.FlinkMetadataSnapshotDto;
import com.bdp.common.dto.flink.ResolvedStorageSpecDto;
import com.bdp.flink.control.TransientRuntimeCredentialManager;
import com.bdp.flink.state.ClusterAwareBaselineLoader;
import com.bdp.common.domain.FeatureMetadataDto;
import com.bdp.common.domain.UnifiedEvent;
import com.bdp.common.spi.storage.FeatureOutputRecord;
import com.bdp.flink.callback.FeatureLoadAckClient;
import com.bdp.flink.control.ControlBroadcastEvent;
import com.bdp.flink.lookup.HBaseConnectionPool;
import com.bdp.flink.operator.BroadcastStateDescriptors;
import com.bdp.flink.operator.DynamicDimensionFanoutFunction;
import com.bdp.flink.operator.DynamicFeatureComputeFunction;
import com.bdp.flink.routing.RoutedFeatureEvent;
import com.bdp.flink.state.BaselineLoader;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.streaming.api.datastream.BroadcastStream;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.hadoop.hbase.TableName;
import org.apache.hadoop.hbase.client.*;
import org.apache.hadoop.hbase.util.Bytes;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Task 3.5 Live Integration Tests:
 *   1. HBaseFeatureSink writes composite RowKey + cf:{base_val, rt_delta, total_val, updated_at, version}
 *      to LIVE WSL2 HBase 3.0.1 and reads them back verbatim.
 *   2. DorisFeatureSink writes & upserts JSON batches via LIVE WSL2 Doris 4.2.0 HTTP Stream Load
 *      (FE 8030 -> 307 redirect -> BE 8040 with preserved Basic Auth) into a Unique Key table and verifies
 *      via JDBC 127.0.0.1:9030.
 *   3. Multi-subtask Flink 2.3.1 MiniCluster (parallelism = 2) invokes FeatureLoadAckClient against
 *      `POST /api/v1/features/callback/load-ack` (with transient 503 retry + idempotency verification),
 *      transitioning status 0 -> 1 ONLY once all parallel subtasks activate!
 */
class FeatureStorageSinksAndAckLiveTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private void verifyResolvedColumnFamily(Connection connection, FeatureOutputRecord record) throws Exception {
        long attempt = 1172L;
        TableName table = TableName.valueOf("bdp_it_family_" + UUID.randomUUID().toString().replace("-", ""));
        var manager = TransientRuntimeCredentialManager.getInstance();
        try (Admin admin = connection.getAdmin()) {
            admin.createTable(TableDescriptorBuilder.newBuilder(table)
                    .setColumnFamily(ColumnFamilyDescriptorBuilder.of("metrics")).build());
            try {
                var spec = new ResolvedStorageSpecDto(42, "features", "HBASE_SINK", "test", "HBASE", 1,
                        table.getNameAsString(), Map.of("zkQuorum", "127.0.0.1", "zkPort", 2181,
                        "columnFamily", "metrics"), Map.of());
                var metadata = new FlinkMetadataSnapshotDto();
                metadata.setSinkDatasources(Map.of(42L, spec));
                manager.seedSnapshotForTesting(attempt, metadata);
                var feature = new FeatureMetadataDto();
                feature.setFeatureCode(record.getFeatureCode());
                feature.setSinkDatasourceId(42L);
                feature.setVersion(record.getFeatureVersion());
                feature.setCutoffTs(record.getCutoffTs());
                record.setSinkDatasourceId(42L);
                try (var writer = new RoutingFeatureFlinkSink(attempt, null, null).createWriter(null);
                     var loader = new ClusterAwareBaselineLoader(attempt)) {
                    writer.write(record, null);
                    writer.flush(true);
                    assertEquals(record.getBaseVal(), loader.loadBaseline(feature, record.getCompositeKey()));
                    feature.setVersion(record.getFeatureVersion() + 1);
                    assertEquals(BigDecimal.ZERO, loader.loadBaseline(feature, record.getCompositeKey()));
                    feature.setVersion(record.getFeatureVersion());
                    feature.setCutoffTs(record.getCutoffTs() - 1);
                    assertEquals(BigDecimal.ZERO, loader.loadBaseline(feature, record.getCompositeKey()));
                }
            } finally {
                manager.clearAttempt(attempt);
                admin.disableTable(table);
                admin.deleteTable(table);
            }
        }
    }

    @Test
    void hbaseFeatureSinkWritesAndReadsBackAgainstLiveHBase301() throws Exception {
        Assumptions.assumeTrue(isTcpReachable("127.0.0.1", 2181, 400),
                "Skipping live WSL2 HBase 3.0.1 sink test because 127.0.0.1:2181 is offline");
        String tableName = "bdp_it_rt_feature_store";
        try (HBaseConnectionPool pool = new HBaseConnectionPool();
             HBaseFeatureSink sink = new HBaseFeatureSink(pool, false)) {

            Connection conn = pool.getOrCreate("127.0.0.1", 2181, "/hbase", 5000);
            try (Admin admin = conn.getAdmin()) {
                TableName tn = TableName.valueOf(tableName);
                if (!admin.tableExists(tn)) {
                    admin.createTable(TableDescriptorBuilder.newBuilder(tn)
                            .setColumnFamily(ColumnFamilyDescriptorBuilder.of("cf"))
                            .build());
                }
            }

            sink.open(Map.of("zkQuorum", "127.0.0.1", "zkPort", 2181, "columnFamily", "cf", "batchSize", 10));

            FeatureOutputRecord rec = new FeatureOutputRecord();
            rec.setFeatureId(501L);
            rec.setFeatureCode("user_currency_usd_withdraw_sum");
            rec.setFeatureVersion(2);
            rec.setCutoffTs(1735000000000L);
            rec.setCompositeKey("user_id=U1001#currency=BTC");
            rec.setDimensions(Map.of("user_id", "U1001", "currency", "BTC"));
            rec.setBaseVal(new BigDecimal("10000.00000000"));
            rec.setRtDelta(new BigDecimal("65000.50000000"));
            rec.setFinalVal(new BigDecimal("75000.50000000"));
            rec.setUpdateTimeMs(1735000999000L);
            rec.setTargetTable(tableName);

            sink.writeFeature(rec);
            sink.flush();

            String expectedRowKey = HBaseFeatureSink.buildRowKey(rec.getFeatureCode(), rec.getCompositeKey());
            try (Table table = conn.getTable(TableName.valueOf(tableName))) {
                Result res = table.get(new Get(Bytes.toBytes(expectedRowKey)));
                assertFalse(res.isEmpty(), "Row must exist in live HBase 3.0.1");
                assertEquals("10000.00000000", Bytes.toString(res.getValue(Bytes.toBytes("cf"), Bytes.toBytes("base_val"))));
                assertEquals("65000.50000000", Bytes.toString(res.getValue(Bytes.toBytes("cf"), Bytes.toBytes("rt_delta"))));
                assertEquals("75000.50000000", Bytes.toString(res.getValue(Bytes.toBytes("cf"), Bytes.toBytes("total_val"))));
                assertEquals("1735000999000", Bytes.toString(res.getValue(Bytes.toBytes("cf"), Bytes.toBytes("updated_at"))));
                assertEquals("2", Bytes.toString(res.getValue(Bytes.toBytes("cf"), Bytes.toBytes("version"))));
            }

            verifyResolvedColumnFamily(conn, rec);
            try (Admin admin = conn.getAdmin()) {
                TableName tn = TableName.valueOf(tableName);
                if (admin.tableExists(tn)) {
                    if (admin.isTableEnabled(tn)) admin.disableTable(tn);
                    admin.deleteTable(tn);
                }
            }
        }
    }

    @Test
    void dorisFeatureSinkUpsertsViaStreamLoad307RedirectAgainstLiveDoris420() throws Exception {
        Assumptions.assumeTrue(
                isTcpReachable("127.0.0.1", 8030, 400) && isTcpReachable("127.0.0.1", 9030, 400),
                "Skipping live WSL2 Doris 4.2.0 sink test because 127.0.0.1:8030/9030 is offline");
        String db = "bdp_dw";
        String table = "ads_bdp_feature_result_it";
        String jdbcUrl = "jdbc:mysql://127.0.0.1:9030/?useSSL=false&allowPublicKeyRetrieval=true";

        try (java.sql.Connection conn = DriverManager.getConnection(jdbcUrl, "root", "");
             Statement st = conn.createStatement()) {
            st.execute("CREATE DATABASE IF NOT EXISTS " + db);
            st.execute("DROP TABLE IF EXISTS " + db + "." + table);
            st.execute("""
                    CREATE TABLE bdp_dw.ads_bdp_feature_result_it (
                        feature_code VARCHAR(128) NOT NULL,
                        composite_key VARCHAR(256) NOT NULL,
                        dimensions_json STRING,
                        base_val DECIMAL(38, 8),
                        rt_delta DECIMAL(38, 8),
                        final_val DECIMAL(38, 8),
                        cutoff_ts BIGINT,
                        feature_version INT,
                        updated_at BIGINT
                    )
                    UNIQUE KEY(feature_code, composite_key)
                    DISTRIBUTED BY HASH(composite_key) BUCKETS 2
                    PROPERTIES ("replication_num" = "1")
                    """);
        }

        try (DorisFeatureSink sink = new DorisFeatureSink()) {
            sink.open(Map.of(
                    "feHost", "127.0.0.1",
                    "feHttpPort", 8030,
                    "allowedRedirectEndpoints", List.of("127.0.0.1:8040"),
                    "database", db,
                    "defaultTable", table,
                    "username", "root",
                    "password", "",
                    "batchSize", 10
            ));

            // 1st write (initial value)
            FeatureOutputRecord r1 = new FeatureOutputRecord();
            r1.setFeatureCode("user_currency_usd_withdraw_sum");
            r1.setCompositeKey("user_id=U1001#currency=BTC");
            r1.setDimensions(Map.of("user_id", "U1001", "currency", "BTC"));
            r1.setBaseVal(new BigDecimal("1000.00000000"));
            r1.setRtDelta(new BigDecimal("250.50000000"));
            r1.setFinalVal(new BigDecimal("1250.50000000"));
            r1.setCutoffTs(1735000000000L);
            r1.setFeatureVersion(1);
            r1.setUpdateTimeMs(1735000010000L);
            r1.setTargetTable(table);
            sink.writeFeature(r1);
            sink.flush();

            // 2nd write (Unique Key upsert updating rt_delta & final_val)
            FeatureOutputRecord r2 = new FeatureOutputRecord();
            r2.setFeatureCode("user_currency_usd_withdraw_sum");
            r2.setCompositeKey("user_id=U1001#currency=BTC");
            r2.setDimensions(Map.of("user_id", "U1001", "currency", "BTC"));
            r2.setBaseVal(new BigDecimal("1000.00000000"));
            r2.setRtDelta(new BigDecimal("750.75000000"));
            r2.setFinalVal(new BigDecimal("1750.75000000"));
            r2.setCutoffTs(1735000000000L);
            r2.setFeatureVersion(1);
            r2.setUpdateTimeMs(1735000020000L);
            r2.setTargetTable(table);
            sink.writeFeature(r2);
            sink.flush();
        }

        // Verify live Doris 4.2.0 holds EXACTLY 1 upserted row with updated final_val=1750.75000000!
        try (java.sql.Connection conn = DriverManager.getConnection(jdbcUrl, "root", "");
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT COUNT(*), MAX(base_val), MAX(rt_delta), MAX(final_val) FROM " + db + "." + table
                             + " WHERE feature_code = ? AND composite_key = ?")) {
            ps.setString(1, "user_currency_usd_withdraw_sum");
            ps.setString(2, "user_id=U1001#currency=BTC");
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals(1, rs.getInt(1), "Unique Key table must deduplicate/upsert into 1 row");
                assertEquals(0, new BigDecimal("1000.00000000").compareTo(rs.getBigDecimal(2)));
                assertEquals(0, new BigDecimal("750.75000000").compareTo(rs.getBigDecimal(3)));
                assertEquals(0, new BigDecimal("1750.75000000").compareTo(rs.getBigDecimal(4)));
            }
            try (Statement cleanup = conn.createStatement()) {
                cleanup.execute("DROP TABLE IF EXISTS " + db + "." + table);
            }
        }
    }

    @Test
    void multiSubtaskParallelActivationCallbacksTransitionStatusZeroToOneIdempotently() throws Exception {
        // Embedded mock platform callback endpoint simulating POST /api/v1/features/callback/load-ack
        Map<String, String> idempotentAcks = new ConcurrentHashMap<>();
        AtomicInteger featureStatus = new AtomicInteger(0); // 0=PENDING_LOAD -> 1=ONLINE once all subtasks ACK
        AtomicInteger rawRequests = new AtomicInteger(0);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/features/callback/load-ack", exchange -> {
            int reqNum = rawRequests.incrementAndGet();
            byte[] bodyBytes = exchange.getRequestBody().readAllBytes();
            // Simulate a transient 503 on the very first request to prove exponential backoff retry!
            if (reqNum == 1) {
                byte[] err = "{\"error\":\"temporary_503\"}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(503, err.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(err);
                }
                return;
            }
            Map<String, Object> req = MAPPER.readValue(bodyBytes, new TypeReference<>() {
            });
            long fid = ((Number) req.get("featureId")).longValue();
            int ver = ((Number) req.get("featureVersion")).intValue();
            String jobId = String.valueOf(req.get("jobId"));
            int subtask = ((Number) req.get("subtaskIndex")).intValue();
            int total = ((Number) req.get("totalSubtasks")).intValue();
            String ackStatus = String.valueOf(req.get("ackStatus"));

            String key = fid + ":" + ver + ":" + jobId + ":" + subtask;
            idempotentAcks.put(key, ackStatus);

            long okCount = idempotentAcks.values().stream().filter("SUCCESS"::equalsIgnoreCase).count();
            if (okCount >= total) {
                featureStatus.set(1);
            }

            byte[] ok = ("{\"code\":0,\"data\":{\"id\":" + fid + ",\"status\":" + featureStatus.get() + "}}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, ok.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(ok);
            }
        });
        server.start();

        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            FeatureLoadAckClient ackClient = new FeatureLoadAckClient(baseUrl, 4, 50L, 3000L);

            FeatureMetadataDto feat = new FeatureMetadataDto();
            feat.setId(888L);
            feat.setFeatureCode("feat_parallel_ack");
            feat.setVersion(1);
            feat.setDatasourceId(10L);
            feat.setSourceTable("fin_ledger");
            feat.setDimensions(List.of("user_id"));
            feat.setMetricType("SUM");
            feat.setWindowType("LIFETIME");
            feat.setStorageType("DORIS");
            feat.setTargetTable("ads_bdp_feature_result");
            feat.setGroovyScript("""
                    import com.bdp.common.spi.lookup.LookupContext
                    import com.bdp.common.spi.script.EventRow
                    import com.bdp.common.spi.script.WindowView
                    import java.math.BigDecimal
                    boolean filter(EventRow row) { true }
                    Map<String, Object> lookup(EventRow row, LookupContext ctx) { [:] }
                    BigDecimal extractMetric(EventRow row, Map<String, Object> enriched) { BigDecimal.ONE }
                    BigDecimal postCompute(WindowView window) { window.getCurrentSum() }
                    """);

            // Run real Flink 2.3.1 MiniCluster with parallelism = 2!
            StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
            env.setParallelism(2);

            DataStream<ControlBroadcastEvent> controls = env.fromData(
                    List.of(ControlBroadcastEvent.featureUpsert(1L, 1L, feat)));
            DataStream<UnifiedEvent> events = env.fromData(List.of(
                    new UnifiedEvent(10L, "db", "fin_ledger", ChangeKind.INSERT, 1000L,
                            Map.of("user_id", "U1", "amount", "5"), Map.of())
            )).assignTimestampsAndWatermarks(WatermarkStrategy.noWatermarks());

            BroadcastStream<ControlBroadcastEvent> bc = controls.broadcast(
                    BroadcastStateDescriptors.FEATURE_META_STATE,
                    BroadcastStateDescriptors.DATASOURCE_META_STATE
            );

            DataStream<RoutedFeatureEvent> routed = events.connect(bc).process(new DynamicDimensionFanoutFunction());
            DataStream<FeatureOutputRecord> computed = routed
                    .keyBy(RoutedFeatureEvent::getRoutingKey)
                    .connect(bc)
                    .process(new DynamicFeatureComputeFunction("flink-job-ack-it", 3, 7L, BaselineLoader.empty(), ackClient));

            try (var it = computed.executeAndCollect()) {
                while (it.hasNext()) {
                    it.next();
                }
            }

            // Both subtask 0 and subtask 1 must have reported SUCCESS (despite initial 503 retry!),
            // transitioning featureStatus 0 -> 1!
            assertEquals(2, idempotentAcks.size(), "Both subtasks (0 and 1) must deliver ACK");
            assertEquals("SUCCESS", idempotentAcks.get("888:1:flink-job-ack-it:0"));
            assertEquals("SUCCESS", idempotentAcks.get("888:1:flink-job-ack-it:1"));
            assertTrue(rawRequests.get() >= 3, "At least 1 retry must have fired after simulated 503");
            assertEquals(1, featureStatus.get(), "Feature status must transition 0 -> 1 after all subtasks activate");

            // Re-sending duplicate ACK for subtask 0 stays idempotent (still 2 unique ACKs, status=1)
            assertTrue(ackClient.sendAck(888L, 1, "flink-job-ack-it", 0, 2, "SUCCESS", "duplicate-replay"));
            assertEquals(2, idempotentAcks.size());
            assertEquals(1, featureStatus.get());
        } finally {
            server.stop(0);
        }
    }

    private static boolean isTcpReachable(String host, int port, int timeoutMs) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), timeoutMs);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }
}
