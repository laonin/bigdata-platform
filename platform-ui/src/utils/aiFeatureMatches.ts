import type {FeatureDraftResponse,FeatureMeta} from '../types/api';

type Reason = 'code'|'name'|'near'|'scope';
export interface FeatureMatch {
  feature:FeatureMeta;
  reason:Reason;
  sameName:boolean;
}
export interface FeatureCheck {
  kind:Reason|'denied'|'loading'|'error'|'incomplete'|'clear';
  matches:FeatureMatch[];
  incomplete:boolean;
}

const positive=(value:unknown):value is number=>typeof value==='number' && Number.isSafeInteger(value) && value>0;
const present=(value:unknown):value is string=>typeof value==='string' && !!value.trim();
const fold=(text:string)=>text.normalize('NFKC').toLowerCase().replace(/\s+/g,'');
const priority:Record<Reason,number>={code:0,name:1,near:2,scope:3};

// A shortlist for human review, never a semantic equivalence test.
function sameScope(draft:FeatureDraftResponse,row:FeatureMeta) {
  const s=draft.coreLogicSummary;
  return positive(draft.datasourceId) && row.datasourceId===draft.datasourceId &&
    present(s.sourceTable) && s.sourceTable===row.sourceTable &&
    present(s.metricType) && s.metricType===row.metricType &&
    present(s.windowType) && s.windowType===row.windowType &&
    positive(s.windowSizeSeconds) && s.windowSizeSeconds===row.windowSizeSeconds &&
    Array.isArray(s.dimensions) && s.dimensions.length>0 && Array.isArray(row.dimensions) &&
    s.dimensions.length===row.dimensions.length && s.dimensions.every((d,i)=>present(d)&&d===row.dimensions[i]);
}

export function checkVisibleFeatures({draft,rows,environmentId,allowed,initialized,loadError}:{
  draft:FeatureDraftResponse;
  rows:FeatureMeta[];
  environmentId?:number|null;
  allowed:boolean;
  initialized:boolean;
  loadError?:string|null;
}):FeatureCheck {
  const unknown=(kind:FeatureCheck['kind']):FeatureCheck=>({kind,matches:[],incomplete:true});
  if(!allowed)return unknown('denied');
  if(loadError!=null)return unknown('error');
  if(!initialized)return unknown('loading');
  if(!positive(environmentId)||environmentId!==draft.environmentId||!Array.isArray(rows))return unknown('incomplete');
  const {featureCode:code,featureName:name}=draft.coreLogicSummary;
  if(!present(code))return unknown('incomplete');
  const matches:FeatureMatch[]=[];
  let incomplete=!present(name);
  for(const row of rows){
    if(row?.environmentId!==environmentId || !positive(row.id) || !present(row.featureCode)){
      incomplete=true;
      continue;
    }
    const named=present(name)&&present(row.featureName);
    const sameName=named && name===row.featureName;
    if(!named || !positive(row.version))incomplete=true;
    let reason:Reason;
    if(code===row.featureCode)reason='code';
    else if(sameName)reason='name';
    else if(fold(code)===fold(row.featureCode)||(named && fold(name)===fold(row.featureName)))reason='near';
    else if(sameScope(draft,row))reason='scope';
    else continue;
    matches.push({feature:row,reason,sameName});
  }
  matches.sort((a,b)=>priority[a.reason]-priority[b.reason]);
  return {kind:matches[0]?.reason??(incomplete?'incomplete':'clear'),matches,incomplete};
}
