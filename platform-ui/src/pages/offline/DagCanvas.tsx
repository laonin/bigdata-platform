import { useEffect, useMemo, useRef, useState } from 'react';
import {Neighbors} from './Neighbors';
import dagre from '@dagrejs/dagre';
import { Controls, MarkerType, MiniMap, Position, ReactFlow, useNodesState, type Node, type ReactFlowInstance } from '@xyflow/react';
import '@xyflow/react/dist/style.css';
import { useTheme } from '../../theme/ThemeContext';
import { useI18n } from '../../i18n/I18nContext';
import { graphName, graphSelection, topology } from './graph';
import type { Run,Task } from './model';
import { failed } from './model';

const height = 96;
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
  const [compact,setCompact]=useState(()=>window.innerWidth<540);
  useEffect(()=>{
    const media=window.matchMedia('(max-width:539px)');
    const update=()=>setCompact(media.matches);
    media.addEventListener('change',update);
    return ()=>media.removeEventListener('change',update);
  },[]);
  const [filters,setFilters]=useState(false);
  const width=compact?228:258;
  const defaultMode=topology(tasks,0,0).links.length?'linked':'all';
  const [mode,setMode]=useState<'linked'|'isolated'|'all'>(defaultMode);
  const [status,setStatus]=useState('');
  const input=useRef<HTMLInputElement>(null);
  const latest=new Map<number,Run>();
  for (const run of runs) if (run.versionNo && !run.batchId && !latest.has(run.taskId)) latest.set(run.taskId,run);
  const stateOf=(task:Task)=>latest.get(task.id)?.state ?? task.state;
  const clear=()=>{setSearch('');setStatus('');setMode(defaultMode);setFocus(0);setDepth(0);input.current?.focus();};
  const [locate,center]=useState(0);
  const [reset,rearrange] = useState(0);
  const selection=graphSelection(tasks,stateOf,search,mode,status,focus,depth);
  const {matches,current}=selection;
  const shown=new Set(selection.visible.map(task=>task.id));
  const boundary=topology(tasks,0,0).links.filter(edge=>shown.has(edge.source)!==shown.has(edge.target)).length;
  const structure=JSON.stringify(selection.visible.map(x=>({id:x.id,publishedEdges:x.publishedEdges ?? x.draft.edges})));
  const root=current?.id ?? 0;
  const layout = useMemo(() => {
    const tasks:Task[]=JSON.parse(structure);
    const {visible,links} = topology(tasks,0,0);
    const attached=new Set(links.flatMap(edge=>[edge.source,edge.target]));
    let gridIndex=0;
    const graph = new dagre.graphlib.Graph();
    graph.setGraph({rankdir:compact?'TB':'LR',nodesep:compact?20:36,ranksep:compact?38:76,marginx:24,marginy:24});
    graph.setDefaultEdgeLabel(() => ({}));
    for (const id of attached) graph.setNode(String(id),{width,height});
    links.filter(edge => edge.offset === 0).forEach(edge => graph.setEdge(String(edge.source),String(edge.target)));
    if(attached.size)dagre.layout(graph);
    const positions = tasks.filter(task => visible.has(task.id)).map(task => {
      const id = String(task.id);
      const point = graph.node(id);
      const slot=point?0:gridIndex++;
      const cols=compact?1:3;
      const {x,y} = point ?? {x:24+width/2+(slot%cols)*(width+18),
        y:(graph.graph().height??0)+24+height/2+Math.floor(slot/cols)*(height+18)};
      return {id,data:{},position:{x:x-width/2,y:y-height/2},sourcePosition:compact?Position.Bottom:Position.Right,targetPosition:compact?Position.Top:Position.Left};
    });
    return {positions,links,tasks};
  },[structure,root,depth,reset,width,compact]);

  const edges=useMemo(()=>{
    const {path}=topology(layout.tasks,focus,depth);
    return layout.links.map(({source,target,offset}) => {
      const stroke = path.has(source) && path.has(target) ? '#0284c7' : '#94a3b8';
      return {id:[source,target,offset].join('-'),source:String(source),target:String(target),
        label:offset ? 'T' + offset : '',style:{stroke,strokeWidth:2,strokeDasharray:offset ? '5 4' : undefined},
        markerEnd:{type:MarkerType.ArrowClosed,color:stroke}};
    });
  },[layout,focus,depth]);

  useEffect(() => {
    setNodes(layout.positions);
  },[layout,setNodes]);

  useEffect(()=>{
    const handle = requestAnimationFrame(() => {
      const anchor=flow?.getNode(String(focus)) ?? layout.positions.find(n=>Number(n.id)===focus) ?? layout.positions[0];
      if (!anchor || !flow) return;
      if ((!compact && focus && !depth) || layout.positions.length>(compact?2:8)) {
        void flow.setCenter(anchor.position.x+width/2,anchor.position.y+height/2,{zoom:1});
      } else void flow.fitView({padding:compact?0.06:0.14,minZoom:0.85,maxZoom:1});
    });
    return () => cancelAnimationFrame(handle);
  },[layout,flow,focus,depth,width,compact,locate]);
  const display = useMemo(() => {
    const byId = new Map(tasks.map(task => [task.id,task]));
    return nodes.map(node => {
      const id = Number(node.id);
      const task = byId.get(id);
      const state = latest.get(id)?.state ?? task?.state ?? '';
      const borderColor = failed(state) ? '#e11d48' : state==='SUCCESS' ? '#059669' : state==='RUNNING' ? '#0284c7':'#94a3b8';
      return {...node,style:{width,height,borderColor,outline:id===focus?"2px solid #0284c7":undefined},data:{label:task &&
        <button className="w-full text-left" onClick={() => open(task)} aria-label={task.code+' · '+task.draft.name} title={task.code+' · '+task.draft.name}>
          <strong className="block">{graphName(task.draft.name,compact?17:25)}</strong>
          <span className="block bd-muted">{graphName(task.code,compact?19:27)} · #{id}</span>
          <span className="text-xs"><span aria-hidden style={{color:borderColor}}>● </span>{state} · {task.draft.type} · {task.publishedNo?'v'+task.publishedNo:t('off.draft')}</span>
        </button>}};
    });
  },[nodes,tasks,runs,open,focus,width,compact,t]);

  return <div className="space-y-2">
    <div className="dag-tools" data-folded={compact&&!filters}>
      {compact&&<button type="button" className="bd-btn dag-toggle" aria-expanded={filters} onClick={()=>setFilters(v=>!v)}>
        {t('ux.dagFilter')}{status?' · '+status:''}
      </button>}
      <label><input type="search" ref={input} aria-label={t('off.search')} placeholder={t('off.search')} value={search} onChange={e => {setSearch(e.target.value);setFocus(0);}}
        onKeyDown={e=>{if(e.key==='Enter' && !e.nativeEvent.isComposing && matches.length) {
          if(compact){setFilters(false);input.current?.blur();}
          setFocus((matches.find(m=>m.code===search.trim())??matches[0]).id);center(x=>x+1);
        }}}/></label>
      <select className="max-w-40" aria-label={t('ux.graphScope')} value={search.trim()?'all':mode} disabled={!!search.trim()}
        onChange={e=>{setMode(e.target.value as typeof mode);setFocus(0);}}>
        <option value="linked">{t('ux.linkedTasks')} ({selection.connected.size})</option>
        <option value="isolated">{t('ux.soloTasks')} ({tasks.length-selection.connected.size})</option>
        <option value="all">{t('off.all')} ({tasks.length})</option>
      </select>
      <select className="max-w-40" aria-label={t('off.status')} value={status} onChange={e=>{setStatus(e.target.value);setFocus(0);}}>
        <option value="">{t('off.status')} · {t('off.all')}</option>
        {[...new Set(tasks.map(stateOf))].map(s=><option key={s}>{s}</option>)}
      </select>
      <label><select title={current?.code} value={current?.id??0} aria-label={t('off.focus')} onChange={e => setFocus(Number(e.target.value))}>
        <option value={0}>{t('off.focus')}</option>
        {matches.map(x =>
          <option key={x.id} value={x.id} title={x.code+' · '+x.draft.name}>{graphName(x.code,compact?16:20)} · #{x.id}</option>)}
      </select></label>
      <label className="flex gap-1 items-center"><span className="whitespace-nowrap">{t('off.depth')}</span>
        <select value={depth} disabled={!focus} onChange={e => setDepth(Number(e.target.value))}>
          <option value={0}>{t('off.all')}</option>{[1,2,3,4,5].map(n => <option key={n}>{n}</option>)}
        </select></label>
      <span aria-hidden="true" />
      <button className="bd-btn dag-layout" onClick={()=>rearrange(n=>n+1)}>{t('ux.layout')}</button>
    </div>
    <p className="dag-range bd-muted" role="status">
      {t('ux.matchRange',{hits:matches.length,shown:selection.visible.length,total:tasks.length})}
      {' · '}{t('ux.soloTasks')} {tasks.length-selection.connected.size}
      {!!boundary&&<> · {t('ux.hiddenEdges',{count:boundary})}</>}
    </p>
    {(search || status || focus || mode!==defaultMode) && <div className="bd-row">
      <button className="bd-btn" onClick={clear}>{t('ux.resetAssets')}</button>
      {current && <button className="ops-link break-all" onClick={()=>open(current)}>#{current.id} · {current.code} · {current.draft.name}</button>}
    </div>}
    {current && <Neighbors tasks={tasks} id={current.id} open={open}/>}
    {!matches.length ? <p className="p-6 bd-muted" role="status">{t('ux.noMatch')}</p> : <div className="bd-flow bd-panel">
      <ReactFlow nodes={display} edges={edges} onInit={setFlow} onNodesChange={onNodesChange} nodesConnectable={false}
        onlyRenderVisibleElements colorMode={isDark ? 'dark':'light'} minZoom={0.04} maxZoom={2}
        onNodeContextMenu={(event,node) => {
          event.preventDefault();
          const task = tasks.find(t => t.id===Number(node.id));
          if (task) open(task);
        }}>
        <Controls position="top-left" showInteractive={false} fitViewOptions={{maxZoom:1}}/>{nodes.length>8 && <MiniMap className="hidden sm:block" pannable zoomable/>}
      </ReactFlow>
    </div>}
  </div>;
}
