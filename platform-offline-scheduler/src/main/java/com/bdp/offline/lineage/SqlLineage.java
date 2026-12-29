package com.bdp.offline.lineage;

import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.UseStatement;
import net.sf.jsqlparser.statement.create.table.CreateTable;
import net.sf.jsqlparser.statement.drop.Drop;
import net.sf.jsqlparser.statement.insert.Insert;
import net.sf.jsqlparser.statement.merge.Merge;
import net.sf.jsqlparser.statement.select.*;
import net.sf.jsqlparser.util.TablesNamesFinder;

import java.util.*;
import java.util.regex.Pattern;

import static com.bdp.offline.lineage.SqlTokens.at;
import static com.bdp.offline.lineage.TableId.unquote;

/** 每次呼叫擁有獨立的預設庫、CTE 與暫存表狀態。解析過程不連線、不執行腳本。 */
public final class SqlLineage {
    private static final int MAX_CHARS = 262_144;
    private static final Pattern IDENTIFIER = Pattern.compile("[\\p{L}_][\\p{L}\\d_$]*|`(?:[^`]|``)+`|\"(?:[^\"]|\"\")+\"");
    private final String quoteMarker = "__bdp_quote_" + UUID.randomUUID().toString().replace("-", "");
    private final String env;
    private final String cluster;
    private String database;
    private final Set<TableId> inputs = new LinkedHashSet<>();
    private final Set<TableId> outputs = new LinkedHashSet<>();
    private final Set<TableId> internal = new LinkedHashSet<>();
    private final Set<TableId> temporary = new HashSet<>();
    private final Set<String> warnings = new LinkedHashSet<>();

    private SqlLineage(String env, String cluster, String database) {
        this.env = env;
        this.cluster = cluster;
        this.database = database;
    }

    /** internal 記錄腳本內部流轉的表。持久表若未被刪除，仍是可供下游讀取的產出。 */
    public record Result(Set<TableId> inputs, Set<TableId> outputs, Set<TableId> internal,
                         String confidence, List<String> warnings) {}

    /**
     * 解析資料表層級血緣。任何降級皆帶警告，呼叫端不得把未知結果當成無依賴。
     * @param type 任務類型，Python 及 Shell 僅讀取明確的註解宣告
     * @param script 原始腳本，內容不寫入日誌或診斷
     * @param env 由控制面驗證的環境
     * @param cluster 由資料源解析的實體叢集識別
     * @param database 未限定表名使用的預設庫，USE 只影響其後語句
     * @return 不可變的解析結果
     * @throws IllegalArgumentException 腳本過長、語句過多或巢狀層級超限
     */
    public static Result parse(String type, String script, String env, String cluster, String database) {
        if (script == null || script.length() > MAX_CHARS) throw new IllegalArgumentException("血緣分析腳本長度無效");
        boolean hintsOnly = "PYTHON".equalsIgnoreCase(type) || "SHELL".equalsIgnoreCase(type);
        return new SqlLineage(env, cluster, database).analyze(new SqlTokens(script, hintsOnly));
    }

    private Result analyze(SqlTokens lexed) {
        warnings.addAll(lexed.warnings);
        for (SqlTokens.Hint hint : lexed.hints) {
            String[] parts = hint.name().split("\\.", -1);
            if (parts.length > 2 || Arrays.stream(parts).anyMatch(s -> !identifier(s))) {
                warnings.add("血緣提示須使用表名或庫名加表名");
                continue;
            }
            TableId id = coordinate(parts.length == 2 ? parts[0] : null, parts[parts.length - 1]);
            if (id != null) (hint.input() ? inputs : outputs).add(id);
        }
        for (List<String> tokens : lexed.statements) analyzeStatement(tokens);
        if (lexed.statements.isEmpty() && lexed.hints.isEmpty()) warnings.add("無可分析語句，請補充血緣提示");
        String confidence;
        if (!warnings.isEmpty()) {
            confidence = inputs.isEmpty() && outputs.isEmpty() ? "UNKNOWN" : "LEXER_FALLBACK";
        } else {
            confidence = lexed.hints.isEmpty() ? "AST" : "HINT";
        }
        return new Result(Set.copyOf(inputs), Set.copyOf(outputs), Set.copyOf(internal),
                confidence, List.copyOf(warnings));
    }

