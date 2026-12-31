import assert from 'node:assert/strict';
import {createRequire} from 'node:module';
import {mkdir} from 'node:fs/promises';
const {chromium}=createRequire(import.meta.url)('playwright');
const [phase,port,source,sink]=process.argv.slice(2);
const baseline=phase==='before'||phase==='catalog-before';
const bridge='http://127.0.0.1:'+port;
assert.ok(Number(port)>0 && Number(port)!==18080);
const out='../target/r72/';
await mkdir(out,{recursive:true});
const browser=await chromium.launch({executablePath:process.env.R72_CHROME||'C:/Program Files/Google/Chrome/Application/chrome.exe'});
const site=process.env.AI_TEST_BUILD
  ? await (await import('./ai-isolated.browser.mjs')).startIsolatedUi(process.env.AI_TEST_BUILD,'R72/R76') : null;
const origin=site?.origin??bridge;
console.error('Synthetic loopback bridge',port);
const permissions=['menu:features','tab:features:feature','features:feature:view','tab:features:ai','features:ai:view',
  'datasources:datasource:view','features:feature:draft','button:features:feature:draft','features:feature:confirm','button:features:feature:confirm','features:ai:dialogue','button:features:ai:dialogue'];
const items=[{id:+source,datasourceCode:'kafka_fin_ledger_rt',datasourceType:'KAFKA',candidateDimensions:['user_id']},
  {id:+sink,datasourceCode:'hbase_rt_feature_store',datasourceType:'HBASE_SINK',tableName:'bdp_rt_feature_store'}]
  .map(x=>({...x,status:'ACTIVE',physicalVerified:true}));
