import {useState,useEffect} from 'react';
import { useI18n } from '../../i18n/I18nContext';
import { failed, type Run, type Activity } from './model';

/** 僅統計已載入並在瀏覽器當日建立的正式週期。避免試跑及補算污染日常成功率。 */
export function Overview({runs,workers,enabled,drill,open,showRuns}:Activity & {showRuns?:()=>void;drill:(label:string,runs:Run[])=>void;open:(run:Run)=>void}) {
  const {t,formatDateTime} = useI18n();
  const today = new Date().setHours(0,0,0,0);
  const tomorrow=new Date(today);tomorrow.setDate(tomorrow.getDate()+1);
  const window = runs.filter(r => r.createdAt>=today && r.createdAt<tomorrow.getTime() && r.versionNo>0 && !r.batchId);
  const count = (state:string) => window.filter(r => r.state===state).length;
  const success = count('SUCCESS');
  const failures = window.filter(r => failed(r.state));
  const stats = {
    task:new Set(window.map(r => r.taskId)).size, success, failed:failures.length,
    running:count('RUNNING')+count('DISPATCHED'),waiting:count('WAITING_DEPENDENCY'),
    queued:count('QUEUED'), timeoutCount:count('TIMEOUT'),
    rate:success+failures.length ? Math.round(success*100/(success+failures.length))+'%' : '—',
  };
  const groups = {task:window,success:window.filter(r=>r.state==='SUCCESS'),failed:failures,
    running:window.filter(r=>['RUNNING','DISPATCHED'].includes(r.state)),waiting:window.filter(r=>r.state==='WAITING_DEPENDENCY'),
    queued:window.filter(r=>r.state==='QUEUED'),timeoutCount:window.filter(r=>r.state==='TIMEOUT'),
    rate:window.filter(r=>r.state==='SUCCESS'||failed(r.state))};
  const label=(key:keyof typeof stats)=>key==='task'?t('ux.distinct'):t(`off.${key}`);
  const reason = new Map<string,number>();
  failures.forEach(r => {
    const key = r.reason || r.state;
    reason.set(key,(reason.get(key) ?? 0)+1);
  });
  const duration = window.filter(r => failed(r.state) || r.state==='SUCCESS').slice(0,32).reverse();
  const max = Math.max(1,...duration.map(r => r.updatedAt-r.createdAt));
  return <div className="space-y-3">
    <p className="bd-muted">{t('off.coverage')} · {t('ux.formal')} {window.length} · {Intl.DateTimeFormat().resolvedOptions().timeZone}</p>
    <div className="bd-panel grid grid-cols-2 sm:grid-cols-4 xl:grid-cols-8 gap-y-4 p-4">
      {(Object.keys(stats) as Array<keyof typeof stats>).map(key => <button key={key} disabled={!groups[key].length} onClick={()=>drill(label(key),groups[key])} className="text-left enabled:hover:underline pl-3 border-l border-slate-200 dark:border-slate-700">
        <div className="bd-muted">{label(key)}</div><div className="text-xl font-semibold tabular-nums">{stats[key]}</div>
      </button>)}
    </div>
    {!window.length ? <div className="ops-empty">
      <p>{t('ux.noCycles')}</p>
      {showRuns && <button className="ops-link" onClick={showRuns}>{t('off.instances')} ({runs.length})</button>}
    </div> : <div className="bd-grid">
      <section className="bd-panel p-4">
        <h3 className="bd-caption">{t('off.elapsed')} · s</h3>
        <div className="flex gap-2 mt-3">
          {!!duration.length && <div className="bd-muted flex flex-col justify-between tabular-nums text-right">
            <span>{+(max/1000).toFixed(3)}</span><span>{+(max/2000).toFixed(3)}</span><span>0</span></div>}
          <div className="h-36 flex-1 flex justify-between items-end gap-1 border-y border-slate-400/40">
          {duration.map(run => <button onClick={()=>open(run)} aria-label={'#'+run.id+' '+run.state+' '+(run.updatedAt-run.createdAt)/1000+'s'} className={'rounded-t flex-1 max-w-12 hover:opacity-70 ' + (failed(run.state) ? 'bg-rose-500':'bg-sky-600')}
            title={'#'+run.id+' · '+run.state+' · '+formatDateTime(run.createdAt) + ' · ' + (run.updatedAt-run.createdAt)/1000 + 's'} key={run.id}
            style={{height:Math.max(2,(run.updatedAt-run.createdAt)*100/max)+'%'}}/>)}
          {!duration.length && <p className="m-auto bd-muted">{t('off.empty')}</p>}
          </div>
        </div>
        {!!duration.length && <div className="flex flex-wrap justify-between bd-muted">
          <span>{formatDateTime(duration[0].createdAt)}</span>
          {duration.length>1 && <span>{formatDateTime(duration[duration.length-1].createdAt)}</span>}</div>}
      </section>
      <section className="bd-panel p-4 space-y-2">
        <h3 className="bd-caption">{t('off.reason')}</h3>
        {!reason.size && <p className="bd-muted">{t('ux.noFailedRuns')}</p>}
        {[...reason].sort((a,b) => b[1]-a[1]).slice(0,10).map(([key,total]) =>
          <button className="bd-row w-full text-left hover:underline" key={key} onClick={()=>drill(key,failures.filter(r=>(r.reason||r.state)===key))}><span className="bd-badge fail">{total}</span><span className="flex-1 truncate" title={key}>{key}</span></button>)}
      </section>
    </div>}
    <WorkerList workers={workers} enabled={enabled}/>
  </div>;
}

export function WorkerList({workers,enabled}:Pick<Activity,'workers'|'enabled'>) {
  const {t,formatDateTime} = useI18n();
  const [now,setNow]=useState(Date.now);
  useEffect(()=>{
    if(!workers.length)return;
    const tick=globalThis.setInterval(()=>setNow(Date.now()),1000);
    return ()=>globalThis.clearInterval(tick);
  },[workers.length]);
  return <div className="bd-scroll worker-activity">
    {enabled!==false && !!workers.length && <p className="p-3 bd-muted">{t('ux.capacityHint')}</p>}
    {enabled===false ? <p className="p-3 bd-muted">{t('ux.offWorker')}</p>
      : !!workers.length && workers.every(w=>now-w.heartbeat>60000) && <p className="p-3 bd-error">{t('ux.noWorker')}</p>}
    <table>
    <thead><tr><th>{t('off.workers')}</th><th>{t('off.heartbeat')}</th><th>{t('ux.maxConcurrent')}</th></tr></thead>
    <tbody>{workers.map(worker => <tr key={worker.workerId}><td>{worker.workerId}</td>
      <td><time>{formatDateTime(worker.heartbeat)}</time><br/>{worker.heartbeat>now+5000?t('ux.clockAhead'):t('ux.sinceBeat',{count:Math.max(0,Math.floor((now-worker.heartbeat)/1000))})}</td><td>{t('ux.workerCount',{count:worker.capacity})}</td></tr>)}</tbody>
  </table>{enabled!==false && !workers.length && <p className="p-4 bd-muted">{t('ux.workerEmpty')}</p>}</div>;
}