    private void analyzeStatement(List<String> tokens) {
        var statement = new Access();
        try {
            Statement parsed = CCJSqlParserUtil.parse(SqlTokens.normalize(tokens, quoteMarker),
                    parser -> parser.withTimeOut(1000).withBackslashEscapeCharacter(true));
            if (parsed instanceof UseStatement use) {
                database = unquote(use.getName()).replace(quoteMarker, "`");
                return;
            }
            if (parsed instanceof Drop drop && "TABLE".equalsIgnoreCase(drop.getType())) {
                TableId id = coordinate(drop.getName());
                if (id == null || (!outputs.contains(id) && !temporary.contains(id))) {
                    warnings.add("刪除外部表需人工確認");
                } else {
                    outputs.remove(id);
                    temporary.remove(id);
                    internal.add(id);
                }
                return;
            }
            statement.inspect(parsed);
        } catch (JSQLParserException | UnsupportedOperationException ex) {
            // 不輸出解析器例外訊息，因為其可能包含 SQL 原文或字串常量。
            warnings.add("語句無法完整建樹，已降級詞法分析，請人工確認");
            statement = new Access();
            statement.fallback(tokens);
        }
        // 先套用本句所有讀取，最後才登記寫入，保留首句同表讀寫的歷史語義。
        for (TableId read : statement.reads) {
            if (outputs.contains(read) || temporary.contains(read)) internal.add(read);
            else inputs.add(read);
        }
        boolean temp = at(tokens, 0, "CREATE") && (at(tokens, 1, "TEMPORARY") || at(tokens, 1, "TEMP"));
        for (TableId written : statement.writes) {
            if (temp) temporary.add(written);
            if (temporary.contains(written)) internal.add(written);
            else outputs.add(written);
        }
    }

    private TableId coordinate(Table table) {
        if (table.getNameParts().size() > 2) {
            warnings.add("跨目錄表需先對應實體叢集");
            return null;
        }
        return coordinate(table.getSchemaName(), table.getName());
    }

    private TableId coordinate(String schema, String name) {
        String db = schema == null ? database : unquote(schema);
        if (db == null || db.isBlank() || name == null || name.isBlank() || env == null || env.isBlank()
                || cluster == null || cluster.isBlank()) {
            warnings.add("缺少已驗證的環境、叢集或預設庫");
            return null;
        }
        if (dynamic(db) || dynamic(name)) {
            warnings.add("動態表座標需補充人工提示");
            return null;
        }
        return new TableId(env, cluster, db.replace(quoteMarker, "`"), unquote(name).replace(quoteMarker, "`"));
    }

    private static boolean dynamic(String name) {
        return name.contains(SqlTokens.PLACEHOLDER) || name.contains("${");
    }

    private static boolean identifier(String name) {
        return IDENTIFIER.matcher(name).matches();
    }

    /** 藉由 AST 節點身分區分目標與來源，不能用表名相減，否則會錯漏跨期讀取。 */
    private final class Access extends TablesNamesFinder {
        private final Set<TableId> reads = new LinkedHashSet<>();
        private final Set<TableId> writes = new LinkedHashSet<>();
        private final Deque<Set<String>> scopes = new ArrayDeque<>();
        private final Set<Select> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        private Table target;

        void inspect(Statement statement) {
            if (statement instanceof Insert insert) target = insert.getTable();
            else if (statement instanceof CreateTable create) target = create.getTable();
            else if (statement instanceof Merge merge) target = merge.getTable();
            else if (!(statement instanceof Select)) throw new UnsupportedOperationException("不支援的語句");
            scopes.push(new HashSet<>());
            getTables(statement);
        }

