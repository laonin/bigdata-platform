import assert from 'node:assert/strict';

const count='按用戶統計最近 7 天的交易次數';
const max='我需要统计最近3天用户出金的最大金额';
const fields='按照现有字段，纬度为userid，求amount的最大值';
const origin='http://127.0.0.1:56472';
async function setup(page,shot,handle){
  assert.equal(new URL(page.url()).origin,origin);
  const get=id=>page.getByTestId(id);
  const snap=tag=>shot('r63-'+tag);
  const writes=[];
  await page.route('**/api/v1/**',async route=>{
    const req=route.request(), url=new URL(req.url());
    if(url.origin!==origin)return route.abort();
    const path=url.pathname.slice(7);
    if(req.method()!=='GET')writes.push(path);
    if(await handle(path,route,req))return;
    if(req.method()!=='GET')return route.abort();
    await route.continue();
  });
  async function open(width=375,height=812,locale='zh-TW'){
    await page.setViewportSize({width,height});
    await page.evaluate(l=>localStorage.setItem('bdp.console.locale',l),locale);
    await page.goto(origin+'/features',{waitUntil:'domcontentloaded'});
    await get('features-tab-ai').click();
    await get('ai-input').waitFor();
    await page.waitForTimeout(650);
  }
  return {get,snap,writes,open};
}

export async function actual(page,shot){
  let requests=[];
  const {get,snap,writes,open}=await setup(page,shot,async(path,route,req)=>{
    if(req.method()!=='POST'||path!=='/features/draft')return;
    const b=req.postDataJSON();
    if(![count,max].includes(b.prompt)||b.datasourceId!==92||b.sinkDatasourceId!==5||b.jobId)return;
    requests.push(b);
    await route.continue();
    return true;
  });
  for(const [width,msg,metric,days,values] of [[375,max,'MAX',3,'A = 36 · B = 7'],[1366,count,'COUNT',7,'A = 3 · B = 1']]){
    await open(width,width===375?812:768);
    await get('ai-input').fill(msg);
    await get('ai-send-btn').click();
    await get('rule-create').waitFor({timeout:3500});
    const example=get('rule-example');
    assert.ok((await example.innerText()).includes(values));
    await example.locator('summary').click();
    await snap('sample-'+width);
    const sent=page.waitForResponse(r=>r.url()===origin+'/api/v1/features/draft',{timeout:30000});
    await get('rule-create').click();
    const response=await sent, json=await response.json(),draft=json.data;
    console.log(metric,response.status(),json.code,draft?.stage,draft?.scriptOrigin,draft?.coreLogicSummary?.filterBizType);
    assert.equal(response.status(),200);
    assert.deepEqual(requests.at(-1).dimensions,['user_id']);
    assert.equal(requests.at(-1).windowSizeSeconds,days*86400);
    assert.equal(draft.coreLogicSummary.metricType,metric);
    assert.equal(draft.coreLogicSummary.windowSizeSeconds,days*86400);
    assert.equal(draft.coreLogicSummary.filterBizType||'',metric==='MAX'?'WITHDRAW':'');
    assert.equal(draft.stage,'DRAFT_REVIEW');
    await get('draft-scope').waitFor({timeout:3500});
    await page.waitForTimeout(400);
    assert.ok((await get('draft-scope').innerText()).includes(values));
    await snap('draft-'+width);
  }
  assert.deepEqual(writes,['/features/draft','/features/draft']);
}

