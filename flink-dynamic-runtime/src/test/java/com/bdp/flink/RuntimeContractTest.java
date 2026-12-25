package com.bdp.flink;

import com.bdp.common.domain.FeatureMetadataDto;
import com.bdp.common.domain.UnifiedEvent;
import com.bdp.common.dto.flink.*;
import com.bdp.common.spi.storage.FeatureOutputRecord;
import com.bdp.common.spi.storage.FeatureStorageSink;
import com.bdp.flink.callback.FeatureAckReporter;
import com.bdp.flink.control.*;
import com.bdp.flink.lookup.HBaseLookupProvider;
import com.bdp.flink.sink.RoutingFeatureFlinkSink;
import com.bdp.flink.source.BdpKafkaRecordDeserializationSchema;
import com.bdp.flink.source.WorkloadKafkaSource;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import org.apache.flink.util.Collector;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class RuntimeContractTest {
    private static final long ATTEMPT = 1342;
    private static final TopicSourceBindingDto ORDERS =
            new TopicSourceBindingDto("orders", 1, "source", "flat-json", "table");
    private final TransientRuntimeCredentialManager manager = TransientRuntimeCredentialManager.getInstance();
    private final ObjectMapper json = new ObjectMapper();
    private final AtomicInteger status = new AtomicInteger(200);
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicReference<Object> response = new AtomicReference<>();
    private HttpServer server;
    private ControlPlaneClientConfig config;

    @BeforeEach
    void start(@TempDir Path dir) throws Exception {
        Path token = Files.writeString(dir.resolve("attempt"), "fixture");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            calls.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            byte[] body = json.writeValueAsBytes(response.get());
            exchange.sendResponseHeaders(status.get(), body.length);
            try (var out = exchange.getResponseBody()) { out.write(body); }
        });
        server.start();
        config = new ControlPlaneClientConfig("http://127.0.0.1:" + server.getAddress().getPort(),
                ATTEMPT, token.toString(), null, 1, 2000);
    }

    @AfterEach
    void stop() {
        server.stop(0);
        manager.clearAll();
    }

    @Test
    void cutoverRequiresProvenWatermarkExactStartCompleteOffsetsAndSufficientHistory() {
        var spec = new FlinkBootstrapSpecDto();
        spec.setAttemptId(ATTEMPT);
        spec.setTopicBindings(List.of(ORDERS));
        spec.setCutoverTs(10_000_000L);
        spec.setMaxOutOfOrdernessMs(900_000L);
        spec.setMaxWindowLookbackMs(3_600_000L);
        spec.setReplayStartTimestampMs(5_500_000L);
        spec.setEndOffsetsAtLaunch(Map.of("orders:0", 4L, "orders:1", 0L));
        ObjectNode plan = json.valueToTree(spec);
        response.set(plan);
        var client = config.createClient();
        assertThrows(IllegalStateException.class, client::fetchBootstrapSpec);
        plan.put("offlineWatermarkMs", 9_999_999L);
        assertThrows(IllegalStateException.class, client::fetchBootstrapSpec);
        plan.put("offlineWatermarkMs", 10_000_000L);
        assertEquals(5_500_000L, client.fetchBootstrapSpec().getReplayStartTimestampMs());
        for (Long start : new Long[]{null, 0L, -1L, 5_500_001L}) {
            spec.setReplayStartTimestampMs(start);
            assertThrows(IllegalArgumentException.class,
                    () -> BdpDynamicFeatureJob.resolveBootstrapStartingOffsets(spec, "latest"));
        }
        spec.setReplayStartTimestampMs(5_500_000L);
        spec.setEndOffsetsAtLaunch(Map.of("orders:1", 0L));
        assertThrows(IllegalArgumentException.class, () -> BdpDynamicFeatureJob.validateBootstrapSpec(spec));
        var feature = new FeatureMetadataDto();
        feature.setId(21L);
        feature.setWindowType("ROLLING");
        feature.setWindowSizeSeconds(3601L);
        assertThrows(IllegalArgumentException.class, () -> CutoverPlan.validateFeature(10_000_000L, 3_600_000L, feature));
        feature.setWindowType("LIFETIME");
        feature.setBackfillStatus("READY");
        feature.setCutoffTs(9_999_999L);
        assertThrows(IllegalArgumentException.class, () -> CutoverPlan.validateFeature(10_000_000L, 0, feature));
        feature.setCutoffTs(10_000_000L);
        CutoverPlan.validateFeature(10_000_000L, 0, feature);
    }

    @Test
    void tombstoneMalformedAndEmptyRecordsAdvanceButCollectorFailureDoesNot() throws Exception {
        var schema = new BdpKafkaRecordDeserializationSchema(List.of(ORDERS),
                Map.of("orders:0", 2L, "orders:1", 2L, "orders:2", 2L, "orders:3", 2L));
        var rows = new ArrayList<UnifiedEvent>();
        Collector<UnifiedEvent> out = new Collector<>() {
            public void collect(UnifiedEvent event) {
                if (event.getDatasourceId() > 0) throw new IllegalStateException("downstream failure");
                rows.add(event);
            }
            public void close() {}
        };
        schema.deserialize(new ConsumerRecord<>("orders", 0, 1, null, null), out);
        schema.deserialize(new ConsumerRecord<>("orders", 1, 1, null, new byte[0]), out);
        schema.deserialize(new ConsumerRecord<>("orders", 2, 1, null, new byte[]{123}), out);
        byte[] valid = json.writeValueAsBytes(Map.of("table", "orders", "id", 1));
        assertThrows(IllegalStateException.class,
                () -> schema.deserialize(new ConsumerRecord<>("orders", 3, 1, null, valid), out));
        assertEquals(List.of(0, 1, 2), rows.stream().map(UnifiedEvent::getSourcePartition).toList());
        assertTrue(rows.stream().allMatch(e -> e.getDatasourceId() == -1 && e.getSourceOffset() == 1L));
    }

    @Test
    void onlyConfirmedReceiptsSucceedAndForbiddenAckRevokesLocalWriters() {
        var reporter = new FeatureAckReporter.ControlPlaneHttpAckReporter(config, 2, 50);
        var ack = new FeatureLoadAckRequestDto();
        ack.setAttemptId(ATTEMPT);
        ack.setFeatureId(45L);
        response.set(Map.of("code", "OK", "data", false));
        assertThrows(ControlPlaneTransientException.class, () -> reporter.reportAck(ack));
        assertEquals(2, calls.get());
        status.set(503);
        assertThrows(ControlPlaneTransientException.class, () -> reporter.reportAck(ack));
        assertEquals(4, calls.get());
        status.set(200);
        response.set(Map.of("code", "OK", "data", true));
        reporter.reportAck(ack);
        AtomicBoolean stopped = new AtomicBoolean();
        manager.registerCloseHook(ATTEMPT, () -> stopped.set(true));
        status.set(403);
        assertThrows(AttemptUnauthorizedException.class, () -> reporter.reportAck(ack));
        assertEquals(6, calls.get());
        assertTrue(stopped.get());
        assertThrows(AttemptUnauthorizedException.class, () -> manager.getCachedSnapshot(ATTEMPT));
    }

    @Test
    void isolatedWriterRefreshesWithoutBroadcastExpiresAndRejectsRevocation() throws Exception {
        var clock = new AtomicLong(1000);
        manager.setClockForTesting(clock::get);
        var snapshot = new FlinkMetadataSnapshotDto();
        response.set(snapshot);
        var spec = new ResolvedStorageSpecDto(17, "h", "HBASE_SINK", "c", "HBASE", 3, "result",
                Map.of("columnFamily", "history"), Map.of("columnFamily", "spoofed"));
        AtomicReference<String> openedFamily = new AtomicReference<>();
        AtomicBoolean closed = new AtomicBoolean();
        var sink = new RoutingFeatureFlinkSink(ATTEMPT, config, (kind, ignored, pool) -> new FeatureStorageSink() {
            public String storageType() { return kind; }
            public void open(Map<String, Object> props) { openedFamily.set(props.get("columnFamily").toString()); }
            public void writeFeature(FeatureOutputRecord record) {}
            public void flush() {}
            public void close() { closed.set(true); }
        });
        var record = new FeatureOutputRecord();
        record.setSinkDatasourceId(17L);
        try (var writer = sink.createWriter(null)) {
            snapshot.setSinkDatasources(Map.of(17L, spec));
            writer.write(record, null);
            assertEquals("history", openedFamily.get());
            clock.addAndGet(1001L);
            status.set(503);
            assertThrows(IllegalStateException.class, () -> writer.write(record, null));
            status.set(401);
            assertThrows(AttemptUnauthorizedException.class, () -> manager.refresh(config));
            assertTrue(closed.get());
            assertThrows(AttemptUnauthorizedException.class, () -> writer.write(record, null));
        }
    }

    @Test
    void storageVersionIsIndependentOfClusterVersionAndNeverInjectedIntoConnectionConfig() {
        var spec = new ResolvedStorageSpecDto(17, "sink", "HBASE_SINK", "c", "HBASE", 3, "result",
                Map.of("columnFamily", "history"), Map.of());
        spec.setDatasourceVersion(12);
        var snapshot = new FlinkMetadataSnapshotDto();
        snapshot.setSinkDatasources(Map.of(17L, spec));
        response.set(snapshot);
        var fetched = config.createClient().fetchMetadataSnapshot().getSinkDatasources().get(17L);
        assertEquals(Map.of("columnFamily", "history"), fetched.getConnectionConfig());
        assertEquals(12, fetched.getDatasourceVersion());
        var payload = ControlBroadcastEvent.DatasourcePayload.fromResolvedStorageSpecWithoutSecrets(fetched);
        assertEquals(3, payload.getConfigVersion());
        assertEquals(12, payload.getVersion());
        assertTrue(payload.getConnectionConfig().isEmpty());
        fetched.setDatasourceVersion(0);
        assertEquals(3, ControlBroadcastEvent.DatasourcePayload.fromResolvedStorageSpecWithoutSecrets(fetched).getVersion());
    }

    @Test
    void readerRejectsRebindingTheSameTopicAfterLaunch() {
        var spec = new FlinkBootstrapSpecDto();
        spec.setAttemptId(ATTEMPT);
        spec.setTopicBindings(List.of(ORDERS));
        var source = new WorkloadKafkaSource(spec, config, "orders", "earliest");
        for (var changed : List.of(
                new TopicSourceBindingDto("orders", 2, "source", "flat-json", "table"),
                new TopicSourceBindingDto("orders", 1, "source", "flat-json", "other"))) {
            spec.setTopicBindings(List.of(changed));
            response.set(spec);
            var failure = assertThrows(IllegalStateException.class, () -> source.createReader(null));
            assertEquals("KAFKA_LAUNCH_MISMATCH", failure.getMessage());
        }
    }

    @Test
    void pollingDetectsDatasourceChangeEvenWithoutVersionBump() {
        var feature = new FeatureMetadataDto();
        feature.setId(1L);
        feature.setVersion(1);
        feature.setDatasourceId(1L);
        var snapshot = new FlinkMetadataSnapshotDto();
        snapshot.setFeatures(List.of(feature));
        var poller = new HttpMetadataPoller(config);
        assertEquals(1, poller.diffSnapshot(snapshot).size());
        feature.setDatasourceId(2L);
        assertEquals(1, poller.diffSnapshot(snapshot).size());
        assertTrue(poller.diffSnapshot(snapshot).isEmpty());
    }

    @Test
    void sameVersionLookupAndPollerInvalidateCredentialsAndOldAliases() {
        var spec = new ResolvedStorageSpecDto(82, "alias", "HBASE_LOOKUP", "one", "HBASE", 5, "old_table",
                Map.of("columnFamily", "data"), Map.of());
        var snapshot = new FlinkMetadataSnapshotDto();
        snapshot.setLookupDatasources(Map.of(82L, spec));
        var poller = new HttpMetadataPoller(config);
        try (var lookup = new HBaseLookupProvider()) {
            lookup.registerOrUpdateSpec(spec);
            assertTrue(lookup.supportsTable("old_table"));
            assertEquals(1, poller.diffSnapshot(snapshot).size());
            assertTrue(poller.diffSnapshot(snapshot).isEmpty());
            spec.setSecretConfig(Map.of("password", "fixture-rotation"));
            assertEquals(1, poller.diffSnapshot(snapshot).size());
            spec.setTableName("new_table");
            spec.setClusterCode("another");
            lookup.registerOrUpdateSpec(spec);
            assertFalse(lookup.supportsTable("old_table"));
            assertTrue(lookup.supportsTable("new_table"));
            lookup.reconcile(Map.of());
            assertFalse(lookup.supportsTable("alias"));
            spec.setConnectionConfig(Map.of());
            assertThrows(IllegalArgumentException.class, () -> lookup.registerOrUpdateSpec(spec));
        }
    }
}
