import { useEffect, useMemo, useRef, useState, type MouseEvent as ReactMouseEvent } from 'react';
import { GitBranch, History, Play, Save, UploadCloud, X } from 'lucide-react';
import { offlineApi as api } from '../../api/offline';
import { useI18n } from '../../i18n/I18nContext';
import type { DatasourceAsset } from '../../types/api';
import { usePermission } from '../../security/PermissionGate';
import { ConfirmDialog } from '../../components/ConfirmDialog';
import { WorkbenchDrawer } from '../../components/WorkbenchDrawer';
import { ScriptDiff, ScriptEditor } from './ScriptEditor';
import { Properties } from './Properties';
import { TaskTree } from './TaskTree';
import { RunLogs } from './RunLogs';
import { LineageReview } from './LineageReview';
import { newTask, utcInput, type Task, type Draft, type Version, type Lineage } from './model';
import type { Workspace } from './useOffline';

interface Buffer { key:number; task:Task; dirty:boolean }
type Review = {key:number} & (
  {kind:'preview'; script:string; fires:number[]} | {kind:'lineage'; result:Lineage} | {kind:'versions'; list:Version[]}
);

function Divider({side,set}:{side:'left'|'right';set:(value:number)=>void}) {
  const start = useRef(0);
  const bound = (n:number) => set(Math.max(185,Math.min(345,n)));
  const direction = side === 'left' ? 1 : -1;
  return <div role="separator" tabIndex={0} aria-orientation="vertical"
    onKeyDown={e => {
      const panel = side === 'left' ? e.currentTarget.previousElementSibling : e.currentTarget.nextElementSibling;
      if (panel && ['ArrowLeft','ArrowRight'].includes(e.key)) bound(panel.clientWidth + direction * (e.key === 'ArrowLeft' ? -10:10));
    }} onPointerDown={e => {
      const panel = side === 'left' ? e.currentTarget.previousElementSibling : e.currentTarget.nextElementSibling;
      start.current = (panel?.clientWidth ?? 235) - direction * e.clientX;
      e.currentTarget.setPointerCapture(e.pointerId);
    }} onPointerMove={e => {
      if (e.currentTarget.hasPointerCapture(e.pointerId)) bound(start.current + direction * e.clientX);
    }}/>;
}

