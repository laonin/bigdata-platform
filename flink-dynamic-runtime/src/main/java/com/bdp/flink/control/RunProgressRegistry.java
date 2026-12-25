package com.bdp.flink.control;

import com.bdp.common.domain.UnifiedEvent;

import java.util.Collections;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Legacy diagnostic API. Readiness is derived exclusively from checkpointed stream positions. */
@Deprecated
public final class RunProgressRegistry {

    private static final ConcurrentHashMap<String, ConcurrentHashMap<String, Long>> OFFSETS_BY_RUN =
            new ConcurrentHashMap<>();

    private RunProgressRegistry() {
    }

    public static void recordEventOffset(String executionRunId, UnifiedEvent event) {
        if (executionRunId == null || event == null) {
            return;
        }
        if (event.getSourceTopic() == null || event.getSourcePartition() == null || event.getSourceOffset() == null) {
            return;
        }
        String tp = event.getSourceTopic().trim() + ":" + event.getSourcePartition();
        recordOffset(executionRunId, tp, event.getSourceOffset());
    }

    public static void recordOffset(String executionRunId, String topicPartition, long offset) {
        if (executionRunId == null || topicPartition == null || topicPartition.isBlank()) {
            return;
        }
        OFFSETS_BY_RUN
                .computeIfAbsent(executionRunId, k -> new ConcurrentHashMap<>())
                .merge(topicPartition.trim(), offset, Math::max);
    }

    public static long getMaxOffset(String executionRunId, String topicPartition) {
        if (executionRunId == null || topicPartition == null) {
            return -1L;
        }
        Map<String, Long> map = OFFSETS_BY_RUN.get(executionRunId);
        if (map == null) {
            return -1L;
        }
        return map.getOrDefault(topicPartition.trim(), -1L);
    }

    public static Map<String, Long> snapshotOffsets(String executionRunId) {
        if (executionRunId == null) {
            return Collections.emptyMap();
        }
        Map<String, Long> map = OFFSETS_BY_RUN.get(executionRunId);
        return map == null ? Collections.emptyMap() : Collections.unmodifiableMap(map);
    }

    public static void clearRun(String executionRunId) {
        if (executionRunId != null) {
            OFFSETS_BY_RUN.remove(executionRunId);
        }
    }
}
