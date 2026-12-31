import { matchesHBasePlan, scopeCopy } from './resultScope';
import { useQueryDraft, type SwitchQuery, type QueryNoteRef } from './useQueryDraft';
import React, { useCallback, useEffect, useState } from 'react';
import {
  Play,
  ShieldCheck,
  History,
  Trash2,
  AlertTriangle,
  Copy,
  Check,
  Cpu,
} from 'lucide-react';
import { ApiError, bdpApi, isAbortError } from '../../api/client';
import type { HBaseSqlQueryResponse } from '../../types/api';
import { useI18n } from '../../i18n/I18nContext';
import { ResultGrid } from '../../components/explorer/ResultGrid';
import { resolveTargetSql } from '../../utils/dorisSqlEditor';

const MAX_HISTORY = 20;

interface HistoryEntry {
  sql: string;
  at: number;
}

interface HBaseSqlConsoleProps {
  active?: boolean;
  note?:QueryNoteRef;
  switchRef?: React.Ref<SwitchQuery>;
  clusterId: string;
  seed: { sql: string; nonce: number } | null;
  onNotify: (type: 'success' | 'error' | 'info', title: string, detail?: string) => void;
}

const EXAMPLES = [
  'SHOW TABLES',
  'DESCRIBE dim_fx_rate',
  'SELECT * FROM dim_fx_rate LIMIT 20',
  'SELECT COUNT(*) FROM bdp_rt_feature_store',
  "SELECT * FROM dim_fx_rate WHERE rowkey = 'BTC'",
];

