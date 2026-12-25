package com.bdp.explorer.hbase.sql;

import com.bdp.common.exception.BdpException;
import com.bdp.explorer.hbase.sql.HBaseQueryPlan.*;
import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.conditional.OrExpression;
import net.sf.jsqlparser.expression.operators.relational.*;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.*;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Translates a strict read-only SQL subset into an {@link HBaseQueryPlan}.
 * Rejects writes, DDL, JOIN, GROUP BY, HAVING, ORDER BY, DISTINCT, subqueries, UNION,
 * IS NULL, and multi-statement inputs with HTTP 400 {@code UNSUPPORTED_SQL}.
 */
public final class HBaseSqlTranslator {

    public static final int DEFAULT_LIMIT = 100;
    public static final int MAX_LIMIT = 1000;

    private static final Pattern SHOW_TABLES_PATTERN = Pattern.compile(
            "^SHOW\\s+TABLES(?:\\s+(?:IN|FROM)\\s+([`\"]?[a-zA-Z0-9_.-]+[`\"]?))?$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern DESCRIBE_PATTERN = Pattern.compile(
            "^(?:DESCRIBE|DESC)\\s+([`\"]?[a-zA-Z0-9_.:-]+[`\"]?)$",
            Pattern.CASE_INSENSITIVE);

    private HBaseSqlTranslator() {
    }

