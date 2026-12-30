import assert from 'node:assert/strict';
import { lab } from '../r92/lab.mjs';

await lab(import.meta.url,async ({page,run,state,shot,after,open,click,tid,loc})=>{
  const path='/offline-tasks?view=integration';
  const s=id=>tid('stream-'+id), field=id=>loc('.stream-row input[value="'+id+'"]');
  const waitText=(l,t)=>l.filter({hasText:t}).waitFor();
  const prepare=()=>click(s('prepare'));
  const name=s('name'),input=s('input'),output=s('output'),drawer=tid('jobs-drawer-overlay');
  async function save(label,rev){
    await name.fill(label);
    await click(s('save'));
    await waitText(loc('#stream-status'),label+' · r'+rev);
    await page.waitForFunction(()=>document.querySelector('[data-testid=stream-save]')?.disabled);
  }
  async function design(label,source,target,key){
    await input.selectOption(source);
    await output.selectOption(target);
    await click(field(key));
    await save(label,1);
  }
  await open(path);
  await design('Alpha','71','72','region');
  await click(s('new'));
  await design('Beta','73','74','batch');
  if(!await s('row').first().isVisible())await click(s('library'));
  assert.equal(await s('row').count(),2);
  await click(s('row').filter({hasText:'Alpha'}));
  await click(field('user_id'));
  await save('Alpha',2);
  assert.equal(await input.inputValue(),'71');
  assert.equal(await output.inputValue(),'72');
  const dirty=()=>name.fill('Alpha WIP');
  // Simulate another writer that committed without delivering a BroadcastChannel message.
  async function advance(){
    await page.evaluate(()=>new Promise((resolve,reject)=>{
      const r=indexedDB.open('bdp.integration.1.83.2.library');
      r.onerror=()=>reject(r.error);
      r.onsuccess=()=>{
        const db=r.result,tx=db.transaction('designs','readwrite'),store=tx.objectStore('designs');
        const get=store.getAll();
        get.onsuccess=()=>{
          const row=get.result.find(item=>item.name==='Alpha');
          store.put({...row,revision:row.revision+1,changed:Date.now(),dimensions:['user_id']});
        };
        tx.oncomplete=()=>{db.close();resolve()};
        tx.onabort=()=>reject(tx.error);
      };
    }));
  }
  await dirty();
  await click(field('user_id'));
  const current=async()=>[await name.inputValue(),await input.inputValue(),await output.inputValue(),
    ...await loc('.stream-row input:checked').evaluateAll(xs=>xs.map(x=>x.value))];
  const expected=['Alpha WIP','71','72','region'];
  assert.deepEqual(await current(),expected);
  await click(s('monitor'));
  await tid('return-design').waitFor();
  await click(tid('return-design'));
  await name.waitFor();
  run.monitor=await current();
  assert.deepEqual(run.monitor,expected);
  await prepare();
  await drawer.waitFor();
  run.directReturn=await tid('job-return-design').isVisible();
  assert.equal(run.directReturn,after);
  await shot('deployment');
  if(after){
    await tid('jobs-flink-cluster-select').selectOption('13');
    await loc('#job-name').fill('Job WIP');
    await click(tid('job-return-design'));
  }else await page.goBack();
  await name.waitFor();
  run.returned=await current();
  assert.deepEqual(run.returned,expected);
  await waitText(loc('#stream-status'),'r2');
  await shot('return');
  const confirm=tid('confirm-dialog-confirm'),cancel=tid('confirm-dialog-cancel');
  await input.selectOption('73');
  run.prompt=await confirm.isVisible();
  run.onChange=await current();
  assert.equal(run.prompt,after);
  await shot('switch');
  if(!after){
    assert.deepEqual(run.onChange,['Alpha WIP','73','72']);
    return;
  }
  assert.deepEqual(run.onChange,expected);
  await waitText(loc('#confirm-dialog-description'),'region');
  await click(cancel);
  assert.deepEqual(await current(),expected);
  await click(field('user_id'));
  await input.selectOption('73');
  await waitText(loc('#confirm-dialog-description'),'新來源不提供');
  run.impact=await loc('#confirm-dialog-description').innerText();
  assert.match(run.impact,/新來源不提供 · user_id/);
  await shot('impact');
  await click(confirm);
  assert.deepEqual(await current(),['Alpha WIP','73','72']);
  assert.equal(await field('user_id').count(),0);
  await waitText(s('validation'),'至少選擇');
  assert.ok(await s('save').isDisabled());
  await click(field('batch'));
  assert.ok(await s('save').isEnabled());
  await field('batch').scrollIntoViewIfNeeded();
  await shot('mapped');
  assert.ok(await s('prepare').isDisabled()); // another job form is still open
  const pickBeta=async()=>{
    if(!await s('row').first().isVisible())await click(s('library'));
    await click(s('row').filter({hasText:'Beta'}));
    await click(confirm);
    await page.waitForFunction(()=>document.querySelector('#stream-name')?.value==='Beta');
    await name.fill('Beta WIP');
  };
  await pickBeta();
  const resume=async()=>{
    await click(s('monitor'));
    await click(tid('jobs-new-btn'));
    await drawer.waitFor();
    assert.equal(await loc('#job-name').inputValue(),'Job WIP');
    assert.equal(await tid('jobs-flink-cluster-select').inputValue(),'13');
    await waitText(tid('design-snapshot'),'Alpha WIP');
    await click(tid('job-return-design'));
    await waitText(loc('#confirm-dialog-description'),'Alpha WIP');
  };
  await resume();
  await shot('guard');
  await click(cancel);
  assert.deepEqual(await current(),['Beta WIP','73','74','batch']);
  await resume();
  await click(confirm);
  await waitText(loc('#stream-status'),'Alpha · r2');
  run.original=await current();
  assert.deepEqual(run.original,expected);
  await waitText(loc('#stream-status'),'尚未儲存');
  await click(s('monitor'));
  await click(tid('jobs-new-btn'));
  await click(tid('jobs-cancel'));
  await click(confirm);
  await click(tid('return-design'));
  await prepare();
  await waitText(tid('design-snapshot'),'Alpha WIP');
  await page.goBack();
  await name.waitFor();
  assert.deepEqual(await current(),expected);
  await click(s('monitor'));
  await click(tid('jobs-new-btn'));
  await advance();
  await click(tid('job-return-design'));
  await waitText(loc('#stream-status'),'r2 → r3');
  assert.ok(await s('save').isDisabled());
  assert.deepEqual(await current(),expected);
  await loc('#stream-status').scrollIntoViewIfNeeded();
  await shot('stale');
  const switchEnv=async allow=>{
    const prompt=page.waitForEvent('dialog');
    const action=tid('header-env-switcher').selectOption('b');
    const dialog=await prompt;
    assert.equal(dialog.type(),'confirm');
    if(allow)await dialog.accept(); else await dialog.dismiss();
    await action;
  };
  await switchEnv(false);
  assert.deepEqual(await current(),expected);
  await switchEnv(true);
  await page.waitForFunction(()=>document.querySelector('#stream-name')?.readOnly &&
    document.querySelector('[data-testid=header-env-switcher]').value==='b');
  run.other=await current();
  assert.deepEqual(run.other,['','','']);
  assert.equal(await s('row').count(),0);
  assert.equal(await s('prepare').count(),0);
  await shot('isolation');
});
