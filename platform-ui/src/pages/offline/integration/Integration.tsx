import { snapshot,type Deployment,type Review,type ReviewIssue } from './deployment';
import { useLayoutEffect,useRef,useState } from 'react';
import { useI18n } from '../../../i18n/I18nContext';
import { ConfirmDialog } from '../../../components/ConfirmDialog';
import type { DatasourceAsset as Asset } from '../../../types/api';
import { chooseField,fieldType,dimensions,eligible, formatCode, inspect, matchesRole, pin, type Pin, type Scope, type Role } from './design';
import { copy } from './copy';
import {DesignList} from './DesignList';
import {useDesignLibrary} from './useDesignLibrary';
import {libraryCopy} from './libraryCopy';
import {endpoint,maxName} from './library';
import './integration.css';
import './library.css';

export interface IntegrationProps extends Scope {
  assets:Asset[];
  initialized:boolean;
  error:boolean;
  refresh:()=>Promise<void>;
  manage?:()=>void;
  observe:()=>void;
  reviewDeployment:Review;
  handoff?:{returnPlan?:Deployment};
  launch?:false|((source:Asset,sink:Asset,deployment:Deployment)=>void);
  rule?:false|((source:Asset,sink:Asset,fields:string[])=>void);
  visible:boolean;
}

