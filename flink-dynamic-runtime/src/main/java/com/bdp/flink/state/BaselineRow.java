package com.bdp.flink.state;

import com.bdp.common.domain.FeatureMetadataDto;
import org.apache.hadoop.hbase.client.Get;
import org.apache.hadoop.hbase.client.Result;
import org.apache.hadoop.hbase.util.Bytes;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;

import static com.bdp.common.domain.BaselineNamespace.SENTINEL_KEY;
import static com.bdp.common.domain.BaselineNamespace.versionedCode;

/** A missing or stale baseline is zero. Storage errors still propagate to the caller. */
public final class BaselineRow {
    private BaselineRow() {}

    static BigDecimal loadHBase(FeatureMetadataDto meta, org.apache.hadoop.hbase.client.Table table,
                                String key, String family) throws java.io.IOException {
        String code = meta.getFeatureCode();
        Result row = table.get(query(versionedCode(code, meta.getVersion()) + "|" + key, family));
        if (row == null || row.isEmpty()) row = table.get(query(code + "|" + key, family));
        return fromHBase(meta, row, family);
    }

    static BigDecimal loadDoris(FeatureMetadataDto meta, java.sql.Connection connection,
                                String table, String key) throws SQLException {
        String sql = "SELECT base_val, feature_version, cutoff_ts FROM " + table
                + " WHERE feature_code = ? AND composite_key = ? AND composite_key <> ? LIMIT 1";
        String code = meta.getFeatureCode();
        try (var ps = connection.prepareStatement(sql)) {
            ps.setString(2, key);
            ps.setString(3, SENTINEL_KEY);
            for (String candidate : new String[]{versionedCode(code, meta.getVersion()), code}) {
                ps.setString(1, candidate);
                try (var rs = ps.executeQuery()) {
                    if (rs.next()) return fromDoris(meta, rs);
                }
            }
            return BigDecimal.ZERO;
        }
    }

    static Get query(String key, String family) {
        var get = new Get(Bytes.toBytes(key));
        for (String column : new String[]{"base_val", "feature_version", "cutoff_ts"})
            get.addColumn(Bytes.toBytes(family), Bytes.toBytes(column));
        return get;
    }

    public static BigDecimal fromHBase(FeatureMetadataDto meta, Result row, String family) {
        if (row == null || row.isEmpty() || meta.getCutoffTs() == null) return BigDecimal.ZERO;
        byte[] cf = Bytes.toBytes(family);
        if (!Integer.toString(meta.getVersion()).equals(Bytes.toString(row.getValue(cf, Bytes.toBytes("feature_version"))))
                || !meta.getCutoffTs().toString().equals(Bytes.toString(row.getValue(cf, Bytes.toBytes("cutoff_ts")))))
            return BigDecimal.ZERO;
        byte[] value = row.getValue(cf, Bytes.toBytes("base_val"));
        return value == null || value.length == 0 ? BigDecimal.ZERO : new BigDecimal(Bytes.toString(value).trim());
    }

    public static BigDecimal fromDoris(FeatureMetadataDto meta, ResultSet row) throws SQLException {
        if (meta.getCutoffTs() == null || row.getInt("feature_version") != meta.getVersion() || row.wasNull()
                || row.getLong("cutoff_ts") != meta.getCutoffTs() || row.wasNull()) return BigDecimal.ZERO;
        return Objects.requireNonNullElse(row.getBigDecimal("base_val"), BigDecimal.ZERO);
    }
}
