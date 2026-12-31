import type {AiDialogueTurnResponse,FeatureDraftResponse} from '../types/api';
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

// This proof lives only in the mounted conversation. Never retain the draft or
// reconstruct eligibility by searching a reloaded transcript.
export type LiveReview = {
  session:string; scope:string; origin:number; last:number; draftId:string; days:number;
  verifiedDay?:boolean; revisedDay?:boolean;
  versions:NonNullable<AiDialogueTurnResponse['reviewVersions']>;
};

export function nextReview(live:LiveReview|undefined, response:AiDialogueTurnResponse, session:string, scope:string,
  current:{source?:number; sink?:number; job?:number; sourceVersion?:number; sinkVersion?:number},
):{live?:LiveReview; offer?:number; restate?:number} {
  const {turnIndex,status,draft,providerId,modelName,reviewVersions:versions}=response;
  if(response.sessionId!==session || !versions || !(versions.source>0 && versions.sink>0) ||
    (current.sourceVersion!=null && versions.source!==current.sourceVersion) ||
    (current.sinkVersion!=null && versions.sink!==current.sinkVersion))return {};
  const rule=providerId==='platform-rule' && modelName==='usd-withdrawal-v1';
  if(status==='READY_FOR_DRAFT' && rule && draft?.draftId &&
      draft.datasourceId===current.source && draft.sinkDatasourceId===current.sink &&
      (draft.jobId??undefined)===current.job && !response.validationIssues.length){
    const days=withdrawalDays(draft,draft.groovyScript,draft.pythonScript);
    if (!days) return {};
    const verifiedDay=draft.reviewedUtcBucketMs===86400000 && draft.fxReviewPolicy==='USD_PARITY_MISSING_ZERO_V1';
    const revisedDay=!!(draft.revision===2 && verifiedDay && live?.verifiedDay && live.session===session && live.scope===scope &&
      live.origin===live.last && live.last+1===turnIndex && live.days!==days && live.draftId===draft.draftId &&
      live.versions.source===versions.source && live.versions.sink===versions.sink);
    if(draft.revision!==1 && !revisedDay)return {};
    return {live:{session,scope,origin:turnIndex,last:turnIndex,draftId:draft.draftId,days,versions,verifiedDay,revisedDay}};
  }
  if(!live || live.session!==session || live.scope!==scope || live.last+1!==turnIndex ||
    live.versions.source!==versions.source || live.versions.sink!==versions.sink ||
    draft || response.compiledDraftRequest)return {};
  if(status==='KNOWLEDGE_ANSWER' && providerId==='knowledge-base' && modelName==='knowledge-base' &&
    !response.validationIssues.length && !response.unsupportedConstraints.length && !response.clarificationQuestions.length &&
    response.structuredIntent?.windowValue===live.days && response.structuredIntent.windowUnit==='DAY'){
    return {live:{...live,last:turnIndex}};
  }
  // The server alone checks the complete instruction, intervening questions and exact correction.
  if(status==='NEEDS_CLARIFICATION' && rule && !response.structuredIntent &&
      response.validationIssues.length===1 && response.validationIssues[0]==='USD_WITHDRAWAL_SUCCESS_PENDING:'+live.days){
    if(!live.revisedDay && response.restorableTurnIndex===live.origin && response.restateTurnIndex==null)return {offer:live.origin};
    if(live.revisedDay && live.last===live.origin && response.restateTurnIndex===live.origin &&
       response.restorableTurnIndex==null && response.unsupportedConstraints.length===0)return {restate:live.days};
  }
  return {};
}
