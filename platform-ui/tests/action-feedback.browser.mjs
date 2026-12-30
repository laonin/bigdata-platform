import assert from 'node:assert/strict';
import {selectionSite} from './selection-site.mjs';
const {setup,before,task,queryTask,dest,screenshot,writes,errors,browser,stop,port,server}=
 await selectionSite('r99',{preferredPort:18181,touch:true,timezoneId:'UTC'});
const label={'zh-TW':'執行已存全稿','zh-CN':'执行已存全稿',en:'Run saved script',ja:'保存済み全文を実行'};
const status={'zh-TW':'重新讀取狀態','zh-CN':'重新读取状态',en:'Refresh status',ja:'状態を再取得'};
async function check(locale,width,late=false){
 const ctx=await setup(locale,width),p=await ctx.newPage(),hit=el=>width===375?el.tap():el.click();
 const test=name=>p.getByTestId(name),shot=id=>screenshot(p,[before?'before':'after',locale,width,id].join('-'));
 const banner=test('offline-action-error'),dialog=p.getByRole('dialog'),refresh=p.locator('[data-testid=offline-page] > header button').last();
 const whole=p.locator('.bd-actions button').filter({hasText:label[locale]}).first();
 const tabs=p.locator('.bd-strip button[title]');
 const sent=[],sql='SELECT 9';
 let readFail=false,reads=0,queries=0;
 const release=Promise.withResolvers();
 await p.route('**/api/v1/**',async r=>{
   const req=r.request(),url=new URL(req.url()),path=url.pathname;
   const send=data=>r.fulfill({json:{success:true,data}});
   const fail=(code,status=503)=>r.fulfill({status,json:{success:false,code,message:'synthetic rejection'}});
   if(req.method()==='GET'&&path.endsWith('/offline-tasks')){
     reads++;
     if(readFail)return fail('BAD_TRANSPORT');
     return send([{...task,draft:{...task.draft,script:'SELECT 8'}},{...queryTask,draft:{...queryTask.draft,script:sql}}]);
   }
   if(req.method()==='POST'&&path.endsWith('/8/testrun')){
     sent.push(url.searchParams.get('requestId'));
     if(late)await release.promise;
     return sent.length===1?fail('INVALID_EDITOR_SQL',400):fail('BAD_TRANSPORT');
   }
   if(path.endsWith('/9/editor-preview'))return send({script:sql,write:false,limited:false,mysqlCast:false});
   if(path.endsWith('/9/editor-query')){queries++;return fail('BAD_TRANSPORT')}
   return r.fallback();
 });
 const run=async()=>{await hit(whole);await hit(test('confirm-dialog-confirm'));await dialog.waitFor({state:'hidden'})};
 const noRaw=async()=>assert.doesNotMatch(await p.locator('body').innerText(),/synthetic rejection|BAD_TRANSPORT|INVALID_EDITOR_SQL/);
 const reread=async()=>{
   const count=reads,n=sent.length;
   const btn=before?banner.getByRole('button').first():banner.getByRole('button',{name:status[locale],exact:true});
   await Promise.all([p.waitForResponse(r=>r.url().endsWith('/offline-tasks')),hit(btn)]);
   await p.waitForFunction(()=>!document.querySelector('[data-testid=offline-page] > header button:last-child')?.disabled);
   assert.equal(reads,count+1);assert.equal(sent.length,n);
 };
 try{
   await p.goto(dest);await hit(p.locator('[data-testid=offline-page] > header').getByRole('checkbox'));
   await hit(p.getByRole('button',{name:/qa_counts #8/}).first());
   if(late){
     const reply=p.waitForResponse(r=>r.url().includes('/8/testrun?'));
     await run();
     if(width===375)await hit(p.locator('.bd-narrow button').first());
     await hit(p.getByRole('button',{name:/qa_doris #9/}).first());
     await tabs.filter({hasText:'Doris'}).first().waitFor();
     release.resolve();await reply;
     await p.waitForFunction(()=>!document.querySelector('[data-testid=offline-page] > header button:last-child')?.disabled);
     await noRaw();assert.equal(await banner.count(),0);assert.equal(sent.length,1);
     await shot('late');console.log('late reply isolated',width);return;
   }
   await run();await banner.waitFor();await shot('denied');
   if(before)assert.match(await banner.innerText(),/INVALID_EDITOR_SQL synthetic rejection/);
   else {await noRaw();await banner.getByText(/拒|reject|拒否/i).first().waitFor()}
   if(width===375)await hit(p.locator('.bd-narrow button').first());
   await hit(p.getByRole('button',{name:/qa_doris #9/}).first());
   await tabs.filter({hasText:'Doris'}).first().waitFor();
   if(before){await banner.waitFor();await shot('other');await reread()}
   else await banner.waitFor({state:'hidden'});
   await hit(test('editor-run'));await test('expanded-sql').waitFor();await hit(test('confirm-sql'));
   await dialog.getByRole('alert').first().waitFor();await shot('query');
   assert.ok(await test('confirm-sql').isDisabled());assert.equal(queries,1);await noRaw();
   await p.keyboard.press('Escape');await dialog.waitFor({state:'hidden'});
   readFail=true;await hit(refresh);await banner.waitFor();await shot('read');
   if(!before)await noRaw();
   readFail=false;await reread();await banner.waitFor({state:'hidden'});
   await hit(tabs.filter({hasText:'每日'}).first());
   await run();await banner.waitFor();await noRaw();await shot('unknown');
   assert.equal(sent.length,2);assert.ok(sent[0]&&sent[1]&&sent[0]!==sent[1]);
   await reread();
   await hit(whole);await dialog.getByRole('alert').first().waitFor();
   assert.equal(sent.length,2);await shot('review');await p.keyboard.press('Escape');
   if(!before){
     await hit(tabs.filter({hasText:'Doris'}).first());await banner.waitFor({state:'hidden'});
     assert.equal(await p.locator('.bd-editor .cm-content').innerText(),sql);
   }
   assert.equal(queries,1);assert.equal(sent.length,2);
   console.log(locale,width,{reads,queries,whole:sent.length});
 }catch(e){console.log((await p.locator('body').innerText()).slice(0,560));await shot('inspect');throw e}
 finally{release.resolve();await ctx.close()}
}
// The first status read after an unconfirmed run fails. A later list and log
// read must work without submitting another operation or asserting a match.
async function history(width){
 const ctx=await setup('zh-TW',width),p=await ctx.newPage(),hit=el=>width===375?el.tap():el.click();
 const action=p.getByTestId('offline-action-error'),read=p.getByTestId('offline-refresh-error');
 const shot=name=>screenshot(p,'after-zh-TW-'+width+'-'+name);
 let posts=0,reads=0;
 const attempts=[];
 await p.route('**/api/v1/**',r=>{
   const req=r.request(),u=new URL(req.url()),path=u.pathname;
   const send=data=>r.fulfill({json:{success:true,data}});
   const fail=()=>r.fulfill({status:503,json:{success:false,code:'RAW_CODE',message:'synthetic rejection'}});
   if(path.endsWith('/offline-tasks')&&req.method()==='GET')return send([{...task,draft:{...task.draft,script:'SELECT 8'}}]);
   if(path.endsWith('/8/testrun')&&req.method()==='POST'){posts++;return fail()}
   if(path.endsWith('/instances')&&req.method()==='GET'){
     reads++;
     if(posts===0)return send([]);
     if(reads===2)return fail();
     const now=Date.now();
     return send([{id:99,taskId:8,state:'SUCCESS',attemptNo:2,slot:'TEST',versionNo:0,bizTime:now,createdAt:now,updatedAt:now}]);
   }
   if(path.endsWith('/instances/99/logs')&&req.method()==='GET'){
     attempts.push(u.searchParams.get('attempt'));
     return attempts.length===1?fail():send([]);
   }
   return r.fallback();
 });
 try{
   await p.goto(dest);await hit(p.locator('[data-testid=offline-page] > header').getByRole('checkbox'));
   await hit(p.getByRole('button',{name:/qa_counts #8/}).first());
   await hit(p.locator('.bd-actions button').filter({hasText:label['zh-TW']}).first());
   await hit(p.getByTestId('confirm-dialog-confirm'));await action.waitFor();
   const refresh=el=>hit(el.getByRole('button',{name:status['zh-TW']}));
   await refresh(action);await read.waitFor();await action.getByText(/尚未確認/).waitFor();
   assert.doesNotMatch(await p.locator('body').innerText(),/synthetic rejection|RAW_CODE/);
   await shot('both');await refresh(read);await read.waitFor({state:'hidden'});
   const tab=p.locator('.bd-console-tabs button').filter({hasText:'(1)'}).first();
   await tab.waitFor();if(await tab.getAttribute('aria-expanded')!=='true')await hit(tab);
   const logs=p.getByRole('button',{name:'重新讀取日誌'});
   await logs.waitFor();await logs.scrollIntoViewIfNeeded();await shot('logs');
   assert.doesNotMatch(await p.locator('body').innerText(),/synthetic rejection|RAW_CODE/);
   await hit(logs);await p.locator('.bd-results summary').filter({hasText:'0 / 0'}).first().waitFor();
   await action.getByText(/尚未確認/).waitFor();assert.deepEqual(attempts,['2','2']);assert.equal(posts,1);
   console.log('status and log reads',width,reads,attempts,posts);
 }catch(e){await shot('inspect');throw e}
 finally{await ctx.close()}
}
async function receipt(width){
 const ctx=await setup('zh-TW',width),p=await ctx.newPage(),hit=el=>width===375?el.tap():el.click();
 const alert=p.getByTestId('offline-action-error'),tabs=p.locator('.bd-strip button[title]');
 let posts=0;
 const id='00000000-2222-4444-8888-000000000099';
 await p.route('**/api/v1/**',r=>{
   const req=r.request(),path=new URL(req.url()).pathname;
   if(path.endsWith('/8/publish')&&req.method()==='POST'){
     posts++;
     return r.fulfill({status:403,headers:{'X-Request-Id':id},json:{success:false,code:'WORKER_FORBIDDEN',message:'synthetic rejection'}});
   }
   const send=data=>r.fulfill({json:{success:true,data}});
   if(path.endsWith('/offline-tasks')&&req.method()==='GET')return send([{...task,draft:{...task.draft,script:'SELECT 8',edges:[]}},queryTask]);
   if(path.endsWith('/preview'))return send({fires:[]});
   if(path.endsWith('/lineage'))return send({inputs:[],outputs:[],warnings:[]});
   return r.fallback();
 });
 try{
   await p.goto(dest);await hit(p.getByRole('button',{name:/qa_counts #8/}).first());
   await hit(p.getByRole('button',{name:'發佈',exact:true}));await hit(p.getByTestId('confirm-dialog-confirm'));
   await alert.getByText(id).waitFor();assert.match(await alert.innerText(),/#8 r9/);
   if(width===375)await hit(p.locator('.bd-narrow button').first());
   await hit(p.getByRole('button',{name:/qa_doris #9/}).first());await alert.waitFor({state:'hidden'});
   await hit(tabs.filter({hasText:'每日'}).first());await alert.getByText(id).waitFor();
   assert.doesNotMatch(await alert.innerText(),/synthetic rejection/);assert.equal(posts,1);
   await screenshot(p,'after-zh-TW-'+width+'-receipt');console.log('scoped receipt',width);
 }catch(e){await screenshot(p,'after-zh-TW-'+width+'-inspect');throw e}
 finally{await ctx.close()}
}
try{
 if(!before)for(const width of [375,1366]){await receipt(width);await history(width)}
 if(!process.argv.includes('--history')){
 for(const locale of before?['zh-TW']:['zh-TW','zh-CN','en','ja'])for(const width of [375,1366])await check(locale,width);
 if(!before)for(const width of [375,1366])await check('zh-TW',width,true);
 }
 assert.deepEqual(writes,[]);assert.deepEqual(errors,[]);
}finally{await browser.close();await stop();console.log({port,closed:!server.listening,writes,errors})}
