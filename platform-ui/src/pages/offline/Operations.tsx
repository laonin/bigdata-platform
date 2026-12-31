import {slotWait,waitingOffSchedule} from './slotWait';
import {RunRecovery} from './RunRecovery';
import {RunClock,clockCopy} from './RunClock';
import {RunSummary} from './RunSummary';
import {ReplayRisk} from './ReplayRisk';
import {Neighbors} from './Neighbors';
import {ModuleBoundary} from '../../components/ModuleBoundary';
import { lazy, useLayoutEffect, useRef, useState } from 'react';
import {matchesRun,useInstancePages} from './instancePages';
import {instancePageCopy} from './instancePageCopy';
import { offlineApi as api } from '../../api/offline';
import { batchReview } from './batchReview';
import { useI18n } from '../../i18n/I18nContext';
import { usePermission } from '../../security/PermissionGate';
import { WorkbenchDrawer } from '../../components/WorkbenchDrawer';
import { ConfirmDialog } from '../../components/ConfirmDialog';
import { BackfillWizard, type WizardTarget } from './BackfillWizard';
import { Readiness } from './Readiness';
import { RunLogs } from './RunLogs';
import { Overview, WorkerList } from './Overview';
import { ended, failed, tone, type Batch, type Task, type Run, type Version } from './model';
import type { Workspace } from './useOffline';

const DagCanvas = lazy(() => import('./DagCanvas'));
type View = 'overview'|'tasks'|'instances'|'dag'|'batch'|'workers'|'failed';
const batchOperations = {pause:'off.pause',resume:'off.resume',retry:'off.retryFailed',cancel:'common.cancel'} as const;

