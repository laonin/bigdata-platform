package com.bdp.explorer.hbase.sql;

import com.bdp.common.exception.BdpException;
import com.bdp.explorer.cluster.ExplorerClientCache;
import com.bdp.explorer.cluster.ExplorerClusterRegistry;
import com.bdp.explorer.cluster.ExplorerClusterRegistry.ResolvedHBaseExplorerTarget;
import com.bdp.explorer.hbase.HBaseCellCodec;
import com.bdp.explorer.hbase.HBaseExplorerDtos.CellValue;
import com.bdp.explorer.hbase.HBaseExplorerDtos.ColumnFamilyDetail;
import com.bdp.explorer.hbase.HBaseExplorerDtos.RowItem;
import com.bdp.explorer.hbase.HBaseExplorerDtos.TableDetail;
import com.bdp.explorer.hbase.HBaseExplorerDtos.TableSummary;
import com.bdp.explorer.hbase.HBaseExplorerService;
import com.bdp.explorer.hbase.sql.HBaseQueryPlan.*;
import org.apache.hadoop.hbase.CompareOperator;
import org.apache.hadoop.hbase.TableName;
import org.apache.hadoop.hbase.TableNotFoundException;
import org.apache.hadoop.hbase.client.*;
import org.apache.hadoop.hbase.filter.*;
import org.apache.hadoop.hbase.util.Bytes;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Executes validated {@link HBaseQueryPlan} instances against an environment-scoped HBase cluster.
 * Strict read-only: only performs Admin metadata reads, Get, MultiGet, and bounded Scan.
 */
@Service
public class HBaseSqlExecutor {

    private static final long SCAN_BUDGET_MS = 15_000;
    private static final long COUNT_BUDGET_MS = 30_000;
    private static final long COUNT_CAP = 1_000_000;

    private final ExplorerClusterRegistry clusterRegistry;
    private final ExplorerClientCache clientCache;
    private final HBaseExplorerService browseService;

    public HBaseSqlExecutor(
            ExplorerClusterRegistry clusterRegistry,
            ExplorerClientCache clientCache,
            HBaseExplorerService browseService) {
        this.clusterRegistry = clusterRegistry;
        this.clientCache = clientCache;
        this.browseService = browseService;
    }

    public record SqlQueryRequest(String sql, Integer limit) {
    }

    public record SqlQueryResponse(
            String statementType,
            List<String> columns,
            List<Map<String, String>> rows,
            Map<String, Object> plan,
            int rowCount,
            boolean truncated,
            long elapsedMs
    ) {
    }

    public SqlQueryResponse execute(String clusterId, SqlQueryRequest req) {
        return execute(clusterRegistry.currentOrDefaultEnvironmentId(), clusterId, req);
    }

    public SqlQueryResponse execute(Long environmentId, String clusterId, SqlQueryRequest req) {
        if (req == null || req.sql() == null || req.sql().isBlank()) {
            throw new BdpException("UNSUPPORTED_SQL", "SQL statement cannot be empty", 400);
        }
        long startMs = System.currentTimeMillis();
        HBaseQueryPlan plan = HBaseSqlTranslator.translate(req.sql(), req.limit());

        return switch (plan.statementType()) {
            case SHOW_TABLES -> execShowTables(environmentId, clusterId, plan, startMs);
            case DESCRIBE -> execDescribe(environmentId, clusterId, plan, startMs);
            case COUNT -> execCount(environmentId, clusterId, plan, startMs);
            case SELECT -> execSelect(environmentId, clusterId, plan, startMs);
        };
    }

    private SqlQueryResponse execShowTables(Long environmentId, String clusterId, HBaseQueryPlan plan, long startMs) {
        List<TableSummary> tables = browseService.listTables(environmentId, clusterId, plan.namespaceFilter());
        List<String> cols = List.of("table", "namespace", "column_families", "enabled", "regions");
        List<Map<String, String>> rows = new ArrayList<>();
        for (TableSummary t : tables) {
            Map<String, String> r = new LinkedHashMap<>();
            r.put("table", t.name());
            r.put("namespace", t.namespace());
            r.put("column_families", String.join(", ", t.columnFamilies()));
            r.put("enabled", String.valueOf(t.enabled()));
            r.put("regions", String.valueOf(t.regionCount()));
            rows.add(r);
        }
        return new SqlQueryResponse("SHOW_TABLES", cols, rows, plan.toSummaryMap(),
                rows.size(), false, System.currentTimeMillis() - startMs);
    }

