import {useState} from 'react';
import {useRevisionText, validRevision} from './FeatureRevision';
import {FeatureJob,lifecycleHint,type JobAccess} from './FeatureJob';
import { LoaderCircle, RotateCcw } from 'lucide-react';
import { useI18n } from '../i18n/I18nContext';
import type { FeatureMeta, RebackfillRequest } from '../types/api';
import { backfillErrorDetail, hasFeatureFailure, needsBackfillRetry, rebackfillRequest } from '../utils/featureConfirmation';
import { canUseJob, matchSourceJobs } from '../utils/jobContracts';

export interface BackfillActions extends JobAccess {
  retryingId: number | null;
  rejectedRebuilds?: ReadonlySet<string>;
  refreshFeatures?: () => Promise<void>;
  onRetry?: (feature: FeatureMeta, request: RebackfillRequest) => void;
}

type Props = BackfillActions & { feature: FeatureMeta; inDrawer?: boolean };

export function FeatureBackfillNotice({ feature, jobs, jobRead='ready', changedJob, refreshJobs, retryingId, rejectedRebuilds, refreshFeatures, onRetry, inDrawer }: Props) {
  const { t } = useI18n();
  const label = useRevisionText();
  const [selected,select]=useState(0);
  const [cutoff,setCutoff]=useState('');
  const [editingVersion,setEditingVersion]=useState<number>();
  const [loading,setLoading]=useState(false);
  const changed = editingVersion != null && editingVersion !== feature.version;
  const rejected = !validRevision(feature.version) || rejectedRebuilds?.has(feature.id+':'+feature.version);
  const blocked = changed || rejected || loading;
  const refresh = async () => {
    setLoading(true);
    try { await refreshFeatures?.(); } finally { setLoading(false); }
  };
  const source={id:feature.datasourceId,environmentId:feature.environmentId};
  const {job}=matchSourceJobs(jobRead==='ready'?jobs:[],source,feature.jobId??selected);
  const eligible=canUseJob(job,true);
  if (feature.backfillStatus === 'RUNNING') {
    return (
      <p role="status" className="flex items-center gap-2 text-sm text-sky-700 dark:text-sky-300">
        <LoaderCircle aria-hidden="true" className="h-4 w-4 motion-safe:animate-spin" />
        {t('feat.retryingBackfill')}
      </p>
    );
  }
  if (!needsBackfillRetry(feature)) {
    if(feature.status===3 || (feature.status===1 && feature.lifecycleStage==='ONLINE' && !feature.errorMessage))return null;
    return <p className="feature-phase" data-testid="feature-phase" role="status">
      {feature.jobId && jobRead==='ready' && '#'+feature.jobId+' · '}{t(lifecycleHint(feature,jobRead==='ready'?jobs:[]))}
    </p>;
  }

  const failed = hasFeatureFailure(feature);
  const busy = retryingId === feature.id;
  const detail = failed ? backfillErrorDetail(feature) : feature.baselineInvalidReason;
  return (
    <div
      role={failed && inDrawer ? 'alert' : 'status'}
      className={`rounded-xl border p-3 text-sm break-words ${failed
        ? 'bg-rose-50 border-rose-200 text-rose-800 dark:bg-rose-500/10 dark:border-rose-500/30 dark:text-rose-300'
        : 'bg-amber-50 border-amber-200 text-amber-800 dark:bg-amber-500/10 dark:border-amber-500/30 dark:text-amber-300'}`}
    >
      <p className="font-semibold">
        {failed ? t('feat.backfillFailed', { code: feature.featureCode }) : t(feature.baselineValid === false ? 'feat.baselineInvalid' : 'feat.baselineMissing')}
      </p>
      {detail && <p className="mt-1 whitespace-pre-wrap break-all">{detail}</p>}
      {onRetry && (
        <form
          className="mt-2 flex flex-wrap items-end gap-2"
          onSubmit={event => {
            event.preventDefault();
            if (!eligible || !job || retryingId!==null || blocked) return;
            setEditingVersion(feature.version);
            onRetry(feature, rebackfillRequest(feature,job.id,cutoff ? Number(cutoff) : undefined));
          }}
        >
          <div className="w-full break-words">
            {validRevision(feature.version) && <p>v{feature.version} · {t('feat.retryCutoff')} {feature.cutoffTs ?? '—'}</p>}
            {blocked && <div role="alert" data-testid="rebuild-conflict">
              <p>{label(rejected ? 'retry' : 'changed')}</p>
              {rejected ? <button type="button" className="bd-btn" data-testid="rebuild-refresh"
                disabled={loading || !refreshFeatures} onClick={refresh}>{label('read')}</button> :
                <button type="button" className="bd-btn" data-testid="rebuild-use-latest"
                  disabled={loading} onClick={()=>{select(0); setCutoff(''); setEditingVersion(undefined);}}>{label('reset')}</button>}
            </div>}
          </div>
          <FeatureJob mode="rebuild" changedJob={changedJob} jobs={jobs} jobRead={jobRead} refreshJobs={refreshJobs} disabled={busy || blocked}
            source={source} sinkId={feature.sinkDatasourceId} bound={feature.jobId} selected={selected} change={id=>{setEditingVersion(feature.version);select(id)}}/>
          {inDrawer && (
            <label className="min-w-0 text-xs">
              {t('feat.retryCutoff')}
              <input
                type="number" name="cutoffTs" min="1" max={Number.MAX_SAFE_INTEGER} step="1"
                placeholder={feature.cutoffTs && feature.cutoffTs > 0 ? String(feature.cutoffTs) : undefined}
                disabled={busy || blocked} value={cutoff}
                onChange={e=>{setEditingVersion(feature.version);setCutoff(e.target.value)}}
                className="mt-1 block w-full min-h-[40px] px-3 rounded-lg border border-current bg-white dark:bg-slate-950 font-mono text-sm"
              />
            </label>
          )}
          <button
            type="submit"
            disabled={retryingId !== null || !eligible || blocked}
            data-testid={`${inDrawer ? 'inspect' : 'feature'}-rebackfill-btn-${feature.id}`}
            className="min-h-[40px] px-3 rounded-lg border border-current inline-flex items-center gap-2 font-medium hover:bg-black/5 dark:hover:bg-white/10 disabled:opacity-60"
          >
            <RotateCcw className={`w-4 h-4 ${busy ? 'animate-spin' : ''}`} />
            {busy ? t('feat.retryingBackfill') : t('feat.retryBackfill')}
          </button>
        </form>
      )}
    </div>
  );
}