try{
for(const [lang,width,height] of [['zh-TW',375,812],['en',1366,768],['ja',320,568],['zh-CN',375,470]]){
 const page=await browser.newPage({viewport:{width,height},hasTouch:width<=375,serviceWorkers:'block'});
 page.setDefaultTimeout(6000);
 const get=id=>page.getByTestId(id),input=get('ai-input'),send=get('ai-send-btn');
 const shot=async name=>{await page.waitForTimeout(350);await page.screenshot({path:out+phase+'-'+lang+'-'+name+'.png'})};
 const messages=[];
 let fail=false,catalog='fail';
 page.on('pageerror',e=>console.error(e.message));
 await page.route('**/*',async route=>{
   const req=route.request(),url=new URL(req.url()),path=url.pathname;
   if(url.origin!==origin)return route.abort();
   if(path==='/features'||/^\/assets\/[\w.-]+\.(css|js)$/.test(path)){
     if(site)return route.continue();
     const file=path==='/features'?'/index.html':path;
     return route.fulfill({path:(baseline?'dist-before':'dist-ai')+file});
   }
   if(req.method()==='POST'){
     if(phase==='catalog-before')return route.abort();
     if(!(path==='/api/v1/ai/sessions'||/^\/api\/v1\/ai\/sessions\/[\w-]+\/turns$/.test(path)))throw Error(path);
     if(path.endsWith('/turns')){
       messages.push(req.postDataJSON());
       assert.equal(messages.at(-1).rulesOnly,true);
       if(fail)return route.fulfill({status:503,json:{code:'LLM_ERROR'}});
     }
     if(site){
       const response=await fetch(bridge+path,{method:'POST',headers:{'Content-Type':'application/json'},
         body:req.postData(),redirect:'error'});
       return route.fulfill({status:response.status,json:await response.json()});
     }
     return route.continue();
   }
   if(path==='/api/v1/datasources'){
     if(catalog==='fail')return route.fulfill({status:400,json:{code:'INVALID_SCHEMA',message:'Synthetic Doris mapping error'}});
     const data=catalog==='empty'?[]:catalog==='multi'?[...items,{...items[0],id:9001,datasourceCode:'other'}]:items;
     return route.fulfill({json:{success:true,data}});
   }
   const data=({'/api/v1/auth/me':{id:1,username:'r72',role:'ADMIN',permissions},'/api/v1/environments':[{id:1,envCode:'default',envName:'QA',status:'ACTIVE'}],
     '/api/v1/datasources':items,'/api/v1/ai/status':{enabled:false,reachable:false,modelAvailable:false}})[path]??[];
   return route.fulfill({json:{success:true,data}});
 });
 await page.addInitScript(l=>localStorage.setItem('bdp.console.locale',l),lang);
 await page.goto(origin+'/features');
 try{
 const open=async()=>{await page.goto(origin+'/features');await get('features-tab-ai').click()};
 await get('features-tab-ai').click();
 const msg='我需要统计最近3天用户出金的最大折U金额';
 await input.fill(msg);
 if(baseline){
   await send.click();
   await get('ai-source-select').waitFor();
   await shot('catalog');
   if(phase==='catalog-before'){await page.close();continue}
   catalog='ready';await open();
 }else{
   await get('ai-catalog-retry').waitFor();
   assert.ok(await send.isDisabled());
   await input.press('Control+Enter');
   assert.equal(await get('ai-binding').count(),0);
   assert.equal(messages.length,0);
   await shot('catalog');
   catalog='ready';await get('ai-catalog-retry').click();
   await get('ai-binding').waitFor();
   assert.equal(await input.inputValue(),msg);
   await input.clear();
 }
 await get('ai-binding').filter({hasText:'#'+source}).waitFor();
 if(lang==='zh-TW')await input.fill('最近3天用戶出金的最大折U金額');
 else await get('ai-example-2').click();
 await shot('entry');
 async function submit(button){
   const next=page.waitForResponse(r=>r.url().endsWith('/turns'));
   await button.click();
   const response=await next;
   assert.equal(response.status(),200);
   return (await response.json()).data;
 }
 const result=await submit(send);
 console.error('R72',phase,lang,result.status,result.providerId,result.assistantReply);
 await get('ai-turn-1').waitFor();
 await shot('result');
 assert.equal(result.status,'READY_FOR_DRAFT');
 assert.equal(result.providerId,'platform-rule');
 assert.equal(messages.length,1);
 const s=result.draft.coreLogicSummary;
 assert.deepEqual([s.metricType,s.dimensions,s.windowSizeSeconds,s.filterBizType,s.fxQualifier],['MAX',['user_id'],259200,'WITHDRAW','usd_rate']);
 await get('usd-scope').waitFor();
 assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1));
 if(phase==='after'){
   const warning=get('ai-fx-warning');
   assert.match(await warning.innerText(),/USDT/);
   if(process.env.R76_REVIEW==='before' && (await warning.boundingBox()).y>=height-60){
     console.error('R76 baseline required explicit review navigation',lang);
     await page.locator('.ai-review-jump').click();
   }
   assert.ok((await warning.boundingBox()).y<height-60);
   if(process.env.R76_REVIEW){
     const {inspectReview}=await import('./ai-review-r76.browser.mjs');
     await inspectReview(page,lang,process.env.R76_REVIEW);
   }
   if(process.env.R197_WINDOW==='1'){
     assert.equal(result.draft.reviewedUtcBucketMs,86400000);
     const example=get('ai-window-example');
     const title=example.locator('summary');
     assert.equal(await title.innerText(),({'zh-TW':'查看時間範例','zh-CN':'查看时间示例',en:'View time example',ja:'時間の例を見る'})[lang]);
     assert.equal(await example.evaluate(el=>el.open),false);
     await title.scrollIntoViewIfNeeded();
     if(width<=375) await title.tap();
     else {await title.focus();await title.press('Enter')}
     await example.locator('dl').waitFor();
     assert.deepEqual(await example.locator('dd').allInnerTexts(),[
       '2026-12-31 12:34:56 UTC','2026-12-29 00:00:00 UTC','2026-12-28 12:34:56 UTC'
     ]);
     assert.match(await example.innerText(),/72/);
     assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1));
     await example.evaluate(el=>el.scrollIntoView({block:'center'}));
     await shot('example');
     await title.press('Space');
     assert.equal(await example.evaluate(el=>el.open),false);
     assert.equal(messages.length,1);
     assert.ok(await warning.isVisible());
   }
   const consent=get('ai-fx-consent').locator('input');
   assert.equal(await consent.isChecked(),false);
   await consent.check();
   assert.ok(await consent.isChecked());
   const back=get('ai-draft-review-panel').locator('button').first();
   await back.click();
   const correction=({'ja':'直近7日間に変更',en:'last 7 days','zh-TW':'改為近7天','zh-CN':'改为近7天'})[lang];
   await input.fill(correction);
   const edited=await submit(send);
   assert.equal(edited.status,'READY_FOR_DRAFT');
   assert.equal(edited.structuredIntent.windowValue,7);
   if(process.env.R197_WINDOW==='1'){
     const example=get('ai-window-example');
     await example.locator('summary').waitFor();
     assert.equal(await example.evaluate(el=>el.open),false);
     await example.locator('summary').click();
     await example.locator('dl').waitFor();
     assert.equal(await example.locator('dd').nth(1).innerText(),'2026-12-25 00:00:00 UTC');
     await example.locator('summary').click();
   }
   await get('usd-scope').filter({hasText:'7'}).waitFor();
   assert.equal(await consent.isChecked(),false);
   await shot('edit');
   await back.click();
   await input.fill(msg);
   fail=true;
   await send.click();
   await get('ai-error-card').waitFor();
   assert.equal(await input.inputValue(),msg);
   assert.equal(messages.length,3);
   await shot('error');
   assert.ok(await send.evaluate(n=>{const r=n.getBoundingClientRect();return n.contains(document.elementFromPoint(r.x+r.width/2,r.y+r.height/2))}),lang+' send hidden');
   catalog='empty';await open();await input.fill(msg);await send.click();
   await get('ai-source-select').waitFor();
   assert.ok(await get('ai-source-select').isDisabled());
   assert.equal(await get('ai-catalog-state').count(),0);
   await shot('empty');
   catalog='multi';fail=false;await open();await input.fill(msg);await send.click();
   await get('ai-source-select').selectOption(source);
   await submit(send);
   await get('usd-scope').waitFor();
   await back.click();
   await get('ai-binding').click();
   assert.notEqual(source,'9001');
   await get('ai-source-select').selectOption('9001');
   assert.equal(await get('usd-scope').count(),0);
   if(process.env.R197_WINDOW==='1')assert.equal(await get('ai-window-example').count(),0);
   assert.ok(await get('ai-confirm-btn').isDisabled());
   assert.equal(messages.length,4);
 }
 }catch(e){console.error((await page.locator('body').innerText()).slice(-550));throw e}
 await page.close();
}
}finally{await browser.close();site?.close()}
