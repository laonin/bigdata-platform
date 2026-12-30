import type {ComputeJob,DatasourceAsset} from '../types/api';

export function matchesJob(job:ComputeJob,term:string,assets?:Map<number,DatasourceAsset>){
  const query=term.trim().toLowerCase();
  if(!query)return true;
  if(/^#\d+$/.test(query))return job.id===Number(query.slice(1));
  const codes=[...(job.datasourceIds??[]),...(job.sinkIds??[])].map(id=>assets?.get(id)?.datasourceCode);
  return [job.jobCode,job.jobName,job.flinkClusterCode,job.flinkJobId,...codes].join(' ').toLowerCase().includes(query);
}


// Legacy rows may lack an attempt. A referenced attempt must supply its own state.
export function jobState(job:ComputeJob) {
  return job.attemptStatus || (job.activeAttemptId!=null?'UNKNOWN':job.status||'UNKNOWN');
}

export function jobStateKey(status:string){
  switch(status){
    case 'SUBMITTING':return 'jobs.statusSubmitting';
    case 'REPLAYING':return 'jobs.statusReplaying';
    case 'WARMING_UP':return 'jobs.statusWarmingUp';
    case 'RUNNING':case 'ONLINE':return 'jobs.statusRunning';
    case 'CANCEL_REQUESTED':return 'jobs.statusCancelRequested';
    case 'CANCELED':case 'CANCELLED':return 'jobs.statusCanceled';
    case 'FAILED':return 'jobs.statusFailed';
    case 'FINISHED':return 'jobs.statusFinished';
    default:return 'jobs.statusUnknown';
  }
}


// List guidance is deliberately bounded. Never copy raw engine errors to the list.
export function jobGuidance(status:string, message?:string|null) {
  if(status==='UNKNOWN')return 'ux.jobUncertain';
  if(status!=='FAILED')return null;
  if(!message?.trim())return 'ux.jobMissingCause';
  if(/schema mismatch|missing column|unknown column|column .{1,80} not found/i.test(message))return 'ux.jobSchema';
  if(/checkpoint.{0,80}(?:timed? ?out|timeout|expired)/i.test(message))return 'ux.jobCheckpoint';
  if(/connection refused|connectexception|failed to connect/i.test(message))return 'ux.jobConnection';
  return 'ux.jobSeeDetails';
}
