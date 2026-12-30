// Real isolated UI. Intercept every assistant POST; no model, database, save or run.
import assert from 'node:assert/strict';
import {selectionSite} from './selection-site.mjs';
const {setup,before,task,queryTask,dest,screenshot,writes,errors,browser,stop,port,server}=
 await selectionSite('r109',{preferredPort:18181,touch:true,timezoneId:'UTC'});
const editorText='SELECT 10 AS first_only;\nSELECT 11 AS middle_only;\nSELECT 12 AS last_only';
const first='SELECT 21 AS candidate_a',second='SELECT 22 AS candidate_b';
async function exercise(locale,width){
 const ctx=await setup(locale,width),p=await ctx.newPage(),test=id=>p.getByTestId(id);
 const shot=id=>screenshot(p,[before?'before':'after',locale,width,id].join('-'));
 const hit=el=>width===375?el.tap():el.press('Enter');
 const editor=p.locator('.bd-editor .cm-content'),assistant=p.locator('.sql-assistant');
 const open=p.locator('.bd-studio button:has(.lucide-sparkles)').first(),input=assistant.locator('textarea');
 const attach=assistant.locator('input[type=checkbox]'),review=test('assistant-review');
 const proposal=assistant.locator('.sa-preview pre').first();
 const prepare=before?assistant.locator('.sa-compose button:has(.lucide-send)'):test('assistant-prepare');
 const sent=[];
 await p.route('**/api/v1/**',r=>{
   const req=r.request(),path=new URL(req.url()).pathname;
   const send=data=>r.fulfill({json:{success:true,data}});
   if(path.endsWith('/offline-tasks')&&req.method()==='GET')return send([task,{...queryTask,draft:{...queryTask.draft,script:'SELECT 9'}}]);
   if(path.endsWith('/offline-tasks/script-assistant')&&req.method()==='POST'){
     sent.push(req.postDataJSON());return send({script:sent.length===1?first:second,model:'fixture',summary:'mock only'});
   }
   return r.fallback();
 });
 const select=async line=>{
   await editor.focus();await p.keyboard.press('Control+Home');
   for(let i=1;i<line;i++)await p.keyboard.press('ArrowDown');
   await p.keyboard.press('Home');await p.keyboard.press('Shift+End');
   assert.equal(await p.evaluate(()=>window.getSelection().toString()),editorText.split('\n')[line-1]);
 };
 const intact=async()=>assert.equal(await editor.evaluate(e=>Array.from(e.querySelectorAll('.cm-line'),l=>l.textContent).join('\n')),editorText);
 const begin=async()=>{await hit(open);await input.waitFor();await p.waitForFunction(()=>document.activeElement?.tagName==='TEXTAREA')};
 const close=async()=>{await p.keyboard.press('Escape');await assistant.waitFor({state:'hidden'})};
 const check=async(prompt,script,kind)=>{
   const n=sent.length;await hit(prepare);await review.waitFor();
   assert.equal(sent.length,n);assert.equal(await review.getAttribute('data-context'),kind);
   assert.equal(await test('assistant-prompt').textContent(),prompt);
   if(script)assert.equal(await test('assistant-sql').textContent(),script);
   else assert.equal(await test('assistant-sql').count(),0);
   assert.match(await review.innerText(),/Ollama/);
   assert.ok(await review.evaluate(e=>e.scrollWidth<=e.clientWidth+1));
   assert.ok(await test('assistant-back').evaluate(e=>e===document.activeElement));
 };
 const confirm=async(prompt,script)=>{
   const n=sent.length;
   if(width===375)await hit(test('assistant-send'));
   else{
     await p.keyboard.press('Tab');
     assert.ok(await test('assistant-send').evaluate(e=>e===document.activeElement));
     await p.keyboard.press('Enter');
   }
   await proposal.waitFor();await p.waitForFunction(()=>document.activeElement?.matches('.sa-ready'));
   assert.equal(sent.length,n+1);
   assert.deepEqual(sent.at(-1),{taskId:9,datasourceId:85,engine:'DORIS_SQL',prompt,script});
 };
 try{
   await p.goto(dest);await hit(p.getByRole('button',{name:/qa_doris #9/}).first());
   await editor.focus();await p.keyboard.press('Control+a');await p.keyboard.insertText(editorText);
   await select(2);await begin();await input.fill('  QA first  ');await attach.check();await shot('compose');
   assert.equal(sent.length,0);
   if(before){
     await hit(prepare);await proposal.waitFor();assert.equal(sent.length,1);
     assert.equal(sent[0].script,editorText.split('\n')[1]);assert.equal(await review.count(),0);
     await input.fill('QA next');await input.fill('');await input.fill('QA unrelated');
     await prepare.scrollIntoViewIfNeeded();await shot('refine');
     await hit(prepare);await p.getByText(second,{exact:true}).waitFor();
     assert.equal(sent[1].script,first);await close();await intact();console.log('baseline',width,sent.length);return;
   }
   const middle=editorText.split('\n')[1];
   await check('QA first',middle,'current');
   assert.doesNotMatch(await review.innerText(),/first_only|last_only/);await shot('review');
   await p.keyboard.press('Escape');await input.waitFor();assert.equal(sent.length,0);
   assert.equal(await input.inputValue(),'  QA first  ');
   await check('QA first',middle,'current');await confirm('QA first',middle);
   await input.fill('QA next');await hit(test('assistant-refine'));
   await check('QA next',first,'preview');await shot('refine');
   assert.doesNotMatch(await review.innerText(),/middle_only|QA first|mock only/);
   await hit(test('assistant-back'));assert.equal(sent.length,1);
   await input.fill('');await input.fill('QA unrelated');
   await check('QA unrelated','','promptOnly');await shot('cleared');await hit(test('assistant-back'));
   await input.fill('QA revised');await hit(test('assistant-refine'));
   await check('QA revised',first,'preview');await confirm('QA revised',first);
   await hit(test('assistant-clear'));await input.waitFor();assert.equal(await input.inputValue(),'');
   assert.equal(await proposal.count(),0);assert.equal(await attach.isChecked(),false);
   await input.fill('QA independent');await check('QA independent','','promptOnly');await confirm('QA independent','');
   await close();await intact();
   await select(3);await begin();assert.equal(await attach.isChecked(),false);
   await attach.check();await input.fill('QA last');await check('QA last',editorText.split('\n')[2],'current');
   await shot('another');await hit(test('assistant-back'));await close();
   await editor.focus();await p.keyboard.press('Control+Home');await begin();
   await input.fill('QA full');await attach.check();await check('QA full',editorText,'current');
   await shot('whole');await hit(test('assistant-back'));await close();
   if(width===375)await hit(p.locator('.bd-narrow button').first());
   await hit(p.getByRole('button',{name:/qa_counts #8/}).first());await begin();
   assert.equal(await input.inputValue(),'');assert.equal(await attach.isChecked(),false);
   await input.fill('QA other');await check('QA other','','promptOnly');
   assert.match(await review.innerText(),/#640064/);assert.doesNotMatch(await review.innerText(),/middle_only|#85|QA first/);
   await shot('other');await hit(test('assistant-back'));await close();
   await hit(p.locator('.bd-strip button[title]').filter({hasText:'Doris'}).first());
   await intact();assert.equal(sent.length,3);console.log(locale,width,sent.length);
 }catch(e){console.log((await p.locator('body').innerText()).slice(-520));await shot('inspect');throw e}
 finally{await ctx.close()}
}
try{
 for(const locale of before||process.argv.includes('--quick')?['zh-TW']:['zh-TW','zh-CN','en','ja'])
   for(const width of [375,1366])await exercise(locale,width);
 assert.deepEqual(errors,[]);assert.deepEqual(writes,[]);
}finally{await browser.close();await stop();console.log({port,closed:!server.listening,writes,errors})}
