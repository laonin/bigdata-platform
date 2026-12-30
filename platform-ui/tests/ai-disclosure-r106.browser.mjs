import assert from 'node:assert/strict';
import {isolated} from './ai-isolated.browser.mjs';

const phase=process.argv[2]||'after';
assert.ok(['before','after'].includes(phase));
await isolated('r106',phase,async({open,page,get,shot,input,send,activate,lang})=>{
  const status={environmentId:1,environmentCode:'default',optVersion:7,enabled:true,reachable:true,
    modelAvailable:true,providerId:'ollama',modelName:'Synthetic A',localOnly:false,modelDestination:'MAY_LEAVE',
    installedModels:[{providerId:'ollama',name:'Synthetic A'},{providerId:'openai-compatible',name:'Synthetic B'}]};
  const config=()=>({environmentId:1,environmentCode:'default',provider:status.providerId,optVersion:status.optVersion,
    ollama:{model:'Synthetic A',baseUrl:'https://mock.invalid',allowedHosts:[]},
    openai:{model:'Synthetic B',baseUrl:'http://127.0.0.1',allowedHosts:[]}});
  const posts=[],updates=[];
  let reject=false;
  const api=async({path,req,route,ok})=>{
    if(req.method()==='GET')return ok([]);
    const body=req.postDataJSON();
    posts.push({path,body});
    if(path==='/ai/sessions')return ok({sessionId:'demo'+posts.length,turns:[]});
    assert.match(path,/^\/ai\/sessions\/demo\d+\/turns$/);
    if(reject)return route.fulfill({status:412,json:{code:'AI_MODEL_ROUTE_CHANGED',message:'fixture'}});
    return ok({turnIndex:1+body.expectedTurnCount,assistantReply:'Synthetic reply',status:'NEEDS_CLARIFICATION',
      providerId:status.providerId,modelName:status.modelName,unsupportedConstraints:[],clarificationQuestions:[]});
  };
  await open(api,11,22,true,{
    permissions:grants=>[...grants,'admin:ai:configure','button:admin:ai:configure'],
    model:async({path,req,ok})=>{
      if(path==='/ai/status')return ok(status);
      if(path==='/ai/models')return ok(status.installedModels);
      if(req.method()==='GET')return ok(config());
      if(path==='/ai/config/test')return ok(status);
      assert.equal(req.method(),'PUT');
      updates.push(req.postDataJSON());
      status.optVersion++;
      Object.assign(status,{providerId:'openai-compatible',modelName:'Synthetic B',modelDestination:'LOOPBACK',localOnly:true});
      return ok(config());
    },
  });
  const details=get('ai-details-toggle');
  const source=get('ai-source-select');
  const message='  Group orders per account\nSELECT synthetic_field FROM demo  ';
  await activate(details);
  await get('ai-quick-model-select').waitFor();
  await shot('selection');
  await activate(get('ai-model-config-btn'));
  await get('ai-provider-card-ollama').waitFor();
  await get('ai-config-source-badge').waitFor();
  await shot('settings');
  const route=async(id,value)=>page.locator('[data-testid="'+id+'"][data-route="'+value+'"]').waitFor();
  if(phase==='after'){
    await route('ai-config-destination','MAY_LEAVE');
    await activate(get('ai-provider-card-openai-compatible'));
    await route('ai-config-destination','UNKNOWN');
    await activate(get('ai-provider-card-ollama'));
    await get('ai-ollama-baseurl-input').fill('https://candidate.invalid');
    await route('ai-config-destination','UNKNOWN');
    await activate(get('ai-config-test-btn'));
    await route('ai-config-destination','MAY_LEAVE');
    await get('ai-ollama-baseurl-input').fill('https://changed.invalid');
    await route('ai-config-destination','UNKNOWN');
    assert.equal(await get('ai-config-probe-banner').count(),0);
  }
  await page.keyboard.press('Escape');
  await get('ai-model-config-modal').waitFor({state:'hidden'});
  await activate(details);
  await activate(get('ai-binding'));
  await source.selectOption('11');
  await activate(get('ai-binding'));
  await input.fill(message);
  await input.press('Control+Enter');
  if(phase==='before'){
    await get('ai-turn-1').waitFor();
    assert.equal(posts.length,2);
    assert.equal(posts[1].body.message,message.trim());
    assert.equal(posts[1].body.rulesOnly,false);
    await shot('sent');
    return;
  }
  const consent=get('ai-model-consent'),cancel=get('ai-model-cancel'),allow=get('ai-model-allow');
  const focus=id=>page.locator('[data-testid="'+id+'"]:focus').waitFor();
  await consent.waitFor();
  await focus('ai-model-cancel');
  assert.match(await consent.innerText(),/SQL/);
  assert.match(await consent.innerText(),/20/);
  assert.equal(posts.length,0);
  await shot('confirm');
  await page.keyboard.press('Escape');
  await focus('ai-input');
  assert.equal(await input.inputValue(),message);
  assert.equal(posts.length,0);
  await activate(send);
  await activate(cancel);
  assert.equal(posts.length,0);
  assert.equal(await input.inputValue(),message);
  await shot('cancel');
  // A context change while the sheet is open must invalidate the pending action.
  await activate(send);
  await consent.waitFor();
  await input.fill('new synthetic text');
  await consent.waitFor({state:'hidden'});
  assert.equal(posts.length,0);
  await input.fill(message);
  await activate(get('ai-binding'));
  await source.selectOption('9001');
  await activate(get('ai-binding'));
  // Missing destination must not become local even if a legacy flag is true.
  delete status.modelDestination;
  status.localOnly=true;
  await activate(details);
  await activate(get('ai-refresh-models-btn'));
  await route('ai-model-destination','UNKNOWN');
  await shot('unknown');
  await activate(details);
  await activate(send);
  await consent.waitFor();
  assert.match(await consent.innerText(),/other/);
  assert.equal(posts.length,0);
  await activate(allow);
  await get('ai-turn-1').waitFor();
  assert.equal(posts.length,2);
  assert.deepEqual(posts.at(-1).body.modelConsent,{confirmed:true,environmentId:1,optVersion:7,
    providerId:'ollama',modelName:'Synthetic A',destination:'UNKNOWN',sessionId:'demo1',turnCount:0,
    datasourceId:9001,sinkDatasourceId:22});
  await input.fill('Another synthetic request');
  await activate(send);
  await focus('ai-model-cancel');
  assert.equal(posts.length,2);
  reject=true;
  await page.keyboard.press('Tab');
  await focus('ai-model-allow');
  await page.keyboard.press('Enter');
  await page.waitForFunction(()=>!document.querySelector('[data-testid="ai-send-btn"]').disabled);
  assert.equal(posts.length,3);
  assert.equal(posts.at(-1).body.modelConsent.turnCount,1);
  assert.equal(await input.inputValue(),'Another synthetic request');
  await shot('stale');
  await activate(send);
  await activate(cancel);
  assert.equal(posts.length,3);
  reject=false;
  await activate(details);
  await get('ai-quick-model-select').selectOption('openai-compatible::Synthetic B');
  await route('ai-model-destination','LOOPBACK');
  assert.equal(updates.length,1);
  assert.equal(posts.length,3);
  await shot('local');
  await activate(details);
  await activate(send);
  await get('ai-turn-2').waitFor();
  assert.equal(posts.length,4);
  assert.equal(posts.at(-1).body.modelConsent,undefined);
  assert.equal(await consent.count(),0);
});
