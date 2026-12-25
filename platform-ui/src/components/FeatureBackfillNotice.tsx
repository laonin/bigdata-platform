import { LoaderCircle, RotateCcw } from 'lucide-react';
import { useI18n } from '../i18n/I18nContext';
import type { ComputeJob, FeatureMeta, RebackfillRequest } from '../types/api';
import { backfillErrorDetail, hasFeatureFailure, needsBackfillRetry, rebackfillRequest } from '../utils/featureConfirmation';
import { matchSourceJobs } from '../utils/jobContracts';

export interface BackfillActions {
  jobs: ComputeJob[];
  retryingId: number | null;
  onRetry?: (feature: FeatureMeta, request: RebackfillRequest) => void;
}

type Props = BackfillActions & { feature: FeatureMeta; inDrawer?: boolean };

export function FeatureBackfillNotice({ feature, jobs, retryingId, onRetry, inDrawer }: Props) {
  const { t } = useI18n();
  if (feature.backfillStatus === 'RUNNING') {
    return (
      <p role="status" className="flex items-center gap-2 text-sm text-sky-700 dark:text-sky-300">
        <LoaderCircle aria-hidden="true" className="h-4 w-4 motion-safe:animate-spin" />
        {t('feat.retryingBackfill')}
      </p>
    );
  }
  if (!needsBackfillRetry(feature)) {
    return feature.errorMessage === 'REDEPLOY_REQUIRED'
      ? <p role="status" className="text-sm text-amber-700 dark:text-amber-300">{t('feat.redeployRequired')}</p>
      : null;
  }

  const failed = hasFeatureFailure(feature);
  const busy = retryingId === feature.id;
  const detail = failed ? backfillErrorDetail(feature) : feature.baselineInvalidReason;
  const { matches, job } = matchSourceJobs(jobs, { id: feature.datasourceId, environmentId: feature.environmentId });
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
            const form = new FormData(event.currentTarget);
            const cutoff = form.get('cutoffTs');
            const jobId = feature.jobId ?? Number(form.get('jobId'));
            if (!jobId) return;
            onRetry(feature, rebackfillRequest(feature, jobId, cutoff ? Number(cutoff) : undefined));
          }}
        >
          {feature.jobId == null && (
            <label className="w-full text-xs">
              {t('feat.formJob')}
              <select
                name="jobId" required disabled={busy || !matches.length} defaultValue={job?.id ?? ''}
                className="mt-1 block w-full min-h-[40px] px-3 rounded-lg border border-current bg-white dark:bg-slate-950 text-sm"
              >
                <option value="" disabled>{t(matches.length ? 'feat.formJobChoose' : 'feat.formJobNone')}</option>
                {matches.map(j => <option key={j.id} value={j.id}>#{j.id} {j.jobCode}</option>)}
              </select>
            </label>
          )}
          {inDrawer && (
            <label className="min-w-0 text-xs">
              {t('feat.retryCutoff')}
              <input
                type="number" name="cutoffTs" min="1" max={Number.MAX_SAFE_INTEGER} step="1"
                placeholder={feature.cutoffTs && feature.cutoffTs > 0 ? String(feature.cutoffTs) : undefined}
                disabled={busy}
                className="mt-1 block w-full min-h-[40px] px-3 rounded-lg border border-current bg-white dark:bg-slate-950 font-mono text-sm"
              />
            </label>
          )}
          <button
            type="submit"
            disabled={retryingId !== null || (feature.jobId == null && !matches.length)}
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
