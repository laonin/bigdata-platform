import {JobDiagnostic,useJobReading} from './JobDiagnostic';
import {matchesJob,jobState,jobStateKey} from '../utils/jobSearch';
import {JobTime} from '../components/JobTime';
import {probeCopy} from './probeCopy';
import {assessProbes,capacity,collect,probeSignals,healthGroup,type Sample} from './measurements';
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
  onAsset?:(code:string,id:number)=>void;
  develop?:()=>void;
  active:boolean;
  components: ComponentHealthReport[];
  providers: OpsProviderInfo[];
  clusters?: ClusterItem[];
  clustersReady: boolean;
  jobs: ComputeJob[];
  environment:string;
  reduced:boolean;
  reviewJobs:()=>Promise<ComputeJob[]|undefined>;
  openJobs:(term:string,status:string)=>void;
  jobsState: { initialized: boolean; error: string | null; countsChanged?:boolean; readAt?:number };
  associationsReady?:boolean;
  stats: {
    datasources?: number;
    runningJobs: number;
    onlineFeatures?: number;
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



// Desktop scrolls the document. On narrow screens the app column above the dock scrolls.
// Keep the row's viewport position rather than a container offset that can become stale
// when polling reorders rows or the viewport changes during inspection.
function restoreInspectionOrigin(id:string,top?:number) {
  const row=document.getElementById(id);
  const target=row??document.querySelector<HTMLElement>('.ops-switch [aria-pressed=true]');
  if(!target)return;
  target.focus({preventScroll:true});
  const column=target.closest<HTMLElement>('.app-canvas > .flex-1');
  const outer=column && /^(auto|scroll)$/.test(getComputedStyle(column).overflowY) ? column : window;
  if(row && top!=null)outer.scrollBy(0,row.getBoundingClientRect().top-top);
  const bounds=target.getBoundingClientRect();
  const header=column?.querySelector(':scope > header')?.getBoundingClientRect().bottom??0;
  const bottom=outer===window ? window.innerHeight : column!.getBoundingClientRect().bottom;
  if(bounds.top<header || bounds.bottom>bottom)target.scrollIntoView({block:'center',inline:'nearest'});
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
  components,active,associationsReady=false,
  providers,
  clusters = [],clustersReady,assets=[],onAsset,develop,
  jobs,
  jobsState,environment,reduced,reviewJobs,openJobs,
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
  const { t, locale, formatNumber, formatDateTime, formatTime } = useI18n();
  const copy=probeCopy[locale];
  const [expandedCode, setExpandedCode] = useState<string | null>(null);
  const [probingCode, setProbingCode] = useState<string | null>(null);
  const [spiOpen, setSpiOpen] = useState(false);
  const [latencyHistory, setLatencyHistory] = useState<Sample[]>([]);

  // Re-evaluate at the next age boundary even with polling disabled. Never trigger a probe here.
  const [clockTick,tick]=useState(0);
  const {rows,average:observation,included,excluded,nextChange}=useMemo(
    ()=>assessProbes(components,Date.now()),[components,clockTick,active]);
  useEffect(()=>{
    if(!active)return;
    const refresh=()=>tick(value=>value+1);
    const timer=Number.isFinite(nextChange)
      ?window.setTimeout(refresh,Math.min(2_147_483_647,Math.max(1,nextChange-Date.now()))):undefined;
    document.addEventListener('visibilitychange',refresh);
    return ()=>{window.clearTimeout(timer);document.removeEventListener('visibilitychange',refresh)};
  },[active,nextChange,clockTick]);

  // Sort strictly without collapsing multiple clusters of the same componentType!
  const sortedComponents = useMemo(() => {
    return [...rows].sort((a, b) => {
      const diff = statusPriority(a.status) - statusPriority(b.status);
      if (diff !== 0) return diff;
      const orderDiff = (COMPONENT_ORDER[a.componentType] ?? 50) - (COMPONENT_ORDER[b.componentType] ?? 50);
      if (orderDiff !== 0) return orderDiff;
      return a.instanceCode.localeCompare(b.instanceCode);
    });
  }, [rows]);

  const {grants}=usePermission();
  const countsReady = initialized && !loadError;
  const jobsReady = jobsState.initialized && !jobsState.error;
  const showJobs=mayOpen(grants,'jobs');
  // ID-based links need the registry. Code-only links also work for non-admins.
  const linksResolvable = clustersReady ||
    (assets.every(d => d.clusterId == null) && jobs.every(j => j.flinkClusterId == null));
  const showImpact = showJobs && associationsReady && linksResolvable;
  const [view,setView]=useState<'components'|'flow'|'jobs'>('components');
  const [filter,setFilter]=useState<'all'|'incident'|'unknown'|'ok'>('all');
  const [query,setQuery]=useState('');
  const [jobQuery,setJobQuery]=useState('');
  const [jobStatus,setJobStatus]=useState('');
  const [jobId,selectJob]=useState<number>();
  const reader=useJobReading(jobId!=null && showJobs && view==='jobs' && !jobsState.error
    ? jobs.find(job=>job.id===jobId) : undefined,environment);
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
  const [binding,setBinding]=useState('');
  const [order,setOrder]=useState('incident');
  const [jobScope,setJobScope]=useState('');
  const associations=useMemo(()=>new Map(components.map(comp=>{
    const group=clusters.find(c=>c.clusterCode===comp.instanceCode&&c.clusterType===comp.componentType);
    const related=assets.filter(d=>d.clusterId!=null?d.clusterId===group?.id:d.clusterCode===comp.instanceCode);
    const links=showImpact?jobs.filter(j=>(comp.componentType==='FLINK' && (j.flinkClusterId!=null?j.flinkClusterId===group?.id:j.flinkClusterCode===comp.instanceCode))||
      related.some(d=>j.datasourceIds?.includes(d.id)||j.sinkIds?.includes(d.id))):[];
    return [comp.instanceCode,{related,links,failures:links.filter(j=>jobState(j)==='FAILED').length}];
  })),[components,clusters,assets,jobs,showImpact]);
  const matches=sortedComponents.filter(c=>{
    const {links,failures}=associations.get(c.instanceCode)!;
    if(showImpact && (binding==='linked'&&!links.length||binding==='failed'&&!failures))return false;
    return [c.displayName,c.componentType,c.instanceCode].join(' ').toLowerCase().includes(query.trim().toLowerCase());
  });
  const visible=matches.filter(c=>filter==='all'||healthGroup(c.status)===filter)
    .sort((a,b)=>order==='jobs'?associations.get(b.instanceCode)!.links.length-associations.get(a.instanceCode)!.links.length:
      order==='name'?a.displayName.localeCompare(b.displayName):0);
  const timed=visible.some(c=>c.timed);
  const hasProbe=visible.some(c=>Number.isFinite(Date.parse(c.checkedAt)));
  useEffect(()=>{setLatencyHistory(prev=>collect(prev,observation));},[observation]);
  const slotInfo=capacity(rows.filter(c=>c.componentType==='FLINK'));
  const byFailure=(a:ComputeJob,b:ComputeJob)=>Number(jobState(b)==='FAILED')-Number(jobState(a)==='FAILED');
  const scopeReady = jobsReady && (!jobScope || (countsReady && showImpact && associations.has(jobScope)));
  const scoped = !scopeReady ? [] : jobScope ? associations.get(jobScope)!.links : jobs;
  const listed=scoped.filter(j=>(!jobStatus||jobState(j)===jobStatus) &&
    matchesJob(j,jobQuery)).sort(byFailure);
  const linkedAssets=(ids:number[])=>assets.filter(d=>ids.includes(d.id));
  const assetLink=(d:typeof assets[number],origin:string)=><button key={d.id} className="ops-link" onClick={()=>{setBack(origin);onAsset?.(d.datasourceCode,d.id);}}>#{d.id} · {d.datasourceType} · {d.datasourceCode}</button>;
  function reset(){setBinding('');setFilter('all');setQuery('');setJobQuery('');setJobStatus('');setJobScope('');setOrder('incident');}
  const [originView,setOriginView]=useState<{
    view:'flow'|'components';focus:string;top?:number;jobQuery:string;jobStatus:string;jobScope:string;jobId?:number;
  }>();
  useEffect(()=>{
    if(jobId!=null && (jobsState.error || (jobsReady && !listed.some(j=>j.id===jobId))))selectJob(undefined);
  },[jobsReady,jobsState.error,jobId,listed]);
  const [statsRoute]=useState(()=>crypto.getRandomValues(new Uint32Array(4)).join('-'));
  const navigation=React.useRef(0);
  useEffect(()=>{if(!active)navigation.current++},[active]);
  useEffect(()=>()=>{navigation.current++},[]);
  async function inspectJob(id?:number,scope='',failed=false,replay=false){
    if(view==='jobs')return;
    // The inspection and its source share /ops. Keep queries, counts and IDs out of history.
    if(id==null && !replay){
      window.history.replaceState({...window.history.state,opsRoot:statsRoute},'');
      window.history.pushState({nav:'ops',opsPreview:statsRoute,failed},'');
    }
    const seq=++navigation.current;
    const focus=scope?'instance-'+scope:view==='flow'?'flow-'+id:failed?'ops-failed':'ops-total';
    const top=document.getElementById(focus)?.getBoundingClientRect().top;
    setOriginView({view,focus,top,jobQuery,jobStatus,jobScope,jobId});
    setJobScope(scope);setJobQuery('');setJobStatus(failed?'FAILED':'');selectJob(id);setView('jobs');
    await reviewJobs();
    requestAnimationFrame(()=>{
      if(navigation.current===seq)(document.getElementById('job-'+id)??document.getElementById('ops-return'))?.focus();
    });
  }
  const [restore,setRestore]=useState<{seq:number;focus:string;top?:number}>();
  React.useLayoutEffect(()=>{
    if(!restore)return;
    setRestore(undefined);
    if(active && navigation.current===restore.seq)restoreInspectionOrigin(restore.focus,restore.top);
  },[restore,active]);
  async function switchView(next:typeof view){
    if(window.history.state?.opsPreview===statsRoute)window.history.replaceState({nav:'ops'},'');
    const seq=++navigation.current;
    if(originView){
      setJobQuery(originView.jobQuery);setJobStatus(originView.jobStatus);setJobScope(originView.jobScope);
      selectJob(originView.jobId);setOriginView(undefined);
    }
    const previousFocus=document.activeElement;
    setView(next);
    if(!originView)return;
    await reviewJobs();
    if(document.activeElement!==document.body && document.activeElement!==previousFocus)return;
    // Commit with the refreshed list so the measured layout includes links and details.
    if(navigation.current===seq && next===originView.view)
      setRestore({seq,focus:originView.focus,top:originView.top});
  }
  useEffect(()=>{
    if(!active || !showJobs)return;
    const restore=(event:PopStateEvent)=>{
      if(event.state?.opsRoot===statsRoute && originView)void switchView(originView.view);
      else if(event.state?.opsPreview===statsRoute && view==='components')
        void inspectJob(undefined,'',event.state.failed===true,true);
    };
    window.addEventListener('popstate',restore);
    return ()=>window.removeEventListener('popstate',restore);
  });
  function returnToOrigin(){
    if(!originView)return;
    if(window.history.state?.opsPreview===statsRoute)window.history.back();
    else void switchView(originView.view);
  }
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
    if(comp.status!=='DOWN')return t('ux.unconfirmed');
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
  const probeLabel=(row:typeof rows[number])=>{
    if(row.freshness==='recent')return renderStatusMeta(row.status).text;
    if(row.freshness==='undated' && row.recordedStatus==='UNKNOWN' && !row.checkedAt)return copy.never;
    return copy[row.freshness];
  };
  const exclusions=(Object.keys(excluded) as (keyof typeof excluded)[])
    .filter(key=>excluded[key]>0).map(key=>copy[key]+' '+excluded[key]).join(' · ');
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
        <button aria-pressed={view==='components'} onClick={()=>switchView('components')}>{t('ops.sectionComponents')}</button>
        <button aria-pressed={view==='flow'} onClick={()=>switchView('flow')}>{t('ux.flowView')}</button>
        {showJobs && <button aria-pressed={view==='jobs'} onClick={()=>switchView('jobs')}>{t('ux.watch')}</button>}
      </div>
      <span role="status">{lastUpdatedAt?copy.read+' '+formatTime(lastUpdatedAt):'—'}</span>
      {showJobs && <span data-testid="ops-jobs-read">{t('ux.jobsRead',{time:jobsReady && jobsState.readAt?formatTime(jobsState.readAt):'—'})}</span>}
      <label title={t('ops.cachedReadOnlyHint')}><input type="checkbox" checked={autoRefresh} onChange={onToggleAutoRefresh}/> {t('ux.autoCheck')}</label>
      {canProbe && <button className="ops-probe" data-testid="ops-hero-refresh" disabled={probingAll||!!probingCode||loading}
        onClick={onProbeAll}><RefreshCw size={14}/>{t(probingAll?'ops.probing':'ops.activeProbeAll')}</button>}
    </div>
    {loadError && <div role="alert" className="bd-error">{t('ops.loadErrorTitle')} · {t('ops.loadErrorHint')} <button onClick={onRefreshAll}>{t('common.retry')}</button></div>}
    {showJobs && jobsReady && jobsState.countsChanged && <p role="status" data-testid="ops-count-change">{t('ux.jobCountChange')}</p>}
    {reduced && <p role="status" data-testid="ops-access-change">{t('ux.jobReduced')}</p>}
    {view==='components' && <>
      {showJobs && <div className="flex flex-wrap items-center gap-2">
        <button className="ops-link min-h-[42px]" id="ops-total" data-testid="ops-total" disabled={!jobsReady}
          onClick={()=>inspectJob()}>{t('ops.allJobs')} · {jobsReady?jobs.length:'—'}</button>
        <button className="ops-link min-h-[42px]" id="ops-failed" data-testid="ops-failed" disabled={!jobsReady}
          onClick={()=>inspectJob(undefined,'',true)}>{t('jobs.statusFailed')} · {jobsReady?jobs.filter(j=>jobState(j)==='FAILED').length:'—'}</button>
        {jobsState.error && <button className="ops-link" onClick={()=>reviewJobs()}>{t('common.loadFailed')} · {t('common.retry')}</button>}
      </div>}
      <div className="ops-summary" data-samples={Number(!!slotInfo)+Number(!!observation)}>
        {groups.map(([key,label])=><button key={key} data-alert={key==='incident' && matches.some(c=>healthGroup(c.status)==='incident')} aria-pressed={filter===key} data-group={key} onClick={()=>setFilter(key)}>
          <span>{t(key==='unknown'?'ops.statusUnknown':label)}</span><strong data-testid={key==='all'?'ops-stat-components-value':undefined}>{!countsReady?'—':
          key==='all'?matches.length:matches.filter(c=>healthGroup(c.status)===key).length}</strong>
        </button>)}
        {slotInfo&&<div>{t('ops.flinkSlotsTitle')}<strong data-testid="slot-capacity">{(slotInfo.used??'—')+'/'+slotInfo.total}</strong></div>}
        {countsReady&&observation&&<div data-testid="ops-mean">{t('ux.meanCheck')} · {included}/{rows.length}<strong>{formatNumber(observation.ms)+' ms'}
          {sparkPoints.length>1 && <svg data-testid="latency-trend" width="74" height="24" viewBox="0 0 120 38" aria-hidden><path d={sparkLinePath} fill="none" stroke="currentColor" strokeWidth="2"/></svg>}
        </strong></div>}
      </div>
      {countsReady && rows.some(row=>row.freshness!=='undated') &&
        <details className="text-xs text-[var(--ws-muted)] py-1" data-testid="probe-scope">
          <summary className="cursor-pointer w-fit py-1">{copy.scope} · {copy.rule}</summary>
          <p className="pb-1">{copy.explanation}</p>
          {!!exclusions&&<p className="pb-1">{copy.excluded} · {exclusions}</p>}
        </details>}
      <div className="ops-search ops-filters"><Search size={15}/><input type="search" aria-label={t('ux.lookup')} placeholder={t('ux.lookup')} value={query} onChange={e=>setQuery(e.target.value)}/>
        {showJobs && !showImpact && <span>{t('ux.incompleteLink')}</span>}
        {showImpact&&<select aria-label={t('ux.jobCount')} value={binding} onChange={e=>setBinding(e.target.value)}>
          <option value="">{t('off.all')}</option>
          <option value="linked">{t('ux.boundOnly')}</option>
          <option value="failed">{t('ux.failedOnly')}</option>
        </select>}
        <select aria-label={t('ux.orderBy')} value={order} onChange={e=>setOrder(e.target.value)}>
          <option value="incident">{t('ux.incidentFirst')}</option>
          {showImpact&&<option value="jobs">{t('ux.jobFirst')}</option>}
          <option value="name">{t('ux.instanceName')}</option>
        </select>
        <span role="status">{countsReady ? `${visible.length} / ${components.length}` : '—'}</span>
        {(query||filter!=='all'||binding||order!=='incident') && <button className="ops-link" onClick={reset}>{t('ux.resetAssets')}</button>}
        {!hasProbe&&!!visible.length&&<p className="ops-no-time">{t('ux.noProbeTime')}</p>}
      </div>
      <div className="ops-table ops-instances" style={{'--ops-columns':[
        'minmax(160px,1.2fr)','80px',timed?'85px':'',hasProbe?'108px':'',showImpact?'minmax(140px,1fr)':'','minmax(120px,1.3fr)'
      ].join(' ')} as React.CSSProperties}>
        <div className="ops-record ops-cols"><span>{t('ux.instanceName')}</span><span>{t('off.status')}</span>
          {timed&&<span>{t('ux.latency')}</span>}{hasProbe&&<span>{t('ux.regProbe')}</span>}
          {showImpact&&<span>{t('ux.jobCount')}</span>}<span>{t('ops.detailMessage')}</span>
        </div>
        {!visible.length && !loadError && <p className="p-5">{t(!initialized || loading?'common.loading':components.length?'ux.noMatch':'ops.emptyComponents')}</p>}
        {visible.map((comp,index)=>{
              const isExpanded = expandedCode === comp.instanceCode;
              const webUi = resolveDynamicWebUi(comp, clusters);
              const blockedRemote = webUi ? isRemoteBlockedLocalUrl(webUi.url) : false;
              const metricEntries = Object.entries(comp.metrics || {});
          const signals=probeSignals(comp.message);
          const {related,links,failures}=associations.get(comp.instanceCode)!;
          const origin='instance-'+comp.instanceCode;
          const groupKey=healthGroup(comp.status);
          const heading=order==='incident'&&filter==='all'&&(!index||healthGroup(visible[index-1].status)!==groupKey);
          return <React.Fragment key={origin}>{heading&&<h3 className="ops-group">
            {t(groups.find(([key])=>key===groupKey)![1])} · {visible.filter(item=>healthGroup(item.status)===groupKey).length}
          </h3>}<article data-testid={'component-row-'+comp.instanceCode}>
            <button id={origin} aria-expanded={isExpanded} className="ops-record" onClick={()=>setExpandedCode(isExpanded?null:comp.instanceCode)}>
              <span>{isExpanded?<ChevronDown size={14}/>:<ChevronRight size={14}/>}<b>{comp.displayName}</b> <code>{comp.instanceCode}</code></span>
              <span data-group={healthGroup(comp.status)}>{probeLabel(comp)}</span>
              {timed&&<span><span className="compact-label">{t('ux.latency')} </span>{comp.timed?formatNumber(comp.latencyMs)+' ms':'—'}</span>}
              {hasProbe&&<time><span className="compact-label">{t('ux.regProbe')} </span>{comp.freshness==='undated'?'—':comp.freshness==='recent'?formatTime(comp.checkedAt):formatDateTime(comp.checkedAt)}</time>}
              {showImpact&&<span className="ops-linked" data-failures={failures>0}>
                {links.length?t('ux.linkedState',{count:links.length,failed:failures}):<><span className="compact-label">{t('ux.jobCount')} </span>0</>}
              </span>}
              <span className="truncate ops-diagnosis" title={describe(comp)}>{groupKey==='incident'?describe(comp):''}</span>
            </button>
            {isExpanded && <div className="ops-context" data-testid={comp.componentType==='DORIS'?'doris-health':undefined}>
              <b>{comp.componentType} {comp.version}</b>
              {canProbe&&<button type="button" className="ops-link" disabled={probingAll||!!probingCode||loading}
                data-testid={`probe-btn-${comp.instanceCode}`} onClick={()=>handleSingleProbe(comp.instanceCode)}>
                {probingCode===comp.instanceCode?t('ops.probing'):t('ops.probeOne')}
              </button>}
              {showJobs && !showImpact && <span>{t('ux.incompleteLink')}</span>}
              {!!links.length&&<span className="ops-impact">{t('ux.notCause')}</span>}
              {links.length>1&&<button className="ops-link" onClick={()=>inspectJob([...links].sort(byFailure)[0].id,comp.instanceCode)}>{t('ux.watch')} ({links.length})</button>}
              {[...links].sort(byFailure).slice(0,3).map(j=><button key={j.id} className="ops-link" onClick={()=>inspectJob(j.id,comp.instanceCode)}>{j.jobName} · {t(jobStateKey(jobState(j)))}</button>)}
              {!!related.length && <span>{t('ux.related')}</span>}{related.map(d=>assetLink(d,origin))}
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
                            {Number.isFinite(Date.parse(comp.checkedAt))?formatDateTime(comp.checkedAt):'—'}
                            {comp.freshness!=='recent' && <p>{copy.prior} · {renderStatusMeta(comp.recordedStatus).text}
                              {comp.freshness!=='undated' && Number.isFinite(comp.latencyMs) && comp.latencyMs>=0 && ' · '+formatNumber(comp.latencyMs)+' ms'}
                            </p>}
                            {comp.freshness==='recent' && !comp.timed && <p>{copy.untimed}</p>}
                          </div>
                        </div>
                      </div>

                      <div className="rounded-xl bg-white dark:bg-slate-900/80 border border-slate-200/80 dark:border-slate-800 px-3.5 py-2.5 text-xs text-slate-700 dark:text-slate-300 break-words">
                        <span className="font-semibold text-slate-500 dark:text-slate-400 mr-2">
                          {t('ops.detailMessage')}:
                        </span>
                        {describe({...comp,status:comp.recordedStatus})}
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
                {!canProbe&&<span className="bd-muted">{t('ops.cachedReadOnlyHint')}</span>}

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
          </article></React.Fragment>;
        })}
      </div>
      {providers.length > 0 && (
        <section className="ops-providers">
          <button type="button" onClick={()=>setSpiOpen(v=>!v)} aria-expanded={spiOpen}>
            {spiOpen?<ChevronDown size={16}/>:<ChevronRight size={16}/>}
            {t('ops.spiTitle')} ({providers.length})
          </button>
          {spiOpen && <ul>{providers.map(p=><li key={p.componentType}>
            <b>{p.componentType}</b><span title={p.providerClass}>{p.providerClass.split('.').pop()}</span>
            <span>{(p.supportedOperations||[]).join(' · ')||'—'}</span>
          </li>)}</ul>}
        </section>
      )}
    </>}
    {view==='jobs' && showJobs && <>
      {originView && <button id="ops-return" data-testid="ops-return" className="ops-link min-h-[42px]"
        onClick={returnToOrigin}>← {t(originView.view==='flow'?'ux.flowView':'ops.sectionComponents')}</button>}
      {jobsState.error && <button className="ops-link" onClick={()=>reviewJobs()}>{t('common.retry')}</button>}
      <div className="ops-search"><Search size={15}/><input type="search" value={jobQuery} aria-label={t('ux.lookup')} placeholder={t('ux.lookup')} onChange={e=>setJobQuery(e.target.value)}/>
        <select aria-label={t('ux.watch')} value={jobStatus} onChange={e=>setJobStatus(e.target.value)}>
          <option value="">{t('off.all')}</option>
          {[...new Set([...(jobStatus?[jobStatus]:[]),...(jobsReady?jobs.map(jobState):[])])].map(status=><option key={status} value={status}>{t(jobStateKey(status))}</option>)}
        </select>
        {jobScope&&<button className="ops-link" onClick={()=>setJobScope('')}>{t('ux.jobScopeTitle')} · {jobScope} ×</button>}
        <span role="status" data-testid="inspection-scope">{scopeReady ? t('ux.jobScope',{count:listed.length,total:scoped.length}) : '—'}</span>
        {(jobStatus||jobQuery) && <button className="ops-link" onClick={()=>{setJobQuery('');setJobStatus('');}}>{t('ux.resetAssets')}</button>}
        <button className="ops-link min-h-[42px]" data-testid="ops-open-jobs" onClick={()=>openJobs(jobScope?'':jobQuery,jobScope?'':jobStatus)}>
          {jobScope?t('ops.allJobs'):t('ux.openJobList')}{!jobScope && jobStatus && ' · '+t(jobStateKey(jobStatus))}
        </button>
      </div>
      <div className="ops-table">
        <div className="ops-job ops-cols"><span>{t('jobs.formJobName')}</span><span>{t('jobs.formJobCode')}</span><span>{t('off.status')}</span><span>Flink</span><span>{t('jobs.metaUpdated')}</span></div>
        {!listed.length && <p className="p-5">{t(!jobsReady ? (jobsState.error ? 'common.loadFailed' : 'common.loading')
          : !scopeReady ? 'ux.incompleteLink' : jobs.length ? 'ux.noMatch' : 'ux.noJobs')}</p>}
        {listed.map(j=><article key={j.id}>
          <button className="ops-job" id={'job-'+j.id} aria-expanded={jobId===j.id} onClick={()=>selectJob(jobId===j.id?undefined:j.id)}>
            <b>{j.jobName}</b><code>{j.jobCode}</code><span>{t(jobStateKey(jobState(j)))}</span><span>{j.flinkClusterCode||'—'}</span><JobTime value={j.updatedAt}/>
          </button>
          {jobId===j.id && <div className="ops-context">
            <JobDiagnostic reader={reader} job={j} environment={environment} back={()=>{
              selectJob(undefined);
              document.getElementById('job-'+j.id)?.focus();
            }}/>
            {j.flinkJobId?<code>{j.flinkJobId}</code>:<span>{t('ux.noJobId')}</span>}
            {j.attemptStatus&&<span>{t('ux.attemptState')} · {t(jobStateKey(j.attemptStatus))}</span>}<span>{t('jobs.metaParallelism')} {j.parallelism}</span>
            {linkedAssets([...(j.datasourceIds??[]),...(j.sinkIds??[])]).map(d=>assetLink(d,'job-'+j.id))}
          </div>}
        </article>)}
      </div>
    </>}
    {view==='flow' && <section data-testid="live-pipeline-topology" className="ops-table">
      <div className="ops-flow ops-cols"><span>{t('ux.jobInputs')}</span><span>Flink</span><span>{t('ux.jobOutputs')}</span></div>
      {showJobs && !jobsReady ? <p className="p-5">{t(jobsState.error ? 'common.loadFailed' : 'common.loading')}</p>
        : showJobs && jobs.length?jobs.map(j=><div key={j.id} className="ops-flow">
        <div>{linkedAssets(j.datasourceIds??[]).length?linkedAssets(j.datasourceIds??[]).map(d=>assetLink(d,'flow-'+j.id)):'—'}</div>
        <button className="ops-link" id={'flow-'+j.id} onClick={()=>inspectJob(j.id)}>{j.jobName} · {t(jobStateKey(jobState(j)))}</button>
        <div>{linkedAssets(j.sinkIds??[]).length?linkedAssets(j.sinkIds??[]).map(d=>assetLink(d,'flow-'+j.id)):'—'}</div>
      </div>):<p className="p-5">{t('ux.unlinked')}</p>}
      <div className="ops-context">
        {sortedComponents.map(c=><button key={c.instanceCode} className="ops-link" onClick={()=>{reset();setView('components');setExpandedCode(c.instanceCode);
          requestAnimationFrame(()=>document.getElementById('instance-'+c.instanceCode)?.focus());}}>{c.componentType} / {c.instanceCode} · {probeLabel(c)}</button>)}
      </div>
      <div className="ops-context">
        {mayOpen(grants,'datasources') && <button className="ops-link" onClick={()=>onNavigate('datasources')}>{t('ops.statDatasources')} {stats.datasources ?? '—'}</button>}
        {mayOpen(grants,'features') && <button className="ops-link" onClick={()=>onNavigate('features')}>{t('ops.statFeatures')} {stats.onlineFeatures ?? '—'}</button>}
      </div>
    </section>}
  </div>;
};