/** 每個頁籤保有原修訂號。編輯期間不能以輪詢結果覆寫未保存腳本，寫入一律由後端檢查修訂號。 */
export default function Studio({data,actor,storageKey,datasources,target}:{
  target?:{id:number};
  data:Workspace; actor:string; storageKey:string; datasources:DatasourceAsset[];
}) {
  const { t,formatDateTime } = useI18n();
  const { act,has } = usePermission();
  const [buffers,setBuffers] = useState<Buffer[]>([]);
  const [selected,select] = useState(0);
  const [section,setSection] = useState<'tasks'|'script'|'basic'>('tasks');
  const [sizes,setSizes] = useState({tree:222,settings:250});
  const [business,setBusiness] = useState(() => utcInput(Date.now()));
  const [review,setReview] = useState<Review>();
  const [version,setVersion] = useState(0);
  const [confirm,setConfirm] = useState<{title:string; task:Task; ok:()=>Promise<unknown>}>();
  const [newFolder,setNewFolder] = useState<{parentId:number;name:string}>();
  const [runId,setRunId] = useState(0);
  const current = buffers.find(b => b.key === selected);
  const task = current?.task;
  const dirty = buffers.some(item => item.dirty);
  const run = data.runs.find(r => r.id === runId && r.taskId === task?.id) ?? data.runs.find(r => r.taskId === task?.id);
  const editable = act(task?.id ? 'scheduler:task:edit' : 'scheduler:task:create');
  const schema = useMemo(() => Object.fromEntries(datasources.flatMap(d => d.tableName
    ? [[d.tableName, Object.keys(d.schemaMetadata ?? {})]] : [])), [datasources]);

  function open(task:Task, create=false) {
    const key = create ? -Date.now() : task.id;
    if (!buffers.some(b => b.key === key)) setBuffers(prev => [...prev,{key,task,dirty:create}]);
    select(key);setSection(create ? 'basic' : 'script');setRunId(0);
  }
  const opened=useRef<typeof target>();
  useEffect(()=>{
    if(!target || target===opened.current) return;
    const item=data.tasks.find(x=>x.id===target.id);
    if(item){opened.current=target;open(item);}
  },[target,data.tasks]);
  function change(next:Task) {
    setBuffers(prev => prev.map(b => b.key === selected ? {...b,task:next,dirty:true} : b));
  }
  function patch(draft:Partial<Draft>) {
    if (task) change({...task,draft:{...task.draft,...draft}});
  }
  function close(item:Buffer) {
    if (item.dirty && !window.confirm(t('off.unsaved'))) return;
    const rest = buffers.filter(b => b.key !== item.key);
    setBuffers(rest);
    if (item.key === selected) select(rest[rest.length-1]?.key ?? 0);
  }
  function save() {
    if (!task || !editable || data.busy || !current?.dirty) return;
    if (!task.code.trim() || !task.draft.name.trim() || !task.draft.owner.trim() || !task.draft.script.trim()
      || (task.draft.type.endsWith('_SQL') && !task.draft.datasourceId)) {
      data.setError(t('off.saveError')); return;
    }
    void data.execute(async () => {
      const saved = await api.save(task);
      // 保存期間仍可切換頁籤；僅將結果套用至送出該版本的緩衝區。
      setBuffers(prev => prev.map(b => b.key !== selected ? b : {
        key:saved.id,dirty:b.task !== task,task:b.task === task ? saved : {...saved,draft:b.task.draft},
      }));
      select(key => key === selected ? saved.id : key);
    });
  }
  const handler = useRef(save);
  handler.current = save;
  useEffect(() => {
    const warn = (e:BeforeUnloadEvent) => { if (dirty) { e.preventDefault();e.returnValue=''; } };
    const guard = (e:Event) => {
      if (dirty && !window.confirm(t('off.unsaved'))) e.preventDefault();
    };
    const key = (e:KeyboardEvent) => {
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 's' && !document.querySelector('.bd-studio')?.closest('[hidden]') && !document.querySelector('[role="dialog"]')) {
        e.preventDefault();handler.current();
      }
    };
    window.addEventListener('beforeunload',warn);
    window.addEventListener('bdp-before-leave',guard);
    window.addEventListener('keydown',key);
    return () => { window.removeEventListener('bdp-before-leave',guard); window.removeEventListener('beforeunload',warn); window.removeEventListener('keydown',key); };
  },[dirty,t]);

  function action(task:Task, type:'publish'|'pause'|'resume'|'testrun') {
    const ok = async () => {
      await api.action(task,type);
      if (type!=='testrun') {
        const saved = (await api.tasks()).find(x => x.id === task.id);
        if (saved) setBuffers(prev => prev.map(b => b.task.id===task.id && !b.dirty ? {...b,task:saved} : b));
      } else setRunId(0);
    };
    if (type === 'testrun') void data.execute(ok);
    else setConfirm({title:t(`off.${type}`),task,ok});
  }
  function remove(task:Task) {
    setConfirm({title:t('common.delete'),task,ok:async () => {
      await api.remove(task);
      setBuffers(prev => prev.filter(b => b.task.id !== task.id));
      if (selected===task.id) select(0);
    }});
  }
  // 請求期間觸發鈕短暫停用，須在讀取之前保存焦點。
  const trigger=useRef<HTMLElement|null>(null);
  function inspect(task:Task, kind:Review['kind']) {
    trigger.current=document.activeElement instanceof HTMLElement?document.activeElement:null;
    void data.execute(async () => {
      if (kind === 'lineage') setReview({key:selected,kind,result:await api.lineage(task)});
      if (kind === 'versions') {
        setVersion(0);setReview({key:selected,kind,list:await api.versions(task.id)});
      }
      if (kind === 'preview') setReview({key:selected,kind,...await api.preview(task.draft,Date.parse(business+'Z'))});
    },false);
  }
  const stop = (e:ReactMouseEvent,item:Buffer) => { e.stopPropagation();close(item); };
  const dismiss = () => {
    setReview(undefined);
    window.requestAnimationFrame(()=>trigger.current?.focus({preventScroll:true}));
  };
  const persisted = !!task?.id && !current?.dirty;
  const history = review?.kind === 'versions' ? review.list[version] : undefined;
  return <>
    <div className="bd-studio" style={{['--tree']:sizes.tree+'px',['--settings']:sizes.settings+'px'} as React.CSSProperties}>
      <div className="bd-narrow bd-row mb-3">
        {(['tasks','script','basic'] as const).map(id => <button className="bd-btn" aria-pressed={section===id} key={id}
          onClick={() => setSection(id)}>{t(`off.${id}`)}</button>)}
      </div>
      <aside className="bd-side bd-panel" data-active={section==='tasks'}>
        <TaskTree storageKey={storageKey} catalog={data} active={task?.id} open={open}
          create={parent => open(newTask(actor,parent),true)} remove={remove}
          folder={parentId => setNewFolder({parentId,name:''})}
          copy={source => open({...newTask(actor),draft:{...source.draft,owner:actor,confirmed:false}},true)}/>
      </aside>
      <Divider side="left" set={tree => setSizes({...sizes,tree})}/>
      <section className="bd-panel overflow-hidden min-h-80" data-active={section==='script'}>
        <div className="flex overflow-x-auto bg-slate-100 dark:bg-slate-950">
          {buffers.map(item => <div key={item.key} className={'flex shrink-0 items-center px-2 border-b-2 ' + (selected===item.key
            ? 'bg-white dark:bg-slate-900 border-sky-600' : 'border-transparent')}>
            <button className="text-xs font-semibold p-2.5 truncate max-w-44" onClick={() => select(item.key)}>
              {item.dirty && '● '}{item.task.draft.name || t('off.new')}</button>
            <button aria-label={t('common.close')} onClick={e => stop(e,item)}><X size={13}/></button>
          </div>)}
        </div>
        {task ? <>
          <div className="bd-actions bd-row p-2 border-b dark:border-slate-800">
            {editable && <button className="bd-btn" title="Ctrl+S" disabled={data.busy || !current?.dirty} onClick={save}>
              <Save size={14}/>{t('common.save')}</button>}
            {act('scheduler:task:testrun') && <button className="bd-btn" title={!persisted ? t('off.saveFirst') : ''}
              disabled={!persisted || data.busy} onClick={() => action(task,'testrun')}><Play size={14}/>{t('off.run')}</button>}
            {act('scheduler:lineage:view') && <button className="bd-btn" disabled={data.busy} onClick={() => inspect(task,'lineage')}>
              <GitBranch size={14}/>{t('off.lineage')}</button>}
            {act('scheduler:task:publish') && <button className="bd-btn primary" disabled={!persisted || data.busy}
              onClick={() => action(task,'publish')}><UploadCloud size={14}/>{t('off.publish')}</button>}
            {!!task.id && <button className="bd-btn" disabled={data.busy} onClick={() => inspect(task,'versions')}>
              <History size={14}/>{t('off.versions')}</button>}
            {act('scheduler:task:schedule') && !!task.publishedNo && <button className="bd-btn" disabled={!persisted || data.busy}
              onClick={() => action(task,task.state === 'PAUSED' ? 'resume':'pause')}>{t(task.state==='PAUSED'?'off.resume':'off.pause')}</button>}
          </div>
          {current?.dirty && <p className="bd-muted px-3 py-1">{t('off.saveHint')}</p>}
          <ScriptEditor key={selected} type={task.draft.type} value={task.draft.script} change={script => patch({script,confirmed:false})}
            readOnly={!editable || data.busy} schema={schema} report={data.report}/>
          <div className="bd-run-options bd-row p-2">
            <label className="bd-label flex-1">{t('off.biz')} · UTC<input type="datetime-local" value={business}
              onChange={e => setBusiness(e.target.value)}/></label>
            <button className="bd-btn self-end" disabled={data.busy || !business} onClick={() => inspect(task,'preview')}>{t('off.preview')}</button>
          </div>
          {has('scheduler:instance:view') && <div className="bd-results p-3 space-y-2">
            <label className="bd-label">{t('off.history')}
              <select disabled={!run} value={run?.id ?? 0} onChange={e => setRunId(Number(e.target.value))}>
                {!run && <option value={0}>{t('off.empty')}</option>}
                {data.runs.filter(r => r.taskId === task.id).map(r => <option key={r.id} value={r.id}>
                  #{r.id} · {r.state} · {formatDateTime(r.createdAt)} · {(r.updatedAt-r.createdAt)/1000}s</option>)}
              </select>
            </label>
            {run && act('scheduler:instance:log') && <RunLogs run={run}/>}
          </div>}
        </> : <div className="grid place-items-center min-h-80 p-6 bd-muted">{t('off.choose')}</div>}
      </section>
      <Divider side="right" set={settings => setSizes({...sizes,settings})}/>
      <aside className="bd-side bd-panel" data-active={section==='basic'}>
        {task ? <Properties cycle={data.cycle.map(x => x.id)} key={selected} task={task} catalog={data} editable={editable && !data.busy}
          update={patch} code={code => change({...task,code})}/> : <p className="bd-muted p-4">{t('off.choose')}</p>}
      </aside>
    </div>
    {newFolder && <WorkbenchDrawer title={t('off.newFolder')} close={() => setNewFolder(undefined)}>
      <label className="bd-label">{t('off.folder')}<select value={newFolder.parentId} onChange={e => setNewFolder({...newFolder,parentId:Number(e.target.value)})}>
        <option value={0}>{t('off.root')}</option>{data.folders.map(f => <option key={f.id} value={f.id}>{f.name} · #{f.id}</option>)}</select></label>
      <label className="bd-label">{t('off.name')}<input maxLength={128} value={newFolder.name} onChange={e => setNewFolder({...newFolder,name:e.target.value})}/></label>
      {data.error && <p className="bd-error">{data.error}</p>}
      <button className="bd-btn primary" disabled={!newFolder.name.trim() || data.busy} onClick={() => data.execute(async () => {
        await api.folder(newFolder.parentId,newFolder.name.trim());setNewFolder(undefined);
      })}>{t('common.save')}</button>
    </WorkbenchDrawer>}
    {task && review?.key === selected && (review.kind === 'lineage'
      ? <LineageReview tasks={data.tasks} analysis={review.result} close={dismiss}
        apply={editable && act('scheduler:lineage:manage') ? edges => {patch({edges,confirmed:true});dismiss();} : undefined}/>
      : <WorkbenchDrawer title={t(review.kind === 'versions'?'off.versions':'off.preview')} close={dismiss} wide>
        {review.kind === 'preview' ? <>
          <h3>{t('off.fires')} · {task.draft.zone}</h3>
          {review.fires.map(x => <span className="bd-badge mr-2" key={x}>{new Date(x).toLocaleString(undefined,{timeZone:task.draft.zone})}</span>)}
          <pre>{review.script}</pre>
        </> : history ? <>
          <select value={version} onChange={e => setVersion(Number(e.target.value))}>
            {review.list.map((x,i) => <option value={i} key={x.versionNo}>v{x.versionNo} · {x.publisher} · {formatDateTime(x.publishedAt)}</option>)}
          </select>
          <details className="bd-muted"><summary className="cursor-pointer">SHA-256 · {history.digest.slice(0,12)}…</summary><code>{history.digest}</code></details>
          <h3>{t('off.diff')} · v{history.versionNo} → {t('off.draft')}</h3>
          <ScriptDiff before={history.snapshot.script} after={task.draft.script}/>
          <details><summary>{t('off.basic')}</summary><pre>{JSON.stringify({...history.snapshot,script:undefined},null,2)}</pre></details>
          {editable && <button className="bd-btn" onClick={() => {
            if (!current?.dirty || window.confirm(t('off.unsaved'))) {change({...task,draft:history.snapshot});dismiss();}
          }}>{t('off.restore')}</button>}
        </> : t('off.empty')}
      </WorkbenchDrawer>)}
    <ConfirmDialog open={!!confirm} title={confirm?.title ?? ''} description={confirm ? confirm.task.code + ' · ' + confirm.task.draft.name +
      ' · ' + confirm.task.draft.type + ' · ' + confirm.task.draft.cron + ' · ' + confirm.task.draft.zone : ''}
      confirmLabel={t('common.confirm')} cancelLabel={t('common.cancel')} busy={data.busy}
      onCancel={() => setConfirm(undefined)} onConfirm={() => {if (confirm) void data.execute(confirm.ok);setConfirm(undefined);}}/>
  </>;
}
