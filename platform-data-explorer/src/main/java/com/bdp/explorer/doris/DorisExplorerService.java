package com.bdp.explorer.doris;

import com.bdp.cluster.connectivity.DorisJdbcFactory;
import com.bdp.common.exception.BdpException;
import com.bdp.explorer.cluster.ExplorerClusterRegistry;
import com.bdp.explorer.cluster.ExplorerClusterRegistry.ResolvedDorisExplorerTarget;
import org.springframework.stereotype.Service;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Multi-cluster read-only Doris database/table/schema browser and SQL query executor.
 */
@Service
public class DorisExplorerService {

    public static final int DEFAULT_LIMIT = 200;
    public static final int MAX_LIMIT = 1000;
    public static final int MAX_METADATA_ITEMS = 2000;
    private static final int QUERY_TIMEOUT_SECONDS = 15;
    private static final int MAX_CELL_CHARS = 8192;

    private static final Set<String> SYSTEM_DATABASES = Set.of(
            "information_schema", "__internal_schema", "mysql"
    );

    public record DorisDatabaseInfo(String name, boolean system) {
    }

    public record DorisTableSummary(String name, String database, String tableType) {
    }

    public record DorisColumnInfo(
            String field,
            String type,
            String nullable,
            String key,
            String defaultValue,
            String extra
    ) {
    }

    public record DorisTableSchemaResponse(
            String database,
            String table,
            List<DorisColumnInfo> columns
    ) {
    }

    public record DorisSqlQueryRequest(String sql, String database, Integer limit) {
    }

    public record DorisSqlQueryResponse(
            String statementType,
            String database,
            List<String> columns,
            List<Map<String, String>> rows,
            int rowCount,
            boolean truncated,
            long elapsedMs
    ) {
    }

    private final ExplorerClusterRegistry clusterRegistry;
    private final DorisJdbcFactory dorisJdbcFactory;

    public DorisExplorerService(ExplorerClusterRegistry clusterRegistry,
                                DorisJdbcFactory dorisJdbcFactory) {
        this.clusterRegistry = clusterRegistry;
        this.dorisJdbcFactory = dorisJdbcFactory;
    }

    public List<DorisDatabaseInfo> listDatabases(Long environmentId, String clusterId, boolean includeSystem) {
        ResolvedDorisExplorerTarget target = clusterRegistry.resolveDoris(environmentId, clusterId);
        try (Connection conn = openConnection(target, "");
             Statement stmt = conn.createStatement()) {
            stmt.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            stmt.setMaxRows(MAX_METADATA_ITEMS);
            List<DorisDatabaseInfo> out = new ArrayList<>();
            try (ResultSet rs = stmt.executeQuery("SHOW DATABASES")) {
                while (rs.next()) {
                    String db = rs.getString(1);
                    if (db == null || db.isBlank()) {
                        continue;
                    }
                    String trimmed = db.trim();
                    boolean sys = SYSTEM_DATABASES.contains(trimmed.toLowerCase(Locale.ROOT));
                    if (!includeSystem && sys) {
                        continue;
                    }
                    out.add(new DorisDatabaseInfo(trimmed, sys));
                    if (out.size() >= MAX_METADATA_ITEMS) {
                        break;
                    }
                }
            }
            out.sort(Comparator.comparing(DorisDatabaseInfo::system)
                    .thenComparing(d -> d.name().toLowerCase(Locale.ROOT)));
            return out;
        } catch (BdpException ex) {
            throw ex;
        } catch (SQLException ex) {
            throw mapSqlException(target, ex);
        }
    }

    public List<DorisTableSummary> listTables(Long environmentId, String clusterId, String database) {
        String safeDb = DorisReadOnlySqlGuard.requireSafeIdentifier(database, "database");
        ResolvedDorisExplorerTarget target = clusterRegistry.resolveDoris(environmentId, clusterId);
        try (Connection conn = openConnection(target, safeDb);
             Statement stmt = conn.createStatement()) {
            stmt.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            stmt.setMaxRows(MAX_METADATA_ITEMS);
            List<DorisTableSummary> out = new ArrayList<>();
            String sql = "SHOW FULL TABLES FROM " + DorisReadOnlySqlGuard.backtickQuote(safeDb);
            try (ResultSet rs = stmt.executeQuery(sql)) {
                int colCount = rs.getMetaData().getColumnCount();
                while (rs.next()) {
                    String name = rs.getString(1);
                    if (name == null || name.isBlank()) {
                        continue;
                    }
                    String type = colCount >= 2 && rs.getString(2) != null ? rs.getString(2).trim() : "BASE TABLE";
                    out.add(new DorisTableSummary(name.trim(), safeDb, type));
                    if (out.size() >= MAX_METADATA_ITEMS) {
                        break;
                    }
                }
            }
            out.sort(Comparator.comparing(t -> t.name().toLowerCase(Locale.ROOT)));
            return out;
        } catch (BdpException ex) {
            throw ex;
        } catch (SQLException ex) {
            throw mapSqlException(target, ex);
        }
    }

