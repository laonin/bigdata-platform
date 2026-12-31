import assert from 'node:assert/strict';
import {isolated} from './ai-isolated.browser.mjs';

process.env.AI_TEST_BUILD='dist';
process.env.AI_TEST_EPHEMERAL='1';
const langs=['zh-TW','zh-CN','en','ja'];
const reply=['接受 UTC 分桶','接受 UTC 分桶','I accept UTC buckets','UTC バケットに同意'];
await isolated('r187','after',async({open,activate,lang,width,get,input,send,shot})=>{
  const calls=[];
  const sid='synthetic-review';
  const phase=['出金','出金','Withdrawal','出金'];
  const incoming=['入金','入金','Deposit','入金'];
  const label=['目前小時至今加上前 17 個 UTC 小時','当前小时至今加上前 17 个 UTC 小时','Current partial UTC hour plus 17 previous hours','現在の UTC 時間の途中までと直前の 17 時間'];
  const n=langs.indexOf(lang);
  await open(async({req,path,ok})=>{
    if(req.method()==='GET')return ok([]);
    if(path==='/ai/sessions')return ok({sessionId:sid,maxTurns:20});
    assert.equal(path,'/ai/sessions/'+sid+'/turns');
    calls.push(req.postDataJSON());
    const turnIndex=calls.length;
    return ok({sessionId:sid,turnIndex,status:'NEEDS_CLARIFICATION',providerId:'platform-rule',latencyMs:2,
      assistantReply:turnIndex===3?'Fixture: binding changed':(turnIndex===1?phase:incoming)[n]+' · COUNT · user_id × channel · '+label[n],
      bucketOfferId:turnIndex<3?'scope-'+turnIndex:null});
  },11,22,false);
  const button=get('ai-accept-buckets');
  const begin=async()=>{
    await input.fill('按用戶×渠道統計往前滾動18小時的提款交易筆數');
    await activate(send);
    await get('ai-source-select').selectOption('11');
    await activate(send);
    await button.waitFor();
  };
  await begin();
  assert.equal(calls.length,1);
  await input.fill('交易改為入金，保留先前其他設定。');
  assert.equal(await button.count(),0);
  await activate(send);
  await get('ai-turn-2').waitFor();
  await button.waitFor();
  await button.scrollIntoViewIfNeeded();
  await shot('review');
  assert.equal(calls[1].bucketOfferId,undefined);
  if(lang==='ja' && width===1366){
    await activate(get('ai-binding'));
    await get('ai-source-select').selectOption('9001');
    await get('ai-source-select').selectOption('11');
    await activate(get('ai-binding'));
    assert.equal(await button.count(),0);
    assert.equal(calls.length,2);
    return;
  }
  if(width===375)await button.tap();
  else{
    await input.fill(reply[n]);
    await input.press('Control+Enter');
  }
  await get('ai-turn-3').waitFor();
  assert.equal(await button.count(),0);
  assert.equal(calls.length,3);
  const confirm=calls[2];
  assert.equal(confirm.message,reply[n]);
  assert.equal(confirm.expectedTurnCount,2);
  assert.equal(confirm.bucketOfferId,'scope-2');
  assert.equal(confirm.modelConsent,undefined);
  assert.equal(confirm.rulesOnly,true);
  assert.equal(confirm.datasourceId,11);
  assert.equal(confirm.sinkDatasourceId,22);
},undefined,langs.flatMap(lang=>[[lang,375,812],[lang,1366,768]]));
