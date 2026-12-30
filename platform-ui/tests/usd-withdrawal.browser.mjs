// Run with an authenticated disposable UI fixture. No credentials, live models or publishing.
import assert from 'node:assert/strict';
const origin = 'http://127.0.0.1:56472';
const example = '我需要统计最近3天用户出金的最大折U金额';
async function open(page,locale,width){
  assert.equal(new URL(page.url()).origin,origin);
  await page.setViewportSize({width,height:width===375?812:768});
  await page.evaluate(lang=>localStorage.setItem('bdp.console.locale',lang),locale);
  await page.goto(origin+'/features');
  await page.getByTestId('features-tab-ai').click();
  await page.getByTestId('ai-binding').filter({hasText:'#86'}).waitFor();
}
async function bounds(page){
  const box=await page.getByTestId('ai-send-btn').boundingBox();
  assert.ok(box && box.y>0 && box.y+box.height<=page.viewportSize().height);
  assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1));
}
export async function actual(page,shot){
  const get=id=>page.getByTestId(id);
  const blocked=[];
  await page.route('**/api/v1/**',route=>{
    const r=route.request(),path=new URL(r.url()).pathname;
    if(r.method()==='GET')return route.continue();
    if(r.method()==='POST' && new URL(r.url()).origin===origin &&
       (path==='/api/v1/ai/sessions'||(/^\/api\/v1\/ai\/sessions\/[^/]+\/turns$/.test(path)&&r.postDataJSON().rulesOnly===true))
       &&r.postDataJSON().datasourceId===86 && r.postDataJSON().sinkDatasourceId===5)return route.continue();
    blocked.push(path);
    return route.abort();
  });
  for(const [lang,width,label] of [['zh-CN',375,'未调用模型'],['zh-TW',1366,'未呼叫模型'],['ja',375,'モデル未使用'],['en',1366,'No model call']]){
    await open(page,lang,width);
    // Always start a new session. Do not reuse another saved draft.
    await get('ai-new-chat-btn').click();
    await get('ai-example-2').waitFor();
    await bounds(page);
    if(lang==='zh-CN')await shot('r64-phone-entry');
    if(lang==='zh-CN')await get('ai-input').fill(example);
    else await get('ai-example-2').click();
    const next=page.waitForResponse(r=>r.request().method()==='POST'&&r.url().endsWith('/turns'));
    await get('ai-input').press('Control+Enter');
    const result=(await (await next).json()).data;
    assert.equal(result?.status,'READY_FOR_DRAFT',lang+' '+JSON.stringify(result?.validationIssues));
    const s=result.draft.coreLogicSummary;
    assert.deepEqual([result.providerId,result.draft.datasourceId,result.draft.sinkDatasourceId,
     result.draft.lookupDatasourceIds,s.fxTable,s.fxQualifier,s.metricType,s.filterBizType,s.dimensions,s.windowSizeSeconds],
      ['platform-rule',86,5,[87],'dim_fx_rate','usd_rate','MAX','WITHDRAW',['user_id'],259200]);
    await get('usd-scope').waitFor();
    await page.waitForTimeout(550);
    await get('ai-review-fields').click();
    const text=await get('ai-draft-review-panel').innerText();
    assert.ok(text.includes(label)&&text.includes('#87 dim_fx_rate.usd_rate')&&text.includes('UTC')&&text.includes('USDT'));
    await get('ai-review-fields').click();
    await shot('r64-review-'+lang);
    console.log(lang,width,result.providerId,result.latencyMs);
    if(lang==='zh-CN'){
      for(const [step,query] of ['改成近30日','修改為近30日','修改为近30日','改成近3 0日'].entries()){
        await get('ai-draft-review-panel').locator('button').first().click();
        await get('ai-input').fill(query);
        const turn=page.waitForResponse(r=>r.request().method()==='POST'&&r.url().endsWith('/turns'));
        await get('ai-send-btn').click();
        const body=(await (await turn).json()).data;
        assert.equal(body.sessionId,result.sessionId);
        assert.equal(body.providerId,'platform-rule');
        if(step===3){
          assert.equal(body.status,'NEEDS_CLARIFICATION');
          assert.ok(!body.draft);
          await get('ai-draft-review-panel').waitFor({state:'detached'});
          await page.waitForTimeout(400);
          await shot('r64-split');
        }else{
          const sc=body.draft?.coreLogicSummary;
          assert.deepEqual([sc?.windowSizeSeconds,sc?.metricType,sc?.fxQualifier,sc?.filterBizType],[2592000,'MAX','usd_rate','WITHDRAW']);
          await get('usd-scope').filter({hasText:'30'}).waitFor();
          await page.waitForTimeout(400);
          assert.ok((await get('fx-impact').innerText()).includes('USDT'));
          if(!step)await shot('r64-period');
        }
        console.log(query,body.status);
      }
    }
  }
  assert.deepEqual(blocked,[]);
}
export async function controlled(page,shot){
  const get=id=>page.getByTestId(id);
  let count=0,held;
  const release=new Promise(resolve=>{held=resolve});
  await page.route('**/api/v1/**',async route=>{
    const r=route.request(),path=new URL(r.url()).pathname;
    const json=data=>route.fulfill({json:{success:true,data}});
    if(path==='/api/v1/ai/status')return json({enabled:true,reachable:true,modelAvailable:true,providerId:'ollama',modelName:'Controlled QA',skillVersion:'qa',installedModels:[]});
    if(path==='/api/v1/ai/sessions')return json(r.method()==='POST'?{sessionId:'controlled',maxTurns:20}:[]);
    if(path.endsWith('/turns')&&r.method()==='POST'){
      count++;
      if(count<=2)return json({turnIndex:count,status:'NEEDS_CLARIFICATION',providerId:'ollama',userMessage:r.postDataJSON().message,
        assistantReply:'是否需要换汇？',clarificationQuestions:['是否需要换汇？','是否需要换汇？']});
      await release;
      return route.fulfill({status:503,json:{code:'LLM_ERROR'}});
    }
    if(r.method()==='GET')return route.continue();
    return route.abort();
  });
  await open(page,'zh-CN',375);
  await get('ai-new-chat-btn').click();
  for(const [i,text] of [example,'请先说明'].entries()){
    await get('ai-input').fill(text);
    await get('ai-send-btn').click();
    await get('ai-turn-edit-'+(i+1)).waitFor();
  }
  assert.equal((await get('ai-turn-1').innerText()).match(/是否需要换汇？/g).length,1);
  await get('ai-turn-edit-1').press('Enter');
  assert.equal(await get('ai-input').inputValue(),example);
  assert.ok(await get('ai-input').evaluate(n=>n===document.activeElement));
  await shot('r64-reedit');
  await get('ai-input').press('Control+Enter');
  await get('ai-waiting').waitFor();
  await get('ai-input').press('Control+Enter');
  await page.waitForTimeout(1800);
  await shot('r64-wait-after');
  await page.setViewportSize({width:375,height:470});
  await page.waitForTimeout(7600);
  await bounds(page);
  assert.ok((await get('ai-waiting').innerText()).includes('不会自动重发'));
  await shot('r64-short');
  await page.waitForTimeout(16000);
  assert.equal(count,3);
  held();
  await get('ai-waiting').waitFor({state:'detached'});
  await page.waitForTimeout(600);
  assert.equal(await get('ai-input').inputValue(),example);
  assert.equal(count,3);
  await shot('r64-recover');
  console.log('two old turns, one explicit resend, 25s, 503, text intact');
}
