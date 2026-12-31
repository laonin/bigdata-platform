import {folderCopy} from './folderCopy';
import {countable,quality,qualityLabel,qualityRules} from './quality';
import { useState } from 'react';
import { Plus, X } from 'lucide-react';
import { useI18n } from '../../i18n/I18nContext';
import { usePermission } from '../../security/PermissionGate';
import { decisionKeys, engines, historicalSelfOffsets, putEdge, selfDependencyBootstrapCopy, taskLabel, type Catalog, type Task, type Draft } from './model';

type Props = {alternative?:string;errors?:Record<string,string>;cycle:number[];task:Task; catalog:Catalog; editable:boolean; update:(patch:Partial<Draft>)=>void; code:(value:string)=>void};
/** 編輯草稿的排程、來源和依賴偏移，透過父層更新當前頁籤，已發佈版本不受影響。 */
export function Properties({alternative,errors={},cycle,task,catalog,editable,update,code}: Props) {
  const { t,locale } = useI18n();
  const q=quality[locale];
  const { act,has } = usePermission();
  const note=(field:string)=>errors[field] && <span role="alert" className="bd-error">{errors[field]}</span>;
  const draft = task.draft;
  const [param,setParam] = useState('');
  const [value,setValue] = useState('');
  const [upstream,setUpstream] = useState(0);
  const [offset,setOffset] = useState(0);
  const numeric = (key:'priority'|'timeoutSeconds'|'maxRetries'|'retrySeconds'|'maxParallel',label:string,min:number) =>
    <label className="bd-label">{label}<input type="number" min={min} value={draft[key]}
      onChange={e => update({[key]: Number(e.target.value)})}/></label>;
  const sources = catalog.sources.filter(s => s.type === draft.type);
  const selected=sources.find(s=>s.id===draft.datasourceId);
  const status=(s:Catalog['sources'][number])=>t(s.availability==='UNVERIFIED'?'ux.srcInvalid':s.availability==='CONFLICT'?'ux.srcConflict':s.availability==='UNMAPPED'?'ux.unmapped':'ux.mapped');
  const blocked=sources.filter(s=>s.availability==='UNVERIFIED'||s.availability==='CONFLICT');
  const folders = catalog.folders;
  const missingFolder=!!draft.folderId && !folders.some(f=>f.id===draft.folderId);
  const selfOffsets = historicalSelfOffsets(task);
  return <div className="p-3 space-y-3">
    <fieldset disabled={!editable} className="space-y-3">
      <h3 className="bd-caption">{t('off.basic')}</h3>
      <label className="bd-label">{t('off.code')}<span className="bd-muted">{t(!task.id && act('scheduler:lineage:view') && draft.type.endsWith('_SQL')?'ux.codeHint':'ux.fixed')}</span>{note('code')}<input placeholder={t('ux.codeExample')} data-field="code" aria-invalid={!!errors.code} value={task.code} disabled={!!task.id} maxLength={64} required onChange={e => code(e.target.value)}/></label>
      {alternative&&<button type="button" className="ops-link break-all" data-testid="use-free-code" onClick={()=>{
        code(alternative);
        requestAnimationFrame(()=>document.querySelector<HTMLInputElement>('.bd-studio [data-field="code"]')?.select());
      }}>{t('ux.useFree')} · {alternative}</button>}
      <label className="bd-label">{t('off.name')}{note('name')}<input data-field="name" aria-invalid={!!errors.name} value={draft.name} required onChange={e => update({name:e.target.value})}/></label>
      <label className="bd-label">{t('off.owner')}{note('owner')}<input data-field="owner" aria-invalid={!!errors.owner} value={draft.owner} onChange={e => update({owner:e.target.value})}/></label>
      <label className="bd-label">{t('off.folder')}{missingFolder && <span role="alert" className="bd-error">{folderCopy[locale].missing}</span>}
        <select data-field="folder" aria-invalid={missingFolder} value={draft.folderId} onChange={e => update({folderId:Number(e.target.value)})}>
        {missingFolder && <option disabled value={draft.folderId}>#{draft.folderId}</option>}
        <option value={0}>{t('off.root')}</option>{folders.map(f => <option key={f.id} value={f.id}>{f.name} · #{f.id}</option>)}
      </select></label>
      <label className="bd-label">{t('off.type')}<select value={draft.type} onChange={e => {
        const type = engines.find(x => x === e.target.value);
        if (type) update({type,datasourceId:null,confirmed:false});
      }}>{engines.filter(x => x !== 'SHELL' || act('scheduler:task:shell')).map(x => <option key={x} disabled={!!draft.qualityRule&&!countable(x)}>{x}</option>)}</select></label>
      {(draft.type.endsWith('_SQL') || draft.type==='PYTHON') && <div className="bd-label"><label htmlFor="studio-source">{t('off.source')}</label>
        {note('source')}<select id="studio-source" data-field="source" aria-invalid={!!errors.source} className="bd-source" value={draft.datasourceId ?? ''} onChange={e => update({datasourceId:Number(e.target.value) || null,confirmed:false})}>
          <option value="">{t(sources.length ? 'off.select' : 'off.empty')}</option>
          {sources.map(s => <option disabled={['CONFLICT','UNVERIFIED'].includes(s.availability??'')} key={s.id} title={s.physicalClusterId} value={s.id}>#{s.id} · {s.name} · {s.database} {s.cluster} {['CONFLICT','UNVERIFIED'].includes(s.availability??'')?' · '+status(s):''}</option>)}
        </select>
        {catalog.sourceError ? <span role="alert" className="bd-error">{t('ux.srcError')}</span>
         : selected ? <span className="bd-muted"><span className="break-all">{selected.name} · {selected.cluster??selected.type}</span><br/>{status(selected)}</span>
         : !has('datasources:datasource:view') ? <span className="bd-muted">{t('ux.srcDenied')}</span>
         : !sources.length ? <span className="bd-muted">{t('ux.srcEmpty')}</span>
         : <span className="bd-muted">{!errors.source && t('ux.noSource')}</span>}
        {selected?.availability==='UNMAPPED'&&!catalog.sourceError&&<details id="source-handoff">
          <summary className="cursor-pointer ops-link">{t('ux.executionHelp')}</summary>
          <p>{t('ux.handoff')}</p>
          <code className="break-all">#{selected.id} · {selected.type} / {selected.cluster} / {selected.database} / {selected.physicalClusterId}</code>
        </details>}
        {!!blocked.length && !catalog.sourceError && <details><summary className="cursor-pointer bd-muted">{t('ux.blocked')} · {blocked.length}</summary>
          {blocked.map(s=><p key={s.id}>#{s.id} · {s.name} · {status(s)}</p>)}</details>}
        </div>}
      <details open><summary className="bd-caption cursor-pointer py-1">{t('off.cron')}</summary>
        <div className="space-y-2">
          <label className="bd-label">Cron<span className="bd-muted">{t('ux.cronGuide')}</span><input data-field="cron" className="font-mono" value={draft.cron} onChange={e => update({cron:e.target.value})}/></label>
          <label className="bd-label">{t('off.zone')}<input value={draft.zone} onChange={e => update({zone:e.target.value})}/></label>
          <div className="grid grid-cols-2 gap-2">
            {numeric('priority',t('off.priority'),0)}{numeric('maxParallel',t('off.parallel'),1)}
            {numeric('timeoutSeconds',t('off.timeout'),1)}{numeric('maxRetries',t('off.retries'),0)}
            {numeric('retrySeconds',t('off.retry'),1)}
          </div>
          <label className="bd-row"><input type="checkbox" checked={draft.exponential} onChange={e => update({exponential:e.target.checked})}/>{t('off.exp')}</label>
          <label className="bd-row"><input type="checkbox" aria-describedby="bd-retry-terms" checked={draft.idempotent} onChange={e => update({idempotent:e.target.checked})}/>{t('off.idempotent')}</label>
          <p id="bd-retry-terms" className="bd-muted">{t('ux.retryTerms')}</p>
          {draft.type.endsWith('_SQL') && <p className="bd-muted">{t('ux.retrySql')}</p>}
          {countable(draft.type) && <label className="bd-label">{q.title}
            <select data-testid="quality-rule" value={draft.qualityRule??''}
              onChange={e=>update({qualityRule:qualityRules.find(r=>r===e.target.value)})}>
              <option value="">{q.off}</option>
              {qualityRules.map(r=><option key={r} value={r}>{qualityLabel(q,r)}</option>)}
            </select>
            {draft.qualityRule && <span className="bd-muted">{qualityLabel(q,draft.qualityRule)} · {q.policy}</span>}
          </label>}
        </div>
      </details>
      <details><summary className="bd-caption cursor-pointer py-1">{t('off.params')}</summary>
        <div className="space-y-2">
          {Object.entries(draft.params).map(([k,v]) => <div key={k} className="bd-row">
            <code className="flex-1">{k} = {v}</code><button aria-label={t('common.delete')} onClick={() => {
              const params = {...draft.params};delete params[k];update({params,confirmed:false});
            }}><X size={15}/></button></div>)}
          <input placeholder={t('off.key')} value={param} onChange={e => setParam(e.target.value)}/>
          <input placeholder={t('off.value')} value={value} onChange={e => setValue(e.target.value)}/>
          <button className="bd-btn" disabled={!param || !value} onClick={() => {
            update({params:{...draft.params,[param]:value},confirmed:false});setParam('');setValue('');
          }}><Plus size={14}/>{t('perm.grant')}</button>
        </div>
      </details>
      <label className="bd-label">{t('off.tags')}<input value={draft.tags ?? ''} onChange={e => update({tags:e.target.value})}/></label>
      <label className="bd-label">{t('off.description')}<textarea value={draft.description ?? ''} onChange={e => update({description:e.target.value})}/></label>
    </fieldset>
    <details open data-field="dependencies"><summary className="bd-caption cursor-pointer py-1">{t('off.upstream')}</summary>
      {selfOffsets.length > 0 && <p role="note" data-testid="self-dep-bootstrap-hint" className="mb-2 rounded border border-sky-500/50 bg-sky-500/10 p-2 text-xs">
        {selfDependencyBootstrapCopy(locale, selfOffsets)}
      </p>}
      {draft.edges.map(edge => <div className={'bd-row mb-2 ' + (edge.cycleOffset===0 && cycle?.some((id,index) =>
        id===task.id && cycle[index+1]===edge.upstreamId) ? 'bd-error' : '')} key={edge.upstreamId + '/' + edge.cycleOffset}>
        <span>{taskLabel(catalog.tasks,edge.upstreamId)} ({edge.cycleOffset})</span>
        <small className="bd-badge">{t(decisionKeys[edge.decision])}</small>
        {editable && act('scheduler:lineage:manage') && <button aria-label={t('common.delete')} onClick={() =>
          update({edges:draft.edges.filter(x => x !== edge)})}><X size={14}/></button>}
      </div>)}
      {editable && act('scheduler:lineage:manage') && <div className="space-y-2">
        <select value={upstream} aria-label={t('off.upstream')} onChange={e => setUpstream(Number(e.target.value))}>
          <option value={0}>{t('off.select')}</option>
          {catalog.tasks.map(task => <option key={task.id} value={task.id}>{task.code} · {task.draft.name}</option>)}
        </select>
        <label className="bd-label">{t('off.offset')}<input type="number" min={-366} max={0} value={offset} onChange={e => setOffset(Number(e.target.value))}/></label>
        <p className="bd-muted" data-testid="dependency-offset-help">{t('off.offsetHelp')}</p>
        <div className="bd-row">{(['MANUAL_PINNED','MANUAL_EXCLUDED'] as const).map(decision =>
          <button className="bd-btn" key={decision} disabled={!upstream || !Number.isInteger(offset) || offset < -366 || offset > 0 || (task.id===upstream && offset===0)} onClick={() =>
            update({edges:putEdge(draft.edges,{upstreamId:upstream,cycleOffset:offset,decision})})}>
            {t(decision === 'MANUAL_PINNED' ? 'off.pin' : 'off.exclude')}</button>)}</div>
      </div>}
    </details>
    <h3 className="bd-caption">{t('off.downstream')}</h3>
    {catalog.tasks.filter(x => x.draft.edges.some(e => e.upstreamId === task.id && e.decision !== 'MANUAL_EXCLUDED'))
      .map(x => <span key={x.id} className="bd-badge">{x.code}</span>)}
  </div>;
}
