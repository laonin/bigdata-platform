import { useCallback, useEffect, useRef, useState } from 'react';
import { offlineApi as api, PublishDenied } from '../../api/offline';
import { isAbortError, ApiError } from '../../api/client';
import { usePermission } from '../../security/PermissionGate';
import { type Catalog, type Activity, cyclePath, errorText } from './model';
import { overlapMessage } from './batchReview';
import { useI18n } from '../../i18n/I18nContext';

/** 目錄與執行狀態分開讀取，週期輪詢不覆蓋開發中的草稿。 */
export function useOffline() {
  const { t,locale } = useI18n();
  const { grants } = usePermission();
  const [catalog,setCatalog] = useState<Catalog>({tasks:[],folders:[],sources:[]});
  const [activity,setActivity] = useState<Activity>({runs:[],workers:[],batches:[],workerState:'loading',runtimeState:'loading'});
  const [rejection,setRejection]=useState<PublishDenied>();
  const [busy,setBusy] = useState(false);
  const [loading,setLoading] = useState(true);
  const [error,changeError] = useState('');
  const [cycle,setCycle] = useState<ReturnType<typeof cyclePath>>([]);
  const setError = useCallback((message:string) => { changeError(message); setCycle([]); }, []);
  const [message,setMessage] = useState('');
  const [auto,setAuto] = useState(true);
  const reads = useRef({catalog:0,activity:0});
  const live = useRef(true);
  const report = useCallback((e:unknown) => {
    if (isAbortError(e) || !live.current) return;
    const overlap=overlapMessage(e,locale);
    if(overlap){setError(overlap);return;}
    const hints={CLUSTER_IDENTITY_UNAVAILABLE:'ux.srIdentity',SOURCE_REQUIRED:'ux.noSource',SOURCE_NOT_VERIFIED:'ux.srcInvalid',SOURCE_UNMAPPED:'ux.unmapped',INVALID_SOURCE:'ux.noSource',SOURCE_CONFLICT:'ux.srcConflict'} as const;
    const hint=e instanceof ApiError && e.code ? hints[e.code as keyof typeof hints] : undefined;
    changeError(hint?t(hint):e instanceof ApiError ? [e.code,e.message].join(' ') : errorText(e));
    setCycle(e instanceof ApiError && e.code === 'DAG_CYCLE_DETECTED' ? cyclePath(e.details) : []);
  },[t,locale,setError]);
  const polling = useRef(false);
  const refreshActivity = useCallback(async (manual = false) => {
    const seq = ++reads.current.activity;
    if (!grants.has('scheduler:instance:view')) {
      polling.current = false;
      setActivity({runs:[],workers:[],batches:[]});
      return;
    }
    polling.current = true;
    const current = () => live.current && seq === reads.current.activity;
    const update = (fields:Partial<Activity>) => {
      if (current()) setActivity(previous => ({...previous,...fields}));
    };
    // The runtime flag belongs to this server. Platform reports remain useful even
    // when local dispatch or the other activity endpoints are unavailable.
    if (manual) setActivity(previous => ({...previous,
      workerState: previous.workerState==='ready' ? 'ready' : 'loading',
      runtimeState: previous.runtimeState==='ready' ? 'ready' : 'loading',
    }));
    try {
      await Promise.all([
        api.workers().then(workers => {
          if (!Array.isArray(workers)) throw new Error('Invalid worker list');
          update({workers,workerState:'ready'});
        }).catch(() => update({workers:[],workerState:'error'})),
        api.runtime().then(runtime => {
          const enabled = runtime?.enabled;
          if (typeof enabled !== 'boolean') throw new Error('Invalid scheduler flag');
          update({enabled,runtimeState:'ready'});
        }).catch(() => update({enabled:undefined,runtimeState:'error'})),
        Promise.all([api.runs(),api.batches()]).then(([runs,batches]) => update({runs,batches}))
          .catch(e => { if (current()) report(e); }),
      ]);
    } finally { if (current()) polling.current = false; }
  }, [grants,report]);
  const refresh = useCallback(async () => {
    const seq = ++reads.current.catalog;
    const activityRead = refreshActivity(true);
    setLoading(true);
    setError('');
    try {
      const [tasks,folders,sources] = grants.has('scheduler:task:view')
        ? await Promise.all([api.tasks(),api.folders(),api.sources().catch(()=>null)]) : [[],[],[]];
      if (seq !== reads.current.catalog || !live.current) return;
      setCatalog({tasks,folders,sources:sources??[],sourceError:sources===null});
      return sources;
    } catch (e) { if (seq === reads.current.catalog) report(e); }
    finally { await activityRead; if (seq === reads.current.catalog && live.current) setLoading(false); }
  }, [grants,refreshActivity,report]);

  useEffect(() => {
    live.current = true;
    void refresh();
    return () => { live.current = false; reads.current.catalog++; reads.current.activity++; };
  }, [refresh]);
  useEffect(() => {
    if (!auto) return;
    const timer = window.setInterval(() => { if (!polling.current && !document.hidden && !busy && !document.querySelector('[data-testid=offline-page]')?.closest('[hidden]')) void refreshActivity(); },5000);
    return () => window.clearInterval(timer);
  },[auto,busy,refreshActivity]);

  async function execute(action:()=>Promise<unknown>, reload = true) {
    if (busy) return;
    const trigger = document.activeElement;
    setError(''); setMessage(''); setBusy(true);
    try {
      const changed=await action();
      if (!live.current) return;
      if (reload && changed!==false) {
        setMessage(t('off.applied'));
        await refresh();
      }
    } catch (e) {
      if(e instanceof PublishDenied && live.current)setRejection(e);
      else report(e);
      if (e instanceof ApiError && e.status===403 && e.code==='CLUSTER_IDENTITY_UNAVAILABLE') {
        requestAnimationFrame(()=>{
          if (!live.current || document.activeElement!==document.body) return;
          const target = trigger instanceof HTMLButtonElement && trigger.isConnected && !trigger.disabled
            ? trigger : document.querySelector<HTMLElement>('[data-testid="offline-action-error"]');
          if (target?.getClientRects().length) target.focus();
        });
      }
    }
    finally { if (live.current) setBusy(false); }
  }
  return {rejection,clearRejection:()=>setRejection(undefined),...catalog,...activity,auto,setAuto,refresh,execute,loading,busy,message,error,cycle,setError,report};
}
export type Workspace = ReturnType<typeof useOffline>;