export async function controlled(page,shot){
  let mode='ready',issued;
  const fake=(route,data)=>route.fulfill({json:{success:true,data}});
  const turn=(turnIndex,userMessage,legacy=false)=>({
    turnIndex,userMessage,status:'NEEDS_CLARIFICATION',latencyMs:10,modelName:'Controlled QA',
    assistantReply:legacy?'請確認欄位':'是否需要將金額換算為美元（USD）？',unsupportedConstraints:[],
    validationIssues:legacy?['Model targetTable does not match the selected sink']:[],
    clarificationQuestions:legacy?[]:['是否需要將金額換算為美元（USD）？']
  });
  const {get,snap,writes,open}=await setup(page,shot,async(path,route,req)=>{
    const post=req.method()==='POST';
    if(path==='/ai/status'){
      await fake(route,{enabled:true,reachable:true,modelAvailable:true,modelDestination:'LOOPBACK',localOnly:true,providerId:'ollama',modelName:'Controlled QA',skillVersion:'qa',installedModels:[]});
    }else if(path==='/datasources'&&mode!=='ready'){
      const res=await route.fetch(),json=await res.json(),items=json.data;
      const source=items.find(x=>x.id===92),sink=items.find(x=>x.id===5);
      json.data=mode==='empty'?[]:[source,{...source,id:192,datasourceCode:'qa_kafka_2'},sink,...[205,305].map(id=>({...sink,id,datasourceType:'HBASE_SINK',tableName:'qa_store_'+id,datasourceCode:'qa_output_'+id}))];
      await route.fulfill({response:res,json});
    }else if(path==='/ai/sessions'&&post){
      issued=req.postDataJSON();
      await fake(route,{sessionId:'controlled',maxTurns:10});
    }else if(path==='/ai/sessions')await fake(route,mode==='legacy'?[{sessionId:'controlled'}]:[]);
    else if(path==='/ai/sessions/controlled')await fake(route,{
      sessionId:'controlled',defaultDatasourceId:192,defaultSinkDatasourceId:205,
      turns:[turn(1,max,true),turn(2,fields,true),turn(3,fields)]});
    else if(path==='/ai/sessions/controlled/turns'&&post){
      await route.fulfill({status:503,json:{success:false,code:'LLM_ERROR',message:'Controlled error details'}});
    }else return;
    return true;
  });
  for(const [width,height] of [[375,812],[1366,768],[320,568],[375,470]]){
    await open(width,height);
    await get('ai-example-0').click();
    const rect=await get('ai-send-btn').boundingBox();
    assert.ok(rect.y+rect.height<=height);
    assert.ok(await get('ai-send-btn').evaluate(n=>{const r=n.getBoundingClientRect();return n.contains(document.elementFromPoint(r.x+r.width/2,r.y+r.height/2))}));
    assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth===innerWidth));
    console.log(width,height,Math.round((await get('ai-input').boundingBox()).y),Math.round(rect.y));
    await snap('ai-'+width+'-'+height+'-ready-after');
  }
  mode='multi';
  for(const locale of ['zh-CN','en','ja','zh-TW']){
    await page.evaluate(theme=>localStorage.setItem('bdp-theme',theme),['ja','zh-TW'].includes(locale)?'dark':'light');
    await open(375,812,locale);
    await get('ai-input').fill(max);
    await get('ai-input').press('Control+Enter');
    const source=get('ai-source-select'),sink=get('ai-sink-datasource-select');
    await source.waitFor({timeout:3500});
    assert.equal(await source.inputValue(),'');
    assert.equal(await sink.inputValue(),'');
    assert.equal(await source.locator('option').count(),3);
    assert.equal(await sink.locator('option').count(),4);
    assert.ok(await source.evaluate(n=>n===document.activeElement));
    assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth===innerWidth));
    await snap('bindings-'+locale);
    await source.selectOption('192');
    await sink.selectOption('305');
    assert.equal(await get('ai-input').inputValue(),max);
    assert.equal(writes.length,0);
    if(locale==='zh-TW'){
      await get('ai-send-btn').click();
      await get('ai-error-card').waitFor({timeout:4000});
      assert.equal(issued.datasourceId,192);
      assert.equal(issued.sinkDatasourceId,305);
      assert.equal(issued.targetTable,'qa_store_305');
      assert.equal(await get('ai-input').inputValue(),max);
      assert.ok(!(await get('ai-error-card').innerText()).includes('Controlled error details'));
      await snap('failed');
    }
  }
  mode='empty';
  await open();
  await get('ai-input').fill(max);
  await get('ai-send-btn').click();
  assert.ok(await get('ai-source-select').isDisabled());
  assert.ok(await get('ai-sink-datasource-select').isDisabled());
  assert.equal(await get('ai-sink-datasource-select').locator('option').innerText(),'無可用結果庫');
  await snap('empty');
  mode='legacy';
  await open();
  await get('ai-turn-3').waitFor({timeout:3000});
  assert.match(await get('ai-binding').innerText(),/#192.*qa_kafka_2[\s\S]*#205/);
  assert.equal((await get('ai-turn-3').innerText()).split('是否需要將金額換算為美元（USD）？').length,2);
  await snap('legacy');
  await get('ai-original-rule').click();
  await get('rule-create').waitFor({timeout:3000});
  assert.equal(await get('ai-input').inputValue(),max);
  assert.match(await get('rule-example').innerText(),/A = 36/);
  await snap('original');
  assert.equal(await get('rule-create').evaluate(n=>getComputedStyle(n).backgroundColor),'rgb(25, 90, 203)');
  assert.deepEqual(writes,['/ai/sessions','/ai/sessions/controlled/turns']);
}

export async function guardrails(page,shot){
  const {get,snap,writes,open}=await setup(page,shot,async()=>false);
  for(const [width,height] of [[375,812],[1366,768],[320,568],[375,470]]){
    await open(width,height);
    await snap('ai-'+width+'-'+height+'-after');
    const input=get('ai-input'),send=get('ai-send-btn');
    await input.fill(count);
    if(width===375&&height===812){
      await page.setViewportSize({width,height:470});
      await page.waitForTimeout(300);
      await snap('keyboard');
    }
    const hits=await send.evaluate(n=>{const r=n.getBoundingClientRect();return [Math.round(r.top),Math.round(r.bottom),n.contains(document.elementFromPoint(r.x+r.width/2,r.y+r.height/2))]});
    assert.ok(hits[2]);
    assert.equal(await input.inputValue(),count);
    await input.press('Control+Enter');
    await get('rule-create').waitFor({timeout:3000});
    assert.match(await get('rule-example').innerText(),/A = 3/);
    assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth===innerWidth));
    console.log('local',width,height,...hits);
    const extra='只算成功且幣種為USD的'+max;
    await input.fill(extra);
    await send.click();
    await page.locator('#rule-check [role="alert"]').waitFor({timeout:3000});
    assert.equal(await get('rule-create').count(),0);
    assert.equal(await input.inputValue(),extra);
    if(width===375&&height===812)await snap('no-match');
  }
  assert.equal(writes.length,0);
}