export default function Integration(props:IntegrationProps) {
  const {t,locale,formatDateTime}=useI18n();
  const c=copy(locale);
  const l=libraryCopy(locale);
  const [loading,setLoading]=useState(false);
  const {environment,visible,assets,launch,rule}=props;
  const canEdit=launch!==undefined || rule!==undefined;
  const book=useDesignLibrary(props,assets,visible,canEdit);
  const {draft,update,base,dirty}=book;
  const ready=props.initialized&&!props.error&&!loading;
  const {input,output,fields,missing,changed,issue}=inspect(draft,ready?assets:[],environment);
  const affected=missing.length+changed.length;
  const valid=ready&&!issue&&!!input&&!!output;
  const [blocked,setBlocked]=useState<ReviewIssue>();
  const preparing=useRef(false);
  const current=useRef(false);
  useLayoutEffect(()=>{
    current.current=visible && !book.stale && !book.saving;
    return ()=>{current.current=false;preparing.current=false};
  },[visible,book.stale,book.saving,draft,book.name,base]);
  useLayoutEffect(()=>{setBlocked(undefined)},[draft,book.name,base]);
  async function prepare(){
    if(preparing.current || !current.current || !valid || !launch || !input || !output)return;
    const plan=snapshot(props,base,book.name,dirty,input,output,draft.dimensions);
    preparing.current=true;
    setLoading(true);
    try{
      const reason=await props.reviewDeployment(plan);
      if(reason){
        setBlocked(reason);
        if(reason==='revisionChanged')await book.refresh();
        return;
      }
      if(current.current && preparing.current)launch(input,output,plan);
    }finally{preparing.current=false;setLoading(false)}
  }
  const [switching,setSwitching]=useState<{next?:Pin}>();
  useLayoutEffect(()=>{
    if(!visible){setSwitching(undefined);return}
    if(!book.library || !props.handoff?.returnPlan)return;
    const plan=props.handoff.returnPlan;
    delete props.handoff.returnPlan;
    book.resume(plan);
  },[visible,book.library,props.handoff]);
  const next=switching?.next;
  const candidate=next && endpoint(next,'input',assets,environment);
  const unavailable=!!next && (!candidate || !!candidate.reason);
  const removed=draft.dimensions.filter(key=>!dimensions(candidate?.asset).includes(key));
  function changeInput(selected?:Pin){
    update({input:selected,output:draft.output,dimensions:[]});
    setSwitching(undefined);
  }
  const switchTarget=book.rows.find(item=>item.id===book.ask?.id);
  if(!book.library)return <p role="status">{t('common.loading')}</p>;
  function picker(role:Role,asset?:Asset) {
    const list=assets.filter(a=>a.environmentId===environment && matchesRole(a,role));
    const options=list.filter(a=>eligible(a,environment));
    const inputRole=role==='input';
    const previous=draft[role];
    const problem=previous&&endpoint(previous,role,assets,environment).reason;
    return <div>
      <label><strong>{c(inputRole?'source':'target')}</strong>
        <select data-testid={'stream-'+role} value={asset?.id??''} disabled={!canEdit||!options.length||book.saving}
          onChange={event=>{
            const chosen=options.find(a=>a.id===Number(event.target.value));
            const selected=chosen?pin(chosen):undefined;
            if(!inputRole){update({...draft,output:selected});return}
            if(!draft.input){changeInput(selected);return}
            if(input && input.id===chosen?.id)return;
            setSwitching({next:selected});
          }}>
          <option value="">{c(!list.length?'empty':!options.length?'ineligible':inputRole?'pickInput':'pickOutput')}</option>
          {list.map(item=><option key={item.id} value={item.id} disabled={!eligible(item,environment)}>
            #{item.id} · {item.datasourceName} · {item.datasourceType}{!eligible(item,environment)?' · '+c('ineligible'):''}
          </option>)}
        </select>
      </label>
      {problem && <p className="stream-problem">#{previous?.id} · {l(problem)}{problem==='changedVersion' && ' · v'+previous?.version+' → v'+list.find(a=>a.id===previous?.id)?.version}</p>}
      {asset && <p>{[...new Set([asset.datasourceName,asset.datasourceCode,asset.clusterCode||'#'+asset.clusterId,String(inputRole?asset.connectionConfig?.topic??asset.tableName??'—':asset.tableName??'—')])].join(' · ')}</p>}
      {inputRole && asset && <p>{c('read')} · {formatCode(asset.eventFormat)||asset.eventFormat||'—'}{asset.discriminatorField && ' · '+asset.discriminatorField}</p>}
    </div>;
  }
  const recovery=base&&<div className="stream-actions">
    <button className="bd-btn" disabled={book.saving} data-testid="stream-open" onClick={()=>book.switchTo(base.id)}>{l('reload')}</button>
    {canEdit&&<button className="bd-btn" disabled={book.saving} data-testid="stream-copy" onClick={book.duplicate}>{l('copy')}</button>}
  </div>;
  return <section className="stream-design" data-testid="stream-design" aria-labelledby="stream-heading">
    <div className="stream-head">
      <h2 id="stream-heading">{c('title')}</h2>
      <div className="stream-actions">
        <button className="ops-link" data-testid="stream-monitor" onClick={props.observe}>{c('observe')} →</button>
        {!!book.rows.length && <button className="bd-btn" aria-expanded={book.expanded} aria-controls="stream-library"
          data-testid="stream-library" onClick={()=>book.expand(!book.expanded)}>{l('library')} ({book.rows.length})</button>}
        {canEdit && <button className="bd-btn" data-testid="stream-new" onClick={()=>book.switchTo()} disabled={book.saving}>{l('create')}</button>}
      </div>
    </div>
    <p className="stream-local">{l('local')}</p>
    {book.library.damaged&&<p role="alert">{l('damaged')}</p>}
    {book.storageError&&<p role="alert">{c('storage')}</p>}
    {!!book.rows.length && <DesignList context={props} book={book} ready={ready}/>}
    <div className="stream-name">
      <label htmlFor="stream-name">{l('name')}</label>
      <input id="stream-name" data-testid="stream-name" type="text" value={book.name}
        readOnly={!canEdit||book.saving} maxLength={maxName} placeholder={book.legacy?l('legacy'):l('name')}
        ref={book.nameField} autoComplete="off" aria-invalid={!!book.invalid} aria-describedby="stream-status"
        onChange={event=>book.changeName(event.target.value)}/>
      {canEdit&&<button className="bd-btn primary" data-testid="stream-save" onClick={book.save}
        disabled={!valid||!dirty||book.saving||book.stale}>{book.saving?l('saving'):c('save')}</button>}
    </div>
    <div id="stream-status" role="status">
      {base&&<span>{book.title(base)} · r{base.revision} · {formatDateTime(base.changed)}</span>}
      {dirty&&<strong> {c('unsaved')}</strong>}
      {book.invalid&&<span role="alert">{l(book.invalid)}</span>}
      {book.legacy&&canEdit&&<p>{l('legacyHelp')}</p>}
      {book.stale&&<p role="alert">{l('conflict')} {base&&<>r{base.revision} → r{book.rows.find(row=>row.id===base.id)?.revision??'—'}</>}</p>}
      {book.stale&&recovery}
    </div>
    <p>{c('limits')}</p>
    <div className="stream-main">
      <div>
        <div className="stream-head">
          <strong>Kafka → Flink → {output?.datasourceType.replace('_SINK','')??'Doris / HBase'}</strong>
          <button className="ops-link" disabled={loading} onClick={async()=>{
            setBlocked(undefined);setLoading(true);try{await Promise.all([props.refresh(),book.refresh()])}finally{setLoading(false)}
          }}>{t('common.refresh')}</button>
        </div>
        {!!draft.dimensions.length && (!input || (draft.output && !output)) && !loading &&
          <p data-testid="stream-retained">{c('retained')} ({draft.dimensions.length})</p>}
        {!ready?<p role={props.error?'alert':'status'}>{props.error&&!loading?c('loadingError'):t('common.loading')}</p>:<>
          <div className="stream-pair">{picker('input',input)}{picker('output',output)}</div>
          <details><summary>{c('start')} · Flink / Kafka</summary><p>{c('policy')}</p></details>
          {input && <fieldset disabled={!canEdit||book.saving}>
            <legend>{c('mapping')} · {affected ? c('pendingFields')+' '+affected : draft.dimensions.length+' / '+fields.length}</legend>
            {affected>0 && <div className="stream-repair" data-testid="stream-repair">
              {[...missing,...changed].map(key=>{
                const available=changed.includes(key);
                const action=c(available?'acceptType':'dropMapping');
                const previous=draft.types?.[key];
                return <div key={key}>
                  <span><b>{key}</b> · {available
                    ? <>{typeof previous==='string'?previous:'—'} → {fieldType(input,key)}</>
                    : c('fieldGone')}</span>
                  <button className="bd-btn" aria-label={action+' · '+key} data-testid={'stream-repair-'+key}
                    onClick={()=>update(chooseField(draft,input,key,available))}>{action}</button>
                </div>;
              })}
            </div>}
            {fields.map(name=><label className="stream-row" key={name}>
              <input type="checkbox" value={name} checked={draft.dimensions.includes(name)}
                onChange={e=>update(chooseField(draft,input,name,e.target.checked))}/>
              <span>{name} <small>{fieldType(input,name)}</small></span>
              <span>{draft.dimensions.includes(name)&&!changed.includes(name)?'→ dimensions.'+name:'—'}</span>
            </label>)}
            <p>{c('output')} · finalVal</p>
          </fieldset>}
          <p className={issue?'stream-problem':'stream-valid'} role="status" data-testid="stream-validation">
            {c(affected && (issue==='wrongField'||issue==='noFields')?'reviewMapping':issue??'ok')}
          </p>
          {props.manage && <button className="ops-link" onClick={props.manage}>{t('nav.datasourcesFull')} →</button>}
        </>}
      </div>
      <aside>
        {!book.stale&&recovery}
        {!canEdit&&<p>{c('reviewOnly')}</p>}
        <p>{c('steps')}</p>
        {canEdit && <p>{c('transfer')}</p>}
        {blocked && <p role="alert" data-testid="stream-blocked">{c(blocked==='staleInput' && affected?'sourceFieldsChanged':blocked)}</p>}
        <div className="stream-actions">
          {launch!==undefined && <button className="bd-btn" disabled={!valid||!launch||book.saving||book.stale} data-testid="stream-prepare"
            onClick={prepare}>{c(loading?'checking':'deploy')}</button>}
          {rule!==undefined && <button className="bd-btn" disabled={!valid||!rule||book.saving||book.stale} data-testid="stream-rule"
            onClick={()=>input&&output&&rule&&rule(input,output,draft.dimensions)}>{c('rules')}</button>}
        </div>
        {launch===false && <p>{c('blocked')}</p>}
        {rule===false && <p>{c('ruleBusy')}</p>}
      </aside>
    </div>
    <ConfirmDialog open={visible&&!!switching} title={c('switchSource')}
      description={<>#{draft.input?.id} v{draft.input?.version} → {next?'#'+next.id+' v'+next.version:'—'}<br/>
        {c('remap')} {draft.dimensions.join(', ')||'—'}
        {!!removed.length && <><br/>{c('removed')} · {removed.join(', ')}</>}
        {unavailable && <><br/>{c('staleInput')}</>}
      </>}
      confirmDisabled={!canEdit||!ready||book.saving||unavailable}
      confirmLabel={c('confirmSource')} cancelLabel={l('keep')} onCancel={()=>setSwitching(undefined)}
      onConfirm={()=>{if(canEdit && ready && !unavailable && !book.saving)changeInput(next)}}/>
    <ConfirmDialog open={visible&&!!book.ask} title={l('discard')}
      description={<>{book.name||l('create')} · {l('to')} {book.ask?.plan?book.ask.plan.name+' · r'+(book.ask.plan.revision??'—'):switchTarget?book.title(switchTarget):l('create')}</>}
      confirmLabel={l('discardOpen')} cancelLabel={l('keep')} onCancel={()=>book.setAsk(undefined)}
      onConfirm={()=>book.ask?.plan?book.resume(book.ask.plan,true):book.switchTo(book.ask?.id,true)}/>
  </section>;

}
