import type { ComputeJob, ComputeJobLaunchRequest, DatasourceAsset, JsonSchemaObject } from '../types/api';

export function matchSourceJobs(
  jobs: ComputeJob[], source: Pick<DatasourceAsset, 'id' | 'environmentId'> | undefined, selectedId?: number,
) {
  // Older responses can omit environmentId. Both lists are already scoped by X-BDP-Environment.
  const matches = source ? jobs.filter(job =>
    (job.environmentId == null || source.environmentId == null || job.environmentId === source.environmentId) &&
    job.datasourceIds?.includes(source.id)
  ) : [];
  const selected = matches.find(job => job.id === selectedId);
  const only=matches.length===1?matches[0]:undefined;
  const automatic=only && !['FAILED','CANCELED','CANCELLED','STOPPED','FINISHED','TERMINATED'].includes(only.status)?only:undefined;
  return {matches,job:selected??automatic};
}

export function launchRequest(input: Pick<ComputeJobLaunchRequest,
  'jobCode' | 'jobName' | 'flinkClusterId' | 'datasourceIds' | 'sinkIds' | 'parallelism'>): ComputeJobLaunchRequest {
  const { jobCode, jobName, flinkClusterId, datasourceIds, sinkIds, parallelism } = input;
  return { createOnly:true, jobCode: jobCode.trim(), jobName: jobName.trim(), flinkClusterId, datasourceIds, sinkIds,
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