    public DorisTableSchemaResponse describeTable(Long environmentId,
                                                  String clusterId,
                                                  String database,
                                                  String table) {
        String safeDb = DorisReadOnlySqlGuard.requireSafeIdentifier(database, "database");
        String safeTable = DorisReadOnlySqlGuard.requireSafeIdentifier(table, "table");
        ResolvedDorisExplorerTarget target = clusterRegistry.resolveDoris(environmentId, clusterId);
        try (Connection conn = openConnection(target, safeDb);
             Statement stmt = conn.createStatement()) {
            stmt.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            stmt.setMaxRows(MAX_METADATA_ITEMS);
            String sql = "DESCRIBE " + DorisReadOnlySqlGuard.backtickQuote(safeDb)
                    + "." + DorisReadOnlySqlGuard.backtickQuote(safeTable);
            List<DorisColumnInfo> cols = new ArrayList<>();
            try (ResultSet rs = stmt.executeQuery(sql)) {
                int colCount = rs.getMetaData().getColumnCount();
                while (rs.next()) {
                    cols.add(new DorisColumnInfo(
                            colCount >= 1 ? safeStr(rs.getString(1)) : "",
                            colCount >= 2 ? safeStr(rs.getString(2)) : "",
                            colCount >= 3 ? safeStr(rs.getString(3)) : "",
                            colCount >= 4 ? safeStr(rs.getString(4)) : "",
                            colCount >= 5 ? rs.getString(5) : null,
                            colCount >= 6 ? safeStr(rs.getString(6)) : ""
                    ));
                    if (cols.size() >= MAX_METADATA_ITEMS) {
                        break;
                    }
                }
            }
            return new DorisTableSchemaResponse(safeDb, safeTable, cols);
        } catch (BdpException ex) {
            throw ex;
        } catch (SQLException ex) {
            throw mapSqlException(target, ex);
        }
    }

    public DorisSqlQueryResponse executeSql(Long environmentId,
                                            String clusterId,
                                            DorisSqlQueryRequest request) {
        return executeRegisteredSql(environmentId,clusterId,null,request);
    }

    public DorisSqlQueryResponse executeRegisteredSql(Long environmentId,String clusterId,String physical,
                                                      DorisSqlQueryRequest request) {
        if (request == null) {
            throw new BdpException("UNSUPPORTED_SQL", "SQL request body is required", 400);
        }
        // Validate SQL read-only policy BEFORE touching cluster credentials or opening JDBC socket
        DorisReadOnlySqlGuard.ValidatedDorisSql validated = DorisReadOnlySqlGuard.validate(request.sql());

        // Distinguish omitted database (null -> fall back to cluster defaultDatabase)
        // from explicitly cleared database ("" -> no database context on JDBC URL)
        final boolean explicitDbProvided = request.database() != null;
        String selectedDb = "";
        if (explicitDbProvided) {
            if (!request.database().isBlank()) {
                selectedDb = DorisReadOnlySqlGuard.requireSafeIdentifier(request.database(), "database");
            }
        }
        int effectiveLimit = normalizeLimit(request.limit());

        ResolvedDorisExplorerTarget target = physical==null ? clusterRegistry.resolveDoris(environmentId, clusterId)
                : clusterRegistry.resolveDoris(environmentId,clusterId,physical);
        if (!explicitDbProvided && target.info().defaultDatabase() != null && !target.info().defaultDatabase().isBlank()) {
            selectedDb = DorisReadOnlySqlGuard.requireSafeIdentifier(target.info().defaultDatabase(), "database");
        }

        long start = System.currentTimeMillis();
        try (Connection conn = openConnection(target, selectedDb);
             Statement stmt = conn.createStatement()) {
            stmt.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            stmt.setMaxRows(effectiveLimit + 1);

            boolean hasResultSet = stmt.execute(validated.executableSql());
            if (!hasResultSet) {
                long elapsed = System.currentTimeMillis() - start;
                return new DorisSqlQueryResponse(
                        validated.statementType(),
                        selectedDb,
                        List.of(),
                        List.of(),
                        0,
                        false,
                        elapsed
                );
            }

            try (ResultSet rs = stmt.getResultSet()) {
                ResultSetMetaData meta = rs.getMetaData();
                int colCount = meta.getColumnCount();
                List<String> columns = buildUniqueColumnLabels(meta, colCount);

                List<Map<String, String>> rows = new ArrayList<>();
                boolean truncated = false;
                while (rs.next()) {
                    if (rows.size() >= effectiveLimit) {
                        truncated = true;
                        break;
                    }
                    Map<String, String> row = new LinkedHashMap<>(colCount);
                    for (int i = 1; i <= colCount; i++) {
                        Object rawVal = rs.getObject(i);
                        row.put(columns.get(i - 1), formatCellValue(rawVal));
                    }
                    rows.add(row);
                }
                long elapsed = System.currentTimeMillis() - start;
                return new DorisSqlQueryResponse(
                        validated.statementType(),
                        selectedDb,
                        columns,
                        rows,
                        rows.size(),
                        truncated,
                        elapsed
                );
            }
        } catch (BdpException ex) {
            throw ex;
        } catch (SQLException ex) {
            throw mapSqlException(target, ex);
        }
    }

