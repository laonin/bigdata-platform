package com.bdp.feature.service;

import com.bdp.cluster.connectivity.DorisJdbcFactory;
import com.bdp.cluster.connectivity.HBaseConfigurationFactory;
import com.bdp.common.dto.flink.ResolvedStorageSpecDto;
import com.bdp.common.exception.BdpException;
import com.bdp.datasource.service.DatasourceService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.hadoop.hbase.TableName;
import org.apache.hadoop.hbase.client.*;
import org.apache.hadoop.hbase.util.Bytes;
import org.springframework.stereotype.Service;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.util.*;
import static com.bdp.common.domain.BaselineNamespace.*;

/** All live connections and table names originate from the scoped, verified datasource registry. */
@Service
public class LiveFeatureStorageAccessor implements FeatureStorageAccessor {
    private final DatasourceService datasources;
    private final HBaseConfigurationFactory hbase;
    private final DorisJdbcFactory doris;
    private final ObjectMapper mapper;
    public LiveFeatureStorageAccessor(DatasourceService datasources, HBaseConfigurationFactory hbase, DorisJdbcFactory doris, ObjectMapper mapper) {
        this.datasources = datasources; this.hbase = hbase; this.doris = doris; this.mapper = mapper;
    }
    private ResolvedStorageSpecDto spec(Long env, Long id) {
        return datasources.requireActiveVerifiedDatasource(env, id);
    }
    private java.sql.Connection connection(ResolvedStorageSpecDto spec) {
        return doris.openConnection(spec.getClusterCode(), spec.getConfigVersion(), spec.getConnectionConfig(), spec.getSecretConfig());
    }
    private <T> T inHBase(ResolvedStorageSpecDto spec, HBaseConfigurationFactory.HBaseAction<T> action) {
        return hbase.executeWithLease(new HBaseConfigurationFactory.ClusterConnectionSpec(spec.getClusterCode(), spec.getConfigVersion(),
                spec.getConnectionConfig(), spec.getSecretConfig()), action);
    }
    @Override
    public Optional<StoredFeatureValue> readOnlineValue(Long env, Long id, String code, String key) {
        if (SENTINEL_KEY.equals(key)) return Optional.empty();
        var spec = spec(env, id);
        if ("HBASE_SINK".equals(spec.getDatasourceType())) return inHBase(spec, (conn, conf) -> {
            try (Table table = conn.getTable(TableName.valueOf(spec.getTableName()))) {
                Result result = table.get(new Get(Bytes.toBytes(code + "|" + key)).addFamily(family(spec)));
                if (result.isEmpty()) return Optional.empty();
                var value = hbaseValue(result, family(spec), key);
                return value.version() < hbaseFence(table, family(spec), code) ? Optional.empty() : Optional.of(value);
            }
        });
        requireType(spec, "DORIS_SINK");
        try (var conn = connection(spec); var stmt = conn.prepareStatement(select(spec) + " AND composite_key = ? LIMIT 1")) {
            stmt.setString(1, code); stmt.setString(2, key);
            try (var rs = stmt.executeQuery()) { return rs.next() ? Optional.of(dorisValue(rs)) : Optional.empty(); }
        } catch (Exception ex) { throw storageFailure(ex); }
    }
    @Override
    public List<StoredFeatureValue> listOnlineValues(Long env, Long id, String code, int limit) {
        var spec = spec(env, id); int capped = Math.max(1, Math.min(200, limit));
        if ("HBASE_SINK".equals(spec.getDatasourceType())) return inHBase(spec, (conn, conf) -> {
            List<StoredFeatureValue> result = new ArrayList<>(); String prefix = code + "|";
            Scan scan = new Scan().addFamily(family(spec)).setRowPrefixFilter(Bytes.toBytes(prefix));
            try (Table table = conn.getTable(TableName.valueOf(spec.getTableName())); ResultScanner rows = table.getScanner(scan)) {
                int fence = hbaseFence(table, family(spec), code);
                for (Result row : rows) {
                    String key = Bytes.toString(row.getRow()).substring(prefix.length());
                    if (SENTINEL_KEY.equals(key)) continue;
                    var value = hbaseValue(row, family(spec), key);
                    if (value.version() >= fence) result.add(value);
                    if (result.size() == capped) break;
                }
            }
            return result;
        });
        requireType(spec, "DORIS_SINK");
        try (var conn = connection(spec); var stmt = conn.prepareStatement(select(spec) + " ORDER BY updated_at DESC LIMIT " + capped)) {
            stmt.setString(1, code); List<StoredFeatureValue> result = new ArrayList<>();
            try (var rs = stmt.executeQuery()) { while (rs.next()) result.add(dorisValue(rs)); }
            return result;
        } catch (Exception ex) { throw storageFailure(ex); }
    }
    @Override
    public Map<String, BigDecimal> runDorisOfflineRecalculation(Long env, Long id, String sql) {
        var spec = spec(env, id); requireType(spec, "DORIS");
        try (var conn = connection(spec); var stmt = conn.createStatement()) {
            stmt.setQueryTimeout(30);
            try (var rs = stmt.executeQuery(sql)) {
                Map<String, BigDecimal> result = new LinkedHashMap<>();
                while (rs.next()) result.put(rs.getString("composite_key"), rs.getBigDecimal("expected_val"));
                return result;
            }
        } catch (Exception ex) { throw storageFailure(ex); }
    }
    @Override
    public boolean verifyOfflineWatermark(Long env, Long id, long cutoffTs) {
        return resolveCutover(env, spec(env, id), cutoffTs) == cutoffTs;
    }

