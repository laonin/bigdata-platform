import type {FeatureDraftResponse} from '../types/api';
import {fxReviewImpact} from './featureConfirmation.ts';

// Only describe the exact contract of an intact, compiler-generated withdrawal maximum.
// Other drafts retain their general review, including the edited and blocked states.
export function withdrawalDays(draft:FeatureDraftResponse,groovy:string,python:string):number|null {
  const s=draft.coreLogicSummary;
  const days=(s.windowSizeSeconds??0)/86400;
  if (draft.stage!=='DRAFT_REVIEW' || s.generationMode!=='AI_STRUCTURED_COMPILER' ||
      s.providerId!=='platform-rule' || s.modelName!=='usd-withdrawal-v1' ||
      s.metricType!=='MAX' || s.filterBizType!=='WITHDRAW' || s.amountField!=='amount' ||
      s.fxQualifier!=='usd_rate' || draft.lookupDatasourceIds?.length!==1 ||
      s.dimensions?.length!==1 || s.dimensions[0]!=='user_id' ||
      s.windowType!=='ROLLING' || !Number.isInteger(days) || days<2 || days>365 ||
      s.requiresOfflineBackfill!==false || s.filterConditions?.length!==3 ||
      !s.filterConditions.includes('amount != null && amount > 0') ||
      !s.filterConditions.includes("biz_type == 'WITHDRAW'") ||
      !s.filterConditions.includes("row.tableName == '"+s.sourceTable+"'") ||
      fxReviewImpact(draft,groovy,python)!=='metric') return null;
  return days;
}
