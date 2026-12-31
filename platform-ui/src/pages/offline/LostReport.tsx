import {useEffect,useRef,useState} from 'react';
import {ApiError} from '../../api/client';
import {offlineApi} from '../../api/offline';
import {useI18n} from '../../i18n/I18nContext';

const labels={
  'zh-TW':{
    check:'核對原派發',next:'續查尾端日誌',worker:'原節點回報',added:'補入日誌',
    explain:'只查原節點並補齊日誌，不會重派。控制面仍為 LOST。重跑前請核對目標表或分區，避免重複寫入。',
    more:'仍有日誌未讀。',failed:'未能核實回報。請檢查原節點與連線，再查一次。',
    missing:'原節點查無此派發，不能據此判定未執行。請核對目標資料。',stale:'嘗試或日誌已變動。請重新開啟實例並核對。',
  },
  'zh-CN':{
    check:'核对原派发',next:'继续查询尾部日志',worker:'原节点报告',added:'补入日志',
    explain:'只查询原节点并补齐日志，不会重新派发。控制面仍为 LOST。重跑前请核对目标表或分区，避免重复写入。',
    more:'仍有未读日志。',failed:'未能核实报告。请检查原节点与连接后重新查询。',
    missing:'原节点查无此派发，不能据此判定未执行。请核对目标数据。',stale:'尝试或日志已变动。请重新打开实例并核对。',
  },
  en:{
    check:'Check original dispatch',next:'Fetch next log page',worker:'Original worker reported',added:'Log lines added',
    explain:'Reads the original worker and fills log gaps without redispatch. The run stays LOST. Check target writes before rerunning to avoid duplicates.',
    more:'More logs available.',failed:'Report unverified. Check the original worker and connection before trying again.',
    missing:'Dispatch not found. It may still have run. Check the target data.',stale:'Attempt or logs changed. Reopen the run to verify.',
  },
  ja:{
    check:'元の送信を照合',next:'続きのログを取得',worker:'元のノードの報告',added:'追加したログ行数',
    explain:'元のノードに照会し、ログのみ補います。再送せず、実行状態は LOST のままです。重複書き込みを避けるため、再実行前に出力先を確認してください。',
    more:'続きのログがあります。',failed:'照合できません。元のノードと接続を確認してから再度照会してください。',
    missing:'送信記録が見つかりません。実行された可能性があるため出力先を確認してください。',stale:'試行またはログが変わりました。実行詳細を再度開いて確認してください。',
  }
};

type Observation=Awaited<ReturnType<typeof offlineApi.reconcile>>;
type Issue='stale'|'missing'|'failed';

/** A separate observation, never an update to the control plane's terminal state. */
export function LostReport({id,attempt,readTail}:{id:number;attempt:number;readTail:()=>void}){
  const {t,locale,formatDateTime}=useI18n();
  const copy=labels[locale];
  const inflight=useRef<AbortController>();
  const [pending,setPending]=useState(false);
  const [result,setResult]=useState<Observation|Issue>();
  useEffect(()=>()=>inflight.current?.abort(),[]);
  async function check(){
    if(inflight.current)return;
    const request=new AbortController();
    inflight.current=request;
    setPending(true);
    setResult(undefined);
    try{
      const observation=await offlineApi.reconcile(id,attempt,request.signal);
      if(request.signal.aborted)return;
      setResult(observation);
      readTail();
    }catch(error){
      if(request.signal.aborted)return;
      const code=error instanceof ApiError?error.code:undefined;
      setResult(code==='DISPATCH_NOT_FOUND'?'missing':code==='RECONCILE_STALE'?'stale':'failed');
    }finally{
      inflight.current=undefined;
      if(!request.signal.aborted)setPending(false);
    }
  }
  return <section className="space-y-1 text-sm break-words" data-testid="lost-check">
    <p>{copy.explain}</p>
    <button type="button" className="bd-btn" data-testid="check-lost" aria-disabled={pending}
      onClick={()=>void check()}>{pending?t('common.loading'):result && typeof result!=='string' && result.hasMore?copy.next:copy.check}</button>
    {typeof result==='string'?<p role="alert" className="bd-error" data-testid="lost-report">{copy[result]}</p>:
      result && <p role="status" data-testid="lost-report">
        {copy.worker} · {result.status} · {formatDateTime(result.checkedAt)}<br/>
        {copy.added} {result.added} {result.hasMore && copy.more}
      </p>}
  </section>;
}
