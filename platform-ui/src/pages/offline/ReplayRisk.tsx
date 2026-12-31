import { useI18n } from '../../i18n/I18nContext';
import type { Batch, Run } from './model';

const guidance={
  'zh-TW':{
    title:'Hive 計算資源尚未確認釋放',
    scope:'即使 HiveServer2 確認取消該操作，底層運算仍可能繼續。先前寫入可能已提交，不能假設已回滾。',
    verify:'按時間和嘗試次數查 HS2 紀錄，請值班人員確認執行緒或作業已停，再核對目標分區寫入。',
    repeat:'新實例可能與舊運算重疊。重跑會從頭執行，可能重複寫入。',
  },
  'zh-CN':{
    title:'Hive 计算资源尚未确认释放',
    scope:'即使 HiveServer2 确认取消该操作，底层计算仍可能继续。先前写入可能已提交，不能假设已回滚。',
    verify:'按时间和尝试次数查 HS2 记录，请值班人员确认线程或作业已停，再核对目标分区写入。',
    repeat:'新实例可能与旧计算重叠。重跑会从头执行，可能重复写入。',
  },
  en:{
    title:'Hive resources may still be in use',
    scope:'Computation can continue after HiveServer2 confirms cancellation. Earlier writes may have committed.',
    verify:'Check HS2 records by time and attempt. Verify thread or job exit with operations and check target partitions.',
    repeat:'A new run may overlap. Reruns start over and may duplicate writes.',
  },
  ja:{
    title:'Hive のリソース解放は未確認です',
    scope:'HiveServer2 が操作の取消を確認しても、計算は続く場合があります。先行の書き込みは確定済みの可能性があります。',
    verify:'時刻と試行番号で HS2 記録を照合し、運用担当者にスレッドやジョブの停止を確認の上、対象パーティションの書き込みを点検してください。',
    repeat:'新旧の処理が重なる場合があります。先頭から再実行すると重複書き込みの恐れがあります。',
  }
};

/** Use only the immutable execution snapshot identified by the server, never the current draft. */
export function HiveCheck({run,batch}:{run?:Run;batch?:Batch}){
  const {locale}=useI18n();
  const n=batch?.hiveInterruptions??0;
  if(batch ? !(n>0) : !run?.hiveInterrupted || !['TIMEOUT','KILLED','FAILED','LOST'].includes(run.state))return null;
  const text=guidance[locale];
  return <span role="note" className="block space-y-1 break-words bd-error" data-testid="hive-check">
    <strong className="block">{batch && n+' · '}{text.title}</strong>
    <span className="block">{text.scope}</span>
    <span className="block">{text.verify}</span>
  </span>;
}

/** 風險來自實例摘要或整批彙總，不需要讀取原始日誌。 */
export function ReplayRisk({run,batch}:{run?:Run;batch?:Batch}) {
  const {t,locale}=useI18n();
  const hive=batch ? (batch.hiveInterruptions??0)>0 : run?.hiveInterrupted;
  const partial=batch?.partial ?? Number(!!run?.reason?.startsWith('SQL_PARTIAL_EXECUTION:'));
  const uncertain=batch?.unconfirmed ?? Number(!!run?.reason?.endsWith('SQL_CANCEL_UNCONFIRMED'));
  return <><HiveCheck run={run} batch={batch}/><span role="note" className={'block '+(partial || uncertain?'bd-error':'bd-muted')}>
    {partial>0 && <strong className="block">{batch && partial+' · '}{t('ux.partialSql')}</strong>}
    {uncertain>0 && <strong className="block">{batch && uncertain+' · '}{t('ux.remoteUnknown')}</strong>}
    {hive ? guidance[locale].repeat : t('ux.replayCheck')}
  </span></>;
}
