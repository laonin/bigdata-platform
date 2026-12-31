// Dedicated loopback build, two isolated contexts, versioned in-memory API only.
import assert from 'node:assert/strict';
import {selectionSite} from './selection-site.mjs';

const site=await selectionSite('qa204-c32',{touch:true});
const {setup,before,queryTask,dest,screenshot,writes,errors,browser,stop,port,server}=site;
const script='a = 1', merged='a = 1\nb = 2';
const editor=p=>p.locator('.bd-studio .bd-editor .cm-content');
const save=p=>p.locator('.bd-actions [title="Ctrl+S"]');
const publish=p=>p.locator('.bd-actions button:has(.lucide-upload-cloud), .bd-actions button:has(.lucide-cloud-upload)');
const identify=p=>p.locator('.bd-actions button:has(.lucide-git-branch)');
const confirm=p=>p.getByTestId('confirm-dialog-confirm');
const note=p=>p.getByTestId('lineage-required');
const dialog=p=>p.getByRole('dialog');
async function edit(p,text,alreadyFocused=false){
  if(!alreadyFocused)await editor(p).focus();
  assert.ok(await editor(p).evaluate(el=>el===document.activeElement),'editor needs focus before typing');
  await p.keyboard.press('Control+a'); await p.keyboard.insertText(text);
  await p.locator('.bd-actions [title="Ctrl+S"]:enabled').waitFor();
  assert.equal(await editor(p).innerText(),text);
  assert.ok(await publish(p).isDisabled());
}

// On the first microtask after the drawer leaves the DOM, focus the real editor.
// Wait across the application's focus-restoration frame without refocusing before typing.
async function focusWhenClosed(p){
  await dialog(p).evaluate(panel=>{
    const editor=document.querySelector('.bd-studio .bd-editor .cm-content');
    const observer=new MutationObserver(()=>{
      if(panel.isConnected)return;
      observer.disconnect();
      editor.focus();
      const entered=document.activeElement===editor;
      requestAnimationFrame(()=>requestAnimationFrame(()=>{
        window.qa212Focus={entered,retained:document.activeElement===editor};
      }));
    });
    observer.observe(document.body,{childList:true,subtree:true});
  });
}