    private SqlQueryResponse execDescribe(Long environmentId, String clusterId, HBaseQueryPlan plan, long startMs) {
        TableDetail detail = browseService.getTableDetail(environmentId, clusterId, plan.tableName());
        List<String> cols = List.of("column_family", "max_versions", "min_versions", "ttl_seconds",
                "compression", "bloom_filter", "in_memory", "block_cache");
        List<Map<String, String>> rows = new ArrayList<>();
        for (ColumnFamilyDetail cf : detail.columnFamilies()) {
            Map<String, String> r = new LinkedHashMap<>();
            r.put("column_family", cf.name());
            r.put("max_versions", String.valueOf(cf.maxVersions()));
            r.put("min_versions", String.valueOf(cf.minVersions()));
            r.put("ttl_seconds", String.valueOf(cf.timeToLive()));
            r.put("compression", cf.compression());
            r.put("bloom_filter", cf.bloomFilter());
            r.put("in_memory", String.valueOf(cf.inMemory()));
            r.put("block_cache", String.valueOf(cf.blockCacheEnabled()));
            rows.add(r);
        }
        return new SqlQueryResponse("DESCRIBE", cols, rows, plan.toSummaryMap(),
                rows.size(), false, System.currentTimeMillis() - startMs);
    }

    private SqlQueryResponse execCount(Long environmentId, String clusterId, HBaseQueryPlan plan, long startMs) {
        TableName tn = HBaseCellCodec.parseTableName(plan.tableName());
        ResolvedHBaseExplorerTarget target = clusterRegistry.resolveHBase(environmentId, clusterId);

        return clientCache.executeHBase(target, (conn, conf) -> {
            ensureTableExists(conn, target, tn);

            String alias = plan.countAlias() != null ? plan.countAlias() : "count";
            if (plan.emptyResult()) {
                return new SqlQueryResponse("COUNT", List.of(alias), List.of(Map.of(alias, "0")),
                        plan.toSummaryMap(), 1, false, System.currentTimeMillis() - startMs);
            }

            long deadline = startMs + COUNT_BUDGET_MS;
            long count = 0;
            boolean truncated = false;

            try (Table table = conn.getTable(tn)) {
                if (plan.operationType() == OperationType.GET || plan.operationType() == OperationType.MULTI_GET
                        || !plan.exactRowkeys().isEmpty()) {
                    Filter filter = buildFilter(plan.filter());
                    List<Get> gets = new ArrayList<>();
                    for (String rk : plan.exactRowkeys()) {
                        Get g = new Get(Bytes.toBytes(rk));
                        g.readVersions(1);
                        if (filter != null) {
                            g.setFilter(filter);
                        }
                        gets.add(g);
                    }
                    for (Result r : table.get(gets)) {
                        if (!r.isEmpty()) {
                            count++;
                        }
                    }
                } else {
                    Scan scan = new Scan();
                    scan.readVersions(1);
                    scan.setCaching(500);
                    plan.rowRange().applyTo(scan);

                    FilterList fl = new FilterList(FilterList.Operator.MUST_PASS_ALL);
                    Filter userFilter = buildFilter(plan.filter());
                    if (userFilter != null) {
                        fl.addFilter(userFilter);
                        fl.addFilter(new KeyOnlyFilter());
                    } else {
                        fl.addFilter(new FirstKeyOnlyFilter());
                        fl.addFilter(new KeyOnlyFilter());
                    }
                    scan.setFilter(fl);

                    try (ResultScanner scanner = table.getScanner(scan)) {
                        for (Result ignored : scanner) {
                            count++;
                            if (count >= COUNT_CAP || System.currentTimeMillis() >= deadline) {
                                truncated = true;
                                break;
                            }
                        }
                    }
                }
            } catch (TableNotFoundException ex) {
                throw new BdpException("TABLE_NOT_FOUND", "HBase table not found: " + plan.tableName(), 404);
            } catch (IOException ex) {
                throw handleError(target, "COUNT", ex);
            }

            Map<String, String> row = new LinkedHashMap<>();
            row.put(alias, String.valueOf(count));
            return new SqlQueryResponse("COUNT", List.of(alias), List.of(row), plan.toSummaryMap(),
                    1, truncated, System.currentTimeMillis() - startMs);
        });
    }

