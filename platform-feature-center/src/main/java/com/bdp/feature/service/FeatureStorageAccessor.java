package com.bdp.feature.service;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Abstraction over live HBase 3.0.1 and Doris 4.2.0 feature value storage and offline SQL recalculation.
 * Allows clean production execution against WSL2 HBase/Doris as well as deterministic test doubles.
 */
public interface FeatureStorageAccessor {

    record StoredFeatureValue(
            String compositeKey,
            BigDecimal baseVal,
            BigDecimal rtDelta,
            BigDecimal totalVal,
            Integer version,
            Long cutoffTs,
            Long updatedAt
    ) {
    }

    record BaselineWriteRow(
            String featureCode,
            String compositeKey,
            Map<String, String> dimensions,
            BigDecimal baseVal,
            Long cutoffTs,
            int featureVersion
    ) {
    }

    /**
     * Read a single online feature record by (storageType, targetTable, featureCode, compositeKey).
     */
    Optional<StoredFeatureValue> readOnlineValue(
            String storageType,
            String dorisDatabase,
            String targetTable,
            String featureCode,
            String compositeKey
    );

    /**
     * Sample up to `limit` live online records stored for `featureCode` (for automatic reconciliation discovery).
     */
    List<StoredFeatureValue> listOnlineValues(
            String storageType,
            String dorisDatabase,
            String targetTable,
            String featureCode,
            int limit
    );

    /**
     * Execute an independent Doris offline recalculation SQL returning map of compositeKey -> expectedValue.
     */
    Map<String, BigDecimal> runDorisOfflineRecalculation(String dorisDatabase, String sql);

    /**
     * Persist <= T0 offline baseline rows into HBase 3.0.1 (used by OfflineBackfillDispatcher for HBASE targets).
     */
    int writeHBaseBaselines(String targetTable, List<BaselineWriteRow> rows);

    default Optional<StoredFeatureValue> readOnlineValue(Long environmentId, Long sinkDatasourceId, String featureCode, String compositeKey) {
        throw new UnsupportedOperationException("Scoped storage access required");
    }
    default List<StoredFeatureValue> listOnlineValues(Long environmentId, Long sinkDatasourceId, String featureCode, int limit) {
        throw new UnsupportedOperationException("Scoped storage access required");
    }
    default Map<String, BigDecimal> runDorisOfflineRecalculation(Long environmentId, Long datasourceId, String sql) {
        throw new UnsupportedOperationException("Scoped storage access required");
    }
    private static int batchVersion(List<BaselineWriteRow> rows) {
        if (rows == null || rows.isEmpty() || rows.get(0) == null)
            throw new com.bdp.common.exception.BdpException("INVALID_BASELINE_BATCH", "Explicit version required", 400);
        return rows.get(0).featureVersion();
    }

    default int writeHBaseBaselines(Long env, Long id, String code, List<BaselineWriteRow> rows) {
        return writeHBaseBaselines(env, id, code, batchVersion(rows), rows);
    }

    default int writeHBaseBaselines(Long env, Long id, String code, int targetVersion, List<BaselineWriteRow> rows) {
        return writeHBaseBaselines(env, id, code, targetVersion, rows, () -> {});
    }

    default int writeHBaseBaselines(Long env, Long id, String code, int targetVersion,
                                    List<BaselineWriteRow> rows, Runnable checkOwnership) {
        throw new UnsupportedOperationException("Scoped storage access required");
    }

    default int writeDorisBaselines(Long env, Long id, String code, List<BaselineWriteRow> rows) {
        return writeDorisBaselines(env, id, code, batchVersion(rows), rows);
    }

    default int writeDorisBaselines(Long env, Long id, String code, int targetVersion, List<BaselineWriteRow> rows) {
        return writeDorisBaselines(env, id, code, targetVersion, rows, () -> {});
    }

    default int writeDorisBaselines(Long env, Long id, String code, int targetVersion,
                                    List<BaselineWriteRow> rows, Runnable checkOwnership) {
        throw new UnsupportedOperationException("Scoped storage access required");
    }

    default long resolveCutover(Long environmentId, com.bdp.common.dto.flink.ResolvedStorageSpecDto source, long requested) {
        return verifyOfflineWatermark(environmentId, source.getDatasourceId(), requested) ? requested : 0L;
    }

    default boolean verifyOfflineWatermark(Long environmentId, Long datasourceId, long cutoffTs) {
        throw new UnsupportedOperationException("Scoped watermark verification required");
    }
}
