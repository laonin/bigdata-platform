import { useI18n } from '../../i18n/I18nContext';
import type { Batch, Run } from './model';

/** 風險來自實例摘要或整批彙總，不需要讀取原始日誌。 */
export function ReplayRisk({run,batch}:{run?:Run;batch?:Batch}) {
  const {t}=useI18n();
  const partial=batch?.partial ?? Number(!!run?.reason?.startsWith('SQL_PARTIAL_EXECUTION:'));
  const uncertain=batch?.unconfirmed ?? Number(!!run?.reason?.endsWith('SQL_CANCEL_UNCONFIRMED'));
  return <span role="note" className={'block '+(partial || uncertain?'bd-error':'bd-muted')}>
    {partial>0 && <strong className="block">{batch && partial+' · '}{t('ux.partialSql')}</strong>}
    {uncertain>0 && <strong className="block">{batch && uncertain+' · '}{t('ux.remoteUnknown')}</strong>}
    {t('ux.replayCheck')}
  </span>;
}
