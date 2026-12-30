import assert from 'node:assert/strict';
import {selectionSite} from './selection-site.mjs';
const {setup,before,data,task,queryTask,doris,source,dest,screenshot,writes,errors,browser,stop,port,server}=await selectionSite('r77',{preferredPort:18181});
const original='DELETE FROM qa.events WHERE id=9;\nSELECT 1\n; SELECT 2',replacement='SELECT 77 AS chosen';
const applied=original.replace('SELECT 1',replacement);
const alt={id:3,envCode:'alternate',envName:'Alternate',defaultEnv:false,status:'ACTIVE'};
data['/environments'].push(alt);
const altSql='SELECT 204 AS alternate_only';
async function exercise(locale,width){
 const ctx=await setup(locale,width),page=await ctx.newPage(),test=id=>page.getByTestId(id);
 const editor=page.locator('.bd-editor .cm-content'),run=test('editor-run'),picker=page.locator('select:has(option[value="alternate"])').first();
 const key=(before?'before':'after')+'-'+locale+'-'+width+'-';
 const capture=what=>screenshot(page,key+what);
 const requests=[],previews=[],queries=[],scopes=[];
 const dialogs=[];
 let discard=false;
 page.on('dialog',async d=>{dialogs.push([d.type(),d.message()]);if(discard)await d.accept();else await d.dismiss()});
 await page.route('**/api/v1/**',async route=>{
   const req=route.request(),path=new URL(req.url()).pathname;
   const send=data=>route.fulfill({json:{success:true,data}});
   const scope=req.headers()['x-bdp-environment'],alternate=scope==='alternate';
   if(path.endsWith('/offline-tasks')){
     scopes.push(scope);
     return send([task,{...queryTask,draft:{...queryTask.draft,script:alternate?altSql:original}}]);
   }
   if(path.endsWith('/sources'))return send([source,alternate?{...doris,physicalClusterId:'east',cluster:'qa-east'}:doris]);
   if(path.endsWith('/9/editor-preview')){
     const body=req.postDataJSON();previews.push([scope,body.context.template,body.context.physicalClusterId]);
     return send({script:body.context.template,write:false,limited:false,mysqlCast:false});
   }
   if(path.endsWith('/9/editor-query')){
     const body=req.postDataJSON();queries.push([scope,body.script,body.datasourceId,body.context.physicalClusterId]);
     return send({database:doris.database,statementType:'SELECT',columns:['chosen'],rows:[{chosen:'QA_SANDBOX_ONLY'}],rowCount:1,truncated:false,elapsedMs:3});
   }
   if(path.endsWith('/script-assistant')){
     requests.push(req.postDataJSON());
     return send({script:replacement,summary:'QA',model:'fixture'});
   }
   return route.fallback();
 });
 const text=()=>editor.evaluate(e=>Array.from(e.querySelectorAll('.cm-line'),l=>l.textContent).join('\n'));
 const selected=()=>page.evaluate(()=>window.getSelection()?.toString());
 try{
   await page.goto(dest);
   await page.getByRole('button',{name:/qa_doris #9/}).first().click();
   await editor.focus();
   for(const k of ['Control+Home','ArrowDown','Home','Shift+End'])await page.keyboard.press(k);
   assert.equal(await selected(),'SELECT 1');
   await page.locator('.bd-studio button:has(.lucide-sparkles)').first().click();
   const assistant=page.locator('.sql-assistant');
   await assistant.locator('textarea').fill('test only');
   await assistant.locator('input[type=checkbox]').check();
   await assistant.locator('button.primary').last().click();
   if(!before){
     assert.equal(requests.length,0);
     await assistant.getByTestId('assistant-send').click();
   }
   await assistant.locator('.sa-apply button.primary').click();
   await assistant.waitFor({state:'hidden'});
   if(before)await editor.focus();
   else await page.waitForFunction(()=>document.activeElement?.matches('.bd-editor .cm-content'));
   assert.equal(requests.length,1);assert.equal(requests[0].script,'SELECT 1');
   assert.equal(await text(),applied);
   console.log('range',locale,width,JSON.stringify(await selected()));
   await capture('applied');
   if(before){
     assert.equal(await selected(),applied);
     await run.click();assert.ok(await test('confirm-sql').isDisabled());
     await capture('review');return;
   }
   assert.equal(await selected(),replacement);
   // Typing immediately after Apply used to erase both neighbouring statements.
   await page.keyboard.insertText('SELECT 78');
   assert.equal(await text(),original.replace('SELECT 1','SELECT 78'));
   await page.keyboard.press('Control+z');
   assert.equal(await text(),applied);assert.equal(await selected(),replacement);
   await run.click();await test('expanded-sql').waitFor();
   assert.equal(await test('expanded-sql').innerText(),replacement);
   await capture('review');
   await page.keyboard.press('Escape');await page.getByRole('dialog').waitFor({state:'hidden'});
   await editor.focus();await page.keyboard.press('Control+z');
   assert.equal(await text(),original);assert.equal(await selected(),'SELECT 1');
   await page.keyboard.press('Control+y');
   assert.equal(await text(),applied);assert.equal(await selected(),replacement);
   await run.click();await test('expanded-sql').waitFor();await test('confirm-sql').click();
   const result=test('query-result');
   await result.waitFor();assert.match(await result.innerText(),/QA_SANDBOX_ONLY/);
   await picker.selectOption('alternate');
   assert.equal(dialogs.length,1);assert.equal(dialogs[0][0],'confirm');
   assert.equal(await picker.inputValue(),'sandbox');
   assert.equal(await text(),applied);assert.ok(await result.isVisible());
   await capture('kept');
   await test('return-query').click();await editor.focus();
   assert.equal(await selected(),replacement);
   // A local tab round-trip must preserve dirty SQL and selection, without lending the result to another task.
   if(width<768)await page.locator('.bd-narrow button').first().click();
   await page.getByRole('button',{name:/qa_counts #8/}).first().click();
   assert.equal(await result.count(),0);
   assert.doesNotMatch(await text(),/SELECT 77 AS chosen/);
   await page.locator('.bd-strip button[title]').filter({hasText:'Doris'}).first().click();
   await editor.focus();assert.equal(await text(),applied);assert.equal(await selected(),replacement);
   discard=true;await picker.selectOption('alternate');
   await page.getByRole('button',{name:/qa_doris #9/}).first().click();
   await editor.waitFor();
   assert.equal(await picker.inputValue(),'alternate');
   assert.equal(await text(),altSql);assert.equal(await result.count(),0);
   assert.doesNotMatch(await page.locator('body').innerText(),/QA_SANDBOX_ONLY|SELECT 77 AS chosen/);
   await editor.focus();assert.equal(await selected(),'');
   await capture('alternate');
   await run.click();await test('expanded-sql').waitFor();
   assert.equal(await test('expanded-sql').innerText(),altSql);
   await page.keyboard.press('Escape');
   assert.deepEqual(previews,[['sandbox',replacement,'qa-be'],['sandbox',replacement,'qa-be'],['alternate',altSql,'east']]);
   assert.deepEqual(queries,[['sandbox',replacement,85,'qa-be']]);
   assert.equal(dialogs.length,2);
   await picker.selectOption('sandbox');
   await page.getByRole('button',{name:/qa_doris #9/}).first().click();
   await editor.waitFor();
   assert.equal(await text(),original);
   assert.equal(await result.count(),0);assert.equal(dialogs.length,2);
   assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
   console.log('ok',locale,width,scopes);
 }catch(e){console.log((await page.locator('body').innerText()).slice(-500));await capture('inspect');throw e}
 finally{await ctx.close()}
}
try{
 for(const locale of before?['zh-TW']:['zh-TW','zh-CN','en','ja'])
   for(const width of before?[390,1366]:[375,390,1366])await exercise(locale,width);
 assert.deepEqual(writes,[]);assert.deepEqual(errors,[]);
}finally{await browser.close();await stop();console.log({port,closed:!server.listening,writes,errors})}
