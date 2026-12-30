import {capacity,collect,sample,probeSignals,healthGroup,type Sample} from './measurements';
import React,{useEffect,useMemo,useState} from 'react';
import { RefreshCw, ExternalLink, ChevronRight, ChevronDown, Lock, Puzzle, Search } from 'lucide-react';
import {usePermission} from '../security/PermissionGate';
import {mayOpen} from '../security/policy';
import type { ClusterItem, ComponentHealthReport, ComputeJob, OpsProviderInfo } from '../types/api';
import type { NavModule } from '../App';
import { useI18n } from '../i18n/I18nContext';
import { isRemoteBlockedLocalUrl } from '../utils/network';

interface ClusterOpsPageProps {
  assets?:import('../types/api').DatasourceAsset[];
  onAsset?:(code:string)=>void;
  develop?:()=>void;
  active:boolean;
  components: ComponentHealthReport[];
  providers: OpsProviderInfo[];
  clusters?: ClusterItem[];
  jobs: ComputeJob[];
  stats: {
    datasources: number;
    runningJobs: number;
    onlineFeatures: number;
  };
  canProbe?: boolean;
  loading: boolean;
  probingAll?: boolean;
  initialized: boolean;
  loadError: string | null;
  lastUpdatedAt: number | null;
  autoRefresh: boolean;
  onToggleAutoRefresh: () => void;
  onRefreshAll: () => void;
  onProbeAll: () => Promise<void>;
  onInspectOne: (code: string) => Promise<void>;
  onNavigate: (tab: NavModule) => void;
}



const SHORT_NAMES: Record<string, string> = {
  KAFKA: 'Kafka',
  HBASE: 'HBase',
  FLINK: 'Flink',
  DORIS: 'Doris',
};

const COMPONENT_ORDER: Record<string, number> = {
  KAFKA: 0,
  HBASE: 1,
  FLINK: 2,
  DORIS: 3,
};
function statusPriority(status: string): number {
  switch (status) {
    case 'DOWN':
      return 0;
    case 'DEGRADED':
      return 1;
    case 'UNKNOWN':
      return 2;
    case 'UP':
      return 3;
    default:
      return 2;
  }
}

/**
 * Dynamically derives an external Web UI URL strictly from reported metrics or registered cluster config
 * (zero hardcoded 127.0.0.1 fallback URLs).
 */
