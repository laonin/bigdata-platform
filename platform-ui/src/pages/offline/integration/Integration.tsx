import { useState } from 'react';
import { useI18n } from '../../../i18n/I18nContext';
import { ConfirmDialog } from '../../../components/ConfirmDialog';
import type { DatasourceAsset as Asset } from '../../../types/api';
import { eligible, formatCode, inspect, matchesRole, pin, type Scope, type Role } from './design';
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
  launch?:false|((source:Asset,sink:Asset)=>void);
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
  const {input,output,fields,issue}=inspect(draft,ready?assets:[],environment);
  const valid=ready&&!issue&&!!input&&!!output;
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
            update(inputRole?{input:selected,output:draft.output,dimensions:[]}:{...draft,output:selected});
          }}>
          <option value="">{c(!list.length?'empty':!options.length?'ineligible':inputRole?'pickInput':'pickOutput')}</option>
          {list.map(item=><option key={item.id} value={item.id} disabled={!eligible(item,environment)}>
            #{item.id} · {item.datasourceName} · {item.datasourceType}{!eligible(item,environment)?' · '+c('ineligible'):''}
          </option>)}
        </select>
      </label>
      {problem && <p className="stream-problem">#{previous?.id} · {l(problem)}</p>}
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
      {book.stale&&<p role="alert">{l('conflict')}</p>}
      {book.stale&&recovery}
    </div>
    <p>{c('limits')}</p>
    <div className="stream-main">
      <div>
        <div className="stream-head">
          <strong>Kafka → Flink → {output?.datasourceType.replace('_SINK','')??'Doris / HBase'}</strong>
          <button className="ops-link" disabled={loading} onClick={async()=>{
            setLoading(true);try{await Promise.all([props.refresh(),book.refresh()])}finally{setLoading(false)}
          }}>{t('common.refresh')}</button>
        </div>
        {!ready?<p role={props.error?'alert':'status'}>{props.error&&!loading?c('loadingError'):t('common.loading')}</p>:<>
          <div className="stream-pair">{picker('input',input)}{picker('output',output)}</div>
          <details><summary>{c('start')} · Flink / Kafka</summary><p>{c('policy')}</p></details>
          <fieldset disabled={!canEdit||book.saving}>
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
        {!book.stale&&recovery}
        {!canEdit&&<p>{c('reviewOnly')}</p>}
        <p>{c('steps')}</p>
        {canEdit && <p>{c('transfer')}</p>}
        <div className="stream-actions">
          {launch!==undefined && <button className="bd-btn" disabled={!valid||!launch||book.saving||book.stale} data-testid="stream-prepare"
            onClick={()=>input&&output&&launch&&launch(input,output)}>{c('deploy')}</button>}
          {rule!==undefined && <button className="bd-btn" disabled={!valid||!rule||book.saving||book.stale} data-testid="stream-rule"
            onClick={()=>input&&output&&rule&&rule(input,output,draft.dimensions)}>{c('rules')}</button>}
        </div>
        {launch===false && <p>{c('blocked')}</p>}
        {rule===false && <p>{c('ruleBusy')}</p>}
      </aside>
    </div>
    <ConfirmDialog open={visible&&!!book.ask} title={l('discard')}
      description={<>{book.name||l('create')} · {l('to')} {switchTarget?book.title(switchTarget):l('create')}</>}
      confirmLabel={l('discardOpen')} cancelLabel={l('keep')} onCancel={()=>book.setAsk(undefined)}
      onConfirm={()=>book.switchTo(book.ask?.id,true)}/>
  </section>;

}
