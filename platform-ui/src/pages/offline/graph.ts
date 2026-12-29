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