    @Override
    public long resolveCutover(Long env, ResolvedStorageSpecDto source, long requested) {
        var verified = FeatureBindings.require(datasources, env, source.getDatasourceId(), "DORIS");
        String db = FeatureBindings.identifier((String) verified.getConnectionConfig().get("database"));
        if (!Objects.equals(source.getClusterCode(), verified.getClusterCode())
                || source.getConfigVersion() != verified.getConfigVersion()
                || !Objects.equals(source.getTableName(), verified.getTableName())
                || !db.equals(source.getConnectionConfig().get("database")))
            throw new BdpException("OFFLINE_BINDING_CHANGED", "Offline binding changed during backfill", 409);

        // ETL publishes one contiguous, inclusive event-time frontier after committing all partitions.
        String sql = "SELECT complete_through_ms FROM " + db + ".bdp_etl_watermark WHERE source_table = ?";
        try (var conn = connection(verified); var stmt = conn.prepareStatement(sql)) {
            stmt.setQueryTimeout(30);
            stmt.setString(1, verified.getTableName());
            try (var rs = stmt.executeQuery()) {
                if (rs.next()) {
                    long watermark = rs.getLong(1);
                    if (watermark > 0 && !rs.next()) return Math.min(requested, watermark);
                }
            }
        } catch (BdpException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new BdpException("OFFLINE_WATERMARK_REQUIRED", "Cannot read ETL completion evidence", 409);
        }
        throw new BdpException("OFFLINE_WATERMARK_REQUIRED", "A unique, positive ETL watermark is required", 409);
    }

    private static void validateBatch(String code, int version, List<BaselineWriteRow> rows) {
        Set<String> keys = new HashSet<>();
        if (version <= 0 || code == null || code.isBlank() || reservedCode(code)
                || rows == null || rows.stream().anyMatch(row -> row == null || !code.equals(row.featureCode())
                || row.cutoffTs() == null || row.cutoffTs() <= 0 || row.featureVersion() != version
                || row.baseVal() == null || row.compositeKey() == null || row.compositeKey().isBlank()
                || SENTINEL_KEY.equals(row.compositeKey()) || !keys.add(row.compositeKey())))
            throw new BdpException("INVALID_BASELINE_BATCH", "Invalid feature baseline batch", 400);
    }

    private static BdpException stale() {
        return new BdpException("STALE_BASELINE_WRITER_FENCED", "A newer baseline version is already published", 409);
    }

    private static final byte[] VERSION = Bytes.toBytes("feature_version");

    private static byte[] key(String code, String dimension) {
        return Bytes.toBytes(code + "|" + dimension);
    }

