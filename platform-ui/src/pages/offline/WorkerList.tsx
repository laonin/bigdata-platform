import { useEffect, useMemo, useState } from 'react';
import { useI18n } from '../../i18n/I18nContext';
import { heartbeatStatus, type Activity } from './model';

const statusKeys = {
  recent:'ux.beatRecent', stale:'ux.beatStale', ahead:'ux.beatAhead', missing:'ux.beatMissing',
} as const;

export function WorkerList({workers,enabled,workerState='ready',runtimeState,refreshLabel}:Pick<Activity,'workers'|'enabled'|'workerState'|'runtimeState'> & {refreshLabel?:string}) {
  const {t,formatDateTime} = useI18n();
  const [now,setNow] = useState(Date.now);
  const visible = workerState==='ready' && workers.length>0;
  useEffect(()=>{
    if (!visible) return;
    setNow(Date.now());
    const tick = globalThis.setInterval(()=>setNow(Date.now()),1000);
    return ()=>globalThis.clearInterval(tick);
  },[visible]);
  const dates = useMemo(()=>new Map(workers.map(w=>[w.workerId,formatDateTime(w.heartbeat)])),[workers,formatDateTime]);
  const rows = workers.map(worker=>({...worker,signal:heartbeatStatus(worker.heartbeat,now)}));
  const counts = {recent:0,stale:0,ahead:0,missing:0};
  for (const row of rows) counts[row.signal]++;
  const action = refreshLabel??t('common.refresh');
  const runtime = runtimeState==='loading' ? 'ux.dispatchRead' :
    runtimeState==='error' || enabled===undefined ? 'ux.dispatchError' : enabled ? 'ux.dispatchOn' : 'ux.dispatchOff';

  return <section className="worker-activity" aria-label={t('off.workers')}>
    <div className="worker-heading">
      <h3>{t('off.workers')}</h3>
      <span role="status" data-runtime={runtimeState}>{t(runtime)}</span>
    </div>
    {workerState==='loading' ? <p role="status">{t('ux.beatRead')}</p>
      : workerState==='error' ? <div role="alert">
        <strong>{t('ux.beatError')}</strong>
        <p className="bd-muted">{t('ux.beatRetry',{action})}</p>
      </div> : !visible ? <div role="status">
        <strong>{t('ux.beatEmpty')}</strong>
        {enabled===false && <p className="bd-muted">{t('ux.dispatchHelp')}</p>}
        <p className="bd-muted">{t('ux.beatCheck',{action})}</p>
      </div> : <>
        <div className="worker-summary">
          <strong>{t('ux.beatCount',{count:rows.length})}</strong>
          {(Object.keys(counts) as Array<keyof typeof counts>).map(signal=>counts[signal]>0 &&
            <span key={signal} data-signal={signal}>{t(statusKeys[signal])} ({counts[signal]})</span>)}
        </div>
        {counts.stale>0 && <p className="bd-muted">{t('ux.beatCheck',{action})}</p>}
        {counts.ahead>0 && <p className="bd-muted">{t('ux.beatSync')}</p>}
        <details>
          <summary>{t('ux.beatLimits')}</summary>
          <p>{t('ux.beatHelp',{zone:Intl.DateTimeFormat().resolvedOptions().timeZone})}</p>
          <p>{t('ux.beatCapacity')}</p>
        </details>
        <div className="worker-grid worker-labels" aria-hidden>
          <span>{t('ux.beatId')}</span><span>{t('ux.beatStatus')}</span>
          <span>{t('off.heartbeat')}</span><span>{t('ux.maxConcurrent')}</span>
        </div>
        <ul>
          {rows.map(({workerId,heartbeat,capacity,signal})=>{
            const elapsed = now-heartbeat;
            // Keep the crossing second precise instead of showing "over 60 s · 60 s ago".
            const seconds = elapsed>60000 && elapsed<61000 ? elapsed/1000 : Math.floor(elapsed/1000);
            return <li key={workerId} className="worker-grid">
              <bdi>{workerId}</bdi>
              <span data-signal={signal}>{t(statusKeys[signal])}
                {signal!=='missing' && <span> · {elapsed<0
                  ? t('ux.beatSkew',{count:-elapsed/1000})
                  : t('ux.sinceBeat',{count:seconds})}</span>}
              </span>
              <span><span className="worker-field">{t('off.heartbeat')} </span>
                {signal==='missing' ? '—' : <time dateTime={new Date(heartbeat).toISOString()}>{dates.get(workerId)}</time>}</span>
              <span><span className="worker-field">{t('ux.maxConcurrent')} </span>
                {Number.isSafeInteger(capacity) && capacity>=0 ? t('ux.workerCount',{count:capacity}) : '—'}</span>
            </li>;
          })}
        </ul>
      </>}
  </section>;
}
