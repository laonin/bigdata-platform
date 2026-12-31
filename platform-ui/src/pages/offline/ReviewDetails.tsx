import {quality,qualityLabel} from './quality';
import { useI18n } from '../../i18n/I18nContext';
import { configChanges, decisionKeys, tableAddress, taskLabel, type Catalog, type Draft } from './model';

/** 無法無損讀取時保留來源字串，避免指向錯誤的表。 */
export function TableAddress({value}:{value:string}) {
  const table=tableAddress(value);
  if (!table) return <code>{value}</code>;
  return <details><summary className="cursor-pointer font-semibold">{table.database}.{table.table}</summary>
    <code className="bd-muted">{table.env} / {table.cluster}</code></details>;
}

export function SettingsDiff({before,after,catalog}:{before:Draft;after:Draft;catalog:Catalog}) {
  const {t,locale}=useI18n();
  const q=quality[locale], ruleChanged=before.qualityRule!==after.qualityRule;
  const changes=configChanges(before,after);
  const edges=(draft:Draft)=>draft.edges.map(edge=>taskLabel(catalog.tasks,edge.upstreamId)+' · #'+edge.upstreamId+
    ' (T'+edge.cycleOffset+') · '+t(decisionKeys[edge.decision])).sort();
  const a=edges(before), b=edges(after);
  const params=Array.from(new Set([...Object.keys(before.params),...Object.keys(after.params)]))
    .filter(k=>before.params[k]!==after.params[k]);
  const present=(key:string,value:string|number|boolean|null)=>{
    if(typeof value==='boolean')return t(value?'perm.active':'perm.inactive');
    if(key==='datasourceId' && value) return (catalog.sources.find(s=>s.id===value)?.name??'')+' #'+value;
    if(key==='folderId') return value ? (catalog.folders.find(f=>f.id===value)?.name??'')+' #'+value : t('off.root');
    return value ?? '—';
  };
  return <section className="space-y-2">
    <h3 className="bd-caption">{t('off.basic')} · {t('perm.changed')} {changes.length + Number(ruleChanged) + params.length +
      a.filter(x=>!b.includes(x)).length+b.filter(x=>!a.includes(x)).length}</h3>
    {ruleChanged && <p>{q.title} · {qualityLabel(q,before.qualityRule)} → {qualityLabel(q,after.qualityRule)}</p>}
    {changes.map(({key,label,before,after})=><div key={key} className="bd-grid">
      <strong>{t(label)}</strong><span>{present(key,before)} → {present(key,after)}</span></div>)}
    {a.filter(x=>!b.includes(x)).map(e=><div key={e} className="text-rose-700 dark:text-rose-300">− {e}</div>)}
    {b.filter(x=>!a.includes(x)).map(e=><div key={e} className="text-emerald-700 dark:text-emerald-300">+ {e}</div>)}
    {!!params.length && <p>{t('off.params')} · {params.join(', ')}</p>}
  </section>;
}
