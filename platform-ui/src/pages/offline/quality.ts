import type {QualityRule} from './model';

export const countable=(type:string)=>['DORIS_SQL','STARROCKS_SQL','MYSQL_SQL'].includes(type);
export const qualityRules:QualityRule[]=['RETURNED_WARN','RETURNED_BLOCK','AFFECTED_WARN','AFFECTED_BLOCK'];

export const quality={
  'zh-TW':{
    title:'資料品質 · 至少 1 列',off:'未設定',returned:'查詢回傳列數',affected:'異動筆數',none:'無結果集',unknown:'未提供計數',
    warn:'告警',block:'阻擋下游',pass:'通過',stop:'因上游資料品質規則跳過。請先核對上游實例的計數與版本。',
    scope:'只記錄本次語句的計數，未保存結果內容。此數字不代表目標表總量。',
    policy:'僅適用已發佈的單句 SQL。為零或無法核實都會告警，選擇阻擋時相依實例將跳過。執行成功不會自動重跑。切換至不支援的引擎前請先取消規則。'},
  'zh-CN':{
    title:'数据质量 · 至少 1 行',off:'未设置',returned:'查询返回行数',affected:'变更行数',none:'无结果集',unknown:'未提供计数',
    warn:'告警',block:'阻止下游',pass:'通过',stop:'因上游数据质量规则跳过。请先核对上游实例的计数和版本。',
    scope:'仅记录本次语句的计数，未保存结果内容。此数字不代表目标表总量。',
    policy:'仅适用已发布的单条 SQL。为零或无法核实都会告警，选择阻止时依赖实例将跳过。执行成功不会自动重跑。切换至不支持的引擎前请先取消规则。'},
  en:{
    title:'Data quality · At least 1 row',off:'Not configured',returned:'Rows returned',affected:'Rows affected',none:'No result set',unknown:'Count unavailable',
    warn:'Warn',block:'Block downstream',pass:'Passed',stop:'Skipped by an upstream quality rule. Check the upstream count and version.',
    scope:'Only the statement count is recorded. No rows are stored here. This is not the target table total.',
    policy:'For published single statements. Zero or unverifiable counts trigger a warning. Blocking skips dependent runs. Success is never replayed automatically. Clear the rule before switching to an unsupported engine.'},
  ja:{
    title:'データ品質 · 1 件以上',off:'未設定',returned:'取得件数',affected:'更新件数',none:'結果セットなし',unknown:'件数不明',
    warn:'警告',block:'後続を停止',pass:'合格',stop:'上流の品質ルールによりスキップしました。上流の件数とバージョンを確認してください。',
    scope:'記録するのは今回の件数のみです。行の内容は保存されず、出力先の総件数とは異なります。',
    policy:'公開済みの単一 SQL が対象です。0 件または確認不能の場合に警告し、停止を選ぶと後続をスキップします。成功分の自動再実行はありません。非対応エンジンに切り替える場合は設定を解除してください。'}
};
export function qualityLabel(q:typeof quality.en, rule?:QualityRule) {
  if(!rule)return q.off;
  return (rule.startsWith('RETURNED')?q.returned:q.affected)+' · '+(rule.endsWith('BLOCK')?q.block:q.warn);
}