    public static HBaseQueryPlan translate(String rawSql, Integer limitOverride) {
        if (rawSql == null || rawSql.isBlank()) {
            throw unsupported("SQL statement cannot be empty");
        }
        String cleaned = stripCommentsAndCheckSingleStatement(rawSql);
        if (cleaned.isEmpty()) {
            throw unsupported("SQL statement cannot be empty");
        }

        Matcher showMatcher = SHOW_TABLES_PATTERN.matcher(cleaned);
        if (showMatcher.matches()) {
            String ns = showMatcher.group(1) != null ? unquote(showMatcher.group(1)) : null;
            return new HBaseQueryPlan(
                    StatementType.SHOW_TABLES, OperationType.METADATA, null, ns,
                    false, false, Set.of(), List.of(), Set.of(), Set.of(), null,
                    List.of(), null, null, true, null, true, null, MAX_LIMIT, false
            );
        }

        Matcher descMatcher = DESCRIBE_PATTERN.matcher(cleaned);
        if (descMatcher.matches()) {
            String table = normalizeTableName(descMatcher.group(1));
            return new HBaseQueryPlan(
                    StatementType.DESCRIBE, OperationType.METADATA, table, null,
                    false, false, Set.of(), List.of(), Set.of(), Set.of(), null,
                    List.of(), null, null, true, null, true, null, MAX_LIMIT, false
            );
        }

        Statement statement;
        try {
            statement = CCJSqlParserUtil.parse(cleaned);
        } catch (JSQLParserException ex) {
            throw unsupported("Failed to parse SQL: " + firstLine(ex.getMessage()));
        }

        if (!(statement instanceof PlainSelect ps)) {
            throw unsupported("Only read-only SELECT, SELECT COUNT(*), SHOW TABLES, and DESCRIBE are supported");
        }

        rejectUnsupportedClauses(ps);

        FromItem fromItem = ps.getFromItem();
        if (!(fromItem instanceof Table table)) {
            throw unsupported("FROM clause must reference a single HBase table (no subqueries)");
        }
        String tableName = extractTableName(table);

        // Parse SELECT list
        List<SelectItem<?>> items = ps.getSelectItems();
        if (items == null || items.isEmpty()) {
            throw unsupported("SELECT list cannot be empty");
        }

        boolean isCount = false;
        String countAlias = "count";
        boolean selectAll = false;
        boolean selectRowkey = false;
        Set<String> projectedFamilies = new LinkedHashSet<>();
        List<SelectColumn> projectedColumns = new ArrayList<>();
        Set<ColRef> fetchColumns = new LinkedHashSet<>();
        Set<String> fetchFamilies = new LinkedHashSet<>();

        if (items.size() == 1 && isCountStar(items.get(0))) {
            isCount = true;
            Alias alias = items.get(0).getAlias();
            if (alias != null && alias.getName() != null && !alias.getName().isBlank()) {
                countAlias = unquote(alias.getName());
            }
        } else {
            for (SelectItem<?> item : items) {
                Expression expr = item.getExpression();
                Alias alias = item.getAlias();
                String aliasName = (alias != null && alias.getName() != null && !alias.getName().isBlank())
                        ? unquote(alias.getName()) : null;

                if (expr instanceof AllTableColumns atc) {
                    String fam = unquote(atc.getTable().getName());
                    if (fam.isEmpty()) {
                        throw unsupported("Invalid wildcard column selector");
                    }
                    projectedFamilies.add(fam);
                    fetchFamilies.add(fam);
                } else if (expr instanceof AllColumns) {
                    selectAll = true;
                } else if (expr instanceof Column col) {
                    Target t = parseTarget(col);
                    if (t.isRowkey()) {
                        selectRowkey = true;
                        projectedColumns.add(new SelectColumn(aliasName != null ? aliasName : "rowkey", true, null));
                    } else {
                        ColRef cr = t.colRef();
                        projectedColumns.add(new SelectColumn(aliasName != null ? aliasName : cr.key(), false, cr));
                        fetchColumns.add(cr);
                    }
                } else {
                    throw unsupported("Unsupported SELECT expression: " + expr + ". Only *, cf.*, rowkey, cf:q, cf.q, and COUNT(*) are supported");
                }
            }
        }

        // Parse WHERE
        WhereAnalysis where = new WhereAnalysis();
        if (ps.getWhere() != null) {
            analyzeWhere(ps.getWhere(), where);
        }

        // Widen fetchColumns to include every column referenced by filters so SingleColumnValueFilter works properly.
        if (!selectAll && !isCount) {
            for (ColRef filterCol : where.filterColumns) {
                if (!fetchFamilies.contains(filterCol.family())) {
                    fetchColumns.add(filterCol);
                }
            }
        }

        // Determine limit
        int limit = DEFAULT_LIMIT;
        boolean limitCapped = false;
        if (!isCount) {
            Limit sqlLimit = ps.getLimit();
            if (sqlLimit != null && sqlLimit.getRowCount() != null) {
                long parsedLimit = parseLongLiteral(sqlLimit.getRowCount(), "LIMIT");
                if (parsedLimit < 1) {
                    throw unsupported("LIMIT must be a positive integer");
                }
                if (parsedLimit > MAX_LIMIT) {
                    limit = MAX_LIMIT;
                    limitCapped = true;
                } else {
                    limit = (int) parsedLimit;
                }
            }
            if (limitOverride != null && limitOverride > 0) {
                int eff = Math.min(limitOverride, MAX_LIMIT);
                if (limitOverride > MAX_LIMIT) {
                    limitCapped = true;
                }
                limit = Math.min(limit, eff);
            }
        }

        OperationType op = determineOperation(isCount, where);
        FilterNode combinedFilter = where.buildResidualFilter();

        return new HBaseQueryPlan(
                isCount ? StatementType.COUNT : StatementType.SELECT,
                op,
                tableName,
                null,
                selectAll,
                selectRowkey,
                Collections.unmodifiableSet(projectedFamilies),
                Collections.unmodifiableList(projectedColumns),
                Collections.unmodifiableSet(fetchColumns),
                Collections.unmodifiableSet(fetchFamilies),
                isCount ? countAlias : null,
                Collections.unmodifiableList(where.exactRowkeys),
                where.rowPrefix,
                where.startRow,
                where.startInclusive,
                where.stopRow,
                where.stopInclusive,
                combinedFilter,
                limit,
                limitCapped
        );
    }

    private static void rejectUnsupportedClauses(PlainSelect ps) {
        if (ps.getJoins() != null && !ps.getJoins().isEmpty()) {
            throw unsupported("JOIN is not supported in HBase SQL");
        }
        if (ps.getGroupBy() != null) {
            throw unsupported("GROUP BY is not supported in HBase SQL");
        }
        if (ps.getHaving() != null) {
            throw unsupported("HAVING is not supported in HBase SQL");
        }
        if (ps.getOrderByElements() != null && !ps.getOrderByElements().isEmpty()) {
            throw unsupported("ORDER BY is not supported in HBase SQL (results follow HBase rowkey order)");
        }
        if (ps.getDistinct() != null) {
            throw unsupported("DISTINCT is not supported in HBase SQL");
        }
        if (ps.getWithItemsList() != null && !ps.getWithItemsList().isEmpty()) {
            throw unsupported("WITH (CTE) is not supported in HBase SQL");
        }
    }

