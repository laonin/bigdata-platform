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
import { ResultGrid } from '../../components/explorer/ResultGrid';
import { ValueViewer } from '../../components/explorer/ValueViewer';

interface HBaseExplorerProps {
  clusterId: string;
  onOpenInSql: (tableName: string) => void;
  onNotify: (type: 'success' | 'error' | 'info', title: string, detail?: string) => void;
}

export const HBaseExplorer: React.FC<HBaseExplorerProps> = ({ clusterId, onOpenInSql, onNotify }) => {
  const { act } = usePermission();
  const { t } = useI18n();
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
    column: string;
    value: string;
    ts?: number;
    binary?: boolean;
    truncated?: boolean;
    originalBytes?: number;
  } | null>(null);
  const cellModalRef = useModalBehavior(Boolean(cellModal), () => setCellModal(null));

  const inventorySeq = React.useRef(0);
  const request = React.useRef<AbortController>();
  const pageStatus=React.useRef<HTMLSpanElement>(null);
  const [catalog,setCatalog]=useState(false);
  const [trail,setTrail]=useState<string[]>([]);
  const pageNumber=trail.length+1;
  const [rowError,setRowError] = useState(false);
  const [inventoryError,setInventoryError] = useState(false);
  const [inventoryLoading,setInventoryLoading] = useState(false);

  const resetRows = () => {
    request.current?.abort();
    setCellModal(null);
    setRowPage(null);
    setTrail([]);
    setRowError(false);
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
      setNamespaces(ns);
      setTables(ts);
      setSelectedTable(prev => prev && ts.some(item => item.name === prev) ? prev : ts[0]?.name || '');
    } catch (err) {
      if (seq===inventorySeq.current && !isAbortError(err)) {
        setInventoryError(true);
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
    setRowError(false);
    setCellModal(null);

    try {
      const range=cursor===undefined ? {startRow:firstKey||undefined} : {cursor};
      const page=await bdpApi.hbaseBrowseRows(clusterId,selectedTable,{
        ...range, prefix:scanPrefix||undefined, limit,
      },ctrl.signal);
      if(ctrl.signal.aborted)return;
      setRowPage(page);
      setTrail(pages);
      if(paging)requestAnimationFrame(()=>{
        if(!ctrl.signal.aborted&&(document.activeElement===document.body||document.activeElement===trigger)){
          pageStatus.current?.focus();
        }
      });
    } catch(err) {
      if(ctrl.signal.aborted||isAbortError(err))return;
      setRowError(true);
      onNotify('error',selectedTable,err instanceof Error?err.message:String(err));
    } finally {
      if(!ctrl.signal.aborted)setLoading(false);
    }
  };

  useEffect(()=>{
    let current=true;
    resetRows();
    setStartRow('');
    setPrefix('');
    setDetail(null);
    if(selectedTable){
      void bdpApi.hbaseTableDetail(clusterId,selectedTable).then(data=>{
        if(current)setDetail(data);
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

  const gridData = useMemo(() => {
    if (!rowPage) return { cols: [], rows: [], binFlags: {}, rkFlags: {} };
    const cols = ['rowkey', ...rowPage.columns];
    const binFlags: Record<string, Record<string, boolean>> = {};
    const rkFlags: Record<number, boolean> = {};
    const rows = rowPage.rows.map((r, idx) => {
      if (r.rowkeyBinary) rkFlags[idx] = true;
      const obj: Record<string, string | null> = { rowkey: r.rowkey };
      rowPage.columns.forEach((c) => {
        const cell = r.cells[c];
        obj[c] = cell ? cell.value : null;
        if (cell?.binary) {
          binFlags[String(idx)] = binFlags[String(idx)] || {};
          binFlags[String(idx)][c] = true;
        }
      });
      return obj;
    });
    return { cols, rows, binFlags, rkFlags };
  }, [rowPage]);

  const handleCellClick = (rIdx: number, col: string) => {
    if (!rowPage) return;
    const row = rowPage.rows[rIdx];
    if (!row) return;
    if (col === 'rowkey') {
      setCellModal({ rowkey: row.rowkey, column: 'rowkey', value: row.rowkey, binary: row.rowkeyBinary });
      return;
    }
    const cell = row.cells[col];
    if (cell) {
      setCellModal({
        rowkey: row.rowkey,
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
          {inventoryError ? <p role="alert">{t('ux.hbaseCatalogError')}</p> : inventoryLoading ? <p role="status">{t('common.loading')}</p> : filteredTables.length === 0 ? (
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

                {rowError&&<p role="alert">{t(rowPage?'ux.nextFailed':'ux.scanFailed')}</p>}
                {rowPage?.hasMore&&!rowPage.nextCursor&&<p role="alert">{t('ux.cursorMissing')}</p>}
                <ResultGrid key={pageNumber}
                  columns={gridData.cols}
                  rows={gridData.rows}
                  binaryFlags={gridData.binFlags}
                  rowkeyBinaryFlags={gridData.rkFlags}
                  onCellClick={handleCellClick}
                  emptyText={t(rowPage?'exp.h.noRows':loading?'common.loading':'ux.scanPending')}
                  testId="hbase-rows-grid"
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
            aria-modal="true"
            onClick={() => setCellModal(null)}
          >
            <div
              ref={cellModalRef}
              onClick={(e) => e.stopPropagation()}
              className="w-full max-w-xl rounded-2xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-700 p-5 space-y-3 shadow-2xl"
            >
              <div className="flex items-center justify-between gap-2">
                <h3 className="text-sm font-bold text-slate-900 dark:text-white">{t('exp.h.cellDetail')}</h3>
                <button type="button" aria-label={t('common.close')} onClick={() => setCellModal(null)} className="p-1.5 rounded-lg hover:bg-slate-100 dark:hover:bg-slate-800">
                  <X className="w-4 h-4" />
                </button>
              </div>
              <div className="text-xs font-mono space-y-1 text-slate-600 dark:text-slate-300 break-all">
                <div><strong>{t('exp.h.rowkey')}:</strong> {cellModal.rowkey}</div>
                <div><strong>Column:</strong> {cellModal.column}</div>
                {cellModal.ts !== undefined && (
                  <div><strong>{t('exp.h.cellTs')}:</strong> {new Date(cellModal.ts).toISOString()} ({cellModal.ts})</div>
                )}
              </div>
              {cellModal.column==='rowkey'&&cellModal.binary&&<p className="bd-muted">{t('ux.binaryCopy')}</p>}
              <ValueViewer
                text={cellModal.value}
                format={cellModal.binary ? 'BINARY' : cellModal.value.trim().startsWith('{') ? 'JSON' : 'TEXT'}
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
