import type { DorisColumnInfo, DorisDatabaseInfo, DorisTableSummary } from '../types/api';

export interface ParsedSqlStatement {
  /** 0-based index among executable statements */
  index: number;
  /** Trimmed executable SQL without trailing semicolon or leading comments */
  text: string;
  /** Start character offset of the statement content in the editor */
  startOffset: number;
  /** End character offset (inclusive of trailing semicolon if present) in the editor */
  endOffset: number;
}

export type ResolvedSqlExecutionMode =
  | 'selection'
  | 'multi_selection'
  | 'invalid_selection'
  | 'cursor'
  | 'single'
  | 'empty';

export interface ResolvedExecutableSql {
  mode: ResolvedSqlExecutionMode;
  executableSql: string;
  /** 0-based statement index when resolved from full editor */
  activeIndex: number;
  totalStatements: number;
  statementRange?: [number, number];
}

export type SqlSuggestionKind = 'COLUMN' | 'TABLE' | 'DATABASE' | 'FUNCTION' | 'KEYWORD';

export interface SqlSuggestionItem {
  label: string;
  insertText: string;
  /** Cursor delta from end of inserted text (e.g. 1 for `SUM()` to place cursor inside parens) */
  cursorBackOffset?: number;
  kind: SqlSuggestionKind;
  detail?: string;
}

export interface SqlCompletionCatalog {
  databases: DorisDatabaseInfo[];
  selectedDb: string;
  tablesByDb: Record<string, DorisTableSummary[]>;
  columnsByTable: Record<string, DorisColumnInfo[]>;
}

export interface SqlCompletionResult {
  items: SqlSuggestionItem[];
  replaceStart: number;
  replaceEnd: number;
  /** True when the identifier token being replaced opened with a backtick */
  quotedWithBacktick?: boolean;
  /** Populated when user typed `db.` for a known DB whose tables aren't cached yet */
  prefetchDb?: string;
  /** Known `db.table` pairs referenced in the active statement whose columns can be prefetched */
  referencedTables: Array<{ database: string; table: string }>;
}

const DORIS_KEYWORDS: Array<{ label: string; detail: string }> = [
  { label: 'SELECT', detail: 'Query projection' },
  { label: 'DISTINCT', detail: 'Unique rows' },
  { label: 'FROM', detail: 'Source table / view' },
  { label: 'WHERE', detail: 'Row filter' },
  { label: 'GROUP BY', detail: 'Aggregation grouping' },
  { label: 'HAVING', detail: 'Group filter' },
  { label: 'ORDER BY', detail: 'Sort order' },
  { label: 'LIMIT', detail: 'Row count cap' },
  { label: 'OFFSET', detail: 'Skip rows' },
  { label: 'WITH', detail: 'Common Table Expression (CTE)' },
  { label: 'AS', detail: 'Alias' },
  { label: 'LEFT JOIN', detail: 'Left outer join' },
  { label: 'INNER JOIN', detail: 'Inner join' },
  { label: 'RIGHT JOIN', detail: 'Right outer join' },
  { label: 'FULL OUTER JOIN', detail: 'Full outer join' },
  { label: 'CROSS JOIN', detail: 'Cartesian join' },
  { label: 'ON', detail: 'Join predicate' },
  { label: 'UNION ALL', detail: 'Combine all rows' },
  { label: 'UNION', detail: 'Combine distinct rows' },
  { label: 'CASE WHEN', detail: 'Conditional expression' },
  { label: 'THEN', detail: 'CASE branch result' },
  { label: 'ELSE', detail: 'CASE fallback' },
  { label: 'END', detail: 'Close CASE block' },
  { label: 'AND', detail: 'Boolean AND' },
  { label: 'OR', detail: 'Boolean OR' },
  { label: 'NOT', detail: 'Boolean negation' },
  { label: 'IN', detail: 'Set membership' },
  { label: 'EXISTS', detail: 'Subquery existence' },
  { label: 'BETWEEN', detail: 'Inclusive range' },
  { label: 'IS NULL', detail: 'Null check' },
  { label: 'IS NOT NULL', detail: 'Non-null check' },
  { label: 'LIKE', detail: 'Pattern match' },
  { label: 'ASC', detail: 'Ascending order' },
  { label: 'DESC', detail: 'Descending / Describe' },
  { label: 'DESCRIBE', detail: 'Inspect table columns' },
  { label: 'EXPLAIN', detail: 'View Doris query plan' },
  { label: 'EXPLAIN TREE', detail: 'View Doris tree plan' },
  { label: 'SHOW DATABASES', detail: 'List Doris databases' },
  { label: 'SHOW FULL TABLES', detail: 'List tables and views' },
  { label: 'SHOW CREATE TABLE', detail: 'Inspect table DDL' },
  { label: 'SHOW PARTITIONS FROM', detail: 'Inspect table partitions' },
  { label: 'SHOW TABLETS FROM', detail: 'Inspect Doris tablets' },
  { label: 'SHOW FRONTENDS', detail: 'Inspect Doris FE nodes' },
  { label: 'SHOW BACKENDS', detail: 'Inspect Doris BE nodes' },
  { label: 'SHOW COMPUTE NODES', detail: 'Inspect compute nodes' },
  { label: 'SHOW ROUTINE LOAD', detail: 'Inspect Routine Load jobs' },
  { label: 'SHOW ALTER TABLE COLUMN', detail: 'Inspect schema change jobs' },
  { label: 'SHOW VARIABLES', detail: 'Inspect session variables' },
  { label: 'SHOW DATA', detail: 'Inspect table storage sizes' },
  { label: "SHOW PROC '/dbs'", detail: 'Inspect Doris catalog proc' },
];