        /** 由具體 Select 子類處理 WITH，防止通用訪問器再次展開同一組 CTE。 */
        @Override public void visit(Select select) {
            select.accept((SelectVisitor) this);
        }

        private void scoped(Select select, Runnable body) {
            // JSQLParser 4.9 中 JOIN 的 fromItem 與 rightItem 可能共用節點。
            // 按物件身分走訪一次，避免每層嵌套 JOIN 都將走訪次數翻倍。
            if (!seen.add(select)) return;
            scopes.push(new HashSet<>());
            try {
                body.run();
            } finally {
                scopes.pop();
            }
        }

        /** 子查詢退出時還原外層作用域，不讓同名 CTE 遮蔽其他子查詢的實體表。 */
        @Override public void visit(PlainSelect select) {
            scoped(select, () -> {
                super.visit(select);
                if (select.getQualify() != null) select.getQualify().accept(this);
                if (select.getOrderByElements() != null) {
                    select.getOrderByElements().forEach(order -> order.getExpression().accept(this));
                }
            });
        }

        /** UNION 的區域 CTE 僅對本集合的成員可見。 */
        @Override public void visit(SetOperationList select) {
            scoped(select, () -> super.visit(select));
        }

        /** 括號內的 WITH 不得洩漏到同層 JOIN。 */
        @Override public void visit(ParenthesedSelect select) {
            scoped(select, () -> super.visit(select));
        }

        /** 非遞迴 CTE 的本體可讀取同名實體表，因此在本體走訪後才登記別名。 */
        @Override public void visit(WithItem item) {
            String alias = unquote(item.getAlias().getName()).toLowerCase(Locale.ROOT);
            if (item.isRecursive()) scopes.peek().add(alias);
            item.getSelect().accept((SelectVisitor) this);
            scopes.peek().add(alias);
        }

        /** 帶庫名前綴的實體表不會被未限定的 CTE 別名遮蔽。 */
        @Override public void visit(Table table) {
            String alias = unquote(table.getName()).toLowerCase(Locale.ROOT);
            if (table != target && table.getSchemaName() == null && scopes.stream().anyMatch(s -> s.contains(alias))) {
                return;
            }
            TableId id = coordinate(table);
            if (id != null) (table == target ? writes : reads).add(id);
        }

        /** 不完整語法僅回報可定位的關係，保守排除可能的 CTE，不把降級結果當作自動確認。 */
        void fallback(List<String> tokens) {
            Set<String> ctes = new HashSet<>();
            for (int i = 0; i + 2 < tokens.size(); i++) {
                if (at(tokens, i + 1, "AS") && at(tokens, i + 2, "(")) {
                    ctes.add(unquote(tokens.get(i)).toLowerCase(Locale.ROOT));
                }
            }
            for (int i = 0; i < tokens.size(); i++) {
                boolean output = at(tokens, i, "INTO") || at(tokens, i, "OVERWRITE")
                        || (at(tokens, i, "TABLE") && at(tokens, 0, "CREATE"));
                if (!output && !at(tokens, i, "FROM") && !at(tokens, i, "JOIN") && !at(tokens, i, "USING")) continue;
                int p = i + 1;
                if (at(tokens, p, "TABLE")) p++;
                if (p >= tokens.size() || !identifier(tokens.get(p))) continue;
                String schema = null;
                if (at(tokens, p + 1, ".")) {
                    if (p + 2 >= tokens.size() || !identifier(tokens.get(p + 2)) || at(tokens, p + 3, ".")) continue;
                    schema = tokens.get(p);
                    p += 2;
                }
                String name = tokens.get(p);
                if (!output && schema == null && ctes.contains(unquote(name).toLowerCase(Locale.ROOT))) continue;
                TableId id = coordinate(schema, name);
                if (id != null) (output ? writes : reads).add(id);
            }
        }
    }
}
