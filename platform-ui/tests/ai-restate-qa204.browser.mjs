import assert from 'node:assert/strict';
import {ruleFlow} from './ai-rule-flow.browser.mjs';

await ruleFlow('r204', async ({page,get,activate,lang,before,turns,requests,shot,input,send})=>{
  const submit=async (message,n)=>{
    await input.fill(message);
    await activate(send);
    await get('ai-turn-'+n).waitFor();
    assert.equal(turns.length,n);
  };
  await activate(get('ai-review-back'));
  await submit('改成7天',2);
  const consent=get('ai-fx-consent').locator('input');
  await get('usd-scope').waitFor();
  await consent.check();
  const seven=turns[1].draft;
  assert.equal(seven.coreLogicSummary.windowSizeSeconds,7*86400);
  await activate(get('ai-review-back'));
  await submit('只看成功',3);
  const latest=turns[2], rebuild=get('ai-status-restate');
  assert.equal(latest.status,'NEEDS_CLARIFICATION');
  assert.ok(!latest.restorableTurnIndex&&!latest.draft&&!latest.structuredIntent);
  assert.equal(await get('ai-status-undo').count(),0);
  if(before){
    assert.equal(await rebuild.count(),0);
    await activate(get('ai-turn-edit-3'));
    assert.equal(await input.inputValue(),'只看成功');
    await shot('edit-only');
    return;
  }
  assert.equal(latest.restateTurnIndex,2);
  const n=requests.length;
  await rebuild.scrollIntoViewIfNeeded();
  await shot('offer');
  const unsent='  保留尚未送出的文字  ';
  await input.fill(unsent);
  await rebuild.press('Enter');
  await get('ai-status-overwrite').waitFor();
  const text=await get('ai-undo-original').innerText();
  assert.match(text,/7/);
  assert.match(await get('confirm-dialog-overlay').innerText(),/UTC/);
  await shot('preview');
  await page.keyboard.press('Escape');
  await get('confirm-dialog-overlay').waitFor({state:'hidden'});
  assert.equal(await input.inputValue(),unsent);
  await activate(rebuild);
  await activate(get('confirm-dialog-confirm'));
  await get('ai-status-resubmit').waitFor();
  assert.equal(requests.length,n);
  assert.equal(await input.inputValue(),text);
  assert.equal(await get('ai-draft-review-panel').count(),0);
  await activate(send);
  await get('usd-scope').waitFor();
  assert.equal(requests.length,n+1);
  const fresh=turns[3].draft;
  assert.notEqual(fresh.draftId,seven.draftId);
  for(const key of ['windowSizeSeconds','metricType','filterBizType','dimensions','amountField','fxQualifier'])
    assert.deepEqual(fresh.coreLogicSummary[key],seven.coreLogicSummary[key],key);
  assert.equal(await consent.isChecked(),false);
  await shot('renewed');
  console.error('QA204 undo verified',lang);
});
