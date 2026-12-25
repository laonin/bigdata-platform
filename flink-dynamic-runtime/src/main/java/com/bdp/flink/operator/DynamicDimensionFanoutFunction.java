package com.bdp.flink.operator;

import com.bdp.common.domain.FeatureMetadataDto;
import com.bdp.common.domain.UnifiedEvent;
import com.bdp.flink.control.ControlBroadcastEvent;
import com.bdp.flink.control.FeatureDefinitionFingerprint;
import com.bdp.flink.control.TransientRuntimeCredentialManager;
import com.bdp.flink.control.CutoverPlan;
import org.apache.flink.api.common.functions.OpenContext;
import org.apache.flink.runtime.state.KeyGroupRangeAssignment;
import com.bdp.flink.routing.CompositeKeyEncoder;
import com.bdp.flink.routing.RoutedFeatureEvent;
import org.apache.flink.api.common.state.BroadcastState;
import org.apache.flink.api.common.state.ReadOnlyBroadcastState;
import org.apache.flink.streaming.api.functions.co.BroadcastProcessFunction;
import org.apache.flink.util.Collector;

import org.apache.flink.api.common.state.ListState;
import org.apache.flink.api.common.state.ListStateDescriptor;
import org.apache.flink.api.common.state.OperatorStateStore;
import org.apache.flink.runtime.state.FunctionInitializationContext;
import org.apache.flink.runtime.state.FunctionSnapshotContext;
import org.apache.flink.streaming.api.checkpoint.CheckpointedFunction;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Dynamic composite dimension fan-out operator.
 * <p>
 * Matches each incoming {@link UnifiedEvent} against active features in {@code BroadcastState} by
 * {@code (datasourceId, sourceTable)}, extracts each feature's configured dimension subset, and emits
 * routed envelopes keyed by {@code featureId@dim1=v1#dim2=v2} for independent downstream {@code keyBy}.
 */
public class DynamicDimensionFanoutFunction
        extends BroadcastProcessFunction<UnifiedEvent, ControlBroadcastEvent, RoutedFeatureEvent>
        implements CheckpointedFunction {
    private static final long serialVersionUID = 1L;

    private DynamicFeatureComputeFunction.V2RuntimeOptions options;
    private transient Map<Long, FeatureMetadataDto> routes;
    private transient String[] progressKeys;
    private transient Map<String, History> histories;
    private transient ListState<PartitionHistory> historyState;
    private transient ListState<PartitionHistory> legacyHistoryState;
    private transient Map<Long, FeatureMetadataDto> restoredBroadcastFeatures;
    private transient ListState<String> routeState;
    private transient Map<Long, Long> lastActivationEpochByFeature;
    private transient Map<Long, String> replayedVersions;
    private transient boolean restored;
    private transient Map<Long, FeatureMetadataDto> pendingReplay;
    private transient Set<Long> unconfirmedRestoredIds;
    private transient OperatorStateStore operatorState;
    private transient Map<Long, ListState<UnifiedEvent>> pendingUnconfirmedEvents;
    private transient Map<Long, Map<String, Integer>> pendingCounts;
    private transient Set<Long> confirmedOnOpen;
    private transient long horizonMs;

    // Keep each partition and its eviction evidence in one indivisible operator-state entry.
    public static class PartitionHistory {
        public String partition;
        public long maxTimestamp;
        public long missingThrough;
        public UnifiedEvent[] events;
    }

    private static final class History {
        final Deque<UnifiedEvent> events = new ArrayDeque<>();
        long maxTimestamp = -1;
        long missingThrough = Long.MIN_VALUE;
    }

    @Override
    public void initializeState(FunctionInitializationContext context) throws Exception {
        lastActivationEpochByFeature = new LinkedHashMap<>();
        replayedVersions = new LinkedHashMap<>();
        unconfirmedRestoredIds = new HashSet<>();
        pendingUnconfirmedEvents = new LinkedHashMap<>();
        pendingCounts = new LinkedHashMap<>();
        confirmedOnOpen = new HashSet<>();
        routeState = context.getOperatorStateStore().getUnionListState(
                new ListStateDescriptor<>("fanout-active-versions", String.class));
        if (options != null) {
            histories = new LinkedHashMap<>();
            // Do not change the distribution mode of the existing split-distributed descriptor.
            historyState = context.getOperatorStateStore().getUnionListState(
                    new ListStateDescriptor<>("fanout-partition-history-union", PartitionHistory.class));
            legacyHistoryState = context.getOperatorStateStore().getListState(
                    new ListStateDescriptor<>("fanout-partition-history", PartitionHistory.class));
        }
        restored = context.isRestored();
        if (!restored) return;
        restoredBroadcastFeatures = new LinkedHashMap<>();
        var broadcast = context.getOperatorStateStore().getBroadcastState(BroadcastStateDescriptors.FEATURE_META_STATE);
        for (var entry : broadcast.immutableEntries()) restoredBroadcastFeatures.put(entry.getKey(), entry.getValue());
        for (String route : routeState.get()) {
            if (route.startsWith("pending/")) {
                unconfirmedRestoredIds.add(Long.parseLong(route.substring("pending/".length())));
                continue;
            }
            // Legacy entries are id/version or id/epoch/version/cutoff. New entries are id/epoch/digest,
            // with an empty suffix for a removed route. Union state can contain replicas.
            String[] parts = route.split("/", 3);
            long id = Long.parseLong(parts[0]);
            long epoch = parts.length == 2 ? 1L : Long.parseLong(parts[1]);
            if (epoch < lastActivationEpochByFeature.getOrDefault(id, 0L)) continue;
            lastActivationEpochByFeature.put(id, epoch);
            String version = parts.length == 2 ? parts[1] : parts[2];
            if (version.isEmpty()) replayedVersions.remove(id);
            else replayedVersions.put(id, version);
        }
        if (options == null) {
            restoredBroadcastFeatures.values().forEach(meta -> beginRoute(meta, 0));
            return;
        }
        operatorState = context.getOperatorStateStore();
        // Old list entries are already assigned exactly once by Flink. For union entries,
        // only one reader may replay a partition. Keep its watermark on other readers too:
        // the Kafka split can resume on a different task without implying a missing prefix.
        for (var saved : legacyHistoryState.get()) restoreHistory(saved, true);
        var task = getRuntimeContext().getTaskInfo();
        for (var saved : historyState.get()) {
            int partition = Integer.parseInt(saved.partition.substring(saved.partition.lastIndexOf(':') + 1));
            restoreHistory(saved, partition % task.getNumberOfParallelSubtasks() == task.getIndexOfThisSubtask());
        }
    }

    private void restoreHistory(PartitionHistory saved, boolean owner) {
        History history = histories.computeIfAbsent(saved.partition, ignored -> new History());
        history.maxTimestamp = Math.max(history.maxTimestamp, saved.maxTimestamp);
        history.missingThrough = Math.max(history.missingThrough, saved.missingThrough);
        if (owner) history.events.addAll(List.of(saved.events));
    }

    @Override
    public void snapshotState(FunctionSnapshotContext context) throws Exception {
        routeState.clear();
        for (var entry : lastActivationEpochByFeature.entrySet()) {
            long id = entry.getKey();
            routeState.add(id + "/" + entry.getValue() + "/" + replayedVersions.getOrDefault(id, ""));
        }
        if (options == null) return;
        for (long id : pendingUnconfirmedEvents.keySet()) routeState.add("pending/" + id);
        legacyHistoryState.clear();
        historyState.clear();
        for (var entry : histories.entrySet()) {
            if (entry.getValue().events.isEmpty()) continue;
            var saved = new PartitionHistory();
            saved.partition = entry.getKey();
            var history = entry.getValue();
            saved.maxTimestamp = history.maxTimestamp;
            saved.missingThrough = history.missingThrough;
            saved.events = history.events.toArray(UnifiedEvent[]::new);
            historyState.add(saved);
        }
    }

    private boolean alreadyReplayed(FeatureMetadataDto meta, String digest) {
        String previous = replayedVersions.get(meta.getId());
        return digest.equals(previous) || (meta.getVersion() + "/" + meta.getCutoffTs()).equals(previous)
                || Integer.toString(meta.getVersion()).equals(previous); // pre-epoch checkpoint
    }

    private boolean beginRoute(FeatureMetadataDto meta, long controlEpoch) {
        long id = meta.getId();
        long last = lastActivationEpochByFeature.getOrDefault(id, 0L);
        String digest = FeatureDefinitionFingerprint.of(meta);
        long epoch = DynamicFeatureComputeFunction.activationEpoch(last, controlEpoch, alreadyReplayed(meta, digest));
        replayedVersions.put(id, digest);
        if (epoch == last) return false;
        lastActivationEpochByFeature.put(id, epoch);
        return true;
    }

    private void removeRoute(long id) {
        discardPending(id);
        if (routes != null) routes.remove(id);
        if (pendingReplay != null) pendingReplay.remove(id);
        replayedVersions.remove(id);
    }

    // Suspended routes keep their digest and epoch. Only retirement ends an activation.
    private void collectFeature(FeatureMetadataDto meta, RoutedFeatureEvent row, Collector<RoutedFeatureEvent> out) {
        row.setDefinitionDigest(replayedVersions.get(meta.getId()));
        if (options == null || options.getControlPlaneClientConfig() == null) row.setFeatureDefinition(meta);
        row.setActivationEpoch(lastActivationEpochByFeature.get(row.getFeatureId()));
        out.collect(row);
    }

    private void updateHorizon() {
        long longest = options.getMaxWindowLookbackMs();
        for (var meta : routes.values()) {
            if (!"LIFETIME".equalsIgnoreCase(meta.getWindowType()))
                longest = Math.max(longest, DynamicFeatureComputeFunction.resolveFeatureWindowLookbackMs(meta));
        }
        long skew = options.getMaxOutOfOrdernessMs();
        horizonMs = Math.max(options.getFanoutLookbackMs(),
                skew > (Long.MAX_VALUE - longest) / 2 ? Long.MAX_VALUE : longest + 2 * skew);
    }

    public DynamicDimensionFanoutFunction() {}

    /** Kept for callers using a legacy broadcast-only topology. */
    public DynamicDimensionFanoutFunction(String executionRunId) {}

    public static DynamicDimensionFanoutFunction forRuntime(DynamicFeatureComputeFunction.V2RuntimeOptions options) {
        DynamicDimensionFanoutFunction fanout = new DynamicDimensionFanoutFunction();
        fanout.options = options;
        return fanout;
    }

    @Override
    public void open(OpenContext context) throws Exception {
        if (lastActivationEpochByFeature == null) lastActivationEpochByFeature = new LinkedHashMap<>();
        if (replayedVersions == null) replayedVersions = new LinkedHashMap<>();
        if (options == null) return;
        var manager = TransientRuntimeCredentialManager.getInstance();
        var config = options.getControlPlaneClientConfig();
        var snapshot = config == null ? manager.getCachedSnapshot(options.getAttemptId()).orElseThrow()
                : manager.refresh(config);
        if (config != null && !restored) {
            CutoverPlan.validateSnapshot(options.getCutoverTs(), options.getMaxWindowLookbackMs(),
                    options.getEndOffsetsAtLaunch(), snapshot);
        }
        routes = new LinkedHashMap<>();
        if (histories == null) histories = new LinkedHashMap<>();
        pendingReplay = new LinkedHashMap<>();
        // HTTP can confirm a checkpointed definition, but cannot introduce a new epoch.
        if (!restored || config == null) {
            for (FeatureMetadataDto feature : snapshot.getFeatures()) {
                if (options.acceptsSource(feature)) routes.put(feature.getId(), feature);
            }
        }
        if (restored) routes.putAll(restoredBroadcastFeatures);
        restoredBroadcastFeatures = null;
        if (restored && config != null) quarantineRestoredRoutes(snapshot.getFeatures());
        operatorState = null;

        updateHorizon();
        // A version introduced while the job was down has no broadcast transition to replay.
        for (var meta : routes.values()) {
            if (unconfirmedRestoredIds.contains(meta.getId())) continue;
            if (restored && meta.isActivatedAfterBootstrap() && !alreadyReplayed(meta, FeatureDefinitionFingerprint.of(meta))) {
                pendingReplay.put(meta.getId(), meta);
            } else {
                beginRoute(meta, 0);
            }
        }

        // Both operators inherit the same parallelism and maximum parallelism. Send each marker
        // over the very same FIFO keyBy channels as the preceding rows (also for idle keys).
        var task = getRuntimeContext().getTaskInfo();
        int parallelism = task.getNumberOfParallelSubtasks();
        int max = task.getMaxNumberOfParallelSubtasks();
        progressKeys = new String[parallelism];
        for (int i = 0, remaining = parallelism; remaining > 0; i++) {
            String key = "bdp-position-" + i;
            int target = KeyGroupRangeAssignment.assignKeyToParallelOperator(key, max, parallelism);
            if (progressKeys[target] == null) {
                progressKeys[target] = key;
                remaining--;
            }
        }
    }

    @Override
    public void processElement(UnifiedEvent event,
                               ReadOnlyContext ctx,
                               Collector<RoutedFeatureEvent> out) throws Exception {
        if (event == null) {
            return;
        }
        flushPending(out);
        if (event.getDatasourceId() == -1L && progressKeys != null) {
            for (String key : progressKeys) {
                out.collect(new RoutedFeatureEvent(-1L, null, 0, key, null, null, event));
            }
            return;
        }
        boolean advanced = false;
        if (progressKeys != null && event.getDatasourceId() > 0 && event.getSourceTopic() != null
                && event.getSourcePartition() != null && event.getEventTimeMs() >= 0) {
            String tp = event.getSourceTopic().trim() + ":" + event.getSourcePartition();
            History history = histories.computeIfAbsent(tp, ignored -> new History());
            if (history.maxTimestamp < 0 && event.getSourceOffset() != null && event.getSourceOffset() > 0) {
                long skew = options.getMaxOutOfOrdernessMs();
                history.missingThrough = Math.min(Long.MAX_VALUE - skew, event.getEventTimeMs()) + skew;
                // The first record on a newly discovered partition can itself expose a gap.
                for (var meta : routes.values()) {
                    if (!meta.isActivatedAfterBootstrap() || !subscribed(meta, event)) continue;
                    if (unconfirmedRestoredIds.contains(meta.getId())) {
                        // A tableless entry in the pending queue carries the deferred gap receipt.
                        var gap = copyEvent(event);
                        gap.setTableName(null);
                        gap.setEventTimeMs(history.missingThrough);
                        pendingUnconfirmedEvents.get(meta.getId()).add(gap);
                    } else {
                        marker(meta, event, -1L, history.missingThrough, out);
                    }
                }
            }
            advanced = event.getEventTimeMs() > history.maxTimestamp;
            history.maxTimestamp = Math.max(event.getEventTimeMs(), history.maxTimestamp);
            // Flink may reuse the input object on the next call.
            history.events.addLast(copyEvent(event));
            while (history.events.size() > options.getFanoutMaxEventsPerPartition()
                    || history.events.getFirst().getEventTimeMs() < history.maxTimestamp - horizonMs) {
                history.missingThrough = Math.max(history.missingThrough, history.events.removeFirst().getEventTimeMs());
            }
        }
        if (event.getTableName() != null) {
            for (long id : unconfirmedRestoredIds) {
                var meta = routes.get(id);
                if (meta != null && !matchesEvent(meta, event)) continue;
                countPending(id, event);
                pendingUnconfirmedEvents.get(id).add(copyEvent(event));
            }
            routeFeatures(event, ctx, out);
        }
        if (advanced) {
            for (String key : progressKeys)
                out.collect(new RoutedFeatureEvent(-2L, null, 0, key, null, null, event));
        }
    }

    private static UnifiedEvent copyEvent(UnifiedEvent event) {
        var copy = new UnifiedEvent(event.getDatasourceId(), event.getDatabaseName(), event.getTableName(),
                event.getChangeKind(), event.getEventTimeMs(), event.getFields(), event.getOldFields());
        copy.setSourceTopic(event.getSourceTopic());
        copy.setSourcePartition(event.getSourcePartition());
        copy.setSourceOffset(event.getSourceOffset());
        copy.setKafkaRecordTimestampMs(event.getKafkaRecordTimestampMs());
        return copy;
    }

    private void quarantineRestoredRoutes(List<FeatureMetadataDto> features) throws Exception {
        var current = FeatureDefinitionFingerprint.index(features);
        // A bootstrap checkpoint can precede the first broadcast of its definition.
        for (var meta : features) {
            if (replayedVersions.containsKey(meta.getId()) && alreadyReplayed(meta, current.get(meta.getId())))
                routes.putIfAbsent(meta.getId(), meta);
        }
        var candidates = new HashSet<>(replayedVersions.keySet());
        candidates.addAll(routes.keySet());
        for (long id : candidates) {
            var meta = routes.get(id);
            String digest = meta == null ? null : FeatureDefinitionFingerprint.of(meta);
            if (meta != null && alreadyReplayed(meta, digest)) {
                // Bind pre-digest cursors to the checkpointed script before a replacement arrives.
                replayedVersions.put(id, digest);
            }
            if (digest == null || !digest.equals(current.get(id))) {
                unconfirmedRestoredIds.add(id);
            } else if (unconfirmedRestoredIds.remove(id)) {
                confirmedOnOpen.add(id);
            } else {
                continue;
            }
            restorePending(id);
        }
    }

    private void restorePending(long id) throws Exception {
        // Split distribution delivers each buffered row once. Separate queues let a
        // subset of routes resume across another checkpoint without duplicate delivery.
        var events = operatorState.getListState(new ListStateDescriptor<>("fanout-unconfirmed-" + id, UnifiedEvent.class));
        pendingUnconfirmedEvents.put(id, events);
        pendingCounts.put(id, new LinkedHashMap<>());
        for (var event : events.get()) if (event.getTableName() != null) countPending(id, event);
    }

    private void countPending(long id, UnifiedEvent event) {
        String partition = event.getSourceTopic() + ":" + event.getSourcePartition();
        if (pendingCounts.get(id).merge(partition, 1, Integer::sum) > options.getFanoutMaxEventsPerPartition()) {
            // Fail before a checkpoint can advance past an undelivered row.
            throw new IllegalStateException("FANOUT_UNCONFIRMED_BUFFER_FULL feature=" + id + " partition=" + partition);
        }
    }

    private void discardPending(long id) {
        unconfirmedRestoredIds.remove(id);
        confirmedOnOpen.remove(id);
        pendingCounts.remove(id);
        var events = pendingUnconfirmedEvents.remove(id);
        if (events != null) events.clear();
    }

    private void drainPending(FeatureMetadataDto meta, Collector<RoutedFeatureEvent> out) throws Exception {
        long id = meta.getId();
        for (var event : pendingUnconfirmedEvents.get(id).get()) {
            if (event.getTableName() == null) marker(meta, event, -1L, event.getEventTimeMs(), out);
            else if (matchesEvent(meta, event)) routeLive(meta, event, out);
        }
        discardPending(id);
    }

    private void flushPending(Collector<RoutedFeatureEvent> out) throws Exception {
        // open() has no collector. Flush prior-checkpoint rows before the next live row.
        if (!confirmedOnOpen.isEmpty()) {
            for (long id : Set.copyOf(confirmedOnOpen)) drainPending(routes.get(id), out);
        }
        if (pendingReplay == null || pendingReplay.isEmpty()) return;
        for (var meta : pendingReplay.values()) {
            if (beginRoute(meta, 0)) replay(meta, out);
        }
        pendingReplay.clear();
    }

    private static boolean subscribed(FeatureMetadataDto meta, UnifiedEvent event) {
        return meta.getDatasourceId() == null || meta.getDatasourceId() <= 0
                || meta.getDatasourceId() == event.getDatasourceId();
    }

    private void marker(FeatureMetadataDto meta, UnifiedEvent sample, long preActivationMax,
                        long ceiling, Collector<RoutedFeatureEvent> out) {
        UnifiedEvent partition = new UnifiedEvent();
        partition.setDatasourceId(sample.getDatasourceId());
        partition.setEventTimeMs(preActivationMax);
        partition.setSourceTopic(sample.getSourceTopic());
        partition.setSourcePartition(sample.getSourcePartition());
        for (String key : progressKeys) {
            var receipt = new RoutedFeatureEvent(meta.getId(), meta.getFeatureCode(), meta.getVersion(),
                    key, null, null, partition);
            receipt.setUnbufferedMaxTs(ceiling);
            collectFeature(meta, receipt, out);
        }
    }

    private void replay(FeatureMetadataDto meta, Collector<RoutedFeatureEvent> out) {
        if ("LIFETIME".equalsIgnoreCase(meta.getWindowType())) return;
        long lookback = DynamicFeatureComputeFunction.resolveFeatureWindowLookbackMs(meta);
        for (History history : histories.values()) {
            if (history.events.isEmpty() || !subscribed(meta, history.events.getFirst())) continue;
            long floor = history.maxTimestamp - lookback - options.getMaxOutOfOrdernessMs();
            long gap = history.missingThrough;
            for (var event : history.events) {
                if (event.getEventTimeMs() < floor && matchesEvent(meta, event))
                    gap = Math.max(gap, event.getEventTimeMs());
            }
            marker(meta, history.events.getFirst(), history.maxTimestamp, gap, out);
            for (var event : history.events) {
                if (event.getEventTimeMs() >= floor && matchesEvent(meta, event))
                    emit(meta, event, true, out);
            }
        }
    }

    private void routeFeatures(UnifiedEvent event, ReadOnlyContext ctx, Collector<RoutedFeatureEvent> out) throws Exception {
        ReadOnlyBroadcastState<Long, FeatureMetadataDto> features =
                ctx.getBroadcastState(BroadcastStateDescriptors.FEATURE_META_STATE);

        Iterable<Map.Entry<Long, FeatureMetadataDto>> entries =
                routes == null ? features.immutableEntries() : routes.entrySet();
        for (Map.Entry<Long, FeatureMetadataDto> entry : entries) {
            FeatureMetadataDto meta = entry.getValue();
            if (meta == null || unconfirmedRestoredIds.contains(entry.getKey())) {
                continue;
            }
            if (!matchesEvent(meta, event)) {
                continue;
            }
            routeLive(meta, event, out);
        }
    }

    private void routeLive(FeatureMetadataDto meta, UnifiedEvent event, Collector<RoutedFeatureEvent> out) {
        // Idle key groups must see the same feature-specific event time as busy groups.
        if (meta.isActivatedAfterBootstrap() && progressKeys != null && meta.getStatus() == 0) {
            for (String key : progressKeys)
                collectFeature(meta, new RoutedFeatureEvent(meta.getId(), meta.getFeatureCode(), meta.getVersion(),
                        key, null, null, event), out);
        }
        emit(meta, event, false, out);
    }

    private void emit(FeatureMetadataDto meta, UnifiedEvent event, boolean replayed,
                      Collector<RoutedFeatureEvent> out) {
        var encoded = CompositeKeyEncoder.encode(meta.getId(), meta.getDimensions(), event.getFields());
        if (encoded == null) return;
        var routed = new RoutedFeatureEvent(meta.getId(), meta.getFeatureCode(), meta.getVersion(),
                encoded.routingKey(), encoded.compositeKey(), encoded.dimensions(), event);
        routed.setReplayedFromFanoutBuffer(replayed);
        collectFeature(meta, routed, out);
    }

    @Override
    public void processBroadcastElement(ControlBroadcastEvent control,
                                        Context ctx,
                                        Collector<RoutedFeatureEvent> out) throws Exception {
        if (control == null || control.getEventType() == null) {
            return;
        }
        BroadcastState<Long, FeatureMetadataDto> featureState =
                ctx.getBroadcastState(BroadcastStateDescriptors.FEATURE_META_STATE);
        BroadcastState<Long, ControlBroadcastEvent.DatasourcePayload> dsState =
                ctx.getBroadcastState(BroadcastStateDescriptors.DATASOURCE_META_STATE);

        switch (control.getEventType()) {
            case DATASOURCE_UPSERT -> {
                if (control.getDatasource() != null) {
                    dsState.put(control.getDatasource().getId(), control.getDatasource());
                }
            }
            case DATASOURCE_REMOVE -> {
                if (control.getRemovedId() != null) {
                    dsState.remove(control.getRemovedId());
                }
            }
            case FEATURE_UPSERT -> {
                if (control.getFeature() != null && control.getFeature().getId() != null) {
                    if (options != null && !options.acceptsSource(control.getFeature())) {
                        long id = control.getFeature().getId();
                        var current = routes.get(id);
                        if (current == null || current.getVersion() <= control.getFeature().getVersion()) {
                            featureState.remove(id);
                            removeRoute(id);
                        }
                        return;
                    }
                    var meta = control.getFeature();
                    var previous = routes == null ? featureState.get(meta.getId()) : routes.get(meta.getId());
                    if (previous != null && previous.getVersion() > meta.getVersion()) return;
                    if (routes != null) routes.put(meta.getId(), meta);
                    if (pendingReplay != null) pendingReplay.remove(meta.getId());
                    if (beginRoute(meta, control.getActivationEpoch()) && options != null) {
                        discardPending(meta.getId());
                        updateHorizon();
                        replay(meta, out);
                    } else if (pendingUnconfirmedEvents.containsKey(meta.getId())) {
                        drainPending(meta, out);
                    }
                    featureState.put(meta.getId(), meta);
                }
            }
            case FEATURE_RECONCILE -> {
                var absent = new HashSet<>(replayedVersions.keySet());
                absent.addAll(unconfirmedRestoredIds);
                if (routes != null) absent.addAll(routes.keySet());
                for (var entry : featureState.immutableEntries()) absent.add(entry.getKey());
                absent.removeAll(control.getActiveFeatureIds());
                for (long id : absent) {
                    featureState.remove(id);
                    removeRoute(id);
                }
                Map<Long, FeatureMetadataDto> refreshed = null;
                for (long id : Set.copyOf(unconfirmedRestoredIds)) {
                    var meta = routes.get(id);
                    if (meta == null) {
                        // A digest-only checkpoint needs the DTO before its rows can be routed.
                        if (refreshed == null) {
                            refreshed = new LinkedHashMap<>();
                            var snapshot = TransientRuntimeCredentialManager.getInstance()
                                    .refresh(options.getControlPlaneClientConfig());
                            for (var feature : snapshot.getFeatures()) refreshed.put(feature.getId(), feature);
                        }
                        meta = refreshed.get(id);
                        if (meta == null || !alreadyReplayed(meta, FeatureDefinitionFingerprint.of(meta)))
                            throw new IllegalStateException("RESTORED_FEATURE_DEFINITION_NOT_READY");
                        routes.put(id, meta);
                        featureState.put(id, meta);
                        updateHorizon();
                    }
                    drainPending(meta, out);
                }
            }
            case FEATURE_REMOVE -> {
                if (control.getRemovedId() != null) {
                    featureState.remove(control.getRemovedId());
                    removeRoute(control.getRemovedId());
                    if (control.getActivationEpoch() > 0)
                        lastActivationEpochByFeature.merge(control.getRemovedId(), control.getActivationEpoch(), Math::max);
                }
            }
        }
        // A REMOVE or replacement must cancel the corresponding deferred replay first.
        flushPending(out);
    }

    private boolean matchesEvent(FeatureMetadataDto meta, UnifiedEvent event) {
        if (meta.getDatasourceId() != null && meta.getDatasourceId() > 0
                && event.getDatasourceId() > 0
                && !meta.getDatasourceId().equals(event.getDatasourceId())) {
            return false;
        }
        if (meta.getSourceTable() != null && !meta.getSourceTable().isBlank()) {
            return meta.getSourceTable().equalsIgnoreCase(event.getTableName());
        }
        return true;
    }
}