    private static int version(byte[] bytes) {
        return bytes == null ? 0 : Integer.parseInt(Bytes.toString(bytes));
    }

    private static byte[] readVersion(Table table, byte[] cf, byte[] key) throws java.io.IOException {
        return table.get(new Get(key).addColumn(cf, VERSION)).getValue(cf, VERSION);
    }

    private static int hbaseFence(Table table, byte[] cf, String code) throws java.io.IOException {
        return version(readVersion(table, cf, key(code, SENTINEL_KEY)));
    }

    private static Table.CheckAndMutateBuilder compare(Table table, byte[] cf, byte[] key, byte[] expected) {
        var cas = table.checkAndMutate(key, cf).qualifier(VERSION);
        return expected == null ? cas.ifNotExists() : cas.ifEquals(expected);
    }

    private static void advanceHBaseVersionFence(Table table, byte[] cf, String code, int target) throws java.io.IOException {
        byte[] sentinel = key(code, SENTINEL_KEY);
        var put = new Put(sentinel).addColumn(cf, VERSION, Bytes.toBytes(Integer.toString(target)));
        while (true) {
            byte[] current = readVersion(table, cf, sentinel);
            if (version(current) > target) throw stale();
            if (compare(table, cf, sentinel, current).thenPut(put)) return;
        }
    }

    private static long lastTimestamp(Result row) {
        return row.listCells().stream().mapToLong(cell -> cell.getTimestamp()).max().orElseThrow();
    }

    private static void removePrevious(Table table, byte[] cf, Result row) throws java.io.IOException {
        var bounded = new Delete(row.getRow()).addFamily(cf, lastTimestamp(row));
        if (!compare(table, cf, row.getRow(), row.getValue(cf, VERSION)).thenDelete(bounded)) throw stale();
    }

    @Override
    public int writeHBaseBaselines(Long env, Long id, String code, int target, List<BaselineWriteRow> rows,
                                   Runnable checkOwnership) {
        validateBatch(code, target, rows);
        var spec = spec(env, id);
        requireType(spec, "HBASE_SINK");
        checkOwnership.run();
        return inHBase(spec, (conn, conf) -> {
            byte[] cf = family(spec);
            try (Table table = conn.getTable(TableName.valueOf(spec.getTableName()))) {
                if (hbaseFence(table, cf, code) > target) throw stale();
                checkOwnership.run();
                advanceHBaseVersionFence(table, cf, code, target);
                var scan = new Scan().addFamily(cf).setRowPrefixFilter(Bytes.toBytes(code + "|"));
                List<Result> previous = new ArrayList<>();
                long latest = 0;
                try (ResultScanner scanner = table.getScanner(scan)) {
                    for (Result old : scanner) {
                        if (version(old.getValue(cf, VERSION)) > target) throw stale();
                        if (Arrays.equals(old.getRow(), key(code, SENTINEL_KEY))) continue;
                        latest = Math.max(latest, lastTimestamp(old));
                        previous.add(old);
                    }
                }
                if (hbaseFence(table, cf, code) != target) throw stale();
                for (Result old : previous) removePrevious(table, cf, old);
                long writeTime = Math.max(System.currentTimeMillis(), Math.incrementExact(latest));
                for (var row : rows) {
                    String isolated = versionedCode(code, target);
                    Put copy = baselinePut(isolated, cf, row, writeTime);
                    if (!compare(table, cf, copy.getRow(), null).thenPut(copy)) {
                        var existing = hbaseValue(table.get(new Get(copy.getRow()).addFamily(cf)), cf, row.compositeKey());
                        if (existing.version() != target || !row.cutoffTs().equals(existing.cutoffTs())
                                || existing.baseVal().compareTo(row.baseVal()) != 0) throw stale();
                    }
                    Put serving = baselinePut(code, cf, row, writeTime);
                    byte[] current = readVersion(table, cf, serving.getRow());
                    if (version(current) > target || hbaseFence(table, cf, code) != target) throw stale();
                    if (!compare(table, cf, serving.getRow(), current).thenPut(serving)) throw stale();
                    // A retained family tombstone can hide a Put with an older client timestamp.
                    if (version(readVersion(table, cf, serving.getRow())) != target) throw stale();
                    // HBase CAS is row-local. A newer empty publication may leave this key absent
                    // while the old ifNotExists is in flight. Remove only our own version.
                    if (hbaseFence(table, cf, code) != target) {
                        Result landed = table.get(new Get(serving.getRow()).addFamily(cf));
                        if (version(landed.getValue(cf, VERSION)) == target) removePrevious(table, cf, landed);
                        throw stale();
                    }
                }
                if (hbaseFence(table, cf, code) != target) throw stale();
                checkOwnership.run();
                return rows.size();
            }
        });
    }

