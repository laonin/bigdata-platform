import { request } from './client';
import type { Task, Draft, Version, Source, Folder, Lineage, Run, Batch, Worker, Plan, Impact } from '../pages/offline/model';

const base = '/api/v1/offline-tasks';
const get = <T>(path:string) => request<T>(base + path,{cache:'no-store'});
const post = <T>(path:string, data?:unknown) => request<T>(base + path, {method:'POST',body: JSON.stringify(data)});

/** 使用共用 request 帶入 Session、CSRF 與環境取消信號，禁止把草稿送到正式執行 API。 */
export const offlineApi = {
  tasks: () => get<Task[]>(''),
  folders: () => get<Folder[]>('/folders'),
  sources: () => get<Source[]>('/sources'),
  folder: (parentId:number,name:string) => post('/folders',{parentId,name}),
  save: ({id,code,revision,draft}:Task) => request<Task>(base + (id ? '/' + id : ''), {
    method:id ? 'PUT' : 'POST', body:JSON.stringify({code,revision,draft}),
  }),
  remove: (task:Task) => request(base + '/' + task.id + '?revision=' + task.revision, {method:'DELETE'}),
  action: (task:Task, action:'publish'|'pause'|'resume'|'testrun') =>
    post('/' + task.id + '/' + action + '?revision=' + task.revision),
  versions: (id:number) => get<Version[]>('/' + id + '/versions'),
  preview: (draft:Draft,bizTime:number) => post<{script:string; fires:number[]}>('/preview',{draft,bizTime}),
  lineage: ({id,draft}:Task) => post<Lineage>('/lineage',{id,draft}),
  runs: (before?:number) => get<Run[]>('/instances' + (before ? '?before=' + before : '')),
  logs: (id:number,after:number) => get<{seq:number;message:string}[]>('/instances/' + id + '/logs?after=' + after),
  kill: (id:number) => post('/instances/' + id + '/kill'),
  workers: () => get<Worker[]>('/workers'),
  batches: () => get<Batch[]>('/batches'),
  estimate: (plan:Plan) => post<Impact>('/batches/preview',plan),
  downstream: (id:number) => get<number[]>('/batches/downstream?taskId=' + id),
  submit: (plan:Plan & {fingerprint:string}) => post<Impact>('/batches',plan),
  batch: (id:number,op:'pause'|'resume'|'retry'|'cancel') => post('/batches/' + id + '/' + op),
};
