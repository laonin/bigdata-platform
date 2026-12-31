import { useEffect, useRef, useState, type ReactNode } from 'react';
import { bdpApi } from '../api/client';
import { useI18n } from '../i18n/I18nContext';
import type { FeatureDraftResponse } from '../types/api';

const text = {
  fixBeforeConfirm: ['先核對聚合差異','先核对聚合差异','Resolve the aggregation mismatch','集計方法の相違を解消してください'],
  aggregateConflict: ['儲存的聚合方式不一致','保存的聚合方式不一致','Saved aggregations disagree','保存した集計方法が一致しません'],
  declared: ['原摘要','原摘要','Draft summary','元の概要'],
  live: ['即時 Groovy','实时 Groovy','Live Groovy','リアルタイム Groovy'],
  batch: ['離線 Python','离线 Python','Batch Python','バッチ Python'],
  unknownMetric: ['無法辨識','无法识别','Unrecognized','判定不能'],
  fixMetric: ['語法通過不代表計算一致。請修正腳本並重新預檢儲存，再預覽或登記。','语法通过不代表计算一致。请修正脚本并重新预检保存，再预览或登记。','Syntax checks do not verify the calculation. Correct the scripts, validate and save before preview or registration.','構文検証では計算の一致を確認できません。スクリプトを修正し、再検証・保存してからプレビューまたは登録してください。'],
  alignMetric: ['以兩份腳本的聚合方式更新摘要與累加器，儲存新版','用两份脚本的聚合方式更新摘要与累加器，保存新版','Save a new revision using the scripts’ aggregation for the summary and accumulator','両スクリプトに合わせて概要と集計方式を更新し、新版を保存'],
  proposed: ['同步後的登記名稱與編碼','同步后的登记名称和编码','Registration name and code after alignment','同期後の登録名とコード'],
  codeRetained: ['保留腳本原文，註解與 Python 範本可能仍含舊編碼。此滾動視窗不執行歷史回補。','保留脚本原文，注释与 Python 模板可能仍含旧编码。此滚动窗口不执行历史回补。','Script text is preserved. Comments and the Python template may show the old code. This rolling window does not run a backfill.','スクリプトの原文を保持します。コメントや Python テンプレートに以前のコードが残る場合があります。この移動窓では過去データの再計算は実行しません。'],
  retained: ['已保留自訂或來源不明的名稱或編碼。請核對是否仍符合新口徑。','已保留自定义或来源不明的名称或编码。请核对是否仍符合新口径。','Custom names and codes, and those of unknown origin, were kept. Check that they still describe the new calculation.','手入力または由来不明の名称・コードは保持しました。新しい集計方法と一致するか確認してください。'],
  manualBlocked: ['此編碼已使用。請回到條件調整後重新產稿，既有版本不會被覆蓋。','此编码已使用。请返回条件修改后重新生成草稿，已有版本不会被覆盖。','Code already in use. Adjust the inputs and regenerate. The existing version stays unchanged.','使用中のコードです。条件に戻って変更し、再生成してください。既存の版は上書きされません。'],
  local: ['本機已修改','本地已修改','Local edits','手元で変更'],
  remote: ['新版已修改','新版已修改','Changed remotely','最新版で変更'],
  both: ['兩邊都改過，內容不同','两边都改过，内容不同','Both changed and differ','双方で変更、差分あり'],
  same: ['內容相同','内容相同','Identical','同じ内容'],
  yours: ['本機內容','本地内容','Local content','手元の内容'],
  newest: ['最新版','最新版','Latest','最新版'],
  copy: ['複製本機全文','复制本地全文','Copy full local script','手元の全文をコピー'],
  copied: ['已複製','已复制','Copied','コピーしました'],
  manual: ['無法複製，請選取本機內容手動複製。','无法复制，请选取本地内容手动复制。','Clipboard unavailable. Select and copy the local content manually.','手元の内容を選択して手動でコピーしてください。'],
  empty: ['空白腳本','空白脚本','Empty script','空のスクリプト'],
  compare: ['展開比對本機與新版。開啟新版會取代兩份腳本，請先複製要保留的修改。','展开对比本地与新版。打开新版会替换两份脚本，请先复制要保留的修改。','Expand to compare. Opening the latest revision replaces both scripts. Copy any edits you want to keep first.','展開して比較できます。最新版を開くと両方のコードが置き換わるため、残す変更を先にコピーしてください。'],
  archived: ['對話已封存，這份草稿僅供查閱，無法儲存或確認。請開啟新對話重新核對需求。','对话已归档，这份草稿仅供查看，无法保存或确认。请开启新对话重新核对需求。','This conversation is archived. The draft is read-only. Start a new conversation to review your request.','この会話はアーカイブ済みです。下書きは閲覧専用です。新しい会話で要件を再確認してください。'],
  blocked: ['草稿版本失效，已停止送出。本機編輯仍保留，請先核對最新版。','草稿版本失效，已停止提交。本地编辑仍保留，请先核对最新版。','Draft revision unavailable or changed. Submission stopped. Your edits are here. Review the latest revision.','下書きの版を確認できないため送信を停止しました。編集中の内容を残しています。最新版を確認してください。'],
  read: ['讀取最新版','读取最新版','Load latest revision','最新版を読み込む'],
  unavailable: ['無法讀取可編輯的新版，請檢查草稿是否已確認、重設或失去權限。','无法读取可编辑的新版，请检查草稿是否已确认、重置或失去权限。','No editable revision available. Check for confirmation, reset or access changes.','編集可能な版を取得できません。確定、リセット、権限を確認してください。'],
  replace: ['放棄本機修改，開啟新版重審','放弃本地修改，打开新版复审','Discard local edits and open latest for review','手元の変更を破棄して最新版を再確認'],
  save: ['儲存修改並重審','保存修改并复审','Save edits for review','修正を保存して再確認'],
  validate: ['AST 安全預檢並儲存草稿','AST 安全预检并保存草稿','Run AST Check and save draft','AST 検査と下書き保存'],
  changed: ['版本已更新，請核對截止時間再繼續。','版本已更新，请核对截止时间再继续。','Version changed. Review the cutoff before continuing.','版が更新されました。締切を再確認してください。'],
  interrupted: ['核對期間內容或條件已變更，未儲存或確認。請重新核對後再送出。','核对期间内容或条件已变更，未保存或确认。请重新核对后再提交。','Review details changed during the check. Nothing was saved or confirmed. Review again before submitting.','確認中に内容または条件が変わりました。保存も確定もしていません。再度確認してから送信してください。'],
  next: ['已儲存新修訂，請重閱後再確認。','已保存新修订，请重阅后再确认。','New revision saved. Review it before confirming.','新版を保存しました。内容を確認してから確定してください。'],
  retry: ['特徵版本已變更或無法核實。請重閱最新版本與截止時間。','特征版本已更改或无法核实。请复核最新版本与截止时间。','Feature version changed or unavailable. Review the latest version and cutoff.','特徴量の版を確認できません。最新版と締切を確認してください。'],
  reset: ['清除舊輸入，改用此版','清除旧输入，改用此版','Clear old input and use this version','以前の入力を消去してこの版を使用'],
} as const;