const DORIS_FUNCTIONS: Array<{ label: string; insertText: string; back?: number; detail: string }> = [
  { label: 'COUNT(*)', insertText: 'COUNT(*)', detail: 'Count rows' },
  { label: 'COUNT(DISTINCT ...)', insertText: 'COUNT(DISTINCT )', back: 1, detail: 'Exact distinct count' },
  { label: 'SUM()', insertText: 'SUM()', back: 1, detail: 'Numeric sum' },
  { label: 'AVG()', insertText: 'AVG()', back: 1, detail: 'Arithmetic mean' },
  { label: 'MIN()', insertText: 'MIN()', back: 1, detail: 'Minimum value' },
  { label: 'MAX()', insertText: 'MAX()', back: 1, detail: 'Maximum value' },
  { label: 'STDDEV_POP()', insertText: 'STDDEV_POP()', back: 1, detail: 'Population standard deviation' },
  { label: 'STDDEV_SAMP()', insertText: 'STDDEV_SAMP()', back: 1, detail: 'Sample standard deviation' },
  { label: 'PERCENTILE_APPROX()', insertText: 'PERCENTILE_APPROX(, 0.99)', back: 7, detail: 'Approximate percentile' },
  { label: 'BITMAP_UNION_COUNT()', insertText: 'BITMAP_UNION_COUNT()', back: 1, detail: 'Doris Bitmap UV count' },
  { label: 'HLL_UNION_AGG()', insertText: 'HLL_UNION_AGG()', back: 1, detail: 'Doris HLL approximate UV' },
  { label: 'GROUP_CONCAT()', insertText: 'GROUP_CONCAT()', back: 1, detail: 'Join strings in group' },
  { label: 'ROW_NUMBER() OVER ()', insertText: 'ROW_NUMBER() OVER (PARTITION BY  ORDER BY )', back: 11, detail: 'Window row number' },
  { label: 'NOW()', insertText: 'NOW()', detail: 'Current datetime' },
  { label: 'CURDATE()', insertText: 'CURDATE()', detail: 'Current date' },
  { label: 'DATE_FORMAT()', insertText: "DATE_FORMAT(, '%Y-%m-%d %H:%i:%s')", back: 22, detail: 'Format datetime' },
  { label: 'DATE_TRUNC()', insertText: "DATE_TRUNC(, 'day')", back: 8, detail: 'Truncate datetime unit' },
  { label: 'DATE_ADD()', insertText: 'DATE_ADD(, INTERVAL 1 DAY)', back: 17, detail: 'Add time interval' },
  { label: 'DATE_SUB()', insertText: 'DATE_SUB(, INTERVAL 1 DAY)', back: 17, detail: 'Subtract time interval' },
  { label: 'DATEDIFF()', insertText: 'DATEDIFF(, )', back: 3, detail: 'Difference in days' },
  { label: 'FROM_UNIXTIME()', insertText: 'FROM_UNIXTIME()', back: 1, detail: 'Epoch seconds to datetime' },
  { label: 'UNIX_TIMESTAMP()', insertText: 'UNIX_TIMESTAMP()', detail: 'Current epoch seconds' },
  { label: 'COALESCE()', insertText: 'COALESCE(, 0)', back: 4, detail: 'First non-null value' },
  { label: 'IFNULL()', insertText: 'IFNULL(, 0)', back: 4, detail: 'Fallback when null' },
  { label: 'IF()', insertText: 'IF(, , )', back: 5, detail: 'Conditional value' },
  { label: 'CONCAT()', insertText: 'CONCAT()', back: 1, detail: 'Concatenate strings' },
  { label: 'CONCAT_WS()', insertText: "CONCAT_WS('#', )", back: 1, detail: 'Concatenate with separator' },
  { label: 'REPLACE()', insertText: "REPLACE(, '', '')", back: 9, detail: 'Replace substring' },
  { label: 'TRUNCATE()', insertText: 'TRUNCATE(, 2)', back: 4, detail: 'Truncate decimal places' },
  { label: 'ROUND()', insertText: 'ROUND(, 2)', back: 4, detail: 'Round numeric value' },
  { label: 'CAST()', insertText: 'CAST( AS STRING)', back: 11, detail: 'Type conversion' },
  { label: 'GET_JSON_STRING()', insertText: "GET_JSON_STRING(, '$.')", back: 5, detail: 'Doris JSON string extract' },
  { label: 'GET_JSON_INT()', insertText: "GET_JSON_INT(, '$.')", back: 5, detail: 'Doris JSON int extract' },
  { label: 'GET_JSON_DOUBLE()', insertText: "GET_JSON_DOUBLE(, '$.')", back: 5, detail: 'Doris JSON double extract' },
  { label: '@@version_comment', insertText: '@@version_comment', detail: 'Doris cluster version' },
  { label: 'DATABASE()', insertText: 'DATABASE()', detail: 'Current database context' },
  { label: 'CURRENT_USER()', insertText: 'CURRENT_USER()', detail: 'Authenticated Doris user' },
];