    private SqlQueryResponse execSelect(Long environmentId, String clusterId, HBaseQueryPlan plan, long startMs) {
        TableName tn = HBaseCellCodec.parseTableName(plan.tableName());
        ResolvedHBaseExplorerTarget target = clusterRegistry.resolveHBase(environmentId, clusterId);

        return clientCache.executeHBase(target, (conn, conf) -> {
            ensureTableExists(conn, target, tn);

            if (plan.emptyResult()) {
                return new SqlQueryResponse("SELECT", buildOutputColumns(plan, Set.of()), List.of(),
                        plan.toSummaryMap(), 0, false, System.currentTimeMillis() - startMs);
            }
            Filter filter = buildFilter(plan.filter());
            Set<String> discoveredCols = new TreeSet<>();
            List<RowItem> rawItems = new ArrayList<>();
            boolean truncated = plan.limitCapped();
            long deadline = startMs + SCAN_BUDGET_MS;

            try (Table table = conn.getTable(tn)) {
                if (plan.operationType() == OperationType.GET || plan.operationType() == OperationType.MULTI_GET) {
                    if (!plan.exactRowkeys().isEmpty()) {
                        List<Get> gets = new ArrayList<>();
                        for (String rk : plan.exactRowkeys()) {
                            Get g = new Get(Bytes.toBytes(rk));
                            g.readVersions(1);
                            applyGetProjection(g, plan);
                            if (filter != null) {
                                g.setFilter(filter);
                            }
                            gets.add(g);
                        }
                        Result[] results = table.get(gets);
                        for (Result r : results) {
                            if (r.isEmpty()) {
                                continue;
                            }
                            if (rawItems.size() >= plan.limit()) {
                                truncated = true;
                                break;
                            }
                            rawItems.add(HBaseCellCodec.toRowItem(r, discoveredCols));
                        }
                    }
                } else {
                    Scan scan = new Scan();
                    scan.readVersions(1);
                    scan.setCaching(Math.min(plan.limit() + 1, 200));
                    scan.setLimit(plan.limit() + 1);
                    applyScanProjection(scan, plan);
                    plan.rowRange().applyTo(scan);
                    if (filter != null) {
                        scan.setFilter(filter);
                    }
                    try (ResultScanner scanner = table.getScanner(scan)) {
                        for (Result r : scanner) {
                            if (System.currentTimeMillis() >= deadline) {
                                truncated = true;
                                break;
                            }
                            if (rawItems.size() >= plan.limit()) {
                                truncated = true;
                                break;
                            }
                            rawItems.add(HBaseCellCodec.toRowItem(r, discoveredCols));
                        }
                    }
                }
            } catch (TableNotFoundException ex) {
                throw new BdpException("TABLE_NOT_FOUND", "HBase table not found: " + plan.tableName(), 404);
            } catch (IOException ex) {
                throw handleError(target, "SELECT", ex);
            }

            List<String> outputCols = buildOutputColumns(plan, discoveredCols);
            List<Map<String, String>> rows = new ArrayList<>(rawItems.size());
            for (RowItem item : rawItems) {
                rows.add(projectRow(item, plan, outputCols));
            }

            return new SqlQueryResponse("SELECT", outputCols, rows, plan.toSummaryMap(),
                    rows.size(), truncated, System.currentTimeMillis() - startMs);
        });
    }

    private List<String> buildOutputColumns(HBaseQueryPlan plan, Set<String> discoveredCols) {
        if (plan.selectAll()) {
            List<String> cols = new ArrayList<>();
            cols.add("rowkey");
            cols.addAll(discoveredCols);
            return cols;
        }
        LinkedHashSet<String> cols = new LinkedHashSet<>();
        if (plan.selectRowkey()) {
            for (SelectColumn sc : plan.projectedColumns()) {
                if (sc.isRowkey()) {
                    cols.add(sc.outputName());
                }
            }
        }
        for (SelectColumn sc : plan.projectedColumns()) {
            cols.add(sc.outputName());
        }
        if (!plan.projectedFamilies().isEmpty()) {
            if (!plan.selectRowkey()) {
                cols.add("rowkey");
            }
            for (String dc : discoveredCols) {
                int colon = dc.indexOf(':');
                String fam = colon > 0 ? dc.substring(0, colon) : "";
                if (plan.projectedFamilies().contains(fam)) {
                    cols.add(dc);
                }
            }
        }
        return new ArrayList<>(cols);
    }

