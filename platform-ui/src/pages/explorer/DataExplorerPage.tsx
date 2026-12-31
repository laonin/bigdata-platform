import { useExplorerNote, useQueryDraft, type SwitchQuery, type QueryNote } from './useQueryDraft';
import { usePermission } from '../../security/PermissionGate';
import React, { useCallback, useEffect, useMemo, useState } from 'react';
import { Compass, Radio, HardDrive, TerminalSquare, Database, RefreshCw, AlertTriangle } from 'lucide-react';
import { ApiError, bdpApi } from '../../api/client';
import type {
  ExplorerClusterDoris,
  ExplorerClusterHBase,
  ExplorerClusterKafka,
  UserRole,
} from '../../types/api';
import { useI18n } from '../../i18n/I18nContext';
import { destinationCopy, useKafkaDrafts } from './useKafkaDrafts';
import { KafkaExplorer } from './KafkaExplorer';
import { HBaseExplorer } from './HBaseExplorer';
import { HBaseSqlConsole } from './HBaseSqlConsole';
import { DorisSqlExplorer } from './DorisSqlExplorer';

type ExplorerTab = 'kafka' | 'hbase' | 'sql' | 'doris';

interface DataExplorerPageProps {
  openRegistry?:(type:string)=>void;
  active: boolean;
  switchRef: React.RefObject<SwitchQuery>;
  userRole?: UserRole;
  onNotify: (type: 'success' | 'error' | 'info', title: string, detail?: string) => void;
}

function HeldQuery({note,switchRef,active}:{note:QueryNote;switchRef:DataExplorerPageProps['switchRef'];active:boolean}){
  const canQueryDoris = usePermission().act('explorer:doris:sql');
  const {dialog}=useQueryDraft(switchRef,active,true,
    note.engine === 'doris' ? {note: canQueryDoris ? {current:note} : undefined} : undefined);
  const {t}=useI18n();
  return <label className="held-query">{t('ux.heldQuery')}
    <textarea readOnly value={note.sql} rows={6} data-testid="held-sql"/>
    {dialog}
  </label>;
}

