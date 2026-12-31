import {quality,qualityLabel} from './quality';
import {slotWait,waitingOffSchedule} from './slotWait';
import { useI18n } from '../../i18n/I18nContext';
import { type Run, failed } from './model';

const phases = {
  WAITING_DEPENDENCY:'ux.awaitInputs', RETRY_WAIT:'ux.awaitRetry', QUEUED:'off.queued',
  DISPATCHED:'ux.sentWorker', RUNNING:'off.running', CANCEL_REQUESTED:'ux.awaitCancel'
} as const;

const rowsCopy={
  'zh-TW':{unknown:'執行成功，紀錄未含結果集。查詢列數未知。',absent:'未提供列數',counter:'紀錄值',zero:'0 也可能是未提供計數時的預設值，不能據此判定沒有產出。',check:'請依此實例的業務時間與版本，核對目標表或分區。'},
  'zh-CN':{unknown:'执行成功，记录未含结果集。查询行数未知。',absent:'未提供行数',counter:'记录值',zero:'0 也可能是未提供计数时的默认值，不能据此判断没有产出。',check:'请根据此实例的业务时间和版本核对目标表或分区。'},
  en:{unknown:'Succeeded. No result set in this record. Query row count unknown.',absent:'Row counts unavailable',counter:'Recorded',zero:'A missing counter can default to zero. Output may still exist.',check:'Check the target table or partition for the business time and version of this run.'},
  ja:{unknown:'実行成功。履歴には結果セットがなく、検索件数は不明です。',absent:'件数の報告なし',counter:'記録値',zero:'件数が未報告の場合も 0 になるため、出力が空とは限りません。',check:'この実行の業務時刻とバージョンに合わせて出力先のテーブルやパーティションを確認してください。'}
};

// Legacy receipts may default a missing counter to zero. Never infer a query count from them.
const unverifiedPlan={
  'zh-TW':'無法核對原計畫的上游版本。請檢查依賴與時區，重新預覽補算範圍。',
  'zh-CN':'无法核对原计划的上游版本。请检查依赖与时区，重新预览补算范围。',
  en:'Could not verify the original upstream version. Check dependencies and time zones, then preview the backfill again.',
  ja:'元の計画の上流バージョンを確認できません。依存関係とタイムゾーンを確認し、再集計の範囲を再度プレビューしてください。'
};
const hiveRisk={
  'zh-TW':'Hive 底層運算可能仍在執行',
  'zh-CN':'Hive 底层计算可能仍在运行',
  en:'Hive computation may still be running',
  ja:'Hive の計算処理は続いている可能性があります'
};
const instanceCopy={
  'zh-TW':{zero:'異動計數 0 可能是預設值',unknown:'查詢與產出列數未知',lost:'執行結果未知，請先核對遠端作業',partial:'有語句已完成，請核對先前寫入'},
  'zh-CN':{zero:'变更计数 0 可能是默认值',unknown:'查询与产出行数未知',lost:'执行结果未知，请先核对远端作业',partial:'有语句已完成，请核对先前写入'},
  en:{zero:'0 changes recorded (may be a default)',unknown:'Query and output counts unknown',lost:'Outcome unknown. Check the remote job.',partial:'Earlier statements completed. Check prior writes.'},
  ja:{zero:'更新記録の 0 は既定値の可能性あり',unknown:'検索件数・出力件数は不明',lost:'実行結果は不明です。リモートジョブを確認してください。',partial:'一部の文は完了済みです。書き込みを確認してください。'}
};

// Preserve the decimal text of the ledger's long counter, never a query cardinality.
export function recordedAffected(run:Run){
  if(run.state!=='SUCCESS'||typeof run.reason!=='string')return;
  const count=/^affectedRows=(0|[1-9][0-9]{0,18})$/.exec(run.reason)?.[1];
  if(count && (count.length<19 || count<='9223372036854775807'))return count;
}

