import type { FeatureDraftResponse, FeatureConfirmation, FeatureMeta, RebackfillRequest } from '../types/api';

export const defaultDryRun = false;

export function hasFeatureFailure(feature: FeatureConfirmation): boolean {
  return feature.backfillStatus === 'FAILED' || feature.status === 2 || feature.lifecycleStage === 'FAILED';
}

export function backfillErrorDetail(feature: FeatureConfirmation): string {
  const messages = [feature.backfillMessage?.trim(), feature.errorMessage?.trim()].filter(Boolean);
  return [...new Set(messages)].join(' · ');
}

export function classifyConfirmationResult(response: FeatureConfirmation, dryRunBackfill = defaultDryRun):
  | { kind: 'preview' }
  | { kind: 'failed' }
  | { kind: 'backfill_failed'; feature: FeatureMeta }
  | { kind: 'published'; feature: FeatureMeta } {
  const stages = [response.lifecycleStage, response.backfillStatus];
  if (stages.includes('DRY_RUN_FAILED')) return { kind: 'failed' };
  const persisted = response.id != null && Number.isSafeInteger(response.id) && response.id > 0;
  if (!dryRunBackfill && persisted && hasFeatureFailure(response)) {
    return { kind: 'backfill_failed', feature: response };
  }
  if (stages.includes('DRY_RUN_COMPLETED')) return { kind: 'preview' };
  if (dryRunBackfill || !persisted || !['READY', 'NONE'].includes(response.backfillStatus)) return { kind: 'failed' };
  return { kind: 'published', feature: response };
}

export { classifyConfirmationResult as confirmationResult };

export function needsBackfillRetry(feature: FeatureMeta): boolean {
  if (feature.backfillStatus === 'RUNNING') return false;
  if (!Number.isSafeInteger(feature.id) || feature.id <= 0 ||
      [feature.lifecycleStage, feature.backfillStatus].some(stage => stage?.startsWith('DRY_RUN_'))) {
    return false;
  }
  if (feature.windowType === 'LIFETIME' && feature.baselineValid === false) return true;
  if (hasFeatureFailure(feature)) return true;
  if (feature.windowType !== 'LIFETIME') return false;
  // Cutover requires a verified baseline at this exact inclusive cutoff.
  return feature.backfillStatus !== 'READY' || (feature.cutoffTs ?? 0) <= 0 ||
    feature.coreLogicSummary?.verifiedCutoverTs !== feature.cutoffTs;
}

export function rebackfillRequest(feature: FeatureMeta, jobId: number, cutoffTs?: number): RebackfillRequest {
  const previous = feature.cutoffTs;
  return {
    cutoffTs: cutoffTs ?? (previous != null && previous > 0 ? previous : Date.now()),
    ...(feature.jobId == null ? { jobId } : {}),
  };
}


/** Consume only the public validation rule code. Diagnostics may include host details. */
export function pythonCheckUnavailable(details:unknown):boolean {
  if(!details || typeof details!=='object' || !('violations' in details))return false;
  return Array.isArray(details.violations) && details.violations.some(v=>v?.ruleCode==='PYTHON_AST_UNAVAILABLE');
}

export function hasScriptEdits(draft:{groovyScript:string;pythonScript:string}|null,groovy:string,python:string){
  return !!draft && (draft.groovyScript!==groovy || draft.pythonScript!==python);
}

/** Describe only the template whose conversion policy is explicitly recorded in the review. */
export function fxReviewImpact(draft: FeatureDraftResponse, groovy: string, python: string) {
  const s = draft.coreLogicSummary;
  if (draft.fxReviewRequired) return 'blocked';
  if (!s.fxQualifier || !s.fxTable || !s.amountField || s.metricType === 'COUNT' ||
      !s.formulaDescription?.includes('[USD/USDT=1; missing non-USD FX rate=0]') ||
      !s.formulaDescription.includes('].' + s.fxQualifier + ')')) return null;
  if (draft.scriptOrigin === 'ADMIN_CUSTOM' || hasScriptEdits(draft, groovy, python)) return 'edited';
  return s.metricType === 'SUM' ? 'sum' : 'metric';
}
