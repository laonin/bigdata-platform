import type { DatasourceImpactedConsumer } from '../types/api';

export const revisionCopy = {
  'zh-TW': {
    stale:'來源已有新版，這次沒有儲存。原輸入仍保留，請先核對最新綁定。',
    compare:'查看最新綁定', replace:'捨棄表單修改並載入新版', error:'無法取得同環境的新版。請重新整理來源清單。',
    current:'目前表單', latest:'伺服器版本',
    whereUsedTitle:'受影響的引用資產（目前環境）',
    typeStreamingJob:'即時作業', typeOfflineTask:'離線排程任務', typeFeature:'特徵資產',
    DATASOURCE_IN_USE:'此資產仍被目前環境中的作業或特徵引用，無法刪除。請先解除下方所有引用後再重試。',
    DATASOURCE_JOB_IN_USE:'此資產仍有執行中或狀態待核對的作業，無法停用或改為待驗證。請與作業負責人確認執行已結束，再重新讀取資產。',
    DATASOURCE_OFFLINE_PUBLISHED:'現行發佈版本仍引用此來源。請先更換來源並重新發佈，或移除任務。僅暫停不會解除引用。',
    DATASOURCE_OFFLINE_DRAFT:'離線草稿仍引用此來源。請先改用其他來源並儲存，或移除草稿。',
    DATASOURCE_OFFLINE_PENDING:'仍有未結束的離線實例或補算。請先至調度運維核對進度。',
    DATASOURCE_REFERENCE_UNKNOWN:'無法確認離線引用，請管理員核對任務版本與補算資料。',
  },
  'zh-CN': {
    stale:'来源已有新版，本次没有保存。原输入仍保留，请先核对最新绑定。',
    compare:'查看最新绑定', replace:'放弃表单修改并载入新版', error:'无法获取同环境的新版。请刷新来源清单。',
    current:'当前表单', latest:'服务器版本',
    whereUsedTitle:'受影响的引用资产（当前环境）',
    typeStreamingJob:'实时作业', typeOfflineTask:'离线调度任务', typeFeature:'特征资产',
    DATASOURCE_IN_USE:'此资产仍被当前环境中的作业或特征引用，无法删除。请先解除下方所有引用后再重试。',
    DATASOURCE_JOB_IN_USE:'此资产仍有运行中或状态待核对的作业，无法停用或改为待验证。请与作业负责人确认执行已结束，再重新读取资产。',
    DATASOURCE_OFFLINE_PUBLISHED:'当前发布版本仍引用此来源。请先更换来源并重新发布，或移除任务。仅暂停不会解除引用。',
    DATASOURCE_OFFLINE_DRAFT:'离线草稿仍引用此来源。请先改用其他来源并保存，或移除草稿。',
    DATASOURCE_OFFLINE_PENDING:'仍有未结束的离线实例或补算。请先到调度运维核对进度。',
    DATASOURCE_REFERENCE_UNKNOWN:'无法确认离线引用，请管理员核对任务版本与补算数据。',
  },
  en: {
    stale:'A newer version exists. Your changes were not saved. Review the current binding before discarding your edits.',
    compare:'View latest binding', replace:'Discard edits and load latest', error:'No newer version available in this environment. Refresh the list.',
    current:'Your form', latest:'Server version',
    whereUsedTitle:'Impacted consumers in this environment',
    typeStreamingJob:'Streaming Job', typeOfflineTask:'Offline Task', typeFeature:'Feature',
    DATASOURCE_IN_USE:'This asset is still referenced in this environment and cannot be deleted. Rebind or retire the consumers listed below first.',
    DATASOURCE_JOB_IN_USE:'A related job is active or its state is uncertain. Before disabling this asset or marking it as pending verification, confirm the run has ended with the job owner and reload the asset.',
    DATASOURCE_OFFLINE_PUBLISHED:'A published task still uses this source. Change its source and republish or retire the task. Pausing keeps the binding.',
    DATASOURCE_OFFLINE_DRAFT:'An offline draft still uses this source. Save it with a different source or remove the draft first.',
    DATASOURCE_OFFLINE_PENDING:'Check unfinished runs or backfills in scheduling operations first.',
    DATASOURCE_REFERENCE_UNKNOWN:'Offline usage unavailable. Ask an administrator to check task versions and backfills.',
  },
  ja: {
    stale:'新しい版があります。変更は保存されていません。入力内容を残したまま最新の設定を確認できます。',
    compare:'最新の設定を確認', replace:'変更を破棄して最新版を読み込む', error:'この環境で最新版を取得できません。一覧を更新してください。',
    current:'入力内容', latest:'サーバーの版',
    whereUsedTitle:'この環境で影響を受ける参照先',
    typeStreamingJob:'ストリーミングジョブ', typeOfflineTask:'オフラインタスク', typeFeature:'特徴量',
    DATASOURCE_IN_USE:'この資産は現在の環境で参照中のため削除できません。以下の参照先を解除してから再試行してください。',
    DATASOURCE_JOB_IN_USE:'関連ジョブが実行中、または状態が未確認のため、無効化や検証待ちへの変更はできません。ジョブの担当者に実行終了を確認してから、資産を再読み込みしてください。',
    DATASOURCE_OFFLINE_PUBLISHED:'公開済みのタスクで使用中です。ソースを変更して再公開するか、タスクを削除してください。一時停止では解除されません。',
    DATASOURCE_OFFLINE_DRAFT:'下書きが使用中です。別のソースを指定して保存するか、下書きを削除してください。',
    DATASOURCE_OFFLINE_PENDING:'未完了の実行またはバックフィルがあります。スケジュール運用で進捗を確認してください。',
    DATASOURCE_REFERENCE_UNKNOWN:'参照状況を確認できません。管理者にタスクの版とバックフィルの確認を依頼してください。',
  },
};

export function referenceReason(locale: keyof typeof revisionCopy, code?: string) {
  const messages=revisionCopy[locale];
  return code?.startsWith('DATASOURCE_') && Object.prototype.hasOwnProperty.call(messages, code)
    ? messages[code as keyof typeof messages] : undefined;
}

export function consumerTypeLabel(locale: keyof typeof revisionCopy, type: string): string {
  const copy = revisionCopy[locale];
  if (type === 'STREAMING_JOB') return copy.typeStreamingJob;
  if (type === 'OFFLINE_TASK') return copy.typeOfflineTask;
  if (type === 'FEATURE') return copy.typeFeature;
  return type;
}

export function extractImpactedConsumers(details: unknown): DatasourceImpactedConsumer[] {
  if (!details || typeof details !== 'object') return [];
  const raw = (details as { consumers?: unknown }).consumers;
  if (!Array.isArray(raw)) return [];
  const result: DatasourceImpactedConsumer[] = [];
  for (const item of raw) {
    if (!item || typeof item !== 'object') continue;
    const rec = item as Record<string, unknown>;
    const type = typeof rec.type === 'string' ? rec.type.trim() : '';
    const id = typeof rec.id === 'number' && Number.isSafeInteger(rec.id) ? rec.id : Number(rec.id);
    const code = typeof rec.code === 'string' ? rec.code.trim() : '';
    const name = typeof rec.name === 'string' && rec.name.trim() ? rec.name.trim() : undefined;
    const state = typeof rec.state === 'string' ? rec.state.trim() : '';
    if (!type || !Number.isSafeInteger(id) || id <= 0 || (!code && !name) || !state) continue;
    result.push({ type, id, code: code || name!, name, state });
  }
  return result;
}
