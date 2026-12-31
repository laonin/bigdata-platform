import {quality,qualityLabel} from './quality';
import { useState, useEffect } from 'react';
import { offlineApi } from '../../api/offline';
import { useI18n } from '../../i18n/I18nContext';
import { historicalSelfOffsets, selfDependencyBootstrapCopy, type Source, type Task, type Table, type Lineage } from './model';

export interface PublishRetryInfo {
  requestId: string;
  code?: string;
  unknownOutcome?: boolean;
}

export function PublishReview({task,sources,lineage,analysis,retryInfo}:{task:Task;sources:Source[];lineage:boolean;analysis?:Lineage;retryInfo?:PublishRetryInfo}) {
  const {t,locale,formatDateTime}=useI18n();
  const q=quality[locale];
  const retryText = {
    'zh-TW': retryInfo?.unknownOutcome
      ? `前次發佈結果未明（${retryInfo.code ?? 'TIMEOUT'}）。已儲存草稿 r${task.revision} 保持完整，將以原冪等鍵先對帳再重試，不會重複建立版本。`
      : `前次發佈未完成（${retryInfo?.code ?? 'WORKER_UNAVAILABLE'}）。已儲存草稿 r${task.revision} 保持完整，無須重新儲存即可直接重試發佈。`,
    'zh-CN': retryInfo?.unknownOutcome
      ? `上次发布结果未明（${retryInfo.code ?? 'TIMEOUT'}）。已保存草稿 r${task.revision} 保持完整，将使用原幂等键先对账再重试，不会重复创建版本。`
      : `上次发布未完成（${retryInfo?.code ?? 'WORKER_UNAVAILABLE'}）。已保存草稿 r${task.revision} 保持完整，无需重新保存即可直接重试发布。`,
    en: retryInfo?.unknownOutcome
      ? `Previous publish outcome was uncertain (${retryInfo.code ?? 'TIMEOUT'}). Saved draft r${task.revision} is intact; retrying will reconcile first with the same idempotency key without creating duplicate versions.`
      : `Previous publish did not complete (${retryInfo?.code ?? 'WORKER_UNAVAILABLE'}). Saved draft r${task.revision} is intact; you can retry publish directly without re-saving.`,
    ja: retryInfo?.unknownOutcome
      ? `前回の公開結果が不明です（${retryInfo.code ?? 'TIMEOUT'}）。保存済み下書き r${task.revision} は保持されています。同じ冪等キーで照合してから再試行するため重複版は作成されません。`
      : `前回の公開が完了しませんでした（${retryInfo?.code ?? 'WORKER_UNAVAILABLE'}）。保存済み下書き r${task.revision} は保持されているため、再保存せずに直接再公開できます。`,
  }[locale];
  const draft=task.draft;
  const selfOffsets=historicalSelfOffsets(task);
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
    {retryInfo && <span role="status" data-testid="publish-retry-notice" className="block rounded border border-amber-500/50 bg-amber-500/10 p-2 text-xs">
      {retryText}
    </span>}
    {selfOffsets.length > 0 && <span role="note" data-testid="self-dep-bootstrap-hint" className="block rounded border border-sky-500/50 bg-sky-500/10 p-2 text-xs">
      {selfDependencyBootstrapCopy(locale, selfOffsets)}
    </span>}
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
