import { useState } from 'react';
import { WorkbenchDrawer } from '../../components/WorkbenchDrawer';
import { useI18n } from '../../i18n/I18nContext';
import { putEdge, taskLabel, type Task, type Lineage, type Dependency } from './model';

/** 解析結果是暫存差異，明確確認後才回填草稿。多個候選只能由使用者選擇。 */
export function LineageReview({analysis,tasks,apply,close}: {
  analysis:Lineage; tasks:Task[]; apply?:(edges:Dependency[])=>void; close:()=>void;
}) {
  const {t} = useI18n();
  const [edges,setEdges] = useState(analysis.edges);
  const candidates = [...new Set([...edges.map(x => x.upstreamId),...Object.values(analysis.multiple).flat()])];
  const label = (id:number) => taskLabel(tasks,id);
  return <WorkbenchDrawer title={t('off.lineage')} close={close}>
    <p>{t('off.confidence')} <code className="bd-badge">{analysis.confidence}</code></p>
    {analysis.warnings.map((message,i) => <p className="bd-error" key={i}>{message}</p>)}
    <div className="bd-grid">
      {(['inputs','outputs','internal'] as const).map(field => <section key={field} className="bd-panel p-3">
        <h3 className="bd-caption">{t(`off.${field}`)}</h3>
        {analysis[field].map((table,i) => <p key={i} className="font-mono text-xs py-1">
          {table.database}.{table.table} <span className="bd-muted">@ {table.env} / {table.cluster}</span></p>)}
        {!analysis[field].length && '—'}
      </section>)}
      <section className="bd-panel p-3"><h3 className="bd-caption">{t('off.unresolved')}</h3>
        {analysis.unresolved.join(', ') || '—'}</section>
      {(['added','removed'] as const).map(field => <div key={field}>
        <h3 className="bd-caption">{t(`off.${field}`)}</h3>
        {analysis[field].map(e => label(e.upstreamId) + ' (' + e.cycleOffset + ')').join(', ') || '—'}</div>)}
    </div>
    <h3 className="bd-caption">{t('off.multiple')}</h3>
    {Object.entries(analysis.multiple).map(([table,ids]) => <p key={table}>{table} → {ids.map(label).join(', ')}</p>)}
    {candidates.map(id => {
      const decision = edges.find(e => e.upstreamId === id && e.cycleOffset===0)?.decision;
      return <div key={id} className="bd-row"><span className="mr-auto">{label(id)} <small>{decision}</small></span>
        {apply && (['MANUAL_PINNED','MANUAL_EXCLUDED'] as const).map(mode => <button key={mode}
          className="bd-btn" aria-pressed={decision===mode} onClick={() => setEdges(
            putEdge(edges,{upstreamId:id,cycleOffset:0,decision:mode}))}>{t(mode==='MANUAL_PINNED'?'off.pin':'off.exclude')}</button>)}
      </div>;
    })}
    <div className="bd-row">
      <button className="bd-btn" onClick={close}>{t('off.ignore')}</button>
      {apply && <button className="bd-btn primary" disabled={edges.some(edge => edge.decision==='AUTO_SUGGESTED')}
        onClick={() => apply(edges)}>{t('off.confirmed')}</button>}
    </div>
  </WorkbenchDrawer>;
}
