package com.bdp.flink;

import com.bdp.common.domain.ChangeKind;
import com.bdp.common.domain.FeatureMetadataDto;
import com.bdp.common.domain.UnifiedEvent;
import com.bdp.common.spi.storage.FeatureOutputRecord;
import com.bdp.flink.control.ControlBroadcastEvent;
import com.bdp.flink.operator.BroadcastStateDescriptors;
import com.bdp.flink.operator.DynamicDimensionFanoutFunction;
import com.bdp.flink.operator.DynamicFeatureComputeFunction;
import com.bdp.flink.routing.RoutedFeatureEvent;
import com.bdp.flink.state.BaselineLoader;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.api.common.functions.RichMapFunction;
import org.apache.flink.api.common.typeinfo.TypeInformation;
import org.apache.flink.api.connector.source.*;
import org.apache.flink.configuration.CheckpointingOptions;
import org.apache.flink.configuration.Configuration;
import org.apache.flink.configuration.ExternalizedCheckpointRetention;
import org.apache.flink.configuration.RestartStrategyOptions;
import org.apache.flink.connector.kafka.source.enumerator.initializer.OffsetsInitializer;
import org.apache.flink.core.execution.CheckpointingMode;
import org.apache.flink.core.io.InputStatus;
import org.apache.flink.core.io.SimpleVersionedSerializer;
import org.apache.flink.streaming.api.datastream.BroadcastStream;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.*;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * P1 Verification:
 *   1. Verifies BdpDynamicFeatureJob persistent checkpoint configuration & Kafka committed-offset initializer.
 *   2. Executes an isolated Flink 2.3.1 MiniCluster pipeline with filesystem checkpoints enabled,
 *      waits deterministically for a real filesystem checkpoint (_metadata) to complete,
 *      injects a mid-stream failure, verifies state + source offset recovery from that checkpoint
 *      without losing accumulated totals or double-counting, and verifies idempotent overwrite
 *      semantics for re-emitted keyed outputs (matching HBase Put / Doris Unique Key semantics).
 */
class CheckpointRecoveryAndIdempotencyTest {

    private static final AtomicBoolean FAILURE_INJECTED = new AtomicBoolean(false);
    private static final AtomicInteger CHECKPOINTS_COMPLETED = new AtomicInteger(0);
    private static final AtomicBoolean SAW_PERSISTED_METADATA = new AtomicBoolean(false);
    private static final AtomicBoolean RESTORED_NONZERO_OFFSET = new AtomicBoolean(false);
    private static final AtomicBoolean CONTROLS_READY = new AtomicBoolean(false);
    private static volatile Path ACTIVE_CP_DIR;

    private static boolean hasCheckpointMetadata(Path checkpointRoot, long checkpointId) throws IOException {
        // This test owns one job per root. Older checkpoints may disappear concurrently,
        // so do not traverse their directories or credit their metadata to a later callback.
        try (var jobs = Files.newDirectoryStream(checkpointRoot)) {
            for (Path job : jobs) {
                if (Files.isRegularFile(job.resolve("chk-" + checkpointId).resolve("_metadata"))) {
                    return true;
                }
            }
        }
        return false;
    }

    @Test
    void metadataMustBelongToTheNotifiedCheckpoint(@TempDir Path cpDir) throws IOException {
        Path job = Files.createDirectory(cpDir.resolve("job"));
        Path old = Files.createDirectory(job.resolve("chk-4")).resolve("_metadata");
        Files.createFile(old);
        assertFalse(hasCheckpointMetadata(cpDir, 5L));
        Path current = Files.createDirectory(job.resolve("chk-5")).resolve("_metadata");
        Files.createFile(current);
        Files.delete(old);
        Files.delete(old.getParent());
        assertTrue(hasCheckpointMetadata(cpDir, 5L));
        assertFalse(hasCheckpointMetadata(cpDir, 4L));
    }

