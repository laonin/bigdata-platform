import {feedback} from './actionFeedback';
import {WorkspaceVisible} from '../../hooks/useVisibleOverlay';
import {ModuleBoundary} from '../../components/ModuleBoundary';
import { lazy, useEffect, useState } from 'react';
import { Braces, CircuitBoard, RefreshCw, X } from 'lucide-react';
import { useI18n } from '../../i18n/I18nContext';
import { usePermission } from '../../security/PermissionGate';
import type { AuthUser, DatasourceAsset } from '../../types/api';
import { useOffline } from './useOffline';
import './offline.css';

import type {IntegrationProps} from './integration/Integration';
const Integration=lazy(()=>import('./integration/Integration'));
const Studio = lazy(() => import('./Studio'));
const Operations = lazy(() => import('./Operations'));

/** 環境變更由 App 重新掛載，站內頁籤保留已開啟且未儲存的編輯緩衝。 */
export default function OfflinePage({active=true,user,env,datasources,target,find,integration,changeView,recovery,scope}: {active?:boolean;recovery?:React.MutableRefObject<import('./Studio').Recovery|undefined>;scope?:string;integration?:IntegrationProps;changeView?:(design:boolean)=>void;find?:()=>void;target?:{id:number;source?:import('./model').Source};user: AuthUser; env: string; datasources: DatasourceAsset[]}) {
  const { t,formatDateTime,locale } = useI18n();
  const words=feedback[locale];
  const { has } = usePermission();
  const studio = has('tab:scheduler:task') && has('scheduler:task:view');
  const ops = has('tab:scheduler:instance') && has('scheduler:instance:view');
  const [batch,setEditing]=useState(studio);
  const design=!!integration?.visible;
  const editing=batch&&!design;
  const [built,setBuilt]=useState(false);
  useEffect(()=>{if(design)setBuilt(true)},[design]);
  function choose(batch:boolean){changeView?.(false);setEditing(batch)}
  const data = useOffline(editing);
  const denial=data.rejection;
  const [selection,select]=useState(target);
  const [visited,setVisited]=useState(!batch);
  useEffect(()=>{if(!batch)setVisited(true);},[batch]);
  useEffect(()=>{if(target && studio){select(target);setEditing(true);}},[target,studio]);
  return <section className="bd-work space-y-3" data-testid="offline-page">
    <header className="bd-row" data-integration={design} data-operations={ops && !editing && !design}>
      {studio && <button className="bd-btn" aria-pressed={editing} onClick={() => choose(true)}>
        <Braces size={16}/>{t('ux.batchDev')}</button>}
      {integration && <button data-testid="stream-tab" className="bd-btn" aria-pressed={design} onClick={()=>changeView?.(true)}>{t('ux.integrate')}</button>}
      {ops && <button className="bd-btn" aria-pressed={!batch&&!design} onClick={() => choose(false)}>
        <CircuitBoard size={16}/>{t('off.ops')}</button>}
      {!design && <><div className="flex-1"/>
      <label className="bd-row bd-muted" title={t('ux.pollHint')}><input type="checkbox" aria-description={t('ux.pollHint')} checked={data.auto} onChange={e => data.setAuto(e.target.checked)}/>
        {t('ux.pollActive')}</label>
      <button className="bd-btn" aria-label={t('common.refresh')} title={t('common.refresh')} disabled={data.busy || data.loading} onClick={data.refresh}>
        <RefreshCw size={14} className={data.loading || data.busy ? 'animate-spin' : ''}/>{t('common.refresh')}
      </button></>}
    </header>
    {!design && <>
    {data.sourceError && <div role="alert" className="bd-row bd-error">{t('ux.srcError')}<button className="bd-btn" disabled={data.loading} onClick={data.refresh}>{words.status}</button></div>}
    {data.readFailed && <div role="alert" className="bd-row bd-error" data-testid={data.error||denial?'offline-refresh-error':'offline-action-error'}>
      <span className="min-w-0 flex-1">{words.read}</span>
      <button className="bd-btn" disabled={data.loading||data.busy} onClick={data.refresh}>{words.status}</button>
      <button aria-label={t('common.close')} onClick={data.clearRead}><X size={15}/></button>
    </div>}
    {data.loading && <div className="bd-muted bd-row" role="status"><RefreshCw size={14} className="animate-spin"/>{t('common.loading')}</div>}
    {studio && denial && has('scheduler:task:publish') && data.tasks.some(task=>task.id===denial.taskId) &&
      <div className="bd-row bd-error" role="alert" tabIndex={-1} data-testid="offline-action-error">
        <span className="flex-1 min-w-0 break-words">{t('ux.lastDenied')} · #{denial.taskId} r{denial.revision} · {formatDateTime(denial.occurredAt)} · 403
          {' · '}{t(denial.code==='CLUSTER_IDENTITY_UNAVAILABLE'?'ux.srIdentity':denial.code==='WORKER_FORBIDDEN'?'ux.workerCheck':'ux.checkPublish')}
          {denial.requestId && <small className="block select-all">{denial.requestId}</small>}
        </span>
        <button aria-label={t('common.close')} onClick={data.clearRejection}><X size={15}/></button>
      </div>}
    {data.error ? <div className="bd-row bd-error" role="alert" tabIndex={-1} data-testid={denial?"offline-refresh-error":"offline-action-error"}><div className="min-w-0 flex-1">
        {data.error}
        {!!data.cycle.length && <ol className="bd-row mt-1">
          {data.cycle.map(({id,name},index) => <li key={index} className="bd-row">
            {index>0 && <span aria-hidden="true" className="font-bold text-rose-600">→</span>}
            <span className="rounded border border-rose-400 px-2 font-mono">{name} · #{id}</span>
          </li>)}
        </ol>}
      </div>
      {editing && data.slotIssue!==undefined
        ? <button className="bd-btn" data-testid="open-slot-settings" disabled={data.busy}
            onClick={()=>data.openSlotSettings.current?.(data.slotIssue!)}>{t('off.basic')}</button>
        : !data.readFailed && <button className="bd-btn" onClick={data.refresh} disabled={data.loading||data.busy}>{words.status}</button>}
      <button aria-label={t('common.close')} onClick={() => data.setError('')}><X size={15}/></button></div>
      : data.message && <p role="status" className="bd-badge ok">{data.message}</p>}
    </>}
    {integration && (built||design) && <div hidden={!design}><WorkspaceVisible.Provider value={active&&design}><ModuleBoundary>
      <Integration key={scope} {...integration} visible={active&&design}/>
    </ModuleBoundary></WorkspaceVisible.Provider></div>}
    <>
      {studio && <div className="bd-studio-host" hidden={!editing}><WorkspaceVisible.Provider value={active&&editing}><ModuleBoundary><Studio recovery={recovery} scope={scope} userId={user.id} find={find} target={selection} data={data} actor={user.username}
        storageKey={env + '/' + user.id} datasources={datasources}/></ModuleBoundary></WorkspaceVisible.Provider></div>}
      {ops && (visited || !batch) && <div hidden={batch||design}><WorkspaceVisible.Provider value={active&&!batch&&!design}><ModuleBoundary back={studio?()=>choose(true):undefined}><Operations data={data} edit={studio ? id=>{select({id});choose(true)} : undefined}/></ModuleBoundary></WorkspaceVisible.Provider></div>}
    </>
  </section>;
}
