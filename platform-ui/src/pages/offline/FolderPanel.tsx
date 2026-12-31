import {useRef,useState} from 'react';
import {ApiError} from '../../api/client';
import {offlineApi as api} from '../../api/offline';
import {ConfirmDialog} from '../../components/ConfirmDialog';
import {WorkbenchDrawer} from '../../components/WorkbenchDrawer';
import {useI18n} from '../../i18n/I18nContext';
import {usePermission} from '../../security/PermissionGate';
import type {Folder} from './model';
import type {Workspace} from './useOffline';
import {folderCopy} from './folderCopy';

// ID 0 represents the root and is never a mutable row. Invalid ancestry cannot be a target.
export function folderPath(id:number,folders:Map<number,Folder>,exclude?:number){
  const path:Folder[]=[];
  const seen=new Set<number>();
  while(id){
    const item=folders.get(id);
    if(!item || id===exclude || seen.has(id))return;
    path.push(item);
    seen.add(id);
    id=item.parentId;
  }
  return path.reverse();
}

export function FolderPanel({folder,catalog,dirty,close,done}:{
  folder:Folder; catalog:Workspace; dirty:boolean; close:()=>void; done:(id:number)=>void;
}){
  const {t,locale}=useI18n();
  const text=folderCopy[locale];
  const {act}=usePermission();
  const adding=!folder.id;
  const canMove=act('scheduler:task:edit'), canDelete=act('scheduler:task:delete');
  const [confirm,setConfirm]=useState(false);
  const [name,setName]=useState('');
  // Preserve the reviewed destination's parent as well as the source's parent.
  const [target,choose]=useState<Pick<Folder,'id'|'parentId'>|undefined>(()=>
    adding?{id:folder.parentId,parentId:catalog.folders.find(f=>f.id===folder.parentId)?.parentId??0}:undefined);
  const [error,setError]=useState<'duplicate'|'occupied'|'stale'|'failed'|'denied'>();
  const selector=useRef<HTMLSelectElement>(null), input=useRef<HTMLInputElement>(null);
  const pending=useRef(false);
  const byId=new Map(catalog.folders.map(f=>[f.id,f]));
  const root=t('off.root');
  const label=(path:Folder[])=>[root,...path.map(f=>f.name+' #'+f.id)].join(' / ');
  const path=folderPath(folder.id,byId);
  const stale=!adding && (!path || byId.get(folder.id)?.parentId!==folder.parentId);
  const choices=[{id:0,name:root,parentId:0},...catalog.folders].flatMap(f=>{
    const chain=folderPath(f.id,byId,folder.id);
    return !chain || (!adding && f.id===folder.parentId)?[]:[{...f,label:label(chain)}];
  });
  const selected=choices.find(f=>f.id===target?.id && f.parentId===target.parentId);
  const occupied=dirty || catalog.folders.some(f=>f.parentId===folder.id) ||
    catalog.tasks.some(task=>task.draft.folderId===folder.id);
  const problem=stale || (target && !selected)?'stale':error;
  const disabled=catalog.busy || catalog.loading || !!problem;
  const duplicate=selected && catalog.folders.some(f=>f.parentId===selected.id && f.name===(adding?name.trim():folder.name));

  async function write(remove:boolean){
    if(disabled || pending.current || (adding && !act('scheduler:task:create')))return;
    if(remove ? adding || !canDelete || occupied : (!adding && !canMove) || !selected || duplicate || (adding && !name.trim()))return;
    pending.current=true;
    let follow:number|undefined;
    try{
      await catalog.execute(async()=>{
        try{
          if(remove){
            await api.deleteFolder(folder);
            follow=folder.parentId;
          }else if(selected){
            const saved=adding?await api.folder(selected.id,name.trim()):await api.moveFolder(folder,selected.id,selected.parentId);
            follow=saved.id;
          }
        }catch(e){
          const code=e instanceof ApiError?e.code:undefined;
          setError(code==='FOLDER_EXISTS'?'duplicate':code==='FOLDER_NOT_EMPTY'?'occupied':
            ['FOLDER_CHANGED','FOLDER_CYCLE','INVALID_FOLDER'].includes(code??'')?'stale':
            e instanceof ApiError && e.status===403?'denied':'failed');
          setConfirm(false);
          return false;
        }
      });
      if(follow!==undefined)done(follow);
    }finally{pending.current=false;}
  }
  if(adding?!act('scheduler:task:create'):!canMove&&!canDelete)return null;
  return <WorkbenchDrawer title={adding?t('off.newFolder'):text.manage} initialFocusRef={adding?input:selector}
    close={()=>{if(!pending.current)close()}}>
    {!adding && <p className="break-words"><span className="bd-muted block">{text.path}</span>
      {path?label(path):folder.name+' #'+folder.id}</p>}
    {problem && <div role="alert" className="space-y-2">
      <p className="bd-error">{text[problem]}</p>
      <button type="button" className="bd-btn" data-testid="folder-refresh" disabled={catalog.busy||catalog.loading}
        onClick={()=>{close();void catalog.refresh()}}>{text.reload}</button>
    </div>}
    {(adding || canMove) && <>
      <label className="bd-label">{adding?t('off.folder'):text.to}
        <select data-testid="folder-target" ref={selector} value={selected?.id??''} disabled={disabled}
          onChange={e=>choose(choices.find(f=>String(f.id)===e.target.value))}>
          <option value="" disabled>{text.choose}</option>
          {choices.map(f=><option key={f.id} value={f.id}>{f.label}</option>)}
        </select>
      </label>
      {adding?<label className="bd-label">{t('off.name')}
        <input ref={input} value={name} maxLength={128} disabled={disabled} onChange={e=>setName(e.target.value)}/>
      </label>:<div>
        {selected && <p className="break-words">{text.to} · {selected.label}</p>}
        <p className="bd-muted">{text.impact}</p>
      </div>}
      {duplicate && <p role="alert" className="bd-error">{text.duplicate}</p>}
      <button className="bd-btn primary" type="button" data-testid="folder-apply"
        disabled={disabled || !selected || !!duplicate || (adding && !name.trim())} onClick={()=>void write(false)}>
        {adding?t('common.save'):text.move}
      </button>
    </>}
    {!adding && canDelete && <div className="border-t pt-4 space-y-2">
      <button className="bd-btn danger" type="button" data-testid="folder-delete" disabled={disabled || occupied}
        onClick={()=>setConfirm(true)}>{text.remove}</button>
      {occupied && <p data-testid="folder-occupied" className="bd-muted">{dirty?text.local:text.occupied}</p>}
    </div>}
    <ConfirmDialog open={confirm} title={text.remove}
      description={<><span className="block break-all">{folder.name} #{folder.id}</span>{text.confirm}</>}
      cancelLabel={t('common.cancel')} closeLabel={t('common.close')} confirmLabel={text.remove}
      busy={catalog.busy} confirmDisabled={disabled||occupied} onCancel={()=>setConfirm(false)} onConfirm={()=>void write(true)}/>
  </WorkbenchDrawer>;
}