export const DataExplorerPage: React.FC<DataExplorerPageProps> = ({ userRole = 'ADMIN', onNotify, active, switchRef,openRegistry }) => {
  const { t, locale } = useI18n();
  const drafts = useKafkaDrafts();
  const registryLink = React.useRef<HTMLButtonElement>(null);
  const registryTrip = React.useRef(false);
  const switchView: SwitchQuery = apply => {
    const change=()=>{note.current=undefined;apply();};
    if (switchRef.current) switchRef.current(change);
    else change();
  };
  const { has, act } = usePermission();
  const canOpen = (tab: ExplorerTab) => tab === 'sql'
    ? has('tab:explorer:hbase') && act('explorer:hbase:sql')
    : has('tab:explorer:' + tab) && has('explorer:' + tab + ':view');
  const note = useExplorerNote(canOpen('doris') && act('explorer:doris:sql'));
  const [tab, setTab] = useState<ExplorerTab | undefined>(() => note.current?.origin
    ? 'doris' : (['kafka', 'hbase', 'sql', 'doris'] as const).find(canOpen));
  const [kafkaClusters, setKafkaClusters] = useState<ExplorerClusterKafka[]>([]);
  const [hbaseClusters, setHBaseClusters] = useState<ExplorerClusterHBase[]>([]);
  const [dorisClusters, setDorisClusters] = useState<ExplorerClusterDoris[]>([]);
  const [selectedKafkaId, setSelectedKafkaId] = useState<string>('');
  const [selectedHBaseId, setSelectedHBaseId] = useState<string>('');
  const [selectedDorisId, setSelectedDorisId] = useState<string>('');
  const [sqlSeed, setSqlSeed] = useState<{ sql: string; nonce: number } | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const latest=React.useRef<AbortController>();
  const loadClusters = useCallback(async () => {
    latest.current?.abort();
    const request=new AbortController();
    latest.current=request;
    setLoading(true);
    setError(null);
    try {
      const res = await bdpApi.explorerClusters(request.signal);
      if(request.signal.aborted || latest.current!==request)return;
      const dorisList = res.doris ?? [];
      setKafkaClusters(res.kafka);
      setHBaseClusters(res.hbase);
      setDorisClusters(dorisList);
      // Keep a missing ID as a disabled selection. Never aim at the next row.
      setSelectedKafkaId(prev=>prev || res.kafka[0]?.id || '');
      setSelectedHBaseId(prev=>prev || res.hbase[0]?.id || '');
      setSelectedDorisId(prev=>prev || dorisList[0]?.id || '');
    } catch (err) {
      if (request.signal.aborted || latest.current!==request)return;
      setKafkaClusters([]);setHBaseClusters([]);setDorisClusters([]);
      setError(err instanceof ApiError && err.status === 403 ? 'denied' : 'unavailable');
    } finally {
      if (!request.signal.aborted && latest.current===request)setLoading(false);
    }
  }, []);

  useEffect(() => {
    void loadClusters();
    return ()=>latest.current?.abort();
  }, [loadClusters]);

  const handleOpenInSql = (tableName: string) => {
    if (!canOpen('sql')) return;
    const quoted = tableName.includes(':') ? `\`${tableName}\`` : tableName;
    setSqlSeed({ sql: `SELECT * FROM ${quoted} LIMIT 50`, nonce: Date.now() });
    setTab('sql');
  };

  const tabs: Array<{
    id: ExplorerTab;
    label: string;
    icon: React.FC<{ className?: string }>;
    accent: string;
  }> = [
    { id: 'kafka', label: t('exp.tabKafka'), icon: Radio, accent: 'from-sky-500 to-cyan-400' },
    { id: 'hbase', label: t('exp.tabHBase'), icon: HardDrive, accent: 'from-emerald-500 to-teal-400' },
    { id: 'sql', label: t('exp.tabSql'), icon: TerminalSquare, accent: 'from-indigo-500 to-violet-400' },
    { id: 'doris', label: t('exp.tabDoris'), icon: Database, accent: 'from-amber-500 to-orange-500' },
  ];

  const isKafka = tab === 'kafka';
  const isDoris = tab === 'doris';

  const selectedDorisCluster = useMemo(
    () => dorisClusters.find((c) => c.id === selectedDorisId),
    [dorisClusters, selectedDorisId],
  );

  // Keep one SQL session in this page only. Stop non-SQL subscribers while hidden.

  const activeClusterId = isKafka ? selectedKafkaId : isDoris ? selectedDorisId : selectedHBaseId;

  const choices=isKafka?kafkaClusters:isDoris?dorisClusters:hbaseClusters;
  const permitted=!!tab && canOpen(tab);
  const missing=!!activeClusterId && !choices.some(c=>c.id===activeClusterId);
  const ready=permitted && !missing && !loading && !error;
  const held=permitted && note.current && note.current.engine===tab &&
    (note.current.origin || note.current.clusterId===activeClusterId) ? note.current : undefined;
  const engine=isKafka?'KAFKA':isDoris?'DORIS':'HBASE';
  useEffect(() => {
    if (!active || !registryTrip.current || loading) return;
    const frame = requestAnimationFrame(() => {
      registryTrip.current = false;
      (registryLink.current ?? document.querySelector<HTMLButtonElement>('[data-testid=reload-clusters]'))?.focus();
    });
    return () => cancelAnimationFrame(frame);
  }, [active, loading]);
  if (!active && tab !== 'sql' && tab !== 'doris') return null;
  const manageLink = openRegistry && <button type="button" className="ops-link min-h-[38px]" ref={registryLink}
    data-testid="open-registry" onClick={() => { registryTrip.current = true; openRegistry(engine); }}>
    {t('ux.engineRegistry',{engine})}
  </button>;
  const placeholder=missing?<option disabled value={activeClusterId}>{t('ux.missingTarget')}</option>:null;
  return (
    <div className="space-y-4 md:space-y-5" data-testid="data-explorer-page">
      <div className="explorer-head">
        <div className="flex items-center gap-3">
          <div className="flex flex-wrap items-center gap-2 min-w-0 max-w-full">
            {/* Cluster Selector */}
            {(choices.length>0||missing)&&<label className="inline-flex items-center gap-2 min-w-0 max-w-full text-xs text-slate-500 dark:text-slate-400">
              <span className="hidden sm:inline whitespace-nowrap shrink-0">{t('exp.cluster')}</span>
              {isKafka ? (
                <select
                  aria-label={t('exp.cluster')}
                  value={selectedKafkaId}
                  onChange={(e) => setSelectedKafkaId(e.target.value)}
                  data-testid="explorer-kafka-cluster-select"
                  className="min-h-[38px] max-w-full px-3 rounded-xl bg-slate-50 dark:bg-slate-800 border border-slate-200 dark:border-slate-700 text-xs font-medium text-slate-800 dark:text-slate-100 focus:outline-none focus:ring-2 focus:ring-sky-500/30"
                >
                  {placeholder}
                  {kafkaClusters.map((c) => (
                    <option key={c.id} value={c.id}>
                      {c.name} ({c.bootstrapServers})
                    </option>
                  ))}
                </select>
              ) : isDoris ? (
                <select
                  aria-label={t('exp.cluster')}
                  value={selectedDorisId}
                  onChange={(e) => {
                    const id = e.target.value;
                    if (note.current?.origin) setSelectedDorisId(id);
                    else switchView(() => setSelectedDorisId(id));
                  }}
                  data-testid="explorer-doris-cluster-select"
                  className="min-h-[38px] max-w-full px-3 rounded-xl bg-slate-50 dark:bg-slate-800 border border-slate-200 dark:border-slate-700 text-xs font-medium text-slate-800 dark:text-slate-100 focus:outline-none focus:ring-2 focus:ring-amber-500/30"
                >
                  {placeholder}
                  {dorisClusters.map((c) => (
                    <option key={c.id} value={c.id}>
                      {c.name} ({c.feHost}:{c.queryPort})
                    </option>
                  ))}
                </select>
              ) : (
                <select
                  aria-label={t('exp.cluster')}
                  value={selectedHBaseId}
                  onChange={(e) => {const id = e.target.value; switchView(() => {setSqlSeed(null); setSelectedHBaseId(id);});}}
                  data-testid="explorer-hbase-cluster-select"
                  className="min-h-[38px] max-w-full px-3 rounded-xl bg-slate-50 dark:bg-slate-800 border border-slate-200 dark:border-slate-700 text-xs font-medium text-slate-800 dark:text-slate-100 focus:outline-none focus:ring-2 focus:ring-emerald-500/30"
                >
                  {placeholder}
                  {hbaseClusters.map((c) => (
                    <option key={c.id} value={c.id}>
                      {c.name} ({c.zkQuorum}:{c.zkPort})
                    </option>
                  ))}
                </select>
              )}
            </label>}

            <button
              type="button"
              data-testid="reload-clusters" onClick={loadClusters}
              aria-busy={loading} aria-label={t('ux.reloadClusters')} title={t('ux.reloadClusters')}
              className="min-h-[38px] px-3 rounded-xl bg-white dark:bg-slate-800 border border-slate-200 dark:border-slate-700 text-slate-600 dark:text-slate-300 hover:bg-slate-50 dark:hover:bg-slate-700 inline-flex items-center gap-1.5 text-xs font-medium transition shrink-0"
            >
              <RefreshCw className={`w-3.5 h-3.5 ${loading ? 'animate-spin' : ''}`} />
              <span>{t('ux.reloadClusters')}</span>
            </button>
          </div>
        </div>

        {/* Mode Tabs */}
        <div className="mt-4 pt-3 border-t border-slate-200/70 dark:border-slate-800/70 flex flex-wrap gap-2" role="tablist">
          {tabs.filter(item => canOpen(item.id)).map((item) => {
            const Icon = item.icon;
            const active = tab === item.id;
            return (
              <button
                key={item.id}
                type="button"
                role="tab"
                aria-selected={active}
                data-testid={`explorer-tab-${item.id}`}
                onClick={() => {if (tab !== item.id) switchView(() => {
                  if (item.id !== 'sql') setSqlSeed(null);
                  setTab(item.id);
                });}}
                className={`min-h-[40px] px-4 rounded-xl inline-flex items-center gap-2 text-sm font-medium transition-all ${
                  active
                    ? `bg-gradient-to-r ${item.accent} text-white shadow-sm`
                    : 'bg-slate-100/80 dark:bg-slate-800/70 text-slate-600 dark:text-slate-300 hover:bg-slate-200/70 dark:hover:bg-slate-800'
                }`}
              >
                <Icon className="w-4 h-4" />
                <span>{item.label}</span>
              </button>
            );
          })}
        </div>
      </div>

      {loading && <p role="status">{t('common.loading')}</p>}
      {!loading && (error||missing) && <div className="explorer-warning" role="alert">
        <span>{error==='denied' ? destinationCopy[locale].inventoryDenied : t(error?'ux.clusterLoadError':'ux.targetGone')}</span>
        <button className="bd-btn" onClick={()=>{document.querySelector<HTMLButtonElement>('[data-testid=reload-clusters]')?.focus();void loadClusters();}}>{t('ux.retryClusters')}</button>
      </div>}
      {ready && activeClusterId && tab === 'hbase' && manageLink}
      {ready && !activeClusterId && <section className="hb-setup" data-testid="explorer-setup">
        <h2>{engine} · {t('exp.noCluster')}</h2>
        <p>{t(openRegistry?'ux.engineSetup':'ux.engineOwner')}</p>
        {manageLink}
      </section>}
      {(!ready || !activeClusterId) && held && <HeldQuery note={held} active={active} switchRef={switchRef}/>}

      {ready && tab === 'kafka' && selectedKafkaId && (
        <KafkaExplorer key={selectedKafkaId} clusterId={selectedKafkaId} userRole={userRole} onNotify={onNotify}
          drafts={drafts} cluster={kafkaClusters.find(cluster=>cluster.id===selectedKafkaId)!} />
      )}
      {ready && tab === 'hbase' && selectedHBaseId && (
        <HBaseExplorer key={selectedHBaseId} clusterId={selectedHBaseId} onOpenInSql={handleOpenInSql} onNotify={onNotify} />
      )}
      {ready && tab === 'sql' && selectedHBaseId && (
        <HBaseSqlConsole note={note} active={active} switchRef={switchRef} key={selectedHBaseId} clusterId={selectedHBaseId} seed={sqlSeed} onNotify={onNotify} />
      )}
      {ready && tab === 'doris' && selectedDorisId && (
        <DorisSqlExplorer note={note}
          active={active}
          switchRef={switchRef}
          key={selectedDorisId}
          clusterId={selectedDorisId}
          defaultDatabase={selectedDorisCluster?.defaultDatabase}
          onNotify={onNotify}
        />
      )}
    </div>
  );
};
