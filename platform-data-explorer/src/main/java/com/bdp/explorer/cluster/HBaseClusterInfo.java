package com.bdp.explorer.cluster;

/**
 * Public metadata descriptor for a browsable HBase cluster in the active environment.
 * <p>
 * Contains zero secret fields.
 */
public record HBaseClusterInfo(
        String id,
        String name,
        String zkQuorum,
        int zkPort,
        String source,
        Long clusterDbId,
        Long environmentId,
        int configVersion,
        String status,
        boolean defaultCluster
) {
    public HBaseClusterInfo(String id, String name, String zkQuorum, int zkPort, String source) {
        this(id, name, zkQuorum, zkPort, source, null, null, 1, "ACTIVE", "default".equals(id));
    }
}
