import {useI18n} from '../i18n/I18nContext';
import type {FeatureDraftResponse} from '../types/api';
import {evaluateExample,matchesRule, type Rule} from '../utils/featureExamples';

export function RuleExample({rule}:{rule:Rule}){
  const {t}=useI18n();
  const {samples,values}=evaluateExample(rule);
  return <div className="rule-example" data-testid="rule-example">
    <strong>{rule.filter?'MAX(amount) · biz_type = WITHDRAW':'COUNT(1)'} · user_id</strong>
    <p>{t('ux.aiScope',{days:rule.days})}</p>
    {rule.metric==='MAX'&&<p>{t('ux.aiOriginal')}</p>}
    <p>{t('ux.aiDays',{n:rule.days-1,hours:rule.days*24})}</p>
    <details>
      <summary>{t('ux.aiSample')} · {values.map(([user,value])=>user+' = '+value).join(' · ')}</summary>
      <p>{t('ux.aiSampleHint')}</p>
      <table>
        <thead><tr><th>UTC</th><th>user_id</th><th>biz_type</th><th>amount</th><th>{t('ux.aiIncluded')}</th></tr></thead>
        <tbody>{samples.map((row,i)=><tr key={i}>
          <td title={new Date(row.time).toISOString()}>D−{row.day}</td>
          <td>{row.user}</td><td>{row.type}</td><td>{row.amount}</td>
          <td>{t(row.included?'ux.aiIncluded':'ux.aiExcluded')}</td>
        </tr>)}</tbody>
      </table>
    </details>
  </div>;
}

export function DraftScope({draft,edited}:{draft:FeatureDraftResponse;edited:boolean}){
  const {t}=useI18n();
  const s=draft.coreLogicSummary;
  const days=(s.windowSizeSeconds??0)/86400;
  if(edited||draft.scriptOrigin!=='COMPILER_TEMPLATE'||s.windowType!=='ROLLING'||days<2||!Number.isInteger(days))return null;
  const rule:Rule={days, metric:s.metricType==='MAX'?'MAX':'COUNT',filter:s.metricType==='MAX'?'WITHDRAW':''};
  return <section className="ai-check" data-testid="draft-scope">
    <strong>#{draft.datasourceId} {s.sourceDatasourceCode} → #{draft.sinkDatasourceId} {s.targetTable}</strong>
    {s.providerId==='platform-rule' && s.metricType==='MAX' && s.filterBizType==='WITHDRAW'
       && s.fxTable && s.fxQualifier && draft.lookupDatasourceIds?.length===1 &&
      <div data-testid="usd-scope">
        <strong>{t('ux.usdMax')}</strong>
        <p>#{draft.lookupDatasourceIds[0]} {s.fxTable}.{s.fxQualifier} · biz_type = WITHDRAW</p>
        <p>{t('ux.aiScope',{days})}</p>
      </div>}
    {matchesRule(rule,s)&&!draft.lookupDatasourceIds?.length?<RuleExample rule={rule}/>:
      <p>{t('ux.aiDays',{n:days-1,hours:days*24})}</p>}
  </section>;
}
