import { useLayoutEffect, useEffect, useMemo, useRef, useState, type MouseEvent as ReactMouseEvent } from 'react';
import { GitBranch, History, Play, Save, UploadCloud, X, PanelLeft, PanelRight, PanelBottom, Maximize, Minimize, Ellipsis } from 'lucide-react';
import { ApiError } from '../../api/client';
import { offlineApi as api } from '../../api/offline';
import { useI18n } from '../../i18n/I18nContext';
import type { DatasourceAsset } from '../../types/api';
import { usePermission } from '../../security/PermissionGate';
import { ConfirmDialog } from '../../components/ConfirmDialog';
import { WorkbenchDrawer } from '../../components/WorkbenchDrawer';
import { SettingsDiff } from './ReviewDetails';
import { previewCopy,type QueryResult } from './previewCopy';
import { runCopy, runTiming } from './runTiming';
import { instant, wallClock } from './scheduleTime';
import { ScriptDiff, ScriptEditor, type EditorRangeReader, type ReplaceSelection, type ReturnToEditor } from './ScriptEditor';
import { PublishReview, type PublishRetryInfo } from './PublishReview';
import { ScriptAssistant, type ScriptAssistantProvidersStatus } from './ScriptAssistant';
import { EditorRun } from './EditorRun';
import { executionTarget, requestKey, reviewWholeScript, runText } from './editorRunPolicy';
import { Properties } from './Properties';
import { TaskTree } from './TaskTree';
import {folderCopy} from './folderCopy';
import { HiveCheck } from './ReplayRisk';
import {RunSummary} from './RunSummary';
import {SavedTrialReceipt, savedInputs, trialRevision} from './SavedTrialReceipt';
import { RunLogs } from './RunLogs';
import { LineageReview } from './LineageReview';
import { sameSource, copyLocal, availableCode, targetNames, newTask, utcInput, historicalSelfOffsets, selfDependencyBootstrapCopy, type Task, type Draft, type Version, type Lineage } from './model';
import type { Workspace } from './useOffline';

// The API marks long cells separately from its row limit. Keep the returned text intact.
const markedValue=(value:string|null)=>value?.length===8192+'...[truncated]'.length && value.endsWith('...[truncated]');
function QueryValue({value,labels}:{value:string|null;labels:typeof previewCopy[keyof typeof previewCopy]}){
  if(value==null)return <i className="bd-muted" aria-label={labels.nullValue} title={labels.nullValue}>NULL</i>;
  if(value.length<=160 && value.split('\n').length<=4)return <span>{value}</span>;
  return <details className="bd-cell">
    <summary>{markedValue(value)?labels.marker:labels.showValue} · {value.slice(0,32)}…</summary>
    <span tabIndex={0}>{value}</span>
  </details>;
}

