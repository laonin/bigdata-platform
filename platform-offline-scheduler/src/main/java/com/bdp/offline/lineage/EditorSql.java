package com.bdp.offline.lineage;

import com.bdp.common.exception.BdpException;
import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.relational.*;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.parser.feature.FeatureConfiguration;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.delete.Delete;
import net.sf.jsqlparser.statement.insert.Insert;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.SetOperationList;
import net.sf.jsqlparser.statement.select.Values;
import net.sf.jsqlparser.statement.update.Update;
import net.sf.jsqlparser.util.validation.Validation;
import net.sf.jsqlparser.util.validation.feature.DatabaseType;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** 只驗證原文。血緣分析的方言改寫、參數替換與詞法降級均不能作為執行許可。 */
public final class EditorSql {
    private static final Pattern AMBIGUOUS = Pattern.compile(
            "[\\x00\\\\\"#]|\\$\\{|\\{\\{|/\\*|--(?![ \\t\\r\\n])|\\r(?!\\n)");
    private static final Set<String> FORBIDDEN = Set.of(
            "OUTFILE", "DUMPFILE", "PROCEDURE", "TRANSFORM", "OVERWRITE", "RETURNING",
            "OUTPUT", "LOCK", "FOR", "NEXTVAL", "DIRECTORY", "EXPORT", "LOAD",
            "CALL", "EXECUTE", "PREPARE", "MERGE", "DROP", "ALTER", "TRUNCATE", "CREATE",
            "?", "@", ":", "{", "}");
    private static final Set<String> WRITES = Set.of("INSERT", "UPDATE", "DELETE");
    // 一般解析器會把外部表函式和自訂函式當作普通呼叫，無法判定副作用。
    private static final Set<String> BEFORE_GROUP = Set.of(
            "SELECT", "FROM", "AS", "JOIN", "ON", "USING", "IN", "EXISTS", "WHERE", "HAVING", "VALUES",
            "AND", "OR", "NOT", "DISTINCT", "BY", "OVER", "WHEN", "THEN", "ELSE", "CASE", "UNION", "ALL",
            "COUNT", "SUM", "MIN", "MAX", "AVG", "ROUND", "ABS", "FLOOR", "CEIL", "CEILING", "MOD",
            "ROW_NUMBER", "RANK", "DENSE_RANK", "LAG", "LEAD", "FIRST_VALUE", "LAST_VALUE",
            "IF", "IFNULL", "NULLIF", "COALESCE", "CAST", "DECIMAL", "VARCHAR", "CHAR",
            "DATE", "YEAR", "MONTH", "DAY", "HOUR", "DATE_FORMAT", "DATEDIFF", "DATE_ADD", "DATE_SUB",
            "NOW", "CURRENT_TIMESTAMP", "CURRENT_DATE", "CONCAT", "CONCAT_WS", "LENGTH", "TRIM",
            "LOWER", "UPPER", "SUBSTR", "SUBSTRING", "REPLACE", "LEFT", "RIGHT");
    private static final Set<String> CONSTANTS = Set.of("TRUE", "FALSE", "NULL", "CURRENT_DATE",
            "CURRENT_TIME", "CURRENT_TIMESTAMP", "CURRENT_USER", "LOCALTIME", "LOCALTIMESTAMP",
            "UTC_DATE", "UTC_TIME", "UTC_TIMESTAMP", "SYSDATE");

    private EditorSql() {}

    public static void validate(String script, boolean confirmWrite) {
        if (script == null || script.isBlank() || script.length() > 262_144 || AMBIGUOUS.matcher(script).find())
            throw invalid();
        boolean write;
        try {
            write = inspect(script);
        } catch (BdpException invalid) {
            throw invalid;
        } catch (JSQLParserException | RuntimeException | StackOverflowError rejected) {
            // 解析器診斷可能含原始 SQL、識別符和常量。
            throw invalid();
        }
        if (write && !confirmWrite)
            throw new BdpException("WRITE_CONFIRMATION_REQUIRED", "寫入試跑需要明確確認", 400);
    }

    public record TargetCheck(boolean write,String otherDatabase,boolean mysqlCast,String targetDatabase) {}

    /** Inspect real table nodes, never string contents, aliases or column qualifiers. */
    public static TargetCheck review(String script,String engine,String database) {
        validate(script,true); // Syntax only. Submission must still verify the user's write acknowledgement.
        try {
            var tokens=new SqlTokens(script,false).statements.get(0);
            boolean mysqlCast=false;
            if ("MYSQL_SQL".equals(engine)) {
                for (int i=0;i<tokens.size();i++) {
                    if (!SqlTokens.at(tokens,i,"CAST") || !SqlTokens.at(tokens,i+1,"(")) continue;
                    int end=SqlTokens.afterGroup(tokens,i+1);
                    if (end>=3 && SqlTokens.at(tokens,end-3,"AS") && SqlTokens.at(tokens,end-2,"BIGINT"))
                        mysqlCast=true;
                }
            }
            var tables=new net.sf.jsqlparser.util.TablesNamesFinder(){
                String other;
                final Set<String> referenced=new java.util.HashSet<>();
                @Override public void visit(net.sf.jsqlparser.schema.Table table) {
                    String schema=table.getSchemaName();
                    // A mixed qualified/unqualified query can span databases. Never pick its first table.
                    referenced.add(schema==null?database:TableId.unquote(schema));
                    if(schema!=null && other==null && !database.equalsIgnoreCase(TableId.unquote(schema)))
                        other=TableId.unquote(schema);
                }
            };
            tables.getTables(CCJSqlParserUtil.parse(script,p->p.withTimeOut(1000)));
            return new TargetCheck(WRITES.contains(tokens.get(0).toUpperCase(Locale.ROOT)),tables.other,mysqlCast,
                    tables.referenced.size()==1?tables.referenced.iterator().next():null);
        }catch(JSQLParserException|RuntimeException|StackOverflowError error){
            throw invalid();
        }
    }

