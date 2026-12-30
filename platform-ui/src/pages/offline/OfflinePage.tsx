import {WorkspaceVisible} from '../../hooks/useVisibleOverlay';
import {ModuleBoundary} from '../../components/ModuleBoundary';
import { lazy, useEffect, useState } from 'react';
import { Braces, CircuitBoard, RefreshCw, X } from 'lucide-react';
import { useI18n } from '../../i18n/I18nContext';
import { usePermission } from '../../security/PermissionGate';
import type { AuthUser, DatasourceAsset } from '../../types/api';
import { useOffline } from './useOffline';
import './offline.css';

const Studio = lazy(() => import('./Studio'));
const Operations = lazy(() => import('./Operations'));

/** 環境變更由 App 重新掛載，站內頁籤保留已開啟且未儲存的編輯緩衝。 */
export default function OfflinePage({active=true,user,env,datasources,target,find,integrate,recovery,scope}: {active?:boolean;recovery?:React.MutableRefObject<import('./Studio').Recovery|undefined>;scope?:string;integrate?:()=>void;find?:()=>void;target?:{id:number;source?:import('./model').Source};user: AuthUser; env: string; datasources: DatasourceAsset[]}) {
  const { t } = useI18n();
  const { has } = usePermission();
  const studio = has('tab:scheduler:task') && has('scheduler:task:view');
  const ops = has('tab:scheduler:instance') && has('scheduler:instance:view');
  const [editing,setEditing] = useState(studio);
  const data = useOffline();
  const [selection,select]=useState(target);
  const [visited,setVisited]=useState(!editing);
  useEffect(()=>{if(!editing)setVisited(true);},[editing]);
  useEffect(()=>{if(target && studio){select(target);setEditing(true);}},[target,studio]);
  return <section className="bd-work space-y-3" data-testid="offline-page">
    <header className="bd-row" data-operations={ops && !editing}>
      {studio && <button className="bd-btn" aria-pressed={editing} onClick={() => setEditing(true)}>
        <Braces size={16}/>{t('ux.batchDev')}</button>}
      {integrate && <button className="bd-btn" onClick={integrate}>{t('ux.integrate')}</button>}
      {ops && <button className="bd-btn" aria-pressed={!editing} onClick={() => setEditing(false)}>
        <CircuitBoard size={16}/>{t('off.ops')}</button>}
      <div className="flex-1"/>
      <label className="bd-row bd-muted" title={t('ux.pollHint')}><input type="checkbox" aria-description={t('ux.pollHint')} checked={data.auto} onChange={e => data.setAuto(e.target.checked)}/>
        {t('ux.pollActive')}</label>
      <button className="bd-btn" aria-label={t('common.refresh')} title={t('common.refresh')} disabled={data.busy || data.loading} onClick={data.refresh}>
        <RefreshCw size={14} className={data.loading || data.busy ? 'animate-spin' : ''}/>{t('common.refresh')}
      </button>
    </header>
    {data.sourceError && <div role="alert" className="bd-row bd-error">{t('ux.srcError')}<button className="bd-btn" disabled={data.loading} onClick={data.refresh}>{t('common.retry')}</button></div>}
    {data.loading && <div className="bd-muted bd-row" role="status"><RefreshCw size={14} className="animate-spin"/>{t('common.loading')}</div>}
    {data.error ? <div className="bd-row bd-error" role="alert" tabIndex={-1} data-testid="offline-action-error"><div className="flex-1">
        {data.error}
        {!!data.cycle.length && <ol className="bd-row mt-1">
          {data.cycle.map(({id,name},index) => <li key={index} className="bd-row">
            {index>0 && <span aria-hidden="true" className="font-bold text-rose-600">→</span>}
            <span className="rounded border border-rose-400 px-2 font-mono">{name} · #{id}</span>
          </li>)}
        </ol>}
      </div>
      <button className="bd-btn" onClick={data.refresh} disabled={data.loading}>{t('common.retry')}</button>
      <button aria-label={t('common.close')} onClick={() => data.setError('')}><X size={15}/></button></div>
      : data.message && <p role="status" className="bd-badge ok">{data.message}</p>}
    <>
      {studio && <div className="bd-studio-host" hidden={!editing}><WorkspaceVisible.Provider value={active&&editing}><ModuleBoundary><Studio recovery={recovery} scope={scope} userId={user.id} find={find} target={selection} data={data} actor={user.username}
        storageKey={env + '/' + user.id} datasources={datasources}/></ModuleBoundary></WorkspaceVisible.Provider></div>}
      {ops && (visited || !editing) && <div hidden={editing}><WorkspaceVisible.Provider value={active&&!editing}><ModuleBoundary back={studio?()=>setEditing(true):undefined}><Operations data={data} edit={studio ? id=>{select({id});setEditing(true)} : undefined}/></ModuleBoundary></WorkspaceVisible.Provider></div>}
    </>
  </section>;
}
