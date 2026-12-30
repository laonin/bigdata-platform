// Two isolated browser windows share only this in-memory fake versioned API.
import assert from 'node:assert/strict';
import {selectionSite} from './selection-site.mjs';
const {setup,before,queryTask,dest,screenshot,writes,errors,browser,stop,port,server}=await selectionSite('r84');
async function verify(width,kind){
 const contexts=await Promise.all([setup('zh-TW',width),setup('zh-TW',width)]);
 const [a,b]=await Promise.all(contexts.map(c=>c.newPage()));
 const old='SELECT 9 AS original',remote='SELECT 10 AS remote_edit',local='SELECT 11 AS keep_local';
 let latest={...queryTask,draft:{...queryTask.draft,script:old,edges:[]}};
 const calls=[];
 const editor=p=>p.locator('.bd-studio .bd-editor .cm-content'),shot=what=>screenshot(b,(before?'before':'after')+'-'+width+'-'+kind+'-'+what);
 const edit=async(p,text)=>{await editor(p).focus();await p.keyboard.press('Control+a');await p.keyboard.insertText(text)};
 const save=async p=>p.getByRole('button',{name:'儲存',exact:true}).click();
 const compare=b.getByRole('dialog',{name:'比較最新草稿'}),publish=b.getByRole('button',{name:'發佈',exact:true});
 try{
   for(const p of [a,b]){
     await p.route('**/api/v1/**',r=>{
       const req=r.request(),url=new URL(req.url()),path=url.pathname;
       const send=data=>r.fulfill({json:{success:true,data}});
       const stale=()=>r.fulfill({status:409,json:{success:false,code:'STALE_REVISION',message:'revision changed'}});
       if(path.endsWith('/offline-tasks')&&req.method()==='GET')return send([latest]);
       if(path.endsWith('/preview'))return send({fires:[]});
       if(path.endsWith('/lineage'))return send({inputs:[],outputs:[],warnings:[]});
       if(path.endsWith('/9')&&req.method()==='PUT'){
         const body=req.postDataJSON();calls.push(['save',body.revision]);
         if(body.revision!==latest.revision)return stale();
         latest={...latest,revision:latest.revision+1,draft:body.draft};
         return send(latest);
       }
       if(path.endsWith('/9/publish')&&req.method()==='POST'){
         const rev=Number(url.searchParams.get('revision'));calls.push(['publish',rev]);
         if(rev!==latest.revision)return stale();
         return r.abort();
       }
       return r.fallback();
     });
     await p.goto(dest);await p.getByRole('button',{name:/qa_doris #9/}).first().click();await editor(p).waitFor();
   }
   if(kind==='publish'){await publish.click();await b.getByTestId('confirm-dialog-confirm').waitFor()}
   else await edit(b,local);
   await edit(a,remote);await Promise.all([a.waitForResponse(r=>r.url().endsWith('/offline-tasks')&&r.request().method()==='GET'),save(a)]);
   assert.equal(latest.revision,10);assert.equal(latest.draft.script,remote);
   if(kind==='publish')await b.getByTestId('confirm-dialog-confirm').click();else await save(b);
   if(before&&kind==='publish'){
     await b.getByTestId('offline-action-error').waitFor();
     assert.equal(await compare.count(),0);assert.ok(await publish.isEnabled());
     console.log('stale publish',width,await b.getByTestId('offline-action-error').innerText());
     await shot('stale');
   }else{
     await compare.waitFor();await compare.getByText('r10',{exact:false}).first().waitFor();
     if(kind==='publish')assert.match(await compare.innerText(),/發佈未完成/);
     await compare.locator('.cm-content').nth(1).waitFor();
     assert.deepEqual(await compare.locator('.cm-content').allTextContents(),[remote,kind==='save'?local:old]);
     await shot('compare');
     if(kind==='save'){
       const dismissed=new Promise(resolve=>b.once('dialog',async d=>{await d.dismiss();resolve(d.type())}));
       await compare.getByRole('button',{name:'載入最新版'}).click();
       assert.equal(await dismissed,'confirm');assert.equal(await editor(b).innerText(),local);
     }
     await compare.getByRole('button',{name:'保留本頁'}).click();
     assert.equal(await editor(b).innerText(),kind==='save'?local:old);
     assert.ok(await publish.isDisabled());
     await b.getByRole('button',{name:'比較最新草稿'}).click();
     await compare.locator('button.primary').click();
     if(width<768)await b.locator('.bd-narrow button').nth(1).click();
     await editor(b).waitFor();assert.equal(await editor(b).innerText(),kind==='save'?local:old);
     await shot('copy');
   }
   assert.equal(latest.revision,10);assert.equal(latest.draft.script,remote);
   assert.deepEqual(calls,[['save',9],[kind,9]]);
   console.log(width,kind,calls);
 }catch(e){console.log((await b.locator('body').innerText()).slice(-500));await shot('inspect');throw e}
 finally{for(const c of contexts)await c.close()}
}
try{for(const width of [375,1366])for(const kind of ['publish','save'])await verify(width,kind);
assert.deepEqual(writes,[]);assert.deepEqual(errors,[])}
finally{await browser.close();await stop();console.log({port,closed:!server.listening,writes,errors})}
