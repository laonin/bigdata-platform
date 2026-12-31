import { scopeCopy } from './resultScope';
import { usePermission } from '../../security/PermissionGate';
import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  Play,
  ShieldCheck,
  History,
  Trash2,
  AlertTriangle,
  Copy,
  Check,
  Database,
  Table2,
  RefreshCw,
  Search,
  Columns,
  Sparkles,
  X,
} from 'lucide-react';
import { useQueryDraft, type QueryNoteRef, type SwitchQuery } from './useQueryDraft';
import { dorisCopy } from './dorisCopy';
import { ApiError, bdpApi, getActiveEnvironment, isAbortError } from '../../api/client';
import type {
  DorisColumnInfo,
  DorisDatabaseInfo,
  DorisSqlQueryResponse,
  DorisTableSchemaResponse,
  DorisTableSummary,
} from '../../types/api';
import { useI18n } from '../../i18n/I18nContext';
import { ResultGrid } from '../../components/explorer/ResultGrid';
import { DorisSqlCodeEditor } from '../../components/explorer/DorisSqlCodeEditor';
import { resolveTargetSql, type SqlCompletionCatalog } from '../../utils/dorisSqlEditor';

const AUTOCOMPLETE_PREF_KEY = 'bdp-doris-sql-autocomplete';
const MAX_HISTORY = 20;

// Keep both ends visible even when similar statements differ only in their last predicate.
function historyPreview(sql: string) {
  const chars = Array.from(sql);
  return chars.length <= 160 ? sql : chars.slice(0, 96).join('') + ' … ' + chars.slice(-64).join('');
}

// DorisExplorerService appends a marker after 8192 UTF-16 code units. A
// shorter literal ending with the same text is not evidence of truncation.
function truncatedCells({columns, rows}: DorisSqlQueryResponse) {
  const marker = '...[truncated]';
  const affected: string[] = [];
  for (const column of columns) {
    const ranges: string[] = [];
    let start = 0;
    for (let i = 0; i <= rows.length; ++i) {
      const value = rows[i]?.[column];
      if (value?.length === 8192 + marker.length && value.endsWith(marker)) {
        if (!start) start = i + 1;
      } else if (start) {
        ranges.push(start === i ? String(i) : `${start}–${i}`);
        start = 0;
      }
    }
    if (ranges.length) affected.push(`${column} [${ranges.join(', ')}]`);
  }
  return affected.join(' · ');
}

interface SubmittedQuery {
  sql: string;
  database: string;
  clusterId: string;
  environment: string;
  limit: number;
}

interface HistoryEntry extends SubmittedQuery {
  preview: string;
  at: number;
}

interface AtomicQueryOutcome {
  data: DorisSqlQueryResponse;
  query: SubmittedQuery;
  showExecutedSqlBanner: boolean;
}

interface DorisSqlExplorerProps {
  active?: boolean;
  accountKey?: string;
  note?:QueryNoteRef;
  switchRef?: React.Ref<SwitchQuery>;
  clusterId: string;
  defaultDatabase?: string;
  onNotify: (type: 'success' | 'error' | 'info', title: string, detail?: string) => void;
}

const QUICK_EXAMPLES = [
  'SELECT @@version_comment AS doris_version, DATABASE() AS current_db',
  'SHOW DATABASES',
  'SHOW FRONTENDS',
  'SHOW BACKENDS',
  "SHOW PROC '/dbs'",
];

function loadAutocompletePref(): boolean {
  try {
    const raw = window.localStorage.getItem(AUTOCOMPLETE_PREF_KEY);
    return raw !== 'false';
  } catch {
    return true;
  }
}

function quoteIdent(ident: string): string {
  return `\`${ident.replace(/`/g, '``')}\``;
}

