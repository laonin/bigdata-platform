import type {Locale} from '../../i18n/I18nContext';
import type {Task, Source} from './model';

export const runText = {
  'zh-TW': {
    whole:'執行已存全稿', ignoreSelection:'我了解會忽略選區，已核對整份腳本及寫入風險。',
    cursor:'選取 SQL 或將游標放在要執行的語句。',quick:'執行查詢',running:'查詢中…',scratch:'即席查詢',ready:'唯讀查詢免儲存',choose:'先在基本設定選擇 Doris 資料源。',mapping:'此來源尚未完成驗證或映射，請核對資料源設定。',params:'帶參數的 SQL 需先儲存任務，才能預覽業務時間與參數。',
    edits:'執行未存稿',
    modified:'未儲存的 SQL',
    same:'與已存 SQL 相同',
    all:'編輯器全文 · 限一條 SQL',
    selection:'選取範圍',
    settings:'已存設定',
    draft:'已存草稿',
    wholeCheck:'已核對整份腳本與寫入目標。',
    snapshot:'編輯器單次執行', pending:'已提交，正在讀取執行結果', unsaved:'未存 SQL 可執行單句或選取範圍。整份試跑與發佈須先儲存。',filter:'更新和刪除需用欄位與固定值比較，多個條件請用 AND。', full:'執行單句', part:'執行選取', title:'確認單次執行', target:'執行目標', saved:'先保存任務及資料源，再執行編輯中的 SQL。',
    dirty:'僅執行上方 SQL，不會儲存或發佈。', scope:'一次一條 SELECT、INSERT、UPDATE 或 DELETE。更新和刪除須有篩選條件，參數先展開，不支援 DDL。',
    invalid:'請選取一條可執行的完整 SQL。', write:'這次會實際寫入資料。請核對目標庫和影響範圍，成功後無法從此處復原。', ack:'已核對目標與寫入內容', submit:'確認執行', submitting:'正在提交…', noWorker:'本機未啟用調度且沒有可用節點，請先檢查調度運維。', unknown:'尚未確認是否提交成功。本工作區重開同一句會沿用請求編號，重新載入前請核對執行歷史。', reconcile:'查回提交狀態', reconciling:'正在查回…', reconcileAccepted:'前次提交已受理，無須重複送出', reconcileOpen:'查看實例', reconcileNotAccepted:'前次提交在斷線前尚未入隊，未建立重複實例，可安全重新提交。', reconcileUnknown:'狀態未知，連線尚未恢復，請勿重複盲送', reconcileRetry:'安全重試', changed:'任務或資料源已改變，請關閉並重新核對。', savedTrial:'試跑已保存的完整腳本，可能寫入資料。', trial:'試跑整份已存草稿，可能實際寫入資料。',
  },
  'zh-CN': {
    whole:'执行已存全稿', ignoreSelection:'我了解会忽略选区，已核对整份脚本及写入风险。',
    cursor:'选中 SQL 或将光标放在要执行的语句。',quick:'执行查询',running:'查询中…',scratch:'即席查询',ready:'只读查询免保存',choose:'先在基本设置选择 Doris 数据源。',mapping:'此来源尚未完成验证或映射，请核对数据源设置。',params:'带参数的 SQL 需先保存任务，才能预览业务时间和参数。',
    edits:'执行未存稿',
    modified:'未保存的 SQL',
    same:'与已存 SQL 相同',
    all:'编辑器全文 · 限一条 SQL',
    selection:'选中范围',
    settings:'已存设置',
    draft:'已存草稿',
    wholeCheck:'已核对整份脚本与写入目标。',
    snapshot:'编辑器单次执行', pending:'已提交，正在读取执行结果', unsaved:'未存 SQL 可执行单句或选中范围。整份试跑与发布须先保存。',filter:'更新和删除需用字段与固定值比较，多个条件请用 AND。', full:'执行单句', part:'执行选中', title:'确认单次执行', target:'执行目标', saved:'先保存任务及数据源，再执行编辑中的 SQL。',
    dirty:'仅执行上方 SQL，不会保存或发布。', scope:'一次一条 SELECT、INSERT、UPDATE 或 DELETE。更新和删除须有筛选条件，参数先展开，不支持 DDL。',
    invalid:'请选择一条可执行的完整 SQL。', write:'本次会实际写入数据。请核对目标库和影响范围，成功后无法从这里撤销。', ack:'已核对目标与写入内容', submit:'确认执行', submitting:'正在提交…', noWorker:'本机未启用调度且没有可用节点，请先检查调度运维。', unknown:'尚未确认是否提交成功。本工作区重开同一句会沿用请求编号，重新加载前请核对执行历史。', reconcile:'查回提交状态', reconciling:'正在查回…', reconcileAccepted:'上次提交已受理，无需重复提交', reconcileOpen:'查看实例', reconcileNotAccepted:'上次提交在断线前尚未入队，未创建重复实例，可安全重新提交。', reconcileUnknown:'状态未知，连接尚未恢复，请勿重复盲送', reconcileRetry:'安全重试', changed:'任务或数据源已变化，请关闭并重新核对。', savedTrial:'试跑已保存的完整脚本，可能写入数据。', trial:'试跑整份已存草稿，可能实际写入数据。',
  },
  ja:{
    cursor:'SQL を選択するか、実行する文にカーソルを置きます。',quick:'クエリ実行',running:'実行中…',scratch:'一時クエリ',ready:'参照時は保存不要',choose:'基本設定で Doris データソースを選択してください。',mapping:'データソースの検証とマッピングを確認してください。',params:'パラメータの展開にはタスクの保存が必要です。',
    edits:'未保存を実行',
    modified:'未保存の SQL',
    same:'保存済み SQL と一致',
    all:'エディター全文 · SQL 1 文のみ',
    selection:'選択範囲',
    settings:'保存済み設定',
    draft:'保存済みの下書き',
    wholeCheck:'スクリプト全体と書き込み先を確認しました。',
    snapshot:'エディター単発実行', pending:'送信済み。実行結果を取得中', unsaved:'未保存の SQL は単文または選択範囲を実行できます。全文の試行と公開には保存が必要です。',filter:'更新と削除の条件は列と定数の比較に限定されます。複数の条件は AND で結んでください。', whole:'保存済み全文を実行',ignoreSelection:'選択範囲が無視されること、全文および書き込みのリスクを確認しました。',full:'単文を実行', part:'選択を実行', title:'単発実行の確認', target:'実行先', saved:'タスクと接続先を保存してから、編集中の SQL を実行できます。',
    dirty:'上の SQL のみ実行します。保存も公開もしません。',scope:'SELECT、INSERT、UPDATE、DELETE を一文ずつ実行できます。更新と削除には条件が必要です。変数は展開後に実行します。DDL は対象外です。',
    invalid:'実行可能な SQL 文を一つ選択してください。',write:'実際にデータを変更します。実行先と範囲を確認してください。この画面では元に戻せません。',ack:'実行先と変更内容を確認しました',submit:'実行する',submitting:'送信中…',noWorker:'利用可能な実行ノードがありません。スケジュール運用を確認してください。', unknown:'送信結果は未確認です。この画面で同じ文を開き直すと同じ ID を使います。再読み込み前に履歴を確認してください。', reconcile:'送信状態を照合', reconciling:'照合中…', reconcileAccepted:'前回の送信は受理済みです。再送信不要です', reconcileOpen:'インスタンスを開く', reconcileNotAccepted:'前回の送信は切断前にキューへ登録されていません。明示的に安全に再試行できます。', reconcileUnknown:'状態不明：接続が回復していません。重複送信しないでください。', reconcileRetry:'安全に再試行', changed:'タスクまたは接続先が変更されました。閉じて再確認してください。',savedTrial:'保存済みの全スクリプトを試行します。書き込みが行われる可能性があります。',trial:'保存済みの下書き全体を試行します。実際に書き込む可能性があります。',
  },
  en:{
    whole:'Run saved script',ignoreSelection:'I understand the selection is ignored and have reviewed the entire script and write risk.',
    cursor:'Select SQL or place the cursor in the statement to run.',quick:'Run query',running:'Querying…',scratch:'Ad hoc query',ready:'Read-only queries need no save',choose:'Choose a Doris source in Basic settings.',mapping:'Check verification and mapping for this source.',params:'Save the task before previewing its parameters and business time.',
    edits:'Run edits',
    modified:'Unsaved SQL',
    same:'Matches saved SQL',
    all:'Entire editor · one statement only',
    selection:'Selection',
    settings:'Saved settings',
    draft:'Saved draft',
    wholeCheck:'I checked the entire script and write destination.',
    snapshot:'One-time editor run', pending:'Submitted. Loading run details', unsaved:'Run a single statement or selection now. Save first to test the entire script or publish.',filter:'Use a column and literal comparison for updates or deletes. Join conditions with AND.', full:'Run statement', part:'Run selection', title:'Review one-time run',target:'Destination',saved:'Save the task and its data source before running SQL from the editor.',
    dirty:'Only the SQL above will run. No save or publish.',scope:'One SELECT, INSERT, UPDATE or DELETE. Updates and deletes need a filter. Review expanded parameters first. DDL is unsupported.',
    invalid:'Select one complete SQL statement to run.',write:'This changes data. Check the destination and affected rows. You cannot undo a committed write here.',ack:'I checked the destination and changes',submit:'Confirm run',submitting:'Submitting…',noWorker:'No active scheduler or worker. Check scheduling operations.',unknown:'Submission is unconfirmed. Reopening the same statement here reuses its request ID. Check run history before reloading.',reconcile:'Reconcile submission',reconciling:'Reconciling…',reconcileAccepted:'Previous submission was accepted — do not resubmit',reconcileOpen:'Open instance',reconcileNotAccepted:'Previous submission never queued before disconnect. You can safely retry explicitly.',reconcileUnknown:'Status unknown — connection has not recovered. Do not blindly resubmit.',reconcileRetry:'Retry safely',changed:'Task or data source changed. Close and review again.',savedTrial:'Runs the entire saved script and can write data.',trial:'This runs the entire saved draft and can write data.',
  },
} satisfies Record<Locale,Record<string,string>>;

