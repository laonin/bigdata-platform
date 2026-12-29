import { useState } from 'react';
import { WorkbenchDrawer } from '../../components/WorkbenchDrawer';
import { useI18n } from '../../i18n/I18nContext';
import { affectedTasks } from './graph';
import { type Source, putEdge, taskLabel, type Task, type Lineage, type Dependency } from './model';

/** 解析結果是暫存差異，明確確認後才回填草稿。多個候選只能由使用者選擇。 */
export function LineageReview({analysis,tasks,apply,close,current,sources}: {
  current:Task; sources:Source[];
  analysis:Lineage; tasks:Task[]; apply?:(edges:Dependency[])=>void; close:()=>void;
}) {
  const {t} = useI18n();
  const [edges,setEdges] = useState(analysis.edges);
  const candidates = [...new Set([...edges.map(x => x.upstreamId),...Object.values(analysis.multiple).flat()])];
  const label = (id:number) => taskLabel(tasks,id);
  const decisions={AUTO_CONFIRMED:t('ux.auto'),AUTO_SUGGESTED:t('ux.review'),MANUAL_PINNED:t('off.pin'),MANUAL_EXCLUDED:t('off.exclude')};
  const downstream=affectedTasks(tasks,current.id);
  const pending=edges.some(e=>e.decision==='AUTO_SUGGESTED');
  return <WorkbenchDrawer title={t('off.lineage')} close={close}>
    <p>{t('off.confidence')} <code className="bd-badge">{analysis.confidence==='AST'?t('ux.parse'):analysis.confidence}</code></p>
    {analysis.warnings.map((message,i) => <p className="bd-error" key={i}>{message}</p>)}
    <div className="bd-grid">
      {(['inputs','outputs','internal'] as const).map(field => <section key={field} className="bd-panel p-3">
        <h3 className="bd-caption">{t(`off.${field}`)}</h3>
        {analysis[field].map((table,i) => <details key={i} className="text-xs py-1">
          <summary className="cursor-pointer font-semibold">
          {table.database}.{table.table} · {sources.find(s=>s.physicalClusterId===table.cluster)?.name ?? t("common.details")}</summary><code>{table.env} / {table.cluster}</code></details>)}
        {!analysis[field].length && '—'}
      </section>)}
      <section className="bd-panel p-3"><h3 className="bd-caption">{t('off.unresolved')}</h3>
        {analysis.unresolved.join(', ') || '—'}</section>
      {(['added','removed'] as const).map(field => <div key={field}>
        <h3 className="bd-caption">{t(`off.${field}`)}</h3>
        {analysis[field].map(e => label(e.upstreamId) + ' (' + e.cycleOffset + ')').join(', ') || '—'}</div>)}
    </div>
    <details><summary className="cursor-pointer">{t('ux.impact')} · {downstream.length}</summary>
      {downstream.map(label).join(', ') || '—'}</details>
    {(Object.keys(analysis.multiple).length>0 || pending) && <p className="bd-error">{t('off.multiple')} · {t('ux.conflicts')}</p>}
    {Object.entries(analysis.multiple).map(([table,ids]) => <p key={table}>{table} → {ids.map(label).join(', ')}</p>)}
    {candidates.map(id => {
      const decision = edges.find(e => e.upstreamId === id && e.cycleOffset===0)?.decision;
      return <div key={id} className="bd-row"><span className="mr-auto">{label(id)} {decision && <span className={'bd-badge '+(decision==='MANUAL_EXCLUDED'?'fail':'active')}>{decisions[decision]}</span>}</span>
        {apply && (['MANUAL_PINNED','MANUAL_EXCLUDED'] as const).map(mode => <button key={mode}
          className="bd-btn" aria-pressed={decision===mode} onClick={() => setEdges(
            putEdge(edges,{upstreamId:id,cycleOffset:0,decision:mode}))}>{t(mode==='MANUAL_PINNED'?'off.pin':'off.exclude')}</button>)}
      </div>;
    })}
    <div className="bd-row">
      <button className="bd-btn" onClick={close}>{t('off.ignore')}</button>
      {apply && <button className="bd-btn primary" disabled={pending}
        onClick={() => apply(edges)}>{t('off.confirmed')}</button>}
    </div>
  </WorkbenchDrawer>;
}
