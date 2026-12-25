package com.bdp.flink.control;

import com.bdp.common.domain.FeatureMetadataDto;
import com.bdp.common.dto.flink.FlinkBootstrapSpecDto;
import com.bdp.common.dto.flink.FlinkMetadataSnapshotDto;
import com.bdp.flink.operator.DynamicFeatureComputeFunction;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** Validates the attempt's immutable replay boundary before any Kafka splits are assigned. */
public final class CutoverPlan {
    private CutoverPlan() {}

    public static Set<Long> subscribedDatasourceIds(FlinkBootstrapSpecDto spec) {
        return spec.getTopicBindings().stream().map(binding -> binding.getDatasourceId())
                .filter(id -> id > 0).collect(Collectors.toUnmodifiableSet());
    }

    public static void validate(FlinkBootstrapSpecDto spec) {
        Long cutoff = spec.getCutoverTs();
        Long start = spec.getReplayStartTimestampMs();
        if (start != null && start <= 0) throw invalid("REPLAY_START_INVALID");
        if (cutoff == null) return;
        long skew = spec.getMaxOutOfOrdernessMs();
        long lookback = spec.getMaxWindowLookbackMs();
        if (cutoff <= 0 || skew < 0 || lookback < 0 || lookback >= cutoff || skew >= cutoff - lookback
                || start == null || start != cutoff - lookback - skew) {
            throw invalid("REPLAY_START_INVALID");
        }
        Map<String, Integer> partitions = new HashMap<>();
        spec.getTopicBindings().forEach(b -> partitions.put(b.getTopic().trim(), 0));
        if (partitions.isEmpty() || spec.getEndOffsetsAtLaunch().isEmpty()) throw invalid("LAUNCH_OFFSETS_MISSING");
        spec.getEndOffsetsAtLaunch().forEach((key, end) -> {
            int colon = key == null ? -1 : key.lastIndexOf(':');
            if (colon < 1 || end == null || end < 0 || !partitions.containsKey(key.substring(0, colon))) {
                throw invalid("LAUNCH_OFFSETS_INVALID");
            }
            partitions.merge(key.substring(0, colon), 1, Integer::sum);
        });
        partitions.forEach((topic, count) -> {
            if (count == 0) throw invalid("LAUNCH_OFFSETS_MISSING");
            for (int i = 0; i < count; i++) {
                if (!spec.getEndOffsetsAtLaunch().containsKey(topic + ":" + i)) throw invalid("LAUNCH_OFFSETS_GAP");
            }
        });
    }

    public static void validateSnapshot(Long cutoff, long lookback, Map<String, Long> offsets,
                                        FlinkMetadataSnapshotDto snapshot) {
        if (!Objects.equals(cutoff, snapshot.getCutoverTs()) || !offsets.equals(snapshot.getEndOffsetsAtLaunch())) {
            throw invalid("LAUNCH_SNAPSHOT_MISMATCH");
        }
        if (cutoff == null) return;
        if (snapshot.getFeatures().isEmpty()) throw invalid("CUTOVER_FEATURES_MISSING");
        snapshot.getFeatures().forEach(feature -> validateFeature(cutoff, lookback, feature));
    }

    public static void validateFeature(long cutoff, long lookback, FeatureMetadataDto feature) {
        if (feature == null || feature.getId() == null) throw invalid("CUTOVER_FEATURE_INVALID");
        if ("LIFETIME".equalsIgnoreCase(feature.getWindowType())) {
            if (!Objects.equals(feature.getCutoffTs(), cutoff) || !"READY".equals(feature.getBackfillStatus())) {
                throw invalid("OFFLINE_BASELINE_MISMATCH");
            }
            return;
        }
        if (!"PERIOD_COMPARE".equalsIgnoreCase(feature.getWindowType())
                && (feature.getWindowSizeSeconds() == null || feature.getWindowSizeSeconds() <= 0)) {
            throw invalid("WINDOW_SIZE_INVALID");
        }
        if (!feature.isActivatedAfterBootstrap() && lookback < DynamicFeatureComputeFunction.resolveFeatureWindowLookbackMs(feature)) {
            throw invalid("WINDOW_LOOKBACK_INSUFFICIENT");
        }
    }

    private static IllegalArgumentException invalid(String code) {
        return new IllegalArgumentException(code);
    }
}
