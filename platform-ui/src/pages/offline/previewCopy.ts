import type {Locale} from '../../i18n/I18nContext';
import type {DorisSqlQueryResponse} from '../../types/api';

export interface QueryResult {
  response:DorisSqlQueryResponse; sql:string; original:string; taskId:number; revision:number;
  sourceId:number; database:string; physical:string; from?:number; to?:number; business?:number; zone:string;
}

export const previewCopy={
 'zh-TW':{
   rules:'執行範圍與參數規則',when:'業務時間（UTC）',zone:'已儲存的任務時區',expand:'展開參數',frozen:'本次執行內容',original:'選取原文',query:'查詢並查看結果',rows:'查詢結果',
   read:'Doris 唯讀查詢，最多 200 列。只查一次，不派發作業。',count:'列',limit:'僅顯示前 200 列',empty:'查詢完成，沒有符合條件的資料。',
   parameter:'無法展開參數。請核對參數名稱、結尾括號及引號。文字值須完整放在單引號內。',refresh:'請重新展開，核對後再執行。',loading:'正在核對參數和目標…',
   mismatch:'此連線僅限目前的資料庫，SQL 卻引用',cross:'跨庫引用，請核對讀寫權限',cast:'MySQL 不支援 CAST AS BIGINT。請核對是否應使用 Doris，或先修正轉型語法。',
   source:'請核對基本設定的引擎和來源。切換後先儲存再執行。',copy:'另開副本選擇來源',edit:'返回編輯',
   denied:'需要已映射的 Doris 離線來源及資料瀏覽的查詢權限。',failure:'查詢未取得結果。請核對來源、連線及查詢限制。未自動重送。',
   outdated:'選區、修訂或目標已變更。請關閉後重新核對。',settings:'預覽採用已儲存的參數和時區。若要使用修改後的設定，請先儲存。',duration:'查詢耗時',clear:'清除結果',
 },
 'zh-CN':{
   rules:'执行范围与参数规则',when:'业务时间（UTC）',zone:'已保存的任务时区',expand:'展开参数',frozen:'本次执行内容',original:'选中原文',query:'查询并查看结果',rows:'查询结果',
   read:'Doris 只读查询，最多 200 行。只查一次，不提交作业。',count:'行',limit:'仅显示前 200 行',empty:'查询完成，没有符合条件的数据。',
   parameter:'无法展开参数。请核对参数名称、结束括号和引号。文本值须完整放在单引号内。',refresh:'请重新展开，核对后再执行。',loading:'正在核对参数和目标…',
   mismatch:'此连接仅限当前数据库，SQL 却引用',cross:'跨库引用，请核对读写权限',cast:'MySQL 不支持 CAST AS BIGINT。请核对是否应使用 Doris，或先修正转换语法。',
   source:'请核对基本设置的引擎和来源。切换后先保存再执行。',copy:'另开副本选择来源',edit:'返回编辑',
   denied:'需要已映射的 Doris 离线来源和数据浏览的查询权限。',failure:'查询未取得结果。请核对来源、连接及查询限制。未自动重发。',
   outdated:'选区、修订或目标已变更。请关闭后重新核对。',settings:'预览采用已保存的参数和时区。如需应用修改后的设置，请先保存。',duration:'查询耗时',clear:'清除结果',
 },
 en:{
   rules:'Execution scope and parameters',
   when:'Business time (UTC)',zone:'Saved task time zone',expand:'Expand parameters',frozen:'SQL to run',original:'Original SQL',query:'Query and view results',rows:'Query results',
   read:'Read-only Doris query. Up to 200 rows, one request, no job submission.',count:'rows',limit:'First 200 rows only',empty:'Query completed. No matching rows.',
   parameter:'Cannot expand parameters. Check parameter names and closing braces. Enclose text parameters in single quotes.',refresh:'Expand again to review the SQL.',loading:'Checking parameters and target…',
   mismatch:'This connection is limited to the current database. SQL references',cross:'Check access to the other database',cast:'MySQL does not support CAST AS BIGINT. Check whether you intended Doris or revise the cast.',
   source:'Check engine and source in Settings. Save a source change before running.',copy:'Choose source in a copy',edit:'Back to editor',
   denied:'Requires a mapped Doris source and Doris query access in Data Explorer.',failure:'No result received. Check connection, source and query limits. No automatic retry.',
   outdated:'Selection, revision or target changed. Close and review again.',settings:'Preview uses saved parameters and time zone. Save changes first to use them.',duration:'Query time',clear:'Clear result',
 },
 ja:{
   rules:'実行範囲とパラメーター',
   when:'業務時刻（UTC）',zone:'保存済みタスクのタイムゾーン',expand:'パラメーター展開',frozen:'実行する SQL',original:'元の SQL',query:'照会して結果を表示',rows:'照会結果',
   read:'Doris の読み取り専用照会。最大 200 行。1 回のみ実行し、ジョブは送信しません。',count:'行',limit:'先頭 200 行のみ表示',empty:'照会完了。該当する行はありません。',
   parameter:'パラメーター名、閉じ括弧、引用符を確認してください。文字列の値を一重引用符で囲んでください。',refresh:'再展開して SQL を確認してください。',loading:'パラメーターと接続先を確認中…',
   mismatch:'接続は現在のデータベースに限定されています。SQL の参照先',cross:'別のデータベースへのアクセス権を確認してください',cast:'MySQL は CAST AS BIGINT に未対応です。Doris を使うか型変換を修正してください。',
   source:'基本設定でエンジンとソースを確認し、変更を保存してから実行してください。',copy:'コピーで接続先を選択',edit:'編集に戻る',
   denied:'マッピング済みの Doris ソースとデータ閲覧の照会権限が必要です。',failure:'結果を取得できません。接続先と照会制限を確認してください。自動再送はありません。',
   outdated:'選択範囲、リビジョンまたは接続先が変わりました。閉じて再確認してください。',settings:'保存済みのパラメーターとタイムゾーンを使用します。変更を適用するには保存してください。',duration:'照会時間',clear:'結果を消去',
 },
} satisfies Record<Locale,Record<string,string>>;