    private Put baselinePut(String code, byte[] cf, BaselineWriteRow row, long timestamp) throws Exception {
        Put put = new Put(key(code, row.compositeKey()), timestamp);
        Map<String, String> values = new LinkedHashMap<>();
        values.put("base_val", row.baseVal().toPlainString());
        values.put("rt_delta", "0");
        values.put("total_val", row.baseVal().toPlainString());
        values.put("feature_code", code);
        values.put("composite_key", row.compositeKey());
        values.put("feature_version", Integer.toString(row.featureVersion()));
        values.put("version", Integer.toString(row.featureVersion()));
        values.put("updated_at", Long.toString(System.currentTimeMillis()));
        values.put("dimensions_json", mapper.writeValueAsString(row.dimensions()));
        values.put("cutoff_ts", row.cutoffTs().toString());
        values.forEach((k,v) -> put.addColumn(cf, Bytes.toBytes(k), Bytes.toBytes(v)));
        return put;
    }

    @Override
    public int writeDorisBaselines(Long env, Long id, String code, int target, List<BaselineWriteRow> rows,
                                   Runnable checkOwnership) {
        validateBatch(code, target, rows);
        var spec = spec(env, id);
        requireType(spec, "DORIS_SINK");
        String table = identifier(spec.getTableName());
        checkOwnership.run();
        try (var conn = connection(spec)) {
            if (maxVersion(conn, table, code) > target) throw stale();
            checkOwnership.run();
            boolean dorisTable = verifySequenceColumn(conn, table);
            long cutoff = rows.isEmpty() ? 0L : rows.get(0).cutoffTs();
            var fence = new BaselineWriteRow(code, SENTINEL_KEY, Map.of(), BigDecimal.ZERO, cutoff, target);
            if (dorisTable) insertDorisRow(conn, table, code, fence, false);
            else advanceRelationalFence(conn, table, fence);
            try (var delete = conn.prepareStatement("DELETE FROM " + table
                    + " WHERE feature_code = ? AND composite_key <> ? AND (feature_version IS NULL OR feature_version <= ?)")) {
                delete.setString(1, code);
                delete.setString(2, SENTINEL_KEY);
                delete.setInt(3, target);
                delete.executeUpdate();
            }
            for (var row : rows) {
                insertDorisRow(conn, table, versionedCode(code, target), row, true);
                insertDorisRow(conn, table, code, row, false);
            }
            if (maxVersion(conn, table, code) != target || sentinelVersion(conn, table, code) != target) {
                try (var purge = conn.prepareStatement("DELETE FROM " + table
                        + " WHERE feature_code = ? AND feature_version = ? AND composite_key <> ?")) {
                    purge.setString(1, code);
                    purge.setInt(2, target);
                    purge.setString(3, SENTINEL_KEY);
                    purge.executeUpdate();
                }
                throw stale();
            }
            checkOwnership.run();
            return rows.size();
        } catch (Exception ex) { throw storageFailure(ex); }
    }

    private static int maxVersion(java.sql.Connection conn, String table, String code) throws java.sql.SQLException {
        try (var ps = conn.prepareStatement("SELECT MAX(feature_version) FROM " + table + " WHERE feature_code = ?")) {
            ps.setString(1, code);
            try (var rs = ps.executeQuery()) {
                if (!rs.next()) throw stale();
                return rs.getInt(1);
            }
        }
    }

