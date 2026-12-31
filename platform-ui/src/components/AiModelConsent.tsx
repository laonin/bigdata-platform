import {useLayoutEffect} from 'react';
import {createPortal} from 'react-dom';
import {useModalBehavior} from '../hooks/useModalBehavior';
import {useI18n} from '../i18n/I18nContext';
import type {AiStatusResponse} from '../types/api';

export const disclosure={
  'zh-TW':{
    LOOPBACK:'伺服器回環端點',LOCAL_ONLY:'本機模型',MAY_LEAVE:'可能外送',UNKNOWN:'目的地未核實',DISABLED:'模型停用',
    title:'允許這次傳送給模型嗎？',accept:'僅允許這次',cancel:'取消並保留輸入',
    scope:['本輪全文、近期問答、目前意圖及語系。貼入的 SQL 或樣本也可能隨文字送出。',
      '核准的來源代碼、資料庫、表名、欄位、維度與查表規則，可能涵蓋其他來源。',
      '最多 20 筆既有特徵摘要，以及平台指令與輸出格式。'],
    risk:'無法保證資料留在內部。請移除敏感內容，必要時另開對話。',
    cliCloud:'本機 CLI 雲端計費告知：雖然由伺服器上的本機 CLI 執行檔呼叫，實際提示詞會傳送至雲端託管模型處理，可能產生外部網路傳輸與配額／計費。失敗時絕不自動回退其他供應商。',
    route:'回環只代表模型服務的第一站，後續轉送未核實。',
    settings:'切換或儲存會影響此環境的即時特徵 AI。掃描或驗證可聯絡服務並傳送固定測試訊息，不會附帶對話。',
    rule:'平台規則不呼叫模型。模型生成可能傳送對話、元資料及特徵摘要。',
    changed:'模型或上下文需重新核對，未送至模型。請查看目前選擇後再送出。',
    schemaDrift:'來源數據源、維度或匯率查表結構已變更，先前的同意已失效，請重新確認維度與匯率欄位後再送出。',
  },
  'zh-CN':{
    LOOPBACK:'服务器回环端点',LOCAL_ONLY:'本机模型',MAY_LEAVE:'可能外发',UNKNOWN:'目的地未核实',DISABLED:'模型已停用',
    title:'允许本次发送给模型吗？',accept:'仅允许本次',cancel:'取消并保留输入',
    scope:['本轮全文、近期问答、当前意图和语言。粘贴的 SQL 或样本也可能随文字发出。',
      '已批准的来源代码、数据库、表名、字段、维度和查表规则，可能涉及其他来源。',
      '最多 20 条现有特征摘要，以及平台指令与输出格式。'],
    risk:'无法保证数据留在内部。请移除敏感内容，必要时新建对话。',
    cliCloud:'本机 CLI 云端计费告知：虽然由服务器上的本机 CLI 可执行文件调用，实际提示词会发送至云端托管模型处理，可能产生外部网络传输与配额/计费。失败时绝不自动回退其他供应商。',
    route:'回环只代表模型服务的第一站，后续转发未核实。',
    settings:'切换或保存会影响此环境的实时特征 AI。扫描或验证可联系服务并发送固定测试消息，不会附带对话。',
    rule:'平台规则不调用模型。模型生成可能发送对话、元数据和特征摘要。',
    changed:'模型或上下文需要重新核对，未发送至模型。请检查当前选择后重新发送。',
    schemaDrift:'来源数据源、维度或汇率查表结构已变更，先前的同意已失效，请重新确认维度与汇率字段后再发送。',
  },
  en:{
    LOOPBACK:'Server loopback',LOCAL_ONLY:'Local model',MAY_LEAVE:'May leave server',UNKNOWN:'Destination unverified',DISABLED:'Model disabled',
    title:'Send this request to the model?',accept:'Allow once',cancel:'Cancel and keep text',
    scope:['Full message, recent conversation, current intent and language. This can include pasted SQL or samples.',
      'Approved source codes, databases, tables, fields, dimensions and lookup rules, possibly across sources.',
      'Up to 20 feature summaries, platform instructions and output format.'],
    risk:'Data may leave your organization. Remove sensitive text or start a new chat.',
    cliCloud:'Local CLI Cloud & Billing Disclosure: Although invoked through a local CLI binary on this server, prompts are sent to cloud-hosted models and may incur external network transmission and quota/billing. No automatic fallback is performed on error.',
    route:'Loopback describes the first hop only. Further forwarding is unverified.',
    settings:'Switching or saving affects feature AI in this environment. Scans or checks may contact services and send a fixed test message without chat content.',
    rule:'Platform rules skip models. Generation may send chat, metadata and feature summaries.',
    changed:'Model or context needs review. Nothing went to the model. Check the selection and send again.',
    schemaDrift:'Source datasource, dimensions, or FX lookup schema changed. Prior consent has been invalidated; re-verify selections before submitting.',
  },
  ja:{
    LOOPBACK:'サーバーループバック',LOCAL_ONLY:'ローカルモデル',MAY_LEAVE:'外部送信の可能性',UNKNOWN:'送信先未確認',DISABLED:'モデル無効',
    title:'今回の内容をモデルに送信しますか？',accept:'今回のみ許可',cancel:'入力を残してキャンセル',
    scope:['今回の全文、直近の会話、現在の意図と言語。貼り付けた SQL やサンプルも含まれ得ます。',
      '承認済みのソースコード名、データベース、テーブル、列、集計キー、参照ルール。他のソースを含む場合があります。',
      '既存の特徴量の要約（最大 20 件）、システム指示、出力形式。'],
    risk:'組織外へ送信される可能性があります。機密情報を除き、必要なら新しい会話を開始してください。',
    cliCloud:'ローカル CLI クラウド・課金告知：サーバー上のローカル CLI 経由で起動されますが、プロンプトはクラウド上のモデルへ送信され、外部通信やクォータ・課金が発生する場合があります。エラー時も自動フォールバックは行いません。',
    route:'ループバックは最初の接続先です。その先の転送は未確認です。',
    settings:'切替・保存はこの環境の特徴量 AI に適用されます。スキャンや検証でサービスに接続し、会話を含まない定型テスト文を送る場合があります。',
    rule:'組み込みルールはモデルを使いません。生成時に会話、メタデータ、特徴量の要約を送る場合があります。',
    changed:'モデルまたは条件の再確認が必要です。モデルには未送信です。選択を確認して再送してください。',
    schemaDrift:'ソース、ディメンション、または為替参照テーブルの構造が変更されたため以前の同意は無効になりました。再選択後に再確認してください。',
  },
};

