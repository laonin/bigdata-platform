import type { Locale } from '../i18n/I18nContext';

const language: Record<Locale, number> = { 'zh-TW': 0, 'zh-CN': 1, en: 2, ja: 3 };
const labels: Record<string, readonly string[]> = {
  OFFLINE_TASK: ['離線任務', '离线任务', 'Offline task', 'バッチタスク'],
  OFFLINE_BATCH: ['補算批次', '补算批次', 'Backfill batch', 'バックフィルバッチ'],
  'OFFLINE_TASK.PUBLISH': ['發佈任務', '发布任务', 'Publish task', 'タスク公開'],
  'OFFLINE_BATCH.PREVIEW': ['預覽補算', '预览补算', 'Preview backfill', 'バックフィルのプレビュー'],
  'OFFLINE_BATCH.SUBMIT': ['提交補算', '提交补算', 'Submit backfill', 'バックフィルの申請'],
  'OFFLINE_BATCH.CANCEL': ['取消批次', '取消批次', 'Cancel batch', 'バッチ取消'],
  'OFFLINE_BATCH.PAUSE': ['暫停批次', '暂停批次', 'Pause batch', 'バッチ一時停止'],
  'OFFLINE_BATCH.RESUME': ['繼續批次', '继续批次', 'Resume batch', 'バッチ再開'],
  'OFFLINE_BATCH.RETRY': ['重跑失敗實例', '重跑失败实例', 'Retry failed runs', '失敗分の再実行'],
};

// Preserve searchable audit codes. Legacy CREATE records do not prove that a batch was submitted.
export function offlineAuditLabel(locale: Locale, type: string, action?: string): string {
  const label = labels[action ? `${type}.${action}` : type]?.[language[locale]];
  const code = action ?? type;
  return label ? `${label} · ${code}` : code;
}
