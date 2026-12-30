import {useMemo,useRef,useState} from 'react';
import {ArrowLeft, ChevronRight, RefreshCw} from 'lucide-react';
import type {ClusterItem,ComputeJob,DatasourceAsset,ComponentPluginDescriptor} from '../types/api';
import {useI18n} from '../i18n/I18nContext';
import {usePermission} from '../security/PermissionGate';
import {mayOpen} from '../security/policy';

export interface UsageData {
  assetUsage?: DatasourceAsset[];
  jobUsage?: ComputeJob[];
  clusterState?: 'loading'|'error'|'ready';
  assetError?: boolean;
  jobError?: boolean;
}
interface Props extends UsageData {
  initialType?:string;
  clusters:ClusterItem[];
  env:string;
  plugins:ComponentPluginDescriptor[];
  checking:number|null;
  loading:boolean;
  refresh:()=>Promise<unknown>;
  create:(type?:string)=>void;
  edit:(c:ClusterItem)=>void;
  probe:(c:ClusterItem)=>void;
  remove:(c:ClusterItem)=>void;
}

export function clusterCondition(c:ClusterItem):'regConfig'|'regReady'|'regUnknown'|'regCheck' {
  if(c.status!=='ACTIVE'||!c.physicalClusterId)return 'regConfig';
  if(c.healthStatus==='UP')return 'regReady';
  return !c.healthStatus||c.healthStatus==='UNKNOWN'?'regUnknown':'regCheck';
}

export function registryEntries(clusters:ClusterItem[], assets?:DatasourceAsset[],jobs?:ComputeJob[]){
  const collect=<T extends {environmentId?:number}>(items:T[]|undefined,link:(item:T)=>number|null|undefined)=>{
    const map=new Map<number,T[]>();
    for(const item of items??[]){
      const id=link(item);
      if(id==null)continue;
      if(!map.has(id)) map.set(id,[]);
      map.get(id)!.push(item);
    }
    return (c:ClusterItem)=>items?(map.get(c.id)??[]).filter(i=>i.environmentId==null||i.environmentId===c.environmentId):undefined;
  };
  const sources=collect(assets,d=>d.clusterId);
  const runs=collect(jobs,j=>j.flinkClusterId);
  return clusters.map(c=>{
    const ds=sources(c),bound=runs(c);
    const count=(ds?.length??0)+(bound?.length??0);
    const search=[c.clusterName,c.clusterCode,c.clusterType,'#'+c.id,c.physicalClusterId,
      ...ds?.map(d=>['#'+d.id,d.datasourceName,d.datasourceCode,d.tableName].join(' '))??[],
      ...bound?.map(j=>['#'+j.id,j.jobName,j.jobCode].join(' '))??[]].join(' ').toLowerCase();
    const ids=new Set([c.id,...(ds??[]).map(item=>item.id),...(bound??[]).map(item=>item.id)]);
    const matches=(query:string)=>/^#\d+$/.test(query)?ids.has(Number(query.slice(1))):search.includes(query.toLowerCase());
    return {c,ds,bound,count,complete:!!ds&&!!bound,search,matches,condition:clusterCondition(c)};
  });
}

