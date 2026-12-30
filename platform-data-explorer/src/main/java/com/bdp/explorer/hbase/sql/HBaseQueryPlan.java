package com.bdp.explorer.hbase.sql;

import com.bdp.explorer.hbase.HBaseRowRange;

import java.util.*;

/**
 * Pure, immutable execution plan emitted by {@link HBaseSqlTranslator}.
 * Kept independent from live HBase connections so translation rules are directly unit-testable.
 */
public record HBaseQueryPlan(
        StatementType statementType,
        OperationType operationType,
        String tableName,
        String namespaceFilter,
        boolean selectAll,
        boolean selectRowkey,
        Set<String> projectedFamilies,
        List<SelectColumn> projectedColumns,
        Set<ColRef> fetchColumns,
        Set<String> fetchFamilies,
        String countAlias,
        List<String> exactRowkeys,
        boolean emptyResult,
        String rowPrefix,
        String startRow,
        boolean startInclusive,
        String stopRow,
        boolean stopInclusive,
        FilterNode filter,
        int limit,
        boolean limitCapped
) {
    public enum StatementType {
        SELECT, COUNT, SHOW_TABLES, DESCRIBE
    }

    public enum OperationType {
        GET, MULTI_GET, PREFIX_SCAN, RANGE_SCAN, FULL_SCAN, COUNT_SCAN, METADATA
    }

    public record ColRef(String family, String qualifier) {
        public String key() {
            return family + ":" + qualifier;
        }
    }

    public record SelectColumn(String outputName, boolean isRowkey, ColRef colRef) {
    }

    public sealed interface FilterNode permits
            FilterNode.And,
            FilterNode.Or,
            FilterNode.Compare,
            FilterNode.Like,
            FilterNode.In,
            FilterNode.Between,
            FilterNode.IsNotNull {

        record And(List<FilterNode> children) implements FilterNode {
        }

        record Or(List<FilterNode> children) implements FilterNode {
        }

        record Compare(Target target, CompareOp op, String value) implements FilterNode {
        }

        record Like(Target target, String pattern, boolean negated) implements FilterNode {
        }

        record In(Target target, List<String> values, boolean negated) implements FilterNode {
        }

        record Between(Target target, String low, String high, boolean negated) implements FilterNode {
        }

        record IsNotNull(Target target) implements FilterNode {
        }
    }

    public record Target(boolean isRowkey, ColRef colRef) {
        public static Target rowkey() {
            return new Target(true, null);
        }

        public static Target column(ColRef colRef) {
            return new Target(false, colRef);
        }

        public String describe() {
            return isRowkey ? "rowkey" : colRef.key();
        }
    }

    public enum CompareOp {
        EQ("="), NEQ("!="), LT("<"), LTE("<="), GT(">"), GTE(">=");
        public final String symbol;

        CompareOp(String symbol) {
            this.symbol = symbol;
        }
    }

    HBaseRowRange rowRange() {
        return HBaseRowRange.text(rowPrefix, startRow, startInclusive, stopRow, stopInclusive);
    }

    public Map<String, Object> toSummaryMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("statementType", statementType.name());
        m.put("operation", operationType.name());
        if (emptyResult) m.put("emptyResult", true);
        if (tableName != null) {
            m.put("table", tableName);
        }
        if (namespaceFilter != null) {
            m.put("namespace", namespaceFilter);
        }
        if (!exactRowkeys.isEmpty()) {
            m.put("exactRowkeys", exactRowkeys.size());
        }
        if (rowPrefix != null) {
            m.put("rowPrefix", rowPrefix);
        }
        if (startRow != null) {
            m.put("startRow", startRow);
            m.put("startInclusive", startInclusive);
        }
        if (stopRow != null) {
            m.put("stopRow", stopRow);
            m.put("stopInclusive", stopInclusive);
        }
        if (filter != null) {
            m.put("filter", describeFilter(filter));
        }
        if (!selectAll && !fetchColumns.isEmpty()) {
            List<String> widened = fetchColumns.stream().map(ColRef::key).sorted().toList();
            m.put("fetchColumns", widened);
        }
        if (statementType == StatementType.SELECT) {
            m.put("limit", limit);
            m.put("limitCapped", limitCapped);
        }
        m.put("comparisonMode", "UTF-8 lexicographic");
        return m;
    }

    private static String describeFilter(FilterNode node) {
        if (node instanceof FilterNode.And a) {
            return "(" + String.join(" AND ", a.children().stream().map(HBaseQueryPlan::describeFilter).toList()) + ")";
        }
        if (node instanceof FilterNode.Or o) {
            return "(" + String.join(" OR ", o.children().stream().map(HBaseQueryPlan::describeFilter).toList()) + ")";
        }
        if (node instanceof FilterNode.Compare c) {
            return c.target().describe() + " " + c.op().symbol + " '" + c.value() + "'";
        }
        if (node instanceof FilterNode.Like l) {
            return l.target().describe() + (l.negated() ? " NOT LIKE '" : " LIKE '") + l.pattern() + "'";
        }
        if (node instanceof FilterNode.In i) {
            return i.target().describe() + (i.negated() ? " NOT IN (" : " IN (") + i.values().size() + " values)";
        }
        if (node instanceof FilterNode.Between b) {
            return b.target().describe() + (b.negated() ? " NOT BETWEEN '" : " BETWEEN '") + b.low() + "' AND '" + b.high() + "'";
        }
        if (node instanceof FilterNode.IsNotNull n) {
            return n.target().describe() + " IS NOT NULL";
        }
        return "";
    }
}
