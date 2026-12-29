package com.bdp.offline.lineage;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 僅供靜態分析的詞法層。切句、方言改寫與降級共用同一份不含敏感字串的詞元。 */
final class SqlTokens {
    private static final Pattern HINT = Pattern.compile("(?i)^@(inputs?|outputs?)\\s*:?\\s+(.+)$");
    private static final int MAX_STATEMENTS = 256;
    private static final int MAX_DEPTH = 64;
    static final String PLACEHOLDER = "__bdp_parameter__";

    record Hint(boolean input, String name) {}

    final List<List<String>> statements = new ArrayList<>();
    final List<Hint> hints = new ArrayList<>();
    final Set<String> warnings = new LinkedHashSet<>();
    private final String text;
    private final boolean script;
    private int cursor;

    SqlTokens(String text, boolean script) {
        this.text = text;
        this.script = script;
        scan();
    }

    private boolean starts(String token) { return text.startsWith(token, cursor); }

    private void scan() {
        List<String> tokens = new ArrayList<>();
        int depth = 0;
        while (cursor < text.length()) {
            char c = text.charAt(cursor);
            if (Character.isWhitespace(c)) {
                cursor++;
            } else if (c == '#' || (!script && starts("--"))) {
                comment(c == '#' ? 1 : 2, false);
            } else if (!script && starts("/*")) {
                comment(2, true);
            } else if (c == '\'' || c == '"' || c == '`') {
                String value = quoted(c);
                if (!script) tokens.add(c == '\'' ? "'x'" : value);
            } else if (script) {
                // 非 SQL 只採顯式註解，不能把字串或動態組裝的程式當成宣告。
                cursor++;
            } else if (c == ';') {
                if (!tokens.isEmpty()) statements.add(tokens);
                tokens = new ArrayList<>();
                if (statements.size() >= MAX_STATEMENTS && !text.substring(cursor + 1).isBlank()) {
                    throw new IllegalArgumentException("超出血緣分析語句上限");
                }
                cursor++;
            } else if (word(c)) {
                tokens.add(readWord());
            } else {
                if (c == '(' && ++depth > MAX_DEPTH) throw new IllegalArgumentException("血緣分析巢狀過深");
                if (c == ')' && --depth < 0) warnings.add("括號不平衡");
                int width = starts("<=") || starts(">=") || starts("<>") || starts("!=")
                        || starts("||") || starts("::") || starts("&&") ? 2 : 1;
                tokens.add(text.substring(cursor, cursor + width));
                cursor += width;
            }
        }
        if (depth != 0) warnings.add("括號不平衡");
        if (!tokens.isEmpty()) statements.add(tokens);
    }

    private void comment(int width, boolean block) {
        cursor += width;
        int end = block ? text.indexOf("*/", cursor) : text.indexOf('\n', cursor);
        if (end < 0) {
            if (block) warnings.add("未結束的區塊註解");
            end = text.length();
        }
        String content = text.substring(cursor, end).strip();
        if (block && content.startsWith("!")) warnings.add("條件執行註解需人工確認");
        Matcher matcher = HINT.matcher(content);
        if (matcher.matches()) {
            for (String name : matcher.group(2).split(",")) {
                hints.add(new Hint(matcher.group(1).toLowerCase(Locale.ROOT).startsWith("in"), name.strip()));
            }
        } else if (content.startsWith("@input") || content.startsWith("@output")) {
            warnings.add("血緣提示格式錯誤");
        }
        cursor = end + (block ? 2 : 1);
    }

    private String quoted(char c) {
        String single = String.valueOf(c);
        String delimiter = script && starts(single.repeat(3)) ? single.repeat(3) : single;
        int begin = cursor;
        cursor += delimiter.length();
        while (cursor < text.length()) {
            if (starts("\\")) {
                cursor += 2;
            } else if (starts(delimiter)) {
                cursor += delimiter.length();
                if (script || !starts(delimiter)) return text.substring(begin, cursor);
                cursor += delimiter.length();
            } else {
                cursor++;
            }
        }
        warnings.add("未結束的引號");
        return "'x'";
    }

    private static boolean word(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    private String readWord() {
        // 字串與註解已獨立處理。以識別符代替變數使運算式與表前綴皆可建樹；
        // 若變數最終落在表座標，分析層須拒絕以虛構表名自動掛邊。
        StringBuilder value = new StringBuilder();
        while (cursor < text.length() && word(text.charAt(cursor))) {
            if (starts("${")) {
                int end = text.indexOf('}', cursor + 2);
                if (end < 0) {
                    warnings.add("模板未閉合");
                    cursor = text.length();
                } else {
                    cursor = end + 1;
                }
                value.append(PLACEHOLDER);
            } else {
                value.append(text.charAt(cursor++));
            }
        }
        return value.toString();
    }

    static boolean at(List<String> tokens, int i, String keyword) {
        return i < tokens.size() && keyword.equalsIgnoreCase(tokens.get(i));
    }

    /** 找出括號結束後的第一個位置；括號不匹配時保留原語句交給降級。 */
    static int afterGroup(List<String> tokens, int open) {
        int depth = 0;
        for (int i = open; i < tokens.size(); i++) {
            if (at(tokens, i, "(")) depth++;
            if (at(tokens, i, ")") && --depth == 0) return i + 1;
        }
        return open;
    }

    /** 只改寫已識別的語法片段，不改寫字串、引號識別符或 SELECT 內同名欄位。 */
    static String normalize(List<String> tokens, String quoteMarker) {
        List<String> sql = new ArrayList<>();
        boolean inserting = false;
        for (int i = 0; i < tokens.size(); i++) {
            if (at(tokens, i, "INSERT") || (i == 0 && at(tokens, i, "REPLACE"))) {
                inserting = true;
                sql.add("INSERT");
                if (at(tokens, i + 1, "OVERWRITE") || at(tokens, i + 1, "INTO")) {
                    sql.add("INTO");
                    i++;
                    if (at(tokens, i + 1, "TABLE")) i++;
                }
            } else if (inserting && at(tokens, i, "PARTITION") && at(tokens, i + 1, "(")
                    && afterGroup(tokens, i + 1) > i + 1) {
                i = afterGroup(tokens, i + 1) - 1;
            } else if (inserting && at(tokens, i, "WITH") && at(tokens, i + 1, "LABEL") && i + 2 < tokens.size()) {
                i += 2;
            } else {
                if (at(tokens, i, "SELECT") || at(tokens, i, "VALUES")) inserting = false;
                // 4.9 會將雙寫反引號截為別名。用此腳本專屬的記號保護，讀取 AST 後再還原。
                String token = tokens.get(i);
                sql.add(token.startsWith("`") ? token.replace("``", quoteMarker) : token);
            }
        }
        return String.join(" ", sql);
    }
}
