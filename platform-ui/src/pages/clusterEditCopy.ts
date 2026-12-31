import type {Locale} from '../i18n/I18nContext';

const labels = {
  checking: ['核對版本與引用中…','核对版本与引用中…','Checking revision and references…','版と参照を確認中…'],
  revision: ['編輯版本','编辑版本','Edit revision','編集時の版'],
  conflict: [
    '叢集版本已變更。保留本頁輸入，請先記下變更，再取消編輯、重新整理並重開核對。',
    '集群版本已更改。保留本页输入，请先记下更改，再取消编辑、刷新并重新打开核对。',
    'The cluster revision changed. Your input is still here. Note your edits, then cancel, refresh and reopen to compare.',
    'クラスタの版が変わりました。入力内容を控えてからキャンセルし、一覧を更新して開き直してください。'],
  unavailable: [
    '無法核對叢集版本或可見引用，未送出。請確認權限與最新清單後重試。',
    '无法核对集群版本或可见引用，未提交。请确认权限和最新列表后重试。',
    'Could not check the cluster revision or visible references. Nothing sent. Check access and the latest list before retrying.',
    '版または参照を確認できないため未送信です。権限と最新の一覧を確認して再試行してください。'],
  links: [
    '可見引用已變更，未送出。請重新核對影響範圍。',
    '可见引用已更改，未提交。请重新核对影响范围。',
    'Visible references changed. Nothing sent. Review the updated impact.',
    '参照が変わったため未送信です。影響範囲を再確認してください。'],
  refreshed: [
    '可見引用與開啟時不同，請核對以下最新範圍。',
    '可见引用与打开时不同，请核对以下最新范围。',
    'Visible references have changed since opening. Review the updated scope below.',
    '開いた時点から参照が変わりました。以下の最新の範囲を確認してください。'],
  unconfirmed: [
    '已送出，但回覆與最新狀態無法核實。請先重新整理清單並核對版本，避免重複送出。',
    '已提交，但无法核实回复与最新状态。请先刷新列表并核对版本，避免重复提交。',
    'Submitted, but the result could not be verified. Refresh the list and compare revisions before retrying.',
    '送信後の状態を確認できません。一覧を更新し、再送信の前に版を確認してください。'],
  superseded: [
    '送出後版本或引用又有變更。請重新開啟核對目前設定，勿直接重送。',
    '提交后版本或引用又有更改。请重新打开核对当前设置，勿直接重试。',
    'Revision or references changed after submission. Reopen and compare the current settings before retrying.',
    '送信後に版または参照が変わりました。再送信せずに開き直して現在の設定を確認してください。'],
} as const;
export type EditIssue = 'conflict'|'unavailable'|'links'|'unconfirmed'|'superseded';
export function editCopy(locale:Locale) {
  const index = locale==='zh-TW'?0:locale==='zh-CN'?1:locale==='ja'?3:2;
  return (key:keyof typeof labels)=>labels[key][index];
}
