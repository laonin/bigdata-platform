import {quality,qualityLabel} from './quality';
import { useState, useEffect } from 'react';
import { offlineApi } from '../../api/offline';
import { useI18n } from '../../i18n/I18nContext';
import type { Source, Task, Table, Lineage } from './model';

export function PublishReview({task,sources,lineage,analysis}:{task:Task;sources:Source[];lineage:boolean;analysis?:Lineage}) {
  const {t,locale,formatDateTime}=useI18n();
  const q=quality[locale];
  const draft=task.draft;
  const sql=draft.type.endsWith('_SQL');
  const source=sources.find(s=>s.id===draft.datasourceId && s.type===draft.type);
  const [times,setTimes]=useState<number[]>();
  const [loaded,setTables]=useState<{inputs:Table[];outputs:Table[];warnings:string[]}|null>();
  const tables=analysis ?? loaded;
  useEffect(()=>{
    let live=true;
    offlineApi.preview(draft,Date.now()).then(({fires})=>{
      if(live)setTimes(fires.filter(Number.isSafeInteger).slice(0,2));
    }).catch(()=>{if(live)setTimes([])});
    if(sql && lineage && !analysis)offlineApi.lineage(task).then(result=>{
      if(live)setTables(result);
    }).catch(()=>{if(live)setTables(null)});
    return ()=>{live=false};
  },[draft,task,sql,lineage,analysis]);
  const local=Intl.DateTimeFormat().resolvedOptions().timeZone;
  const formatter=new Intl.DateTimeFormat('en',{timeZone:local,timeZoneName:'longOffset'});
  const offset=(ms:number)=>formatter.formatToParts(ms).find(part=>part.type==='timeZoneName')?.value;
  return <span className="block space-y-2 [overflow-wrap:anywhere]">
    <strong className="block">#{task.id} · r{task.revision} · {task.code} · {draft.name}</strong>
    <span className="block">{draft.type} {sql && <> · {t('off.source')} #{draft.datasourceId} {source?[source.name,source.cluster,source.database].filter(Boolean).join(' / '):t('ux.unavailablePreview')}</>}</span>
    {draft.qualityRule && <span className="block" data-testid="publish-quality"><strong>{q.title} · {qualityLabel(q,draft.qualityRule)}</strong> {q.policy}</span>}
    {sql && (!lineage ? <span className="block">{t('ux.noReviewAccess')}</span> : tables ?
      <span className="block max-h-32 overflow-auto" tabIndex={0}>
        {(['inputs','outputs'] as const).map(key=><span className="block" key={key}>
          {t('off.'+key as 'off.inputs'|'off.outputs')} · {tables[key].map(row=>[row.cluster,row.database,row.table].filter(Boolean).join('.')).join(', ') || t('ux.notIdentified')}
        </span>)}
        {!!tables.warnings.length && <span>{t('ux.partialReview')}</span>}
      </span> : <span className="block">{tables===null?t('ux.unavailablePreview'):t('common.loading')}</span>)}
    <span className="block">{t('off.cron')} · {draft.cron} · {draft.zone}</span>
    <span className="block" aria-live="polite">{t('ux.localFires')} · {local}
      {times?.length? times.map(ms=><span className="block" key={ms}>{formatDateTime(ms)} · {offset(ms)}</span>):
        <span className="block">{times?t('ux.unavailablePreview'):t('common.loading')}</span>}
    </span>
  </span>;
}
