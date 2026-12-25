package com.bdp.flink.control;

import com.bdp.common.domain.FeatureMetadataDto;
import com.bdp.common.dto.flink.FlinkMetadataSnapshotDto;
import com.bdp.common.dto.flink.ResolvedStorageSpecDto;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Incremental diff engine translating {@link FlinkMetadataSnapshotDto} snapshots fetched through
 * {@link TransientRuntimeCredentialManager} into ordered, secret-free {@link ControlBroadcastEvent}s.
 * <p>
 * Strict ordering invariant per poll cycle:
 * <ol>
 *   <li>Lookup datasources ({@code HBASE_LOOKUP}) first, followed by sink datasources.</li>
 *   <li>Feature metadata upserts/removals second.</li>
 * </ol>
 */
public class HttpMetadataPoller {

    private final ControlPlaneClientConfig clientConfig;
    private final TransientRuntimeCredentialManager credentialManager;
    private final ControlPlaneWorkloadClient workloadClient;

    private final Map<Long, StorageIdentity> activeDatasourceFingerprints = new LinkedHashMap<>();
    private final Map<Long, String> activeFeatureFingerprints = new LinkedHashMap<>();
    private final Map<Long, Long> lastActivationEpochByFeature = new LinkedHashMap<>();
    private boolean reconcileActiveSetOnNextPoll;
    private boolean legacyCursor;
    private long sequenceCounter = 0L;
    private long pollBatchCounter = 0L;

    public HttpMetadataPoller(ControlPlaneClientConfig clientConfig) {
        this(clientConfig, TransientRuntimeCredentialManager.getInstance(), clientConfig.createClient());
    }

    public HttpMetadataPoller(ControlPlaneClientConfig clientConfig,
                              TransientRuntimeCredentialManager credentialManager,
                              ControlPlaneWorkloadClient workloadClient) {
        this.clientConfig = Objects.requireNonNull(clientConfig, "clientConfig is required");
        this.credentialManager = Objects.requireNonNull(credentialManager, "credentialManager is required");
        this.workloadClient = Objects.requireNonNull(workloadClient, "workloadClient is required");
    }

    // Resolved storage identities include credentials and must remain process-local.
    // Keep only their ids so removals are detected and live clients refresh on restore.
    // activeEpochDefinitionByFeature is retained for v2 JSON compatibility. The single
    // canonical digest in activeFeatureFingerprints now drives both diff and activation.
    public record Snapshot(Map<Long, String> activeFeatureFingerprints,
                           Map<Long, Long> lastActivationEpochByFeature,
                           Map<Long, String> activeEpochDefinitionByFeature,
                           List<Long> datasourceIds, long sequence, long batch) implements java.io.Serializable {
        public static Snapshot empty() {
            return new Snapshot(Map.of(), Map.of(), Map.of(), List.of(), 0, 0);
        }
    }

    public Snapshot snapshotState() {
        // A checkpoint before the first successful v1 poll must retain the reconciliation obligation.
        if (legacyCursor) return null;
        return new Snapshot(new LinkedHashMap<>(activeFeatureFingerprints),
                new LinkedHashMap<>(lastActivationEpochByFeature), Map.of(),
                List.copyOf(activeDatasourceFingerprints.keySet()), sequenceCounter, pollBatchCounter);
    }

    public void restoreState(Snapshot snapshot) {
        restoreState(snapshot, false);
    }

    public void restoreState(Snapshot snapshot, boolean continuous) {
        activeFeatureFingerprints.clear();
        lastActivationEpochByFeature.clear();
        legacyCursor = snapshot == null;
        // An unchanged v2 cursor produces no UPSERT. Continuous jobs still need a
        // first-poll confirmation for tasks whose local HTTP view was incomplete.
        reconcileActiveSetOnNextPoll = legacyCursor || continuous;
        activeDatasourceFingerprints.clear();
        sequenceCounter = pollBatchCounter = 0L;
        if (snapshot == null) return; // v1 split
        activeFeatureFingerprints.putAll(snapshot.activeFeatureFingerprints());
        lastActivationEpochByFeature.putAll(snapshot.lastActivationEpochByFeature());
        snapshot.datasourceIds().forEach(id -> activeDatasourceFingerprints.put(id, null));
        sequenceCounter = snapshot.sequence();
        pollBatchCounter = snapshot.batch();
    }

    public List<ControlBroadcastEvent> pollOnce() {
        FlinkMetadataSnapshotDto snapshot = credentialManager.refresh(
                clientConfig.getAttemptId(),
                workloadClient,
                clientConfig.getMaxMetadataStaleSeconds()
        );
        return diffSnapshot(snapshot);
    }

