import { ApiError } from '../../api/client';
import type { Locale } from '../../i18n/I18nContext';

export const batchReview={
 'zh-TW':{
  unverifiedPlan:'無法核對原計畫的上游版本。請核對依賴、時區與先前寫入。若要用目前發佈版，請從「補數據」選擇業務日期，確認預覽範圍和實例數後再決定是否提交。',
  overlap:'同一任務與業務時刻已有未結束的補算。請核對批次，調整日期或等該時刻結束後再預覽。',
  unknown:'未能核對全部待處理時刻。請縮小日期範圍或待既有批次完成後重試。',
  task:'任務',pending:'未完成',root:'起點',child:'下游',wait:'下游仍須等候上游條件。並行上限不代表會同時啟動。',
  stop:'取消未完成項目',keep:'保留批次',
  effect:'已成功項目保留。停止產生後續實例，未派發項目取消。執行中只會提出停止請求，請核對實例終態和已寫入資料。'
 },
 'zh-CN':{
  unverifiedPlan:'无法核对原计划的上游版本。请核对依赖、时区和先前写入。如需使用当前发布版，请从“补数据”选择业务日期，确认预览范围和实例数后再决定是否提交。',
  overlap:'同一任务与业务时刻已有未结束的补算。请核对批次，调整日期或等该时刻结束后再预览。',
  unknown:'未能核对全部待处理时刻。请缩小日期范围或待已有批次完成后重试。',
  task:'任务',pending:'未完成',root:'起点',child:'下游',wait:'下游仍须等待上游条件。并行上限不代表会同时启动。',
  stop:'取消未完成项',keep:'保留批次',
  effect:'保留已成功项。停止生成后续实例，取消未派发项。运行中仅发出停止请求，请核对实例终态和已写入数据。'
 },
 en:{
  unverifiedPlan:'Cannot verify the original upstream version. Check dependencies, time zones and previous writes. To use the current published version, open a new backfill, select the business date and review the scope and run count before submitting.',
  overlap:'A backfill is pending for this task and business time. Check the batch, change the dates or wait for that run to finish before previewing again.',
  unknown:'Could not verify all pending times. Narrow the dates or retry after existing batches finish.',
  task:'Task',pending:'Unfinished',root:'Start',child:'Downstream',wait:'Downstream tasks still wait for dependencies. The parallel limit does not guarantee simultaneous starts.',
  stop:'Cancel unfinished work',keep:'Keep batch',
  effect:'Successful runs stay intact. No further runs will be created and queued runs will be cancelled. Running work gets a stop request. Verify the final status and any writes.'
 },
 ja:{
  unverifiedPlan:'元の計画の上流バージョンを確認できません。依存関係、タイムゾーン、書き込み済みのデータを確認してください。現在の公開版を使う場合は「再処理」で業務日を選び、送信前に対象範囲と実行件数を確認してください。',
  overlap:'同じタスクと業務時刻の補完処理が未完了です。バッチを確認し、期間を変更するか該当処理の終了後に再度プレビューしてください。',
  unknown:'未完了の処理をすべて確認できません。期間を短縮するか、既存バッチの終了後に再試行してください。',
  task:'タスク',pending:'未完了',root:'起点',child:'下流',wait:'下流は上流の条件を待ちます。並列数の上限は同時開始を保証しません。',
  stop:'未完了分を取り消す',keep:'バッチを維持',
  effect:'成功分は保持します。新しい実行の生成を止め、未送信分を取り消します。実行中の処理には停止を要求します。最終状態と書き込みを確認してください。'
 }
};

export function overlapMessage(error:unknown,locale:Locale){
 if(!(error instanceof ApiError)||error.status!==409)return;
 if(error.code==='UPSTREAM_PLAN_UNVERIFIED')return batchReview[locale].unverifiedPlan;
 if(error.code==='BATCH_OVERLAP_UNVERIFIED')return batchReview[locale].unknown;
 if(error.code!=='BATCH_OVERLAP')return;
 const d=error.details as {batchId?:number;taskId?:number;bizTime?:number}|undefined;
 const time=new Date(d?.bizTime??NaN);
 const info=d&&Number.isSafeInteger(d.batchId)&&Number.isSafeInteger(d.taskId)&&
    Number.isSafeInteger(d.bizTime)&&Number.isFinite(time.getTime())
   ? ' #'+d.batchId+' · '+batchReview[locale].task+' #'+d.taskId+' · '+time.toISOString() : '';
 return batchReview[locale].overlap+info;
}
