import {assetIssue,type Deployment,type Review,type ReviewIssue} from './offline/integration/deployment';
import {copy} from './offline/integration/copy';
import { UnavailableSinks } from '../components/CatalogIssue';
import React, { useEffect, useMemo, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { Play, CheckSquare, Square, X } from 'lucide-react';
import { ApiError, bdpApi } from '../api/client';
import { useI18n } from '../i18n/I18nContext';
import { useModalBehavior } from '../hooks/useModalBehavior';
import { ConfirmDialog } from '../components/ConfirmDialog';
import { usePermission } from '../security/PermissionGate';
import { attemptState, jobIdentityErrors, launchRequest, newJobCode } from '../utils/jobContracts';
import { jobState, jobStateKey } from '../utils/jobSearch';
import type { ClusterItem, ComputeJob, DatasourceAsset } from '../types/api';

const EXPERIMENTAL_FLINK_MODES = new Set(['YARN_APPLICATION','KUBERNETES_APPLICATION']);
function resolveKafkaClusterIdentity(ds: DatasourceAsset): string {
  if (ds.clusterId !== undefined && ds.clusterId !== null) {
    return `cluster:${ds.clusterId}`;
  }
  return `bootstrap:${String(ds.connectionConfig?.bootstrapServers || '').trim().toLowerCase()}`;
}

function resolveKafkaTopic(ds: DatasourceAsset): string {
  return String(ds.connectionConfig?.topic || ds.tableName || '').trim();
}
// Scoped to App.queryScope, in this tab. Store identifiers and versions, never connection details.
type BindingIssue='bindingRequired'|'bindingChanged';
interface FormDraft {
  bindingIssue?:BindingIssue;
  deployment?:Deployment;
  initial:{code:string;name:string};
  code:string;name:string;parallelism:number;
  sources:number[];sinks:number[];flink:number|null;
  coordinates:string;collision:string;
}
export interface LaunchGate {
  sending?: string;
  submitted: Set<string>;
  draft?:FormDraft;
  pending?:Receipt;
  // Only carry editable identity fields through explicit design re-review.
  recheck?:Pick<FormDraft,'initial'|'code'|'name'|'parallelism'|'collision'> & {key:string};
}

function designKey(plan:Deployment){
  return JSON.stringify([plan.actor,plan.environment,plan.id??null,plan.name,plan.draft.input.id,plan.draft.output.id]);
}

type Receipt = {code:string; id?:number; status:string};
type Check = 'checking'|'absent'|'different'|'unavailable';
const timeoutMs=15_000;
// The response can arrive before React commits the footer. Focus only when the rejection mounts.
function focusRejection(el: HTMLParagraphElement|null) {
  el?.focus();
  el?.scrollIntoView({block:'center'});
}
function matchesDraft(job:ComputeJob,draft:FormDraft,environmentId?:number|null) {
  const sameIds=(actual:number[],expected:number[])=>Array.isArray(actual) &&
    actual.length===expected.length && expected.every(id=>actual.includes(id));
  return environmentId!=null && job.environmentId===environmentId && Number.isSafeInteger(job.id) && job.id>0 &&
    job.jobCode===draft.code.trim() && job.jobName===draft.name.trim() && job.flinkClusterId===draft.flink &&
    job.parallelism===draft.parallelism && sameIds(job.datasourceIds,draft.sources) && sameIds(job.sinkIds,draft.sinks) &&
    job.jobConfig?.pollIntervalMs===5000;
}
type Props = {
  deployment?:Deployment;
  reviewDeployment:Review;
  reloadBindings:(signal:AbortSignal)=>Promise<DatasourceAsset[]|undefined>;
  returnDesign?:(plan:Deployment)=>void;
  environmentId?:number|null;
  readJobs:(signal?:AbortSignal)=>Promise<ComputeJob[]|undefined>;
  jobs:ComputeJob[]; datasources:DatasourceAsset[]; clusters?:ClusterItem[];
  seed?:import('../utils/jobContracts').FeatureJobSeed;
  flinkClusters:ClusterItem[]; gate:LaunchGate; close:()=>void;
  inspect:(code:string,id?:number)=>void; refresh:()=>Promise<void>;
};

export function JobCreateDrawer({jobs,datasources,clusters,flinkClusters,gate,close,inspect,refresh,seed,readJobs,environmentId,deployment,reviewDeployment,reloadBindings,returnDesign}:Props) {
  const {t,locale}=useI18n();
  const c=copy(locale);
  const {act}=usePermission();
  const allowed=act('jobs:job:launch');
  const [saved]=useState(()=>gate.draft);
  const [plan]=useState(()=>saved?.deployment??deployment);
  const [fields]=useState(()=>saved??(plan && gate.recheck?.key===designKey(plan)?gate.recheck:undefined));
  const [bindingIssue,setBindingIssue]=useState<BindingIssue|undefined>(saved?.bindingIssue);
  const [refreshFailure,setRefreshFailure]=useState(false);
  const [reloading,setReloading]=useState(false);
  const returning=useRef(false);
  const [checking,setChecking]=useState(false);
  const [refused,setRefused]=useState<ReviewIssue>();
  const problem=plan && (refused??assetIssue(plan,datasources));
  const [initial]=useState(()=>fields?.initial??{code:newJobCode(),name:t('ux.jobLabel')});
  const clusterKey=(id?:number|null)=>{
    const c=flinkClusters.find(row=>row.id===id)??clusters?.find(row=>row.id===id);
    return c && [c.id,c.environmentId,c.clusterCode,c.configVersion,c.physicalClusterId,c.status];
  };
  const stamp=(sources:number[],sinks:number[],flink:number|null)=>
    JSON.stringify([clusterKey(flink),[...sources,...sinks].map(id=>{
      const d=datasources.find(row=>row.id===id);
      return d && [id,d.environmentId,d.datasourceType,d.datasourceCode,d.version,d.status,d.physicalVerified,d.clusterId,clusterKey(d.clusterId)];
    })]);
  const [restore]=useState(()=>saved && stamp(saved.sources,saved.sinks,saved.flink)===saved.coordinates ? saved : undefined);
  const [changed,setChanged]=useState(!!saved && !restore);
  const [jobCode,setJobCode]=useState(fields?.code??initial.code);
  const [jobName,setJobName]=useState(fields?.name??initial.name);
  const [parallelism,setParallelism]=useState(fields?.parallelism??2);
  const [selectedFlinkClusterId,setSelectedFlinkClusterId]=useState<number|null>(restore?.flink??null);
  const [selectedSources,setSelectedSources]=useState<number[]>(()=>restore?.sources??(seed?[seed.input]:[]));
  const [selectedSinkIds,setSelectedSinkIds]=useState<number[]>(()=>restore?.sinks??(seed?[seed.output]:[]));
  const [launching,setLaunching]=useState(false);
  const [receipt,setReceipt]=useState<Receipt|undefined>(gate.pending);
  const [check,setCheck]=useState<Check>();
  const [discard,setDiscard]=useState(false);
  const [rejected,setRejected]=useState('');
  const [collision,setCollision]=useState(fields?.collision??'');
  const edited=jobCode!==initial.code || jobName!==initial.name || parallelism!==2 || selectedFlinkClusterId!==null;
  const dirty=edited || selectedSources.length>0 || selectedSinkIds.length>0;
  const fingerprint=stamp(selectedSources,selectedSinkIds,selectedFlinkClusterId);
  const selection=JSON.stringify([selectedSources,selectedSinkIds,selectedFlinkClusterId]);
  const prior=useRef({selection,fingerprint});
  const invalidated=selection===prior.current.selection && fingerprint!==prior.current.fingerprint;
  React.useLayoutEffect(()=>{
    if(returning.current)return;
    delete gate.recheck;
    prior.current={selection,fingerprint};
    if(invalidated){
      setSelectedSources([]);setSelectedSinkIds([]);setSelectedFlinkClusterId(null);
      setChanged(true);
    }
    if(gate.pending || gate.sending)return;
    if(!allowed || (!dirty && !bindingIssue) || receipt){delete gate.draft;return}
    gate.draft={initial,bindingIssue,deployment:plan,code:jobCode,name:jobName,parallelism,sources:selectedSources,sinks:selectedSinkIds,
      flink:selectedFlinkClusterId,coordinates:fingerprint,collision};
  });
  const mounted=useRef(true);
  useEffect(()=>{mounted.current=true;return ()=>{mounted.current=false}},[]);
  useEffect(()=>{
    if (!dirty || receipt?.id) return;
    const protect=(e:BeforeUnloadEvent)=>{e.preventDefault();e.returnValue=''};
    window.addEventListener('beforeunload',protect);
    return ()=>window.removeEventListener('beforeunload',protect);
  },[dirty,receipt]);
  const clusterInput=useRef<HTMLSelectElement>(null);
  const safeClose=useRef<HTMLButtonElement>(null);
  const [pendingAtOpen]=useState(()=>!!gate.pending);
  function requestClose(){
    if (gate.sending || launching || reloading || discard) return;
    if (dirty && !receipt) {
      // A click on the backdrop can move focus to body before the nested dialog opens.
      if(!createDrawerRef.current?.contains(document.activeElement))clusterInput.current?.focus({preventScroll:true});
      setDiscard(true);
    } else close();
  }
  const createDrawerRef=useModalBehavior(allowed,requestClose,{initialFocusRef:pendingAtOpen?safeClose:clusterInput,returnFocusSelector:'[data-testid=jobs-new-btn]'});
  const kafkaSources = datasources.filter((d) => d.datasourceType === 'KAFKA');
  const verifiedSinkSources = datasources.filter(
    (d) =>
      (d.datasourceType === 'HBASE_SINK' || d.datasourceType === 'DORIS_SINK') &&
      !d.catalogIssue && d.status === 'ACTIVE' &&
      d.physicalVerified !== false,
  );
  const selectedFlinkCluster = useMemo(
    () => flinkClusters.find((c) => c.id === selectedFlinkClusterId) || null,
    [flinkClusters, selectedFlinkClusterId],
  );

  const selectedFlinkMode = useMemo(() => {
    if (!selectedFlinkCluster) return 'SESSION_REST';
    return (
      selectedFlinkCluster.deploymentMode ||
      String(selectedFlinkCluster.connectionConfig?.deploymentMode || 'SESSION_REST')
    );
  }, [selectedFlinkCluster]);

  // Enforce single Kafka cluster & no duplicate topics across selected Kafka datasources
  const { lockedKafkaClusterKey, selectedKafkaTopics } = useMemo(() => {
    const chosen = kafkaSources.filter((k) => selectedSources.includes(k.id));
    const clusterKey = chosen.length > 0 ? resolveKafkaClusterIdentity(chosen[0]) : null;
    const topics = new Set(chosen.map(resolveKafkaTopic).filter(Boolean));
    return { lockedKafkaClusterKey: clusterKey, selectedKafkaTopics: topics };
  }, [kafkaSources, selectedSources]);
  const toggleSource = (src: DatasourceAsset) => {
    if (selectedSources.includes(src.id)) {
      setSelectedSources((prev) => prev.filter((x) => x !== src.id));
      return;
    }
    const isUnverified =
      src.status === 'PENDING_VERIFICATION' || src.status === 'FENCED_COLLISION' || src.status === 'DISABLED';
    if (isUnverified) return;

    const srcClusterKey = resolveKafkaClusterIdentity(src);
    if (lockedKafkaClusterKey && srcClusterKey !== lockedKafkaClusterKey) return;

    const srcTopic = resolveKafkaTopic(src);
    if (srcTopic && selectedKafkaTopics.has(srcTopic)) return;

    setSelectedSources((prev) => [...prev, src.id]);
  };

  const toggleSink = (id: number) => {
    setSelectedSinkIds((prev) => (prev.includes(id) ? prev.filter((x) => x !== id) : [...prev, id]));
  };
  const code=jobCode.trim();
  const normalized=code.toLowerCase();
  const existing=jobs.find(job=>job.jobCode.toLowerCase()===normalized);
  const validation=jobIdentityErrors(jobCode,jobName);
  const codeHint=receipt || launching?null:validation.code?'ux.jobBadCode':existing || collision===normalized?'ux.jobDuplicate':
    gate.submitted.has(normalized)?'ux.jobConflictDetail':null;
  const nameInvalid=validation.name;
  const parallelInvalid=!Number.isInteger(parallelism)||parallelism<1||parallelism>32;
  const readySource=(d:DatasourceAsset)=>d.status==='ACTIVE' && d.physicalVerified!==false;
  const requirements=[
    {area:'cluster',label:t('jobs.formSelectFlinkCluster'),invalid:!selectedFlinkCluster || selectedFlinkCluster.status!=='ACTIVE' || selectedFlinkCluster.healthStatus==='DOWN'},
    {area:'code',label:t('jobs.formJobCode'),invalid:!!codeHint},
    {area:'name',label:t('jobs.formJobName'),invalid:nameInvalid},
    {area:'parallel',label:t('jobs.formParallelism'),invalid:parallelInvalid},
    {area:'sources',label:t('jobs.formKafkaSources'),invalid:!selectedSources.length || selectedSources.some(id=>!kafkaSources.some(d=>d.id===id && readySource(d)))},
    {area:'sinks',label:t('ux.sinks'),invalid:!selectedSinkIds.length || selectedSinkIds.some(id=>!verifiedSinkSources.some(d=>d.id===id))}
  ].filter(item=>item.invalid);
  const missing=requirements.map(item=>item.label);
  function locateMissing(){
    const area=createDrawerRef.current?.querySelector<HTMLElement>('[data-area="'+requirements[0]?.area+'"]');
    const target=area?.querySelector<HTMLElement>('select:enabled,button:enabled')??area;
    target?.focus();target?.scrollIntoView({block:'center'});
  }
  const chosen=(ids:number[])=>datasources.filter(d=>ids.includes(d.id)).map(d=>d.datasourceCode).join(', ') || '—';
  // Focus once in the commit that enables the controls. Waiting for the next
  // animation frame can steal a user's next Tab or Enter from the new control.
  const [focusRequest,setFocusRequest]=useState<{area:string}>();
  const focusArea=(area:string)=>setFocusRequest({area});
  React.useLayoutEffect(()=>{
    if(!focusRequest)return;
    const el=createDrawerRef.current?.querySelector<HTMLElement>('[data-area="'+focusRequest.area+'"]');
    el?.focus();el?.scrollIntoView({block:'center'});
  },[focusRequest,createDrawerRef]);
  const probes=new Map<string,string[]>();
  const health=(s?:string|null)=>t(s==='UP'?'ops.statusUp':s==='DOWN'?'ops.statusDown':s==='DEGRADED'?'ops.statusDegraded':'ops.statusUnknown');
  const record=(role:string,status?:string|null)=>{
    const label=health(status);
    probes.set(label,[...probes.get(label)??[],role]);
  };
  if(selectedFlinkCluster)record('Flink',selectedFlinkCluster.healthStatus);
  for(const [ids,label] of [[selectedSources,t('ux.jobSource')],[selectedSinkIds,t('ux.jobOutput')]] as const) {
    for(const id of ids) {
      const asset=datasources.find(d=>d.id===id);
      record(label+' #'+id,clusters?.find(c=>c.id===asset?.clusterId)?.healthStatus);
    }
  }
  const outcomeUnknown=receipt && !['ONLINE','RUNNING','SUBMITTING','WARMING_UP','REPLAYING','FINISHED','FAILED','CANCELED','CANCELLED'].includes(receipt.status);
  async function verify(){
    const draft=gate.draft;
    if(!allowed || !gate.pending || !draft || check==='checking')return;
    setCheck('checking');
    const list=await readJobs(AbortSignal.timeout(timeoutMs));
    if(!mounted.current || gate.draft!==draft)return;
    const hits=list?.filter(job=>job.jobCode.toLowerCase()===normalized);
    if(!hits)setCheck('unavailable');
    else if(!hits.length)setCheck('absent');
    else if(hits.length!==1 || !matchesDraft(hits[0],draft,environmentId))setCheck('different');
    else {
      const job=hits[0];
      delete gate.pending;
      delete gate.draft;
      setCheck(undefined);
      setReceipt({code,id:job.id,status:attemptState(job)});
    }
    focusArea('receipt');
  }
  // A plan's endpoint versions must survive the final async review unchanged.
  const payload=selectedSources.length && selectedSinkIds.length ? launchRequest({
    jobCode,jobName,parallelism,flinkClusterId:selectedFlinkClusterId,datasourceIds:selectedSources,sinkIds:selectedSinkIds,
  },plan?[plan.draft.input,plan.draft.output]:datasources):undefined;
  const bindingProblem=bindingIssue ?? (problem==='staleInput'||problem==='staleOutput'?'bindingChanged':
    !payload && !!selectedSources.length && !!selectedSinkIds.length?'bindingRequired':undefined);
  const recheck=async()=>{
    if(!allowed || !bindingProblem || reloading || gate.sending || receipt || discard)return;
    setReloading(true);
    setRefreshFailure(false);
    const assets=await reloadBindings(AbortSignal.timeout(timeoutMs)).catch(()=>undefined);
    if(!mounted.current)return;
    setReloading(false);
    if(!assets){setRefreshFailure(true);focusArea('rejected');return}
    if(plan && returnDesign){
      returning.current=true;
      gate.recheck={key:designKey(plan),initial,code:jobCode,name:jobName,parallelism,collision};
      delete gate.draft;
      returnDesign(plan);
    }else if(!plan){
      setSelectedSources([]);setSelectedSinkIds([]);
      setChanged(false);setBindingIssue(undefined);
      focusArea('sources');
    }
  };
  const handleLaunch=async(e:React.FormEvent)=>{
    e.preventDefault();
    if (!allowed || gate.sending || launching || receipt || discard || rejected || missing.length) return;
    if(invalidated || problem || bindingProblem || !payload || reloading)return;
    gate.sending=code;
    setLaunching(true);
    focusArea('pending');
    if(plan){
      setChecking(true);
      const issue=await reviewDeployment(plan);
      setChecking(false);
      if(!mounted.current || issue || selectedSources.length!==1 || selectedSources[0]!==plan.draft.input.id ||
         selectedSinkIds.length!==1 || selectedSinkIds[0]!==plan.draft.output.id){
        gate.sending=undefined;
        setLaunching(false);
        setRefused(issue??'checkFailed');
        // Binding errors already focus on mount. A second focus on the next frame steals Tab.
        if(issue!=='staleInput' && issue!=='staleOutput')focusArea('review');
        return;
      }
    }
    let result:Receipt|undefined;
    const controller=new AbortController();
    const deadline=window.setTimeout(()=>controller.abort(),timeoutMs);
    try {
      const created=await bdpApi.launchJob(payload,controller.signal);
      result=created?.jobCode===code && created.id && (created.environmentId==null || created.environmentId===environmentId) ?
        {code,id:created.id,status:attemptState(created)} : {code,status:'UNKNOWN'};
    } catch(error) {
      if(error instanceof ApiError && (error.code==='JOB_BINDING_CHANGED' && error.status===409 ||
          error.code==='JOB_BINDING_REQUIRED' && error.status===400)){
        const reason=error.code==='JOB_BINDING_CHANGED'?'bindingChanged':'bindingRequired';
        if(gate.draft)gate.draft.bindingIssue=reason;
        if(mounted.current)setBindingIssue(reason);
      } else if(error instanceof ApiError && ['JOB_CODE_ALREADY_EXISTS','JOB_ACTIVE_ATTEMPT_EXISTS'].includes(error.code??'')){
        if(mounted.current){setCollision(normalized);focusArea('code');}
      } else if(error instanceof ApiError && [400,403,409,422].includes(error.status??0)){
        if(mounted.current){
          setRejected(/^[A-Z0-9_]{1,70}$/.test(error.code??'')?error.code!:'HTTP '+error.status);
        }
      } else {
        // A lost response cannot tell us whether the job reached Flink.
        result={code,status:'UNKNOWN'};
      }
    } finally {
      window.clearTimeout(deadline);
      if(result){
        gate.submitted.add(normalized);
        if(result.id)delete gate.draft;
        else gate.pending=result;
      }
      gate.sending=undefined;
      if(mounted.current){
        setLaunching(false);
        if(result){setReceipt(result);focusArea('receipt');}
        if(!result || result.id)void refresh();
      }
    }
  };
  if(!allowed)return null;
  return createPortal(<>
    <div data-testid="jobs-drawer-overlay" className="job-overlay" role="dialog" aria-modal="true"
      aria-labelledby="job-launch-title" onClick={requestClose}>
      <div ref={createDrawerRef} className="job-drawer" onClick={e=>e.stopPropagation()}>
        <header>
          <h2 id="job-launch-title">{t('jobs.drawerTitle')}</h2>
          <button type="button" aria-label={t('common.close')} onClick={requestClose} disabled={launching||reloading}><X size={19}/></button>
        </header>
        <form noValidate className="job-form" aria-busy={launching||reloading} onSubmit={handleLaunch}
          onKeyDown={e=>{if(e.key==='Enter' && e.target instanceof HTMLInputElement)e.preventDefault()}}>
          <fieldset className="job-body" disabled={launching || reloading || !!receipt} onChange={()=>setRejected('')} onClick={e=>{
            if((e.target as HTMLElement).closest('button[aria-pressed]'))setRejected('');
          }}>
            {plan && <section className="break-words border-b pb-2" data-testid="design-snapshot">
              <strong>{c('title')} · {plan.name||'—'} {plan.revision && '· r'+plan.revision} {plan.dirty && '· '+c('unsaved')}</strong>
              <p>{t('env.label')} #{plan.environment} · {plan.format}</p>
              <p>{c('source')} #{plan.draft.input.id} v{plan.draft.input.version} → {c('target')} #{plan.draft.output.id} v{plan.draft.output.version}</p>
              <p>{c('mapping')} · {plan.draft.dimensions.join(', ')}</p>
              <p>{c('binding')}</p>
              {returnDesign && !bindingProblem && <button type="button" className="ops-link" data-testid="job-return-design"
                onClick={()=>{
                  if(launching || receipt || gate.sending)return;
                  if(!edited && !changed)delete gate.draft;
                  returnDesign(plan);
                }}>← {c(edited||changed?'saveReturn':'returnDesign')}</button>}
            </section>}
            {saved && !changed && !receipt && !bindingProblem && <p role="status">{t('ux.ajRestored')}</p>}
            {changed && !bindingProblem && <p role="alert">{t('ux.ajRecheckAssets')}</p>}
            <p>{t('ux.jobPurpose')}</p>
            <div data-area="cluster" tabIndex={-1}>
              <label htmlFor="job-cluster">{t('jobs.formSelectFlinkCluster')}</label>
              <select id="job-cluster" ref={clusterInput} value={selectedFlinkClusterId??''} data-testid="jobs-flink-cluster-select"
                onChange={e=>setSelectedFlinkClusterId(e.target.value?Number(e.target.value):null)}>
                <option value="">{t('jobs.formSelectFlinkCluster')}</option>
                {flinkClusters.map(fc=>{
                  const mode=fc.deploymentMode||String(fc.connectionConfig?.deploymentMode||'SESSION_REST');
                  return <option key={fc.id} value={fc.id} disabled={fc.status!=='ACTIVE'||fc.healthStatus==='DOWN'}>
                    {fc.clusterName} ({fc.clusterCode}) · {mode}{fc.healthStatus==='DOWN'?' · '+health(fc.healthStatus):''}
                    {fc.status!=='ACTIVE'?' · '+fc.status:''}{EXPERIMENTAL_FLINK_MODES.has(mode)?' · '+t('badge.experimental'):''}
                  </option>;
                })}
              </select>
              {!flinkClusters.length && <p>{t('jobs.formNoFlinkCluster')}</p>}
              {EXPERIMENTAL_FLINK_MODES.has(selectedFlinkMode) && <p>{t('badge.experimentalHint')}</p>}
            </div>
            <div className="job-identity">
              <div>
                <label htmlFor="job-code">{t('jobs.formJobCode')}</label>
                <div className="job-code-row">
                  <input required id="job-code" data-area="code" value={jobCode} aria-invalid={!!codeHint}
                    aria-describedby="job-code-hint" autoComplete="off" spellCheck={false} onChange={e=>setJobCode(e.target.value)}/>
                  <button type="button" className="bd-btn" data-testid="jobs-regenerate" onClick={()=>{
                    setJobCode(newJobCode());setRejected('');focusArea('code');
                  }}>{t('ux.jobNewCode')}</button>
                </div>
                <p id="job-code-hint" aria-live="polite" className={codeHint?'job-invalid':''}>{t(codeHint??'ux.jobUnique')}</p>
                {existing && !receipt && <details className="job-original">
                  <summary>{t('ux.jobExisting')} · #{existing.id}</summary>
                  <bdi>{existing.jobName}</bdi> · {existing.jobCode} · {t(jobStateKey(jobState(existing)))}
                  <p>Flink · {existing.flinkClusterCode||'—'} · {t('jobs.formParallelism')} {existing.parallelism}</p>
                </details>}
              </div>
              <div>
                <label htmlFor="job-name">{t('jobs.formJobName')}</label>
                <input required id="job-name" data-area="name" value={jobName} aria-invalid={nameInvalid}
                  aria-describedby={nameInvalid?'job-name-hint':undefined} onChange={e=>setJobName(e.target.value)}/>
                {nameInvalid && <p id="job-name-hint" className="job-invalid" role="alert">{t('ux.jobBadName')}</p>}
              </div>
              <div>
                <label htmlFor="job-parallel">{t('jobs.formParallelism')}</label>
                <input type="number" min={1} max={32} id="job-parallel" data-area="parallel" value={parallelism||''}
                  aria-invalid={parallelInvalid} aria-describedby={parallelInvalid?'job-parallel-hint':undefined}
                  onChange={e=>setParallelism(Number(e.target.value))}/>
                {parallelInvalid && <p id="job-parallel-hint" className="job-invalid" role="alert">{t('ux.jobBadParallel')}</p>}
              </div>
            </div>
            {/* Kafka Multi-select (Single Kafka Cluster & No Duplicate Topic Guard) */}
            <div data-area="sources" tabIndex={-1}>
              <div>
                <div className="text-[13px] font-semibold text-slate-700 dark:text-slate-200">
                  {t('jobs.formKafkaSources')}
                </div>
                <p className="text-xs text-slate-500 dark:text-slate-400 mt-0.5">
                  {t('jobs.formSingleKafkaClusterRule')}
                </p>
              </div>
              {kafkaSources.length === 0 ? (
                <div className="text-[13px] text-slate-500 dark:text-slate-400">{t('jobs.formNoKafka')}</div>
              ) : (
                <div className="flex flex-wrap gap-2">
                  {kafkaSources.map((src) => {
                    const checked = selectedSources.includes(src.id);
                    const isUnverified = !readySource(src);
                    const srcClusterKey = resolveKafkaClusterIdentity(src);
                    const srcTopic = resolveKafkaTopic(src);
                    const crossCluster =
                      !checked && Boolean(lockedKafkaClusterKey && srcClusterKey !== lockedKafkaClusterKey);
                    const dupTopic = !checked && Boolean(srcTopic && selectedKafkaTopics.has(srcTopic));
                    const disabled = isUnverified || crossCluster || dupTopic;
                    const reason = isUnverified
                      ? t('jobs.unverifiedDisabled')
                      : crossCluster
                        ? t('jobs.crossClusterDisabled')
                        : dupTopic
                          ? t('jobs.duplicateTopicDisabled')
                          : null;

                    return (
                      <button
                        key={src.id}
                        type="button"
                        aria-pressed={checked} disabled={!!plan || (disabled && !checked)}
                        onClick={() => toggleSource(src)}
                        title={reason || srcTopic}
                        className={`min-h-[40px] px-3 rounded-xl text-xs font-mono border inline-flex items-center gap-2 transition ${
                          checked
                            ? 'bg-sky-50 text-sky-700 border-sky-400 dark:bg-sky-500/20 dark:text-cyan-300 dark:border-cyan-400'
                            : 'bg-white text-slate-600 border-slate-200 dark:bg-slate-900 dark:text-slate-400 dark:border-slate-700'
                        } disabled:opacity-45 disabled:cursor-not-allowed`}
                      >
                        {checked ? <CheckSquare className="w-4 h-4" /> : <Square className="w-4 h-4" />}
                        <span>#{src.id} · {src.datasourceCode} · v{src.version??'—'}</span>
                        {srcTopic && <span className="text-[10px] opacity-75">({srcTopic})</span>}
                        {reason && (
                          <span className="text-[10px] text-amber-600 dark:text-amber-300">[{reason}]</span>
                        )}
                      </button>
                    );
                  })}
                </div>
              )}
            </div>

            {/* Verified Target Sinks (HBASE_SINK / DORIS_SINK) */}
            <div data-area="sinks" tabIndex={-1}>
              <div className="text-[13px] font-semibold text-slate-700 dark:text-slate-200">
                {t('ux.sinks')}
              </div>
              <UnavailableSinks assets={datasources} />
              {verifiedSinkSources.length === 0 ? (
                <div className="text-[13px] text-slate-500 dark:text-slate-400">
                  {t('jobs.noSinks')}
                </div>
              ) : (
                <div className="flex flex-wrap gap-2">
                  {verifiedSinkSources.map((sink) => {
                    const checked = selectedSinkIds.includes(sink.id);
                    const sinkTable =
                      sink.tableName ||
                      String(sink.connectionConfig?.tableName || sink.connectionConfig?.table || '');
                    return (
                      <button
                        key={sink.id}
                        type="button"
                        aria-pressed={checked} disabled={!!plan} onClick={() => toggleSink(sink.id)}
                        className={`min-h-[40px] px-3 rounded-xl text-xs font-mono border inline-flex items-center gap-2 transition ${
                          checked
                            ? 'bg-sky-50 text-sky-700 border-sky-400 dark:bg-sky-500/20 dark:text-cyan-300 dark:border-cyan-400'
                            : 'bg-white text-slate-600 border-slate-200 dark:bg-slate-900 dark:text-slate-400 dark:border-slate-700'
                        }`}
                      >
                        {checked ? <CheckSquare className="w-4 h-4" /> : <Square className="w-4 h-4" />}
                        <span>#{sink.id} · {sink.datasourceCode} · v{sink.version??'—'}</span>
                        {sinkTable && <span className="text-[10px] opacity-75">→ {sinkTable}</span>}
                      </button>
                    );
                  })}
                </div>
              )}
            </div>
          </fieldset>
          <footer className="job-footer">
            {launching ? <p role="status" data-area="pending" tabIndex={0}>{checking?c('checking'):t('jobs.formSubmitting')} · {code}</p>
              : receipt ? <div className="job-summary" role="status" data-area="receipt" tabIndex={-1}>
                {t(receipt.id?'ux.jobSubmitted':'ux.jobSubmitUnknown')} · {receipt.id?'#'+receipt.id+' · ':''}{receipt.code}{receipt.id && ' · '+t(jobStateKey(receipt.status))}
                {outcomeUnknown && <p>{t(receipt.id?'ux.jobRunUnknown':'ux.jobNoRetry')}</p>}
                {check && <p data-testid="jobs-check-result">{t(`ux.jobCheck.${check}`)}</p>}
              </div> : <div className="job-summary" role="status">
                <strong>{t('ux.jobUnsent')}</strong>
                {bindingProblem && <div>
                  <p ref={focusRejection} tabIndex={-1} className="job-invalid" data-area="rejected" role="alert">
                    {c(bindingIssue??problem??bindingProblem)} {refreshFailure && <span data-testid="binding-refresh-failed">{c('reloadFailed')}</span>}
                  </p>
                  {(!plan || returnDesign) && <button type="button" className="ops-link min-h-9" data-testid="job-recheck-bindings"
                    disabled={reloading} onClick={()=>void recheck()}>{reloading?t('common.loading'):c(plan?'reloadDesign':'reloadSelection')}</button>}
                </div>}
                {!bindingProblem && problem && <p tabIndex={-1} data-area="review" className="job-invalid" role="alert">{c(problem)}</p>}
                {!bindingProblem && rejected && <p ref={focusRejection} tabIndex={-1} className="job-invalid" data-area="rejected">
                  {rejected==='ATTEMPT_SOURCE_MISMATCH' ? c('sourceChangedAtLaunch')
                    : rejected==='ATTEMPT_SINK_MISMATCH' ? c('outputChangedAtLaunch')
                    : rejected==='DATASOURCE_VERIFICATION_REQUIRED' ? c('assetUnavailableAtLaunch')
                    : rejected==='JOB_CLUSTER_MISMATCH' ? c('clusterChangedAtLaunch')
                    : rejected==='KAFKA_RETENTION_INSUFFICIENT' ? c('retentionGap')
                    : t('ux.jobRejected')+' '+rejected}
                </p>}
                <div>{selectedSources.length ? chosen(selectedSources) : t('ux.noJobInput')} → {selectedFlinkCluster?.clusterCode || t('ux.noJobCluster')} → {selectedSinkIds.length ? chosen(selectedSinkIds) : t('ux.noJobOutput')}</div>
                {!!probes.size && <p data-testid="job-probes">{t('ux.jobHealth')} · {[...probes].map(([label,roles])=>label+' ('+roles.join(', ')+')').join(' · ')}
                  {([...probes.keys()].some(label=>label!==health('UP'))) && ' · '+t('ux.jobHealthCheck')}</p>}
                {!bindingProblem && !!missing.length && <button type="button" className="job-required" data-testid="jobs-missing" onClick={locateMissing}>
                  {t('ux.locateMissing')} · {missing[0]} ({missing.length})
                </button>}
              </div>}
            <div className="job-actions flex-wrap">
              {receipt && !receipt.id && check && check!=='checking' &&
                <button type="button" className="bd-btn" data-testid="jobs-dismiss" onClick={()=>setDiscard(true)}>{t('ux.jobDrop')}</button>}
              <button type="button" className="bd-btn" data-testid="jobs-cancel" ref={safeClose} onClick={requestClose} disabled={launching||reloading}>{t(receipt?'common.close':'common.cancel')}</button>
              {receipt ? <button type="button" className="bd-btn primary" data-testid="jobs-inspect"
                disabled={check==='checking'} onClick={()=>receipt.id?inspect(receipt.code,receipt.id):void verify()}>{t(receipt.id?'ux.jobInspect':'ux.jobCheck')}</button> :
              <button type="submit" className="bd-btn primary" data-testid="jobs-submit-launch" disabled={launching||reloading||!!problem||!payload||!!bindingProblem||!!missing.length||!!rejected}>
                <Play size={15} aria-hidden/>{checking?c('checking'):t(launching?'jobs.formSubmitting':'jobs.formSubmit')}
              </button>}
            </div>
          </footer>
        </form>
      </div>
    </div>
    <ConfirmDialog open={discard} title={t(receipt?'ux.jobDismiss':'ux.jobDiscard')} description={receipt?t('ux.jobNoRetry'):t('ux.jobLose',{name:jobName.trim().slice(0,128)||code.slice(0,64)||initial.name})}
      closeLabel={t('common.close')} cancelLabel={t(receipt?'common.cancel':'ux.jobKeep')} confirmLabel={t('ux.jobDrop')} onCancel={()=>setDiscard(false)} onConfirm={()=>{delete gate.pending;close()}}/>
  </>,document.body);
}