export const DorisSqlExplorer: React.FC<DorisSqlExplorerProps> = ({
  clusterId,
  defaultDatabase,
  onNotify,
  active = true,
  accountKey = '',
  switchRef, note,
}) => {
  const { t, locale } = useI18n();
  const copy = dorisCopy[locale];
  const activeEnv = getActiveEnvironment() || 'default';

  const [saved]=useState(()=>note?.current?.engine==='doris' &&
    (note.current.origin || note.current.clusterId===clusterId) ? note.current : undefined);
  const [origin, setOrigin] = useState(saved?.origin);
  const [catalogOpen,setCatalogOpen]=useState(false);
  const retryButton=useRef<HTMLButtonElement>(null);
  const [databases, setDatabases] = useState<DorisDatabaseInfo[]>([]);
  const [dbsClusterId, setDbsClusterId] = useState<string | null>(null);
  const [includeSystem, setIncludeSystem] = useState(saved?.includeSystem??false);
  const [selectedDb, setSelectedDb] = useState<string>(saved?.database??defaultDatabase??'');
  const [tables, setTables] = useState<DorisTableSummary[]>([]);
  const [previousDb,setPreviousDb]=useState<string|undefined>(saved?.previousDb);
  const [interrupted,setInterrupted]=useState(false);
  const canQuery = usePermission().act('explorer:doris:sql');
  const {authored, request, dialog} = useQueryDraft(switchRef, active, !!saved, {note: canQuery ? note : undefined});
  const executing=useRef(false);
  const [tableFilter, setTableFilter] = useState('');
  const [loadingDbs, setLoadingDbs] = useState(false);
  const [loadingTables, setLoadingTables] = useState(false);
  const [browseError, setBrowseError] = useState<string | null>(null);

  const [tablesByDb, setTablesByDb] = useState<Record<string, DorisTableSummary[]>>({});
  const [columnsByTable, setColumnsByTable] = useState<Record<string, DorisColumnInfo[]>>({});
  const [autocompleteEnabled, setAutocompleteEnabled] = useState<boolean>(loadAutocompletePref);

  const [schemaView, setSchemaView] = useState<DorisTableSchemaResponse | null>(null);
  const [loadingSchema, setLoadingSchema] = useState(false);

  const [sql, setSql] = useState<string>(saved?.sql??QUICK_EXAMPLES[0]);
  React.useLayoutEffect(()=>{
    if(note)note.current=authored.current?{engine:'doris',clusterId,sql,database:selectedDb,previousDb,includeSystem,origin}:undefined;
  });
  const [selectionRange, setSelectionRange] = useState<[number, number]>([
    sql.length,
    sql.length,
  ]);
  const [limit, setLimit] = useState<number>(200);
  const [pendingQuery, setPendingQuery] = useState<SubmittedQuery | null>(null);
  const running = pendingQuery !== null;
  const [queryOutcome, setQueryOutcome] = useState<AtomicQueryOutcome | null>(null);
  const [sqlError, setSqlError] = useState<{ mismatch?: boolean; code?: string; message: string; query?: SubmittedQuery } | null>(null);
  const [historyOpen, setHistoryOpen] = useState(false);
  const [history, setHistory] = useState<HistoryEntry[]>([]);
  const [copiedJson, setCopiedJson] = useState(false);
  const [inspectedCell, setInspectedCell] = useState<{ column: string; value: string } | null>(null);

  const modalCopyBtnRef = useRef<HTMLButtonElement | null>(null);
  const modalCloseBtnRef = useRef<HTMLButtonElement | null>(null);
  const previousFocusRef = useRef<HTMLElement | null>(null);

  const activeClusterRef = useRef(clusterId);
  activeClusterRef.current = clusterId;

  const activeEnvRef = useRef(activeEnv);
  activeEnvRef.current = activeEnv;

  const activeAccountRef = useRef(accountKey);
  activeAccountRef.current = accountKey;

  const activeRef = useRef(active);
  activeRef.current = active;

  const mountedRef = useRef(true);

  const selectedDbRef = useRef(selectedDb);
  selectedDbRef.current = selectedDb;

  // Tracks explicit user DB choice (including '' or history restore before initial discovery completes)
  const userOverrideDbRef = useRef<string | null>(null);
  // Remembers the last active non-empty DB prior to a transient discovery failure so retry restores it
  const recoveryDbRef = useRef<string>('');

  const sqlRef = useRef(sql);
  sqlRef.current = sql;

  const selectionRef = useRef<[number, number]>(selectionRange);
  selectionRef.current = selectionRange;

  const prevClusterRef = useRef<string | null>(null);
  const prevEnvRef = useRef<string | null>(null);
  const prevAccountRef = useRef<string | null>(null);
  const prefetchedKeysRef = useRef<Set<string>>(new Set());

  const dbReqSeqRef = useRef(0);
  const dbAbortRef = useRef<AbortController | null>(null);

  const tableReqSeqRef = useRef(0);
  const tableAbortRef = useRef<AbortController | null>(null);

  const schemaReqSeqRef = useRef(0);
  const schemaAbortRef = useRef<AbortController | null>(null);

  const sqlReqSeqRef = useRef(0);
  const sqlAbortRef = useRef<AbortController | null>(null);

  const clearQuery = useCallback(() => {
    setInterrupted(executing.current);
    ++sqlReqSeqRef.current;
    sqlAbortRef.current?.abort();
    executing.current = false;
    setPendingQuery(null);
    setSqlError(null);
    setQueryOutcome(null);
    setInspectedCell(null);
    setCopiedJson(false);
  }, []);

  // App keeps the editor mounted while other modules are visible.
  React.useLayoutEffect(() => {
    if (!active && executing.current) clearQuery();
  }, [active, clearQuery]);

  // Revoking query permission (e.g. account/role switch) immediately fences any in-flight SQL response.
  React.useLayoutEffect(() => {
    if (!canQuery) {
      ++sqlReqSeqRef.current;
      sqlAbortRef.current?.abort();
      executing.current = false;
      setPendingQuery(null);
      setQueryOutcome(null);
      setSqlError(null);
      setHistory([]);
    }
  }, [canQuery]);

  const prefetchAbortRef = useRef<AbortController | null>(null);

  // StrictMode-safe unmount & replay lifecycle
  useEffect(() => {
    mountedRef.current = true;
    if (!prefetchAbortRef.current || prefetchAbortRef.current.signal.aborted) {
      prefetchAbortRef.current = new AbortController();
    }
    return () => {
      mountedRef.current = false;
      // Advance all monotonic request epochs on unmount/logout so any late 200 OK Promise is provably ignored.
      ++dbReqSeqRef.current;
      ++tableReqSeqRef.current;
      ++schemaReqSeqRef.current;
      ++sqlReqSeqRef.current;
      // Reset context refs so React StrictMode double-invoke re-initializes cleanly as a fresh mount.
      prevClusterRef.current = null;
      prevEnvRef.current = null;
      prevAccountRef.current = null;
      dbAbortRef.current?.abort();
      tableAbortRef.current?.abort();
      schemaAbortRef.current?.abort();
      sqlAbortRef.current?.abort();
      prefetchAbortRef.current?.abort();
    };
  }, []);

  // Accessibility: Escape key, Tab focus containment, and focus restoration for cell preview dialog
  useEffect(() => {
    if (!active) {
      setInspectedCell(null);
      return;
    }
    if (!inspectedCell) return;
    modalCloseBtnRef.current?.focus();
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Escape') {
        e.preventDefault();
        setInspectedCell(null);
        previousFocusRef.current?.focus?.();
        return;
      }
      if (e.key === 'Tab') {
        const focusables = [modalCopyBtnRef.current, modalCloseBtnRef.current].filter(
          (el): el is HTMLButtonElement => Boolean(el),
        );
        if (focusables.length === 0) return;
        const active = document.activeElement;
        const idx = focusables.indexOf(active as HTMLButtonElement);
        e.preventDefault();
        if (e.shiftKey) {
          const prev = idx <= 0 ? focusables[focusables.length - 1] : focusables[idx - 1];
          prev.focus();
        } else {
          const next = idx < 0 || idx >= focusables.length - 1 ? focusables[0] : focusables[idx + 1];
          next.focus();
        }
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [inspectedCell, active]);

  const handleSelectionChange = useCallback((start: number, end: number) => {
    selectionRef.current = [start, end];
    setSelectionRange((prev) => (prev[0] === start && prev[1] === end ? prev : [start, end]));
  }, []);

  const replaceEditorSql = useCallback((nextSql: string, database = selectedDbRef.current) => {
    // A different database is invalidated by applyDatabaseSelection below.
    if (database === selectedDbRef.current) clearQuery();
    sqlRef.current = nextSql;
    authored.current=false;
    setOrigin(undefined);
    setPreviousDb(undefined);
    setSql(nextSql);
    const endPos: [number, number] = [nextSql.length, nextSql.length];
    selectionRef.current = endPos;
    setSelectionRange(endPos);
  }, [authored, clearQuery]);

  /**
   * Centralized database transition helper: invalidates previous database's table list and schema
   * panel immediately whenever the selected database changes, preventing stale table clicks.
   */
  const applyDatabaseSelection = useCallback((nextDb: string, explicitUserChoice: boolean) => {
    const prevDb = selectedDbRef.current;
    if (explicitUserChoice) {
      userOverrideDbRef.current = nextDb;
      recoveryDbRef.current = nextDb;
    }
    if (prevDb !== nextDb) {
      setTableFilter('');
      setBrowseError(null);
      clearQuery();
      if(authored.current)setPreviousDb(db=>db===nextDb?undefined:db??prevDb);
      tableAbortRef.current?.abort();
      ++tableReqSeqRef.current;
      schemaAbortRef.current?.abort();
      ++schemaReqSeqRef.current;
      setLoadingTables(false);
      setLoadingSchema(false);
      setTables([]);
      setSchemaView(null);
    }
    selectedDbRef.current = nextDb;
    setSelectedDb(nextDb);
  }, [clearQuery, authored]);

  const loadTables = useCallback(async (targetClusterId: string, dbName: string) => {
    tableAbortRef.current?.abort();
    const reqId = ++tableReqSeqRef.current;
    if (!targetClusterId || !dbName) {
      setTables([]);
      setLoadingTables(false);
      return;
    }
    const controller = new AbortController();
    tableAbortRef.current = controller;
    setLoadingTables(true);
    setBrowseError(null);
    try {
      const list = await bdpApi.dorisTables(targetClusterId, dbName, { signal: controller.signal });
      if (reqId !== tableReqSeqRef.current || activeClusterRef.current !== targetClusterId) {
        return;
      }
      if(list.some(row=>row?.database!==dbName))throw new Error('CATALOG_SCOPE');
      setTablesByDb((prev) => ({ ...prev, [dbName]: list }));
      if (selectedDbRef.current !== dbName) {
        return;
      }
      setTables(list);
    } catch (err) {
      if (
        isAbortError(err) ||
        reqId !== tableReqSeqRef.current ||
        activeClusterRef.current !== targetClusterId ||
        selectedDbRef.current !== dbName
      ) {
        return;
      }
      setTables([]);
      setBrowseError(err instanceof Error ? err.message : String(err));
    } finally {
      if (reqId === tableReqSeqRef.current && activeClusterRef.current === targetClusterId) {
        setLoadingTables(false);
      }
    }
  }, []);

  const loadDatabases = useCallback(
    async (
      targetClusterId: string,
      withSystem: boolean,
      options?: { isClusterSwitch?: boolean; preferredDb?: string },
    ) => {
      dbAbortRef.current?.abort();
      const reqId = ++dbReqSeqRef.current;
      if (!targetClusterId) {
        setDatabases([]);
        setDbsClusterId(null);
        setLoadingDbs(false);
        return;
      }
      const controller = new AbortController();
      dbAbortRef.current = controller;
      setLoadingDbs(true);
      setBrowseError(null);
      try {
        const list = await bdpApi.dorisDatabases(targetClusterId, withSystem, { signal: controller.signal });
        if (reqId !== dbReqSeqRef.current || activeClusterRef.current !== targetClusterId) {
          return;
        }
        setDatabases(list);
        const override = userOverrideDbRef.current;
        const currentSelected = options?.isClusterSwitch
          ? options?.preferredDb ?? ''
          : selectedDbRef.current || recoveryDbRef.current;

        let nextDb: string;
        if (override === '') {
          nextDb = '';
        } else if (override && list.some((d) => d.name === override)) {
          nextDb = override;
        } else if (currentSelected && list.some((d) => d.name === currentSelected)) {
          nextDb = currentSelected;
        } else if (defaultDatabase && list.some((d) => d.name === defaultDatabase)) {
          nextDb = defaultDatabase;
        } else {
          const firstUser = list.find((d) => !d.system);
          nextDb = firstUser?.name || list[0]?.name || '';
        }

        recoveryDbRef.current = nextDb;
        applyDatabaseSelection(nextDb, false);
        setDbsClusterId(targetClusterId);
      } catch (err) {
        if (isAbortError(err) || reqId !== dbReqSeqRef.current || activeClusterRef.current !== targetClusterId) {
          return;
        }
        // Preserve previous DB in recoveryDbRef and clear active DB/tables/schema consistently so retry reloads tables
        if (selectedDbRef.current) {
          recoveryDbRef.current = selectedDbRef.current;
        }
        setDatabases([]);
        setDbsClusterId(null);
        applyDatabaseSelection('', false);
        setBrowseError(err instanceof Error ? err.message : String(err));
      } finally {
        if (reqId === dbReqSeqRef.current && activeClusterRef.current === targetClusterId) {
          setLoadingDbs(false);
        }
      }
    },
    [defaultDatabase, applyDatabaseSelection],
  );

  // Cluster / environment / account switch vs includeSystem toggle lifecycle (StrictMode-safe)
  useEffect(() => {
    const isContextSwitch =
      prevClusterRef.current !== clusterId ||
      prevEnvRef.current !== activeEnv ||
      prevAccountRef.current !== accountKey;
    prevClusterRef.current = clusterId;
    prevEnvRef.current = activeEnv;
    prevAccountRef.current = accountKey;

    if (isContextSwitch) {
      tableAbortRef.current?.abort();
      ++tableReqSeqRef.current;
      schemaAbortRef.current?.abort();
      ++schemaReqSeqRef.current;
      clearQuery();
      prefetchAbortRef.current?.abort();
      prefetchAbortRef.current = new AbortController();
      prefetchedKeysRef.current.clear();
      userOverrideDbRef.current = null;
      recoveryDbRef.current = '';

      setLoadingTables(false);
      setLoadingSchema(false);
      setDbsClusterId(null);
      setDatabases([]);
      setTablesByDb({});
      setColumnsByTable({});
      const initialDb = saved?.database??defaultDatabase??'';
      if(saved?.database==='')userOverrideDbRef.current='';
      selectedDbRef.current = initialDb;
      setSelectedDb(initialDb);
      setTables([]);
      setTableFilter('');
      setSchemaView(null);
      setBrowseError(null);
      setHistory([]);
      loadDatabases(clusterId, includeSystem, { isClusterSwitch: true, preferredDb: initialDb });
    } else {
      if (!prefetchAbortRef.current || prefetchAbortRef.current.signal.aborted) {
        prefetchAbortRef.current = new AbortController();
      }
      loadDatabases(clusterId, includeSystem, { isClusterSwitch: false });
    }
  }, [clusterId, includeSystem, defaultDatabase, activeEnv, accountKey, loadDatabases, clearQuery]);

  // Load tables ONLY once databases have been discovered for the active clusterId
  useEffect(() => {
    if (dbsClusterId !== clusterId) {
      return;
    }
    if (selectedDb) {
      loadTables(clusterId, selectedDb);
    } else {
      tableAbortRef.current?.abort();
      ++tableReqSeqRef.current;
      setTables([]);
      setLoadingTables(false);
    }
  }, [clusterId, dbsClusterId, selectedDb, loadTables]);

  const ensurePrefetchSignal = (): AbortSignal => {
    if (!prefetchAbortRef.current || prefetchAbortRef.current.signal.aborted) {
      prefetchAbortRef.current = new AbortController();
    }
    return prefetchAbortRef.current.signal;
  };

  const handlePrefetchDbTables = useCallback(
    async (dbName: string) => {
      const targetClusterId = clusterId;
      const key = `db:${targetClusterId}:${dbName}`;
      if (!targetClusterId || !dbName || prefetchedKeysRef.current.has(key)) {
        return;
      }
      prefetchedKeysRef.current.add(key);
      try {
        const list = await bdpApi.dorisTables(targetClusterId, dbName, {
          signal: ensurePrefetchSignal(),
        });
        if (activeClusterRef.current !== targetClusterId) return;
        if(list.some(row=>row?.database!==dbName))throw new Error('CATALOG_SCOPE');
        setTablesByDb((prev) => ({ ...prev, [dbName]: list }));
      } catch {
        prefetchedKeysRef.current.delete(key);
      }
    },
    [clusterId],
  );

  const handlePrefetchReferencedColumns = useCallback(
    (refs: Array<{ database: string; table: string }>) => {
      const targetClusterId = clusterId;
      if (!targetClusterId) return;
      const signal = ensurePrefetchSignal();
      for (const ref of refs.slice(0, 4)) {
        if (!ref.database || !ref.table) continue;
        const dbTables = tablesByDb[ref.database];
        const matchedTable = dbTables?.find((t) => t.name.toLowerCase() === ref.table.toLowerCase());
        if (!matchedTable) continue;
        const tableKey = `${ref.database}.${matchedTable.name}`;
        const dedupKey = `col:${targetClusterId}:${tableKey}`;
        if (columnsByTable[tableKey] || prefetchedKeysRef.current.has(dedupKey)) {
          continue;
        }
        prefetchedKeysRef.current.add(dedupKey);
        bdpApi
          .dorisTableSchema(targetClusterId, ref.database, matchedTable.name, { signal })
          .then((schema) => {
            if (activeClusterRef.current !== targetClusterId) return;
            if(schema?.database!==ref.database || schema.table!==matchedTable.name)throw new Error('CATALOG_SCOPE');
            setColumnsByTable((prev) => ({ ...prev, [tableKey]: schema.columns }));
          })
          .catch(() => {
            prefetchedKeysRef.current.delete(dedupKey);
          });
      }
    },
    [clusterId, tablesByDb, columnsByTable],
  );

  const blocked = !active || !!origin || (!!saved && dbsClusterId !== clusterId);
  const runDirectSql = useCallback(
    async (executableSql: string, dbOverride?: string, showExecutedBanner = false) => {
      if (!canQuery || blocked) return;
      const trimmed = executableSql.trim();
      if (!trimmed || !clusterId) return;
      const targetClusterId = clusterId;
      const targetEnv = activeEnv;
      const targetAccount = accountKey;
      const effectiveDb = (dbOverride ?? selectedDbRef.current).trim();
      const query: SubmittedQuery = {
        sql: trimmed, database: effectiveDb, clusterId: targetClusterId, environment: targetEnv, limit,
      };

      sqlAbortRef.current?.abort();
      const reqId = ++sqlReqSeqRef.current;
      const controller = new AbortController();
      sqlAbortRef.current = controller;

      const isCurrentRequest = () =>
        mountedRef.current &&
        activeRef.current &&
        reqId === sqlReqSeqRef.current &&
        activeClusterRef.current === targetClusterId &&
        activeEnvRef.current === targetEnv &&
        activeAccountRef.current === targetAccount &&
        selectedDbRef.current === effectiveDb;

      executing.current=true;
      setPendingQuery(query);
      setInterrupted(false);
      setInspectedCell(null);
      setSqlError(null);
      try {
        const res = await bdpApi.dorisExecuteSql(targetClusterId, trimmed, {
          database: effectiveDb,
          limit,
          signal: controller.signal,
        });
        if (!isCurrentRequest()) {
          return;
        }
        // The request includes database even for an explicitly cleared context.
        if(res?.database!==query.database){
          setQueryOutcome(null);
          setSqlError({query,mismatch:true,message:''});
          return;
        }
        setQueryOutcome({
          data: res,
          query,
          showExecutedSqlBanner: showExecutedBanner,
        });
        setCopiedJson(false);
        setHistory((prev) => {
          const entry: HistoryEntry = { ...query, preview: historyPreview(query.sql), at: Date.now() };
          const next = [
            entry,
            ...prev.filter(
              (h) => !(h.sql === trimmed && h.database === effectiveDb && h.clusterId === targetClusterId),
            ),
          ].slice(0, MAX_HISTORY);
          return next;
        });
      } catch (err) {
        if (isAbortError(err) || !isCurrentRequest()) {
          return;
        }
        setQueryOutcome(null);
        if (err instanceof ApiError) {
          setSqlError({ query, code: err.code, message: err.message });
        } else {
          setSqlError({ query, message: err instanceof Error ? err.message : String(err) });
        }
      } finally {
        if (isCurrentRequest()) {
          executing.current=false;
          setPendingQuery(null);
        }
      }
    },
    [clusterId, limit, activeEnv, accountKey, canQuery, blocked],
  );

  const resolvedExecution = useMemo(
    () => resolveTargetSql(sql, selectionRange[0], selectionRange[1]),
    [sql, selectionRange],
  );

  const handleRunFromEditor = useCallback(
    (overrideStart?: number, overrideEnd?: number) => {
      if(previousDb!==undefined)return;
      const start = overrideStart !== undefined ? overrideStart : selectionRef.current[0];
      const end = overrideEnd !== undefined ? overrideEnd : selectionRef.current[1];
      const resolved = resolveTargetSql(sqlRef.current, start, end);
      if (resolved.mode === 'invalid_selection') {
        setSqlError({ code: 'EMPTY_SELECTION', message: t('exp.d.errEmptySelection') });
        return;
      }
      if (resolved.mode === 'multi_selection') {
        setSqlError({ code: 'MULTI_STATEMENT_SELECTION', message: t('exp.d.errMultiSelection') });
        return;
      }
      if (!resolved.executableSql) {
        return;
      }
      const showBanner = resolved.totalStatements > 1 || resolved.mode === 'selection';
      runDirectSql(resolved.executableSql, undefined, showBanner);
    },
    [runDirectSql, t, previousDb],
  );

  const handleInspectSchema = async (dbName: string, tableName: string) => {
    const targetClusterId = clusterId;
    schemaAbortRef.current?.abort();
    const reqId = ++schemaReqSeqRef.current;
    const controller = new AbortController();
    schemaAbortRef.current = controller;
    setSchemaView(null);
    setLoadingSchema(true);
    try {
      const res = await bdpApi.dorisTableSchema(targetClusterId, dbName, tableName, {
        signal: controller.signal,
      });
      if (reqId !== schemaReqSeqRef.current || activeClusterRef.current !== targetClusterId) {
        return;
      }
      if(res?.database!==dbName || res.table!==tableName){
        onNotify('error',scopeCopy[locale].title,scopeCopy[locale].catalog);
        return;
      }
      setColumnsByTable((prev) => ({ ...prev, [`${dbName}.${tableName}`]: res.columns }));
      if (selectedDbRef.current !== dbName) {
        return;
      }
      setSchemaView(res);
    } catch (err) {
      if (isAbortError(err) || reqId !== schemaReqSeqRef.current || activeClusterRef.current !== targetClusterId) {
        return;
      }
      onNotify('error', t('exp.s.error'), err instanceof Error ? err.message : String(err));
    } finally {
      if (reqId === schemaReqSeqRef.current && activeClusterRef.current === targetClusterId) {
        setLoadingSchema(false);
      }
    }
  };

  const handlePreviewTable = (dbName: string, tableName: string) => {
    const q = `SELECT * FROM ${quoteIdent(dbName)}.${quoteIdent(tableName)} LIMIT 50`;
    if(dbName===selectedDbRef.current)void runDirectSql(q, dbName, true);
  };

  const handleCountTable = (dbName: string, tableName: string) => {
    const q = `SELECT COUNT(*) AS total_rows FROM ${quoteIdent(dbName)}.${quoteIdent(tableName)}`;
    if(dbName===selectedDbRef.current)void runDirectSql(q, dbName, true);
  };

  const handleShowDdl = (dbName: string, tableName: string) => {
    const q = `SHOW CREATE TABLE ${quoteIdent(dbName)}.${quoteIdent(tableName)}`;
    if(dbName===selectedDbRef.current)void runDirectSql(q, dbName, true);
  };

  const toggleAutocomplete = () => {
    setAutocompleteEnabled((prev) => {
      const next = !prev;
      try {
        window.localStorage.setItem(AUTOCOMPLETE_PREF_KEY, String(next));
      } catch {
        // ignore
      }
      return next;
    });
  };

  const handleCopyJson = async () => {
    if (!queryOutcome) return;
    try {
      await navigator.clipboard.writeText(JSON.stringify(queryOutcome.data.rows, null, 2));
      setCopiedJson(true);
      onNotify('success', t('common.copied'));
      setTimeout(() => setCopiedJson(false), 1500);
    } catch (err) {
      onNotify('error', t('exp.d.copyFailed'), err instanceof Error ? err.message : undefined);
    }
  };

  const clearHistory = () => setHistory([]);

  const filteredTables = useMemo(() => {
    const q = tableFilter.trim().toLowerCase();
    if (!q) return tables;
    return tables.filter((tbl) => tbl.name.toLowerCase().includes(q));
  }, [tables, tableFilter]);

  const completionCatalog = useMemo<SqlCompletionCatalog>(() => {
    const mergedTablesByDb = selectedDb
      ? { ...tablesByDb, [selectedDb]: tables }
      : tablesByDb;
    return {
      databases,
      selectedDb,
      tablesByDb: mergedTablesByDb,
      columnsByTable,
    };
  }, [databases, selectedDb, tablesByDb, tables, columnsByTable]);

  const isSelectionAction =
    resolvedExecution.mode === 'selection' ||
    resolvedExecution.mode === 'multi_selection' ||
    resolvedExecution.mode === 'invalid_selection';

  const runButtonLabel = running
    ? t('exp.s.running')
    : isSelectionAction
      ? t('exp.d.runSelected')
      : resolvedExecution.mode === 'cursor'
        ? t('exp.d.runCursorStmt', {
            index: resolvedExecution.activeIndex + 1,
            total: resolvedExecution.totalStatements,
          })
        : t('exp.s.run');

  const result = queryOutcome?.data ?? null;
  const clipped = useMemo(() => result ? truncatedCells(result) : '', [result]);
  const target = `${activeEnv} / ${clusterId} / ${selectedDb || '—'}`;

  const querySummary = (query: SubmittedQuery, label: string, showSql = true) => (
    <div className="min-w-0 text-xs">
      <div className="query-scope">
        <strong>{label}</strong>
        <code>{query.environment} / {query.clusterId} / {query.database || t('exp.d.noDbContext')}</code>
        <span>{copy.limit} {query.limit}</span>
      </div>
      {showSql && (
        <code className="mt-1 block max-h-36 overflow-y-auto whitespace-pre-wrap [overflow-wrap:anywhere] font-mono">
          {query.sql}
        </code>
      )}
    </div>
  );

  return (
    <div className="grid grid-cols-1 xl:grid-cols-12 gap-4 items-start" data-testid="doris-sql-explorer">
      {dialog}
      <button className="catalog-toggle" aria-controls="doris-browser" aria-expanded={catalogOpen} onClick={()=>setCatalogOpen(v=>!v)}>
        <span>{t('ux.catalogPanel')} · {selectedDb || clusterId}</span><span aria-hidden>{catalogOpen?'−':'+'}</span>
      </button>
      <div id="doris-browser" data-open={catalogOpen} className="xl:col-span-3 rounded-2xl border border-slate-200/80 dark:border-slate-800 bg-white/85 dark:bg-slate-900/75 p-3.5 space-y-3 min-w-0">
        <div className="flex items-center justify-between gap-2">
          <div className="inline-flex items-center gap-1.5 text-xs font-bold text-slate-800 dark:text-slate-100 min-w-0">
            <Database className="w-3.5 h-3.5 text-amber-500 shrink-0" />
            <span className="truncate">{t('exp.d.databases')}</span>
          </div>
          <div className="flex items-center gap-2 shrink-0">
            <label className="inline-flex items-center gap-1 text-[11px] text-slate-500 dark:text-slate-400 cursor-pointer select-none">
              <input
                type="checkbox"
                checked={includeSystem}
                onChange={(e) => setIncludeSystem(e.target.checked)}
                data-testid="doris-include-system-checkbox"
                className="rounded border-slate-300 text-amber-600 focus:ring-amber-500/30"
              />
              <span>{t('exp.d.includeSystem')}</span>
            </label>
            <button
              type="button"
              onClick={() => loadDatabases(clusterId, includeSystem, { isClusterSwitch: false })}
              disabled={loadingDbs}
              aria-label={t('ux.reloadDb')} title={t('ux.reloadDb')}
              className="p-1.5 rounded-lg hover:bg-slate-100 dark:hover:bg-slate-800 text-slate-500 dark:text-slate-400"
            >
              <RefreshCw className={`w-3.5 h-3.5 ${loadingDbs ? 'animate-spin' : ''}`} />
            </button>
          </div>
        </div>

        <select
          aria-label={t('exp.d.databases')}
          value={selectedDb}
          onChange={(e) => applyDatabaseSelection(e.target.value, true)}
          data-testid="doris-database-select"
          className="w-full min-h-[38px] px-3 rounded-xl bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-700 text-xs font-mono text-slate-800 dark:text-slate-100 focus:outline-none focus:ring-2 focus:ring-amber-500/30"
        >
          <option value="">{t('exp.d.noDbContext')}</option>
          {databases.map((db) => (
            <option key={db.name} value={db.name}>
              {db.name}
              {db.system ? ` ${t('exp.d.sysTag')}` : ''}
            </option>
          ))}
        </select>

        <div className="pt-2 border-t border-slate-200/70 dark:border-slate-800/70 space-y-2.5">
          <div className="flex items-center justify-between gap-2">
            <div className="inline-flex items-center gap-1.5 text-xs font-semibold text-slate-700 dark:text-slate-200">
              <Table2 className="w-3.5 h-3.5 text-orange-500 shrink-0" />
              <span>{t('exp.d.tables')}</span>
              {selectedDb && (
                <span className="px-1.5 py-0.2 rounded-md bg-slate-100 dark:bg-slate-800 text-[10px] font-mono text-slate-500">
                  {filteredTables.length}
                </span>
              )}
            </div>
            {selectedDb && (
              <button
                type="button"
                onClick={() => loadTables(clusterId, selectedDb)}
                disabled={loadingTables}
                aria-label={t('ux.reloadTables')} title={t('ux.reloadTables')}
                className="p-1.5 rounded-lg hover:bg-slate-100 dark:hover:bg-slate-800 text-slate-500 dark:text-slate-400"
              >
                <RefreshCw className={`w-3 h-3 ${loadingTables ? 'animate-spin' : ''}`} />
              </button>
            )}
          </div>

          {selectedDb && (
            <div className="relative">
              <Search className="w-3.5 h-3.5 text-slate-400 absolute left-2.5 top-1/2 -translate-y-1/2 pointer-events-none" />
              <input
                type="text"
                aria-label={t('exp.d.searchTable')} value={tableFilter}
                onChange={(e) => setTableFilter(e.target.value)}
                placeholder={t('exp.d.searchTable')}
                data-testid="doris-table-search"
                className="w-full min-h-[34px] pl-8 pr-3 rounded-xl bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 text-xs text-slate-800 dark:text-slate-100 focus:outline-none focus:ring-2 focus:ring-amber-500/30"
              />
            </div>
          )}

          {browseError && (!selectedDb || !tables.length) ? null : !selectedDb ? (
            <div className="py-6 text-center text-xs text-slate-400">
              {databases.length === 0 && !loadingDbs ? t('exp.d.noDatabases') : t('exp.d.selectDbHint')}
            </div>
          ) : filteredTables.length === 0 && !loadingTables ? (
            <div className="py-6 text-center text-xs text-slate-400">{tableFilter?t('ux.noMatch'):t('exp.d.noTables')}</div>
          ) : (
            <div className="max-h-[440px] overflow-y-auto space-y-1.5 pr-0.5" data-testid="doris-table-list">
              {filteredTables.map((tbl) => (
                <div
                  key={tbl.name}
                  className="p-2.5 rounded-xl bg-slate-50/90 dark:bg-slate-950/60 border border-slate-200/70 dark:border-slate-800 space-y-2"
                >
                  <div className="flex items-center justify-between gap-1.5 min-w-0">
                    <span
                      title={tbl.name}
                      className="font-mono text-xs font-semibold text-slate-800 dark:text-slate-100 truncate"
                    >
                      {tbl.name}
                    </span>
                    <span className="shrink-0 px-1.5 py-0.5 rounded text-[9px] font-mono bg-amber-100/80 text-amber-800 dark:bg-amber-500/15 dark:text-amber-300">
                      {tbl.tableType === 'VIEW' ? t('exp.d.typeView') : t('exp.d.typeTable')}
                    </span>
                  </div>
                  <div className="flex flex-wrap items-center gap-1">
                    {canQuery && (<button
                      type="button"
                      onClick={() => handlePreviewTable(tbl.database, tbl.name)}
                      disabled={blocked}
                      className="min-h-[28px] px-2.5 py-1 rounded-lg bg-amber-500/10 hover:bg-amber-500/20 text-amber-700 dark:text-amber-300 text-[11px] font-medium transition"
                    >
                      {t('exp.d.previewBtn')}
                    </button>)}
                    {canQuery && (<button
                      type="button"
                      onClick={() => handleCountTable(tbl.database, tbl.name)}
                      disabled={blocked}
                      className="min-h-[28px] px-2.5 py-1 rounded-lg bg-slate-200/70 hover:bg-slate-200 dark:bg-slate-800 dark:hover:bg-slate-700 text-slate-700 dark:text-slate-300 text-[11px] font-medium transition"
                    >
                      {t('exp.d.countBtn')}
                    </button>)}
                    <button
                      type="button"
                      onClick={() => handleInspectSchema(tbl.database, tbl.name)}
                      disabled={loadingSchema}
                      className="min-h-[28px] px-2.5 py-1 rounded-lg bg-slate-200/70 hover:bg-slate-200 dark:bg-slate-800 dark:hover:bg-slate-700 text-slate-700 dark:text-slate-300 text-[11px] font-medium transition"
                    >
                      {t('exp.d.schemaBtn')}
                    </button>
                    {canQuery && (<button
                      type="button"
                      onClick={() => handleShowDdl(tbl.database, tbl.name)}
                      disabled={blocked}
                      className="min-h-[28px] px-2.5 py-1 rounded-lg bg-slate-200/70 hover:bg-slate-200 dark:bg-slate-800 dark:hover:bg-slate-700 text-slate-700 dark:text-slate-300 text-[11px] font-medium transition"
                    >
                      {t('exp.d.ddlBtn')}
                    </button>)}
                  </div>
                </div>
              ))}
            </div>
          )}
        </div>
      </div>

      {/* Center: SQL Editor (with Selection/Cursor Execution & Autocomplete), Schema Inspector & ResultGrid */}
      <div className={(historyOpen?'xl:col-span-6':'xl:col-span-9')+' query-main space-y-4 min-w-0'}>
        {browseError && <div className="explorer-warning" role="alert">
          <span>{browseError==='CATALOG_SCOPE'?scopeCopy[locale].catalog:/DORIS_JDBC_CONNECT_FAILED|jdbc|communications link/i.test(browseError)?t('ux.dorisFailed'):t('common.loadFailed')}</span>
          <button ref={retryButton} className="bd-btn" data-testid="retry-catalog" onClick={async()=>{
            if(dbsClusterId===clusterId && selectedDb)await loadTables(clusterId,selectedDb);
            else await loadDatabases(clusterId,includeSystem,{isClusterSwitch:false});
            requestAnimationFrame(()=>{
              if(document.activeElement===document.body)(retryButton.current??document.querySelector<HTMLElement>('[data-testid=doris-sql-editor]'))?.focus({preventScroll:true});
            });
          }}>{t(dbsClusterId===clusterId && selectedDb?'ux.retryTables':'ux.retryDb')}</button>
        </div>}
        <div className="rounded-2xl border border-slate-200/80 dark:border-slate-800 bg-white/85 dark:bg-slate-900/75 p-4 space-y-3">
          <div className="query-actions flex flex-wrap items-center justify-between gap-2">
            <div className="flex flex-wrap items-center gap-2">
              <h2 className="text-sm font-bold text-slate-900 dark:text-white">{t('exp.d.title')}</h2>
              <button className="ops-link" type="button" data-testid="toggle-sql-history" aria-expanded={historyOpen}
                onClick={()=>{setHistoryOpen(v=>!v);if(!historyOpen)requestAnimationFrame(()=>document.getElementById('sql-history')?.focus());}}>
                {t('ux.pageHistory')} ({history.length})
              </button>
              {result && <button type="button" className="ops-link" onClick={()=>document.getElementById('doris-sql-result')?.focus()}>{t('ux.queryResult')}</button>}
              <span className="inline-flex items-center gap-1 px-2 py-0.5 rounded-full text-[11px] font-semibold bg-emerald-50 text-emerald-700 border border-emerald-200 dark:bg-emerald-500/15 dark:text-emerald-300 dark:border-emerald-500/30">
                <ShieldCheck className="w-3 h-3" />
                {t('exp.s.readOnlyBadge')}
              </span>
              {selectedDb && (
                <span className="inline-flex items-center gap-1 px-2 py-0.5 rounded-full text-[11px] font-mono bg-amber-50 text-amber-800 border border-amber-200 dark:bg-amber-500/15 dark:text-amber-300 dark:border-amber-500/30">
                  {selectedDb}
                </span>
              )}
            </div>

            <button
              type="button"
              onClick={toggleAutocomplete}
              aria-pressed={autocompleteEnabled}
              data-testid="doris-sql-autocomplete-toggle"
              className={`min-h-[28px] px-2.5 py-1 rounded-full text-[11px] font-semibold inline-flex items-center gap-1 border transition ${
                autocompleteEnabled
                  ? 'text-sky-700 border-sky-600 dark:text-sky-300'
                  : 'bg-slate-100 text-slate-500 border-slate-200 dark:bg-slate-800 dark:text-slate-400 dark:border-slate-700'
              }`}
            >
              <Sparkles className="w-3 h-3" />
              <span>{t('exp.d.autocompleteToggle')}</span>
            </button>
          </div>

          <details className="query-examples">
            <summary><span>{t('ux.syntax')}</span> · {t('ux.executeOne')} · {t('ux.maxQuery')}</summary>
          <div className="text-sm bd-muted">
            <p>{t('exp.d.readOnlyNotice')}</p>
            <p>{t('exp.d.multiStmtHint')}</p>
          </div>

          {/* Quick Example Chips */}
          <div className="flex flex-wrap items-center gap-1.5">
            <span className="text-[11px] text-slate-400 mr-1">{t('exp.s.examples')}:</span>
            {QUICK_EXAMPLES.map((ex) => (
              <button
                key={ex}
                type="button"
                onClick={() => request('example', () => replaceEditorSql(ex))}
                className="px-2.5 py-1 rounded-lg bg-slate-100 hover:bg-amber-50 text-slate-700 hover:text-amber-800 dark:bg-slate-800 dark:hover:bg-amber-500/20 dark:text-slate-300 dark:hover:text-amber-200 text-[11px] font-mono transition max-w-full truncate"
              >
                {ex}
              </button>
            ))}
          </div>

          </details>
          <p className="query-scope"><span>{t('exp.d.currentDb')}</span> <code>{target}</code></p>
          {interrupted && <p role="status" className="bd-muted" data-testid="doris-interrupted">{copy.stopped}</p>}
          {origin ? <div role="alert" className="query-switch" data-testid="doris-rebind">
            <span>{copy.origin} <code>{origin.environment} / {origin.clusterId} / {origin.database || '—'}</code></span>
            <span>{copy.target} <strong>{target}</strong></span>
            <button type="button" className="bd-btn" data-testid="bind-doris-draft"
              disabled={loadingDbs || dbsClusterId !== clusterId || !selectedDb || !databases.some(db=>db.name===selectedDb)}
              onClick={()=>{setOrigin(undefined); setPreviousDb(undefined);}}>
              {copy.bind}
            </button>
          </div> : previousDb!==undefined && <div role="alert" className="query-switch">
            <span>{t('ux.confirmContext')} {previousDb||'—'} → {selectedDb||'—'}</span>
            <button className="bd-btn" onClick={()=>setPreviousDb(undefined)}>{t('ux.acceptContext')}</button>
          </div>}
          <DorisSqlCodeEditor
            value={sql}
            onChange={(nextVal) => {
              sqlRef.current = nextVal;
              authored.current=!!nextVal.trim();
              setSql(nextVal);
            }}
            onRunShortcut={handleRunFromEditor}
            onSelectionChange={handleSelectionChange}
            catalog={completionCatalog}
            onRequestPrefetchDb={origin ? undefined : handlePrefetchDbTables}
            onReferencedTablesChange={origin ? undefined : handlePrefetchReferencedColumns}
            autocompleteEnabled={autocompleteEnabled}
            placeholder={t('exp.d.placeholder')}
            testId="doris-sql-editor"
          />

          <div className="query-run flex flex-wrap items-center justify-between gap-2">
            <div className="flex flex-wrap items-center gap-2">
              <span className="text-[11px] font-mono text-slate-400">{t('exp.s.shortcutHint')}</span>
              <label className="inline-flex items-center gap-1.5 text-xs text-slate-500 dark:text-slate-400">
                <span>{t('ux.thisLimit')}</span>
                <select
                  value={limit}
                  onChange={(e) => setLimit(Number(e.target.value))}
                  data-testid="doris-sql-limit-select"
                  className="min-h-[32px] px-2 rounded-lg bg-slate-100 dark:bg-slate-800 border border-slate-200 dark:border-slate-700 text-xs font-mono text-slate-800 dark:text-slate-100"
                >
                  {[100, 200, 500, 1000].map((n) => (
                    <option key={n} value={n}>
                      {n}
                    </option>
                  ))}
                </select>
              </label>
            </div>

            {canQuery && (<button
              type="button"
              onClick={() => handleRunFromEditor()}
              disabled={running || blocked || previousDb!==undefined || resolvedExecution.mode === 'empty'}
              data-testid="doris-sql-run-btn"
              className="min-h-[40px] px-5 rounded-xl bg-gradient-to-r from-amber-500 to-orange-600 hover:from-amber-400 hover:to-orange-500 text-white text-xs font-semibold inline-flex items-center gap-2 shadow-sm disabled:opacity-60 transition"
            >
              <Play className="w-3.5 h-3.5 fill-current" />
              <span>{runButtonLabel}</span>
            </button>)}
          </div>
        </div>

        {/* Collapsible Table Schema Card */}
        {schemaView && (
          <div
            data-testid="doris-table-schema-card"
            className="rounded-2xl border border-amber-200/90 dark:border-amber-500/30 bg-white/90 dark:bg-slate-900/80 p-4 space-y-3"
          >
            <div className="flex items-center justify-between gap-2">
              <div className="inline-flex items-center gap-2 min-w-0">
                <Columns className="w-4 h-4 text-amber-500 shrink-0" />
                <span className="text-xs font-bold text-slate-900 dark:text-white truncate">
                  {t('exp.d.schemaModalTitle')} ·{' '}
                  <span className="font-mono text-amber-700 dark:text-amber-300">
                    {schemaView.database}.{schemaView.table}
                  </span>
                </span>
              </div>
              <button
                type="button"
                onClick={() => setSchemaView(null)}
                aria-label={t('exp.d.closeSchema')}
                className="p-1.5 rounded-lg hover:bg-slate-100 dark:hover:bg-slate-800 text-slate-400 hover:text-slate-600"
              >
                <X className="w-4 h-4" />
              </button>
            </div>
            <div className="overflow-x-auto max-h-[280px]">
              <table className="w-full text-left border-collapse text-xs font-mono">
                <thead className="bg-slate-100 dark:bg-slate-800 text-slate-700 dark:text-slate-200">
                  <tr>
                    <th className="px-2.5 py-2">{t('exp.d.colField')}</th>
                    <th className="px-2.5 py-2">{t('exp.d.colType')}</th>
                    <th className="px-2.5 py-2">{t('exp.d.colNull')}</th>
                    <th className="px-2.5 py-2">{t('exp.d.colKey')}</th>
                    <th className="px-2.5 py-2">{t('exp.d.colDefault')}</th>
                    <th className="px-2.5 py-2">{t('exp.d.colExtra')}</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-slate-100 dark:divide-slate-800">
                  {schemaView.columns.map((col) => (
                    <tr key={col.field}>
                      <td className="px-2.5 py-1.5 font-semibold text-slate-900 dark:text-amber-200">{col.field}</td>
                      <td className="px-2.5 py-1.5 text-slate-700 dark:text-slate-300">{col.type}</td>
                      <td className="px-2.5 py-1.5 text-slate-500">{col.nullable}</td>
                      <td className="px-2.5 py-1.5 text-amber-700 dark:text-amber-300">{col.key}</td>
                      <td className="px-2.5 py-1.5 text-slate-500">{col.defaultValue ?? 'NULL'}</td>
                      <td className="px-2.5 py-1.5 text-slate-500">{col.extra}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </div>
        )}

        {pendingQuery && (
          <div role="status" data-testid="doris-pending-query" className="query-switch">
            {querySummary(pendingQuery, t('exp.s.running'))}
          </div>
        )}

        {/* SQL Error Banner */}
        {sqlError && (
          <div
            role="alert" data-testid="doris-sql-error"
            className="rounded-2xl border border-rose-300 dark:border-rose-500/40 bg-rose-50 dark:bg-rose-500/10 p-4 flex items-start gap-3 text-sm text-rose-800 dark:text-rose-200"
          >
            <AlertTriangle className="w-4 h-4 shrink-0 mt-0.5" />
            <div className="space-y-0.5 min-w-0">
              <div className="font-semibold flex flex-wrap items-center gap-2">
                <span>{sqlError.mismatch?scopeCopy[locale].title:t('exp.s.error')}</span>
                {sqlError.code && (
                  <span className="px-1.5 py-0.5 rounded bg-rose-200/80 dark:bg-rose-500/25 font-mono text-[10px]">
                    {sqlError.code}
                  </span>
                )}
              </div>
              <div className="text-xs font-mono break-all">{sqlError.mismatch?scopeCopy[locale].doris : sqlError.code==='DORIS_JDBC_CONNECT_FAILED'?t('ux.dorisFailed'):sqlError.message}</div>
              {sqlError.query && querySummary(sqlError.query, copy.submitted)}
            </div>
          </div>
        )}

        {/* Atomic Query Result Summary & Grid */}
        {queryOutcome && result && (
          <div className="space-y-3" data-testid="doris-sql-result" id="doris-sql-result" tabIndex={-1}>
            <div data-testid="doris-executed-sql-banner"
              className="px-3 py-2 rounded-lg bg-slate-100 dark:bg-slate-800 text-slate-700 dark:text-slate-200">
              {querySummary(queryOutcome.query, running ? copy.previousResult : copy.result,
                running || queryOutcome.showExecutedSqlBanner || sql.trim() !== queryOutcome.query.sql)}
            </div>

            <div className="flex flex-wrap items-center justify-between gap-2">
              <div className="flex flex-wrap items-center gap-2 text-xs font-mono">
                <span className="px-2.5 py-1 rounded-lg bg-amber-50 text-amber-800 border border-amber-200 dark:bg-amber-500/15 dark:text-amber-300 dark:border-amber-500/30 font-semibold">
                  {t('exp.s.rows', { count: result.rowCount })}
                </span>
                <span className="px-2.5 py-1 rounded-lg bg-slate-100 dark:bg-slate-800 text-slate-600 dark:text-slate-300">
                  {t('exp.s.elapsed', { ms: result.elapsedMs })}
                </span>
                <span className="px-2.5 py-1 rounded-lg bg-cyan-50 text-cyan-700 border border-cyan-200 dark:bg-cyan-500/10 dark:text-cyan-300 dark:border-cyan-500/25">
                  {result.statementType}
                  {result.database ? ` · ${result.database}` : ''}
                </span>
              </div>
              <button
                type="button"
                onClick={handleCopyJson}
                className="min-h-[34px] px-3 rounded-lg bg-slate-100 dark:bg-slate-800 hover:bg-slate-200 dark:hover:bg-slate-700 text-xs inline-flex items-center gap-1.5"
              >
                {copiedJson ? <Check className="w-3.5 h-3.5 text-emerald-500" /> : <Copy className="w-3.5 h-3.5" />}
                {t('exp.s.copyJson')}
              </button>
            </div>

            {(result.truncated || clipped) && <div role="alert" data-testid="doris-truncation"
              className="rounded-xl p-3 border border-amber-300 bg-amber-50 text-amber-900 dark:bg-amber-950 dark:text-amber-100 text-sm font-semibold [overflow-wrap:anywhere]">
              {result.truncated && <p>{copy.rows(result.rows.length)}</p>}
              {clipped && <p className="max-h-28 overflow-y-auto">{copy.cells} · <code>{clipped}</code></p>}
            </div>}
            <ResultGrid
              columns={result.columns}
              rows={result.rows}
              stickyFirstColumn={result.columns.length > 1}
              onCellClick={(_rowIdx, column, value) => {
                if (value !== null && value !== undefined) {
                  previousFocusRef.current = document.activeElement as HTMLElement | null;
                  setInspectedCell({ column, value: String(value) });
                }
              }}
              testId="doris-sql-grid"
            />
          </div>
        )}
      </div>

      {/* Right Sidebar: Doris SQL History (scoped per environment & cluster) */}
      <div className="xl:col-span-3 query-history" id="sql-history" tabIndex={-1} hidden={!historyOpen}>
        <button className="ops-link float-right" type="button" onClick={()=>{setHistoryOpen(false);document.querySelector<HTMLButtonElement>('[data-testid=toggle-sql-history]')?.focus();}}>{t('common.close')}</button>
        <div className="flex items-center justify-between gap-2">
          <div className="inline-flex items-center gap-1.5 text-xs font-semibold text-slate-700 dark:text-slate-200 min-w-0">
            <History className="w-3.5 h-3.5 text-amber-500 shrink-0" />
            <span className="truncate">{t('ux.pageHistory')}</span>
            <span className="px-1.5 py-0.2 rounded bg-slate-100 dark:bg-slate-800 text-[10px] font-mono text-slate-500 truncate max-w-[100px]">
              {clusterId}
            </span>
          </div>
          {history.length > 0 && (
            <button
              type="button"
              onClick={clearHistory}
              className="text-[11px] text-slate-400 hover:text-rose-500 inline-flex items-center gap-1 shrink-0"
            >
              <Trash2 className="w-3 h-3" />
              {t('exp.s.clearHistory')}
            </button>
          )}
        </div>
        {history.length === 0 ? (
          <div className="py-8 text-center text-xs text-slate-400">{t('exp.s.noHistory')}</div>
        ) : (
          <div className="max-h-[480px] overflow-y-auto space-y-1.5 pr-0.5">
            {history.map((h, i) => (
              <button
                key={`${h.at}-${i}`}
                type="button"
                data-testid={'doris-query-history-'+i}
                onClick={() => request('history', () => {
                  if(h.database && (dbsClusterId!==clusterId || !databases.some(d=>d.name===h.database))){
                    onNotify('error',t('ux.dbGone'));return;
                  }
                  replaceEditorSql(h.sql, h.database);
                  applyDatabaseSelection(h.database,true);
                  authored.current=true;
                  setHistoryOpen(false);
                  requestAnimationFrame(()=>document.querySelector<HTMLTextAreaElement>('[data-testid=doris-sql-editor]')?.focus());
                })}
                className="w-full text-left p-2.5 rounded-xl bg-slate-50/80 hover:bg-amber-50/70 dark:bg-slate-950/60 dark:hover:bg-amber-500/15 border border-slate-200/60 dark:border-slate-800 transition"
              >
                <div className="font-mono text-xs text-slate-700 dark:text-slate-200 [overflow-wrap:anywhere]">
                  {h.preview}
                </div>
                <div className="flex items-center justify-between gap-2 text-[10px] text-slate-400 mt-1">
                  <span className="font-mono truncate">{h.database || t('exp.d.noDbContext')}</span>
                  <span className="shrink-0">{new Date(h.at).toLocaleTimeString()}</span>
                </div>
              </button>
            ))}
          </div>
        )}
      </div>

      {/* Accessible Full Cell Value Dialog with Escape & Tab Focus Containment */}
      {inspectedCell && (
        <div
          role="dialog"
          aria-modal="true"
          aria-labelledby="doris-cell-modal-title"
          className="fixed inset-0 z-50 bg-slate-950/50 backdrop-blur-xs flex items-center justify-center p-4"
          onClick={() => {
            setInspectedCell(null);
            previousFocusRef.current?.focus?.();
          }}
        >
          <div
            className="w-full max-w-2xl rounded-2xl border border-slate-200 dark:border-slate-700 bg-white dark:bg-slate-900 p-4 shadow-xl space-y-3"
            onClick={(e) => e.stopPropagation()}
          >
            <div className="flex items-center justify-between gap-2">
              <div id="doris-cell-modal-title" className="text-xs font-bold text-slate-800 dark:text-slate-100 truncate">
                {t('exp.d.cellModalTitle')} · <span className="font-mono text-amber-600">{inspectedCell.column}</span>
              </div>
              <div className="flex items-center gap-1.5">
                <button
                  ref={modalCopyBtnRef}
                  type="button"
                  onClick={async () => {
                    try {
                      await navigator.clipboard.writeText(inspectedCell.value);
                      onNotify('success', t('common.copied'));
                    } catch (err) {
                      onNotify('error', t('exp.d.copyFailed'), err instanceof Error ? err.message : undefined);
                    }
                  }}
                  className="min-h-[32px] px-2.5 py-1 rounded-lg bg-slate-100 dark:bg-slate-800 text-xs inline-flex items-center gap-1"
                >
                  <Copy className="w-3.5 h-3.5" />
                  {t('common.copy')}
                </button>
                <button
                  ref={modalCloseBtnRef}
                  type="button"
                  onClick={() => {
                    setInspectedCell(null);
                    previousFocusRef.current?.focus?.();
                  }}
                  aria-label={t('exp.d.closeCellModal')}
                  className="p-1.5 rounded-lg hover:bg-slate-100 dark:hover:bg-slate-800 text-slate-400"
                >
                  <X className="w-4 h-4" />
                </button>
              </div>
            </div>
            <pre className="max-h-[60vh] overflow-auto p-3 rounded-xl bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 text-xs font-mono text-slate-800 dark:text-slate-100 whitespace-pre-wrap break-all">
              {inspectedCell.value}
            </pre>
          </div>
        </div>
      )}
    </div>
  );
};
