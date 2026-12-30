import type { KafkaTopicDetail } from '../../types/api';

export const kafkaCopy = {
  'zh-TW': {
    missing:'分區資料缺少或不完整', unavailable:'分區不可用或無 Leader', refresh:'重新核對分區',
    invalid:'請輸入非負的安全整數位移', expired:'位移已過期', beyond:'位移已到達或超出末端',
    range:'末端不含在內，區間內可能有缺口', first:'填入起點', last:'填入末筆候選位移',
    none:'此分區沒有可讀區間', empty:'空內容', page:'本次查詢區間沒有回傳訊息',
    partial:'取樣未完成，尚未找到符合的訊息', filtered:'本次取樣未找到符合條件的訊息',
  },
  'zh-CN': {
    missing:'分区信息缺失或不完整', unavailable:'分区不可用或无 Leader', refresh:'重新核对分区',
    invalid:'请输入非负的安全整数位移', expired:'位移已过期', beyond:'位移已达到或超过末端',
    range:'不含末端，区间内可能有空缺', first:'填入起点', last:'填入末条候选位移',
    none:'此分区没有可读区间', empty:'空内容', page:'本次查询区间没有返回消息',
    partial:'采样未完成，尚未找到匹配消息', filtered:'本次采样未找到匹配消息',
  },
  en: {
    missing:'Missing or incomplete partition data', unavailable:'Partition unavailable or no leader', refresh:'Refresh partitions',
    invalid:'Enter a non-negative safe integer offset', expired:'Expired offset', beyond:'Offset at or beyond the end',
    range:'End excluded. Gaps are possible.', first:'Use start', last:'Use end minus one',
    none:'Empty partition range', empty:'Empty value', page:'No records returned in this range',
    partial:'Incomplete sample. No matches yet.', filtered:'No matches in this sample',
  },
  ja: {
    missing:'パーティション情報が不足しています', unavailable:'利用不可またはリーダー不在', refresh:'パーティションを再確認',
    invalid:'オフセットには安全な非負整数を指定してください', expired:'期限切れのオフセット', beyond:'末尾以降のオフセット',
    range:'末尾は含みません。欠番の可能性があります。', first:'先頭を入力', last:'末尾の一つ前を入力',
    none:'読み取り範囲が空です', empty:'空の値', page:'この範囲に返されたメッセージはありません',
    partial:'サンプルは不完全です。現時点で一致なし', filtered:'このサンプルに一致するメッセージはありません',
  },
};

// Broker end offsets are exclusive. Never infer a shared floor across partitions.
export function checkRange(detail:KafkaTopicDetail | null, expected:number, selected:number, input?:string) {
  const parts=detail?.partitions ?? [];
  const targets=selected===-1 ? parts : parts.filter(p=>p.partition===selected);
  const missing=!!detail && (!targets.length || (selected===-1 &&
    (parts.length!==detail.partitionCount || parts.length!==expected ||
     new Set(parts.map(p=>p.partition)).size!==parts.length ||
     parts.some(p=>!Number.isInteger(p.partition) || p.partition<0 || p.partition>=expected))));
  const unavailable=targets.filter(p=>!Number.isInteger(p.leader) || p.leader<0 ||
    !Number.isSafeInteger(p.earliestOffset) || !Number.isSafeInteger(p.latestOffset) ||
    p.earliestOffset<0 || p.latestOffset<p.earliestOffset);
  const invalid=input!==undefined && (!/^\d+$/.test(input) || !Number.isSafeInteger(Number(input)));
  const outside=input===undefined || invalid ? [] : targets.filter(p=>!unavailable.includes(p) &&
    (Number(input)<p.earliestOffset || Number(input)>=p.latestOffset));
  // An all-partition scan without a specific offset can still receive records
  // when the detail response is incomplete. Keep the metadata warning visible.
  const blocked=!!(invalid || outside.length || unavailable.length ||
    (missing && (selected!==-1 || input!==undefined || detail?.partitionCount===0)));
  return {missing,unavailable,invalid,outside,blocked};
}