const TABLE_CONTEXT_PREV_WORDS = new Set(['FROM', 'JOIN', 'DESCRIBE', 'DESC', 'TABLE']);

const NON_ALIAS_CLAUSE_KEYWORDS = new Set([
  'WHERE', 'GROUP', 'ORDER', 'LIMIT', 'OFFSET', 'HAVING',
  'LEFT', 'RIGHT', 'INNER', 'OUTER', 'FULL', 'CROSS', 'NATURAL',
  'SEMI', 'ANTI', 'STRAIGHT_JOIN', 'JOIN', 'ON', 'USING',
  'UNION', 'EXCEPT', 'INTERSECT', 'WINDOW', 'QUALIFY',
  'FOR', 'INTO', 'SET', 'VALUES', 'PARTITION', 'LATERAL',
  'SELECT', 'FROM', 'AS', 'WHEN', 'THEN', 'ELSE', 'END',
]);

/**
 * Checks whether `sqlSlice` contains at least one executable token outside SQL comments.
 */
export function hasExecutableContent(sqlSlice: string): boolean {
  const n = sqlSlice.length;
  let i = 0;
  while (i < n) {
    const c = sqlSlice[i];
    const next = i + 1 < n ? sqlSlice[i + 1] : '';
    if (/\s/.test(c)) {
      i++;
      continue;
    }
    if (c === '-' && next === '-') {
      i += 2;
      while (i < n && sqlSlice[i] !== '\n' && sqlSlice[i] !== '\r') i++;
      continue;
    }
    if (c === '#') {
      i++;
      while (i < n && sqlSlice[i] !== '\n' && sqlSlice[i] !== '\r') i++;
      continue;
    }
    if (c === '/' && next === '*') {
      if (i + 2 < n && sqlSlice[i + 2] === '!') return true;
      i += 2;
      while (i + 1 < n && !(sqlSlice[i] === '*' && sqlSlice[i + 1] === '/')) i++;
      i = i + 1 < n ? i + 2 : n;
      continue;
    }
    return true;
  }
  return false;
}

/**
 * Lexer-aware Doris/MySQL SQL splitter. Splits top-level `;`-delimited statements while
 * ignoring semicolons inside single quotes, double quotes, backticks, and comments.
 */
export function splitSqlStatements(sql: string): ParsedSqlStatement[] {
  const statements: ParsedSqlStatement[] = [];
  const n = sql.length;
  let segStart = 0;
  let i = 0;

  const pushSegment = (rawStart: number, rawEndExclusive: number, delimiterEndExclusive: number) => {
    const slice = sql.slice(rawStart, rawEndExclusive);
    if (!hasExecutableContent(slice)) {
      return;
    }
    let lead = rawStart;
    while (lead < rawEndExclusive) {
      const ch = sql[lead];
      const nx = lead + 1 < rawEndExclusive ? sql[lead + 1] : '';
      if (/\s/.test(ch)) {
        lead++;
        continue;
      }
      if (ch === '-' && nx === '-') {
        lead += 2;
        while (lead < rawEndExclusive && sql[lead] !== '\n' && sql[lead] !== '\r') lead++;
        continue;
      }
      if (ch === '#') {
        lead++;
        while (lead < rawEndExclusive && sql[lead] !== '\n' && sql[lead] !== '\r') lead++;
        continue;
      }
      if (ch === '/' && nx === '*' && !(lead + 2 < rawEndExclusive && sql[lead + 2] === '!')) {
        lead += 2;
        while (lead + 1 < rawEndExclusive && !(sql[lead] === '*' && sql[lead + 1] === '/')) lead++;
        lead = lead + 1 < rawEndExclusive ? lead + 2 : rawEndExclusive;
        continue;
      }
      break;
    }
    let tail = rawEndExclusive;
    while (tail > lead && /\s/.test(sql[tail - 1])) {
      tail--;
    }
    statements.push({
      index: statements.length,
      text: sql.slice(lead, tail),
      startOffset: lead,
      endOffset: delimiterEndExclusive,
    });
  };

  while (i < n) {
    const c = sql[i];
    const next = i + 1 < n ? sql[i + 1] : '';

    if (c === '-' && next === '-') {
      i += 2;
      while (i < n && sql[i] !== '\n' && sql[i] !== '\r') i++;
      continue;
    }
    if (c === '#') {
      i++;
      while (i < n && sql[i] !== '\n' && sql[i] !== '\r') i++;
      continue;
    }
    if (c === '/' && next === '*') {
      i += 2;
      while (i + 1 < n && !(sql[i] === '*' && sql[i + 1] === '/')) i++;
      i = i + 1 < n ? i + 2 : n;
      continue;
    }
    if (c === "'" || c === '"' || c === '`') {
      const quote = c;
      i++;
      while (i < n) {
        const ch = sql[i];
        if (ch === '\\' && quote !== '`') {
          i += 2;
          continue;
        }
        if (ch === quote) {
          if (i + 1 < n && sql[i + 1] === quote) {
            i += 2;
            continue;
          }
          i++;
          break;
        }
        i++;
      }
      continue;
    }
    if (c === ';') {
      pushSegment(segStart, i, i + 1);
      segStart = i + 1;
      i++;
      continue;
    }
    i++;
  }

  if (segStart < n) {
    pushSegment(segStart, n, n);
  }

  return statements;
}

