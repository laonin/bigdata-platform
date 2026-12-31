/** 草稿和發佈版本共用資料結構。所有時間為 UTC 毫秒，UI 的業務時間輸入另行標示時區。 */
export const engines = ['DORIS_SQL','STARROCKS_SQL','HIVE_SQL','MYSQL_SQL','PYTHON','SHELL'] as const;
export type Engine = typeof engines[number];
export interface Dependency {
  upstreamId:number; cycleOffset:number;
  decision:'AUTO_CONFIRMED'|'AUTO_SUGGESTED'|'MANUAL_PINNED'|'MANUAL_EXCLUDED';
}
export type QualityRule='RETURNED_WARN'|'RETURNED_BLOCK'|'AFFECTED_WARN'|'AFFECTED_BLOCK';
export interface RowStats {
  resultSet:'PRESENT'|'NONE'|'UNKNOWN'; returnedRows?:string|null; affectedRows?:string|null;
  rule?:QualityRule|null; outcome?:'PASS'|'ZERO'|'UNKNOWN'|null;
}
export interface Draft {
  qualityRule?:QualityRule;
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
export interface Source {cluster?:string; availability?:'MAPPED'|'UNMAPPED'|'CONFLICT'|'UNVERIFIED'; id:number; name:string; type:Engine; database:string; physicalClusterId:string}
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
  rowStats?:RowStats|null;
  id:number; taskId:number; versionNo:number; slot:string; batchId:number|null; bizTime:number;
  state:string; attemptNo:number; createdAt:number; updatedAt:number; reason:string|null;
  hiveInterrupted?:boolean; firstDispatchAt?:number|null; attemptStartedAt?:number|null; attemptFinishedAt?:number|null;
}
export interface Worker {workerId:string; heartbeat:number; capacity:number}
export interface Batch {id:number; state:string; createdAt:number; total:number; success:number; failed:number; waiting:number;
  hiveInterruptions?:number; retryable?:number; partial?:number; unconfirmed?:number; firstBiz?:number|null; lastBiz?:number|null; retryTasks?:number}
