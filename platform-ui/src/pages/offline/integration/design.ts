import type { DatasourceAsset as Asset } from '../../../types/api';

export interface Pin { id:number; cluster:number; version:number }
export interface Design { input?:Pin; output?:Pin; dimensions:string[]; types?:Record<string,string> }
export type Saved = Design & {revision:number; changed:number};
export type Scope = { actor:number; environment:number };
export type Role = 'input'|'output';

const positive=(n:unknown):n is number=>typeof n==='number' && Number.isSafeInteger(n) && n>0;
const validPin=(p?:Pin)=>!!p && positive(p.id) && positive(p.cluster) && Number.isSafeInteger(p.version) && p.version>=0;
const fieldName=(key:unknown):key is string=>typeof key==='string' && /^[a-zA-Z_][a-zA-Z_0-9]{0,63}$/.test(key);
// Same aliases as the server's EventFormat.fromCode. Unknown formats remain blocked.
export function formatCode(raw?:string|null) {
  const code=typeof raw==='string' ? raw.trim().toLowerCase().replace(/_/g,'-') : '';
  return code==='flat-json'||code==='canal-json' ? code : undefined;
}
export function matchesRole(asset:Asset,role:Role) {
  return role==='input'?asset.datasourceType==='KAFKA':['DORIS_SINK','HBASE_SINK'].includes(asset.datasourceType);
}
export function eligible(asset:Asset,environment:number) {
  return positive(environment) && asset.environmentId===environment && validPin(pin(asset))
    && !asset.catalogIssue && asset.physicalVerified===true && asset.status==='ACTIVE';
}
export function pin(asset:Asset):Pin {
  return {id:asset.id,cluster:asset.clusterId??0,version:asset.version};
}
export function fieldType(asset:Asset,key:string) {
  const columns=asset.schemaMetadata?.fields;
  if(!columns || typeof columns!=='object' || Array.isArray(columns) || !Object.prototype.hasOwnProperty.call(columns,key))return;
  const type=(columns as Record<string,unknown>)[key];
  return typeof type==='string' && type.trim() ? type.trim() : undefined;
}
// Capture only the selected types, never the asset, sample values or full schema.
export function selectedTypes(asset:Asset,keys:string[]):Record<string,string> {
  return Object.fromEntries(keys.flatMap(key=>{
    const type=fieldType(asset,key);
    return type ? [[key,type]] : [];
  }));
}
export function dimensions(asset?:Asset) {
  return asset && Array.isArray(asset.candidateDimensions)
    ? [...new Set(asset.candidateDimensions.filter(k=>fieldName(k)&&fieldType(asset,k)))] : [];
}
// A change to one selection must not silently acknowledge changes to other fields.
export function chooseField(draft:Design,asset:Asset,key:string,checked:boolean):Design {
  const types={...(draft.types??selectedTypes(asset,draft.dimensions))};
  const keys=draft.dimensions.filter(k=>k!==key);
  if(!checked){
    delete types[key];
    return {...draft,dimensions:keys,types};
  }
  const type=fieldType(asset,key);
  if(!type || !dimensions(asset).includes(key))return draft;
  return {...draft,dimensions:draft.dimensions.includes(key)?draft.dimensions:[...keys,key],types:{...types,[key]:type}};
}
export function inspect(design:Design,assets:Asset[],environment:number) {
  const resolve=(role:Role)=>{
    const p=design[role];
    if(!p)return undefined;
    const matches=assets.filter(a=>a.id===p.id && a.environmentId===environment);
    const a=matches[0];
    return matches.length===1 && matchesRole(a,role) && eligible(a,environment) && a.clusterId===p.cluster && a.version===p.version ? a:undefined;
  };
  const input=resolve('input'),output=resolve('output');
  const fields=dimensions(input);
  const missing=input?design.dimensions.filter(key=>!fields.includes(key)):[];
  const {types}=design;
  const changed=input && types?design.dimensions.filter(key=>fields.includes(key) &&
    (!Object.prototype.hasOwnProperty.call(types,key) || types[key]!==fieldType(input,key))):[];
  const issue=design.input&&!input?'staleInput':design.output&&!output?'staleOutput':
    !input?'pickInput':!output?'pickOutput':
    !formatCode(input.eventFormat)?'invalidFormat':
    !fields.length?'noFields':!design.dimensions.length?'pickFields':
    changed.length || missing.length || new Set(design.dimensions).size!==design.dimensions.length?'wrongField':undefined;
  return {input,output,fields,missing,changed,issue} as const;
}

export function designKey({actor,environment}:Scope) {
  if(!positive(actor)||!positive(environment))throw new Error('scope');
  return 'bdp.integration.1.'+actor+'.'+environment;
}

// Explicit local save only. Never persist asset objects, connection settings or SQL.
export function readDesign(storage:Storage, scope:Scope):Saved|undefined {
  const raw=storage.getItem(designKey(scope));
  if(raw===null)return undefined;
  const data=JSON.parse(raw) as Saved;
  if(!data||!positive(data.revision)||!positive(data.changed)||!validPin(data.input)||!validPin(data.output)
    ||!Array.isArray(data.dimensions)||!data.dimensions.length||!data.dimensions.every(fieldName))throw new Error('invalid');
  return data;
}

export function saveDesign(storage:Storage,scope:Scope,assets:Asset[],draft:Design,revision:number) {
  const {input,output,issue}=inspect(draft,assets,scope.environment);
  if(issue||!input||!output)throw new Error('invalid');
  if((readDesign(storage,scope)?.revision??0)!==revision)throw new Error('stale');
  const next:Saved={input:pin(input),output:pin(output),dimensions:[...draft.dimensions],types:selectedTypes(input,draft.dimensions),revision:revision+1,changed:Date.now()};
  storage.setItem(designKey(scope),JSON.stringify(next));
  return next;
}
