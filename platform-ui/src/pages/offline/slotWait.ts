import type {Run} from './model';

export function waitingOffSchedule(run:Run) {
  return run.state==='WAITING_DEPENDENCY' && run.reason==='UPSTREAM_SLOT_MISMATCH';
}

export const slotWait={
  'zh-TW':{
    title:'上游缺少同刻排程，仍在等待',
    check:'上次檢查時找不到同刻實例，上游當時的發佈排程也沒有這個時刻。請核對此版本的依賴、雙方 Cron 和時區。改版不會補建舊時刻。若無法補齊，請由有權人員核對寫入後，決定是否終止等待並另行預覽補算。',
    peers:'此版本的同週期上游'
  },
  'zh-CN':{
    title:'上游缺少同时刻调度，仍在等待',
    check:'上次检查时找不到同时刻实例，上游当时的发布调度也没有这个时刻。请核对此版本的依赖、双方 Cron 和时区。改版不会补建旧时刻。若无法补齐，请由有权限的人员核对写入后，决定是否终止等待并单独预览补数据。',
    peers:'此版本的同周期上游'
  },
  en:{
    title:'Waiting for an unscheduled upstream run',
    check:'At the last check, an upstream run was missing and its published schedule did not include this instant. Check this version’s dependencies, both Cron expressions and time zones. Republishing does not create past runs. If the run cannot arrive, an authorized operator should check prior writes before deciding whether to stop waiting and preview a separate backfill.',
    peers:'Same-cycle upstream tasks for this version'
  },
  ja:{
    title:'同時刻の上流予定がなく、待機中です',
    check:'前回の確認時に、同時刻の上流実行と公開済みの予定がありませんでした。このバージョンの依存関係と双方の Cron・タイムゾーンを確認してください。再公開しても過去の実行は作成されません。解消できない場合は権限のある担当者が書き込みを確認し、待機の停止と別途の再集計プレビューを検討してください。',
    peers:'このバージョンの同一周期の上流タスク'
  }
};