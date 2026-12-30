// Serve only the isolated build and read-only synthetic fixtures. Never forward API traffic.
import {createServer} from 'node:http';
import {createRequire} from 'node:module';
import {fileURLToPath} from 'node:url';
import {readFileSync,mkdirSync} from 'node:fs';
import assert from 'node:assert/strict';
const {chromium}=createRequire(import.meta.url)(process.env.BDP_PW||'playwright');
const dist=fileURLToPath(new URL('../dist/',import.meta.url));
const shots=fileURLToPath(new URL('../../target/r71-shots/',import.meta.url));
mkdirSync(shots,{recursive:true});
const before=process.argv.includes('--before');
const statement="SELECT user_id,UPPER(TRIM(currency)),MAX(amount) FROM bdp_demo.fin_ledger WHERE event_time >= CAST(DATEDIFF('${yyyy-MM-dd}', '1970-01-01') AS BIGINT)*86400000-28800000-259200000 AND event_time < CAST(DATEDIFF('${yyyy-MM-dd}', '1970-01-01') AS BIGINT)*86400000-28800000 GROUP BY user_id,UPPER(TRIM(currency))";
const script='DELETE FROM qa.events WHERE id=9;\n'+statement+'\n; SELECT 2';
const source={id:640064,name:'QA synthetic',type:'MYSQL_SQL',availability:'MAPPED',database:'lab64',physicalClusterId:'qa'};
const task={id:8,code:'qa_counts',revision:9,publishedNo:0,state:'DRAFT',draft:{name:'每日事件彙總',type:source.type,folderId:0,
  datasourceId:source.id,owner:'synthetic',script,cron:'0 0 * * * ?',zone:'Asia/Taipei',priority:1,params:{},edges:[{upstreamId:77,cycleOffset:0,decision:'MANUAL_PINNED'}],tags:'',description:'',
  timeoutSeconds:60,retrySeconds:60,maxRetries:0,maxParallel:1,idempotent:false,confirmed:true}};
const doris={id:85,name:'QA Doris',database:'bdp_demo',cluster:'qa-doris',physicalClusterId:'qa-be',type:'DORIS_SQL',availability:'MAPPED'};
const queryTask={...task,id:9,code:'qa_doris',draft:{...task.draft,name:'Doris',type:doris.type,datasourceId:doris.id}};
const other={...doris,id:89,name:'QA East',cluster:'qa-east',physicalClusterId:'east'};
const ignored=[{...other,id:90,availability:'UNMAPPED'},{...other,id:91,availability:'UNVERIFIED'},
 {...other,id:92,database:'other'},{...other,id:5,type:'DORIS_SINK'},{...other,id:94,availability:'CONFLICT'}];
const capabilities=['scheduler:task:testrun','scheduler:task:create','scheduler:task:edit','explorer:doris:sql','scheduler:task:publish',
  'features:ai:dialogue','scheduler:lineage:view','scheduler:instance:log'];
const permissions=['menu:scheduler','menu:explorer','tab:explorer:doris','explorer:doris:view','datasources:datasource:view','tab:scheduler:task','scheduler:task:view','tab:scheduler:instance','scheduler:instance:view',
  ...capabilities.flatMap(x=>[x,'button:'+x])];
const actor={id:1,status:'ACTIVE',username:'synthetic',displayName:'Studio QA',role:'DATA_DEVELOPER',permissions};
const data={'/auth/me':actor,'/auth/csrf':{},'/environments':[{id:2,envCode:'sandbox',envName:'Sandbox',defaultEnv:true,status:'ACTIVE'}],
  '/offline-tasks':[task,queryTask],'/offline-tasks/sources':[source,doris],'/offline-tasks/runtime':{enabled:true}};