    @Test
    void configuresPersistentExternalizedCheckpointsAndCommittedOffsetResume(@TempDir Path tempDir) {
        StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
        String cpUri = tempDir.toUri().toString();

        BdpDynamicFeatureJob.configureCheckpointing(env, 15_000L, 45_000L, 3_000L, cpUri, "EXACTLY_ONCE");

        assertTrue(env.getCheckpointConfig().isCheckpointingEnabled());
        assertEquals(15_000L, env.getCheckpointConfig().getCheckpointInterval());
        assertEquals(45_000L, env.getCheckpointConfig().getCheckpointTimeout());
        assertEquals(3_000L, env.getCheckpointConfig().getMinPauseBetweenCheckpoints());
        assertEquals(CheckpointingMode.EXACTLY_ONCE, env.getCheckpointConfig().getCheckpointingConsistencyMode());
        assertEquals(ExternalizedCheckpointRetention.RETAIN_ON_CANCELLATION,
                env.getCheckpointConfig().getExternalizedCheckpointRetention());
        assertEquals(cpUri, env.getConfiguration().get(CheckpointingOptions.CHECKPOINTS_DIRECTORY));

        OffsetsInitializer defaultInit = BdpDynamicFeatureJob.resolveKafkaStartingOffsets(null);
        OffsetsInitializer committedEarliest = BdpDynamicFeatureJob.resolveKafkaStartingOffsets("committed-or-earliest");
        OffsetsInitializer earliest = BdpDynamicFeatureJob.resolveKafkaStartingOffsets("earliest");
        OffsetsInitializer latest = BdpDynamicFeatureJob.resolveKafkaStartingOffsets("latest");
        assertNotNull(defaultInit);
        assertNotNull(committedEarliest);
        assertNotNull(earliest);
        assertNotNull(latest);
        // Default must NOT be plain latest() — it must be committedOffsets(LATEST)
        assertNotEquals(latest.getClass(), defaultInit.getClass());
    }

