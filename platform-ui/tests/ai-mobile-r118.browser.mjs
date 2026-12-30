import assert from 'node:assert/strict';
import {isolated} from './ai-isolated.browser.mjs';

const phase=process.argv[2]||'after';
assert.ok(['before','after'].includes(phase));
const before=phase==='before';
process.env.AI_TEST_BUILD='dist';
const views=['zh-TW','zh-CN','en','ja'].flatMap(lang=>[[lang,375,812],[lang,1366,768]]);
views.unshift(['ja',320,568]);
await isolated('r118',phase,async({open,page,get,input,activate,lang,send,shot,width})=>{
  const full=page.viewportSize(),mobile=width<=375;
  const small={width,height:width===320?340:360};
  const turn=text=>({turnIndex:1,userMessage:text,status:'NEEDS_CLARIFICATION',assistantReply:'Fixture '+text,
    modelName:'Synthetic',providerId:'fixture',unsupportedConstraints:[],latencyMs:1});
  const sessions=['A','B'].map(id=>({sessionId:id,title:'History '+id,defaultDatasourceId:id==='A'?11:9001,
    defaultSinkDatasourceId:22,turnCount:1,turns:[turn(id)]}));
  const requests=[];
  const posts=()=>requests.filter(x=>x.path.endsWith('/turns'));
  await open(async({path,req,ok})=>{
    if(req.method()==='GET')return ok(path==='/ai/sessions'?sessions:sessions.find(s=>s.sessionId===path.split('/')[3]));
    const body=req.postDataJSON();
    requests.push({body,path});
    if(path==='/ai/sessions'){
      const s={sessionId:'N'+requests.length,title:'New chat',defaultDatasourceId:body.datasourceId,
        defaultSinkDatasourceId:body.sinkDatasourceId,turnCount:0,turns:[]};
      sessions.unshift(s);
      return ok(s);
    }
    return ok({...turn(body.message),turnIndex:body.expectedTurnCount+1});
  },11,22,true,{model:({ok})=>ok({environmentId:1,environmentCode:'test',optVersion:3,enabled:true,
    reachable:true,modelAvailable:true,localOnly:false,providerId:'fixture',modelName:'Synthetic',modelDestination:'MAY_LEAVE'})});
  const binding=get('ai-binding'),source=get('ai-source-select'),history=get('ai-history-btn'),drawer=get('ai-history-drawer');
  const back=get('ai-bindings').locator('button.bd-btn').last(),cancel=get('ai-model-cancel'),allow=get('ai-model-allow');
  const delay=()=>page.waitForTimeout(180);
  const visible=async locator=>locator.evaluate(el=>{
    const r=el.getBoundingClientRect(),x=r.left+r.width/2,y=r.top+r.height/2;
    return {y:Math.round(r.y),end:Math.round(r.bottom),hit:el.contains(document.elementFromPoint(x,y)),
      inside:r.bottom<=visualViewport.height+visualViewport.offsetTop+1&&r.top>=visualViewport.offsetTop-1};
  });
  const restore=async id=>{
    await activate(history);
    await activate(get('ai-history-item-'+id));
    await drawer.waitFor({state:'hidden'});
  };
  const note='  還沒送出\n保留第二行  ';
  await get('ai-chat-thread').getByText('Fixture A').waitFor();
  await input.fill(note);
  await activate(binding);
  await source.selectOption('9001');
  await activate(back);
  assert.equal(await input.inputValue(),note);
  await restore('B');
  assert.equal(await input.inputValue(),'');
  await input.fill('B unsent');
  await restore('A');
  assert.equal(await input.inputValue(),note);
  assert.match(await binding.innerText(),/other/);
  await activate(history);
  await page.keyboard.press('Escape');
  await drawer.waitFor({state:'hidden'});
  assert.equal(await input.inputValue(),note);
  await shot('history');
  if(mobile){
    await input.focus();
    await page.setViewportSize(small);
    await delay();
    await restore('B');
    assert.equal(await input.inputValue(),'B unsent');
    await restore('A');
    assert.equal(await input.inputValue(),note);
    assert.match(await binding.innerText(),/other/);
    await shot('short-history');
    if(!before)for(const control of [history,get('ai-new-chat-btn'),send]){
      assert.ok((await visible(control)).hit,'button covered after switching history: '+control);
    }
    await page.setViewportSize(full);
  }
  await activate(get('ai-new-chat-btn'));
  await get('ai-turn-1').waitFor({state:'hidden'});
  const banner=before?page.locator('.toast-enter'):get('ai-new-chat-status');
  await banner.waitFor();
  await input.fill(note);
  await shot('new');
  const overlap=await banner.evaluate(box=>{
    const a=box.getBoundingClientRect();
    return ['ai-input','ai-send-btn','ai-examples-toggle'].map(id=>{
      const b=document.querySelector('[data-testid="'+id+'"]').getBoundingClientRect();
      return a.left>=b.right||a.right<=b.left?0:Math.max(0,Math.round(Math.min(a.bottom,b.bottom)-Math.max(a.top,b.top)));
    });
  });
  console.error(lang,'overlap',overlap,'send',await visible(send),'binding',await binding.innerText());
  const target=await send.boundingBox();
  const point=[target.x+target.width/2,target.y+target.height/2];
  if(mobile)await page.touchscreen.tap(...point);
  else await page.mouse.click(...point);
  await delay();
  if(before){
    assert.ok(overlap[1]>0);
    assert.equal(await allow.count(),0);
    assert.doesNotMatch(await binding.innerText(),/other/);
  }else{
    assert.deepEqual(overlap,[0,0,0]);
    assert.match(await binding.innerText(),/other/);
    await cancel.waitFor();
    await activate(cancel);
    assert.equal(await input.inputValue(),note);
  }
  assert.equal(requests.length,1);
  assert.equal(requests[0].body.datasourceId,9001);
  if(mobile){
    await input.focus();
    await page.setViewportSize(small);
    await shot('short');
    console.error(lang,'short',await visible(input),await visible(send));
    if(!before){
      assert.ok((await visible(send)).hit);
      assert.ok((await visible(input)).hit);
    }
    await activate(binding);
    await shot('picker');
    console.error(lang,'picker',await visible(source),'stream',await page.locator('.ai-stream').evaluate(n=>n.clientHeight));
    if(!before)assert.ok((await visible(source)).hit);
    await source.selectOption('11');
    await activate(back);
    await delay();
    console.error(lang,'returned',await visible(input),await visible(send));
    await shot('return');
    if(!before){
      assert.ok((await visible(input)).hit);
      assert.ok((await visible(send)).hit);
      assert.equal(await input.evaluate(n=>document.activeElement===n),true);
      await input.press('Control+Enter');
      await cancel.waitFor();
      await shot('consent');
      assert.ok((await visible(cancel)).hit && (await visible(allow)).hit);
      assert.match(await get('ai-model-consent').innerText(),/SQL/);
      await activate(cancel);
      assert.equal(await input.inputValue(),note);
    }
    await page.setViewportSize(full);
  }else{
    await activate(binding);
    await source.selectOption('11');
    await activate(back);
  }
  await input.focus();
  assert.equal(await input.inputValue(),note);
  await input.dispatchEvent('compositionstart',{data:'注'});
  await input.dispatchEvent('keydown',{key:'Enter',code:'Enter',keyCode:13,isComposing:true});
  await input.dispatchEvent('keydown',{key:'Enter',code:'Enter',keyCode:13,isComposing:true,ctrlKey:true});
  assert.equal(await allow.count(),0);
  await input.dispatchEvent('keydown',{key:'Enter',code:'Enter',keyCode:229,isComposing:false,ctrlKey:true});
  await input.dispatchEvent('compositionend',{data:'注'});
  await delay();
  console.error(lang,'IME opened consent',await allow.count(),'posts',posts().length);
  await shot('ime');
  assert.equal(await allow.count(),before?1:0);
  if(before)await activate(cancel);
  else {
    // The last candidate key can arrive after compositionend.
    await input.dispatchEvent('keydown',{key:'Enter',code:'Enter',keyCode:229,ctrlKey:true});
    await input.dispatchEvent('keydown',{key:'Enter',code:'Enter',repeat:true,ctrlKey:true});
    assert.equal(await allow.count(),0);
    assert.equal(await input.inputValue(),note);
  }
  if(mobile){
    await input.focus();
    await page.evaluate(()=>{
      Object.defineProperty(visualViewport,'height',{configurable:true,get:()=>360});
      visualViewport.dispatchEvent(new Event('resize'));
    });
    await delay();
    console.error(lang,'visualViewport',await visible(input),await visible(send));
    if(!before)for(const control of [input,send]){
      const box=await visible(control);
      assert.ok(box.hit&&box.inside,JSON.stringify(box));
    }
    await page.screenshot({path:'../target/r118/'+phase+'-'+lang+'-'+width+'-keyboard.png',clip:{x:0,y:0,width,height:360}});
    await input.press('Control+Enter');
    await cancel.waitFor();
    await delay();
    console.error(lang,'overlay consent',await visible(allow));
    await page.screenshot({path:'../target/r118/'+phase+'-'+lang+'-'+width+'-overlay-consent.png',clip:{x:0,y:0,width,height:360}});
    if(!before){
      assert.ok((await visible(allow)).inside && (await visible(cancel)).inside);
      const scope=page.locator('#model-consent-scope');
      await scope.evaluate(el=>{el.scrollTop=el.scrollHeight});
      assert.ok((await visible(scope.locator('p').last())).hit);
    }
    await page.keyboard.press('Escape');
    assert.equal(await input.inputValue(),note);
    await page.evaluate(()=>{delete visualViewport.height;visualViewport.dispatchEvent(new Event('resize'))});
  }
  await input.fill('最近3天用戶出金的最大折U金額');
  await input.dispatchEvent('compositionstart',{data:'額'});
  await input.dispatchEvent('keydown',{key:'Enter',code:'Enter',keyCode:229,ctrlKey:true,isComposing:false});
  await input.dispatchEvent('compositionend',{data:'額'});
  await delay();
  console.error(lang,'composition rule POST',posts().length);
  if(before){
    assert.equal(posts().length,1);
    await shot('wrong-send');
    return;
  }
  assert.equal(posts().length,0);
  await input.fill(note);
  await input.press('End');
  await input.press('Enter');
  assert.equal(await input.inputValue(),note+'\n');
  assert.equal(posts().length,0);
  await input.press('Control+Enter');
  await allow.waitFor();
  assert.equal(posts().length,0);
  await page.keyboard.press('Escape');
  assert.equal(await input.inputValue(),note+'\n');
  await activate(send);
  await activate(allow);
  await get('ai-chat-thread').getByText('Fixture '+note.trim(),{exact:true}).waitFor();
  assert.equal(posts().length,1);
  assert.equal(posts()[0].body.modelConsent.confirmed,true);
  assert.equal(posts()[0].body.datasourceId,11);
  assert.equal(posts()[0].body.message,note.trim());
  assert.equal(await input.inputValue(),'');
  await shot('sent');
  await restore('B');
  assert.equal(await input.inputValue(),'B unsent');
  await restore('A');
  assert.equal(await input.inputValue(),note);
  assert.match(await binding.innerText(),/other/);
  assert.equal(await page.evaluate(()=>localStorage.getItem('bdp_ai_last_session_id')),null);
},undefined,views);
