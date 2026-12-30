import { isActive,type Task } from './model';

/** 可見節點限制以雙向廣度優先遍歷實作。高亮路徑分上游與下游搜尋，避免把旁支誤當依賴。 */
export function topology(tasks:Task[],focus:number,depth:number) {
  const upstream = new Map<number,number[]>(), downstream = new Map<number,number[]>();
  const links: {source:number;target:number;offset:number}[] = [];
  const ids = new Set(tasks.map(task => task.id));
  for (const task of tasks) for (const edge of task.publishedEdges ?? task.draft.edges) {
    if (!isActive(edge) || !ids.has(edge.upstreamId)) continue;
    const source = edge.upstreamId, target = task.id;
    links.push({source,target,offset:edge.cycleOffset});
    if (edge.cycleOffset !== 0) continue;
    const parents = upstream.get(target) ?? [];
    const children = downstream.get(source) ?? [];
    parents.push(source); children.push(target);
    upstream.set(target,parents); downstream.set(source,children);
  }
  const path = new Set<number>();
  if (focus && ids.has(focus)) for (const adjacency of [upstream,downstream]) {
    const seen = new Set<number>([focus]);
    const queue = [{id:focus,level:0}];
    for (let i=0;i<queue.length;i++) {
      const {id,level} = queue[i];
      path.add(id);
      if (depth && level >= depth) continue;
      for (const next of adjacency.get(id) ?? []) if (!seen.has(next)) {
        seen.add(next);queue.push({id:next,level:level+1});
      }
    }
  }
  const visible = depth && path.size ? path : ids;
  return {path,visible,links:links.filter(link => visible.has(link.source) && visible.has(link.target))};
}


/** 變更影響沿消費方向走訪，跨週期依賴也需提示，排除自身及已排除的邊。 */
export function affectedTasks(tasks:Task[], root:number) {
  const consumers=new Map<number,number[]>();
  for(const task of tasks) for(const edge of task.publishedEdges ?? task.draft.edges) {
    if(!isActive(edge)) continue;
    const ids=consumers.get(edge.upstreamId) ?? [];
    ids.push(task.id);
    consumers.set(edge.upstreamId,ids);
  }
  const seen=new Set([root]);
  for(const id of seen) for(const next of consumers.get(id) ?? []) seen.add(next);
  seen.delete(root);
  return [...seen];
}


export function graphSelection(tasks:Task[], stateOf:(task:Task)=>string, search:string,
  mode:'linked'|'all'|'isolated', status:string, focus:number, depth:number) {
  const graph=topology(tasks,0,0);
  const connected=new Set(graph.links.flatMap(edge=>[edge.source,edge.target]));
  const term=search.trim().toLowerCase();
  const matches=tasks.filter(task=>(!status || stateOf(task)===status) &&
    (/^#\d+$/.test(term)?task.id===Number(term.slice(1)):term ? [task.code,task.draft.name].some(text=>text.toLowerCase().includes(term))
      : mode==='all' || (mode==='linked' ? connected.has(task.id) : !connected.has(task.id))));
  const current=matches.find(task=>task.id===focus);
  const ids=current ? topology(tasks,focus,depth).path : new Set(matches.map(task=>task.id));
  return {matches,connected,visible:tasks.filter(task=>ids.has(task.id)),current};
}

export function graphName(value:string, max=26) {
  const chars=Array.from(value);
  return chars.length<=max ? value : chars.slice(0,max-10).join('')+'…'+chars.slice(-9).join('');
}

export function directLinks(tasks:Task[],id:number){
  const byId=new Map(tasks.map(task=>[task.id,task]));
  const edges=topology(tasks,0,0).links;
  return {
    upstream:edges.filter(edge=>edge.target===id).map(edge=>({task:byId.get(edge.source)!,offset:edge.offset})),
    downstream:edges.filter(edge=>edge.source===id).map(edge=>({task:byId.get(edge.target)!,offset:edge.offset})),
  };
}