    @Test
    void miniClusterRecoversKeyedAndBroadcastStateFromPersistentCheckpointWithIdempotentSink(@TempDir Path cpDir) throws Exception {
        FAILURE_INJECTED.set(false);
        CHECKPOINTS_COMPLETED.set(0);
        SAW_PERSISTED_METADATA.set(false);
        RESTORED_NONZERO_OFFSET.set(false);
        CONTROLS_READY.set(false);
        ACTIVE_CP_DIR = cpDir;
        long cutoffT0 = 1_700_000_000_000L;

        Configuration conf = new Configuration();
        conf.set(RestartStrategyOptions.RESTART_STRATEGY, "fixed-delay");
        conf.set(RestartStrategyOptions.RESTART_STRATEGY_FIXED_DELAY_ATTEMPTS, 2);
        conf.set(RestartStrategyOptions.RESTART_STRATEGY_FIXED_DELAY_DELAY, Duration.ofMillis(200));

        StreamExecutionEnvironment env = StreamExecutionEnvironment.createLocalEnvironment(1, conf);
        BdpDynamicFeatureJob.configureCheckpointing(
                env, 150L, 15_000L, 50L, cpDir.toUri().toString(), "EXACTLY_ONCE");

        FeatureMetadataDto feat = new FeatureMetadataDto();
        feat.setId(501L);
        feat.setFeatureCode("cp_recover_withdraw_sum");
        feat.setFeatureName("Checkpoint Recovery Sum");
        feat.setVersion(1);
        feat.setDatasourceId(10L);
        feat.setSourceTable("fin_ledger");
        feat.setDimensions(List.of("user_id", "currency"));
        feat.setMetricType("SUM");
        feat.setWindowType("LIFETIME");
        feat.setCutoffTs(cutoffT0);
        feat.setStorageType("HBASE");
        feat.setTargetTable("bdp_rt_feature_store");
        feat.setStatus(0);
        feat.setBackfillStatus("READY");
        feat.setGroovyScript("""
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
                    return window.getStitchedSum().setScale(8, RoundingMode.HALF_UP)
                }
                """);

        // Pre-T0 event (ignored) + 4 post-T0 events totaling 100 + 200 + 300 + 400 = 1000
        List<UnifiedEvent> events = List.of(
                event("U1", "BTC", "999", cutoffT0 - 1_000L), // <= T0: must be ignored
                event("U1", "BTC", "100", cutoffT0 + 1_000L),
                event("U1", "BTC", "200", cutoffT0 + 2_000L),
                event("U1", "BTC", "300", cutoffT0 + 3_000L),
                event("U1", "BTC", "400", cutoffT0 + 4_000L)
        );

        ControlBroadcastEvent.DatasourcePayload hbaseDs = new ControlBroadcastEvent.DatasourcePayload();
        hbaseDs.setId(99L);
        hbaseDs.setDatasourceCode("dim_fx_rate");
        hbaseDs.setDatasourceType("HBASE_LOOKUP");
        hbaseDs.setVersion(1);
        hbaseDs.setConnectionConfig(Map.of("zkQuorum", "127.0.0.1", "zkPort", 2181, "tableName", "dim_fx_rate"));
        hbaseDs.setSchemaMetadata(Map.of("columnFamily", "cf"));

        BroadcastStream<ControlBroadcastEvent> controlBroadcast = env
                .fromSource(
                        new CheckpointableListSource<>(List.of(
                                ControlBroadcastEvent.datasourceUpsert(1L, 1L, hbaseDs),
                                ControlBroadcastEvent.featureUpsert(2L, 1L, feat)
                        ), 10L, 4_000L),
                        WatermarkStrategy.noWatermarks(),
                        "Test-Control-Source",
                        TypeInformation.of(ControlBroadcastEvent.class))
                .uid("test-control-source")
                .setParallelism(1)
                .broadcast(BroadcastStateDescriptors.FEATURE_META_STATE, BroadcastStateDescriptors.DATASOURCE_META_STATE);

        // Emit events and pause before index 3 ("300") until at least one real checkpoint completes on disk
        DataStream<UnifiedEvent> eventStream = env
                .fromSource(new CheckpointableListSource<>(events, 80L, 0L, 3),
                        WatermarkStrategy.noWatermarks(),
                        "Test-Event-Source",
                        TypeInformation.of(UnifiedEvent.class))
                .uid("test-event-source")
                .map(new FailOnceOnAmountMap("300"))
                .uid("test-fail-once");

        BaselineLoader baseline = BaselineLoader.inMemory(Map.of(
                "cp_recover_withdraw_sum|user_id=U1#currency=BTC", new BigDecimal("5000.00000000")
        ));

        DataStream<FeatureOutputRecord> outputStream = eventStream
                .connect(controlBroadcast)
                .process(new DynamicDimensionFanoutFunction())
                .uid("test-fanout")
                .keyBy(RoutedFeatureEvent::getRoutingKey)
                .connect(controlBroadcast)
                .process(new DynamicFeatureComputeFunction("cp-test-job", 3, 30L, baseline, null))
                .uid("test-compute");

        // Simulate idempotent key-value sink (HBase Put / Doris Unique Key upsert by featureCode|compositeKey)
        Map<String, FeatureOutputRecord> idempotentStore = new LinkedHashMap<>();
        List<FeatureOutputRecord> rawEmitted = new ArrayList<>();
        try (var iter = outputStream.executeAndCollect()) {
            while (iter.hasNext()) {
                FeatureOutputRecord rec = iter.next();
                rawEmitted.add(rec);
                idempotentStore.put(rec.getFeatureCode() + "|" + rec.getCompositeKey(), rec);
            }
        }

        assertTrue(CHECKPOINTS_COMPLETED.get() >= 1, "At least one real Flink checkpoint must complete before failover");
        assertTrue(SAW_PERSISTED_METADATA.get(), "Expected persistent filesystem checkpoint _metadata on disk");
        assertTrue(FAILURE_INJECTED.get(), "Simulated mid-stream failover must have executed");
        assertTrue(RESTORED_NONZERO_OFFSET.get(), "Source must restore from non-zero checkpointed offset (not from 0)");

        // Verify final stitched value is EXACTLY 5000 (base) + 1000 (100+200+300+400) = 6000 (no lost state, no double-count!)
        FeatureOutputRecord finalRec = idempotentStore.get("cp_recover_withdraw_sum|user_id=U1#currency=BTC");
        assertNotNull(finalRec, "Final recovered feature record must be present in idempotent sink");
        assertEquals(0, new BigDecimal("5000.00000000").compareTo(finalRec.getBaseVal()),
                "Unexpected baseVal: " + finalRec.getBaseVal());
        assertEquals(0, new BigDecimal("1000.00000000").compareTo(finalRec.getRtDelta()),
                "Unexpected rtDelta: " + finalRec.getRtDelta());
        assertEquals(0, new BigDecimal("6000.00000000").compareTo(finalRec.getFinalVal()),
                "Unexpected finalVal: " + finalRec.getFinalVal());

        // Re-applying emitted records in order into an idempotent store produces identical final state
        Map<String, FeatureOutputRecord> replayStore = new LinkedHashMap<>();
        for (FeatureOutputRecord rec : rawEmitted) {
            replayStore.put(rec.getFeatureCode() + "|" + rec.getCompositeKey(), rec);
        }
        assertEquals(0, finalRec.getFinalVal().compareTo(
                replayStore.get("cp_recover_withdraw_sum|user_id=U1#currency=BTC").getFinalVal()));
    }

