package com.bdp.cluster.dto;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Internal-only decrypted cluster view for backend security factories and scoped workload resolvers.
 * <p>
 * MUST NEVER be serialized directly in public management REST controllers.
 */
public record ResolvedClusterConfig(
        Long id,
        Long environmentId,
        String clusterCode,
        String clusterName,
        String clusterType,
        String version,
        String deploymentMode,
        String physicalClusterId,
        boolean defaultCluster,
        String status,
        int configVersion,
        Map<String, Object> connectionConfig,
        Map<String, Object> secretConfig
) {
    public ResolvedClusterConfig {
        connectionConfig = connectionConfig == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(connectionConfig));
        secretConfig = secretConfig == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(secretConfig));
    }

    @Override
    public String toString() {
        return "ResolvedClusterConfig{" +
                "id=" + id +
                ", environmentId=" + environmentId +
                ", clusterCode='" + clusterCode + '\'' +
                ", clusterType='" + clusterType + '\'' +
                ", physicalClusterId='" + physicalClusterId + '\'' +
                ", status='" + status + '\'' +
                ", configVersion=" + configVersion +
                ", secretKeys=" + secretConfig.keySet() +
                '}';
    }
}