const writes=[],errors=[];
const server=createServer((req,res)=>{
  const path=new URL(req.url,'http://127.0.0.1').pathname;
  res.setHeader('Cache-Control','no-store');
  if(req.method!=='GET'){writes.push(path);res.writeHead(405);return res.end()}
  if(path.startsWith('/api/v1/')){
    res.setHeader('Content-Type','application/json');
    return res.end(JSON.stringify({success:true,data:data[path.slice(7)]??[]}));
  }
  if(/^\/assets\/[\w.-]+\.(js|css)$/.test(path)){
    res.setHeader('Content-Type',path.endsWith('.css')?'text/css':'text/javascript');
    return res.end(readFileSync(dist+path.slice(1)));
  }
  if(!['/','/offline-tasks','/jobs','/features','/datasources','/login'].includes(path)){res.writeHead(404);return res.end()}
  res.setHeader('Content-Type','text/html; charset=utf-8');return res.end(readFileSync(dist+'index.html'));
});
const serve=port=>new Promise(resolve=>server.listen(port,'127.0.0.1',resolve));
const stop=()=>new Promise(resolve=>{server.close(resolve);server.closeAllConnections()});
await serve(0);
const port=server.address().port;
const origin='http://127.0.0.1:'+port;
const dest=origin+'/offline-tasks';
await stop();await serve(port);
const browser=await chromium.launch({channel:'msedge',headless:true});

async function screenshot(p,key){await p.bringToFront();await p.screenshot({path:shots+key+'.png',animations:'disabled',timeout:15000})}

