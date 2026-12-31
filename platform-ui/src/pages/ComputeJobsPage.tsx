import type {Deployment, Review} from './offline/integration/deployment';
import {actionCopy, JobActionStatus, useJobActions} from './JobActionStatus';
import {JobDiagnostic,useJobReading} from './JobDiagnostic';
import {jobState as stateOf,matchesJob,jobStateKey,jobGuidance} from '../utils/jobSearch';
import {JobBindings} from './JobBindings';
import {JobTime} from '../components/JobTime';
import {featureJobSeed,type FeatureJobSeed} from '../utils/jobContracts';
import { JobCreateDrawer, type LaunchGate } from './JobCreateDrawer';
import { usePermission } from '../security/PermissionGate';
import React, { useEffect, useMemo, useState } from 'react';
import {
  RefreshCw,
  StopCircle,
  ExternalLink,
  Plus,
  MoreHorizontal,
  Lock,
  Copy,
  Check,
  ChevronDown,
  Activity,
  Cpu,
  AlertTriangle,
  ShieldCheck,
  Server,
} from 'lucide-react';
import { bdpApi, isAbortError } from '../api/client';
import type { ClusterItem, ComputeJob, DatasourceAsset, UserRole } from '../types/api';
import { useI18n } from '../i18n/I18nContext';
import { isRemoteBlockedLocalUrl } from '../utils/network';
import { ConfirmDialog } from '../components/ConfirmDialog';

const EXPERIMENTAL_FLINK_MODES = new Set(['YARN_APPLICATION', 'KUBERNETES_APPLICATION']);
const ACTIVE_JOB_STATES = new Set(['SUBMITTING', 'REPLAYING', 'WARMING_UP', 'RUNNING', 'ONLINE']);

export interface JobFilters {
  term?:string; statusFilter?:string; order?:string; selected?:number;
}
export interface JobView extends JobFilters {
  unverifiedStops?:WeakSet<ComputeJob>;
  gate?:LaunchGate;
  returnPlan?:Deployment;
  seed?:FeatureJobSeed & {deployment?:Deployment};
  featureOrigin?:string;
  returnFocus?:string;
}

interface ComputeJobsPageProps {
  view?:JobView;
  inspection?:JobFilters;
  countsChanged?:boolean;
  environmentId?:number|null;
  environment:string;
  inspectAsset?:(code:string,id:number)=>void;
  goStudio?:()=>void;
  goFeatures?:()=>void;
  returnToFeature?:()=>void;
  returnDesign?:(plan:Deployment)=>void;
  jobs: ComputeJob[];
  datasources: DatasourceAsset[];
  clusters?: ClusterItem[];
  userRole?: UserRole;
  initialized?: boolean;
  loadError?: string | null;
  onRefresh: () => Promise<void>;
  reviewDeployment:Review;
  reloadBindings:(signal:AbortSignal)=>Promise<DatasourceAsset[]|undefined>;
  readJobs: (signal?:AbortSignal)=>Promise<ComputeJob[]|undefined>;
  onNotify: (type: 'success' | 'error' | 'info', title: string, detail?: string) => void;
}