export function useRevisionText() {
  const { locale } = useI18n();
  const index = locale === 'zh-TW' ? 0 : locale === 'zh-CN' ? 1 : locale === 'ja' ? 3 : 2;
  return (key: keyof typeof text) => text[key][index];
}

export const validRevision = (n: number) => Number.isSafeInteger(n) && n > 0 && n <= 2147483647;
export const revisionKey = (draft: FeatureDraftResponse) => draft.draftId + ':' + draft.revision;

type Range = {from:number; to:number};

function ScriptText({value, ranges, title}: {value:string; ranges:Range[]; title:string}) {
  const label=useRevisionText();
  const ref=useRef<HTMLPreElement>(null);
  useEffect(()=>{
    const el=ref.current;
    const first=el?.querySelector('mark');
    // Scroll only the code pane. Keep keyboard focus on the disclosure or copy control.
    if(el && first) el.scrollTop=Math.max(0,first.offsetTop-48);
  },[value,ranges[0]?.from]);
  if(!value)return <p className="italic">{label('empty')}</p>;
  const parts:ReactNode[]=[];
  let offset=0;
  for(const {from,to} of ranges){
    parts.push(value.slice(offset,from),<mark key={from} className="bg-amber-200 text-slate-950 empty:inline-block empty:h-4 empty:border-l-2 empty:border-amber-500">{value.slice(from,to)}</mark>);
    offset=to;
  }
  return <pre tabIndex={0} aria-label={title} ref={ref}
    className="relative max-h-52 overflow-auto whitespace-pre-wrap break-all rounded bg-slate-100 p-2 text-[13px] leading-5 dark:bg-slate-950">
    {parts}{value.slice(offset)}</pre>;
}

