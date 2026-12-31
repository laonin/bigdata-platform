import { matchesHBaseNamespace, scopeCopy } from './resultScope';
import { usePermission } from '../../security/PermissionGate';
import React, { useCallback, useEffect, useMemo, useState } from 'react';
import { createPortal } from 'react-dom';
import { Search, RefreshCw, TerminalSquare, X, ChevronRight, RotateCcw } from 'lucide-react';
import { bdpApi, isAbortError } from '../../api/client';
import type {
  HBaseNamespaceInfo,
  HBaseRowPageResponse,
  HBaseTableDetail,
  HBaseTableSummary,
} from '../../types/api';
import { useI18n } from '../../i18n/I18nContext';
import { useModalBehavior } from '../../hooks/useModalBehavior';
import { HBaseRows } from './HBaseRows';
import { binaryKeyHex, hbaseCopy } from './hbaseDisplay';
import { ValueViewer } from '../../components/explorer/ValueViewer';

interface HBaseExplorerProps {
  clusterId: string;
  onOpenInSql: (tableName: string) => void;
  onNotify: (type: 'success' | 'error' | 'info', title: string, detail?: string) => void;
}

export const HBaseExplorer: React.FC<HBaseExplorerProps> = ({ clusterId, onOpenInSql, onNotify }) => {
  const { act } = usePermission();
  const { t, locale } = useI18n();
  const copy = hbaseCopy[locale];
  const [family,setFamily] = useState('');
  const [hex,setHex] = useState(false);
  const [namespaces, setNamespaces] = useState<HBaseNamespaceInfo[]>([]);
  const [selectedNs, setSelectedNs] = useState<string>('');
  const [tables, setTables] = useState<HBaseTableSummary[]>([]);
  const [tableFilter, setTableFilter] = useState('');
  const [selectedTable, setSelectedTable] = useState('');
  const [subTab, setSubTab] = useState<'data' | 'schema'>('data');
  const [detail, setDetail] = useState<HBaseTableDetail | null>(null);
  const [rowPage, setRowPage] = useState<HBaseRowPageResponse | null>(null);
  const [prefix, setPrefix] = useState('');
  const [startRow, setStartRow] = useState('');
  const [limit, setLimit] = useState(50);
  const [loading, setLoading] = useState(false);

  const [cellModal, setCellModal] = useState<{
    rowkey: string;
    rowkeyBinary: boolean;
    column: string;
    value: string;
    ts?: number;
    binary?: boolean;
    truncated?: boolean;
    originalBytes?: number;
  } | null>(null);
  const cellModalRef = useModalBehavior(Boolean(cellModal), () => setCellModal(null));

  const preview = cellModal?.column === 'rowkey'
    ? binaryKeyHex(cellModal.rowkey, cellModal.rowkeyBinary) : undefined;
  const inventorySeq = React.useRef(0);
  const request = React.useRef<AbortController>();
  const pageStatus=React.useRef<HTMLSpanElement>(null);
  // Focus the new page when it commits, never on a later animation frame.
  // A user may already have moved back to Next by the time that frame runs.
  const pageFocus=React.useRef<{page:HBaseRowPageResponse; trigger:Element|null; signal:AbortSignal}>();
  React.useLayoutEffect(()=>{
    const pending=pageFocus.current;
    if(!pending || pending.page!==rowPage)return;
    pageFocus.current=undefined;
    const focused=document.activeElement;
    if(!pending.signal.aborted && (focused===document.body || focused===pending.trigger)){
      pageStatus.current?.focus();
    }
  },[rowPage]);
  const [catalog,setCatalog]=useState(false);
  const [trail,setTrail]=useState<string[]>([]);
  const pageNumber=trail.length+1;
  const [rowError,setRowError] = useState<'scan'|'mismatch'>();
  const [inventoryError,setInventoryError] = useState<false|'read'|'scope'>(false);
  const [inventoryLoading,setInventoryLoading] = useState(false);

  const resetRows = () => {
    request.current?.abort();
    setCellModal(null);
    pageFocus.current=undefined;
    setRowPage(null);
    setTrail([]);
    setRowError(undefined);
    setLoading(false);
  };
  const loadNamespacesAndTables = useCallback(async () => {
    const seq=++inventorySeq.current;
    setInventoryError(false);
    setInventoryLoading(true);
    try {
      const [ns, ts] = await Promise.all([
        bdpApi.hbaseNamespaces(clusterId),
        bdpApi.hbaseTables(clusterId, selectedNs || undefined),
      ]);
      if(seq!==inventorySeq.current)return;
      if(selectedNs && ts.some(row=>!matchesHBaseNamespace(row?.name,row?.namespace,selectedNs))){
        setInventoryError('scope');
        setTables([]);
        setSelectedTable('');
        return;
      }
      setNamespaces(ns);
      setTables(ts);
      setSelectedTable(prev => prev && ts.some(item => item.name === prev) ? prev : ts[0]?.name || '');
    } catch (err) {
      if (seq===inventorySeq.current && !isAbortError(err)) {
        setInventoryError('read');
        setTables([]);
        setSelectedTable('');
        onNotify('error', 'HBase', err instanceof Error ? err.message : String(err));
      }
    } finally {
      if(seq===inventorySeq.current)setInventoryLoading(false);
    }
  }, [clusterId, selectedNs, onNotify]);

  useEffect(() => {
    void loadNamespacesAndTables();
    return ()=>{inventorySeq.current++};
  }, [loadNamespacesAndTables]);

  // A continuation belongs to one filter snapshot. Never parse a displayed row key.
  const loadRows = async (pages:string[]=[], firstKey=startRow, scanPrefix=prefix) => {
    const cursor=pages[pages.length-1];
    if (!selectedTable) return;
    const paging=cursor!==undefined||pageNumber>1;
    const trigger=document.activeElement;
    request.current?.abort();
    const ctrl=new AbortController();
    request.current=ctrl;
    setLoading(true);
    setRowError(undefined);
    setCellModal(null);

    try {
      const range=cursor===undefined ? {startRow:firstKey||undefined} : {cursor};
      const page=await bdpApi.hbaseBrowseRows(clusterId,selectedTable,{
        ...range, prefix:scanPrefix||undefined, limit,
      },ctrl.signal);
      if(ctrl.signal.aborted)return;
      if (page.table !== selectedTable) {
        setRowError('mismatch');
        return;
      }
      // A user can reopen the previous page's cell while awaiting the response.
      setCellModal(null);
      pageFocus.current=paging ? {page,trigger,signal:ctrl.signal} : undefined;
      setRowPage(page);
      setTrail(pages);
    } catch(err) {
      if(ctrl.signal.aborted||isAbortError(err))return;
      setRowError('scan');
      onNotify('error',selectedTable,err instanceof Error?err.message:String(err));
    } finally {
      if(!ctrl.signal.aborted)setLoading(false);
    }
  };

  // Inventory refresh can select a different table without a click. Clear the
  // former table's rows and scan inputs before painting the new heading.
  React.useLayoutEffect(()=>{
    let current=true;
    resetRows();
    setStartRow('');
    setPrefix('');
    setDetail(null);
    setFamily('');
    if(selectedTable){
      void bdpApi.hbaseTableDetail(clusterId,selectedTable).then(data=>{
        if(current && data.name === selectedTable)setDetail(data);
      }).catch(err=>{
        if(current&&!isAbortError(err))onNotify('error',selectedTable,err instanceof Error?err.message:String(err));
      });
      void loadRows(undefined,'','');
    }
    return ()=>{current=false;request.current?.abort()};
  },[selectedTable,clusterId]);

  const filteredTables = useMemo(() => {
    const q = tableFilter.trim().toLowerCase();
    return q ? tables.filter((item) => item.name.toLowerCase().includes(q)) : tables;
  }, [tables, tableFilter]);

  const families = tables.find(table => table.name === selectedTable)?.columnFamilies ?? [];
  const visibleFamily = families.includes(family) ? family : '';

  const handleCellClick = (rIdx: number, col: string) => {
    if (!rowPage) return;
    const row = rowPage.rows[rIdx];
    if (!row) return;
    setHex(false);
    if (col === 'rowkey') {
      setCellModal({ rowkey: row.rowkey, rowkeyBinary: row.rowkeyBinary, column: 'rowkey', value: row.rowkey, binary: row.rowkeyBinary });
      return;
    }
    const cell = row.cells[col];
    if (cell) {
      setCellModal({
        rowkey: row.rowkey,
        rowkeyBinary: row.rowkeyBinary,
        column: col,
        value: cell.value,
        ts: cell.timestamp,
        binary: cell.binary,
        truncated: cell.truncated,
        originalBytes: cell.originalBytes,
      });
    }
  };

  return (
    <div className="hb-workspace">
      <button type="button" data-testid="hb-catalog" className="hb-toggle" aria-controls="hb-tables" aria-expanded={catalog||!selectedTable} disabled={!selectedTable}
        onClick={()=>setCatalog(!catalog)}>{t('ux.tableList')} ({tables.length}) <span aria-hidden>{catalog?'−':'+'}</span></button>
      {/* Table Sidebar */}
      <div id="hb-tables" className="hb-directory" data-open={catalog||!selectedTable}
        onKeyDown={e=>{if(e.key==='Escape'&&catalog){setCatalog(false);document.querySelector<HTMLButtonElement>('[data-testid=hb-catalog]')?.focus()}}}>
        <select
          aria-label={t('exp.h.namespaces')}
          value={selectedNs}
          onChange={(e) => {inventorySeq.current++;resetRows();setTables([]);setSelectedTable('');setSelectedNs(e.target.value)}}
          className="w-full min-h-[36px] px-2.5 rounded-xl bg-slate-50 dark:bg-slate-800 border border-slate-200 dark:border-slate-700 text-xs"
        >
          <option value="">{t('exp.h.allNamespaces')}</option>
          {namespaces.map((ns) => (
            <option key={ns.name} value={ns.name}>
              {ns.name}
            </option>
          ))}
        </select>
        <div className="flex items-center gap-2">
          <div className="relative flex-1">
            <Search className="w-3.5 h-3.5 text-slate-400 absolute left-2.5 top-1/2 -translate-y-1/2" />
            <input
              type="text"
              value={tableFilter}
              aria-label={t('exp.h.searchTable')}
              onChange={(e) => setTableFilter(e.target.value)}
              placeholder={t('exp.h.searchTable')}
              className="w-full min-h-[36px] pl-8 pr-3 rounded-xl bg-slate-50 dark:bg-slate-800 border border-slate-200 dark:border-slate-700 text-xs"
            />
          </div>
          <button
            type="button"
            onClick={loadNamespacesAndTables} aria-label={t('common.refresh')} disabled={inventoryLoading}
            className="min-h-[36px] min-w-[36px] rounded-xl bg-slate-100 dark:bg-slate-800 flex items-center justify-center text-slate-500 hover:text-slate-900 dark:hover:text-white"
          >
            <RefreshCw className="w-3.5 h-3.5" />
          </button>
        </div>

        <div className="hb-table-list">
          {inventoryError ? <p role="alert">{inventoryError==='scope'?scopeCopy[locale].namespace:t('ux.hbaseCatalogError')}</p> : inventoryLoading ? <p role="status">{t('common.loading')}</p> : filteredTables.length === 0 ? (
            <div className="py-8 text-center text-xs text-slate-400">{t('exp.h.noTables')}</div>
          ) : (
            filteredTables.map((tb) => {
              const active = tb.name === selectedTable;
              return (
                <button
                  key={tb.name}
                  type="button"
                  aria-pressed={active} title={tb.name}
                  onClick={() => {
                    if(selectedTable!==tb.name){resetRows();setSelectedTable(tb.name)}
                    setSubTab('data');setCatalog(false);
                    requestAnimationFrame(()=>document.querySelector<HTMLInputElement>('[data-testid=hbase-prefix]')?.focus());
                  }}
                  data-testid={`hbase-table-${tb.name}`}
                  className={`w-full text-left px-3 py-2.5 rounded-xl border transition ${
                    active
                      ? 'bg-emerald-50 border-emerald-200 dark:bg-emerald-500/15 dark:border-emerald-500/30'
                      : 'border-transparent hover:bg-slate-50 dark:hover:bg-slate-800/60'
                  }`}
                >
                  <div className="flex items-center justify-between gap-2">
                    <span className="text-xs font-mono font-semibold text-slate-800 dark:text-slate-100 truncate">
                      {tb.name}
                    </span>
                    <span
                      className={`w-2 h-2 rounded-full shrink-0 ${
                        tb.enabled ? 'bg-emerald-500' : 'bg-slate-400'
                      }`}
                    />
                  </div>
                  <div className="mt-1 flex items-center gap-2 text-[10px] font-mono text-slate-500 dark:text-slate-400 truncate">
                    <span>CF: {tb.columnFamilies.join(', ')}</span>
                    <span>· R:{tb.regionCount}</span>
                  </div>
                </button>
              );
            })
          )}
        </div>
      </div>

      {/* Table Detail & Rows */}
      <div className="hb-data">
        {!selectedTable ? (
          <div className="py-16 text-center text-sm text-slate-500">{!inventoryError&&!inventoryLoading&&t('exp.h.selectTable')}</div>
        ) : (
          <>
            <div className="hb-heading">
              <div className="min-w-0">
                <div className="flex items-center gap-2">
                  <h2 className="text-base font-bold font-mono text-slate-900 dark:text-white truncate">
                    {selectedTable}
                  </h2>
                  {detail && (
                    <span
                      className={`px-2 py-0.5 rounded-full text-[10px] font-semibold ${
                        detail.enabled
                          ? 'bg-emerald-100 text-emerald-700 dark:bg-emerald-500/20 dark:text-emerald-300'
                          : 'bg-slate-200 text-slate-600 dark:bg-slate-800 dark:text-slate-400'
                      }`}
                    >
                      {detail.enabled ? t('exp.h.enabled') : t('exp.h.disabled')}
                    </span>
                  )}
                </div>
              </div>
              <div className="flex flex-wrap items-center gap-1.5">
                <button
                  type="button"
                  onClick={() => setSubTab('data')}
                  aria-pressed={subTab==='data'} data-testid="hbase-tab-data"
                  className={`min-h-[34px] px-3 rounded-lg text-xs font-medium transition ${
                    subTab === 'data'
                      ? 'bg-emerald-600 text-white shadow-sm'
                      : 'bg-slate-100 dark:bg-slate-800 text-slate-600 dark:text-slate-300'
                  }`}
                >
                  {t('exp.h.data')}
                </button>
                <button
                  type="button"
                  onClick={() => setSubTab('schema')}
                  aria-pressed={subTab==='schema'} data-testid="hbase-tab-schema"
                  className={`min-h-[34px] px-3 rounded-lg text-xs font-medium transition ${
                    subTab === 'schema'
                      ? 'bg-emerald-600 text-white shadow-sm'
                      : 'bg-slate-100 dark:bg-slate-800 text-slate-600 dark:text-slate-300'
                  }`}
                >
                  {t('exp.h.schema')}
                </button>
                {act('explorer:hbase:sql') && (<button
                  type="button"
                  onClick={() => onOpenInSql(selectedTable)}
                  data-testid="hbase-open-sql-btn"
                  className="min-h-[34px] px-3 rounded-lg text-xs font-semibold bg-indigo-50 text-indigo-700 border border-indigo-200 dark:bg-indigo-500/15 dark:text-indigo-300 dark:border-indigo-500/30 inline-flex items-center gap-1.5"
                >
                  <TerminalSquare className="w-3.5 h-3.5" />
                  {t('exp.h.openInSql')}
                </button>)}
              </div>
            </div>

            {subTab === 'data' && (
              <div className="space-y-3">
                <div className="hb-filters">
                  <label className="block text-[11px] text-slate-500">
                    {t('exp.h.prefix')}
                    <input
                      type="text"
                      value={prefix}
                      data-testid="hbase-prefix" onChange={(e) => {resetRows();setPrefix(e.target.value)}}
                      onKeyDown={(e) => e.key === 'Enter' && loadRows()}
                      className="mt-1 w-full min-h-[36px] px-2.5 rounded-lg bg-slate-50 dark:bg-slate-800 border border-slate-200 dark:border-slate-700 font-mono text-xs"
                    />
                  </label>
                  <label className="block text-[11px] text-slate-500">
                    {t('exp.h.startRow')}
                    <input
                      type="text"
                      value={startRow}
                      data-testid="hbase-start" onChange={(e) => {resetRows();setStartRow(e.target.value)}}
                      onKeyDown={(e) => e.key === 'Enter' && loadRows()}
                      className="mt-1 w-full min-h-[36px] px-2.5 rounded-lg bg-slate-50 dark:bg-slate-800 border border-slate-200 dark:border-slate-700 font-mono text-xs"
                    />
                  </label>
                  <label className="block text-[11px] text-slate-500">
                    {t('exp.k.limit')}
                    <input
                      type="number"
                      min={1}
                      max={200}
                      value={limit}
                      data-testid="hbase-limit" onChange={(e) => {resetRows();setLimit(Math.max(1, Math.min(200, Math.floor(Number(e.target.value)) || 50)))}}
                      className="mt-1 w-full min-h-[36px] px-2.5 rounded-lg bg-slate-50 dark:bg-slate-800 border border-slate-200 dark:border-slate-700 font-mono text-xs"
                    />
                  </label>
                  <button
                    type="button"
                    data-testid="hbase-search" onClick={() => loadRows()}
                    disabled={loading}
                    className="min-h-[36px] px-3 rounded-xl hover:brightness-95 text-xs font-semibold inline-flex items-center justify-center gap-1.5 disabled:opacity-60"
                  >
                    <RefreshCw className={`w-3.5 h-3.5 ${loading ? 'animate-spin' : ''}`} />
                    {t('exp.k.fetch')}
                  </button>
                </div>

                {families.length > 0 && <label className="hb-family">
                  {copy.family}
                  <select data-testid="hbase-family" value={visibleFamily} onChange={e=>setFamily(e.target.value)}>
                    <option value="">{copy.all}</option>
                    {families.map(name=><option key={name} value={name}>{name}</option>)}
                  </select>
                </label>}
                {rowError&&<p role="alert">{rowError==='mismatch'?copy.mismatch:t(rowPage?'ux.nextFailed':'ux.scanFailed')}</p>}
                {rowPage?.hasMore&&!rowPage.nextCursor&&<p role="alert">{t('ux.cursorMissing')}</p>}
                <HBaseRows key={pageNumber+':'+visibleFamily} page={rowPage} family={visibleFamily}
                  onOpen={handleCellClick}
                  emptyText={t(rowPage?'exp.h.noRows':loading?'common.loading':'ux.scanPending')}
                />

                <div className="hb-pager">
                  <span role="status" ref={pageStatus} tabIndex={-1}>
                    {rowPage ? t('ux.hbasePage',{page:pageNumber,count:rowPage.rows.length})+' · '+rowPage.elapsedMs+' ms' : ''}
                  </span>
                  <div className="flex items-center gap-2">
                    <button
                      type="button"
                      data-testid="hbase-first" disabled={loading||pageNumber===1}
                      onClick={() => loadRows()}
                      className="min-h-[40px] px-3 rounded-lg bg-slate-100 dark:bg-slate-800 inline-flex items-center gap-1 hover:bg-slate-200 dark:hover:bg-slate-700 disabled:opacity-55"
                    >
                      <RotateCcw className="w-3 h-3" />
                      {t('exp.h.firstPage')}
                    </button>
                    {pageNumber>1&&<button type="button" disabled={loading} data-testid="hbase-prev"
                      onClick={()=>loadRows(trail.slice(0,-1))}>{t('ux.previousRows')}</button>}
                    {rowPage?.hasMore && rowPage.nextCursor && (
                      <button
                        type="button"
                        data-testid="hbase-next" disabled={loading}
                        onClick={() => {if(rowPage.nextCursor)void loadRows([...trail,rowPage.nextCursor])}}
                        className="min-h-[40px] px-3 rounded-lg bg-emerald-600 text-white font-semibold inline-flex items-center gap-1"
                      >
                        {t('exp.h.nextPage')}
                        <ChevronRight className="w-3.5 h-3.5" />
                      </button>
                    )}
                  </div>
                </div>
              </div>
            )}

            {subTab === 'schema' && detail && (
              <div className="space-y-4">
                <div>
                  <h3 className="text-xs font-semibold uppercase tracking-wide text-slate-500 mb-2">
                    {t('exp.h.columnFamilies')}
                  </h3>
                  <div className="overflow-x-auto rounded-xl border border-slate-200 dark:border-slate-800">
                    <table className="w-full text-xs text-left font-mono">
                      <thead className="bg-slate-50 dark:bg-slate-800/70 text-slate-500">
                        <tr>
                          <th className="px-3 py-2">CF</th>
                          <th className="px-3 py-2">{t('exp.h.maxVersions')}</th>
                          <th className="px-3 py-2">{t('exp.h.ttl')}</th>
                          <th className="px-3 py-2">{t('exp.h.compression')}</th>
                          <th className="px-3 py-2">{t('exp.h.bloomFilter')}</th>
                          <th className="px-3 py-2">{t('exp.h.inMemory')}</th>
                          <th className="px-3 py-2">{t('exp.h.blockCache')}</th>
                        </tr>
                      </thead>
                      <tbody className="divide-y divide-slate-100 dark:divide-slate-800">
                        {detail.columnFamilies.map((cf) => (
                          <tr key={cf.name}>
                            <td className="px-3 py-2 font-semibold text-emerald-600 dark:text-emerald-300">{cf.name}</td>
                            <td className="px-3 py-2">{cf.maxVersions}</td>
                            <td className="px-3 py-2">{cf.timeToLive}</td>
                            <td className="px-3 py-2">{cf.compression}</td>
                            <td className="px-3 py-2">{cf.bloomFilter}</td>
                            <td className="px-3 py-2">{String(cf.inMemory)}</td>
                            <td className="px-3 py-2">{String(cf.blockCacheEnabled)}</td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  </div>
                </div>
                <div>
                  <h3 className="text-xs font-semibold uppercase tracking-wide text-slate-500 mb-2">
                    {t('exp.h.regions')} ({detail.regions.length})
                  </h3>
                  <div className="overflow-x-auto rounded-xl border border-slate-200 dark:border-slate-800">
                    <table className="w-full text-xs text-left font-mono">
                      <thead className="bg-slate-50 dark:bg-slate-800/70 text-slate-500">
                        <tr>
                          <th className="px-3 py-2">Encoded</th>
                          <th className="px-3 py-2">{t('exp.h.startKey')}</th>
                          <th className="px-3 py-2">{t('exp.h.endKey')}</th>
                        </tr>
                      </thead>
                      <tbody className="divide-y divide-slate-100 dark:divide-slate-800">
                        {detail.regions.map((rg) => (
                          <tr key={rg.encodedName}>
                            <td className="px-3 py-2 font-semibold">{rg.encodedName}</td>
                            <td className="px-3 py-2 text-slate-500">{rg.startKey || '(start)'}</td>
                            <td className="px-3 py-2 text-slate-500">{rg.endKey || '(end)'}</td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  </div>
                </div>
              </div>
            )}
          </>
        )}
      </div>

      {/* Cell Detail Modal */}
      {cellModal &&
        createPortal(
          <div
            className="fixed inset-0 z-50 bg-slate-900/50 dark:bg-black/70 backdrop-blur-sm flex items-center justify-center p-4"
            role="dialog"
            aria-modal="true" aria-label={t('exp.h.cellDetail')}
            onClick={() => setCellModal(null)}
          >
            <div
              ref={cellModalRef}
              onClick={(e) => e.stopPropagation()}
              className="hb-detail w-full max-w-xl max-h-[90dvh] overflow-auto rounded-2xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-700 p-5 space-y-3 shadow-2xl"
            >
              <div className="flex items-center justify-between gap-2">
                <h3 className="text-sm font-bold text-slate-900 dark:text-white">{t('exp.h.cellDetail')}</h3>
                <button type="button" aria-label={t('common.close')} onClick={() => setCellModal(null)} className="p-1.5 rounded-lg hover:bg-slate-100 dark:hover:bg-slate-800">
                  <X className="w-4 h-4" />
                </button>
              </div>
              <div className="text-xs font-mono space-y-1 text-slate-600 dark:text-slate-300 break-all">
                <div className="max-h-24 overflow-auto whitespace-pre-wrap">
                  <strong>{t('exp.h.rowkey')}{cellModal.rowkeyBinary && ' · '+t('exp.h.binary')}:</strong> {cellModal.rowkey}
                </div>
                <div><strong>{copy.column}:</strong> {cellModal.column}</div>
                {cellModal.ts !== undefined && (
                  <div><strong>{t('exp.h.cellTs')}:</strong> {new Date(cellModal.ts).toISOString()} ({cellModal.ts})</div>
                )}
              </div>
              {cellModal.column==='rowkey' && cellModal.binary && <>
                {preview && <div className="flex flex-wrap gap-2 text-sm">
                  {[false,true].map(mode=><button type="button" key={String(mode)}
                    aria-pressed={hex===mode} data-testid={mode?'hbase-hex':'hbase-display'}
                    className="px-3 py-2 rounded border aria-pressed:bg-sky-700 aria-pressed:text-white"
                    onClick={()=>setHex(mode)}>{mode?copy.hex:copy.display}</button>)}
                </div>}
                <p className="bd-muted">{preview ? copy.preview : copy.unavailable}</p>
              </>}
              {!cellModal.value.trim() && <p className="text-sm">{cellModal.value ? copy.spaces : copy.empty}</p>}
              <ValueViewer key={String(hex)}
                text={hex && preview ? preview : cellModal.value}
                format={hex && preview ? 'HEX' : cellModal.binary ? 'BINARY' : 'TEXT'}
                truncated={cellModal.truncated}
                originalBytes={cellModal.originalBytes}
                maxHeightClass="max-h-96"
              />
            </div>
          </div>,
          document.body,
        )}
    </div>
  );
};
