import {folderCopy} from './folderCopy';
import {feedback} from './actionFeedback';
import {runCopy} from './runTiming';
import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import { offlineApi as api, PublishDenied } from '../../api/offline';
import { isAbortError, ApiError } from '../../api/client';
import { usePermission } from '../../security/PermissionGate';
import { type Catalog, type Activity, cyclePath } from './model';
import { overlapMessage } from './batchReview';
import { useI18n } from '../../i18n/I18nContext';

const emptyCatalog:Catalog={tasks:[],folders:[],sources:[]};

/** 目錄與執行狀態分開讀取，週期輪詢不覆蓋開發中的草稿。 */
export function useOffline(editing=true) {
  const { t,locale } = useI18n();
  const { grants } = usePermission();
  const [catalog,setCatalog] = useState<Catalog>();
  const [activity,setActivity] = useState<Activity>({runs:[],workers:[],batches:[],workerState:'loading',runtimeState:'loading'});
  const [rejection,setRejection]=useState<PublishDenied>();
  const [busy,setBusy] = useState(false);
  const [runRefresh,setRunRefresh]=useState(0);
  const [runState,setRunState]=useState<'loading'|'ready'|'error'>('loading');
  const [loading,setLoading] = useState(true);
  const [error,changeError] = useState('');
  const [readFailed,failRead]=useState(false);
  const [selected,setSelected]=useState(0);
  const context=useRef({});
  const [cyclePublishId,setCyclePublishId] = useState<number>();
  const [cycle,setCycle] = useState<ReturnType<typeof cyclePath>>([]);
  const [slotIssue,setSlotIssue]=useState<number>();
  const openSlotSettings=useRef<(consumer:number)=>void>();
  const setError = useCallback((message:string) => { changeError(message); setCycle([]); setCyclePublishId(undefined); setSlotIssue(undefined); }, []);
  const [message,setMessage] = useState('');
  // A response for an earlier tab must not become a diagnostic on the next one.
  const selectTask=useCallback((key:number)=>setSelected(key),[]);
  useLayoutEffect(()=>{
    context.current={};
    setError('');setMessage('');
  },[selected,editing,setError]);
  const [auto,setAuto] = useState(true);
  const reads = useRef({catalog:0,activity:0});
  const live = useRef(true);
  const report = useCallback((e:unknown,kind:'trial'|'read'|'action'='read',publishId?:number) => {
    if (isAbortError(e) || !live.current) return;
    const overlap=overlapMessage(e,locale);
    if(overlap){setError(overlap);return;}
    if(e instanceof ApiError && e.code==='DEPENDENCY_SLOT_MISMATCH'){
      const d=e.details as {upstreamId?:number,downstreamId?:number,bizTime?:number,zone?:string}|undefined;
      if(d && [d.upstreamId,d.downstreamId,d.bizTime].every(n=>typeof n==='number' && Number.isSafeInteger(n) && n>0)
          && typeof d.zone==='string' && d.zone.length<=80){
        try{
          const when=new Intl.DateTimeFormat(locale,{timeZone:d.zone,dateStyle:'medium',timeStyle:'medium'}).format(d.bizTime);
          setError(t('off.slotMismatch',{up:d.upstreamId!,down:d.downstreamId!,time:when+' ('+d.zone+')'}));
          setSlotIssue(d.downstreamId);
          return;
        }catch{/* A browser may not know the server's time zone. */}
      }
      setError(t('off.slotCheck'));
      return;
    }
    const hints={CLUSTER_IDENTITY_UNAVAILABLE:'ux.srIdentity',SOURCE_REQUIRED:'ux.noSource',SOURCE_NOT_VERIFIED:'ux.srcInvalid',SOURCE_UNMAPPED:'ux.unmapped',INVALID_SOURCE:'ux.noSource',SOURCE_CONFLICT:'ux.srcConflict'} as const;
    const code=e instanceof ApiError ? e.code : undefined;
    if(code==='INVALID_FOLDER'){setError(folderCopy[locale].missing);return;}
    const hint=code && Object.prototype.hasOwnProperty.call(hints,code) ? hints[code as keyof typeof hints] : undefined;
    const text=feedback[locale];
    setSlotIssue(undefined);
    const trial=!(e instanceof ApiError)?runCopy[locale].wholeUnknown:
      code==='INVALID_EDITOR_SQL'||code==='UNSUPPORTED_SQL'?text.invalid:text.denied;
    changeError(hint?t(hint):code==='DAG_CYCLE_DETECTED'?text.cycle:code==='STALE_REVISION'?text.stale:
      kind==='trial'?trial:kind==='read'?text.read:text.failed);
    setCyclePublishId(e instanceof ApiError && e.status===409 && e.code==='DAG_CYCLE_DETECTED' ? publishId : undefined);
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
    if(manual){
      setRunRefresh(value=>value+1);
      setRunState('loading');
    }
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
        Promise.all([api.runs(),api.batches()]).then(([runs,batches])=>{
          if(current()){update({runs,batches});setRunState('ready')}
        }).catch(e=>{
          if(current()&&!isAbortError(e)){setRunState('error');failRead(true)}
        }),
      ]);
    } finally { if (current()) polling.current = false; }
  }, [grants]);
  const refresh = useCallback(async () => {
    const seq = ++reads.current.catalog;
    const activityRead = refreshActivity(true);
    setLoading(true);
    failRead(false);
    try {
      const [tasks,folders,sources] = grants.has('scheduler:task:view')
        ? await Promise.all([api.tasks(),api.folders(),api.sources().catch(()=>null)]) : [[],[],[]];
      if (seq !== reads.current.catalog || !live.current) return;
      setCatalog({tasks,folders,sources:sources??[],sourceError:sources===null});
      return sources;
    } catch (e) { if (seq === reads.current.catalog && live.current && !isAbortError(e)) failRead(true); }
    finally { await activityRead; if (seq === reads.current.catalog && live.current) setLoading(false); }
  }, [grants,refreshActivity]);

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

  async function execute(action:()=>Promise<unknown>, reload = true, trial = false, publishId?:number) {
    if (busy) return;
    const origin=context.current;
    const trigger = document.activeElement;
    setError(''); setMessage(''); setBusy(true);
    try {
      const changed=await action();
      if (!live.current) return;
      if (reload && changed!==false) {
        if(origin===context.current)setMessage(t('off.applied'));
        await refresh();
      }
    } catch (e) {
      if(e instanceof PublishDenied && live.current)setRejection(e);
      else if(origin===context.current)report(e,trial?'trial':reload?'action':'read',publishId);
      if(origin!==context.current)return;
      if (e instanceof ApiError && e.status===403 && e.code==='CLUSTER_IDENTITY_UNAVAILABLE') {
        requestAnimationFrame(()=>{
          if (!live.current || context.current!==origin || document.activeElement!==document.body) return;
          const target = trigger instanceof HTMLButtonElement && trigger.isConnected && !trigger.disabled
            ? trigger : document.querySelector<HTMLElement>('[data-testid="offline-action-error"]');
          if (target?.getClientRects().length) target.focus();
        });
      }
    }
    finally { if (live.current) setBusy(false); }
  }
  return {selectTask,slotIssue,openSlotSettings,runState,runRefresh,readFailed,clearRead:()=>failRead(false),
    rejection:editing&&selected===rejection?.taskId?rejection:undefined,clearRejection:()=>setRejection(undefined),
    // Dismissing a read error cannot certify an empty catalog. Activity is independent.
    ...(catalog??emptyCatalog),catalogReady:!!catalog && !catalog.sourceError,...activity,auto,setAuto,refresh,execute,loading,busy,message,error,cycle,cyclePublishId,setError,report};
}
export type Workspace = ReturnType<typeof useOffline>;
