import {useEffect,useRef,useState} from 'react';
import type {DatasourceAsset as Asset} from '../../../types/api';
import type {Design,Scope} from './design';
import {designKey,inspect,selectedTypes} from './design';
import {compatible,lastOpened,legacyId,list,maxName,persist,remember,type Library,type Named} from './library';
import {libraryCopy} from './libraryCopy';
import {useI18n} from '../../../i18n/I18nContext';

import type {Deployment} from './deployment';

type Pending={id?:string;plan?:Deployment};
const empty:Design={dimensions:[]};
export function useDesignLibrary(scope:Scope,assets:Asset[],visible:boolean,editable:boolean){
  const {locale}=useI18n();
  const l=libraryCopy(locale);
  const [library,setLibrary]=useState<Library>();
  const [base,setBase]=useState<Named>();
  const [draft,setDraft]=useState<Design>(empty);
  const [name,setName]=useState('');
  const [dirty,setDirty]=useState(false);
  const [saving,setSaving]=useState(false);
  const [conflict,setConflict]=useState(false);
  const [storageError,setError]=useState(false);
  const [invalid,setInvalid]=useState<'duplicate'|'badName'>();
  const [ask,setAsk]=useState<Pending>();
  const [expanded,expand]=useState(()=>window.matchMedia('(min-width: 960px)').matches);
  const nameField=useRef<HTMLInputElement>(null);
  const channel=useRef<BroadcastChannel>();
  const opened=useRef(false);
  const writing=useRef(false);
  const live=useRef(false);
  const seq=useRef(0);
  const key=designKey(scope);
  const rows=library?.rows??[];
  const legacy=base?.id===legacyId;
  const stale=conflict||!!base && !rows.some(x=>x.id===base.id && x.revision===base.revision);
  const title=(row:Named)=>row.id===legacyId?l('legacy'):row.name;

  function load(row?:Named,focus=true){
    setBase(row);setDraft(row??empty);setName(row?.name??'');
    setDirty(false);setConflict(false);setInvalid(undefined);
    if(row)remember(scope,row.id);
    if(focus){
      if(!window.matchMedia('(min-width: 960px)').matches)expand(false);
      requestAnimationFrame(()=>nameField.current?.focus());
    }
  }
  async function refresh(){
    if(writing.current)return;
    const order=++seq.current;
    let result:Library,failed=false;
    try{result=await list(scope)}
    catch{
      failed=true;
      result={rows:[],damaged:false};
      try{const old=compatible(localStorage,scope);if(old)result.rows.push(old)}catch{result.damaged=true}
    }
    if(!live.current||order!==seq.current)return;
    setError(failed);
    if(!failed||!opened.current)setLibrary(result);
    if(!opened.current){
      opened.current=true;
      load(lastOpened(scope,result.rows),false);
    }
  }
  useEffect(()=>{
    live.current=true;
    void refresh();
    const listen=()=>void refresh();
    window.addEventListener('focus',listen);
    if(typeof BroadcastChannel!=='undefined'){
      const bus=new BroadcastChannel(key);
      channel.current=bus;
      bus.onmessage=listen;
    }
    return ()=>{
      live.current=false;seq.current++;
      window.removeEventListener('focus',listen);channel.current?.close();
    };
  },[key]);
  useEffect(()=>{
    if(!visible)setAsk(undefined);
    else if(opened.current)void refresh();
  },[visible]);
  useEffect(()=>{
    if(!dirty&&!saving)return;
    const guard=(event:BeforeUnloadEvent)=>{event.preventDefault();event.returnValue=''};
    // Use the same cancellable environment/logout guard as the SQL editor.
    const leave=(event:Event)=>{
      if(!event.defaultPrevented&&(writing.current||!window.confirm(l('discard')+' '+(name||l('create')))))event.preventDefault();
    };
    window.addEventListener('beforeunload',guard);
    window.addEventListener('bdp-before-leave',leave);
    return ()=>{
      window.removeEventListener('beforeunload',guard);
      window.removeEventListener('bdp-before-leave',leave);
    };
  },[dirty,saving,name,locale]);

  // Older local designs have names only. Establish a baseline on the first matching
  // catalog without marking a change or writing back to the user's library.
  useEffect(()=>{
    if(draft.types || !draft.dimensions.length)return;
    const {input}=inspect(draft,assets,scope.environment);
    if(input)setDraft(current=>current===draft ? {...draft,types:selectedTypes(input,draft.dimensions)} : current);
  },[draft,assets,scope.environment]);

  function changeName(value:string){
    setName(value);setInvalid(undefined);setDirty(true);
  }
  function update(next:Design){setDraft(next);setDirty(true)}
  function switchTo(id?:string,confirmed=false){
    if(writing.current)return;
    if(dirty&&!confirmed){setAsk({id});return}
    setAsk(undefined);
    const row=rows.find(x=>x.id===id);
    if(id&&!row){setConflict(true);return}
    load(row);
  }
  function resume(plan:Deployment,confirmed=false){
    if(!editable||writing.current||scope.environment!==plan.environment||scope.actor!==plan.actor)return;
    const same=(role:'input'|'output')=>{
      const before=plan.draft[role],now=draft[role];
      return before.id===now?.id && before.cluster===now.cluster && before.version===now.version;
    };
    if(base?.id===plan.id && base?.revision===plan.revision && name===plan.name &&
        same('input') && same('output') && JSON.stringify(draft.dimensions)===JSON.stringify(plan.draft.dimensions) &&
        draft.dimensions.every(key=>draft.types?.[key]===plan.draft.types[key]))return;
    if(dirty && !confirmed){setAsk({plan});return}
    const original=plan.id && plan.revision && plan.original ?
      {...plan.draft,...plan.original,id:plan.id,revision:plan.revision}:undefined;
    setAsk(undefined);
    load(original);
    setName(plan.name);
    setDraft(plan.draft);
    setDirty(plan.dirty);
  }
  function duplicate(){
    if(!editable||writing.current)return;
    const stem=name.trim()||l('legacy');
    const names=new Set(rows.map(x=>x.name));
    let next='',i=0;
    do{
      const suffix=' · '+l('copy')+(i?' '+(i+1):'');
      next=stem.slice(0,maxName-suffix.length).replace(/[\uD800-\uDBFF]$/,'')+suffix;
      i++;
    }while(names.has(next));
    changeName(next);setBase(undefined);setConflict(false);
    requestAnimationFrame(()=>{nameField.current?.focus();nameField.current?.select()});
  }
  async function save(){
    if(!editable||writing.current||stale||!dirty)return;
    let reread=false;
    writing.current=true;seq.current++;setSaving(true);
    try{
      const item=await persist(scope,legacy?undefined:base,name,draft,assets);
      if(!live.current)return;
      setLibrary(prev=>({damaged:!!prev?.damaged,rows:[item,...(prev?.rows??[]).filter(x=>x.id!==item.id)]}));
      load(item,false);setError(false);reread=true;
      channel.current?.postMessage('changed');
    }catch(e){
      if(!live.current)return;
      const message=e instanceof Error?e.message:'';
      if(message==='conflict'){setConflict(true);reread=true}
      else if(message==='duplicate'||message==='badName'){setInvalid(message);requestAnimationFrame(()=>nameField.current?.focus())}
      else setError(true);
    }finally{
      writing.current=false;
      if(live.current){setSaving(false);if(reread)void refresh()}
    }
  }
  return {library,base,draft,name,dirty,saving,stale,storageError,invalid,ask,setAsk,expanded,expand,nameField,rows,
    legacy,title,changeName,update,switchTo,resume,duplicate,save,refresh};
}