    private static boolean isCountStar(SelectItem<?> item) {
        Expression expr = item.getExpression();
        if (!(expr instanceof Function fn)) {
            return false;
        }
        if (!"COUNT".equalsIgnoreCase(fn.getName())) {
            return false;
        }
        if (fn.isAllColumns()) {
            return true;
        }
        if (fn.getParameters() != null && fn.getParameters().size() == 1) {
            Expression arg = fn.getParameters().get(0);
            if (arg instanceof AllColumns) {
                return true;
            }
            if (arg instanceof LongValue lv && lv.getValue() == 1L) {
                return true;
            }
        }
        throw unsupported("Only COUNT(*) or COUNT(1) is supported");
    }

    private static OperationType determineOperation(boolean isCount, WhereAnalysis where) {
        if (isCount) {
            return OperationType.COUNT_SCAN;
        }
        if (where.exactRowkeysSet) {
            return where.exactRowkeys.size() == 1 ? OperationType.GET : OperationType.MULTI_GET;
        }
        if (where.rowPrefix != null && where.startRow == null && where.stopRow == null) {
            return OperationType.PREFIX_SCAN;
        }
        if (where.startRow != null || where.stopRow != null || where.rowPrefix != null) {
            return OperationType.RANGE_SCAN;
        }
        return OperationType.FULL_SCAN;
    }

    private static void analyzeWhere(Expression expr, WhereAnalysis out) {
        List<Expression> conjuncts = new ArrayList<>();
        splitTopLevelAnd(expr, conjuncts);

        for (Expression c : conjuncts) {
            Expression unwrapped = unwrapParens(c);
            if (containsOr(unwrapped)) {
                out.residualFilters.add(translateFilter(unwrapped, out.filterColumns));
                continue;
            }
            if (tryExtractRowkeyAccess(unwrapped, out)) {
                continue;
            }
            out.residualFilters.add(translateFilter(unwrapped, out.filterColumns));
        }
    }

    private static boolean tryExtractRowkeyAccess(Expression expr, WhereAnalysis out) {
        if (expr instanceof EqualsTo eq) {
            Target t = tryTarget(eq.getLeftExpression());
            String val = tryLiteral(eq.getRightExpression());
            if (t != null && t.isRowkey() && val != null) {
                out.intersectExactRowkeys(List.of(val));
                return true;
            }
            // Also support flipped 'val' = rowkey
            t = tryTarget(eq.getRightExpression());
            val = tryLiteral(eq.getLeftExpression());
            if (t != null && t.isRowkey() && val != null) {
                out.intersectExactRowkeys(List.of(val));
                return true;
            }
            return false;
        }
        if (expr instanceof InExpression in && !in.isNot()) {
            Target t = tryTarget(in.getLeftExpression());
            if (t != null && t.isRowkey()) {
                List<String> vals = extractInLiterals(in);
                out.intersectExactRowkeys(vals);
                return true;
            }
            return false;
        }
        if (expr instanceof LikeExpression like && !like.isNot()) {
            Target t = tryTarget(like.getLeftExpression());
            String pattern = tryLiteral(like.getRightExpression());
            if (t != null && t.isRowkey() && pattern != null && isTrailingOnlyLikePrefix(pattern)) {
                String prefix = pattern.substring(0, pattern.length() - 1);
                if (out.rowPrefix == null) {
                    out.rowPrefix = prefix;
                    return true;
                }
                // Additional prefix constraint stays as residual RowFilter
                return false;
            }
            return false;
        }
        if (expr instanceof Between between && !between.isNot()) {
            Target t = tryTarget(between.getLeftExpression());
            String low = tryLiteral(between.getBetweenExpressionStart());
            String high = tryLiteral(between.getBetweenExpressionEnd());
            if (t != null && t.isRowkey() && low != null && high != null) {
                out.narrowStart(low, true);
                out.narrowStop(high, true);
                return true;
            }
            return false;
        }
        if (expr instanceof GreaterThanEquals gte) {
            Target t = tryTarget(gte.getLeftExpression());
            String val = tryLiteral(gte.getRightExpression());
            if (t != null && t.isRowkey() && val != null) {
                out.narrowStart(val, true);
                return true;
            }
        }
        if (expr instanceof GreaterThan gt) {
            Target t = tryTarget(gt.getLeftExpression());
            String val = tryLiteral(gt.getRightExpression());
            if (t != null && t.isRowkey() && val != null) {
                out.narrowStart(val, false);
                return true;
            }
        }
        if (expr instanceof MinorThanEquals lte) {
            Target t = tryTarget(lte.getLeftExpression());
            String val = tryLiteral(lte.getRightExpression());
            if (t != null && t.isRowkey() && val != null) {
                out.narrowStop(val, true);
                return true;
            }
        }
        if (expr instanceof MinorThan lt) {
            Target t = tryTarget(lt.getLeftExpression());
            String val = tryLiteral(lt.getRightExpression());
            if (t != null && t.isRowkey() && val != null) {
                out.narrowStop(val, false);
                return true;
            }
        }
        return false;
    }

