import type {ComputeJob,DatasourceAsset} from '../types/api';

export function matchesJob(job:ComputeJob,term:string,assets?:Map<number,DatasourceAsset>){
  const query=term.trim().toLowerCase();
  if(!query)return true;
  if(/^#\d+$/.test(query))return job.id===Number(query.slice(1));
  const codes=[...(job.datasourceIds??[]),...(job.sinkIds??[])].map(id=>assets?.get(id)?.datasourceCode);
  return [job.jobCode,job.jobName,job.flinkClusterCode,job.flinkJobId,...codes].join(' ').toLowerCase().includes(query);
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
