package com.bdp.common.spi.lookup;

import java.util.Map;
import java.util.Optional;

/**
 * SPI #3: Pluggable external dimension lookup provider (Phase 1: HBaseLookupProvider;
 * extensible to RedisLookupProvider, JdbcLookupProvider).
 */
public interface DimensionLookupProvider extends AutoCloseable {

    /**
     * Provider type identifier, e.g. "HBASE_LOOKUP".
     */
    String providerType();

    /**
     * Hot-registers or updates a lookup table definition without restarting the compute job.
     */
    void registerOrUpdate(long datasourceId, String datasourceCode, int version, Map<String, Object> config);

    /**
     * Queries a dimension record by datasource_code or table name and lookup key (RowKey).
     */
    Optional<Map<String, Object>> lookup(String tableOrCode, String lookupKey);

    /**
     * Returns whether a table or datasource code is currently loaded.
     */
    boolean supportsTable(String tableOrCode);

    @Override
    void close();
}
