import type {Locale} from '../../i18n/I18nContext';
import type {Task, Source} from './model';

export const runText = {
  'zh-TW': {
    whole:'執行已存全稿', ignoreSelection:'我了解這會忽略選取範圍，執行已儲存的整份腳本。',
    snapshot:'編輯器單次執行', pending:'已提交，正在讀取執行結果', unsaved:'可直接執行編輯中的 SQL。試跑完整腳本或發佈前請先儲存。',filter:'更新和刪除需用欄位與固定值比較，多個條件請用 AND。', full:'執行 SQL', part:'執行選取', title:'確認單次執行', target:'執行目標', saved:'先保存任務及資料源，再執行編輯中的 SQL。',
    dirty:'只使用下列 SQL 和已保存的執行設定。草稿與已發佈版本不會改變。', scope:'一次一條 SELECT、INSERT、UPDATE 或 DELETE。更新和刪除須有篩選條件，參數先展開，不支援 DDL。',
    invalid:'請選取一條可執行的完整 SQL。', write:'這次會實際寫入資料。請核對目標庫和影響範圍，成功後無法從此處復原。', ack:'已核對目標與寫入內容', submit:'確認執行', submitting:'正在提交…', noWorker:'本機未啟用調度且沒有可用節點，請先檢查調度運維。', unknown:'尚未確認是否提交成功。本工作區重開同一句會沿用請求編號，重新載入前請核對執行歷史。', changed:'任務或資料源已改變，請關閉並重新核對。', savedTrial:'試跑已保存的完整腳本，可能寫入資料。', trial:'此操作將執行整份已保存的腳本，可能寫入資料。僅執行選取內容請取消後使用「執行選取」。',
  },
  'zh-CN': {
    whole:'执行已存全稿', ignoreSelection:'我了解这会忽略选中范围，执行已保存的整份脚本。',
    snapshot:'编辑器单次执行', pending:'已提交，正在读取执行结果', unsaved:'可直接执行编辑中的 SQL。试跑完整脚本或发布前请先保存。',filter:'更新和删除需用字段与固定值比较，多个条件请用 AND。', full:'执行 SQL', part:'执行选中', title:'确认单次执行', target:'执行目标', saved:'先保存任务及数据源，再执行编辑中的 SQL。',
    dirty:'只使用下列 SQL 和已保存的执行设置。草稿和已发布版本不会改变。', scope:'一次一条 SELECT、INSERT、UPDATE 或 DELETE。更新和删除须有筛选条件，参数先展开，不支持 DDL。',
    invalid:'请选择一条可执行的完整 SQL。', write:'本次会实际写入数据。请核对目标库和影响范围，成功后无法从这里撤销。', ack:'已核对目标与写入内容', submit:'确认执行', submitting:'正在提交…', noWorker:'本机未启用调度且没有可用节点，请先检查调度运维。', unknown:'尚未确认是否提交成功。本工作区重开同一句会沿用请求编号，重新加载前请核对执行历史。', changed:'任务或数据源已变化，请关闭并重新核对。', savedTrial:'试跑已保存的完整脚本，可能写入数据。', trial:'此操作将执行整份已保存的脚本，可能写入数据。仅执行选中内容请取消后使用「执行选中」。',
  },
  ja:{
    snapshot:'エディター単発実行', pending:'送信済み。実行結果を取得中', unsaved:'編集中の SQL は直接実行できます。スクリプト全体の試行と公開には保存が必要です。',filter:'更新と削除の条件は列と定数の比較に限定されます。複数の条件は AND で結んでください。', whole:'保存済み全文を実行',ignoreSelection:'選択範囲を無視して保存済みの全文を実行することを確認しました。',full:'SQL を実行', part:'選択を実行', title:'単発実行の確認', target:'実行先', saved:'タスクと接続先を保存してから、編集中の SQL を実行できます。',
    dirty:'次の SQL と保存済みの設定を使用します。下書きと公開版は変更されません。',scope:'SELECT、INSERT、UPDATE、DELETE を一文ずつ実行できます。更新と削除には条件が必要です。変数は展開後に実行します。DDL は対象外です。',
    invalid:'実行可能な SQL 文を一つ選択してください。',write:'実際にデータを変更します。実行先と範囲を確認してください。この画面では元に戻せません。',ack:'実行先と変更内容を確認しました',submit:'実行する',submitting:'送信中…',noWorker:'利用可能な実行ノードがありません。スケジュール運用を確認してください。', unknown:'送信結果は未確認です。この画面で同じ文を開き直すと同じ ID を使います。再読み込み前に履歴を確認してください。', changed:'タスクまたは接続先が変更されました。閉じて再確認してください。',savedTrial:'保存済みの全スクリプトを試行します。書き込みが行われる可能性があります。',trial:'保存済みスクリプト全体を実行し、データを変更する場合があります。選択範囲だけを実行するには、キャンセルして「選択を実行」を使ってください。',
  },
  en:{
    whole:'Run saved script',ignoreSelection:'I understand this ignores my selection and runs the entire saved script.',
    snapshot:'One-time editor run', pending:'Submitted. Loading run details', unsaved:'You can run edited SQL now. Save before testing the full script or publishing.',filter:'Use a column and literal comparison for updates or deletes. Join conditions with AND.', full:'Run SQL', part:'Run selection', title:'Review one-time run',target:'Destination',saved:'Save the task and its data source before running SQL from the editor.',
    dirty:'Runs only the SQL below using saved execution settings. The draft and published version stay unchanged.',scope:'One SELECT, INSERT, UPDATE or DELETE. Updates and deletes need a filter. Review expanded parameters first. DDL is unsupported.',
    invalid:'Select one complete SQL statement to run.',write:'This changes data. Check the destination and affected rows. You cannot undo a committed write here.',ack:'I checked the destination and changes',submit:'Confirm run',submitting:'Submitting…',noWorker:'No active scheduler or worker. Check scheduling operations.',unknown:'Submission is unconfirmed. Reopening the same statement here reuses its request ID. Check run history before reloading.',changed:'Task or data source changed. Close and review again.',savedTrial:'Runs the entire saved script and can write data.',trial:'This runs the entire saved script and may change data. To run only the selection, cancel and choose Run selection.',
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
