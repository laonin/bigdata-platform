import assert from 'node:assert/strict';
import {ruleFlow,original} from './ai-rule-flow.browser.mjs';

process.env.AI_TEST_EPHEMERAL='1';
await ruleFlow('r125',async({get,activate,lang,before,turns,requests,shot,input,send,source})=>{
  const edit=({'zh-TW':'只看成功','zh-CN':'只看成功',en:'Only successful withdrawals',ja:'成功した出金のみ'})[lang];
  const submit=async message=>{
    const n=turns.length+1;
    await input.fill(message);
    await activate(send);
    await get('ai-turn-'+n).waitFor({state:'attached'});
    assert.equal(turns.length,n);
    return turns.at(-1);
  };
  const blocked=async turn=>{
    assert.equal(turn.status,'NEEDS_CLARIFICATION');
    assert.equal(turn.providerId,'platform-rule');
    assert.deepEqual(turn.validationIssues,['USD_WITHDRAWAL_SUCCESS_PENDING:3']);
    for(const key of ['draft','compiledDraftRequest','structuredIntent'])assert.ok(turn[key]==null);
    assert.match(turn.assistantReply,/3 .*UTC.*USD/s);
    assert.match(turn.assistantReply,/未核實|未核实|未確認|unverified/);
    assert.match(turn.assistantReply,/不支援|不支持|未対応|cannot filter/);
    assert.equal(await get('ai-draft-review-panel').count(),0);
  };
  await activate(get('ai-review-back'));
  assert.equal((await submit('目前有哪些已上線特徵？')).status,'KNOWLEDGE_ANSWER');
  const status=await submit(edit);
  assert.equal(await get('ai-status-undo').count(),0);
  if(before)assert.deepEqual(status.validationIssues,['STATUS_SCOPE_REQUIRED']);
  else await blocked(status);
  await shot('scope');
  const code=await submit('order_state=1');
  console.error(lang,status.validationIssues,code.status,code.providerId);
  if(before){
    assert.equal(code.status,'READY_FOR_DRAFT');
    assert.equal(code.providerId,'mock-llm');
    await get('ai-draft-review-panel').waitFor();
    await shot('code');
    return;
  }
  await blocked(code);
  await shot('code');
  await get('ai-status-source').scrollIntoViewIfNeeded();
  await shot('action');
  await activate(get('ai-status-source'));
  await get('ai-source-select').waitFor();
  assert.equal(await get('ai-source-select').inputValue(),source);
  await activate(get('ai-binding'));
  assert.equal(turns.length,4);
  await blocked(await submit('改成7天'));
  assert.equal(await get('ai-status-undo').count(),0);
  const fresh=await submit(original);
  await get('usd-scope').waitFor();
  assert.equal(fresh.status,'READY_FOR_DRAFT');
  assert.notEqual(fresh.draft.draftId,turns[0].draft.draftId);
  assert.equal(await get('ai-fx-consent').locator('input').isChecked(),false);
  assert.equal(requests.length,7);
  await shot('recovery');
},()=>({model:({ok})=>ok({environmentId:1,enabled:true,reachable:true,modelAvailable:true,
  providerId:'mock-llm',modelName:'fixture',localOnly:true,modelDestination:'LOCAL_ONLY'})}));
