import assert from 'node:assert/strict';
import {lab} from '../../r83/lab.mjs';

await lab(import.meta.url, async ({page,open,run,shot,state,click,tid,loc,after})=>{
  page.setDefaultTimeout(30000);
  state.rows=[{id:103,jobName:'QA 103',jobCode:'qa103',status:'FAILED',environmentId:2,
    flinkClusterId:13,flinkClusterCode:'FLINKa',datasourceIds:[71],sinkIds:[72],
    engineType:'FLINK',flinkJobId:'',parallelism:2,jobConfig:{},activeAttemptId:1030,attemptStatus:'FAILED'}];
  await open('/ops');
  await tid('ops-failed').filter({hasText:/1$/}).waitFor();
  // Leave the automatic 15s permission poll out of this short interval.
  const held=Promise.withResolvers();
  state.read=r=>held.resolve(r);
  await click(tid('ops-failed'));
  const route=await Promise.race([held.promise,new Promise((_,reject)=>{
    setTimeout(()=>reject(new Error('Missing job list request')),30000).unref();
  })]);
  assert.equal(await tid('inspection-scope').innerText(),'—');
  state.revoked=true;
  delete state.read;
  await route.fulfill({json:{success:true,data:state.rows}});
  if(after)await tid('ops-access-change').waitFor();
  else await loc('#job-103').waitFor();
  run.obsoleteVisible=await loc('#job-103').isVisible();
  assert.equal(run.obsoleteVisible,!after);
  assert.equal(await tid('inspection-scope').count(),after?0:1);
  assert.equal(run.posts.length,0);
  await shot('mid-read');
});