function resolveDynamicWebUi(
  comp: ComponentHealthReport,
  clusters: ClusterItem[],
): { label: string; url: string } | null {
  const m = comp.metrics || {};
  const metricUrl =
    (typeof m.webUiUrl === 'string' && m.webUiUrl.trim()) ||
    (typeof m.restUrl === 'string' && m.restUrl.trim()) ||
    '';
  if (metricUrl.startsWith('http://') || metricUrl.startsWith('https://')) {
    return { label: `${SHORT_NAMES[comp.componentType] || comp.componentType} Web UI`, url: metricUrl };
  }

  const matched = clusters.find((c) => c.clusterCode === comp.instanceCode);
  if (!matched) return null;
  const cfg = matched.connectionConfig || {};

  if (comp.componentType === 'FLINK' && typeof cfg.restUrl === 'string' && cfg.restUrl.trim()) {
    return { label: 'Flink Web UI', url: cfg.restUrl.trim() };
  }
  if (comp.componentType === 'HBASE' && typeof cfg.webUiUrl === 'string' && cfg.webUiUrl.trim()) {
    return { label: 'HBase Master UI', url: cfg.webUiUrl.trim() };
  }
  if (comp.componentType === 'DORIS' && typeof cfg.feHost === 'string' && cfg.feHost.trim()) {
    const port = cfg.feHttpPort ?? 8030;
    const scheme = cfg.tlsEnabled === true ? 'https' : 'http';
    return { label: 'Doris FE UI', url: `${scheme}://${cfg.feHost.trim()}:${port}` };
  }
  if (typeof cfg.webUiUrl === 'string' && cfg.webUiUrl.trim()) {
    return { label: `${comp.componentType} UI`, url: cfg.webUiUrl.trim() };
  }
  return null;
}
export const ClusterOpsPage: React.FC<ClusterOpsPageProps> = ({
  components,active,
  providers,
  clusters = [],assets=[],onAsset,develop,
  jobs,
  stats,
  canProbe = true,
  loading,
  probingAll = false,
  initialized,
  loadError,
  lastUpdatedAt,
  autoRefresh,
  onToggleAutoRefresh,
  onRefreshAll,
  onProbeAll,
  onInspectOne,
  onNavigate,
}) => {
  const { t, formatNumber, formatDateTime, formatTime } = useI18n();
  const [expandedCode, setExpandedCode] = useState<string | null>(null);
  const [probingCode, setProbingCode] = useState<string | null>(null);
  const [spiOpen, setSpiOpen] = useState(false);
  const [latencyHistory, setLatencyHistory] = useState<Sample[]>([]);

  // Sort strictly without collapsing multiple clusters of the same componentType!
  const sortedComponents = useMemo(() => {
    return [...components].sort((a, b) => {
      const diff = statusPriority(a.status) - statusPriority(b.status);
      if (diff !== 0) return diff;
      const orderDiff = (COMPONENT_ORDER[a.componentType] ?? 50) - (COMPONENT_ORDER[b.componentType] ?? 50);
      if (orderDiff !== 0) return orderDiff;
      return a.instanceCode.localeCompare(b.instanceCode);
    });
  }, [components]);

  const {grants}=usePermission();
  const showJobs=mayOpen(grants,'jobs');
  const [view,setView]=useState<'components'|'flow'|'jobs'>('components');
  const [filter,setFilter]=useState<'all'|'incident'|'unknown'|'ok'>('all');
  const [query,setQuery]=useState('');
  const [jobQuery,setJobQuery]=useState('');
  const [jobStatus,setJobStatus]=useState('');
  const [jobId,selectJob]=useState<number>();
  const [back,setBack]=useState<string>();
  useEffect(()=>{
    if(active && back){
      document.getElementById(back)?.focus();
      setBack(undefined);
    }
  },[active,back]);
  const groups=[
    ['all','off.all'],['incident','ux.triage'],['unknown','ux.unsampled'],['ok','ops.statusUp']
  ] as const;
  const matches=sortedComponents.filter(c=>[c.displayName,c.componentType,c.instanceCode].join(' ').toLowerCase().includes(query.trim().toLowerCase()));
  const visible=matches.filter(c=>filter==='all'||healthGroup(c.status)===filter);
  const observation=useMemo(()=>sample(components.filter(c=>c.latencyMs>0)),[components]);
  useEffect(()=>{setLatencyHistory(prev=>collect(prev,observation));},[observation]);
  const slotInfo=capacity(components.filter(c=>c.componentType==='FLINK'));
  const listed=jobs.filter(j=>(!jobStatus||j.status===jobStatus) &&
    [j.jobName,j.jobCode,j.flinkClusterCode,j.flinkJobId].join(' ').toLowerCase().includes(jobQuery.toLowerCase().trim()));
  const linkedAssets=(ids:number[])=>assets.filter(d=>ids.includes(d.id));
  const assetLink=(d:typeof assets[number],origin:string)=><button key={d.id} className="ops-link" onClick={()=>{setBack(origin);onAsset?.(d.datasourceCode);}}>#{d.id} {d.datasourceCode}</button>;
  function reset(){setFilter('all');setQuery('');setJobQuery('');setJobStatus('');}
  function inspectJob(id:number){reset();selectJob(id);setView('jobs');requestAnimationFrame(()=>document.getElementById('job-'+id)?.focus());}
  const handleSingleProbe = async (code: string) => {
    if (!canProbe) return;
    setProbingCode(code);
    try {
      await onInspectOne(code);
    } finally {
      setProbingCode(null);
    }
  };

  function describe(comp:ComponentHealthReport){
    if(comp.status==='UP')return '—';
    if(comp.status==='DEGRADED')return t('ux.degraded');
    if(comp.status!=='DOWN')return t('ux.checkProbe');
    if(comp.componentType==='DORIS' && /jdbc|connection|communications link/i.test(comp.message??''))return t('ux.dorisFailed');
    if(comp.componentType==='KAFKA')return t('ux.kafkaFailed');
    return t('ux.probeFailed');
  }
  const renderStatusMeta = (status: string) => {
    switch (status) {
      case 'UP':
        return {
          text: t('ops.statusUp'),
          color: 'text-emerald-600 dark:text-emerald-400',
          pill: 'bg-emerald-50 text-emerald-700 border-emerald-200 dark:bg-emerald-500/15 dark:text-emerald-300 dark:border-emerald-500/30',
          dot: 'bg-emerald-500 dark:bg-emerald-400',
        };
      case 'DOWN':
        return {
          text: t('ops.statusDown'),
          color: 'text-rose-600 dark:text-rose-400',
          pill: 'bg-rose-50 text-rose-700 border-rose-200 dark:bg-rose-500/15 dark:text-rose-300 dark:border-rose-500/35',
          dot: 'bg-rose-500',
        };
      case 'DEGRADED':
        return {
          text: t('ops.statusDegraded'),
          color: 'text-amber-600 dark:text-amber-300',
          pill: 'bg-amber-50 text-amber-700 border-amber-200 dark:bg-amber-500/15 dark:text-amber-300 dark:border-amber-500/35',
          dot: 'bg-amber-500',
        };
      default:
        return {
          text: t('ops.statusUnknown'),
          color: 'text-slate-500 dark:text-slate-400',
          pill: 'bg-slate-100 text-slate-600 border-slate-200 dark:bg-slate-800 dark:text-slate-400 dark:border-slate-700',
          dot: 'bg-slate-400',
        };
    }
  };
  const sparkPoints = latencyHistory.length>1 && observation ? latencyHistory.map(s=>s.ms) : [];
  const sparkMax = Math.max(...sparkPoints, 10);
  const sparkMin = Math.min(...sparkPoints, 0);
  const sparkRange = Math.max(sparkMax - sparkMin, 4);
  const sparkCoords = sparkPoints.map((val, idx) => {
    const x = (idx / (sparkPoints.length - 1)) * 120;
    const y = 34 - ((val - sparkMin) / sparkRange) * 26;
    return { x, y };
  });
  const sparkLinePath = sparkCoords.map((pt, i) => `${i === 0 ? 'M' : 'L'}${pt.x.toFixed(1)},${pt.y.toFixed(1)}`).join(' ');
  return <div className="ops-desk">
    <div className="ops-tools">
      <div className="ops-switch">
        <button aria-pressed={view==='components'} onClick={()=>setView('components')}>{t('ops.sectionComponents')}</button>
        <button aria-pressed={view==='flow'} onClick={()=>setView('flow')}>{t('ux.flowView')}</button>
        {showJobs && <button aria-pressed={view==='jobs'} onClick={()=>setView('jobs')}>{t('ux.watch')}</button>}
      </div>
      <span role="status">{lastUpdatedAt?t('ops.updatedAt',{time:formatTime(lastUpdatedAt)}):'—'}</span>
      <label title={t('ops.cachedReadOnlyHint')}><input type="checkbox" checked={autoRefresh} onChange={onToggleAutoRefresh}/> {t('ux.autoCheck')}</label>
      {canProbe && <button className="ops-probe" data-testid="ops-hero-refresh" disabled={probingAll||!!probingCode||loading}
        onClick={onProbeAll}><RefreshCw size={14}/>{t(probingAll?'ops.probing':'ops.activeProbeAll')}</button>}
    </div>
    {loadError && <div role="alert" className="bd-error">{t('ops.loadErrorTitle')} · {t('ops.loadErrorHint')} <button onClick={onRefreshAll}>{t('common.retry')}</button></div>}
    {view==='components' && <>
      <div className="ops-summary">
        {groups.map(([key,label])=><button key={key} data-alert={key==='incident' && matches.some(c=>healthGroup(c.status)==='incident')} aria-pressed={filter===key} data-group={key} onClick={()=>setFilter(key)}>
          {t(label)}<strong data-testid={key==='all'?'ops-stat-components-value':undefined}>{!initialized && !components.length?'—':
          key==='all'?matches.length:matches.filter(c=>healthGroup(c.status)===key).length}</strong>
        </button>)}
        <div>{t('ops.flinkSlotsTitle')}<strong data-testid="slot-capacity">{slotInfo?(slotInfo.used??'—')+'/'+slotInfo.total:'—'}</strong></div>
        <div>{t('ux.meanCheck')}<strong>{observation?formatNumber(observation.ms)+' ms':'—'}
          {sparkPoints.length>1 && <svg data-testid="latency-trend" width="74" height="24" viewBox="0 0 120 38" aria-hidden><path d={sparkLinePath} fill="none" stroke="currentColor" strokeWidth="2"/></svg>}
        </strong></div>
      </div>
      <div className="ops-search"><Search size={15}/><input type="search" aria-label={t('ux.lookup')} placeholder={t('ux.lookup')} value={query} onChange={e=>setQuery(e.target.value)}/>
        {(query||filter!=='all') && <button className="ops-link" onClick={reset}>{t('ux.resetAssets')}</button>}
      </div>
      <div className="ops-table">
        <div className="ops-record ops-cols"><span>{t('ux.instanceName')}</span><span>{t('ops.sectionComponents')}</span><span>{t('ux.latency')}</span><span>{t('ops.detailCheckedAt')}</span><span>{t('ops.detailMessage')}</span></div>
        {!visible.length && <p className="p-5">{t(loading?'common.loading':components.length?'ux.noMatch':loadError?'ops.headingError':'ops.emptyComponents')}</p>}
        {visible.map(comp=>{
              const isExpanded = expandedCode === comp.instanceCode;
              const statusMeta = renderStatusMeta(comp.status);
              const webUi = resolveDynamicWebUi(comp, clusters);
              const blockedRemote = webUi ? isRemoteBlockedLocalUrl(webUi.url) : false;
              const metricEntries = Object.entries(comp.metrics || {});
          const signals=probeSignals(comp.message);
          const group=clusters.find(c=>c.clusterCode===comp.instanceCode&&c.clusterType===comp.componentType);
          const related=assets.filter(d=>d.clusterId!=null?d.clusterId===group?.id:d.clusterCode===comp.instanceCode);
          const links=showJobs?jobs.filter(j=>(comp.componentType==='FLINK' && (j.flinkClusterId!=null?j.flinkClusterId===group?.id:j.flinkClusterCode===comp.instanceCode))||
            related.some(d=>j.datasourceIds?.includes(d.id)||j.sinkIds?.includes(d.id))):[];
          const origin='instance-'+comp.instanceCode;
          return <article key={origin} data-testid={'component-row-'+comp.instanceCode}>
            <button id={origin} aria-expanded={isExpanded} className="ops-record" onClick={()=>setExpandedCode(isExpanded?null:comp.instanceCode)}>
              <span>{isExpanded?<ChevronDown size={14}/>:<ChevronRight size={14}/>}<b>{comp.displayName}</b> <code>{comp.instanceCode}</code></span>
              <span data-group={healthGroup(comp.status)}>{statusMeta.text}</span>
              <span>{comp.latencyMs>0?formatNumber(comp.latencyMs)+' ms':'—'}</span>
              <time>{comp.checkedAt?formatTime(comp.checkedAt):'—'}</time>
              <span className="truncate">{describe(comp)}</span>
            </button>
            {isExpanded && <div className="ops-context" data-testid={comp.componentType==='DORIS'?'doris-health':undefined}>
              <b>{comp.componentType} {comp.version}</b>
              {!!related.length && <span>{t('ux.related')}</span>}{related.map(d=>assetLink(d,origin))}
              {links.map(j=><button key={j.id} className="ops-link" onClick={()=>inspectJob(j.id)}>{j.jobName} · {j.status}</button>)}
              {comp.componentType==='DORIS' && develop && <button className="ops-link" onClick={()=>{setBack(origin);develop();}}>{t('ux.batchDev')}</button>}
            </div>}
                  {isExpanded && (
                    <div className="px-4 pb-4 pt-3 bg-slate-50/90 dark:bg-slate-950/60 border-t border-slate-200/80 dark:border-slate-800 space-y-3.5">
                      <div className="grid grid-cols-1 sm:grid-cols-2 gap-2.5 text-sm">
                        <div className="rounded-xl bg-white dark:bg-slate-900/80 border border-slate-200/80 dark:border-slate-800 px-3 py-2 min-w-0">
                          <div className="text-[11px] text-slate-500 dark:text-slate-400">{t('ops.detailEndpoint')}</div>
                          <div className="text-xs font-mono text-slate-800 dark:text-slate-200 mt-0.5 break-all">
                            {comp.endpointSummary || '—'}
                          </div>
                        </div>
                        <div className="rounded-xl bg-white dark:bg-slate-900/80 border border-slate-200/80 dark:border-slate-800 px-3 py-2 min-w-0">
                          <div className="text-[11px] text-slate-500 dark:text-slate-400">{t('ops.detailCheckedAt')}</div>
                          <div className="text-xs font-mono tabular-nums text-slate-800 dark:text-slate-200 mt-0.5">
                            {formatDateTime(comp.checkedAt)}
                          </div>
                        </div>
                      </div>

                      <div className="rounded-xl bg-white dark:bg-slate-900/80 border border-slate-200/80 dark:border-slate-800 px-3.5 py-2.5 text-xs text-slate-700 dark:text-slate-300 break-words">
                        <span className="font-semibold text-slate-500 dark:text-slate-400 mr-2">
                          {t('ops.detailMessage')}:
                        </span>
                        {describe(comp)}
                        {!!signals.length && <details className="mt-2">
                          <summary className="cursor-pointer">{t('ux.safeDetail')}</summary>
                          <code>{signals.join(' · ')}</code>
                        </details>}
                      </div>

                      {metricEntries.length > 0 && (
                        <div>
                          <div className="text-xs font-medium text-slate-500 dark:text-slate-400 mb-2">
                            {t('ops.detailMetrics')}
                          </div>
                          <div className="grid grid-cols-2 sm:grid-cols-3 gap-2">
                            {metricEntries.map(([k, v]) => (
                              <div
                                key={k}
                                className="rounded-xl bg-white dark:bg-slate-900/80 border border-slate-200/80 dark:border-slate-800 px-3 py-2 min-w-0"
                              >
                                <div className="text-[11px] text-slate-500 dark:text-slate-400 truncate">{k}</div>
                                <div className="text-xs font-mono font-semibold text-slate-900 dark:text-slate-100 mt-0.5 break-all">
                                  {v === null || v === undefined ? '—' : String(v)}
                                </div>
                              </div>
                            ))}
                          </div>
                        </div>
                      )}

                      <div className="flex flex-wrap items-center justify-between gap-2 pt-1">
                        {canProbe ? (
                          <button
                            type="button"
                            onClick={() => handleSingleProbe(comp.instanceCode)}
                            disabled={probingCode === comp.instanceCode}
                            data-testid={`probe-btn-${comp.instanceCode}`}
                            className="min-h-[40px] px-3.5 rounded-xl bg-sky-50 hover:bg-sky-100 text-sky-700 border border-sky-200 dark:bg-sky-500/15 dark:hover:bg-sky-500/25 dark:border-sky-500/35 dark:text-cyan-300 text-xs sm:text-sm font-semibold inline-flex items-center gap-2 transition disabled:opacity-60"
                          >
                            <RefreshCw
                              className={`w-4 h-4 ${probingCode === comp.instanceCode ? 'animate-spin' : ''}`}
                            />
                            {probingCode === comp.instanceCode ? t('ops.probing') : t('ops.probeOne')}
                          </button>
                        ) : (
                          <span className="text-xs text-slate-500 dark:text-slate-400">
                            {t('ops.cachedReadOnlyHint')}
                          </span>
                        )}

                        {webUi ? (
                          blockedRemote ? (
                            <span
                              aria-disabled="true"
                              title={t('common.localOnlyTitle')}
                              data-testid={`local-only-link-${comp.instanceCode}`}
                              className="min-h-[40px] px-3 rounded-xl bg-slate-100 dark:bg-slate-800/80 border border-slate-200 dark:border-slate-700 text-slate-500 dark:text-slate-400 text-xs inline-flex items-center gap-1.5 cursor-not-allowed select-none"
                            >
                              <Lock className="w-3.5 h-3.5 shrink-0" />
                              <span>
                                {webUi.label} · {t('common.localOnlyBadge')}
                              </span>
                            </span>
                          ) : (
                            <a
                              href={webUi.url}
                              target="_blank"
                              rel="noreferrer"
                              className="min-h-[40px] px-3.5 rounded-xl bg-white hover:bg-slate-50 dark:bg-slate-800 dark:hover:bg-slate-700 border border-slate-200 dark:border-slate-700 text-slate-800 dark:text-slate-100 text-xs sm:text-sm font-medium inline-flex items-center gap-1.5 transition"
                            >
                              <span>{webUi.label}</span>
                              <ExternalLink className="w-3.5 h-3.5 text-sky-500 dark:text-cyan-400" />
                            </a>
                          )
                        ) : (
                          <span className="text-xs text-slate-500 dark:text-slate-400">{t('ops.nativeProtocol')}</span>
                        )}
                      </div>
                    </div>
                  )}
          </article>;
        })}
      </div>
      {providers.length > 0 && (
        <section className="surface-card rounded-2xl overflow-hidden">
          <button
            type="button"
            onClick={() => setSpiOpen((v) => !v)}
            aria-expanded={spiOpen}
            className="w-full min-h-[56px] px-4 py-3 flex items-center justify-between gap-3 text-left hover:bg-slate-50/70 dark:hover:bg-slate-800/40 transition"
          >
            <div className="flex items-center gap-3 min-w-0">
              <span className="w-8 h-8 rounded-xl bg-sky-100 text-sky-600 dark:bg-sky-500/15 dark:text-cyan-300 flex items-center justify-center shrink-0">
                <Puzzle className="w-4 h-4" />
              </span>
              <div className="min-w-0">
                <div className="text-sm font-semibold text-slate-900 dark:text-white">{t('ops.spiTitle')}</div>
                <div className="text-xs text-slate-500 dark:text-slate-400 truncate">
                  {t('ops.spiSubtitle', { count: providers.length })}
                </div>
              </div>
            </div>
            {spiOpen ? (
              <ChevronDown className="w-4 h-4 text-slate-400 shrink-0" />
            ) : (
              <ChevronRight className="w-4 h-4 text-slate-400 shrink-0" />
            )}
          </button>

          {spiOpen && (
            <div className="px-4 pb-4 pt-3 border-t border-slate-200/80 dark:border-slate-800 grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-3 bg-slate-50/60 dark:bg-slate-950/40">
              {providers.map((p) => {

                return (
                  <div
                    key={p.componentType}
                    className="rounded-xl bg-white dark:bg-slate-900/90 border border-slate-200/80 dark:border-slate-800 p-3.5 space-y-2 min-w-0 relative overflow-hidden"
                  >

                    <div className="flex items-center justify-between gap-2">
                      <span className="text-sm font-bold font-mono text-slate-900 dark:text-white">
                        {p.componentType}
                      </span>
                      <span className="text-[11px] font-semibold px-2 py-0.5 rounded-full bg-emerald-50 text-emerald-700 dark:bg-emerald-500/15 dark:text-emerald-300">
                        {t('ops.spiActive')}
                      </span>
                    </div>
                    <div className="text-xs font-mono text-slate-500 dark:text-slate-400 truncate" title={p.providerClass}>
                      {p.providerClass.split('.').pop()}
                    </div>
                    <div className="flex flex-wrap gap-1.5 pt-1">
                      {(p.supportedOperations || []).map((op) => (
                        <span
                          key={op}
                          className="text-[11px] font-mono px-2 py-0.5 rounded-md bg-sky-50 text-sky-700 border border-sky-200/80 dark:bg-slate-800 dark:text-cyan-300 dark:border-slate-700"
                        >
                          {op}
                        </span>
                      ))}
                    </div>
                  </div>
                );
              })}
            </div>
          )}
        </section>
      )}
    </>}
    {view==='jobs' && showJobs && <>
      <div className="ops-search"><Search size={15}/><input type="search" value={jobQuery} aria-label={t('ux.lookup')} placeholder={t('ux.lookup')} onChange={e=>setJobQuery(e.target.value)}/>
        <select aria-label={t('ux.watch')} value={jobStatus} onChange={e=>setJobStatus(e.target.value)}>
          <option value="">{t('off.all')}</option>
          {[...new Set(jobs.map(j=>j.status))].map(status=><option key={status}>{status}</option>)}
        </select>
        {(jobStatus||jobQuery) && <button className="ops-link" onClick={reset}>{t('ux.resetAssets')}</button>}
        <button className="ops-link" onClick={()=>onNavigate('jobs')}>{t('ops.allJobs')}</button>
      </div>
      <div className="ops-table">
        {!listed.length && <p className="p-5">{t(jobs.length?'ux.noMatch':'ux.noJobs')}</p>}
        {listed.map(j=><article key={j.id}>
          <button className="ops-job" id={'job-'+j.id} aria-expanded={jobId===j.id} onClick={()=>selectJob(jobId===j.id?undefined:j.id)}>
            <b>{j.jobName}</b><code>{j.jobCode}</code><span>{j.status}</span><span>{j.flinkClusterCode||'—'}</span><time>{j.updatedAt?formatDateTime(j.updatedAt):'—'}</time>
          </button>
          {jobId===j.id && <div className="ops-context">
            <code>{j.flinkJobId||'—'}</code><span>{j.attemptStatus}</span><span>{t('jobs.metaParallelism')} {j.parallelism}</span>
            {j.errorMessage && <p className="bd-error">{j.errorMessage}</p>}
            {linkedAssets([...(j.datasourceIds??[]),...(j.sinkIds??[])]).map(d=>assetLink(d,'job-'+j.id))}
          </div>}
        </article>)}
      </div>
    </>}
    {view==='flow' && <section data-testid="live-pipeline-topology" className="ops-table">
      <div className="ops-flow ops-cols"><span>{t('ux.jobInputs')}</span><span>Flink</span><span>{t('ux.jobOutputs')}</span></div>
      {showJobs && jobs.length?jobs.map(j=><div key={j.id} className="ops-flow">
        <div>{linkedAssets(j.datasourceIds??[]).length?linkedAssets(j.datasourceIds??[]).map(d=>assetLink(d,'flow-'+j.id)):'—'}</div>
        <button className="ops-link" id={'flow-'+j.id} onClick={()=>inspectJob(j.id)}>{j.jobName} · {j.status}</button>
        <div>{linkedAssets(j.sinkIds??[]).length?linkedAssets(j.sinkIds??[]).map(d=>assetLink(d,'flow-'+j.id)):'—'}</div>
      </div>):<p className="p-5">{t('ux.unlinked')}</p>}
      <div className="ops-context">
        {sortedComponents.map(c=><button key={c.instanceCode} className="ops-link" onClick={()=>{reset();setView('components');setExpandedCode(c.instanceCode);
          requestAnimationFrame(()=>document.getElementById('instance-'+c.instanceCode)?.focus());}}>{c.componentType} / {c.instanceCode} · {renderStatusMeta(c.status).text}</button>)}
      </div>
      <div className="ops-context">
        {mayOpen(grants,'datasources') && <button className="ops-link" onClick={()=>onNavigate('datasources')}>{t('ops.statDatasources')} {stats.datasources}</button>}
        {mayOpen(grants,'features') && <button className="ops-link" onClick={()=>onNavigate('features')}>{t('ops.statFeatures')} {stats.onlineFeatures}</button>}
      </div>
    </section>}
  </div>;
};