async function setup(locale,width){
  const ctx=await browser.newContext({viewport:{width,height:width===375?812:width===390?844:768},serviceWorkers:'block'});
  await ctx.route('**/*',route=>new URL(route.request().url()).origin===origin?route.continue():route.abort());
  ctx.setDefaultTimeout(9000);
  ctx.on('page',p=>p.on('pageerror',error=>errors.push(error.message)));
  await ctx.addInitScript(([locale,width])=>{
    if(!localStorage.getItem('bdp.console.locale'))localStorage.setItem('bdp.console.locale',locale);
    localStorage.setItem('bdp-theme',width===375?'dark':'light');
  },[locale,width]);
  return ctx;
}
async function exercise(locale,width,mode='single'){
 const ctx=await setup(locale,width),p=await ctx.newPage(),test=id=>p.getByTestId(id);
 const prefix=(before?'before':'after')+'-'+locale+'-'+width+'-',run=test('editor-run'),editor=p.locator('.bd-editor .cm-content');
 const queries=[],previews=[];
 if(mode==='readonly')await p.route('**/api/v1/auth/me',route=>route.fulfill({json:{success:true,
   data:{...actor,permissions:permissions.filter(x=>!x.endsWith('scheduler:task:create'))}}}));
 const rows=['A','B','C','D'].map((id,i)=>({user_id:'QA-'+id,currency:'JPY',amount:'48.1250',events:String(i+1)}));
 const confirm=test('confirm-sql');
 await p.route('**/api/v1/offline-tasks/**',async route=>{
   const req=route.request(),path=new URL(req.url()).pathname;
   if(path.endsWith('/sources'))return route.fulfill({json:{success:true,data:[source,...ignored,
      ...(mode==='none'?[]:[doris]),...(mode==='multi'?[other]:[])]}});
   if(req.method()==='POST'&&path.endsWith('/editor-preview')){
     const input=req.postDataJSON();previews.push(input);
     assert.equal(input.context.template,statement);
     const date=new Date(input.context.bizTime+28800000).toISOString().slice(0,10);
     if(mode==='failed'&&previews.length===3)return route.fulfill({status:503,json:{success:false,code:'NOT_READY'}});
     const limited=input.engine==='MYSQL_SQL';
     return route.fulfill({json:{success:true,data:{script:statement.replaceAll('${yyyy-MM-dd}',date),
        write:false,otherDatabase:limited?'bdp_demo':null,targetDatabase:'bdp_demo',limited,mysqlCast:limited}}});
   }
   if(req.method()==='POST'&&path.endsWith('/9/editor-query')){
     const input=req.postDataJSON();queries.push(input);
     const date=queries.length===1?'2026-12-30':'2026-12-26';
     assert.equal(input.script,statement.replaceAll('${yyyy-MM-dd}',date));
     assert.equal(input.datasourceId,85);
     const result=queries.length===1?[]:rows;
     return route.fulfill({json:{success:true,data:{database:doris.database,statementType:'SELECT',columns:Object.keys(rows[0]),
       rows:result,rowCount:result.length,truncated:false,elapsedMs:9}}});
   }
   await route.fallback();
 });
 async function selectTask(id){
   const tasks=p.locator('.bd-narrow button').first();
   if(id===9&&width<768)await tasks.click();
   await p.getByRole('button',{name:id===8?/qa_counts #8/:/qa_doris #9/}).first().click();
   await run.waitFor();await editor.focus();
   for(const key of ['Control+Home','ArrowDown','Home','Shift+End'])await p.keyboard.press(key);
   await run.click();await test('expanded-sql').waitFor();
 }
 const overflow=()=>test('query-result').evaluate(el=>{
   const output=el.closest('.bd-output');
   return [output.clientHeight,output.scrollHeight,Math.round(el.querySelector('tbody tr:last-child').getBoundingClientRect().bottom),document.documentElement.scrollWidth];
 });
 try{
   await p.goto(dest);await selectTask(8);assert.ok(await confirm.isDisabled());
   if(before){
     await test('copy-source').click();assert.equal(await p.locator('.bd-source').inputValue(),'');
     assert.equal(await p.locator('select:has(option:text-is("MYSQL_SQL"))').first().inputValue(),'MYSQL_SQL');
     await screenshot(p,prefix+'copy');
     await selectTask(9);
     for(const day of ['30','26']){
       await test('editor-business').fill('2026-12-'+day+'T02:00');
       await test('expand-sql').click();await test('expanded-sql').waitFor();await confirm.click();
       await test('query-result').waitFor();await p.waitForTimeout(260);
       await screenshot(p,prefix+(day==='30'?'empty':'rows'));
       if(day==='30'){
         await test('return-query').click();await editor.waitFor();
         await run.click();await test('expanded-sql').waitFor();
       }
     }
     console.log('baseline',locale,width,await overflow());return;
   }
   if(mode==='readonly'){
     assert.equal(await test('copy-source').count(),0);
     assert.equal(await test('copy-doris').count(),0);
     await screenshot(p,prefix+'no-create');return;
   }
   if(mode==='failed'){
     await p.keyboard.press('Escape');await test('editor-review').waitFor({state:'hidden'});
     await selectTask(9);
     await test('task-day').fill('2026-11-21');
     await test('expand-sql').click();
     await test('editor-review').getByRole('alert').waitFor();
     assert.ok(await confirm.isDisabled());
     assert.equal(await test('task-day').inputValue(),'2026-11-21');
     assert.equal(queries.length,0);
     assert.match(await test('editor-review').getByRole('alert').innerText(),/尚未執行 SQL/);
     await screenshot(p,prefix+'failure');
     await test('expand-sql').click();await test('expanded-sql').waitFor();
     assert.equal(await test('expanded-sql').textContent(),statement.replaceAll('${yyyy-MM-dd}','2026-11-21'));
     assert.ok(await confirm.isEnabled());
     await p.keyboard.press('Escape');await test('editor-review').waitFor({state:'hidden'});
     assert.equal(await editor.innerText(),script);
     assert.equal(queries.length,0);return;
   }
   if(mode==='none'){
     assert.equal(await test('copy-doris').count(),0);
     await test('copy-source').click();assert.equal(await p.locator('.bd-source').inputValue(),'');return;
   }
   if(mode==='multi'){
     const pick=test('doris-choice');await pick.waitFor();
     assert.equal(await pick.locator('option').count(),3);assert.equal(await pick.inputValue(),'');
     assert.ok(await test('copy-doris').isDisabled());
     await pick.focus();await p.keyboard.press('End');await p.keyboard.press('Enter');
     await screenshot(p,prefix+'candidates');
   }else{
     assert.equal(await test('doris-choice').count(),0);
     await test('copy-doris').scrollIntoViewIfNeeded();
     await screenshot(p,prefix+'target');
   }
   await test('copy-doris').click();
   assert.equal(await p.locator('.bd-source').inputValue(),mode==='multi'?'89':'85');
   assert.equal(await p.locator('select:has(option:text-is("MYSQL_SQL"))').first().inputValue(),'DORIS_SQL');
   assert.equal(await p.locator('.bd-badge').filter({hasText:/MANUAL_PINNED/}).count(),0);
   assert.equal(await p.locator('.bd-row').filter({hasText:/#77/}).count(),0);
   await screenshot(p,prefix+(mode==='multi'?'choice':'copy'));
   if(width<768)await p.locator('.bd-narrow button').nth(1).click();
   assert.equal(await editor.innerText(),script);assert.equal(queries.length,0);
   await p.locator('.bd-strip button[title]').filter({hasText:'每日事件彙總'}).first().click();
   assert.equal(await editor.innerText(),script);assert.match(await p.locator('.bd-engine').innerText(),/640064/);
   if(mode!=='single')return;
   await selectTask(9);
   const calendar=test('task-day'),utc=test('editor-business'),change=test('adjust-date');
   for(const day of ['30','26']){
     if(day==='26'){
       const count=previews.length;
       await change.click();await calendar.waitFor();
       await p.waitForFunction(()=>document.activeElement?.dataset.testid==='task-day');
       assert.equal(await calendar.inputValue(),'2026-12-30');
       assert.equal(previews.length,count);assert.equal(queries.length,1);
     }
     if(day==='30')await calendar.fill('2026-12-28');
     await calendar.fill('2026-12-'+day);
     assert.equal(await utc.inputValue(),'2026-12-'+(Number(day)-1)+'T16:00');
     assert.ok(await confirm.isDisabled());
     await test('expand-sql').click();
     await test('expanded-sql').waitFor();
     assert.equal(await test('expanded-sql').textContent(),statement.replaceAll('${yyyy-MM-dd}','2026-12-'+day));
     assert.equal(queries.length,day==='30'?0:1);
     if(day==='26')await screenshot(p,prefix+'calendar');
     await confirm.click();await test('query-result').waitFor();await p.waitForTimeout(260);
     if(day==='30'){
       await change.waitFor();await screenshot(p,prefix+'empty');
       assert.equal(await test('query-result').locator('tbody tr').count(),0);
     }else{
       assert.equal(await test('query-result').locator('tbody tr').count(),4);
       const values=await test('query-result').locator('td span').allTextContents();
       assert.deepEqual(values,rows.flatMap(row=>Object.values(row)));
       const [visible,total,bottom,docWidth]=await overflow();
       assert.equal(visible,total);assert.ok(docWidth<=width);
       assert.ok(bottom<=p.viewportSize().height-(width<768?65:0));
       console.log('fit',locale,width,visible,total,bottom,docWidth);await screenshot(p,prefix+'rows');
       assert.equal(queries.length,2);
       await test('return-query').click();
       await p.waitForFunction(()=>document.activeElement?.classList.contains('cm-content'));
       assert.equal(await editor.innerText(),script);
       await run.click();await test('expanded-sql').waitFor();
       await p.keyboard.press('Escape');await test('editor-review').waitFor({state:'hidden'});
       assert.equal(queries.length,2);
     }
   }
 }catch(e){console.log((await p.locator('body').innerText()).slice(-465));await screenshot(p,'inspect');throw e}
 finally{await ctx.close()}
}
try{
 for(const locale of before?['zh-TW']:['zh-TW','zh-CN','en','ja'])for(const width of [375,1366])await exercise(locale,width);
 if(!before)await exercise('zh-TW',390);
 if(!before)for(const mode of ['multi','none','readonly','failed'])await exercise('zh-TW',375,mode);
 assert.deepEqual(writes,[]);assert.deepEqual(errors,[]);
}finally{await browser.close();await stop();console.log({port,closed:!server.listening,writes,errors});}