/**
 * Resolves which single SQL statement should be executed:
 * 1. Non-empty selection (`hi > lo`):
 *    - If selection contains 0 executable statements (only whitespace/comments) -> `invalid_selection` (do NOT fall through to unselected SQL!).
 *    - If selection contains >1 executable statements -> `multi_selection` (reject locally with clear hint!).
 *    - If selection contains exactly 1 executable statement -> `selection` (`executableSql = selectedStatements[0].text`).
 * 2. Empty selection (`hi === lo`):
 *    - 0 executable statements in worksheet -> `empty` (`executableSql = ''`).
 *    - 1 executable statement -> `single`.
 *    - >1 executable statements -> `cursor` (statement covering or adjacent to caret `lo`).
 */
export function resolveTargetSql(
  fullSql: string,
  selectionStart: number,
  selectionEnd: number,
): ResolvedExecutableSql {
  const allStatements = splitSqlStatements(fullSql);
  const lo = Math.max(0, Math.min(selectionStart, selectionEnd, fullSql.length));
  const hi = Math.max(0, Math.min(Math.max(selectionStart, selectionEnd), fullSql.length));

  if (hi > lo) {
    const selectedRaw = fullSql.slice(lo, hi);
    const selectedStatements = splitSqlStatements(selectedRaw);
    if (selectedStatements.length === 0) {
      return {
        mode: 'invalid_selection',
        executableSql: '',
        activeIndex: 0,
        totalStatements: allStatements.length,
        statementRange: [lo, hi],
      };
    }
    if (selectedStatements.length > 1) {
      return {
        mode: 'multi_selection',
        executableSql: '',
        activeIndex: 0,
        totalStatements: allStatements.length,
        statementRange: [lo, hi],
      };
    }
    return {
      mode: 'selection',
      executableSql: selectedStatements[0].text,
      activeIndex: 0,
      totalStatements: allStatements.length,
      statementRange: [lo + selectedStatements[0].startOffset, lo + selectedStatements[0].endOffset],
    };
  }

  if (allStatements.length === 0) {
    return {
      mode: 'empty',
      executableSql: '',
      activeIndex: 0,
      totalStatements: 0,
    };
  }

  if (allStatements.length === 1) {
    const only = allStatements[0];
    return {
      mode: 'single',
      executableSql: only.text,
      activeIndex: 0,
      totalStatements: 1,
      statementRange: [only.startOffset, only.endOffset],
    };
  }

  let chosen = allStatements[allStatements.length - 1];
  for (let idx = 0; idx < allStatements.length; idx++) {
    const stmt = allStatements[idx];
    if (lo <= stmt.endOffset) {
      chosen = stmt;
      break;
    }
    const nextStmt = allStatements[idx + 1];
    if (nextStmt && lo < nextStmt.startOffset) {
      const betweenBeforeCursor = fullSql.slice(stmt.endOffset, lo);
      if (!betweenBeforeCursor.includes('\n')) {
        chosen = stmt;
        break;
      }
    }
  }

  return {
    mode: 'cursor',
    executableSql: chosen.text,
    activeIndex: chosen.index,
    totalStatements: allStatements.length,
    statementRange: [chosen.startOffset, chosen.endOffset],
  };
}

interface CursorLexState {
  insideStringOrComment: boolean;
  /** Non-null when cursor is currently inside an unclosed backtick-quoted identifier */
  openBacktickStart: number | null;
}

/**
 * Single lexical pass from 0 to `cursorOffset` determining whether the caret is inside a
 * comment, string literal, or an unclosed backtick identifier (distinguishing an opening `` ` ``
 * from a closing `` ` `` of a preceding identifier like `` `orders`| ``).
 */