    private static int sentinelVersion(java.sql.Connection conn, String table, String code) throws java.sql.SQLException {
        try (var ps = conn.prepareStatement("SELECT feature_version FROM " + table
                + " WHERE feature_code = ? AND composite_key = ?")) {
            ps.setString(1, code);
            ps.setString(2, SENTINEL_KEY);
            try (var rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    // Doris evaluates INSERT SELECT against a snapshot. The sequence column also fences
    // concurrent rowsets at publish time, even when both statements saw the old sentinel.
    private static boolean verifySequenceColumn(java.sql.Connection conn, String table) throws java.sql.SQLException {
        if ("H2".equals(conn.getMetaData().getDatabaseProductName())) return false;
        try (var stmt = conn.createStatement(); var rs = stmt.executeQuery("SHOW CREATE TABLE " + table)) {
            if (!rs.next()) throw new java.sql.SQLException("Missing sink schema");
            return verifyDorisTableDefinition(rs.getString(2));
        }
    }

    static boolean verifyDorisTableDefinition(String definition) {
        String ddl = definition.toLowerCase(Locale.ROOT).replaceAll("[`\\s\"']", "");
        if (ddl.contains("engine=innodb")) return false;
        if (!ddl.contains("uniquekey(feature_code,composite_key)")
                || !ddl.matches(".*function_column[.]sequence_col=feature_version[,)].*"))
            throw new BdpException("DORIS_VERSION_FENCE_REQUIRED",
                    "Doris requires UNIQUE KEY(feature_code, composite_key) and feature_version as sequence column", 409);
        return true;
    }

    private void advanceRelationalFence(java.sql.Connection conn, String table, BaselineWriteRow fence) throws Exception {
        // Strict primary keys need a guarded UPDATE for an existing sentinel.
        try (var ps = conn.prepareStatement("UPDATE " + table + " SET feature_version = ?, cutoff_ts = ?, updated_at = ?"
                + " WHERE feature_code = ? AND composite_key = ? AND feature_version <= ?")) {
            ps.setInt(1, fence.featureVersion());
            ps.setLong(2, fence.cutoffTs());
            ps.setLong(3, System.currentTimeMillis());
            ps.setString(4, fence.featureCode());
            ps.setString(5, SENTINEL_KEY);
            ps.setInt(6, fence.featureVersion());
            if (ps.executeUpdate() == 1) return;
        }
        insertDorisRow(conn, table, fence.featureCode(), fence, false);
    }

    private void insertDorisRow(java.sql.Connection conn, String table, String code, BaselineWriteRow row,
                                boolean immutable) throws Exception {
        String sql = "INSERT INTO " + table
                + " (feature_code, composite_key, dimensions_json, base_val, rt_delta, final_val, cutoff_ts, feature_version, updated_at)"
                + " SELECT ?, ?, ?, ?, 0, ?, ?, ?, ? FROM (SELECT 1 AS one) src"
                + " WHERE NOT EXISTS (SELECT 1 FROM " + table + " e WHERE e.feature_code = ? AND e.feature_version > ?)";
        if (immutable) sql += " AND NOT EXISTS (SELECT 1 FROM " + table + " v WHERE v.feature_code = ? AND v.composite_key = ?)";
        try (var ps = conn.prepareStatement(sql)) {
            ps.setString(1, code);
            ps.setString(2, row.compositeKey());
            ps.setString(3, mapper.writeValueAsString(row.dimensions()));
            ps.setBigDecimal(4, row.baseVal());
            ps.setBigDecimal(5, row.baseVal());
            ps.setLong(6, row.cutoffTs());
            ps.setInt(7, row.featureVersion());
            ps.setLong(8, System.currentTimeMillis());
            ps.setString(9, row.featureCode());
            ps.setInt(10, row.featureVersion());
            if (immutable) {
                ps.setString(11, code);
                ps.setString(12, row.compositeKey());
            }
            if (ps.executeUpdate() == 1) return;
        } catch (java.sql.SQLIntegrityConstraintViolationException conflict) {
            throw stale();
        }
        if (immutable && maxVersion(conn, table, row.featureCode()) == row.featureVersion()) {
            try (var check = conn.prepareStatement("SELECT base_val, cutoff_ts, feature_version FROM " + table
                    + " WHERE feature_code = ? AND composite_key = ?")) {
                check.setString(1, code);
                check.setString(2, row.compositeKey());
                try (var rs = check.executeQuery()) {
                    if (rs.next() && row.baseVal().compareTo(rs.getBigDecimal(1)) == 0
                            && row.cutoffTs() == rs.getLong(2) && row.featureVersion() == rs.getInt(3)) return;
                }
            }
        }
        throw stale();
    }

    private static String select(ResolvedStorageSpecDto spec) {
        return "SELECT composite_key, base_val, rt_delta, final_val, feature_version, cutoff_ts, updated_at FROM "
                + identifier(spec.getTableName()) + " serving WHERE feature_code = ? AND composite_key <> '" + SENTINEL_KEY + "'"
                + " AND NOT EXISTS (SELECT 1 FROM " + identifier(spec.getTableName()) + " fence"
                + " WHERE fence.feature_code = serving.feature_code AND fence.composite_key = '" + SENTINEL_KEY + "'"
                + " AND fence.feature_version > COALESCE(serving.feature_version, 0))";
    }
    private static String identifier(String value) {
        if (value == null || !value.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)?")) throw new BdpException("INVALID_TABLE", "Invalid registered table", 400);
        return value;
    }
    private static void requireType(ResolvedStorageSpecDto spec, String type) {
        if (!type.equals(spec.getDatasourceType()))
            throw new BdpException("INVALID_DATASOURCE_TYPE", "Expected " + type + " datasource", 400);
    }

    private static byte[] family(ResolvedStorageSpecDto spec) {
        Object family = spec.getConnectionConfig().get("columnFamily");
        if (!(family instanceof String name) || name.isBlank())
            throw new BdpException("HBASE_COLUMN_FAMILY_REQUIRED", "Configure the sink column family", 400);
        return Bytes.toBytes(name);
    }

    private static StoredFeatureValue dorisValue(ResultSet rs) throws Exception {
        return new StoredFeatureValue(rs.getString("composite_key"), rs.getBigDecimal("base_val"), rs.getBigDecimal("rt_delta"),
                rs.getBigDecimal("final_val"), rs.getObject("feature_version", Integer.class), rs.getObject("cutoff_ts", Long.class), rs.getLong("updated_at"));
    }
    private static StoredFeatureValue hbaseValue(Result row, byte[] family, String key) {
        return new StoredFeatureValue(key, new BigDecimal(value(row,family,"base_val","0")), new BigDecimal(value(row,family,"rt_delta","0")),
                new BigDecimal(value(row,family,"total_val","0")), Integer.valueOf(value(row,family,"feature_version","0")),
                Long.valueOf(value(row,family,"cutoff_ts","0")), Long.valueOf(value(row,family,"updated_at","0")));
    }
    private static String value(Result row, byte[] family, String key, String fallback) {
        byte[] bytes = row.getValue(family, Bytes.toBytes(key)); return bytes == null ? fallback : Bytes.toString(bytes);
    }
    private static BdpException storageFailure(Exception ex) { if (ex instanceof BdpException bdp) return bdp; return new BdpException("FEATURE_STORAGE_UNAVAILABLE", "Feature storage operation failed: " + ex.getClass().getSimpleName(), 502); }
    private static BdpException unscoped() { return new BdpException("SINK_DATASOURCE_REQUIRED", "Use environment and datasource scoped storage access", 400); }
    public Optional<StoredFeatureValue> readOnlineValue(String type, String db, String table, String code, String key) { throw unscoped(); }
    public List<StoredFeatureValue> listOnlineValues(String type, String db, String table, String code, int limit) { throw unscoped(); }
    public Map<String, BigDecimal> runDorisOfflineRecalculation(String db, String sql) { throw unscoped(); }
    public int writeHBaseBaselines(String table, List<BaselineWriteRow> rows) { throw unscoped(); }
}
