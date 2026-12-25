package com.bdp.flink;

import com.bdp.common.api.ApiResponse;
import com.bdp.common.domain.ChangeKind;
import com.bdp.common.domain.FeatureMetadataDto;
import com.bdp.common.domain.UnifiedEvent;
import com.bdp.common.dto.flink.FeatureLoadAckRequestDto;
import com.bdp.common.dto.flink.FlinkBootstrapSpecDto;
import com.bdp.common.dto.flink.FlinkMetadataSnapshotDto;
import com.bdp.common.dto.flink.ResolvedStorageSpecDto;
import com.bdp.common.dto.flink.TopicSourceBindingDto;
import com.bdp.common.exception.BdpException;
import com.bdp.common.security.KeytabMaterializer;
import com.bdp.common.spi.storage.FeatureOutputRecord;
import com.bdp.common.spi.storage.FeatureStorageSink;
import com.bdp.flink.control.AttemptUnauthorizedException;
import com.bdp.flink.control.ControlBroadcastEvent;
import com.bdp.flink.control.ControlPlaneClientConfig;
import com.bdp.flink.control.CutoverPlan;
import com.bdp.flink.control.HttpMetadataPoller;
import com.bdp.flink.control.FeatureDefinitionFingerprint;
import com.bdp.flink.control.TransientRuntimeCredentialManager;
import com.bdp.flink.lookup.HBaseConnectionPool;
import com.bdp.flink.operator.BroadcastStateDescriptors;
import com.bdp.flink.operator.DynamicDimensionFanoutFunction;
import com.bdp.flink.operator.DynamicFeatureComputeFunction;
import com.bdp.flink.routing.RoutedFeatureEvent;
import com.bdp.flink.security.PemTlsHelper;
import com.bdp.flink.sink.DorisFeatureSink;
import com.bdp.flink.sink.RoutingFeatureFlinkSink;
import com.bdp.flink.source.BdpKafkaRecordDeserializationSchema;
import com.bdp.flink.source.HttpMetadataPollingSource;
import com.bdp.flink.state.BaselineLoader;
import com.bdp.flink.state.ClusterAwareBaselineLoader;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.api.common.state.ListStateDescriptor;
import org.apache.flink.api.common.state.ValueStateDescriptor;
import org.apache.flink.api.common.typeinfo.TypeInformation;
import org.apache.flink.api.connector.source.Boundedness;
import org.apache.flink.api.connector.source.ReaderOutput;
import org.apache.flink.api.connector.source.Source;
import org.apache.flink.api.connector.source.SourceReader;
import org.apache.flink.api.connector.source.SourceReaderContext;
import org.apache.flink.api.connector.source.SourceSplit;
import org.apache.flink.api.connector.source.SplitEnumerator;
import org.apache.flink.api.connector.source.SplitEnumeratorContext;
import org.apache.flink.configuration.Configuration;
import org.apache.flink.runtime.minicluster.MiniCluster;
import org.apache.flink.runtime.minicluster.MiniClusterConfiguration;
import org.apache.flink.streaming.api.functions.sink.v2.DiscardingSink;
import org.apache.flink.streaming.api.operators.co.CoBroadcastWithKeyedOperator;
import org.apache.flink.streaming.util.AbstractStreamOperatorTestHarness;
import org.apache.flink.streaming.util.KeyedBroadcastOperatorTestHarness;
import org.apache.flink.streaming.util.BroadcastOperatorTestHarness;
import org.apache.flink.streaming.api.operators.co.CoBroadcastWithNonKeyedOperator;
import org.apache.flink.runtime.state.KeyGroupRangeAssignment;
import org.apache.flink.runtime.state.StateSnapshotContext;
import org.apache.flink.runtime.checkpoint.OperatorSubtaskState;
import com.bdp.flink.control.ControlPlaneTransientException;
import com.bdp.flink.callback.FeatureAckReporter;
import org.apache.flink.configuration.StateRecoveryOptions;
import org.apache.flink.connector.kafka.source.enumerator.initializer.OffsetsInitializer;
import org.apache.flink.core.io.InputStatus;
import org.apache.flink.core.io.SimpleVersionedSerializer;
import org.apache.flink.streaming.api.datastream.BroadcastStream;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.streaming.api.graph.StreamGraph;
import org.apache.flink.streaming.api.graph.StreamNode;
import org.apache.flink.util.Collector;
import org.apache.hadoop.hbase.client.Connection;
import org.apache.hadoop.security.UserGroupInformation;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.ObjectOutputStream;
import java.io.OutputStream;
import java.io.Serializable;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * OpenSpec Tasks 4.5, 4.6 &amp; 3.4 comprehensive verification suite for Flink 2.3.1 v2 Dynamic Runtime:
 * <ol>
 *   <li>Mixed {@code LIFETIME} + {@code ROLLING} cutover replay ({@code R2} divergent rule) + {@code L_skew}
 *       {@code lateDroppedEvents} + {@code ClusterAwareBaselineLoader} + authoritative {@code RoutingFeatureFlinkSink}.</li>
 *   <li>{@code endOffsetsAtLaunch} catch-up + post-catch-up checkpoint readiness gate ({@code REPLAYING -> ONLINE}
 *       only after post-catch-up checkpoint, and {@code WARMING_UP} when {@code retentionInsufficient=true}).</li>
 *   <li>Multi-topic {@code BdpKafkaRecordDeserializationSchema}, single-cluster bootstrap validation,
 *       {@code *-v2} operator UIDs, sink {@code configVersion} rotation &amp; unknown sink/baseline type rejection.</li>
 *   <li>{@code attemptToken} HTTPS lifecycle, coalesced {@code open()} gate, TM restart re-fetch, {@code 503} grace
 *       vs {@code 401} immediate sink close, HBase dual-principal UGI + version-draining keytabs, and secret-free
 *       v2 checkpoint/savepoint inspection &amp; restore.</li>
 *   <li>{@code DorisFeatureSink} HTTPS {@code Expect: 100-continue} + anti-downgrade ({@code https -> http}) &amp;
 *       untrusted redirect target blocking BEFORE forwarding {@code Authorization}.</li>
 * </ol>
 */
class V2CutoverSecurityAndRoutingMiniClusterTest {

    private static final ObjectMapper MAPPER = new ObjectMapper().registerModule(new JavaTimeModule());

    // Static collectors for Flink MiniCluster sink assertions
    private static final Map<String, FeatureOutputRecord> ROUTED_SINK_RECORDS = new ConcurrentHashMap<>();
    private static final List<FeatureLoadAckRequestDto> COLLECTED_ACKS = new CopyOnWriteArrayList<>();
    private static final AtomicInteger EARLY_CHECKPOINTS_DONE = new AtomicInteger(0);
    private static final AtomicInteger POST_CATCHUP_CHECKPOINTS_DONE = new AtomicInteger(0);

    @BeforeEach
    void setUp() {
        ROUTED_SINK_RECORDS.clear();
        COLLECTED_ACKS.clear();
        EARLY_CHECKPOINTS_DONE.set(0);
        POST_CATCHUP_CHECKPOINTS_DONE.set(0);
        TransientRuntimeCredentialManager.getInstance().clearAll();
        HBaseConnectionPool.resetJvmKrb5TrackingForTesting();
    }

    @AfterEach
    void tearDown() {
        TransientRuntimeCredentialManager.getInstance().clearAll();
        HBaseConnectionPool.resetJvmKrb5TrackingForTesting();
    }

    // =========================================================================
    // 1. Mixed LIFETIME + ROLLING Cutover Replay, L_skew Late Counter & Routing
    // =========================================================================

    @Test
    void mixedLifetimeAndRollingCutoverReplayDivergesAtCutoffAndRoutesAuthoritativeTables() throws Exception {
        long attemptId = 7001L;
        long cutoffTs = 1_735_020_000_000L; // Exact minute-aligned cutover anchor
        long minMs = 60_000L;
        long skew15m = 15L * minMs;

        // Seed H2 JDBC table acting as authoritative Doris baseline store for sinkDatasourceId=201
        String h2JdbcUrl = "jdbc:h2:mem:bdp_v2_baseline_" + System.nanoTime() + ";MODE=MySQL;DB_CLOSE_DELAY=-1";
        try (java.sql.Connection conn = DriverManager.getConnection(h2JdbcUrl, "sa", "");
             Statement st = conn.createStatement()) {
            st.execute("""
                    CREATE TABLE ads_authoritative_lifetime_v2 (
                        feature_code VARCHAR(128),
                        composite_key VARCHAR(256),
                        base_val DECIMAL(38, 8), feature_version INT, cutoff_ts BIGINT
                    )
                    """);
            st.execute("""
                    INSERT INTO ads_authoritative_lifetime_v2 (feature_code, composite_key, base_val, feature_version, cutoff_ts)
                    VALUES ('feat_v2_lifetime_sum', 'user_id=U100', 1000.00000000, 1, 1735020000000)
                    """);
        }

        // Register authoritative sink specs in TransientRuntimeCredentialManager (transient JVM memory only)
        ResolvedStorageSpecDto lifetimeSinkSpec = new ResolvedStorageSpecDto(
                201L, "doris_lifetime_sink", "DORIS_SINK", "doris-prod", "DORIS", 1,
                "ads_authoritative_lifetime_v2",
                Map.of("jdbcUrl", h2JdbcUrl, "feHost", "127.0.0.1", "feHttpPort", 8030),
                Map.of("username", "sa", "password", "")
        );
        ResolvedStorageSpecDto rollingSinkSpec = new ResolvedStorageSpecDto(
                202L, "hbase_rolling_sink", "HBASE_SINK", "hbase-prod", "HBASE", 1,
                "bdp_rt_authoritative_rolling_v2",
                Map.of("zkQuorum", "127.0.0.1", "zkPort", 2181, "columnFamily", "metrics"),
                Map.of()
        );

        FeatureMetadataDto lifetimeFeat = buildGroovySumFeature(
                1001L, "feat_v2_lifetime_sum", 10L, "LIFETIME", 0L, cutoffTs,
                201L, "stale_non_authoritative_table_a", true
        );
        FeatureMetadataDto rolling1hFeat = buildGroovySumFeature(
                1002L, "feat_v2_rolling_1h_sum", 10L, "ROLLING", 3600L, cutoffTs,
                202L, "stale_non_authoritative_table_b", false
        );

        FlinkMetadataSnapshotDto snapshot = new FlinkMetadataSnapshotDto();
        snapshot.setSnapshotEpoch(1L);
        snapshot.setCutoverTs(cutoffTs);
        snapshot.setFeatures(List.of(lifetimeFeat, rolling1hFeat));
        snapshot.setSinkDatasources(Map.of(201L, lifetimeSinkSpec, 202L, rollingSinkSpec));
        TransientRuntimeCredentialManager.getInstance().seedSnapshotForTesting(attemptId, snapshot);

        StreamExecutionEnvironment env = StreamExecutionEnvironment.createLocalEnvironment(1);

        List<ControlBroadcastEvent> controls = new HttpMetadataPollerSnapshotHelper().toEvents(snapshot);
        BroadcastStream<ControlBroadcastEvent> bc = env.fromData(controls).broadcast(
                BroadcastStateDescriptors.FEATURE_META_STATE,
                BroadcastStateDescriptors.DATASOURCE_META_STATE
        );

        // Replay stream from T_cutover - 1h - 15m:
        //   offset 0: T_cutover - 80m (amount=999) -> older than T_cutover - 60m - 15m -> lateDroppedEvents=1!
        //   offset 1: T_cutover - 10m (amount=200) -> LIFETIME ignores (<= T_cutover), ROLLING absorbs (200)
        //   offset 2: T_cutover       (amount=300) -> LIFETIME ignores (<= T_cutover), ROLLING absorbs (200+300=500)
        //   offset 3: T_cutover + 5m  (amount=50)  -> LIFETIME outputs 1000+50=1050, ROLLING outputs 200+300+50=550
        List<UnifiedEvent> replayEvents = List.of(
                stampedEvent(10L, "fin_ledger", "U100", "999", cutoffTs - 80L * minMs, "fin_events", 0, 0L),
                stampedEvent(10L, "fin_ledger", "U100", "200", cutoffTs - 10L * minMs, "fin_events", 0, 1L),
                stampedEvent(10L, "fin_ledger", "U100", "300", cutoffTs, "fin_events", 0, 2L),
                stampedEvent(10L, "fin_ledger", "U100", "50", cutoffTs + 5L * minMs, "fin_events", 0, 3L)
        );

        DynamicFeatureComputeFunction.V2RuntimeOptions v2Opts = new DynamicFeatureComputeFunction.V2RuntimeOptions()
                .setAttemptId(attemptId)
                .setCutoverTs(cutoffTs)
                .setMaxOutOfOrdernessMs(skew15m)
                .setMaxWindowLookbackMs(3600_000L)
                .setAckReporter(ack -> COLLECTED_ACKS.add(ack));

        DataStream<UnifiedEvent> delayedStream = env.fromData(replayEvents);

        DataStream<FeatureOutputRecord> computed = delayedStream
                .connect(bc)
                .process(DynamicDimensionFanoutFunction.forRuntime(v2Opts))
                .keyBy(RoutedFeatureEvent::getRoutingKey)
                .connect(bc)
                .process(new DynamicFeatureComputeFunction(
                        "v2-cutover-job",
                        3,
                        30L,
                        new ClusterAwareBaselineLoader(attemptId),
                        null,
                        v2Opts
                ));

        computed.sinkTo(new RoutingFeatureFlinkSink(attemptId, null, (kind, spec, pool) -> new InMemoryRecordingSink(kind)));

        env.execute("V2-Mixed-Cutover-Test");

        FeatureOutputRecord finalLifetime = ROUTED_SINK_RECORDS.get("201:feat_v2_lifetime_sum|user_id=U100");
        FeatureOutputRecord finalRolling = ROUTED_SINK_RECORDS.get("202:feat_v2_rolling_1h_sum|user_id=U100");

        assertNotNull(finalLifetime, "LIFETIME feature must emit post-cutover stitched record");
        assertEquals(0, new BigDecimal("1000.00000000").compareTo(finalLifetime.getBaseVal()));
        assertEquals(0, new BigDecimal("50.00000000").compareTo(finalLifetime.getRtDelta()));
        assertEquals(0, new BigDecimal("1050.00000000").compareTo(finalLifetime.getFinalVal()),
                "LIFETIME must ignore <= T_cutover (200 & 300) and stitch 1000 + 50 = 1050");
        assertEquals("ads_authoritative_lifetime_v2", finalLifetime.getTargetTable(),
                "RoutingFeatureFlinkSink must override targetTable with authoritative tableName from sinkDatasourceId=201");

        assertNotNull(finalRolling, "ROLLING 1h feature must reconstruct pre-cutover & post-cutover buckets");
        assertEquals(0, new BigDecimal("550.00000000").compareTo(finalRolling.getFinalVal()),
                "ROLLING 1h must absorb 200 (T_cutover-10m) + 300 (T_cutover) + 50 (T_cutover+5m) = 550");
        assertEquals("bdp_rt_authoritative_rolling_v2", finalRolling.getTargetTable(),
                "RoutingFeatureFlinkSink must override targetTable with authoritative tableName from sinkDatasourceId=202");
    }

    // =========================================================================
    // 2. endOffsetsAtLaunch Catch-Up + Post-Catch-Up Checkpoint Readiness Gate
    // =========================================================================

    @Test
    void endOffsetsAtLaunchGateKeepsReplayingOnEarlyCheckpointAndTransitionsOnlineAfterCaughtUpCheckpoint(
            @TempDir Path cpDir) throws Exception {
        runCatchupCheckpointGateScenario(cpDir.resolve("online-run"), false, "REPLAYING", "ONLINE");
        COLLECTED_ACKS.clear();
        EARLY_CHECKPOINTS_DONE.set(0);
        POST_CATCHUP_CHECKPOINTS_DONE.set(0);
        runCatchupCheckpointGateScenario(cpDir.resolve("warming-run"), true, "WARMING_UP", "WARMING_UP");
    }

    private void runCatchupCheckpointGateScenario(Path cpDir,
                                                  boolean retentionInsufficient,
                                                  String expectedInitialStage,
                                                  String expectedFinalStage) throws Exception {
        long attemptId = retentionInsufficient ? 7003L : 7002L;
        long cutoffTs = 1_735_030_000_000L;
        Files.createDirectories(cpDir);

        FeatureMetadataDto lifetimeFeat = buildGroovySumFeature(
                2001L, "feat_catchup_gate", 10L, "LIFETIME", 0L, cutoffTs,
                301L, "ads_catchup_tbl", true
        );
        FeatureMetadataDto rollingFeat = buildGroovySumFeature(
                2002L, "feat_catchup_rolling", 10L, "ROLLING", 3600L, cutoffTs,
                301L, "ads_catchup_tbl", false
        );

        FlinkMetadataSnapshotDto snapshot = new FlinkMetadataSnapshotDto();
        snapshot.setFeatures(List.of(lifetimeFeat, rollingFeat));
        TransientRuntimeCredentialManager.getInstance().seedSnapshotForTesting(attemptId, snapshot);

        // The last visible record is at 7. Only the reader's position proves it reached 10.
        // Offset 0: extreme late (< T_cutover - 1h - 15m) -> increments lateDroppedEvents=1 on rollingFeat
        // Offset 1: pre-cutover (<= T_cutover) -> ignored by LIFETIME, yet still advances offset to 1!
        // --- Early checkpoint must stay REPLAYING / WARMING_UP. ---
        // Offset 7 is post-cutover. The tail [8, 10) has no visible events.
        // --- Post-Catch-Up Checkpoint occurs here -> MUST emit catchupCompleted=true, stage=ONLINE/WARMING_UP! ---
        List<UnifiedEvent> events = List.of(
                stampedEvent(10L, "fin_ledger", "U1", "999", cutoffTs - 5_000_000L, "fin_events", 0, 0L),
                stampedEvent(10L, "fin_ledger", "U1", "100", cutoffTs - 1_000L, "fin_events", 0, 1L),
                stampedEvent(10L, "fin_ledger", "U1", "40", cutoffTs + 2_000L, "fin_events", 0, 7L),
                BdpKafkaRecordDeserializationSchema.position("fin_events", 0, 10L)
        );

        StreamExecutionEnvironment env = StreamExecutionEnvironment.createLocalEnvironment(2);
        BdpDynamicFeatureJob.configureCheckpointing(
                env, 120L, 15_000L, 40L, cpDir.toUri().toString(), "EXACTLY_ONCE");

        List<ControlBroadcastEvent> controls = List.of(
                ControlBroadcastEvent.featureUpsert(1L, 1L, lifetimeFeat),
                ControlBroadcastEvent.featureUpsert(2L, 1L, rollingFeat)
        );

        BroadcastStream<ControlBroadcastEvent> bc = env
                .fromSource(
                        new GatedCheckpointSource<>(controls, -1, 2_500L),
                        WatermarkStrategy.noWatermarks(),
                        "Gate-Control-Source",
                        TypeInformation.of(ControlBroadcastEvent.class))
                .setParallelism(1)
                .broadcast(BroadcastStateDescriptors.FEATURE_META_STATE, BroadcastStateDescriptors.DATASOURCE_META_STATE);

        DataStream<UnifiedEvent> gatedEvents = env
                .fromSource(
                        new GatedCheckpointSource<>(events, 2, 0L),
                        WatermarkStrategy.noWatermarks(),
                        "Gate-Event-Source",
                        TypeInformation.of(UnifiedEvent.class)).setParallelism(1);

        DynamicFeatureComputeFunction.V2RuntimeOptions v2Opts = new DynamicFeatureComputeFunction.V2RuntimeOptions()
                .setAttemptId(attemptId)
                .setCutoverTs(cutoffTs)
                .setMaxOutOfOrdernessMs(900_000L)
                .setEndOffsetsAtLaunch(Map.of("fin_events:0", 10L, "fin_events:1", 1L, "fin_events:2", 0L))
                .setRetentionInsufficient(retentionInsufficient)
                .setAckReporter(ack -> COLLECTED_ACKS.add(ack));

        DataStream<UnifiedEvent> otherPartitions = env.fromData(
                stampedEvent(10L, "fin_ledger", "U2", "75", cutoffTs + 1_000L, "fin_events", 1, 0L),
                BdpKafkaRecordDeserializationSchema.position("fin_events", 1, 1L),
                BdpKafkaRecordDeserializationSchema.position("fin_events", 2, 0L));
        ROUTED_SINK_RECORDS.clear();
        DataStream<FeatureOutputRecord> out = gatedEvents.union(otherPartitions)
                .connect(bc)
                .process(DynamicDimensionFanoutFunction.forRuntime(v2Opts))
                .keyBy(RoutedFeatureEvent::getRoutingKey)
                .connect(bc)
                .process(new DynamicFeatureComputeFunction(
                        "gate-job-" + attemptId,
                        3,
                        30L,
                        BaselineLoader.inMemory(Map.of("feat_catchup_gate|user_id=U1", new BigDecimal("500"))),
                        null,
                        v2Opts
                ));

        out.map(value -> {
            ROUTED_SINK_RECORDS.put(value.getFeatureId() + ":" + value.getCompositeKey(), value);
            return value;
        }).sinkTo(new DiscardingSink<>());
        var clusterConfig = new MiniClusterConfiguration.Builder()
                .setNumTaskManagers(2).setNumSlotsPerTaskManager(1).withRandomPorts().build();
        try (var cluster = new MiniCluster(clusterConfig)) {
            cluster.start();
            cluster.executeJobBlocking(env.getStreamGraph().getJobGraph());
        }

        assertEquals(0, new BigDecimal("140").compareTo(ROUTED_SINK_RECORDS.get("2002:user_id=U1").getFinalVal()));
        assertEquals(0, new BigDecimal("540").compareTo(ROUTED_SINK_RECORDS.get("2001:user_id=U1").getFinalVal()));
        assertEquals(0, new BigDecimal("75").compareTo(ROUTED_SINK_RECORDS.get("2002:user_id=U2").getFinalVal()));
        assertTrue(EARLY_CHECKPOINTS_DONE.get() >= 1, "An early checkpoint must complete");
        assertTrue(POST_CATCHUP_CHECKPOINTS_DONE.get() >= 1, "A checkpoint after the tail marker must complete");

        List<FeatureLoadAckRequestDto> rollingAcks = COLLECTED_ACKS.stream()
                .filter(a -> Long.valueOf(2002L).equals(a.getFeatureId()))
                .toList();
        assertEquals(4, rollingAcks.size());
        long totalLate = 0;
        for (int subtask : List.of(0, 1)) {
            var receipts = rollingAcks.stream().filter(a -> a.getSubtaskIndex() == subtask).toList();
            assertEquals(2, receipts.size(), "Each TM must report the initial and terminal stage exactly once");
            var initialAck = receipts.get(0);
            assertFalse(initialAck.isCatchupCompleted());
            assertNull(initialAck.getCheckpointId());
            assertEquals(expectedInitialStage, initialAck.getLifecycleStage());
            var finalAck = receipts.get(1);
            assertEquals(2, finalAck.getTotalSubtasks());
            assertTrue(finalAck.isCatchupCompleted());
            assertNotNull(finalAck.getCheckpointId());
            assertTrue(finalAck.getCheckpointId() >= 2L);
            assertEquals(expectedFinalStage, finalAck.getLifecycleStage());
            assertEquals("SUCCESS", finalAck.getAckStatus());
            totalLate += finalAck.getLateDroppedEvents();
        }
        assertEquals(1L, totalLate, "The first row must be processed before metadata broadcast arrives");
    }

    // =========================================================================
    // Checkpoint recovery and out-of-order regression tests

    private KeyedBroadcastOperatorTestHarness<String, RoutedFeatureEvent, ControlBroadcastEvent, FeatureOutputRecord>
    computeHarness(long attempt, long end, List<FeatureMetadataDto> features, FeatureAckReporter reporter,
                   OperatorSubtaskState restored) throws Exception {
        return computeHarness(attempt, end, features, reporter, restored,
                BaselineLoader.inMemory(Map.of("count|user_id=U1", BigDecimal.valueOf(100))));
    }

    private KeyedBroadcastOperatorTestHarness<String, RoutedFeatureEvent, ControlBroadcastEvent, FeatureOutputRecord>
    computeHarness(long attempt, long end, List<FeatureMetadataDto> features, FeatureAckReporter reporter,
                   OperatorSubtaskState restored, BaselineLoader loader) throws Exception {
        var snapshot = new FlinkMetadataSnapshotDto();
        snapshot.setFeatures(features);
        TransientRuntimeCredentialManager.getInstance().seedSnapshotForTesting(attempt, snapshot);
        var spec = new FlinkBootstrapSpecDto();
        spec.setAttemptId(attempt);
        spec.setTopicBindings(List.of(new TopicSourceBindingDto("orders", 10, "orders", "flat-json", null)));
        spec.setEndOffsetsAtLaunch(Map.of("orders:0", end));
        var options = DynamicFeatureComputeFunction.V2RuntimeOptions.fromBootstrapSpec(spec, null)
                .setAckReporter(reporter);
        return computeHarness(options, loader, restored, 1, 0);
    }

    private KeyedBroadcastOperatorTestHarness<String, RoutedFeatureEvent, ControlBroadcastEvent, FeatureOutputRecord>
    computeHarness(DynamicFeatureComputeFunction.V2RuntimeOptions options, BaselineLoader loader,
                   OperatorSubtaskState restored, int parallelism, int index) throws Exception {
        var compute = new DynamicFeatureComputeFunction("review", 3, 30, loader, null, options);
        var operator = new CoBroadcastWithKeyedOperator<>(compute, List.of(
                BroadcastStateDescriptors.FEATURE_META_STATE, BroadcastStateDescriptors.DATASOURCE_META_STATE));
        var harness = new KeyedBroadcastOperatorTestHarness<>(operator, RoutedFeatureEvent::getRoutingKey,
                TypeInformation.of(String.class), 128, parallelism, index);
        if (restored != null) harness.initializeState(restored);
        harness.open();
        return harness;
    }

    private static RoutedFeatureEvent routed(long featureId, UnifiedEvent event) {
        return new RoutedFeatureEvent(featureId, "count", 1, featureId + "@user_id=U1",
                "user_id=U1", Map.of("user_id", "U1"), event);
    }

    private static final long MINUTE = 60_000L;

    private DynamicFeatureComputeFunction.V2RuntimeOptions windowOptions(long attempt, long skew, Map<String,Long> ends) {
        var spec = new FlinkBootstrapSpecDto();
        spec.setAttemptId(attempt);
        spec.setTopicBindings(List.of(new TopicSourceBindingDto("orders", 10, "orders", "flat-json", null),
                new TopicSourceBindingDto("other", 20, "other", "flat-json", null)));
        spec.setEndOffsetsAtLaunch(ends);
        spec.setMaxOutOfOrdernessMs(skew);
        TransientRuntimeCredentialManager.getInstance().seedSnapshotForTesting(attempt, new FlinkMetadataSnapshotDto());
        return DynamicFeatureComputeFunction.V2RuntimeOptions.fromBootstrapSpec(spec, null).setAckReporter(COLLECTED_ACKS::add);
    }

