package com.bdp.flink.operator;

import com.bdp.common.domain.FeatureMetadataDto;
import com.bdp.common.domain.UnifiedEvent;
import com.bdp.common.dto.flink.FeatureLoadAckRequestDto;
import com.bdp.common.dto.flink.FlinkBootstrapSpecDto;
import com.bdp.common.dto.flink.FlinkMetadataSnapshotDto;
import com.bdp.common.dto.flink.ResolvedStorageSpecDto;
import com.bdp.common.spi.accumulator.AccumulatorPlugin;
import com.bdp.common.spi.accumulator.AccumulatorRegistry;
import com.bdp.common.spi.accumulator.AccumulatorState;
import com.bdp.common.spi.lookup.DimensionLookupRegistry;
import com.bdp.common.spi.storage.FeatureOutputRecord;
import com.bdp.flink.accumulator.BuiltInAccumulators;
import com.bdp.flink.accumulator.TimeBucketWindowView;
import com.bdp.flink.callback.FeatureAckReporter;
import com.bdp.flink.callback.FeatureLoadAckClient;
import com.bdp.flink.control.ControlBroadcastEvent;
import com.bdp.flink.control.FeatureDefinitionFingerprint;
import com.bdp.flink.control.ControlPlaneClientConfig;
import com.bdp.flink.control.CutoverPlan;
import com.bdp.flink.control.WorkloadSession;
import com.bdp.flink.control.ControlPlaneTransientException;
import com.bdp.flink.state.ClusterAwareBaselineLoader;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.bdp.flink.control.TransientRuntimeCredentialManager;
import com.bdp.flink.lookup.HBaseLookupProvider;
import com.bdp.flink.routing.RoutedFeatureEvent;
import com.bdp.flink.script.FeatureScriptManager;
import com.bdp.flink.script.GroovySandboxEngine;
import com.bdp.flink.script.UnifiedEventRow;
import com.bdp.flink.state.BaselineLoader;
import org.apache.flink.api.common.functions.OpenContext;
import org.apache.flink.api.common.state.BroadcastState;
import org.apache.flink.api.common.state.CheckpointListener;
import org.apache.flink.api.common.state.ListState;
import org.apache.flink.api.common.state.ListStateDescriptor;
import org.apache.flink.api.common.state.MapState;
import org.apache.flink.api.common.state.MapStateDescriptor;
import org.apache.flink.api.common.state.ReadOnlyBroadcastState;
import org.apache.flink.api.common.state.StateTtlConfig;
import org.apache.flink.api.common.state.ValueState;
import org.apache.flink.api.common.state.ValueStateDescriptor;
import org.apache.flink.api.common.typeinfo.BasicTypeInfo;
import org.apache.flink.api.common.typeinfo.TypeInformation;
import org.apache.flink.metrics.Counter;
import org.apache.flink.runtime.state.FunctionInitializationContext;
import org.apache.flink.runtime.state.KeyGroupRangeAssignment;
import org.apache.flink.runtime.state.FunctionSnapshotContext;
import org.apache.flink.streaming.api.checkpoint.CheckpointedFunction;
import org.apache.flink.streaming.api.functions.co.KeyedBroadcastProcessFunction;
import org.apache.flink.util.Collector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Stateful multi-dimension feature computation operator supporting both legacy v1 pipelines and
 * v2 multi-environment cutover, credential lifecycle, and readiness gates:
 * <ul>
 *   <li>{@code open()} Cold-Start &amp; TaskManager Failover Gate via
 *       {@link TransientRuntimeCredentialManager#ensureInitialSnapshotLoaded}.</li>
 *   <li>Divergent {@code R2} Cutover Rule: ONLY {@code LIFETIME} features apply the
 *       {@code eventTimeMs <= cutoffTs} ignore guard (while still advancing partition catch-up
 *       offsets); {@code ROLLING} / {@code TUMBLING} / {@code PERIOD_COMPARE} features reconstruct
 *       pre-cutover and post-cutover time buckets. The launch replay floor applies only to
 *       bootstrap windows. Hot windows expire buckets relative to each key's window end.</li>
 *   <li>{@code endOffsetsAtLaunch} Catch-Up + Post-Catch-Up Checkpoint Readiness Gate ({@code R2}):
 *       features remain {@code REPLAYING} (or {@code WARMING_UP} if {@code retentionInsufficient})
 *       across early checkpoints and transition to {@code ONLINE} (or {@code WARMING_UP}) ONLY inside
 *       {@link #notifyCheckpointComplete(long)} for a checkpoint snapshotted AFTER all partitions
 *       reach {@code endOffsetsAtLaunch}.</li>
 * </ul>
 */
public class DynamicFeatureComputeFunction
        extends KeyedBroadcastProcessFunction<String, RoutedFeatureEvent, ControlBroadcastEvent, FeatureOutputRecord>
        implements CheckpointedFunction, CheckpointListener {
    private static final long serialVersionUID = 1L;
    private static final Logger LOG = LoggerFactory.getLogger(DynamicFeatureComputeFunction.class);
    // YOY needs thirteen 30-day buckets plus a margin for delayed events and recovery.
    public static final long MIN_WINDOW_TTL_DAYS = 400L;

    /**
     * Secret-free v2 cutover and control-plane options serialized into {@link DynamicFeatureComputeFunction}.
     */
    public static class V2RuntimeOptions implements Serializable {
        private static final long serialVersionUID = 1L;

        private String executionRunId = UUID.randomUUID().toString();
        private Long attemptId;
        private ControlPlaneClientConfig controlPlaneClientConfig;
        private Long cutoverTs;
        private long maxOutOfOrdernessMs;
        private long maxWindowLookbackMs;
        private int fanoutMaxEventsPerPartition = 10_000;
        private long fanoutLookbackMs = 86_400_000L;

        public int getFanoutMaxEventsPerPartition() { return fanoutMaxEventsPerPartition; }
        public void setFanoutMaxEventsPerPartition(int limit) {
            if (limit <= 0) throw new IllegalArgumentException("Positive buffer capacity required");
            fanoutMaxEventsPerPartition = limit;
        }
        public long getFanoutLookbackMs() { return fanoutLookbackMs; }
        public void setFanoutLookbackMs(long duration) {
            if (duration <= 0) throw new IllegalArgumentException("Positive buffer duration required");
            fanoutLookbackMs = duration;
        }
        private Map<String, Long> endOffsetsAtLaunch = new LinkedHashMap<>();
        private boolean retentionInsufficient;
        private FeatureAckReporter ackReporter;
        private long pollIntervalMs = 5000L;
        private String sourceIdentity = "";
        private Set<Long> subscribedDatasourceIds;
        private final Map<String, Long> datasourceByTopic = new LinkedHashMap<>();

        public V2RuntimeOptions() {
        }

        public static V2RuntimeOptions fromBootstrapSpec(FlinkBootstrapSpecDto spec,
                                                         ControlPlaneClientConfig clientConfig) {
            V2RuntimeOptions opts = new V2RuntimeOptions();
            if (clientConfig != null) {
                opts.setControlPlaneClientConfig(clientConfig);
                opts.setAttemptId(clientConfig.getAttemptId());
                opts.setAckReporter(FeatureAckReporter.fromControlPlane(clientConfig));
            }
            if (spec != null) {
                CutoverPlan.validate(spec);
                opts.subscribedDatasourceIds = CutoverPlan.subscribedDatasourceIds(spec);
                for (var binding : spec.getTopicBindings())
                    opts.datasourceByTopic.put(binding.getTopic().trim(), binding.getDatasourceId());
                opts.sourceIdentity = spec.getJobId() + "/" + spec.getKafkaClusterCode() + "/" + spec.getKafkaConfigVersion();
                opts.sourceIdentity += "/" + spec.getTopicBindings().stream()
                        .map(b -> b.getTopic().trim() + "=" + b.getDatasourceId()).sorted().toList();
                if (spec.getPollIntervalMs() > 0) opts.pollIntervalMs = spec.getPollIntervalMs();
                if (spec.getAttemptId() > 0L) {
                    opts.setAttemptId(spec.getAttemptId());
                }
                opts.setCutoverTs(spec.getCutoverTs());
                opts.setMaxOutOfOrdernessMs(spec.getMaxOutOfOrdernessMs());
                opts.setMaxWindowLookbackMs(spec.getMaxWindowLookbackMs());
                opts.setEndOffsetsAtLaunch(spec.getEndOffsetsAtLaunch());
                opts.setRetentionInsufficient(spec.isRetentionInsufficient());
            }
            return opts;
        }

        boolean acceptsSource(FeatureMetadataDto meta) {
            // Only legacy/manual topologies without a bootstrap have no subscription contract.
            return subscribedDatasourceIds == null || (meta.getDatasourceId() != null
                    && subscribedDatasourceIds.contains(meta.getDatasourceId()));
        }

        public String getExecutionRunId() {
            return executionRunId;
        }

        public V2RuntimeOptions setExecutionRunId(String executionRunId) {
            this.executionRunId = (executionRunId == null || executionRunId.isBlank())
                    ? UUID.randomUUID().toString()
                    : executionRunId.trim();
            return this;
        }

        public Long getAttemptId() {
            return attemptId;
        }

        public V2RuntimeOptions setAttemptId(Long attemptId) {
            this.attemptId = attemptId;
            return this;
        }

        public ControlPlaneClientConfig getControlPlaneClientConfig() {
            return controlPlaneClientConfig;
        }

        public V2RuntimeOptions setControlPlaneClientConfig(ControlPlaneClientConfig controlPlaneClientConfig) {
            this.controlPlaneClientConfig = controlPlaneClientConfig;
            return this;
        }

        public Long getCutoverTs() {
            return cutoverTs;
        }

        public V2RuntimeOptions setCutoverTs(Long cutoverTs) {
            this.cutoverTs = cutoverTs;
            return this;
        }

        public long getMaxOutOfOrdernessMs() {
            return maxOutOfOrdernessMs;
        }

        public V2RuntimeOptions setMaxOutOfOrdernessMs(long maxOutOfOrdernessMs) {
            this.maxOutOfOrdernessMs = Math.max(0L, maxOutOfOrdernessMs);
            return this;
        }

        public long getMaxWindowLookbackMs() {
            return maxWindowLookbackMs;
        }

        public V2RuntimeOptions setMaxWindowLookbackMs(long maxWindowLookbackMs) {
            this.maxWindowLookbackMs = Math.max(0L, maxWindowLookbackMs);
            return this;
        }

        public Map<String, Long> getEndOffsetsAtLaunch() {
            return endOffsetsAtLaunch;
        }

        public V2RuntimeOptions setEndOffsetsAtLaunch(Map<String, Long> endOffsetsAtLaunch) {
            this.endOffsetsAtLaunch = endOffsetsAtLaunch == null
                    ? new LinkedHashMap<>()
                    : new LinkedHashMap<>(endOffsetsAtLaunch);
            return this;
        }

        public boolean isRetentionInsufficient() {
            return retentionInsufficient;
        }

        public V2RuntimeOptions setRetentionInsufficient(boolean retentionInsufficient) {
            this.retentionInsufficient = retentionInsufficient;
            return this;
        }

        public FeatureAckReporter getAckReporter() {
            return ackReporter;
        }

        public V2RuntimeOptions setAckReporter(FeatureAckReporter ackReporter) {
            this.ackReporter = ackReporter;
            return this;
        }
    }

    public static class PartitionOffsetProgress implements Serializable {
        private static final long serialVersionUID = 1L;
        private String topicPartition;
        private long maxOffset;
        private String owner;

        public String getOwner() { return owner; }
        public void setOwner(String owner) { this.owner = owner; }

        public PartitionOffsetProgress() {
        }

        public PartitionOffsetProgress(String topicPartition, long maxOffset) {
            this.topicPartition = topicPartition;
            this.maxOffset = maxOffset;
        }

        public String getTopicPartition() {
            return topicPartition;
        }

        public void setTopicPartition(String topicPartition) {
            this.topicPartition = topicPartition;
        }

        public long getMaxOffset() {
            return maxOffset;
        }

        public void setMaxOffset(long maxOffset) {
            this.maxOffset = maxOffset;
        }
    }

    public static class CatchupGateSnapshot implements Serializable {
        private static final long serialVersionUID = 1L;
        private long firstCaughtUpCheckpointId = -1L;
        private boolean onlineAckDelivered = false;
        private long completedCatchupCheckpointId = -1L;
        private long totalLateDroppedEvents = 0L;

        private String owner;
        private String pendingAcks;
        private String featureCheckpoints;
        private String coverage;
        private Map<Long, Long> lastActivationEpochByFeature;
        private Map<Long, String> activeSignatureByFeature;
        private Map<Long, String> circuitBrokenSignatureByFeature;
        private Map<Long, Long> broadcastEpochByFeature;
        private Map<Long, Integer> broadcastActiveByFeature;
        private long[] unconfirmedRestoredFeatures;
        private FeatureOutputRecord[] heldQuarantinedOutputs;
        public FeatureOutputRecord[] getHeldQuarantinedOutputs() { return heldQuarantinedOutputs; }
        public void setHeldQuarantinedOutputs(FeatureOutputRecord[] outputs) { heldQuarantinedOutputs = outputs; }
        public long[] getUnconfirmedRestoredFeatures() { return unconfirmedRestoredFeatures; }
        public void setUnconfirmedRestoredFeatures(long[] ids) { unconfirmedRestoredFeatures = ids; }
        public Map<Long, Long> getBroadcastEpochByFeature() { return broadcastEpochByFeature; }
        public void setBroadcastEpochByFeature(Map<Long, Long> epochs) { broadcastEpochByFeature = epochs; }
        public Map<Long, Integer> getBroadcastActiveByFeature() { return broadcastActiveByFeature; }
        public void setBroadcastActiveByFeature(Map<Long, Integer> versions) { broadcastActiveByFeature = versions; }
        public Map<Long, Long> getLastActivationEpochByFeature() { return lastActivationEpochByFeature; }
        public void setLastActivationEpochByFeature(Map<Long, Long> epochs) { lastActivationEpochByFeature = epochs; }
        public Map<Long, String> getActiveSignatureByFeature() { return activeSignatureByFeature; }
        public void setActiveSignatureByFeature(Map<Long, String> signatures) { activeSignatureByFeature = signatures; }
        public Map<Long, String> getCircuitBrokenSignatureByFeature() { return circuitBrokenSignatureByFeature; }
        public void setCircuitBrokenSignatureByFeature(Map<Long, String> signatures) { circuitBrokenSignatureByFeature = signatures; }

        public String getCoverage() { return coverage; }
        public void setCoverage(String value) { coverage = value; }

        public String getOwner() { return owner; }
        public void setOwner(String owner) { this.owner = owner; }
        public String getPendingAcks() { return pendingAcks; }
        public void setPendingAcks(String pendingAcks) { this.pendingAcks = pendingAcks; }
        public String getFeatureCheckpoints() { return featureCheckpoints; }
        public void setFeatureCheckpoints(String featureCheckpoints) { this.featureCheckpoints = featureCheckpoints; }

        public CatchupGateSnapshot() {
        }

        public CatchupGateSnapshot(long firstCaughtUpCheckpointId,
                                   boolean onlineAckDelivered,
                                   long completedCatchupCheckpointId,
                                   long totalLateDroppedEvents) {
            this.firstCaughtUpCheckpointId = firstCaughtUpCheckpointId;
            this.onlineAckDelivered = onlineAckDelivered;
            this.completedCatchupCheckpointId = completedCatchupCheckpointId;
            this.totalLateDroppedEvents = totalLateDroppedEvents;
        }

        public long getFirstCaughtUpCheckpointId() { return firstCaughtUpCheckpointId; }
        public void setFirstCaughtUpCheckpointId(long id) { this.firstCaughtUpCheckpointId = id; }
        public boolean isOnlineAckDelivered() { return onlineAckDelivered; }
        public void setOnlineAckDelivered(boolean delivered) { this.onlineAckDelivered = delivered; }
        public long getCompletedCatchupCheckpointId() { return completedCatchupCheckpointId; }
        public void setCompletedCatchupCheckpointId(long id) { this.completedCatchupCheckpointId = id; }
        public long getTotalLateDroppedEvents() { return totalLateDroppedEvents; }
        public void setTotalLateDroppedEvents(long count) { this.totalLateDroppedEvents = count; }
    }

    private final String jobIdOverride;
    private final int circuitBreakerThreshold;
    private final long stateTtlDays;
    private final BaselineLoader baselineLoader;
    private final FeatureLoadAckClient ackClient;
    private final V2RuntimeOptions v2Options;

    private transient MapState<Long, AccumulatorState> bucketState;
    private transient ValueState<AccumulatorState> lifetimeDeltaState;
    private static final ObjectMapper JSON = new ObjectMapper();
    private transient ValueState<Long> windowEndState;
    private transient WorkloadSession workload;
    private transient long lastDatasourceBatch;
    private transient FlinkMetadataSnapshotDto activeSnapshot;
    private transient Map<Long, FeatureLoadAckRequestDto> pendingAcks;
    private record FeatureVersion(Long attemptId, long featureId, int version, Long cutoffTs) {}
    private record WindowProgress(Map<String, Long> partitionMaxEventTime, Coverage[] coverage,
                                  boolean jointCoverage, boolean dimensionProof, boolean hotCutoffProof,
                                  Map<Long, Long> retiredEpochs, FeatureMetadataDto[] aheadDefinitions) {}
    private record Coverage(FeatureVersion feature, long bucketDurationMs, long skewMs,
                            Map<String, Long> preActivationMaxByPartition,
                            Map<String, Long> firstPostTsByPartition, Map<String, Long> maxPostTsByPartition,
                            Map<String, Long> unbufferedMaxTs, Map<String, Long> emittedFloors,
                            Map<String, Long> incompleteDimensions, boolean legacyGap) {
        Coverage {
            if (unbufferedMaxTs == null) unbufferedMaxTs = new LinkedHashMap<>();
            if (emittedFloors == null) emittedFloors = new LinkedHashMap<>();
            if (incompleteDimensions == null) incompleteDimensions = new LinkedHashMap<>();
        }

        Coverage unprovable() {
            return new Coverage(feature, bucketDurationMs, skewMs, preActivationMaxByPartition,
                    firstPostTsByPartition, maxPostTsByPartition, unbufferedMaxTs, emittedFloors,
                    incompleteDimensions, true);
        }

        void recordFilteredGap(String partition, long timestamp) {
            unbufferedMaxTs.merge(partition, timestamp, Math::max);
        }

        long gapCeiling() {
            long ceiling = Long.MIN_VALUE;
            for (var entry : preActivationMaxByPartition.entrySet()) {
                String tp = entry.getKey();
                if (unbufferedMaxTs.containsKey(tp)) continue;
                // Legacy progress-only input carries no proof of a buffered prefix.
                ceiling = Math.max(ceiling, bucketEnd(entry.getValue()));
                Long first = firstPostTsByPartition.get(tp);
                if (first != null) ceiling = Math.max(ceiling, plusSaturated(first, skewMs));
            }
            for (var gap : unbufferedMaxTs.entrySet()) {
                if (gap.getValue() == Long.MIN_VALUE) continue;
                ceiling = Math.max(ceiling, bucketEnd(gap.getValue()));
                Long first = firstPostTsByPartition.get(gap.getKey());
                if (first != null) ceiling = Math.max(ceiling, plusSaturated(first, skewMs));
            }
            return ceiling;
        }

        private long bucketEnd(long timestamp) {
            return plusSaturated(TimeBucketWindowView.computeBucketEpoch(timestamp, bucketDurationMs), bucketDurationMs);
        }

        void emitted(String dimension, long floor) {
            emittedFloors.put(dimension, floor);
            if (floor < gapCeiling()) incompleteDimensions.put(dimension, floor);
            else incompleteDimensions.remove(dimension);
        }

        boolean dimensionsComplete() {
            // Other input channels can announce a larger gap after a key went idle.
            long ceiling = gapCeiling();
            incompleteDimensions.clear();
            emittedFloors.forEach((dimension, floor) -> {
                if (floor < ceiling) incompleteDimensions.put(dimension, floor);
            });
            return !legacyGap && incompleteDimensions.isEmpty();
        }

        void observe(UnifiedEvent event) {
            long time = event.getEventTimeMs();
            if (time < 0 || (event.getSourceTopic() != null && event.getSourcePartition() == null)) return;
            String tp = partitionKey(event);
            firstPostTsByPartition.putIfAbsent(tp, time);
            maxPostTsByPartition.merge(tp, time, Math::max);
        }

        long coveredMs(Set<String> expected) {
            if (expected.isEmpty()) return 0L;
            // A dimension key can span partitions. Only their shared interval is complete.
            long jointFloor = Long.MIN_VALUE;
            long jointWatermark = Long.MAX_VALUE;
            for (String tp : expected) {
                Long first = firstPostTsByPartition.get(tp);
                if (first == null) return 0L;
                // Discard the entire pre-activation bucket, and close both edges under skew.
                long floor = plusSaturated(first, skewMs);
                Long pre = preActivationMaxByPartition.get(tp);
                if (pre != null) {
                    long epoch = TimeBucketWindowView.computeBucketEpoch(pre, bucketDurationMs);
                    floor = Math.max(floor, plusSaturated(epoch, bucketDurationMs));
                }
                long watermark = maxPostTsByPartition.get(tp) - skewMs;
                jointFloor = Math.max(jointFloor, floor);
                jointWatermark = Math.min(jointWatermark, watermark);
            }
            return jointWatermark > jointFloor ? jointWatermark - jointFloor : 0L;
        }

        private static long plusSaturated(long time, long delta) {
            return time > Long.MAX_VALUE - delta ? Long.MAX_VALUE : time + delta;
        }
    }
    private transient Map<String, Long> partitionMaxEventTime;
    private transient Map<FeatureVersion, Coverage> hotFeatures;
    private transient boolean bootstrapped;
    private transient boolean restored;
    private transient Map<Long, FeatureMetadataDto> restoredBroadcastFeatures;
    // Presence fences readiness even on an idle subtask. The list holds results, never inputs
    // that would have to be applied a second time to the checkpointed keyed state.
    private transient Map<Long, List<FeatureOutputRecord>> heldQuarantinedOutputs;
    private record FeatureCheckpoint(FeatureVersion feature, long checkpointId, Long coveredMs) {}
    private transient Map<FeatureVersion, FeatureCheckpoint> completedFeatures;
    private transient TreeMap<Long, Map<FeatureVersion, FeatureCheckpoint>> checkpointParticipants;
    private transient Map<Long, Integer> rejectedSources;
    private transient ValueState<BigDecimal> baselineValueState;
    private transient ValueState<Boolean> baselineLoadedState;
    private transient ValueState<String> stateGeneration;
    // Direct controls may trail keyBy. The broadcast cursor advances only on controls,
    // while the effective high-water mark can also advance on a stamped data row.
    private transient Map<Long, Long> broadcastEpochByFeature;
    private transient Map<Long, Integer> broadcastActiveByFeature;
    private transient Map<Long, Long> effectiveEpochByFeature;
    private transient Map<Long, Long> retiredEpochs;
    // Presence means that the effective epoch is active. REMOVE retains the high-water mark.
    private transient Map<Long, String> activeSignatureByFeature;
    private transient Map<Long, String> circuitBrokenSignatureByFeature;
    private transient ListState<PartitionOffsetProgress> unionOffsetState;
    private transient ListState<CatchupGateSnapshot> unionCatchupGateState;

    private transient DimensionLookupRegistry lookupRegistry;
    private transient HBaseLookupProvider hbaseLookupProvider;
    private transient FeatureScriptManager scriptManager;
    private transient AccumulatorRegistry accumulatorRegistry;
    private transient FeatureAckReporter effectiveAckReporter;
    private transient AutoCloseable revocationCloseHook;
    private transient Counter lateDroppedEventsCounter;

    private transient int subtaskIndex;
    private transient int totalSubtasks;
    private transient String effectiveJobId;
    private transient Long effectiveAttemptId;
    private transient Long effectiveJobCutoverTs;
    private transient Map<String, Long> effectiveEndOffsetsAtLaunch;
    private transient boolean lookupsHydratedFromBroadcast;

    private transient Map<String, Long> localConsumedOffsets;
    private transient Map<Long, FeatureMetadataDto> loadedFeatures;
    private transient Map<Long, Long> lateDroppedByFeature;
    private transient long totalLateDroppedEvents;
    private transient long firstCaughtUpCheckpointId;
    private transient boolean postCatchupCheckpointCompleted;
    private transient long completedCatchupCheckpointId;
    private transient boolean onlineAckDelivered;

    public DynamicFeatureComputeFunction(String jobIdOverride,
                                         int circuitBreakerThreshold,
                                         long stateTtlDays,
                                         BaselineLoader baselineLoader,
                                         FeatureLoadAckClient ackClient) {
        this(jobIdOverride, circuitBreakerThreshold, stateTtlDays, baselineLoader, ackClient, null);
    }

    public DynamicFeatureComputeFunction(String jobIdOverride,
                                         int circuitBreakerThreshold,
                                         long stateTtlDays,
                                         BaselineLoader baselineLoader,
                                         FeatureLoadAckClient ackClient,
                                         V2RuntimeOptions v2Options) {
        this.jobIdOverride = jobIdOverride;
        this.circuitBreakerThreshold = Math.max(1, circuitBreakerThreshold);
        this.stateTtlDays = Math.max(MIN_WINDOW_TTL_DAYS, stateTtlDays);
        this.baselineLoader = baselineLoader == null ? BaselineLoader.empty() : baselineLoader;
        this.ackClient = ackClient;
        this.v2Options = v2Options;
    }

    @Override
    public void initializeState(FunctionInitializationContext context) throws Exception {
        ensureTransientContainersInitialized();

        ListStateDescriptor<PartitionOffsetProgress> offsetDesc = new ListStateDescriptor<>(
                "bdp-v2-partition-offset-progress",
                TypeInformation.of(PartitionOffsetProgress.class)
        );
        this.unionOffsetState = context.getOperatorStateStore().getUnionListState(offsetDesc);

        ListStateDescriptor<CatchupGateSnapshot> gateDesc = new ListStateDescriptor<>(
                "bdp-v2-catchup-gate-state",
                TypeInformation.of(CatchupGateSnapshot.class)
        );
        this.unionCatchupGateState = context.getOperatorStateStore().getUnionListState(gateDesc);

        restored = context.isRestored();
        if (!restored) return;
        effectiveAttemptId = resolveAttemptId();
        restoredBroadcastFeatures = new LinkedHashMap<>();
        var broadcast = context.getOperatorStateStore().getBroadcastState(BroadcastStateDescriptors.FEATURE_META_STATE);
        for (var entry : broadcast.immutableEntries()) restoredBroadcastFeatures.put(entry.getKey(), entry.getValue());

        String launch = launchIdentity();
        String prefix = ownerHash(launch) + ":";
        String owner = stateOwner();
        String oldOwner = v2Options == null ? owner : owner.substring(prefix.length());
        for (PartitionOffsetProgress progress : unionOffsetState.get()) {
            if (owner.equals(progress.getOwner()) || oldOwner.equals(progress.getOwner())) {
                localConsumedOffsets.put(progress.getTopicPartition(), progress.getMaxOffset());
            }
        }

        // One gate per old subtask. Older checkpoints hashed the entire launch AND the
        // coordinates together, so reconstruct the permitted UUIDs at the old parallelism.
        var gates = new ArrayList<CatchupGateSnapshot>();
        unionCatchupGateState.get().forEach(gates::add);
        Set<String> legacyOwners = new HashSet<>();
        legacyOwners.add(oldOwner);
        if (v2Options != null && gates.stream().anyMatch(g -> g.getOwner() != null && !g.getOwner().contains(":"))) {
            for (int i = 0; i < gates.size(); i++) legacyOwners.add(ownerHash(launch + "/" + i + "/" + gates.size()));
        }
        gates.removeIf(gate -> !sameAttemptSource(gate.getOwner(), prefix, legacyOwners));

        CatchupGateSnapshot local = null;
        for (var gate : gates) {
            if (owner.equals(gate.getOwner()) || oldOwner.equals(gate.getOwner())) local = gate;
            mergeEpochs(gate);
        }
        // A failure on any old owner invalidates the winning activation on every new owner.
        // Resolve the cursors first so a lagging owner's failure cannot poison a replacement.
        for (var gate : gates) {
            if (gate.getCircuitBrokenSignatureByFeature() == null) continue;
            gate.getCircuitBrokenSignatureByFeature().forEach((id, signature) -> {
                if (signature != null && signature.equals(activeSignatureByFeature.get(id)))
                    circuitBrokenSignatureByFeature.put(id, signature);
            });
        }
        if (v2Options == null) return;

        boolean localProof = false;
        for (var gate : gates) {
            boolean legacy = gate.getActiveSignatureByFeature() == null;
            if (legacy) restoredBroadcastFeatures.values().forEach(meta -> restoreLegacyActivation(versionOf(meta)));
            if (gate.getCoverage() != null && gate.getCoverage().startsWith("{")) {
                var progress = JSON.readValue(gate.getCoverage(), WindowProgress.class);
                // A checkpoint can capture an adopted definition before its control arrives.
                // Hydrate only the winning epoch, leaving the actual broadcast cursor untouched.
                if (progress.aheadDefinitions() != null) {
                    for (var meta : progress.aheadDefinitions()) {
                        long id = meta.getId();
                        if (dataAhead(id) && matchesSignature(activeSignatureByFeature.get(id), meta,
                                effectiveEpochByFeature.get(id))) restoredBroadcastFeatures.put(id, meta);
                    }
                }
                if (progress.retiredEpochs() != null)
                    progress.retiredEpochs().forEach((id, epoch) -> retiredEpochs.merge(id, epoch, Math::max));
                if (gate == local)
                    localProof = progress.jointCoverage() && progress.dimensionProof() && progress.hotCutoffProof();
                progress.partitionMaxEventTime().forEach((tp, ts) -> partitionMaxEventTime.merge(tp, ts, Math::max));
                for (var coverage : progress.coverage()) {
                    if (legacy) restoreLegacyActivation(coverage.feature());
                    if (!progress.hotCutoffProof()
                            || (!progress.dimensionProof() && !coverage.firstPostTsByPartition().isEmpty()))
                        coverage = coverage.unprovable();
                    mergeCoverage(coverage);
                }
            }
            if (legacy && gate.getFeatureCheckpoints() != null) {
                for (var proof : JSON.readValue(gate.getFeatureCheckpoints(), FeatureCheckpoint[].class))
                    restoreLegacyActivation(proof.feature());
            }
        }
        if (v2Options.getControlPlaneClientConfig() != null) restoreQuarantine(gates);
        // Evaluate local receipts only after every sibling's gap evidence has arrived.
        if (local != null) {
            restoreDelivery(local, localProof, context.getRestoredCheckpointId().orElse(-1));
        }
        circuitBrokenSignatureByFeature.keySet().forEach(this::revokeReadiness);
    }

    private void restoreQuarantine(List<CatchupGateSnapshot> gates) {
        // One ordered array per old owner. Reading each owner once deduplicates (owner, index)
        // without collapsing identical successive results. A key has exactly one old owner.
        var seenOwners = new HashSet<String>();
        for (var gate : gates) {
            if (!seenOwners.add(gate.getOwner()) || gate.getUnconfirmedRestoredFeatures() == null) continue;
            for (long id : gate.getUnconfirmedRestoredFeatures()) {
                if (gate.getActiveSignatureByFeature() == null
                        || !Objects.equals(gate.getActiveSignatureByFeature().get(id), activeSignatureByFeature.get(id)))
                    continue; // A sibling already adopted a higher generation.
                heldQuarantinedOutputs.computeIfAbsent(id, ignored -> new ArrayList<>());
            }
            if (gate.getHeldQuarantinedOutputs() == null) continue; // Pre-quarantine-output checkpoint.
            for (var output : gate.getHeldQuarantinedOutputs()) {
                long id = output.getFeatureId();
                if (ownsDimension(id, output.getCompositeKey())
                        && Objects.equals(gate.getActiveSignatureByFeature().get(id), activeSignatureByFeature.get(id)))
                    heldQuarantinedOutputs.get(id).add(output);
            }
        }
    }

    private void mergeEpochs(CatchupGateSnapshot gate) {
        if (gate.getLastActivationEpochByFeature() == null) return;
        var effective = gate.getLastActivationEpochByFeature();
        if (gate.getBroadcastEpochByFeature() == null) {
            effective = new LinkedHashMap<>(effective);
            effective.replaceAll((id, epoch) -> Math.max(1L, epoch));
        }
        mergeCursor(effectiveEpochByFeature, activeSignatureByFeature, effective, gate.getActiveSignatureByFeature());
        if (gate.getBroadcastEpochByFeature() != null && gate.getBroadcastActiveByFeature() != null) {
            mergeCursor(broadcastEpochByFeature, broadcastActiveByFeature,
                    gate.getBroadcastEpochByFeature(), gate.getBroadcastActiveByFeature());
        } else {
            Map<Long, Integer> versions = new LinkedHashMap<>();
            if (gate.getActiveSignatureByFeature() != null)
                gate.getActiveSignatureByFeature().forEach((id, signature) ->
                        versions.put(id, Integer.parseInt(signature.split("/", 2)[0])));
            mergeCursor(broadcastEpochByFeature, broadcastActiveByFeature, effective, versions);
        }
    }

    // A lagging replica may still carry the previous activation's signature.
    private static <T> void mergeCursor(Map<Long, Long> epochs, Map<Long, T> active,
                                        Map<Long, Long> saved, Map<Long, T> definitions) {
        saved.forEach((id, epoch) -> {
            long current = epochs.getOrDefault(id, 0L);
            if (epoch < current) return;
            if (epoch > current) active.remove(id);
            epochs.merge(id, epoch, Math::max);
            if (definitions != null && definitions.containsKey(id)) active.put(id, definitions.get(id));
        });
    }

    private void mergeCoverage(Coverage incoming) {
        var key = incoming.feature();
        var merged = hotFeatures.computeIfAbsent(key, ignored -> new Coverage(key,
                incoming.bucketDurationMs(), incoming.skewMs(), new LinkedHashMap<>(), new LinkedHashMap<>(),
                new LinkedHashMap<>(), new LinkedHashMap<>(), new LinkedHashMap<>(), new LinkedHashMap<>(), false));
        incoming.preActivationMaxByPartition().forEach((tp, ts) -> merged.preActivationMaxByPartition().merge(tp, ts, Math::max));
        incoming.firstPostTsByPartition().forEach((tp, ts) -> merged.firstPostTsByPartition().merge(tp, ts, Math::min));
        incoming.maxPostTsByPartition().forEach((tp, ts) -> merged.maxPostTsByPartition().merge(tp, ts, Math::max));
        incoming.unbufferedMaxTs().forEach((tp, ts) -> merged.unbufferedMaxTs().merge(tp, ts, Math::max));
        incoming.emittedFloors().forEach((dimension, floor) -> {
            if (ownsDimension(key.featureId(), dimension)) merged.emittedFloors().merge(dimension, floor, Math::max);
        });
        incoming.incompleteDimensions().forEach((dimension, floor) -> {
            if (ownsDimension(key.featureId(), dimension)) {
                merged.incompleteDimensions().merge(dimension, floor, Math::max);
                merged.emittedFloors().merge(dimension, floor, Math::max);
            }
        });
        if (incoming.legacyGap()) hotFeatures.put(key, merged.unprovable());
    }

    private boolean ownsDimension(long featureId, String dimension) {
        var task = getRuntimeContext().getTaskInfo();
        return KeyGroupRangeAssignment.assignKeyToParallelOperator(featureId + "@" + dimension,
                task.getMaxNumberOfParallelSubtasks(), task.getNumberOfParallelSubtasks()) == task.getIndexOfThisSubtask();
    }

    private void restoreDelivery(CatchupGateSnapshot gate, boolean jointCoverage, long restoredId) throws Exception {
        totalLateDroppedEvents = gate.getTotalLateDroppedEvents();
        if (gate.getFeatureCheckpoints() != null) {
            for (var proof : JSON.readValue(gate.getFeatureCheckpoints(), FeatureCheckpoint[].class)) {
                if (!jointCoverage && proof.coveredMs() != null) continue;
                var coverage = hotFeatures.get(proof.feature());
                if (coverage != null && !coverage.dimensionsComplete()) continue;
                completedFeatures.put(proof.feature(), proof);
                if (coverage != null) coverage.emittedFloors().clear();
            }
        }
        if (gate.getPendingAcks() != null) {
            for (var ack : JSON.readValue(gate.getPendingAcks(), FeatureLoadAckRequestDto[].class)) {
                if (ack.getCoveredEventTimeMs() != null && completedFeatures.keySet().stream().noneMatch(
                        key -> key.featureId() == ack.getFeatureId() && key.version() == ack.getFeatureVersion())) continue;
                pendingAcks.put(ack.getFeatureId(), ack);
            }
        }
        firstCaughtUpCheckpointId = gate.getFirstCaughtUpCheckpointId();
        if (firstCaughtUpCheckpointId > 0) {
            completedCatchupCheckpointId = gate.getCompletedCatchupCheckpointId() > 0
                    ? gate.getCompletedCatchupCheckpointId() : restoredId;
            postCatchupCheckpointCompleted = completedCatchupCheckpointId >= firstCaughtUpCheckpointId;
            onlineAckDelivered = postCatchupCheckpointCompleted && gate.isOnlineAckDelivered();
        }
    }

    private static boolean sameAttemptSource(String saved, String prefix, Set<String> legacyOwners) {
        return saved != null && (saved.startsWith(prefix) || legacyOwners.contains(saved));
    }

    private String stateOwner() {
        if (v2Options == null) return "legacy";
        var task = getRuntimeContext().getTaskInfo();
        String launch = launchIdentity();
        // Keep the previous owner UUID as the suffix for exact delivery-state migration.
        return ownerHash(launch) + ":" + ownerHash(launch + "/" + task.getIndexOfThisSubtask()
                + "/" + task.getNumberOfParallelSubtasks());
    }

    private String launchIdentity() {
        if (v2Options == null) return "legacy";
        Long attempt = resolveAttemptId();
        return (attempt == null ? v2Options.getExecutionRunId() : attempt)
                + "/" + v2Options.sourceIdentity + "/" + v2Options.getCutoverTs()
                + "/" + v2Options.getMaxWindowLookbackMs() + "/" + v2Options.getMaxOutOfOrdernessMs()
                + "/" + v2Options.isRetentionInsufficient() + "/" + new TreeMap<>(v2Options.getEndOffsetsAtLaunch());
    }

    private static String ownerHash(String identity) {
        return UUID.nameUUIDFromBytes(identity.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
    }

    @Override
    public void open(OpenContext openContext) {
        ensureTransientContainersInitialized();

        this.subtaskIndex = getRuntimeContext().getTaskInfo().getIndexOfThisSubtask();
        this.totalSubtasks = getRuntimeContext().getTaskInfo().getNumberOfParallelSubtasks();
        if (jobIdOverride != null && !jobIdOverride.isBlank()) {
            this.effectiveJobId = jobIdOverride;
        } else {
            this.effectiveJobId = getRuntimeContext().getJobInfo().getJobId().toString();
        }
        this.lateDroppedEventsCounter = getRuntimeContext().getMetricGroup().counter("late_dropped_events");

        StateTtlConfig ttlConfig = StateTtlConfig.newBuilder(Duration.ofDays(stateTtlDays))
                .setUpdateType(StateTtlConfig.UpdateType.OnCreateAndWrite)
                .setStateVisibility(StateTtlConfig.StateVisibility.NeverReturnExpired)
                .build();

        MapStateDescriptor<Long, AccumulatorState> bucketDesc = new MapStateDescriptor<>(
                "bdp-feature-time-buckets",
                BasicTypeInfo.LONG_TYPE_INFO,
                TypeInformation.of(AccumulatorState.class)
        );
        bucketDesc.enableTimeToLive(ttlConfig);
        this.bucketState = getRuntimeContext().getMapState(bucketDesc);
        ValueStateDescriptor<Long> endDesc = new ValueStateDescriptor<>("bdp-effective-window-end", Long.class);
        endDesc.enableTimeToLive(ttlConfig);
        this.windowEndState = getRuntimeContext().getState(endDesc);

        // Lifetime state must survive arbitrary periods of inactivity, including across restores.
        this.lifetimeDeltaState = getRuntimeContext().getState(new ValueStateDescriptor<>(
                "bdp-feature-lifetime-delta", TypeInformation.of(AccumulatorState.class)));
        ValueStateDescriptor<BigDecimal> baseDesc = new ValueStateDescriptor<>(
                "bdp-feature-t0-baseline",
                TypeInformation.of(BigDecimal.class)
        );
        this.baselineValueState = getRuntimeContext().getState(baseDesc);

        ValueStateDescriptor<Boolean> baseLoadedDesc = new ValueStateDescriptor<>(
                "bdp-feature-t0-baseline-loaded",
                BasicTypeInfo.BOOLEAN_TYPE_INFO
        );
        stateGeneration = getRuntimeContext().getState(
                new ValueStateDescriptor<>("bdp-feature-state-generation", String.class));
        this.baselineLoadedState = getRuntimeContext().getState(baseLoadedDesc);

        this.lookupRegistry = new DimensionLookupRegistry();
        this.hbaseLookupProvider = new HBaseLookupProvider();
        this.lookupRegistry.registerProvider(this.hbaseLookupProvider);
        this.lookupsHydratedFromBroadcast = false;

        this.effectiveAttemptId = resolveAttemptId();
        this.effectiveJobCutoverTs = v2Options == null ? null : v2Options.getCutoverTs();
        this.effectiveEndOffsetsAtLaunch = (v2Options != null && v2Options.getEndOffsetsAtLaunch() != null)
                ? new LinkedHashMap<>(v2Options.getEndOffsetsAtLaunch())
                : new LinkedHashMap<>();

        if (v2Options != null && v2Options.getAckReporter() != null) {
            this.effectiveAckReporter = v2Options.getAckReporter();
        } else if (v2Options != null && v2Options.getControlPlaneClientConfig() != null) {
            this.effectiveAckReporter = FeatureAckReporter.fromControlPlane(v2Options.getControlPlaneClientConfig());
        } else {
            this.effectiveAckReporter = null;
        }

        this.accumulatorRegistry = BuiltInAccumulators.createDefaultRegistry();
        this.scriptManager = new FeatureScriptManager(
                new GroovySandboxEngine(),
                circuitBreakerThreshold,
                (meta, errorMsg) -> onScriptFailure(meta)
        );

        FlinkMetadataSnapshotDto snapshot = null;
        if (v2Options != null && v2Options.getControlPlaneClientConfig() != null) {
            workload = new WorkloadSession(v2Options.getControlPlaneClientConfig(), v2Options.pollIntervalMs);
            snapshot = workload.current();
        } else if (effectiveAttemptId != null && effectiveAttemptId > 0L) {
            snapshot = TransientRuntimeCredentialManager.getInstance().getCachedSnapshot(effectiveAttemptId).orElse(null);
        }
        hydrateFeatures(snapshot);
        restoredBroadcastFeatures = null;
        bootstrapped = true;
        hotFeatures.keySet().removeIf(key -> !isActive(key));
        // A feature absent during recovery cannot inherit evidence when it is added later.
        completedFeatures.keySet().removeIf(key -> !isActive(key));
        pendingAcks.values().removeIf(ack -> !loadedFeatures.containsKey(ack.getFeatureId())
                && !rejectedSources.containsKey(ack.getFeatureId()));

        if (effectiveAttemptId != null && effectiveAttemptId > 0L) {
            this.revocationCloseHook = () -> {
                activeSnapshot = null;
                if (baselineLoader instanceof ClusterAwareBaselineLoader loader) loader.close();
                if (lookupRegistry != null) {
                    lookupRegistry.close();
                }
            };
            TransientRuntimeCredentialManager.getInstance()
                    .registerCloseHook(effectiveAttemptId, this.revocationCloseHook);
        }

    }

    private void hydrateFeatures(FlinkMetadataSnapshotDto snapshot) {
        Map<Long, FeatureMetadataDto> definitions = new LinkedHashMap<>();
        if (snapshot != null) {
            if (workload != null && !restored) {
                CutoverPlan.validateSnapshot(effectiveJobCutoverTs, v2Options.getMaxWindowLookbackMs(),
                        effectiveEndOffsetsAtLaunch, snapshot);
            }
            refreshLookups(snapshot);
            // A task-local snapshot can confirm a restored activation, never replace it.
            if (!restored || workload == null) {
                for (var meta : snapshot.getFeatures()) definitions.put(meta.getId(), meta);
            }
        }
        if (restored) definitions.putAll(restoredBroadcastFeatures);
        if (restored && workload != null) {
            var current = FeatureDefinitionFingerprint.index(snapshot.getFeatures());
            // A second restore must not let a newer HTTP snapshot bypass pending FIFO controls.
            heldQuarantinedOutputs.keySet().retainAll(definitions.keySet());
            definitions.forEach((id, meta) -> {
                if (heldQuarantinedOutputs.containsKey(id) || !FeatureDefinitionFingerprint.of(meta).equals(current.get(id))) {
                    heldQuarantinedOutputs.computeIfAbsent(id, ignored -> new ArrayList<>());
                    pendingAcks.remove(id);
                    onlineAckDelivered = false;
                }
            });
        }
        for (var meta : definitions.values()) {
            if (v2Options != null && !v2Options.acceptsSource(meta)) {
                rejectSource(meta);
                continue;
            }
            long id = meta.getId();
            if (restored && restoredBroadcastFeatures.containsKey(id)) {
                String signature = activeSignatureByFeature.get(id);
                long epoch = effectiveEpochByFeature.getOrDefault(id, 0L);
                if (epoch > 0 && !matchesSignature(signature, meta, epoch))
                    throw new IllegalStateException("FEATURE_EPOCH_DESYNC");
            }
            if (!activate(meta, localEpoch(meta))) throw new IllegalStateException("FEATURE_INITIALIZATION_FAILED");
        }
    }

    private void refreshLookups(FlinkMetadataSnapshotDto snapshot) {
        if (activeSnapshot == snapshot) return;
        hbaseLookupProvider.reconcile(snapshot.getLookupDatasources());
        activeSnapshot = snapshot;
        lookupsHydratedFromBroadcast = true;
    }

    private boolean authorized(FeatureMetadataDto meta) {
        return activeSnapshot != null && activeSnapshot.getSinkDatasources().containsKey(meta.getSinkDatasourceId())
                && activeSnapshot.getLookupDatasources().keySet().containsAll(meta.getLookupDatasourceIds());
    }

    private FeatureVersion versionOf(FeatureMetadataDto meta) {
        return new FeatureVersion(effectiveAttemptId, meta.getId(), meta.getVersion(), meta.getCutoffTs());
    }

    private boolean isActive(FeatureVersion key) {
        var meta = loadedFeatures.get(key.featureId());
        return meta != null && key.equals(versionOf(meta)) && !isEpochCircuitBroken(key.featureId());
    }

    private boolean isEpochCircuitBroken(long id) {
        String signature = activeSignatureByFeature.get(id);
        return scriptManager.isCircuitBroken(id)
                || (signature != null && signature.equals(circuitBrokenSignatureByFeature.get(id)));
    }

    private void onScriptFailure(FeatureMetadataDto meta) {
        long id = meta.getId();
        String signature = activeSignatureByFeature.get(id);
        if (signature != null) circuitBrokenSignatureByFeature.put(id, signature);
        revokeReadiness(id);
        // Keep the quarantine marker until FIFO control confirms membership or retires it.
        if (!heldQuarantinedOutputs.containsKey(id)) reportScriptFailure(meta);
    }

    private void reportScriptFailure(FeatureMetadataDto meta) {
        emitAck(meta, "FAILED", "FAILED", false, null, "Feature script failed");
    }

    static long activationEpoch(long last, long controlEpoch, boolean unchanged) {
        if (unchanged) return Math.max(last, controlEpoch);
        return controlEpoch > last ? controlEpoch : Math.incrementExact(last);
    }

    private static boolean matchesSignature(String signature, FeatureMetadataDto meta, long epoch) {
        if (signature == null) return false;
        String base = signaturePrefix(meta) + epoch;
        String digest = FeatureDefinitionFingerprint.of(meta);
        return signature.equals(base + "/" + digest) || canMigrate(signature, base, digest)
                || (epoch == 1 && canMigrate(signature, signaturePrefix(meta) + "0", digest));
    }

    // Only a checkpoint with a bare signature can grant migration to its idle keys.
    // Carry that grant across checkpoints, tied to the exact original definition.
    private static boolean canMigrate(String signature, String base, String digest) {
        return signature != null && (signature.equals(base) || signature.equals(base + "/legacy/" + digest));
    }

    private static String generation(FeatureMetadataDto meta, long epoch, String signature, String digest) {
        String base = signaturePrefix(meta) + epoch;
        if (epoch == 1 && canMigrate(signature, signaturePrefix(meta) + "0", digest))
            base = signaturePrefix(meta) + "0";
        return base + (canMigrate(signature, base, digest) ? "/legacy/" : "/") + digest;
    }

    private static boolean migratesKey(String generation, String stored) {
        int marker = generation.indexOf("/legacy/");
        if (marker < 0 || stored == null) return false;
        String legacy = generation.substring(0, marker);
        return legacy.equals(stored) || (legacy.endsWith("/0") && legacy.equals(stored + "/0"));
    }

    private void restoreLegacyActivation(FeatureVersion key) {
        // Fanout maps a pre-epoch active route to epoch one. Keep /0 only as the
        // keyed-state migration sentinel until this particular activation ends.
        if (effectiveEpochByFeature.getOrDefault(key.featureId(), 0L) > 1L) return;
        effectiveEpochByFeature.put(key.featureId(), 1L);
        broadcastEpochByFeature.put(key.featureId(), 1L);
        broadcastActiveByFeature.put(key.featureId(), key.version());
        activeSignatureByFeature.put(key.featureId(), key.version() + "/" + key.cutoffTs() + "/0");
    }

    private long localEpoch(FeatureMetadataDto meta) {
        long id = meta.getId();
        long epoch = effectiveEpochByFeature.getOrDefault(id, 0L);
        // Rehydration is not a control event. In particular, don't move a lagging
        // broadcast cursor forward just because we restored a data-first activation.
        if (matchesSignature(activeSignatureByFeature.get(id), meta, epoch)) return epoch;
        epoch = Math.incrementExact(epoch);
        broadcastEpochByFeature.put(id, epoch);
        broadcastActiveByFeature.put(id, meta.getVersion());
        return epoch;
    }

    private static String signaturePrefix(FeatureMetadataDto meta) {
        return meta.getVersion() + "/" + meta.getCutoffTs() + "/";
    }

    private boolean dataAhead(long id) {
        return effectiveEpochByFeature.getOrDefault(id, 0L) > broadcastEpochByFeature.getOrDefault(id, 0L);
    }

    private boolean stale(long id, long epoch) {
        return epoch < effectiveEpochByFeature.getOrDefault(id, 0L)
                || (epoch == broadcastEpochByFeature.getOrDefault(id, 0L) && !broadcastActiveByFeature.containsKey(id));
    }

    private void invalidateEvidence(long id) {
        // Keep the high-water mark even when a checkpoint is taken while the feature is absent.
        heldQuarantinedOutputs.remove(id);
        activeSignatureByFeature.remove(id);
        circuitBrokenSignatureByFeature.remove(id);
        pendingAcks.remove(id);
        revokeReadiness(id);
    }

    private void revokeReadiness(long id) {
        onlineAckDelivered = false;
        completedFeatures.keySet().removeIf(key -> key.featureId() == id);
        hotFeatures.keySet().removeIf(key -> key.featureId() == id);
        checkpointParticipants.values().forEach(keys -> keys.keySet().removeIf(key -> key.featureId() == id));
        pendingAcks.computeIfPresent(id, (ignored, ack) -> "FAILED".equals(ack.getAckStatus()) ? ack : null);
        var held = heldQuarantinedOutputs.get(id);
        if (held != null) held.clear();
    }

    private void deactivate(long id) {
        invalidateEvidence(id);
        loadedFeatures.remove(id);
        rejectedSources.remove(id);
        scriptManager.unload(id);
    }

    private void rejectSource(FeatureMetadataDto meta) {
        var previous = loadedFeatures.get(meta.getId());
        if (previous != null && previous.getVersion() > meta.getVersion()) return;
        if (rejectedSources.getOrDefault(meta.getId(), -1) >= meta.getVersion()) return;
        deactivate(meta.getId());
        rejectedSources.put(meta.getId(), meta.getVersion());
        LOG.warn("FEATURE_SOURCE_UNSUBSCRIBED attemptId={} featureId={} featureVersion={} datasourceId={}",
                effectiveAttemptId, meta.getId(), meta.getVersion(), meta.getDatasourceId());
        emitAck(meta, "FAILED", "FAILED", false, null, "FEATURE_SOURCE_UNSUBSCRIBED");
    }

    private boolean activate(FeatureMetadataDto meta, long epoch) {
        if (v2Options != null && !v2Options.acceptsSource(meta)) {
            rejectSource(meta);
            return false;
        }
        // A removal while down can revoke its datasource before the REMOVE arrives.
        // Restore the generation without using that datasource or publishing readiness.
        if (workload != null && !(restored && !bootstrapped) && !authorized(meta)) {
            refreshLookups(workload.refresh());
            if (!authorized(meta)) {
                throw new IllegalStateException("FEATURE_DATASOURCE_UNAUTHORIZED");
            }
        }
        if (workload != null && effectiveJobCutoverTs != null) {
            CutoverPlan.validateFeature(effectiveJobCutoverTs, v2Options.getMaxWindowLookbackMs(), meta);
        }
        long id = meta.getId();
        FeatureMetadataDto previous = loadedFeatures.get(id);
        if (previous != null && previous.getVersion() > meta.getVersion()) return false;
        Integer rejectedVersion = rejectedSources.get(id);
        if (rejectedVersion != null && rejectedVersion > meta.getVersion()) return false;
        if (rejectedVersion != null && workload != null) {
            // A delayed valid broadcast must not undo a newer rejection from local polling.
            refreshLookups(workload.refresh());
            if (activeSnapshot.getFeatures().stream().noneMatch(f -> versionOf(f).equals(versionOf(meta))
                    && Objects.equals(f.getDatasourceId(), meta.getDatasourceId()))) return false;
        }
        boolean newEpoch = epoch > effectiveEpochByFeature.getOrDefault(id, 0L);
        String digest = FeatureDefinitionFingerprint.of(meta);
        String signature = activeSignatureByFeature.get(id);
        boolean changed = signature == null || !signature.endsWith("/" + digest);
        boolean replacing = previous != null && (newEpoch || changed);
        // A duplicate UPSERT confirms membership but must not reset a tripped manager.
        if (previous != null && !replacing && isEpochCircuitBroken(id)) return true;
        if (newEpoch || replacing || rejectedVersion != null) {
            rejectedSources.remove(id);
            invalidateEvidence(id);
            previous = null;
        }
        // A standalone producer may have reused and mutated its DTO. Do not let the
        // script manager mistake that same reference for the previously compiled text.
        if (replacing && changed && scriptManager.getMetadata(id) == meta) scriptManager.unload(id);
        var result = scriptManager.loadOrUpgrade(meta);
        if (!result.success()) {
            loadedFeatures.remove(id);
            return false; // the script manager already notified its failure listener
        }
        loadedFeatures.put(id, meta);
        if (previous != null) return true;
        effectiveEpochByFeature.put(id, epoch);
        activeSignatureByFeature.put(id, generation(meta, epoch, signature, digest));
        var key = versionOf(meta);
        if (!isEpochCircuitBroken(id) && !completedFeatures.containsKey(key)) {
            onlineAckDelivered = false;
            if (dataAhead(id) || meta.isActivatedAfterBootstrap() || (isReplayCatchupGateEnabled()
                    && (firstCaughtUpCheckpointId > 0 || (bootstrapped && (replacing || areAllLaunchPartitionsCaughtUp()))))) {
                hotFeatures.computeIfAbsent(key, ignored -> startCoverage(key, meta));
            }
        }
        reportReadiness(meta);
        return true;
    }

    private void confirmRestored(long id, Collector<FeatureOutputRecord> out) {
        var meta = loadedFeatures.get(id);
        var held = heldQuarantinedOutputs.get(id);
        if (meta == null || held == null || dataAhead(id)) return;
        held.forEach(out::collect);
        heldQuarantinedOutputs.remove(id);
        reportReadiness(meta);
    }

    private void reportReadiness(FeatureMetadataDto meta) {
        if (heldQuarantinedOutputs.containsKey(meta.getId())) return;
        if (isEpochCircuitBroken(meta.getId())) {
            reportScriptFailure(meta);
            return;
        }
        if (workload != null && !authorized(meta)) return;
        var completed = completedFeatures.get(versionOf(meta));
        Long checkpoint = completed == null ? null : completed.checkpointId();
        boolean hot = hotFeatures.containsKey(versionOf(meta)) && checkpoint == null;
        boolean ready = !hot && (!isReplayCatchupGateEnabled() || checkpoint != null);
        String stage = hot && "LIFETIME".equalsIgnoreCase(meta.getWindowType()) ? "PENDING_LOAD"
                : hot || isRetentionInsufficient() ? "WARMING_UP" : ready ? "ONLINE" : "REPLAYING";
        var pending = pendingAcks.get(meta.getId());
        if (pending != null && Objects.equals(pending.getAttemptId(), effectiveAttemptId)
                && pending.getFeatureVersion() == meta.getVersion() && pending.isCatchupCompleted() == ready
                && stage.equals(pending.getLifecycleStage()) && Objects.equals(pending.getCheckpointId(), checkpoint)) {
            deliver(pending);
            return;
        }
        emitAck(meta, "SUCCESS", stage, ready, checkpoint, "Feature " + stage);
    }

    @Override
    public void close() {
        if (effectiveAttemptId != null && effectiveAttemptId > 0L && revocationCloseHook != null) {
            TransientRuntimeCredentialManager.getInstance()
                    .unregisterCloseHook(effectiveAttemptId, revocationCloseHook);
        }
        activeSnapshot = null;
        if (baselineLoader instanceof ClusterAwareBaselineLoader loader) loader.close();
        if (scriptManager != null) {
            scriptManager.close();
        }
        if (lookupRegistry != null) {
            lookupRegistry.close();
        }
    }

    @Override
    public void processBroadcastElement(ControlBroadcastEvent control,
                                        Context ctx,
                                        Collector<FeatureOutputRecord> out) throws Exception {
        if (control == null || control.getEventType() == null) {
            return;
        }
        BroadcastState<Long, ControlBroadcastEvent.DatasourcePayload> dsState =
                ctx.getBroadcastState(BroadcastStateDescriptors.DATASOURCE_META_STATE);
        BroadcastState<Long, FeatureMetadataDto> featureState =
                ctx.getBroadcastState(BroadcastStateDescriptors.FEATURE_META_STATE);

        switch (control.getEventType()) {
            case DATASOURCE_UPSERT -> {
                ControlBroadcastEvent.DatasourcePayload ds = control.getDatasource();
                if (ds != null) {
                    // Enforce secret-free storage in BroadcastState
                    dsState.put(ds.getId(), ds);
                    if (workload == null) {
                        registerLookupDatasource(ds);
                    } else if (lastDatasourceBatch != control.getPollBatchId()) {
                        refreshLookups(workload.refresh());
                        lastDatasourceBatch = control.getPollBatchId();
                    }
                }
            }
            case DATASOURCE_REMOVE -> {
                if (control.getRemovedId() != null) {
                    dsState.remove(control.getRemovedId());
                    hbaseLookupProvider.removeDatasource(control.getRemovedId());
                }
            }
            case FEATURE_UPSERT -> {
                FeatureMetadataDto meta = control.getFeature();
                if (meta != null && meta.getId() != null)
                    upsertBroadcast(meta, control.getActivationEpoch(), featureState, out);
            }
            case FEATURE_REMOVE -> {
                if (control.getRemovedId() != null)
                    retireBroadcast(control.getRemovedId(), control.getActivationEpoch(), featureState);
            }
            case FEATURE_RECONCILE -> {
                var absent = new HashSet<>(broadcastActiveByFeature.keySet());
                absent.addAll(loadedFeatures.keySet());
                absent.addAll(heldQuarantinedOutputs.keySet());
                for (var entry : featureState.immutableEntries()) absent.add(entry.getKey());
                absent.removeAll(control.getActiveFeatureIds());
                for (long id : absent) retireBroadcast(id, 0L, featureState);
                for (long id : Set.copyOf(heldQuarantinedOutputs.keySet())) confirmRestored(id, out);
            }
        }
    }

    private void retireBroadcast(long id, long controlEpoch, BroadcastState<Long, FeatureMetadataDto> state)
            throws Exception {
        state.remove(id);
        broadcastActiveByFeature.remove(id);
        // An unversioned removal retires only the broadcast cursor. Quarantine can
        // belong to a later generation already adopted on the keyed input.
        long target = controlEpoch > 0 ? controlEpoch : broadcastEpochByFeature.getOrDefault(id, 0L);
        long retired = broadcastEpochByFeature.merge(id, target, Math::max);
        retiredEpochs.merge(id, retired, Math::max);
        effectiveEpochByFeature.merge(id, retired, Math::max);
        // A later re-add can already have reached keyBy before this control batch.
        if (!dataAhead(id)) deactivate(id);
    }

    private void upsertBroadcast(FeatureMetadataDto meta, long controlEpoch,
                                 BroadcastState<Long, FeatureMetadataDto> state, Collector<FeatureOutputRecord> out)
            throws Exception {
        long id = meta.getId();
        Integer version = broadcastActiveByFeature.get(id);
        if (version != null && version > meta.getVersion()) return;
        if (v2Options != null && !v2Options.acceptsSource(meta)) {
            state.remove(id);
            broadcastActiveByFeature.remove(id);
            if (!dataAhead(id)) rejectSource(meta);
            return;
        }

        // When keyBy is ahead, only broadcast state describes this input's previous script.
        long last = broadcastEpochByFeature.getOrDefault(id, 0L);
        var previous = dataAhead(id) ? state.get(id) : null;
        boolean unchanged = version != null && version == meta.getVersion()
                && (previous != null
                ? FeatureDefinitionFingerprint.of(previous).equals(FeatureDefinitionFingerprint.of(meta))
                : matchesSignature(activeSignatureByFeature.get(id), meta, last));
        long epoch = activationEpoch(last, controlEpoch, unchanged);
        if (epoch > last) retiredEpochs.merge(id, epoch - 1, Math::max);
        broadcastEpochByFeature.put(id, epoch);
        broadcastActiveByFeature.put(id, meta.getVersion());
        // At equality activate() reconciles metadata without resetting adopted evidence.
        if (dataAhead(id)) {
            state.put(id, meta);
        } else if (activate(meta, epoch)) {
            state.put(id, meta);
            confirmRestored(id, out);
        } else if (!loadedFeatures.containsKey(id)) {
            state.remove(id);
        }
    }

    @Override
    public void processElement(RoutedFeatureEvent routed,
                               ReadOnlyContext ctx,
                               Collector<FeatureOutputRecord> out) throws Exception {
        if (routed == null || routed.getEvent() == null) {
            return;
        }
        long featureId = routed.getFeatureId();
        long epoch = routed.getActivationEpoch();
        if (epoch > 0 && stale(featureId, epoch)) {
            // Delayed rows from a proven retirement are normal. An active matching
            // definition with no such transition indicates a corrupt local cursor.
            if (v2Options != null && epoch > retiredEpochs.getOrDefault(featureId, 0L)) {
                var active = ctx.getBroadcastState(BroadcastStateDescriptors.FEATURE_META_STATE).get(featureId);
                if (active != null && active.getVersion() == routed.getFeatureVersion())
                    throw new IllegalStateException("FEATURE_EPOCH_DESYNC");
            }
            return;
        }
        UnifiedEvent event = routed.getEvent();
        if (workload != null && !heldQuarantinedOutputs.containsKey(featureId)) refreshLookups(workload.current());
        if (featureId == -2L) {
            trackPartitionOffset(event);
            trackEventTime(event);
            return;
        }
        if (featureId == -1L && event.getDatasourceId() == -1L) {
            trackPartitionOffset(event);
            return;
        }
        FeatureMetadataDto meta = resolveRoutedFeature(routed, ctx);
        if (meta == null) {
            if (!routed.isReplayedFromFanoutBuffer() && routed.getUnbufferedMaxTs() == null) trackEventTime(event);
            return;
        }
        var key = versionOf(meta);
        Coverage coverage = hotFeatures.get(key);
        if (routed.getUnbufferedMaxTs() != null) {
            if (coverage != null) {
                String tp = partitionKey(event);
                coverage.unbufferedMaxTs().merge(tp, routed.getUnbufferedMaxTs(), Math::max);
                // The control broadcast can overtake the earlier -2 progress on a different input.
                // Only the fanout's activation boundary is authoritative in that case.
                if (event.getEventTimeMs() >= 0)
                    coverage.preActivationMaxByPartition().merge(tp, event.getEventTimeMs(), Math::max);
            }
            return;
        }
        Long effectiveCutoffTs = resolveEffectiveCutoffTs(meta);
        boolean isLifetime = "LIFETIME".equalsIgnoreCase(meta.getWindowType());
        // Fanout supplies the history for a hot window. A launch-relative floor can cut
        // through an idle key's still-active buckets, for both replayed and live rows.
        boolean hotWindow = !isLifetime && (meta.isActivatedAfterBootstrap() || coverage != null);
        boolean expired = !hotWindow && outsideReplayBoundary(meta, event.getEventTimeMs(), effectiveCutoffTs, isLifetime);
        if (expired && coverage != null) coverage.recordFilteredGap(partitionKey(event), event.getEventTimeMs());
        if (!routed.isReplayedFromFanoutBuffer()) {
            if (!expired && coverage != null && !completedFeatures.containsKey(key))
                coverage.observe(event);
            trackEventTime(event);
        }
        if (expired) return;
        if (routed.getCompositeKey() == null) return; // progress for an otherwise idle subtask
        UnifiedEventRow row = new UnifiedEventRow(event);

        // Stage 1: Groovy filter(row)
        Optional<Boolean> matchedOpt = scriptManager.safeFilter(featureId, row);
        if (matchedOpt.isEmpty() || !matchedOpt.get()) {
            return;
        }

        // Stage 2: Groovy lookup(row, ctx) with cached HBase hot-lookup
        Optional<Map<String, Object>> enrichedOpt = scriptManager.safeLookup(featureId, row, lookupRegistry);
        if (enrichedOpt.isEmpty()) {
            return;
        }

        // Stage 3: Groovy extractMetric(row, enriched)
        Optional<BigDecimal> metricOpt = scriptManager.safeExtractMetric(featureId, row, enrichedOpt.get());
        if (metricOpt.isEmpty()) {
            return;
        }
        BigDecimal metricValue = metricOpt.get();

        // Routing keys are stable across upgrades. Never adopt unversioned state or old deltas.
        String generation = activeSignatureByFeature.get(featureId);
        String storedGeneration = stateGeneration.value();
        if (!generation.equals(storedGeneration)) {
            if (!migratesKey(generation, storedGeneration)) {
                baselineLoadedState.clear();
                baselineValueState.clear();
                lifetimeDeltaState.clear();
                windowEndState.clear();
                bucketState.clear();
            }
            stateGeneration.update(generation);
        }
        Long windowEnd = updateBuckets(meta, event, metricValue, isLifetime);
        if (windowEnd == null) return;
        BigDecimal baseVal = isLifetime ? lifetimeBaseline(meta, routed.getCompositeKey()) : BigDecimal.ZERO;

        // Stage 4: Groovy postCompute(windowView)
        TimeBucketWindowView windowView = TimeBucketWindowView.build(
                meta.getWindowType(),
                meta.getMetricType(),
                meta.getWindowSizeSeconds(),
                baseVal,
                isLifetime ? Map.of(0L, lifetimeDeltaState.value()) : currentBuckets(),
                windowEnd
        );
        Optional<BigDecimal> finalValOpt = scriptManager.safePostCompute(featureId, windowView);
        if (finalValOpt.isEmpty()) {
            return;
        }

        FeatureOutputRecord output = new FeatureOutputRecord();
        output.setFeatureId(featureId);
        output.setFeatureCode(meta.getFeatureCode());
        output.setFeatureVersion(meta.getVersion());
        output.setCompositeKey(routed.getCompositeKey());
        output.setDimensions(routed.getDimensions());
        output.setBaseVal(baseVal);
        output.setRtDelta("COUNT".equalsIgnoreCase(meta.getMetricType())
                ? BigDecimal.valueOf(windowView.getRealtimeCount()) : windowView.getCurrentSum());
        output.setFinalVal(finalValOpt.get());
        output.setCutoffTs(effectiveCutoffTs != null ? effectiveCutoffTs : meta.getCutoffTs());
        output.setEventTimeMs(windowEnd);
        output.setUpdateTimeMs(System.currentTimeMillis());
        output.setSinkDatasourceId(meta.getSinkDatasourceId());
        output.setTargetTable(meta.getTargetTable());
        if (!isLifetime && coverage != null && !completedFeatures.containsKey(key)) {
            coverage.emitted(routed.getCompositeKey(), activeWindowFloor(meta, windowEnd, coverage.bucketDurationMs()));
            if (!coverage.incompleteDimensions().isEmpty())
                checkpointParticipants.values().forEach(pending -> pending.replace(key, null));
        }
        var held = heldQuarantinedOutputs.get(featureId);
        if (held != null) held.add(output);
        else out.collect(output);
    }

    private FeatureMetadataDto resolveRoutedFeature(RoutedFeatureEvent routed, ReadOnlyContext ctx) throws Exception {
        long featureId = routed.getFeatureId();
        long epoch = routed.getActivationEpoch();
        boolean ahead = epoch > effectiveEpochByFeature.getOrDefault(featureId, 0L);
        if (rejectedSources.getOrDefault(featureId, -1) >= routed.getFeatureVersion()) return null;
        FeatureMetadataDto meta = loadedFeatures.get(featureId);
        if ((epoch == 0 && activeSnapshot == null) || (epoch > 0 && workload == null && meta == null))
            meta = ctx.getBroadcastState(BroadcastStateDescriptors.FEATURE_META_STATE).get(featureId);
        String digest = routed.getDefinitionDigest();
        if ((ahead && digest == null) || (digest != null && digest.length() != 64))
            throw new IllegalStateException("ROUTED_FEATURE_DEFINITION_NOT_READY");
        boolean refreshed = false;
        boolean matches = meta != null && meta.getVersion() == routed.getFeatureVersion()
                && (digest == null || activeSignatureByFeature.getOrDefault(featureId, "").endsWith(digest));
        if (!ahead && heldQuarantinedOutputs.containsKey(featureId)) {
            // HTTP cannot distinguish uninterrupted membership from an identical re-add.
            // Only the checkpointed definition may touch this generation before its control.
            if (!matches || !authorized(meta))
                throw new IllegalStateException("ROUTED_FEATURE_DEFINITION_NOT_READY");
            return isEpochCircuitBroken(featureId) ? null : meta;
        }
        if (ahead && workload == null && matches) matches = matchesDefinition(meta, routed);
        if (!matches || (ahead && workload != null)) {
            // Never trust an inline definition in HTTP mode. A receipt can precede both replay
            // and control, so authorize the exact definition before changing any epoch or proof.
            if (workload != null) {
                var snapshot = workload.refresh();
                refreshLookups(snapshot);
                meta = findDefinition(snapshot, routed);
                if (meta == null || !authorized(meta))
                    throw new IllegalStateException("ROUTED_FEATURE_DEFINITION_NOT_READY");
            } else if (digest != null) {
                meta = routed.getFeatureDefinition();
                if (!matchesDefinition(meta, routed) && effectiveAttemptId != null) {
                    var cached = TransientRuntimeCredentialManager.getInstance().getCachedSnapshot(effectiveAttemptId);
                    meta = cached.map(snapshot -> findDefinition(snapshot, routed)).orElse(null);
                }
                if (!matchesDefinition(meta, routed))
                    throw new IllegalStateException("ROUTED_FEATURE_DEFINITION_NOT_READY");
            } else {
                return null; // Legacy, unversioned route without a matching active definition.
            }
            refreshed = true;
        }
        if (v2Options != null && !v2Options.acceptsSource(meta)) {
            rejectSource(meta);
            return null;
        }
        // A receipt can be the first record of an activation, including on idle subtasks.
        if (ahead) retiredEpochs.merge(featureId, epoch - 1, Math::max);
        if (ahead || refreshed) {
            if (!activate(meta, epoch == 0 ? localEpoch(meta) : epoch))
                throw new IllegalStateException("FEATURE_INITIALIZATION_FAILED");
        } else if (workload != null && !authorized(meta)) {
            refreshLookups(workload.refresh());
            if (!authorized(meta)) throw new IllegalStateException("FEATURE_DATASOURCE_UNAUTHORIZED");
        }

        if (!lookupsHydratedFromBroadcast) {
            hydrateLookupTablesFromBroadcastState(ctx);
            lookupsHydratedFromBroadcast = true;
        }
        // Broadcast-only topologies can recover a route before the first control update.
        if (loadedFeatures.putIfAbsent(featureId, meta) == null) {
            long local = localEpoch(meta);
            effectiveEpochByFeature.put(featureId, local);
            activeSignatureByFeature.put(featureId, generation(meta, local, activeSignatureByFeature.get(featureId),
                    FeatureDefinitionFingerprint.of(meta)));
        }
        if (scriptManager.getActiveScript(featureId) == null && !isEpochCircuitBroken(featureId)) {
            scriptManager.loadOrUpgrade(meta);
        }
        return isEpochCircuitBroken(featureId) ? null : meta;
    }

    private static FeatureMetadataDto findDefinition(FlinkMetadataSnapshotDto snapshot, RoutedFeatureEvent routed) {
        return snapshot.getFeatures().stream().filter(meta -> matchesDefinition(meta, routed)).findFirst().orElse(null);
    }

    private static boolean matchesDefinition(FeatureMetadataDto meta, RoutedFeatureEvent routed) {
        return meta != null && Objects.equals(meta.getId(), routed.getFeatureId())
                && meta.getVersion() == routed.getFeatureVersion()
                && (routed.getDefinitionDigest() == null
                || FeatureDefinitionFingerprint.of(meta).equals(routed.getDefinitionDigest()));
    }

    private void trackEventTime(UnifiedEvent event) {
        if (event.getSourceTopic() != null && event.getSourcePartition() != null && event.getEventTimeMs() >= 0)
            partitionMaxEventTime.merge(partitionKey(event), event.getEventTimeMs(), Math::max);
    }

    private static String partitionKey(UnifiedEvent event) {
        return event.getSourceTopic() == null ? "__default__:0"
                : event.getSourceTopic().trim() + ":" + event.getSourcePartition();
    }

    private Set<String> expectedPartitions(FeatureMetadataDto meta) {
        Set<String> keys = new HashSet<>(effectiveEndOffsetsAtLaunch.keySet());
        keys.addAll(partitionMaxEventTime.keySet());
        keys.addAll(localConsumedOffsets.keySet());
        if (v2Options != null && !v2Options.datasourceByTopic.isEmpty()) {
            keys.removeIf(tp -> !Objects.equals(meta.getDatasourceId(),
                    v2Options.datasourceByTopic.get(tp.substring(0, tp.lastIndexOf(':')))));
        }
        return keys;
    }

    private Coverage startCoverage(FeatureVersion key, FeatureMetadataDto meta) {
        Map<String, Long> before = new LinkedHashMap<>();
        for (String tp : expectedPartitions(meta)) {
            Long max = partitionMaxEventTime.get(tp);
            if (max != null) before.put(tp, max);
        }
        long bucket = TimeBucketWindowView.resolveBucketDurationMs(
                meta.getWindowType(), meta.getMetricType(), meta.getWindowSizeSeconds());
        return new Coverage(key, bucket, getMaxOutOfOrdernessMs(), before, new LinkedHashMap<>(), new LinkedHashMap<>(),
                new LinkedHashMap<>(), new LinkedHashMap<>(), new LinkedHashMap<>(), false);
    }

    private boolean outsideReplayBoundary(FeatureMetadataDto feature, long timestamp, Long cutoff, boolean lifetime) {
        if (cutoff == null || cutoff <= 0) return false;
        // Only LIFETIME has a scalar offline baseline. Windowed features rebuild both sides of T0.
        if (lifetime) return timestamp <= cutoff;
        long replayFloor = cutoff - resolveFeatureWindowLookbackMs(feature) - getMaxOutOfOrdernessMs();
        if (timestamp >= replayFloor) return false;
        recordLateDroppedEvent(feature.getId());
        return true;
    }

    private static long activeWindowFloor(FeatureMetadataDto meta, long windowEnd, long bucketDurationMs) {
        long endBucket = TimeBucketWindowView.computeBucketEpoch(windowEnd, bucketDurationMs);
        long history = "TUMBLING".equalsIgnoreCase(meta.getWindowType()) ? 0L
                : Math.max(0L, resolveFeatureWindowLookbackMs(meta) - bucketDurationMs);
        return endBucket - history;
    }

    /** Returns the monotonic output time, or null when the affected bucket has expired. */
    private Long updateBuckets(FeatureMetadataDto meta, UnifiedEvent event, BigDecimal metricValue,
                               boolean isLifetime) throws Exception {
        long bucketDurationMs = TimeBucketWindowView.resolveBucketDurationMs(
                meta.getWindowType(), meta.getMetricType(), meta.getWindowSizeSeconds());
        long bucketEpoch = TimeBucketWindowView.computeBucketEpoch(event.getEventTimeMs(), bucketDurationMs);

        Long previousEnd = windowEndState.value();
        long windowEnd = previousEnd == null ? event.getEventTimeMs() : Math.max(previousEnd, event.getEventTimeMs());
        if (!isLifetime) {
            if (bucketEpoch < activeWindowFloor(meta, windowEnd, bucketDurationMs)) {
                recordLateDroppedEvent(meta.getId());
                return null;
            }
        }
        windowEndState.update(windowEnd);
        AccumulatorPlugin plugin = accumulatorRegistry.getPlugin(meta.getMetricType())
                .orElseGet(() -> accumulatorRegistry.requirePlugin("SUM"));
        AccumulatorState currentAcc = isLifetime ? lifetimeDeltaState.value() : bucketState.get(bucketEpoch);
        if (currentAcc == null) {
            currentAcc = plugin.createInitial();
        }

        if (event.getChangeKind() != null && event.getChangeKind().isRetract()) {
            currentAcc = plugin.retract(currentAcc, metricValue, event.getEventTimeMs());
        } else {
            currentAcc = plugin.add(currentAcc, metricValue, event.getEventTimeMs());
        }
        if (isLifetime) lifetimeDeltaState.update(currentAcc);
        else bucketState.put(bucketEpoch, currentAcc);
        return windowEnd;
    }

    private Map<Long, AccumulatorState> currentBuckets() throws Exception {
        Map<Long, AccumulatorState> allBuckets = new LinkedHashMap<>();
        for (Map.Entry<Long, AccumulatorState> e : bucketState.entries()) {
            allBuckets.put(e.getKey(), e.getValue());
        }
        return allBuckets;
    }

    private BigDecimal lifetimeBaseline(FeatureMetadataDto meta, String compositeKey) throws Exception {
        BigDecimal stored = baselineValueState.value();
        if (stored != null && Boolean.TRUE.equals(baselineLoadedState.value())) return stored;
        BigDecimal value = baselineLoader.loadBaseline(meta, compositeKey);
        BigDecimal baseline = value == null ? BigDecimal.ZERO : value;
        baselineValueState.update(baseline);
        baselineLoadedState.update(Boolean.TRUE);
        return baseline;
    }

    @Override
    public void snapshotState(FunctionSnapshotContext context) throws Exception {
        ensureTransientContainersInitialized();
        if (workload != null) refreshLookups(workload.current());
        long checkpointId = context.getCheckpointId();
        boolean caughtUp = (isReplayCatchupGateEnabled() || !hotFeatures.isEmpty()) && areAllLaunchPartitionsCaughtUp();
        if (caughtUp && firstCaughtUpCheckpointId < 0L) {
            firstCaughtUpCheckpointId = checkpointId;
            LOG.info("Subtask {}/{} observed all launch partitions caught up at snapshotState(checkpointId={})",
                    subtaskIndex, totalSubtasks, checkpointId);
        }

        // A completion callback can arrive after a hot update. Freeze the exact eligible
        // versions here and invalidate their in-flight entries on removal or replacement.
        var proofs = new ArrayList<FeatureCheckpoint>();
        // Freeze existing evidence across another recovery, without admitting a
        // suspended feature to this checkpoint or advancing its proof.
        completedFeatures.forEach((key, proof) -> {
            if (heldQuarantinedOutputs.containsKey(key.featureId()) && isActive(key)) proofs.add(proof);
        });
        if (caughtUp) {
            Map<FeatureVersion, FeatureCheckpoint> participants = new LinkedHashMap<>();
            for (var meta : loadedFeatures.values()) {
                if (heldQuarantinedOutputs.containsKey(meta.getId())) continue;
                var key = versionOf(meta);
                if (!isActive(key) || (workload != null && !authorized(meta))) continue;
                var proof = completedFeatures.get(key);
                if (proof == null) {
                    Coverage coverage = hotFeatures.get(key);
                    if (coverage != null && "LIFETIME".equalsIgnoreCase(meta.getWindowType())) continue;
                    Long coveredMs = null;
                    if (coverage != null) {
                        var expected = expectedPartitions(meta);
                        if (expected.isEmpty() && effectiveEndOffsetsAtLaunch.isEmpty())
                            expected.addAll(coverage.firstPostTsByPartition().keySet());
                        coveredMs = coverage.coveredMs(expected);
                    }
                    if (coverage == null || (coveredMs != null && coveredMs >= resolveFeatureWindowLookbackMs(meta)
                            && coverage.dimensionsComplete()))
                        proof = new FeatureCheckpoint(key, checkpointId, coveredMs);
                    participants.put(key, proof);
                }
                // Only a checkpoint with a complete window can be recovered as ONLINE.
                if (proof != null) proofs.add(proof);
            }
            checkpointParticipants.put(checkpointId, participants);
        }
        String owner = stateOwner();
        if (unionOffsetState != null) {
            unionOffsetState.clear();
            for (var entry : localConsumedOffsets.entrySet()) {
                PartitionOffsetProgress progress = new PartitionOffsetProgress(entry.getKey(), entry.getValue());
                progress.setOwner(owner);
                unionOffsetState.add(progress);
            }
        }
        if (unionCatchupGateState != null) {
            unionCatchupGateState.clear();
            var gate = new CatchupGateSnapshot(firstCaughtUpCheckpointId, onlineAckDelivered,
                    completedCatchupCheckpointId, totalLateDroppedEvents);
            gate.setOwner(owner);
            gate.setLastActivationEpochByFeature(new LinkedHashMap<>(effectiveEpochByFeature));
            gate.setActiveSignatureByFeature(new LinkedHashMap<>(activeSignatureByFeature));
            gate.setCircuitBrokenSignatureByFeature(new LinkedHashMap<>(circuitBrokenSignatureByFeature));
            gate.setBroadcastEpochByFeature(new LinkedHashMap<>(broadcastEpochByFeature));
            gate.setBroadcastActiveByFeature(new LinkedHashMap<>(broadcastActiveByFeature));
            gate.setUnconfirmedRestoredFeatures(heldQuarantinedOutputs.keySet().stream().mapToLong(Long::longValue).toArray());
            gate.setHeldQuarantinedOutputs(heldQuarantinedOutputs.values().stream()
                    .flatMap(List::stream).toArray(FeatureOutputRecord[]::new));
            gate.setPendingAcks(JSON.writeValueAsString(pendingAcks.values()));
            gate.setCoverage(JSON.writeValueAsString(new WindowProgress(
                    partitionMaxEventTime, hotFeatures.values().toArray(Coverage[]::new), true, true, true, retiredEpochs,
                    loadedFeatures.values().stream().filter(meta -> dataAhead(meta.getId()))
                            .toArray(FeatureMetadataDto[]::new))));
            gate.setFeatureCheckpoints(JSON.writeValueAsString(proofs));
            unionCatchupGateState.add(gate);
        }
    }

    @Override
    public void notifyCheckpointComplete(long checkpointId) {
        var participants = checkpointParticipants.get(checkpointId);
        checkpointParticipants.headMap(checkpointId, true).clear();
        var retries = new ArrayList<>(pendingAcks.values());
        if (participants != null) {
            if (!postCatchupCheckpointCompleted) {
                postCatchupCheckpointCompleted = true;
                completedCatchupCheckpointId = checkpointId;
            }
            for (var entry : participants.entrySet()) {
                var key = entry.getKey();
                if (heldQuarantinedOutputs.containsKey(key.featureId())
                        || !isActive(key) || completedFeatures.containsKey(key)) continue;
                var meta = loadedFeatures.get(key.featureId());
                var coverage = hotFeatures.get(key);
                if (entry.getValue() != null && (coverage == null || coverage.dimensionsComplete())) {
                    completedFeatures.put(key, entry.getValue());
                    if (coverage != null) coverage.emittedFloors().clear();
                    reportReadiness(meta);
                } else {
                    emitAck(meta, "SUCCESS", "WARMING_UP", false, checkpointId, "Waiting for a full window");
                }
            }
        }
        for (var ack : retries) {
            if (heldQuarantinedOutputs.containsKey(ack.getFeatureId())) continue;
            var meta = loadedFeatures.get(ack.getFeatureId());
            if (workload != null && meta != null && !authorized(meta)) continue;
            if (pendingAcks.get(ack.getFeatureId()) == ack) deliver(ack);
        }
        onlineAckDelivered = postCatchupCheckpointCompleted && pendingAcks.isEmpty() && heldQuarantinedOutputs.isEmpty()
                && loadedFeatures.values().stream().allMatch(meta -> completedFeatures.containsKey(versionOf(meta)));
    }

    @Override
    public void notifyCheckpointAborted(long checkpointId) {
        checkpointParticipants.remove(checkpointId);
    }

    public boolean areAllLaunchPartitionsCaughtUp() {
        if (!isReplayCatchupGateEnabled()) {
            return true;
        }
        for (Map.Entry<String, Long> entry : effectiveEndOffsetsAtLaunch.entrySet()) {
            String tp = entry.getKey();
            long targetEndOffset = entry.getValue() == null ? 0L : entry.getValue();
            // An empty partition still needs an assigned split. This also prevents an all-empty
            // launch from passing the gate before Kafka validates the partition snapshot.
            if (!localConsumedOffsets.containsKey(tp)) return false;
            long localMax = localConsumedOffsets == null ? -1L : localConsumedOffsets.getOrDefault(tp, -1L);
            if (localMax < targetEndOffset - 1L) {
                return false;
            }
        }
        return true;
    }

    public long getTotalLateDroppedEvents() {
        return totalLateDroppedEvents;
    }

    public long getFeatureLateDroppedEvents(long featureId) {
        return lateDroppedByFeature == null ? 0L : lateDroppedByFeature.getOrDefault(featureId, 0L);
    }

    public boolean isPostCatchupCheckpointCompleted() {
        return postCatchupCheckpointCompleted;
    }

    private void trackPartitionOffset(UnifiedEvent event) {
        if (event == null || event.getSourceTopic() == null
                || event.getSourcePartition() == null || event.getSourceOffset() == null) {
            return;
        }
        String tp = event.getSourceTopic().trim() + ":" + event.getSourcePartition();
        long offset = event.getSourceOffset();
        localConsumedOffsets.merge(tp, offset, Math::max);
    }

    private void recordLateDroppedEvent(long featureId) {
        totalLateDroppedEvents++;
        lateDroppedByFeature.merge(featureId, 1L, Long::sum);
        if (lateDroppedEventsCounter != null) {
            lateDroppedEventsCounter.inc();
        }
    }

    public static long resolveFeatureWindowLookbackMs(FeatureMetadataDto meta) {
        return com.bdp.common.domain.FeatureWindowLookback.milliseconds(
                meta.getMetricType(), meta.getWindowSizeSeconds());
    }

    private Long resolveEffectiveCutoffTs(FeatureMetadataDto meta) {
        if (effectiveJobCutoverTs != null) return effectiveJobCutoverTs;
        if (meta.getCutoffTs() != null && meta.getCutoffTs() > 0L) {
            return meta.getCutoffTs();
        }
        return effectiveJobCutoverTs;
    }

    private boolean isReplayCatchupGateEnabled() {
        return effectiveEndOffsetsAtLaunch != null && !effectiveEndOffsetsAtLaunch.isEmpty();
    }

    private boolean isRetentionInsufficient() {
        return v2Options != null && v2Options.isRetentionInsufficient();
    }

    private long getMaxOutOfOrdernessMs() {
        return v2Options == null ? 0L : Math.max(0L, v2Options.getMaxOutOfOrdernessMs());
    }

    private Long resolveAttemptId() {
        if (v2Options == null) {
            return null;
        }
        if (v2Options.getAttemptId() != null && v2Options.getAttemptId() > 0L) {
            return v2Options.getAttemptId();
        }
        if (v2Options.getControlPlaneClientConfig() != null) {
            return v2Options.getControlPlaneClientConfig().getAttemptId();
        }
        return null;
    }

    private void emitAck(FeatureMetadataDto meta,
                         String ackStatus,
                         String lifecycleStage,
                         boolean catchupCompleted,
                         Long checkpointId,
                         String message) {
        if (meta == null || meta.getId() == null || heldQuarantinedOutputs.containsKey(meta.getId())) {
            return;
        }
        if (effectiveAckReporter != null) {
            FeatureLoadAckRequestDto dto = new FeatureLoadAckRequestDto();
            dto.setAttemptId(effectiveAttemptId);
            dto.setJobId(effectiveJobId);
            dto.setFeatureId(meta.getId());
            dto.setFeatureVersion(meta.getVersion());
            dto.setSubtaskIndex(subtaskIndex);
            dto.setTotalSubtasks(totalSubtasks);
            dto.setAckStatus(ackStatus);
            dto.setLifecycleStage(lifecycleStage);
            dto.setCatchupCompleted(catchupCompleted);
            dto.setCheckpointId(checkpointId);
            var proof = completedFeatures.get(versionOf(meta));
            if (catchupCompleted && proof != null) dto.setCoveredEventTimeMs(proof.coveredMs());
            dto.setLateDroppedEvents(getFeatureLateDroppedEvents(meta.getId()));
            dto.setMessage(message);
            deliver(dto);
        }
        if (ackClient != null && ackClient.isEnabled()) {
            // In legacy callback mode, only deliver terminal SUCCESS when catchupCompleted (or FAILED)
            if ("FAILED".equalsIgnoreCase(ackStatus) || catchupCompleted) {
                ackClient.sendAck(
                        meta.getId(),
                        meta.getVersion(),
                        effectiveJobId,
                        subtaskIndex,
                        totalSubtasks,
                        ackStatus,
                        message
                );
            }
        }
    }

    private void deliver(FeatureLoadAckRequestDto ack) {
        pendingAcks.put(ack.getFeatureId(), ack);
        try {
            effectiveAckReporter.reportAck(ack);
            pendingAcks.remove(ack.getFeatureId());
        } catch (ControlPlaneTransientException retryable) {
            onlineAckDelivered = false;
            LOG.warn("ACK pending for featureId={} subtask={}", ack.getFeatureId(), subtaskIndex);
        }
    }

    private void registerLookupDatasource(ControlBroadcastEvent.DatasourcePayload ds) {
        if (effectiveAttemptId != null && effectiveAttemptId > 0L) {
            Optional<ResolvedStorageSpecDto> resolved = TransientRuntimeCredentialManager.getInstance()
                    .getLookupDatasource(effectiveAttemptId, ds.getId());
            if (resolved.isPresent()) {
                hbaseLookupProvider.registerOrUpdateSpec(resolved.get());
                return;
            }
        }
        if ("HBASE_LOOKUP".equalsIgnoreCase(ds.getDatasourceType())) {
            Map<String, Object> mergedCfg = new LinkedHashMap<>();
            mergedCfg.putAll(ds.getSchemaMetadata());
            mergedCfg.putAll(ds.getConnectionConfig());
            if (ds.getTableName() != null && !ds.getTableName().isBlank()) {
                mergedCfg.put("tableName", ds.getTableName());
            }
            if (ds.getClusterCode() != null && !ds.getClusterCode().isBlank()) {
                mergedCfg.put("clusterCode", ds.getClusterCode());
            }
            mergedCfg.put("configVersion", ds.getConfigVersion());
            hbaseLookupProvider.registerOrUpdate(ds.getId(), ds.getDatasourceCode(), ds.getConfigVersion(), mergedCfg);
        }
    }

    private void hydrateLookupTablesFromBroadcastState(ReadOnlyContext ctx) throws Exception {
        ReadOnlyBroadcastState<Long, ControlBroadcastEvent.DatasourcePayload> dsState =
                ctx.getBroadcastState(BroadcastStateDescriptors.DATASOURCE_META_STATE);
        if (dsState == null) {
            return;
        }
        for (Map.Entry<Long, ControlBroadcastEvent.DatasourcePayload> entry : dsState.immutableEntries()) {
            ControlBroadcastEvent.DatasourcePayload ds = entry.getValue();
            if (ds != null) {
                registerLookupDatasource(ds);
            }
        }
    }

    private void ensureTransientContainersInitialized() {
        if (heldQuarantinedOutputs == null) heldQuarantinedOutputs = new LinkedHashMap<>();
        if (broadcastEpochByFeature == null) broadcastEpochByFeature = new LinkedHashMap<>();
        if (broadcastActiveByFeature == null) broadcastActiveByFeature = new LinkedHashMap<>();
        if (retiredEpochs == null) retiredEpochs = new LinkedHashMap<>();
        if (effectiveEpochByFeature == null) effectiveEpochByFeature = new LinkedHashMap<>();
        if (activeSignatureByFeature == null) activeSignatureByFeature = new LinkedHashMap<>();
        if (circuitBrokenSignatureByFeature == null) circuitBrokenSignatureByFeature = new LinkedHashMap<>();
        if (hotFeatures == null) hotFeatures = new LinkedHashMap<>();
        if (partitionMaxEventTime == null) partitionMaxEventTime = new LinkedHashMap<>();
        if (completedFeatures == null) completedFeatures = new LinkedHashMap<>();
        if (checkpointParticipants == null) checkpointParticipants = new TreeMap<>();
        if (rejectedSources == null) rejectedSources = new LinkedHashMap<>();
        if (pendingAcks == null) pendingAcks = new LinkedHashMap<>();
        if (localConsumedOffsets == null) {
            localConsumedOffsets = new ConcurrentHashMap<>();
        }
        if (loadedFeatures == null) {
            loadedFeatures = new ConcurrentHashMap<>();
        }
        if (lateDroppedByFeature == null) {
            lateDroppedByFeature = new ConcurrentHashMap<>();
        }
        if (firstCaughtUpCheckpointId == 0L && !postCatchupCheckpointCompleted) {
            firstCaughtUpCheckpointId = -1L;
            completedCatchupCheckpointId = -1L;
        }
    }
}