    private Map<String, String> projectRow(RowItem item, HBaseQueryPlan plan, List<String> outputCols) {
        Map<String, String> out = new LinkedHashMap<>();
        if (plan.selectAll()) {
            out.put("rowkey", item.rowkey());
            for (String col : outputCols) {
                if ("rowkey".equals(col)) {
                    continue;
                }
                CellValue cv = item.cells().get(col);
                out.put(col, cv != null ? cv.value() : null);
            }
            return out;
        }

        Map<String, SelectColumn> aliasMap = new HashMap<>();
        for (SelectColumn sc : plan.projectedColumns()) {
            aliasMap.put(sc.outputName(), sc);
        }
        for (String col : outputCols) {
            SelectColumn sc = aliasMap.get(col);
            if (sc != null) {
                if (sc.isRowkey()) {
                    out.put(col, item.rowkey());
                } else {
                    CellValue cv = item.cells().get(sc.colRef().key());
                    out.put(col, cv != null ? cv.value() : null);
                }
            } else if ("rowkey".equals(col)) {
                out.put(col, item.rowkey());
            } else {
                CellValue cv = item.cells().get(col);
                out.put(col, cv != null ? cv.value() : null);
            }
        }
        return out;
    }

    private void applyScanProjection(Scan scan, HBaseQueryPlan plan) {
        if (plan.selectAll()) {
            return;
        }
        for (String fam : plan.fetchFamilies()) {
            scan.addFamily(Bytes.toBytes(fam));
        }
        for (ColRef cr : plan.fetchColumns()) {
            if (!plan.fetchFamilies().contains(cr.family())) {
                scan.addColumn(Bytes.toBytes(cr.family()), Bytes.toBytes(cr.qualifier()));
            }
        }
    }

    private void applyGetProjection(Get get, HBaseQueryPlan plan) {
        if (plan.selectAll()) {
            return;
        }
        for (String fam : plan.fetchFamilies()) {
            get.addFamily(Bytes.toBytes(fam));
        }
        for (ColRef cr : plan.fetchColumns()) {
            if (!plan.fetchFamilies().contains(cr.family())) {
                get.addColumn(Bytes.toBytes(cr.family()), Bytes.toBytes(cr.qualifier()));
            }
        }
    }

