// Render local copy only. Error bodies can contain SQL, connection details or proxy HTML.
export const feedback = {
 'zh-TW': {
  status:'重新讀取狀態', read:'讀取失敗。畫面資料可能過期，請檢查連線和讀取權限。',
  log:'未能讀取本次嘗試的日誌。',readLog:'重新讀取日誌',
  invalid:'已存全稿遭拒。請檢查已存版本的 SQL 語法與執行來源，再決定是否重新執行。',
  denied:'全稿試跑遭拒。請核對任務版本、來源和試跑權限。',
  stale:'此版本已過期。請讀取最新狀態並比對草稿，再決定是否執行。',
  failed:'操作未獲確認。請先核對最新狀態，避免重複提交。',
  cycle:'依賴形成循環。請核對下列任務的上下游關係。'
 },
 'zh-CN': {
  status:'重新读取状态',read:'读取失败。页面数据可能过期，请检查连接和读取权限。',
  log:'未能读取本次尝试的日志。',readLog:'重新读取日志',
  invalid:'已存全稿被拒绝。请检查已保存版本的 SQL 语法和执行来源，再决定是否重新执行。',
  denied:'全稿试跑被拒绝。请核对任务版本、来源和试跑权限。',
  stale:'此版本已过期。请读取最新状态并比对草稿，再决定是否执行。',
  failed:'操作未获确认。请先核对最新状态，避免重复提交。',
  cycle:'依赖形成循环。请核对下列任务的上下游关系。'
 },
 en: {
  status:'Refresh status',read:'Could not load data. Displayed values may be stale. Check your connection and read access.',
  log:'Could not load logs for this attempt.',readLog:'Reload logs',
  invalid:'Saved script rejected. Check the saved SQL syntax and data source before running it again.',
  denied:'Saved script rejected. Check the revision, data source and test run permissions.',
  stale:'This revision is out of date. Refresh status and compare drafts before running.',
  failed:'Action unconfirmed. Check current status before submitting again.',
  cycle:'Circular dependency. Check the upstream and downstream tasks below.'
 },
 ja: {
  status:'状態を再取得',read:'読み込みに失敗しました。表示が古い可能性があります。接続と閲覧権限を確認してください。',
  log:'今回の試行のログを取得できません。',readLog:'ログを再取得',
  invalid:'保存済み全文の実行が拒否されました。再実行の前に保存済み SQL の構文とデータソースを確認してください。',
  denied:'全文の試行が拒否されました。版、データソース、試行権限を確認してください。',
  stale:'古い版です。実行前に状態を再取得し、下書きを比較してください。',
  failed:'操作結果が不明です。再送する前に現在の状態を確認してください。',
  cycle:'循環依存があります。以下のタスクの依存関係を確認してください。'
 }
} as const;