    private static FilterNode translateFilter(Expression expr, Set<ColRef> filterColumns) {
        Expression e = unwrapParens(expr);
        if (e instanceof AndExpression and) {
            List<FilterNode> children = new ArrayList<>();
            children.add(translateFilter(and.getLeftExpression(), filterColumns));
            children.add(translateFilter(and.getRightExpression(), filterColumns));
            return new FilterNode.And(children);
        }
        if (e instanceof OrExpression or) {
            List<FilterNode> children = new ArrayList<>();
            children.add(translateFilter(or.getLeftExpression(), filterColumns));
            children.add(translateFilter(or.getRightExpression(), filterColumns));
            return new FilterNode.Or(children);
        }
        if (e instanceof IsNullExpression isNull) {
            if (!isNull.isNot()) {
                throw unsupported("IS NULL is not supported in HBase SQL (only IS NOT NULL is supported)");
            }
            Target t = requireTarget(isNull.getLeftExpression());
            recordCol(t, filterColumns);
            return new FilterNode.IsNotNull(t);
        }
        if (e instanceof EqualsTo eq) {
            return binaryCompare(eq.getLeftExpression(), eq.getRightExpression(), CompareOp.EQ, filterColumns);
        }
        if (e instanceof NotEqualsTo neq) {
            return binaryCompare(neq.getLeftExpression(), neq.getRightExpression(), CompareOp.NEQ, filterColumns);
        }
        if (e instanceof MinorThan lt) {
            return binaryCompare(lt.getLeftExpression(), lt.getRightExpression(), CompareOp.LT, filterColumns);
        }
        if (e instanceof MinorThanEquals lte) {
            return binaryCompare(lte.getLeftExpression(), lte.getRightExpression(), CompareOp.LTE, filterColumns);
        }
        if (e instanceof GreaterThan gt) {
            return binaryCompare(gt.getLeftExpression(), gt.getRightExpression(), CompareOp.GT, filterColumns);
        }
        if (e instanceof GreaterThanEquals gte) {
            return binaryCompare(gte.getLeftExpression(), gte.getRightExpression(), CompareOp.GTE, filterColumns);
        }
        if (e instanceof LikeExpression like) {
            Target t = requireTarget(like.getLeftExpression());
            String pattern = requireLiteral(like.getRightExpression());
            recordCol(t, filterColumns);
            return new FilterNode.Like(t, pattern, like.isNot());
        }
        if (e instanceof InExpression in) {
            Target t = requireTarget(in.getLeftExpression());
            List<String> values = extractInLiterals(in);
            recordCol(t, filterColumns);
            return new FilterNode.In(t, values, in.isNot());
        }
        if (e instanceof Between between) {
            Target t = requireTarget(between.getLeftExpression());
            String low = requireLiteral(between.getBetweenExpressionStart());
            String high = requireLiteral(between.getBetweenExpressionEnd());
            recordCol(t, filterColumns);
            return new FilterNode.Between(t, low, high, between.isNot());
        }
        throw unsupported("Unsupported WHERE predicate: " + e);
    }

    private static FilterNode binaryCompare(Expression left, Expression right, CompareOp op, Set<ColRef> filterColumns) {
        Target t = tryTarget(left);
        String val = tryLiteral(right);
        if (t != null && val != null) {
            recordCol(t, filterColumns);
            return new FilterNode.Compare(t, op, val);
        }
        t = tryTarget(right);
        val = tryLiteral(left);
        if (t != null && val != null) {
            recordCol(t, filterColumns);
            CompareOp flipped = switch (op) {
                case LT -> CompareOp.GT;
                case LTE -> CompareOp.GTE;
                case GT -> CompareOp.LT;
                case GTE -> CompareOp.LTE;
                default -> op;
            };
            return new FilterNode.Compare(t, flipped, val);
        }
        throw unsupported("Unsupported comparison expression: " + left + " " + op.symbol + " " + right + " (must compare column/rowkey against literal)");
    }

    private static void recordCol(Target t, Set<ColRef> filterColumns) {
        if (!t.isRowkey() && t.colRef() != null) {
            filterColumns.add(t.colRef());
        }
    }

