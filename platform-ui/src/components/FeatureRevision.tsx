import { useEffect, useRef, useState } from 'react';
import { bdpApi } from '../api/client';
import { useI18n } from '../i18n/I18nContext';
import type { FeatureDraftResponse } from '../types/api';

const text = {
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

export function DraftConflict({draft, adopt}: {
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
      <details><summary>Groovy / Python · r{latest.revision}</summary>
        <pre className="whitespace-pre-wrap break-all">{latest.groovyScript}{'\n'}{latest.pythonScript}</pre>
      </details>
      <button type="button" className="bd-btn" data-testid="draft-use-latest" onClick={() => adopt(latest)}>{label('replace')}</button>
    </>}
  </div>;
}