    @Test
    void preActivationFanoutAndSkewProtectBothSubtasksThroughRestore() throws Exception {
        for (long skew : List.of(5 * MINUTE, 15 * MINUTE)) {
            COLLECTED_ACKS.clear();
            var options = windowOptions(80 + skew, skew, Map.of("orders:0", 1L));
            var fanout = DynamicDimensionFanoutFunction.forRuntime(options);
            var operator = new CoBroadcastWithNonKeyedOperator<>(fanout, List.of(
                    BroadcastStateDescriptors.FEATURE_META_STATE, BroadcastStateDescriptors.DATASOURCE_META_STATE));
            var hot = buildGroovySumFeature(12, "two", 10, "ROLLING", 3600, null, 1, "out", false);
            hot.setActivatedAfterBootstrap(true);
            var control = ControlBroadcastEvent.featureUpsert(1, 1, hot);
            try (var source = new BroadcastOperatorTestHarness<>(operator, 128, 2, 0)) {
                source.open();
                source.processElement(stampedEvent(10, "fin_ledger", "U1", "100", 605 * MINUTE, "orders", 0, 0), 1);
                var before = source.extractOutputValues();
                assertEquals(2, before.size());
                assertTrue(before.stream().allMatch(row -> row.getFeatureId() == -2L));
                source.getOutput().clear();
                source.processBroadcastElement(control, 2);
                source.processElement(stampedEvent(10, "fin_ledger", "U1", "10", 600 * MINUTE, "orders", 0, 1), 3);
                source.processElement(stampedEvent(10, "fin_ledger", "U1", "20", 660 * MINUTE, "orders", 0, 2), 4);
                var incomplete = source.extractOutputValues();
                source.getOutput().clear();
                // At 5m skew the 10:05 minute bucket is incomplete until 10:06.
                long boundary = Math.max(606 * MINUTE, 600 * MINUTE + skew) + 60 * MINUTE + skew;
                source.processElement(stampedEvent(10, "fin_ledger", "U1", "5", boundary - 1, "orders", 0, 3), 5);
                var almost = source.extractOutputValues();
                source.getOutput().clear();
                source.processElement(stampedEvent(10, "fin_ledger", "U1", "5", boundary, "orders", 0, 4), 6);
                var complete = source.extractOutputValues();

                for (int subtask = 0; subtask < 2; subtask++) {
                    int index = subtask;
                    java.util.function.Predicate<RoutedFeatureEvent> assigned = row ->
                            KeyGroupRangeAssignment.assignKeyToParallelOperator(row.getRoutingKey(), 128, 2) == index;
                    var markers = before.stream().filter(assigned).toList();
                    assertEquals(1, markers.size());
                    var loader = BaselineLoader.inMemory(Map.of());
                    OperatorSubtaskState saved;
                    try (var h = computeHarness(options, loader, null, 2, index)) {
                        h.processElement(markers.get(0), 1);
                        saved = h.snapshot(1, 1);
                    }
                    try (var h = computeHarness(options, loader, saved, 2, index)) {
                        h.processBroadcastElement(control, 2);
                        for (var row : incomplete) if (assigned.test(row)) h.processElement(row, 3);
                        saved = h.snapshot(2, 4);
                        h.notifyOfCompletedCheckpoint(2);
                        assertWarming(index, 2);
                    }
                    var snapshot = new FlinkMetadataSnapshotDto();
                    snapshot.setFeatures(List.of(hot));
                    TransientRuntimeCredentialManager.getInstance().seedSnapshotForTesting(options.getAttemptId(), snapshot);
                    try (var h = computeHarness(options, loader, saved, 2, index)) {
                        for (var row : almost) if (assigned.test(row)) h.processElement(row, 5);
                        h.snapshot(3, 5);
                        h.notifyOfCompletedCheckpoint(3);
                        assertWarming(index, 3);
                        for (var row : complete) if (assigned.test(row)) h.processElement(row, 6);
                        h.snapshot(4, 6);
                        h.notifyOfCompletedCheckpoint(4);
                        var ack = COLLECTED_ACKS.get(COLLECTED_ACKS.size() - 1);
                        assertEquals("ONLINE", ack.getLifecycleStage());
                        assertEquals(index, ack.getSubtaskIndex());
                        assertEquals(4L, ack.getCheckpointId());
                        assertEquals(60 * MINUTE, ack.getCoveredEventTimeMs());
                    }
                    TransientRuntimeCredentialManager.getInstance().seedSnapshotForTesting(
                            options.getAttemptId(), new FlinkMetadataSnapshotDto());
                }
            }
        }
    }

    private static void assertWarming(int index, long checkpoint) {
        var ack = COLLECTED_ACKS.get(COLLECTED_ACKS.size() - 1);
        assertEquals("WARMING_UP", ack.getLifecycleStage());
        assertEquals(index, ack.getSubtaskIndex());
        assertEquals(checkpoint, ack.getCheckpointId());
        assertTrue(COLLECTED_ACKS.stream().noneMatch(a -> a.getSubtaskIndex() == index && a.isCatchupCompleted()));
    }

    @Test
    void misalignedPartitionWindowsNeedJointCoverageAcrossRestore() throws Exception {
        runJointCoverage(false, HistorySource.COMPLETE);
    }

    @Test
    void idleDimensionRetainsCompleteWindowWhenOtherKeysAdvanceJointCoverageAcrossRestore() throws Exception {
        runJointCoverage(true, HistorySource.COMPLETE);
    }

    @Test
    void unbufferedPreActivationGapWithholdsOnlineWhileIdleDimensionRemainsIncomplete() throws Exception {
        runJointCoverage(true, HistorySource.LATE_ATTACH);
    }

    @Test
    void evictedHistoryRemainsIncompleteAfterFanoutAndComputeRestore() throws Exception {
        runJointCoverage(true, HistorySource.EVICTED);
    }

    @Test
    void preActivationProgressWithoutBufferReceiptCannotProveIdleDimensions() throws Exception {
        runJointCoverage(true, HistorySource.PROGRESS_ONLY);
    }

