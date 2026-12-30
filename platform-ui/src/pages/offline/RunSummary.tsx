import { useI18n } from '../../i18n/I18nContext';
import { type Run, failed } from './model';

const phases = {
  WAITING_DEPENDENCY:'ux.awaitInputs', RETRY_WAIT:'ux.awaitRetry', QUEUED:'off.queued',
  DISPATCHED:'ux.sentWorker', RUNNING:'off.running', CANCEL_REQUESTED:'ux.awaitCancel'
} as const;

const rowsCopy={
  'zh-TW':{unknown:'查詢列數未知',absent:'未提供列數',counter:'紀錄值',zero:'0 也可能是未提供計數時的預設值，不能據此判定沒有產出。',check:'請依此實例的業務時間與版本，核對目標表或分區。'},
  'zh-CN':{unknown:'查询行数未知',absent:'未提供行数',counter:'记录值',zero:'0 也可能是未提供计数时的默认值，不能据此判断没有产出。',check:'请根据此实例的业务时间和版本核对目标表或分区。'},
  en:{unknown:'Query row count unknown',absent:'Row counts unavailable',counter:'Recorded',zero:'A missing counter can default to zero. Output may still exist.',check:'Check the target table or partition for the business time and version of this run.'},
  ja:{unknown:'検索件数は不明',absent:'件数の報告なし',counter:'記録値',zero:'件数が未報告の場合も 0 になるため、出力が空とは限りません。',check:'この実行の業務時刻とバージョンに合わせて出力先のテーブルやパーティションを確認してください。'}
};

// Preserve the decimal text of the ledger's long counter, never a query cardinality.
export function recordedAffected(run:Run){
  if(run.state!=='SUCCESS'||typeof run.reason!=='string')return;
  const count=/^affectedRows=(0|[1-9][0-9]{0,18})$/.exec(run.reason)?.[1];
  if(count && (count.length<19 || count<='9223372036854775807'))return count;
}

export function RunSummary({run,compact=false}:{run:Run;compact?:boolean}) {
  const {t,locale}=useI18n();
  if(run.state==='SUCCESS'){
    const count=recordedAffected(run),copy=rowsCopy[locale];
    const kind=count===undefined?'absent':count==='0'?'zero':'positive';
    return <div className="break-words" data-affected={kind}>
      <strong className="font-medium">{count===undefined?copy.absent:copy.counter+' · '+t('ux.affected',{count})}</strong>
      {count!==undefined && <span className="block bd-muted">{copy.unknown}</span>}
      {!compact && <p className="mt-1 text-sm">
        {kind==='zero' && <strong className="block font-medium">{copy.zero}</strong>}
        {t('ux.noResultSet')} {copy.check}
      </p>}
    </div>;
  }
  const phase=phases[run.state as keyof typeof phases];
  const detail=run.reason;
  return <div className={failed(run.state)?'bd-error':undefined}>
    {phase && t(phase)}
    {phase && detail && ' · '}
    {compact && detail && detail.length>36
      ? <details className="max-w-56 whitespace-normal break-all"><summary className="cursor-pointer">{detail.slice(0,28)}…</summary>{detail}</details>
      : detail || (!phase && '—')}
  </div>;
}
