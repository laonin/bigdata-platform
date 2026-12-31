import {useEffect, useLayoutEffect, useMemo, useRef, useState} from 'react';
import {Play} from 'lucide-react';
import {ApiError, isAbortError, request} from '../../api/client';
import {WorkbenchDrawer} from '../../components/WorkbenchDrawer';
import {useI18n} from '../../i18n/I18nContext';
import {executionTarget, operation, requestKey, reviewLines, runText} from './editorRunPolicy';
import {previewCopy, type QueryResult} from './previewCopy';
import type {EditorRangeReader} from './ScriptEditor';
import {candidateKey,dorisCandidates,localDay,startOfDay} from './selectionReview';
import type {Task, Source} from './model';

interface Props {
  runButton?:React.RefObject<HTMLButtonElement>;
  statement?:()=>{from:number;to:number;text:string}|undefined;
  adjustDate?:{current:((result:QueryResult)=>boolean)|null};
  uncertain?:Map<string,string>;
  task:Task; saved?:Task; source?:Source; selected:boolean; getSql:()=>string|undefined;
  getRange?:EditorRangeReader; business?:string; canQuery?:boolean;
  onQueryStart?:()=>void; onResult?:(result:QueryResult)=>void; copySource?:(source?:Source)=>void; sources?:Source[];
  blocked:boolean; busy:boolean; onSubmitted:(id:number,sql:string,from?:number,to?:number)=>void;
}
interface Preview {targetDatabase?:string|null;script:string;write:boolean;otherDatabase?:string;limited:boolean;mysqlCast:boolean}
interface Review {
  original:string; from?:number; to?:number; selected:boolean; task:Task; target:string;
  business:string; candidates?:string; adjusting?:boolean; preview?:Preview; fingerprint:string; requestId:string;
}
interface ReconcileOutcome {
  status:'ACCEPTED'|'NOT_ACCEPTED'|'UNKNOWN';
  requestId:string;
  instanceId?:number|null;
  instanceState?:string|null;
}