    @ParameterizedTest
    @ValueSource(ints = {680, 681}) // 11:20 includes 10:05 at the launch floor, 11:21 excludes it.
    void hotWindowUsesKeyHistoryAcrossJobReplayFloor(int cutoverMinute) throws Exception {
        runHotWindowCutover(cutoverMinute, false, false);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void sameVersionReactivationRebuildsBucketsOnce(boolean restoreWhileRemoved) throws Exception {
        runHotWindowCutover(680, true, restoreWhileRemoved);
    }

    @Test
    void liveWindowDetectedAfterCatchupAlsoIgnoresLaunchFloor() throws Exception {
        var options = windowOptions(96, 15 * MINUTE, Map.of("orders:0", 1L)).setCutoverTs(681 * MINUTE);
        var feature = buildGroovySumFeature(12, "sum", 10, "ROLLING", 3600, 681 * MINUTE, 1, "out", false);
        try (var h = computeHarness(options, BaselineLoader.inMemory(Map.of()), null, 1, 0)) {
            h.processElement(routed(-1, BdpKafkaRecordDeserializationSchema.position("orders", 0, 1)), 1);
            h.processBroadcastElement(ControlBroadcastEvent.featureUpsert(1, 1, feature), 2);
            assertEquals("WARMING_UP", COLLECTED_ACKS.get(0).getLifecycleStage());
            h.processElement(routed(12, stampedEvent(10, "fin_ledger", "U1", "100", 605 * MINUTE, "orders", 0, 1)), 3);
            h.processElement(routed(12, stampedEvent(10, "fin_ledger", "U1", "5", 661 * MINUTE, "orders", 0, 2)), 4);
            assertUserSum(h.extractOutputValues(), 661, 105);
        }
    }

    @Test
    void hotLifetimeCutoffPersistsFilteredGapsForReplayAndLiveRows() throws Exception {
        long cutoff = 680 * MINUTE;
        var options = windowOptions(97, 15 * MINUTE, Map.of("orders:0", 1L, "orders:1", 1L)).setCutoverTs(cutoff);
        var feature = buildGroovySumFeature(12, "sum", 10, "LIFETIME", 0, cutoff, 1, "out", true);
        feature.setActivatedAfterBootstrap(true);
        try (var h = computeHarness(options, BaselineLoader.inMemory(Map.of()), null, 1, 0)) {
            h.processBroadcastElement(ControlBroadcastEvent.featureUpsert(1, 1, feature), 1);
            var replay = routed(12, stampedEvent(10, "fin_ledger", "U1", "100", cutoff - 1, "orders", 0, 0));
            replay.setReplayedFromFanoutBuffer(true);
            h.processElement(replay, 2);
            h.processElement(routed(12, stampedEvent(10, "fin_ledger", "U1", "5", cutoff, "orders", 1, 0)), 3);
            h.processElement(routed(12, stampedEvent(10, "fin_ledger", "U1", "7", cutoff - 2, "orders", 1, 1)), 4);
            assertTrue(h.extractOutputValues().isEmpty());
            h.snapshot(5, 5);
            var gates = h.getOperator().getOperatorStateBackend().getUnionListState(new ListStateDescriptor<>(
                    "bdp-v2-catchup-gate-state", DynamicFeatureComputeFunction.CatchupGateSnapshot.class));
            var coverage = MAPPER.readTree(gates.get().iterator().next().getCoverage()).at("/coverage/0");
            assertEquals(cutoff - 1, coverage.at("/unbufferedMaxTs/orders:0").longValue());
            assertEquals(cutoff, coverage.at("/unbufferedMaxTs/orders:1").longValue());
            assertTrue(coverage.get("firstPostTsByPartition").isEmpty());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void preEpochCheckpointKeepsActiveBucketsOnlyUntilRemoval(boolean preEpoch) throws Exception {
        var options = windowOptions(98, 15 * MINUTE, Map.of("orders:0", 1L));
        var hot = buildGroovySumFeature(12, "sum", 10, "ROLLING", 3600, 680 * MINUTE, 1, "out", false);
        hot.setActivatedAfterBootstrap(true);
        var upsert = ControlBroadcastEvent.featureUpsert(1, 1, hot);
        var loader = BaselineLoader.inMemory(Map.of());
        var compute = new DynamicFeatureComputeFunction("review", 3, 30, loader, null, options);
        var operator = new CoBroadcastWithKeyedOperator<>(compute, List.of(
                BroadcastStateDescriptors.FEATURE_META_STATE, BroadcastStateDescriptors.DATASOURCE_META_STATE)) {
            @Override
            public void snapshotState(StateSnapshotContext context) throws Exception {
                super.snapshotState(context);
                // Both pre-epoch and pre-digest checkpoints can have idle, unmigrated keys.
                var gates = getOperatorStateBackend().getUnionListState(new ListStateDescriptor<>(
                        "bdp-v2-catchup-gate-state", DynamicFeatureComputeFunction.CatchupGateSnapshot.class));
                var gate = gates.get().iterator().next();
                if (preEpoch) {
                    gate.setActiveSignatureByFeature(null);
                    gate.setLastActivationEpochByFeature(null);
                } else {
                    gate.getActiveSignatureByFeature().put(12L, "1/" + hot.getCutoffTs() + "/1");
                }
                gates.update(List.of(gate));
            }
        };
        OperatorSubtaskState saved;
        try (var h = new KeyedBroadcastOperatorTestHarness<>(operator, RoutedFeatureEvent::getRoutingKey,
                TypeInformation.of(String.class), 128, 1, 0)) {
            h.open();
            h.processBroadcastElement(upsert, 1);
            var first = routed(12, stampedEvent(10, "fin_ledger", "U1", "100", 605 * MINUTE, "orders", 0, 0));
            h.processElement(first, 2);
            operator.setCurrentKey(first.getRoutingKey());
            operator.getKeyedStateStore().getState(new ValueStateDescriptor<>("bdp-feature-state-generation", String.class))
                    .update("1/" + hot.getCutoffTs() + (preEpoch ? "" : "/1"));
            saved = h.snapshot(3, 3);
        }
        var active = new FlinkMetadataSnapshotDto();
        active.setFeatures(List.of(hot));
        TransientRuntimeCredentialManager.getInstance().seedSnapshotForTesting(options.getAttemptId(), active);
        try (var h = computeHarness(options, loader, saved, 1, 0)) {
            h.processElement(routed(12, stampedEvent(10, "fin_ledger", "U1", "5", 661 * MINUTE, "orders", 0, 1)), 4);
            assertUserSum(h.extractOutputValues(), 661, 105);
            h.processBroadcastElement(ControlBroadcastEvent.featureRemove(2, 2, 12L), 5);
            h.processBroadcastElement(upsert, 6);
            h.processElement(routed(12, stampedEvent(10, "fin_ledger", "U1", "7", 662 * MINUTE, "orders", 0, 2)), 7);
            assertUserSum(h.extractOutputValues(), 662, 7);
        }
    }

    private static RoutedFeatureEvent progressFor(int subtask, long featureId, UnifiedEvent event) {
        var marker = routed(featureId, event);
        marker.setCompositeKey(null);
        for (int i = 0; !assignedTo(marker, subtask); i++) marker.setRoutingKey("bdp-position-" + i);
        return marker;
    }

    @Test
    void legacyHotWindowWithMissingBucketCannotRecoverOnlineProof() throws Exception {
        var plan = hotWindowPlan(681);
        var options = plan.options();
        var loader = BaselineLoader.inMemory(Map.of());
        var manager = TransientRuntimeCredentialManager.getInstance();
        manager.seedSnapshotForTesting(options.getAttemptId(), plan.initial());
        var upsert = ControlBroadcastEvent.featureUpsert(1, 1, plan.active().getFeatures().get(1));
        var saved = new OperatorSubtaskState[2];
        var partial = new ArrayList<FeatureOutputRecord>();
        var five = routed(12, stampedEvent(10, "fin_ledger", "U1", "5", 661 * MINUTE, "orders", 1, 2));
        for (int i = 0; i < 2; i++) {
            var compute = new DynamicFeatureComputeFunction("review", 3, 30, loader, null, options);
            var operator = new CoBroadcastWithKeyedOperator<>(compute, List.of(
                    BroadcastStateDescriptors.FEATURE_META_STATE, BroadcastStateDescriptors.DATASOURCE_META_STATE)) {
                @Override
                public void snapshotState(StateSnapshotContext context) throws Exception {
                    super.snapshotState(context);
                    var gates = getOperatorStateBackend().getUnionListState(new ListStateDescriptor<>(
                            "bdp-v2-catchup-gate-state", DynamicFeatureComputeFunction.CatchupGateSnapshot.class));
                    var gate = gates.get().iterator().next();
                    var progress = (com.fasterxml.jackson.databind.node.ObjectNode) MAPPER.readTree(gate.getCoverage());
                    assertTrue(progress.path("jointCoverage").asBoolean());
                    assertTrue(progress.path("dimensionProof").asBoolean());
                    assertTrue(progress.at("/coverage/0/unbufferedMaxTs").isEmpty());
                    progress.remove("hotCutoffProof"); // Absent in the defective format, defaults to false.
                    gate.setCoverage(progress.toString());
                    gates.update(List.of(gate));
                }
            };
            try (var h = new KeyedBroadcastOperatorTestHarness<>(operator, RoutedFeatureEvent::getRoutingKey,
                    TypeInformation.of(String.class), 128, 2, i)) {
                h.open();
                h.processBroadcastElement(upsert, 1);
                for (int p = 0; p < 2; p++) {
                    h.processElement(progressFor(i, -1, BdpKafkaRecordDeserializationSchema.position("orders", p, 1)), 2);
                    for (long minute : List.of(610L, p == 0 ? 700L : 661L)) {
                        var marker = progressFor(i, 12, stampedEvent(10, "fin_ledger", "U3", "0",
                                minute * MINUTE, "orders", p, 1));
                        h.processElement(marker, 3);
                    }
                }
                // The old cutoff filter silently discarded the 10:05 replay. Only 11:01 survived.
                if (assignedTo(five, i)) h.processElement(five, 4);
                partial.addAll(h.extractOutputValues());
                saved[i] = h.snapshot(7, 7);
                h.notifyOfCompletedCheckpoint(7);
                assertWarming(i, 7);
            }
        }
        assertUserSum(partial, 661, 5);
        manager.seedSnapshotForTesting(options.getAttemptId(), plan.active());
        for (int i = 0; i < 2; i++) {
            try (var h = computeHarness(options, loader, saved[i], 2, i)) {
                saved[i] = h.snapshot(8, 8);
                h.notifyOfCompletedCheckpoint(8);
                assertWarming(i, 8);
            }
            // A new-format checkpoint of the old activation must still be unprovable.
            try (var h = computeHarness(options, loader, saved[i], 2, i)) {
                var advance = stampedEvent(10, "fin_ledger", "U3", "7", 700 * MINUTE, "orders", 1, 3);
                h.processElement(progressFor(i, 12, advance), 9);
                var row = new RoutedFeatureEvent(12, "sum", 1, "12@user_id=U3", "user_id=U3",
                        Map.of("user_id", "U3"), advance);
                if (assignedTo(row, i)) h.processElement(row, 9);
                h.snapshot(9, 9);
                h.notifyOfCompletedCheckpoint(9);
                assertWarming(i, 9);
            }
        }
        assertTrue(COLLECTED_ACKS.stream().noneMatch(a -> a.isCatchupCompleted() || "ONLINE".equals(a.getLifecycleStage())));
    }

    private enum RescaleCase { LEGACY_VIA_CP8, PRE_EPOCH, HEALTHY, DIMENSION_GAP }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(RescaleCase.class)
    void hotWindowSurvivesScaleOutAndScaleIn(RescaleCase scenario) throws Exception {
        var plan = hotWindowPlan(681);
        var options = plan.options();
        var hot = plan.active().getFeatures().get(1);
        var loader = BaselineLoader.inMemory(Map.of());
        boolean preEpoch = scenario == RescaleCase.PRE_EPOCH;
        boolean defective = preEpoch || scenario == RescaleCase.LEGACY_VIA_CP8;
        boolean gap = scenario == RescaleCase.DIMENSION_GAP;
        var compute = new DynamicFeatureComputeFunction("review", 3, 30, loader, null, options);
        var operator = new CoBroadcastWithKeyedOperator<>(compute, List.of(
                BroadcastStateDescriptors.FEATURE_META_STATE, BroadcastStateDescriptors.DATASOURCE_META_STATE)) {
            @Override
            public void snapshotState(StateSnapshotContext context) throws Exception {
                super.snapshotState(context);
                if (!defective) return;
                var gates = getOperatorStateBackend().getUnionListState(new ListStateDescriptor<>(
                        "bdp-v2-catchup-gate-state", DynamicFeatureComputeFunction.CatchupGateSnapshot.class));
                var gate = gates.get().iterator().next();
                var progress = (com.fasterxml.jackson.databind.node.ObjectNode) MAPPER.readTree(gate.getCoverage());
                assertTrue(progress.remove("hotCutoffProof").booleanValue());
                gate.setCoverage(progress.toString());
                // The pre-rescale format stored only the hash of launch + index + parallelism.
                gate.setOwner(gate.getOwner().split(":", 2)[1]);
                if (preEpoch) {
                    gate.setActiveSignatureByFeature(null);
                    gate.setLastActivationEpochByFeature(null);
                    gate.setBroadcastEpochByFeature(null);
                    gate.setBroadcastActiveByFeature(null);
                }
                gates.update(List.of(gate));
            }
        };
        var five = routed(12, stampedEvent(10, "fin_ledger", "U1", "5", 661 * MINUTE, "orders", 1, 2));
        var read = routed(12, stampedEvent(10, "fin_ledger", "U1", "0", 661 * MINUTE, "orders", 1, 4));
        read.setActivationEpoch(1);
        OperatorSubtaskState saved;
        try (var h = new KeyedBroadcastOperatorTestHarness<>(operator, RoutedFeatureEvent::getRoutingKey,
                TypeInformation.of(String.class), 128, 1, 0)) {
            h.open();
            h.processBroadcastElement(ControlBroadcastEvent.featureUpsert(1, 1, hot), 1);
            var first = stampedEvent(10, "fin_ledger", "U1", "100", 605 * MINUTE, "orders", 0, 0);
            if (gap) {
                var receipt = progressFor(0, 12, first);
                receipt.setUnbufferedMaxTs(first.getEventTimeMs());
                h.processElement(receipt, 1);
            } else if (!defective) {
                var replay = routed(12, first);
                replay.setReplayedFromFanoutBuffer(true);
                h.processElement(replay, 1);
            }
            for (int p = 0; p < 2; p++) {
                h.processElement(routed(-1, BdpKafkaRecordDeserializationSchema.position("orders", p, 1)), 2);
                for (long minute : List.of(610L, p == 0 ? 700L : 661L))
                    h.processElement(progressFor(0, 12, stampedEvent(10, "fin_ledger", "U3", "0",
                            minute * MINUTE, "orders", p, 1)), 3);
            }
            h.processElement(five, 4);
            assertUserSum(h.extractOutputValues(), 661, defective || gap ? 5 : 105);
            if (preEpoch) {
                operator.setCurrentKey(five.getRoutingKey());
                operator.getKeyedStateStore().getState(new ValueStateDescriptor<>("bdp-feature-state-generation", String.class))
                        .update("1/" + hot.getCutoffTs());
            }
            saved = h.snapshot(7, 7);
            h.notifyOfCompletedCheckpoint(7);
            assertWarming(0, 7);
        }
        if (scenario == RescaleCase.LEGACY_VIA_CP8) {
            try (var h = computeHarness(options, loader, saved, 1, 0)) {
                saved = h.snapshot(8, 8);
                h.notifyOfCompletedCheckpoint(8);
                assertWarming(0, 8);
                var progress = MAPPER.readTree(gateOf(h).getCoverage());
                assertTrue(progress.path("hotCutoffProof").booleanValue());
                assertTrue(progress.at("/coverage/0/legacyGap").booleanValue());
            }
        }

        var split = new OperatorSubtaskState[2];
        for (int i = 0; i < 2; i++) {
            var state = AbstractStreamOperatorTestHarness.repartitionOperatorState(saved, 128, 1, 2, i);
            try (var h = computeHarness(options, loader, state, 2, i)) {
                for (int p = 0; p < 2; p++)
                    h.processElement(progressFor(i, -1, BdpKafkaRecordDeserializationSchema.position("orders", p, 1)), 8);
                var advance = stampedEvent(10, "fin_ledger", "U3", "7", 700 * MINUTE, "orders", 1, 3);
                h.processElement(progressFor(i, 12, advance), 9);
                var row = new RoutedFeatureEvent(12, "sum", 1, "12@user_id=U3", "user_id=U3",
                        Map.of("user_id", "U3"), advance);
                if (assignedTo(row, i)) h.processElement(row, 9);
                split[i] = h.snapshot(9, 9);
                var coverage = MAPPER.readTree(gateOf(h).getCoverage()).at("/coverage/0");
                assertEquals(defective, coverage.required("legacyGap").booleanValue());
                assertEquals(assignedTo(five, i), coverage.required("emittedFloors").has("user_id=U1"));
                assertEquals(gap && assignedTo(five, i), coverage.required("incompleteDimensions").has("user_id=U1"));
                h.notifyOfCompletedCheckpoint(9);
                if (defective || (gap && assignedTo(five, i))) assertWarming(i, 9);
                else assertOnline(i, 9);
                if (assignedTo(read, i)) {
                    h.processElement(read, 10);
                    assertUserSum(h.extractOutputValues(), 661, defective || gap ? 5 : 105);
                }
            }
        }
        if (defective) assertTrue(COLLECTED_ACKS.stream().noneMatch(a -> a.isCatchupCompleted()
                || "ONLINE".equals(a.getLifecycleStage())));

        COLLECTED_ACKS.clear();
        var merged = AbstractStreamOperatorTestHarness.repackageState(split);
        var state = AbstractStreamOperatorTestHarness.repartitionOperatorState(merged, 128, 2, 1, 0);
        try (var h = computeHarness(options, loader, state, 1, 0)) {
            assertTrue(COLLECTED_ACKS.stream().noneMatch(FeatureLoadAckRequestDto::isCatchupCompleted));
            for (int p = 0; p < 2; p++)
                h.processElement(routed(-1, BdpKafkaRecordDeserializationSchema.position("orders", p, 1)), 10);
            h.snapshot(10, 10);
            h.notifyOfCompletedCheckpoint(10);
            if (defective || gap) assertWarming(0, 10);
            else assertOnline(0, 10);
            h.processElement(read, 11);
            assertUserSum(h.extractOutputValues(), 661, defective || gap ? 5 : 105);
            if (gap) {
                h.processElement(routed(12, stampedEvent(10, "fin_ledger", "U1", "7", 700 * MINUTE, "orders", 1, 5)), 11);
                h.snapshot(11, 11);
                h.notifyOfCompletedCheckpoint(11);
                assertOnline(0, 11);
            }
        }
    }

    private static DynamicFeatureComputeFunction.CatchupGateSnapshot gateOf(
            KeyedBroadcastOperatorTestHarness<String, RoutedFeatureEvent, ControlBroadcastEvent, FeatureOutputRecord> h)
            throws Exception {
        return h.getOperator().getOperatorStateBackend().getUnionListState(new ListStateDescriptor<>(
                "bdp-v2-catchup-gate-state", DynamicFeatureComputeFunction.CatchupGateSnapshot.class)).get().iterator().next();
    }

    private static void assertOnline(int index, long checkpoint) {
        var ack = COLLECTED_ACKS.get(COLLECTED_ACKS.size() - 1);
        assertEquals(index, ack.getSubtaskIndex());
        assertEquals("ONLINE", ack.getLifecycleStage());
        assertTrue(ack.isCatchupCompleted());
        assertEquals(checkpoint, ack.getCheckpointId());
        assertEquals(3_600_000L, ack.getCoveredEventTimeMs());
    }

    private record HotWindowPlan(DynamicFeatureComputeFunction.V2RuntimeOptions options,
                                 FlinkMetadataSnapshotDto initial, FlinkMetadataSnapshotDto active) {}

    private HotWindowPlan hotWindowPlan(int cutoverMinute) {
        long cutoff = cutoverMinute * MINUTE;
        var spec = new FlinkBootstrapSpecDto();
        spec.setAttemptId(95L);
        spec.setTopicBindings(List.of(new TopicSourceBindingDto("orders", 10, "orders", "flat-json", null)));
        spec.setEndOffsetsAtLaunch(Map.of("orders:0", 1L, "orders:1", 1L));
        spec.setCutoverTs(cutoff);
        spec.setMaxWindowLookbackMs(120 * MINUTE);
        spec.setMaxOutOfOrdernessMs(15 * MINUTE);
        spec.setReplayStartTimestampMs(cutoff - 135 * MINUTE);
        var options = DynamicFeatureComputeFunction.V2RuntimeOptions.fromBootstrapSpec(spec, null)
                .setAckReporter(ack -> { if (ack.getFeatureId() == 12) COLLECTED_ACKS.add(ack); });
        var bootstrap = buildGroovySumFeature(11, "bootstrap", 10, "ROLLING", 7200, cutoff, 1, "out", false);
        var hot = buildGroovySumFeature(12, "sum", 10, "ROLLING", 3600, cutoff, 1, "out", false);
        hot.setActivatedAfterBootstrap(true);
        var initial = new FlinkMetadataSnapshotDto();
        initial.setCutoverTs(cutoff);
        initial.setEndOffsetsAtLaunch(spec.getEndOffsetsAtLaunch());
        initial.setFeatures(List.of(bootstrap));
        var active = new FlinkMetadataSnapshotDto();
        active.setCutoverTs(cutoff);
        active.setEndOffsetsAtLaunch(spec.getEndOffsetsAtLaunch());
        active.setFeatures(List.of(bootstrap, hot));
        for (var snapshot : List.of(initial, active))
            CutoverPlan.validateSnapshot(cutoff, spec.getMaxWindowLookbackMs(), spec.getEndOffsetsAtLaunch(), snapshot);
        return new HotWindowPlan(options, initial, active);
    }

    private void runHotWindowCutover(int cutoverMinute, boolean reactivate, boolean restoreWhileRemoved) throws Exception {
        var plan = hotWindowPlan(cutoverMinute);
        var initial = plan.initial();
        var active = plan.active();
        var options = plan.options();

        var poller = HttpMetadataPollerSnapshotHelper.newPoller();
        poller.diffSnapshot(initial);
        try (var job = new HotWindowJob(options)) {
            job.open(initial, null, null);
            job.event("U1", "100", 605, 0, 0);
            job.restore(1, initial);
            job.broadcast(poller.diffSnapshot(active), 1);
            assertUserSum(job.drain(), 605, 100);
            if (reactivate) {
                var removal = poller.diffSnapshot(initial);
                assertEquals(ControlBroadcastEvent.EventType.FEATURE_REMOVE, removal.get(0).getEventType());
                job.broadcast(removal, 0);
                if (restoreWhileRemoved) job.restore(3, initial);
                job.broadcast(poller.diffSnapshot(active), 1);
                assertUserSum(job.drain(), 605, 100);
            }
            job.event("U2", "1", 610, 0, 1);
            job.event("U2", "1", 700, 0, 2);
            job.event("U3", "1", 610, 1, 0);
            job.event("U3", "1", 660, 1, 1);
            job.event("U1", "5", 661, 1, 2);
            var outputs = job.drain();
            assertUserSum(outputs, 661, 105);
            job.restore(7, active);

            // A restarted poller advertises the already-active version again.
            job.broadcast(HttpMetadataPollerSnapshotHelper.newPoller().diffSnapshot(active), 0);
            assertTrue(job.drain().isEmpty());
            job.checkpoint(8);
            job.event("U3", "7", 700, 1, 3);
            outputs.addAll(job.drain());
            job.checkpoint(9);
            assertUserSum(outputs, 661, 105);
            // Read the restored U1 buckets through a neutral update after the idle-key check.
            job.event("U1", "0", 661, 1, 4);
            assertUserSum(job.drain(), 661, 105);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {680, 681})
    void broadcastOvertakesFirstEpochReplay(int cutoverMinute) throws Exception {
        runInterleaving(cutoverMinute, false);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void checkpointWhileDataIsAheadKeepsBothEpochsAndRevokesInFlightProof(boolean reconcile) throws Exception {
        var options = windowOptions(99, 0, Map.of("orders:0", 1L));
        var hot = buildGroovySumFeature(12, "sum", 10, "ROLLING", 3600, null, 1, "out", false);
        hot.setActivatedAfterBootstrap(true);
        var snapshot = new FlinkMetadataSnapshotDto();
        snapshot.setFeatures(List.of(hot));
        var upsert = ControlBroadcastEvent.featureUpsert(1, 1, hot);
        var adopted = MAPPER.convertValue(hot, FeatureMetadataDto.class);
        if (reconcile) adopted.setGroovyScript(hot.getGroovyScript() + "\n// replacement during recovery");
        var loader = BaselineLoader.inMemory(Map.of());
        OperatorSubtaskState saved;
        try (var h = computeHarness(options, loader, null, 1, 0)) {
            h.processBroadcastElement(upsert, 1);
            h.processElement(routed(-1, BdpKafkaRecordDeserializationSchema.position("orders", 0, 1)), 1);
            for (long minute : List.of(600L, 660L)) {
                var old = routed(12, stampedEvent(10, "fin_ledger", "U1", "9", minute * MINUTE, "orders", 0, minute));
                old.setActivationEpoch(1);
                h.processElement(old, 2);
            }
            h.snapshot(1, 1); // A full hour was eligible, but the callback hasn't fired yet.
            var first = routed(12, stampedEvent(10, "fin_ledger", "U1", "100", 661 * MINUTE, "orders", 0, 661));
            first.setActivationEpoch(2);
            first.setDefinitionDigest(FeatureDefinitionFingerprint.of(adopted));
            first.setFeatureDefinition(adopted);
            h.processElement(first, 3);
            assertUserSum(h.extractOutputValues(), 661, 100);
            h.notifyOfCompletedCheckpoint(1);
            assertTrue(COLLECTED_ACKS.stream().noneMatch(FeatureLoadAckRequestDto::isCatchupCompleted));
            saved = h.snapshot(2, 2);
        }
        TransientRuntimeCredentialManager.getInstance().seedSnapshotForTesting(options.getAttemptId(), snapshot);
        try (var h = computeHarness(options, loader, saved, 1, 0)) {
            h.processBroadcastElement(reconcile ? ControlBroadcastEvent.featureReconcile(2, 2, Set.of())
                    : ControlBroadcastEvent.featureRemove(2, 2, 12L), 4);
            var next = routed(12, stampedEvent(10, "fin_ledger", "U1", "5", 662 * MINUTE, "orders", 0, 662));
            next.setActivationEpoch(2);
            next.setDefinitionDigest(FeatureDefinitionFingerprint.of(adopted));
            h.processElement(next, 5);
            assertUserSum(h.extractOutputValues(), 662, 105);
            h.processBroadcastElement(ControlBroadcastEvent.featureUpsert(3, 3, adopted), 6);
            var end = routed(12, stampedEvent(10, "fin_ledger", "U1", "0", 721 * MINUTE, "orders", 0, 721));
            end.setActivationEpoch(2);
            h.processElement(end, 7);
            h.snapshot(3, 3);
            h.notifyOfCompletedCheckpoint(3);
            var ack = COLLECTED_ACKS.get(COLLECTED_ACKS.size() - 1);
            assertEquals("ONLINE", ack.getLifecycleStage());
            assertEquals(3L, ack.getCheckpointId());
            assertEquals(60 * MINUTE, ack.getCoveredEventTimeMs());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {680, 681})
    void secondEpochReplayAndLiveRowsOvertakeBroadcast(int cutoverMinute) throws Exception {
        runInterleaving(cutoverMinute, true);
    }

    private void runInterleaving(int cutoverMinute, boolean dataFirst) throws Exception {
        var plan = hotWindowPlan(cutoverMinute);
        var poller = HttpMetadataPollerSnapshotHelper.newPoller();
        poller.diffSnapshot(plan.initial());
        var first = poller.diffSnapshot(plan.active());
        var remove = poller.diffSnapshot(plan.initial());
        var second = poller.diffSnapshot(plan.active());
        assertEquals(ControlBroadcastEvent.EventType.FEATURE_REMOVE, remove.get(0).getEventType());
        try (var job = new HotWindowJob(plan.options())) {
            job.open(plan.initial(), null, null);
            job.event("U1", "100", 605, 0, 0);
            job.restore(1, plan.initial());
            job.control(first);
            var delayed = job.fanoutControl(first, 1);
            assertEquals(2, delayed.stream().filter(row -> row.getUnbufferedMaxTs() != null).count());
            delayed.forEach(row -> assertEquals(1L, row.getActivationEpoch()));
            if (dataFirst) {
                job.deliver(delayed);
                assertUserSum(job.drain(), 605, 100);
            } else {
                job.control(remove);
                job.control(second);
            }
            job.fanoutControl(remove, 0);
            var replay = job.fanoutControl(second, 1);
            assertEquals(2, replay.stream().filter(row -> row.getUnbufferedMaxTs() != null).count());
            replay.forEach(row -> assertEquals(2L, row.getActivationEpoch()));
            if (!dataFirst) {
                job.deliver(delayed); // FIFO on keyBy, even when the broadcast has overtaken both replays.
                assertTrue(job.drain().isEmpty());
            }
            job.deliver(replay);
            assertUserSum(job.drain(), 605, 100);
            job.advanceToPartialWindow();
            assertUserSum(job.drain(), 661, 105);
            if (dataFirst) {
                job.control(remove);
                job.control(second);
            }
            job.restore(7, plan.active());
            job.broadcast(HttpMetadataPollerSnapshotHelper.newPoller().diffSnapshot(plan.active()), 0);
            job.event("U1", "0", 661, 1, 3);
            assertUserSum(job.drain(), 661, 105);
            job.checkpoint(8);
            job.event("U3", "7", 700, 1, 4);
            job.checkpoint(9);
            job.event("U1", "0", 661, 1, 5);
            assertUserSum(job.drain(), 661, 105);
        }
    }

    @Test
    void fanoutReplaysEachPartitionOnceAcrossScaleOutAndScaleIn() throws Exception {
        var plan = hotWindowPlan(681);
        var options = plan.options();
        TransientRuntimeCredentialManager.getInstance().seedSnapshotForTesting(options.getAttemptId(), plan.initial());
        var hot = plan.active().getFeatures().get(1);
        var control = ControlBroadcastEvent.featureUpsert(1, 1, hot);
        control.setActivationEpoch(3L);
        OperatorSubtaskState saved;
        try (var h = fanoutHarness(options, null, 1, 0)) {
            for (int p = 0; p < 2; p++)
                h.processElement(stampedEvent(10, "fin_ledger", "U1", "100", 605 * MINUTE, "orders", p, 0), 1);
            saved = h.snapshot(1, 1);
        }
        var states = new OperatorSubtaskState[2];
        for (int i = 0; i < 2; i++) {
            var state = AbstractStreamOperatorTestHarness.repartitionOperatorState(saved, 128, 1, 2, i);
            try (var h = fanoutHarness(options, state, 2, i)) {
                h.processBroadcastElement(control, 2);
                var replay = h.extractOutputValues().stream().filter(RoutedFeatureEvent::isReplayedFromFanoutBuffer).toList();
                assertEquals(1, replay.size());
                assertEquals(i, replay.get(0).getEvent().getSourcePartition());
                assertEquals(3L, replay.get(0).getActivationEpoch());
                states[i] = h.snapshot(2, 2);
            }
        }
        var merged = AbstractStreamOperatorTestHarness.repackageState(states);
        var state = AbstractStreamOperatorTestHarness.repartitionOperatorState(merged, 128, 2, 1, 0);
        try (var h = fanoutHarness(options, state, 1, 0)) {
            h.processBroadcastElement(control, 3);
            assertTrue(h.extractOutputValues().isEmpty());
            control.setActivationEpoch(4L);
            h.processBroadcastElement(control, 4);
            var replay = h.extractOutputValues().stream().filter(RoutedFeatureEvent::isReplayedFromFanoutBuffer).toList();
            assertEquals(2, replay.size());
            assertEquals(Set.of(0, 1), replay.stream().map(row -> row.getEvent().getSourcePartition()).collect(Collectors.toSet()));
            replay.forEach(row -> assertEquals(4L, row.getActivationEpoch()));
        }
    }

    private BroadcastOperatorTestHarness<UnifiedEvent, ControlBroadcastEvent, RoutedFeatureEvent> fanoutHarness(
            DynamicFeatureComputeFunction.V2RuntimeOptions options, OperatorSubtaskState saved, int parallelism, int index)
            throws Exception {
        var operator = new CoBroadcastWithNonKeyedOperator<>(DynamicDimensionFanoutFunction.forRuntime(options),
                List.of(BroadcastStateDescriptors.FEATURE_META_STATE, BroadcastStateDescriptors.DATASOURCE_META_STATE));
        var h = new BroadcastOperatorTestHarness<>(operator, 128, parallelism, index);
        if (saved != null) h.initializeState(saved);
        h.open();
        return h;
    }

    @Test
    void pollerRetainsDefinitionAcrossRestoreAndAdvancesOnlyOnReplacement() {
        var plan = hotWindowPlan(681);
        var poller = HttpMetadataPollerSnapshotHelper.newPoller();
        poller.diffSnapshot(plan.active());
        var next = HttpMetadataPollerSnapshotHelper.newPoller();
        next.restoreState(poller.snapshotState());
        assertTrue(next.diffSnapshot(plan.active()).isEmpty());
        var hot = plan.active().getFeatures().get(1);
        hot.setSinkDatasourceId(2L);
        assertEquals(2L, next.diffSnapshot(plan.active()).get(0).getActivationEpoch());
        hot.setGroovyScript(hot.getGroovyScript() + "\n// replacement");
        assertEquals(3L, next.diffSnapshot(plan.active()).get(0).getActivationEpoch());
        assertEquals(3L, next.diffSnapshot(plan.initial()).get(0).getActivationEpoch());
        assertEquals(4L, next.diffSnapshot(plan.active()).get(0).getActivationEpoch());
    }

    @Test
    void computeHonorsHigherControlEpochAndIgnoresRestartedPollerUntilRemove() throws Exception {
        var plan = hotWindowPlan(681);
        var control = ControlBroadcastEvent.featureUpsert(1, 1, plan.active().getFeatures().get(1));
        var row = routed(12, stampedEvent(10, "fin_ledger", "U1", "5", 661 * MINUTE, "orders", 1, 2));
        try (var h = computeHarness(plan.options(), BaselineLoader.empty(), null, 1, 0)) {
            for (long epoch : List.of(1L, 4L, 1L)) {
                control.setActivationEpoch(epoch);
                h.processBroadcastElement(control, 1);
                row.setActivationEpoch(epoch);
                h.processElement(row, 1);
            }
            h.snapshot(2, 2);
            assertEquals(4L, gateOf(h).getLastActivationEpochByFeature().get(12L));
            assertEquals(2, h.extractOutputValues().size());
            h.extractOutputValues().forEach(value -> assertEquals(0, BigDecimal.valueOf(5).compareTo(value.getFinalVal())));
            h.processBroadcastElement(ControlBroadcastEvent.featureRemove(2, 2, 12L), 3);
            h.processBroadcastElement(control, 4);
            h.snapshot(5, 5);
            assertEquals(5L, gateOf(h).getLastActivationEpochByFeature().get(12L));
        }
    }

    @Test
    void unexplainedLocalEpochDriftFailsInsteadOfSilentlyDroppingActiveRows() throws Exception {
        var plan = hotWindowPlan(681);
        var options = plan.options();
        var hot = plan.active().getFeatures().get(1);
        var compute = new DynamicFeatureComputeFunction("review", 3, 30, BaselineLoader.empty(), null, options);
        var operator = new CoBroadcastWithKeyedOperator<>(compute, List.of(
                BroadcastStateDescriptors.FEATURE_META_STATE, BroadcastStateDescriptors.DATASOURCE_META_STATE)) {
            @Override
            public void snapshotState(StateSnapshotContext context) throws Exception {
                super.snapshotState(context);
                var gates = getOperatorStateBackend().getUnionListState(new ListStateDescriptor<>(
                        "bdp-v2-catchup-gate-state", DynamicFeatureComputeFunction.CatchupGateSnapshot.class));
                var gate = gates.get().iterator().next();
                // Simulate the old HTTP-induced bump without a REMOVE or an epoch-2 data row.
                gate.getLastActivationEpochByFeature().put(12L, 2L);
                gate.getBroadcastEpochByFeature().put(12L, 2L);
                gate.getActiveSignatureByFeature().put(12L, "1/" + hot.getCutoffTs() + "/2");
                gates.update(List.of(gate));
            }
        };
        OperatorSubtaskState saved;
        try (var h = new KeyedBroadcastOperatorTestHarness<>(operator, RoutedFeatureEvent::getRoutingKey,
                TypeInformation.of(String.class), 128, 1, 0)) {
            h.open();
            h.processBroadcastElement(ControlBroadcastEvent.featureUpsert(1, 1, hot), 1);
            saved = h.snapshot(1, 1);
        }
        try (var h = computeHarness(options, BaselineLoader.empty(), saved, 1, 0)) {
            var row = routed(12, stampedEvent(10, "fin_ledger", "U1", "5", 661 * MINUTE, "orders", 1, 2));
            row.setActivationEpoch(1L);
            var failure = assertThrows(IllegalStateException.class, () -> h.processElement(row, 2));
            assertEquals("FEATURE_EPOCH_DESYNC", failure.getMessage());
        }
    }

    private static HttpServer metadataServer(HotWindowPlan plan, AtomicReference<FlinkMetadataSnapshotDto> response,
                                             List<FlinkMetadataSnapshotDto> requests, Path dir) throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/internal/flink/attempts/95/metadata-snapshot", exchange -> {
            var snapshot = response.get();
            requests.add(snapshot);
            byte[] bytes = MAPPER.writeValueAsBytes(ApiResponse.ok(snapshot));
            exchange.sendResponseHeaders(200, bytes.length);
            try (var body = exchange.getResponseBody()) { body.write(bytes); }
        });
        var config = new ControlPlaneClientConfig("http://127.0.0.1:" + server.getAddress().getPort(), 95L,
                Files.writeString(dir.resolve("attempt.token"), "fixture-token").toString(), null, 300, 5000);
        plan.options().setControlPlaneClientConfig(config);
        server.start();
        return server;
    }

    private HotWindowPlan singleHotFeature() {
        var plan = hotWindowPlan(681);
        plan.active().setFeatures(List.of(plan.active().getFeatures().get(1)));
        var sink = new ResolvedStorageSpecDto();
        sink.setDatasourceId(1L);
        sink.setDatasourceType("DORIS");
        plan.active().setSinkDatasources(Map.of(1L, sink));
        return plan;
    }

    @ParameterizedTest(name = "http={0}, dataFirst={1}")
    @org.junit.jupiter.params.provider.CsvSource({"true,true", "true,false", "false,true", "false,false"})
    void sameVersionScriptReplacement(boolean http, boolean dataFirst, @TempDir Path dir) throws Exception {
        var plan = singleHotFeature();
        var old = MAPPER.convertValue(plan.active(), FlinkMetadataSnapshotDto.class);
        var feature = old.getFeatures().get(0);
        feature.setGroovyScript(feature.getGroovyScript().replace(
                "return row.getDecimalOrDefault('amount', BigDecimal.ZERO)",
                "BigDecimal amount = row.getDecimalOrDefault('amount', BigDecimal.ZERO)\n"
                        + "    return (amount > 50 ? amount * 2 : amount)"));
        var response = new AtomicReference<>(old);
        var server = http ? metadataServer(plan, response, new ArrayList<>(), dir) : null;
        try (var job = new HotWindowJob(plan.options())) {
            var poller = HttpMetadataPollerSnapshotHelper.newPoller();
            job.open(old, null, null);
            job.broadcast(poller.diffSnapshot(old), 0);
            job.event("U1", "100", 605, 0, 0);
            job.event("U1", "5", 606, 0, 1);
            assertUserSum(job.drain(), 606, 205);
            var saved = poller.snapshotState();
            job.restore(1, old);
            response.set(plan.active());
            var restored = HttpMetadataPollerSnapshotHelper.newPoller();
            restored.restoreState(saved);
            var controls = restored.diffSnapshot(plan.active());
            var replacement = controls.stream().filter(e -> e.getFeature() != null).findFirst().orElseThrow();
            assertEquals(2L, replacement.getActivationEpoch());
            job.expectedEpoch = 2;
            if (!dataFirst) job.control(controls);
            var rows = job.fanoutControl(controls, 2);
            assertEquals(2, rows.stream().filter(row -> row.getUnbufferedMaxTs() != null).count());
            for (var row : rows) {
                assertEquals(FeatureDefinitionFingerprint.of(replacement.getFeature()), row.getDefinitionDigest());
                if (http) assertNull(row.getFeatureDefinition());
            }
            job.deliver(rows);
            if (dataFirst) job.control(controls);
            job.verifyIdleUserAfterRebuild(plan.active());
        } finally {
            if (server != null) server.stop(0);
        }
    }

    @Test
    void aheadDefinitionMustBeConfirmedAndAuthorizedByHttp(@TempDir Path dir) throws Exception {
        var plan = singleHotFeature();
        var active = plan.active();
        var response = new AtomicReference<>(active);
        var server = metadataServer(plan, response, new ArrayList<>(), dir);
        try (var h = computeHarness(plan.options(), BaselineLoader.empty(), null, 1, 0)) {
            var changed = MAPPER.convertValue(active, FlinkMetadataSnapshotDto.class);
            var replacement = changed.getFeatures().get(0);
            replacement.setGroovyScript(replacement.getGroovyScript() + "\n// replacement");
            var row = routed(12, stampedEvent(10, "fin_ledger", "U1", "100", 605 * MINUTE, "orders", 0, 0));
            row.setActivationEpoch(2);
            row.setFeatureDefinition(replacement);
            row.setDefinitionDigest(FeatureDefinitionFingerprint.of(replacement));
            // Inline metadata must never substitute for the workload's definition or datasource grant.
            for (var snapshot : List.of(active, changed)) {
                if (snapshot == changed) changed.setSinkDatasources(Map.of());
                response.set(snapshot);
                var failure = assertThrows(IllegalStateException.class, () -> h.processElement(row, 1));
                assertEquals("ROUTED_FEATURE_DEFINITION_NOT_READY", failure.getMessage());
                assertTrue(h.extractOutputValues().isEmpty());
            }
            h.snapshot(2, 2);
            assertEquals(1L, gateOf(h).getLastActivationEpochByFeature().get(12L));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void definitionChangeAtIdenticalEpochCannotReuseBuckets() throws Exception {
        var plan = singleHotFeature();
        var meta = plan.active().getFeatures().get(0);
        try (var h = computeHarness(plan.options(), BaselineLoader.empty(), null, 1, 0)) {
            h.processBroadcastElement(ControlBroadcastEvent.featureUpsert(1, 1, meta), 1);
            var first = routed(12, stampedEvent(10, "fin_ledger", "U1", "100", 605 * MINUTE, "orders", 0, 0));
            first.setActivationEpoch(2);
            var failure = assertThrows(IllegalStateException.class, () -> h.processElement(first, 1));
            assertEquals("ROUTED_FEATURE_DEFINITION_NOT_READY", failure.getMessage());
            first.setDefinitionDigest(FeatureDefinitionFingerprint.of(meta));
            h.processElement(first, 2);
            assertUserSum(h.extractOutputValues(), 605, 100);
            var replacement = MAPPER.convertValue(meta, FeatureMetadataDto.class);
            replacement.setGroovyScript(meta.getGroovyScript() + "\n// different definition");
            var control = ControlBroadcastEvent.featureUpsert(2, 2, replacement);
            control.setActivationEpoch(2);
            h.processBroadcastElement(control, 3);
            var second = routed(12, stampedEvent(10, "fin_ledger", "U1", "5", 606 * MINUTE, "orders", 0, 1));
            second.setActivationEpoch(2);
            second.setDefinitionDigest(FeatureDefinitionFingerprint.of(replacement));
            h.processElement(second, 4);
            assertUserSum(h.extractOutputValues(), 606, 5);
            h.snapshot(5, 5);
            assertEquals(2L, gateOf(h).getLastActivationEpochByFeature().get(12L));
        }
    }

    @Test
    void legacySplitReconcilesRemovalWhileDown(@TempDir Path dir) throws Exception {
        var plan = singleHotFeature();
        var active = plan.active();
        var absent = MAPPER.convertValue(active, FlinkMetadataSnapshotDto.class);
        absent.setFeatures(List.of());
        var response = new AtomicReference<>(active);
        var server = metadataServer(plan, response, new ArrayList<>(), dir);
        try (var job = new HotWindowJob(plan.options())) {
            job.open(active, null, null);
            job.broadcast(HttpMetadataPollerSnapshotHelper.newPoller().diffSnapshot(active), 0);
            job.event("U1", "100", 605, 0, 0);
            assertUserSum(job.drain(), 605, 100);
            var source = HttpMetadataPollingSource.bounded(plan.options().getControlPlaneClientConfig(), 100L, 1);
            var serializer = source.getSplitSerializer();
            var legacy = serializer.deserialize(1, "poller".getBytes(StandardCharsets.UTF_8));
            response.set(absent);
            job.restore(1, absent);
            var controls = new ArrayList<ControlBroadcastEvent>();
            // A second recovery before the first HTTP response must not turn v1 into an empty cursor.
            try (var reader = source.createReader(null)) {
                reader.addSplits(List.of(legacy));
                var beforePoll = reader.snapshotState(1).get(0);
                legacy = serializer.deserialize(serializer.getVersion(), serializer.serialize(beforePoll));
            }
            var saved = pollAndCheckpoint(source, legacy, controls);
            var reconcile = controls.get(controls.size() - 1);
            assertEquals(ControlBroadcastEvent.EventType.FEATURE_RECONCILE, reconcile.getEventType());
            assertEquals(Set.of(), reconcile.getActiveFeatureIds());
            job.broadcast(controls, 0);
            for (var h : job.fanouts) assertNull(h.getBroadcastState(BroadcastStateDescriptors.FEATURE_META_STATE).get(12L));
            for (var h : job.subtasks) {
                assertNull(h.getBroadcastState(BroadcastStateDescriptors.FEATURE_META_STATE).get(12L));
                h.snapshot(2, 2);
                assertFalse(gateOf(h).getBroadcastActiveByFeature().containsKey(12L));
                assertFalse(gateOf(h).getActiveSignatureByFeature().containsKey(12L));
                assertEquals(1L, gateOf(h).getLastActivationEpochByFeature().get(12L));
            }
            var fanout = job.fanouts.get(0);
            fanout.processElement(stampedEvent(10, "fin_ledger", "U1", "5", 606 * MINUTE, "orders", 0, 1), 0);
            var rows = fanout.extractOutputValues();
            assertTrue(rows.stream().noneMatch(row -> row.getFeatureId() == 12L));
            job.deliver(rows);
            fanout.getOutput().clear();
            assertTrue(job.drain().isEmpty());

            response.set(active);
            controls.clear();
            saved = pollAndCheckpoint(source, saved, controls);
            var readded = controls.stream().filter(e -> e.getFeature() != null).findFirst().orElseThrow();
            assertEquals(1L, readded.getActivationEpoch());
            assertTrue(controls.stream().noneMatch(e -> e.getEventType() == ControlBroadcastEvent.EventType.FEATURE_RECONCILE));
            job.expectedEpoch = 2;
            job.broadcast(controls, 2);
            job.broadcast(List.of(readded), 0); // An unchanged low cursor is idempotent.
            controls.clear();
            pollAndCheckpoint(source, saved, controls);
            assertTrue(controls.stream().allMatch(e -> e.getEventType() == ControlBroadcastEvent.EventType.DATASOURCE_UPSERT));
            job.broadcast(controls, 0);
            job.verifyIdleUserAfterRebuild(active);
        } finally {
            server.stop(0);
        }
    }

    private static FlinkMetadataSnapshotDto withoutFeatures(FlinkMetadataSnapshotDto active) {
        var absent = MAPPER.convertValue(active, FlinkMetadataSnapshotDto.class);
        absent.setFeatures(List.of()); // Keep the sink grant to isolate feature membership.
        return absent;
    }

    @ParameterizedTest(name = "first poll before Kafka = {0}")
    @ValueSource(booleans = {false, true})
    void legacyQuarantineUntilBothOperatorsReconcile(boolean pollFirst, @TempDir Path dir) throws Exception {
        var plan = singleHotFeature();
        var active = plan.active();
        var absent = withoutFeatures(active);
        var response = new AtomicReference<>(active);
        var server = metadataServer(plan, response, new ArrayList<>(), dir);
        try (var job = new HotWindowJob(plan.options())) {
            job.startWithHundred(active);
            var source = HttpMetadataPollingSource.bounded(plan.options().getControlPlaneClientConfig(), 100L, 1);
            var split = source.getSplitSerializer().deserialize(1, "poller".getBytes(StandardCharsets.UTF_8));
            response.set(absent);
            COLLECTED_ACKS.clear();
            job.restore(1, absent);
            assertTrue(COLLECTED_ACKS.isEmpty());
            var controls = new ArrayList<ControlBroadcastEvent>();
            if (pollFirst) split = pollAndCheckpoint(source, split, controls);
            job.quarantinedFive();
            if (!pollFirst) {
                job.restore(2, absent); // Both the pending row and history must survive.
                split = pollAndCheckpoint(source, split, controls);
            }
            var reconcile = controls.get(controls.size() - 1);
            assertEquals(ControlBroadcastEvent.EventType.FEATURE_RECONCILE, reconcile.getEventType());
            assertEquals(Set.of(), reconcile.getActiveFeatureIds());
            assertTrue(job.fanoutControl(controls, 0).isEmpty());
            job.control(controls.subList(0, controls.size() - 1));
            job.rejectStaleAndCheckpoint(active, 3);
            job.control(List.of(reconcile));
            assertTrue(COLLECTED_ACKS.isEmpty());

            response.set(active);
            controls.clear();
            pollAndCheckpoint(source, split, controls);
            job.expectedEpoch = 2;
            job.broadcast(controls, 2);
            assertTrue(job.fanoutControl(controls, 0).isEmpty());
            job.verifyIdleUserAfterRebuild(active);
            assertEquals(List.of(0, 1, 0, 1), COLLECTED_ACKS.stream()
                    .filter(ack -> "ONLINE".equals(ack.getLifecycleStage()) && ack.isCatchupCompleted()
                            && Long.valueOf(9).equals(ack.getCheckpointId())
                            && Long.valueOf(3_600_000).equals(ack.getCoveredEventTimeMs()))
                    .map(FeatureLoadAckRequestDto::getSubtaskIndex).toList());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void onlineCheckpointCannotAcknowledgeRemovedFeatureBeforeReconcile(@TempDir Path dir) throws Exception {
        var plan = singleHotFeature();
        var active = plan.active();
        var absent = withoutFeatures(active);
        var response = new AtomicReference<>(active);
        var server = metadataServer(plan, response, new ArrayList<>(), dir);
        try (var job = new HotWindowJob(plan.options())) {
            job.startWithHundred(active);
            job.event("U2", "1", 610, 0, 1);
            job.event("U2", "1", 700, 0, 2);
            job.event("U3", "1", 610, 1, 0);
            job.event("U3", "1", 660, 1, 1);
            job.checkpoint(8);
            job.event("U3", "7", 700, 1, 2);
            job.beforeOpen = fanout -> {
                if (response.getAndSet(absent) == active) {
                    assertOnline(1, 9);
                    COLLECTED_ACKS.clear();
                }
            };
            job.checkpointAndRestore(9, absent);
            assertTrue(COLLECTED_ACKS.isEmpty(), "open must not resend CP9");
            job.beforeOpen = null;
            var source = HttpMetadataPollingSource.bounded(plan.options().getControlPlaneClientConfig(), 100L, 1);
            var legacy = source.getSplitSerializer().deserialize(1, "poller".getBytes(StandardCharsets.UTF_8));
            var controls = new ArrayList<ControlBroadcastEvent>();
            pollAndCheckpoint(source, legacy, controls);
            job.event("U1", "5", 701, 0, 3);
            assertTrue(job.drain().isEmpty());
            job.restore(10, absent);
            assertTrue(COLLECTED_ACKS.isEmpty());
            assertTrue(job.fanoutControl(controls, 0).isEmpty());
            job.rejectStaleAndCheckpoint(active, 11);
            job.control(controls);
            for (var h : job.subtasks) {
                h.snapshot(12, 12);
                h.notifyOfCompletedCheckpoint(12);
                assertFalse(gateOf(h).getActiveSignatureByFeature().containsKey(12L));
                assertEquals("[]", gateOf(h).getFeatureCheckpoints());
            }
            assertTrue(COLLECTED_ACKS.isEmpty());
        } finally {
            server.stop(0);
        }
    }

    private enum Confirmation { UPSERT, RECONCILE, OPEN, DATA_FIRST, REPLACEMENT, CHANGED_AT_OPEN }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(Confirmation.class)
    void quarantinePreservesPendingRowsAndActivation(Confirmation confirmation, @TempDir Path dir) throws Exception {
        var plan = singleHotFeature();
        var active = plan.active();
        var absent = withoutFeatures(active);
        var response = new AtomicReference<>(active);
        var server = metadataServer(plan, response, new ArrayList<>(), dir);
        try (var job = new HotWindowJob(plan.options())) {
            // The harness stores the broadcast DTO by reference. Mutating the HTTP
            // response while down must leave the checkpointed script untouched.
            job.startWithHundred(MAPPER.convertValue(active, FlinkMetadataSnapshotDto.class));
            job.expectedEpoch = 1;
            COLLECTED_ACKS.clear();
            boolean changedAtOpen = confirmation == Confirmation.CHANGED_AT_OPEN;
            var feature = active.getFeatures().get(0);
            if (changedAtOpen) feature.setGroovyScript(feature.getGroovyScript() + "\n// changed before open");
            job.beforeOpen = fanout -> response.set(changedAtOpen || (fanout && confirmation == Confirmation.DATA_FIRST)
                    ? active : absent);
            job.restore(1, absent);
            job.beforeOpen = null;
            assertTrue(COLLECTED_ACKS.isEmpty());
            if (confirmation == Confirmation.DATA_FIRST) {
                response.set(active);
                job.event("U1", "5", 606, 0, 1);
            } else {
                job.quarantinedFive();
                if (confirmation == Confirmation.OPEN) response.set(active);
                job.restore(2, response.get());
                response.set(active);
                if (confirmation == Confirmation.RECONCILE) {
                    var poller = HttpMetadataPollerSnapshotHelper.newPoller();
                    poller.diffSnapshot(active);
                    var source = HttpMetadataPollingSource.continuous(plan.options().getControlPlaneClientConfig(), 100L);
                    var controls = new ArrayList<ControlBroadcastEvent>();
                    pollAndCheckpoint(source, new HttpMetadataPollingSource.SinglePollerSplit("poller", poller.snapshotState()), controls);
                    assertEquals(Set.of(12L), controls.get(controls.size() - 1).getActiveFeatureIds());
                    assertTrue(controls.stream().noneMatch(e -> e.getFeature() != null));
                    job.broadcast(controls, 0);
                } else if (confirmation == Confirmation.OPEN) {
                    job.event("U1", "0", 607, 0, 2);
                } else {
                    if (confirmation == Confirmation.REPLACEMENT)
                        feature.setGroovyScript(feature.getGroovyScript() + "\n// changed after open");
                    var controls = List.of(ControlBroadcastEvent.featureUpsert(2, 2, feature));
                    if (changedAtOpen) {
                        job.expectedEpoch = 2;
                        job.deliver(job.fanoutControl(controls, 2));
                        job.control(controls);
                    } else if (confirmation == Confirmation.REPLACEMENT) {
                        job.expectedEpoch = 2;
                        job.broadcast(controls, 2);
                    } else {
                        job.broadcast(controls, 0);
                    }
                    assertTrue(job.fanoutControl(controls, 0).isEmpty());
                }
            }
            if (confirmation == Confirmation.OPEN || confirmation == Confirmation.DATA_FIRST) {
                // Neither a second open nor a same-epoch row can substitute for FIFO confirmation.
                assertTrue(job.drain().isEmpty());
                assertTrue(COLLECTED_ACKS.isEmpty());
                job.broadcast(List.of(ControlBroadcastEvent.featureReconcile(3, 3, Set.of(12L))), 0);
            }
            var outputs = job.drain();
            assertEquals(confirmation == Confirmation.OPEN || job.expectedEpoch == 2 ? 2 : 1, outputs.size());
            assertUserSum(outputs, 606, 105);
            if (confirmation == Confirmation.OPEN) assertUserSum(outputs, 607, 105);
            if (job.expectedEpoch == 2) assertUserSum(outputs, 605, 100);
            assertEquals(2, COLLECTED_ACKS.size());
            for (var h : job.subtasks) {
                h.snapshot(3, 3);
                assertEquals(0, gateOf(h).getUnconfirmedRestoredFeatures().length);
                assertEquals(job.expectedEpoch, gateOf(h).getLastActivationEpochByFeature().get(12L));
            }
        } finally {
            server.stop(0);
        }
    }

    @ParameterizedTest(name = "R12 A1–A4, checkpoint during quarantine = {0}")
    @ValueSource(booleans = {false, true})
    void asymmetricRecoveryPreservesSameEpochUntilReconcile(boolean restart, @TempDir Path dir) throws Exception {
        var plan = singleHotFeature();
        var active = plan.active();
        var absent = withoutFeatures(active);
        var response = new AtomicReference<>(active);
        var server = metadataServer(plan, response, new ArrayList<>(), dir);
        try (var job = new HotWindowJob(plan.options())) {
            job.startWithHundred(active);
            var poller = HttpMetadataPollerSnapshotHelper.newPoller();
            poller.diffSnapshot(active);
            var split = new HttpMetadataPollingSource.SinglePollerSplit("poller", poller.snapshotState());
            COLLECTED_ACKS.clear();
            job.expectedEpoch = 1;
            job.beforeOpen = fanout -> response.set(fanout ? active : absent);
            job.restore(1, absent);
            // A1. Fanout routes the live row and has no pending copy to replay.
            assertSame(absent, response.get());
            job.event("U1", "5", 606, 0, 1);
            assertTrue(job.drain().isEmpty());
            assertTrue(COLLECTED_ACKS.isEmpty());
            if (restart) {
                // A3. Both coverage receipts and the already-computed result survive CP2.
                job.restore(2, absent);
                assertTrue(job.drain().isEmpty());
                assertTrue(COLLECTED_ACKS.isEmpty());
            }
            job.beforeOpen = null;
            response.set(active);
            var source = HttpMetadataPollingSource.continuous(plan.options().getControlPlaneClientConfig(), 100L);
            var controls = new ArrayList<ControlBroadcastEvent>();
            pollAndCheckpoint(source, split, controls);
            assertEquals(List.of(ControlBroadcastEvent.EventType.DATASOURCE_UPSERT,
                    ControlBroadcastEvent.EventType.FEATURE_RECONCILE),
                    controls.stream().map(ControlBroadcastEvent::getEventType).toList());
            assertEquals(Set.of(12L), controls.get(1).getActiveFeatureIds());
            job.broadcast(controls.subList(0, 1), 0);
            assertTrue(job.drain().isEmpty());
            assertTrue(COLLECTED_ACKS.isEmpty());
            // A2. The unchanged v2 cursor sends no UPSERT. Repeated reconcile must be inert.
            job.broadcast(controls.subList(1, 2), 0);
            var flushed = job.drain();
            assertEquals(1, flushed.size());
            assertUserSum(flushed, 606, 105);
            job.broadcast(controls.subList(1, 2), 0);
            assertTrue(job.drain().isEmpty());
            assertEquals(2, COLLECTED_ACKS.size());
            // A4. The idle key must still contain 105 after the full joint-window checkpoint.
            job.verifyIdleUserThroughCheckpointNine(active);
            var online = COLLECTED_ACKS.stream().filter(FeatureLoadAckRequestDto::isCatchupCompleted).toList();
            assertEquals(List.of(0, 1, 0, 1), online.stream().map(FeatureLoadAckRequestDto::getSubtaskIndex).toList());
            for (var ack : online) {
                assertEquals("ONLINE", ack.getLifecycleStage());
                assertEquals(9L, ack.getCheckpointId());
                assertEquals(3_600_000L, ack.getCoveredEventTimeMs());
            }
        } finally {
            server.stop(0);
        }
    }

    @ParameterizedTest(name = "R12 B1–B4, epoch 2 data ahead = {0}")
    @ValueSource(booleans = {false, true})
    void identicalReAddCannotReleaseRetiredOutputOrProof(boolean ahead, @TempDir Path dir) throws Exception {
        var plan = singleHotFeature();
        var active = plan.active();
        var absent = withoutFeatures(active);
        var response = new AtomicReference<>(active);
        var server = metadataServer(plan, response, new ArrayList<>(), dir);
        try (var job = new HotWindowJob(plan.options())) {
            restoreOnlineNineQuarantined(job, active, absent, response);
            // B1. Keep the actual row in flight on the keyBy input.
            assertTrue(COLLECTED_ACKS.isEmpty());
            var fanout = job.fanouts.get(0);
            fanout.processElement(stampedEvent(10, "fin_ledger", "U1", "5", 701 * MINUTE, "orders", 0, 3), 0);
            var delayed = fanout.extractOutputValues();
            fanout.getOutput().clear();
            assertEquals(List.of(1L), delayed.stream().filter(row -> row.getCompositeKey() != null)
                    .map(RoutedFeatureEvent::getActivationEpoch).toList());
            var config = plan.options().getControlPlaneClientConfig();
            var source = HttpMetadataPollingSource.continuous(config, 100L);
            var legacy = source.getSplitSerializer().deserialize(1, "poller".getBytes(StandardCharsets.UTF_8));
            var poller = new HttpMetadataPoller(config);
            poller.restoreState(legacy.snapshot(), true);
            var removal = poller.pollOnce();
            assertEquals(List.of(ControlBroadcastEvent.EventType.DATASOURCE_UPSERT,
                    ControlBroadcastEvent.EventType.FEATURE_RECONCILE),
                    removal.stream().map(ControlBroadcastEvent::getEventType).toList());
            assertEquals(Set.of(), removal.get(1).getActiveFeatureIds());
            assertTrue(job.fanoutControl(removal, 0).isEmpty());
            job.control(removal.subList(0, 1));
            // B2. Poll two already sees the identical definition. Compute still awaits poll one.
            response.set(active);
            var readd = poller.pollOnce();
            assertEquals(1, readd.size());
            assertEquals(ControlBroadcastEvent.EventType.FEATURE_UPSERT, readd.get(0).getEventType());
            assertEquals(1L, readd.get(0).getActivationEpoch());
            job.deliver(delayed);
            assertTrue(job.drain().isEmpty());
            assertTrue(COLLECTED_ACKS.isEmpty());

            // B3. Replay includes only one U1 row. Its 701 bucket must start empty.
            job.expectedEpoch = 2;
            var replay = job.fanoutControl(readd, 4);
            assertEquals(1, replay.stream().filter(row -> "user_id=U1".equals(row.getCompositeKey())).count());
            if (ahead) job.deliver(replay);
            job.control(removal.subList(1, 2));
            if (!ahead) {
                assertTrue(job.drain().isEmpty());
                assertTrue(COLLECTED_ACKS.isEmpty());
                for (var h : job.subtasks)
                    assertNull(h.getBroadcastState(BroadcastStateDescriptors.FEATURE_META_STATE).get(12L));
            }
            job.control(readd);
            if (!ahead) job.deliver(replay);
            assertTrue(job.fanoutControl(readd, 0).isEmpty());
            var rebuilt = job.drain();
            assertEquals(4, rebuilt.size());
            assertUserSum(rebuilt, 701, 5);
            assertEquals(2, COLLECTED_ACKS.size());
            assertTrue(COLLECTED_ACKS.stream().allMatch(ack -> "WARMING_UP".equals(ack.getLifecycleStage())
                    && !ack.isCatchupCompleted() && ack.getCheckpointId() == null));

            // B4. Advance every replayed key beyond the gap, but leave partition 1 short at CP10.
            job.event("U2", "1", 702, 0, 4);
            job.event("U3", "1", 702, 1, 3);
            job.event("U1", "1", 792, 0, 5);
            job.event("U2", "1", 792, 0, 6);
            job.event("U3", "1", 752, 1, 4);
            job.checkpoint(10);
            job.event("U3", "1", 792, 1, 5);
            job.checkpoint(11);
            assertEquals(List.of(11L, 11L), COLLECTED_ACKS.stream().filter(FeatureLoadAckRequestDto::isCatchupCompleted)
                    .map(FeatureLoadAckRequestDto::getCheckpointId).toList());
        } finally {
            server.stop(0);
        }
    }

    private HotWindowPlan failingFilterPlan() {
        var plan = singleHotFeature();
        var meta = plan.active().getFeatures().get(0);
        meta.setGroovyScript(meta.getGroovyScript().replace("'fin_ledger'.equalsIgnoreCase(row.getTableName())", """
                if (row.getDecimalOrDefault('amount', BigDecimal.ZERO) < 0) {
                    throw new IllegalArgumentException('negative amount')
                }
                return true
                """));
        return plan;
    }

    private static RoutedFeatureEvent epochOneRow(FeatureMetadataDto meta, String amount, long offset) {
        var row = routed(12, stampedEvent(10, "fin_ledger", "U1", amount, 606 * MINUTE, "orders", 0, offset));
        row.setActivationEpoch(1);
        row.setDefinitionDigest(FeatureDefinitionFingerprint.of(meta));
        return row;
    }

    private static void advancePartitions(
            KeyedBroadcastOperatorTestHarness<String, RoutedFeatureEvent, ControlBroadcastEvent, FeatureOutputRecord> h,
            long epoch, long minute) throws Exception {
        for (int p = 0; p < 2; p++) {
            var marker = progressFor(0, 12, stampedEvent(10, "fin_ledger", "U2", "0", minute * MINUTE, "orders", p, minute));
            marker.setActivationEpoch(epoch);
            h.processElement(marker, minute);
            h.processElement(routed(-1, BdpKafkaRecordDeserializationSchema.position("orders", p, minute)), minute);
        }
    }

    private static void assertOnlyScriptFailures(int count) {
        assertEquals(count, COLLECTED_ACKS.size());
        for (var ack : COLLECTED_ACKS) {
            assertEquals(12L, ack.getFeatureId());
            assertEquals("FAILED", ack.getAckStatus());
            assertEquals("FAILED", ack.getLifecycleStage());
            assertFalse(ack.isCatchupCompleted());
            assertNull(ack.getCheckpointId());
            assertNull(ack.getCoveredEventTimeMs());
        }
    }

    @Test
    void quarantinedCircuitFailureSurvivesRestoreUntilRepairedReplay(@TempDir Path dir) throws Exception {
        var plan = failingFilterPlan();
        var active = plan.active();
        var meta = active.getFeatures().get(0);
        var response = new AtomicReference<>(active);
        var server = metadataServer(plan, response, new ArrayList<>(), dir);
        var options = plan.options();
        var config = options.getControlPlaneClientConfig();
        var loader = BaselineLoader.empty();
        try (var fanout = fanoutHarness(options, null, 1, 0)) {
            var poller = new HttpMetadataPoller(config);
            OperatorSubtaskState saved;
            try (var h = computeHarness(options, loader, null, 1, 0)) {
                for (var control : poller.pollOnce()) {
                    fanout.processBroadcastElement(control, 0);
                    h.processBroadcastElement(control, 0);
                }
                fanout.processElement(stampedEvent(10, "fin_ledger", "U1", "100", 605 * MINUTE, "orders", 0, 0), 0);
                // Keep buffered history on both partitions for the subsequent replay receipts.
                fanout.processElement(stampedEvent(10, "fin_ledger", "U2", "0", 605 * MINUTE, "orders", 1, 0), 0);
                for (var row : fanout.extractOutputValues()) h.processElement(row, 0);
                fanout.getOutput().clear();
                assertUserSum(h.extractOutputValues(), 605, 100);
                saved = h.snapshot(1, 1);
            }
            response.set(withoutFeatures(active));
            COLLECTED_ACKS.clear();
            try (var h = computeHarness(options, loader, saved, 1, 0)) {
                // C1–C2. Trip in filter, then send the legitimate 5 through the same route.
                for (int offset = 1; offset <= 4; offset++) {
                    String amount = offset == 4 ? "5" : "-1";
                    fanout.processElement(stampedEvent(10, "fin_ledger", "U1", amount, 606 * MINUTE, "orders", 0, offset), 1);
                    for (var row : fanout.extractOutputValues()) h.processElement(row, 1);
                    fanout.getOutput().clear();
                }
                saved = h.snapshot(2, 2);
                var gate = gateOf(h);
                assertEquals(gate.getActiveSignatureByFeature(), gate.getCircuitBrokenSignatureByFeature());
                assertTrue(gate.getCircuitBrokenSignatureByFeature().containsKey(12L));
                assertArrayEquals(new long[]{12L}, gate.getUnconfirmedRestoredFeatures());
                assertEquals(0, gate.getHeldQuarantinedOutputs().length);
                h.notifyOfCompletedCheckpoint(2);
                assertTrue(h.extractOutputValues().isEmpty());
                assertTrue(COLLECTED_ACKS.isEmpty());
            }
            try (var h = computeHarness(options, loader, saved, 1, 0)) {
                // C3. A fresh script manager cannot clear the checkpointed failure.
                h.processElement(epochOneRow(meta, "0", 5), 3);
                assertTrue(COLLECTED_ACKS.isEmpty());
                response.set(active);
                var controls = new ArrayList<ControlBroadcastEvent>();
                pollAndCheckpoint(HttpMetadataPollingSource.continuous(config, 100L),
                        new HttpMetadataPollingSource.SinglePollerSplit("poller", poller.snapshotState()), controls);
                assertEquals(ControlBroadcastEvent.EventType.FEATURE_RECONCILE, controls.get(1).getEventType());
                assertEquals(Set.of(12L), controls.get(1).getActiveFeatureIds());
                for (var control : controls) h.processBroadcastElement(control, 3);
                assertOnlyScriptFailures(1);
                // C4. Even a full joint window cannot certify this generation.
                advancePartitions(h, 1, 610);
                advancePartitions(h, 1, 660);
                h.snapshot(8, 8);
                h.notifyOfCompletedCheckpoint(8);
                advancePartitions(h, 1, 700);
                saved = h.snapshot(9, 9);
                assertEquals("[]", gateOf(h).getFeatureCheckpoints());
                h.notifyOfCompletedCheckpoint(9);
                assertTrue(h.extractOutputValues().isEmpty());
                assertOnlyScriptFailures(1);
            }
            try (var h = computeHarness(options, loader, saved, 1, 0)) {
                h.processElement(epochOneRow(meta, "0", 6), 9);
                assertTrue(h.extractOutputValues().isEmpty());
                assertOnlyScriptFailures(2);

                // Repair the filter and replay the actual Fanout history into clean epoch-2 buckets.
                var repaired = MAPPER.convertValue(active, FlinkMetadataSnapshotDto.class);
                repaired.getFeatures().get(0).setGroovyScript(meta.getGroovyScript()
                        .replace("throw new IllegalArgumentException('negative amount')", "return false"));
                response.set(repaired);
                var upsert = poller.pollOnce().get(0);
                assertEquals(2L, upsert.getActivationEpoch());
                h.processBroadcastElement(upsert, 10);
                fanout.processBroadcastElement(upsert, 10);
                for (var row : fanout.extractOutputValues()) {
                    assertEquals(2L, row.getActivationEpoch());
                    h.processElement(row, 10);
                }
                assertUserSum(h.extractOutputValues(), 606, 105);
                advancePartitions(h, 2, 701);
                advancePartitions(h, 2, 791);
                h.snapshot(10, 10);
                assertTrue(gateOf(h).getCircuitBrokenSignatureByFeature().isEmpty());
                h.notifyOfCompletedCheckpoint(10);
                assertOnline(0, 10);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void oneOwnersCircuitTripRevokesInFlightProofAndSurvivesRescaling(@TempDir Path dir) throws Exception {
        var plan = failingFilterPlan();
        var active = plan.active();
        var meta = active.getFeatures().get(0);
        var response = new AtomicReference<>(active);
        var server = metadataServer(plan, response, new ArrayList<>(), dir);
        var options = plan.options();
        var loader = BaselineLoader.empty();
        try {
            var split = new OperatorSubtaskState[2];
            var bad = epochOneRow(meta, "-1", 1);
            for (int i = 0; i < 2; i++) {
                try (var h = computeHarness(options, loader, null, 2, i)) {
                    h.processBroadcastElement(ControlBroadcastEvent.featureUpsert(1, 1, meta), 1);
                    if (assignedTo(bad, i)) {
                        advancePartitions(h, 1, 610);
                        advancePartitions(h, 1, 700);
                        h.snapshot(1, 1);
                        assertNotEquals("[]", gateOf(h).getFeatureCheckpoints());
                        COLLECTED_ACKS.clear();
                        for (int n = 1; n <= 3; n++) h.processElement(epochOneRow(meta, "-1", n), 2);
                        assertOnlyScriptFailures(1);
                        h.notifyOfCompletedCheckpoint(1);
                        assertOnlyScriptFailures(1);
                    }
                    split[i] = h.snapshot(2, 2);
                    assertEquals(assignedTo(bad, i), gateOf(h).getCircuitBrokenSignatureByFeature().containsKey(12L));
                }
            }

            COLLECTED_ACKS.clear();
            response.set(withoutFeatures(active));
            var merged = AbstractStreamOperatorTestHarness.repackageState(split);
            var state = AbstractStreamOperatorTestHarness.repartitionOperatorState(merged, 128, 2, 1, 0);
            try (var h = computeHarness(options, loader, state, 1, 0)) {
                state = h.snapshot(3, 3);
                assertTrue(gateOf(h).getCircuitBrokenSignatureByFeature().containsKey(12L));
                assertTrue(COLLECTED_ACKS.isEmpty());
            }
            response.set(active);
            for (int i = 0; i < 2; i++) {
                var restored = AbstractStreamOperatorTestHarness.repartitionOperatorState(state, 128, 1, 2, i);
                try (var h = computeHarness(options, loader, restored, 2, i)) {
                    assertOnlyScriptFailures(i);
                    h.processBroadcastElement(ControlBroadcastEvent.featureReconcile(2, 2, Set.of(12L)), 4);
                    assertOnlyScriptFailures(i + 1);
                    assertEquals(i, COLLECTED_ACKS.get(i).getSubtaskIndex());
                }
            }
        } finally {
            server.stop(0);
        }
    }

    private enum FailureControl { RECONCILE, SAME_UPSERT, REMOVE, EMPTY_RECONCILE }

    @ParameterizedTest(name = "R13 C5, FIFO control = {0}")
    @org.junit.jupiter.params.provider.EnumSource(FailureControl.class)
    void circuitTripRevokesOnlineNineBeforeConfirmation(FailureControl resolution, @TempDir Path dir) throws Exception {
        var plan = failingFilterPlan();
        var meta = plan.active().getFeatures().get(0);
        var response = new AtomicReference<>(plan.active());
        var server = metadataServer(plan, response, new ArrayList<>(), dir);
        var upsert = ControlBroadcastEvent.featureUpsert(1, 1, meta);
        try {
            OperatorSubtaskState saved;
            try (var h = computeHarness(plan.options(), BaselineLoader.empty(), null, 1, 0)) {
                h.processBroadcastElement(upsert, 1);
                advancePartitions(h, 1, 610);
                advancePartitions(h, 1, 700);
                saved = h.snapshot(9, 9);
                h.notifyOfCompletedCheckpoint(9);
                assertOnline(0, 9);
            }
            response.set(withoutFeatures(plan.active()));
            COLLECTED_ACKS.clear();
            try (var h = computeHarness(plan.options(), BaselineLoader.empty(), saved, 1, 0)) {
                h.processElement(epochOneRow(meta, "5", 0), 1);
                for (int i = 1; i <= 3; i++) h.processElement(epochOneRow(meta, "-1", i), 1);
                assertTrue(COLLECTED_ACKS.isEmpty());
                var control = switch (resolution) {
                    case RECONCILE -> ControlBroadcastEvent.featureReconcile(2, 2, Set.of(12L));
                    case SAME_UPSERT -> upsert;
                    case REMOVE -> ControlBroadcastEvent.featureRemove(2, 2, 12L);
                    case EMPTY_RECONCILE -> ControlBroadcastEvent.featureReconcile(2, 2, Set.of());
                };
                h.processBroadcastElement(control, 2);
                boolean deleted = resolution == FailureControl.REMOVE || resolution == FailureControl.EMPTY_RECONCILE;
                assertOnlyScriptFailures(deleted ? 0 : 1);
                assertTrue(h.extractOutputValues().isEmpty());
                h.snapshot(10, 10);
                assertEquals("[]", gateOf(h).getFeatureCheckpoints());
                assertEquals(deleted, gateOf(h).getCircuitBrokenSignatureByFeature().isEmpty());
                h.notifyOfCompletedCheckpoint(10);
                assertOnlyScriptFailures(deleted ? 0 : 1);
            }
        } finally {
            server.stop(0);
        }
    }

    private void restoreOnlineNineQuarantined(HotWindowJob job, FlinkMetadataSnapshotDto active,
                                              FlinkMetadataSnapshotDto absent,
                                              AtomicReference<FlinkMetadataSnapshotDto> response) throws Exception {
        job.startWithHundred(active);
        job.expectedEpoch = 1;
        job.event("U2", "1", 610, 0, 1);
        job.event("U2", "1", 700, 0, 2);
        job.event("U3", "1", 610, 1, 0);
        job.event("U3", "1", 660, 1, 1);
        job.checkpoint(8);
        job.event("U3", "7", 700, 1, 2);
        job.beforeOpen = fanout -> {
            if (fanout && !COLLECTED_ACKS.isEmpty()) {
                assertOnline(1, 9);
                COLLECTED_ACKS.clear();
            }
            response.set(fanout ? active : absent);
        };
        job.checkpointAndRestore(9, absent);
        job.beforeOpen = null;
    }

    @ParameterizedTest(name = "R13 D1–D5, explicit remove = {0}, HTTP absent at CP10 restore = {1}")
    @org.junit.jupiter.params.provider.CsvSource({"false,false", "false,true", "true,false", "true,true"})
    void laggingRetirementPreservesDataAheadAcrossRestore(boolean explicit, boolean missing, @TempDir Path dir)
            throws Exception {
        var plan = singleHotFeature();
        var active = plan.active();
        var absent = withoutFeatures(active);
        var response = new AtomicReference<>(active);
        var server = metadataServer(plan, response, new ArrayList<>(), dir);
        try (var job = new HotWindowJob(plan.options())) {
            restoreOnlineNineQuarantined(job, active, absent, response);
            job.event("U1", "5", 701, 0, 3);
            assertTrue(job.drain().isEmpty());
            assertTrue(COLLECTED_ACKS.isEmpty());

            // A v1 cursor reconciles an empty set. A v2 cursor knows which epoch to remove.
            var poller = new HttpMetadataPoller(plan.options().getControlPlaneClientConfig());
            if (explicit) poller.diffSnapshot(active);
            poller.restoreState(explicit ? poller.snapshotState() : null, false);
            var removal = poller.pollOnce();
            var retire = removal.get(1);
            assertEquals(explicit ? ControlBroadcastEvent.EventType.FEATURE_REMOVE
                    : ControlBroadcastEvent.EventType.FEATURE_RECONCILE, retire.getEventType());
            assertEquals(explicit ? 1L : 0L, retire.getActivationEpoch());
            assertTrue(job.fanoutControl(removal, 0).isEmpty());
            job.control(removal.subList(0, 1));
            response.set(active);
            var readd = poller.pollOnce();
            assertEquals(ControlBroadcastEvent.EventType.FEATURE_UPSERT, readd.get(0).getEventType());
            job.expectedEpoch = 2;
            job.deliver(job.fanoutControl(readd, 4));
            assertUserSum(job.drain(), 701, 5);

            // D1. Checkpoint Fanout and both Compute inputs before the lagging controls arrive.
            job.beforeOpen = fanout -> response.set(fanout || !missing ? active : absent);
            job.restore(10, missing ? absent : active);
            job.beforeOpen = null;
            for (var h : job.subtasks) {
                var gate = gateOf(h);
                assertEquals(2L, gate.getLastActivationEpochByFeature().get(12L));
                assertEquals(1L, gate.getBroadcastEpochByFeature().get(12L));
            }
            response.set(active);
            COLLECTED_ACKS.clear();
            // D2/D5. A zero probe leaves a real result in quarantine until poll two.
            job.event("U1", "0", 701, 0, 4);
            if (missing) assertTrue(job.drain().isEmpty());
            else assertUserSum(job.drain(), 701, 5);
            job.control(List.of(retire));
            assertTrue(job.drain().isEmpty());
            assertTrue(COLLECTED_ACKS.isEmpty());

            // D3. Only the matching UPSERT can release the held result. Repetition is inert.
            job.control(readd);
            job.control(readd);
            var released = job.drain();
            assertEquals(missing ? 1 : 0, released.size());
            if (missing) assertUserSum(released, 701, 5);
            assertEquals(missing ? 2 : 0, COLLECTED_ACKS.size());
            assertTrue(COLLECTED_ACKS.stream().allMatch(ack -> "WARMING_UP".equals(ack.getLifecycleStage())
                    && !ack.isCatchupCompleted() && ack.getCheckpointId() == null));

            // D4. Assert Fanout's epoch on every row and both Compute cursors at CP11.
            job.event("U1", "1", 702, 0, 5);
            assertUserSum(job.drain(), 702, 6);
            job.event("U2", "1", 702, 0, 6);
            job.event("U3", "1", 702, 1, 3);
            job.event("U1", "1", 792, 0, 7);
            job.event("U2", "1", 792, 0, 8);
            job.event("U3", "1", 792, 1, 4);
            job.checkpoint(11);

            // Once broadcast has caught up, a genuine retirement must end epoch two.
            var delete = explicit ? ControlBroadcastEvent.featureRemove(4, 4, 12L)
                    : ControlBroadcastEvent.featureReconcile(4, 4, Set.of());
            if (explicit) delete.setActivationEpoch(2);
            job.broadcast(List.of(delete), 0);
            for (var h : job.subtasks) {
                h.snapshot(12, 12);
                assertEquals(2L, gateOf(h).getBroadcastEpochByFeature().get(12L));
                assertFalse(gateOf(h).getActiveSignatureByFeature().containsKey(12L));
                assertEquals("[]", gateOf(h).getFeatureCheckpoints());
            }
        } finally {
            server.stop(0);
        }
    }

    private enum QuarantineControl { SAME_UPSERT, REPLACEMENT, REMOVE }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(QuarantineControl.class)
    void orderedControlResolvesHeldResultsBeforeReconcile(QuarantineControl resolution, @TempDir Path dir)
            throws Exception {
        var plan = singleHotFeature();
        var active = plan.active();
        var absent = withoutFeatures(active);
        var response = new AtomicReference<>(active);
        var server = metadataServer(plan, response, new ArrayList<>(), dir);
        try (var job = new HotWindowJob(plan.options())) {
            job.startWithHundred(active);
            job.beforeOpen = fanout -> response.set(fanout ? active : absent);
            COLLECTED_ACKS.clear();
            job.restore(1, absent);
            job.beforeOpen = null;
            job.expectedEpoch = 1;
            job.event("U1", "5", 606, 0, 1);
            assertTrue(job.drain().isEmpty());
            assertTrue(COLLECTED_ACKS.isEmpty());

            var poller = new HttpMetadataPoller(plan.options().getControlPlaneClientConfig());
            if (resolution == QuarantineControl.REMOVE) {
                poller.diffSnapshot(active);
                poller.restoreState(poller.snapshotState(), true);
            } else {
                poller.restoreState(null, true); // A v1 cursor re-announces even an unchanged definition.
                var next = MAPPER.convertValue(active, FlinkMetadataSnapshotDto.class);
                var meta = next.getFeatures().get(0);
                if (resolution == QuarantineControl.REPLACEMENT)
                    meta.setGroovyScript(meta.getGroovyScript() + "\n// replaced while down");
                response.set(next);
            }
            var batch = poller.pollOnce();
            assertEquals(resolution == QuarantineControl.REMOVE ? ControlBroadcastEvent.EventType.FEATURE_REMOVE
                    : ControlBroadcastEvent.EventType.FEATURE_UPSERT, batch.get(1).getEventType());
            assertEquals(ControlBroadcastEvent.EventType.FEATURE_RECONCILE, batch.get(2).getEventType());
            var changes = batch.subList(0, 2);
            job.control(changes);
            var released = job.drain();
            if (resolution == QuarantineControl.SAME_UPSERT) {
                assertEquals(1, released.size());
                assertUserSum(released, 606, 105);
            } else {
                assertTrue(released.isEmpty());
            }
            boolean changed = resolution == QuarantineControl.REPLACEMENT;
            if (changed) job.expectedEpoch = 2;
            job.deliver(job.fanoutControl(changes, changed ? 2 : 0));
            job.broadcast(batch.subList(2, 3), 0);
            var replay = job.drain();
            assertEquals(changed ? 2 : 0, replay.size());
            if (changed) {
                assertUserSum(replay, 605, 100);
                assertUserSum(replay, 606, 105);
            }
            assertEquals(resolution == QuarantineControl.REMOVE ? 0 : 2, COLLECTED_ACKS.size());
            for (var h : job.subtasks) {
                h.snapshot(3, 3);
                var gate = gateOf(h);
                assertEquals(0, gate.getHeldQuarantinedOutputs().length);
                assertEquals(0, gate.getUnconfirmedRestoredFeatures().length);
                assertEquals(job.expectedEpoch, gate.getLastActivationEpochByFeature().get(12L));
                assertEquals(resolution != QuarantineControl.REMOVE, gate.getActiveSignatureByFeature().containsKey(12L));
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void heldResultsFollowKeyGroupsThroughScaleOutAndScaleIn(@TempDir Path dir) throws Exception {
        var plan = singleHotFeature();
        var active = plan.active();
        var meta = active.getFeatures().get(0);
        var response = new AtomicReference<>(active);
        var server = metadataServer(plan, response, new ArrayList<>(), dir);
        try {
            var loader = BaselineLoader.inMemory(Map.of());
            var options = plan.options();
            OperatorSubtaskState saved;
            try (var h = computeHarness(options, loader, null, 1, 0)) {
                h.processBroadcastElement(ControlBroadcastEvent.featureUpsert(1, 1, meta), 1);
                saved = h.snapshot(1, 1);
            }
            COLLECTED_ACKS.clear();
            response.set(withoutFeatures(active));
            var keys = new String[2];
            for (int i = 1; keys[0] == null || keys[1] == null; i++) {
                String key = "user_id=U" + i;
                keys[KeyGroupRangeAssignment.assignKeyToParallelOperator("12@" + key, 128, 2)] = key;
            }
            try (var h = computeHarness(options, loader, saved, 1, 0)) {
                for (int p = 0; p < 2; p++) {
                    String user = keys[p].substring("user_id=".length());
                    long offset = 0;
                    for (String amount : List.of("5", "0", "2")) {
                        var event = stampedEvent(10, "fin_ledger", user, amount, 606 * MINUTE, "orders", p, offset++);
                        var row = new RoutedFeatureEvent(12, "sum", 1, "12@" + keys[p], keys[p], Map.of("user_id", user), event);
                        row.setActivationEpoch(1);
                        row.setDefinitionDigest(FeatureDefinitionFingerprint.of(meta));
                        h.processElement(row, 2);
                    }
                    var end = progressFor(0, 12, stampedEvent(10, "fin_ledger", user, "0", 696 * MINUTE, "orders", p, offset));
                    end.setActivationEpoch(1);
                    end.setDefinitionDigest(FeatureDefinitionFingerprint.of(meta));
                    h.processElement(end, 2);
                    h.processElement(routed(-1, BdpKafkaRecordDeserializationSchema.position("orders", p, 4)), 2);
                }
                saved = h.snapshot(2, 2);
                assertEquals(6, gateOf(h).getHeldQuarantinedOutputs().length);
                assertEquals("[]", gateOf(h).getFeatureCheckpoints(), "full coverage alone must not admit CP2");
                h.notifyOfCompletedCheckpoint(2);
                assertTrue(h.extractOutputValues().isEmpty());
                assertTrue(COLLECTED_ACKS.isEmpty());
            }
            response.set(active); // A matching HTTP response on restore cannot release the checkpointed queue.
            var split = new OperatorSubtaskState[2];
            for (int i = 0; i < 2; i++) {
                var state = AbstractStreamOperatorTestHarness.repartitionOperatorState(saved, 128, 1, 2, i);
                try (var h = computeHarness(options, loader, state, 2, i)) {
                    split[i] = h.snapshot(3, 3);
                    var held = gateOf(h).getHeldQuarantinedOutputs();
                    assertEquals(3, held.length);
                    for (var output : held) assertEquals(keys[i], output.getCompositeKey());
                    h.notifyOfCompletedCheckpoint(3);
                    assertTrue(h.extractOutputValues().isEmpty());
                    assertTrue(COLLECTED_ACKS.isEmpty());
                }
            }
            var merged = AbstractStreamOperatorTestHarness.repackageState(split);
            var state = AbstractStreamOperatorTestHarness.repartitionOperatorState(merged, 128, 2, 1, 0);
            try (var h = computeHarness(options, loader, state, 1, 0)) {
                assertTrue(COLLECTED_ACKS.isEmpty());
                var confirm = ControlBroadcastEvent.featureReconcile(2, 2, Set.of(12L));
                h.processBroadcastElement(confirm, 4);
                h.processBroadcastElement(confirm, 4);
                var flushed = h.extractOutputValues();
                assertEquals(6, flushed.size());
                for (String key : keys)
                    assertEquals(List.of(5, 5, 7), flushed.stream().filter(row -> key.equals(row.getCompositeKey()))
                            .map(row -> row.getFinalVal().intValueExact()).toList());
                assertEquals(1, COLLECTED_ACKS.size());
                assertEquals("WARMING_UP", COLLECTED_ACKS.get(0).getLifecycleStage());
                for (int p = 0; p < 2; p++)
                    h.processElement(routed(-1, BdpKafkaRecordDeserializationSchema.position("orders", p, 4)), 4);
                h.snapshot(4, 4);
                assertEquals(0, gateOf(h).getHeldQuarantinedOutputs().length);
                h.notifyOfCompletedCheckpoint(4);
                assertOnline(0, 4);
            }
        } finally {
            server.stop(0);
        }
    }

    private enum RecoveryCase { COMPUTE_MISSING, FANOUT_MISSING, NEW_WHILE_DOWN, REMOVED_WHILE_DOWN }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(RecoveryCase.class)
    void recoveryHttpSnapshotsCannotChangeCheckpointedEpoch(RecoveryCase scenario, @TempDir Path dir) throws Exception {
        var plan = hotWindowPlan(681);
        var active = plan.active();
        active.setFeatures(List.of(active.getFeatures().get(1)));
        var absent = new FlinkMetadataSnapshotDto();
        absent.setCutoverTs(active.getCutoverTs());
        absent.setEndOffsetsAtLaunch(active.getEndOffsetsAtLaunch());
        var sink = new ResolvedStorageSpecDto();
        sink.setDatasourceId(1L);
        sink.setDatasourceType("DORIS");
        sink.setSecretConfig(Map.of("password", "never-in-split"));
        for (var snapshot : List.of(plan.initial(), active)) snapshot.setSinkDatasources(Map.of(1L, sink));
        if (scenario != RecoveryCase.REMOVED_WHILE_DOWN) absent.setSinkDatasources(Map.of(1L, sink));

        var response = new AtomicReference<>(plan.initial());
        var requests = new CopyOnWriteArrayList<FlinkMetadataSnapshotDto>();
        var server = metadataServer(plan, response, requests, dir);
        var config = plan.options().getControlPlaneClientConfig();
        try (var job = new HotWindowJob(plan.options())) {
            boolean addition = scenario == RecoveryCase.NEW_WHILE_DOWN;
            boolean removal = scenario == RecoveryCase.REMOVED_WHILE_DOWN;
            job.open(plan.initial(), null, null);
            job.event("U1", "100", 605, 0, 0);
            response.set(addition ? absent : active);
            var source = HttpMetadataPollingSource.bounded(config, 100L, 1);
            var serializer = source.getSplitSerializer();
            assertEquals(2, serializer.getVersion());
            var initialSplit = serializer.deserialize(1, "poller".getBytes(StandardCharsets.UTF_8));
            assertEquals("poller", initialSplit.splitId());
            var controls = new ArrayList<ControlBroadcastEvent>();
            var saved = pollAndCheckpoint(source, initialSplit, controls);
            job.broadcast(controls, addition ? 0 : 1);
            if (!addition) assertUserSum(job.drain(), 605, 100);
            else assertTrue(job.drain().stream().noneMatch(row -> row.getFeatureId() == 12));

            var fanoutSnapshot = scenario == RecoveryCase.COMPUTE_MISSING || addition ? active : absent;
            var computeSnapshot = scenario == RecoveryCase.FANOUT_MISSING ? active : absent;
            job.beforeOpen = fanout -> response.set(fanout ? fanoutSnapshot : computeSnapshot);
            requests.clear();
            job.restore(1, absent);
            assertEquals(List.of(fanoutSnapshot, computeSnapshot, fanoutSnapshot, computeSnapshot), requests);
            job.beforeOpen = null;
            assertTrue(job.drain().isEmpty());
            if (addition) assertTrue(COLLECTED_ACKS.isEmpty());

            controls.clear();
            if (removal) {
                response.set(absent);
                saved = pollAndCheckpoint(source, saved, controls);
                var remove = controls.stream().filter(e -> e.getEventType() == ControlBroadcastEvent.EventType.FEATURE_REMOVE)
                        .findFirst().orElseThrow();
                assertEquals(12L, remove.getRemovedId());
                assertEquals(1L, remove.getActivationEpoch());
                job.broadcast(controls, 0);
                for (var h : job.subtasks) assertNull(h.getBroadcastState(BroadcastStateDescriptors.FEATURE_META_STATE).get(12L));
                controls.clear();
            }
            response.set(active);
            // The first two cases deliberately re-announce an unchanged activation from a fresh poller.
            pollAndCheckpoint(source, removal || addition ? saved : initialSplit, controls);
            long epoch = removal ? 2L : 1L;
            var upsert = controls.stream().filter(e -> e.getEventType() == ControlBroadcastEvent.EventType.FEATURE_UPSERT)
                    .findFirst().orElseThrow();
            assertEquals(epoch, upsert.getActivationEpoch());
            job.expectedEpoch = epoch;
            job.broadcast(controls, addition || removal ? 1 : 0);
            if (addition || removal) assertUserSum(job.drain(), 605, 100);
            else assertTrue(job.drain().isEmpty());
            job.advanceToPartialWindow();
            assertUserSum(job.drain(), 661, 105);
            job.checkpoint(8);
            job.event("U3", "7", 700, 1, 4);
            assertTrue(job.drain().stream().anyMatch(row -> row.getFeatureId() == 12
                    && "user_id=U3".equals(row.getCompositeKey()) && row.getEventTimeMs() == 700 * MINUTE));
            job.checkpointAndRestore(9, active);
            job.event("U1", "0", 661, 1, 5);
            assertUserSum(job.drain(), 661, 105);
        } finally {
            server.stop(0);
        }
    }

    @SuppressWarnings("unchecked")
    private static HttpMetadataPollingSource.SinglePollerSplit pollAndCheckpoint(
            HttpMetadataPollingSource source, HttpMetadataPollingSource.SinglePollerSplit split,
            List<ControlBroadcastEvent> controls) throws Exception {
        ReaderOutput<ControlBroadcastEvent> output = (ReaderOutput<ControlBroadcastEvent>) Proxy.newProxyInstance(
                ReaderOutput.class.getClassLoader(), new Class<?>[]{ReaderOutput.class}, (proxy, method, args) -> {
                    if (method.getName().equals("collect")) controls.add((ControlBroadcastEvent) args[0]);
                    return null;
                });
        try (var reader = source.createReader(null)) {
            reader.addSplits(List.of(split));
            reader.pollNext(output);
            var serializer = source.getSplitSerializer();
            byte[] bytes = serializer.serialize(reader.snapshotState(1).get(0));
            assertSecretFreeBytes(bytes, "fixture-token", "never-in-split");
            return serializer.deserialize(serializer.getVersion(), bytes);
        }
    }

    private final class HotWindowJob implements AutoCloseable {
        private final DynamicFeatureComputeFunction.V2RuntimeOptions options;
        private final List<BroadcastOperatorTestHarness<UnifiedEvent, ControlBroadcastEvent, RoutedFeatureEvent>>
                fanouts = new ArrayList<>();
        private final List<KeyedBroadcastOperatorTestHarness<String, RoutedFeatureEvent, ControlBroadcastEvent,
                FeatureOutputRecord>> subtasks = new ArrayList<>();

        private java.util.function.Consumer<Boolean> beforeOpen;
        private long expectedEpoch;

        HotWindowJob(DynamicFeatureComputeFunction.V2RuntimeOptions options) {
            this.options = options;
        }

        void startWithHundred(FlinkMetadataSnapshotDto active) throws Exception {
            open(active, null, null);
            broadcast(HttpMetadataPollerSnapshotHelper.newPoller().diffSnapshot(active), 0);
            event("U1", "100", 605, 0, 0);
            assertUserSum(drain(), 605, 100);
        }

        void quarantinedFive() throws Exception {
            var fanout = fanouts.get(0);
            fanout.processElement(stampedEvent(10, "fin_ledger", "U1", "5", 606 * MINUTE, "orders", 0, 1), 0);
            fanout.processElement(BdpKafkaRecordDeserializationSchema.position("orders", 1, 1), 0);
            var rows = fanout.extractOutputValues();
            assertEquals(List.of(-2L, -2L, -1L, -1L), rows.stream().map(RoutedFeatureEvent::getFeatureId).toList());
            deliver(rows);
            fanout.getOutput().clear();
            assertTrue(drain().isEmpty());
            assertTrue(COLLECTED_ACKS.isEmpty());
        }

        void rejectStaleAndCheckpoint(FlinkMetadataSnapshotDto active, long id) throws Exception {
            var stale = routed(12, stampedEvent(10, "fin_ledger", "U1", "5", 606 * MINUTE, "orders", 0, 1));
            stale.setActivationEpoch(1);
            stale.setDefinitionDigest(FeatureDefinitionFingerprint.of(active.getFeatures().get(0)));
            deliver(List.of(stale));
            assertTrue(drain().isEmpty());
            for (var h : subtasks) {
                h.snapshot(id, id);
                var gate = gateOf(h);
                assertArrayEquals(new long[]{12L}, gate.getUnconfirmedRestoredFeatures());
                assertEquals(1L, gate.getBroadcastEpochByFeature().get(12L));
                assertEquals(1L, gate.getLastActivationEpochByFeature().get(12L));
                assertTrue(gate.getActiveSignatureByFeature().containsKey(12L));
                assertEquals("[]", gate.getPendingAcks());
                h.notifyOfCompletedCheckpoint(id);
            }
            assertTrue(COLLECTED_ACKS.isEmpty());
        }

        void open(FlinkMetadataSnapshotDto snapshot, OperatorSubtaskState[] history, OperatorSubtaskState[] keyed)
                throws Exception {
            if (options.getControlPlaneClientConfig() == null)
                TransientRuntimeCredentialManager.getInstance().seedSnapshotForTesting(options.getAttemptId(), snapshot);
            for (int i = 0; i < 2; i++) {
                if (beforeOpen != null) beforeOpen.accept(true);
                fanouts.add(fanoutHarness(options, history == null ? null : history[i], 2, i));
                if (beforeOpen != null) beforeOpen.accept(false);
                subtasks.add(computeHarness(options, BaselineLoader.inMemory(Map.of()), keyed == null ? null : keyed[i], 2, i));
            }
        }

        void restore(long id, FlinkMetadataSnapshotDto snapshot) throws Exception {
            var history = new OperatorSubtaskState[2];
            var keyed = new OperatorSubtaskState[2];
            for (int i = 0; i < 2; i++) {
                history[i] = fanouts.get(i).snapshot(id, id);
                keyed[i] = subtasks.get(i).snapshot(id, id);
                subtasks.get(i).notifyOfCompletedCheckpoint(id);
                if (id == 7) assertWarming(i, id);
            }
            close();
            open(snapshot, history, keyed);
        }

        void checkpoint(long id) throws Exception {
            checkpointAndRestore(id, null);
        }

        void checkpointAndRestore(long id, FlinkMetadataSnapshotDto restoreSnapshot) throws Exception {
            var history = new OperatorSubtaskState[2];
            var keyed = new OperatorSubtaskState[2];
            for (int i = 0; i < 2; i++) {
                if (restoreSnapshot != null) history[i] = fanouts.get(i).snapshot(id, id);
                var h = subtasks.get(i);
                keyed[i] = h.snapshot(id, id);
                if (expectedEpoch > 0) {
                    assertEquals(expectedEpoch, gateOf(h).getLastActivationEpochByFeature().get(12L));
                    assertEquals(expectedEpoch, gateOf(h).getBroadcastEpochByFeature().get(12L));
                }
            }
            assertTrue(COLLECTED_ACKS.stream().noneMatch(a -> a.isCatchupCompleted() || "ONLINE".equals(a.getLifecycleStage())));
            for (int i = 0; i < 2; i++) {
                subtasks.get(i).notifyOfCompletedCheckpoint(id);
                if (id == 8 || id == 10) assertWarming(i, id);
                else assertOnline(i, id);
            }
            if (restoreSnapshot != null) {
                close();
                open(restoreSnapshot, history, keyed);
            }
        }

        void broadcast(List<ControlBroadcastEvent> controls, int expectedReplays) throws Exception {
            control(controls);
            deliver(fanoutControl(controls, expectedReplays));
        }

        void control(List<ControlBroadcastEvent> controls) throws Exception {
            assertFalse(controls.isEmpty());
            for (var control : controls)
                for (var h : subtasks) h.processBroadcastElement(control, 0);
        }

        List<RoutedFeatureEvent> fanoutControl(List<ControlBroadcastEvent> controls, int expectedReplays) throws Exception {
            var rows = new ArrayList<RoutedFeatureEvent>();
            for (var fanout : fanouts) {
                for (var control : controls) fanout.processBroadcastElement(control, 0);
                rows.addAll(fanout.extractOutputValues());
                fanout.getOutput().clear();
            }
            assertEquals(expectedReplays, rows.stream().filter(RoutedFeatureEvent::isReplayedFromFanoutBuffer).count());
            return rows;
        }

        void verifyIdleUserAfterRebuild(FlinkMetadataSnapshotDto active) throws Exception {
            var replay = drain();
            assertEquals(2, replay.size());
            assertUserSum(replay, 605, 100);
            assertUserSum(replay, 606, 105);
            verifyIdleUserThroughCheckpointNine(active);
        }

        void verifyIdleUserThroughCheckpointNine(FlinkMetadataSnapshotDto active) throws Exception {
            event("U2", "1", 610, 0, 2);
            event("U2", "1", 700, 0, 3);
            event("U3", "1", 610, 1, 0);
            event("U3", "1", 660, 1, 1);
            checkpoint(8);
            event("U3", "7", 700, 1, 2);
            assertTrue(drain().stream().noneMatch(row -> "user_id=U1".equals(row.getCompositeKey())));
            checkpointAndRestore(9, active);
            event("U1", "0", 606, 0, 4);
            assertUserSum(drain(), 606, 105);
        }

        void advanceToPartialWindow() throws Exception {
            event("U2", "1", 610, 0, 1);
            event("U2", "1", 700, 0, 2);
            event("U3", "1", 610, 1, 0);
            event("U3", "1", 660, 1, 1);
            event("U1", "5", 661, 1, 2);
        }

        void event(String user, String amount, long minute, int partition, long offset) throws Exception {
            var fanout = fanouts.get(partition);
            fanout.processElement(stampedEvent(10, "fin_ledger", user, amount, minute * MINUTE, "orders", partition, offset), 0);
            deliver(fanout.extractOutputValues());
            fanout.getOutput().clear();
        }

        void deliver(List<RoutedFeatureEvent> rows) throws Exception {
            for (var row : rows) {
                if (expectedEpoch > 0 && row.getFeatureId() == 12) assertEquals(expectedEpoch, row.getActivationEpoch());
                subtasks.get(assignedTo(row, 0) ? 0 : 1).processElement(row, 0);
            }
        }

        List<FeatureOutputRecord> drain() {
            var outputs = new ArrayList<FeatureOutputRecord>();
            for (var h : subtasks) {
                outputs.addAll(h.extractOutputValues());
                h.getOutput().clear();
            }
            return outputs;
        }

        @Override
        public void close() throws Exception {
            for (var h : subtasks) h.close();
            subtasks.clear();
            for (var fanout : fanouts) fanout.close();
            fanouts.clear();
        }
    }

    private enum HistorySource { COMPLETE, LATE_ATTACH, EVICTED, PROGRESS_ONLY }

    private void runJointCoverage(boolean idle, HistorySource history) throws Exception {
        boolean gap = history != HistorySource.COMPLETE;
        var options = windowOptions(94, 15 * MINUTE, Map.of("orders:0", 1L, "orders:1", 1L));
        options.setFanoutMaxEventsPerPartition(1);
        var hot = buildGroovySumFeature(12, "sum", 10, "ROLLING", 3600, null, 1, "out", false);
        hot.setActivatedAfterBootstrap(true);
        var control = ControlBroadcastEvent.featureUpsert(1, 1, hot);
        var operator = new CoBroadcastWithNonKeyedOperator<>(DynamicDimensionFanoutFunction.forRuntime(options),
                List.of(BroadcastStateDescriptors.FEATURE_META_STATE, BroadcastStateDescriptors.DATASOURCE_META_STATE));
        OperatorSubtaskState retained;
        List<RoutedFeatureEvent> before;
        try (var source = new BroadcastOperatorTestHarness<>(operator, 128, 2, 0)) {
            source.open();
            if (history == HistorySource.EVICTED)
                source.processElement(stampedEvent(10, "fin_ledger", "U1", "100", 605 * MINUTE, "orders", 0, 0), 1);
            boolean missing = history == HistorySource.LATE_ATTACH || history == HistorySource.EVICTED;
            source.processElement(stampedEvent(10, "fin_ledger", missing ? "U2" : "U1", "100",
                    605 * MINUTE, "orders", 0, missing ? 50 : 0), 1);
            before = source.extractOutputValues();
            assertEquals(2, before.size());
            retained = source.snapshot(1, 1);
        }
        var restored = new CoBroadcastWithNonKeyedOperator<>(DynamicDimensionFanoutFunction.forRuntime(options),
                List.of(BroadcastStateDescriptors.FEATURE_META_STATE, BroadcastStateDescriptors.DATASOURCE_META_STATE));
        try (var source = new BroadcastOperatorTestHarness<>(restored, 128, 2, 0)) {
            source.initializeState(retained);
            source.open();
            source.processBroadcastElement(control, 2);
            source.processBroadcastElement(control, 2);
            assertEquals(1, source.extractOutputValues().stream()
                    .filter(RoutedFeatureEvent::isReplayedFromFanoutBuffer).count());
            if (history == HistorySource.PROGRESS_ONLY) source.getOutput().clear();
            // Two individually complete hours intersect only from 10:25 to 10:45.
            source.processElement(stampedEvent(10, "fin_ledger", "U2", "1", 610 * MINUTE, "orders", 0, gap ? 51 : 1), 3);
            source.processElement(stampedEvent(10, "fin_ledger", "U2", "1", 700 * MINUTE, "orders", 0, gap ? 52 : 2), 4);
            source.processElement(stampedEvent(10, "fin_ledger", "U3", "1", 570 * MINUTE, "orders", 1, 0), 5);
            source.processElement(stampedEvent(10, "fin_ledger", "U3", "1", 660 * MINUTE, "orders", 1, 1), 6);
            var misaligned = source.extractOutputValues();
            source.getOutput().clear();
            source.processElement(stampedEvent(10, "fin_ledger", "U1", "5", 661 * MINUTE, "orders", 1, 2), 7);
            var partial = source.extractOutputValues();
            source.getOutput().clear();
            source.processElement(stampedEvent(10, "fin_ledger", idle ? "U3" : "U1", "7", 700 * MINUTE, "orders", 1, 3), 8);
            var complete = source.extractOutputValues();

            var saved = new OperatorSubtaskState[2];
            var outputs = new ArrayList<FeatureOutputRecord>();
            for (int i = 0; i < 2; i++) {
                try (var h = computeHarness(options, BaselineLoader.inMemory(Map.of()), null, 2, i)) {
                    for (var row : before) if (assignedTo(row, i)) h.processElement(row, 1);
                    h.processBroadcastElement(control, 2);
                    for (var row : misaligned) if (assignedTo(row, i)) h.processElement(row, 6);
                    h.snapshot(6, 6);
                    h.notifyOfCompletedCheckpoint(6);
                    assertWarming(i, 6);
                    for (var row : partial) if (assignedTo(row, i)) h.processElement(row, 7);
                    outputs.addAll(h.extractOutputValues());
                    saved[i] = h.snapshot(7, 7);
                    h.notifyOfCompletedCheckpoint(7);
                    assertWarming(i, 7);
                }
            }
            assertUserSum(outputs, 661, gap ? 5 : 105);
            int owner = assignedTo(partial.stream().filter(r -> r.getCompositeKey() != null).findFirst().orElseThrow(), 0) ? 0 : 1;
            var metadata = new FlinkMetadataSnapshotDto();
            metadata.setFeatures(List.of(hot));
            TransientRuntimeCredentialManager.getInstance().seedSnapshotForTesting(options.getAttemptId(), metadata);
            try (var left = computeHarness(options, BaselineLoader.inMemory(Map.of()), saved[0], 2, 0);
                 var right = computeHarness(options, BaselineLoader.inMemory(Map.of()), saved[1], 2, 1)) {
                var subtasks = List.of(left, right);
                for (int i = 0; i < 2; i++) {
                    var h = subtasks.get(i);
                    h.notifyOfCompletedCheckpoint(7);
                    h.snapshot(8, 8);
                    h.notifyOfCompletedCheckpoint(8);
                    assertWarming(i, 8);
                    for (var row : complete) if (assignedTo(row, i)) h.processElement(row, 9);
                    outputs.addAll(h.extractOutputValues());
                    h.snapshot(9, 9);
                }
                assertTrue(COLLECTED_ACKS.stream().noneMatch(a -> a.isCatchupCompleted()
                        || "ONLINE".equals(a.getLifecycleStage())));
                for (int i = 0; i < 2; i++) {
                    subtasks.get(i).notifyOfCompletedCheckpoint(9);
                    if (gap && i == owner) {
                        assertWarming(i, 9);
                        continue;
                    }
                    var ack = COLLECTED_ACKS.get(COLLECTED_ACKS.size() - 1);
                    assertEquals(i, ack.getSubtaskIndex());
                    assertEquals("ONLINE", ack.getLifecycleStage());
                    assertTrue(ack.isCatchupCompleted());
                    assertEquals(9L, ack.getCheckpointId());
                    assertEquals(3_600_000L, ack.getCoveredEventTimeMs());
                }
                if (!idle) {
                    assertUserSum(outputs, 700, 12); // [10:41, 11:40] contains only 5 + 7.
                    return;
                }
                var last = outputs.stream().filter(r -> "user_id=U1".equals(r.getCompositeKey()))
                        .reduce((earlier, later) -> later).orElseThrow();
                assertEquals(661 * MINUTE, last.getEventTimeMs());
                assertEquals(0, BigDecimal.valueOf(gap ? 5 : 105).compareTo(last.getFinalVal()));
                if (gap) {
                    source.getOutput().clear();
                    source.processElement(stampedEvent(10, "fin_ledger", "U1", "7", 700 * MINUTE, "orders", 1, 4), 10);
                    var h = subtasks.get(owner);
                    for (var row : source.extractOutputValues()) if (assignedTo(row, owner)) h.processElement(row, 10);
                    assertUserSum(h.extractOutputValues(), 700, 12);
                    h.snapshot(10, 10);
                    h.notifyOfCompletedCheckpoint(10);
                    var ack = COLLECTED_ACKS.get(COLLECTED_ACKS.size() - 1);
                    assertEquals(owner, ack.getSubtaskIndex());
                    assertEquals(10L, ack.getCheckpointId());
                    assertEquals("ONLINE", ack.getLifecycleStage());
                    assertEquals(3_600_000L, ack.getCoveredEventTimeMs());
                }
            }
        }
    }

    private static boolean assignedTo(RoutedFeatureEvent row, int subtask) {
        return KeyGroupRangeAssignment.assignKeyToParallelOperator(row.getRoutingKey(), 128, 2) == subtask;
    }

    private static void assertUserSum(List<FeatureOutputRecord> outputs, long minute, long amount) {
        var matches = outputs.stream().filter(row -> row.getFeatureId() == 12
                && "user_id=U1".equals(row.getCompositeKey()) && row.getEventTimeMs() == minute * MINUTE).toList();
        assertEquals(1, matches.size());
        assertEquals(0, BigDecimal.valueOf(amount).compareTo(matches.get(0).getFinalVal()));
    }

    @Test
    void fullCoverageRequiresEverySubscribedPartitionAndKeepsFirstArrival() throws Exception {
        var options = windowOptions(91, 0, Map.of("orders:0", 1L, "orders:1", 1L, "other:0", 1L));
        var hot = buildGroovySumFeature(12, "two", 10, "ROLLING", 3600, null, 1, "out", false);
        hot.setActivatedAfterBootstrap(true);
        try (var h = computeHarness(options, BaselineLoader.inMemory(Map.of()), null, 1, 0)) {
            for (int p : List.of(0, 1))
                h.processElement(routed(-1, BdpKafkaRecordDeserializationSchema.position("orders", p, 1)), 1);
            h.processElement(routed(-1, BdpKafkaRecordDeserializationSchema.position("other", 0, 1)), 1);
            h.processBroadcastElement(ControlBroadcastEvent.featureUpsert(1, 1, hot), 2);
            for (long t : List.of(600L, 720L))
                h.processElement(routed(12, stampedEvent(10, "fin_ledger", "U1", "5", t * MINUTE, "orders", 0, t)), t);
            h.snapshot(1, 3);
            h.notifyOfCompletedCheckpoint(1);
            assertWarming(0, 1);
            long offset = 1;
            for (long t : List.of(600L, 560L, 620L))
                h.processElement(routed(12, stampedEvent(10, "fin_ledger", "U1", "5", t * MINUTE, "orders", 1, offset++)), t);
            h.snapshot(2, 4);
            h.notifyOfCompletedCheckpoint(2);
            assertWarming(0, 2);
            h.processElement(routed(12, stampedEvent(10, "fin_ledger", "U1", "5", 660 * MINUTE, "orders", 1, offset)), 5);
            h.snapshot(3, 5);
            h.notifyOfCompletedCheckpoint(3);
            var ack = COLLECTED_ACKS.get(COLLECTED_ACKS.size() - 1);
            assertEquals("ONLINE", ack.getLifecycleStage());
            assertEquals(3L, ack.getCheckpointId());
            assertEquals(60 * MINUTE, ack.getCoveredEventTimeMs());
        }
    }

    @Test
    void tumblingAndPeriodCompareExcludePartialBucketsOnDiscoveredPartitions() throws Exception {
        for (String type : List.of("TUMBLING", "PERIOD_COMPARE")) {
            COLLECTED_ACKS.clear();
            boolean period = type.equals("PERIOD_COMPARE");
            long bucket = (period ? 1440 : 60) * MINUTE;
            long lookback = period ? 2 * bucket : bucket;
            var options = windowOptions(period ? 92 : 93, MINUTE, Map.of("orders:0", 1L));
            var hot = buildGroovySumFeature(12, "two", 10, type, period ? 0 : 3600, null, 1, "out", false);
            if (period) hot.setMetricType("DOD");
            hot.setActivatedAfterBootstrap(true);
            try (var h = computeHarness(options, BaselineLoader.inMemory(Map.of()), null, 1, 0)) {
                h.processElement(routed(-1, BdpKafkaRecordDeserializationSchema.position("orders", 0, 1)), 1);
                // A partition discovered since launch must participate even without a launch offset.
                h.processElement(routed(-2, stampedEvent(10, "fin_ledger", "U1", "100",
                        bucket + MINUTE, "orders", 1, 0)), 2);
                h.processBroadcastElement(ControlBroadcastEvent.featureUpsert(1, 1, hot), 3);
                for (int partition : List.of(0, 1))
                    h.processElement(routed(12, stampedEvent(10, "fin_ledger", "U1", "5",
                            bucket, "orders", partition, 1)), 4);
                long boundary = 2 * bucket + lookback + MINUTE;
                h.processElement(routed(12, stampedEvent(10, "fin_ledger", "U1", "5",
                        boundary, "orders", 0, 2)), 5);
                h.processElement(routed(12, stampedEvent(10, "fin_ledger", "U1", "5",
                        boundary - 1, "orders", 1, 2)), 6);
                h.snapshot(1, 7);
                h.notifyOfCompletedCheckpoint(1);
                assertWarming(0, 1);
                h.processElement(routed(12, stampedEvent(10, "fin_ledger", "U1", "5",
                        boundary, "orders", 1, 3)), 8);
                h.snapshot(2, 9);
                h.notifyOfCompletedCheckpoint(2);
                var ack = COLLECTED_ACKS.get(COLLECTED_ACKS.size() - 1);
                assertEquals("ONLINE", ack.getLifecycleStage());
                assertEquals(lookback, ack.getCoveredEventTimeMs());
            }
        }
    }

    @Test
    void hotAddAndUpgradeNeedTheirOwnCompletedSnapshot() throws Exception {
        var f1 = buildGroovySumFeature(11, "one", 10, "ROLLING", 3600, null, 1, "out", false);
        var f2 = buildGroovySumFeature(12, "two", 10, "ROLLING", 3600, null, 1, "out", false);
        try (var harness = computeHarness(62, 10, List.of(f1), COLLECTED_ACKS::add, null)) {
            harness.processElement(routed(-1, BdpKafkaRecordDeserializationSchema.position("orders", 0, 10)), 1);
            harness.snapshot(1, 1);
            harness.notifyOfCompletedCheckpoint(1);
            assertEquals(1L, COLLECTED_ACKS.get(1).getCheckpointId());

            harness.processBroadcastElement(ControlBroadcastEvent.featureUpsert(1, 1, f2), 2);
            assertEquals("WARMING_UP", COLLECTED_ACKS.get(2).getLifecycleStage());
            assertNull(COLLECTED_ACKS.get(2).getCheckpointId());
            harness.snapshot(2, 2);
            var upgraded = buildGroovySumFeature(11, "one", 10, "ROLLING", 3600, null, 1, "out", false);
            upgraded.setVersion(2);
            harness.processBroadcastElement(ControlBroadcastEvent.featureUpsert(2, 2, upgraded), 3);
            harness.notifyOfCompletedCheckpoint(2);
            assertEquals(5, COLLECTED_ACKS.size());
            assertEquals("WARMING_UP", COLLECTED_ACKS.get(4).getLifecycleStage());
            assertFalse(COLLECTED_ACKS.get(4).isCatchupCompleted());
            var lifetime = buildGroovySumFeature(13, "life", 10, "LIFETIME", 0, 500L, 1, "out", true);
            harness.processBroadcastElement(ControlBroadcastEvent.featureUpsert(3, 3, lifetime), 4);
            for (long time : List.of(1_000L, 3_600_999L, 3_601_000L)) {
                for (long id : List.of(11L, 12L)) {
                    var row = routed(id, stampedEvent(10, "fin_ledger", "U1", "5", time, "orders", 0, 12));
                    if (id == 11) row.setFeatureVersion(2);
                    harness.processElement(row, time);
                }
                if (time == 3_600_999L) harness.snapshot(3, 3);
            }
            // Crossing the boundary after snapshot 3 cannot make that checkpoint eligible.
            harness.notifyOfCompletedCheckpoint(3);
            assertTrue(COLLECTED_ACKS.stream().skip(2).noneMatch(a -> "ONLINE".equals(a.getLifecycleStage())));
            harness.snapshot(4, 4);
            harness.notifyOfCompletedCheckpoint(4);
            var online = COLLECTED_ACKS.stream().filter(a -> Long.valueOf(4).equals(a.getCheckpointId())
                    && "ONLINE".equals(a.getLifecycleStage())).toList();
            assertEquals(2, online.size());
            assertTrue(online.stream().allMatch(a -> a.getCoveredEventTimeMs() == 3_600_000L));
            assertTrue(online.stream().anyMatch(a -> a.getFeatureId() == 11 && a.getFeatureVersion() == 2));
            assertTrue(COLLECTED_ACKS.stream().anyMatch(a -> a.getFeatureId() == 13
                    && "PENDING_LOAD".equals(a.getLifecycleStage())));
            assertTrue(COLLECTED_ACKS.stream().noneMatch(a -> a.getFeatureId() == 13 && a.isCatchupCompleted()));
        }
    }

    @Test
    void restoredCheckpointCannotProveAnAbsentVersionOrReactivatedFeature() throws Exception {
        var f1 = buildGroovySumFeature(11, "one", 10, "ROLLING", 3600, null, 1, "out", false);
        var f2 = buildGroovySumFeature(12, "two", 10, "ROLLING", 3600, null, 1, "out", false);
        OperatorSubtaskState saved;
        try (var h = computeHarness(63, 0, List.of(f1), COLLECTED_ACKS::add, null)) {
            h.processElement(routed(-1, BdpKafkaRecordDeserializationSchema.position("orders", 0, 0)), 1);
            saved = h.snapshot(1, 1);
        }
        COLLECTED_ACKS.clear();
        try (var h = computeHarness(63, 0, List.of(f1, f2), COLLECTED_ACKS::add, saved)) {
            assertEquals(1L, COLLECTED_ACKS.get(0).getCheckpointId());
            assertEquals("WARMING_UP", COLLECTED_ACKS.get(1).getLifecycleStage());
            h.snapshot(2, 2);
            h.processBroadcastElement(ControlBroadcastEvent.featureRemove(1, 1, 12L), 2);
            h.processBroadcastElement(ControlBroadcastEvent.featureUpsert(2, 2, f2), 3);
            h.notifyOfCompletedCheckpoint(2);
            assertEquals(3, COLLECTED_ACKS.size());
            assertFalse(COLLECTED_ACKS.get(2).isCatchupCompleted());
            h.snapshot(3, 3);
            h.notifyOfCompletedCheckpoint(3);
            assertEquals(3L, COLLECTED_ACKS.get(3).getCheckpointId());
        }
    }

    @Test
    void unsubscribedInitialAndPolledFeaturesCannotUseValidPartitionEvidence() throws Exception {
        var valid = buildGroovySumFeature(11, "one", 10, "ROLLING", 3600, null, 1, "out", false);
        var invalid = buildGroovySumFeature(12, "two", 20, "ROLLING", 3600, null, 1, "out", false);
        var missing = buildGroovySumFeature(13, "three", 10, "ROLLING", 3600, null, 1, "out", false);
        missing.setDatasourceId(null);
        try (var h = computeHarness(64, 10, List.of(valid, invalid, missing), COLLECTED_ACKS::add, null)) {
            h.processElement(routed(-1, BdpKafkaRecordDeserializationSchema.position("orders", 0, 10)), 1);
            h.snapshot(1, 1);
            var changed = buildGroovySumFeature(11, "one", 99, "ROLLING", 3600, null, 1, "out", false);
            h.processBroadcastElement(ControlBroadcastEvent.featureUpsert(1, 1, changed), 2);
            h.notifyOfCompletedCheckpoint(1);
            h.snapshot(2, 2);
            h.notifyOfCompletedCheckpoint(2);
            assertEquals(Set.of(11L, 12L, 13L), COLLECTED_ACKS.stream()
                    .filter(a -> "FAILED".equals(a.getAckStatus())).map(FeatureLoadAckRequestDto::getFeatureId)
                    .collect(Collectors.toSet()));
            assertTrue(COLLECTED_ACKS.stream().noneMatch(a -> a.isCatchupCompleted()
                    || a.getCheckpointId() != null || "ONLINE".equals(a.getLifecycleStage())));
        }
    }

    @Test
    void disappearedUserNeverInheritsPreviousBaselineOrDeltaOnEitherStore() throws Exception {
        var bytes = java.nio.charset.StandardCharsets.UTF_8;
        var cells = new java.util.ArrayList<org.apache.hadoop.hbase.Cell>();
        for (var item : Map.of("feature_version","1","cutoff_ts","1000","base_val","100").entrySet())
            cells.add(new org.apache.hadoop.hbase.KeyValue("one|user_id=U1".getBytes(bytes), "cf".getBytes(bytes),
                    item.getKey().getBytes(bytes), item.getValue().getBytes(bytes)));
        cells.sort(org.apache.hadoop.hbase.CellComparator.getInstance());
        var row = org.apache.hadoop.hbase.client.Result.create(cells);
        String url = "jdbc:h2:mem:stale" + System.nanoTime() + ";DB_CLOSE_DELAY=-1";
        try (var conn = DriverManager.getConnection(url,"sa",""); var st = conn.createStatement()) {
            st.execute("CREATE TABLE old_rows AS SELECT 'one' feature_code, 'user_id=U1' composite_key, "
                    + "100 base_val, 1 feature_version, 1000 cutoff_ts");
        }
        BaselineLoader doris = new com.bdp.flink.state.StorageBaselineLoader(null,0,null,url,"sa","");
        BaselineLoader hbase = (meta, key) -> com.bdp.flink.state.BaselineRow.fromHBase(meta, row, "cf");
        for (BaselineLoader loader : List.of(doris, hbase)) {
            var v1 = buildGroovySumFeature(11,"one",10,"LIFETIME",0,1000L,1,"old_rows",true);
            var v2 = buildGroovySumFeature(11,"one",10,"LIFETIME",0,900L,1,"old_rows",true);
            assertEquals(BigDecimal.ZERO,loader.loadBaseline(v2,"user_id=U1"));
            v2.setVersion(2);
            v2.setCutoffTs(1000L);
            assertEquals(BigDecimal.ZERO,loader.loadBaseline(v2,"user_id=U1"));
            v2.setCutoffTs(900L);
            try (var h = computeHarness(73,10,List.of(v1),COLLECTED_ACKS::add,null,loader)) {
                h.processElement(routed(11, stampedEvent(10,"fin_ledger","U1","7",1100,"orders",0,1)),1);
                assertEquals(107,h.extractOutputValues().get(0).getFinalVal().intValueExact());
                h.processBroadcastElement(ControlBroadcastEvent.featureUpsert(2,2,v2),2);
                var next = routed(11,stampedEvent(10,"fin_ledger","U1","5",950,"orders",0,2));
                next.setFeatureVersion(2);
                h.processElement(next,3);
                assertEquals(5,h.extractOutputValues().get(1).getFinalVal().intValueExact());
            }
        }
    }

    @Test
    void lifetimeRetainsBaseAndDeltaAfterYearsOfInactivityAndRestore() throws Exception {
        var f = buildGroovySumFeature(11, "one", 10, "LIFETIME", 0, null, 1, "out", true);
        var calls = new AtomicInteger();
        BaselineLoader loader = (meta, key) -> BigDecimal.valueOf(100L * calls.incrementAndGet());
        OperatorSubtaskState saved;
        try (var h = computeHarness(65, 10, List.of(f), COLLECTED_ACKS::add, null, loader)) {
            h.setStateTtlProcessingTime(0);
            h.processElement(routed(11, stampedEvent(10, "fin_ledger", "U1", "7", 1, "orders", 0, 0)), 1);
            saved = h.snapshot(1, 1);
        }
        try (var h = computeHarness(65, 10, List.of(f), COLLECTED_ACKS::add, saved, loader)) {
            h.setStateTtlProcessingTime(java.time.Duration.ofDays(1000).toMillis());
            h.processElement(routed(11, stampedEvent(10, "fin_ledger", "U1", "3", 2, "orders", 0, 1)), 2);
            var result = h.extractOutputValues().get(0);
            assertEquals(1, calls.get());
            assertEquals(100, result.getBaseVal().intValueExact());
            assertEquals(10, result.getRtDelta().intValueExact());
            assertEquals(110, result.getFinalVal().intValueExact());
        }
    }

    @Test
    void yoyKeepsPreviousYearBucketEvenWithShortConfiguredTtl() throws Exception {
        var yoy = buildGroovySumFeature(11, "year", 10, "PERIOD_COMPARE", 0, null, 1, "out", false);
        yoy.setMetricType("YOY");
        yoy.setGroovyScript(yoy.getGroovyScript().replace("window.getCurrentSum()", "window.getBucketSum(12)"));
        try (var h = computeHarness(66, 10, List.of(yoy), COLLECTED_ACKS::add, null)) {
            h.setStateTtlProcessingTime(0);
            h.processElement(routed(11, stampedEvent(10, "fin_ledger", "U1", "42", 1, "orders", 0, 0)), 1);
            h.setStateTtlProcessingTime(java.time.Duration.ofDays(399).toMillis());
            long now = java.time.Duration.ofDays(360).toMillis() + 1;
            h.processElement(routed(11, stampedEvent(10, "fin_ledger", "U1", "9", now, "orders", 0, 1)), now);
            assertEquals(42, h.extractOutputValues().get(1).getFinalVal().intValueExact());
        }
    }

    @Test
    void failedAckSurvivesRestoreAndOldAttemptCannotOpenGate() throws Exception {
        var feature = buildGroovySumFeature(10, "sum", 10, "ROLLING", 3600, null, 1, "out", false);
        AtomicInteger failures = new AtomicInteger();
        OperatorSubtaskState pending;
        try (var harness = computeHarness(51, 4, List.of(feature), ack -> {
            if (ack.isCatchupCompleted()) {
                failures.incrementAndGet();
                throw new ControlPlaneTransientException(503, "Unavailable");
            }
        }, null)) {
            harness.processElement(routed(-1, BdpKafkaRecordDeserializationSchema.position("orders", 0, 4)), 1);
            harness.snapshot(5, 1);
            harness.notifyOfCompletedCheckpoint(5);
            assertEquals(1, failures.get());
            pending = harness.snapshot(6, 2);
        }
        OperatorSubtaskState delivered;
        try (var restored = computeHarness(51, 4, List.of(feature), COLLECTED_ACKS::add, pending)) {
            restored.notifyOfCompletedCheckpoint(6);
            assertEquals(1, COLLECTED_ACKS.size());
            assertEquals(5L, COLLECTED_ACKS.get(0).getCheckpointId());
            assertEquals("ONLINE", COLLECTED_ACKS.get(0).getLifecycleStage());
            delivered = restored.snapshot(7, 3);
        }
        for (long attempt : List.of(51L, 52L)) {
            COLLECTED_ACKS.clear();
            long end = attempt == 51 ? 3 : 4;
            try (var restored = computeHarness(attempt, end, List.of(feature), COLLECTED_ACKS::add, delivered)) {
                restored.snapshot(8, 4);
                restored.notifyOfCompletedCheckpoint(8);
                assertEquals(1, COLLECTED_ACKS.size());
                assertEquals("REPLAYING", COLLECTED_ACKS.get(0).getLifecycleStage());
                restored.processElement(routed(-1, BdpKafkaRecordDeserializationSchema.position("orders", 0, end)), 1);
                restored.snapshot(9, 5);
                restored.notifyOfCompletedCheckpoint(9);
                assertEquals(9L, COLLECTED_ACKS.get(1).getCheckpointId());
            }
        }
    }

    @Test
    void lateRowsCorrectLatestWindowAndCountStitchesOnlyLifetime() throws Exception {
        var lifetime = buildGroovySumFeature(11, "count", 10, "LIFETIME", 0, 1000L, 1, "out", false);
        var rolling = buildGroovySumFeature(12, "count", 10, "ROLLING", 3600, null, 1, "out", false);
        for (var feature : List.of(lifetime, rolling)) {
            feature.setMetricType("COUNT");
            feature.setGroovyScript(feature.getGroovyScript().replace("window.getCurrentSum()",
                    "BigDecimal.valueOf(window.getCurrentCount())"));
        }
        var view = com.bdp.flink.accumulator.TimeBucketWindowView.build("LIFETIME", "COUNT", 0L,
                BigDecimal.valueOf(100), Map.of(), 1L);
        assertEquals(100L, view.getCurrentCount());
        assertEquals(100L, view.getBaseValue().add(BigDecimal.valueOf(view.getCurrentCount())).longValueExact());
        lifetime.setGroovyScript(lifetime.getGroovyScript().replace("BigDecimal.valueOf(window.getCurrentCount())",
                "window.getBaseValue().add(BigDecimal.valueOf(window.getCurrentCount()))"));
        try (var harness = computeHarness(61, 5, List.of(lifetime, rolling), COLLECTED_ACKS::add, null)) {
            for (long timestamp : List.of(7_200_000L, 7_080_000L, 7_140_000L, 60_000L)) {
                var event = stampedEvent(10, "fin_ledger", "U1", "55", timestamp, "orders", 0, 1);
                harness.processElement(routed(11, event), timestamp);
                harness.processElement(routed(12, event), timestamp);
            }
            var outputs = harness.extractOutputValues();
            assertEquals(7, outputs.size());
            assertEquals(0, BigDecimal.valueOf(103).compareTo(outputs.get(4).getFinalVal()));
            assertEquals(0, BigDecimal.valueOf(3).compareTo(outputs.get(4).getRtDelta()));
            assertEquals(0, BigDecimal.valueOf(3).compareTo(outputs.get(5).getFinalVal()));
            assertEquals(0, BigDecimal.valueOf(104).compareTo(outputs.get(6).getFinalVal()));
            assertTrue(outputs.stream().allMatch(out -> out.getEventTimeMs() == 7_200_000L));
        }
    }

    // 3. Multi-Topic Deserialization, *-v2 UIDs, Rotation & Strict Rejections
    // =========================================================================

    @Test
    void multiTopicDeserializerBootstrapValidationV2OperatorUidsAndSinkRotationWorkStrictly(@TempDir Path tempDir) throws Exception {
        // 3a. Bootstrap validation: reject empty bindings, duplicate topics, datasourceId <= 0, raw --attempt-token
        FlinkBootstrapSpecDto emptySpec = new FlinkBootstrapSpecDto();
        assertThrows(IllegalArgumentException.class, () -> BdpDynamicFeatureJob.validateBootstrapSpec(emptySpec));

        FlinkBootstrapSpecDto zeroDsSpec = new FlinkBootstrapSpecDto();
        zeroDsSpec.setTopicBindings(List.of(new TopicSourceBindingDto("topic_a", 0L, "ds0", "flat-json", "table_name")));
        assertThrows(IllegalArgumentException.class, () -> BdpDynamicFeatureJob.validateBootstrapSpec(zeroDsSpec));

        FlinkBootstrapSpecDto dupTopicSpec = new FlinkBootstrapSpecDto();
        dupTopicSpec.setTopicBindings(List.of(
                new TopicSourceBindingDto("topic_dup", 11L, "ds11", "flat-json", "table_name"),
                new TopicSourceBindingDto("topic_dup", 12L, "ds12", "canal-json", null)
        ));
        assertThrows(IllegalArgumentException.class, () -> BdpDynamicFeatureJob.validateBootstrapSpec(dupTopicSpec));

        assertThrows(IllegalArgumentException.class, () ->
                ControlPlaneClientConfig.rejectRawCliAttemptToken(
                        BdpDynamicFeatureJob.parseArgs(new String[]{"--attempt-id", "1", "--attempt-token", "raw-secret"})));

        // 3b. Multi-topic BdpKafkaRecordDeserializationSchema (FLAT_JSON + CANAL_JSON)
        BdpKafkaRecordDeserializationSchema schema = new BdpKafkaRecordDeserializationSchema(List.of(
                new TopicSourceBindingDto("topic_flat_orders", 11L, "kafka_orders", "flat-json", "entity_table"),
                new TopicSourceBindingDto("topic_canal_ledger", 22L, "kafka_ledger", "canal-json", null)
        ));
        schema.open(null);

        List<UnifiedEvent> emitted = new ArrayList<>();
        Collector<UnifiedEvent> collector = new Collector<>() {
            @Override public void collect(UnifiedEvent record) { emitted.add(record); }
            @Override public void close() {}
        };

        byte[] flatBytes = "{\"entity_table\":\"risk_orders\",\"user_id\":\"U9\",\"amount\":\"88.5\",\"event_time\":1735000005000}"
                .getBytes(StandardCharsets.UTF_8);
        ConsumerRecord<byte[], byte[]> flatRec = new ConsumerRecord<>(
                "topic_flat_orders", 2, 105L, 1735000005123L,
                org.apache.kafka.common.record.TimestampType.CREATE_TIME,
                0, flatBytes.length, null, flatBytes, new org.apache.kafka.common.header.internals.RecordHeaders(), java.util.Optional.empty());
        schema.deserialize(flatRec, collector);

        byte[] canalBytes = """
                {
                  "database":"fin_db","table":"fin_ledger","type":"UPDATE","es":1735000009000,"isDdl":false,
                  "data":[{"id":1,"user_id":"U9","amount":"50.0"}],
                  "old":[{"amount":"20.0"}]
                }
                """.getBytes(StandardCharsets.UTF_8);
        ConsumerRecord<byte[], byte[]> canalRec = new ConsumerRecord<>(
                "topic_canal_ledger", 1, 44L, 1735000009999L,
                org.apache.kafka.common.record.TimestampType.CREATE_TIME,
                0, canalBytes.length, null, canalBytes, new org.apache.kafka.common.header.internals.RecordHeaders(), java.util.Optional.empty());
        schema.deserialize(canalRec, collector);

        assertEquals(3, emitted.size(), "1 flat-json INSERT + 2 canal-json UPDATE (-U, +U)");
        assertEquals(11L, emitted.get(0).getDatasourceId());
        assertEquals("risk_orders", emitted.get(0).getTableName());
        assertEquals("topic_flat_orders", emitted.get(0).getSourceTopic());
        assertEquals(2, emitted.get(0).getSourcePartition());
        assertEquals(105L, emitted.get(0).getSourceOffset());
        assertEquals(1735000005123L, emitted.get(0).getKafkaRecordTimestampMs());

        assertEquals(22L, emitted.get(1).getDatasourceId());
        assertEquals(ChangeKind.UPDATE_BEFORE, emitted.get(1).getChangeKind());
        assertEquals("topic_canal_ledger", emitted.get(1).getSourceTopic());
        assertEquals(1, emitted.get(1).getSourcePartition());
        assertEquals(44L, emitted.get(1).getSourceOffset());
        assertEquals(1735000009999L, emitted.get(1).getKafkaRecordTimestampMs());
        assertEquals(ChangeKind.UPDATE_AFTER, emitted.get(2).getChangeKind());

        // 3c. Verify BdpDynamicFeatureJob.buildV2Topology creates exact *-v2 UIDs & timestamp OffsetsInitializer
        Path tokenFile = tempDir.resolve("attempt.token");
        Files.writeString(tokenFile, "test-token-v2", StandardCharsets.UTF_8);
        ControlPlaneClientConfig clientCfg = new ControlPlaneClientConfig(
                "https://127.0.0.1:18443", 99L, tokenFile.toString(), null, 300, 3000L);

        FlinkBootstrapSpecDto validSpec = new FlinkBootstrapSpecDto();
        validSpec.setAttemptId(99L);
        validSpec.setJobId(7L);
        validSpec.setFlinkJobName("bdp-v2-uid-check");
        validSpec.setEnvironmentCode("prod");
        validSpec.setKafkaClusterCode("kafka-prod");
        String jaasSentinel = "sentinel-jaas-uid-4821";
        String pemSentinel = "sentinel-pem-uid-5361";
        validSpec.setKafkaClientProperties(Map.of(
                "bootstrap.servers", "127.0.0.1:9092",
                "security.protocol", "SASL_SSL",
                "sasl.mechanism", "SCRAM-SHA-256",
                "sasl.jaas.config", "org.apache.kafka.common.security.scram.ScramLoginModule required username=\"u\" password=\"" + jaasSentinel + "\";",
                "ssl.truststore.certificates", pemSentinel,
                "ssl.truststore.type", "PEM"
        ));
        validSpec.setTopicBindings(List.of(
                new TopicSourceBindingDto("topic_flat_orders", 11L, "kafka_orders", "flat-json", "entity_table"),
                new TopicSourceBindingDto("topic_canal_ledger", 22L, "kafka_ledger", "canal-json", null)
        ));
        validSpec.setReplayStartTimestampMs(1_735_000_000_000L);

        OffsetsInitializer tsInit = BdpDynamicFeatureJob.resolveBootstrapStartingOffsets(validSpec, "latest");
        assertNotEquals(OffsetsInitializer.latest().getClass(), tsInit.getClass());

        StreamExecutionEnvironment graphEnv = StreamExecutionEnvironment.createLocalEnvironment(2);
        BdpDynamicFeatureJob.buildV2Topology(graphEnv, validSpec, clientCfg, "grp-v2", "latest", "job-v2", 30L);
        StreamGraph streamGraph = graphEnv.getStreamGraph(false);
        Set<String> uids = streamGraph.getStreamNodes().stream()
                .map(StreamNode::getTransformationUID)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        assertTrue(uids.contains(BdpDynamicFeatureJob.UID_KAFKA_SOURCE_V2));
        assertTrue(uids.contains(BdpDynamicFeatureJob.UID_HTTP_META_POLLER_V2));
        assertTrue(uids.contains(BdpDynamicFeatureJob.UID_DIMENSION_FANOUT_V2));
        assertTrue(uids.contains(BdpDynamicFeatureJob.UID_FEATURE_COMPUTE_V2));
        assertTrue(uids.contains(BdpDynamicFeatureJob.UID_FEATURE_SINK_V2));
        assertSecretFreeBytes(javaSerialize(new com.bdp.flink.source.WorkloadKafkaSource(
                validSpec, clientCfg, "grp-v2", "latest")), jaasSentinel, pemSentinel);
        assertSecretFreeBytes(javaSerialize(streamGraph.getJobGraph()), jaasSentinel, pemSentinel);

        // 3d. RoutingFeatureFlinkSink configVersion rotation (v1 -> v2) & unknown sink/baseline type rejection
        long attemptId = 7004L;
        AtomicInteger v1ClosedCount = new AtomicInteger(0);
        AtomicInteger openedVersions = new AtomicInteger(0);

        FlinkMetadataSnapshotDto snapV1 = new FlinkMetadataSnapshotDto();
        snapV1.setSinkDatasources(Map.of(
                501L, new ResolvedStorageSpecDto(501L, "doris_s", "DORIS_SINK", "doris-c", "DORIS", 1, "tbl_auth_v1", Map.of(), Map.of()),
                502L, new ResolvedStorageSpecDto(502L, "sr_s", "STARROCKS_SINK", "sr-c", "STARROCKS", 1, "sr_tbl", Map.of(), Map.of())
        ));
        TransientRuntimeCredentialManager.getInstance().seedSnapshotForTesting(attemptId, snapV1);

        RoutingFeatureFlinkSink routingSink = new RoutingFeatureFlinkSink(attemptId, null, (kind, spec, pool) -> {
            int ver = spec.getConfigVersion();
            openedVersions.incrementAndGet();
            return new FeatureStorageSink() {
                @Override public String storageType() { return kind; }
                @Override public void open(Map<String, Object> sinkConfig) {}
                @Override public void writeFeature(FeatureOutputRecord r) {
                    ROUTED_SINK_RECORDS.put("v" + ver + ":" + r.getTargetTable(), r);
                }
                @Override public void flush() {}
                @Override public void close() {
                    if (ver == 1) v1ClosedCount.incrementAndGet();
                }
            };
        });

        try (var writer = routingSink.createWriter(null)) {
            FeatureOutputRecord rec1 = new FeatureOutputRecord();
            rec1.setFeatureCode("f1");
            rec1.setCompositeKey("user_id=U1");
            rec1.setSinkDatasourceId(501L);
            rec1.setTargetTable("tampered_table");
            writer.write(rec1, null);
            assertTrue(ROUTED_SINK_RECORDS.containsKey("v1:tbl_auth_v1"));

            // Rotate sinkDatasourceId=501 to configVersion=2 -> must flush & close v1 and open v2
            FlinkMetadataSnapshotDto snapV2 = new FlinkMetadataSnapshotDto();
            snapV2.setSinkDatasources(Map.of(
                    501L, new ResolvedStorageSpecDto(501L, "doris_s", "DORIS_SINK", "doris-c", "DORIS", 2, "tbl_auth_v2", Map.of(), Map.of()),
                    502L, new ResolvedStorageSpecDto(502L, "sr_s", "STARROCKS_SINK", "sr-c", "STARROCKS", 1, "sr_tbl", Map.of(), Map.of())
            ));
            TransientRuntimeCredentialManager.getInstance().seedSnapshotForTesting(attemptId, snapV2);

            FeatureOutputRecord rec2 = new FeatureOutputRecord();
            rec2.setFeatureCode("f1");
            rec2.setCompositeKey("user_id=U1");
            rec2.setSinkDatasourceId(501L);
            writer.write(rec2, null);
            assertEquals(1, v1ClosedCount.get(), "Retired configVersion=1 sink must be flushed and closed on v2 rotation");
            assertEquals(2, openedVersions.get());
            assertTrue(ROUTED_SINK_RECORDS.containsKey("v2:tbl_auth_v2"));

            var replacement = snapV2.getSinkDatasources().get(501L);
            replacement.setClusterCode("second-cluster");
            writer.write(rec2, null);
            replacement.setConnectionConfig(Map.of("database", "another"));
            writer.write(rec2, null);
            replacement.setSecretConfig(Map.of("password", "rotated-fixture"));
            writer.write(rec2, null);
            writer.write(rec2, null);
            assertEquals(5, openedVersions.get(), "Each same-version change must rotate exactly once");

            // Unregistered STARROCKS sink type -> MUST throw IllegalStateException without fallback!
            FeatureOutputRecord unknownSinkRec = new FeatureOutputRecord();
            unknownSinkRec.setFeatureCode("f_sr");
            unknownSinkRec.setCompositeKey("user_id=U1");
            unknownSinkRec.setSinkDatasourceId(502L);
            assertThrows(IllegalStateException.class, () -> writer.write(unknownSinkRec, null));
        }

        // ClusterAwareBaselineLoader must also reject missing sinkDatasourceId and unregistered STARROCKS type
        ClusterAwareBaselineLoader baselineLoader = new ClusterAwareBaselineLoader(attemptId);
        FeatureMetadataDto noSinkFeat = new FeatureMetadataDto();
        noSinkFeat.setFeatureCode("no_sink");
        assertThrows(IllegalStateException.class, () -> baselineLoader.loadBaseline(noSinkFeat, "user_id=U1"));

        FeatureMetadataDto srFeat = new FeatureMetadataDto();
        srFeat.setFeatureCode("sr_feat");
        srFeat.setSinkDatasourceId(502L);
        assertThrows(IllegalStateException.class, () -> baselineLoader.loadBaseline(srFeat, "user_id=U1"));
    }

    // =========================================================================
    // 4. HTTPS attemptToken Lifecycle, 5xx Grace vs 401 Revoke, HBase UGI Drain & Secret-Free Savepoint
    // =========================================================================

    @Test
    void httpsAttemptTokenLifecycle5xxGrace401ImmediateCloseHBaseVersionDrainAndSecretFreeSavepointRestore(
            @TempDir Path tempDir) throws Exception {
        String sentinelToken = "SECRET_ATTEMPT_TOKEN_DO_NOT_PERSIST_99182";
        String sentinelDorisPwd = "SECRET_DORIS_PWD_DO_NOT_PERSIST_77412";
        String sentinelKeytabSecret = "SECRET_KEYTAB_DO_NOT_PERSIST_55319";
        String sentinelKeytabB64 = Base64.getEncoder().encodeToString(sentinelKeytabSecret.getBytes(StandardCharsets.UTF_8));

        TlsBundle tls = generateSelfSignedLoopbackTls(tempDir);
        Path tokenFile = tempDir.resolve("attempt-7005.token");
        Files.writeString(tokenFile, sentinelToken, StandardCharsets.UTF_8);

        AtomicInteger snapshotHttpCalls = new AtomicInteger(0);
        AtomicInteger simulatedStatus = new AtomicInteger(200);
        long attemptId = 7005L;

        FeatureMetadataDto feat = buildGroovySumFeature(
                4001L, "feat_sec_savepoint", 10L, "LIFETIME", 0L, null,
                601L, "ads_sec_tbl", false
        );
        ResolvedStorageSpecDto secretLookup = new ResolvedStorageSpecDto(
                600L, "dim_sec_hbase", "HBASE_LOOKUP", "hbase-sec", "HBASE", 1, "dim_sec_tbl",
                Map.of("zkQuorum", "127.0.0.1", "zkPort", 2181, "columnFamily", "metrics"),
                Map.of("keytabBase64", sentinelKeytabB64)
        );
        ResolvedStorageSpecDto secretSink = new ResolvedStorageSpecDto(
                601L, "doris_sec_sink", "DORIS_SINK", "doris-sec", "DORIS", 1, "ads_sec_tbl",
                Map.of("feHost", "127.0.0.1", "feHttpPort", 8030),
                Map.of("username", "sec_user", "password", sentinelDorisPwd)
        );
        FlinkMetadataSnapshotDto serverSnapshot = new FlinkMetadataSnapshotDto();
        serverSnapshot.setSnapshotEpoch(10L);
        serverSnapshot.setFeatures(List.of(feat));
        serverSnapshot.setLookupDatasources(Map.of(600L, secretLookup));
        serverSnapshot.setSinkDatasources(Map.of(601L, secretSink));

        HttpsServer httpsServer = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        httpsServer.setHttpsConfigurator(new HttpsConfigurator(tls.serverSslContext()));
        httpsServer.createContext("/api/v1/internal/flink/attempts/" + attemptId + "/metadata-snapshot", exchange -> {
            snapshotHttpCalls.incrementAndGet();
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            int code = simulatedStatus.get();
            if (code == 200 && !("Bearer " + sentinelToken).equals(auth)) {
                code = 401;
            }
            byte[] body = code == 200
                    ? MAPPER.writeValueAsBytes(ApiResponse.ok(serverSnapshot))
                    : ("{\"code\":\"ERR\",\"message\":\"status_" + code + "\"}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(code, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        httpsServer.createContext("/api/v1/internal/flink/acks", exchange -> {
            byte[] reqBytes = exchange.getRequestBody().readAllBytes();
            COLLECTED_ACKS.add(MAPPER.readValue(reqBytes, FeatureLoadAckRequestDto.class));
            byte[] ok = "{\"code\":\"OK\",\"data\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, ok.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(ok);
            }
        });
        String kafkaSecret = "kafka-reader-fixture-133";
        String pem = Files.readString(tls.caPemFile());
        var kafkaSpec = new FlinkBootstrapSpecDto();
        kafkaSpec.setAttemptId(attemptId);
        kafkaSpec.setTopicBindings(List.of(new TopicSourceBindingDto("orders", 1, "orders", "flat-json", null)));
        kafkaSpec.setEndOffsetsAtLaunch(Map.of("orders:0", 55L));
        kafkaSpec.setKafkaClientProperties(Map.of(
                "bootstrap.servers", "127.0.0.1:1", "security.protocol", "SASL_SSL",
                "sasl.mechanism", "SCRAM-SHA-256", "ssl.truststore.type", "PEM",
                "ssl.truststore.certificates", pem, "sasl.jaas.config",
                "org.apache.kafka.common.security.scram.ScramLoginModule required username=\"fixture\" password=\""
                        + kafkaSecret + "\";"));
        httpsServer.createContext("/api/v1/internal/flink/attempts/" + attemptId + "/bootstrap-spec", exchange -> {
            byte[] body = MAPPER.writeValueAsBytes(ApiResponse.ok(kafkaSpec));
            exchange.sendResponseHeaders(200, body.length);
            try (var out = exchange.getResponseBody()) { out.write(body); }
        });
        httpsServer.start();

        try {
            String baseUrl = "https://127.0.0.1:" + httpsServer.getAddress().getPort();
            ControlPlaneClientConfig clientCfg = new ControlPlaneClientConfig(
                    baseUrl, attemptId, tokenFile.toString(), tls.caPemFile().toString(), 10, 4000L);

            AtomicLong fakeClockMs = new AtomicLong(1_000_000L);
            TransientRuntimeCredentialManager credMgr = TransientRuntimeCredentialManager.getInstance();
            credMgr.setClockForTesting(fakeClockMs::get);

            // 4a. Concurrent open() calls in same TaskManager JVM coalesce onto 1 initial HTTPS fetch
            var pool = Executors.newFixedThreadPool(4);
            CountDownLatch startLatch = new CountDownLatch(1);
            List<Future<FlinkMetadataSnapshotDto>> futures = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                futures.add(pool.submit(() -> {
                    startLatch.await();
                    return credMgr.ensureInitialSnapshotLoaded(clientCfg);
                }));
            }
            startLatch.countDown();
            for (Future<FlinkMetadataSnapshotDto> f : futures) {
                assertEquals(10L, f.get().getSnapshotEpoch());
            }
            pool.shutdownNow();
            assertEquals(1, snapshotHttpCalls.get(), "4 concurrent subtask open() calls must coalesce into 1 HTTPS fetch");

            // 4b. Simulate TaskManager restart -> open() re-fetches credentials synchronously
            credMgr.clearAttempt(attemptId);
            assertEquals(10L, credMgr.ensureInitialSnapshotLoaded(clientCfg).getSnapshotEpoch());
            assertEquals(2, snapshotHttpCalls.get(), "TM restart must re-fetch snapshot on open()");

            // 4c. 503 grace window vs stale timeout expiration
            simulatedStatus.set(503);
            fakeClockMs.addAndGet(5_000L); // 5s <= maxMetadataStaleSeconds (10s) -> retain cached snapshot!
            HttpMetadataPoller poller = new HttpMetadataPoller(clientCfg);
            List<ControlBroadcastEvent> graceBatch = poller.pollOnce();
            assertFalse(graceBatch.isEmpty(), "503 within maxMetadataStaleSeconds must retain cached snapshot");
            // Verify emitted DatasourcePayload contains ZERO secrets!
            for (ControlBroadcastEvent ev : graceBatch) {
                assertSecretFreeBytes(javaSerialize(ev), sentinelToken, sentinelDorisPwd, sentinelKeytabSecret, sentinelKeytabB64);
            }

            fakeClockMs.addAndGet(15_000L); // 20s > maxMetadataStaleSeconds (10s) -> fatal IllegalStateException!
            assertThrows(IllegalStateException.class, poller::pollOnce);

            // Restore 200 OK, then test 401 token revocation -> immediate sink close hook + AttemptUnauthorizedException!
            simulatedStatus.set(200);
            poller.pollOnce();
            AtomicBoolean sinkClosedImmediately = new AtomicBoolean(false);
            credMgr.registerCloseHook(attemptId, () -> sinkClosedImmediately.set(true));

            simulatedStatus.set(401);
            assertThrows(AttemptUnauthorizedException.class, poller::pollOnce);
            assertTrue(sinkClosedImmediately.get(), "401 revocation must close registered external sinks immediately");
            assertTrue(credMgr.isRevoked(attemptId));
            assertThrows(AttemptUnauthorizedException.class, () -> credMgr.requireSinkDatasource(attemptId, 601L));

            // 4d. HBaseConnectionPool dual-principal UGI isolation + configVersion 1 -> 2 in-flight lease draining
            verifyHBaseDualPrincipalAndVersionDraining(tempDir.resolve("keytabs"));

            // 4e. Secret-free v2 checkpoint/savepoint inspection & restore into a fresh MiniCluster job
            simulatedStatus.set(200);
            credMgr.clearAll();
            Path cpDir = tempDir.resolve("v2-savepoint-check");
            Files.createDirectories(cpDir);

            // Check Java-serialized operator/config objects are 100% secret-free
            DynamicFeatureComputeFunction.V2RuntimeOptions secOpts =
                    new DynamicFeatureComputeFunction.V2RuntimeOptions()
                            .setAttemptId(attemptId)
                            .setControlPlaneClientConfig(clientCfg);
            assertSecretFreeBytes(javaSerialize(clientCfg), sentinelToken, sentinelDorisPwd, sentinelKeytabSecret, sentinelKeytabB64);
            assertSecretFreeBytes(javaSerialize(HttpMetadataPollingSource.bounded(clientCfg, 100L, 1)),
                    sentinelToken, sentinelDorisPwd, sentinelKeytabSecret, sentinelKeytabB64);
            assertSecretFreeBytes(javaSerialize(new DynamicFeatureComputeFunction(
                    "sec-job", 3, 7L, new ClusterAwareBaselineLoader(attemptId), null, secOpts)),
                    sentinelToken, sentinelDorisPwd, sentinelKeytabSecret, sentinelKeytabB64);

            verifyKafkaCheckpoints(kafkaSpec, clientCfg, kafkaSecret, pem, sentinelToken);

            // Run Job 1: write real Flink checkpoint _metadata while accumulating feature value = 100 + 250 = 350
            Path metadataFile = runCheckpointedV2JobAndReturnMetadata(
                    cpDir, null, clientCfg,
                    List.of(
                            stampedEvent(10L, "fin_ledger", "U77", "100", 1_000L, "fin_events", 0, 0L),
                            stampedEvent(10L, "fin_ledger", "U77", "250", 2_000L, "fin_events", 0, 1L)
                    ),
                    true
            );
            assertNotNull(metadataFile, "Checkpointed v2 job must write _metadata file");

            // Inspect EVERY byte of EVERY file inside the Flink checkpoint directory for zero secret leakage!
            try (var walk = Files.walk(cpDir)) {
                List<Path> files = walk.filter(Files::isRegularFile).toList();
                assertFalse(files.isEmpty());
                for (Path f : files) {
                    byte[] raw = Files.readAllBytes(f);
                    assertSecretFreeBytes(raw, sentinelToken, sentinelDorisPwd, sentinelKeytabSecret, sentinelKeytabB64);
                }
            }

            // Simulate full cluster/TM cold restart (wipe all transient JVM memory!) and restore Job 2 from _metadata!
            credMgr.clearAll();
            ROUTED_SINK_RECORDS.clear();
            int callsBeforeRestore = snapshotHttpCalls.get();

            runCheckpointedV2JobAndReturnMetadata(
                    tempDir.resolve("v2-savepoint-run2"),
                    metadataFile,
                    clientCfg,
                    List.of(
                            stampedEvent(10L, "fin_ledger", "U77", "100", 1_000L, "fin_events", 0, 0L),
                            stampedEvent(10L, "fin_ledger", "U77", "250", 2_000L, "fin_events", 0, 1L),
                            stampedEvent(10L, "fin_ledger", "U77", "50", 3_000L, "fin_events", 0, 2L)
                    ),
                    false
            );

            assertTrue(snapshotHttpCalls.get() > callsBeforeRestore,
                    "Restored v2 job must re-fetch credentials from control plane on open()");
            FeatureOutputRecord restoredOut = ROUTED_SINK_RECORDS.get("601:feat_sec_savepoint|user_id=U77");
            assertNotNull(restoredOut, "Restored v2 job must emit continued feature record");
            assertEquals(0, new BigDecimal("400.00000000").compareTo(restoredOut.getFinalVal()),
                    "Restored v2 state must preserve 350 from savepoint + 50 new event = 400.00000000");
        } finally {
            httpsServer.stop(0);
        }
    }

    private static void verifyKafkaCheckpoints(FlinkBootstrapSpecDto spec, ControlPlaneClientConfig config,
                                                String... secrets) throws Exception {
        var source = new com.bdp.flink.source.WorkloadKafkaSource(spec, config, "review", "earliest");
        assertSecretFreeBytes(javaSerialize(source), secrets);
        var context = new SourceReaderContext() {
            public org.apache.flink.metrics.groups.SourceReaderMetricGroup metricGroup() {
                return org.apache.flink.metrics.groups.UnregisteredMetricsGroup.createSourceReaderMetricGroup();
            }
            public Configuration getConfiguration() { return new Configuration(); }
            public String getLocalHostName() { return "localhost"; }
            public int getIndexOfSubtask() { return 0; }
            public void sendSplitRequest() { fail("Kafka partitions are assigned by the enumerator"); }
            public void sendSourceEventToCoordinator(org.apache.flink.api.connector.source.SourceEvent event) {}
            public org.apache.flink.util.UserCodeClassLoader getUserCodeClassLoader() {
                return org.apache.flink.util.SimpleUserCodeClassLoader.create(getClass().getClassLoader());
            }
        };
        var split = new org.apache.flink.connector.kafka.source.split.KafkaPartitionSplit(
                new org.apache.kafka.common.TopicPartition("orders", 0), 55L);
        try (var reader = source.createReader(context)) {
            reader.start();
            reader.addSplits(List.of(split));
            List<UnifiedEvent> positions = new ArrayList<>();
            ReaderOutput<UnifiedEvent> output = (ReaderOutput<UnifiedEvent>) Proxy.newProxyInstance(
                    ReaderOutput.class.getClassLoader(), new Class<?>[]{ReaderOutput.class}, (proxy, method, args) -> {
                        if (method.getName().equals("collect")) positions.add((UnifiedEvent) args[0]);
                        return null;
                    });
            reader.pollNext(output);
            assertEquals(54L, positions.get(0).getSourceOffset());
            var state = reader.snapshotState(7);
            assertEquals(List.of(split), state);
            assertSecretFreeBytes(source.getSplitSerializer().serialize(state.get(0)), secrets);
        }
        try (var ctx = new org.apache.flink.api.connector.source.mocks.MockSplitEnumeratorContext<
                org.apache.flink.connector.kafka.source.split.KafkaPartitionSplit>(1);
             var enumerator = source.restoreEnumerator(ctx,
                     new org.apache.flink.connector.kafka.source.enumerator.KafkaSourceEnumState(
                             List.of(split), List.of(), true))) {
            var checkpoint = enumerator.snapshotState(7);
            assertEquals(1, checkpoint.assignedSplits().size());
            assertSecretFreeBytes(source.getEnumeratorCheckpointSerializer().serialize(checkpoint), secrets);
        }
        assertSecretFreeBytes(javaSerialize(source), secrets);
    }

    private void verifyHBaseDualPrincipalAndVersionDraining(Path keytabDir) throws Exception {
        UserGroupInformation.getCurrentUser(); // Initialize Hadoop name rules when running this test in isolation.
        KeytabMaterializer materializer = new KeytabMaterializer(keytabDir);
        Map<String, AtomicBoolean> closedByTag = new ConcurrentHashMap<>();

        try (HBaseConnectionPool pool = new HBaseConnectionPool(
                materializer,
                true,
                (conf, principal, keytabPath) -> {
                    assertTrue(Files.isRegularFile(keytabPath), "Materialized keytab must exist during UGI login");
                    return UserGroupInformation.createRemoteUser(principal);
                },
                (conf, ugi) -> {
                    String tag = (ugi == null ? "SIMPLE" : ugi.getUserName()) + "@" + System.nanoTime();
                    AtomicBoolean closed = new AtomicBoolean(false);
                    closedByTag.put(tag, closed);
                    return (Connection) Proxy.newProxyInstance(
                            Connection.class.getClassLoader(),
                            new Class<?>[]{Connection.class},
                            (proxy, method, args) -> {
                                if ("close".equals(method.getName())) {
                                    closed.set(true);
                                    return null;
                                }
                                if ("isClosed".equals(method.getName())) {
                                    return closed.get();
                                }
                                throw new UnsupportedOperationException(method.getName());
                            }
                    );
                })) {

            HBaseConnectionPool.HBaseClientSpec specA1 = new HBaseConnectionPool.HBaseClientSpec(
                    "hbase-cluster-a", "KERBEROS", "svc_a@BDP.LOCAL", 1,
                    "127.0.0.1", 2181, "/hbase", 2000,
                    "keytab-a-v1-bytes".getBytes(StandardCharsets.UTF_8),
                    null, null, null, "/etc/krb5-bdp.conf"
            );
            HBaseConnectionPool.HBaseClientSpec specB1 = new HBaseConnectionPool.HBaseClientSpec(
                    "hbase-cluster-b", "KERBEROS", "svc_b@BDP.LOCAL", 1,
                    "127.0.0.1", 2181, "/hbase", 2000,
                    "keytab-b-v1-bytes".getBytes(StandardCharsets.UTF_8),
                    null, null, null, "/etc/krb5-bdp.conf"
            );

            // Conflicting JVM krb5.conf must be rejected explicitly
            HBaseConnectionPool.HBaseClientSpec conflictingKrb5 = new HBaseConnectionPool.HBaseClientSpec(
                    "hbase-cluster-c", "KERBEROS", "svc_c@OTHER.REALM", 1,
                    "127.0.0.1", 2181, "/hbase", 2000,
                    "keytab-c-bytes".getBytes(StandardCharsets.UTF_8),
                    null, null, null, "/etc/krb5-other-conflict.conf"
            );

            HBaseConnectionPool.ConnectionLease inFlightA1 = pool.acquireLease(specA1);
            Path keytabPathA1 = inFlightA1.getMaterializedKeytabPath();
            assertNotNull(keytabPathA1);
            assertTrue(Files.exists(keytabPathA1));
            assertEquals("svc_a@BDP.LOCAL",
                    inFlightA1.execute(conn -> UserGroupInformation.getCurrentUser().getUserName()));

            // Concurrent second principal executes inside its own isolated UGI without overwriting svc_a!
            String userB = pool.execute(specB1, conn -> UserGroupInformation.getCurrentUser().getUserName());
            assertEquals("svc_b@BDP.LOCAL", userB);
            assertEquals("svc_a@BDP.LOCAL",
                    inFlightA1.execute(conn -> UserGroupInformation.getCurrentUser().getUserName()));

            assertThrows(IllegalStateException.class, () -> pool.acquireLease(conflictingKrb5));

            // Rotate hbase-cluster-a to configVersion = 2 while inFlightA1 is STILL open!
            HBaseConnectionPool.HBaseClientSpec specA2 = new HBaseConnectionPool.HBaseClientSpec(
                    "hbase-cluster-a", "KERBEROS", "svc_a@BDP.LOCAL", 2,
                    "127.0.0.1", 2181, "/hbase", 2000,
                    "keytab-a-v2-bytes".getBytes(StandardCharsets.UTF_8),
                    null, null, null, "/etc/krb5-bdp.conf"
            );
            try (HBaseConnectionPool.ConnectionLease leaseA2 = pool.acquireLease(specA2)) {
                assertNotEquals(keytabPathA1, leaseA2.getMaterializedKeytabPath());
                // While inFlightA1 is active, v1 connection MUST remain open and v1 keytab MUST remain intact!
                assertFalse(inFlightA1.getConnection().isClosed(),
                        "In-flight v1 HBase connection must NOT close prematurely during v2 rotation");
                assertTrue(Files.exists(keytabPathA1),
                        "In-flight v1 keytab file must NOT be deleted until last v1 lease finishes");
            }

            // Now complete in-flight v1 operation -> v1 connection closes AND v1 keytab is zero-wiped & deleted!
            inFlightA1.close();
            assertTrue(inFlightA1.getConnection().isClosed(),
                    "Retired v1 connection must close immediately once last in-flight lease releases");
            assertFalse(Files.exists(keytabPathA1),
                    "Retired v1 keytab temp file must be wiped and deleted once last in-flight lease releases");
            assertTrue(pool.isPoolKeyTracked(specA2.poolKey()), "Active v2 context must remain tracked");
            var rotated = new HBaseConnectionPool.HBaseClientSpec(
                    specA2.clusterCode(), "KERBEROS", specA2.principal(), 2, "127.0.0.1", 2181, "/hbase", 2000,
                    "new-material".getBytes(StandardCharsets.UTF_8), null, null, null, specA2.krb5Conf());
            try (var old = pool.acquireLease(specA2); var replacement = pool.acquireLease(rotated)) {
                assertNotSame(old.getConnection(), replacement.getConnection());
                assertNotEquals(old.getMaterializedKeytabPath(), replacement.getMaterializedKeytabPath());
                assertFalse(old.getConnection().isClosed());
            }
        }
    }

    // =========================================================================
    // 5. DorisFeatureSink Anti-Downgrade & Untrusted Redirect Blocking
    // =========================================================================

    @Test
    void dorisFeatureSinkBlocksHttpsDowngradeAndUntrustedRedirectBeforeForwardingAuthorization(
            @TempDir Path tempDir) throws Exception {
        TlsBundle tls = generateSelfSignedLoopbackTls(tempDir);

        AtomicInteger plainHttpBeHits = new AtomicInteger(0);
        AtomicBoolean plainHttpBeSawAuth = new AtomicBoolean(false);
        HttpServer plainHttpBe = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        plainHttpBe.createContext("/", ex -> {
            plainHttpBeHits.incrementAndGet();
            if (ex.getRequestHeaders().getFirst("Authorization") != null) {
                plainHttpBeSawAuth.set(true);
            }
            ex.sendResponseHeaders(200, 2);
            ex.getResponseBody().write("{}".getBytes(StandardCharsets.UTF_8));
            ex.close();
        });
        plainHttpBe.start();

        AtomicInteger untrustedHttpsBeHits = new AtomicInteger(0);
        HttpsServer untrustedHttpsBe = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        untrustedHttpsBe.setHttpsConfigurator(new HttpsConfigurator(tls.serverSslContext()));
        untrustedHttpsBe.createContext("/", ex -> {
            untrustedHttpsBeHits.incrementAndGet();
            ex.sendResponseHeaders(200, 2);
            ex.getResponseBody().write("{}".getBytes(StandardCharsets.UTF_8));
            ex.close();
        });
        untrustedHttpsBe.start();

        AtomicInteger trustedHttpsBeHits = new AtomicInteger(0);
        AtomicBoolean trustedHttpsBeSawAuth = new AtomicBoolean(false);
        HttpsServer trustedHttpsBe = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        trustedHttpsBe.setHttpsConfigurator(new HttpsConfigurator(tls.serverSslContext()));
        trustedHttpsBe.createContext("/api/bdp_dw/ads_tbl/_stream_load", ex -> {
            trustedHttpsBeHits.incrementAndGet();
            String auth = ex.getRequestHeaders().getFirst("Authorization");
            trustedHttpsBeSawAuth.set(auth != null && auth.startsWith("Basic "));
            ex.getRequestBody().readAllBytes();
            byte[] ok = "{\"Status\":\"Success\",\"NumberLoadedRows\":1}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, ok.length);
            ex.getResponseBody().write(ok);
            ex.close();
        });
        trustedHttpsBe.start();

        AtomicBoolean feSawExpectContinue = new AtomicBoolean(false);
        volatileHolder redirectTarget = new volatileHolder();
        HttpsServer httpsFe = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        httpsFe.setHttpsConfigurator(new HttpsConfigurator(tls.serverSslContext()));
        httpsFe.createContext("/api/bdp_dw/ads_tbl/_stream_load", ex -> {
            if ("100-continue".equalsIgnoreCase(ex.getRequestHeaders().getFirst("Expect"))) {
                feSawExpectContinue.set(true);
            }
            ex.getResponseHeaders().add("Location", redirectTarget.url);
            ex.sendResponseHeaders(307, -1);
            ex.close();
        });
        httpsFe.start();

        try {
            int fePort = httpsFe.getAddress().getPort();
            int plainBePort = plainHttpBe.getAddress().getPort();
            int untrustedBePort = untrustedHttpsBe.getAddress().getPort();
            int trustedBePort = trustedHttpsBe.getAddress().getPort();
            String caPem = Files.readString(tls.caPemFile(), StandardCharsets.UTF_8);

            FeatureOutputRecord sample = new FeatureOutputRecord();
            sample.setFeatureCode("f_doris_sec");
            sample.setCompositeKey("user_id=U1");
            sample.setFinalVal(new BigDecimal("42.00"));
            sample.setTargetTable("ads_tbl");

            // Case 5a: HTTPS FE -> 307 http://... downgrade (even when plainBePort IS in allowedRedirectEndpoints!)
            redirectTarget.url = "http://127.0.0.1:" + plainBePort + "/api/bdp_dw/ads_tbl/_stream_load";
            DorisFeatureSink downgradeSink = new DorisFeatureSink();
            downgradeSink.open(Map.of(
                    "feHost", "127.0.0.1",
                    "feHttpPort", fePort,
                    "database", "bdp_dw",
                    "username", "doris_admin",
                    "password", "TopSecretDorisPass!",
                    "tlsEnabled", true,
                    "truststorePem", caPem,
                    "allowedRedirectEndpoints", List.of("127.0.0.1:" + plainBePort, "127.0.0.1:" + trustedBePort),
                    "batchSize", 1
            ));
            BdpException downgradeEx = assertThrows(BdpException.class, () -> downgradeSink.writeFeature(sample));
            assertEquals("DORIS_REDIRECT_SCHEME_DOWNGRADE", downgradeEx.getErrorCode());
            assertTrue(feSawExpectContinue.get(), "Doris FE request must carry Expect: 100-continue");
            assertEquals(0, plainHttpBeHits.get(), "Blocked HTTP downgrade target must receive ZERO connections");
            assertFalse(plainHttpBeSawAuth.get(), "Authorization header must NEVER leak to downgraded HTTP endpoint");

            // Case 5b: HTTPS FE -> 307 https://127.0.0.1:<untrustedBePort> (not in allowlist)
            redirectTarget.url = "https://127.0.0.1:" + untrustedBePort + "/api/bdp_dw/ads_tbl/_stream_load";
            DorisFeatureSink untrustedSink = new DorisFeatureSink();
            untrustedSink.open(Map.of(
                    "feHost", "127.0.0.1",
                    "feHttpPort", fePort,
                    "database", "bdp_dw",
                    "username", "doris_admin",
                    "password", "TopSecretDorisPass!",
                    "tlsEnabled", true,
                    "truststorePem", caPem,
                    "allowedRedirectEndpoints", List.of("127.0.0.1:" + trustedBePort),
                    "batchSize", 1
            ));
            BdpException untrustedEx = assertThrows(BdpException.class, () -> untrustedSink.writeFeature(sample));
            assertEquals("DORIS_REDIRECT_UNTRUSTED_TARGET", untrustedEx.getErrorCode());
            assertEquals(0, untrustedHttpsBeHits.get(), "Untrusted BE port must receive ZERO connections");

            // Case 5c: HTTPS FE -> 307 https://127.0.0.1:<trustedBePort> (whitelisted HTTPS BE) -> succeeds!
            redirectTarget.url = "https://127.0.0.1:" + trustedBePort + "/api/bdp_dw/ads_tbl/_stream_load";
            untrustedSink.writeFeature(sample);
            assertEquals(1, trustedHttpsBeHits.get());
            assertTrue(trustedHttpsBeSawAuth.get(), "Whitelisted HTTPS BE must receive preserved Basic Authorization");
        } finally {
            httpsFe.stop(0);
            plainHttpBe.stop(0);
            untrustedHttpsBe.stop(0);
            trustedHttpsBe.stop(0);
        }
    }

    // =========================================================================
    // Test Helpers
    // =========================================================================

    private static final class volatileHolder {
        volatile String url;
    }

    private Path runCheckpointedV2JobAndReturnMetadata(Path cpDir,
                                                       Path restoreFromMetadata,
                                                       ControlPlaneClientConfig clientCfg,
                                                       List<UnifiedEvent> events,
                                                       boolean waitForCheckpoint) throws Exception {
        Files.createDirectories(cpDir);
        Path retainedCopyDir = cpDir.resolveSibling(cpDir.getFileName().toString() + "-retained");
        if (waitForCheckpoint) {
            Files.createDirectories(retainedCopyDir);
        }
        Configuration conf = new Configuration();
        if (restoreFromMetadata != null) {
            conf.set(StateRecoveryOptions.SAVEPOINT_PATH, restoreFromMetadata.toUri().toString());
        }
        StreamExecutionEnvironment env = StreamExecutionEnvironment.createLocalEnvironment(1, conf);
        BdpDynamicFeatureJob.configureCheckpointing(
                env, 100L, 15_000L, 30L, cpDir.toUri().toString(), "EXACTLY_ONCE");

        BroadcastStream<ControlBroadcastEvent> bc = env
                .fromSource(
                        HttpMetadataPollingSource.bounded(clientCfg, 180L, waitForCheckpoint ? 6 : 2),
                        WatermarkStrategy.noWatermarks(),
                        "V2-Savepoint-HTTP-Poller",
                        TypeInformation.of(ControlBroadcastEvent.class))
                .uid(BdpDynamicFeatureJob.UID_HTTP_META_POLLER_V2)
                .setParallelism(1)
                .broadcast(BroadcastStateDescriptors.FEATURE_META_STATE, BroadcastStateDescriptors.DATASOURCE_META_STATE);

        DynamicFeatureComputeFunction.V2RuntimeOptions v2Opts = new DynamicFeatureComputeFunction.V2RuntimeOptions()
                .setAttemptId(clientCfg.getAttemptId())
                .setControlPlaneClientConfig(clientCfg);

        DataStream<UnifiedEvent> eventStream = env
                .fromSource(
                        new SavepointWaitingSource(events,
                                waitForCheckpoint ? cpDir : null,
                                waitForCheckpoint ? retainedCopyDir : null),
                        WatermarkStrategy.noWatermarks(),
                        "V2-Savepoint-Events",
                        TypeInformation.of(UnifiedEvent.class))
                .uid(BdpDynamicFeatureJob.UID_KAFKA_SOURCE_V2);

        eventStream
                .connect(bc)
                .process(DynamicDimensionFanoutFunction.forRuntime(v2Opts))
                .uid(BdpDynamicFeatureJob.UID_DIMENSION_FANOUT_V2)
                .keyBy(RoutedFeatureEvent::getRoutingKey)
                .connect(bc)
                .process(new DynamicFeatureComputeFunction(
                        "v2-savepoint-job", 3, 30L, BaselineLoader.empty(), null, v2Opts))
                .uid(BdpDynamicFeatureJob.UID_FEATURE_COMPUTE_V2)
                .sinkTo(new RoutingFeatureFlinkSink(
                        clientCfg.getAttemptId(),
                        clientCfg,
                        (kind, spec, pool) -> new InMemoryRecordingSink(kind)))
                .uid(BdpDynamicFeatureJob.UID_FEATURE_SINK_V2);

        env.execute("V2-Savepoint-Test");

        if (!waitForCheckpoint) {
            return null;
        }
        // Give MiniCluster async cleanup 100ms to settle, then restore retained checkpoint tree into cpDir
        Thread.sleep(100L);
        copyDirectoryTree(retainedCopyDir, cpDir);
        try (var walk = Files.walk(cpDir)) {
            return walk.filter(p -> p.getFileName().toString().equals("_metadata"))
                    .findFirst()
                    .orElse(null);
        }
    }

    private static void copyDirectoryTree(Path sourceRoot, Path targetRoot) throws IOException {
        if (!Files.exists(sourceRoot)) {
            return;
        }
        try (var stream = Files.walk(sourceRoot)) {
            for (Path src : stream.toList()) {
                Path rel = sourceRoot.relativize(src);
                Path dst = targetRoot.resolve(rel);
                if (Files.isDirectory(src)) {
                    Files.createDirectories(dst);
                } else if (Files.isRegularFile(src)) {
                    Files.createDirectories(dst.getParent());
                    Files.copy(src, dst, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    private record TlsBundle(SSLContext serverSslContext, SSLContext clientSslContext, Path caPemFile) {
    }

    private static TlsBundle generateSelfSignedLoopbackTls(Path dir) throws Exception {
        Path p12 = dir.resolve("server-" + System.nanoTime() + ".p12");
        Path pem = dir.resolve("ca-" + System.nanoTime() + ".pem");
        String password = "changeit123";
        String keytool = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").toLowerCase().contains("win") ? "keytool.exe" : "keytool").toString();

        runCmd(List.of(
                keytool, "-genkeypair",
                "-alias", "bdp-test",
                "-keyalg", "RSA",
                "-keysize", "2048",
                "-storetype", "PKCS12",
                "-keystore", p12.toString(),
                "-storepass", password,
                "-keypass", password,
                "-dname", "CN=127.0.0.1, O=BDP",
                "-ext", "SAN=ip:127.0.0.1,dns:localhost",
                "-validity", "2"
        ));
        runCmd(List.of(
                keytool, "-exportcert",
                "-alias", "bdp-test",
                "-keystore", p12.toString(),
                "-storepass", password,
                "-rfc",
                "-file", pem.toString()
        ));

        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (var is = Files.newInputStream(p12)) {
            ks.load(is, password.toCharArray());
        }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, password.toCharArray());

        SSLContext serverCtx = SSLContext.getInstance("TLS");
        serverCtx.init(kmf.getKeyManagers(), null, new SecureRandom());

        SSLContext clientCtx = PemTlsHelper.buildSslContextFromPemFile(pem);
        return new TlsBundle(serverCtx, clientCtx, pem);
    }

    private static void runCmd(List<String> cmd) throws Exception {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int code = p.waitFor();
        if (code != 0) {
            throw new IllegalStateException("Command failed (" + code + "): " + out);
        }
    }

    private static byte[] javaSerialize(Object obj) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ObjectOutputStream oos = new ObjectOutputStream(bos)) {
            oos.writeObject(obj);
        }
        return bos.toByteArray();
    }

    private static void assertSecretFreeBytes(byte[] rawBytes, String... secrets) {
        String asLatin1 = new String(rawBytes, StandardCharsets.ISO_8859_1);
        for (String secret : secrets) {
            assertFalse(asLatin1.contains(secret),
                    "Persisted/serialized state MUST NOT contain plaintext secret");
            String b64 = Base64.getEncoder().encodeToString(secret.getBytes(StandardCharsets.UTF_8));
            assertFalse(asLatin1.contains(b64),
                    "Persisted/serialized state MUST NOT contain Base64-encoded secret");
        }
    }

    private static FeatureMetadataDto buildGroovySumFeature(long id,
                                                            String code,
                                                            long sourceDatasourceId,
                                                            String windowType,
                                                            long windowSizeSec,
                                                            Long cutoffTs,
                                                            long sinkDatasourceId,
                                                            String rawTargetTable,
                                                            boolean stitched) {
        FeatureMetadataDto dto = new FeatureMetadataDto();
        dto.setId(id);
        dto.setFeatureCode(code);
        dto.setFeatureName(code);
        dto.setVersion(1);
        dto.setDatasourceId(sourceDatasourceId);
        dto.setSourceTable("fin_ledger");
        dto.setDimensions(List.of("user_id"));
        dto.setMetricType("SUM");
        dto.setWindowType(windowType);
        dto.setWindowSizeSeconds(windowSizeSec);
        dto.setCutoffTs(cutoffTs);
        dto.setSinkDatasourceId(sinkDatasourceId);
        dto.setTargetTable(rawTargetTable);
        dto.setStatus(0);
        dto.setBackfillStatus("READY");
        String postExpr = stitched ? "window.getStitchedSum()" : "window.getCurrentSum()";
        dto.setGroovyScript("""
                import com.bdp.common.spi.lookup.LookupContext
                import com.bdp.common.spi.script.EventRow
                import com.bdp.common.spi.script.WindowView
                import java.math.BigDecimal
                import java.math.RoundingMode
                boolean filter(EventRow row) { 'fin_ledger'.equalsIgnoreCase(row.getTableName()) }
                Map<String, Object> lookup(EventRow row, LookupContext ctx) { [:] }
                BigDecimal extractMetric(EventRow row, Map<String, Object> enriched) {
                    return row.getDecimalOrDefault('amount', BigDecimal.ZERO).setScale(8, RoundingMode.HALF_UP)
                }
                BigDecimal postCompute(WindowView window) {
                    return %s.setScale(8, RoundingMode.HALF_UP)
                }
                """.formatted(postExpr));
        return dto;
    }

    private static UnifiedEvent stampedEvent(long datasourceId,
                                             String table,
                                             String userId,
                                             String amount,
                                             long eventTimeMs,
                                             String topic,
                                             int partition,
                                             long offset) {
        UnifiedEvent ev = new UnifiedEvent(
                datasourceId, "fin_db", table, ChangeKind.INSERT, eventTimeMs,
                Map.of("user_id", userId, "amount", amount), Map.of()
        );
        ev.setSourceTopic(topic);
        ev.setSourcePartition(partition);
        ev.setSourceOffset(offset);
        ev.setKafkaRecordTimestampMs(eventTimeMs);
        return ev;
    }

    private static final class HttpMetadataPollerSnapshotHelper {
        List<ControlBroadcastEvent> toEvents(FlinkMetadataSnapshotDto snapshot) {
            return newPoller().diffSnapshot(snapshot);
        }

        static HttpMetadataPoller newPoller() {
            Path unused = Path.of("unused.token");
            ControlPlaneClientConfig dummy = new ControlPlaneClientConfig(
                    "http://127.0.0.1:1", 1L, unused.toString(), null, 300, 1000L);
            return new HttpMetadataPoller(dummy, TransientRuntimeCredentialManager.getInstance(),
                    new com.bdp.flink.control.ControlPlaneWorkloadClient(
                            "http://127.0.0.1:1", 1L, () -> "x", null, java.time.Duration.ofSeconds(1)));
        }
    }

    private static final class InMemoryRecordingSink implements FeatureStorageSink {
        private final String kind;

        InMemoryRecordingSink(String kind) {
            this.kind = kind;
        }

        @Override public String storageType() { return kind; }
        @Override public void open(Map<String, Object> sinkConfig) {}

        @Override
        public void writeFeature(FeatureOutputRecord record) {
            String key = record.getSinkDatasourceId() + ":" + record.getFeatureCode() + "|" + record.getCompositeKey();
            ROUTED_SINK_RECORDS.put(key, record);
        }

        @Override public void flush() {}
        @Override public void close() {}
    }

    /**
     * Deterministic FLIP-27 source pausing before {@code pauseBeforeIndex} until at least one real
     * Flink checkpoint completes, then emitting the remaining events and waiting for at least one
     * post-catch-up checkpoint before returning {@code END_OF_INPUT}.
     */
    private static final class GatedCheckpointSource<T extends Serializable>
            implements Source<T, GatedCheckpointSource.IdxSplit, Boolean> {
        private static final long serialVersionUID = 1L;

        private final List<T> items;
        private final int pauseBeforeIndex;
        private final long holdTailMs;

        GatedCheckpointSource(List<T> items, int pauseBeforeIndex, long holdTailMs) {
            this.items = new ArrayList<>(items);
            this.pauseBeforeIndex = pauseBeforeIndex;
            this.holdTailMs = holdTailMs;
        }

        @Override public Boundedness getBoundedness() { return Boundedness.BOUNDED; }

        @Override
        public SplitEnumerator<IdxSplit, Boolean> createEnumerator(SplitEnumeratorContext<IdxSplit> ctx) {
            return new EnumImpl(ctx, false);
        }

        @Override
        public SplitEnumerator<IdxSplit, Boolean> restoreEnumerator(SplitEnumeratorContext<IdxSplit> ctx, Boolean cp) {
            return new EnumImpl(ctx, Boolean.TRUE.equals(cp));
        }

        @Override
        public SimpleVersionedSerializer<IdxSplit> getSplitSerializer() {
            return new SimpleVersionedSerializer<>() {
                @Override public int getVersion() { return 1; }
                @Override public byte[] serialize(IdxSplit s) throws IOException {
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    try (DataOutputStream dos = new DataOutputStream(bos)) { dos.writeInt(s.idx); }
                    return bos.toByteArray();
                }
                @Override public IdxSplit deserialize(int v, byte[] b) throws IOException {
                    try (DataInputStream dis = new DataInputStream(new ByteArrayInputStream(b))) {
                        return new IdxSplit(dis.readInt());
                    }
                }
            };
        }

        @Override
        public SimpleVersionedSerializer<Boolean> getEnumeratorCheckpointSerializer() {
            return new SimpleVersionedSerializer<>() {
                @Override public int getVersion() { return 1; }
                @Override public byte[] serialize(Boolean b) { return new byte[]{(byte) (Boolean.TRUE.equals(b) ? 1 : 0)}; }
                @Override public Boolean deserialize(int v, byte[] b) { return b != null && b.length > 0 && b[0] == 1; }
            };
        }

        @Override
        public SourceReader<T, IdxSplit> createReader(SourceReaderContext ctx) {
            return new SourceReader<>() {
                private IdxSplit split;
                private boolean noMore;
                private long finishedAt = -1L;
                private final Map<Long, Integer> snapIdxByCp = new HashMap<>();

                @Override public void start() { ctx.sendSplitRequest(); }

                @Override
                public InputStatus pollNext(ReaderOutput<T> out) throws Exception {
                    if (split == null) {
                        return noMore ? InputStatus.END_OF_INPUT : InputStatus.NOTHING_AVAILABLE;
                    }
                    // Deliberately hold the first broadcast until data and a checkpoint have passed.
                    if (pauseBeforeIndex < 0 && EARLY_CHECKPOINTS_DONE.get() == 0) {
                        Thread.sleep(25L);
                        return InputStatus.NOTHING_AVAILABLE;
                    }
                    if (pauseBeforeIndex >= 0 && split.idx == pauseBeforeIndex && EARLY_CHECKPOINTS_DONE.get() == 0) {
                        Thread.sleep(25L);
                        return InputStatus.NOTHING_AVAILABLE;
                    }
                    if (split.idx < items.size()) {
                        out.collect(items.get(split.idx++));
                        return split.idx < items.size() ? InputStatus.MORE_AVAILABLE : InputStatus.NOTHING_AVAILABLE;
                    }
                    if (pauseBeforeIndex >= 0 && POST_CATCHUP_CHECKPOINTS_DONE.get() == 0) {
                        Thread.sleep(25L);
                        return InputStatus.NOTHING_AVAILABLE;
                    }
                    if (holdTailMs > 0 && POST_CATCHUP_CHECKPOINTS_DONE.get() == 0) {
                        if (finishedAt < 0) finishedAt = System.currentTimeMillis();
                        if (System.currentTimeMillis() - finishedAt < holdTailMs) {
                            Thread.sleep(25L);
                            return InputStatus.NOTHING_AVAILABLE;
                        }
                    }
                    return InputStatus.END_OF_INPUT;
                }

                @Override
                public List<IdxSplit> snapshotState(long checkpointId) {
                    if (split == null) return Collections.emptyList();
                    snapIdxByCp.put(checkpointId, split.idx);
                    return List.of(new IdxSplit(split.idx));
                }

                @Override
                public void notifyCheckpointComplete(long checkpointId) {
                    Integer snapIdx = snapIdxByCp.remove(checkpointId);
                    if (pauseBeforeIndex >= 0 && snapIdx != null) {
                        if (snapIdx == pauseBeforeIndex) {
                            EARLY_CHECKPOINTS_DONE.incrementAndGet();
                        } else if (snapIdx >= items.size()) {
                            POST_CATCHUP_CHECKPOINTS_DONE.incrementAndGet();
                        }
                    }
                }

                @Override public CompletableFuture<Void> isAvailable() { return CompletableFuture.completedFuture(null); }
                @Override public void addSplits(List<IdxSplit> s) { if (s != null && !s.isEmpty()) this.split = s.get(0); }
                @Override public void notifyNoMoreSplits() { this.noMore = true; }
                @Override public void close() {}
            };
        }

        static final class IdxSplit implements SourceSplit, Serializable {
            private static final long serialVersionUID = 1L;
            int idx;
            IdxSplit(int idx) { this.idx = idx; }
            @Override public String splitId() { return "idx-0"; }
        }

        static final class EnumImpl implements SplitEnumerator<IdxSplit, Boolean> {
            private final SplitEnumeratorContext<IdxSplit> ctx;
            private boolean assigned;
            EnumImpl(SplitEnumeratorContext<IdxSplit> ctx, boolean assigned) { this.ctx = ctx; this.assigned = assigned; }
            @Override public void start() {}
            @Override public void handleSplitRequest(int sub, String host) { assign(sub); }
            @Override public void addSplitsBack(List<IdxSplit> splits, int sub) { this.assigned = false; }
            @Override public void addReader(int sub) { assign(sub); }
            private void assign(int sub) {
                if (!assigned && sub == 0) {
                    ctx.assignSplit(new IdxSplit(0), sub);
                    assigned = true;
                }
                ctx.signalNoMoreSplits(sub);
            }
            @Override public Boolean snapshotState(long cp) { return assigned; }
            @Override public void close() {}
        }
    }

    /**
     * Bounded source emitting events after broadcast hydration and holding until {@code _metadata}
     * is persisted on disk when {@code waitCpDir != null}.
     */
    private static final class SavepointWaitingSource
            implements Source<UnifiedEvent, GatedCheckpointSource.IdxSplit, Boolean> {
        private static final long serialVersionUID = 1L;
        private final List<UnifiedEvent> events;
        private final String waitCpDirPath;
        private final String retainedCopyDirPath;

        SavepointWaitingSource(List<UnifiedEvent> events, Path waitCpDir, Path retainedCopyDir) {
            this.events = new ArrayList<>(events);
            this.waitCpDirPath = waitCpDir == null ? null : waitCpDir.toString();
            this.retainedCopyDirPath = retainedCopyDir == null ? null : retainedCopyDir.toString();
        }

        @Override public Boundedness getBoundedness() { return Boundedness.BOUNDED; }
        @Override public SplitEnumerator<GatedCheckpointSource.IdxSplit, Boolean> createEnumerator(
                SplitEnumeratorContext<GatedCheckpointSource.IdxSplit> ctx) {
            return new GatedCheckpointSource.EnumImpl(ctx, false);
        }
        @Override public SplitEnumerator<GatedCheckpointSource.IdxSplit, Boolean> restoreEnumerator(
                SplitEnumeratorContext<GatedCheckpointSource.IdxSplit> ctx, Boolean cp) {
            return new GatedCheckpointSource.EnumImpl(ctx, Boolean.TRUE.equals(cp));
        }
        @Override public SimpleVersionedSerializer<GatedCheckpointSource.IdxSplit> getSplitSerializer() {
            return new GatedCheckpointSource<>(events, -1, 0L).getSplitSerializer();
        }
        @Override public SimpleVersionedSerializer<Boolean> getEnumeratorCheckpointSerializer() {
            return new GatedCheckpointSource<>(events, -1, 0L).getEnumeratorCheckpointSerializer();
        }

        @Override
        public SourceReader<UnifiedEvent, GatedCheckpointSource.IdxSplit> createReader(SourceReaderContext ctx) {
            return new SourceReader<>() {
                private GatedCheckpointSource.IdxSplit split;
                private boolean noMore;
                private boolean allSnapshotted;
                private boolean checkpointCompletedAfterAll;

                @Override public void start() { ctx.sendSplitRequest(); }

                @Override
                public InputStatus pollNext(ReaderOutput<UnifiedEvent> out) throws Exception {
                    if (split == null) {
                        return noMore ? InputStatus.END_OF_INPUT : InputStatus.NOTHING_AVAILABLE;
                    }
                    if (split.idx < events.size()) {
                        out.collect(events.get(split.idx++));
                        return split.idx < events.size() ? InputStatus.MORE_AVAILABLE : InputStatus.NOTHING_AVAILABLE;
                    }
                    if (waitCpDirPath != null && !checkpointCompletedAfterAll) {
                        Thread.sleep(30L);
                        return InputStatus.NOTHING_AVAILABLE;
                    }
                    return InputStatus.END_OF_INPUT;
                }

                @Override
                public List<GatedCheckpointSource.IdxSplit> snapshotState(long checkpointId) {
                    if (split == null) return Collections.emptyList();
                    if (split.idx >= events.size()) {
                        allSnapshotted = true;
                    }
                    return List.of(new GatedCheckpointSource.IdxSplit(split.idx));
                }

                @Override
                public void notifyCheckpointComplete(long checkpointId) {
                    if (allSnapshotted && !checkpointCompletedAfterAll && waitCpDirPath != null) {
                        Path cpRoot = Path.of(waitCpDirPath);
                        try (var walk = Files.walk(cpRoot)) {
                            if (walk.anyMatch(p -> p.getFileName().toString().equals("_metadata"))) {
                                if (retainedCopyDirPath != null) {
                                    copyDirectoryTree(cpRoot, Path.of(retainedCopyDirPath));
                                }
                                checkpointCompletedAfterAll = true;
                            }
                        } catch (IOException ignored) {
                        }
                    }
                }

                @Override public CompletableFuture<Void> isAvailable() { return CompletableFuture.completedFuture(null); }
                @Override public void addSplits(List<GatedCheckpointSource.IdxSplit> s) {
                    if (s != null && !s.isEmpty()) this.split = s.get(0);
                }
                @Override public void notifyNoMoreSplits() { this.noMore = true; }
                @Override public void close() {}
            };
        }
    }
}
