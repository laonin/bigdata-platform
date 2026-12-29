/** 草稿和發佈版本共用資料結構。所有時間為 UTC 毫秒，UI 的業務時間輸入另行標示時區。 */
export const engines = ['DORIS_SQL','STARROCKS_SQL','HIVE_SQL','MYSQL_SQL','PYTHON','SHELL'] as const;
export type Engine = typeof engines[number];
export interface Dependency {
  upstreamId:number; cycleOffset:number;
  decision:'AUTO_CONFIRMED'|'AUTO_SUGGESTED'|'MANUAL_PINNED'|'MANUAL_EXCLUDED';
}
export interface Draft {
  name:string; folderId:number; owner:string; type:Engine; datasourceId:number|null; script:string;
  cron:string; zone:string; priority:number; timeoutSeconds:number; maxRetries:number; retrySeconds:number;
  exponential:boolean; maxParallel:number; idempotent:boolean; params:Record<string,string>;
  description:string; tags:string; edges:Dependency[]; confirmed:boolean;
}
export interface Task {
  id:number; publishedEdges?:Dependency[]; code:string; revision:number; publishedNo:number; state:string; nextFire:number|null; draft:Draft;
}
export interface Version {versionNo:number; snapshot:Draft; digest:string; publisher:string; publishedAt:number}
export interface Folder {id:number; parentId:number; name:string}
export interface Source {id:number; name:string; type:Engine; database:string; physicalClusterId:string}
export interface Table {env:string; cluster:string; database:string; table:string}
export interface FeatureLink {
  output:Table; datasourceId:number; relation:'BASELINE_TARGET'|'HBASE_DIMENSION';
  featureId:number; featureCode:string; jobId:number|null; consumers:number[];
}
export interface Watermark {fqnHash:string; fqn:string; enabled:boolean; readyThrough:number|null}
export interface Lineage {
  inputs:Table[]; outputs:Table[]; internal:Table[]; confidence:string; warnings:string[]; edges:Dependency[];
  added:Dependency[]; removed:Dependency[]; multiple:Record<string,number[]>; unresolved:string[];
}
export interface Run {
  id:number; taskId:number; versionNo:number; slot:string; batchId:number|null; bizTime:number;
  state:string; attemptNo:number; createdAt:number; updatedAt:number; reason:string|null;
}
export interface Worker {workerId:string; heartbeat:number; capacity:number}
export interface Batch {id:number; state:string; createdAt:number; total:number; success:number; failed:number; waiting:number}
export interface Plan {
  taskId:number; from:string; to:string; cascade:boolean; selected:number[];
  parallel:number; serial:boolean; rerunId:number|null;
}
export interface Impact {taskIds:number[]; count:number; fingerprint:string}
export interface Catalog {tasks:Task[]; sources:Source[]; folders:Folder[]}
export interface Activity {runs:Run[]; batches:Batch[]; workers:Worker[]}

export function newTask(owner:string, folderId=0):Task {
  return {id:0,code:'',state:'DRAFT',revision:0,publishedNo:0,nextFire:null,
    draft:{name:'',folderId,owner,type:'DORIS_SQL',datasourceId:null,script:'',cron:'0 0 0 * * *',
      zone:Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC', priority:5,timeoutSeconds:300,maxRetries:0,
      retrySeconds:60,exponential:false,maxParallel:1,idempotent:false,params:{},description:'',tags:'',edges:[],confirmed:false}};
}

/** 編輯時只替換指定週期的邊，保留相同上游的歷史依賴及排除記錄。 */
export function putEdge(list: Dependency[], next:Dependency) {
  return [...list.filter(e => e.upstreamId !== next.upstreamId || e.cycleOffset !== next.cycleOffset),next];
}

export function descendants(tasks:Task[], root:number) {
  const reverse = new Map<number,number[]>();
  for (const task of tasks) for (const edge of task.draft.edges) {
    if (!isActive(edge)) continue;
    const list = reverse.get(edge.upstreamId) ?? [];
    list.push(task.id);
    reverse.set(edge.upstreamId,list);
  }
  const seen = new Set([root]);
  for (const id of seen) for (const child of reverse.get(id) ?? []) seen.add(child);
  return [...seen].slice(1);
}
export function isActive(edge:Dependency) {
  return edge.decision === 'MANUAL_PINNED' || edge.decision === 'AUTO_CONFIRMED';
}
export const ended = (state:string) => ['SUCCESS','FAILED','KILLED','TIMEOUT','SKIPPED','LOST'].includes(state);
export const failed = (state:string) => ['FAILED','TIMEOUT','LOST'].includes(state);
export const tone = (state:string) => failed(state) ? 'fail' : state === 'SUCCESS' ? 'ok' : ended(state) ? '' : 'active';

/** 後端回傳的是有向閉環，尾端重複起點。拒絕不完整路徑，避免錯誤標示無關任務。 */
export function cyclePath(details:unknown): {id:number;name:string}[] {
  if (!details || typeof details !== 'object' || !('path' in details)) return [];
  const { path } = details;
  if (!Array.isArray(path) || path.length<2 || !path.every(Number.isSafeInteger) || path[0]!==path[path.length-1]) return [];
  const names = 'names' in details && Array.isArray(details.names) ? details.names : [];
  return path.map((id:number,index) => ({id,name:typeof names[index]==='string' ? names[index] : '#' + id}));
}

export const taskLabel = (tasks:Task[], id:number) => tasks.find(task => task.id === id)?.draft.name ?? '#' + id;
export const utcInput = (time:number) => new Date(time).toISOString().slice(0,16);
export const errorText = (error:unknown) => error instanceof Error ? error.message : String(error);
