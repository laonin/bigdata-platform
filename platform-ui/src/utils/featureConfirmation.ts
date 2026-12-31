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
    expectedVersion: feature.version,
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

// A current template must carry the server's exact re-render check. Do not
// infer FX behavior from a helper name, a pasted comment or a Python digest.
function verifiedFxPolicy(draft:FeatureDraftResponse, groovy:string) {
  if (!groovy) return false;
  if (draft.fxReviewPolicy == null) {
    // Pre-R186, retain the existing legacy checks only for the older shape.
    return !groovy.includes('missingDimension(') && groovy.includes('if (currency.isEmpty())');
  }
  return draft.fxReviewPolicy === 'USD_PARITY_MISSING_ZERO_V1' && draft.stage === 'DRAFT_REVIEW'
    && draft.validationResult?.valid === true && draft.validationResult.violations?.length === 0
    && draft.lookupDatasourceIds?.length === 1 && !!draft.templateDigest
    && groovy.includes("enriched.put('fx_rate_usd', BigDecimal.ZERO)")
    && groovy.includes("enriched.put('fx_rate_usd', BigDecimal.ONE)")
    && groovy.includes("', currency, '" + draft.coreLogicSummary.fxQualifier + "', BigDecimal.ZERO)")
    && groovy.includes('rawAmount.multiply(fxRate)');
}

/** R55 used the same formula text but different generated code. Only explain the new
 *  policy for an intact initial template or an identified R64 recompilation with both checks. */
export function fxReviewImpact(draft: FeatureDraftResponse, groovy: string, python: string) {
  const s = draft.coreLogicSummary;
  if (draft.fxReviewRequired) return 'blocked';
  if (s?.metricType === 'COUNT' && s.formulaDescription === 'COUNT(1)') {
    if (draft.scriptOrigin === 'ADMIN_CUSTOM' || hasScriptEdits(draft, groovy, python)) return 'edited';
    if (draft.scriptOrigin !== 'COMPILER_TEMPLATE' || !s.amountField?.trim() ||
        !Array.isArray(s.dimensions) || !s.dimensions.length ||
        !groovy?.includes('@CountRule') || !python?.includes('@CountRule:')) return 'unverified';
    if (!draft.lookupDatasourceIds?.length && !s.fxTable && !s.fxQualifier) return 'count';
    if (!s.fxTable || !s.fxQualifier || draft.lookupDatasourceIds?.length !== 1 ||
        !python.includes("raise ValueError('FX_RATE_CONFLICT')")) return 'unverified';
    return 'count';
  }
  if (!s?.fxQualifier?.trim() || !s.fxTable?.trim() || !s.amountField?.trim()) return null;
  if (draft.scriptOrigin === 'ADMIN_CUSTOM' || hasScriptEdits(draft, groovy, python)) return 'edited';
  const count = s.metricType === 'COUNT';
  if (!s.formulaDescription?.includes('].' + s.fxQualifier + ')') ||
      (!count && !s.formulaDescription.includes('[USD/USDT=1; missing non-USD FX rate=0]'))) return null;
  const regeneratedUsd = draft.revision > 1 && s.generationMode === 'AI_STRUCTURED_COMPILER'
      && s.providerId === 'platform-rule' && s.modelName === 'usd-withdrawal-v1'
      && s.metricType === 'MAX' && s.filterBizType === 'WITHDRAW' && s.fxQualifier === 'usd_rate'
      && draft.lookupDatasourceIds?.length === 1;
  if ((draft.revision !== 1 && !regeneratedUsd) || draft.scriptOrigin !== 'COMPILER_TEMPLATE' ||
      !Array.isArray(s.dimensions) || !s.dimensions.length ||
      !verifiedFxPolicy(draft, groovy) || !python?.includes("raise ValueError('FX_RATE_CONFLICT')") ||
      !python.includes('"fx_qualifier": "' + s.fxQualifier + '"')) return 'unverified';
  return count ? 'count' : s.metricType === 'SUM' ? 'sum' : 'metric';
}

export function fxOfflineBinding(summary?: FeatureDraftResponse['coreLogicSummary'] | null) {
  if (!summary?.offlineFxTable?.trim() || !summary.fxQualifier?.trim()) return null;
  return [summary.offlineDatabase, summary.offlineFxTable, summary.fxQualifier].filter(Boolean).join('.');
}
