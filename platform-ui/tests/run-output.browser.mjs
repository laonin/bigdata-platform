// Isolated static dist. Only synthetic read-only previews are accepted here.
import assert from 'node:assert/strict';
import {selectionSite} from './selection-site.mjs';
const {setup,before,queryTask,doris,dest,screenshot,writes,errors,browser,stop,port,server,actor,permissions}=
 await selectionSite('r105',{preferredPort:18181,touch:true,timezoneId:'UTC'});
const sql='SELECT id FROM bdp_demo.synthetic';
const now=Date.parse('2026-12-30T16:10:00Z');
const runs=['affectedRows=0',null,'affectedRows=12','SQL_EXECUTION_FAILED'].map((reason,i)=>({
 id:401+i,taskId:9,versionNo:1,attemptNo:i===0?2:1,slot:'CRON',state:i===3?'FAILED':'SUCCESS',reason,
 bizTime:now-i*3600000,createdAt:now+100,updatedAt:now+1100,attemptStartedAt:now+200,attemptFinishedAt:now+1100
}));
async function check(locale,width,restricted=false){
 const ctx=await setup(locale,width),p=await ctx.newPage(),test=id=>p.getByTestId(id);
 const shot=name=>screenshot(p,[before?'before':'after',locale,width,name].join('-'));
 const hit=el=>width===375?el.tap():el.press('Enter');
 const header=p.locator('[data-testid=offline-page] > header'),dialog=p.getByRole('dialog');
 const row=id=>p.locator('.bd-runs tbody tr').filter({hasText:'#'+id});
 const open=async id=>{await hit(row(id).getByRole('button',{name:'#'+id,exact:true}));await dialog.waitFor()};
 const esc=async()=>{await p.keyboard.press('Escape');await dialog.waitFor({state:'hidden'})};
 let kind,queries=0,previews=0,logs=0;
 await p.route('**/api/v1/**',r=>{
   const req=r.request(),path=new URL(req.url()).pathname;
   const send=data=>r.fulfill({json:{success:true,data}});
   if(req.method()==='GET'){
     if(path.endsWith('/auth/me')&&restricted)return send({...actor,permissions:permissions.filter(x=>!x.endsWith(':log')&&!x.includes('explorer'))});
     if(path.endsWith('/offline-tasks'))return send([{...queryTask,publishedNo:1,state:'ACTIVE',draft:{...queryTask.draft,script:sql,edges:[]}}]);
     if(path.endsWith('/instances'))return send(runs);
     if(path.endsWith('/logs')){logs++;return send([])}
     if(path.endsWith('/versions'))return send([{versionNo:1,snapshot:{...queryTask.draft,script:sql}}]);
   }
   if(!restricted&&req.method()==='POST'){
     if(path.endsWith('/9/editor-preview')){previews++;return send({script:sql,limited:false,mysqlCast:false,write:false})}
     if(path.endsWith('/9/editor-query')){
       assert.equal(req.postDataJSON().script,sql);queries++;
       const columns=kind==='none'?[]:['id'];
       const rows=Array.from({length:kind==='part'?200:0},(_,i)=>({id:String(i)}));
       return send({statementType:'SELECT',database:doris.database,columns,rows,rowCount:rows.length,
         truncated:kind==='part',elapsedMs:5});
     }
   }
   return r.fallback();
 });
 try{
   await p.goto(dest);
   await header.getByRole('checkbox').uncheck();
   const tabs=header.locator('button[aria-pressed]');
   await hit(tabs.last());await hit(p.locator('.ops-views button').nth(2));
   await row(401).waitFor();
   await row(401).locator('td').last().scrollIntoViewIfNeeded();
   if(!restricted)await shot('list');
   if(!before){
     for(const [id,signal] of [[401,'zero'],[402,'absent'],[403,'positive']]){
       assert.equal(await row(id).locator('[data-affected]').getAttribute('data-affected'),signal);
       assert.match(await row(id).innerText(),/SUCCESS/);
     }
     assert.equal(await row(404).locator('[data-affected]').count(),0);
     assert.match(await row(404).innerText(),/SQL_EXECUTION_FAILED/);
   }
   for(const id of restricted?[401]:[401,402,403]){
     await open(id);await test('run-clock').waitFor();
     if(!before){
       const output=dialog.locator('[data-affected]');
       assert.equal(await output.getAttribute('data-affected'),({401:'zero',402:'absent',403:'positive'})[id]);
       await output.scrollIntoViewIfNeeded();
       assert.ok(await p.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
       assert.ok(await output.locator('p').count()>0);
     }
     await shot(restricted?'restricted':'run'+id);
     if(id===401&&!restricted){
       const select=dialog.getByRole('combobox');
       await select.selectOption('1');assert.equal(await dialog.locator('[data-affected]').count(),0);
       await select.selectOption('0');
       if(!before)await dialog.locator('[data-affected="zero"]').waitFor();
     }
     await esc();
   }
   await hit(tabs.first());await hit(p.getByRole('button',{name:/qa_doris #9/}).first());
   await test('editor-run').waitFor();
   if(restricted){
     assert.equal(logs,0);
     const history=p.locator('.bd-console-tabs button').filter({hasText:'(4)'}).first();
     if(await history.getAttribute('aria-expanded')!=='true')await hit(history);
     await p.locator('.bd-run-head select').selectOption('401');
     if(!before){
       const summary=p.locator('.bd-results [data-affected=zero]');
       await summary.waitFor();await summary.scrollIntoViewIfNeeded();await shot('history');
     }
     assert.equal(logs,0);return;
   }
   for(kind of ['none','empty','part']){
     await hit(test('editor-run'));await test('expanded-sql').waitFor();
     if(width===1366){
       // Wait for the drawer's initial focus before navigating with the keyboard.
       await dialog.locator('header button:focus').waitFor();
       const confirm=test('confirm-sql');
       for(let i=0;i<12&&!await confirm.evaluate(b=>b===document.activeElement);i++)await p.keyboard.press('Tab');
       assert.ok(await confirm.evaluate(b=>b===document.activeElement && !b.disabled));
       await p.keyboard.press('Enter');
     }else await hit(test('confirm-sql'));
     await dialog.waitFor({state:'hidden'});
     const result=test('query-result');
     await result.waitFor();await result.locator('.bd-query-head').scrollIntoViewIfNeeded();
     if(before&&kind==='none')assert.equal(await result.locator('.bd-query-empty').count(),1);
     if(!before){
       assert.equal(await result.locator('.bd-query-empty').count(),Number(kind==='empty'));
       assert.equal(await test('no-row-count').count(),Number(kind==='none'));
       assert.equal(await test('row-limit').count(),Number(kind==='part'));
       assert.equal(await result.locator('tbody tr').count(),kind==='part'?200:0);
       const tab=p.locator('.bd-console-tabs button').first();
       if(kind==='part')assert.match(await tab.innerText(),/200\+/);
       if(kind==='empty')assert.match(await tab.innerText(),/\(0\)/);
       if(kind==='none'){
         assert.match(await tab.innerText(),/\(—\)/);
         assert.equal(await result.getByRole('table').count(),0);
         assert.doesNotMatch(await result.innerText(),/\b0\b/);
       }
       assert.ok(await p.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
     }
     await shot(kind);
   }
   await hit(tabs.last());await open(401);
   if(!before)await dialog.locator('[data-affected=zero]').waitFor();
   assert.equal(await dialog.locator('[data-testid=row-limit]').count(),0);
   await esc();
   assert.equal(queries,3);assert.equal(previews,3);
   console.log(locale,width,{queries,previews,logs});
 }catch(e){console.log((await p.locator('body').innerText()).slice(-460));await shot('inspect');throw e}
 finally{await ctx.close()}
}
try{
 for(const locale of before||process.argv.includes('--quick')?['zh-TW']:['zh-TW','zh-CN','en','ja'])for(const width of [375,1366])await check(locale,width);
 for(const width of [375,1366])await check('zh-TW',width,true);
 assert.deepEqual(writes,[]);assert.deepEqual(errors,[]);
}finally{await browser.close();await stop();console.log({port,closed:!server.listening,writes,errors})}