function analyzeCursorLexState(sql: string, cursorOffset: number): CursorLexState {
  const n = Math.min(cursorOffset, sql.length);
  let i = 0;
  while (i < n) {
    const c = sql[i];
    const next = i + 1 < sql.length ? sql[i + 1] : '';
    if (c === '-' && next === '-') {
      i += 2;
      while (i < n && sql[i] !== '\n' && sql[i] !== '\r') i++;
      if (i >= n && (n === 0 || (sql[n - 1] !== '\n' && sql[n - 1] !== '\r'))) {
        return { insideStringOrComment: true, openBacktickStart: null };
      }
      continue;
    }
    if (c === '#') {
      i++;
      while (i < n && sql[i] !== '\n' && sql[i] !== '\r') i++;
      if (i >= n && (n === 0 || (sql[n - 1] !== '\n' && sql[n - 1] !== '\r'))) {
        return { insideStringOrComment: true, openBacktickStart: null };
      }
      continue;
    }
    if (c === '/' && next === '*') {
      i += 2;
      let closed = false;
      while (i + 1 <= n) {
        if (sql[i] === '*' && sql[i + 1] === '/') {
          if (i + 2 <= n) {
            i += 2;
            closed = true;
          }
          break;
        }
        i++;
      }
      if (!closed) return { insideStringOrComment: true, openBacktickStart: null };
      continue;
    }
    if (c === "'" || c === '"') {
      const quote = c;
      i++;
      let closed = false;
      while (i < n) {
        const ch = sql[i];
        if (ch === '\\') {
          i += 2;
          continue;
        }
        if (ch === quote) {
          if (i + 1 < sql.length && sql[i + 1] === quote && i + 1 < n) {
            i += 2;
            continue;
          }
          i++;
          closed = true;
          break;
        }
        i++;
      }
      if (!closed) return { insideStringOrComment: true, openBacktickStart: null };
      continue;
    }
    if (c === '`') {
      const btStart = i;
      i++;
      let closed = false;
      while (i < n) {
        if (sql[i] === '\n' || sql[i] === '\r') {
          closed = true;
          break;
        }
        if (sql[i] === '`') {
          if (i + 1 < sql.length && sql[i + 1] === '`' && i + 1 < n) {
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
        return { insideStringOrComment: false, openBacktickStart: btStart };
      }
      continue;
    }
    i++;
  }
  return { insideStringOrComment: false, openBacktickStart: null };
}

function unquoteIdent(raw: string): string {
  if (raw.startsWith('`') && raw.endsWith('`') && raw.length >= 2) {
    return raw.slice(1, -1).replace(/``/g, '`');
  }
  return raw.replace(/^`|`$/g, '').replace(/``/g, '`');
}

interface LexToken {
  kind: 'IDENT' | 'DOT' | 'PUNCT';
  value: string;
  quoted: boolean;
}

/**
 * Lexes a SQL statement into identifier and punctuation tokens while completely skipping
 * SQL comments (`--`, `#`, `/* ... * /`) and string literals (`'...'`, `"..."`).
 */
function lexSqlForTableReferences(sql: string): LexToken[] {
  const tokens: LexToken[] = [];
  const n = sql.length;
  let i = 0;
  while (i < n) {
    const c = sql[i];
    const next = i + 1 < n ? sql[i + 1] : '';
    if (/\s/.test(c)) {
      i++;
      continue;
    }
    if (c === '-' && next === '-') {
      i += 2;
      while (i < n && sql[i] !== '\n' && sql[i] !== '\r') i++;
      continue;
    }
    if (c === '#') {
      i++;
      while (i < n && sql[i] !== '\n' && sql[i] !== '\r') i++;
      continue;
    }
    if (c === '/' && next === '*') {
      i += 2;
      while (i + 1 < n && !(sql[i] === '*' && sql[i + 1] === '/')) i++;
      i = i + 1 < n ? i + 2 : n;
      continue;
    }
    if (c === "'" || c === '"') {
      const q = c;
      i++;
      while (i < n) {
        if (sql[i] === '\\') {
          i += 2;
          continue;
        }
        if (sql[i] === q) {
          if (i + 1 < n && sql[i + 1] === q) {
            i += 2;
            continue;
          }
          i++;
          break;
        }
        i++;
      }
      tokens.push({ kind: 'PUNCT', value: '__STR__', quoted: false });
      continue;
    }
    if (c === '`') {
      let buf = '';
      i++;
      while (i < n) {
        if (sql[i] === '`') {
          if (i + 1 < n && sql[i + 1] === '`') {
            buf += '`';
            i += 2;
            continue;
          }
          i++;
          break;
        }
        buf += sql[i];
        i++;
      }
      if (buf) {
        tokens.push({ kind: 'IDENT', value: buf, quoted: true });
      }
      continue;
    }
    if (c === '.') {
      tokens.push({ kind: 'DOT', value: '.', quoted: false });
      i++;
      continue;
    }
    if (/[A-Za-z0-9_$]/.test(c)) {
      const start = i;
      i++;
      while (i < n && /[A-Za-z0-9_$]/.test(sql[i])) i++;
      tokens.push({ kind: 'IDENT', value: sql.slice(start, i), quoted: false });
      continue;
    }
    tokens.push({ kind: 'PUNCT', value: c, quoted: false });
    i++;
  }
  return tokens;
}

/**
 * Token-aware extractor for `FROM` / `JOIN` table references & aliases.
 * Ignores commented-out SQL and never consumes subsequent clause keywords (`JOIN`, `ON`, `WHERE`, etc.) as aliases.
 */
export function extractStatementTablesAndAliases(
  statementText: string,
  defaultDb: string,
): {
  tables: Array<{ database: string; table: string }>;
  aliasMap: Record<string, { database: string; table: string }>;
} {
  const tables: Array<{ database: string; table: string }> = [];
  const aliasMap: Record<string, { database: string; table: string }> = {};
  const seen = new Set<string>();
  const tokens = lexSqlForTableReferences(statementText);

  let i = 0;
  while (i < tokens.length) {
    const tok = tokens[i];
    if (tok.kind === 'IDENT' && !tok.quoted) {
      const upper = tok.value.toUpperCase();
      if (upper === 'FROM' || upper === 'JOIN') {
        i++;
        if (i >= tokens.length || tokens[i].kind !== 'IDENT') {
          continue;
        }
        const first = tokens[i].value;
        i++;
        let database = defaultDb;
        let table = first;

        if (i + 1 < tokens.length && tokens[i].kind === 'DOT' && tokens[i + 1].kind === 'IDENT') {
          database = first;
          table = tokens[i + 1].value;
          i += 2;
        }

        if (database && table) {
          const key = `${database.toLowerCase()}.${table.toLowerCase()}`;
          if (!seen.has(key)) {
            seen.add(key);
            tables.push({ database, table });
          }
        }
        if (table) {
          aliasMap[table.toLowerCase()] = { database, table };
        }

        // Optional `[AS] alias` without consuming subsequent SQL clause keywords like JOIN / ON / WHERE
        if (i < tokens.length && tokens[i].kind === 'IDENT') {
          if (!tokens[i].quoted && tokens[i].value.toUpperCase() === 'AS') {
            if (i + 1 < tokens.length && tokens[i + 1].kind === 'IDENT') {
              const aliasTok = tokens[i + 1];
              if (aliasTok.quoted || !NON_ALIAS_CLAUSE_KEYWORDS.has(aliasTok.value.toUpperCase())) {
                aliasMap[aliasTok.value.toLowerCase()] = { database, table };
                i += 2;
                continue;
              }
            }
          } else if (tokens[i].quoted || !NON_ALIAS_CLAUSE_KEYWORDS.has(tokens[i].value.toUpperCase())) {
            aliasMap[tokens[i].value.toLowerCase()] = { database, table };
            i++;
            continue;
          }
        }
        continue;
      }
    }
    i++;
  }

  return { tables, aliasMap };
}

/**
 * Computes the end replacement offset covering only contiguous identifier characters
 * immediately following `cursorOffset` (and an immediately adjacent closing backtick if
 * `openedWithBacktick` is true), never consuming subsequent SQL clauses (`WHERE ...; SELECT 2;`).
 */
function computeTokenReplaceEnd(sql: string, cursorOffset: number, openedWithBacktick: boolean): number {
  let end = cursorOffset;
  if (openedWithBacktick) {
    while (end < sql.length && /[A-Za-z0-9_$-]/.test(sql[end])) {
      end++;
    }
    if (end < sql.length && sql[end] === '`') {
      end++;
    }
    return end;
  }
  while (end < sql.length && /[A-Za-z0-9_$]/.test(sql[end])) {
    end++;
  }
  return end;
}

function formatIdentifierInsert(rawIdent: string, wrapBackticks: boolean): string {
  if (!wrapBackticks) {
    return rawIdent;
  }
  return `\`${rawIdent.replace(/`/g, '``')}\``;
}

