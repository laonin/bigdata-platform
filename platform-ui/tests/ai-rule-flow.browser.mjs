import assert from 'node:assert/strict';
import {isolated} from './ai-isolated.browser.mjs';

export const original='我需要统计最近3天用户出金的最大折U金额';
export async function ruleFlow(round,run,configure=()=>({})){
  const [phase,port,source,sink]=process.argv.slice(2);
  assert.ok(Number.isInteger(+port)&&+port>0&&+port!==18080);
  assert.ok([round+'-before',round+'-after'].includes(phase));
  console.error('Synthetic loopback bridge',port);
  const before=phase.endsWith('-before');
  await isolated(round,before?'before':'after',async ui=>{
    const {open,activate,get,send,input}=ui;
    const turns=[],requests=[];
    const fixtures=configure(ui,source,sink);
    // Prove the rule is selected even when a non-loopback adapter is available.
    if(process.env.AI_TEST_BUILD==='r106'){
      fixtures.model=({ok})=>ok({environmentId:1,optVersion:0,enabled:true,reachable:true,modelAvailable:true,
        providerId:'ollama',modelName:'fixture',localOnly:false,modelDestination:'MAY_LEAVE'});
    }
    await open(async({path,req,route,ok})=>{
      if(req.method()==='GET')return ok([]);
      assert.match(path,/^\/ai\/sessions(\/[\w-]+\/turns)?$/);
      requests.push(req.postDataJSON());
      const res=await fetch('http://127.0.0.1:'+port+'/api/v1'+path,{
        method:'POST',headers:{'Content-Type':'application/json'},body:req.postData(),redirect:'error'});
      const json=await res.json();
      if(path.endsWith('/turns'))turns.push(json.data);
      return route.fulfill({status:res.status,json});
    },source,sink,false,fixtures);
    await input.fill(original);
    await activate(send);
    await get('ai-source-select').selectOption(source);
    await activate(send);
    await get('usd-scope').waitFor({timeout:20000});
    assert.equal(turns.length,1);
    if(process.env.AI_TEST_BUILD==='r106'){
      assert.equal(requests.at(-1).modelConsent,undefined);
      assert.equal(requests.at(-1).rulesOnly,false);
      assert.equal(turns[0].providerId,'platform-rule');
    }
    assert.equal(turns[0].status,'READY_FOR_DRAFT');
    assert.equal(turns[0].draft.coreLogicSummary.windowSizeSeconds,259200);
    await run({...ui,turns,requests,before,source,fixtures});
  });
}
