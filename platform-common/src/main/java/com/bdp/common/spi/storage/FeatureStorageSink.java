package com.bdp.common.spi.storage;

import java.util.Map;

/**
 * SPI #6: Pluggable feature storage sink writer (Phase 1: HBaseFeatureSink & DorisFeatureSink).
 */
public interface FeatureStorageSink extends AutoCloseable {

    /**
     * Storage identifier such as "HBASE" or "DORIS".
     */
    String storageType();

    void open(Map<String, Object> sinkConfig);

    void writeFeature(FeatureOutputRecord record);

    void flush();

    @Override
    void close();
}