export function EditorRun({task,saved,source,selected,getSql,getRange,blocked,busy,onSubmitted,uncertain,
  business,canQuery,runButton,statement,onQueryStart,onResult,copySource,sources=[],adjustDate}:Props) {
  const local=useRef(new Map<string,string>());
  const pending=uncertain??local.current;
  const {locale,t}=useI18n();
  const l=runText[locale], c=previewCopy[locale];
  const [review,setReview]=useState<Review>();
  const dayInput=useRef<HTMLInputElement>(null);
  const [chosen,setChosen]=useState('');
  const [ack,setAck]=useState(false);
  const [sending,setSending]=useState(false);
  const [loading,setLoading]=useState(false);
  const [reconciling,setReconciling]=useState(false);
  const [reconcileOutcome,setReconcileOutcome]=useState<ReconcileOutcome>();
  const [error,setError]=useState('');
  const [rejected,setRejected]=useState(false);
  const sendingRef=useRef(false), sequence=useRef(0),alive=useRef(true);
  useEffect(()=>{alive.current=true;return ()=>{alive.current=false;sequence.current++;};},[]);
  const target=JSON.stringify([task.draft.datasourceId,source?.id,source?.type,source?.physicalClusterId,source?.database,saved?.draft.zone]);
  const available=executionTarget(task,saved,source);
  const doris=task.draft.type==='DORIS_SQL';
  useEffect(()=>{setError('');setReconcileOutcome(undefined);},[target,task.draft.script,selected]);
  const edited=saved?.draft.script!==task.draft.script;
  const bound=useRef(target);
  bound.current=target;
  const queryBinding=JSON.stringify([task.id,task.revision,task.draft.type,canQuery,source?.availability,source?.cluster,target]);
  const activeQuery=useRef(queryBinding);
  activeQuery.current=queryBinding;
  function matches(r:Review){
    if(!available || r.task!==task || r.target!==target || r.selected!==selected || getSql()!==r.original)return false;
    if(!getRange)return true;
    const range=getRange();
    return selected ? !!range && range.from===r.from && range.to===r.to && range.text===r.original : range===undefined;
  }
  const candidateStamp=(list:Source[])=>JSON.stringify(list.map(candidateKey).sort());
  const candidates=copySource?dorisCandidates(sources,review?.preview?.targetDatabase):[];
  const catalogChanged=review?.candidates!==undefined && review.candidates!==candidateStamp(candidates);
  const stale=!!review && (!matches(review)||catalogChanged);
  const parameters=!!review?.original.includes('${');
  const zone=saved?.draft.zone??'';
  const day=parameters ? localDay(review!.business,zone) : '';
  const dayStart=useMemo(()=>day?startOfDay(day,zone):'',[day,zone]);
  const utcDay=review?.business.slice(0,10);
  const direct=task.draft.type==='DORIS_SQL' && operation(review?.original??'')==='SELECT';
  const sql=review?.preview?.script??review?.original??'';
  const op=operation(sql);
  const write=op==='INSERT'||op==='UPDATE'||op==='DELETE';
  const checked=review?.preview;
  const mismatch=!!(checked?.limited||checked?.mysqlCast);
  const choices=mismatch && !stale ? candidates : [];
  const destination=choices.length===1?choices[0]:choices.find(s=>candidateKey(s)===chosen);
  useLayoutEffect(()=>{
    if(!catalogChanged)return;
    setChosen('');setError(c.outdated);
    setReview(prev=>prev && {...prev,candidates:undefined,preview:undefined});
  },[catalogChanged,c.outdated]);
  const issue=!available ? l.saved+' '+c.source : stale ? c.outdated :
    direct ? (!canQuery || !source?.cluster || !onResult ? c.denied : '') : blocked ? l.noWorker : '';
  const activeReconcile=review && reconcileOutcome?.requestId===review.requestId ? reconcileOutcome : undefined;
  const hasUncertain=!direct && !!review && !stale && (pending.get(review.fingerprint)===review.requestId || activeReconcile!==undefined);
  const cannotRun=!!issue||!op||!checked||checked.limited||checked.mysqlCast||rejected||(write&&!ack)||busy||sending||loading||reconciling||activeReconcile?.status==='ACCEPTED';
  const keyFor=(text:string)=>JSON.stringify([task.id,task.revision,task.draft.type,target,text]);
  const path='/api/v1/offline-tasks/'+task.id;
  function input(r:Review){
    return {revision:task.revision,engine:task.draft.type,datasourceId:task.draft.datasourceId,
      context:{template:r.original,bizTime:Date.parse(r.business+'Z'),zone:saved?.draft.zone,
        database:source?.database,physicalClusterId:source?.physicalClusterId}};
  }
  function explain(code?:string){
    switch(code){
      case 'EDITOR_VARIABLE_INVALID':case 'EDITOR_PREVIEW_REQUIRED':case 'INVALID_EDITOR_CONTEXT':return c.parameter;
      case 'EDITOR_MYSQL_CAST':return c.cast;
      case 'EDITOR_DATABASE_LIMIT':return c.mismatch+' '+c.source;
      case 'EDITOR_READ_ONLY':case 'EDITOR_QUERY_SOURCE':case 'FORBIDDEN':return c.denied;
      case 'INVALID_SOURCE':case 'SOURCE_CONFLICT':case 'SOURCE_UNMAPPED':case 'SOURCE_NOT_VERIFIED':return c.source;
      case 'WRITE_FILTER_REQUIRED':return l.filter;
      case 'INVALID_EDITOR_SQL':case 'UNSUPPORTED_SQL':return l.invalid+' '+l.scope;
      case 'STALE_REVISION':case 'EDITOR_PREVIEW_CHANGED':case 'EDITOR_REQUEST_CONFLICT':return c.outdated;
      default:return c.failure;
    }
  }
  async function expand(r:Review){
    if(!matches(r)||!Number.isFinite(Date.parse(r.business+'Z')))return;
    const seq=++sequence.current;
    setLoading(true);setChosen('');setAck(false);setError('');setRejected(false);setReconcileOutcome(undefined);
    try{
      const result=await request<Preview>(path+'/editor-preview',{method:'POST',body:JSON.stringify(input(r))});
      if(!alive.current||seq!==sequence.current)return;
      if(typeof result?.script!=='string'||result.script.includes('${')||typeof result.write!=='boolean'||
         typeof result.limited!=='boolean'||typeof result.mysqlCast!=='boolean'||
         operation(result.script)!==operation(r.original)||result.write!==(operation(result.script)!=='SELECT')){
        setError(l.invalid);return;
      }
      const fingerprint=keyFor(result.script);
      const outstanding=pending.get(fingerprint);
      const snapshot=(result.limited||result.mysqlCast) && copySource
        ? candidateStamp(dorisCandidates(sources,result.targetDatabase)) : undefined;
      setReview({...r,candidates:snapshot,preview:result,fingerprint,requestId:outstanding??requestKey()});
      if(outstanding)setError(l.unknown);
    }catch(e){
      if(seq===sequence.current&&!isAbortError(e)){
        const reason=explain(e instanceof ApiError?e.code:undefined);
        setError(reason===c.failure?c.previewFailure:reason);
      }
    }finally{if(seq===sequence.current)setLoading(false);}
  }
  function open(previous?:QueryResult) {
    const original=getSql()??'',range=getRange?.();
    if(previous && (previous.business===undefined || previous.taskId!==task.id || previous.revision!==task.revision ||
      previous.sourceId!==source?.id || previous.physical!==source.physicalClusterId ||
      previous.database!==source.database || previous.original!==task.draft.script || !available || !canQuery ||
      previous.zone!==saved?.draft.zone || !original || previous.from!==range?.from || previous.to!==range?.to ||
      original!==(previous.from===undefined ? previous.original : previous.original.slice(previous.from,previous.to))))return false;
    const fingerprint=keyFor(original);
    const outstanding=pending.get(fingerprint);
    setError(outstanding?l.unknown:'');setAck(false);setRejected(false);setLoading(false);setReconcileOutcome(undefined);
    const plan:Review={original,from:range?.from,to:range?.to,selected,task,target,fingerprint,requestId:outstanding??requestKey(),
      business:previous?.business!==undefined?new Date(previous.business).toISOString().slice(0,16):
        business??new Date().toISOString().slice(0,16)};
    if(previous){
      setReview({...plan,adjusting:true});
      return true;
    }
    const query=task.draft.type==='DORIS_SQL'&&operation(original)==='SELECT';
    // Only request extra review here. The server decides from parsed tables, not from these hints.
    const checkTarget=task.draft.type==='MYSQL_SQL' &&
      (/\bAS\s+BIGINT\b/i.test(original)||Array.from(original.matchAll(/\b(?:FROM|JOIN|UPDATE|INTO)\s+`?([\w]+)`?\s*\./gi))
        .some(([,db])=>db.toLowerCase()!==source?.database.toLowerCase()));
    // A delimiter may be inside a literal. Let the server parse the whole input
    // before labelling it by its first verb or enabling confirmation.
    const checkStatements=/;\s*\S/.test(original);
    if(original.includes('${')||query||checkTarget||checkStatements){
      setReview(plan);
      if(available&&(!query||canQuery&&source?.cluster))void expand(plan);
    }else setReview({...plan,preview:{script:original,write:operation(original)!=='SELECT',limited:false,mysqlCast:false}});
  }
  // The results panel must always consult the live selection, never the last response's callback.
  useLayoutEffect(()=>{
    if(!adjustDate)return;
    adjustDate.current=result=>open(result)===true;
    return ()=>{adjustDate.current=null;};
  });
  function changeBusiness(value:string){
    if(!review)return;
    sequence.current++;setLoading(false);setAck(false);setRejected(false);setReconcileOutcome(undefined);
    setError(value?'':c.badDate);
    setReview({...review,business:value,candidates:undefined,preview:undefined});
  }
  function close() {
    if(!sendingRef.current && !reconciling){sequence.current++;setReconcileOutcome(undefined);setReview(undefined);}
  }
  function makeCopy(to?:Source) {
    if(!review||!copySource||sendingRef.current||busy||loading)return;
    if(available&&!matches(review)){setRejected(true);setError(c.outdated);return;}
    close();copySource(to);
  }
  async function queryRows(plan:Review,sql:string,parameters:boolean,scratch:boolean) {
    onQueryStart?.();
    const response=await request<QueryResult['response']>((scratch?'/api/v1/offline-tasks':path)+'/editor-query',{
      method:'POST',cache:'no-store',body:JSON.stringify(scratch?
      {datasourceId:source?.id,database:source?.database,physicalClusterId:source?.physicalClusterId,script:sql}:
      {...input(plan),script:sql})});
    if(!alive.current)return;
    if(bound.current!==plan.target || queryBinding!==activeQuery.current){setRejected(true);setError(c.outdated);return;}
    if(!source||response?.database!==source.database||!Array.isArray(response.columns)||
      !Array.isArray(response.rows)||response.rows.length>200||response.rowCount!==response.rows.length||
      (response.columns.length===0 && response.rowCount>0)||
      typeof response.truncated!=='boolean'||(response.truncated&&response.rowCount!==200)){
      setRejected(true);setError(c.failure);return;
    }
    setReview(undefined);
    onResult?.({response,sql,original:task.draft.script,taskId:task.id,revision:task.revision,
      sourceId:source.id,database:source.database,physical:source.physicalClusterId,from:plan.from,to:plan.to,
      business:parameters?input(plan).context.bizTime:undefined,zone:saved?.draft.zone??task.draft.zone});
  }
  // The fast path can only reach the read-only API. Never fall back to a scheduler run.
  async function run(){
    if(busy || sendingRef.current || loading)return;
    if(!doris){open();return;}
    const raw=getSql();
    if(!raw?.trim()){setError(l.invalid);return;}
    const range=selected?getRange?.():statement?.();
    if(range===null || (!selected&&statement&&!range) || (selected&&getRange&&range?.text!==raw)){
      setError(l.invalid);return;
    }
    const text=range?.text??raw;
    if(!/^\s*(SELECT|WITH)\b/i.test(text)){
      if(!selected && text.trim()!==raw.trim()){setError(l.invalid);return;}
      open();return;
    }
    if(!source || source.type!=='DORIS_SQL' || source.id!==task.draft.datasourceId){setError(l.choose);return;}
    if(source.availability!=='MAPPED' || !source.cluster){setError(l.mapping);return;}
    if(!canQuery || !onResult){setError(c.denied);return;}
    if(text.includes('${')){
      if(!task.id){setError(l.params);return;}
      open();return;
    }
    const scratch=task.id===0;
    if(!scratch && !available){setError(l.saved+' '+c.source);return;}
    const span=range && (selected || range.text!==raw) ? range : undefined;
    const plan:Review={original:text,selected,task,target,from:span?.from,to:span?.to,
      business:business??new Date().toISOString().slice(0,16),fingerprint:keyFor(text),requestId:requestKey()};
    sendingRef.current=true;setSending(true);setError('');setRejected(false);
    try{
      await queryRows(plan,text,false,scratch);
    }catch(e){
      if(alive.current&&!isAbortError(e))setError(explain(e instanceof ApiError?e.code:undefined));
    }finally{
      sendingRef.current=false;
      if(alive.current)setSending(false);
    }
  }
  async function reconcileSubmission() {
    if(!review||direct||sendingRef.current||reconciling||loading)return;
    if(!matches(review)){setRejected(true);setError(c.outdated);return;}
    setReconciling(true);
    try {
      const res=await request<{status:'ACCEPTED'|'NOT_ACCEPTED';taskId:number;requestId:string;instanceId:number|null;instanceState:string|null}>(
        path+'/editor-runs/reconcile?requestId='+encodeURIComponent(review.requestId),{cache:'no-store'});
      if(!alive.current)return;
      if(res?.status==='ACCEPTED' && typeof res.instanceId==='number' && Number.isSafeInteger(res.instanceId) && res.instanceId>0){
        if(pending.get(review.fingerprint)===review.requestId)pending.delete(review.fingerprint);
        setError('');
        setReconcileOutcome({status:'ACCEPTED',requestId:review.requestId,instanceId:res.instanceId,instanceState:res.instanceState});
        return;
      }
      if(res?.status==='NOT_ACCEPTED'){
        if(pending.get(review.fingerprint)===review.requestId)pending.delete(review.fingerprint);
        setError('');
        setReconcileOutcome({status:'NOT_ACCEPTED',requestId:review.requestId,instanceId:null,instanceState:null});
        return;
      }
      setReconcileOutcome({status:'UNKNOWN',requestId:review.requestId});
      setError(l.reconcileUnknown);
    } catch(e) {
      if(isAbortError(e)||!alive.current)return;
      setReconcileOutcome({status:'UNKNOWN',requestId:review.requestId});
      setError(l.reconcileUnknown);
    } finally {
      if(alive.current)setReconciling(false);
    }
  }
  async function submit() {
    if(!review||cannotRun||sendingRef.current)return;
    if(!matches(review)){setRejected(true);setError(c.outdated);return;}
    sendingRef.current=true;setSending(true);setError('');setReconcileOutcome(undefined);
    try {
      if(direct){
        await queryRows(review,sql,parameters,false);
        return;
      }
      pending.set(review.fingerprint,review.requestId);
      const id=await request<number>(path+'/editor-runs',{
        method:'POST',body:JSON.stringify({revision:task.revision,engine:task.draft.type,datasourceId:task.draft.datasourceId,
          script:sql,requestId:review.requestId,confirmWrite:write&&ack,...(parameters?{context:input(review).context}:{})})
      });
      if(!Number.isSafeInteger(id)||id<=0){if(alive.current)setError(l.unknown);return;}
      if(pending.get(review.fingerprint)===review.requestId)pending.delete(review.fingerprint);
      if(!alive.current)return;
      setReview(undefined);
      onSubmitted(id,sql,review.from,review.to);
    } catch(e) {
      if(isAbortError(e))return;
      const code=e instanceof ApiError ? e.code : undefined;
      if(!direct && !(e instanceof ApiError && e.status && e.status>=400 && e.status<500 && e.status!==408 &&
         code && code!=='HTTP_ERROR')){if(alive.current)setError(l.unknown);return;}
      if(!direct&&pending.get(review.fingerprint)===review.requestId)pending.delete(review.fingerprint);
      if(alive.current){setRejected(true);setError(explain(code));}
    } finally {
      sendingRef.current=false;
      if(alive.current)setSending(false);
    }
  }
  return <>
    <button ref={runButton} type="button" className="bd-btn primary" disabled={busy||sending||loading}
      onClick={()=>{void run();}} aria-keyshortcuts="Control+Enter Meta+Enter" title={'Ctrl+Enter · ⌘Enter · '+l.scope} data-testid="editor-run">
      <Play size={14}/>{sending&&!review?l.running:selected?l.part:doris&&/^\s*(?:SELECT|WITH)\b/i.test(task.draft.script)?l.quick:edited?l.edits:l.full}
      <kbd aria-hidden="true" className="hidden md:inline text-xs font-normal opacity-90">Ctrl+Enter</kbd>
    </button>
    {!review && error && <span role="alert" className="bd-error text-sm break-words" data-testid="query-error">{error}</span>}
    {review && <WorkbenchDrawer title={l.title} close={close} initialFocusRef={review.adjusting?dayInput:undefined}>
      <section className="bd-review text-sm" data-testid="editor-review">
        <div className="bd-review-content space-y-3">
          <div data-testid="editor-scope" className="space-y-1">
            <strong className="block">{review.selected?l.selection+' '+reviewLines(review.task.draft.script,review.from,review.to):l.all}</strong>
            <p className="break-all">{edited?l.modified:l.same}{available&&!stale && <> · {l.settings} r{task.revision}</>}</p>
            <p className="bd-muted break-all">{task.code} · {task.draft.type}</p>
            {!stale && <p className="break-all">{l.target}{source&&<> · #{source.id} · {source.name} / <b>{source.database}</b></>}</p>}
          </div>
          {parameters && <div className="space-y-1">
            <div className="bd-business">
              <label className="bd-label">{c.calendar} · {saved?.draft.zone}
                <input type="date" ref={dayInput} data-testid="task-day" disabled={sending||!saved?.draft.zone}
                  value={day}
                  onChange={e=>{if(e.target.value!==day)changeBusiness(startOfDay(e.target.value,zone));}}/>
              </label>
              <label className="bd-label">{c.when}
                <input type="datetime-local" data-testid="editor-business" disabled={sending} value={review.business}
                  onChange={e=>changeBusiness(e.target.value)}/>
              </label>
            </div>
            <div className="flex items-center flex-wrap gap-2">
              <button type="button" className="bd-btn" data-testid="day-start"
                disabled={sending||!dayStart||review.business===dayStart}
                onClick={()=>changeBusiness(dayStart)}>{c.dayStart}</button>
              <span className="bd-muted flex-1 min-w-40">{c.startDay}</span>
            </div>
            {day && <div data-testid="business-instant" role="status" className="break-words">
              {c.instant} · <b>{day} {new Date(input(review).context.bizTime).toLocaleTimeString(locale,{timeZone:zone,hourCycle:'h23'})}</b> · {zone}
              <div>UTC · {review.business.replace('T',' ')}
                {utcDay && utcDay!==day && <strong> · {utcDay<day?c.previousUtc:c.nextUtc}</strong>}
              </div>
            </div>}
            {!checked && !loading && !issue && <button className="bd-btn" type="button" data-testid="expand-sql"
              disabled={!Number.isFinite(Date.parse(review.business+'Z'))} onClick={()=>void expand(review)}>{c.expand}</button>}
            <details><summary className="cursor-pointer">{c.original}</summary><pre className="max-h-[32dvh] overflow-auto whitespace-pre-wrap break-all">{review.original}</pre></details>
            {saved && (task.draft.zone!==saved.draft.zone||JSON.stringify(task.draft.params)!==JSON.stringify(saved.draft.params))&&
              <p className="bd-muted">{c.settings}</p>}
          </div>}
          {checked && !stale && op && <code className="block">{op}</code>}
          {loading && <p role="status">{c.loading}</p>}
          {!stale&&checked?.otherDatabase && <p role={checked.limited?'alert':'note'} className={checked.limited?'bd-error':'bd-muted'}>
            {checked.limited?c.mismatch:c.cross} · <b>{checked.otherDatabase}</b></p>}
          {!stale&&checked?.mysqlCast && <p className="bd-error" role="alert">{c.cast}</p>}
          {!stale && checked && <pre aria-label={c.frozen} data-testid="expanded-sql"
            className="max-h-[32dvh] overflow-auto whitespace-pre-wrap break-all rounded-md border border-slate-200 p-3 text-xs leading-5 dark:border-slate-700">{sql}</pre>}
          {checked && !stale && <p className="bd-muted">{direct?c.read:l.dirty}</p>}
          {write && checked && !issue && !checked.limited && !checked.mysqlCast && !rejected && <div className="space-y-2 rounded-md border border-amber-500/60 p-3">
            <strong>{l.write}</strong>
            <label className="flex min-h-10 items-center gap-2"><input type="checkbox" disabled={sending} checked={ack} onChange={e=>setAck(e.target.checked)}/>{l.ack}</label>
          </div>}
          {activeReconcile && activeReconcile.status!=='UNKNOWN' && <p role="status" data-testid="editor-reconcile-status"
            data-reconcile-status={activeReconcile.status} className="rounded-md border border-sky-500/50 bg-sky-500/10 p-2 text-xs break-words">
            {activeReconcile.status==='ACCEPTED'
              ? `${l.reconcileAccepted} · #${activeReconcile.instanceId}${activeReconcile.instanceState?' · '+activeReconcile.instanceState:''}`
              : l.reconcileNotAccepted}
          </p>}
          {(issue||!op||error) && <p className="bd-error break-words" role="alert"
            data-testid={activeReconcile?.status==='UNKNOWN'?'editor-reconcile-status':undefined}
            data-reconcile-status={activeReconcile?.status==='UNKNOWN'?'UNKNOWN':undefined}>{issue || (!op?l.invalid:error)}</p>}
          {!issue && !checked && !error && !loading && <p role="status">{c.refresh}</p>}
          {mismatch && !stale && copySource && choices.length>0 && <div className="bd-doris-copy">
            {choices.length===1 ? <b>#{destination!.id} · {destination!.name} / {destination!.database} · {destination!.cluster}</b> :
              <label className="bd-label">{c.choose}
                <select data-testid="doris-choice" value={chosen} onChange={e=>setChosen(e.target.value)}>
                  <option value="">{c.choose}</option>
                  {choices.map(s=><option key={s.id} value={candidateKey(s)}>#{s.id} · {s.name} / {s.database} · {s.cluster}</option>)}
                </select>
              </label>}
            <p className="bd-muted">{c.unsaved}</p>
            <button type="button" data-testid="copy-doris" className="bd-btn primary" disabled={!destination||sending||busy||loading}
              onClick={()=>destination&&makeCopy(destination)}>{c.copyDoris}</button>
            <button type="button" className="bd-btn" data-testid="copy-source" disabled={sending||busy||loading}
              onClick={()=>makeCopy()}>{c.other}</button>
          </div>}
          {(mismatch||!available) && !choices.length && <div>
            {available && !stale && <p>{copySource && checked?.targetDatabase ? c.noDoris : c.source}</p>}
            {copySource && (!available||!stale) && <button className="bd-btn" disabled={sending||busy||loading} type="button"
              data-testid="copy-source" onClick={()=>makeCopy()}>{c.copy}</button>}
          </div>}
          <details><summary className="cursor-pointer">{c.rules}</summary><p>{l.scope}</p><p>{c.settings}</p></details>
        </div>
        <div className="bd-review-actions">
          <button className="bd-btn" type="button" onClick={close} disabled={sending||reconciling}>{issue||rejected||checked?.limited||checked?.mysqlCast?c.edit:t('common.cancel')}</button>
          {hasUncertain && activeReconcile?.status==='ACCEPTED' && activeReconcile.instanceId && <button className="bd-btn primary" type="button"
            data-testid="editor-reconcile-open" disabled={sending||reconciling}
            onClick={()=>{const id=activeReconcile.instanceId!;setReconcileOutcome(undefined);setReview(undefined);onSubmitted(id,sql,review.from,review.to);}}>
            {l.reconcileOpen} #{activeReconcile.instanceId}
          </button>}
          {hasUncertain && activeReconcile?.status!=='ACCEPTED' && <button className="bd-btn" type="button"
            data-testid="editor-reconcile" disabled={sending||reconciling||loading}
            onClick={()=>void reconcileSubmission()}>
            {reconciling?l.reconciling:l.reconcile}
          </button>}
          <button className="bd-btn primary" type="button" onClick={()=>void submit()} data-testid="confirm-sql" disabled={cannotRun}>
            {sending?l.submitting:direct?c.query:activeReconcile?.status==='NOT_ACCEPTED'?l.reconcileRetry:l.submit}
          </button>
        </div>
      </section>
    </WorkbenchDrawer>}
  </>;
}