function rankMatch(candidate: string, prefixLower: string): number {
  if (!prefixLower) return 1;
  const lower = candidate.toLowerCase();
  if (lower === prefixLower) return 4;
  if (lower.startsWith(prefixLower)) return 3;
  const stripped = lower.replace(/^@@/, '');
  if (stripped.startsWith(prefixLower)) return 3;
  if (lower.includes(prefixLower)) return 1;
  return 0;
}

/**
 * Computes context-aware Doris SQL autocomplete suggestions at `cursorOffset`.
 */
export function computeSqlCompletions(
  fullSql: string,
  cursorOffset: number,
  catalog: SqlCompletionCatalog,
  forceOpen = false,
): SqlCompletionResult {
  const pos = Math.max(0, Math.min(cursorOffset, fullSql.length));

  const stmts = splitSqlStatements(fullSql);
  let activeStmtText = fullSql;
  for (const st of stmts) {
    if (pos <= st.endOffset) {
      activeStmtText = st.text;
      break;
    }
  }
  const { tables: referencedTables, aliasMap } = extractStatementTablesAndAliases(
    activeStmtText,
    catalog.selectedDb,
  );

  const lexState = analyzeCursorLexState(fullSql, pos);
  if (lexState.insideStringOrComment) {
    return { items: [], replaceStart: pos, replaceEnd: pos, referencedTables };
  }

  const openedWithBacktick = lexState.openBacktickStart !== null;
  const beforeCursor = fullSql.slice(0, pos);
  const beforeTokenOrCursor = openedWithBacktick
    ? fullSql.slice(0, lexState.openBacktickStart!)
    : beforeCursor;

  // 1. Qualified dot completion: `qualifier.prefix` (e.g. `bdp_demo.fi` or `c.am` or `` `c`.`am ``)
  const dotMatch = openedWithBacktick
    ? beforeTokenOrCursor.match(/(`[^`\r\n]+`|[A-Za-z0-9_$]+)\.\s*$/)
    : beforeCursor.match(/(`[^`\r\n]+`|[A-Za-z0-9_$]+)\.\s*([A-Za-z0-9_$]*)$/);
  if (dotMatch) {
    const qualifierRaw = unquoteIdent(dotMatch[1]);
    const qualifierLower = qualifierRaw.toLowerCase();
    const rawMemberPrefix = openedWithBacktick
      ? fullSql.slice(lexState.openBacktickStart!, pos)
      : dotMatch[2] || '';
    const memberPrefixLower = unquoteIdent(rawMemberPrefix).toLowerCase();
    const replaceStart = openedWithBacktick ? lexState.openBacktickStart! : pos - rawMemberPrefix.length;
    const replaceEnd = computeTokenReplaceEnd(fullSql, pos, openedWithBacktick);

    const scored: Array<{ score: number; item: SqlSuggestionItem }> = [];

    const aliasTarget =
      aliasMap[qualifierLower] ||
      (catalog.selectedDb &&
      (catalog.tablesByDb[catalog.selectedDb] || []).some((t) => t.name.toLowerCase() === qualifierLower)
        ? { database: catalog.selectedDb, table: qualifierRaw }
        : null);

    if (aliasTarget && aliasTarget.database) {
      const cacheKey = `${aliasTarget.database}.${aliasTarget.table}`;
      const cols =
        catalog.columnsByTable[cacheKey] ||
        Object.entries(catalog.columnsByTable).find(([k]) => k.toLowerCase() === cacheKey.toLowerCase())?.[1] ||
        [];
      for (const col of cols) {
        const sc = rankMatch(col.field, memberPrefixLower);
        if (sc > 0) {
          scored.push({
            score: sc + 10,
            item: {
              label: col.field,
              insertText: formatIdentifierInsert(col.field, openedWithBacktick),
              kind: 'COLUMN',
              detail: `${col.type} · ${aliasTarget.table}`,
            },
          });
        }
      }
    }

    const matchedDb = catalog.databases.find((d) => d.name.toLowerCase() === qualifierLower);
    let prefetchDb: string | undefined;
    if (matchedDb) {
      const dbTables = catalog.tablesByDb[matchedDb.name];
      if (!dbTables) {
        prefetchDb = matchedDb.name;
      } else {
        for (const tbl of dbTables) {
          const sc = rankMatch(tbl.name, memberPrefixLower);
          if (sc > 0) {
            scored.push({
              score: sc + 8,
              item: {
                label: tbl.name,
                insertText: formatIdentifierInsert(tbl.name, openedWithBacktick),
                kind: 'TABLE',
                detail: `${tbl.tableType === 'VIEW' ? 'VIEW' : 'TABLE'} · ${matchedDb.name}`,
              },
            });
          }
        }
      }
    }

    scored.sort((a, b) => b.score - a.score || a.item.label.localeCompare(b.item.label));
    return {
      items: scored.slice(0, 12).map((s) => s.item),
      replaceStart,
      replaceEnd,
      quotedWithBacktick: openedWithBacktick,
      prefetchDb,
      referencedTables,
    };
  }

  // 2. Unqualified token completion (distinguishing unclosed `` `ident `` from closed `` `orders`| ``)
  let tokenRaw = '';
  let replaceStart = pos;
  if (openedWithBacktick) {
    tokenRaw = fullSql.slice(lexState.openBacktickStart!, pos);
    replaceStart = lexState.openBacktickStart!;
  } else {
    const wordMatch = beforeCursor.match(/(@@[A-Za-z0-9_]*|[A-Za-z0-9_$]+)$/);
    tokenRaw = wordMatch ? wordMatch[1] : '';
    replaceStart = pos - tokenRaw.length;
  }
  const prefixLower = unquoteIdent(tokenRaw).toLowerCase();
  const replaceEnd = computeTokenReplaceEnd(fullSql, pos, openedWithBacktick);

  const textBeforeToken = fullSql.slice(0, replaceStart).trimEnd();
  const prevWordMatch = textBeforeToken.match(/([A-Za-z_]+)$/);
  const prevWordUpper = prevWordMatch ? prevWordMatch[1].toUpperCase() : '';
  const isTablePosition = TABLE_CONTEXT_PREV_WORDS.has(prevWordUpper);
  const trailingSpaceAfterTableKeyword =
    !tokenRaw && isTablePosition && /\s$/.test(fullSql.slice(0, replaceStart));

  if (!tokenRaw && !forceOpen && !trailingSpaceAfterTableKeyword) {
    return { items: [], replaceStart: pos, replaceEnd: pos, referencedTables };
  }

  const scored: Array<{ score: number; item: SqlSuggestionItem }> = [];
  const seenKey = new Set<string>();
  const addCandidate = (score: number, item: SqlSuggestionItem) => {
    const k = `${item.kind}:${item.label.toLowerCase()}`;
    if (seenKey.has(k)) return;
    seenKey.add(k);
    scored.push({ score, item });
  };

  const activeDbTables = catalog.selectedDb ? catalog.tablesByDb[catalog.selectedDb] || [] : [];

  if (isTablePosition) {
    for (const tbl of activeDbTables) {
      const sc = rankMatch(tbl.name, prefixLower);
      if (sc > 0) {
        addCandidate(sc + 12, {
          label: tbl.name,
          insertText: formatIdentifierInsert(tbl.name, openedWithBacktick),
          kind: 'TABLE',
          detail: `${tbl.tableType === 'VIEW' ? 'VIEW' : 'TABLE'} · ${catalog.selectedDb}`,
        });
      }
    }
    for (const db of catalog.databases) {
      const sc = rankMatch(db.name, prefixLower);
      if (sc > 0) {
        addCandidate(sc + 9, {
          label: db.name,
          insertText: formatIdentifierInsert(db.name, openedWithBacktick),
          kind: 'DATABASE',
          detail: db.system ? 'System DB' : 'Database',
        });
      }
    }
  } else {
    for (const ref of referencedTables) {
      const cacheKey = `${ref.database}.${ref.table}`;
      const cols =
        catalog.columnsByTable[cacheKey] ||
        Object.entries(catalog.columnsByTable).find(([k]) => k.toLowerCase() === cacheKey.toLowerCase())?.[1] ||
        [];
      for (const col of cols) {
        const sc = rankMatch(col.field, prefixLower);
        if (sc > 0) {
          addCandidate(sc + 12, {
            label: col.field,
            insertText: formatIdentifierInsert(col.field, openedWithBacktick),
            kind: 'COLUMN',
            detail: `${col.type} · ${ref.table}`,
          });
        }
      }
    }

    for (const tbl of activeDbTables) {
      const sc = rankMatch(tbl.name, prefixLower);
      if (sc > 0) {
        addCandidate(sc + 8, {
          label: tbl.name,
          insertText: formatIdentifierInsert(tbl.name, openedWithBacktick),
          kind: 'TABLE',
          detail: `${tbl.tableType === 'VIEW' ? 'VIEW' : 'TABLE'} · ${catalog.selectedDb}`,
        });
      }
    }
    for (const db of catalog.databases) {
      const sc = rankMatch(db.name, prefixLower);
      if (sc > 0) {
        addCandidate(sc + 6, {
          label: db.name,
          insertText: formatIdentifierInsert(db.name, openedWithBacktick),
          kind: 'DATABASE',
          detail: db.system ? 'System DB' : 'Database',
        });
      }
    }

    // Only suggest SQL keywords and functions when the token is NOT backtick-quoted
    if (!openedWithBacktick) {
      for (const kw of DORIS_KEYWORDS) {
        const sc = rankMatch(kw.label, prefixLower);
        if (sc > 0) {
          addCandidate(sc + 5, {
            label: kw.label,
            insertText: kw.label,
            kind: 'KEYWORD',
            detail: kw.detail,
          });
        }
      }
      for (const fn of DORIS_FUNCTIONS) {
        const sc = rankMatch(fn.label, prefixLower);
        if (sc > 0) {
          addCandidate(sc + 4, {
            label: fn.label,
            insertText: fn.insertText,
            cursorBackOffset: fn.back,
            kind: 'FUNCTION',
            detail: fn.detail,
          });
        }
      }
    }
  }

  scored.sort((a, b) => b.score - a.score || a.item.label.localeCompare(b.item.label));
  return {
    items: scored.slice(0, 12).map((s) => s.item),
    replaceStart,
    replaceEnd,
    quotedWithBacktick: openedWithBacktick,
    referencedTables,
  };
}
