package com.bdp.flink.state;

import com.bdp.common.domain.FeatureMetadataDto;
import com.bdp.common.dto.flink.ResolvedStorageSpecDto;
import com.bdp.flink.control.StorageIdentity;
import com.bdp.flink.control.TransientRuntimeCredentialManager;
import com.bdp.flink.lookup.HBaseConnectionPool;
import org.apache.hadoop.hbase.TableName;
import org.apache.hadoop.hbase.client.Table;

import java.math.BigDecimal;
import java.net.URI;
import java.sql.DriverManager;
import java.util.Locale;
import java.util.Map;

/**
 * Cluster-aware {@link BaselineLoader} resolving each {@code LIFETIME} feature's offline cutover
 * {@code base_val} strictly from its bound {@code sinkDatasourceId} via
 * {@link TransientRuntimeCredentialManager}.
 * <p>
 * Never falls back to global defaults or first-found Doris instances; explicitly rejects missing
 * {@code sinkDatasourceId}, blank authoritative {@code tableName}, or unregistered storage types.
 */
public class ClusterAwareBaselineLoader implements BaselineLoader, AutoCloseable {
    private static final long serialVersionUID = 1L;

    private final long attemptId;
    private transient HBaseConnectionPool hbasePool;

    public ClusterAwareBaselineLoader(long attemptId) {
        if (attemptId <= 0L) {
            throw new IllegalArgumentException("attemptId must be > 0, got: " + attemptId);
        }
        this.attemptId = attemptId;
    }

    @Override
    public BigDecimal loadBaseline(FeatureMetadataDto feature, String compositeKey) {
        if (feature == null || compositeKey == null
                || com.bdp.common.domain.BaselineNamespace.SENTINEL_KEY.equals(compositeKey)) {
            return BigDecimal.ZERO;
        }
        Long sinkDatasourceId = feature.getSinkDatasourceId();
        if (sinkDatasourceId == null || sinkDatasourceId <= 0L) {
            throw new IllegalStateException(
                    "Feature '" + feature.getFeatureCode() + "' (id=" + feature.getId()
                            + ") is missing required sinkDatasourceId for baseline loading");
        }

        ResolvedStorageSpecDto spec = TransientRuntimeCredentialManager.getInstance()
                .requireSinkDatasource(attemptId, sinkDatasourceId);
        String authoritativeTable = spec.getTableName() == null ? "" : spec.getTableName().trim();
        if (authoritativeTable.isEmpty()) {
            throw new IllegalStateException(
                    "Resolved sinkDatasourceId=" + sinkDatasourceId + " has blank authoritative tableName");
        }

        String storageKind = resolveSupportedStorageKind(spec);
        return switch (storageKind) {
            case "HBASE" -> loadFromHBase(spec, authoritativeTable, feature, compositeKey);
            case "DORIS" -> loadFromDoris(spec, authoritativeTable, feature, compositeKey);
            default -> throw new IllegalStateException(
                    "Unsupported baseline storage type for sinkDatasourceId=" + sinkDatasourceId
                            + ": clusterType=" + spec.getClusterType()
                            + ", datasourceType=" + spec.getDatasourceType());
        };
    }

    public static String resolveSupportedStorageKind(ResolvedStorageSpecDto spec) {
        String clusterType = spec.getClusterType() == null ? "" : spec.getClusterType().trim().toUpperCase(Locale.ROOT);
        String dsType = spec.getDatasourceType() == null ? "" : spec.getDatasourceType().trim().toUpperCase(Locale.ROOT);
        if ("HBASE".equals(clusterType) || "HBASE_SINK".equals(dsType)) {
            if (!clusterType.isEmpty() && !"HBASE".equals(clusterType)) {
                throw new IllegalStateException(
                        "Mismatched clusterType '" + clusterType + "' for datasourceType '" + dsType + "'");
            }
            return "HBASE";
        }
        if ("DORIS".equals(clusterType) || "DORIS_SINK".equals(dsType)) {
            if (!clusterType.isEmpty() && !"DORIS".equals(clusterType)) {
                throw new IllegalStateException(
                        "Mismatched clusterType '" + clusterType + "' for datasourceType '" + dsType + "'");
            }
            return "DORIS";
        }
        throw new IllegalStateException(
                "Unregistered/unsupported storage type: clusterType=" + spec.getClusterType()
                        + ", datasourceType=" + spec.getDatasourceType());
    }

    @Override
    public void close() {
        if (hbasePool != null) {
            hbasePool.close();
            hbasePool = null;
        }
    }