/** 集中管理運維分頁、歷史分頁游標與批次操作，使用目前環境授權控制操作入口。 */
export default function Operations({data,edit}: {data:Workspace;edit?:(id:number)=>void}) {
  const { t, formatDateTime, locale } = useI18n();
  const batchWords=batchReview[locale];
  const { act,has } = usePermission();
  const [view,setView] = useState<View>('overview');
  const [query,setQuery] = useState('');
  const [filter,setFilter] = useState('');
  const [scope,setScope]=useState<{label:string;items:Run[]}>();
  const [batchId,setBatchId] = useState(0);
  const [wizard,setWizard] = useState<WizardTarget>();
  const [detail,setDetail] = useState<{taskId:number;runId?:number}>();
  const [versions,setVersions] = useState<{owner:typeof detail;entry?:Version}>();
  const [confirmation,confirm] = useState<{title:string;description:React.ReactNode;action?:string;dismiss?:string;apply:()=>Promise<unknown>}>();
  const words=instancePageCopy[locale];
  const listing=view==='instances'||view==='failed';
  const term=useRef<HTMLInputElement>(null);
  const scroll=useRef<HTMLDivElement>(null);
  const pager=useInstancePages(data,listing&&!scope,JSON.stringify([view,query,filter,batchId,!!scope]));
  const {all}=pager;
  const catalog=new Map(data.tasks.map(task=>[task.id,task]));
  const label=(id:number)=>catalog.get(id)?.draft.name??'#'+id;
  useLayoutEffect(()=>{if(scroll.current)scroll.current.scrollTop=0},[pager.index,query,filter,batchId,view,scope]);
  const current = data.tasks.find(task => task.id===detail?.taskId);
  const run = detail && (detail.runId ? (all.find(r => r.id===detail.runId) ?? scope?.items.find(r=>r.id===detail.runId)) : all.find(r => r.taskId===detail.taskId && !!r.versionNo));
  const canBackfill = has('tab:scheduler:backfill') && act('scheduler:backfill:create');
  const views: View[] = ['overview','tasks','instances','dag','batch','workers','failed'];
  const matches = (text:string) => text.toLowerCase().includes(query.trim().toLowerCase());
  const included=(run:Run) => (!batchId || run.batchId===batchId) &&
    (!filter || filter===run.state) && (view!=='failed' || failed(run.state) || (!!batchId && ['KILLED','SKIPPED'].includes(run.state))) &&
    matchesRun(run,query,label(run.taskId),catalog.get(run.taskId)?.code);
  const selected=(scope?.items??pager.page.rows).filter(included);
  const otherMatch=!selected.length && !scope ? pager.pages.findIndex((p,i)=>i!==pager.index && p.rows.some(included)) : -1;
  const reading=!scope && (!!pager.pending || (!pager.index && data.runState==='loading'));
  const problem=!scope && (!!pager.failed || (!pager.index && data.runState==='error'));
  const versionNo=run?.versionNo ?? current?.publishedNo;
  const canReadVersion=!!current && has('scheduler:task:view') && !!versionNo;
  const latestVersion=canReadVersion && versions && versions.owner===detail &&
    versions.entry?.versionNo===versionNo ? versions.entry : undefined;
  // Current graph links can differ from the original release. Only expose
  // peers of the inspected version that are visible in this environment.
  const slotPeers=run && waitingOffSchedule(run) && latestVersion && has('scheduler:lineage:view')
    ? latestVersion.snapshot.edges.filter(e=>e.cycleOffset===0 && ['AUTO_CONFIRMED','MANUAL_PINNED'].includes(e.decision))
        .flatMap(e=>catalog.get(e.upstreamId)??[]) : [];
  const clockWords=clockCopy[locale];
  const [trail,setTrail]=useState<{taskId:number;runId?:number}[]>([]);
  const samples=all.filter(item=>item.taskId===detail?.taskId);
  function follow(task:Task){
    if(detail&&detail.taskId!==task.id){
      setTrail([...trail.slice(-49),detail]);setVersions(undefined);setDetail({taskId:task.id});
    }
  }
  function open(task:Task) { setTrail([]);setVersions(undefined);setDetail({taskId:task.id}); }
  function retryCount(batch:Batch) {
    if(batch.retryable!==undefined)return batch.retryable;
    const runs=all.filter(r=>r.batchId===batch.id);
    return runs.length===batch.total ? runs.filter(r=>['FAILED','TIMEOUT'].includes(r.state)).length : undefined;
  }
  function batchChange(batch:Batch,op:keyof typeof batchOperations) {
    if(op==='retry'){
      confirm({title:t('off.retryFailed')+' · #'+batch.id,action:t('off.retryFailed'),
        description:<span className="block space-y-2">
          <strong className="block">{t('ux.retriable')} · {retryCount(batch)??'—'} / {batch.total}</strong>
          <span className="block">{t('ux.original')} · {t('off.task')} {batch.retryTasks??'—'}</span>
          {batch.firstBiz!=null && <span className="block">{t('off.biz')} · {formatDateTime(batch.firstBiz)}
            {batch.lastBiz!=null && batch.firstBiz!==batch.lastBiz && ' – '+formatDateTime(batch.lastBiz)}</span>}
          <ReplayRisk batch={batch}/>
        </span>,apply:()=>api.batch(batch.id,op,retryCount(batch))});
      return;
    }
    if(op==='cancel'){
      confirm({title:batchWords.stop+' · #'+batch.id,action:batchWords.stop,dismiss:batchWords.keep,
        description:<span className="block space-y-2" data-testid="cancel-scope">
          <strong className="block">{t('off.success')} {batch.success} / {batch.total} · {batchWords.pending} {batch.waiting}</strong>
          <span className="block">{batchWords.effect}</span>
        </span>,apply:()=>api.batch(batch.id,op)});
      return;
    }
    confirm({title:t(batchOperations[op]),description:'#'+batch.id+' · '+t('off.instances')+' '+batch.total+
      ' · '+t('ux.unsuccessful')+' '+batch.failed+' · '+batchWords.pending+' '+batch.waiting,
      apply:() => api.batch(batch.id,op)});
  }
  function switchView(next:View) {
    pager.go(0);setTrail([]);setView(next);setScope(undefined);setFilter('');setQuery('');setBatchId(0);
  }
  const filtered=!!(scope || query || filter || batchId);
  const showBackfill=view==='batch' || view==='instances';
  const published=data.tasks.filter(task=>task.publishedNo>0);
  const offerPreview=view==='batch' && !data.batches.length && !filtered && canBackfill && published.length>0;
  const empty=<div className="ops-empty" role="status">
    <p>{listing && !scope && (!pager.complete || otherMatch>=0) ? words.partial :
      listing && !scope && !pager.page.rows.length ? words.empty : t(filtered?'ux.noMatch':view==='failed'?'ux.noFailedRuns':view==='instances'?'ux.noLoadedRuns':
      view==='batch'?'ux.noBatches':'off.empty')}</p>
    {offerPreview && <button className="bd-btn primary" onClick={()=>setWizard({taskId:0})}>{t('ux.previewBatch',{count:published.length})}</button>}
    {filtered ? <button className="ops-link" onClick={()=>switchView(view)}>{t('ux.resetAssets')}</button>
      : view==='failed' ? <button className="ops-link" onClick={()=>switchView('instances')}>{t('off.instances')}</button>
      : (view==='instances'||view==='batch') && has('tab:scheduler:task') && has('scheduler:task:view') &&
        <button className="ops-link" onClick={()=>switchView('tasks')}>{t('off.tasks')}</button>}
  </div>;
  return <div className="space-y-3">
    <div className="bd-row ops-views">
      {views.filter(v => {
        if (v==='batch') return has('tab:scheduler:backfill');
        if (v==='tasks') return has('tab:scheduler:task') && has('scheduler:task:view');
        if (v==='dag') return has('tab:scheduler:lineage') && has('scheduler:lineage:view') && has('scheduler:task:view');
        return true;
      }).map(v => <button className="bd-btn" key={v} aria-pressed={v===view} onClick={() => switchView(v)}>
        {t(`off.${v}`)}</button>)}
      {showBackfill && canBackfill && !data.tasks.some(x=>x.publishedNo) && <span className="bd-muted ml-auto">{t('ux.noPublished')}</span>}
      {showBackfill && !offerPreview && canBackfill && published.length>0 && <button className="bd-btn primary ml-auto" onClick={() => setWizard({taskId:0})}>+ {t('off.batch')}</button>}
    </div>
    {view==='overview' && <Overview {...data} showRuns={()=>switchView('instances')} drill={(label,items)=>{switchView('instances');setScope({label,items})}}
      open={r=>{setVersions(undefined);setDetail({taskId:r.taskId,runId:r.id})}}/>}
    {view==='workers' && <WorkerList {...data}/>}
    {view==='dag' && (data.tasks.length ? <ModuleBoundary>
      <DagCanvas tasks={data.tasks} runs={all} open={open}/></ModuleBoundary> : empty)}
    {['tasks','instances','failed'].includes(view) && <div className="bd-row">
      <label className="flex-1 min-w-0"><input type="search" ref={term} className={listing?'[&::-webkit-search-cancel-button]:hidden':''} aria-label={listing?words.search:t('off.search')}
        placeholder={listing?words.search:t('off.search')} value={query} onChange={e=>setQuery(e.target.value)}/></label>
      {listing && query && <button type="button" aria-label={words.clear} className="bd-btn" data-testid="runs-clear"
        onClick={()=>{setQuery('');term.current?.focus()}}>×</button>}
      {view!=='tasks' && <label><select aria-label={t('off.status')} value={filter} onChange={e => setFilter(e.target.value)}>
        <option value="">{t('off.all')}</option>
        {[...new Set(all.map(r => r.state))].map(state => <option key={state}>{state}</option>)}
      </select></label>}
      {scope && <button className="bd-btn max-w-full truncate" onClick={()=>setScope(undefined)}>{t('ux.snapshot')} · {scope.label} ({scope.items.length}) ×</button>}
      {!!batchId && <button className="bd-btn" onClick={() => setBatchId(0)}>{t('off.batchId')} #{batchId} ×</button>}
    </div>}
    {view==='tasks' && <div className="bd-scroll"><table>
      <thead><tr>{(['task','status','owner','version','fires'] as const).map(k => <th key={k}>{t(`off.${k}`)}</th>)}</tr></thead>
      <tbody>{data.tasks.filter(task => matches(task.code+' '+task.draft.name)).map(task => <tr key={task.id}>
        <td><button className="text-left text-sky-700 dark:text-sky-300" onClick={() => open(task)}>{task.draft.name} · {task.code}</button></td>
        <td>{task.state}</td><td>{task.draft.owner}</td><td>{task.publishedNo || '—'}</td><td>{formatDateTime(task.nextFire)}</td>
      </tr>)}</tbody>
    </table>{!data.tasks.some(task=>matches(task.code+' '+task.draft.name)) && empty}</div>}
    {(view==='instances' || view==='failed') && <>
      {!scope && <div className="space-y-1 text-xs" data-testid="instance-pages" data-page={pager.index+1}>
        <div className="bd-row">
          {(pager.index>0 || pager.page.full || pager.pages.length>1) && <>
            <button className="bd-btn aria-disabled:opacity-50" data-testid="runs-prev" aria-disabled={!pager.index}
              onClick={()=>{if(pager.index)pager.go(pager.index-1)}}>{words.previous}</button>
            <span>{words.page} {pager.index+1}</span>
            <button className="bd-btn aria-disabled:opacity-50" data-testid="runs-next" aria-disabled={!pager.more || !!pager.pending || data.loading}
              onClick={()=>{if(pager.more && !pager.pending && !data.loading)pager.go(pager.index+1)}}>{words.next}</button>
          </>}
          <span role="status" data-testid="runs-range" className="bd-muted">
            {reading ? words.loading : !problem && <>
              {words.match} {selected.length} / {pager.page.rows.length}
              {(pager.more || pager.index>0 || pager.page.full) && ' · '+(pager.more?words.older:words.end)}
            </>}
          </span>
          {otherMatch>=0 && <button type="button" className="ops-link" data-testid="runs-hit"
            onClick={()=>{term.current?.focus();pager.go(otherMatch)}}>{words.elsewhere} · {words.page} {otherMatch+1}</button>}
        </div>
        {pager.index>0 && <p className="bd-muted">{words.history}</p>}
        {pager.failed && <div role="alert" className="bd-row bd-error">
          {words.failed}
          <button className="bd-btn" data-testid="runs-retry" onClick={()=>{term.current?.focus();pager.retry()}}>
            {words.retryPage.replace('{n}',String(pager.failed.index+1))}
          </button>
        </div>}
        {problem && !pager.failed && !data.readFailed && <div role="alert" className="bd-row bd-error">
          {words.failed}<button className="bd-btn" onClick={data.refresh}>{words.retry}</button>
        </div>}
      </div>}
      <p className="bd-muted text-xs">{scope?t('ux.snapshot')+' · '+selected.length+' / '+scope.items.length:t('ux.runRange')} · {clockWords.local} · {Intl.DateTimeFormat().resolvedOptions().timeZone}</p>
      <div className="bd-scroll bd-runs" ref={scroll} aria-busy={reading}><table>
        <thead><tr><th>ID</th>{(['task','status','version','biz','created','updated'] as const).map(k => <th key={k}>{t(`off.${k}`)}</th>)}<th>{t('ux.runBrief')}</th></tr></thead>
        <tbody>{selected.map(r => <tr key={r.id}>
          <td><button className="bd-btn" onClick={() => {setDetail({taskId:r.taskId,runId:r.id});setVersions(undefined);}}>#{r.id}</button></td>
          <td title={label(r.taskId)}>{label(r.taskId)}
            {catalog.get(r.taskId)?.code && <small className="block bd-muted break-all whitespace-normal">{catalog.get(r.taskId)?.code}</small>}
          </td><td><span className={'bd-badge '+tone(r.state)}>{r.state}</span></td>
          <td><span className="sm:hidden">{t('off.version')} </span>{r.versionNo || t('off.run')}</td>
          <td><span className="sm:hidden">{t('off.biz')} </span>{formatDateTime(r.bizTime)}</td>
          <td><span className="sm:hidden">{t('off.created')} </span>{formatDateTime(r.createdAt)}</td>
          <td><span className="sm:hidden">{t('off.updated')} </span>{formatDateTime(r.updatedAt)}</td><td><RunSummary run={r} compact/></td>
        </tr>)}</tbody>
      </table>{!selected.length && !reading && !problem && empty}</div>
    </>}
    {view==='batch' && <div className="bd-scroll bd-batches"><table>
      <thead><tr>{(['batchId','created','status','progress','success','failed','waiting'] as const).map(k => <th key={k}>{k==='failed'?t('ux.unsuccessful'):k==='waiting'?batchWords.pending:t(`off.${k}`)}</th>)}
        <th>{t('perm.action')}</th></tr></thead>
      <tbody>{data.batches.map(batch => <tr key={batch.id}>
        <td><button className="bd-btn" onClick={() => {switchView('instances');setBatchId(batch.id);}}>#{batch.id}</button></td>
        <td>{formatDateTime(batch.createdAt)}</td><td title={batch.state}>{batch.state==='DONE'?t(batch.failed?'ux.doneIssues':'ux.batchDone'):batch.state}</td>
        <td><span className="md:hidden">{t('off.progress')} </span><progress className="block w-24" value={batch.success+batch.failed} max={batch.total||1} aria-label={t('off.progress')}/>{batch.success+batch.failed} / {batch.total}</td><td><span className="md:hidden">{t('off.success')} </span>{batch.success}</td><td><span className="md:hidden">{t('ux.unsuccessful')} </span>{batch.failed?<button className="bd-btn danger" onClick={()=>{switchView('failed');setBatchId(batch.id)}}>{batch.failed}</button>:0}</td><td><span className="md:hidden">{batchWords.pending} </span>{batch.waiting}</td>
        <td><div className="bd-row">
          {batch.state==='ACTIVE' && act('scheduler:backfill:cancel') && <button className="bd-btn" onClick={() => batchChange(batch,'pause')}>{t('off.pause')}</button>}
          {batch.state==='PAUSED' && canBackfill && <button className="bd-btn" onClick={() => batchChange(batch,'resume')}>{t('off.resume')}</button>}
          {['ACTIVE','PAUSED'].includes(batch.state) && act('scheduler:backfill:cancel') &&
            <button className="bd-btn danger" onClick={() => batchChange(batch,'cancel')}>{t('common.cancel')}</button>}
          {!!batch.failed && retryCount(batch)!==0 && ['DONE','PAUSED'].includes(batch.state) && canBackfill && act('scheduler:instance:rerun') &&
            <button className="bd-btn" onClick={() => batchChange(batch,'retry')}>{t('off.retryFailed')} {retryCount(batch)??''}</button>}
        </div></td>
      </tr>)}</tbody>
    </table>{!data.batches.length && empty}</div>}
    {detail && <WorkbenchDrawer title={label(detail.taskId)} close={() => {setDetail(undefined);setTrail([])}}>
      {data.error && <p className="bd-error" role="alert">{data.error}</p>}
      {run?.hiveInterrupted && <div>
        <h3 className="bd-caption">#{run.id} · {run.state} · {run.versionNo?'v'+run.versionNo:t('off.run')}</h3>
        <ReplayRisk run={run}/>
      </div>}
      {current && <>
        <p>#{current.id} · {current.code} · {current.state} · {current.publishedNo?'v'+current.publishedNo:t('off.draft')} · {current.draft.owner}</p>
        {has('scheduler:lineage:view')&&<Neighbors tasks={data.tasks} id={current.id} open={follow}/>}
        {trail.length>0&&<button className="bd-btn" onClick={()=>{
          setDetail(trail[trail.length-1]);setVersions(undefined);setTrail(trail.slice(0,-1));
        }}>← {t('ux.previousTask')} #{trail[trail.length-1].taskId}</button>}
        {view==='dag'&&<div className="dag-runs">
          <h3>{t('ux.loadedRuns')}</h3>
          {!samples.length&&<p className="bd-muted">{t('ux.noTaskRuns')}</p>}
          {samples.map(item=><button key={item.id} className="bd-btn" aria-pressed={run?.id===item.id}
            onClick={()=>{setVersions(undefined);setDetail({taskId:current.id,runId:item.id})}}>
            #{item.id} · {item.versionNo?'v'+item.versionNo:t('off.run')} · {item.state} · {formatDateTime(item.createdAt)}
          </button>)}
        </div>}
        <details><summary className="cursor-pointer">{t('off.draft')} · {t('off.script')}</summary><pre>{current.draft.script}</pre></details>
        <div className="bd-row">
          {edit && act('scheduler:task:edit') && <button className="bd-btn primary" onClick={()=>{setDetail(undefined);edit(current.id)}}>{t('ux.fix')}</button>}
          {canReadVersion && <button className="bd-btn" data-testid="load-schedule" disabled={data.busy}
            onClick={() => data.execute(async () => {
              const list=await api.versions(current.id);
              setVersions({owner:detail,entry:list.find(v=>v.versionNo===versionNo)});
            },false)}>{clockWords.load} · v{versionNo}</button>}
          {canBackfill && !!current.publishedNo && (!run||ended(run.state)) && <button data-testid="detail-backfill" className="bd-btn" onClick={() => {
            setDetail(undefined);setWizard({taskId:current.id,previous:run?.hiveInterrupted?run:undefined});
          }}>{t('off.batch')}</button>}
        </div>
        {latestVersion && <details><summary className="cursor-pointer">{t('off.script')} · v{latestVersion.versionNo}</summary><pre>{latestVersion.snapshot.script}</pre></details>}
        {!!current.publishedNo && has('scheduler:lineage:view') && <details><summary className="cursor-pointer">{t("off.watermark")} · {t("off.features")}</summary><Readiness key={current.id} id={current.id} version={current.publishedNo}/></details>}
      </>}
      {run && <>
        {!run.hiveInterrupted && <h3 className="bd-caption">#{run.id} · {run.state} · {run.versionNo?'v'+run.versionNo:t('off.run')}</h3>}
        <RunClock run={run} zone={latestVersion?.snapshot.zone}/>
        {run.state==='SUCCESS' && !act('scheduler:instance:log') && <RunSummary run={run}/>}
        <RunRecovery key={run.id} run={run} version={latestVersion} data={data}/>
        {latestVersion && waitingOffSchedule(run) && <div className="space-y-1 break-words">
          <p>v{run.versionNo} · {latestVersion.snapshot.cron} · {latestVersion.snapshot.zone}</p>
          {slotPeers.length>0 && <div className="bd-row">
            <span>{slotWait[locale].peers}</span>
            {slotPeers.map(peer=><button key={peer.id} type="button" className="ops-link break-all" onClick={()=>follow(peer)}>
              #{peer.id} · {peer.code}
            </button>)}
          </div>}
        </div>}
        {!run.hiveInterrupted && !act('scheduler:instance:log') && ['FAILED','LOST','TIMEOUT','KILLED'].includes(run.state) &&
          <ReplayRisk run={run}/>}
        {!run.hiveInterrupted && run.versionNo>0 && canBackfill && act('scheduler:instance:log') && ['FAILED','LOST','TIMEOUT','KILLED'].includes(run.state) &&
          <p className="bd-muted">{t('ux.replayCheck')}</p>}
        {failed(run.state) && !!run.versionNo && canBackfill && <div className="bd-muted">{t('ux.original')} · v{run.versionNo}</div>}
        <div className="bd-row">
          {current && !!current.publishedNo && canBackfill && failed(run.state) && !!run.versionNo && current.publishedNo!==run.versionNo &&
            <button className="bd-btn primary" onClick={()=>{
              setDetail(undefined);setWizard({taskId:run.taskId,businessTime:run.bizTime,previous:run});
            }}>{t('ux.latest')} · v{current.publishedNo}</button>}
          {canBackfill && !!run.versionNo && ended(run.state) && act('scheduler:instance:rerun') &&
            [false,true].filter(cascade => !cascade || act('scheduler:instance:cascade')).map(cascade =>
              <button key={String(cascade)} data-testid={cascade?"cascade-replay":"manual-replay"} className="bd-btn" onClick={() => {
                setDetail(undefined);setWizard({taskId:run.taskId,run,cascade});
              }}>{t(cascade?'off.cascade':'off.rerun')}</button>)}
          {!ended(run.state) && run.state !== 'CANCEL_REQUESTED' && act('scheduler:instance:kill') &&
            <button className="bd-btn danger" onClick={() => {
              setDetail(undefined);
              confirm({title:t('off.kill'),description:'#'+run.id+' · '+label(run.taskId)+' · '+formatDateTime(run.bizTime),apply:() => api.kill(run.id)});
            }}>{t('off.kill')}</button>}
        </div>
        {act('scheduler:instance:log') && <RunLogs key={run.id} run={run} engine={latestVersion?.snapshot.type} hiveCheckAbove={run.hiveInterrupted}/>}
      </>}
    </WorkbenchDrawer>}
    {wizard && <BackfillWizard target={wizard} tasks={data.tasks} close={() => setWizard(undefined)}
      done={() => {setWizard(undefined);switchView('batch');void data.refresh();}}/>}
    <ConfirmDialog open={!!confirmation} title={confirmation?.title ?? ''} description={confirmation?.description ?? ''}
      confirmLabel={confirmation?.action??t('common.confirm')} cancelLabel={confirmation?.dismiss??t('common.cancel')} onCancel={() => confirm(undefined)}
      onConfirm={() => {if (confirmation) void data.execute(confirmation.apply);confirm(undefined);}}/>
  </div>;
}
