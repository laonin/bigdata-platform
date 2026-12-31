package com.bdp.common.spi;

/** Feature-owned evidence. The watermark is the inclusive frontier proven for this job. */
public interface JobCutoverProvider {
    record Evidence(long offlineWatermarkMs, long requiredLookbackMs, boolean windowOnly) {
        /** A frontier alone cannot prove that no lifetime features participate. */
        public Evidence(long offlineWatermarkMs, long requiredLookbackMs) {
            this(offlineWatermarkMs, requiredLookbackMs, false);
        }
    }

    /** No connection properties or credentials may enter this immutable subscription. */
    record Source(Long datasourceId, String physicalClusterId, String topic, String eventFormat,
                  String discriminatorField) {}

    record Subscription(java.util.List<Source> sources, long stateTtlDays, boolean retentionInsufficient) {
        public Subscription { sources = java.util.List.copyOf(sources); }
    }

    static long requiredStateTtlDays(long lookbackMs) {
        return Math.max(35L, 15L + lookbackMs / 86_400_000L + (lookbackMs % 86_400_000L == 0 ? 0 : 1));
    }

    default long validateSources(Long env, Long job, java.util.List<Source> sources) { return 0; }

    /** Called with the job locked, before the submission transaction commits. */
    default void initializeAttempt(Long env, Long job, Long attempt, Subscription subscription,
                                   Long cutover, Long lookback) {}

    /** Empty only for an unbound job. Window-only jobs use launch time as the replay anchor. */
    java.util.Optional<Evidence> automaticReplay(Long environmentId, Long jobId, long launchTs);

    Evidence verify(Long environmentId, Long jobId, long requestedCutoverMs);
}
