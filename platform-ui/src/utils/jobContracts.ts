import type { ComputeJob, ComputeJobLaunchRequest, DatasourceAsset, JsonSchemaObject } from '../types/api';

export type JobRead = 'loading'|'error'|'denied'|'ready';
export type JobScope = Pick<DatasourceAsset, 'id' | 'environmentId'>;

export function attemptState(job:ComputeJob) {
  if (job.attemptStatus) return job.attemptStatus;
  if (job.activeAttemptId!=null) return 'UNKNOWN'; // dangling or incomplete attempt
  if (job.status==='UNKNOWN' || job.status==='CANCEL_REQUESTED') return job.status;
  if (job.activeAttemptId===null) return 'NONE';
  return job.status || 'UNKNOWN'; // older responses can omit the attempt fields
}

export function jobPhase(job:ComputeJob) {
  switch (attemptState(job)) {
    case 'SUBMITTING': case 'REPLAYING': case 'RUNNING': case 'WARMING_UP': case 'ONLINE': return 'active';
    case 'NONE': case 'CANCELED': case 'CANCELLED': case 'FINISHED': case 'FAILED': case 'LEGACY_MIGRATED': return 'idle';
    default: return 'uncertain';
  }
}

export function matchSourceJobs(jobs:ComputeJob[],source:JobScope|undefined,selectedId?:number) {
  // Legacy records may omit environmentId. Both lists are already scoped by X-BDP-Environment.
  const matches = source ? jobs.filter(job =>
    (job.environmentId == null || source.environmentId == null || job.environmentId === source.environmentId) &&
    job.datasourceIds?.includes(source.id)
  ) : [];
  const only=matches.length===1 ? matches[0] : undefined;
  const job=selectedId!==undefined ? matches.find(job=>job.id===selectedId)
    : only && jobPhase(only)==='active' ? only : undefined;
  return {matches,job};
}

export function canUseJob(job:ComputeJob|undefined,rebuild=false) {
  if(!job)return false;
  const phase=jobPhase(job);
  return phase==='idle'||(!rebuild && phase==='active');
}

// Recheck the exact reviewed identity. A new attempt requires another operator review.
export function sameJobAttempt(before:ComputeJob,latest:ComputeJob[],source:JobScope,rebuild=false) {
  const {job}=matchSourceJobs(latest,source,before.id);
  return !!job && canUseJob(job,rebuild) && job.jobCode===before.jobCode &&
    job.activeAttemptId===before.activeAttemptId && attemptState(job)===attemptState(before);
}

type Endpoint=Pick<DatasourceAsset,'id'|'version'>;

// Build the two maps from the exact reviewed endpoints, never by re-reading the
// catalog after an asynchronous check. Refuse partial/ambiguous sets locally.
function versions(ids:number[],assets:Endpoint[]) {
  if(!Array.isArray(ids) || !Array.isArray(assets) || !ids.length || new Set(ids).size!==ids.length)return;
  const result:Record<string,number>={};
  for(const id of ids){
    if(!Number.isSafeInteger(id) || id<=0)return;
    const matches=assets.filter(asset=>asset.id===id);
    if(matches.length!==1)return;
    const version=matches[0].version;
    if(!Number.isSafeInteger(version) || version<=0 || version>2147483647)return;
    result[String(id)]=version;
  }
  return result;
}

export function launchRequest(input: Pick<ComputeJobLaunchRequest,
  'jobCode' | 'jobName' | 'flinkClusterId' | 'datasourceIds' | 'sinkIds' | 'parallelism'>,
  reviewed:Endpoint[]): ComputeJobLaunchRequest|undefined {
  const { jobCode, jobName, flinkClusterId, datasourceIds, sinkIds, parallelism } = input;
  const expectedSourceVersions=versions(datasourceIds,reviewed);
  const expectedSinkVersions=versions(sinkIds,reviewed);
  if(!expectedSourceVersions || !expectedSinkVersions || sinkIds.some(id=>datasourceIds.includes(id)))return;
  return { createOnly:true, jobCode: jobCode.trim(), jobName: jobName.trim(), flinkClusterId,
    datasourceIds:[...datasourceIds],sinkIds:[...sinkIds],expectedSourceVersions,expectedSinkVersions,
    parallelism, jobConfig: { pollIntervalMs: 5000 } };
}

const commonFields = ['flinkHome', 'jarUri', 'providedConnectorsVerified'];
const k8sFields = ['k8sClusterId', 'k8sNamespace', 'k8sContainerImage', 'k8sServiceAccount'];

export function applicationFields(mode: string): string[] {
  if (mode === 'YARN_APPLICATION') return [...commonFields, 'yarnQueue'];
  if (mode === 'KUBERNETES_APPLICATION' || mode === 'K8S_APPLICATION') return [...commonFields, ...k8sFields];
  return [];
}

export function flinkForm(schema: JsonSchemaObject, mode: string): JsonSchemaObject {
  const properties = { ...schema.properties };
  delete properties.deploymentMode; // The dedicated selector owns the mode.
  const fields = applicationFields(mode);
  if (fields.length) {
    properties.providedConnectorsVerified = {
      ...properties.providedConnectorsVerified, type: 'boolean', default: false,
    };
  } else {
    delete properties.providedConnectorsVerified;
  }
  const required = (schema.required ?? []).filter(key =>
    key in properties && !(fields.length && key === 'restUrl'));
  return { ...schema, properties, required: [...new Set([...required, ...fields])] };
}

export function missingApplicationFields(mode: string, values: Record<string, unknown>): string[] {
  return applicationFields(mode).filter(key => key === 'providedConnectorsVerified'
    ? values[key] !== true : typeof values[key] !== 'string' || !values[key].trim());
}

// A new job must never double as a relaunch of a matching code.
export function newJobCode() {
  // 16 base-32 digits keep 80 random bits and fit beside the mobile regenerate action.
  const alphabet='0123456789abcdefghjkmnpqrstvwxyz';
  return 'rt_'+Array.from(crypto.getRandomValues(new Uint8Array(16)),n=>alphabet[n%32]).join('');
}

export function jobIdentityErrors(code:string,name:string) {
  const trimmed=name.trim();
  return {
    code: !/^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/.test(code.trim()),
    name: !trimmed || trimmed.length>128 || !/[^\s\u001c-\u001f]/.test(trimmed),
  };
}

// Carry only stable, non-sensitive asset coordinates, never connection settings.
export function featureJobSeed(source:DatasourceAsset,sink:DatasourceAsset,env:number|null) {
  const eligible=(d:DatasourceAsset)=>env!=null && d.environmentId===env && !!d.clusterId &&
    d.status==='ACTIVE' && d.physicalVerified===true && Number.isSafeInteger(d.version);
  if(!eligible(source)||!eligible(sink)||source.datasourceType!=='KAFKA'||
    !['DORIS_SINK','HBASE_SINK'].includes(sink.datasourceType)) return undefined;
  const key=(d:DatasourceAsset)=>[d.id,d.clusterId,d.version,d.datasourceCode,d.datasourceType,d.tableName];
  return {input:source.id,output:sink.id,key:JSON.stringify([env,key(source),key(sink)])};
}
export type FeatureJobSeed=NonNullable<ReturnType<typeof featureJobSeed>>;