    public List<ControlBroadcastEvent> diffSnapshot(FlinkMetadataSnapshotDto snapshot) {
        if (snapshot == null) {
            return List.of();
        }
        long batchId = ++pollBatchCounter;
        List<ControlBroadcastEvent> emitted = new ArrayList<>();

        // PHASE 1: Lookup datasources first, then sink datasources (strictly ZERO secrets in payload)
        List<ResolvedStorageSpecDto> orderedSpecs = new ArrayList<>();
        if (snapshot.getLookupDatasources() != null) {
            List<ResolvedStorageSpecDto> lookups = new ArrayList<>(snapshot.getLookupDatasources().values());
            lookups.sort(Comparator.comparingLong(ResolvedStorageSpecDto::getDatasourceId));
            orderedSpecs.addAll(lookups);
        }
        if (snapshot.getSinkDatasources() != null) {
            List<ResolvedStorageSpecDto> sinks = new ArrayList<>(snapshot.getSinkDatasources().values());
            sinks.sort(Comparator.comparingLong(ResolvedStorageSpecDto::getDatasourceId));
            for (ResolvedStorageSpecDto sink : sinks) {
                if (snapshot.getLookupDatasources() == null
                        || !snapshot.getLookupDatasources().containsKey(sink.getDatasourceId())) {
                    orderedSpecs.add(sink);
                }
            }
        }

        Set<Long> currentDatasourceIds = new HashSet<>();
        for (ResolvedStorageSpecDto spec : orderedSpecs) {
            if (spec == null || spec.getDatasourceId() <= 0L) {
                continue;
            }
            long dsId = spec.getDatasourceId();
            currentDatasourceIds.add(dsId);
            StorageIdentity dsFingerprint = new StorageIdentity(spec);
            if (!dsFingerprint.equals(activeDatasourceFingerprints.get(dsId))) {
                ControlBroadcastEvent.DatasourcePayload payload =
                        ControlBroadcastEvent.DatasourcePayload.fromResolvedStorageSpecWithoutSecrets(spec);
                activeDatasourceFingerprints.put(dsId, dsFingerprint);
                emitted.add(ControlBroadcastEvent.datasourceUpsert(++sequenceCounter, batchId, payload));
            }
        }

        Iterator<Map.Entry<Long, StorageIdentity>> dsIt = activeDatasourceFingerprints.entrySet().iterator();
        while (dsIt.hasNext()) {
            Map.Entry<Long, StorageIdentity> entry = dsIt.next();
            if (!currentDatasourceIds.contains(entry.getKey())) {
                dsIt.remove();
                emitted.add(ControlBroadcastEvent.datasourceRemove(++sequenceCounter, batchId, entry.getKey()));
            }
        }

        // PHASE 2: Ready features second
        Set<Long> currentFeatureIds = new HashSet<>();
        if (snapshot.getFeatures() != null) {
            List<FeatureMetadataDto> sortedFeatures = new ArrayList<>(snapshot.getFeatures());
            sortedFeatures.sort(Comparator.comparing(
                    f -> f == null || f.getId() == null ? Long.MAX_VALUE : f.getId()));
            for (FeatureMetadataDto meta : sortedFeatures) {
                if (meta == null || meta.getId() == null) {
                    continue;
                }
                long fid = meta.getId();
                currentFeatureIds.add(fid);
                String digest = FeatureDefinitionFingerprint.of(meta);
                String previous = activeFeatureFingerprints.put(fid, digest);
                if (!digest.equals(previous)) {
                    // Pre-digest v2 cursors used colon-separated, incomplete fingerprints. Re-announce
                    // once at their existing epoch. Operators compare the actual checkpointed DTO.
                    if (previous == null || !previous.contains(":")) {
                        long last = lastActivationEpochByFeature.getOrDefault(fid, 0L);
                        lastActivationEpochByFeature.put(fid, Math.incrementExact(last));
                    }
                    var event = ControlBroadcastEvent.featureUpsert(++sequenceCounter, batchId, meta);
                    event.setActivationEpoch(lastActivationEpochByFeature.get(fid));
                    emitted.add(event);
                }
            }
        }

        Iterator<Map.Entry<Long, String>> featIt = activeFeatureFingerprints.entrySet().iterator();
        while (featIt.hasNext()) {
            Map.Entry<Long, String> entry = featIt.next();
            if (!currentFeatureIds.contains(entry.getKey())) {
                featIt.remove();
                long fid = entry.getKey();
                var event = ControlBroadcastEvent.featureRemove(++sequenceCounter, batchId, fid);
                event.setActivationEpoch(lastActivationEpochByFeature.get(fid));
                emitted.add(event);
            }
        }

        if (reconcileActiveSetOnNextPoll) {
            emitted.add(ControlBroadcastEvent.featureReconcile(++sequenceCounter, batchId, currentFeatureIds));
            reconcileActiveSetOnNextPoll = false;
            legacyCursor = false;
        }
        return emitted;
    }
}
