import {useEffect,useState} from 'react';
import {createPortal} from 'react-dom';
import {AlertTriangle, Layers, RefreshCw, X} from 'lucide-react';
import {useModalBehavior} from '../hooks/useModalBehavior';
import {useI18n} from '../i18n/I18nContext';
import type {FeatureDraftResponse} from '../types/api';
import type {FeatureCheck, FeatureMatch} from '../utils/aiFeatureMatches';

const messages={
  'zh-TW':{
    code:'此環境已使用相同代碼',name:'有同名特徵，代碼不同',near:'名稱或代碼相近',scope:'來源、聚合方式、維度與窗口設定相同',
    clear:'此環境的可見清單未見同名或同代碼。',incomplete:'資料不完整，無法排除重名。請核對特徵清單。',
    refreshing:'正在重新核對現有版本…',
    loading:'特徵清單尚未載入，未能核對。',error:'特徵清單載入失敗，無法核對。',denied:'沒有檢視特徵清單的權限，無法核對。',
    blocked:'現有版本不會被覆蓋。此代碼無法試跑或入庫，請返回對話調整需求。',
    reported:'伺服器拒絕了重複代碼。草稿已保留。',caution:'名稱或部分條件相近，計算方式可能不同。請先比對。',
    compare:'檢視現有版本',existing:'現有',draft:'本次草稿',readOnly:'只讀比對清單資料，不會更新特徵或送出草稿。',
    fields:['名稱','代碼','來源','維度','指標','時間窗','篩選條件','匯率欄位','結果表'],day:'日',both:'同名且同代碼',jump:'代碼衝突，返回核對',
  },
  'zh-CN':{
    code:'此环境已使用相同代码',name:'有同名特征，代码不同',near:'名称或代码相近',scope:'来源、聚合方式、维度与窗口设置相同',
    clear:'此环境的可见清单未发现同名或同代码。',incomplete:'资料不完整，无法排除重名。请核对特征清单。',
    refreshing:'正在重新核对现有版本…',
    loading:'特征清单尚未加载，未能核对。',error:'特征清单加载失败，无法核对。',denied:'没有查看特征清单的权限，无法核对。',
    blocked:'现有版本不会被覆盖。此代码无法试跑或入库，请返回对话调整需求。',
    reported:'服务器拒绝了重复代码。草稿已保留。',caution:'名称或部分条件相近，计算方式可能不同。请先比对。',
    compare:'查看现有版本',existing:'现有',draft:'本次草稿',readOnly:'只读比对清单资料，不会更新特征或发送草稿。',
    fields:['名称','代码','来源','维度','指标','时间窗','筛选条件','汇率字段','结果表'],day:'日',both:'同名且同代码',jump:'代码冲突，返回核对',
  },
  en:{
    code:'Code already used in this environment',name:'Same name, different code',near:'Similar name or code',scope:'Same source, aggregation, dimensions and window settings',
    clear:'No matching name or code in this environment’s visible list.',incomplete:'Incomplete data. Check the feature list for duplicates.',
    refreshing:'Checking the current version…',
    loading:'Feature list not loaded yet. Check pending.',error:'Could not load the feature list. Check unavailable.',denied:'No permission to view the feature list. Check unavailable.',
    blocked:'The existing version will stay unchanged. This code blocks dry runs and registration. Return to chat to revise the request.',
    reported:'The server rejected a duplicate code. Draft retained.',caution:'A match does not prove equivalent calculations. Compare the definitions.',
    compare:'View existing version',existing:'Existing',draft:'This draft',readOnly:'Read-only comparison. No feature updates or draft submissions.',
    fields:['Name','Code','Source','Dimensions','Metric','Window','Filters','Rate field','Result table'],day:'d',both:'Same code and name',jump:'Code conflict · Review',
  },
  ja:{
    code:'この環境で使用中のコードです',name:'同名の特徴量があります（別コード）',near:'類似の名前またはコード',scope:'ソース・集計方法・集計キー・期間設定が一致',
    clear:'この環境の閲覧可能な一覧に同名・同コードはありません。',incomplete:'情報が不十分です。一覧で重複を確認してください。',
    refreshing:'現在のバージョンを確認中です…',
    loading:'一覧の読み込み待ちです。未確認です。',error:'一覧を読み込めず、確認できません。',denied:'一覧の閲覧権限がないため確認できません。',
    blocked:'既存の版は上書きされません。このコードでは試行・登録ができません。会話に戻って条件を見直してください。',
    reported:'重複コードが拒否されました。下書きは保持されています。',caution:'名前や条件の一部が一致しても計算内容が同じとは限りません。定義を比較してください。',
    compare:'既存バージョンを確認',existing:'既存',draft:'今回の下書き',readOnly:'一覧の読み取り専用比較です。更新や送信は行いません。',
    fields:['名前','コード','ソース','集計キー','指標','期間','条件','レート列','出力先'],day:'日',both:'名前とコードが一致',jump:'コード重複を確認',
  },
};

interface Props {
  check:FeatureCheck;
  draft:FeatureDraftResponse;
  reported:boolean;
  blockedMessage?:string;
  busy:boolean;
  refresh:()=>Promise<void>;
}

