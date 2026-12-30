import { useI18n } from '../../i18n/I18nContext';
import { type Run, failed } from './model';

const phases = {
  WAITING_DEPENDENCY:'ux.awaitInputs', RETRY_WAIT:'ux.awaitRetry', QUEUED:'off.queued',
  DISPATCHED:'ux.sentWorker', RUNNING:'off.running', CANCEL_REQUESTED:'ux.awaitCancel'
} as const;

export function RunSummary({run,compact=false}:{run:Run;compact?:boolean}) {
  const {t}=useI18n();
  const phase=phases[run.state as keyof typeof phases];
  const rows=run.state==='SUCCESS' && run.reason?.match(/^affectedRows=(\d+)$/);
  const detail=rows?t('ux.affected',{count:rows[1]}):run.reason;
  return <div className={failed(run.state)?'bd-error':undefined}>
    {phase && t(phase)}
    {phase && detail && ' · '}
    {compact && detail && detail.length>36
      ? <details className="max-w-56 whitespace-normal break-all"><summary className="cursor-pointer">{detail.slice(0,28)}…</summary>{detail}</details>
      : detail || (!phase && '—')}
  </div>;
}
