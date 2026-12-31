import type { AiDialogueTurnRecord, CoreLogicSummary, DatasourceAsset } from '../types/api';

export type Rule = { days:number; metric:'COUNT'|'MAX'; filter:''|'WITHDRAW' };

// Routes explicit amount conversions or a correction to a rules-only turn. The API validates all terms.
export function requestsUsdCheck(message:string, previousRule:boolean) {
  const text=message.normalize('NFKC').trim();
  return /折|美元|美金|米ドル|[换換]算|(?:in|to)\s+usd/i.test(text) ||
    (previousRule && /截至|截止|當下|当下|現在|现在|今日|今天|現時点|今まで|小[時时]|時間|\b(now|today|hours?|hrs?)\b/i.test(text)) ||
    (previousRule && /成功|[狀状][態态]|失[敗败]|ステータス|success|succeed|status|result_code|failed|order_state|state[=:<>!]/i.test(text.replace(/\s+/g,''))) ||
    (previousRule && /^(?:改|修改|按|维度|纬度|維度|緯度|分组|分組|直近|(?:change to )?(?:the )?last )/i.test(text) && !localRule(message));
}

// A whole-sentence grammar: never drop an extra qualifier, filter, or grouping.
export function localRule(message:string):Rule|undefined {
  if(/[0-9三七]\s+[0-9三七]/.test(message.normalize('NFKC')))return;
  const text=message.toLowerCase().trim().replace(/[。.!！]$/,'').replace(/\s+/g,' ');
  const chinese=text.replace(/ /g,'').replace('三天','3天').replace('七天','7天');
  const zh=chinese.match(/^(?:(?:最近|近|過去|过去)([1-9]\d{0,2})天按用[户戶](?:統計|统计|計算|计算)?|按用[戶户](?:統計|统计|計算|计算)?(?:近|最近|過去|过去)([1-9]\d{0,2})天)的?(交易(?:次數|次数|筆數|笔数)|出金最大金[額额])$/);
  const en=text.match(/^(count transactions|maximum withdrawal amount) per user (?:in |over )?the last ([1-9]\d{0,2}) days$/);
  const ja=text.match(/^直近([1-9]\d{0,2})日間のユーザー別(取引件数|最大出金額)$/);
  const natural=chinese.match(/^(?:我需要|我想|請|请)?(?:統計|统计|計算|计算)?(?:最近|近|過去|过去)([1-9]\d{0,2})天(?:按|每位|每個|每个)?用[戶户]出金的?最大金[額额]$/);
  const days=Number(zh?.[1]||zh?.[2]||en?.[2]||ja?.[1]||natural?.[1]);
  if(!Number.isInteger(days)||days<2||days>365)return;
  return zh?.[3].startsWith('交易')||en?.[1]==='count transactions'||ja?.[2]==='取引件数'
    ? {days,metric:'COUNT',filter:''} : {days,metric:'MAX',filter:'WITHDRAW'};
}

export function requiredFields(rule:Rule,source:Pick<DatasourceAsset,'candidateDimensions'|'schemaMetadata'>):string[]{
  const fields=source.schemaMetadata?.fields as Record<string,unknown>|undefined;
  const missing=[];
  if(!source.candidateDimensions?.includes('user_id')||!fields?.user_id)missing.push('user_id');
  if(!/^(?:DECIMAL|NUMERIC|DOUBLE|FLOAT|INTEGER|INT|LONG|BIGINT|NUMBER|SHORT)(?:\(\d+(?:,\d+)?\))?$/i.test(String(fields?.amount??'')))missing.push('amount');
  if(!fields?.event_time)missing.push('event_time');
  if(rule.filter&&!fields?.biz_type)missing.push('biz_type');
  return missing;
}

export function matchesRule(rule:Rule,summary:CoreLogicSummary){
  return summary.metricType===rule.metric && summary.windowType==='ROLLING'
    && summary.windowSizeSeconds===rule.days*86400 && summary.dimensions.length===1
    && summary.dimensions[0]==='user_id' && summary.amountField==='amount'
    && !summary.hbaseLookups?.length && (summary.filterBizType||'')===rule.filter;
}

// Synthetic integer amounts. Day 0 is the reference UTC day. We do not execute scripts.
const DAY_MS=86_400_000;
export function firstBucket(days:number,now:number){
  return Math.floor(now/DAY_MS)*DAY_MS-(days-1)*DAY_MS;
}
export function evaluateExample(rule:Rule,now=Date.now()){
  const first=firstBucket(rule.days,now);
  const rows=[
    {user:'A',time:now,amount:12,type:'WITHDRAW'},
    {user:'A',time:first,amount:36,type:'WITHDRAW'},
    {user:'A',time:now-DAY_MS,amount:90,type:'DEPOSIT'},
    {user:'B',time:now,amount:7,type:'WITHDRAW'},
    {user:'B',time:first,amount:0,type:'WITHDRAW'},
    {user:'B',time:first-1,amount:80,type:'WITHDRAW'},
  ];
  const values=new Map<string,number>();
  const samples=rows.map(row=>{
    const included=row.time>=first&&row.time<=now&&row.amount>0&&(!rule.filter||row.type===rule.filter);
    if(included){
      const before=values.get(row.user)??0;
      values.set(row.user,rule.metric==='COUNT'?before+1:Math.max(before,row.amount));
    }
    return {...row,included,day:Math.floor(now/DAY_MS)-Math.floor(row.time/DAY_MS)};
  });
  return {samples,values:[...values]};
}


// Offer an explicit, local-only check. Never infer conversion or skip an unrelated follow-up.
export function originalCurrencyOption(turns:Pick<AiDialogueTurnRecord,'userMessage'|'status'|'validationIssues'>[]){
  for(let i=turns.length-1;i>=0;i--){
    const turn=turns[i];
    if(turn.status!=='NEEDS_CLARIFICATION')return;
    const issues=turn.validationIssues??[];
    if(issues.length && (issues.length!==1||issues[0]!=='Model targetTable does not match the selected sink'))return;
    const message=turn.userMessage.trim();
    if(localRule(message)?.metric==='MAX')return message;
    if(/[0-9三七]\s+[0-9三七]/.test(message.normalize('NFKC')))return;
  const text=message.toLowerCase().replace(/[\s，。、,：:]/g,'');
    if(!/^(?:按(?:照)?(?:現有|现有)?(?:字段|欄位))?(?:維度|维度|纬度|緯度|分組|分组)(?:為|为|是|=)?user_?id(?:求|计算|計算|統計|统计)?amount的?最大值$/.test(text))return;
  }
}