interface Buffer { key:number; task:Task; dirty:boolean; checked?:boolean; needsLineage?:boolean }
export interface Recovery {scope:string;actor:string;id:number;buffers:Buffer[];selected:number}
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
export default function Studio({data,actor,storageKey,datasources,target,find,recovery,scope,userId}:{
  recovery?:React.MutableRefObject<Recovery|undefined>;scope?:string;userId?:number;
  find?:()=>void;
  target?:{id:number;source?:import('./model').Source};
  data:Workspace; actor:string; storageKey:string; datasources:DatasourceAsset[];
}) {
  const { t,formatDateTime,locale } = useI18n();
  const runLabels=runText[locale];
  const { act,has } = usePermission();
  const sequence=useRef(0);
  const [buffers,setBuffers] = useState<Buffer[]>([]);
  const [selected,select] = useState(0);
  const [restored,setRestored]=useState<'ux.recovered'|'ux.restoredSome'|'ux.restoredNone'>();
  // Never open an editable tab that a late restore could replace. Only wait on remount.
  const [recovering,setRecovering]=useState(()=>{
    const pending=recovery?.current;
    return !!pending && pending.scope===scope && pending.actor===actor && pending.id===userId;
  });
  useLayoutEffect(()=>{
    if(!recovery || !scope || userId===undefined) return;
    if(recovering){
      if(!data.catalogReady)return;
      const pending=recovery.current;
      setRecovering(false);
      if(pending?.scope===scope && pending.actor===actor && pending.id===userId){
        const allowed=pending.buffers.filter(({task})=>
          (task.id ? act('scheduler:task:edit') && data.tasks.some(item=>item.id===task.id && item.code===task.code) : act('scheduler:task:create')) &&
          (!task.draft.datasourceId || data.sources.some(s=>s.id===task.draft.datasourceId && s.type===task.draft.type)));
        if(allowed.length){
          sequence.current=Math.max(0,...allowed.map(b=>-b.key));
          setBuffers(allowed);select(allowed.find(b=>b.key===pending.selected)?.key??allowed[0].key);
          setSection('script');
          setRestored(allowed.length===pending.buffers.length?'ux.recovered':'ux.restoredSome');
          return;
        }
        setRestored('ux.restoredNone');
      }
    }
    const dirty=buffers.filter(b=>b.dirty);
    recovery.current=dirty.length?{scope,actor,id:userId,buffers:dirty,selected}:undefined;
  },[buffers,selected,scope,recovery,userId,actor,recovering,data.catalogReady,data.tasks,data.sources]);
  const [section,setSection] = useState<'tasks'|'script'|'basic'>('tasks');
  // 只記錄數值版面偏好。按帳戶與環境分隔，絕不保存腳本、狀態或授權。
  const layoutKey='bdp-layout/'+storageKey;
  const [sizes,setSizes] = useState(()=>{
    let raw:number[]=[];
    try { const saved=JSON.parse(localStorage.getItem(layoutKey)??'[]');if(Array.isArray(saved))raw=saved; } catch { /* 可在禁用儲存空間時編輯 */ }
    const value=(i:number,lo:number,hi:number,d:number)=>Number.isFinite(raw[i])?Math.min(hi,Math.max(lo,raw[i])):d;
    // 舊版自動顯示屬性面板亦會寫入偏好，只遷移自訂尺寸。
    if(raw.length===6){
      if(raw[0]===204)delete raw[0];
      if(raw[1]===236)delete raw[1];
      if(raw[2]===146)delete raw[2];
      raw[4]=0;
    }
    return {tree:value(0,185,345,236),settings:value(1,185,345,320),result:value(2,105,450,185),
      left:raw[3]!==0,right:raw[4]===1,output:raw[5]!==0};
  });
  useEffect(()=>{
    try{localStorage.setItem(layoutKey,JSON.stringify([sizes.tree,sizes.settings,sizes.result,+sizes.left,+sizes.right,+sizes.output,2]));}catch{/* 僅本頁有效 */}
  },[sizes,layoutKey]);
  const [revealed,reveal]=useState<number>();
  const settingsVisible=sizes.right || (revealed!==undefined && revealed===selected);
  const [focused,setFocused]=useState(false);
  const [more,setMore]=useState(false);
  const pointer=useRef(0);
  const [fitQuery,setFitQuery]=useState(false);
  const resize=(n:number)=>{
    setFitQuery(false);
    setSizes(prev=>({...prev,result:Math.min(450,Math.max(105,n))}));
  };
  const [assistantProviders, setAssistantProviders] = useState<ScriptAssistantProvidersStatus | null>(null);
  const canUseAssistant = act('features:ai:dialogue');
  useEffect(() => {
    if (!canUseAssistant || typeof api.scriptAssistantProviders !== 'function') {
      setAssistantProviders(null);
      return;
    }
    const controller = new AbortController();
    api.scriptAssistantProviders(controller.signal)
      .then((res) => setAssistantProviders(res))
      .catch(() => {
        // Default remains Ollama-only when provider status endpoint is unavailable.
      });
    return () => controller.abort();
  }, [canUseAssistant, scope]);

  const [maximized,maximize]=useState(false);
  const [panel,setPanel]=useState<'preview'|'history'|'query'>();
  const [query,setQuery]=useState<(QueryResult & {bufferKey:number})>();
  const adjustDate=useRef<((result:QueryResult)=>boolean)|null>(null);
  const [selectionExpired,setSelectionExpired]=useState(false);
  const queryLabels=previewCopy[locale];
  const canQuery=act('explorer:doris:sql') && has('menu:explorer') && has('tab:explorer:doris') &&
    has('explorer:doris:view') && has('datasources:datasource:view') && has('scheduler:instance:view') &&
    act('scheduler:task:edit') && act('scheduler:task:testrun');
  const cursors=useRef(new Map<number,{anchor:number;head:number}>());
  const showResults=!focused && sizes.output;
  const popup=useRef<HTMLButtonElement>(null);
  useEffect(()=>{
    if(!more)return;
    const closeMenu=(event:KeyboardEvent)=>{if(event.key==='Escape'){setMore(false);popup.current?.focus();}};
    const outside=(event:PointerEvent)=>{if(!(event.target as HTMLElement).closest('.bd-actions'))setMore(false);};
    document.addEventListener('keydown',closeMenu);document.addEventListener('pointerdown',outside);
    return ()=>{document.removeEventListener('keydown',closeMenu);document.removeEventListener('pointerdown',outside);};
  },[more]);
  const [business,setBusiness] = useState(() => utcInput(Date.now()));
  const [review,setReview] = useState<Review>();
  const [version,setVersion] = useState(0);
  const [confirm,setConfirm] = useState<{title:string; task:Task; ok:()=>Promise<unknown>; trial?:boolean; ignoreSelection?:boolean; wholeAck?:boolean; retry?:boolean; binding?:string; publish?:boolean; analysis?:Lineage; publishRetry?:PublishRetryInfo}>();
  const [runId,setRunId] = useState(0);
  const replaceSelection=useRef<ReplaceSelection|null>(null);
  const rangeReader=useRef<EditorRangeReader|null>(null);
  const wholeRequests=useRef(new Map<string,string>());
  const publishRequests=useRef(new Map<string,string>());
  const [failedPublish,setFailedPublish]=useState<{taskId:number;revision:number;code?:string;unknownOutcome:boolean;requestId:string}>();
  const [uncertainTrial,setUncertainTrial]=useState<{
    taskId:number;revision:number;intent:string;requestId:string;reconciling?:boolean;
    reconcile?:{status:'ACCEPTED'|'NOT_ACCEPTED'|'UNKNOWN';instanceId?:number|null;instanceState?:string|null};
  }>();
  const sending=useRef(new Set<string>());
  const viewIdentity=useRef({});
  useLayoutEffect(()=>{viewIdentity.current={};},[selected,runId,storageKey,scope]);
  const returnToEditor=useRef<ReturnToEditor|null>(null);
  const consoleRoot=useRef<HTMLDivElement>(null);
  const focusResult=useRef<number>();
  // Only the most recent receipt for each open buffer, in this mounted workspace.
  const receipts=useRef(new Map<number,{
    id:number;doc:string;sql:string;from?:number;to?:number;revision:number;target:string;scope?:string;
    saved?:{inputs:ReturnType<typeof savedInputs>;target:string};
  }>());
  const words=runCopy[locale];
  function showRun(id:number,submission?:{sql:string;from?:number;to?:number}|{saved:Draft}) {
    if(task && submission && recallAllowed){
      const target='#'+task.draft.datasourceId+' / '+source?.database;
      const content='saved' in submission
        ? {sql:submission.saved.script,saved:{inputs:savedInputs(submission.saved),target}} : submission;
      receipts.current.set(task.id,{id,doc:task.draft.script,revision:task.revision,target,scope,...content});
    }
    focusResult.current=id;
    setRunId(id);setPanel('history');setFocused(false);maximize(false);
    setSizes(prev=>({...prev,output:true}));
  }
  const uncertainRuns=useRef(new Map<string,string>());
  function tabLabel({task,key}:Buffer) {
    const source=data.sources.find(s=>s.id===task.draft.datasourceId && s.type===task.draft.type);
    const title=task.draft.name || t('off.new')+' '+Math.abs(key);
    return [title,task.code,source && '#'+source.id+' '+source.database+' · '+source.name].filter(Boolean).join(' · ');
  }
  const current = buffers.find(b => b.key === selected);
  const task = current?.task;
  useLayoutEffect(()=>{data.selectTask?.(selected)},[selected,data.selectTask]);
  useLayoutEffect(()=>{
    const jump=data.openSlotSettings;
    if(!jump || !task)return;
    let frame=0;
    jump.current=consumer=>{
      setFocused(false);setSection('basic');reveal(selected);
      frame=requestAnimationFrame(()=>{
        const el=document.querySelector<HTMLElement>(task.id===consumer
          ? '.bd-studio [data-field="dependencies"] summary' : '.bd-studio [data-field="cron"]');
        if(!el)return;
        const parent=el.closest('details');
        if(parent)parent.open=true;
        el.focus({preventScroll:true});
        el.scrollIntoView({block:'center'});
      });
    };
    return ()=>{jump.current=undefined;cancelAnimationFrame(frame)};
  },[selected,task?.id,data.openSlotSettings]);
  // 新目錄也可能來自斷線復原。永遠不將遠端修訂號套到未儲存的本地腳本。
  const [compareId,setCompareId]=useState<number>();
  const [stalePublish,setStalePublish]=useState<{id:number;revision:number}>();
  const publishBlocked=!!task && stalePublish?.id===task.id && stalePublish.revision===task.revision;
  const conflictText=publishBlocked ? {
    'zh-TW':'發佈未完成。請先核對最新修訂。',
    'zh-CN':'发布未完成。请先核对最新修订。',
    en:'Not published. Review the latest revision first.',
    ja:'公開されませんでした。最新の変更を確認してください。'
  }[locale] : '';
  const latest=task?.id ? data.tasks.find(item=>item.id===task.id && item.revision>task.revision) : undefined;
  const dirty = recovering || buffers.some(item => item.dirty);
  const historyAllowed=has('scheduler:instance:view');
  const [pinned,setPinned]=useState<Workspace['runs'][number]>();
  const latestRuns=useMemo(()=>data.runs.filter(r=>r.taskId===task?.id).sort((a,b)=>b.createdAt-a.createdAt || b.id-a.id),[data.runs,task?.id]);
  const missing=!!runId && !latestRuns.some(r=>r.id===runId);
  // A new page array is a refresh signal, not a reason to abort an in-flight
  // cursor lookup. Only a change of identity invalidates its response.
  const lookup=useRef<{busy:boolean}>();
  useEffect(()=>{
    lookup.current=undefined;
    setPinned(undefined);
  },[historyAllowed,missing,task?.id,runId,storageKey]);
  useEffect(()=>{
    if(!historyAllowed || !missing || !task?.id || !Number.isSafeInteger(runId+1) || lookup.current?.busy)return;
    const read={busy:true};
    lookup.current=read;
    void api.runs(runId+1).then(rows=>{
      if(lookup.current===read)setPinned(rows.find(r=>r.id===runId && r.taskId===task.id));
    },e=>{if(lookup.current===read)data.report(e);}).finally(()=>{read.busy=false;});
  },[historyAllowed,missing,task?.id,runId,storageKey,data.runs,data.report]);
  useEffect(()=>()=>{lookup.current=undefined;},[]);
  const runs=missing && historyAllowed && pinned && pinned.id===runId && pinned.taskId===task?.id ? [pinned,...latestRuns] : latestRuns;
  const run=runId ? runs.find(r=>r.id===runId) : runs[0];
  const result=canQuery && !data.sourceError && query && query.bufferKey===selected && query.taskId===task?.id && query.sourceId===task.draft.datasourceId &&
    task.draft.type==='DORIS_SQL' && task.revision===query.revision &&
    (query.taskId===0 || data.tasks.some(item=>item.id===query.taskId && item.revision===query.revision)) &&
    data.sources.some(s=>s.id===query.sourceId && s.type==='DORIS_SQL' && s.database===query.database &&
      s.physicalClusterId===query.physical && s.availability==='MAPPED' && !!s.cluster) ? query:undefined;
  // The explorer also returns [] / [] / 0 when JDBC provided no ResultSet.
  const hasResultSet=!!result?.response.columns.length;
  const marked=useMemo(()=>result?.response.rows.some(row=>result.response.columns.some(col=>markedValue(row[col]))),[result]);
  useLayoutEffect(()=>{if(query&&!result)setQuery(undefined);},[query,result]);
  useEffect(()=>{
    if(!result)return;
    const node=consoleRoot.current;
    if(!node?.getClientRects().length)return;
    node.querySelector('.bd-output')?.scrollTo(0,0);
    // Keyboard users should be able to keep editing or run the next statement immediately.
    if(document.activeElement?.closest('.bd-editor .cm-content'))return;
    node.focus({preventScroll:true});
    node.scrollIntoView({block:'center'});
  },[result]);
  const visiblePanel=panel??(run && historyAllowed?'history':undefined);
  // Keep the initial fit local to this result. Dragging and other panels use the saved preference.
  const outputHeight=fitQuery && visiblePanel==='query' && result
    ? Math.max(sizes.result,Math.min(380,170+result.response.rowCount*32)) : sizes.result;
  const expanded=showResults && ((visiblePanel==='query' && !!result)||visiblePanel==='preview'||(visiblePanel==='history' && historyAllowed && !!run));
  function togglePanel(next:'preview'|'history'|'query') {
    maximize(false);
    setPanel(next);
    setSizes(s=>({...s,output:next!==visiblePanel || !showResults}));
  }
  useEffect(()=>{setPanel(undefined);maximize(false);setRunId(0);},[selected]);
  const editable = act(task?.id ? 'scheduler:task:edit' : 'scheduler:task:create');
  const recallAllowed=historyAllowed && has('scheduler:task:view') && act('scheduler:task:edit') && act('scheduler:task:testrun');
  useLayoutEffect(()=>{
    if(!recallAllowed)receipts.current.clear();
    else if(data.catalogReady)for(const id of receipts.current.keys()){
      if(!data.tasks.some(t=>t.id===id))receipts.current.delete(id);
    }
  },[recallAllowed,data.catalogReady,data.tasks]);
  useLayoutEffect(()=>()=>{receipts.current.clear()},[storageKey,scope]);
  useLayoutEffect(()=>()=>{
    wholeRequests.current.clear();
    publishRequests.current.clear();
    uncertainRuns.current.clear();
    setUncertainTrial(undefined);
  },[storageKey]);
  const last=task && recallAllowed && data.tasks.some(t=>t.id===task.id) ? receipts.current.get(task.id) : undefined;
  const receipt=last && last.scope===scope && run && last.id===run.id &&
    (last.saved?trialRevision(run)===String(last.revision):run.slot?.startsWith('E')) ? last : undefined;
  const unchanged=!!receipt && receipt.doc===task?.draft.script;
  const timing=run?runTiming(run,locale):'';
  const createdLabel=useMemo(()=>{
    const zone=Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC';
    const format=wallClock(zone);
    return (ms:number)=>{
      const date=instant(ms);
      const time=date && format ? format(date)+(zone==='UTC'?'':' '+zone) : '—';
      return t('off.created')+' '+time;
    };
  },[t]);
  // A task can be edited after the trial. Only the matching receipt pins its zone.
  const trialZone=receipt?.saved?.inputs?.zone;
  const businessLabel=useMemo(()=>{
    const date=instant(run?.bizTime);
    const label=t('off.biz')+' ';
    if(!date)return label+'—';
    const format=wallClock(trialZone);
    if(format)return label+format(date)+(trialZone==='UTC'?'':' '+trialZone);
    const unknown={'zh-TW':'原時區未提供','zh-CN':'原时区未提供',en:'Original zone unavailable',ja:'元の時間帯は不明'};
    return label+date.toISOString().slice(0,19).replace('T',' ')+' UTC · '+unknown[locale];
  },[run?.bizTime,trialZone,t,locale]);
  function backToEditor(){
    maximize(false);setSection('script');
    const review=visiblePanel==='query' ? (result?.original===task?.draft.script?result:undefined) : (unchanged?receipt:undefined);
    const range=review?.from!==undefined?{from:review.from,to:review.to??review.from+review.sql.length}:undefined;
    const original=viewIdentity.current;
    requestAnimationFrame(()=>{if(viewIdentity.current===original)returnToEditor.current?.(range);});
  }
  useEffect(()=>{
    if(!focusResult.current || focusResult.current!==runId)return;
    focusResult.current=undefined;
    const node=consoleRoot.current;
    if(!node || !node.getClientRects().length)return;
    const output=node.querySelector('.bd-output');
    if(output)output.scrollTop=0;
    node.focus({preventScroll:true});
    node.scrollIntoView({block:'center'});
  },[runId]);
  useLayoutEffect(()=>{
    const node=consoleRoot.current;
    const output=node?.querySelector('.bd-output');
    if(output)output.scrollTop=0;
    // The accepted ID can arrive before the instance page expands. Re-align
    // only if the user has not already returned to the editor or another tab.
    if(run && node && document.activeElement===node)node.scrollIntoView({block:'center'});
  },[run?.id]);
  const schema = useMemo(() => Object.fromEntries(datasources.flatMap(d => d.tableName
    ? [[d.tableName, Object.keys(d.schemaMetadata ?? {})]] : [])), [datasources]);

  function open(task:Task, create=false) {
    const key = create ? -(++sequence.current) : task.id;
    if (!buffers.some(b => b.key === key)) setBuffers(prev => [...prev,{key,task,dirty:create}]);
    if(create){setFocused(false);reveal(key);}
    setMore(false);
    select(key);setSection(create ? 'basic' : 'script');setRunId(0);
  }
  useEffect(()=>{
    document.querySelector<HTMLElement>('.bd-strip [aria-current="page"]')?.scrollIntoView({block:'nearest',inline:'nearest'});
  },[selected]);
  // 從資產頁進入時重新取得授權目錄。目錄世代、庫或叢集改變都不沿用舊選擇。
  useEffect(()=>{
    const requested=target?.source;
    if(recovering || !requested || !act('scheduler:task:create'))return;
    let live=true;
    void Promise.resolve().then(()=>live?data.refresh():undefined).then(list=>{
      if(!live || !list)return;
      const item=list.find(s=>sameSource(requested,s));
      if(!item){data.setError(t('ux.srcConflict'));return;}
      const next=newTask(actor);
      open({...next,draft:{...next.draft,datasourceId:item.id}},true);
      setSection('script');
      requestAnimationFrame(()=>document.querySelector<HTMLElement>('.bd-studio .cm-content')?.focus());
    });
    return ()=>{live=false;};
  },[target,recovering]);
  const opened=useRef<typeof target>();
  useEffect(()=>{
    if(recovering || !target || target.source || target===opened.current) return;
    const item=data.tasks.find(x=>x.id===target.id);
    if(item){opened.current=target;open(item);}
  },[target,data.tasks,recovering]);
  function change(next:Task) {
    setBuffers(prev => prev.map(b => b.key === selected ? {...b,task:next,dirty:true,needsLineage:undefined} : b));
  }
  function patch(draft:Partial<Draft>) {
    if (task) change({...task,draft:{...task.draft,...draft}});
  }
  const [discard,setDiscard]=useState<Buffer>();
  function close(item:Buffer) {
    if(item.dirty) setDiscard(item);
    else removeTab(item);
  }
  function removeTab(item:Buffer) {
    if(!buffers.includes(item)) return;
    receipts.current.delete(item.key);
    const rest = buffers.filter(b => b.key !== item.key);
    setBuffers(rest);
    requestAnimationFrame(()=>document.querySelector<HTMLButtonElement>(
      '.bd-studio .bd-strip button[aria-current=page], .bd-studio [data-empty-create]'
    )?.focus());
    if(!rest.length){setFocused(false);setSection('tasks');}
    if (item.key === selected) select(rest[rest.length-1]?.key ?? 0);
  }
  function save() {
    if (!task || !editable || data.busy || !current?.dirty) return;
    if(latest){setCompareId(task.id);return;}
    const field=Object.keys(errors)[0];
    if (field) {
      setBuffers(list=>list.map(b=>b.key===selected?{...b,checked:true}:b));
      setMore(false);setFocused(false);setSection(field==='script'?'script':'basic');
      reveal(selected);
      requestAnimationFrame(()=>{
        const input=document.querySelector<HTMLElement>(field==='script'?'.bd-studio .cm-content':'.bd-studio [data-field="'+field+'"]');
        input?.focus();input?.scrollIntoView({block:'center'});
      });
      return;
    }
    void data.execute(async () => {
      let saved:Task;
      try {
        saved=await api.save(task);
      } catch(error) {
        if(!(error instanceof ApiError) || error.code!=='STALE_REVISION') throw error;
        await data.refresh();
        setCompareId(task.id);
        return false;
      }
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

  function requireLineage(task:Task) {
    // A late preflight or rejection must never invalidate a different buffer or a new revision.
    setBuffers(prev=>prev.map(b=>b.task===task ? {...b,needsLineage:true} : b));
  }
  function action(task:Task, type:'publish'|'pause'|'resume'|'testrun') {
    if (type==='testrun') {
      const intent=JSON.stringify([storageKey,task.id,task.revision,task.draft.type,task.draft.datasourceId]);
      const outstanding=wholeRequests.current.get(intent);
      const key=outstanding??requestKey();
      const origin=viewIdentity.current;
      const launch = async () => {
        if(sending.current.has(intent))return false;
        sending.current.add(intent);
        wholeRequests.current.set(intent,key);
        try {
          const id=await api.action(task,type,key);
          if(typeof id!=='number'||!Number.isSafeInteger(id)||id<=0){
            setUncertainTrial({taskId:task.id,revision:task.revision,intent,requestId:key});
            throw new Error(words.wholeUnknown);
          }
          wholeRequests.current.delete(intent);
          setUncertainTrial(prev=>prev?.intent===intent?undefined:prev);
          if(viewIdentity.current===origin && historyAllowed)showRun(id,
            savedTask?.revision===task.revision && savedTask.draft.type.endsWith('_SQL')?{saved:savedTask.draft}:undefined);
        }catch(e){
          if(e instanceof ApiError && e.status && e.status>=400 && e.status<500 && e.status!==408 && e.code && e.code!=='HTTP_ERROR'){
            wholeRequests.current.delete(intent);
            setUncertainTrial(prev=>prev?.intent===intent?undefined:prev);
            throw e;
          }
          setUncertainTrial({taskId:task.id,revision:task.revision,intent,requestId:key});
          throw new Error(words.wholeUnknown);
        }finally{sending.current.delete(intent);}
        // Queue acceptance is not completion. Let the instance status speak for
        // this submission instead of displaying the generic mutation success.
        if(historyAllowed){
          await data.refresh();
          return false;
        }
      };
      if (task.draft.type.endsWith('_SQL')) {
        const ignoreSelection=rangeReader.current?.()!==undefined;
        setConfirm({title:runLabels.whole,task,ok:launch,trial:true,binding,retry:!!outstanding,
          ignoreSelection,wholeAck:ignoreSelection||reviewWholeScript(task.draft.script)?false:undefined});
      }
      else void data.execute(launch,true,true);
      return;
    }
    const origin=viewIdentity.current;
    const publishIntent=type==='publish' ? JSON.stringify([storageKey,task.id,task.revision]) : '';
    const existingPublishKey=type==='publish' ? publishRequests.current.get(publishIntent) : undefined;
    const publishKey=type==='publish' ? (existingPublishKey ?? requestKey()) : undefined;
    const activeRetryInfo:PublishRetryInfo|undefined = type==='publish' && failedPublish?.taskId===task.id && failedPublish.revision===task.revision
      ? {requestId:failedPublish.requestId,code:failedPublish.code,unknownOutcome:failedPublish.unknownOutcome}
      : (existingPublishKey ? {requestId:existingPublishKey,unknownOutcome:true} : undefined);
    const ok = async () => {
      if (type==='publish' && publishKey) {
        publishRequests.current.set(publishIntent,publishKey);
      }
      try {
        if (type==='publish' && publishKey && activeRetryInfo?.unknownOutcome && typeof api.reconcilePublish==='function') {
          const reconciled=await api.reconcilePublish(task.id,task.revision,publishKey);
          if (reconciled?.status==='PUBLISHED' && reconciled.task) {
            publishRequests.current.delete(publishIntent);
            setFailedPublish(prev=>prev?.taskId===task.id?undefined:prev);
            setBuffers(prev=>prev.map(b=>b.task.id===task.id && !b.dirty ? {...b,task:reconciled.task} : b));
            return;
          }
          if (reconciled?.status==='CONFLICT') {
            publishRequests.current.delete(publishIntent);
            setFailedPublish(prev=>prev?.taskId===task.id?undefined:prev);
            setStalePublish({id:task.id,revision:task.revision});
            await data.refresh();
            if(viewIdentity.current===origin)setCompareId(task.id);
            return false;
          }
        }
        await api.action(task,type,publishKey);
        if (type==='publish') {
          publishRequests.current.delete(publishIntent);
          setFailedPublish(prev=>prev?.taskId===task.id?undefined:prev);
        }
      } catch(error) {
        if(type!=='publish') throw error;
        if(error instanceof ApiError && error.status===400 && error.code==='LINEAGE_CONFIRMATION_REQUIRED'){
          publishRequests.current.delete(publishIntent);
          setFailedPublish(prev=>prev?.taskId===task.id?undefined:prev);
          requireLineage(task);
          return false;
        }
        if(error instanceof ApiError && error.status===409 && error.code==='STALE_REVISION'){
          publishRequests.current.delete(publishIntent);
          setFailedPublish(prev=>prev?.taskId===task.id?undefined:prev);
          setStalePublish({id:task.id,revision:task.revision});
          await data.refresh();
          if(viewIdentity.current===origin)setCompareId(task.id);
          return false;
        }
        const definitiveClientError = error instanceof ApiError && !!error.status &&
          error.status>=400 && error.status<500 && error.status!==408;
        if (definitiveClientError) {
          publishRequests.current.delete(publishIntent);
          setFailedPublish(prev=>prev?.taskId===task.id?undefined:prev);
        } else if (publishKey) {
          const unknownOutcome = !(error instanceof ApiError) ||
            error.status===408 || error.status===502 || error.status===504;
          setFailedPublish({
            taskId:task.id,
            revision:task.revision,
            code:error instanceof ApiError ? error.code : undefined,
            unknownOutcome,
            requestId:publishKey,
          });
        }
        throw error;
      }
      const saved = (await api.tasks()).find(x => x.id === task.id);
      if (saved) setBuffers(prev => prev.map(b => b.task.id===task.id && !b.dirty ? {...b,task:saved} : b));
    };
    const request={title:t(`off.${type}`),task,ok,publish:type==='publish',publishRetry:activeRetryInfo};
    if(request.publish && !task.draft.confirmed && has('scheduler:lineage:view')){
      // Reuse the existing review request. Only a clean AST can bypass manual review (TaskService).
      void data.execute(async()=>{
        const analysis=await api.lineage(task);
        if(analysis.confidence!=='AST' || analysis.warnings.length || analysis.added.length ||
           analysis.removed.length || Object.keys(analysis.multiple).length){
          requireLineage(task);
        }else if(viewIdentity.current===origin)setConfirm({...request,analysis});
      },false);
      return;
    }
    setConfirm(request);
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
    if(kind==='lineage' && invalidSource){
      setFocused(false);setSection('basic');reveal(selected);
      requestAnimationFrame(()=>document.querySelector<HTMLSelectElement>('.bd-source')?.focus());
      return;
    }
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
    const opener=trigger.current;
    const origin=viewIdentity.current;
    setReview(undefined);
    // The drawer may already have returned focus, or the user may have resumed editing.
    // Only repair focus lost when the opening button was disabled during the request.
    window.requestAnimationFrame(()=>{
      if(origin===viewIdentity.current && document.activeElement===document.body && opener?.isConnected){
        opener.focus({preventScroll:true});
      }
    });
  };
  const source=task && data.sources.find(s=>s.type===task.draft.type && s.id===task.draft.datasourceId);
  const required=task?.draft.type.endsWith('_SQL') || !!task?.draft.datasourceId;
  const invalidSource=required && (!source || source.availability==='CONFLICT' || source.availability==='UNVERIFIED');
  const occupied=[...data.tasks.filter(x=>x.id!==task?.id).map(x=>x.code),...buffers.filter(b=>b.key!==selected && !b.task.id).map(b=>b.task.code)];
  const used=new Set(occupied.map(code=>code.toLowerCase()));
  const duplicate=task&&!task.id&&used.has(task.code.toLowerCase())&&/^[A-Za-z0-9_.-]{1,64}$/.test(task.code);
  const errors:Record<string,string>={};
  if(task){
    if(!/^[A-Za-z0-9_.-]{1,64}$/.test(task.code)) errors.code=t('ux.validCode');
    else if(duplicate) errors.code=t('ux.duplicate');
    if(!task.draft.name.trim() || task.draft.name.length>128) errors.name=t('ux.needName');
    if(!task.draft.owner.trim()) errors.owner=t('ux.required');
    if(task.draft.folderId && !data.folders.some(f=>f.id===task.draft.folderId)) errors.folder=folderCopy[locale].missing;
    if(invalidSource) errors.source=t('ux.noSource');
    if(!task.draft.script.trim()) errors.script=t('ux.needScript');
  }
  const unavailable=invalidSource || source?.availability==='UNMAPPED';
  const needsLineage=!!task && !latest && (current?.needsLineage ||
    (!task.draft.confirmed && !task.draft.type.endsWith('_SQL')));
  const canReview=editable && act('scheduler:lineage:view') && act('scheduler:lineage:manage');
  const persisted = !!task?.id && !current?.dirty && !latest;
  const activeFailedPublish = !!task && persisted && !publishBlocked &&
    failedPublish?.taskId===task.id && failedPublish.revision===task.revision ? failedPublish : undefined;
  const activeUncertainTrial = !!task && persisted &&
    uncertainTrial?.taskId===task.id && uncertainTrial.revision===task.revision ? uncertainTrial : undefined;
  const selfOffsets = task ? historicalSelfOffsets(task) : [];
  async function reconcileTrial() {
    if (!activeUncertainTrial || activeUncertainTrial.reconciling || typeof api.reconcileTrial !== 'function') return;
    const { taskId, intent, requestId } = activeUncertainTrial;
    setUncertainTrial(prev => prev?.intent === intent ? { ...prev, reconciling: true } : prev);
    try {
      const res = await api.reconcileTrial(taskId, requestId);
      if (res?.status === 'ACCEPTED' && typeof res.instanceId === 'number' && Number.isSafeInteger(res.instanceId) && res.instanceId > 0) {
        wholeRequests.current.delete(intent);
        setUncertainTrial(prev => prev?.intent === intent
          ? { ...prev, reconciling: false, reconcile: { status: 'ACCEPTED', instanceId: res.instanceId, instanceState: res.instanceState } }
          : prev);
        if (historyAllowed) void data.refresh();
        return;
      }
      if (res?.status === 'NOT_ACCEPTED') {
        setUncertainTrial(prev => prev?.intent === intent
          ? { ...prev, reconciling: false, reconcile: { status: 'NOT_ACCEPTED', instanceId: null, instanceState: null } }
          : prev);
        return;
      }
      setUncertainTrial(prev => prev?.intent === intent
        ? { ...prev, reconciling: false, reconcile: { status: 'UNKNOWN' } }
        : prev);
    } catch {
      setUncertainTrial(prev => prev?.intent === intent
        ? { ...prev, reconciling: false, reconcile: { status: 'UNKNOWN' } }
        : prev);
    }
  }
  const retryPublishCopy = {
    'zh-TW': {
      banner: (rev:number, code?:string) => `發佈暫時失敗（${code ?? 'NETWORK'}）。已儲存草稿 r${rev} 完整保留，無須重新儲存即可重試發佈。`,
      action: '直接重試發佈',
    },
    'zh-CN': {
      banner: (rev:number, code?:string) => `发布暂时失败（${code ?? 'NETWORK'}）。已保存草稿 r${rev} 完整保留，无需重新保存即可重试发布。`,
      action: '直接重试发布',
    },
    en: {
      banner: (rev:number, code?:string) => `Publish did not complete (${code ?? 'NETWORK'}). Saved draft r${rev} is intact — retry publish directly without re-saving.`,
      action: 'Retry Publish',
    },
    ja: {
      banner: (rev:number, code?:string) => `公開が一時的に失敗しました（${code ?? 'NETWORK'}）。保存済み下書き r${rev} は保持されており、再保存せずに再試行できます。`,
      action: 'そのまま再公開',
    },
  }[locale];
  const savedTask=data.tasks.find(item=>item.id===task?.id);
  const binding=JSON.stringify([source?.id,source?.type,source?.physicalClusterId,source?.database]);
  const trialChanged=!!confirm?.trial && (confirm.task!==task || !savedTask ||
    savedTask.revision!==task?.revision || savedTask.draft.script!==task?.draft.script || binding!==confirm.binding || !persisted || unavailable || !act('scheduler:task:testrun'));
  const offerRun=!!task && editable && historyAllowed && act('scheduler:task:testrun') && task.draft.type.endsWith('_SQL');
  const scratchReady=offerRun && canQuery && !data.sourceError && !task?.id && source?.type==='DORIS_SQL' &&
    source.availability==='MAPPED' && !!source.cluster;
  const noWorker=data.enabled===false && !data.workers.some(w=>Math.abs(Date.now()-w.heartbeat)<=60000);
  const history = review?.kind === 'versions' ? review.list[version] : undefined;
  if(recovering)return <div role="status" className="bd-row py-3 text-sm" data-testid="draft-recovery-pending">
    <span>{t(data.loading?'ux.recoveryCheck':'ux.recoveryWait')}</span>
    {!data.loading && !data.readFailed && !data.sourceError &&
      <button type="button" className="bd-btn" data-testid="draft-recovery-retry" onClick={data.refresh}>{t('ux.recheckDrafts')}</button>}
  </div>;
  return <>
    {restored && (dirty || restored==='ux.restoredNone') && <div className="bd-row text-xs py-1" role="status" data-testid="draft-recovery-result">
      <span className="min-w-0 flex-1">{t(restored)}</span>
      <button className="bd-btn" onClick={()=>setRestored(undefined)}>{t('common.close')}</button>
    </div>}
    {publishBlocked && !latest && <p role="alert" className="bd-error">{conflictText}</p>}
    {activeFailedPublish && task && act('scheduler:task:publish') && <div role="alert" data-testid="publish-retry-banner" className="bd-row p-2 text-xs border-l-4 border-amber-500 bg-amber-500/10">
      <span className="min-w-0 flex-1">{retryPublishCopy.banner(task.revision, activeFailedPublish.code)}</span>
      <button type="button" className="bd-btn primary" data-testid="publish-retry-btn" disabled={data.busy || needsLineage || unavailable}
        onClick={()=>action(task,'publish')}>{retryPublishCopy.action}</button>
    </div>}
    {activeUncertainTrial && task && act('scheduler:task:testrun') && <div
      role={activeUncertainTrial.reconcile?.status==='ACCEPTED'||activeUncertainTrial.reconcile?.status==='NOT_ACCEPTED'?'status':'alert'}
      data-testid="trial-reconcile-banner"
      data-reconcile-status={activeUncertainTrial.reconcile?.status ?? 'PENDING'}
      className="bd-row p-2 text-xs border-l-4 border-amber-500 bg-amber-500/10">
      <span className="min-w-0 flex-1">
        {activeUncertainTrial.reconcile?.status === 'ACCEPTED'
          ? `${runLabels.reconcileAccepted} · #${activeUncertainTrial.reconcile.instanceId}${activeUncertainTrial.reconcile.instanceState ? ' · ' + activeUncertainTrial.reconcile.instanceState : ''}`
          : activeUncertainTrial.reconcile?.status === 'NOT_ACCEPTED'
          ? runLabels.reconcileNotAccepted
          : activeUncertainTrial.reconcile?.status === 'UNKNOWN'
          ? runLabels.reconcileUnknown
          : words.wholeUnknown}
      </span>
      {activeUncertainTrial.reconcile?.status === 'ACCEPTED' && activeUncertainTrial.reconcile.instanceId && <button type="button"
        className="bd-btn primary" data-testid="trial-reconcile-open"
        onClick={()=>{
          const id=activeUncertainTrial.reconcile!.instanceId!;
          if(historyAllowed)showRun(id,savedTask?.revision===task.revision && savedTask.draft.type.endsWith('_SQL')?{saved:savedTask.draft}:undefined);
          setUncertainTrial(undefined);
        }}>{runLabels.reconcileOpen} #{activeUncertainTrial.reconcile.instanceId}</button>}
      {activeUncertainTrial.reconcile?.status === 'NOT_ACCEPTED' && <button type="button"
        className="bd-btn primary" data-testid="trial-reconcile-retry" disabled={data.busy || unavailable}
        onClick={()=>action(task,'testrun')}>{runLabels.reconcileRetry}</button>}
      {activeUncertainTrial.reconcile?.status !== 'ACCEPTED' && <button type="button"
        className="bd-btn" data-testid="trial-reconcile-btn" disabled={activeUncertainTrial.reconciling || data.busy}
        onClick={()=>void reconcileTrial()}>{activeUncertainTrial.reconciling ? runLabels.reconciling : runLabels.reconcile}</button>}
      {activeUncertainTrial.reconcile?.status === 'ACCEPTED' && <button type="button" className="bd-btn"
        onClick={()=>setUncertainTrial(undefined)}>{t('common.close')}</button>}
    </div>}
    {data.cycle.length > 1 && has('scheduler:lineage:view') && <div role="alert" data-testid="studio-cycle-chain"
      className="bd-row p-2 text-xs border-l-4 border-rose-500 bg-rose-500/10 font-mono break-all">
      {data.cycle.map(node => data.tasks.find(item => item.id === node.id)?.code ?? node.name).join(' → ')}
    </div>}
    {task && selfOffsets.length > 0 && <div role="note" data-testid="studio-self-dep-hint"
      className="bd-row p-2 text-xs border-l-4 border-sky-500 bg-sky-500/10">
      {selfDependencyBootstrapCopy(locale, selfOffsets)}
    </div>}
    {latest && task && <div role="status" className="bd-row p-2 text-xs border-l-4 border-amber-500 bg-amber-500/10">
      <strong>{task.code} · r{task.revision} → r{latest.revision}</strong>
      <span>{conflictText} {t('ux.changedElsewhere')}</span>
      <button className="bd-btn" onClick={()=>setCompareId(task.id)}>{t('ux.compareLatest')}</button>
    </div>}
    {latest && task && compareId===task.id && <WorkbenchDrawer wide title={t('ux.compareLatest')} close={()=>setCompareId(undefined)}>
      <p className="break-all">{task.code} · {conflictText} {t('ux.changedElsewhere')}</p>
      <div className="bd-row">
        <button className="bd-btn" onClick={()=>setCompareId(undefined)}>{t('ux.keepLocal')}</button>
        {act('scheduler:task:create') && <button className="bd-btn primary" onClick={()=>{
          setCompareId(undefined);
          const names=[...data.tasks,...buffers.map(b=>b.task)].map(item=>item.draft.name);
          open(copyLocal(task,actor,occupied,names,t('ux.copyLabel')),true);
          requestAnimationFrame(()=>document.querySelector<HTMLInputElement>('.bd-studio [data-field="code"]')?.select());
        }}>{t('ux.saveCopy')}</button>}
        <button className="bd-btn" onClick={()=>{
          if(current?.dirty && !window.confirm(t('ux.replaceLocal')))return;
          setBuffers(list=>list.map(item=>item.key===selected?{key:selected,task:latest,dirty:false}:item));
          setCompareId(undefined);
        }}>{t('ux.takeServer')}</button>
        <button className="bd-btn" disabled={data.loading} onClick={data.refresh}>{t('common.refresh')}</button>
      </div>
      <div className="grid grid-cols-2 text-sm font-semibold"><span>{t('ux.serverDraft')} · r{latest.revision}</span><span>{t('ux.localDraft')} · r{task.revision}</span></div>
      {latest.draft.script===task.draft.script ? <p>{t('ux.same')}</p> : <ScriptDiff before={latest.draft.script} after={task.draft.script}/>}
      <SettingsDiff before={latest.draft} after={task.draft} catalog={data}/>
    </WorkbenchDrawer>}
    <div className="bd-studio" data-left={!task || (!focused && sizes.left)} data-right={!!task && !focused && settingsVisible}
      data-focused={focused} data-results={expanded} data-max={expanded && maximized}
      style={{'--tree':sizes.tree+'px','--settings':sizes.settings+'px','--output':outputHeight+'px'} as React.CSSProperties}>
      <div className="bd-narrow bd-row mb-3">
        {(['tasks','script','basic'] as const).map(id => <button className="bd-btn" disabled={!task && id==='basic'} aria-pressed={section===id} key={id}
          onClick={() => setSection(id)}>{t(`off.${id}`)}</button>)}
      </div>
      <aside className="bd-side bd-panel" data-active={section==='tasks'}>
        <TaskTree storageKey={storageKey} catalog={data} active={task?.id} open={open}
          create={parent => open(newTask(actor,parent),true)} remove={remove}
          dirtyFolders={buffers.filter(b=>b.dirty).map(b=>b.task.draft.folderId)}
          copy={source => open({...newTask(actor),draft:{...source.draft,owner:actor,confirmed:false}},true)}/>
      </aside>
      <Divider side="left" set={tree => setSizes({...sizes,tree})}/>
      <section className="bd-panel overflow-hidden min-h-80" data-active={section==='script'}>
        {task && <div className="bd-strip">
        <div className="flex overflow-x-auto min-w-0 flex-1">
          {buffers.map(item => <div key={item.key} className={'flex shrink-0 items-center px-2 border-b-2 ' + (selected===item.key
            ? 'bg-white dark:bg-slate-900 border-sky-600' : 'border-transparent')}>
            <button aria-current={selected===item.key?'page':undefined} title={tabLabel(item)} className="text-xs font-semibold p-2.5 truncate max-w-52" onClick={() => select(item.key)}>
              {item.dirty && '● '}{item.task.draft.name || tabLabel(item)}</button>
            <button aria-label={`${t('common.close')} · ${tabLabel(item)}`} onClick={e => stop(e,item)}><X size={13}/></button>
          </div>)}
        </div>
        <div className="bd-layout">
          {([['left','off.tasks',PanelLeft],['right','off.basic',PanelRight],['output','ux.results',PanelBottom]] as const).map(([k,label,Icon])=>
            <button key={k} type="button" aria-label={t(label)} title={t(label)} aria-pressed={k==='output'?expanded:!focused && (k==='right'?settingsVisible:sizes[k])}
              onClick={()=>{setFocused(false);if(k==='output'){togglePanel(result && visiblePanel==='query'?'query':run && historyAllowed ? visiblePanel??'history':'preview');return;}
                if(k==='right'){reveal(undefined);setSizes(prev=>({...prev,right:focused || !settingsVisible}));return;}
                setSizes(prev=>({...prev,[k]:focused || !prev[k]}));}}><Icon size={15}/>{k==='right' && <span>{t(label)}</span>}</button>)}
          {task && <button type="button" title={t('ux.focus')} aria-label={t('ux.focus')} aria-pressed={focused}
            onClick={()=>setFocused(v=>!v)}>{focused?<Minimize size={15}/>:<Maximize size={15}/>}</button>}
        </div></div>}
        {task ? <>
          <div className="bd-actions bd-row p-2 border-b dark:border-slate-800">
            <button className="bd-engine" onClick={()=>{setFocused(false);setSection('basic');reveal(selected);
              requestAnimationFrame(()=>document.querySelector<HTMLSelectElement>('.bd-source')?.focus());}}>
              <strong>{task.draft.type.replace('_SQL','')}{source && ' · #'+source.id+' / '+source.database}</strong>
              {required && <span className="bd-muted">{scratchReady?runLabels.ready:invalidSource?t('off.select'):unavailable?t('ux.designOnly'):t('ux.probeAtRun')}</span>}
            </button>
            {editable && <button className="bd-btn primary" title="Ctrl+S" disabled={data.busy || !current?.dirty} onClick={save}>
              <Save size={14}/>{t('common.save')}</button>}
            {editable && act('features:ai:dialogue') && <ScriptAssistant key={selected} task={task} source={source}
              providersStatus={assistantProviders}
              readRange={()=>rangeReader.current ? rangeReader.current() : null}
              disabled={data.busy} onApply={(script,edit)=>{
                if(edit) return replaceSelection.current?.(task.draft.script,edit)??false;
                patch({script,confirmed:false});
              }}/>}
            {act('scheduler:task:testrun') && <button className="bd-btn" title={invalidSource?t('ux.noSource'):unavailable?t('ux.unmapped'):!persisted?t('off.saveFirst'):runLabels.savedTrial}
              disabled={!persisted || data.busy || unavailable} onClick={() => action(task,'testrun')}><Play size={14}/>{task.draft.type.endsWith('_SQL')?runLabels.whole:t('off.run')}</button>}
            {act('scheduler:lineage:view') && <button className="bd-btn" disabled={data.busy} onClick={() => inspect(task,'lineage')}>
              <GitBranch size={14}/>{t('off.lineage')}</button>}
            {act('scheduler:task:publish') && <button className="bd-btn" disabled={publishBlocked || needsLineage || !persisted || data.busy || unavailable}
              onClick={() => action(task,'publish')}><UploadCloud size={14}/>{t('off.publish')}</button>}
            {!!task.id && <button ref={popup} className="bd-btn bd-more" aria-label={t('common.more')} aria-expanded={more}
              onClick={()=>setMore(!more)}><Ellipsis size={16}/></button>}
            <div className="bd-secondary" data-expanded={more} onClick={()=>setMore(false)}>
            {!!task.id && <button className="bd-btn" disabled={data.busy} onClick={() => inspect(task,'versions')}>
              <History size={14}/>{t('off.versions')}</button>}
            {act('scheduler:task:schedule') && !!task.publishedNo && <button className="bd-btn" disabled={!persisted || data.busy}
              onClick={() => action(task,task.state === 'PAUSED' ? 'resume':'pause')}>{t(task.state==='PAUSED'?'off.resume':'off.pause')}</button>}
            </div>
          </div>
          <div className="bd-edit-note">
            {needsLineage && act('scheduler:task:publish') && <span role="status" data-testid="lineage-required">
              {canReview ? {
                'zh-TW':'發佈前請先識別血緣，核對上游任務後儲存草稿。',
                'zh-CN':'发布前请先识别血缘，核对上游任务后保存草稿。',
                en:'Analyze lineage, confirm upstream tasks and save the draft before publishing.',
                ja:'公開前にリネージを解析し、上流タスクを確認して下書きを保存してください。'
              }[locale] : {
                'zh-TW':'請由有權編輯及確認血緣的成員核對並儲存，再載入最新版發佈。',
                'zh-CN':'请由有权编辑及确认血缘的成员核对并保存，再加载最新版发布。',
                en:'Ask an authorized editor to confirm lineage and save. Load the latest revision before publishing.',
                ja:'権限のある編集者にリネージの確認と保存を依頼し、最新版を読み込んでから公開してください。'
              }[locale]}
            </span>}
            {(!persisted||unavailable) && (!needsLineage||unavailable) && (act('scheduler:task:testrun')||act('scheduler:task:publish')) && (
              unavailable&&!invalidSource?<button className="ops-link" data-testid="execution-help" onClick={()=>{
                setFocused(false);setSection('basic');reveal(selected);
                requestAnimationFrame(()=>{
                  const node=document.getElementById('source-handoff') as HTMLDetailsElement|null;
                  if(node){node.open=true;node.querySelector('summary')?.focus();node.scrollIntoView({block:'nearest'})}
                });
              }}>{t('ux.executionHelp')}</button>:<span className="bd-muted">{invalidSource?t('ux.noSource'):scratchReady?runLabels.cursor:offerRun && !noWorker && executionTarget(task,savedTask,source)?runLabels.unsaved:t('off.saveFirst')}</span>)}
            {current?.dirty && <span className="bd-muted">{!task.id && task.draft.type.endsWith('_SQL') && act('scheduler:lineage:view') && (!task.code.trim() || !task.draft.name.trim()) &&
              <button className="font-semibold underline mr-3 underline-offset-2" disabled={data.busy || !task.draft.script.trim()} onClick={()=>inspect(task,'lineage')}>{t('ux.nameFrom')}</button>}
            {current.checked && errors.script?<span className="bd-error" role="alert">{errors.script}</span>:null}</span>}
          </div>
          <ScriptEditor key={selected} replaceSelection={replaceSelection} returnToEditor={returnToEditor} cursorKey={selected} rangeReader={rangeReader} cursors={cursors.current} type={task.draft.type} value={task.draft.script} change={script => patch({script,confirmed:false})}
            actions={offerRun ?
              (hasSelection,getSql,runButton,statement)=><EditorRun task={task} saved={savedTask} runButton={runButton} statement={statement}
                source={source} selected={hasSelection} getSql={getSql} getRange={()=>rangeReader.current?.()} busy={data.busy} uncertain={uncertainRuns.current}
                blocked={noWorker} business={business} canQuery={canQuery&&!data.sourceError} adjustDate={adjustDate}
                sources={!data.sourceError && has('datasources:datasource:view') ? data.sources : []}
                copySource={act('scheduler:task:create')?destination=>{
                  const clone=copyLocal(task,actor,[...occupied,task.code],buffers.map(b=>b.task.draft.name),t('ux.copyLabel'));
                  open({...clone,draft:{...clone.draft,type:destination?.type??clone.draft.type,
                      datasourceId:destination?.id??null,edges:[],confirmed:false}},true);
                  requestAnimationFrame(()=>document.querySelector<HTMLSelectElement>('.bd-source')?.focus());
                }:undefined}
                onQueryStart={()=>setQuery(undefined)}
                onResult={rows=>{
                  setQuery({...rows,bufferKey:selected});setFitQuery(true);setSelectionExpired(false);setPanel('query');setFocused(false);maximize(false);
                  setSizes(prev=>({...prev,output:true}));
                }}
                onSubmitted={(id,sql,from,to)=>{
                  showRun(id,{sql,from,to});void data.refresh();
                }}/> : undefined}
            readOnly={!editable || data.busy} schema={schema} report={data.report}/>
          {expanded && !maximized && <div className="bd-split" role="separator" aria-orientation="horizontal" tabIndex={0}
            aria-label={t('ux.results')} aria-valuemin={105} aria-valuemax={450} aria-valuenow={outputHeight}
            onPointerDown={e=>{pointer.current=outputHeight+e.clientY;e.currentTarget.setPointerCapture(e.pointerId);}}
            onPointerMove={e=>{if(e.currentTarget.hasPointerCapture(e.pointerId))resize(pointer.current-e.clientY);}}
            onKeyDown={e=>{if(['ArrowUp','ArrowDown'].includes(e.key)){e.preventDefault();resize(outputHeight+(e.key==='ArrowUp'?20:-20));}}}/>}
          {!focused && <div className="bd-console" role="region" ref={consoleRoot} tabIndex={-1} aria-label={t('ux.results')}>
            <div className="bd-console-tabs">
              {result && <button aria-expanded={expanded && visiblePanel==='query'} onClick={()=>togglePanel('query')}>{queryLabels.rows} ({hasResultSet?result.response.rowCount:'—'}{result.response.truncated?'+' : ''})</button>}
              {!!runs.length && historyAllowed && <button aria-expanded={expanded && visiblePanel==='history'} onClick={()=>togglePanel('history')}>{t('off.history')} ({runs.length})</button>}
              <button aria-expanded={expanded && visiblePanel==='preview'} onClick={()=>togglePanel('preview')}>{t('off.preview')}</button>
              {runId>0 && !run && historyAllowed && <span role="status" className="bd-muted">#{runId} · {runLabels.pending}</span>}
              {!result && !runId && !runs.length && historyAllowed && <span className="bd-muted">{t('ux.noRuns')}</span>}
              {expanded && <button className="ml-auto" aria-label={t(maximized?'ux.restoreEditor':'ux.maxOutput')} title={t(maximized?'ux.restoreEditor':'ux.maxOutput')}
                onClick={()=>maximize(v=>!v)}>{maximized?<Minimize size={15}/>:<Maximize size={15}/>}</button>}
            </div>
          {expanded && <div className="bd-output">
          {visiblePanel==='query' && result && <div className="bd-query" data-testid="query-result">
            <div className="bd-query-head">
              <b>#{result.sourceId} / {result.database} · {result.taskId?'r'+result.revision:runLabels.scratch}</b>
              <span role="status">{hasResultSet?result.response.rowCount+' '+queryLabels.count:queryLabels.unknown} · {queryLabels.duration} {result.response.elapsedMs} ms</span>
              {result.response.truncated ? <strong role="status" data-testid="row-limit">{queryLabels.limit}</strong>
                : result.response.rowCount===200 && <strong role="status" data-testid="row-exact">{queryLabels.exact}</strong>}
              {marked && <strong data-testid="cell-marker">{queryLabels.shortValue}</strong>}
              <button type="button" className="ops-link" data-testid="return-query" onClick={backToEditor}>
                {result.original===task.draft.script && result.from!==undefined?words.selection:words.back}</button>
              <button type="button" aria-label={queryLabels.clear} title={queryLabels.clear} onClick={()=>{
                setQuery(undefined);setPanel(undefined);backToEditor();
              }}><X size={16}/></button>
            </div>
            <details className="bd-receipt">
              <summary>{words.sent}{result.business!==undefined?' · '+t('off.biz')+' '+new Date(result.business).toLocaleString(locale,{timeZone:result.zone,hourCycle:'h23'})+' '+result.zone:''}</summary>
              <pre>{result.sql}</pre>
            </details>
            {!hasResultSet && <p role="status" data-testid="no-row-count" className="text-sm">{queryLabels.noSet}</p>}
            {hasResultSet && !result.response.rows.length && <div className="bd-query-empty">
              <span role="status">{queryLabels.empty}</span>
              {result.business!==undefined && <button className="bd-btn" data-testid="adjust-date" type="button" disabled={data.busy}
                onClick={()=>setSelectionExpired(!adjustDate.current?.(result))}>{queryLabels.adjust}</button>}
              {selectionExpired && <p role="alert">{queryLabels.reselect}</p>}
            </div>}
            {hasResultSet && <div className="bd-query-grid" data-compact={result.response.columns.length<=4 && result.response.rowCount>=3 && result.response.rowCount<=4} tabIndex={0} role="region" aria-label={queryLabels.rows}>
              <table aria-label={queryLabels.rows}>
                <thead><tr>{result.response.columns.map(column=><th scope="col" key={column}>{column}</th>)}</tr></thead>
                <tbody>{result.response.rows.map((row,index)=><tr key={index}>{result.response.columns.map(column=>
                  <td key={column} data-label={column}><QueryValue value={row[column]} labels={queryLabels}/></td>)}</tr>)}</tbody>
              </table>
            </div>}
          </div>}
          {visiblePanel==='preview' &&
          <div className="bd-run-options bd-row p-2">
            <label className="bd-label flex-1">{t('off.biz')} · UTC<input type="datetime-local" value={business}
              onChange={e => setBusiness(e.target.value)}/></label>
            <button className="bd-btn self-end" disabled={data.busy || !business} onClick={() => inspect(task,'preview')}>{t('off.preview')}</button>
          </div>}
          {visiblePanel==='history' && historyAllowed && run && <div className="bd-results p-3 space-y-2">
            <div className="bd-run-head">
              <select aria-label={[words.history,createdLabel(run.createdAt),businessLabel].join(' · ')}
                value={run.id} onChange={e => setRunId(Number(e.target.value))}>
                {runs.map(r => <option key={r.id} value={r.id}>
                  #{r.id} · {r.state} · {createdLabel(r.createdAt)}</option>)}
              </select>
              <button type="button" data-testid="return-editor" className="ops-link" onClick={backToEditor}>
                {unchanged && receipt?.from!==undefined?words.selection:words.back}</button>
            </div>
            <div data-testid="trial-clock" className="flex flex-wrap gap-x-4 text-xs tabular-nums">
              <span>{createdLabel(run.createdAt)}</span>
              <span>{businessLabel}</span>
            </div>
            {timing && <p data-testid="run-timing" className="bd-muted" title={words.note}>{timing}</p>}
            {recallAllowed && trialRevision(run) && <SavedTrialReceipt key={run.id+':'+run.bizTime+':'+!!receipt}
              run={run} record={receipt?.saved} changed={!unchanged}/>}
            {receipt && !receipt.saved && <details key={'receipt-'+run.id} className="bd-receipt">
              <summary>{words.sent} · r{receipt.revision} · {receipt.target}</summary>
              {!unchanged && <p>{words.changed}</p>}
              <pre>{receipt.sql}</pre>
              <p className="bd-muted">{words.note}</p>
            </details>}
            {!act('scheduler:instance:log') && run.hiveInterrupted && <HiveCheck run={run}/>}
            {run.state==='SUCCESS' && !act('scheduler:instance:log') && <RunSummary run={run}/>}
            {run && act('scheduler:instance:log') && <RunLogs key={run.id} run={run} compact={!!receipt} locate={!current?.dirty && !run.versionNo && !run.slot?.startsWith('E') && (!receipt||unchanged)}/>}
          </div>}
          </div>}</div>}
        </> : <div className="grid place-items-center min-h-80 p-6">
          <div className="space-y-4 max-w-md">
            <h2 className="font-semibold text-lg">{t('off.studio')}</h2>
            <p className="bd-muted">{t('off.tasks')} · {data.tasks.length}　{t('off.published')} · {data.tasks.filter(x=>x.publishedNo).length}</p>
            <div className="bd-row">
              {find && <button className="bd-btn primary" onClick={find}>{t('off.search')} <kbd>Ctrl K</kbd></button>}
              {act('scheduler:task:create') && <button data-empty-create className="bd-btn" onClick={()=>open(newTask(actor),true)}>+ {t('off.new')}</button>}
            </div>
          </div>
        </div>}
      </section>
      <Divider side="right" set={settings => setSizes({...sizes,settings})}/>
      <aside className="bd-side bd-panel" data-active={section==='basic'}>
        {task ? <Properties alternative={duplicate?availableCode(task.code,used):undefined} errors={current?.checked?errors:duplicate?{code:errors.code}:{}} cycle={data.cycle.map(x => x.id)} key={selected} task={task} catalog={data} editable={editable && !data.busy}
          update={patch} code={code => change({...task,code})}/> : null}
      </aside>
    </div>
    {task && review?.key === selected && (review.kind === 'lineage'
      ? <LineageReview suggestions={editable?targetNames(task,review.result,occupied):[]}
        adopt={(code,name)=>{change({...task,code,draft:{...task.draft,name}});setSection('basic');setFocused(false);reveal(selected);dismiss();}}
        current={task} sources={data.sources} tasks={data.tasks} analysis={review.result} close={dismiss}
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
          <h3 className="bd-caption">{t('off.diff')}</h3>
          <div className="grid grid-cols-2 gap-2"><span className="bd-muted">v{history.versionNo} · {history.publisher}</span><span>{t('off.draft')} · {task.draft.name}</span></div>
          {history.snapshot.script===task.draft.script ? <p className="bd-muted">{t('ux.same')}</p> : <ScriptDiff before={history.snapshot.script} after={task.draft.script}/>}
          <SettingsDiff before={history.snapshot} after={task.draft} catalog={data}/>
          <details><summary>{t('common.details')}</summary><pre>{JSON.stringify({...history.snapshot,script:undefined},null,2)}</pre></details>
          {editable && <button className="bd-btn" onClick={() => {
            if (!current?.dirty || window.confirm(t('off.unsaved'))) {
              // A published version is immutable. Its prior review does not certify a different draft.
              if(JSON.stringify(task.draft)!==JSON.stringify(history.snapshot)){
                change({...task,draft:{...history.snapshot,confirmed:false}});
              }
              dismiss();
            }
          }}>{t('off.restore')}</button>}
        </> : t('off.empty')}
      </WorkbenchDrawer>)}
    <ConfirmDialog open={!!discard} title={t('ux.discardOne')}
      description={<><strong className="block break-all">{discard && tabLabel(discard)}</strong>{t('ux.discardHint')}</>}
      cancelLabel={t('ux.keepDraft')} confirmLabel={t('ux.discardDraft')}
      onCancel={()=>setDiscard(undefined)} onConfirm={()=>{
        setDiscard(undefined);
        if(discard) removeTab(discard);
      }}/>
    <ConfirmDialog open={!!confirm} title={confirm?.title ?? ''} description={confirm?.publish ?
      <PublishReview analysis={confirm.analysis} retryInfo={confirm.publishRetry} key={confirm.task.id+':'+confirm.task.revision} task={confirm.task} sources={data.sources} lineage={has('scheduler:lineage:view')}/> :
      confirm?.trial ?
      <><strong className="block break-all" data-testid="saved-scope">{runLabels.draft} r{confirm.task.revision} · {confirm.task.code}</strong>
        {confirm.retry && <p role="alert">{words.wholeUnknown}</p>}
        {trialChanged && <p role="alert">{runLabels.changed}</p>}
        {!trialChanged && <span className="block my-2 break-all">{confirm.task.draft.type} · #{confirm.task.draft.datasourceId} · {source?.name} / <b>{source?.database}</b></span>}
        <code className="block max-h-[35dvh] overflow-auto whitespace-pre-wrap break-all text-xs">{confirm.task.draft.script}</code>
        <span className="block mt-3">{runLabels.trial}</span>
        {confirm.wholeAck!==undefined && <label className="mt-3 flex min-h-11 items-center gap-2">
          <input type="checkbox" checked={confirm.wholeAck} onChange={e=>setConfirm({...confirm,wholeAck:e.target.checked})}/>
          {confirm.ignoreSelection?runLabels.ignoreSelection:runLabels.wholeCheck}
        </label>}</> :
      confirm ? confirm.task.code + ' · ' + confirm.task.draft.name +
      ' · ' + confirm.task.draft.type + ' · ' + confirm.task.draft.cron + ' · ' + confirm.task.draft.zone : ''}
      confirmLabel={confirm?.trial?runLabels.whole:t('common.confirm')} confirmDisabled={trialChanged || confirm?.wholeAck===false}
      cancelLabel={t('common.cancel')} busy={data.busy}
      onCancel={() => setConfirm(undefined)} onConfirm={() => {if (confirm && !trialChanged && confirm.wholeAck!==false) void data.execute(confirm.ok,true,confirm.trial,confirm.publish?confirm.task.id:undefined);setConfirm(undefined);}}/>
  </>;
}
