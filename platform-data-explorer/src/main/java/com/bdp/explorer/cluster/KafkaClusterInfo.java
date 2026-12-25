package com.bdp.explorer.cluster;

/**
 * Public metadata descriptor for a browsable Kafka cluster in the active environment.
 * <p>
 * Contains zero secret fields.
 */
public record KafkaClusterInfo(
        String id,
        String name,
        String bootstrapServers,
        String source,
        Long clusterDbId,
        Long environmentId,
        int configVersion,
        String status,
        boolean defaultCluster
) {
    public KafkaClusterInfo(String id, String name, String bootstrapServers, String source) {
        this(id, name, bootstrapServers, source, null, null, 1, "ACTIVE", "default".equals(id));
    }
}