async function answerRestore(p,button,accept){
  const [prompt]=await Promise.all([
    p.waitForEvent('dialog').then(async d=>{
      const details=[d.type(),d.message()];
      if(accept)await d.accept();else await d.dismiss();
      return details;
    }),
    button.click(),
  ]);
  assert.deepEqual(prompt,['confirm','尚有未儲存的變更，確定要捨棄嗎？']);
}
async function review(p){
  await identify(p).click();
  await dialog(p).locator('button.primary').click();
  await dialog(p).waitFor({state:'hidden'});
}
async function history(p){
  const versions=p.locator('.bd-secondary button:has(.lucide-history)');
  if(!await versions.isVisible())await p.locator('.bd-actions .bd-more').click();
  await versions.click();
  await dialog(p).locator('select').selectOption('0');
  return dialog(p).getByRole('button',{name:'複製為草稿'});
}
async function verify(width,locale='zh-TW',mode='merge',immediate=false){
  const contexts=[],calls=[];
  const sql=mode.startsWith('sql');
  let checks=0;
  let latest={...queryTask,revision:3,publishedNo:1,state:'ACTIVE',draft:{...queryTask.draft,
    name:'QA Collab',type:'PYTHON',datasourceId:null,edges:[],script}};
  if(sql)latest.draft={...latest.draft,type:'DORIS_SQL',datasourceId:85,script:'SELECT 1',confirmed:false};
  const snapshots=[{versionNo:1,publisher:'A',publishedAt:1000,digest:'a'.repeat(64),snapshot:structuredClone(latest.draft)}];
  const original=structuredClone(snapshots);
  const prefix=[before?'before':'after',locale,width,immediate?'immediate':mode].join('-');
  const shot=(p,key)=>screenshot(p,prefix+'-'+key);
  async function open(name){
    const ctx=await setup(locale,width);contexts.push(ctx);
    const p=await ctx.newPage();
    await p.route('**/api/v1/**',r=>{
      const req=r.request(),url=new URL(req.url()),path=url.pathname;
      const send=data=>r.fulfill({json:{success:true,data}});
      const reject=(status,code)=>r.fulfill({status,json:{success:false,code,message:code}});
      if(path.endsWith('/auth/me'))return send({...site.actor,id:name==='A'?1:2,username:name,
        permissions:mode==='restricted'?site.permissions:[...site.permissions,'scheduler:lineage:manage','button:scheduler:lineage:manage']});
      if(path.endsWith('/offline-tasks')&&req.method()==='GET')return send([latest]);
      if(path.endsWith('/preview'))return send({fires:[]});
      if(path.endsWith('/versions'))return send(snapshots);
      if(path.endsWith('/lineage')){
        checks++;
        return send({inputs:[],outputs:[],internal:[],confidence:sql?'AST':'UNKNOWN',warnings:[],
          edges:[],added:mode==='sql-diff'?[{upstreamId:77,cycleOffset:0}]:[],removed:[],multiple:{},unresolved:[]});
      }
      if(path.endsWith('/9')&&req.method()==='PUT'){
        const {revision,draft}=req.postDataJSON(); calls.push([name,'save',revision,draft.confirmed]);
        if(revision!==latest.revision)return reject(409,'STALE_REVISION');
        latest={...latest,revision:revision+1,draft};return send(latest);
      }
      if(path.endsWith('/9/publish')&&req.method()==='POST'){
        const rev=Number(url.searchParams.get('revision'));calls.push([name,'publish',rev]);
        if(rev!==latest.revision)return reject(409,'STALE_REVISION');
        if(!latest.draft.confirmed && mode!=='sql-clean')return reject(400,'LINEAGE_CONFIRMATION_REQUIRED');
        snapshots.push({...snapshots[0],versionNo:snapshots.length+1,snapshot:structuredClone(latest.draft),publisher:name});
        latest={...latest,publishedNo:snapshots.length,revision:rev+1};return send(latest);
      }
      return r.fallback();
    });
    await p.goto(dest);await p.getByRole('button',{name:/qa_doris #9/}).first().click();
    await editor(p).waitFor();return p;
  }
  async function persist(p){
    // A slow catalog sibling can leave the entire workspace busy after the tasks response.
    const hold=immediate && latest.revision===6;
    const folders='**/api/v1/offline-tasks/folders';
    let release;
    if(hold){
      const gate=new Promise(resolve=>{release=resolve});
      await p.route(folders,async r=>{await gate;await r.fulfill({json:{success:true,data:[]}})}, {times:1});
    }
    try{
      await Promise.all([
        p.waitForResponse(r=>r.url().endsWith('/offline-tasks')&&r.request().method()==='GET'),
        hold ? p.waitForRequest(folders) : undefined,
        save(p).click(),
      ]);
      await p.locator('.bd-actions [title="Ctrl+S"]:disabled').waitFor();
      if(hold){
        assert.equal(latest.revision,7);assert.equal(latest.draft.confirmed,true);
        assert.ok(await identify(p).isDisabled());assert.ok(await publish(p).isDisabled());
        console.log(prefix,'saved r7 confirmed; folders pending and workspace busy');
      }
    }finally{release?.()}
    // This action depends only on busy, unlike Save (also clean) or Publish (also lineage).
    await identify(p).and(p.locator('button:enabled')).waitFor();
  }
  try{
    const a=await open('A');
    if(sql){
      await publish(a).click();
      if(mode!=='sql-diff')await Promise.all([
        a.waitForResponse(r=>r.url().includes('/9/publish')),confirm(a).click()]);
      if(mode==='sql-clean'){
        await dialog(a).waitFor({state:'hidden'});
        assert.equal(latest.publishedNo,2);
        assert.equal(latest.draft.confirmed,false);
      }else{
        await note(a).waitFor();assert.ok(await publish(a).isDisabled());
        assert.equal(latest.publishedNo,1);
      }
      assert.equal(checks,1);
      assert.deepEqual(calls,mode==='sql-diff'?[]:[['A','publish',3]]);
      return;
    }
    if(mode!=='merge'){
      await edit(a,merged);await persist(a);assert.equal(latest.draft.confirmed,false);
      await note(a).waitFor();assert.ok(await publish(a).isDisabled());await shot(a,'guide');
      if(mode==='restricted'){
        await identify(a).click();await dialog(a).waitFor();assert.equal(await dialog(a).locator('button.primary').count(),0);
      }else{
        await review(a); await persist(a);assert.equal(latest.draft.confirmed,true);
        assert.ok(await publish(a).isEnabled());
      }
      return;
    }
    const b=await open('B');
    await publish(a).click();await confirm(a).waitFor();
    await edit(b,merged); await review(b);await persist(b);
    assert.equal(latest.draft.script,merged);assert.equal(latest.draft.confirmed,true);
    await publish(b).click();
    await Promise.all([b.waitForResponse(r=>r.url().endsWith('/offline-tasks')),confirm(b).click()]);
    assert.equal(latest.revision,5);const published=structuredClone(snapshots);
    await confirm(a).click();
    const compare=a.getByRole('dialog',{name:'比較最新草稿'});
    await compare.getByText(/b = 2/).first().waitFor();
    await compare.getByRole('button',{name:'載入最新版'}).click();
    await editor(a).getByText(/b = 2/).waitFor();
    await shot(a,'loaded');
    if(before){
      assert.ok(await save(a).isEnabled());assert.ok(await publish(a).isDisabled());
      await persist(a);assert.equal(latest.draft.confirmed,false);
      await publish(a).click();
      const [denied]=await Promise.all([a.waitForResponse(r=>r.url().includes('/9/publish')),confirm(a).click()]);
      assert.equal((await denied.json()).code,'LINEAGE_CONFIRMATION_REQUIRED');
      await shot(a,'denied');return;
    }
    assert.ok(await save(a).isDisabled()); assert.ok(await publish(a).isEnabled());
    await editor(a).focus();await a.keyboard.press('Control+z');await a.keyboard.press('Control+s');
    assert.equal(await editor(a).innerText(),merged);assert.ok(await save(a).isDisabled());
    await publish(a).click();await confirm(a).waitFor();await a.keyboard.press('Escape');
    assert.deepEqual(calls,[['B','save',3,true],['B','publish',4],['A','publish',3]]);
    // Restoring the already current snapshot is a no-op.
    await history(a);
    await dialog(a).locator('select').selectOption('1');
    if(immediate)await focusWhenClosed(a);
    await dialog(a).getByRole('button',{name:'複製為草稿'}).click();
    await dialog(a).waitFor({state:'hidden'});
    assert.ok(await save(a).isDisabled());assert.ok(await publish(a).isEnabled());
    if(immediate){
      const focus=await (await a.waitForFunction(()=>window.qa212Focus)).jsonValue();
      assert.deepEqual(focus,{entered:true,retained:true});
    }else if(width===1366){
      await a.locator('.bd-secondary button:focus:has(.lucide-history)').waitFor();
    }
    await edit(a,'unsaved = 3',immediate);
    const restore=await history(a);
    assert.equal(await editor(a).innerText(),'unsaved = 3');
    await answerRestore(a,restore,false);
    assert.equal(await editor(a).innerText(),'unsaved = 3');
    assert.ok(await restore.isVisible());assert.ok(await save(a).isEnabled());
    assert.equal(calls.length,3);assert.equal(latest.revision,5);
    await answerRestore(a,restore,true);await dialog(a).waitFor({state:'hidden'});
    assert.equal(calls.length,3);assert.equal(latest.revision,5);
    console.log(prefix,'dirty before restore; confirm dismissed, then accepted; zero writes');
    assert.equal(await editor(a).innerText(),script);assert.ok(await publish(a).isDisabled());
    await note(a).waitFor();await shot(a,'restore');
    await persist(a);assert.equal(latest.draft.confirmed,false);assert.ok(await publish(a).isDisabled());
    await identify(a).click();await dialog(a).waitFor();await a.keyboard.press('Escape');
    assert.ok(await publish(a).isDisabled());assert.ok(await save(a).isDisabled());
    await review(a);await persist(a);assert.ok(await publish(a).isEnabled());
    assert.deepEqual(snapshots,published);assert.deepEqual(snapshots.slice(0,1),original);
    await publish(a).click();await Promise.all([a.waitForResponse(r=>r.url().endsWith('/offline-tasks')),confirm(a).click()]);
    assert.deepEqual(snapshots.slice(0,2),published);assert.equal(snapshots[2].snapshot.script,script);
    assert.deepEqual(calls.slice(3),[['A','save',5,false],['A','save',6,true],['A','publish',7]]);
  }catch(e){
    for(const ctx of contexts)for(const p of ctx.pages()){
      console.log((await p.locator('body').innerText()).slice(-400));await shot(p,'inspect');
    }
    throw e;
  }finally{
    console.log(prefix,JSON.stringify(calls));
    for(const ctx of contexts)await ctx.close();
  }
}
try{
  if(!before)await verify(1366,'zh-TW','merge',true);
  if(!process.argv.includes('--focus-only'))for(const width of [375,1366]){
    await verify(width);
    if(!before)for(const mode of ['sql-clean','sql-diff','sql-rejection'])await verify(width,'zh-TW',mode);
    if(!before)for(const locale of ['zh-CN','ja','en'])await verify(width,locale,locale==='en'?'restricted':'edit');
  }
  assert.deepEqual(writes,[]);assert.deepEqual(errors,[]);
}finally{await browser.close();await stop();console.log({port,closed:!server.listening,writes,errors})}
