package com.bdp.cluster.dto;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public record ClusterProbeResponse(
        Long clusterId,
        String clusterCode,
        String clusterType,
        boolean reachable,
        String healthStatus,
        String clusterStatus,
        String physicalClusterId,
        String detectedVersion,
        String message,
        long latencyMs,
        Integer configVersion,
        boolean fencedCollision,
        Map<String, Object> metrics,
        Instant checkedAt
) {
    public ClusterProbeResponse {
        metrics = metrics == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(metrics));
    }
}
