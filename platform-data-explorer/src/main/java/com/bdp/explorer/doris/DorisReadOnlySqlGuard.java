package com.bdp.explorer.doris;

import com.bdp.common.exception.BdpException;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Lexer-aware read-only SQL firewall for Data Explorer Doris SQL execution.
 * <p>
 * Strips SQL comments ({@code --}, {@code #}, {@code /* ... *&#47;} — rejecting MySQL conditional
 * execution comments {@code /*! ... *&#47;} and session-mutating hints {@code /*+ ... SET_VAR ... *&#47;})
 * and string/identifier literals before checking:
 * <ul>
 *   <li>Single statement only (no internal {@code ;}) and balanced parentheses.</li>
 *   <li>Top-level keyword strictly in {@code SELECT}, {@code WITH}, {@code SHOW}, {@code DESCRIBE},
 *       {@code DESC}, {@code EXPLAIN}.</li>
 *   <li>{@code WITH} CTEs must resolve at parenthesis depth 0 to a {@code SELECT} body (never {@code WITH ... INSERT/DELETE}).</li>
 *   <li>{@code EXPLAIN} must explain a {@code SELECT}/{@code WITH} query and forbids {@code EXPLAIN ANALYZE}.</li>
 *   <li>Scalar functions {@code REPLACE(...)} and {@code TRUNCATE(...)} are permitted only when immediately followed by {@code (}.</li>
 *   <li>{@code SHOW} permits operational metadata inspection ({@code SHOW CREATE TABLE}, {@code SHOW PARTITIONS},
 *       {@code SHOW FRONTENDS}, {@code SHOW BACKENDS}, {@code SHOW LOAD}, etc.) while blocking grant/credential-bearing
 *       forms ({@code SHOW GRANTS}, {@code SHOW CREATE USER}, {@code SHOW CREATE CATALOG}, {@code SHOW REPOSITORIES}, etc.).</li>
 * </ul>
 */
public final class DorisReadOnlySqlGuard {

    private static final int MAX_SQL_LENGTH = 32_768;
    private static final Pattern SAFE_IDENTIFIER = Pattern.compile("^[A-Za-z0-9_$\\-]{1,128}$");

    private static final Set<String> ALLOWED_LEADING = Set.of(
            "SELECT", "WITH", "SHOW", "DESCRIBE", "DESC", "EXPLAIN"
    );

    /**
     * Statement/DML/DDL/admin keywords forbidden inside {@code SELECT / WITH / EXPLAIN / DESCRIBE} skeletons.
     * Note: {@code REPLACE} and {@code TRUNCATE} are checked separately with {@code (} lookahead so built-in
     * scalar functions {@code REPLACE(str, a, b)} and {@code TRUNCATE(num, scale)} remain usable.
     */
    private static final Set<String> FORBIDDEN_QUERY_KEYWORDS = Set.of(
            "INSERT", "UPDATE", "DELETE", "MERGE", "UPSERT",
            "CREATE", "ALTER", "DROP", "RENAME",
            "GRANT", "REVOKE", "SET", "USE", "ADMIN", "KILL",
            "LOAD", "EXPORT", "OUTFILE", "DUMPFILE", "BACKUP", "RESTORE",
            "CALL", "EXECUTE", "PREPARE", "DEALLOCATE", "INSTALL", "UNINSTALL",
            "LOCK", "UNLOCK", "COMMIT", "ROLLBACK"
    );

    private static final Set<String> FUNCTION_ONLY_KEYWORDS = Set.of(
            "REPLACE", "TRUNCATE"
    );

    private static final Pattern FORBIDDEN_CLAUSES = Pattern.compile(
            "\\b(?:INTO\\s+OUTFILE|INTO\\s+DUMPFILE|FOR\\s+UPDATE|LOCK\\s+IN\\s+SHARE\\s+MODE)\\b",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern FORBIDDEN_SHOW_PATTERNS = Pattern.compile(
            "^SHOW\\s+(?:ALL\\s+)?GRANTS\\b"
                    + "|^SHOW\\s+ROLES\\b"
                    + "|^SHOW\\s+PROPERTY\\b"
                    + "|^SHOW\\s+REPOSITORIES\\b"
                    + "|^SHOW\\s+STORAGE\\s+VAULTS?\\b"
                    + "|^SHOW\\s+CREATE\\s+(?:USER|ROLE|CATALOG|REPOSITORY|STORAGE\\s+VAULT|ROUTINE\\s+LOAD)\\b",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern FORBIDDEN_HINT_CONTENT = Pattern.compile(
            "\\bSET_VAR\\b",
            Pattern.CASE_INSENSITIVE
    );

    private enum TokenKind {
        WORD, LPAREN, RPAREN, COMMA, OTHER
    }

    private record SqlToken(TokenKind kind, String upperText, int depth) {
    }

    public record ValidatedDorisSql(String executableSql, String statementType) {
    }

    private DorisReadOnlySqlGuard() {
    }

    public static String requireSafeIdentifier(String raw, String label) {
        if (raw == null || raw.isBlank() || !SAFE_IDENTIFIER.matcher(raw.trim()).matches()) {
            throw new BdpException("INVALID_IDENTIFIER", "Invalid Doris " + label + " identifier", 400);
        }
        return raw.trim();
    }

    public static String backtickQuote(String safeIdentifier) {
        return "`" + safeIdentifier.replace("`", "``") + "`";
    }

    public static ValidatedDorisSql validate(String rawSql) {
        if (rawSql == null || rawSql.isBlank()) {
            throw new BdpException("UNSUPPORTED_SQL", "SQL query must not be empty", 400);
        }
        if (rawSql.length() > MAX_SQL_LENGTH) {
            throw new BdpException("UNSUPPORTED_SQL", "SQL query exceeds maximum length of 32 KB", 400);
        }

        String trimmedExec = stripTrailingSemicolons(rawSql);
        if (trimmedExec.isBlank()) {
            throw new BdpException("UNSUPPORTED_SQL", "SQL query must not be empty", 400);
        }

        String skeleton = stripCommentsAndLiterals(trimmedExec).trim();
        if (skeleton.isEmpty()) {
            throw new BdpException("UNSUPPORTED_SQL", "SQL query contains no executable statement", 400);
        }
        if (skeleton.indexOf(';') >= 0) {
            throw new BdpException("UNSUPPORTED_SQL", "Multi-statement SQL queries are forbidden in read-only mode", 400);
        }
        if (FORBIDDEN_CLAUSES.matcher(skeleton).find()) {
            throw new BdpException("UNSUPPORTED_SQL", "Forbidden locking or file-export clause in read-only Doris Explorer", 400);
        }

        List<SqlToken> tokens = tokenize(skeleton);
        SqlToken firstWord = null;
        for (SqlToken t : tokens) {
            if (t.kind() == TokenKind.WORD) {
                firstWord = t;
                break;
            }
        }
        if (firstWord == null || firstWord.depth() != 0) {
            throw new BdpException(
                    "UNSUPPORTED_SQL",
                    "Only read-only queries (SELECT, WITH, SHOW, DESCRIBE, EXPLAIN) are permitted",
                    400
            );
        }

        String lead = firstWord.upperText();
        if (!ALLOWED_LEADING.contains(lead)) {
            throw new BdpException(
                    "UNSUPPORTED_SQL",
                    "Only read-only queries (SELECT, WITH, SHOW, DESCRIBE, EXPLAIN) are permitted",
                    400
            );
        }

        switch (lead) {
            case "SHOW" -> validateShow(skeleton, tokens);
            case "SELECT" -> validateQueryTokens(tokens);
            case "WITH" -> {
                validateWithTopLevelSelect(tokens);
                validateQueryTokens(tokens);
            }
            case "EXPLAIN" -> {
                validateExplain(tokens);
                validateQueryTokens(tokens);
            }
            case "DESCRIBE", "DESC" -> validateQueryTokens(tokens);
            default -> throw new BdpException("UNSUPPORTED_SQL", "Unsupported statement type: " + lead, 400);
        }

        String normalizedType = "DESC".equals(lead) ? "DESCRIBE" : lead;
        return new ValidatedDorisSql(trimmedExec, normalizedType);
    }

    private static void validateShow(String skeleton, List<SqlToken> tokens) {
        String normalizedSpaces = skeleton.replaceAll("\\s+", " ").trim();
        if (FORBIDDEN_SHOW_PATTERNS.matcher(normalizedSpaces).find()) {
            throw new BdpException(
                    "UNSUPPORTED_SQL",
                    "Grant, role, and credential-bearing SHOW statements are forbidden in Data Explorer",
                    400
            );
        }
        for (SqlToken t : tokens) {
            if (t.kind() == TokenKind.WORD) {
                String w = t.upperText();
                if ("OUTFILE".equals(w) || "DUMPFILE".equals(w) || "INTO".equals(w)
                        || "INSERT".equals(w) || "UPDATE".equals(w) || "DELETE".equals(w)
                        || "DROP".equals(w) || "TRUNCATE".equals(w) || "GRANT".equals(w)
                        || "REVOKE".equals(w) || "SET".equals(w) || "KILL".equals(w) || "ADMIN".equals(w)) {
                    throw new BdpException(
                            "UNSUPPORTED_SQL",
                            "Forbidden keyword '" + w + "' in SHOW statement",
                            400
                    );
                }
            }
        }
    }

    private static void validateQueryTokens(List<SqlToken> tokens) {
        for (int i = 0; i < tokens.size(); i++) {
            SqlToken t = tokens.get(i);
            if (t.kind() != TokenKind.WORD) {
                continue;
            }
            String w = t.upperText();
            if (FORBIDDEN_QUERY_KEYWORDS.contains(w)) {
                throw new BdpException(
                        "UNSUPPORTED_SQL",
                        "Mutating or administrative keyword '" + w + "' is forbidden in read-only Doris Explorer",
                        400
                );
            }
            if (FUNCTION_ONLY_KEYWORDS.contains(w)) {
                boolean followedByParen = (i + 1 < tokens.size()) && tokens.get(i + 1).kind() == TokenKind.LPAREN;
                if (!followedByParen) {
                    throw new BdpException(
                            "UNSUPPORTED_SQL",
                            "Mutating keyword '" + w + "' is forbidden in read-only Doris Explorer",
                            400
                    );
                }
            }
        }
    }

    /**
     * Ensures {@code WITH cte AS (...) SELECT ...} actually resolves to {@code SELECT} at parenthesis depth 0
     * after the CTE definitions (blocking {@code WITH cte AS (SELECT 1) INSERT/DELETE/...}).
     */
    private static void validateWithTopLevelSelect(List<SqlToken> tokens) {
        boolean seenCteAsBody = false;
        boolean expectingNextCteAfterComma = false;
        boolean foundTopLevelSelect = false;

        for (int i = 0; i < tokens.size(); i++) {
            SqlToken t = tokens.get(i);
            if (t.depth() != 0) {
                continue;
            }
            if (t.kind() == TokenKind.RPAREN) {
                // Closing ')' of either optional column list `cte(c1)` or CTE body `AS (...)`.
                // Look backwards for `AS (` vs `cte (`: if preceded by AS before matching '(', it closed a CTE body.
                seenCteAsBody = true;
                expectingNextCteAfterComma = false;
                continue;
            }
            if (t.kind() == TokenKind.COMMA && seenCteAsBody) {
                expectingNextCteAfterComma = true;
                continue;
            }
            if (t.kind() == TokenKind.WORD && "SELECT".equals(t.upperText())) {
                if (seenCteAsBody && !expectingNextCteAfterComma) {
                    foundTopLevelSelect = true;
                    break;
                }
            }
        }
        if (!foundTopLevelSelect) {
            throw new BdpException("UNSUPPORTED_SQL", "WITH CTE query must terminate in a top-level SELECT", 400);
        }
    }

    /**
     * Ensures {@code EXPLAIN} explains a read-only {@code SELECT} / {@code WITH ... SELECT} query
     * and forbids {@code EXPLAIN ANALYZE} (which executes the plan on Doris BE nodes).
     */
    private static void validateExplain(List<SqlToken> tokens) {
        boolean hasSelect = false;
        for (int i = 1; i < tokens.size(); i++) {
            SqlToken t = tokens.get(i);
            if (t.kind() != TokenKind.WORD) {
                continue;
            }
            if (t.depth() == 0 && "ANALYZE".equals(t.upperText()) && !hasSelect) {
                throw new BdpException(
                        "UNSUPPORTED_SQL",
                        "EXPLAIN ANALYZE is forbidden in read-only Doris Explorer; use EXPLAIN SELECT instead",
                        400
                );
            }
            if ("SELECT".equals(t.upperText())) {
                hasSelect = true;
            }
        }
        if (!hasSelect) {
            throw new BdpException("UNSUPPORTED_SQL", "EXPLAIN must target a read-only SELECT query", 400);
        }
    }

    private static List<SqlToken> tokenize(String skeleton) {
        List<SqlToken> tokens = new ArrayList<>();
        int n = skeleton.length();
        int i = 0;
        int depth = 0;
        while (i < n) {
            char c = skeleton.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if (c == '(') {
                tokens.add(new SqlToken(TokenKind.LPAREN, "(", depth));
                depth++;
                i++;
                continue;
            }
            if (c == ')') {
                depth--;
                if (depth < 0) {
                    throw new BdpException("UNSUPPORTED_SQL", "Unbalanced parentheses in SQL query", 400);
                }
                tokens.add(new SqlToken(TokenKind.RPAREN, ")", depth));
                i++;
                continue;
            }
            if (c == ',') {
                tokens.add(new SqlToken(TokenKind.COMMA, ",", depth));
                i++;
                continue;
            }
            if (Character.isLetterOrDigit(c) || c == '_' || c == '$') {
                int start = i;
                i++;
                while (i < n) {
                    char ch = skeleton.charAt(i);
                    if (Character.isLetterOrDigit(ch) || ch == '_' || ch == '$') {
                        i++;
                    } else {
                        break;
                    }
                }
                String word = skeleton.substring(start, i).toUpperCase(Locale.ROOT);
                tokens.add(new SqlToken(TokenKind.WORD, word, depth));
                continue;
            }
            tokens.add(new SqlToken(TokenKind.OTHER, String.valueOf(c), depth));
            i++;
        }
        if (depth != 0) {
            throw new BdpException("UNSUPPORTED_SQL", "Unbalanced parentheses in SQL query", 400);
        }
        return tokens;
    }

    private static String stripTrailingSemicolons(String sql) {
        int end = sql.length();
        while (end > 0) {
            char c = sql.charAt(end - 1);
            if (Character.isWhitespace(c) || c == ';') {
                end--;
            } else {
                break;
            }
        }
        return sql.substring(0, end).trim();
    }

    /**
     * Replaces string literals ({@code '...'}, {@code "..."}), quoted identifiers ({@code `...`}),
     * and comments ({@code --}, {@code #}, {@code /* ... *&#47;}) so keyword scanning sees only real SQL
     * syntax tokens, while rejecting MySQL conditional execution comments ({@code /*!}), session-mutating
     * {@code SET_VAR} optimizer hints, and unclosed quotes/comments.
     */
    static String stripCommentsAndLiterals(String sql) {
        StringBuilder out = new StringBuilder(sql.length());
        int n = sql.length();
        int i = 0;
        while (i < n) {
            char c = sql.charAt(i);
            char next = (i + 1 < n) ? sql.charAt(i + 1) : '\0';

            // Line comment: --
            if (c == '-' && next == '-') {
                i += 2;
                while (i < n && sql.charAt(i) != '\n' && sql.charAt(i) != '\r') {
                    i++;
                }
                out.append(' ');
                continue;
            }
            // Line comment: #
            if (c == '#') {
                i++;
                while (i < n && sql.charAt(i) != '\n' && sql.charAt(i) != '\r') {
                    i++;
                }
                out.append(' ');
                continue;
            }
            // Block comment: /* ... */
            if (c == '/' && next == '*') {
                if (i + 2 < n && sql.charAt(i + 2) == '!') {
                    throw new BdpException("UNSUPPORTED_SQL", "MySQL conditional execution comments (/*! ... */) are forbidden", 400);
                }
                boolean optimizerHint = (i + 2 < n && sql.charAt(i + 2) == '+');
                int commentBodyStart = i + 2;
                i += 2;
                int commentBodyEnd = -1;
                while (i + 1 < n) {
                    if (sql.charAt(i) == '*' && sql.charAt(i + 1) == '/') {
                        commentBodyEnd = i;
                        i += 2;
                        break;
                    }
                    i++;
                }
                if (commentBodyEnd < 0) {
                    throw new BdpException("UNSUPPORTED_SQL", "Unclosed block comment in SQL query", 400);
                }
                if (optimizerHint) {
                    String hintContent = sql.substring(commentBodyStart, commentBodyEnd);
                    if (FORBIDDEN_HINT_CONTENT.matcher(hintContent).find()) {
                        throw new BdpException("UNSUPPORTED_SQL", "SET_VAR optimizer hints are forbidden in read-only Doris Explorer", 400);
                    }
                }
                out.append(' ');
                continue;
            }
            // Quoted string or backtick identifier
            if (c == '\'' || c == '"' || c == '`') {
                char quote = c;
                i++;
                boolean closed = false;
                while (i < n) {
                    char ch = sql.charAt(i);
                    if (ch == '\\' && quote != '`') {
                        i += 2;
                        continue;
                    }
                    if (ch == quote) {
                        if (i + 1 < n && sql.charAt(i + 1) == quote) {
                            i += 2;
                            continue;
                        }
                        i++;
                        closed = true;
                        break;
                    }
                    i++;
                }
                if (!closed) {
                    throw new BdpException("UNSUPPORTED_SQL", "Unclosed string literal or quoted identifier in SQL", 400);
                }
                out.append(quote == '`' ? " __IDENT__ " : " __STR__ ");
                continue;
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }
}