    private static List<String> extractInLiterals(InExpression in) {
        Expression right = in.getRightExpression();
        if (right instanceof ExpressionList<?> list) {
            List<String> values = new ArrayList<>();
            for (Expression item : list) {
                if (item instanceof Select) {
                    throw unsupported("Subqueries in IN clause are not supported");
                }
                values.add(requireLiteral(item));
            }
            if (values.isEmpty()) {
                throw unsupported("IN clause cannot be empty");
            }
            return values;
        }
        throw unsupported("IN clause must contain a literal value list (no subqueries)");
    }

    private static boolean isTrailingOnlyLikePrefix(String pattern) {
        if (pattern.length() < 2 || !pattern.endsWith("%")) {
            return false;
        }
        String body = pattern.substring(0, pattern.length() - 1);
        return !body.contains("%") && !body.contains("_");
    }

    private static void splitTopLevelAnd(Expression expr, List<Expression> out) {
        Expression e = unwrapParens(expr);
        if (e instanceof AndExpression and) {
            splitTopLevelAnd(and.getLeftExpression(), out);
            splitTopLevelAnd(and.getRightExpression(), out);
        } else {
            out.add(e);
        }
    }

    private static Expression unwrapParens(Expression expr) {
        Expression cur = expr;
        while (cur instanceof Parenthesis p) {
            cur = p.getExpression();
        }
        return cur;
    }

    private static boolean containsOr(Expression expr) {
        if (expr instanceof OrExpression) {
            return true;
        }
        if (expr instanceof Parenthesis p) {
            return containsOr(p.getExpression());
        }
        if (expr instanceof AndExpression a) {
            return containsOr(a.getLeftExpression()) || containsOr(a.getRightExpression());
        }
        return false;
    }

    private static Target tryTarget(Expression expr) {
        Expression e = unwrapParens(expr);
        if (e instanceof Column col) {
            return parseTarget(col);
        }
        return null;
    }

    private static Target requireTarget(Expression expr) {
        Target t = tryTarget(expr);
        if (t == null) {
            throw unsupported("Expected column or rowkey reference, got: " + expr);
        }
        return t;
    }

    private static Target parseTarget(Column col) {
        String rawName = col.getColumnName();
        String colName = unquote(rawName);
        Table tbl = col.getTable();
        String prefix = (tbl != null && tbl.getName() != null) ? unquote(tbl.getName()) : "";

        if (prefix.isEmpty()) {
            if ("rowkey".equalsIgnoreCase(colName)) {
                return Target.rowkey();
            }
            int colon = colName.indexOf(':');
            if (colon > 0 && colon < colName.length() - 1) {
                return Target.column(new ColRef(colName.substring(0, colon), colName.substring(colon + 1)));
            }
            throw unsupported("Column '" + colName + "' must specify family:qualifier or family.qualifier (or use rowkey)");
        }
        return Target.column(new ColRef(prefix, colName));
    }

    private static String tryLiteral(Expression expr) {
        Expression e = unwrapParens(expr);
        if (e instanceof StringValue sv) {
            return sv.getValue();
        }
        if (e instanceof LongValue lv) {
            return String.valueOf(lv.getValue());
        }
        if (e instanceof DoubleValue dv) {
            return String.valueOf(dv.getValue());
        }
        if (e instanceof SignedExpression se && se.getSign() == '-') {
            String inner = tryLiteral(se.getExpression());
            return inner != null ? "-" + inner : null;
        }
        return null;
    }

    private static String requireLiteral(Expression expr) {
        String v = tryLiteral(expr);
        if (v == null) {
            throw unsupported("Expected string or numeric literal, got: " + expr);
        }
        return v;
    }

    private static long parseLongLiteral(Expression expr, String label) {
        if (expr instanceof LongValue lv) {
            return lv.getValue();
        }
        throw unsupported(label + " must be an integer literal");
    }

    private static String extractTableName(Table table) {
        String schema = table.getSchemaName() != null ? unquote(table.getSchemaName()) : "";
        String name = unquote(table.getName());
        if (!schema.isEmpty()) {
            return schema + ":" + name;
        }
        return normalizeTableName(name);
    }

    private static String normalizeTableName(String raw) {
        String unquoted = unquote(raw);
        if (unquoted.isEmpty()) {
            throw unsupported("Table name cannot be empty");
        }
        if (!unquoted.contains(":") && unquoted.contains(".")) {
            int dot = unquoted.indexOf('.');
            return unquoted.substring(0, dot) + ":" + unquoted.substring(dot + 1);
        }
        return unquoted;
    }

