import assert from 'node:assert/strict';
import {ruleFlow,original} from './ai-rule-flow.browser.mjs';

process.env.AI_TEST_EPHEMERAL='1';
await ruleFlow('r125',async({page,get,activate,lang,before,turns,requests,shot,input,send,source})=>{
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
  const undo=get('ai-status-undo');
  if(before){
    assert.equal(await undo.count(),0);
    assert.deepEqual(status.validationIssues,['STATUS_SCOPE_REQUIRED']);
  }else{
    await blocked(status);
    assert.equal(status.restorableTurnIndex,1);
    await undo.waitFor();
    assert.equal(requests.length,4);
  }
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
  assert.equal(await undo.count(),0);
  await shot('code');
  await get('ai-status-source').scrollIntoViewIfNeeded();
  await shot('action');
  await activate(get('ai-status-source'));
  await get('ai-source-select').waitFor();
  assert.equal(await get('ai-source-select').inputValue(),source);
  await activate(get('ai-binding'));
  assert.equal(turns.length,4);
  await blocked(await submit('改成7天'));
  assert.equal(await undo.count(),0);
  const fresh=await submit(original);
  await get('usd-scope').waitFor();
  assert.equal(fresh.status,'READY_FOR_DRAFT');
  assert.notEqual(fresh.draft.draftId,turns[0].draft.draftId);
  assert.equal(await get('ai-fx-consent').locator('input').isChecked(),false);
  assert.equal(requests.length,7);
  await shot('recovery');

  // Repeat in a fresh conversation so the previous six-turn rejection sequence stays intact.
  const consent=get('ai-fx-consent').locator('input');
  const act=button=>lang==='en'?button.press('Enter'):activate(button);
  await activate(get('ai-review-back'));
  await activate(get('ai-new-chat-btn'));
  await get('ai-turn-6').waitFor({state:'hidden'});
  await input.fill(original);
  await activate(get('ai-binding'));
  await get('ai-source-select').selectOption(source);
  await act(send);
  await get('usd-scope').waitFor();
  const first=turns.at(-1);
  assert.equal(first.turnIndex,1);
  await consent.check();
  await activate(get('ai-review-back'));
  await input.fill('目前有哪些已上線特徵？');
  await act(send);
  await get('ai-turn-2').waitFor();
  assert.equal(turns.at(-1).status,'KNOWLEDGE_ANSWER');
  await input.fill(edit);
  await act(send);
  await undo.waitFor();
  await blocked(turns.at(-1));
  const count=requests.length;
  const unsent='  Keep this line\n保留未送文字  ';
  await input.fill(unsent);
  await act(undo);
  await get('ai-status-overwrite').waitFor();
  assert.equal(await get('ai-undo-original').textContent(),original);
  await page.waitForFunction(()=>document.activeElement?.getAttribute('data-testid')==='confirm-dialog-cancel',
    undefined,{timeout:4500});
  await shot('confirm');
  await page.keyboard.press('Escape');
  await get('confirm-dialog-overlay').waitFor({state:'hidden'});
  assert.equal(await input.inputValue(),unsent);
  await act(undo);
  await act(get('confirm-dialog-cancel'));
  assert.equal(await input.inputValue(),unsent);
  await act(undo);
  await act(get('confirm-dialog-confirm'));
  await get('ai-status-resubmit').waitFor();
  await page.waitForFunction(()=>document.activeElement?.getAttribute('data-testid')==='ai-input',
    undefined,{timeout:4500});
  assert.equal(await input.inputValue(),original);
  assert.equal(await get('ai-draft-review-panel').count(),0);
  await shot('refilled');
  assert.equal(requests.length,count);
  await act(send);
  await get('usd-scope').waitFor();
  assert.equal(requests.length,count+1);
  assert.equal(requests.at(-1).message,original);
  assert.equal(requests.at(-1).expectedTurnCount,3);
  assert.equal(turns.at(-1).sessionId,first.sessionId);
  assert.equal(turns.at(-1).draft.revision,1);
  assert.notEqual(turns.at(-1).draft.draftId,first.draft.draftId);
  assert.equal(await consent.isChecked(),false);
  await shot('redrafted');

  // Reload the exact same transcript between a pure answer and the correction.
  // History reads are synthetic. The following POST still goes through MockMvc.
  await activate(get('ai-review-back'));
  await input.fill('目前有哪些已上線特徵？');
  await act(send);
  await get('ai-turn-5').waitFor();
  const header={sessionId:first.sessionId,title:'Reload',turnCount:5};
  const messages=[original,'目前有哪些已上線特徵？',edit,original,'目前有哪些已上線特徵？'];
  const history=turns.slice(-5).map((turn,i)=>({
    turnIndex:turn.turnIndex,userMessage:messages[i],status:turn.status,assistantReply:turn.assistantReply,
    clarificationQuestions:turn.clarificationQuestions,unsupportedConstraints:turn.unsupportedConstraints,
    validationIssues:turn.validationIssues,draftId:turn.draft?.draftId,providerId:turn.providerId,
    modelName:turn.modelName,latencyMs:turn.latencyMs,createdAt:turn.createdAt,
  }));
  await page.route('**/api/v1/ai/sessions',route=>route.request().method()==='GET'
    ?route.fulfill({json:{success:true,data:[header]}}):route.fallback());
  await page.route('**/api/v1/ai/sessions/'+first.sessionId,route=>route.fulfill({json:{success:true,
    data:{...header,turns:history,currentDraft:turns.at(-2).draft}}}));
  await activate(get('ai-history-btn'));
  await activate(get('ai-history-item-'+first.sessionId));
  await get('ai-history-drawer').waitFor({state:'hidden'});
  await get('ai-review-back').waitFor();
  await activate(get('ai-review-back'));
  await input.fill(edit);
  await act(send);
  await get('ai-turn-6').waitFor();
  assert.equal(turns.at(-1).restorableTurnIndex,4);
  await blocked(turns.at(-1));
  assert.equal(await undo.count(),0);
  assert.equal(requests.length,count+3);
},()=>({model:({ok})=>ok({environmentId:1,enabled:true,reachable:true,modelAvailable:true,
  providerId:'mock-llm',modelName:'fixture',localOnly:true,modelDestination:'LOCAL_ONLY'})}));
