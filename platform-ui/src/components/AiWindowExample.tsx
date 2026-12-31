import {useI18n} from '../i18n/I18nContext';
import type {FeatureDraftResponse} from '../types/api';
import {hasScriptEdits} from '../utils/featureConfirmation';
import {utcWindowExample} from '../utils/utcWindowExample';

const copy = {
  'zh-TW': ['查看時間範例', '假設最後一筆符合條件的事件發生在', '依這份草稿的 UTC 分桶起算', '若精確往前推', '起點會是', '兩者都算到該事件為止。這是示例，並非實際執行時間。', '分鐘', '小時'],
  'zh-CN': ['查看时间示例', '假设最后一笔符合条件的事件发生在', '按这份草稿的 UTC 分桶起算', '若精确往前推', '起点会是', '两者都算到该事件为止。这是示例，并非实际执行时间。', '分钟', '小时'],
  en: ['View time example', 'Suppose the last qualifying event occurs at', 'This draft starts at a UTC bucket boundary', 'An exact lookback of', 'would start at', 'Both end at that event. These sample times are illustrative only.', 'min', 'h'],
  ja: ['時間の例を見る', '最後の対象イベントの仮の時刻', 'この下書きは UTC の区切りから集計', '正確に', 'さかのぼる場合の開始', 'どちらも対象イベントまで集計します。実際の実行時刻ではありません。', '分', '時間'],
};
const anchor = Date.UTC(2026, 11, 31, 12, 34, 56);
const stamp = (ms:number) => new Date(ms).toISOString().slice(0,19).replace('T',' ')+' UTC';

export function AiWindowExample({draft,groovy,python}:{
  draft:FeatureDraftResponse; groovy:string; python:string;
}) {
  const {locale}=useI18n();
  const summary=draft.coreLogicSummary;
  const seconds=summary.windowSizeSeconds;
  if (draft.stage!=='DRAFT_REVIEW' || draft.scriptOrigin!=='COMPILER_TEMPLATE' ||
      summary.generationMode!=='AI_STRUCTURED_COMPILER' || summary.windowType!=='ROLLING' ||
      summary.requiresOfflineBackfill!==false || !seconds || !draft.templateDigest || draft.fxReviewRequired ||
      draft.validationResult?.valid!==true || draft.validationResult.violations?.length!==0 ||
      !groovy || !python || hasScriptEdits(draft,groovy,python)) return null;
  const example=utcWindowExample(seconds,anchor);
  if (!example || draft.reviewedUtcBucketMs!==seconds*1000/example.count) return null;
  const [title,event,actual,exact,start,note,min,hour]=copy[locale];
  const duration=example.unit==='minute' ? seconds/60+' '+min : seconds/3600+' '+hour;
  return <details className="min-w-0 text-sm" data-testid="ai-window-example">
    <summary className="cursor-pointer py-2 font-medium">{title}</summary>
    <dl className="space-y-2 border-l-2 border-slate-400 pl-3">
      <div><dt>{event}</dt><dd>{stamp(example.endMs)}</dd></div>
      <div><dt>{actual}</dt><dd className="font-semibold">{stamp(example.startMs)}</dd></div>
      <div><dt>{exact} {duration} {start}</dt><dd>{stamp(example.exactStartMs)}</dd></div>
    </dl>
    <p className="bd-muted mt-2">{note}</p>
  </details>;
}
