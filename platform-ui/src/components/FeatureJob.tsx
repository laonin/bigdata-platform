import {useState} from 'react';
import {useI18n} from '../i18n/I18nContext';
import type {ComputeJob,FeatureMeta} from '../types/api';
import {attemptState,jobPhase,matchSourceJobs,type JobRead,type JobScope} from '../utils/jobContracts';
import {jobStateKey} from '../utils/jobSearch';

export interface JobAccess {
  jobs:ComputeJob[];
  changedJob?:number;
  jobRead?:JobRead;
  refreshJobs?:()=>Promise<boolean>;
}

interface Props extends JobAccess {
  source?:JobScope;
  sinkId?:number|null;
  bound?:number|null;
  selected?:number;
  change:(id:number)=>void;
  mode:'draft'|'review'|'rebuild';
  disabled?:boolean;
  lifetime?:boolean;
  preview?:boolean;
}

// All three paths display the same scoped matches. Only a new draft may suggest
// a live job. Existing reviews and baseline replacements require an exact identity.
export function FeatureJob({source,sinkId,bound,selected,change,jobs,mode,jobRead='ready',
  refreshJobs,disabled,lifetime,preview,changedJob}:Props) {
  const {t}=useI18n();
  const [progress,setProgress]=useState<'idle'|'reading'|'updated'>('idle');
  const reading=progress==='reading';
  const blocked=!!disabled || jobRead==='loading' || reading;
  async function refresh(){
    if(blocked || !refreshJobs)return;
    setProgress('reading');
    const ok=await refreshJobs();
    setProgress(ok?'updated':'idle');
  }
  const requested=bound??selected;
  const {matches,job}=matchSourceJobs(jobRead==='ready'?jobs:[],source,requested??0);
  const state=(row:ComputeJob)=>{
    const status=attemptState(row);
    return status==='NONE'||status==='LEGACY_MIGRATED'?t('ux.ajIdle'):t(jobStateKey(status));
  };
  const rebuild=mode==='rebuild';
  const visible=jobRead==='ready';
  const phase=job && jobPhase(job);
  const label=jobRead==='denied'?'ux.ajDenied':jobRead==='error'?'ux.ajError':jobRead==='loading'?'ux.ajRead':
    !source ? 'ux.ajSourceGone':
    requested && !job ? 'ux.ajLost':
    !matches.length ? rebuild?'ux.ajRetryNo':'ux.ajNo':
    phase==='uncertain'?'ux.ajUncertain':
    rebuild ? phase==='active'?'ux.ajStop':job?'ux.ajRetry':matches.every(row=>jobPhase(row)==='active')?'ux.ajStop':'ux.ajSelect':
    !job ? matches.every(row=>jobPhase(row)==='uncertain')?'ux.ajUncertain':'feat.draftJobRequired':
    mode==='draft'?null:
    lifetime ? phase==='active'?'ux.ajNewBase':'ux.ajFirst':
    phase==='active'?'ux.ajWarm':'ux.ajPending';
  return <div className="feature-job" tabIndex={-1} data-testid={'binding-'+mode}>
    <div className="binding-line">
      <strong>{t('feat.formJob')}{mode==='draft' && ' · '+t('ux.forLaunch')}</strong>
      {refreshJobs && jobRead!=='denied' && <button type="button" className="ops-link"
        aria-disabled={blocked} aria-busy={reading} onClick={refresh}>{t('ux.ajRefresh')}</button>}
    </div>
    {visible && bound==null && !!matches.length && <select name="jobId"
      data-testid={mode==='draft'?'feature-job-select':mode+'-job-select'} aria-label={t('feat.formJob')}
      value={job?.id??''} disabled={disabled} onChange={e=>change(Number(e.target.value))}>
      <option value="">{t(mode==='draft'?'ux.ajNone':'ux.ajSelect')}</option>
      {matches.map(row=><option key={row.id} value={row.id}>#{row.id} {row.jobCode} · {state(row)}</option>)}
    </select>}
    {visible && (job ? <p className="binding-id">#{job.id} · {job.jobName} · {state(job)}</p> :
      requested ? <p className="binding-id">#{requested}</p> : !matches.length && <p>{t('ux.ajNone')}</p>)}
    <div role="status">
      {reading && jobRead!=='loading' && <p>{t('ux.ajRead')}</p>}
      {visible && progress==='updated' && <p>{t('ux.jobsUpdated')}</p>}
      {mode!=='draft' && !!changedJob && requested===changedJob && visible && <strong role="alert">{t('ux.ajChanged')}</strong>}
      {label && <p>{t(label)}</p>}
      {mode==='draft' && !!requested && (!job || phase==='uncertain') && <p>{t('ux.ajUnboundDraft')}</p>}
      {bound!=null && visible && !job && !rebuild && <p>{t('ux.ajStale')}</p>}
      {!!job && !!sinkId && Array.isArray(job.sinkIds) && !job.sinkIds.includes(sinkId) &&
        <p>{t('ux.ajSink',{id:sinkId})}</p>}
      {preview && <strong>{t('ux.ajPreview')}</strong>}
    </div>
  </div>;
}

export function lifecycleHint(feature:FeatureMeta,jobs:ComputeJob[]) {
  if(feature.errorMessage==='REDEPLOY_REQUIRED')return 'ux.ajReDeploy';
  if(feature.lifecycleStage==='WARMING_UP')return 'feat.lifecycleWarmingUp';
  if(feature.lifecycleStage==='REPLAYING')return 'feat.lifecycleReplaying';
  if(feature.lifecycleStage==='ONLINE' && feature.status===1)return 'feat.statusOnline';
  if(feature.status===3 || feature.lifecycleStage==='DISABLED')return 'feat.statusDisabled';
  if(!feature.jobId)return 'ux.ajNone';
  const {job}=matchSourceJobs(jobs,{id:feature.datasourceId,environmentId:feature.environmentId},feature.jobId);
  if(job && jobPhase(job)==='idle')return 'ux.ajDeploy';
  if(job && jobPhase(job)==='uncertain')return 'ux.ajUncertain';
  return job?'ux.ajLoad':'ux.ajVerify';
}
