import assert from 'node:assert/strict';
import {lab} from './lab.mjs';

const ok=data=>({json:{success:true,data}});
const rejected=(status=409)=>({status,json:{success:false,code:'OPTIMISTIC_LOCK_CONFLICT',message:'QA_INTERNAL'}});
const source=id=>({id,environmentId:2,clusterId:11,datasourceType:'KAFKA',datasourceName:'QA '+id,
  datasourceCode:'demo'+id,version:1,status:'ACTIVE',connectionConfig:{},schemaMetadata:{},storageBinding:{}});
const initial={optVersion:7,configVersion:3};
const next={optVersion:8,configVersion:4,connectionConfig:{bootstrapServers:'changed.invalid:9092'}};
await lab(import.meta.url,async ({page,run,state,open,tid,click,shot,after})=>{
  const modal=tid('admin-cluster-modal'),card=tid('admin-cluster-card-qa-k');
  const conn=tid('cluster-conn-bootstrapServers'),review=tid('cluster-modal-save-btn');
  const dialog=tid('confirm-dialog-overlay'),yes=tid('confirm-dialog-confirm'),no=tid('confirm-dialog-cancel');
  const notice=tid('cluster-save-issue'),impact=modal.getByTestId('cluster-impact');
  const act=button=>run.mobile?click(button):button.press('Enter');
  const hidden=el=>el.waitFor({state:'hidden'});
  const focus=id=>page.waitForFunction(id=>document.activeElement?.dataset?.testid===id,id);
  const esc=()=>page.keyboard.press('Escape');
  const confirm=async()=>{
    await focus('confirm-dialog-cancel');
    if(run.mobile)return click(yes);
    await page.keyboard.press('Tab');
    await focus('confirm-dialog-confirm');
    await page.keyboard.press('Enter');
  };
  const accepted=(_body,row)=>{
    state.current={...next};
    return ok({...row,...next});
  };
  run.checks=[];
  let startReads,startWrites;
  async function edit(current=initial){
    Object.assign(state,{current:{...current},sources:[source(73)],jobs:[],save:accepted,read:null,gone:false,fail:false});
    await open('/admin');
    await act(card);
    await page.waitForFunction(()=>document.activeElement.id==='registry-back');
    await act(page.getByRole('button',{name:'編輯',exact:true}));
    await focus('cluster-name-input');
    await conn.fill('changed.invalid:9092');
    await impact.filter({hasText:'#73'}).waitFor();
    startReads=run.reads.length;
    startWrites=run.posts.length;
  }
  async function check(label,writes,stay=true){
    if(stay){
      await notice.waitFor();
      assert.equal(await conn.inputValue(),'changed.invalid:9092');
      assert.doesNotMatch(await modal.innerText(),/QA_INTERNAL/);
      assert.equal(await page.getByText(/已儲存 qa-k/).count(),0);
      await review.evaluate(el=>el.scrollIntoView({block:'end'}));
    }else{
      await hidden(modal);
      await page.getByText(/已儲存 qa-k/).first().waitFor();
    }
    const detail=tid('registry-detail');
    if(label==='reconfirmed'){
      await detail.getByText(/數據源管理 · 0/).waitFor();
      assert.doesNotMatch(await detail.innerText(),/#73/);
    }
    const count=run.posts.length-startWrites;
    assert.equal(count,writes,label);
    const reads=run.reads.slice(startReads);
    run.checks.push({label,writes:count,versionReads:reads.filter(x=>x==='/clusters/11').length,
      referenceReads:reads.filter(x=>x==='/datasources').length,
      result:stay?await notice.innerText():'saved toast'});
    await shot(label);
    if(stay){
      await esc();
      await confirm();
      await hidden(modal);
      if(after && label==='replaced'){
        await detail.getByText(/#79/).waitFor();
        assert.doesNotMatch(await detail.innerText(),/#73/);
        await shot('discard-refreshed');
      }
    }
  }
  await edit();
  state.current={optVersion:8,configVersion:3,clusterName:'Concurrent edit'};
  state.save=()=>rejected();
  await act(review);
  if(!after)await confirm();
  await check('changed-before',after?0:1);

  await edit({...initial,optVersion:undefined});
  await act(review);
  if(!after)await confirm();
  await check('no-version',after?0:1,after);

  await edit();
  await act(review);
  await dialog.waitFor();
  assert.match(await dialog.innerText(),/#73/);
  state.sources=[source(79)];
  await confirm();
  if(after){
    await notice.waitFor();
    assert.match(await impact.innerText(),/#79/);
    assert.doesNotMatch(await impact.innerText(),/#73/);
  }
  await check('replaced',after?0:1,after);

  await edit();
  await act(review);
  await dialog.waitFor();
  state.save=(_body,row)=>ok(row);
  await confirm();
  await check('echo',1,after);

  await edit();
  state.save=(_body,row)=>{
    state.current={optVersion:9,configVersion:5,clusterName:'Later edit'};
    return ok({...row,...next});
  };
  await act(review);
  await confirm();
  await check('superseded',1,after);
  if(!after)return;
  // Lose a reference during confirmation. The next explicit review must show
  // the current (empty) visible scope, then one click must produce one PUT.
  await edit();
  await act(review);
  await dialog.waitFor();
  state.sources=[];
  await confirm();
  await notice.waitFor();
  assert.match(await notice.innerText(),/引用已變更/);
  assert.equal(run.posts.length,startWrites);
  assert.doesNotMatch(await impact.innerText(),/#73/);
  await act(review);
  await dialog.waitFor();
  assert.match(await dialog.innerText(),/編輯版本 · 7/);
  assert.doesNotMatch(await dialog.innerText(),/#73/);
  await shot('new-review');
  await confirm();
  await check('reconfirmed',1,false);
  assert.equal(run.checks.at(-1).versionReads,5);
  assert.equal(run.posts.at(-1).optVersion,7);
  assert.equal(run.posts.at(-1).verifyNow,true);
  assert.equal(run.posts.at(-1).status,undefined);

  await edit();
  state.sources=[source(79)];
  await act(review);
  await dialog.waitFor();
  assert.match(await dialog.innerText(),/#79/);
  assert.doesNotMatch(await dialog.innerText(),/#73/);
  state.current={...initial,optVersion:8};
  await confirm();
  await check('revision-at-confirm',0);

  await edit();
  await act(review);
  await dialog.waitFor();
  state.fail=true;
  await confirm();
  await notice.waitFor();
  assert.doesNotMatch(await impact.innerText(),/#73/);
  await check('unknown',0);

  await edit();
  await act(review);
  await dialog.waitFor();
  state.gone=true;
  await confirm();
  await check('gone',0);

  await edit();
  state.save=()=>rejected();
  await act(review);
  await confirm();
  await check('lock-conflict',1);
  assert.match(run.checks.at(-1).result,/版本已變更/);

  await edit();
  state.save=(body,row)=>{
    state.sources=[];
    return accepted(body,row);
  };
  await act(review);
  await confirm();
  await check('lost-after',1);

  await edit();
  state.save=(body,row)=>{
    state.gone=true;
    return accepted(body,row);
  };
  await act(review);
  await confirm();
  await check('unreadable-after',1);

  await edit();
  state.save=(_body,row)=>{
    // Both the receipt and the read model carry advanced numbers but old settings.
    state.current={optVersion:8,configVersion:4};
    return ok({...row,...state.current});
  };
  await act(review);
  await confirm();
  await check('old-connection',1);
  assert.match(run.checks.at(-1).result,/無法核實/);

  await edit();
  await act(review);
  await dialog.waitFor();
  state.current={...initial,environmentId:3,environmentCode:'b'};
  await confirm();
  await check('wrong-scope',0);

  await edit();
  state.jobs=[{id:83,environmentId:2,flinkClusterId:null,datasourceIds:[73],sinkIds:[]}];
  await act(review);
  await dialog.waitFor();
  assert.match(await dialog.innerText(),/#83/);
  state.jobs[0].datasourceIds=[];
  await confirm();
  await check('lost-job-edge',0);
  assert.match(run.checks.at(-1).result,/引用已變更/);

  state.hidden=true;
  await edit({...initial,optVersion:0});
  await act(review);
  await dialog.waitFor();
  assert.match(await dialog.innerText(),/作業 未知/);
  state.save=(_body,row)=>{
    state.current={...next,optVersion:1};
    return ok({...row,...state.current});
  };
  await confirm();
  await check('zero-version',1,false);
  assert.equal(run.posts.at(-1).optVersion,0);
  assert.equal(run.reads.slice(startReads).includes('/jobs'),false);
  state.hidden=false;

  // Hold the first read. An edit must invalidate it even if the new review
  // finishes first. Never attach the late references to the new dialog.
  await edit();
  const gate=Promise.withResolvers(), started=Promise.withResolvers();
  state.read=async(name,data)=>{
    if(name==='/datasources'){
      state.read=null;
      started.resolve();
      await gate.promise;
      return ok(data);
    }
  };
  await act(review);
  await started.promise;
  await conn.fill('changed-again.invalid:9092');
  state.sources=[source(79)];
  await act(review);
  await dialog.waitFor();
  const response=page.waitForResponse(r=>r.url().includes('/api/v1/datasources'));
  gate.resolve();
  await (await response).finished();
  await page.evaluate(()=>new Promise(r=>requestAnimationFrame(()=>requestAnimationFrame(r))));
  assert.match(await dialog.innerText(),/#79/);
  assert.doesNotMatch(await dialog.innerText(),/#73/);
  await act(no);
  await hidden(dialog);
  assert.equal(await conn.inputValue(),'changed-again.invalid:9092');
  assert.equal(run.posts.length,startWrites);
  run.checks.push({label:'late-review-cancel',writes:0});
  await esc();
  await confirm();
  await hidden(modal);

  await edit();
  await act(review);
  await dialog.waitFor();
  state.readonly=true;
  await confirm();
  await hidden(modal);
  assert.equal(run.posts.length,startWrites);
  run.checks.push({label:'revoked',writes:0});
  await shot('revoked');
});