export const HBaseSqlConsole: React.FC<HBaseSqlConsoleProps> = ({ clusterId, seed, onNotify, switchRef, active = true, note }) => {
  const { t,locale } = useI18n();
  const [saved]=useState(()=>note?.current?.engine==='sql' && note.current.clusterId===clusterId?note.current:undefined);
  const {authored, request, dialog} = useQueryDraft(switchRef, active,!!saved);
  const [sql, setSql] = useState(saved?.sql??EXAMPLES[2]);
  React.useLayoutEffect(()=>{
    if(note)note.current=authored.current?{engine:'sql',clusterId,sql}:undefined;
  });
  const runningRequest=React.useRef<AbortController>();
  useEffect(()=>()=>runningRequest.current?.abort(),[]);
  const [selectionRange, setSelectionRange] = useState<[number, number]>([sql.length, sql.length]);
  const [running, setRunning] = useState(false);

  const replaceEditorSql = useCallback((nextSql: string) => {
    authored.current=false;
    setSql(nextSql);
    setSelectionRange([nextSql.length, nextSql.length]);
  }, [authored]);
  const [result, setResult] = useState<HBaseSqlQueryResponse | null>(null);
  const [sqlError, setSqlError] = useState<{ mismatch?: boolean; code?: string; message: string } | null>(null);
  const [historyOpen, setHistoryOpen] = useState(false);
  const [history, setHistory] = useState<HistoryEntry[]>([]);
  const [copiedJson, setCopiedJson] = useState(false);

  const runQuery = useCallback(
    async (queryText: string) => {
      const trimmed = queryText.trim();
      if (!trimmed) return;
      setRunning(true);
      setResult(null);
      setSqlError(null);
      try {
        runningRequest.current?.abort();
        const controller=new AbortController();
        runningRequest.current=controller;
        const res = await bdpApi.hbaseExecuteSql(clusterId, trimmed,undefined,controller.signal);
        if(controller.signal.aborted)return;
        if(!matchesHBasePlan(trimmed,res)){
          setSqlError({mismatch:true,message:''});
          return;
        }
        setResult(res);
        setHistory((prev) => {
          const next = [{ sql: trimmed, at: Date.now() }, ...prev.filter((h) => h.sql !== trimmed)].slice(0, MAX_HISTORY);
          return next;
        });
      } catch (err) {
        if (isAbortError(err)) return;
        setResult(null);
        if (err instanceof ApiError) {
          setSqlError({ code: err.code, message: err.message });
        } else {
          setSqlError({ message: err instanceof Error ? err.message : String(err) });
        }
      } finally {
        setRunning(false);
      }
    },
    [clusterId],
  );

  useEffect(() => {
    if (seed?.sql && !saved) {
      request('table', () => replaceEditorSql(seed.sql));
      // Opening a table prepares SQL only. Execution requires an explicit action.
    }
  }, [seed?.nonce]); // eslint-disable-line react-hooks/exhaustive-deps

  const handleCopyJson = async () => {
    if (!result) return;
    try {
      await navigator.clipboard.writeText(JSON.stringify(result.rows, null, 2));
      setCopiedJson(true);
      onNotify('success', t('common.copied'));
      setTimeout(() => setCopiedJson(false), 1500);
    } catch {
      // ignore
    }
  };

  const clearHistory = () => setHistory([]);

  return (
    <div className="grid grid-cols-1 xl:grid-cols-12 gap-4 items-start">
      {dialog}
      {/* Main SQL Editor + Results */}
      <div className={(historyOpen?'xl:col-span-9':'xl:col-span-12')+' space-y-4 min-w-0'}>
        <div className="rounded-2xl border border-slate-200/80 dark:border-slate-800 bg-white/85 dark:bg-slate-900/75 p-4 space-y-3">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div className="flex flex-wrap items-center gap-2">
              <h2 className="text-sm font-bold text-slate-900 dark:text-white">{t('exp.s.title')}</h2>
              <button className="ops-link" type="button" data-testid="toggle-sql-history" aria-expanded={historyOpen}
                onClick={()=>{setHistoryOpen(v=>!v);if(!historyOpen)requestAnimationFrame(()=>document.getElementById('sql-history')?.focus());}}>
                {t('ux.pageHistory')} ({history.length})
              </button>
              {result && <button type="button" className="ops-link" onClick={()=>document.getElementById('hbase-sql-result')?.focus()}>{t('ux.queryResult')}</button>}
              <span className="inline-flex items-center gap-1 px-2 py-0.5 rounded-full text-[11px] font-semibold bg-emerald-50 text-emerald-700 border border-emerald-200 dark:bg-emerald-500/15 dark:text-emerald-300 dark:border-emerald-500/30">
                <ShieldCheck className="w-3 h-3" />
                {t('exp.s.readOnlyBadge')}
              </span>
            </div>
            <span className="text-[11px] text-slate-500 dark:text-slate-400">{t('exp.s.utf8Notice')}</span>
          </div>

          <details className="query-examples">
            <summary><span>{t('ux.syntax')}</span> · {t('ux.executeOne')}</summary>
          <div className="flex flex-wrap items-center gap-1.5">
            <span className="text-[11px] text-slate-400 mr-1">{t('exp.s.examples')}:</span>
            {EXAMPLES.map((ex) => (
              <button
                key={ex}
                type="button"
                onClick={() => request('example', () => replaceEditorSql(ex))}
                className="px-2.5 py-1 rounded-lg bg-slate-100 hover:bg-indigo-50 text-slate-700 hover:text-indigo-700 dark:bg-slate-800 dark:hover:bg-indigo-500/20 dark:text-slate-300 dark:hover:text-indigo-200 text-[11px] font-mono transition"
              >
                {ex}
              </button>
            ))}
          </div>

          </details>
          <textarea
            rows={5}
            value={sql}
            onChange={(e) => {
              const next = e.target.value;
              const pos = e.target.selectionStart ?? next.length;
              authored.current=!!next.trim();
              setSql(next);
              setSelectionRange([pos, pos]);
            }}
            onSelect={(e) => setSelectionRange([e.currentTarget.selectionStart ?? 0, e.currentTarget.selectionEnd ?? 0])}
            onClick={(e) => setSelectionRange([e.currentTarget.selectionStart ?? 0, e.currentTarget.selectionEnd ?? 0])}
            onKeyUp={(e) => setSelectionRange([e.currentTarget.selectionStart ?? 0, e.currentTarget.selectionEnd ?? 0])}
            onKeyDown={(e) => {
              if ((e.ctrlKey || e.metaKey) && e.key === 'Enter') {
                e.preventDefault();
                const target = resolveTargetSql(
                  sql,
                  e.currentTarget.selectionStart ?? selectionRange[0],
                  e.currentTarget.selectionEnd ?? selectionRange[1],
                );
                if (target.mode === 'invalid_selection') {
                  setSqlError({ code: 'EMPTY_SELECTION', message: t('exp.d.errEmptySelection') });
                } else if (target.mode === 'multi_selection') {
                  setSqlError({ code: 'MULTI_STATEMENT_SELECTION', message: t('exp.d.errMultiSelection') });
                } else if (target.executableSql) {
                  runQuery(target.executableSql);
                }
              }
            }}
            placeholder={t('exp.s.placeholder')}
            data-testid="hbase-sql-editor"
            spellCheck={false}
            autoCorrect="off"
            autoCapitalize="off"
            className="w-full p-3.5 rounded-xl bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-700 font-mono text-xs sm:text-sm text-slate-900 dark:text-slate-100 focus:outline-none focus:ring-2 focus:ring-indigo-500/30"
          />

          <div className="flex flex-wrap items-center justify-between gap-2">
            <span className="text-[11px] font-mono text-slate-400">{t('exp.s.shortcutHint')}</span>
            <button
              type="button"
              onClick={() => {
                const target = resolveTargetSql(sql, selectionRange[0], selectionRange[1]);
                if (target.mode === 'invalid_selection') {
                  setSqlError({ code: 'EMPTY_SELECTION', message: t('exp.d.errEmptySelection') });
                } else if (target.mode === 'multi_selection') {
                  setSqlError({ code: 'MULTI_STATEMENT_SELECTION', message: t('exp.d.errMultiSelection') });
                } else if (target.executableSql) {
                  runQuery(target.executableSql);
                }
              }}
              disabled={running || resolveTargetSql(sql, selectionRange[0], selectionRange[1]).mode === 'empty'}
              data-testid="hbase-sql-run-btn"
              className="min-h-[40px] px-5 rounded-xl bg-gradient-to-r from-indigo-600 to-violet-600 hover:from-indigo-500 hover:to-violet-500 text-white text-xs font-semibold inline-flex items-center gap-2 shadow-sm disabled:opacity-60 transition"
            >
              <Play className="w-3.5 h-3.5 fill-current" />
              {running
                ? t('exp.s.running')
                : selectionRange[0] !== selectionRange[1]
                  ? t('exp.d.runSelected')
                  : t('exp.s.run')}
            </button>
          </div>
        </div>

        {/* Error Banner */}
        {sqlError && (
          <div
            role="alert" data-testid="hbase-sql-error"
            className="rounded-2xl border border-rose-300 dark:border-rose-500/40 bg-rose-50 dark:bg-rose-500/10 p-4 flex items-start gap-3 text-sm text-rose-800 dark:text-rose-200"
          >
            <AlertTriangle className="w-4 h-4 shrink-0 mt-0.5" />
            <div className="space-y-0.5 min-w-0">
              <div className="font-semibold flex items-center gap-2">
                <span>{sqlError.mismatch?scopeCopy[locale].title:t('exp.s.error')}</span>
                {sqlError.code && (
                  <span className="px-1.5 py-0.5 rounded bg-rose-200/80 dark:bg-rose-500/25 font-mono text-[10px]">
                    {sqlError.code}
                  </span>
                )}
              </div>
              <div className="text-xs font-mono break-all">{sqlError.mismatch?scopeCopy[locale].hbase : sqlError.message}</div>
            </div>
          </div>
        )}

        {/* Result & Plan Summary */}
        {result && (
          <div id="hbase-sql-result" tabIndex={-1} className="space-y-3" data-testid="hbase-sql-result">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div className="flex flex-wrap items-center gap-2 text-xs font-mono">
                <span className="px-2.5 py-1 rounded-lg bg-indigo-50 text-indigo-700 border border-indigo-200 dark:bg-indigo-500/15 dark:text-indigo-300 dark:border-indigo-500/30 font-semibold">
                  {t('exp.s.rows', { count: result.rowCount })}
                </span>
                <span className="px-2.5 py-1 rounded-lg bg-slate-100 dark:bg-slate-800 text-slate-600 dark:text-slate-300">
                  {t('exp.s.elapsed', { ms: result.elapsedMs })}
                </span>
                {result.plan && (
                  <span className="inline-flex items-center gap-1 px-2.5 py-1 rounded-lg bg-cyan-50 text-cyan-700 border border-cyan-200 dark:bg-cyan-500/10 dark:text-cyan-300 dark:border-cyan-500/25">
                    <Cpu className="w-3 h-3" />
                    {t('exp.s.plan')}: {String(result.plan.operation || result.statementType)}
                  </span>
                )}
                {result.truncated && (
                  <span className="px-2.5 py-1 rounded-lg bg-amber-50 text-amber-700 border border-amber-200 dark:bg-amber-500/15 dark:text-amber-300 dark:border-amber-500/30">
                    {t('exp.s.truncated')}
                  </span>
                )}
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

            <ResultGrid
              columns={result.columns}
              rows={result.rows}
              stickyFirstColumn={result.columns[0] === 'rowkey' || result.columns[0] === 'table'}
              testId="hbase-sql-grid"
            />
          </div>
        )}
      </div>

      {/* History Sidebar */}
      <div className="xl:col-span-3 query-history" id="sql-history" tabIndex={-1} hidden={!historyOpen}>
        <button className="ops-link float-right" type="button" onClick={()=>{setHistoryOpen(false);document.querySelector<HTMLButtonElement>('[data-testid=toggle-sql-history]')?.focus();}}>{t('common.close')}</button>
        <div className="flex items-center justify-between">
          <div className="inline-flex items-center gap-1.5 text-xs font-semibold text-slate-700 dark:text-slate-200">
            <History className="w-3.5 h-3.5 text-indigo-500" />
            {t('ux.pageHistory')}
          </div>
          {history.length > 0 && (
            <button
              type="button"
              onClick={clearHistory}
              className="text-[11px] text-slate-400 hover:text-rose-500 inline-flex items-center gap-1"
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
                data-testid={'hbase-query-history-'+i}
                onClick={() => request('history', () => {
                  replaceEditorSql(h.sql);
                  setHistoryOpen(false);
                  requestAnimationFrame(()=>document.querySelector<HTMLTextAreaElement>('[data-testid=hbase-sql-editor]')?.focus());
                })}
                className="w-full text-left p-2.5 rounded-xl bg-slate-50/80 hover:bg-indigo-50/70 dark:bg-slate-950/60 dark:hover:bg-indigo-500/15 border border-slate-200/60 dark:border-slate-800 transition"
              >
                <div className="font-mono text-[11px] text-slate-700 dark:text-slate-200 line-clamp-2 break-all">
                  {h.sql}
                </div>
                <div className="text-[10px] text-slate-400 mt-1">{new Date(h.at).toLocaleTimeString()}</div>
              </button>
            ))}
          </div>
        )}
      </div>
    </div>
  );
};
