import { useEffect, useMemo, useState } from 'react';
import dagre from '@dagrejs/dagre';
import { Background, Controls, MarkerType, MiniMap, Position, ReactFlow, useNodesState, type Node, type ReactFlowInstance } from '@xyflow/react';
import '@xyflow/react/dist/style.css';
import { useTheme } from '../../theme/ThemeContext';
import { useI18n } from '../../i18n/I18nContext';
import { topology } from './graph';
import type { Run,Task } from './model';
import { failed } from './model';

const width = 200, height = 78;
/** 以已發佈的依賴排版，搜尋焦點和層數只改變可見子圖，拖動節點不會改寫任務。 */
export default function DagCanvas({tasks,runs,open}: {tasks:Task[]; runs:Run[]; open:(task:Task)=>void}) {
  const {t} = useI18n();
  const { isDark } = useTheme();
  const [focus,setFocus] = useState(0);
  const [depth,setDepth] = useState(0);
  const [search,setSearch] = useState('');
  const [flow,setFlow] = useState<ReactFlowInstance>();
  const [nodes,setNodes,onNodesChange] = useNodesState<Node>([]);
  // 只有拓撲改變才重排。執行狀態輪詢只換標籤與色彩，保留使用者拖曳位置。
  const layout = useMemo(() => {
    const {path,visible,links} = topology(tasks,focus,depth);
    const graph = new dagre.graphlib.Graph();
    graph.setGraph({rankdir:'LR',nodesep:36,ranksep:76,marginx:24,marginy:24});
    graph.setDefaultEdgeLabel(() => ({}));
    for (const id of visible) graph.setNode(String(id),{width,height});
    links.filter(edge => edge.offset === 0).forEach(edge => graph.setEdge(String(edge.source),String(edge.target)));
    dagre.layout(graph);
    const positions = tasks.filter(task => visible.has(task.id)).map(task => {
      const id = String(task.id);
      const {x,y} = graph.node(id);
      return {id,data:{task},position:{x:x-width/2,y:y-height/2},sourcePosition:Position.Right,targetPosition:Position.Left};
    });
    const edges = links.map(({source,target,offset}) => {
      const stroke = path.has(source) && path.has(target) ? '#0284c7' : '#94a3b8';
      return {id:[source,target,offset].join('-'),source:String(source),target:String(target),
        label:offset ? 'T' + offset : '',style:{stroke,strokeWidth:2,strokeDasharray:offset ? '5 4' : undefined},
        markerEnd:{type:MarkerType.ArrowClosed,color:stroke}};
    });
    return {positions,edges};
  },[tasks,focus,depth]);

  useEffect(() => {
    setNodes(layout.positions);
    const handle = requestAnimationFrame(() => {
      if (focus && !depth) void flow?.fitView({nodes:[{id:String(focus)}],duration:250,maxZoom:1.2});
      else void flow?.fitView({padding:0.16,duration:200});
    });
    return () => cancelAnimationFrame(handle);
  },[layout,flow,focus,depth,setNodes]);
  const display = useMemo(() => {
    const latest = new Map<number,Run>();
    for (const run of runs) if (run.versionNo && !run.batchId && !latest.has(run.taskId)) latest.set(run.taskId,run);
    const byId = new Map(tasks.map(task => [task.id,task]));
    return nodes.map(node => {
      const id = Number(node.id);
      const task = byId.get(id);
      const state = latest.get(id)?.state ?? task?.state ?? '';
      const borderColor = failed(state) ? '#e11d48' : state==='SUCCESS' ? '#059669' : state==='RUNNING' ? '#0284c7':'#94a3b8';
      return {...node,style:{width,height,borderColor},data:{label:task &&
        <button onClick={() => open(task)} title={task.code}>
          <strong className="block truncate">{task.draft.name}</strong>
          <span className="block text-xs truncate">{task.draft.type} · v{task.publishedNo}</span>
          <span className="text-xs" style={{color:borderColor}}>● {state}</span>
        </button>}};
    });
  },[nodes,tasks,runs,open]);

  return <div className="space-y-2">
    <div className="bd-row">
      <label className="flex-1 min-w-36"><input placeholder={t('off.search')} value={search} onChange={e => setSearch(e.target.value)}/></label>
      <label className="max-w-52"><select value={focus} aria-label={t('off.focus')} onChange={e => setFocus(Number(e.target.value))}>
        <option value={0}>{t('off.all')}</option>
        {tasks.filter(x => (x.code+x.draft.name).toLowerCase().includes(search.toLowerCase())).map(x =>
          <option key={x.id} value={x.id}>{x.code} · {x.draft.name}</option>)}
      </select></label>
      <label className="flex gap-1 items-center"><span className="whitespace-nowrap">{t('off.depth')}</span>
        <select value={depth} disabled={!focus} onChange={e => setDepth(Number(e.target.value))}>
          <option value={0}>{t('off.all')}</option>{[1,2,3,4,5].map(n => <option key={n}>{n}</option>)}
        </select></label>
    </div>
    <div className="bd-flow bd-panel">
      <ReactFlow nodes={display} edges={layout.edges} onInit={setFlow} onNodesChange={onNodesChange} nodesConnectable={false}
        onlyRenderVisibleElements colorMode={isDark ? 'dark':'light'} minZoom={0.04} maxZoom={2} fitView
        onNodeContextMenu={(event,node) => {
          event.preventDefault();
          const task = tasks.find(t => t.id===Number(node.id));
          if (task) open(task);
        }}>
        <Controls position="top-left" showInteractive={false}/><Background/><MiniMap className="hidden sm:block" pannable zoomable/>
      </ReactFlow>
    </div>
  </div>;
}
