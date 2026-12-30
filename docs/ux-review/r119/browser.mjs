import assert from 'node:assert/strict';
import {lab} from '../r92/lab.mjs';

await lab(import.meta.url,async ({page,run,state,shot,after,open,click,tid,loc})=>{
  page.setDefaultTimeout(15000);
  const s=id=>tid('stream-'+id);
  const field=id=>loc('.stream-row input[value="'+id+'"]');
  const name=s('name'),input=s('input'),output=s('output'),prepare=s('prepare');
  const confirm=tid('confirm-dialog-confirm'),cancel=tid('confirm-dialog-cancel');
  const refresh=async()=>{
    const done=page.waitForResponse(r=>r.url().endsWith('/datasources'));
    await click(loc('.stream-main .stream-head button'));
    await (await done).finished();
    await page.waitForFunction(()=>!document.querySelector('.stream-main .stream-head button').disabled);
  };
  const hidden=l=>l.waitFor({state:'hidden'});
  const show=async (l,label)=>{
    await l.evaluate(el=>el.scrollIntoView({block:'center',behavior:'instant'}));
    await shot(label);
  };
  const checked=()=>loc('.stream-row input:checked').evaluateAll(nodes=>nodes.map(n=>n.value));
  const stays=async()=>{
    assert.equal(await name.inputValue(),'Map WIP');
    assert.equal(await input.inputValue(),'71');
    assert.equal(await output.inputValue(),'72');
    assert.deepEqual(await checked(),['region','user_id']);
  };
  await open('/offline-tasks');
  await click(s('tab'));
  await name.fill('Map WIP');
  await input.selectOption('71');
  await output.selectOption('72');
  await click(field('region'));
  await click(field('user_id'));
  await stays();
  run.entry=new URL(page.url()).pathname+new URL(page.url()).search;
  assert.equal(run.entry,'/offline-tasks?view=integration');
  await shot('entry');
  const changed={schemaMetadata:{fields:{region:'LONG',user_id:'LONG'}}};
  state.changes[71]=changed;
  await click(prepare);
  await s('blocked').waitFor();
  await input.waitFor();
  run.typeChange={validation:await s('validation').innerText(),canRetry:await prepare.isEnabled(),
    canSave:await s('save').isEnabled(),checked:await checked()};
  await show(s('validation'),'type');
  assert.equal(run.typeChange.canRetry,!after);
  assert.equal(run.typeChange.canSave,!after);
  if(!after){
    await click(prepare);
    await tid('job-return-design').waitFor();
    run.secondOpened=await tid('design-snapshot').innerText();
    await shot('retry');
    await click(tid('job-return-design'));
    await name.waitFor();
  }
  state.changes[71]={schemaMetadata:{fields:{user_id:'LONG'}}};
  await refresh();
  await input.waitFor();
  await click(field('user_id'));
  await click(field('user_id'));
  run.missing={selected:await checked(),validation:await s('validation').innerText(),canSave:await s('save').isEnabled()};
  assert.equal(run.missing.canSave,false);
  await show(s('validation'),'missing');
  await input.selectOption('73');
  await confirm.waitFor();
  assert.match(await tid('confirm-dialog-overlay').innerText(),/region/);
  await click(cancel);
  await hidden(confirm);
  assert.equal(await input.inputValue(),'71');
  if(!after)return;
  const fix=s('repair-region');
  const panel=s('repair');
  const alert=loc('.stream-main [role=alert]').first();
  const checkBlocked=async()=>{
    assert(await prepare.isDisabled() && await s('save').isDisabled());
    assert.equal(await tid('jobs-drawer-overlay').count(),0);
  };
  const restore=async()=>{
    state.changes={};
    await refresh();
    await stays();
    await hidden(panel);
    assert(await prepare.isEnabled());
  };
  await fix.waitFor();
  await checkBlocked();
  // Recovery without dropping the old mapping.
  await restore();
  await click(s('monitor'));
  await click(tid('return-design'));
  await stays();
  await click(s('new'));
  await cancel.waitFor();
  await page.keyboard.press('Escape');
  await hidden(confirm);
  await stays();

  run.locales=[];
  for(const language of ['zh-TW','zh-CN','en','ja']){
    if(language!=='zh-TW'){
      await click(tid(run.mobile?'mobile-menu-btn':'header-user-menu-btn'));
      const select=run.mobile?loc('.mobile-preferences select'):tid('locale-selector');
      await select.selectOption(language);
      if(run.mobile)await page.keyboard.press('Escape');
      else await name.click();
      await hidden(select);
    }
    const labels=[];
    const observe=async(label)=>{
      const info=await panel.innerText();
      assert.match(info,/region/);
      assert.doesNotMatch(info,/undefined|\[object Object\]/);
      labels.push(await fix.innerText());
      await checkBlocked();
      if(language==='zh-TW'||language==='en')await show(panel,language+'-'+label);
      assert(await panel.evaluate(el=>el.clientWidth>=el.scrollWidth));
      if(run.mobile && language==='en'){
        await page.setViewportSize({width:320,height:640});
        await show(panel,'320-'+label);
        assert(await panel.evaluate(el=>el.clientWidth>=el.scrollWidth));
        await page.setViewportSize({width:375,height:812});
      }
    };
    state.changes[71]={status:'DISABLED'};
    await refresh();
    await checkBlocked();
    await s('retained').waitFor();
    assert.equal(await input.inputValue(),'');
    assert.equal(await output.inputValue(),'72');
    assert.equal(await fix.count(),0);
    if(language==='zh-TW')await show(s('retained'),'source-down');
    await restore();

    state.changes[72]={physicalVerified:false};
    await refresh();
    await checkBlocked();
    assert.equal(await output.inputValue(),'');
    assert.deepEqual(await checked(),['region','user_id']);
    if(language==='zh-TW')await show(s('retained'),'target-down');
    await restore();
    state.fail=true;
    await refresh();
    await alert.waitFor();
    await checkBlocked();
    state.fail=false;
    await restore();

    state.changes[71]=changed;
    await refresh();
    await observe('changed');
    await click(s('monitor'));
    await click(tid('return-design'));
    await stays();
    await fix.waitFor();
    await checkBlocked();
    assert.match(await panel.innerText(),/STRING.*LONG/);
    await click(field('user_id'));
    await click(field('user_id'));
    await checkBlocked();
    await click(fix);
    await hidden(panel);
    assert(await s('save').isEnabled());
    assert(await prepare.isEnabled());
    await stays();
    // Check the exact draft returned from a job form without touching the launch button.
    await click(prepare);
    await tid('job-return-design').waitFor();
    const snapshot=await tid('design-snapshot').innerText();
    assert.match(snapshot,/Map WIP[\s\S]*#71 v1.*#72 v1[\s\S]*region, user_id/);
    if(language==='zh-TW')await show(tid('design-snapshot'),'review');
    await click(tid('job-return-design'));
    await stays();
    if(language==='zh-TW')await show(s('validation'),'returned');
    await hidden(panel);
    await input.selectOption('73');
    await cancel.waitFor();
    await click(cancel);
    await hidden(confirm);
    await stays();

    state.changes[71]={candidateDimensions:['user_id']};
    await refresh();
    await observe('missing');
    await click(fix);
    await hidden(panel);
    assert.deepEqual(await checked(),['user_id']);
    assert(await s('save').isEnabled());
    assert(await prepare.isEnabled());
    state.changes={};
    await refresh();
    assert.deepEqual(await checked(),['user_id']);
    await click(field('region'));
    // Put selected order back for the next independent case.
    await click(field('user_id'));
    await click(field('user_id'));
    await stays();
    run.locales.push({language,labels,review:snapshot});
  }
  assert.equal(new Set(run.locales.map(r=>r.labels.join('/'))).size,4);
  await click(s('save'));
  await loc('#stream-status').filter({hasText:'Map WIP · r1'}).waitFor();
  await name.fill('Map changed');
  state.changes[71]=changed;
  await refresh();
  await click(s('open'));
  await click(cancel);
  await hidden(confirm);
  assert.equal(await name.inputValue(),'Map changed');
  await checkBlocked();
  await click(s('open'));
  await click(confirm);
  await hidden(confirm);
  assert.equal(await name.inputValue(),'Map WIP');
  assert.match(await panel.innerText(),/STRING.*LONG/);
  await checkBlocked();
  await restore();
  assert(await s('save').isDisabled());
  run.reopened=true;
});
