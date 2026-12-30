import assert from 'node:assert/strict';
import {ruleFlow} from './ai-rule-flow.browser.mjs';
await ruleFlow('r91',async({get,activate,lang,before,turns,shot,input,send})=>{
  const scope=await get('usd-scope').innerText();
  const wrong=/含今日|含今天|今日の現時点|through now/i;
  await shot('scope');
  if(before){
    assert.match(scope,wrong);
    return;
  }
  const anchor=/最近.*出金|最後.*出金|最終.*出金|latest.*withdrawal/i;
  for(const copy of [scope,turns[0].assistantReply]){
    assert.doesNotMatch(copy,wrong);
    assert.match(copy,anchor);
    assert.match(copy,/UTC/);
    assert.match(copy,/狀態|状态|ステータス|status/i);
  }
  await activate(get('ai-review-back'));
  const change=({'zh-TW':'改為截至現在，包含今天','zh-CN':'改为截至当前，含今天',en:'through now',ja:'今日の現時点まで'})[lang];
  await input.fill(change);
  await activate(send);
  await get('ai-turn-2').waitFor();
  assert.equal(turns[1].status,'NEEDS_CLARIFICATION');
  assert.equal(turns[1].draft,null);
  assert.match(turns[1].assistantReply,anchor);
  assert.equal(await get('ai-draft-review-panel').count(),0);
  await shot('blocked');
});
