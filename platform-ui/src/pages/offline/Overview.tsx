import { useI18n } from '../../i18n/I18nContext';
import { failed, type Activity } from './model';

/** 僅統計已載入並在瀏覽器當日建立的正式週期。避免試跑及補算污染日常成功率。 */
export function Overview({runs,workers}:Activity) {
  const {t,formatDateTime} = useI18n();
  const today = new Date().setHours(0,0,0,0);
  const window = runs.filter(r => r.createdAt>=today && r.versionNo>0 && !r.batchId);
  const count = (state:string) => window.filter(r => r.state===state).length;
  const success = count('SUCCESS');
  const failures = window.filter(r => failed(r.state));
  const stats = {
    task:new Set(window.map(r => r.taskId)).size, success, failed:failures.length,
    running:count('RUNNING')+count('DISPATCHED'),waiting:count('WAITING_DEPENDENCY'),
    queued:count('QUEUED'), timeoutCount:count('TIMEOUT'),
    rate:success+failures.length ? Math.round(success*100/(success+failures.length))+'%' : '—',
  };
  const reason = new Map<string,number>();
  failures.forEach(r => {
    const key = r.reason || r.state;
    reason.set(key,(reason.get(key) ?? 0)+1);
  });
  const duration = window.filter(r => failed(r.state) || r.state==='SUCCESS').slice(0,32).reverse();
  const max = Math.max(1,...duration.map(r => r.updatedAt-r.createdAt));
  return <div className="space-y-3">
    <p className="bd-muted">{t('off.coverage')} · {Intl.DateTimeFormat().resolvedOptions().timeZone}</p>
    <div className="bd-panel grid grid-cols-2 sm:grid-cols-4 xl:grid-cols-8 gap-y-4 p-4">
      {(Object.keys(stats) as Array<keyof typeof stats>).map(key => <div key={key} className="pl-3 border-l border-slate-200 dark:border-slate-700">
        <div className="bd-muted">{t(`off.${key}`)}</div><div className="text-xl font-semibold tabular-nums">{stats[key]}</div>
      </div>)}
    </div>
    <div className="bd-grid">
      <section className="bd-panel p-4">
        <h3 className="bd-caption">{t('off.elapsed')} · s</h3>
        <div className="h-36 flex items-end gap-1 my-3 border-b dark:border-slate-800">
          {duration.map(run => <div className={'rounded-t flex-1 max-w-10 ' + (failed(run.state) ? 'bg-rose-500':'bg-sky-600')}
            title={formatDateTime(run.createdAt) + ' · ' + (run.updatedAt-run.createdAt)/1000 + 's'} key={run.id}
            style={{height:Math.max(2,(run.updatedAt-run.createdAt)*100/max)+'%'}}/>)}
          {!duration.length && <p className="m-auto bd-muted">{t('off.empty')}</p>}
        </div>
      </section>
      <section className="bd-panel p-4 space-y-2">
        <h3 className="bd-caption">{t('off.reason')}</h3>
        {!reason.size && <p className="bd-muted">{t('off.empty')}</p>}
        {[...reason].sort((a,b) => b[1]-a[1]).slice(0,10).map(([key,total]) =>
          <div className="bd-row" key={key}><span className="bd-badge fail">{total}</span><span className="flex-1 truncate" title={key}>{key}</span></div>)}
      </section>
    </div>
    <WorkerList workers={workers}/>
  </div>;
}

export function WorkerList({workers}:Pick<Activity,'workers'>) {
  const {t,formatDateTime} = useI18n();
  return <div className="bd-scroll"><table>
    <thead><tr><th>{t('off.workers')}</th><th>{t('off.heartbeat')}</th><th>{t('off.capacity')}</th></tr></thead>
    <tbody>{workers.map(worker => <tr key={worker.workerId}><td>{worker.workerId}</td>
      <td>{formatDateTime(worker.heartbeat)}</td><td>{worker.capacity}</td></tr>)}</tbody>
  </table>{!workers.length && <p className="p-4 bd-muted">{t('off.empty')}</p>}</div>;
}
