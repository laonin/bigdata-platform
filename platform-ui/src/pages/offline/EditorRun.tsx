import {useEffect, useRef, useState} from 'react';
import {Play} from 'lucide-react';
import {ApiError, isAbortError, request} from '../../api/client';
import {WorkbenchDrawer} from '../../components/WorkbenchDrawer';
import {useI18n} from '../../i18n/I18nContext';
import {executionTarget, operation, requestKey, runText} from './editorRunPolicy';
import type {EditorRangeReader} from './ScriptEditor';
import type {Task, Source} from './model';

interface Props {
  uncertain?:Map<string,string>;
  task:Task; saved?:Task; source?:Source; selected:boolean; getSql:()=>string|undefined;
  getRange?:EditorRangeReader;
  blocked:boolean; busy:boolean; onSubmitted:(id:number,sql:string,from?:number)=>void;
}
interface Review {
  fingerprint:string;
  sql:string; from?:number; selected:boolean; task:Task; target:string; requestId:string;
}

/** Execution always requires a review of the frozen statement and mapped destination. */
export function EditorRun({task,saved,source,selected,getSql,getRange,blocked,busy,onSubmitted,uncertain}:Props) {
  const local=useRef(new Map<string,string>());
  const pending=uncertain??local.current;
  const {locale,t}=useI18n();
  const l=runText[locale];
  const [review,setReview]=useState<Review>();
  const [ack,setAck]=useState(false);
  const [sending,setSending]=useState(false);
  const [error,setError]=useState('');
  const sendingRef=useRef(false);
  const alive=useRef(true);
  useEffect(()=>{alive.current=true;return ()=>{alive.current=false;};},[]);
  // Friendly names can change independently of a submitted write.
  const target=JSON.stringify([task.draft.datasourceId,source?.id,source?.type,source?.physicalClusterId,source?.database]);
  const available=executionTarget(task,saved,source);
  const stale=!available || review?.task!==task || review.target!==target;
  const op=operation(review?.sql??'');
  const write=op==='INSERT'||op==='UPDATE'||op==='DELETE';
  const problem=!available ? l.saved : blocked ? l.noWorker : '';
  const cannotRun=stale||!op||(write&&!ack)||blocked||busy||sending;
  function open() {
    const sql=getSql()??'';
    const fingerprint=JSON.stringify([task.id,task.revision,task.draft.type,target,sql]);
    const outstanding=pending.get(fingerprint);
    setError(outstanding?l.unknown:'');setAck(false);
    const range=getRange?.();
    const from=selected && range && range.text===sql ? range.from : undefined;
    setReview({sql,from,selected,task,target,fingerprint,requestId:outstanding??requestKey()});
  }
  function close() {
    if(!sendingRef.current)setReview(undefined);
  }
  async function submit() {
    if (!review||cannotRun||sendingRef.current) return;
    sendingRef.current=true;setSending(true);setError('');
    // Keep an unacknowledged submission in memory across drawer and editor remounts.
    pending.set(review.fingerprint,review.requestId);
    try {
      const id=await request<number>('/api/v1/offline-tasks/'+task.id+'/editor-runs',{
        method:'POST',body:JSON.stringify({revision:task.revision,engine:task.draft.type,
          datasourceId:task.draft.datasourceId,script:review.sql,requestId:review.requestId,confirmWrite:write&&ack})
      });
      if(!alive.current)return;
      if(!Number.isSafeInteger(id)||id<=0){setError(l.unknown);return;}
      if(pending.get(review.fingerprint)===review.requestId)pending.delete(review.fingerprint);
      setReview(undefined);
      onSubmitted(id,review.sql,review.from);
    } catch(e) {
      if(!alive.current || isAbortError(e))return;
      const code=e instanceof ApiError ? e.code : undefined;
      // Only an explicit client rejection settles this request. A gateway error
      // or timeout may arrive after the server committed the instance.
      if(!(e instanceof ApiError && e.status && e.status>=400 && e.status<500 && e.status!==408 &&
           code && code!=='HTTP_ERROR')){setError(l.unknown);return;}
      if(pending.get(review.fingerprint)===review.requestId)pending.delete(review.fingerprint);
      setError(code==='WRITE_FILTER_REQUIRED'?l.filter:code==='INVALID_EDITOR_SQL'?l.invalid+' '+l.scope:
        code==='STALE_REVISION'||code==='EDITOR_REQUEST_CONFLICT'?l.changed:
        [code,e.message].filter(Boolean).join(' '));
    } finally {
      sendingRef.current=false;
      if(alive.current)setSending(false);
    }
  }
  return <>
    <button type="button" className="bd-btn primary" disabled={busy} onClick={open} title={problem || l.scope} data-testid="editor-run">
      <Play size={14}/>{selected?l.part:l.full}
    </button>
    {review && <WorkbenchDrawer title={l.title} close={close}>
      <section className="space-y-3 text-sm" data-testid="editor-review">
        <p className="bd-muted">{l.target}</p>
        <strong className="block break-all">{task.code} · r{task.revision} · {task.draft.type}</strong>
        <p className="break-all">{source&&<>#{source.id} · {source.name} / <b>{source.database}</b></>}</p>
        <p>{l.dirty}</p>
        <div className="flex items-center justify-between"><b>{review.selected?l.part:l.full}</b><code>{op}</code></div>
        <pre className="max-h-[38dvh] overflow-auto whitespace-pre-wrap break-all rounded-md border border-slate-200 p-3 text-xs leading-5 dark:border-slate-700">{review.sql}</pre>
        <p className="bd-muted">{l.scope}</p>
        {write && !problem && !stale && <div className="space-y-2 rounded-md border border-amber-500/60 p-3">
          <strong>{l.write}</strong>
          <label className="flex min-h-10 items-center gap-2"><input type="checkbox" disabled={sending} checked={ack} onChange={e=>setAck(e.target.checked)}/>{l.ack}</label>
        </div>}
        {(problem||stale||!op||error) && <p className="bd-error break-words" role="alert">{problem || (stale?l.changed:!op?l.invalid:error)}</p>}
        <div className="flex flex-wrap justify-end gap-2">
          <button className="bd-btn" type="button" onClick={close} disabled={sending}>{t('common.cancel')}</button>
          <button className="bd-btn primary" type="button" onClick={()=>void submit()} disabled={cannotRun}>
            {sending?l.submitting:l.submit}
          </button>
        </div>
      </section>
    </WorkbenchDrawer>}
  </>;
}