export const LOCAL_CLI_PROVIDERS = new Set(['agy', 'codex-cli', 'claude-cli']);

export function isCliProvider(providerId?: string | null): boolean {
  return Boolean(providerId && LOCAL_CLI_PROVIDERS.has(providerId.trim().toLowerCase()));
}

export function modelDestination(status?:AiStatusResponse|null) {
  if(!status)return 'UNKNOWN';
  if(status.enabled===false)return 'DISABLED';
  if(isCliProvider(status.providerId))return 'MAY_LEAVE';
  const route=status.modelDestination;
  if(route==='MAY_LEAVE')return route;
  if(status.localOnly===true && (route==='LOOPBACK'||route==='LOCAL_ONLY'))return route;
  return 'UNKNOWN';
}

export function ModelConsent({status,source,sourceVersion,schemaWarning,onCancel,onAllow}:{
  status:AiStatusResponse;source?:string;sourceVersion?:number;schemaWarning?:string;onCancel:()=>void;onAllow:()=>void;
}){
  const {locale}=useI18n();
  const m=disclosure[locale];
  const dialog=useModalBehavior(true,onCancel);
  useLayoutEffect(()=>{
    const viewport=window.visualViewport;
    const overlay=dialog.current?.parentElement;
    if(!viewport||!overlay)return;
    const fit=()=>{
      overlay.style.top=viewport.offsetTop+'px';
      overlay.style.height=viewport.height+'px';
    };
    fit();
    viewport.addEventListener('resize',fit);
    viewport.addEventListener('scroll',fit);
    return ()=>{
      viewport.removeEventListener('resize',fit);
      viewport.removeEventListener('scroll',fit);
    };
  },[dialog]);
  return createPortal(<div className="fixed inset-0 z-[90] flex items-end sm:items-center justify-center bg-slate-950/60 sm:p-4"
    onClick={onCancel}>
    <div ref={dialog} role="dialog" aria-modal="true" aria-labelledby="model-consent-title" aria-describedby="model-consent-scope"
      className="flex flex-col w-full max-w-lg max-h-[min(95dvh,100%)] bg-white text-slate-900 dark:bg-slate-900 dark:text-slate-100 rounded-t-xl sm:rounded-xl text-sm leading-5 safe-bottom"
      data-testid="ai-model-consent" onClick={e=>e.stopPropagation()}>
      <h2 id="model-consent-title" className="px-5 pt-5 pb-3 text-lg font-semibold">{m.title}</h2>
      <div id="model-consent-scope" className="overflow-y-auto px-5 pb-2 space-y-3 [overflow-wrap:anywhere]">
        <p className="font-semibold text-amber-800 dark:text-amber-300">{m[modelDestination(status)]} · {status.providerId} / {status.modelName}</p>
        <p>#{status.environmentId} · {status.environmentCode} {source&&(' / '+source+(sourceVersion!=null?` (v${sourceVersion})`:''))}</p>
        {schemaWarning && (
          <p role="alert" data-testid="ai-consent-schema-warning" className="rounded-lg border border-rose-300 bg-rose-50 p-2.5 text-rose-900 dark:border-rose-500/40 dark:bg-rose-500/10 dark:text-rose-200 font-medium">
            {schemaWarning}
          </p>
        )}
        {isCliProvider(status.providerId) && (
          <p data-testid="ai-cli-cloud-disclosure" className="rounded-lg border border-amber-300 bg-amber-50 p-2.5 text-amber-900 dark:border-amber-500/40 dark:bg-amber-500/10 dark:text-amber-200 font-medium">
            {m.cliCloud}
          </p>
        )}
        <ul className="space-y-2 list-disc pl-5">{m.scope.map(line=><li key={line}>{line}</li>)}</ul>
        <p className="font-medium">{m.risk}</p>
      </div>
      <div className="flex flex-wrap gap-2 p-4 border-t border-slate-500/25">
        <button type="button" className="flex-auto min-h-[44px] rounded-lg border border-slate-500/40 px-2" data-testid="ai-model-cancel" onClick={onCancel}>{m.cancel}</button>
        <button type="button" className="flex-auto min-h-[44px] rounded-lg bg-blue-700 text-white px-2 font-semibold" data-testid="ai-model-allow" onClick={onAllow}>{m.accept}</button>
      </div>
    </div>
  </div>,document.body);
}
