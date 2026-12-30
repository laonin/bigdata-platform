// Local static dist only. All mutations are intercepted or rejected by selectionSite.
import assert from 'node:assert/strict';
import {selectionSite} from './selection-site.mjs';
const {setup,before,task,dest,screenshot,writes,errors,browser,stop,port,server}=await selectionSite('r90');
const saved='INSERT INTO qa_rollup (id) VALUES (17)';
const unsaved='UPDATE qa_rollup SET n=2 WHERE id=21';
const picked='DELETE FROM qa_rollup WHERE id=19';
const retry='SELECT 42;\n'+picked;
const label={'zh-TW':'執行已存全稿','zh-CN':'执行已存全稿',en:'Run saved script',ja:'保存済み全文を実行'};
async function check(locale,width){
 const ctx=await setup(locale,width),p=await ctx.newPage();
 const shot=id=>screenshot(p,(before?'before':'after')+'-'+locale+'-'+width+'-'+id);
 const editor=p.locator('.bd-editor .cm-content'),run=p.getByTestId('editor-run'),review=p.getByTestId('editor-review');
 const whole=p.locator('.bd-actions button').filter({hasText:label[locale]}).first();
 const dialog=p.getByRole('dialog'),submit=p.getByTestId('confirm-sql');
 const keys=async(...keys)=>{for(const key of keys)await p.keyboard.press(key)};
 const edit=async sql=>{await editor.focus();await keys('Control+a');await p.keyboard.insertText(sql);await keys('Control+End')};
 const cancel=async()=>{await keys('Escape');await dialog.waitFor({state:'hidden'})};
 const sent=[],previews=[];
 await p.route('**/api/v1/**',r=>{
   const req=r.request(),path=new URL(req.url()).pathname;
   if(path.endsWith('/offline-tasks')&&req.method()==='GET')return r.fulfill({json:{success:true,data:[{...task,draft:{...task.draft,script:saved}}]}});
   if(req.method()==='POST'&&path.endsWith('/8/editor-preview')){
     const template=req.postDataJSON().context.template;
     previews.push(template);
     if(template===retry)return r.fulfill({status:400,json:{success:false,code:'INVALID_EDITOR_SQL',message:'synthetic rejection'}});
     return r.fulfill({json:{success:true,data:{script:template,write:false,limited:false,mysqlCast:false}}});
   }
   if(req.method()==='POST' && /\/8\/(editor-runs|testrun)$/.test(path)){
     sent.push({url:new URL(req.url()),body:req.postData()?req.postDataJSON():null});
     return r.fulfill({status:400,json:{success:false,code:'INVALID_EDITOR_SQL',message:'synthetic rejection'}});
   }
   return r.fallback();
 });
 try{
   await p.goto(dest);await p.getByRole('button',{name:/qa_counts #8/}).first().click();
   await run.waitFor();await whole.waitFor();
   await whole.click();await dialog.waitFor();await shot('saved');
   assert.ok((await dialog.innerText()).includes(saved));
   console.log(locale,width,'saved checkboxes',await dialog.getByRole('checkbox').count());
   if(!before){
     assert.match(await p.getByTestId('saved-scope').innerText(),/r9/);
     assert.match(await dialog.innerText(),/MYSQL_SQL.*#640064.*lab64/);
     assert.ok(await p.getByTestId('confirm-dialog-confirm').isDisabled());
     assert.ok(await p.getByTestId('confirm-dialog-cancel').evaluate(el=>el===document.activeElement));
     await dialog.getByRole('checkbox').check();
     assert.ok(await p.getByTestId('confirm-dialog-confirm').isEnabled());
   }
   await cancel();
   await editor.focus();await keys('Control+a');await whole.click();
   await dialog.getByRole('checkbox').waitFor();await shot('ignore');
   if(!before)assert.ok(await p.getByTestId('confirm-dialog-confirm').isDisabled());
   await cancel();
   if(!before){
     await editor.focus();await keys('Control+End');await whole.click();
     await dialog.getByRole('checkbox').check();await p.getByTestId('confirm-dialog-confirm').click();
     await p.getByTestId('offline-action-error').waitFor();
     assert.equal(sent.length,1);
     const trial=sent.shift();
     assert.match(trial.url.pathname,/\/8\/testrun$/);
     assert.equal(trial.url.searchParams.get('revision'),'9');assert.ok(trial.url.searchParams.get('requestId'));
     assert.equal(trial.body,null);
     assert.equal(await editor.innerText(),saved);
   }
   await edit(unsaved);assert.ok(await whole.isDisabled());
   await shot('toolbar');await run.click();await review.waitFor();await shot('full');
   assert.equal(await p.getByTestId('expanded-sql').textContent(),unsaved);
   if(!before){
     const scope=await p.getByTestId('editor-scope').innerText();
     assert.match(scope,/編輯器全文|编辑器全文|Entire editor|エディター全文/);
     assert.match(scope,/未儲存|未保存|Unsaved/);assert.match(scope,/r9/);
     assert.match(scope,/#640064.*lab64/);
     assert.equal(await p.evaluate(()=>document.documentElement.scrollWidth>innerWidth),false);
   }
   assert.ok(await submit.isDisabled());await cancel();
   await edit(retry);
   if(!before){
     await run.click();await review.getByRole('alert').waitFor();await shot('mixed');
     assert.ok(await submit.isDisabled());assert.equal(await review.locator('code').count(),0);
     assert.deepEqual(previews,[retry]);await cancel();assert.equal(await editor.innerText(),retry);
   }
   await editor.focus();await keys('Control+End','Home','Shift+End');await run.click();await review.waitFor();await shot('part');
   assert.equal(await p.getByTestId('expanded-sql').textContent(),picked);
   assert.ok(await submit.isDisabled());await cancel();
   assert.equal(sent.length,0);
   if(!before){
     await run.click();
     assert.match(await p.getByTestId('editor-scope').innerText(),/L2\b/);
     assert.ok(await submit.isDisabled());
     await review.getByRole('checkbox').check();await submit.click();
     await review.getByRole('alert').waitFor();await shot('rejected');
     assert.ok(await submit.isDisabled());await cancel();
     assert.equal(await editor.innerText(),retry);assert.ok(await whole.isDisabled());
     await edit(unsaved);await run.click();await review.getByRole('checkbox').check();await submit.click();
     await review.getByRole('alert').waitFor();await cancel();
     assert.equal(await editor.innerText(),unsaved);
     assert.equal(sent.length,2);
     assert.deepEqual(sent.map(x=>x.body.script),[picked,unsaved]);
     for(const {url,body} of sent){
       assert.match(url.pathname,/\/8\/editor-runs$/);
       assert.equal(body.revision,9);assert.equal(body.datasourceId,640064);assert.ok(body.confirmWrite);
     }
     assert.notEqual(sent[0].body.requestId,sent[1].body.requestId);
     await edit('SELECT 31');await run.click();await review.waitFor();
     assert.equal(await review.getByRole('checkbox').count(),0);await cancel();
     const literal="SELECT 'a;b' AS example;";
     await edit(literal);await run.click();await p.getByTestId('expanded-sql').waitFor();
     assert.ok(await submit.isEnabled());assert.deepEqual(previews,[retry,literal]);await cancel();
     assert.equal(sent.length,2);
   }
 }catch(e){await shot('inspect');console.log((await p.locator('body').innerText()).slice(-500));throw e}
 finally{await ctx.close()}
}
try{
 for(const locale of before?['zh-TW']:['zh-TW','zh-CN','en','ja'])for(const width of [375,1366])await check(locale,width);
 assert.deepEqual(writes,[]);assert.deepEqual(errors,[]);
}finally{await browser.close();await stop();console.log({port,closed:!server.listening,writes,errors})}