function Version({match,draft}:{match:FeatureMatch;draft:FeatureDraftResponse}){
  const {locale,t}=useI18n();
  const m=messages[locale];
  const f=match.feature,s=draft.coreLogicSummary;
  const windowLabel=(v:typeof f|typeof s)=>{
    const seconds=v.windowSizeSeconds;
    if(!seconds)return v.windowType;
    const period=v.windowType==='ROLLING'&&seconds>86400&&seconds%86400===0
      ? (seconds/86400)+' UTC '+m.day : seconds+' s';
    return [v.windowType,period].filter(Boolean).join(' · ');
  };
  const source=(id:number,table:string)=>[id?'#'+id:'',table].filter(Boolean).join(' · ');
  const pairs=[
    [f.featureName,s.featureName],[f.featureCode,s.featureCode],
    [source(f.datasourceId,f.sourceTable),source(draft.datasourceId,s.sourceTable)],
    [f.dimensions?.join(', '),s.dimensions?.join(', ')],[f.metricType,s.metricType],
    [windowLabel(f),windowLabel(s)],[f.coreLogicSummary?.filterConditions?.join(' · '),s.filterConditions?.join(' · ')],
    [f.coreLogicSummary?.fxQualifier,s.fxQualifier],[f.targetTable,s.targetTable],
  ];
  return <article data-testid={'ai-existing-'+f.id} className="space-y-2">
    <h3 className="font-semibold">#{f.id} · {match.reason==='code'&&match.sameName?m.both:m[match.reason]}
      {f.status===3&&' · '+t('feat.statusDisabled')}</h3>
    <table className="w-full table-fixed text-left text-[13px] leading-5 [overflow-wrap:anywhere]">
      <thead><tr><td className="w-1/5"/><th scope="col">{m.existing} {f.version>0?'v'+f.version:'—'}</th>
        <th scope="col">{m.draft} r{draft.revision}</th></tr></thead>
      <tbody>{pairs.map(([a,b],i)=><tr key={i} className="border-t border-slate-500/25 align-top">
        <th scope="row" className="py-2 pr-1 font-medium">{m.fields[i]}</th>
        <td className="py-2 pr-2">{a||'—'}</td>
        <td className={'py-2 '+(a&&b&&a!==b?'font-semibold text-blue-800 dark:text-sky-300':'')}>{b||'—'}</td>
      </tr>)}</tbody>
    </table>
  </article>;
}

export function AiFeatureCheck({check,draft,reported,busy,refresh,blockedMessage}:Props){
  const {locale,t}=useI18n();
  const m=messages[locale];
  const [open,setOpen]=useState(false);
  const {kind,incomplete}=check;
  // After a server rejection a stale shortlist may point at an unrelated code.
  const matches=busy||reported?[]:check.matches;
  const state=busy?'refreshing':reported?'reported':kind;
  const conflict=reported||kind==='code';
  const first=matches[0]?.feature;
  const visible=open&&!!first;
  const dialog=useModalBehavior(visible,()=>setOpen(false),{returnFocusSelector:'#ai-list-check'});
  useEffect(()=>{if(!first)setOpen(false)},[first]);
  const warn=!busy&&(conflict||!!first||incomplete);
  const Icon=warn?AlertTriangle:Layers;
  return <section id="ai-list-check" tabIndex={-1} data-testid="ai-list-check" data-state={state} aria-busy={busy}
    className={'text-sm leading-5 [overflow-wrap:anywhere] scroll-mt-20 '+(warn?
      'rounded-lg p-3 border border-amber-500/50 bg-amber-50 text-amber-950 dark:bg-amber-900/20 dark:text-amber-100':'bd-muted')}>
    <div className="flex items-start gap-2" role="status">
      <Icon aria-hidden size={17} className="mt-0.5 shrink-0"/>
      <div className="min-w-0 flex-1">
        <p className={warn?'font-semibold':''}>{m[state]}</p>
        {first&&<p className="my-1">{first.featureName} · {first.featureCode} {first.version>0?'· v'+first.version:''}</p>}
        {!busy&&conflict?<p>{blockedMessage??m.blocked}</p>:first&&<p>{m.caution}</p>}
        {!busy&&(first||reported)&&incomplete&&<p>{first?m.incomplete:m[kind]}</p>}
      </div>
    </div>
    <div className="flex flex-wrap gap-x-3 items-center">
      {first&&<button type="button" className="ops-link min-h-[44px] font-semibold" data-testid="ai-list-compare"
        onClick={()=>setOpen(true)}>{m.compare} ({matches.length})</button>}
      {kind!=='denied'&&kind!=='loading'&&<button type="button" data-testid="ai-list-refresh"
        className="ops-link inline-flex gap-1 items-center min-h-[44px]" onClick={refresh} disabled={busy}>
        <RefreshCw size={14} aria-hidden/>{t('common.refresh')}</button>}
    </div>
    {visible&&createPortal(<div className="fixed inset-0 z-50 flex justify-end bg-slate-950/50" onClick={()=>setOpen(false)}>
      <section role="dialog" aria-modal="true" aria-labelledby="ai-list-title" ref={dialog} data-testid="ai-list-dialog"
        onClick={e=>e.stopPropagation()} className="w-full max-w-xl h-full overflow-auto bg-white dark:bg-slate-950 text-slate-900 dark:text-slate-100 safe-bottom">
        <header className="sticky top-0 bg-white dark:bg-slate-950 border-b border-slate-500/25 px-4 py-2 flex gap-2 items-center justify-between">
          <h2 className="font-semibold" id="ai-list-title">{m.compare} ({matches.length})</h2>
          <button type="button" data-testid="ai-list-close" className="min-w-[44px] min-h-[44px] grid place-items-center"
            aria-label={t('common.close')} onClick={()=>setOpen(false)}><X size={19}/></button>
        </header>
        <div className="p-4 space-y-5 text-sm">
          <p>{m.readOnly} {m.caution}</p>
          {matches.map(match=><Version key={match.feature.id} match={match} draft={draft}/>)}
        </div>
      </section>
    </div>,document.body)}
  </section>;
}

export function AiConflictLink(){
  const {locale}=useI18n();
  return <button className="ops-link min-h-[44px]" type="button" data-testid="ai-list-jump"
    onClick={()=>document.getElementById('ai-list-check')?.focus()}>{messages[locale].jump} ↑</button>;
}