    private Filter buildFilter(FilterNode node) {
        if (node == null) {
            return null;
        }
        if (node instanceof FilterNode.And and) {
            FilterList fl = new FilterList(FilterList.Operator.MUST_PASS_ALL);
            and.children().forEach(c -> fl.addFilter(buildFilter(c)));
            return fl;
        }
        if (node instanceof FilterNode.Or or) {
            FilterList fl = new FilterList(FilterList.Operator.MUST_PASS_ONE);
            or.children().forEach(c -> fl.addFilter(buildFilter(c)));
            return fl;
        }
        if (node instanceof FilterNode.Compare c) {
            return compareFilter(c.target(), toHBaseOp(c.op()), new BinaryComparator(Bytes.toBytes(c.value())));
        }
        if (node instanceof FilterNode.Like l) {
            String regex = sqlLikeToRegex(l.pattern());
            RegexStringComparator comp = new RegexStringComparator(regex, Pattern.DOTALL);
            return compareFilter(l.target(), l.negated() ? CompareOperator.NOT_EQUAL : CompareOperator.EQUAL, comp);
        }
        if (node instanceof FilterNode.In in) {
            FilterList fl = new FilterList(in.negated()
                    ? FilterList.Operator.MUST_PASS_ALL
                    : FilterList.Operator.MUST_PASS_ONE);
            CompareOperator op = in.negated() ? CompareOperator.NOT_EQUAL : CompareOperator.EQUAL;
            for (String val : in.values()) {
                fl.addFilter(compareFilter(in.target(), op, new BinaryComparator(Bytes.toBytes(val))));
            }
            return fl;
        }
        if (node instanceof FilterNode.Between b) {
            Filter lowF = compareFilter(b.target(), CompareOperator.GREATER_OR_EQUAL, new BinaryComparator(Bytes.toBytes(b.low())));
            Filter highF = compareFilter(b.target(), CompareOperator.LESS_OR_EQUAL, new BinaryComparator(Bytes.toBytes(b.high())));
            if (!b.negated()) {
                FilterList fl = new FilterList(FilterList.Operator.MUST_PASS_ALL);
                fl.addFilter(lowF);
                fl.addFilter(highF);
                return fl;
            }
            FilterList fl = new FilterList(FilterList.Operator.MUST_PASS_ONE);
            fl.addFilter(compareFilter(b.target(), CompareOperator.LESS, new BinaryComparator(Bytes.toBytes(b.low()))));
            fl.addFilter(compareFilter(b.target(), CompareOperator.GREATER, new BinaryComparator(Bytes.toBytes(b.high()))));
            return fl;
        }
        if (node instanceof FilterNode.IsNotNull n) {
            if (n.target().isRowkey()) {
                return new RowFilter(CompareOperator.NOT_EQUAL, new NullComparator());
            }
            ColRef cr = n.target().colRef();
            SingleColumnValueFilter scvf = new SingleColumnValueFilter(
                    Bytes.toBytes(cr.family()), Bytes.toBytes(cr.qualifier()),
                    CompareOperator.GREATER_OR_EQUAL, new BinaryComparator(new byte[0]));
            scvf.setFilterIfMissing(true);
            scvf.setLatestVersionOnly(true);
            return scvf;
        }
        throw new BdpException("UNSUPPORTED_SQL", "Unsupported filter node: " + node, 400);
    }

    private Filter compareFilter(Target target, CompareOperator op, ByteArrayComparable comparator) {
        if (target.isRowkey()) {
            return new RowFilter(op, comparator);
        }
        ColRef cr = target.colRef();
        SingleColumnValueFilter scvf = new SingleColumnValueFilter(
                Bytes.toBytes(cr.family()), Bytes.toBytes(cr.qualifier()), op, comparator);
        scvf.setFilterIfMissing(true);
        scvf.setLatestVersionOnly(true);
        return scvf;
    }

    private CompareOperator toHBaseOp(CompareOp op) {
        return switch (op) {
            case EQ -> CompareOperator.EQUAL;
            case NEQ -> CompareOperator.NOT_EQUAL;
            case LT -> CompareOperator.LESS;
            case LTE -> CompareOperator.LESS_OR_EQUAL;
            case GT -> CompareOperator.GREATER;
            case GTE -> CompareOperator.GREATER_OR_EQUAL;
        };
    }

    private String sqlLikeToRegex(String likePattern) {
        StringBuilder sb = new StringBuilder("^");
        for (int i = 0; i < likePattern.length(); i++) {
            char c = likePattern.charAt(i);
            if (c == '%') {
                sb.append(".*");
            } else if (c == '_') {
                sb.append('.');
            } else if ("\\.^$|?*+()[]{}".indexOf(c) >= 0) {
                sb.append('\\').append(c);
            } else {
                sb.append(c);
            }
        }
        sb.append('$');
        return sb.toString();
    }

    private void ensureTableExists(Connection conn, ResolvedHBaseExplorerTarget target, TableName tn) {
        try (Admin admin = conn.getAdmin()) {
            if (!admin.tableExists(tn)) {
                throw new BdpException("TABLE_NOT_FOUND",
                        "HBase table not found: " + HBaseCellCodec.displayTableName(tn), 404);
            }
        } catch (BdpException ex) {
            throw ex;
        } catch (IOException ex) {
            throw handleError(target, "tableExists", ex);
        }
    }

    private BdpException handleError(ResolvedHBaseExplorerTarget target, String op, IOException ex) {
        String clusterCode = target.info().id();
        String msg = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
        if (msg.contains("Connection") || msg.contains("Session expired") || msg.contains("Closed")) {
            clientCache.evictHBase(clusterCode);
        }
        return new BdpException("HBASE_ERROR",
                "HBase SQL " + op + " failed on cluster " + clusterCode + ": "
                        + ExplorerClientCache.sanitizeSecrets(msg, target.secretConfig()),
                502);
    }
}