export const ComputeJobsPage: React.FC<ComputeJobsPageProps> = ({
  jobs,
  datasources,
  clusters: propClusters,
  goStudio, goFeatures, returnToFeature, returnDesign, view, inspection, countsChanged, inspectAsset, environmentId, environment,
  userRole = 'ADMIN',
  initialized = true,
  loadError = null,
  onRefresh, readJobs, reviewDeployment, reloadBindings,
  onNotify,
}) => {
  const { t, locale, formatDateTime, formatNumber } = useI18n();
  const copy = actionCopy[locale];
  const { act } = usePermission();
  const launch = act('jobs:job:launch');
  const sync = act('jobs:job:sync');
  const reconcile = act('jobs:job:reconcile');
  const cancel = act('jobs:job:cancel');
  const canMutate = launch || sync || cancel || reconcile;

  const [fetchedFlinkClusters, setFetchedFlinkClusters] = useState<ClusterItem[]>([]);

  useEffect(() => {
    if (propClusters && propClusters.some((c) => c.clusterType === 'FLINK')) return;
    let mounted = true;
    bdpApi
      .listClusters('FLINK')
      .then((list) => {
        if (mounted) setFetchedFlinkClusters(list);
      })
      .catch((err) => {
        if (!isAbortError(err)) {
          // ignore
        }
      });
    return () => {
      mounted = false;
    };
  }, [propClusters]);

  const flinkClusters = useMemo(() => {
    const fromProps = (propClusters || []).filter((c) => c.clusterType === 'FLINK');
    return fromProps.length > 0 ? fromProps : fetchedFlinkClusters;
  }, [propClusters, fetchedFlinkClusters]);

  const [fromFeature]=useState(()=>view?.seed);
  const [useSeed,setUseSeed]=useState(!!fromFeature && !view?.gate?.draft);
  useEffect(()=>{if(view)delete view.seed},[view]);
  const inputAsset=datasources.find(d=>d.id===fromFeature?.input);
  const outputAsset=datasources.find(d=>d.id===fromFeature?.output);
  const verified=useSeed && inputAsset && outputAsset ? featureJobSeed(inputAsset,outputAsset,environmentId??null) : undefined;
  const seed=verified && verified.key===fromFeature?.key ? fromFeature : undefined;
  const [createDrawerOpen,setCreateDrawerOpen]=useState(()=>!!seed && launch && !view?.gate?.sending);
  const gate=useMemo<LaunchGate>(()=>view ? (view.gate??={submitted:new Set<string>()}) : {submitted:new Set<string>()},[view]);
  useEffect(()=>{if(!launch){delete gate.draft;delete gate.pending;delete gate.recheck;setCreateDrawerOpen(false)}},[launch,gate]);
  const [openMenuJobId, setOpenMenuJobId] = useState<number | null>(null);
  const [stopTarget, setStopTarget] = useState<ComputeJob | null>(null);
  const [copiedId, setCopiedId] = useState<string | null>(null);

  const unverifiedStops = useMemo(() => view
    ? (view.unverifiedStops ??= new WeakSet<ComputeJob>()) : new WeakSet<ComputeJob>(), [view]);
  const actions = useJobActions(jobs, environmentId, initialized, onRefresh, unverifiedStops);

  useEffect(() => {
    if (openMenuJobId === null) return;
    const onDocClick = () => setOpenMenuJobId(null);
    window.addEventListener('click', onDocClick);
    return () => window.removeEventListener('click', onDocClick);
  }, [openMenuJobId]);

  const sortedJobs = useMemo(() => {
    return [...jobs].sort((a, b) => {
      const aActive = ACTIVE_JOB_STATES.has(stateOf(a));
      const bActive = ACTIVE_JOB_STATES.has(stateOf(b));
      if (aActive && !bActive) return -1;
      if (!aActive && bActive) return 1;
      return b.id - a.id;
    });
  }, [jobs]);
  const dsMap = new Map(datasources.map((d) => [d.id, d]));
  const [flowOpen,setFlowOpen]=useState(false);
  const flowButton=React.useRef<HTMLButtonElement>(null);
  const filters=inspection??view;
  const [term,setTerm]=useState(filters?.term??'');
  const [statusFilter,setStatusFilter]=useState(filters?.statusFilter??'');
  const [order,setOrder]=useState(filters?.order??'incident');
  const input=React.useRef<HTMLInputElement>(null);
  const [selected,setSelected]=useState<number|undefined>(filters?.selected);
  const reader=useJobReading(selected!=null && !loadError
    ? jobs.find(job=>job.id===selected) : undefined,environment);
  useEffect(()=>{
    if(filters)Object.assign(filters,{term,statusFilter,order,selected});
  },[filters,term,statusFilter,order,selected]);
  useEffect(()=>{
    if(inspection && !view?.returnFocus)input.current?.focus();
  },[inspection,view]);
  useEffect(()=>{
    if(!initialized || !view?.returnFocus)return;
    const frame=requestAnimationFrame(()=>{
      const element=document.getElementById(view.returnFocus!) ||
        document.getElementById('job-ref-'+selected) || input.current;
      view.returnFocus=undefined;
      element?.focus();
      element?.scrollIntoView({block:'center'});
    });
    return ()=>cancelAnimationFrame(frame);
  },[view,initialized,selected]);
  const severity=(job:ComputeJob)=>['FAILED','UNKNOWN'].includes(stateOf(job))?0:ACTIVE_JOB_STATES.has(stateOf(job))?1:2;
  const listing=sortedJobs.filter(job=>(!statusFilter||stateOf(job)===statusFilter)&&matchesJob(job,term,dsMap)).sort((a,b)=>order==='name'?a.jobName.localeCompare(b.jobName):
      (order==='incident'?severity(a)-severity(b):0)||String(b.updatedAt).localeCompare(String(a.updatedAt))||b.id-a.id);
  useEffect(()=>{
    if(selected!=null && initialized && (loadError || !listing.some(j=>j.id===selected))){
      setSelected(undefined);
      setOpenMenuJobId(null);
    }
  },[initialized,loadError,listing,selected]);
  function closeDetail(id:number){
    setOpenMenuJobId(null);
    setSelected(undefined);
    const row=document.getElementById('job-ref-'+id);
    row?.focus({preventScroll:true});
    row?.scrollIntoView({block:'center'});
  }
  const clearJobs=()=>{setTerm('');setStatusFilter('');setSelected(undefined);input.current?.focus()};

  function openCreateDrawer(){
    if(!launch)return;
    if(gate.sending){onNotify('info',t('jobs.formSubmitting'),gate.sending);return;}
    setUseSeed(false);
    setCreateDrawerOpen(true);
  }
  function inspectSubmission(code:string,id?:number){
    delete gate.draft;
    setCreateDrawerOpen(false);
    setStatusFilter('');
    setTerm(id?'#'+id:code);
    setSelected(id);
    requestAnimationFrame(()=>{
      const target=(id && document.getElementById('job-ref-'+id)) || input.current;
      target?.focus();
      target?.scrollIntoView({block:'center'});
    });
  }

  const handleSync = (job: ComputeJob, manual = false) => {
    if (!(manual ? reconcile : sync)) return;
    if (manual) {
      const attempt = job.activeAttemptId;
      const appId = window.prompt(t('jobs.applicationId'), job.externalAppId ?? '')?.trim();
      if (!attempt || !appId) return;
      void actions.run(job, 'checking', () => bdpApi.reconcileJob(job.id, attempt, appId));
    } else {
      void actions.run(job, 'checking', () => bdpApi.syncJob(job.id));
    }
  };

  // A list replacement must invalidate a confirmation opened on the old snapshot.
  const repeatingStop = !!stopTarget && stateOf(stopTarget) === 'CANCEL_REQUESTED';
  const stopCurrent = !!stopTarget && cancel && initialized && !loadError &&
    jobs.includes(stopTarget) && !actions.phaseFor(stopTarget);
  useEffect(()=>{if(!stopCurrent)setStopTarget(null)},[stopCurrent]);
  const handleConfirmStop = () => {
    if (!stopTarget || !stopCurrent) return;
    setStopTarget(null);
    void actions.run(stopTarget, 'stopping', () => bdpApi.cancelJob(stopTarget.id));
  };

  const handleCopyJobId = async (flinkJobId: string) => {
    try {
      await navigator.clipboard.writeText(flinkJobId);
      setCopiedId(flinkJobId);
      setTimeout(() => setCopiedId(null), 1600);
    } catch {
      // ignore clipboard errors
    }
  };

  const formatJobStatus=(status:string)=>({text:t(jobStateKey(status))});

  const formatCheckpointSummary = (job: ComputeJob) => {
    const cfg = job.jobConfig || {};
    const cpTs = cfg.lastSuccessfulCheckpointAt ?? cfg.lastCheckpointTimestamp;
    if (cpTs && (typeof cpTs === 'number' || typeof cpTs === 'string')) {
      return formatDateTime(cpTs);
    }
    const completed = cfg.completedCheckpoints ?? cfg.checkpointsCompleted;
    if (typeof completed === 'number') {
      return formatNumber(completed);
    }
    return t('common.unknown');
  };


  const flinkClusterMap = new Map(flinkClusters.map((c) => [c.id, c]));
  return (
    <div className="jobs-workspace">
      {inspection && <div className="flex items-center flex-wrap gap-2 text-sm">
        <button type="button" className="ops-link min-h-[42px]" data-testid="jobs-return-ops"
          onClick={()=>window.history.back()}>← {t('ux.jobListBack')}</button>
        <span className="bd-muted" role="status">{t(countsChanged?'ux.jobCountChange':'ux.jobListScope')}</span>
      </div>}
      {returnToFeature && <button className="ops-link" type="button" data-testid="return-to-feature" onClick={returnToFeature}>← {t('ux.ajReturn')}</button>}
      <div className="jobs-heading">
        <h1>{t('ux.streamJobs')} {!canMutate && <small>{t('rbac.viewerReadOnly')}</small>}</h1>
        <div className="jobs-tools">
          <button type="button" className="bd-btn" ref={flowButton} aria-expanded={flowOpen}
            aria-controls="job-flow" onClick={()=>setFlowOpen(!flowOpen)}>
            {t('ux.jobFlow')}<ChevronDown size={14} aria-hidden/>
          </button>
          <button
            type="button"
            onClick={onRefresh}
            aria-label={t('common.refresh')}
            className="min-w-[42px] min-h-[42px] px-3 rounded-xl bg-white/90 hover:bg-slate-50 dark:bg-slate-800/90 dark:hover:bg-slate-700 border border-slate-200 dark:border-slate-700 text-slate-600 hover:text-slate-900 dark:text-slate-300 dark:hover:text-white inline-flex items-center justify-center transition shadow-sm"
          >
            <RefreshCw className="w-4 h-4" />
          </button>
          {launch && (
            <button
              type="button"
              onClick={openCreateDrawer}
              data-testid="jobs-new-btn"
              className="min-h-[42px] px-4 rounded-xl bg-gradient-to-r from-indigo-500 via-sky-500 to-cyan-500 hover:from-indigo-400 hover:to-cyan-400 text-white text-sm font-semibold inline-flex items-center gap-1.5 shadow-md shadow-indigo-500/20 transition"
            >
              <Plus className="w-4 h-4" />
              <span>{t(gate.pending?'ux.jobCheck':gate.draft && !createDrawerOpen?'ux.ajResume':'jobs.newJobBtn')}</span>
            </button>
          )}
        </div>
      </div>

      {launch && !createDrawerOpen && gate.draft && <p className="bd-muted break-all" role="status">{t(gate.pending?'ux.jobSubmitUnknown':'ux.ajSaved')} · {gate.pending?.code ?? gate.draft.name.slice(0,68)}</p>}
      <div id="job-flow" hidden={!flowOpen} onKeyDown={e=>{
        if(e.key==='Escape'){setFlowOpen(false);flowButton.current?.focus();}
      }}>
        <p>{t('ux.jobPurpose')}</p>
        {goStudio&&<button className="ops-link" onClick={goStudio}>← {t('nav.schedulerFull')}</button>}
        {goFeatures&&<button className="ops-link" onClick={goFeatures}>{t('nav.featuresFull')} →</button>}
      </div>
      {/* Managed Jobs List */}
      <section className="space-y-3">
        <div className="job-find">
          <input ref={input} type="search" aria-label={t('ux.findJobs')} placeholder={t('ux.findJobs')} value={term}
            onChange={e=>{setTerm(e.target.value);setSelected(undefined)}}/>
          <select aria-label={t('off.status')} value={statusFilter} onChange={e=>{setStatusFilter(e.target.value);setSelected(undefined)}}>
            <option value="">{t('off.status')} · {t('off.all')}</option>
            {[...new Set([...(statusFilter?[statusFilter]:[]),...(initialized && !loadError?jobs.map(stateOf):[])])].map(s=><option key={s} value={s}>{formatJobStatus(s).text}</option>)}
          </select>
          <select aria-label={t('ux.orderBy')} value={order} onChange={e=>setOrder(e.target.value)}>
            <option value="incident">{t('ux.incidentFirst')}</option>
            <option value="time">{t('jobs.metaUpdated')}</option>
            <option value="name">{t('jobs.formJobName')}</option>
          </select>
          <span role="status">{initialized && !loadError ? `${listing.length} / ${jobs.length}` : '—'}</span>
          {(term||statusFilter)&&<button className="ops-link" onClick={clearJobs}>{t('ux.clearFilter')}</button>}
        </div>

        {loadError ? (
          <div
            role="alert"
            className="surface-card rounded-2xl border border-amber-300/70 bg-amber-50 text-amber-900 dark:border-amber-500/30 dark:bg-amber-500/10 dark:text-amber-200 p-4 flex flex-col sm:flex-row sm:items-center justify-between gap-3"
          >
            <div className="flex items-start gap-3 min-w-0">
              <AlertTriangle className="w-5 h-5 shrink-0 mt-0.5 text-amber-600 dark:text-amber-400" />
              <div className="min-w-0">
                <div className="text-sm font-semibold">{t('common.loadFailed')}</div>
                <p className="text-xs opacity-90 mt-0.5">{t('common.loadFailedHint')}</p>
              </div>
            </div>
            <button
              type="button"
              onClick={onRefresh}
              className="min-h-[38px] px-3.5 rounded-xl bg-amber-500 hover:bg-amber-400 text-white text-xs font-semibold shrink-0 transition"
            >
              {t('common.retry')}
            </button>
          </div>
        ) : !initialized ? (
          <div className="space-y-3.5">
            <p role="status" className="bd-muted" data-testid="job-list-reading">{copy.reload}</p>
            {[0, 1, 2].map((idx) => (
              <div key={idx} className="surface-card rounded-2xl p-5 animate-pulse space-y-3">
                <div className="h-4 w-1/3 rounded bg-slate-200 dark:bg-slate-800" />
                <div className="h-3 w-2/3 rounded bg-slate-200 dark:bg-slate-800" />
                <div className="h-3 w-1/2 rounded bg-slate-200 dark:bg-slate-800" />
              </div>
            ))}
          </div>
        ) : sortedJobs.length === 0 ? (
          <div className="surface-card rounded-2xl p-10 text-center space-y-2">
            <Activity className="w-9 h-9 text-slate-400 mx-auto" />
            <div className="text-base font-semibold text-slate-900 dark:text-white">{t('jobs.emptyTitle')}</div>
            {launch && !gate.draft && <p className="text-sm text-slate-500 dark:text-slate-400">{t('jobs.emptyHint')}</p>}
          </div>
        ) : (
          !listing.length?<p role="status">{t('ux.noMatch')}</p>:
          <table className="job-index" aria-label={t('ux.streamJobs')}><thead><tr>
            <th>{t('jobs.formJobName')}</th><th>{t('off.status')}</th><th>{t('ux.jobDiagnosis')}</th><th>Flink · {t('ux.regProbe')}</th>
            <th>{t('ux.routeCounts')}</th><th>{t('jobs.metaUpdated')}</th>
          </tr></thead><tbody>
            {listing.map((job) => {
              const effectiveStatus = stateOf(job);
              const phase = actions.phaseFor(job);
              const requested = effectiveStatus === 'CANCEL_REQUESTED';
              const isActive = ACTIVE_JOB_STATES.has(effectiveStatus);
              const isStoppable =
                !(job.activeAttemptId!=null && !job.attemptStatus) &&
                (isActive || effectiveStatus === 'UNKNOWN' || effectiveStatus === 'CANCEL_REQUESTED');
              const isRealFlinkJob = Boolean(job.flinkJobId && !job.flinkJobId.startsWith('bdp-flink-'));
              const statusMeta = formatJobStatus(effectiveStatus);
              const guidance=jobGuidance(effectiveStatus,job.errorMessage);
              const flinkUiUrl =
                job.flinkRestUrl && isRealFlinkJob
                  ? `${job.flinkRestUrl.replace(/\/$/, '')}/#/job/running/${job.flinkJobId}/overview`
                  : null;
              const flinkUiBlocked = flinkUiUrl ? isRemoteBlockedLocalUrl(flinkUiUrl) : false;
              const menuOpen = openMenuJobId === job.id;
              const boundCluster =
                job.flinkClusterCode ||
                (job.flinkClusterId ? flinkClusterMap.get(job.flinkClusterId)?.clusterCode : null);
              const flinkHealth=flinkClusterMap.get(job.flinkClusterId??-1)?.healthStatus||t('ops.statusUnknown');
              const checkHealth=flinkHealth!=='UP'||[...(job.datasourceIds??[]),...(job.sinkIds??[])].some(id=>{
                const source=dsMap.get(id);
                return !source || propClusters?.find(c=>c.id===source.clusterId)?.healthStatus!=='UP';
              });
              const mode =
                job.submissionMode ||
                job.deploymentMode ||
                (job.flinkClusterId ? flinkClusterMap.get(job.flinkClusterId)?.deploymentMode : null);

              return (
                <React.Fragment key={job.id}>
                  <tr data-testid={`job-card-${job.id}`} data-selected={selected===job.id}
                    onKeyDown={e=>{if(e.key==='Escape' && selected===job.id){setOpenMenuJobId(null);setSelected(undefined)}}}>
                    <td><button type="button" className="ops-link" aria-expanded={selected===job.id} id={'job-ref-'+job.id}
                      onClick={()=>{setOpenMenuJobId(null);setSelected(selected===job.id?undefined:job.id)}}>
                      {job.jobName}<small>#{job.id} · {job.jobCode}</small></button></td>
                    <td data-state={effectiveStatus}>{statusMeta.text}</td>
                    <td className="job-diagnosis" data-empty={!guidance}>{guidance?t(guidance):'—'}</td>
                    <td><span className="compact-label">Flink · </span>{boundCluster||'—'}<small><span className="compact-label">{t('ux.regProbe')} · </span>{flinkHealth==='UNKNOWN'?t('ops.statusUnknown'):flinkHealth}</small></td>
                    <td>{t('ux.routeNumbers',{sources:job.datasourceIds?.length??'—',sinks:job.sinkIds?.length??'—'})}{checkHealth&&<small>{t('ux.regCheck')}</small>}</td>
                    <td><span className="compact-label">{t('jobs.metaUpdated')} · </span><JobTime value={job.updatedAt}/></td>
                  </tr>
                  {selected===job.id&&<tr><td colSpan={6}>
                    <div className="job-inspect" onKeyDown={e=>{if(e.key==='Escape'){
                      if(menuOpen)setOpenMenuJobId(null);
                      else closeDetail(job.id);
                    }}}>
                    <JobDiagnostic reader={reader} job={job} environment={environment} back={()=>closeDetail(job.id)}/>
                    {phase ? (
                      <JobActionStatus phase={phase} detach={() => actions.detach(job)} refresh={onRefresh}/>
                    ) : requested && (
                      <p role="status" className="text-sm" data-testid="job-stop-unconfirmed">{copy.requested}</p>
                    )}
                    <div className="flex gap-2 items-center flex-wrap justify-between">
                      <b>{mode} {mode&&EXPERIMENTAL_FLINK_MODES.has(mode)&&t('badge.experimental')}</b>
                      {/* Action Bar */}
                      <div className="flex items-center gap-2 flex-wrap max-w-full">
                        {sync && (
                          <button
                            type="button"
                            disabled={!!phase}
                            onClick={() => handleSync(job)}
                            className="min-h-[42px] px-3.5 rounded-xl bg-sky-50 hover:bg-sky-100 text-sky-700 border border-sky-200 dark:bg-sky-500/15 dark:hover:bg-sky-500/25 dark:border-sky-500/35 dark:text-cyan-300 text-sm font-semibold inline-flex items-center gap-2 transition disabled:opacity-60"
                          >
                            <RefreshCw className={`w-4 h-4 ${phase === 'checking' ? 'animate-spin' : ''}`} />
                            <span>{t('jobs.syncBtn')}</span>
                          </button>
                        )}

                        {reconcile && isStoppable && job.activeAttemptId && mode && EXPERIMENTAL_FLINK_MODES.has(mode) && (
                          <button type="button" disabled={!!phase}
                            className="text-sm font-semibold text-sky-700 dark:text-sky-300"
                            onClick={() => handleSync(job, true)}>{t('jobs.reconcile')}</button>
                        )}

                        {(flinkUiUrl || (cancel && isStoppable && !phase)) && (
                          <div className="relative" onClick={(e) => e.stopPropagation()}>
                            <button
                              type="button"
                              onClick={() => setOpenMenuJobId(menuOpen ? null : job.id)}
                              aria-label={t('common.more')}
                              aria-expanded={menuOpen}
                              aria-haspopup="menu"
                              data-testid={`job-more-btn-${job.id}`}
                              className="min-w-[42px] min-h-[42px] rounded-xl bg-slate-100 hover:bg-slate-200 dark:bg-slate-800 dark:hover:bg-slate-700 border border-slate-200 dark:border-slate-700 text-slate-700 dark:text-slate-200 flex items-center justify-center transition"
                            >
                              <MoreHorizontal className="w-5 h-5" />
                            </button>

                            {menuOpen && (
                              <div
                                role="menu"
                                className="absolute right-0 mt-1.5 w-60 rounded-2xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-700 shadow-2xl py-1.5 z-30"
                              >
                                {flinkUiUrl &&
                                  (flinkUiBlocked ? (
                                    <div
                                      role="menuitem"
                                      aria-disabled="true"
                                      title={t('common.localOnlyTitle')}
                                      data-testid={`job-flink-ui-disabled-${job.id}`}
                                      className="px-3.5 py-2.5 text-sm text-slate-400 dark:text-slate-500 flex items-center justify-between gap-2 cursor-not-allowed"
                                    >
                                      <span className="inline-flex items-center gap-2 min-w-0">
                                        <Lock className="w-4 h-4 shrink-0" />
                                        <span className="truncate">{t('jobs.openFlinkUi')}</span>
                                      </span>
                                      <span className="text-[11px] shrink-0">{t('common.localOnlyBadge')}</span>
                                    </div>
                                  ) : (
                                    <a
                                      role="menuitem"
                                      href={flinkUiUrl}
                                      target="_blank"
                                      rel="noreferrer"
                                      onClick={() => setOpenMenuJobId(null)}
                                      className="min-h-[42px] px-3.5 py-2.5 text-sm text-slate-800 dark:text-slate-100 hover:bg-slate-100 dark:hover:bg-slate-800 flex items-center justify-between gap-2 transition"
                                    >
                                      <span>{t('jobs.openFlinkUi')}</span>
                                      <ExternalLink className="w-4 h-4 text-sky-500 dark:text-cyan-400" />
                                    </a>
                                  ))}

                                {cancel && isStoppable && !phase && (
                                  <button
                                    type="button"
                                    role="menuitem"
                                    data-testid={`job-stop-menu-item-${job.id}`}
                                    onClick={() => {
                                      setOpenMenuJobId(null);
                                      setStopTarget(job);
                                    }}
                                    className="w-full min-h-[42px] px-3.5 py-2.5 text-sm text-rose-600 dark:text-rose-300 hover:bg-rose-50 dark:hover:bg-rose-500/15 flex items-center gap-2 text-left transition"
                                  >
                                    <StopCircle className="w-4 h-4 shrink-0" />
                                    <span>{requested ? copy.repeat : t('jobs.stopJob')}</span>
                                  </button>
                                )}
                              </div>
                            )}
                          </div>
                        )}
                      </div>
                    </div>

                    {/* UNKNOWN Anti-Dual-Write Guard Banner */}
                    {effectiveStatus === 'UNKNOWN' && (
                      <div className="rounded-xl bg-amber-50 dark:bg-amber-500/10 border border-amber-300 dark:border-amber-500/35 px-3.5 py-2.5 text-xs text-amber-900 dark:text-amber-200 flex items-start gap-2">
                        <AlertTriangle className="w-4 h-4 text-amber-600 dark:text-amber-400 shrink-0 mt-0.5" />
                        <span>{t(job.activeAttemptId!=null && !job.attemptStatus?'ux.jobAttemptMissing':'jobs.statusUnknownHint')}</span>
                      </div>
                    )}

                    <dl className="job-facts">
                      <div className="compact-label"><dt>{t('ux.routeCounts')}</dt><dd>{t('ux.routeNumbers',{sources:job.datasourceIds?.length??'—',sinks:job.sinkIds?.length??'—'})}</dd></div>
                      <div><dt>{t('jobs.metaParallelism')}</dt><dd>{formatNumber(job.parallelism)}</dd></div>
                      <div><dt>{t('jobs.metaCheckpoint')}</dt><dd>{formatCheckpointSummary(job)}</dd></div>
                      <div><dt>{t('jobs.metaEngine')}</dt><dd>Flink {String(job.jobConfig?.clusterFlinkVersion || '')}</dd></div>
                      <div><dt>{t('jobs.metaUpdated')}</dt><dd><JobTime value={job.updatedAt}/></dd></div>
                    </dl>
                    <div className="job-routes">
                      <span>Flink · {boundCluster || t('common.unknown')} · {t('ux.regProbe')} · {flinkHealth==='UNKNOWN'?t('ops.statusUnknown'):flinkHealth}</span>
                      <JobBindings job={job} sources={dsMap} clusters={propClusters}
                        open={inspectAsset?(source,focus)=>{
                          if(view)view.returnFocus=focus;
                          inspectAsset(source.datasourceCode,source.id);
                        }:undefined}/>
                    </div>
                    {checkHealth && <p className="bd-muted">{t('ux.verifyBindings')}</p>}
                    {(job.flinkJobId || job.externalAppId) && (
                      <div className="flex items-center gap-3 justify-between">
                        <span className="break-all">{job.flinkJobId && t('jobs.metaJobId')+' · '+job.flinkJobId}
                          {job.externalAppId && ' App ID · '+job.externalAppId}</span>
                        {job.flinkJobId && (
                          <button
                            type="button"
                            onClick={() => handleCopyJobId(job.flinkJobId)}
                            className="min-h-[38px] px-3 rounded-lg bg-white hover:bg-slate-50 dark:bg-slate-800 dark:hover:bg-slate-700 border border-slate-200 dark:border-slate-700 text-xs text-sky-600 dark:text-cyan-300 font-medium inline-flex items-center gap-1.5 self-start sm:self-center shrink-0"
                          >
                            {copiedId === job.flinkJobId ? (
                              <Check className="w-3.5 h-3.5 text-emerald-500" />
                            ) : (
                              <Copy className="w-3.5 h-3.5" />
                            )}
                            <span>{copiedId === job.flinkJobId ? t('common.copied') : t('common.copy')}</span>
                          </button>
                        )}
                      </div>
                    )}
                    </div>
                  </td></tr>}
                </React.Fragment>
              );
            })}
          </tbody></table>
        )}
      </section>

      {launch && createDrawerOpen && <JobCreateDrawer
        jobs={loadError?[]:jobs} datasources={datasources} clusters={propClusters} flinkClusters={flinkClusters}
        gate={gate} seed={seed} deployment={seed?.deployment} returnDesign={returnDesign} reviewDeployment={reviewDeployment} reloadBindings={reloadBindings} environmentId={environmentId} readJobs={readJobs}
        close={()=>{if(!gate.pending)delete gate.draft;setCreateDrawerOpen(false)}} inspect={inspectSubmission} refresh={onRefresh}/>}
      {/* Mandatory Two-Step Stop Confirmation Dialog */}
      <ConfirmDialog
        open={stopCurrent}
        title={t('jobs.stopConfirmTitle')}
        description={
          stopTarget && <>
            <strong className="block mb-2">{environment} · #{stopTarget.id}
              {stopTarget.activeAttemptId != null && ' · '+t('ux.jobAttempt')+' #'+stopTarget.activeAttemptId}</strong>
            {repeatingStop && <span className="block mb-2">{copy.requested}</span>}
            {t('jobs.stopConfirmDesc', { name: stopTarget.jobName, code: stopTarget.jobCode })}
          </>
        }
        confirmLabel={repeatingStop ? copy.repeat : t('jobs.stopConfirmBtn')}
        cancelLabel={t('common.cancel')}
        destructive
        onCancel={() => setStopTarget(null)}
        onConfirm={handleConfirmStop}
      />
    </div>
  );
};
