import assert from 'node:assert/strict';
import {lab} from './lab.mjs';
import {job} from './cancel.mjs';

// A poll issued before a stop must never count as the subsequent recheck.
await lab(import.meta.url,async({page,run,state,click,tid,loc,open,after})=>{
  assert.ok(after);
  const nav=name=>click(tid((run.mobile?'mobile':'sidebar')+'-nav-'+name));
  const confirm=tid('confirm-dialog-confirm'),more=tid('job-more-btn-137');
  const begin=async()=>{
    await click(more);
    await click(tid('job-stop-menu-item-137'));
    await confirm.waitFor();
  };
  const resume=()=>page.evaluate(()=>document.dispatchEvent(new Event('visibilitychange')));
  state.rows=[job(137,1371,'RUNNING')];
  await open('/ops');
  await tid('ops-total').filter({hasText:/1$/}).waitFor();
  let deliver;
  const held=new Promise(resolve=>{state.read=async route=>{
    delete state.read;
    const stale=state.rows;
    resolve();
    await new Promise(done=>{deliver=done});
    await route.fulfill({json:{success:true,data:stale}});
  }});
  const request=page.waitForRequest(r=>r.url().endsWith('/jobs'));
  await resume();
  await request;
  await held;
  await nav('jobs');
  await click(loc('#job-ref-137'));
  await begin();
  run.receipts=[];
  state.post=async route=>{
    const current=state.rows[0].attemptStatus;
    run.receipts.push({current,reads:run.reads.length});
    if(current==='RUNNING'){
      state.rows=[job(137,1371,'CANCEL_REQUESTED')];
      return route.abort('connectionreset');
    }
    state.rows=[job(137,1371,'CANCELED')];
    return route.fulfill({json:{success:true,data:state.rows[0]}});
  };
  await click(confirm);
  await tid('job-read-again').waitFor();
  await nav('ops');
  await tid('ops-total').waitFor();
  const response=page.waitForResponse(r=>r.url().endsWith('/jobs'));
  deliver();
  await (await response).finished();
  await page.waitForTimeout(150);
  await page.goBack();
  await tid('job-read-again').waitFor();
  assert.equal(await more.count(),0);
  assert.equal(run.reads.length,2);
  await click(tid('job-read-again'));
  await tid('job-stop-unconfirmed').waitFor();
  await begin();
  await page.keyboard.press('Escape');
  await confirm.waitFor({state:'hidden'});
  assert.equal(run.posts.length,1);
  await begin();
  await confirm.focus();
  await page.keyboard.press('Enter');
  await page.keyboard.press('Enter');
  await loc('[data-testid=job-card-137] td[data-state=CANCELED]').waitFor();
  assert.deepEqual(run.receipts,[{current:'RUNNING',reads:2},{current:'CANCEL_REQUESTED',reads:3}]);
  assert.equal(run.posts.length,2);
  assert.equal(await more.count(),0);
  // Without job access the visible overview must not request the list on resume.
  state.revoked=true;
  const reads=run.reads.length;
  await open('/ops');
  await loc('.ops-tools [role=status]').filter({hasText:/\d/}).waitFor();
  const probe=page.waitForResponse(r=>r.url().endsWith('/ops/components'));
  await resume();
  await probe;
  await page.waitForTimeout(250);
  run.deniedReads=run.reads.length-reads;
  assert.equal(run.deniedReads,0);
  assert.equal(await tid('ops-jobs-read').count()+await tid('ops-total').count(),0);
});