    private BigDecimal loadFromHBase(ResolvedStorageSpecDto spec,
                                     String authoritativeTable,
                                     FeatureMetadataDto feature,
                                     String compositeKey) {
        if (hbasePool == null) {
            hbasePool = new HBaseConnectionPool();
        }
        HBaseConnectionPool.HBaseClientSpec clientSpec =
                HBaseConnectionPool.HBaseClientSpec.fromResolvedSpec(spec, 3_000);
        String cf = StorageIdentity.columnFamily(spec);
        try {
            return hbasePool.execute(clientSpec, conn -> {
                try (Table table = conn.getTable(TableName.valueOf(authoritativeTable))) {
                    return BaselineRow.loadHBase(feature, table, compositeKey, cf);
                }
            });
        } catch (Exception ex) {
            throw new IllegalStateException("HBase baseline read failed");
        }
    }

    private BigDecimal loadFromDoris(ResolvedStorageSpecDto spec,
                                     String authoritativeTable,
                                     FeatureMetadataDto feature,
                                     String compositeKey) {
        if (!authoritativeTable.matches("[a-zA-Z0-9_\\.]+")) {
            throw new IllegalArgumentException("Unsafe Doris table identifier: " + authoritativeTable);
        }
        Map<String, Object> connCfg = spec.getConnectionConfig();
        Map<String, Object> secCfg = spec.getSecretConfig();

        String jdbcUrl = buildDorisJdbcUrl(connCfg, authoritativeTable);
        String user = firstNonBlank(secCfg, connCfg, "username", "user");
        if (user == null) {
            user = "root";
        }
        Object pwdObj = secCfg.get("password") != null ? secCfg.get("password") : connCfg.get("password");
        String password = pwdObj == null ? "" : String.valueOf(pwdObj);

        String qualifiedTable = qualifyTableIfNeeded(connCfg, authoritativeTable, jdbcUrl);
        try (java.sql.Connection conn = DriverManager.getConnection(jdbcUrl, user, password)) {
            return BaselineRow.loadDoris(feature, conn, qualifiedTable, compositeKey);
        } catch (Exception ex) {
            throw new IllegalStateException("Doris baseline read failed");
        }
    }

    static String buildDorisJdbcUrl(Map<String, Object> connCfg, String authoritativeTable) {
        String explicitJdbc = str(connCfg.get("jdbcUrl"), null);
        if (explicitJdbc != null) {
            return explicitJdbc;
        }
        String host = str(connCfg.get("feHost"), str(connCfg.get("host"), null));
        if (host == null) {
            String feHosts = str(connCfg.get("feHosts"), str(connCfg.get("feQueryEndpoints"), null));
            if (feHosts != null) {
                host = feHosts.split(",")[0].trim();
            }
        }
        if (host == null || host.isBlank()) {
            throw new IllegalStateException("Doris connectionConfig is missing feHost/jdbcUrl");
        }
        if (host.contains("://")) {
            URI u = URI.create(host);
            host = u.getHost();
        } else if (host.contains(":")) {
            host = host.substring(0, host.indexOf(':')).trim();
        }

        int queryPort = intVal(connCfg.get("feQueryPort"),
                intVal(connCfg.get("queryPort"), intVal(connCfg.get("jdbcPort"), 9030)));
        String db = str(connCfg.get("database"), str(connCfg.get("dbName"), "bdp_dw"));
        if (authoritativeTable.contains(".")) {
            db = authoritativeTable.substring(0, authoritativeTable.indexOf('.'));
        }
        boolean tls = boolVal(connCfg.get("tlsEnabled"), boolVal(connCfg.get("jdbcTlsEnabled"), false));
        String params = tls
                ? "?useSSL=true&requireSSL=true&serverTimezone=UTC"
                : "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC";
        return "jdbc:mysql://" + host + ":" + queryPort + "/" + db + params;
    }

    private static String qualifyTableIfNeeded(Map<String, Object> connCfg, String table, String jdbcUrl) {
        if (table.contains(".") || jdbcUrl.startsWith("jdbc:h2:")) {
            return table;
        }
        String db = str(connCfg.get("database"), str(connCfg.get("dbName"), null));
        return (db == null || db.isBlank()) ? table : (db + "." + table);
    }

    private static String firstNonBlank(Map<String, Object> primary, Map<String, Object> secondary, String... keys) {
        for (String k : keys) {
            String v = str(primary.get(k), null);
            if (v != null) return v;
        }
        for (String k : keys) {
            String v = str(secondary.get(k), null);
            if (v != null) return v;
        }
        return null;
    }

    private static String str(Object o, String def) {
        if (o == null) return def;
        String s = String.valueOf(o).trim();
        return s.isEmpty() ? def : s;
    }

    private static int intVal(Object o, int def) {
        if (o instanceof Number n) return n.intValue();
        if (o != null) {
            try { return Integer.parseInt(String.valueOf(o).trim()); } catch (NumberFormatException ignored) {}
        }
        return def;
    }

    private static boolean boolVal(Object o, boolean def) {
        if (o instanceof Boolean b) return b;
        if (o != null) {
            String s = String.valueOf(o).trim();
            if ("true".equalsIgnoreCase(s)) return true;
            if ("false".equalsIgnoreCase(s)) return false;
        }
        return def;
    }
}
