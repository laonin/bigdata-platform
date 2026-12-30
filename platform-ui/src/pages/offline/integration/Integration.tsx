import { useEffect, useRef, useState } from 'react';
import { useI18n } from '../../../i18n/I18nContext';
import { ConfirmDialog } from '../../../components/ConfirmDialog';
import type { DatasourceAsset as Asset } from '../../../types/api';
import { eligible, formatCode, inspect, matchesRole, pin, readDesign, saveDesign, type Design, type Scope, type Role } from './design';
import { copy } from './copy';
import './integration.css';

export interface IntegrationProps extends Scope {
  assets:Asset[];
  initialized:boolean;
  error:boolean;
  refresh:()=>Promise<void>;
  manage?:()=>void;
  observe:()=>void;
  launch?:false|((source:Asset,sink:Asset)=>void);
  rule?:false|((source:Asset,sink:Asset,fields:string[])=>void);
  visible:boolean;
}

function restore(scope:Scope) {
  try{return {saved:readDesign(window.localStorage,scope)}}
  catch{return {error:true}}
}
const empty:Design={dimensions:[]};

export default function Integration(props:IntegrationProps) {
  const {t,locale}=useI18n();
  const c=copy(locale);
  const [snapshot,setSnapshot]=useState(()=>restore(props));
  const [draft,setDraft]=useState<Design>(snapshot.saved??empty);
  const [dirty,setDirty]=useState(false);
  const [conflict,setConflict]=useState(false);
  const [ask,setAsk]=useState(false);
  const [loading,setLoading]=useState(false);
  const [storageError,setError]=useState(!!snapshot.error);
  const heading=useRef<HTMLHeadingElement>(null);
  const {environment,visible,assets,launch,rule}=props;
  const ready=props.initialized&&!props.error&&!loading;
  const {input,output,fields,issue}=inspect(draft,ready?assets:[],environment);
  const canEdit=launch!==undefined || rule!==undefined;
  const valid=ready&&!issue&&!!input&&!!output;
  const saved=snapshot.saved;
  useEffect(()=>{
    if(!dirty)return;
    const guard=(event:BeforeUnloadEvent)=>{event.preventDefault();event.returnValue=''};
    window.addEventListener('beforeunload',guard);
    return ()=>window.removeEventListener('beforeunload',guard);
  },[dirty]);
  useEffect(()=>{
    if(!visible)setAsk(false);
  },[visible]);
  function update(next:Design) {
    setDraft(next);
    setDirty(true);
  }
  function reopen(){
    setAsk(false);
    const result=restore(props);
    if(!result.saved){setError(true);return}
    setSnapshot(result);setDraft(result.saved);setDirty(false);setError(false);setConflict(false);
    requestAnimationFrame(()=>heading.current?.focus());
  }
  function save(){
    if(!valid || !canEdit)return;
    try {
      const next=saveDesign(window.localStorage,props,assets,draft,saved?.revision??0);
      setSnapshot({saved:next});setDraft(next);setDirty(false);setError(false);setConflict(false);
    }catch(e){
      if(e instanceof Error && e.message==='stale')setConflict(true);
      else setError(true);
    }
  }
  function picker(role:Role,asset?:Asset) {
    const list=assets.filter(a=>a.environmentId===environment && matchesRole(a,role));
    const options=list.filter(a=>eligible(a,environment));
    const inputRole=role==='input';
    return <div>
      <label><strong>{c(inputRole?'source':'target')}</strong>
        <select data-testid={'stream-'+role} value={asset?.id??''} disabled={!canEdit||!options.length}
          onChange={event=>{
            const chosen=options.find(a=>a.id===Number(event.target.value));
            const selected=chosen?pin(chosen):undefined;
            update(inputRole?{input:selected,output:draft.output,dimensions:[]}:{...draft,output:selected});
          }}>
          <option value="">{c(!list.length?'empty':!options.length?'ineligible':inputRole?'pickInput':'pickOutput')}</option>
          {list.map(item=><option key={item.id} value={item.id} disabled={!eligible(item,environment)}>
            #{item.id} · {item.datasourceName} · {item.datasourceType}{!eligible(item,environment)?' · '+c('ineligible'):''}
          </option>)}
        </select>
      </label>
      {asset && <p>{[...new Set([asset.datasourceName,asset.datasourceCode,asset.clusterCode||'#'+asset.clusterId,String(inputRole?asset.connectionConfig?.topic??asset.tableName??'—':asset.tableName??'—')])].join(' · ')}</p>}
      {inputRole && asset && <p>{c('read')} · {formatCode(asset.eventFormat)||asset.eventFormat||'—'}{asset.discriminatorField && ' · '+asset.discriminatorField}</p>}
    </div>;
  }
  return <section className="stream-design" data-testid="stream-design" aria-labelledby="stream-heading">
    <div className="stream-head">
      <h2 id="stream-heading" ref={heading} tabIndex={-1}>{c('title')}</h2>
      <div className="stream-actions"><button className="ops-link" data-testid="stream-monitor" onClick={props.observe}>{c('observe')} →</button>
        {canEdit && <button className="bd-btn primary" data-testid="stream-save" onClick={save} disabled={!valid||!dirty||conflict}>{c('save')}</button>}
      </div>
    </div>
    <p>{c('limits')}</p>
    <div className="stream-main">
      <div>
        <div className="stream-head">
          <strong>Kafka → Flink → {output?.datasourceType.replace('_SINK','')??'Doris / HBase'}</strong>
          <button className="ops-link" disabled={loading} onClick={async()=>{
            setLoading(true);try{await props.refresh()}finally{setLoading(false)}
          }}>{t('common.refresh')}</button>
        </div>
        {!ready?<p role={props.error?'alert':'status'}>{props.error&&!loading?c('loadingError'):t('common.loading')}</p>:<>
          <div className="stream-pair">{picker('input',input)}{picker('output',output)}</div>
          <details><summary>{c('start')} · Flink / Kafka</summary><p>{c('policy')}</p></details>
          <fieldset disabled={!canEdit}>
            <legend>{c('mapping')} · {draft.dimensions.filter(key=>fields.includes(key)).length} / {fields.length}</legend>
            {fields.map(name=><label className="stream-row" key={name}>
              <input type="checkbox" value={name} checked={draft.dimensions.includes(name)}
                onChange={e=>update({...draft,dimensions:e.target.checked?[...draft.dimensions,name]:draft.dimensions.filter(k=>k!==name)})}/>
              <span>{name} <small>{String((input?.schemaMetadata.fields as Record<string,unknown>)[name])}</small></span>
              <span>{draft.dimensions.includes(name)?'→ dimensions.'+name:'—'}</span>
            </label>)}
            {input && <p>{c('output')} · finalVal</p>}
          </fieldset>
          <p className={issue?'':'stream-valid'} role="status" data-testid="stream-validation">{c(issue??'ok')}</p>
          {props.manage && <button className="ops-link" onClick={props.manage}>{t('nav.datasourcesFull')} →</button>}
        </>}
      </div>
      <aside>
        {canEdit?<><div className="stream-actions">
          {saved && <span>{c('saved')} r{saved.revision}</span>}
          {(saved||conflict)&&<button className="bd-btn" data-testid="stream-open" onClick={()=>dirty?setAsk(true):reopen()}>{c('reopen')}</button>}
        </div>
        <p role="status">{dirty && c('unsaved')}{saved && <> {new Date(saved.changed).toLocaleString(locale)}</>}</p>
        <p>{c('local')}</p>
        {(storageError||conflict)&&<p role="alert">{c(conflict?'stale':'storage')}</p>}</>:<p>{c('reviewOnly')}</p>}
        <hr/>
        <p>{c('steps')}</p>
        {canEdit && <p>{c('transfer')}</p>}
        <div className="stream-actions">
          {launch!==undefined && <button className="bd-btn" disabled={!valid||!launch} data-testid="stream-prepare"
            onClick={()=>input&&output&&launch&&launch(input,output)}>{c('deploy')}</button>}
          {rule!==undefined && <button className="bd-btn" disabled={!valid||!rule} data-testid="stream-rule"
            onClick={()=>input&&output&&rule&&rule(input,output,draft.dimensions)}>{c('rules')}</button>}
        </div>
        {launch===false && <p>{c('blocked')}</p>}
        {rule===false && <p>{c('ruleBusy')}</p>}
      </aside>
    </div>
    <ConfirmDialog open={visible&&ask} title={c('reopen')} description={c('replace')} confirmLabel={c('reopen')}
      cancelLabel={t('common.cancel')} onCancel={()=>setAsk(false)} onConfirm={reopen}/>
  </section>;

}
