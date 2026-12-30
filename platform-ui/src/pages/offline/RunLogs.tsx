import { useEffect, useRef, useState } from 'react';
import { usePermission } from '../../security/PermissionGate';
import { mayOpen } from '../../security/policy';
import { offlineApi } from '../../api/offline';
import { isAbortError } from '../../api/client';
import { useI18n } from '../../i18n/I18nContext';
import { ended, errorText, failed, type Run, type Engine } from './model';

/** 畫面與一次嘗試綁定，重試時從序號零重新追趕。每輪只在上一輪結束後排程。 */
export function RunLogs({run,locate=false,engine}:{run:Run;locate?:boolean;engine?:Engine}) {
  const { t } = useI18n();
  const { grants,has,act }=usePermission();
  // Only a verified run snapshot can identify the engine. The open draft is mutable.
  const browseDoris=engine==='DORIS_SQL' && mayOpen(grants,'explorer') &&
    has('tab:explorer:doris') && has('explorer:doris:view') && act('explorer:doris:sql');
  const [query,setQuery]=useState('');
  const search=useRef<HTMLInputElement>(null);
  const attemptLabel=(n:number)=>n>0?t('ux.attemptLabel',{count:n}):'—';
  const [retry,setRetry]=useState(0);
  const [loading,setLoading]=useState(true);
  const [choice,setChoice] = useState<{run:number;attempt:number}>();
  const attempt = choice?.run === run.id ? choice.attempt : 0;
  const [chunks,setChunks] = useState<{seq:number;message:string}[]>([]);
  const [error,setError] = useState('');
  useEffect(() => {
    let stale = false;
    let cursor = 0;
    let timer:number;
    setChunks([]);
    setLoading(true);
    setError('');
    async function poll() {
      try {
        const records = await offlineApi.logs(run.id,cursor,attempt);
        if (stale) return;
        setLoading(false);
        setError('');
        const page = records.filter(x => x.seq > cursor);
        if (page.length) {
          cursor = page[page.length-1].seq;
          setChunks(prev => [...prev,...page].slice(-500));
        }
        if ((!attempt && !ended(run.state)) || page.length) timer = window.setTimeout(poll,page.length ? 250 : 2000);
      } catch (e) {
        if (!stale && !isAbortError(e)) {setLoading(false);setError(errorText(e));}
      }
    }
    void poll();
    return () => { stale=true;window.clearTimeout(timer); };
  },[run.id,run.attemptNo,run.state,attempt,retry]);
  const matches=chunks.filter(c=>c.message.toLowerCase().includes(query.toLowerCase()));
  const latest=!attempt||attempt===run.attemptNo;
  const reason=latest?run.reason:undefined;
  const hint=reason==='ISOLATION_LIMITS_UNVERIFIED'?'ux.limitError':
    reason==='HS2_CONNECTION_FAILED'?'ux.hsError':reason==='CLUSTER_IDENTITY_UNAVAILABLE'?'ux.idError':null;
  const partial=reason?.startsWith('SQL_PARTIAL_EXECUTION:');
  const uncertain=reason?.endsWith('SQL_CANCEL_UNCONFIRMED')||chunks.some(c=>c.message==='SQL_CANCEL_UNCONFIRMED');
  const cancelled=chunks.some(c=>c.message==='SQL_CANCEL_CONFIRMED');
  const changes=latest && run.state==='SUCCESS' && run.reason?.match(/^affectedRows=(\d+)$/);
  const line=locate && failed(run.state) && [reason,...chunks.map(c=>c.message)].join(' ').match(/\bline\s+(\d+)\b/i);
  return <div className="space-y-2">
    {line && <button className="bd-btn" onClick={()=>window.dispatchEvent(new CustomEvent('bdp-studio-line',{detail:line[1]}))}>
      {t('ux.line')} {line[1]}</button>}
    <div className="bd-muted">#{run.id} · {run.versionNo?'v'+run.versionNo:t('ux.trialSnapshot')} · {run.state} · {t('off.logsLimit')}</div>
    {run.attemptNo>1 && <select value={attempt} aria-label={t('off.history')} onChange={e => setChoice({run:run.id,attempt:Number(e.target.value)})}>
      <option value={0}>{t('off.logs')} · {attemptLabel(run.attemptNo)}</option>
      {Array.from({length:run.attemptNo-1},(_,i) => <option key={i} value={i+1}>{attemptLabel(i+1)}</option>)}
    </select>}
    {changes && <p>{t('ux.affected',{count:changes[1]})} · {t('ux.noResultSet')}</p>}
    {changes && <p className="bd-muted">{browseDoris?'Doris SQL · '+t('ux.browseHint'):t('ux.queryTool')}</p>}
    {partial && <p className="bd-error">{t('ux.partialSql')}</p>}
    {uncertain ? <p role="alert" className="bd-error">{t('ux.sqlUnconfirmed')}</p>
      : cancelled && <p role="status" className="bd-muted">{t('ux.sqlInterrupted')}</p>}
    {hint && <p role="alert" className="bd-error">{t(hint)}</p>}
    {!changes && reason && <p className={failed(run.state) ? 'bd-error' : 'bd-muted'}>{reason}</p>}
    {error && <p role="alert" className="bd-error">{error} <button className="ops-link" onClick={()=>setRetry(x=>x+1)}>{t('common.retry')}</button></p>}
    <details open={!changes || undefined}>
      <summary className="cursor-pointer">{t('off.logs')} · {attemptLabel(attempt||run.attemptNo)} · {matches.length} / {chunks.length}</summary>
      {changes && <code>{run.reason}</code>}
    {!locate && <input ref={search} type="search" placeholder={t('ux.logs')} aria-label={t('ux.logs')} value={query} onChange={e=>setQuery(e.target.value)}/>}
    {loading ? <p role="status">{t('common.loading')}</p> : matches.length ?
      <pre className="max-h-80 overflow-auto">{matches.map(c=>c.message).join('\n')}</pre> :
      !error && <p role="status">{t(query?'ux.noMatch':'off.empty')} {query&&<button className="ops-link" onClick={()=>{setQuery('');search.current?.focus()}}>{t('ux.clearFilter')}</button>}</p>}
    </details>
  </div>;
}
