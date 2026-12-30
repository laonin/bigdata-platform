import { useCallback, useEffect, useRef, useState } from 'react';
import { offlineApi as api } from '../../api/offline';
import { isAbortError, ApiError } from '../../api/client';
import { usePermission } from '../../security/PermissionGate';
import { type Catalog, type Activity, cyclePath, errorText } from './model';
import { useI18n } from '../../i18n/I18nContext';

/** 目錄與執行狀態分開讀取，週期輪詢不覆蓋開發中的草稿。 */
export function useOffline() {
  const { t } = useI18n();
  const { grants } = usePermission();
  const [catalog,setCatalog] = useState<Catalog>({tasks:[],folders:[],sources:[]});
  const [activity,setActivity] = useState<Activity>({runs:[],workers:[],batches:[]});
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
    const hints={SOURCE_REQUIRED:'ux.noSource',SOURCE_NOT_VERIFIED:'ux.srcInvalid',SOURCE_UNMAPPED:'ux.unmapped',INVALID_SOURCE:'ux.noSource',SOURCE_CONFLICT:'ux.srcConflict'} as const;
    const hint=e instanceof ApiError && e.code ? hints[e.code as keyof typeof hints] : undefined;
    changeError(hint?t(hint):e instanceof ApiError ? [e.code,e.message].join(' ') : errorText(e));
    setCycle(e instanceof ApiError && e.code === 'DAG_CYCLE_DETECTED' ? cyclePath(e.details) : []);
  },[t]);
  const refreshActivity = useCallback(async () => {
    const seq = ++reads.current.activity;
    const view = grants.has('scheduler:instance:view');
    try {
      const [runs,workers,batches,runtime] = await Promise.all([
        view ? api.runs() : [], view ? api.workers() : [], view ? api.batches() : [],view ? api.runtime() : undefined,
      ]);
      if (seq === reads.current.activity && live.current) setActivity({runs,workers,batches,enabled:runtime?.enabled});
    } catch (e) { if (seq === reads.current.activity) report(e); }
  }, [grants,report]);
  const refresh = useCallback(async () => {
    const seq = ++reads.current.catalog;
    setLoading(true);
    setError('');
    try {
      const [tasks,folders,sources] = grants.has('scheduler:task:view')
        ? await Promise.all([api.tasks(),api.folders(),api.sources().catch(()=>null)]) : [[],[],[]];
      if (seq !== reads.current.catalog || !live.current) return;
      setCatalog({tasks,folders,sources:sources??[],sourceError:sources===null});
      await refreshActivity();
      return sources;
    } catch (e) { if (seq === reads.current.catalog) report(e); }
    finally { if (seq === reads.current.catalog && live.current) setLoading(false); }
  }, [grants,refreshActivity,report]);

  useEffect(() => {
    live.current = true;
    void refresh();
    return () => { live.current = false; reads.current.catalog++; reads.current.activity++; };
  }, [refresh]);
  useEffect(() => {
    if (!auto) return;
    const timer = window.setInterval(() => { if (!document.hidden && !busy && !document.querySelector('[data-testid=offline-page]')?.closest('[hidden]')) void refreshActivity(); },5000);
    return () => window.clearInterval(timer);
  },[auto,busy,refreshActivity]);

  async function execute(action:()=>Promise<unknown>, reload = true) {
    if (busy) return;
    setError(''); setMessage(''); setBusy(true);
    try {
      const changed=await action();
      if (!live.current) return;
      if (reload && changed!==false) {
        setMessage(t('off.applied'));
        await refresh();
      }
    } catch (e) { report(e); }
    finally { if (live.current) setBusy(false); }
  }
  return {...catalog,...activity,auto,setAuto,refresh,execute,loading,busy,message,error,cycle,setError,report};
}
export type Workspace = ReturnType<typeof useOffline>;