export function executionTarget(task:Task, saved:Task|undefined, source:Source|undefined) {
  return !!(task.id && saved && task.id===saved.id && task.revision===saved.revision && source
    && source.id===task.draft.datasourceId && source.id===saved.draft.datasourceId
    && source.type===task.draft.type && source.type===saved.draft.type && source.availability==='MAPPED');
}

// The server parses the statement and enforces write confirmation. This label only drives review copy.
export function operation(sql:string) {
  return /^\s*(SELECT|INSERT|UPDATE|DELETE)\b/i.exec(sql)?.[1].toUpperCase();
}

// HTTP tailnet origins may not expose crypto.randomUUID.
export function requestKey() {
  const b=crypto.getRandomValues(new Uint8Array(16));
  b[6]=(b[6]&15)|64;
  b[8]=(b[8]&63)|128;
  return Array.from(b,(v,i)=>([4,6,8,10].includes(i)?'-':'')+v.toString(16).padStart(2,'0')).join('');
}

// Review affordance only. This cannot authorize a write or replace backend SQL checks.
export function reviewWholeScript(script:string) {
  return !/^\s*SELECT\b[^;]*;?\s*$/i.test(script) || /\b(INTO|UPDATE|DELETE|INSERT|REPLACE)\b/i.test(script);
}

export function reviewLines(script:string, from?:number, to?:number) {
  if(from===undefined||to===undefined||from<0||to<=from||to>script.length)return '';
  const start=script.slice(0,from).split('\n').length;
  const end=start+script.slice(from,to-1).split('\n').length-1;
  return start===end?'L'+start:'L'+start+'–L'+end;
}
