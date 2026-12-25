package com.bdp.cluster.connectivity;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Probes live big data clusters to verify connectivity, extract the remote
 * {@code physicalClusterId}, and collect operational health diagnostics.
 */
public interface ClusterPhysicalProber {

    record ProbeOutcome(
            boolean reachable,
            String healthStatus,
            String physicalClusterId,
            String detectedVersion,
            String message,
            long latencyMs,
            Map<String, Object> metrics
    ) {
        public ProbeOutcome {
            metrics = metrics == null
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(metrics));
        }
    }

    ProbeOutcome probe(
            String clusterCode,
            String clusterType,
            int configVersion,
            Map<String, Object> connectionConfig,
            Map<String, Object> secretConfig
    );
}
