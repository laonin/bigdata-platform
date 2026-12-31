import {slotWait,waitingOffSchedule} from './slotWait';
import {useEffect,useState} from 'react';
import {useI18n} from '../../i18n/I18nContext';
import {workerEvidence,type Run,type Version} from './model';
import type {Workspace} from './useOffline';
import {WorkerList} from './WorkerList';

const copy={
 'zh-TW':{
  retries:'已重試',limit:'版本上限',unknown:'上限未核實',
  RETRY_WAIT:'等候自動重試。下次派發時間未提供，請勿另開補算。',
  QUEUED:'等候派發。請核對節點回報和並行上限。',WAITING_DEPENDENCY:'等候上游條件。請核對同一業務時刻的上游實例。',
  LOST:'執行結果未知。請先向值班人員核對遠端狀態及目標資料，再決定是否重跑。',
  CANCEL_REQUESTED:'正在等候停止確認，請勿重複提交。',ended:'此實例已結束。重跑會另建實例。',
  scope:'節點清單無法確認本次執行由哪個節點處理。',refresh:'更新實例與節點狀態',
  stale:'已載入的心跳均已超過 60 秒。請核對節點服務及系統時間，勿據此判定作業已停止。',
  uncertain:'沒有可核實的近期心跳，請檢查節點時鐘或回報。'
 },
 'zh-CN':{
  retries:'已重试',limit:'版本上限',unknown:'上限未核实',
  RETRY_WAIT:'等待自动重试。未提供下次派发时间，请勿另开补算。',
  QUEUED:'等待派发。请核对节点上报和并行上限。',WAITING_DEPENDENCY:'等待上游条件。请核对同一业务时间的上游实例。',
  LOST:'执行结果未知。请先与值班人员核对远端状态及目标数据，再决定是否重跑。',
  CANCEL_REQUESTED:'正在等待停止确认，请勿重复提交。',ended:'此实例已结束。重跑会另建实例。',
  scope:'节点列表无法确认本次执行由哪个节点处理。',refresh:'更新实例与节点状态',
  stale:'已加载的心跳均已超过 60 秒。请核对节点服务及系统时间，勿据此判定作业已停止。',
  uncertain:'没有可核实的近期心跳，请检查节点时钟或上报。'
 },
 en:{
  retries:'Retries used',limit:'Version limit',unknown:'Limit unverified',
  RETRY_WAIT:'Waiting for automatic retry. Next dispatch time unavailable. Do not start another backfill.',
  QUEUED:'Awaiting dispatch. Check worker reports and concurrency limits.',WAITING_DEPENDENCY:'Waiting on dependencies. Check upstream instances for this business time.',
  LOST:'Outcome unknown. Check the remote job and its writes with operations before considering a rerun.',
  CANCEL_REQUESTED:'Waiting for stop confirmation. Do not resubmit.',ended:'This instance ended. A rerun creates a new instance.',
  scope:'These reports do not identify the worker for this attempt.',refresh:'Refresh instance and worker status',
  stale:'All loaded heartbeats are over 60 seconds old. Check worker services and clocks. The job may still be running.',
  uncertain:'No verified recent heartbeat. Check worker clocks and reporting.'
 },
 ja:{
  retries:'再試行済み',limit:'この版の上限',unknown:'上限未確認',
  RETRY_WAIT:'自動再試行を待っています。次の送信時刻は不明です。補完処理を重ねて開始しないでください。',
  QUEUED:'送信待ちです。ノードの報告と同時実行上限を確認してください。',WAITING_DEPENDENCY:'依存先を待っています。同じ業務時刻の上流インスタンスを確認してください。',
  LOST:'結果は不明です。再実行の前に運用担当者とリモートの状態と書き込みを確認してください。',
  CANCEL_REQUESTED:'停止確認を待っています。再送しないでください。',ended:'このインスタンスは終了しました。再実行すると別のインスタンスが作成されます。',
  scope:'この一覧からは担当ノードを特定できません。',refresh:'実行とノードの状態を更新',
  stale:'表示中の全ハートビートが 60 秒を超えています。サービスと時計を確認してください。処理は続いている可能性があります。',
  uncertain:'最近のハートビートを確認できません。時計と報告状況を確認してください。'
 }
};

export function RunRecovery({run,version,data}:{run:Run;version?:Version;data:Workspace}){
 const {locale,t}=useI18n(),l=copy[locale];
 const [now,setNow]=useState(Date.now);
 const [expanded,toggle]=useState(false);
 const relevant=['RETRY_WAIT','QUEUED','WAITING_DEPENDENCY','RUNNING','DISPATCHED','CANCEL_REQUESTED','LOST','FAILED','TIMEOUT'].includes(run.state);
 useEffect(()=>{
   if(!relevant || data.workerState!=='ready' || !data.workers.length)return;
   const timer=window.setInterval(()=>setNow(Date.now()),1000);
   return ()=>window.clearInterval(timer);
 },[relevant,data.workerState,data.workers.length]);
 if(!relevant)return null;
 const n=run.attemptNo;
 const ceiling=version?.versionNo===run.versionNo?version.snapshot.maxRetries:undefined;
 const limit=ceiling!=null&&Number.isSafeInteger(ceiling)&&ceiling>=0?ceiling:undefined;
 const guide=waitingOffSchedule(run)?slotWait[locale].check:
   run.state==='FAILED'||run.state==='TIMEOUT'?l.ended:
   run.state==='DISPATCHED'||run.state==='RUNNING'?null:
   l[run.state as 'LOST'|'RETRY_WAIT'|'QUEUED'|'WAITING_DEPENDENCY'|'CANCEL_REQUESTED'];
 const report=workerEvidence(data,now);
 const summary=report==='stale'||report==='uncertain'?l[report]:report==='error'?t('ux.beatError'):
   report==='empty'?t('ux.beatEmpty'):report==='loading'?t('ux.beatRead'):'';
 return <section className="space-y-2 text-sm" data-testid="recovery" data-state={run.state} data-report={report}>
   {run.versionNo>0 && n>0 && <div className="font-medium">{l.retries} {n-1}{limit===undefined?' · '+l.unknown:' / '+limit+' · '+l.limit+' v'+run.versionNo}</div>}
   {guide && <p>{guide}</p>}
   {summary && <p className={report==='loading'?'bd-muted':'bd-error'} role="status">{summary}</p>}
   <details onToggle={e=>toggle(e.currentTarget.open)}>
     <summary data-testid="check-workers" className="cursor-pointer py-2">{t('off.workers')} · {t('off.heartbeat')}</summary>
     {expanded && <div className="space-y-2">
       <p className="bd-muted">{l.scope}</p>
       <button className="bd-btn" data-testid="refresh-reports" aria-disabled={data.loading||data.busy}
         onClick={()=>{if(!data.loading&&!data.busy)void data.refresh()}}>{l.refresh}</button>
       <WorkerList {...data} refreshLabel={l.refresh}/>
     </div>}
   </details>
 </section>;
}
