import assert from 'node:assert/strict';
import {selectionSite} from './selection-site.mjs';

const site=await selectionSite('qa218-folders',{touch:true});
const {setup,before,screenshot,dest,permissions,queryTask}=site;
const root='/api/v1/offline-tasks/folders';
async function scenario(locale,width,mode='full'){
  const ctx=await setup(locale,width),p=await ctx.newPage();
  const id=n=>p.getByTestId(n),hit=n=>width===375?n.tap():n.press('Enter');
  const tree=p.locator('.bd-side'),folder=n=>tree.getByRole('button',{name:n,exact:true});
  const shot=name=>screenshot(p,[before?'before':'after',locale,width,mode,name].join('-'));
  const dialog=p.getByRole('dialog'), calls=[];
  const rows=[
    {id:11,parentId:0,name:'Ledger'},
    {id:12,parentId:11,name:'History'},
    {id:13,parentId:0,name:'Archive'},
    {id:14,parentId:0,name:'Empty'},
    {id:15,parentId:0,name:'Active'},
  ];
  const sampled={...queryTask,draft:{...queryTask.draft,folderId:15,script:'SELECT 42'}};
  const rights=permissions.filter(s=>mode==='full'||mode==='missing'||!s.endsWith(':task:edit'));
  if(mode!=='viewer')rights.push('scheduler:task:delete','button:scheduler:task:delete');
  if(mode==='viewer')rights.push('scheduler:task:edit','button:scheduler:task:delete'); // unpaired
  let refusal='';
  await p.route('**/api/v1/**',route=>{
    const req=route.request(),url=new URL(req.url()),path=url.pathname;
    const ok=data=>route.fulfill({json:{success:true,data}});
    if(req.method()==='GET'){
      if(path.endsWith('/auth/me'))return ok({...site.actor,permissions:rights});
      if(path.endsWith('/offline-tasks'))return ok([sampled]);
      if(path===root)return ok(rows);
      return route.fallback();
    }
    if(!path.startsWith(root))return route.fallback();
    const target=path===root?0:Number(path.split('/').at(-1)),body=req.method()==='DELETE'?Object.fromEntries(url.searchParams):req.postDataJSON();
    calls.push([req.method(),target,body]);
    if(refusal)return route.fulfill({status:409,json:{success:false,code:refusal,message:'PRIVATE_TEST_RAW'}});
    const idx=rows.findIndex(f=>f.id===target);
    if(req.method()==='PUT'){rows[idx].parentId=body.parentId;return ok(rows[idx]);}
    if(req.method()==='DELETE'){rows.splice(idx,1);return ok(true);}
    if(req.method()==='POST'){rows.push({...body,id:16});return ok(rows.at(-1));}
    return route.abort();
  });
  try{
    await p.goto(dest);
    await folder('Ledger').waitFor();await hit(folder('Ledger'));await folder('History').waitFor();
    if(before){
      await hit(folder('History'));
      assert.equal(await tree.locator('button[aria-expanded]').count(),5);
      assert.equal(await id('folder-actions-11').count(),0);
      await shot('tree');console.log('before',width,'folders expand only',calls.length);return;
    }
    const actions=n=>id('folder-actions-'+n);
    const target=id('folder-target'),apply=id('folder-apply'),remove=id('folder-delete');
    const closed=()=>dialog.waitFor({state:'hidden'});
    if(mode==='viewer'){
      assert.equal(await actions(11).count(),0);assert.equal(calls.length,0);console.log(mode,width);return;
    }
    await hit(actions(11));await remove.waitFor();
    if(mode==='delete'){
      assert.equal(await apply.count(),0);assert.ok(await remove.isDisabled());
      assert.equal(calls.length,0);console.log(mode,width);return;
    }
    assert.ok(await remove.isDisabled()); // unfiltered children
    assert.deepEqual(await target.locator('option').evaluateAll(nodes=>nodes.map(n=>n.value)),['','13','14','15']);
    assert.ok(await apply.isDisabled());
    await p.keyboard.press('Escape');await closed();
    await p.locator('[data-testid=folder-actions-11]:focus').waitFor();

    await hit(folder('Active'));await hit(tree.getByRole('button',{name:/qa_doris #9/}).first());
    const editor=p.locator('.bd-studio .bd-editor .cm-content');
    const text='SELECT 42 AS unsaved_218';
    await editor.waitFor();await editor.focus();await p.keyboard.press('Control+a');await p.keyboard.insertText(text);
    const narrow=p.locator('.bd-studio .bd-narrow button');
    const showTree=async()=>{if(width===375)await hit(narrow.first());};
    const settings=async()=>{
      if(width===375)await hit(narrow.nth(2));
      else if(!await p.locator('[data-field=folder]').isVisible())await hit(p.locator('.bd-layout .lucide-panel-right').locator('..'));
    };
    await settings();await p.locator('[data-field=folder]').selectOption('12');
    if(mode==='missing'){
      rows.splice(rows.findIndex(f=>f.id===12),1); // another tab removed an empty folder
      await hit(p.locator('[data-testid=offline-page] > header button[title]'));
      const field=p.locator('[data-field=folder]');
      await p.locator('[data-field=folder][aria-invalid=true]').waitFor();
      assert.equal(await field.inputValue(),'12');
      await shot('removed');
      if(width===375)await hit(narrow.nth(1));
      await hit(p.locator('.bd-actions [title="Ctrl+S"]'));
      await p.locator('[data-field=folder]:focus').waitFor();
      await field.selectOption('0');
      assert.equal(await field.getAttribute('aria-invalid'),'false');
      if(width===375)await hit(narrow.nth(1));
      assert.equal(await editor.innerText(),text);
      assert.equal(calls.length,0);console.log(mode,width,'reselected root, zero writes');
      return;
    }
    await showTree();await hit(actions(12));await id('folder-occupied').waitFor();
    assert.ok(await remove.isDisabled());
    await shot('local');await p.keyboard.press('Escape');await closed();
    await hit(actions(15));await id('folder-occupied').waitFor();
    assert.ok(await remove.isDisabled());await p.keyboard.press('Escape');await closed();

    await hit(actions(11));await target.selectOption('13');await shot('move');
    assert.ok(await dialog.evaluate(el=>el.scrollWidth<=el.clientWidth+1));
    await hit(apply);await closed();
    await p.locator('[data-testid=folder-row-11]:focus').waitFor();
    assert.deepEqual(calls,[['PUT',11,{expectedParentId:0,parentId:13,expectedTargetParentId:0}]]);
    assert.equal(await id('folder-row-13').getAttribute('aria-expanded'),'true');
    await shot('moved');
    await hit(actions(11));
    assert.ok(await target.locator('option[value="0"]').count());
    await target.selectOption('0');
    refusal='FOLDER_CHANGED';
    await hit(apply);await id('folder-refresh').waitFor();
    assert.ok(await apply.isDisabled());assert.equal(calls.length,2);
    assert.doesNotMatch(await dialog.innerText(),/PRIVATE_TEST_RAW/);
    await shot('stale');
    refusal='';
    await hit(id('folder-refresh'));await closed();
    await hit(actions(14));await hit(remove);
    await p.locator('[data-testid=confirm-dialog-cancel]:focus').waitFor();
    await shot('confirm');await p.keyboard.press('Escape');
    await p.locator('[data-testid=folder-delete]:focus').waitFor();assert.equal(calls.length,2);
    await hit(remove);await p.locator('[data-testid=confirm-dialog-cancel]:focus').waitFor();
    await hit(id('confirm-dialog-confirm'));await id('folder-row-14').waitFor({state:'hidden'});
    assert.deepEqual(calls.at(-1),['DELETE',14,{expectedParentId:'0'}]);
    await p.locator('[data-testid=folder-row-0]:focus').waitFor();
    await hit(tree.locator('button:has(.lucide-folder-plus)'));
    await target.selectOption('13');await dialog.locator('input').fill('Ledger');
    assert.ok(await apply.isDisabled());
    await dialog.locator('input').fill('Daily');await hit(apply);await closed();
    await p.locator('[data-testid=folder-row-16]:focus').waitFor();
    assert.deepEqual(calls.at(-1),['POST',0,{parentId:13,name:'Daily'}]);
    assert.equal(calls.length,4);
    await settings();
    assert.equal(await p.locator('[data-field=folder]').inputValue(),'12');
    if(width===375)await hit(narrow.nth(1));
    assert.equal(await editor.innerText(),text);
    assert.ok(await p.locator('.bd-actions [title="Ctrl+S"]').isEnabled());
    await shot('preserved');console.log(locale,width,'unsaved SQL+folder retained',calls.length);
  }catch(e){await shot('failure');throw e;}
  finally{await ctx.close()}
}
try{
  console.log('loopback',site.port);
  if(!process.argv.includes('--missing'))for(const locale of before?['zh-TW']:['zh-TW','zh-CN','en','ja'])for(const width of [375,1366])await scenario(locale,width);
  if(!before)for(const mode of process.argv.includes('--missing')?['missing']:['viewer','delete','missing'])for(const width of [375,1366])await scenario('zh-TW',width,mode);
  assert.deepEqual(site.errors,[]);assert.deepEqual(site.writes,[]);
}finally{await site.browser.close();await site.stop();console.log('closed',!site.server.listening)}