function ScriptComparison({language,base,local,latest,revision}:{
  language:'Groovy'|'Python';base:string;local:string;latest:string;revision:number;
}){
  const label=useRevisionText();
  const [open,setOpen]=useState(false);
  const [feedback,setFeedback]=useState<boolean>();
  useEffect(()=>setFeedback(undefined),[local]);
  const [changes,setChanges]=useState<readonly import('@codemirror/merge').Change[]>([]);
  const kind=local===latest?'same':base===local?'remote':base===latest?'local':'both';
  const remoteTitle=label('newest')+' r'+revision;
  useEffect(()=>{
    let active=true;
    setChanges([]);
    if(open && local!==latest){
      // Both plain texts remain available even if the optional diff chunk cannot load.
      void import('@codemirror/merge').then(({diff})=>{
        if(active)setChanges(diff(local,latest,{scanLimit:500,timeout:80}));
      }).catch(()=>{ /* keep the two readable scripts */ });
    }
    return ()=>{active=false};
  },[open,local,latest]);
  async function copy(){
    try{
      await navigator.clipboard.writeText(local);
      setFeedback(true);
    }catch{setFeedback(false)}
  }
  return <details data-testid={'revision-'+language} data-change={kind}
    className="min-w-0 border-t border-slate-300 dark:border-slate-700" onToggle={e=>setOpen(e.currentTarget.open)}>
    <summary className="cursor-pointer py-2.5"><strong>{language}</strong> · {label(kind)}</summary>
    {open && <div className="space-y-2 pb-2">
      {local && <div className="flex flex-wrap items-center gap-2">
        <button type="button" className="bd-btn" aria-label={label('copy')+' · '+language} onClick={copy}>{label('copy')}</button>
        {feedback!==undefined && <span role={feedback?'status':'alert'}>{label(feedback?'copied':'manual')}</span>}
      </div>}
      <div className={local===latest?'':'grid gap-3 lg:grid-cols-2'}>
        <div className="min-w-0">
          <p>{label('yours')}{local===latest && ' · '+remoteTitle}</p>
          <ScriptText value={local} title={language+' · '+label('yours')} ranges={changes.map(c=>({from:c.fromA,to:c.toA}))}/>
        </div>
        {local!==latest && <div className="min-w-0">
          <p>{remoteTitle}</p>
          <ScriptText value={latest} title={language+' · '+remoteTitle} ranges={changes.map(c=>({from:c.fromB,to:c.toB}))}/>
        </div>}
      </div>
    </div>}
  </details>;
}

export function DraftConflict({draft, groovy, python, adopt}: {
  groovy:string;
  python:string;
  draft: FeatureDraftResponse;
  adopt: (latest: FeatureDraftResponse) => void;
}) {
  const label = useRevisionText();
  const [latest, setLatest] = useState<FeatureDraftResponse>();
  const [state, setState] = useState<'idle'|'loading'|'failed'>('idle');
  const panel = useRef<HTMLDivElement>(null);
  useEffect(() => {
    panel.current?.focus({preventScroll:true});
    panel.current?.scrollIntoView({block:'center'});
  }, []);
  const read = async () => {
    setState('loading');
    setLatest(undefined);
    try {
      const row = await bdpApi.getDraft(draft.draftId);
      if (row.draftId !== draft.draftId || row.environmentId !== draft.environmentId ||
          row.stage !== 'DRAFT_REVIEW' || !validRevision(row.revision) ||
          (validRevision(draft.revision) && row.revision <= draft.revision) ||
          !row.coreLogicSummary || typeof row.groovyScript !== 'string' || typeof row.pythonScript !== 'string') {
        setState('failed');
        return;
      }
      setLatest(row);
      setState('idle');
    } catch { setState('failed'); }
  };
  return <div ref={panel} tabIndex={-1} data-testid="draft-conflict" className="space-y-2 break-words border-l-4 border-amber-500 pl-3 text-sm">
    <p role="alert">{label('blocked')} {validRevision(draft.revision) && 'r'+draft.revision}</p>
    <button type="button" className="bd-btn" disabled={state==='loading'} onClick={read}
      data-testid="draft-read-latest">{label('read')}</button>
    {state==='failed' && <p role="alert">{label('unavailable')}</p>}
    {latest && <>
      <p role="status">r{latest.revision} · {latest.coreLogicSummary.featureCode} · {latest.coreLogicSummary.windowType}
        {latest.coreLogicSummary.windowSizeSeconds ? ' · '+latest.coreLogicSummary.windowSizeSeconds+' s' : ''}</p>
      <p>{label('compare')}</p>
      <ScriptComparison language="Groovy" base={draft.groovyScript} local={groovy} latest={latest.groovyScript} revision={latest.revision}/>
      <ScriptComparison language="Python" base={draft.pythonScript} local={python} latest={latest.pythonScript} revision={latest.revision}/>
      <button type="button" className="bd-btn" data-testid="draft-use-latest" onClick={() => adopt(latest)}>{label('replace')}</button>
    </>}
  </div>;
}
