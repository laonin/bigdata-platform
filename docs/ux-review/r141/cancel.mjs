import assert from 'node:assert/strict';
import {lab} from './lab.mjs';

export const job=(id,attempt,status,errorMessage=null)=>({
  id,environmentId:2,jobName:'QA '+id,jobCode:'qa'+id,engineType:'FLINK',flinkClusterCode:'FLINKa',
  flinkClusterId:13,flinkJobId:'fixture-'+attempt,datasourceIds:[71],sinkIds:[72],
  jobConfig:{},parallelism:2,status,activeAttemptId:attempt,attemptStatus:status,errorMessage,
  updatedAt:'2026-09-01T00:05:00Z'
});

if(process.argv[2]==='cancel')await lab(import.meta.url,async({run,state,open,click,tid,loc,shot,page,locale,after})=>{
  const confirm=tid('confirm-dialog-confirm'),more=tid('job-more-btn-137'),stop=tid('job-stop-menu-item-137');
  const status=loc('[data-testid=job-card-137] td[data-state]');
  const read=tid('job-read-again'), warning=tid('job-action-status');
  const nav=name=>click(tid((run.mobile?'mobile':'sidebar')+'-nav-'+name));
  const expectState=s=>loc('[data-testid=job-card-137] td[data-state="'+s+'"]').waitFor();
  const center=element=>element.evaluate(e=>e.scrollIntoView({block:'center'}));
  const begin=async()=>{await click(more);await click(stop);await confirm.waitFor()};
  const phrases={
    'zh-TW':['重新查詢狀態','再次請求停止'],
    'zh-CN':['重新查询状态','再次请求停止'],
    en:['Check status again','Request stop again'],
    ja:['状態を再照会','再度停止を要求']
  }[locale];
  const falseClaims=/已向 Flink|停止作業失敗|停止作业失败|Stop command sent|Failed to stop job|停止要求を送信しました|ジョブ停止に失敗/;
  run.actions=[];
  for(const scenario of ['normal','alreadyFinished','lostReply','pendingRetry','returnLost']){
    state.rows=[job(137,1371,'RUNNING')];
    await open('/jobs');
    await click(loc('#job-ref-137'));
    await tid('job-identity').filter({hasText:'#1371'}).waitFor();
    await begin();
    const result={scenario,before:await status.getAttribute('data-state'),reads:run.reads.length,arrivals:[]};
    const pending=scenario==='pendingRetry'||scenario==='returnLost';
    const lost=scenario==='lostReply'||pending;
    run.actions.push(result);
    if(scenario==='alreadyFinished')state.rows=[job(137,1371,'FINISHED')];
    state.post=async route=>{
      result.arrivals.push({state:state.rows[0].attemptStatus,reads:run.reads.length});
      result.syntheticRemoteCalls=result.arrivals.filter(x=>x.state!=='FINISHED').length;
      if(result.syntheticRemoteCalls)state.rows=[job(137,1371,pending?'CANCEL_REQUESTED':'CANCELED')];
      result.providerState=state.rows[0].attemptStatus;
      if(lost&&result.arrivals.length===1)return route.abort('connectionreset');
      return route.fulfill({json:{success:true,data:state.rows[0]}});
    };
    await click(confirm);
    if(lost){
      await read.waitFor();
      result.notice=await warning.innerText();
      assert.equal(await read.innerText(),phrases[0]);
      assert.equal(await more.count()+await confirm.count(),0);
      if(scenario==='returnLost'){
        await nav('ops');
        await tid('ops-total').waitFor();
        await page.goBack();
        await tid('job-identity').waitFor();
        result.returnStatus=await status.getAttribute('data-state');
        result.returnGuard=await read.isVisible();
        result.returnReads=run.reads.length-result.reads;
        await center(after?read:more);
        await shot(scenario);
        if(!after){
          await begin();
          await click(confirm);
          await expectState('CANCEL_REQUESTED');
          assert.equal(result.arrivals.length,2);
          assert.equal(result.arrivals[0].reads,result.arrivals[1].reads);
          console.log('duplicate',result);
          continue;
        }
        assert.equal(result.returnGuard,true);
        assert.equal(await more.count(),0);
      }
      await click(read);
    }
    await expectState(result.providerState);
    result.visible=await status.getAttribute('data-state');
    result.rereads=run.reads.length-result.reads;
    assert.equal(result.rereads,1);
    assert.doesNotMatch(await loc('body').innerText(),falseClaims);
    if(pending){
      await tid('job-stop-unconfirmed').waitFor();
      await begin();
      assert.equal(await confirm.innerText(),phrases[1]);
      if(scenario==='pendingRetry')await shot(scenario);
      await click(tid('confirm-dialog-cancel'));
    }else{
      assert.equal(await more.count(),0);
      await center(status);
      await shot(scenario);
    }
    assert.equal(result.arrivals.length,1);
    console.log(run.width,scenario,result.visible);
  }
  assert.equal(run.actions[1].syntheticRemoteCalls,0);
  assert.equal(run.posts.length,after?5:6);
  if(!after)return;
  // A failed recheck must not unlock the old row. Retry can return a new attempt.
  state.rows=[job(137,1371,'RUNNING')];
  await open('/jobs');
  await click(loc('#job-ref-137'));
  await begin();
  state.post=route=>route.abort('connectionreset');
  await click(confirm);
  await read.waitFor();
  state.fail=true;
  await click(read);
  await loc('.jobs-workspace [role=alert]').waitFor();
  assert.equal(await status.count()+await more.count()+await confirm.count(),0);
  state.fail=false;
  state.rows=[job(137,1372,'RUNNING')];
  await click(loc('.jobs-tools button[aria-label]').first());
  await click(loc('#job-ref-137'));
  await begin();
  assert.match(await loc('body').innerText(),/#1372/);
  await click(tid('confirm-dialog-cancel'));
  run.recovery={attempt:await tid('job-identity').innerText(),reads:run.reads.slice(-2)};
  assert.deepEqual(run.recovery.reads,[['a',503],['a',1]]);
  assert.equal(run.posts.length,6);
});