export function RunSummary({run,compact=false}:{run:Run;compact?:boolean}) {
  const {t,locale}=useI18n();
  if(waitingOffSchedule(run))return <div className="max-w-72 whitespace-normal break-words font-medium text-amber-800 dark:text-amber-300">{slotWait[locale].title}</div>;
  if(run.state==='SKIPPED' && run.reason==='UPSTREAM_PLAN_UNVERIFIED')
    return <div className="max-w-72 whitespace-normal break-words">{unverifiedPlan[locale]}</div>;
  const q=quality[locale];
  if(run.state==='SKIPPED' && run.reason==='UPSTREAM_QUALITY')
    return <span data-quality="SKIPPED" className="break-words">{q.stop}</span>;
  if(run.state==='SUCCESS' && run.rowStats){
    const stats=run.rowStats;
    const returned=stats.resultSet==='PRESENT', none=stats.resultSet==='NONE';
    const raw=returned?stats.returnedRows:none?stats.affectedRows:null;
    const n=typeof raw==='string' && /^(0|[1-9][0-9]{0,18})$/.test(raw) &&
        (raw.length<19 || raw<='9223372036854775807') ? raw : undefined;
    const label=returned?q.returned:none?q.affected:null;
    const warn=stats.rule && stats.outcome!=='PASS';
    return <div className="max-w-72 whitespace-normal break-words" data-result={stats.resultSet}>
      {none && <span className="block">{q.none}</span>}
      <strong className="font-medium">{label && label+' · '}{n??q.unknown}</strong>
      {stats.rule && <p data-quality={stats.outcome} className={warn?'text-amber-800 dark:text-amber-300':'bd-muted'}>
        {q.title} · {qualityLabel(q,stats.rule)} · {warn?(stats.outcome==='ZERO'?'0':q.unknown):q.pass}
      </p>}
      {!compact && <p className="bd-muted">{q.scope} {rowsCopy[locale].check}</p>}
    </div>;
  }
  if(run.state==='SUCCESS'){
    const count=recordedAffected(run),copy=rowsCopy[locale];
    const kind=count===undefined?'absent':count==='0'?'zero':'positive';
    if(compact && kind==='zero')return <div className="max-w-72 whitespace-normal break-words" data-affected={kind}>
      <strong className="font-medium text-amber-800 dark:text-amber-300">{instanceCopy[locale].zero}</strong>
      <span className="block bd-muted">{instanceCopy[locale].unknown}</span>
    </div>;
    const recorded=count===undefined?copy.absent:copy.counter+' · '+t('ux.affected',{count});
    if(compact)return <div className="break-words" data-affected={kind}>
      <strong className="font-medium">{recorded}</strong>
      {count!==undefined && <span className="block bd-muted">{instanceCopy[locale].unknown}</span>}
    </div>;
    return <div className="break-words" data-affected={kind}>
      <strong className="font-medium">{copy.unknown}</strong>
      <p className="bd-muted">{recorded} {kind==='zero' && copy.zero}</p>
      <p className="text-sm">{copy.check}</p>
    </div>;
  }
  const phase=phases[run.state as keyof typeof phases];
  const detail=run.reason;
  if(compact && (failed(run.state) || run.state==='KILLED')){
    const lost=run.state==='LOST';
    const partial=detail?.startsWith('SQL_PARTIAL_EXECUTION:');
    const unconfirmed=detail==='SQL_CANCEL_UNCONFIRMED' || detail==='SQL_PARTIAL_EXECUTION:SQL_CANCEL_UNCONFIRMED';
    if(lost || partial || unconfirmed || run.hiveInterrupted){
      const labels=<>
        {run.hiveInterrupted && <span data-hive-risk>{hiveRisk[locale]}</span>}
        {lost && <span className={run.hiveInterrupted?'block':undefined}>{instanceCopy[locale].lost}</span>}
        {unconfirmed && <span className={run.hiveInterrupted||lost?'block':undefined} data-unconfirmed>{t('ux.remoteUnknown')}</span>}
        {partial && <span className={run.hiveInterrupted||lost||unconfirmed?'block':undefined} data-partial>{instanceCopy[locale].partial}</span>}
      </>;
      const style='font-medium text-rose-700 dark:text-rose-300';
      return detail ? <details className="max-w-72 whitespace-normal break-words" data-run-risk>
        <summary className={'cursor-pointer '+style}>{labels}</summary>
        <code className="block break-all select-all">{detail}</code>
      </details> : <span className={style}>{labels}</span>;
    }
  }
  return <div className={failed(run.state)?'bd-error':undefined}>
    {phase && t(phase)}
    {phase && detail && ' · '}
    {compact && detail && detail.length>36
      ? <details className="max-w-56 whitespace-normal break-all"><summary className="cursor-pointer">{detail.slice(0,28)}…</summary>{detail}</details>
      : detail || (!phase && '—')}
  </div>;
}
