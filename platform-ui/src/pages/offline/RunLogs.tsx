import {LostReport} from './LostReport';
import {HiveCheck} from './ReplayRisk';
import {RunSummary,recordedAffected} from './RunSummary';
import { useEffect, useRef, useState } from 'react';
import { usePermission } from '../../security/PermissionGate';
import { mayOpen } from '../../security/policy';
import { offlineApi } from '../../api/offline';
import { isAbortError } from '../../api/client';
import { useI18n } from '../../i18n/I18nContext';
import { runText } from './editorRunPolicy';
import {feedback} from './actionFeedback';
import { ended, failed, type Run, type Engine } from './model';

/** 畫面與一次嘗試綁定，重試時從序號零重新追趕。每輪只在上一輪結束後排程。 */
export function RunLogs({run,locate=false,engine,compact=false,hiveCheckAbove=false}:{run:Run;locate?:boolean;engine?:Engine;compact?:boolean;hiveCheckAbove?:boolean}) {
  const { t,locale } = useI18n();
  const { grants,has,act }=usePermission();
  // Only a verified run snapshot can identify the engine. The open draft is mutable.
  const browseDoris=engine==='DORIS_SQL' && mayOpen(grants,'explorer') &&
    has('tab:explorer:doris') && has('explorer:doris:view') && act('explorer:doris:sql');
  const [query,setQuery]=useState('');
  const search=useRef<HTMLInputElement>(null);
  const readTail=useRef<()=>void>();
  const attemptLabel=(n:number)=>n>0?t('ux.attemptLabel',{count:n}):'—';
  const [retry,setRetry]=useState(0);
  const [choice,setChoice] = useState<{run:number;attempt:number}>();
  // Zero in the selector means "follow the displayed attempt". In the API zero
  // resolves at request time and can advance before the parent refreshes.
  const attempt = choice?.run === run.id && choice.attempt < run.attemptNo ? choice.attempt : 0;
  const displayed = attempt || run.attemptNo;
  const scope = run.id + '/' + displayed;
  const [page,setPage] = useState<{scope:string;chunks:{seq:number;message:string}[];loading:boolean;error:string}>();
  const current = page?.scope===scope ? page : undefined;
  const chunks = current?.chunks ?? [];
  const loading = current?.loading ?? displayed>0;
  const error = current?.error ?? '';
  useEffect(() => {
    if (!Number.isSafeInteger(displayed) || displayed<=0) {
      setPage(undefined);
      return;
    }
    let stale = false;
    let cursor = 0;
    let timer:number|undefined;
    let reading=false,requested=false;
    const timers=window;
    setPage({scope,chunks:[],loading:true,error:''});
    async function poll() {
      if (stale) return;
      if(reading){requested=true;return;}
      reading=true;
      timers.clearTimeout(timer);
      try {
        const records = await offlineApi.logs(run.id,cursor,displayed);
        if (stale) return;
        const next = records.filter(x => x.seq > cursor);
        if (next.length) cursor = next[next.length-1].seq;
        setPage(prev => prev?.scope!==scope ? prev : {
          scope, chunks: next.length ? [...prev.chunks,...next].slice(-500) : prev.chunks,
          loading:false,error:'',
        });
        if ((!attempt && !ended(run.state)) || next.length) {
          timer = timers.setTimeout(poll,next.length ? 250 : 2000);
        }
      } catch (e) {
        if (!stale && !isAbortError(e)) {
          setPage(prev => prev?.scope!==scope ? prev : {...prev,loading:false,error:'read'});
        }
      } finally {
        reading=false;
        if(requested&&!stale){requested=false;void poll();}
      }
    }
    readTail.current=()=>void poll();
    void poll();
    return () => {
      readTail.current=undefined;
      stale=true;
      if (timer!==undefined) timers.clearTimeout(timer);
    };
  },[scope,run.id,displayed,run.state,attempt,retry]);
  const matches=chunks.filter(c=>c.message.toLowerCase().includes(query.toLowerCase()));
  const latest=!attempt||attempt===run.attemptNo;
  const reason=latest?run.reason:undefined;
  const hint=reason==='ISOLATION_LIMITS_UNVERIFIED'?'ux.limitError':
    reason==='HS2_CONNECTION_FAILED'?'ux.hsError':reason==='CLUSTER_IDENTITY_UNAVAILABLE'?'ux.idError':null;
  const partial=reason?.startsWith('SQL_PARTIAL_EXECUTION:');
  const uncertain=reason?.endsWith('SQL_CANCEL_UNCONFIRMED')||chunks.some(c=>c.message==='SQL_CANCEL_UNCONFIRMED');
  const cancelled=chunks.some(c=>c.message==='SQL_CANCEL_CONFIRMED');
  const changes=latest && recordedAffected(run)!==undefined;
  const line=locate && failed(run.state) && [reason,...chunks.map(c=>c.message)].join(' ').match(/\bline\s+(\d+)\b/i);
  return <div className="space-y-2">
    {line && <button className="bd-btn" onClick={()=>window.dispatchEvent(new CustomEvent('bdp-studio-line',{detail:line[1]}))}>
      {t('ux.line')} {line[1]}</button>}
    {!compact && <div className="bd-muted">#{run.id} · {run.versionNo?'v'+run.versionNo:run.slot?.startsWith('E')?runText[locale].snapshot:t('ux.trialSnapshot')} · {run.state} · {t('off.logsLimit')}</div>}
    {run.attemptNo>1 && <select value={attempt} aria-label={t('off.history')} onChange={e => setChoice({run:run.id,attempt:Number(e.target.value)})}>
      <option value={0}>{t('off.logs')} · {attemptLabel(run.attemptNo)}</option>
      {Array.from({length:run.attemptNo-1},(_,i) => <option key={i} value={i+1}>{attemptLabel(i+1)}</option>)}
    </select>}
    {latest && <RunSummary run={run}/>}
    {latest && displayed>0 && run.state==='LOST' && has('scheduler:instance:view') && act('scheduler:instance:log') &&
      <LostReport key={scope} id={run.id} attempt={displayed} readTail={()=>readTail.current?.()}/>}
    {changes && <p className="bd-muted">{browseDoris?'Doris SQL · '+t('ux.browseHint'):t('ux.queryTool')}</p>}
    {latest && !hiveCheckAbove && <HiveCheck run={run}/>}
    {partial && !hiveCheckAbove && <p className="bd-error">{t('ux.partialSql')}</p>}
    {uncertain ? <p role="alert" className="bd-error">{t('ux.sqlUnconfirmed')}</p>
      : cancelled && !run.hiveInterrupted && <p role="status" className="bd-muted">{t('ux.sqlInterrupted')}</p>}
    {hint && <p role="alert" className="bd-error">{t(hint)}</p>}
    {error && <p role="alert" className="bd-error">{feedback[locale].log} <button className="ops-link" onClick={()=>setRetry(x=>x+1)}>{feedback[locale].readLog}</button></p>}
    {(!compact || displayed>0) && <details open={!changes || undefined}>
      <summary className="cursor-pointer">{t('off.logs')} · {attemptLabel(attempt||run.attemptNo)} · {matches.length} / {chunks.length}</summary>
      {compact && <div className="bd-muted">{run.slot?.startsWith('E')?runText[locale].snapshot:t('ux.trialSnapshot')} · {t('off.logsLimit')}</div>}
      {changes && <code>{run.reason}</code>}
    {!locate && <input ref={search} type="search" placeholder={t('ux.logs')} aria-label={t('ux.logs')} value={query} onChange={e=>setQuery(e.target.value)}/>}
    {loading ? <p role="status">{t('common.loading')}</p> : matches.length ?
      <pre className="max-h-80 overflow-auto">{matches.map(c=>c.message).join('\n')}</pre> :
      !error && <p role="status">{t(query?'ux.noMatch':'off.empty')} {query&&<button className="ops-link" onClick={()=>{setQuery('');search.current?.focus()}}>{t('ux.clearFilter')}</button>}</p>}
    </details>}
  </div>;
}
