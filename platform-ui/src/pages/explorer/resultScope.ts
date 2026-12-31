import type { HBaseSqlQueryResponse, KafkaMessageBrowseResponse } from '../../types/api';

export function matchesKafkaPage(page:KafkaMessageBrowseResponse, topic:string, partition:number, seek:string) {
  // -1 is the requested aggregate, never an individual record partition.
  return page?.topic===topic && page.partition===partition && page.seek===seek &&
    Array.isArray(page.messages) && page.messages.every(row=>row?.topic===topic &&
      Number.isInteger(row.partition) && row.partition>=0 && (partition===-1 || row.partition===partition));
}

// HBaseCellCodec omits the namespace prefix only for the default namespace.
export function matchesHBaseNamespace(table:unknown, namespace:unknown, selected:string) {
  if(typeof table!=='string' || !table || namespace!==selected)return false;
  const parts=table.split(':');
  return selected==='default' ? parts.length===1
    : parts.length===2 && parts[0]===selected && !!parts[1];
}

// Mirror the single-table forms accepted by HBaseSqlTranslator. Compare only the
// submitted selection, never the live editor or a value inside a string/comment.
export function matchesHBasePlan(sql:string, result:HBaseSqlQueryResponse) {
  const plan=result?.plan;
  if(!plan || plan.statementType!==result.statementType)return false;
  const tokens=(sql.match(/--[^\n]*|\/\*[\s\S]*?\*\/|'(?:''|[^'])*'|`[^`]*`|"[^"]*"|(?:[\w:]|-(?!-))+|[^\s;]/g)??[])
    .filter(t=>!t.startsWith('--') && !t.startsWith('/*'));
  const name=(t:string)=>t?.replace(/^[`"]|[`"]$/g,'');
  const verb=tokens[0]?.toUpperCase();
  if(verb==='SHOW'){
    const ns=tokens.slice(3).map(name).join('') || undefined;
    return result.statementType==='SHOW_TABLES' && plan.table==null && plan.namespace===ns &&
      (!ns || result.rows.every(row=>matchesHBaseNamespace(row?.table,row?.namespace,ns)));
  }
  let i=1;
  if(verb==='SELECT'){
    i=tokens.findIndex(t=>t.toUpperCase()==='FROM')+1;
    if(!i || !['SELECT','COUNT'].includes(result.statementType))return false;
  }else if((verb!=='DESC' && verb!=='DESCRIBE') || result.statementType!=='DESCRIBE')return false;
  const first=name(tokens[i]);
  if(!first)return false;
  // schema.table maps to namespace:table. Quoted names may contain the separator.
  const raw=verb==='SELECT'?first:tokens.slice(i).map(name).join('');
  const table=verb==='SELECT' && tokens[i+1]==='.' ? first+':'+name(tokens[i+2])
    : raw.includes(':') ? raw : raw.replace('.',':');
  return plan.table===table;
}

export const scopeCopy={
  'zh-TW':{
    title:'無法核對結果來源', group:'回傳的消費組與選擇不符。請重新開啟群組。',
    namespace:'回傳的資料表與所選命名空間不符。請重新整理。',
    kafka:'回傳的主題、分區或讀取方式與查詢不符。已忽略整頁，請重試。',
    doris:'回傳的資料庫與查詢不符。已忽略結果，請核對資料庫後重新執行。',
    catalog:'回傳的資料庫或資料表與選擇不符。已忽略內容，請重試。',
    hbase:'回傳的執行計畫與查詢不符。已忽略結果，請核對資料表後重新執行。',
  },
  'zh-CN':{
    title:'无法核对结果来源', group:'返回的消费组与选择不符。请重新打开消费组。',
    namespace:'返回的表与所选命名空间不符。请刷新。',
    kafka:'返回的主题、分区或读取方式与查询不符。已忽略整页，请重试。',
    doris:'返回的数据库与查询不符。已忽略结果，请核对数据库后重新执行。',
    catalog:'返回的数据库或表与选择不符。已忽略内容，请重试。',
    hbase:'返回的执行计划与查询不符。已忽略结果，请核对表后重新执行。',
  },
  en:{
    title:'Result source unverified', group:'The consumer group did not match your selection. Reopen the group.',
    namespace:'Tables did not match the selected namespace. Refresh the list.',
    kafka:'The topic, partition or read mode did not match the request. This page was discarded. Retry the query.',
    doris:'The database did not match the request. Results were discarded. Check the database and run again.',
    catalog:'The database or table did not match your selection. The response was discarded. Retry the request.',
    hbase:'The execution plan did not match the query. Results were discarded. Check the table and run again.',
  },
  ja:{
    title:'結果の取得元を確認できません', group:'コンシューマーグループが選択と一致しません。もう一度開いてください。',
    namespace:'テーブルが選択した名前空間と一致しません。一覧を更新してください。',
    kafka:'トピック、パーティション、または読み取り方法が要求と一致しません。ページ全体を破棄しました。再試行してください。',
    doris:'データベースが要求と一致しません。結果を破棄しました。データベースを確認して再実行してください。',
    catalog:'データベースまたはテーブルが選択と一致しません。応答を破棄しました。再試行してください。',
    hbase:'実行計画がクエリと一致しません。結果を破棄しました。テーブルを確認して再実行してください。',
  }
};
