import type { DatasourceAsset as Asset } from '../../../types/api';
import { designKey, inspect, selectedTypes, matchesRole, pin, readDesign, type Design, type Pin, type Saved, type Scope } from './design.ts';

export interface Named extends Saved { id:string; name:string }
export interface Library { rows:Named[]; damaged:boolean }
export const legacyId='legacy';
export const maxName=80;
const nameKey=(name:string)=>name.trim().normalize('NFKC').toLowerCase();
const whenKey=(scope:Scope)=>designKey(scope)+'.last';

export function remember(scope:Scope,id:string) {
  try{sessionStorage.setItem(whenKey(scope),id)}catch{/* The list remains usable without a remembered selection. */}
}
export function lastOpened(scope:Scope,rows:Named[]) {
  let id:string|null=null;
  try{id=sessionStorage.getItem(whenKey(scope))}catch{/* Use the most recently changed design. */}
  return rows.find(item=>item.id===id)??rows[0];
}

export function compatible(storage:Storage,scope:Scope):Named|undefined {
  const old=readDesign(storage,scope);
  if(!old)return;
  return {...old,id:legacyId,name:''};
}

// Resolve only within the current catalog. Never recover names from a different environment.
export function endpoint(p:Pin|undefined,role:'input'|'output',assets:Asset[],env:number) {
  if(!p)return {reason:'missing'} as const;
  const rows=assets.filter(item=>item.environmentId===env && item.id===p.id);
  if(rows.length!==1)return {reason:rows.length?'ambiguous':'missing'} as const;
  const asset=rows[0];
  const reason=!matchesRole(asset,role)?'changedRole':asset.clusterId!==p.cluster?'changedCluster':
    asset.status!=='ACTIVE'?'inactive':asset.catalogIssue || asset.physicalVerified!==true?'unverified':
    asset.version!==p.version?'changedVersion':undefined;
  return {asset,reason} as const;
}

export function prepare(rows:Named[],base:Named|undefined,id:string,name:string,draft:Design,
                        assets:Asset[],env:number):Named {
  const clean=name.trim();
  if(!nameKey(clean)||clean.length>maxName||/[\u0000-\u001f\u007f]/.test(clean))throw new Error('badName');
  const current=rows.find(row=>row.id===id);
  if(base ? base.id!==id||current?.revision!==base.revision : !!current)throw new Error('conflict');
  if(id===legacyId)throw new Error('conflict');
  if(rows.some(row=>row.id!==id&&nameKey(row.name)===nameKey(clean)))throw new Error('duplicate');
  const {input,output,issue}=inspect(draft,assets,env);
  if(issue || !input || !output)throw new Error('invalid');
  return {id,name:clean,input:pin(input),output:pin(output),dimensions:[...draft.dimensions],types:selectedTypes(input,draft.dimensions),
    revision:(current?.revision??0)+1,changed:Date.now()};
}

function connect(scope:Scope) {
  return new Promise<IDBDatabase>((resolve,reject)=>{
    const request=indexedDB.open(designKey(scope)+'.library',1);
    request.onupgradeneeded=()=>request.result.createObjectStore('designs',{keyPath:'id'});
    request.onerror=()=>reject(request.error);
    request.onsuccess=()=>resolve(request.result);
  });
}

function valid(item:Named) {
  const validPin=(p?:Pin)=>p && Number.isSafeInteger(p.id) && p.id>0 && Number.isSafeInteger(p.cluster)
    && p.cluster>0 && Number.isSafeInteger(p.version) && p.version>=0;
  return item && typeof item.id==='string' && /^[0-9a-f]{32}$/.test(item.id) &&
    typeof item.name==='string' && item.name.trim() && item.name.length<=maxName &&
    Number.isSafeInteger(item.changed) && Number.isSafeInteger(item.revision) && item.revision>0 &&
    validPin(item.input) && validPin(item.output) && Array.isArray(item.dimensions) &&
    item.dimensions.every(x=>typeof x==='string'&&/^[a-zA-Z_][a-zA-Z_0-9]{0,63}$/.test(x));
}

export async function list(scope:Scope):Promise<Library> {
  const db=await connect(scope);
  try {
    const all=await new Promise<Named[]>((resolve,reject)=>{
      const request=db.transaction('designs').objectStore('designs').getAll();
      request.onsuccess=()=>resolve(request.result);
      request.onerror=()=>reject(request.error);
    });
    const rows=all.filter(valid);
    let damaged=rows.length!==all.length;
    try{
      const old=compatible(localStorage,scope);
      if(old)rows.push(old);
    }catch{damaged=true}
    return {rows:rows.sort((a,b)=>b.changed-a.changed||a.id.localeCompare(b.id)),damaged};
  }finally{db.close()}
}

// A read/write transaction serializes competing saves across tabs, even without Web Locks.
export async function persist(scope:Scope,base:Named|undefined,name:string,draft:Design,assets:Asset[]) {
  const db=await connect(scope);
  try{
    const id=base?.id??Array.from(crypto.getRandomValues(new Uint8Array(16)),n=>n.toString(16).padStart(2,'0')).join('');
    return await new Promise<Named>((resolve,reject)=>{
      const tx=db.transaction('designs','readwrite');
      const store=tx.objectStore('designs');
      const request=store.getAll();
      let saved:Named;
      tx.oncomplete=()=>resolve(saved);
      tx.onabort=()=>reject(tx.error??new Error('storage'));
      request.onsuccess=()=>{
        try{
          const rows=request.result;
          if(rows.some(row=>row.id===id&&!valid(row)))throw new Error('storage');
          saved=prepare(rows.filter(valid),base,id,name,draft,assets,scope.environment);
          if(base)store.put(saved);
          else store.add(saved);
        }catch(error){reject(error);tx.abort()}
      };
    });
  }finally{db.close()}
}
