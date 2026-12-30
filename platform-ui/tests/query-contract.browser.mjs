// Real production UI, bounded synthetic responses. No connection to external APIs.
import assert from 'node:assert/strict';
import {selectionSite} from './selection-site.mjs';
const {setup,before,queryTask,source,doris,task,dest,screenshot,writes,errors,browser,stop,port,server}=await selectionSite('r81');
const sql='SELECT * FROM bdp_demo.qa_synthetic';
async function check(locale,width){
 const ctx=await setup(locale,width),p=await ctx.newPage(),test=id=>p.getByTestId(id);
 const shot=name=>screenshot(p,(before?'before':'after')+'-'+locale+'-'+width+'-'+name);
 let n=0,queries=0,physical=doris.physicalClusterId;
 const result=test('query-result'),grid=result.locator('.bd-query-grid'),head=result.locator('.bd-query-head');
 const max=p.locator('.bd-console button.ml-auto');
 const editor=p.locator('.bd-editor .cm-content');
 await p.route('**/api/v1/**',route=>{
   const req=route.request(),path=new URL(req.url()).pathname;
   const send=data=>route.fulfill({json:{success:true,data}});
   if(path.endsWith('/sources'))return send([source,{...doris,physicalClusterId:physical}]);
   if(path.endsWith('/offline-tasks'))return send([task,{...queryTask,draft:{...queryTask.draft,script:sql}}]);
   if(path.endsWith('/9/editor-preview'))return send({script:sql,write:false,limited:false,mysqlCast:false});
   if(path.endsWith('/9/editor-query')){
     queries++;assert.equal(req.postDataJSON().script,sql);
     if(n==='error')return route.fulfill({status:503,json:{success:false,code:'NOT_READY'}});
     const wide=n==='wide';
     const columns=wide?['id','nullable','literal_null','very_long_column_'.repeat(5),'payload',...Array.from({length:18},(_,i)=>'field_'+i)]:['id','label'];
     const rows=Array.from({length:wide?2:Math.min(n,200)},(_,i)=>Object.fromEntries(columns.map((k,j)=>
       [k,wide?[String(i),null,'NULL','本期金額',i?'x'.repeat(8192)+'...[truncated]':'y'.repeat(3000)][j]??(j===1?null:'x'):j?'item-'+i:String(i)])));
     return send({database:doris.database,statementType:'SELECT',columns,rows,rowCount:rows.length,truncated:n>200,elapsedMs:12});
   }
   return route.fallback();
 });
 try{
   await p.goto(dest);await p.getByRole('button',{name:/qa_doris #9/}).first().click();
   let count=0;
   for(n of (before?[200,201,'wide']:[0,1,199,200,201,1000,'wide','error'])){
     await test('editor-run').click();await test('expanded-sql').waitFor();
     await test('confirm-sql').click();count++;
     if(n==='error'){
       await p.getByRole('dialog').getByRole('alert').first().waitFor();
       assert.equal(await result.count(),0);await shot('error');await p.keyboard.press('Escape');continue;
     }
     await test('editor-review').waitFor({state:'hidden'});await result.waitFor();
     await grid.locator('tbody tr').evaluateAll((rows,len)=>{if(rows.length!==len)throw Error('count')},n==='wide'?2:Math.min(n,200));
     await p.waitForTimeout(110);
     const title=await head.innerText();
     if(n===200||n===201||n==='wide')console.log(locale,width,n,title.replaceAll('\n',' '));
     if([0,200,201,'wide'].includes(n))await shot(String(n));
     if(!before){
       assert.equal(await test('row-limit').count(),Number(n>200));
       assert.equal(await test('row-exact').count(),Number(n===200));
       assert.equal(await test('cell-marker').count(),Number(n==='wide'));
       assert.equal(await result.locator('.bd-query-empty').count(),Number(n===0));
       assert.equal(await p.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),true);
     }
     if(n==='wide'){
       assert.equal(await grid.locator('tbody tr').first().locator('td').nth(1).innerText().then(t=>t.trim()),'NULL');
       if(!before){
         assert.equal(await grid.locator('i').count(),2);
         const long=grid.locator('.bd-cell').last();
         await long.locator('summary').focus();await p.keyboard.press('Enter');
         assert.equal(await long.locator('span').textContent(),'x'.repeat(8192)+'...[truncated]');
         await p.keyboard.press('Enter');
         assert.ok(await grid.evaluate(e=>e.scrollWidth<10000));
         if(width>768){
           assert.ok(await grid.evaluate(e=>e.scrollWidth>e.clientWidth && e.querySelector('th').clientWidth>=90));
           await grid.evaluate(e=>e.scrollLeft=e.scrollWidth);assert.ok(await grid.evaluate(e=>e.scrollLeft>0));
           await grid.evaluate(e=>e.scrollLeft=0);
         }
       }
       console.log('grid',await grid.evaluate(e=>[e.clientWidth,e.scrollWidth,e.clientHeight,e.scrollHeight,document.documentElement.scrollWidth]));
     }
     if(n===201||n==='wide'){
       const initial=await grid.evaluate(e=>e.clientHeight);
       await max.click();await p.locator('.bd-studio[data-max=true]').waitFor();
       const enlarged=await grid.evaluate(e=>e.clientHeight);
       console.log('height',initial,enlarged);
       if(!before && n===201)assert.ok(enlarged>initial);
       await shot(n+'-max');await max.click();await p.locator('.bd-studio[data-max=false]').waitFor();
       assert.equal(await grid.evaluate(e=>e.clientHeight),initial);
     }
     if(n===1){
       const refresh=p.locator('[data-testid=offline-page] > header button').last();
       physical='other-cluster';
       await refresh.click();await result.waitFor({state:'hidden'});
       physical=doris.physicalClusterId;
       await refresh.click();
       await p.waitForFunction(()=>document.querySelector('[data-testid=offline-page] > header button:last-child')?.disabled===false);
       assert.equal(await result.count(),0);
     }
     if(n===1000){
       if(width<768)await p.locator('.bd-narrow button').first().click();
       await p.getByRole('button',{name:/qa_counts #8/}).first().click();assert.equal(await result.count(),0);
       await p.locator('.bd-strip button[title]').filter({hasText:'Doris'}).first().click();assert.equal(await result.count(),0);
     }
   }
   assert.equal(queries,count);assert.equal(await editor.innerText(),sql);
 }catch(e){console.log((await p.locator('body').innerText()).slice(-360));await shot('inspect');throw e}
 finally{await ctx.close()}
}
try{for(const locale of before?['zh-TW']:['zh-TW','zh-CN','en','ja'])for(const width of [375,1366])await check(locale,width);
assert.deepEqual(writes,[]);assert.deepEqual(errors,[])}
finally{await browser.close();await stop();console.log({port,closed:!server.listening,writes,errors})}