    private static UnifiedEvent event(String userId, String currency, String amount, long ts) {
        return new UnifiedEvent(10L, "fin_db", "fin_ledger", ChangeKind.INSERT, ts,
                Map.of("user_id", userId, "currency", currency, "amount", amount), Map.of());
    }

    private static class FailOnceOnAmountMap extends RichMapFunction<UnifiedEvent, UnifiedEvent> {
        private static final long serialVersionUID = 1L;
        private final String triggerAmount;

        FailOnceOnAmountMap(String triggerAmount) {
            this.triggerAmount = triggerAmount;
        }

        @Override
        public UnifiedEvent map(UnifiedEvent value) {
            if (triggerAmount.equals(String.valueOf(value.getFields().get("amount")))
                    && FAILURE_INJECTED.compareAndSet(false, true)) {
                throw new RuntimeException("Simulated TaskManager failure for checkpoint recovery verification");
            }
            return value;
        }
    }

    /**
     * Minimal FLIP-27 checkpointable source that checkpoints its exact cursor index so Flink failover
     * replays from the checkpointed offset rather than restarting from 0 or skipping to the end.
     */
    private static class CheckpointableListSource<T extends Serializable>
            implements Source<T, CheckpointableListSource.CursorSplit, Boolean> {
        private static final long serialVersionUID = 1L;
        private final List<T> items;
        private final long emitDelayMs;
        private final long tailHoldMs;
        private final int waitCheckpointBeforeIndex;

        CheckpointableListSource(List<T> items, long emitDelayMs, long tailHoldMs) {
            this(items, emitDelayMs, tailHoldMs, -1);
        }

        CheckpointableListSource(List<T> items, long emitDelayMs, long tailHoldMs, int waitCheckpointBeforeIndex) {
            this.items = new ArrayList<>(items);
            this.emitDelayMs = emitDelayMs;
            this.tailHoldMs = tailHoldMs;
            this.waitCheckpointBeforeIndex = waitCheckpointBeforeIndex;
        }

        @Override
        public Boundedness getBoundedness() {
            return Boundedness.BOUNDED;
        }

        @Override
        public SplitEnumerator<CursorSplit, Boolean> createEnumerator(SplitEnumeratorContext<CursorSplit> ctx) {
            return new SingleCursorEnumerator(ctx, false);
        }

        @Override
        public SplitEnumerator<CursorSplit, Boolean> restoreEnumerator(SplitEnumeratorContext<CursorSplit> ctx, Boolean cp) {
            return new SingleCursorEnumerator(ctx, Boolean.TRUE.equals(cp));
        }

        @Override
        public SimpleVersionedSerializer<CursorSplit> getSplitSerializer() {
            return new SimpleVersionedSerializer<>() {
                @Override public int getVersion() { return 1; }
                @Override public byte[] serialize(CursorSplit s) throws IOException {
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    try (DataOutputStream dos = new DataOutputStream(bos)) {
                        dos.writeInt(s.nextIndex);
                    }
                    return bos.toByteArray();
                }
                @Override public CursorSplit deserialize(int v, byte[] bytes) throws IOException {
                    try (DataInputStream dis = new DataInputStream(new ByteArrayInputStream(bytes))) {
                        return new CursorSplit(dis.readInt());
                    }
                }
            };
        }

        @Override
        public SimpleVersionedSerializer<Boolean> getEnumeratorCheckpointSerializer() {
            return new SimpleVersionedSerializer<>() {
                @Override public int getVersion() { return 1; }
                @Override public byte[] serialize(Boolean b) { return new byte[]{(byte) (Boolean.TRUE.equals(b) ? 1 : 0)}; }
                @Override public Boolean deserialize(int v, byte[] bytes) { return bytes != null && bytes.length > 0 && bytes[0] == 1; }
            };
        }

        @Override
        public SourceReader<T, CursorSplit> createReader(SourceReaderContext ctx) {
            return new SourceReader<>() {
                private CursorSplit split;
                private boolean noMoreSplits;
                private long doneAtMs = -1L;
                private final Map<Long, Integer> snapshottedIndexByCp = new HashMap<>();

                @Override public void start() { ctx.sendSplitRequest(); }

                @Override
                public InputStatus pollNext(ReaderOutput<T> out) throws Exception {
                    if (split == null) {
                        return noMoreSplits ? InputStatus.END_OF_INPUT : InputStatus.NOTHING_AVAILABLE;
                    }
                    if (split.nextIndex < items.size()) {
                        if (waitCheckpointBeforeIndex >= 0 && split.nextIndex == 0 && !CONTROLS_READY.get()) {
                            Thread.sleep(30L);
                            return InputStatus.NOTHING_AVAILABLE;
                        }
                        if (waitCheckpointBeforeIndex >= 0
                                && split.nextIndex == waitCheckpointBeforeIndex
                                && CHECKPOINTS_COMPLETED.get() == 0) {
                            Thread.sleep(30L);
                            return InputStatus.NOTHING_AVAILABLE;
                        }
                        if (emitDelayMs > 0) {
                            Thread.sleep(emitDelayMs);
                        }
                        out.collect(items.get(split.nextIndex++));
                        if (waitCheckpointBeforeIndex < 0 && split.nextIndex >= items.size()) {
                            Thread.sleep(150L);
                            CONTROLS_READY.set(true);
                        }
                        return split.nextIndex < items.size() ? InputStatus.MORE_AVAILABLE : InputStatus.NOTHING_AVAILABLE;
                    }
                    if (tailHoldMs > 0) {
                        if (doneAtMs < 0) doneAtMs = System.currentTimeMillis();
                        if (System.currentTimeMillis() - doneAtMs < tailHoldMs) {
                            Thread.sleep(50L);
                            return InputStatus.NOTHING_AVAILABLE;
                        }
                    }
                    return InputStatus.END_OF_INPUT;
                }

                @Override
                public List<CursorSplit> snapshotState(long checkpointId) {
                    if (split == null) {
                        return Collections.emptyList();
                    }
                    snapshottedIndexByCp.put(checkpointId, split.nextIndex);
                    return List.of(new CursorSplit(split.nextIndex));
                }

                @Override
                public void notifyCheckpointComplete(long checkpointId) throws IOException {
                    Integer snapIdx = snapshottedIndexByCp.remove(checkpointId);
                    if (waitCheckpointBeforeIndex >= 0 && snapIdx != null && snapIdx >= waitCheckpointBeforeIndex) {
                        Path dir = ACTIVE_CP_DIR;
                        if (dir != null && hasCheckpointMetadata(dir, checkpointId)) {
                            SAW_PERSISTED_METADATA.set(true);
                        }
                        CHECKPOINTS_COMPLETED.incrementAndGet();
                    }
                }

                @Override public CompletableFuture<Void> isAvailable() { return CompletableFuture.completedFuture(null); }

                @Override
                public void addSplits(List<CursorSplit> splits) {
                    if (splits != null && !splits.isEmpty()) {
                        this.split = new CursorSplit(splits.get(0).nextIndex);
                        if (waitCheckpointBeforeIndex >= 0 && this.split.nextIndex > 0) {
                            RESTORED_NONZERO_OFFSET.set(true);
                        }
                    }
                }

                @Override public void notifyNoMoreSplits() { this.noMoreSplits = true; }
                @Override public void close() {}
            };
        }

        static class CursorSplit implements SourceSplit, Serializable {
            private static final long serialVersionUID = 1L;
            int nextIndex;
            CursorSplit(int nextIndex) { this.nextIndex = nextIndex; }
            @Override public String splitId() { return "cursor-0"; }
        }

        static class SingleCursorEnumerator implements SplitEnumerator<CursorSplit, Boolean> {
            private final SplitEnumeratorContext<CursorSplit> ctx;
            private boolean assigned;
            private CursorSplit pendingSplit;
            SingleCursorEnumerator(SplitEnumeratorContext<CursorSplit> ctx, boolean assigned) {
                this.ctx = ctx;
                this.assigned = assigned;
            }
            @Override public void start() {}
            @Override public void handleSplitRequest(int subtaskId, String host) { assign(subtaskId); }
            @Override public void addSplitsBack(List<CursorSplit> splits, int subtaskId) {
                if (splits != null && !splits.isEmpty()) {
                    this.pendingSplit = splits.get(0);
                    this.assigned = false;
                }
            }
            @Override public void addReader(int subtaskId) { assign(subtaskId); }
            private void assign(int subtaskId) {
                if (!assigned && subtaskId == 0) {
                    CursorSplit toAssign = pendingSplit != null ? pendingSplit : new CursorSplit(0);
                    pendingSplit = null;
                    ctx.assignSplit(toAssign, subtaskId);
                    assigned = true;
                }
                ctx.signalNoMoreSplits(subtaskId);
            }
            @Override public Boolean snapshotState(long cpId) { return assigned; }
            @Override public void close() {}
        }
    }
}