export function ClusterRegistry(p:Props){
  const {t,formatDateTime}=useI18n();
  const {grants,act}=usePermission();
  const manage=act('admin:cluster:manage');
  const [query,setQuery]=useState(''),[type,setType]=useState(p.initialType??''),[filter,setFilter]=useState('');
  const [id,setId]=useState<number>();
  const search=useRef<HTMLInputElement>(null);
  const assets=mayOpen(grants,'datasources'),jobs=mayOpen(grants,'jobs');
  const rows=useMemo(()=>registryEntries(p.clusters.filter(c=>!c.environmentCode||c.environmentCode===p.env),
    assets&&!p.assetError?p.assetUsage:undefined,jobs&&!p.jobError?p.jobUsage:undefined),
    [p.clusters,p.env,assets,p.assetUsage,p.assetError,jobs,p.jobUsage,p.jobError]);
  const found=rows.filter(({c,condition,matches,count})=>(!type||c.clusterType===type)&&matches(query.trim())&&
    (!filter||(filter==='default'?c.defaultCluster:filter==='linked'?count>0:filter==='problem'?condition==='regConfig'||condition==='regCheck':filter===condition)));
  const detail=rows.find(r=>r.c.id===id);
  const clear=()=>{setQuery('');setType('');setFilter('');search.current?.focus()};
  const back=()=>{
    setId(undefined);
    requestAnimationFrame(()=>{(document.getElementById('registry-row-'+id)??search.current)?.focus()});
  };
  const missing=(allowed:boolean,error?:boolean)=>t(!allowed?'ux.regDenied':error?'common.loadFailed':'ux.regUnavailable');
  const status=(c:ClusterItem)=>t(c.status==='ACTIVE'?'badge.active':c.status==='FENCED_COLLISION'?'badge.fencedCollision':
    c.status==='PENDING_VERIFICATION'?'badge.pendingVerification':'badge.disabled');
  const probe=(c:ClusterItem)=><span data-health={c.healthStatus}>{c.healthStatus||t('ops.statusUnknown')}
    <small>{c.lastCheckedAt?formatDateTime(c.lastCheckedAt):'—'}</small></span>;
  const refresh=<button type="button" className="bd-btn" onClick={p.refresh} disabled={p.loading}>
    <RefreshCw size={14}/>{t('common.refresh')}</button>;
  if(p.clusterState==='error')return <div className="bd-row" role="alert">{t('common.loadFailed')}{refresh}</div>;
  if(p.clusterState==='loading'&&!rows.length)return <p role="status">{t('common.loading')}</p>;
  if(detail){
    const {c,count,ds,bound,complete}=detail;
    return <section className="registry registry-detail" data-testid="registry-detail"
      onKeyDown={e=>{if(e.key==='Escape'&&!document.querySelector('[role=dialog]')){e.preventDefault();back()}}}>
      <div className="reg-tools"><button className="ops-link" onClick={back} id="registry-back"><ArrowLeft size={15}/>{t('ux.regBack')}</button>
        <b>{c.clusterName}</b><span>#{c.id} · {c.clusterCode}</span>{refresh}</div>
      <dl className="reg-info">
        <div><dt>{t('ux.registration')}</dt><dd>{status(c)} · v{c.configVersion}</dd></div>
        <div><dt>{t('ux.regProbe')}</dt><dd>{probe(c)}</dd></div>
        <div><dt>{t('ux.regConnection')}</dt><dd>{c.physicalClusterId||t('badge.physicalUnverified')}</dd></div>
        <div><dt>{c.clusterType} {c.version}</dt><dd>{c.deploymentMode} {t(`ux.${detail.condition}`)}</dd></div>
      </dl>
      {c.defaultCluster&&<p className="reg-alert">{t('ux.regDefault')}</p>}
      {c.status==='FENCED_COLLISION'&&<p>{t('badge.fencedCollisionHint')}</p>}
      {c.status==='PENDING_VERIFICATION'&&<p>{t('badge.pendingVerificationHint')}</p>}
      <p>{t('ux.regObjects')}</p>
      <div className="reg-relations">
        <section><h3>{t('nav.datasourcesFull')} · {ds?.length??missing(assets,p.assetError)}</h3>
          {ds?.map(d=><details key={d.id}><summary>#{d.id} · {d.datasourceName}</summary>
            <p>{d.datasourceCode} · {d.datasourceType} · {d.status}</p>
            <p>{d.tableName} {d.physicalVerified?t('badge.physicalVerified'):t('ux.notVerified')}</p>
          </details>)}
        </section>
        <section><h3>{t('nav.jobsFull')} · {bound?.length??missing(jobs,p.jobError)}</h3>
          {bound?.map(j=><details key={j.id}><summary>#{j.id} · {j.jobName}</summary>
            <p>{j.jobCode} · {j.attemptStatus||j.status}</p>
            <p>{t('jobs.metaParallelism')} {j.parallelism}</p>
            {j.updatedAt&&<p>{t('jobs.metaUpdated')} {formatDateTime(j.updatedAt)}</p>}
          </details>)}
        </section>
      </div>
      {!complete&&<p>{t('ux.regIncomplete')}</p>}
      {count>0&&<p>{t('ux.regBound')}</p>}
      {(manage||act('admin:cluster:test'))&&<div className="reg-tools">
        {act('admin:cluster:test')&&<button className="bd-btn" disabled={p.checking!=null}
          data-testid={'admin-cluster-verify-'+c.clusterCode} onClick={()=>p.probe(c)}>
          {t(p.checking===c.id?'admin.clusterTestingBtn':c.status==='ACTIVE'?'admin.clusterProbeHealthBtn':'admin.clusterVerifyActivateBtn')}</button>}
        {manage&&<button className="bd-btn" onClick={()=>p.edit(c)}>{t('common.edit')}</button>}
        {manage&&<details><summary>{t('ux.regRisk')}</summary>
          <button type="button" className="bd-btn danger" disabled={count>0} onClick={()=>p.remove(c)}>{t('common.delete')}</button>
        </details>}
      </div>}
      {act('admin:cluster:test') && c.status!=='ACTIVE' && <p>{t('ux.regVerify')}</p>}
    </section>
  }
  return <section className="registry">
    <div className="reg-tools">
      <input ref={search} type="search" value={query} aria-label={t('ux.regSearch')} placeholder={t('ux.regSearch')} onChange={e=>setQuery(e.target.value)}/>
      <select aria-label={t('ux.regType')} value={type} onChange={e=>setType(e.target.value)}>
        <option value="">{t('ux.regType')} · {t('off.all')}</option>
        {[...new Set([...rows.map(r=>r.c.clusterType),...(p.initialType?[p.initialType]:[])])].map(k=><option key={k}>{k}</option>)}
      </select>
      <select aria-label={t('ux.regInspect')} value={filter} onChange={e=>setFilter(e.target.value)}>
        <option value="">{t('off.status')} · {t('off.all')}</option>
        <option value="problem">{t('ux.regProblem')}</option><option value="regUnknown">{t('ux.regUnknown')}</option>
        <option value="regReady">{t('ux.regReady')}</option><option value="default">{t('env.defaultBadge')}</option>
        <option value="linked">{t('ux.regBindings')}</option>
      </select>
      <span role="status">{found.length} / {rows.length}</span>
      {(type||query||filter)&&<button className="ops-link" onClick={clear}>{t('ux.clearFilter')}</button>}
      {refresh}
      {manage&&<button className="bd-btn primary" data-testid="admin-cluster-create-btn" onClick={()=>p.create(type||undefined)}>{t('admin.clusterCreateBtn')}</button>}
    </div>
    <div className="reg-row reg-head"><span>{t('ux.clusterLabel')}</span><span>{t('ux.regType')}</span><span>{t('ux.registration')}</span>
      <span>{t('ux.regProbe')}</span><span>{t('ux.regBindings')}</span><span>{t('ux.regInspect')}</span></div>
    {!found.length&&<p className="reg-empty">{t(rows.length?'ux.noMatch':'admin.clusterEmpty')}</p>}
    {found.map(({c,complete,count,condition})=><button type="button" className="reg-row" key={c.id} id={'registry-row-'+c.id}
      data-testid={'admin-cluster-card-'+c.clusterCode} onClick={()=>{setId(c.id);requestAnimationFrame(()=>document.getElementById('registry-back')?.focus())}}>
      <span><b>{c.clusterName}</b><small>#{c.id} · {c.clusterCode}</small></span>
      <span>{c.clusterType}{c.defaultCluster&&<small>{t('env.defaultBadge')}</small>}</span>
      <span><i>{t('ux.registration')} </i>{status(c)}</span>
      <span><i>{t('ux.regProbe')} </i>{probe(c)}</span>
      <span><i>{t('ux.regBindings')} </i>{complete?count:count?'≥ '+count:'—'}</span>
      <span>{t(`ux.${condition}`)}</span><ChevronRight size={15}/>
    </button>)}
    {manage&&p.plugins.length>0&&<details className="reg-add"><summary>{t('ux.regPlugin')} ({p.plugins.length})</summary>
      {p.plugins.map(plugin=><button className="bd-btn" key={plugin.typeCode} onClick={()=>p.create(plugin.typeCode)}>
        {plugin.typeCode} · {plugin.displayName} {plugin.experimental?t('badge.experimental'):''}</button>)}
    </details>}
  </section>;
}
