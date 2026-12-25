package com.bdp.cluster.plugin;

/**
 * Canonical capability identifiers declared by {@link com.bdp.common.spi.plugin.ComponentPluginDescriptor}
 * and enforced by {@code ClusterService.requirePluginCapability(...)}.
 */
public final class PluginCapabilities {

    public static final String OPS_HEALTH = "OPS_HEALTH";
    public static final String KAFKA_SOURCE = "KAFKA_SOURCE";
    public static final String HBASE_LOOKUP = "HBASE_LOOKUP";
    public static final String HBASE_SINK = "HBASE_SINK";
    public static final String DORIS_OFFLINE = "DORIS_OFFLINE";
    public static final String DORIS_SINK = "DORIS_SINK";
    public static final String FLINK_RUNTIME = "FLINK_RUNTIME";
    public static final String DATA_EXPLORER_KAFKA = "DATA_EXPLORER_KAFKA";
    public static final String DATA_EXPLORER_HBASE = "DATA_EXPLORER_HBASE";
    public static final String DATA_EXPLORER_DORIS = "DATA_EXPLORER_DORIS";

    private PluginCapabilities() {
    }
}
