import {useState, type ReactNode} from 'react';
import {AlertTriangle, ArrowLeft, ArrowRight, CalendarDays, ChevronDown, Filter} from 'lucide-react';
import {useI18n, type Locale} from '../i18n/I18nContext';
import type {FeatureDraftResponse} from '../types/api';
import './AiWithdrawalReview.css';

interface ReviewText {
  status:(rev:number)=>string;
  title:string;
  window:(days:number)=>string;
  events:string;
  risk:string;
  prices:string;
  scripts:string;
  more:string;
}

const text:Record<Locale,ReviewText>={
  'zh-TW':{
    status:r=>'草稿 r'+r+' · 未入庫',
    title:'每位用戶的最高單筆出金（USD）',
    window:d=>'近 '+d+' 天按 UTC 劃日，含今日至今，不補歷史。',
    events:'用戶 ID 不可空白，金額須大於 0。跨幣別逐筆換算後再比較。',
    risk:'幣價未核實，最高額可能偏低',
    prices:'USD、USDT 按 1 計。缺幣別或匯率時，該筆計 0。需用市價時請勿啟用。',
    scripts:'核對腳本', more:'公式與欄位',
  },
  'zh-CN':{
    status:r=>'草稿 r'+r+' · 未入库',
    title:'每位用户的最高单笔出金（USD）',
    window:d=>'近 '+d+' 天按 UTC 划日，含今天至今，不补历史。',
    events:'用户 ID 不可为空，金额须大于 0。跨币种逐笔换算后再比较。',
    risk:'币价未核实，最高额可能偏低',
    prices:'USD、USDT 按 1 计。缺币种或汇率时，该笔计 0。需用市价时请勿启用。',
    scripts:'核对脚本', more:'公式与字段',
  },
  ja:{
    status:r=>'下書き r'+r+' · 未登録',
    title:'ユーザー別の最大出金額（USD）',
    window:d=>'直近'+d+'日間（UTC、今日の現時点まで）。過去分の補完なし。',
    events:'ユーザー ID がある正の出金のみ。全通貨を取引ごとに換算して比較。',
    risk:'価格は未確認。過小評価の恐れあり',
    prices:'USD と USDT は 1、通貨・レート欠損は 0。時価が必要なら有効化しないでください。',
    scripts:'コードを確認', more:'式と項目',
  },
  en:{
    status:r=>'Draft r'+r+' · Not registered',
    title:'Largest withdrawal per user (USD)',
    window:d=>'Last '+d+' UTC days through now. No backfill.',
    events:'Positive amounts with a user ID only. Convert each, then compare across currencies.',
    risk:'Unverified rates can lower the result',
    prices:'USD and USDT use 1. Missing currency or rate counts as 0. Don’t enable if you need market rates.',
    scripts:'Review scripts', more:'Formula & fields',
  },
};

interface Props {
  draft:FeatureDraftResponse;
  days:number;
  onBack:()=>void;
  onScripts:()=>void;
  children:ReactNode;
}

export function AiWithdrawalReview({draft,days,onBack,onScripts,children}:Props){
  const {locale,t}=useI18n();
  const copy=text[locale];
  const [expanded,setExpanded]=useState(false);
  const summary=draft.coreLogicSummary;
  return <section className="withdrawal-review" data-testid="draft-scope" aria-labelledby="withdrawal-title">
    <div className="withdrawal-meta">
      <button type="button" onClick={onBack} data-testid="ai-review-back">
        <ArrowLeft size={16} aria-hidden/>{t('ux.aiBack')}
      </button>
      <span data-testid="ai-review-status">{copy.status(draft.revision)}</span>
    </div>
    <div data-testid="usd-scope" className="withdrawal-scope">
      <h2 id="withdrawal-title">{copy.title}</h2>
      <p><CalendarDays size={16} aria-hidden/>{copy.window(days)}</p>
      <p><Filter size={16} aria-hidden/>{copy.events}</p>
    </div>
    <aside data-testid="fx-impact" className="withdrawal-risk">
      <AlertTriangle size={17} aria-hidden/>
      <div data-testid="ai-fx-warning">
        <strong>{copy.risk}</strong>
        <p>{copy.prices}</p>
      </div>
    </aside>
    <div className="withdrawal-actions">
      <button type="button" onClick={onScripts} data-testid="ai-review-scripts">
        {copy.scripts}<ArrowRight size={16} aria-hidden/>
      </button>
      <button type="button" onClick={()=>setExpanded(v=>!v)} data-testid="ai-review-fields"
        aria-controls="withdrawal-fields" aria-expanded={expanded}>
        {copy.more}<ChevronDown size={16} aria-hidden/>
      </button>
    </div>
    <div id="withdrawal-fields" data-testid="ai-review-details" hidden={!expanded}>
      <p>{t('ux.usdRule')} · {summary.featureCode}</p>
      <p>#{draft.datasourceId} {summary.sourceDatasourceCode} → #{draft.sinkDatasourceId} {summary.targetTable}</p>
      <p>#{draft.lookupDatasourceIds[0]} {summary.fxTable}.{summary.fxQualifier}</p>
      <code>{summary.formulaDescription}</code>
      <p>{t('ux.fxConflictRule')}</p>
      {children}
    </div>
  </section>;
}
