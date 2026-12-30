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
  return { jobCode: jobCode.trim(), jobName: jobName.trim(), flinkClusterId, datasourceIds, sinkIds,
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