    private static boolean inspect(String script) throws JSQLParserException {
        SqlTokens lexed = new SqlTokens(script, false);
        if (lexed.statements.size() != 1 || !lexed.warnings.isEmpty()) throw invalid();
        List<String> tokens = lexed.statements.get(0);
        boolean insert = SqlTokens.at(tokens, 0, "INSERT") && SqlTokens.at(tokens, 1, "INTO");
        for (int i = 0; i < tokens.size(); i++) {
            String token = tokens.get(i).toUpperCase(Locale.ROOT);
            if (FORBIDDEN.contains(TableId.unquote(token)) || token.contains("$")
                    || token.equals("INTO") && !(insert && i == 1)
                    || i > 0 && WRITES.contains(token)) throw invalid();
            if (SqlTokens.at(tokens, i + 1, "(")
                    && (Character.isJavaIdentifierStart(token.charAt(0)) || token.startsWith("`"))) {
                boolean insertColumns = insert && (i == 2 || i == 4 && SqlTokens.at(tokens, 3, "."));
                if (!insertColumns && (!BEFORE_GROUP.contains(token) || i > 0 && SqlTokens.at(tokens, i - 1, ".")))
                    throw invalid();
            }
        }

        var statement = CCJSqlParserUtil.parse(script, p -> p.withTimeOut(1000));
        // 四種來源只開放可通過 MySQL 方言檢查的共同子集，仍由 Worker 複驗實際引擎。
        var dialect = Validation.createValidationContext(new FeatureConfiguration(), List.of(DatabaseType.MYSQL));
        if (!Validation.validate(statement, dialect).isEmpty()) throw invalid();
        if ((statement instanceof PlainSelect || statement instanceof SetOperationList)
                && (SqlTokens.at(tokens, 0, "SELECT") || SqlTokens.at(tokens, 0, "WITH"))) return false;
        if (insert && statement instanceof Insert in && in.getTable() != null
                && (in.getSelect() instanceof PlainSelect || in.getSelect() instanceof SetOperationList
                    || in.getSelect() instanceof Values)) return true;
        if (statement instanceof Update update && SqlTokens.at(tokens, 0, "UPDATE")
                && empty(update.getStartJoins()) && empty(update.getJoins()) && update.getFromItem() == null)
            return filteredWrite(update.getWhere());
        if (statement instanceof Delete delete && SqlTokens.at(tokens, 0, "DELETE")
                && SqlTokens.at(tokens, 1, "FROM") && empty(delete.getTables()) && empty(delete.getJoins())
                && empty(delete.getUsingList())) return filteredWrite(delete.getWhere());
        throw invalid();
    }

    private static boolean empty(List<?> values) {
        return values == null || values.isEmpty();
    }

    private static boolean filteredWrite(Expression where) {
        if (!filtered(where))
            throw new BdpException("WRITE_FILTER_REQUIRED", "更新與刪除須以欄位和常量明確篩選", 400);
        return true;
    }

    // 僅接受外層 WHERE 中欄位與字面量的比較及其合取，拒絕常量真值、自比較與子查詢。
    private static boolean filtered(Expression where) {
        if (where instanceof Parenthesis group) return filtered(group.getExpression());
        if (where instanceof AndExpression and)
            return filtered(and.getLeftExpression()) && filtered(and.getRightExpression());
        if (!(where instanceof EqualsTo || where instanceof GreaterThan || where instanceof GreaterThanEquals
                || where instanceof MinorThan || where instanceof MinorThanEquals)) return false;
        var comparison = (BinaryExpression) where;
        return column(comparison.getLeftExpression()) && literal(comparison.getRightExpression())
                || column(comparison.getRightExpression()) && literal(comparison.getLeftExpression());
    }

    private static boolean column(Expression expression) {
        return expression instanceof Column column
                && !CONSTANTS.contains(column.getColumnName().toUpperCase(Locale.ROOT));
    }

    private static boolean literal(Expression expression) {
        return expression instanceof LongValue || expression instanceof DoubleValue || expression instanceof StringValue;
    }

    private static BdpException invalid() {
        return new BdpException("INVALID_EDITOR_SQL", "僅支援單句靜態 SQL，更新與刪除須有明確篩選條件", 400);
    }
}
