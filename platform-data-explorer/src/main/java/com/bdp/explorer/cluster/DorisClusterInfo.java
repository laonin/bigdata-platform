package com.bdp.explorer.cluster;

/**
 * Public, secret-free Doris cluster descriptor returned to the Data Explorer UI.
 */
public record DorisClusterInfo(
        String id,
        String name,
        String feHost,
        int queryPort,
        String defaultDatabase,
        String source,
        Long clusterEntityId,
        Long environmentId,
        int configVersion,
        String status,
        boolean defaultCluster
) {
}
