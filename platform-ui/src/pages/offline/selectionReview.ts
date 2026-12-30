import type {Source} from './model';

/** Use only the current environment's already authorized catalog, never SQL text or a name match. */
export function dorisCandidates(sources:Source[],database?:string|null):Source[]{
  if(!database)return [];
  return sources.filter(s=>s.type==='DORIS_SQL' && s.availability==='MAPPED' &&
    s.database===database && s.cluster?.trim() && s.physicalClusterId?.trim() &&
    Number.isSafeInteger(s.id) && s.id>0);
}

export function candidateKey(s:Source){
  return JSON.stringify([s.id,s.database,s.cluster,s.physicalClusterId]);
}