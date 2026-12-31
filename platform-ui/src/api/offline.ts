import { request, ApiError } from './client';
import type { Task, Draft, Version, FeatureLink, Watermark, Source, Folder, Lineage, Run, Batch, Worker, Plan, Impact } from '../pages/offline/model';
import type { ScriptAssistantProvidersStatus } from '../pages/offline/ScriptAssistant';

// Keep only a bounded, non-sensitive receipt for the rejected POST, never a failed follow-up read.
export class PublishDenied extends ApiError {
  taskId:number;
  revision:number;
  occurredAt=Date.now();
  constructor(task:Task,error:ApiError) {
    const code=error.code==='WORKER_FORBIDDEN'||error.code==='CLUSTER_IDENTITY_UNAVAILABLE'?error.code:'FORBIDDEN';
    super('HTTP 403',code,undefined,403,error.requestId);
    this.taskId=task.id;
    this.revision=task.revision;
  }
}

export interface SubmissionReconcile {
  status: 'ACCEPTED' | 'NOT_ACCEPTED';
  taskId: number;
  requestId: string;
  instanceId: number | null;
  instanceState: string | null;
}

const base = '/api/v1/offline-tasks';
const get = <T>(path:string) => request<T>(base + path,{cache:'no-store'});
const post = <T>(path:string, data?:unknown) => request<T>(base + path, {method:'POST',body: JSON.stringify(data)});

/** 使用共用 request 帶入 Session、CSRF 與環境取消信號，禁止把草稿送到正式執行 API。 */
export const offlineApi = {
  tasks: () => get<Task[]>(''),
  folders: () => get<Folder[]>('/folders'),
  runtime: () => get<{enabled:boolean}>('/runtime'),
  sources: () => get<Source[]>('/sources'),
  folder: (parentId:number,name:string) => post<Folder>('/folders',{parentId,name}),
  moveFolder: (folder:Folder,parentId:number,expectedTargetParentId:number) =>
    request<Folder>(base+'/folders/'+folder.id,{method:'PUT',body:JSON.stringify({expectedParentId:folder.parentId,parentId,expectedTargetParentId})}),
  deleteFolder: (folder:Folder) =>
    request(base+'/folders/'+folder.id+'?expectedParentId='+folder.parentId,{method:'DELETE'}),
  save: ({id,code,revision,draft}:Task) => request<Task>(base + (id ? '/' + id : ''), {
    method:id ? 'PUT' : 'POST', body:JSON.stringify({code,revision,draft}),
  }),
  remove: (task:Task) => request(base + '/' + task.id + '?revision=' + task.revision, {method:'DELETE'}),
  action: (task:Task, action:'publish'|'pause'|'resume'|'testrun',requestId?:string) =>
    post<unknown>('/' + task.id + '/' + action + '?revision=' + task.revision +
      ((action==='testrun' || action==='publish') && requestId ? '&requestId='+encodeURIComponent(requestId) : '')).catch(error=>{
      if(action==='publish' && error instanceof ApiError && error.status===403)throw new PublishDenied(task,error);
      throw error;
    }),
  reconcilePublish: (taskId:number, revision:number, requestId?:string) =>
    get<{status:'PUBLISHED'|'NOT_PUBLISHED'|'CONFLICT'; task:Task; publishedVersion?:number|null; requestId?:string|null}>(
      '/' + taskId + '/publish-reconcile?revision=' + revision +
      (requestId ? '&requestId=' + encodeURIComponent(requestId) : '')),
  reconcileEditorRun: (taskId:number, requestId:string) =>
    get<SubmissionReconcile>('/' + taskId + '/editor-runs/reconcile?requestId=' + encodeURIComponent(requestId)),
  reconcileTrial: (taskId:number, requestId:string) =>
    get<SubmissionReconcile>('/' + taskId + '/testrun-reconcile?requestId=' + encodeURIComponent(requestId)),
  versions: (id:number) => get<Version[]>('/' + id + '/versions'),
  preview: (draft:Pick<Draft,'script'|'params'|'zone'|'cron'>,bizTime:number) => post<{script:string; fires:number[]}>('/preview',{draft,bizTime}),
  lineage: ({id,draft}:Task) => post<Lineage>('/lineage',{id,draft}),
  features: (id:number) => get<FeatureLink[]>('/' + id + '/features'),
  readiness: (id:number, versionNo:number) => get<Watermark[]>('/' + id + '/readiness?versionNo=' + versionNo),
  signal: (id:number, versionNo:number, {fqnHash,enabled,readyThrough}:Watermark) =>
    request(base + '/' + id + '/readiness', {method:'PUT',body:JSON.stringify({versionNo,fqnHash,enabled,readyThrough})}),
  runs: (before?:number) => get<Run[]>('/instances' + (before ? '?before=' + before : '')),
  logs: (id:number,after:number,attempt=0) => get<{seq:number;message:string}[]>('/instances/' + id + '/logs?after=' + after + '&attempt=' + attempt),
  reconcile:(id:number,attempt:number,signal:AbortSignal) =>
    request<{status:string;checkedAt:number;added:number;hasMore:boolean}>(
      base+'/instances/'+id+'/reconcile?attempt='+attempt,{method:'POST',signal}),
  kill: (id:number) => post('/instances/' + id + '/kill'),
  workers: () => get<Worker[]>('/workers'),
  batches: () => get<Batch[]>('/batches'),
  estimate: (plan:Plan) => post<Impact>('/batches/preview',plan),
  downstream: (id:number) => get<number[]>('/batches/downstream?taskId=' + id),
  submit: (plan:Plan & {fingerprint:string}) => post<Impact>('/batches',plan),
  batch: (id:number,op:'pause'|'resume'|'retry'|'cancel',expected?:number) =>
    post('/batches/' + id + '/' + op + (op==='retry' && expected!==undefined?'?expected='+expected:'')),
  scriptAssistantProviders: (signal?: AbortSignal) =>
    request<ScriptAssistantProvidersStatus>(base + '/script-assistant/providers', { cache: 'no-store', signal }),
};