    private Connection openConnection(ResolvedDorisExplorerTarget target, String effectiveDb) {
        Map<String, Object> connCfg = new LinkedHashMap<>(target.connectionConfig());
        if (effectiveDb != null && !effectiveDb.isBlank()) {
            connCfg.put("database", effectiveDb);
        } else {
            connCfg.remove("database");
        }
        return dorisJdbcFactory.openConnection(
                target.info().id(),
                target.info().configVersion(),
                connCfg,
                target.secretConfig()
        );
    }

    private static int normalizeLimit(Integer raw) {
        if (raw == null || raw <= 0) {
            return DEFAULT_LIMIT;
        }
        return Math.min(raw, MAX_LIMIT);
    }

    /**
     * Guarantees globally unique column labels across the entire ResultSet, even when a later column
     * already carries a suffixed alias such as {@code ["id", "id", "id_2"] -> ["id", "id_2", "id_2_2"]}.
     */
    static List<String> buildUniqueColumnLabels(ResultSetMetaData meta, int colCount) throws SQLException {
        List<String> out = new ArrayList<>(colCount);
        Set<String> usedLabels = new HashSet<>(colCount * 2);
        Map<String, Integer> nextSuffixByBase = new HashMap<>();
        for (int i = 1; i <= colCount; i++) {
            String label = meta.getColumnLabel(i);
            if (label == null || label.isBlank()) {
                label = meta.getColumnName(i);
            }
            if (label == null || label.isBlank()) {
                label = "col_" + i;
            }
            String candidate = label;
            if (usedLabels.contains(candidate)) {
                int suffix = nextSuffixByBase.getOrDefault(label, 2);
                while (usedLabels.contains(label + "_" + suffix)) {
                    suffix++;
                }
                candidate = label + "_" + suffix;
                nextSuffixByBase.put(label, suffix + 1);
            }
            usedLabels.add(candidate);
            out.add(candidate);
        }
        return out;
    }

    private static String formatCellValue(Object rawVal) {
        if (rawVal == null) {
            return null;
        }
        String text;
        if (rawVal instanceof byte[] bytes) {
            text = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        } else {
            text = String.valueOf(rawVal);
        }
        if (text.length() > MAX_CELL_CHARS) {
            return text.substring(0, MAX_CELL_CHARS) + "...[truncated]";
        }
        return text;
    }

    private static String safeStr(String s) {
        return s == null ? "" : s;
    }

    private BdpException mapSqlException(ResolvedDorisExplorerTarget target, SQLException ex) {
        String pwd = String.valueOf(target.secretConfig().getOrDefault("password", ""));
        String dorisPwd = String.valueOf(target.secretConfig().getOrDefault("dorisPassword", ""));
        String safeMsg = DorisJdbcFactory.sanitizeSecretText(ex.getMessage(), pwd, dorisPwd);
        return new BdpException("DORIS_SQL_EXECUTION_FAILED", "Doris query failed: " + safeMsg, 400);
    }
}