export interface Plan {
  taskId:number; from:string; to:string; cascade:boolean; selected:number[];
  parallel:number; serial:boolean; rerunId:number|null;
}
export interface Impact {taskIds:number[]; count:number; fingerprint:string; versions?:Record<number,number>}
export interface Catalog {sourceError?:boolean; tasks:Task[]; sources:Source[]; folders:Folder[]}
export interface Activity {
  workerState?: 'loading'|'ready'|'error';
  runtimeState?: 'loading'|'ready'|'error';
  enabled?:boolean;
  runs:Run[];
  batches:Batch[];
  workers:Worker[];
}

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
/** 擷取任務啟用中的歷史自依賴偏移量（例如 -1），用於提示首期基線起點。 */
export function historicalSelfOffsets(task:Pick<Task,'id'|'draft'>): number[] {
  if (!task.id) return [];
  return [...new Set(task.draft.edges
    .filter(edge => edge.upstreamId === task.id && edge.cycleOffset < 0 && isActive(edge))
    .map(edge => edge.cycleOffset))].sort((a, b) => b - a);
}
export function selfDependencyBootstrapCopy(locale:'zh-TW'|'zh-CN'|'en'|'ja', offsets:number[]): string {
  const list = offsets.join(', ');
  return {
    'zh-TW': `歷史自依賴首期起點提示（偏移 ${list}）：首個正式週期 T0 會等待前序基線槽位（如 T-1）的正式成功實例（version_no > 0），否則會維持 WAITING_DEPENDENCY。請先發佈不含自依賴的初始版本跑完首期基線（或以補算建立基線週期 T-1）作為起點；試跑（version_no = 0）無法滿足正式依賴。`,
    'zh-CN': `历史自依赖首期起点提示（偏移 ${list}）：首个正式周期 T0 会等待前序基线槽位（如 T-1）的正式成功实例（version_no > 0），否则会保持 WAITING_DEPENDENCY。请先发布不含自依赖的初始版本跑完首期基线（或通过补算建立基线周期 T-1）作为起点；试跑（version_no = 0）无法满足正式依赖。`,
    en: `Historical Self-Dependency Bootstrap Hint (offset ${list}): The first formal period T0 waits for a formal SUCCESS instance at the baseline slot (e.g. T-1, version_no > 0) and stays WAITING_DEPENDENCY until seeded. Publish an initial seed version without the self-edge (or backfill the T-1 baseline slot) first so T0 has a starting point; trial runs (version_no = 0) never satisfy formal dependencies.`,
    ja: `履歴自己依存の初回起点ヒント（オフセット ${list}）：最初の正式周期 T0 は前期基準スロット（T-1 等、version_no > 0）の正式成功インスタンスを待機し、未準備の場合は WAITING_DEPENDENCY のままになります。まず自己依存なしの初回版で基準周期を完了させるか T-1 を補完して起点を用意してください。試行実行（version_no = 0）は正式依存を満たしません。`,
  }[locale];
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


export const decisionKeys = {
  AUTO_CONFIRMED:'ux.auto', AUTO_SUGGESTED:'ux.review', MANUAL_PINNED:'off.pin', MANUAL_EXCLUDED:'off.exclude'
} as const;

/** 對應 TableId.fqn 的四段 UTF-8 位元組長度。顯示用途，所有提交仍使用原座標。 */
export function tableAddress(value:string):Table | undefined {
  const bytes=new TextEncoder().encode(value);
  const decoder=new TextDecoder('utf-8',{fatal:true,ignoreBOM:true});
  const parts:string[]=[];
  let start=0;
  try {
    for (let i=0;i<4;i++) {
      const colon=bytes.indexOf(58,start);
      if(colon<=start || colon-start>9) return;
      const size=decoder.decode(bytes.subarray(start,colon));
      if(!/^[1-9]\d*$/.test(size)) return;
      start=colon+1+Number(size);
      if(start>bytes.length) return;
      parts.push(decoder.decode(bytes.subarray(colon+1,start)));
    }
    if(start===bytes.length) return {env:parts[0],cluster:parts[1],database:parts[2],table:parts[3]};
  } catch { return; }
}

const configLabels={
  name:'off.name',owner:'off.owner',folderId:'off.folder',type:'off.type',datasourceId:'off.source',
  cron:'off.cron',zone:'off.zone',priority:'off.priority',maxParallel:'off.parallel',timeoutSeconds:'off.timeout',
  maxRetries:'off.retries',retrySeconds:'off.retry',exponential:'off.exp',idempotent:'off.idempotent',
  tags:'off.tags',description:'off.description'
} as const;

export function configChanges(before:Draft, after:Draft) {
  return (Object.keys(configLabels) as (keyof typeof configLabels)[])
    .filter(k=>before[k]!==after[k]).map(key=>({key,label:configLabels[key],before:before[key],after:after[key]}));
}

/** 以本環境可見任務與未存頁籤為範圍，最終唯一性仍由服務端核對。 */
export function availableCode(base:string,used:Set<string>){
  let code=base;
  for(let i=2;used.has(code.toLowerCase());i++)code=base.slice(0,63-String(i).length)+'_'+i;
  return code;
}

/** 僅採用解析器確認的持久輸出。保留手填欄位，不以註解提示猜測任務名稱。 */
export function targetNames(task:Task, analysis:Lineage, occupied:string[]) {
  if (task.id || !task.draft.type.endsWith('_SQL') || analysis.confidence!=='AST' ||
      (task.code.trim() && task.draft.name.trim())) return [];
  const used=new Set(occupied.map(v=>v.toLowerCase()));
  return analysis.outputs.map(({database,table})=>{
    const label=database+'.'+table;
    const stem=label.normalize('NFKC').replace(/[^a-zA-Z0-9_.-]+/g,'_').replace(/^[._-]+|[._-]+$/g,'') || 'task';
    const short=stem.length>64 ? stem.slice(0,28)+'_'+stem.slice(-35) : stem;
    const code=availableCode(short,used);
    used.add(code.toLowerCase());
    return {label,collision:!task.code.trim()&&code!==short,code:task.code.trim()?task.code:code,name:task.draft.name.trim()?task.draft.name:Array.from(table).reduce((s,c)=>s.length+c.length<=128?s+c:s,'')};
  });
}

/** 另存時切斷原任務修訂和發佈身分。依賴須重新核對，來源和 SQL 原樣保留。 */
export function copyLocal(task:Task,actor:string,existing:string[],names:string[]=[],label='Copy'):Task {
  const used=new Set(existing.map(x=>x.toLowerCase()));
  const base=task.code.slice(0,50);
  let code=base+'_copy';
  for(let i=2;used.has(code.toLowerCase());i++)code=base+'_copy_'+i;
  const occupied=new Set([...names,task.draft.name].map(v=>v.trim().toLowerCase()));
  // 將編號放在最前面，手機截短長標題也能辨認。避免截斷 UTF-16 代理對。
  let name='';
  for(let n=1;!name || occupied.has(name.toLowerCase());n++){
    name=(label+' '+n+' · '+task.draft.name).slice(0,128).replace(/[\uD800-\uDBFF]$/,'');
  }
  return {...newTask(actor),code,draft:{...task.draft,name,owner:actor,confirmed:false}};
}

/** 只接受同環境且已核對的離線連線，不能從配置同名、下拉序號或結果庫推測。 */
export function developmentSource(asset:import('../../types/api').DatasourceAsset,env:string,
  cluster:import('../../types/api').ClusterItem|undefined,sources:Source[]) {
  if(asset.datasourceType!=='DORIS' || asset.status!=='ACTIVE' || !asset.physicalVerified ||
    asset.environmentCode!==env || !asset.clusterCode || !asset.connectionConfig.database) return;
  return sources.find(s=>s.id===asset.id && s.type==='DORIS_SQL' && s.cluster===asset.clusterCode &&
    s.name===asset.datasourceCode && s.database===asset.connectionConfig.database && !!s.physicalClusterId &&
    (!cluster || (cluster.environmentId===asset.environmentId && cluster.clusterCode===s.cluster &&
      cluster.clusterType==='DORIS' && cluster.physicalClusterId===s.physicalClusterId)) &&
    (s.availability==='MAPPED'||s.availability==='UNMAPPED'));
}

export function sameSource(a:Source,b:Source){
  return a.type==='DORIS_SQL' && b.type===a.type && a.id===b.id && a.name===b.name &&
    a.cluster===b.cluster && a.physicalClusterId===b.physicalClusterId && a.database===b.database &&
    (b.availability==='MAPPED'||b.availability==='UNMAPPED');
}

/** Display thresholds only. A recorded heartbeat cannot prove current connectivity. */
export function heartbeatStatus(heartbeat:number, now:number): 'missing'|'ahead'|'stale'|'recent' {
  if (!Number.isSafeInteger(heartbeat) || heartbeat<=0 || !Number.isFinite(new Date(heartbeat).getTime())) return 'missing';
  if (heartbeat-now>5000) return 'ahead';
  return now-heartbeat>60000 ? 'stale' : 'recent';
}

export function workerEvidence(data:Pick<Activity,'workerState'|'workers'>,now:number){
  if(data.workerState!=='ready')return data.workerState??'loading';
  const signals=data.workers.map(w=>heartbeatStatus(w.heartbeat,now));
  if(!signals.length)return 'empty';
  if(signals.includes('recent'))return 'recent';
  return signals.every(v=>v==='stale')?'stale':'uncertain';
}