    public static String unquote(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim();
        if (s.length() >= 2) {
            char first = s.charAt(0);
            char last = s.charAt(s.length() - 1);
            if ((first == '`' && last == '`') || (first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                return s.substring(1, s.length() - 1);
            }
        }
        return s;
    }

    private static String stripCommentsAndCheckSingleStatement(String raw) {
        StringBuilder out = new StringBuilder(raw.length());
        boolean inSingle = false;
        boolean inDouble = false;
        boolean inBacktick = false;
        int semiCount = 0;
        int lastSemiIndex = -1;

        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            char next = i + 1 < raw.length() ? raw.charAt(i + 1) : '\0';

            if (!inSingle && !inDouble && !inBacktick) {
                if (c == '-' && next == '-') {
                    while (i < raw.length() && raw.charAt(i) != '\n') {
                        i++;
                    }
                    out.append('\n');
                    continue;
                }
                if (c == '/' && next == '*') {
                    i += 2;
                    while (i + 1 < raw.length() && !(raw.charAt(i) == '*' && raw.charAt(i + 1) == '/')) {
                        i++;
                    }
                    i++;
                    out.append(' ');
                    continue;
                }
                if (c == ';') {
                    semiCount++;
                    lastSemiIndex = out.length();
                    out.append(c);
                    continue;
                }
            }

            if (c == '\'' && !inDouble && !inBacktick) {
                if (inSingle && next == '\'') {
                    out.append(c).append(next);
                    i++;
                    continue;
                }
                inSingle = !inSingle;
            } else if (c == '"' && !inSingle && !inBacktick) {
                inDouble = !inDouble;
            } else if (c == '`' && !inSingle && !inDouble) {
                inBacktick = !inBacktick;
            }
            out.append(c);
        }

        if (semiCount > 1) {
            throw unsupported("Multiple SQL statements are not allowed");
        }
        String result = out.toString().trim();
        if (semiCount == 1) {
            if (!result.endsWith(";")) {
                throw unsupported("Multiple SQL statements are not allowed");
            }
            result = result.substring(0, result.length() - 1).trim();
        }
        return result;
    }

    private static String firstLine(String msg) {
        if (msg == null) {
            return "syntax error";
        }
        int nl = msg.indexOf('\n');
        return nl > 0 ? msg.substring(0, nl).trim() : msg.trim();
    }

    private static BdpException unsupported(String message) {
        return new BdpException("UNSUPPORTED_SQL", message, 400);
    }

    private static final class WhereAnalysis {
        final List<String> exactRowkeys = new ArrayList<>();
        boolean exactRowkeysSet = false;
        String rowPrefix = null;
        String startRow = null;
        boolean startInclusive = true;
        String stopRow = null;
        boolean stopInclusive = true;
        final List<FilterNode> residualFilters = new ArrayList<>();
        final Set<ColRef> filterColumns = new LinkedHashSet<>();

        void intersectExactRowkeys(List<String> incoming) {
            if (!exactRowkeysSet) {
                exactRowkeysSet = true;
                LinkedHashSet<String> dedup = new LinkedHashSet<>(incoming);
                exactRowkeys.addAll(dedup);
            } else {
                Set<String> keep = new HashSet<>(incoming);
                exactRowkeys.removeIf(k -> !keep.contains(k));
                // Keep exactRowkeysSet=true; if empty, executor returns 0 rows safely!
            }
        }

        void narrowStart(String candidate, boolean inclusive) {
            if (startRow == null) {
                startRow = candidate;
                startInclusive = inclusive;
                return;
            }
            int cmp = candidate.compareTo(startRow);
            if (cmp > 0 || (cmp == 0 && !inclusive)) {
                startRow = candidate;
                startInclusive = inclusive;
            }
        }

        void narrowStop(String candidate, boolean inclusive) {
            if (stopRow == null) {
                stopRow = candidate;
                stopInclusive = inclusive;
                return;
            }
            int cmp = candidate.compareTo(stopRow);
            if (cmp < 0 || (cmp == 0 && !inclusive)) {
                stopRow = candidate;
                stopInclusive = inclusive;
            }
        }

        FilterNode buildResidualFilter() {
            if (residualFilters.isEmpty()) {
                return null;
            }
            if (residualFilters.size() == 1) {
                return residualFilters.get(0);
            }
            return new FilterNode.And(new ArrayList<>(residualFilters));
        }
    }
}
