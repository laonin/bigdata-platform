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
  state.changes[72]={status:'DISABLED'};
  const reads=run.reads.length;
  await prepare();
  if(after)await waitText(s('validation'),'結果庫已變更');
  else await drawer.waitFor();
  run.disabledOpened=await drawer.isVisible();
  run.readOnPrepare=run.reads.length-reads;
  assert.equal(run.disabledOpened,!after);
  assert.equal(run.readOnPrepare,after?1:0);
  await shot('disabled');
  state.changes={};
  const reset=async()=>{
    await open(path);
    await waitText(loc('#stream-status'),'Alpha · r2');
    await input.waitFor();
  };
  await reset();
  state.changes[71]={version:2};
  await prepare();
  if(after)await waitText(s('validation'),'來源已變更');
  else await drawer.waitFor();
  run.changedSourceOpened=await drawer.isVisible();
  assert.equal(run.changedSourceOpened,!after);
  await shot('version');
  state.changes={};
  await reset();
  await prepare();
  await drawer.waitFor();
  const info=tid('design-snapshot');
  run.bindingCount=await drawer.locator('[aria-pressed=true]').count();
  assert.equal(run.bindingCount,2);
  run.review=await info.isVisible()?await info.innerText():null;
  assert.equal(!!run.review,after);
  await shot('review');
  if(!after)return;
  assert.match(run.review,/Alpha.*r2[\s\S]*#71 v1.*#72 v1[\s\S]*region, user_id/);
  assert.equal(await drawer.locator('button[aria-pressed]:enabled').count(),0);
  const submit=tid('jobs-submit-launch');
  const choose=async()=>{
    await tid('jobs-flink-cluster-select').selectOption('13');
    assert.equal(await submit.isEnabled(),true);
  };
  await choose();
  state.changes[72]={status:'DISABLED'};
  await click(submit);
  const rejected=loc('[data-area=review]');
  await waitText(rejected,'結果庫已變更');
  run.changedAfterOpen=await rejected.innerText();
  await shot('recheck');
  state.changes={};
  await reset();
  state.fail=true;
  await prepare();
  await waitText(s('blocked'),'未能核對');
  assert.equal(await drawer.count(),0);
  state.fail=false;
  await click(loc('.stream-main .stream-head button'));
  await input.waitFor();
  state.changes[71]={schemaMetadata:{fields:{region:'LONG',user_id:'LONG'}}};
  await prepare();
  await waitText(s('blocked'),'來源已變更');
  state.changes={};
  await reset();
  await dirty();
  await prepare();
  await waitText(info,'Alpha WIP');
  run.unsaved=await info.innerText();
  assert.match(run.unsaved,/r2.*尚未儲存/);
  await choose();
  await advance();
  await click(submit);
  await waitText(rejected,'設計已有不同版本');
  run.race=await rejected.innerText();
  await shot('race');
  await open(path);
  await waitText(loc('#stream-status'),'Alpha · r3');
  await advance();
  await prepare();
  await waitText(loc('#stream-status'),'r3 → r4');
  assert.ok(await s('prepare').isDisabled());
  await shot('conflict');
  await click(s('open'));
  await waitText(loc('#stream-status'),'Alpha · r4');
  state.readOnly=true;
  await prepare();
  await s('prepare').waitFor({state:'hidden'});
  await input.waitFor();
  assert.ok(await input.isDisabled());
  assert.equal(await drawer.count(),0);
  run.revoked=true;
});
