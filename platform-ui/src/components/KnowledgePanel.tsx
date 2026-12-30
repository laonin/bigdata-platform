import {useLayoutEffect, useRef} from 'react';
import {useI18n} from '../i18n/I18nContext';
import type {FeatureKnowledgeItem} from '../types/api';
import type {useKnowledgeSearch} from '../hooks/useKnowledgeSearch';

type Props = {
  kb: ReturnType<typeof useKnowledgeSearch>;
  rebuilding:boolean;
  rebuild?:()=>void;
  ask?:(item:FeatureKnowledgeItem)=>void;
};

export function KnowledgePanel({kb,rebuild,rebuilding,ask}:Props) {
  const {t,formatTime}=useI18n();
  const input=useRef<HTMLInputElement>(null);
  const retry=useRef<HTMLButtonElement>(null);
  const recovering=useRef(false);
  const {result}=kb;
  const noMatch=result.phase==='ready' && !result.items.length && kb.filtered;
  const status=(value:number)=>t(value===0?'feat.statusPending':value===1?'feat.statusOnline':
    value===2?'feat.statusFailed':value===3?'feat.statusDisabled':'ops.statusUnknown');

  // Keep focus on a durable control while the retry button is unmounted.
  // Do not move it again if the operator has started a different interaction.
  useLayoutEffect(()=>{
    if(!recovering.current || result.phase==='loading')return;
    recovering.current=false;
    if(result.phase==='error' && document.activeElement===input.current)retry.current?.focus();
  },[result]);

  return <section className="kb-panel" data-testid="feature-knowledge-panel" aria-labelledby="kb-heading">
    <header>
      <div>
        <h2 id="kb-heading">{t('kb.title')}</h2>
        <p>{t('ux.kbScope')}</p>
      </div>
    </header>
    <div className="kb-criteria">
      <label>{t('kb.searchLabel')}
        <input type="search" ref={input} data-testid="kb-search-input" aria-label={t('kb.searchLabel')}
          autoComplete="off" placeholder={t('kb.searchPlaceholder')} value={kb.query}
          onChange={e=>{recovering.current=false;kb.setQuery(e.target.value)}}/>
      </label>
      <label>{t('kb.statusLabel')}
        <select data-testid="kb-status-filter" aria-label={t('kb.statusLabel')} value={kb.status}
          onChange={e=>{recovering.current=false;kb.setStatus(e.target.value)}}>
          <option value="ALL">{t('kb.statusAll')}</option>
          {[1,0,2,3].map(s=><option key={s} value={s}>{status(s)}</option>)}
        </select>
      </label>
      <div className="kb-actions">
        {(kb.query || kb.filtered) && <button className="ops-link" type="button" data-testid="kb-clear"
        onClick={()=>{recovering.current=false;kb.clear();input.current?.focus()}}>{t('kb.clear')}</button>}
        {rebuild && (rebuilding || (!noMatch && result.phase!=='error')) &&
          <details className="kb-maintenance">
            <summary>{t('ux.kbManage')}</summary>
            <p>{t('ux.kbAll')}</p>
            <button className="bd-btn" type="button" disabled={rebuilding} data-testid="kb-rebuild-btn" onClick={rebuild}>
              {t(rebuilding?'kb.rebuildingBtn':'kb.rebuildBtn')}
            </button>
          </details>}
      </div>
    </div>
    {result.phase==='loading' ?
      <div className="kb-message" role="status" data-testid="kb-loading">{t('common.loading')}</div> :
    result.phase==='error' ?
      <div className="kb-message" role="alert" data-testid="kb-error">
        <strong>{t('kb.readError')}</strong>
        <button ref={retry} className="bd-btn" type="button" data-testid="kb-retry"
          onClick={()=>{recovering.current=true;input.current?.focus();kb.refresh()}}>{t('common.retry')}</button>
      </div> :
    !result.items.length ?
      <div className="kb-message" role="status" data-testid={noMatch?'kb-no-match':'kb-empty'}>
        <strong>{t(noMatch?'kb.emptyTitle':'kb.noContent')}</strong>
        <p>{t(noMatch?'kb.noMatchHint':'ux.readKnowledge')}</p>
      </div> :
      <>
        <p role="status" className="kb-count">{t('ux.kbShown',{count:result.items.length})}</p>
        {result.items.map(item=><article key={item.featureCode} data-testid={'kb-card-'+item.featureCode}>
          <header>
            <div><h3>{item.featureName}</h3><p>{item.featureCode}{item.featureVersion!=null && ' · v'+item.featureVersion}</p></div>
            <span>{t('ux.kbIndexed')} · {status(item.featureStatus)}</span>
          </header>
          <dl>
            <div><dt>{t('kb.colSource')}</dt><dd>{[item.sourceDatasourceCode,item.sourceTable].filter(Boolean).join(' · ')||'—'}</dd></div>
            <div><dt>{t('feat.dimensionsLabel')}</dt><dd>{item.dimensions?.join(', ')||'—'}</dd></div>
            <div><dt>{t('kb.colWindow')}</dt><dd>{item.windowDescription||item.windowType||'—'}</dd></div>
            <div><dt>{t('kb.colStorage')}</dt><dd>{[item.storageType,item.targetTable].filter(Boolean).join(' → ')||'—'}</dd></div>
            <div className="kb-wide"><dt>{t('kb.colFormula')}</dt><dd>
              {[item.metricType,item.accumulatorType,item.formulaDescription].filter(Boolean).join(' · ')||'—'}
            </dd></div>
            {!!item.filterConditions?.length && <div className="kb-wide"><dt>{t('kb.colFilters')}</dt>
              <dd>{item.filterConditions.join(' && ')}</dd></div>}
          </dl>
          <footer>
            <span>{t('kb.colSyncedAt')} · {item.syncedAt?formatTime(item.syncedAt):'—'}</span>
            {item.backfillStatus && <span>{t('ux.kbBaseline')} · {item.backfillStatus}</span>}
            {ask && <button className="ops-link" type="button" data-testid={'kb-ask-ai-'+item.featureCode}
              onClick={()=>ask(item)}>{t('kb.askAiBtn')}</button>}
          </footer>
        </article>)}
      </>}
  </section>;
}
