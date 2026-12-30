import { useEffect, useState } from 'react';
import { useI18n } from '../../i18n/I18nContext';
import { usePermission } from '../../security/PermissionGate';
import { offlineApi } from '../../api/offline';
import { isAbortError } from '../../api/client';
import { TableAddress } from './ReviewDetails';
import {feedback} from './actionFeedback';
import { type FeatureLink, type Watermark } from './model';

/** 基表水位按發佈版本隔離，歷史版本不會被當前草稿的表清單覆蓋。 */
export function Readiness({id,version}:{id:number;version:number}) {
  const { t,locale } = useI18n();
  const { act,has } = usePermission();
  const editable = act('scheduler:lineage:manage') && act('scheduler:task:schedule');
  const canSeeFeatures = has('features:feature:view') && has('jobs:job:view');
  const [links,setLinks] = useState<FeatureLink[]>([]);
  const [marks,setMarks] = useState<Watermark[]>([]);
  const [pending,setPending] = useState<Watermark>();
  const [revision,setRevision] = useState(0);
  const [busy,setBusy] = useState(false);
  const [error,setError] = useState('');
  useEffect(() => {
    let stale = false;
    setError(''); setBusy(true);
    Promise.all([offlineApi.readiness(id,version),canSeeFeatures ? offlineApi.features(id) : []])
      .then(([next,related]) => {
        if (!stale) {setMarks(next);setLinks(related);}
      }).catch(e => {if (!stale && !isAbortError(e)) setError(feedback[locale].read);})
      .finally(() => { if (!stale) setBusy(false); });
    return () => {stale = true;};
  },[id,version,revision,canSeeFeatures,locale]);
  async function confirm() {
    if (!editable || !pending || busy) return;
    setBusy(true);
    try {
      await offlineApi.signal(id,version,pending);
      setPending(undefined);setRevision(x => x+1);
    } catch(e) {if (!isAbortError(e)) setError(feedback[locale].failed);}
    finally {setBusy(false);}
  }

  return <div className="space-y-2">
    {busy && <p role="status">{t('common.loading')}</p>}
    {error && <p role="alert" className="bd-error">{error}</p>}
    <h3 className="bd-caption">{t('off.watermark')} · v{version}</h3>
    {!busy && !marks.length && <p className="bd-muted">{t('off.empty')}</p>}
    {marks.map((mark,index) => <fieldset className="bd-panel p-3 space-y-2" key={mark.fqnHash} disabled={!editable || busy}>
      <TableAddress value={mark.fqn}/>
      <label className="bd-row"><input type="checkbox" checked={mark.enabled} onChange={e => {
        setPending(undefined);
        setMarks(marks.map((m,i) => i===index ? {...m,enabled:e.target.checked} : m));
      }}/>{t('off.requireReady')}</label>
      <label className="bd-label">UTC<input type="datetime-local" step="0.001"
        value={mark.readyThrough == null ? '' : new Date(mark.readyThrough).toISOString().slice(0,-1)}
        onChange={e => {
          setPending(undefined);
          setMarks(marks.map((m,i) => i===index ? {...m,readyThrough:e.target.value ? Date.parse(e.target.value+'Z') : null} : m));
        }}/></label>
      {editable && (pending===mark ? <div className="bd-row">
        <p className="text-amber-700 dark:text-amber-300">{t('perm.warn')} · #{id} · v{version}</p>
        <button className="bd-btn primary" onClick={confirm}>{t('common.confirm')}</button>
        <button className="bd-btn" onClick={() => setPending(undefined)}>{t('common.cancel')}</button>
      </div> : <button className="bd-btn" onClick={() => setPending(mark)}>{t('common.save')}</button>)}
    </fieldset>)}
    {canSeeFeatures && <>
      <h3 className="bd-caption">{t('off.features')}</h3>
      {!busy && !links.length && <p className="bd-muted">{t('off.empty')}</p>}
      {links.map(link => <div key={[link.datasourceId,link.featureId,link.relation,link.output.table].join('/')} className="bd-panel p-3">
        <p>{link.output.database}.{link.output.table} → {link.relation} → {link.featureCode}</p>
        <p className="bd-muted">#{link.datasourceId} → #{link.featureId} → {link.consumers.join(', ') || '—'}</p>
      </div>)}
    </>}
  </div>;
}
