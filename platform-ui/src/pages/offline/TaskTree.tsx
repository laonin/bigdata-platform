import { ChevronRight, ChevronDown, FolderClosed, FileCode2, Database, FolderPlus, Plus } from 'lucide-react';
import { useEffect, useRef, useState } from 'react';
import { useI18n } from '../../i18n/I18nContext';
import { usePermission } from '../../security/PermissionGate';
import {graphName} from './graph';
import type { Task, Folder } from './model';
import type {Workspace} from './useOffline';
import {FolderPanel,folderPath} from './FolderPanel';
import {folderCopy} from './folderCopy';
import { WorkbenchDrawer } from '../../components/WorkbenchDrawer';

function stored(key:string):number[] {
  try {
    const data:unknown = JSON.parse(localStorage.getItem(key) ?? '[]');
    return Array.isArray(data) ? data.filter(x => Number.isInteger(x)) : [];
  } catch { return []; }
}

/** 僅保存環境與帳戶隔離的數字識別碼，從當前允許的清單解析名稱，不快取腳本或權限。 */
function remember(key:string,items:number[]) {
  try { localStorage.setItem(key,JSON.stringify(items)); }
  catch { /* 無儲存空間時保留本頁的 React 狀態。 */ }
}

export function TaskTree({catalog,storageKey,active,open,copy,create,dirtyFolders,remove}:{
  catalog:Workspace; storageKey:string; active?:number; open:(task:Task)=>void; copy:(task:Task)=>void;
  create:(parent:number)=>void; dirtyFolders:number[]; remove:(task:Task)=>void;
}) {
  const {t,locale} = useI18n();
  const {act} = usePermission();
  const input=useRef<HTMLInputElement>(null);
  const [search,setSearch] = useState('');
  const [strict,setStrict] = useState(false);
  const [state,setState] = useState('');
  const [source,setSource] = useState('');
  const chosen=catalog.tasks.find(t=>t.id===active);
  const reset=()=>{setSearch('');setStrict(false);setState('');setSource('');input.current?.focus();};
  const [selectedParent,setParent] = useState(0);
  const parent=catalog.folders.some(f=>f.id===selectedParent)?selectedParent:0;
  const [manage,setManage]=useState<Folder>();
  const canManage=act('scheduler:task:edit')||act('scheduler:task:delete');
  const [focus,setFocus]=useState<number>();
  const [menu,setMenu] = useState<Task>();
  const key = 'bdp-studio/' + storageKey;
  const [expanded,setExpanded] = useState<number[]>(() => stored(key));
  const [recent,setRecent] = useState<number[]>(() => stored(key + '/recent'));
  const add = act('scheduler:task:create');
  function follow(id:number) {
    setManage(undefined);
    setFocus(id);
  }
  useEffect(()=>{
    if(focus===undefined)return;
    const path=folderPath(focus,new Map(catalog.folders.map(f=>[f.id,f])));
    if(path?.some(f=>!expanded.includes(f.id))){
      const next=[...new Set([...expanded,...path.map(f=>f.id)])];
      remember(key,next);
      setExpanded(next);
      return; // Focus only after the destination branch has actually rendered.
    }
    if(path)setParent(focus);
    const frame=requestAnimationFrame(()=>{
      const row=document.querySelector<HTMLElement>('[data-testid="folder-row-'+focus+'"]');
      if(row?.getClientRects().length)row.focus();
      else input.current?.focus();
      setFocus(undefined);
    });
    return ()=>cancelAnimationFrame(frame);
  },[focus,catalog.folders,key,expanded]);
  function visit(task:Task) {
    const next = [task.id,...recent.filter(x => x !== task.id)].slice(0,4);
    remember(key + '/recent',next);
    setRecent(next);
    setParent(task.draft.folderId);
    open(task);
  }
  const query = search.toLowerCase().trim();
  function item(task:Task) {
    const Icon = task.draft.type.endsWith('_SQL') ? Database : FileCode2;
    return <div key={task.id} onContextMenu={e => {e.preventDefault();setMenu(task);}}
      className={'flex items-center rounded-lg px-1 ' + (active === task.id ? 'bg-sky-100 dark:bg-sky-950' : 'hover:bg-slate-100 dark:hover:bg-slate-800')}>
      <button className="flex flex-1 items-center gap-2 min-w-0 py-2 text-left" onClick={() => visit(task)} aria-label={task.draft.name+' · '+task.code+' #'+task.id} title={task.code + ' · ' + task.draft.name}>
        <Icon size={14} className="shrink-0 text-sky-600"/>
        <span className="min-w-0 flex-1 [overflow-wrap:anywhere] leading-4">
          <span className="bd-task-name block text-[13px] font-medium"><bdi className="short-title">{graphName(task.draft.name,19)}</bdi><bdi className="long-title">{task.draft.name}</bdi></span>
          <span className="bd-task-name bd-muted block"><bdi className="short-title">{graphName(task.code,20)}</bdi><bdi className="long-title">{task.code}</bdi></span>
          <span className="block text-[11px] bd-muted">{task.publishedNo ? 'v' + task.publishedNo : t('off.draft')} · #{task.id}{task.draft.datasourceId?' / '+task.draft.type.replace('_SQL','')+' #'+task.draft.datasourceId:''}</span>
        </span>
      </button>
      <button className="w-7 h-9 shrink-0" aria-label={t('common.more')} onClick={() => setMenu(task)}>⋯</button>
    </div>;
  }
  const [limits,setLimits]=useState<Record<number,number>>({});
  function items(tasks:Task[],folderId:number){
    const limit=limits[folderId]??40;
    return <>
      {tasks.slice(0,limit).map(item)}
      {tasks.length>limit && <button className="bd-btn w-full" onClick={()=>setLimits(prev=>({...prev,[folderId]:limit+40}))}>
        {t('ux.moreTasks')} · {limit}/{tasks.length}
      </button>}
    </>;
  }
  const filtered=!!(query||state||source);
  const matches=catalog.tasks.filter(task=>(!state||task.state===state) &&
    (!source || String(task.draft.datasourceId)===source) &&
    (!query || (strict?task.code.toLowerCase()===query:
      (task.code+' '+task.draft.name+' #'+task.id).toLowerCase().includes(query))));
  function tree(id:number):React.ReactNode {
    return <>
      {catalog.folders.filter(f => f.parentId === id).map(f => {
        const show = expanded.includes(f.id);
        return <div key={f.id}>
          <div className="flex items-center">
          <button data-testid={'folder-row-'+f.id} title={f.name+' #'+f.id}
            className={'flex items-center gap-1 py-2 flex-1 min-w-0 ' + (parent === f.id ? 'text-sky-600 font-bold' : '')}
            aria-expanded={show} onClick={() => {
              const next = show ? expanded.filter(x => x !== f.id) : [...expanded,f.id];
              setExpanded(next); setParent(f.id); remember(key,next);
            }}>
            {show ? <ChevronDown size={13}/> : <ChevronRight size={13}/>}
            <FolderClosed size={14} className="text-amber-500"/><span className="truncate">{f.name}</span>
          </button>
          {canManage && <button type="button" className="w-9 h-9 shrink-0" data-testid={'folder-actions-'+f.id}
            aria-label={folderCopy[locale].manage+' · '+f.name+' #'+f.id} onClick={()=>setManage(f)}>⋯</button>}
          </div>
          {show && <div className="pl-2 border-l border-slate-200 dark:border-slate-700">{tree(f.id)}</div>}
        </div>;
      })}
      {items(catalog.tasks.filter(task => task.draft.folderId === id),id)}
    </>;
  }
  return <div className="p-3 space-y-2">
    <div className="bd-tree-head">
    <div className="bd-row"><h2 className="bd-caption mr-auto">{t('off.tasks')} <span role="status">{matches.length}</span></h2>
      {add && <button className="bd-btn" title={t('off.newFolder')} aria-label={t('off.newFolder')} onClick={() => setManage({id:0,parentId:parent,name:''})}>
        <FolderPlus size={15}/></button>}
    {add && <button className="bd-btn" aria-label={t('off.new')} title={t('off.new')} onClick={() => create(parent)}><Plus size={16}/><span className="sr-only">{t('off.new')}</span></button>}
    </div>
    <div className="bd-find-task"><input ref={input} type="search" placeholder={t('off.search')} value={search} aria-label={t('off.search')} onChange={e => {setSearch(e.target.value);setLimits(prev=>({...prev,[-1]:40}));}}/>
    {search && <button type="button" aria-label={t('ux.clearSearch')} onClick={()=>{setSearch('');input.current?.focus();}}>×</button>}
    </div>
    <div className="task-filters">
      <details>
        <summary>{t('ux.taskFilter')}{(state||source||strict)?' · ✓':''}</summary>
        <label><input type="checkbox" checked={strict} onChange={e=>setStrict(e.target.checked)}/> {t('ux.exactCode')}</label>
        <select value={state} aria-label={t('off.status')} onChange={e=>setState(e.target.value)}>
          <option value="">{t('off.status')} · {t('off.all')}</option>
          {[...new Set(catalog.tasks.map(task=>task.state))].map(s=><option key={s}>{s}</option>)}
        </select>
        <select value={source} aria-label={t('ux.dbFilter')} onChange={e=>setSource(e.target.value)}>
          <option value="">{t('ux.dbFilter')} · {t('off.all')}</option>
          {catalog.sources.map(s=><option value={s.id} key={s.id}>#{s.id} · {s.database || s.name}</option>)}
        </select>
      </details>
      {chosen && <button type="button" onClick={()=>{reset();setSearch(chosen.code);setStrict(true);}}>{t('ux.locateTask')}</button>}
      {(filtered||strict) && <button type="button" onClick={reset}>{t('ux.clearFilter')}</button>}
    </div>
    </div>
    {filtered ? matches.length?items(matches,-1):<p className="bd-muted">{t(catalog.tasks.length?'ux.noTaskMatch':'off.empty')}</p> : <>
      <button data-testid="folder-row-0" className={'bd-row py-1 ' + (!parent ? 'font-bold text-sky-600' : '')} onClick={() => setParent(0)}>
        <FolderClosed size={14}/>{t('off.root')}</button>
      <div>{tree(0)}</div>
      {recent.length > 0 && <details><summary className="bd-muted cursor-pointer">{t('off.recent')}</summary>
        {recent.map(id => catalog.tasks.find(task => task.id === id)).map(x => x && item(x))}</details>}
    </>}
    {manage && <FolderPanel folder={manage} catalog={catalog} dirty={dirtyFolders.includes(manage.id)}
      close={()=>setManage(undefined)} done={follow}/>}
    {menu && <WorkbenchDrawer title={menu.draft.name} close={() => setMenu(undefined)}>
      <div className="bd-row">
        <button className="bd-btn" onClick={() => { visit(menu);setMenu(undefined); }}>{t('off.open')}</button>
        {add && <button className="bd-btn" onClick={() => {copy(menu);setMenu(undefined);}}>{t('common.copy')}</button>}
        {act('scheduler:task:delete') && <button className="bd-btn danger" onClick={() => {remove(menu);setMenu(undefined);}}>{t('common.delete')}</button>}
      </div>
    </WorkbenchDrawer>}
  </div>;
}
