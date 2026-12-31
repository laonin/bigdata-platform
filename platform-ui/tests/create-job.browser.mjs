import assert from 'node:assert/strict';
const origin='http://127.0.0.1:'+Number(process.env.BDP_JOB_TEST_PORT||56472);
const jobs=origin+'/api/v1/jobs';
const pause=page=>page.waitForTimeout(220);
const focused=locator=>locator.evaluate(node=>node===document.activeElement);
const choices=[['zh-TW','實時集成','新建 Flink 計算作業','未知'],['zh-CN','实时集成','新建 Flink 计算作业','未知'],
  ['en','Streaming integration','Launch Flink Compute Job','Unknown'],['ja','リアルタイム連携','新規 Flink 計算ジョブ起動','不明']];

async function form(page,index=0) {
  const [locale,tab,title]=choices[index];
  const get=id=>page.getByTestId(id);
  await page.evaluate(([lang,theme])=>{
    localStorage.setItem('bdp.console.locale',lang);localStorage.setItem('bdp-theme',theme);
  },[locale,index%2?'light':'dark']);
  await page.goto(origin+'/offline-tasks',{waitUntil:'domcontentloaded'});
  await page.locator('[data-testid=offline-page] header button').filter({hasText:tab}).click();
  await get('stream-design').waitFor();
  assert.equal(page.url(),origin+'/offline-tasks?view=integration');
  assert.equal(await get('jobs-new-btn').count(),0);
  await get('stream-monitor').click();
  await page.waitForURL(origin+'/jobs');
  await get('jobs-new-btn').waitFor();
  assert.equal(await page.getByRole('dialog').count(),0);
  const add=get('jobs-new-btn');
  const dialog=page.getByRole('dialog',{name:title,exact:true});
  const code=dialog.locator('#job-code'),name=dialog.locator('#job-name');
  const cluster=get('jobs-flink-cluster-select');
  const submit=get('jobs-submit-launch');
  const open=async(pending=false)=>{
    await add.press('Enter');await dialog.waitFor();await pause(page);
    assert.ok(await focused(pending?get('jobs-cancel'):cluster),pending?'pending receipt close focus':'cluster focus');
  };
  const select=async()=>{
    await cluster.selectOption({index:1});
    for(const id of [92,5])await dialog.locator('[aria-pressed]').filter({hasText:'#'+id+' ·'}).press('Space');
    await pause(page);
    assert.equal(await dialog.locator('[aria-pressed=true]').count(),2);
  };
  return {add,get,open,select,dialog,code,name,cluster,submit};
}

// Reject every write in the disposable Edge context. Controlled responses never reach Flink.
async function isolate(page,handler) {
  assert.equal(new URL(page.url()).origin,origin);
  page.setDefaultTimeout(9000);
  await page.route('**/*',r=>{
    const req=r.request();
    if(req.method()==='GET')return r.continue();
    if(handler && req.url()===jobs && req.method()==='POST')return handler(r);
    return r.abort();
  });
}

export async function checkJobForm(page,shot){
  await isolate(page);
  for(let index=0;index<choices.length;index++){
    const [locale,,,unknown]=choices[index];
    await page.setViewportSize({width:1366,height:768});
    const {get,add,open,select,dialog,code,name,cluster,submit}=await form(page,index);
    await open();const untouched=await code.inputValue();
    await page.keyboard.press('Escape');await pause(page);
    assert.ok(await focused(add),'untouched focus');
    await open();assert.notEqual(await code.inputValue(),untouched);
    await select();assert.ok(await submit.isEnabled());
    const probes=await get('job-probes').innerText();
    console.log(locale,probes);
    assert.equal(probes.split(unknown).length,2);
    assert.match(probes,/#92/);assert.match(probes,/#5/);
    if(!index)await shot('r59-desktop-after');
    await page.setViewportSize({width:375,height:812});await pause(page);
    const widthOK=()=>dialog.evaluate(d=>[...d.querySelectorAll('.job-body,.job-footer,.job-summary')].every(e=>e.scrollWidth<=e.clientWidth+1));
    assert.ok(await widthOK());
    assert.ok(await code.evaluate(e=>e.scrollWidth<=e.clientWidth+1),'full generated code');
    assert.ok(await submit.evaluate(e=>e.getBoundingClientRect().bottom<=innerHeight));
    await shot('r59-'+(index?locale:'phone')+'-after');
    for(const invalid of ['新作業 123','x'.repeat(65)]){
      await code.fill(invalid);assert.ok(await submit.isDisabled());assert.equal(await code.getAttribute('aria-invalid'),'true');
      await get('jobs-missing').click();assert.ok(await focused(code),'invalid code');
    }
    await code.fill('  JOB_59  ');await name.fill('n'.repeat(129));
    assert.ok(await submit.isDisabled());await get('jobs-missing').press('Enter');
    assert.ok(await focused(name),'invalid name');
    if(!index)await shot('r59-invalid');
    await name.fill(' QA 59 ');assert.ok(await submit.isEnabled());
    const keep=get('confirm-dialog-cancel');
    for(const method of ['escape','cancel','close','overlay']){
      if(method==='escape'){await name.focus();await page.keyboard.press('Escape')}
      if(method==='cancel')await get('jobs-cancel').click();
      if(method==='close')await dialog.locator('header button').click();
      if(method==='overlay'){await page.setViewportSize({width:1366,height:768});await page.mouse.click(50,300)}
      await keep.waitFor();await pause(page);
      assert.ok(await focused(keep),method+' keep by default');
      if(!index && method==='escape')await shot('r59-discard');
      await page.keyboard.press('Escape');await pause(page);
      if(method==='escape')assert.ok(await focused(name),'return to input');
      assert.ok(await dialog.evaluate(d=>d.contains(document.activeElement)),'focused inside after '+method);
      assert.equal(await code.inputValue(),'  JOB_59  ');assert.equal(await name.inputValue(),' QA 59 ');
      assert.ok(await cluster.inputValue());assert.equal(await dialog.locator('[aria-pressed=true]').count(),2);
    }
    await get('jobs-cancel').press('Enter');await get('confirm-dialog-confirm').click();await pause(page);
    assert.ok(await focused(add),'return after discard');
    await open();assert.equal(await dialog.locator('[aria-pressed=true]').count(),0);
    await page.keyboard.press('Escape');
  }
}

export async function checkJobSubmit(page,shot){
  const sent=[];
  const fixture=(jobCode,id,status)=>({jobCode,id,status,attemptStatus:status,jobName:'QA '+jobCode,
    datasourceIds:[92],sinkIds:[5],parallelism:2,engineType:'FLINK',flinkJobId:'',jobConfig:{}});
  const known=[fixture('old_59',11,'FAILED'),fixture('active_59',12,'RUNNING'),fixture('uncertain_59',13,'UNKNOWN')];
  let mode='conflict',release;
  const barrier=new Promise(resolve=>{release=resolve});
  await isolate(page,async r=>{
    const body=r.request().postDataJSON();
    sent.push(body);
    if(mode==='delay')await barrier;
    if(mode==='lost')return r.abort();
    if(mode==='conflict'||mode==='active'||mode==='rejected'){
      const code=mode==='conflict'?'JOB_CODE_ALREADY_EXISTS':mode==='active'?'JOB_ACTIVE_ATTEMPT_EXISTS':'JOB_INVALID_REQUEST';
      return r.fulfill({status:mode==='rejected'?400:409,json:{success:false,code}});
    }
    const row=fixture(body.jobCode,100+sent.length,mode==='delay'?'RUNNING':mode);
    known.push(row);
    return r.fulfill({json:{success:true,data:row}});
  });
  await page.route(jobs,r=>r.request().method()==='GET'?r.fulfill({json:{success:true,data:known}}):r.fallback());
  const {get,open,select,dialog,code,name,submit}=await form(page);
  await open();await select();
  for(const job of known){
    await code.fill(job.jobCode);assert.ok(await submit.isDisabled(),'existing '+job.jobCode);
    await code.press('Enter');assert.equal(sent.length,0);
  }
  await dialog.locator('summary').press('Enter');await pause(page);
  assert.match(await dialog.locator('details').innerText(),/QA uncertain_59/);
  await shot('r59-existing');
  await code.fill('  first59 ');await name.fill(' QA launch 59 ');
  await name.press('Enter');await pause(page);assert.equal(sent.length,0);
  await submit.click();await dialog.locator('#job-code[aria-invalid=true]').waitFor();await pause(page);
  assert.equal(sent[0].jobCode,'first59');assert.equal(sent[0].jobName,'QA launch 59');
  assert.ok(await focused(code),'server collision focus');
  assert.equal(await name.inputValue(),' QA launch 59 ');
  assert.equal(await dialog.locator('[aria-pressed=true]').count(),2);
  await shot('r59-collision');
  await get('jobs-regenerate').click();assert.equal(await name.inputValue(),' QA launch 59 ');
  assert.ok(await submit.isEnabled());mode='active';await submit.click();
  await dialog.locator('#job-code[aria-invalid=true]').waitFor();
  await get('jobs-regenerate').press('Enter');
  mode='rejected';await submit.click();await dialog.locator('[data-area=rejected]').waitFor();
  assert.ok(await submit.isDisabled());await shot('r59-rejected');
  await name.fill('corrected');mode='delay';
  await submit.dblclick();await dialog.locator('[data-area=pending]').waitFor();
  await page.keyboard.press('Escape');await page.mouse.click(40,100);await pause(page);
  assert.equal(sent.length,4);assert.ok(await dialog.isVisible());
  assert.ok(await get('jobs-cancel').isDisabled());
  assert.ok(await dialog.locator('header button').isDisabled());assert.ok(await submit.isDisabled());
  await shot('r59-pending');
  release();await get('jobs-inspect').waitFor();await pause(page);
  assert.equal(sent.length,4);await shot('r59-running');
  await get('jobs-inspect').click();await page.locator('#job-ref-104[aria-expanded=true]').waitFor();
  await page.setViewportSize({width:375,height:812});
  for(const state of ['UNKNOWN','FAILED','lost']){
    mode=state;await open();await select();await code.fill('test_'+state);
    await submit.click();await get('jobs-inspect').waitFor();await pause(page);
    assert.equal(await submit.count(),0);
    if(mode!=='FAILED')assert.match(await dialog.locator('[data-area=receipt]').innerText(),/結果未定/);
    await shot('r59-'+mode.toLowerCase());
    await get('jobs-cancel').click();await pause(page);
  }
  await open(true);
  assert.equal(await code.inputValue(),'test_lost');
  assert.ok(await code.isDisabled());
  await get('jobs-inspect').click();
  await get('jobs-check-result').filter({hasText:'暫時查無'}).waitFor();
  await get('jobs-dismiss').click();await get('confirm-dialog-confirm').click();await pause(page);
  await open();await select();await code.fill('test_lost');assert.ok(await submit.isDisabled());
  assert.equal(sent.length,7);
  for(const item of sent){
    assert.equal(item.createOnly,true);assert.deepEqual(item.datasourceIds,[92]);assert.deepEqual(item.sinkIds,[5]);
    assert.deepEqual(item.expectedSourceVersions,{'92':1});assert.deepEqual(item.expectedSinkVersions,{'5':1});
  }
  console.log('7 intercepted POSTs, all createOnly, collisions 2, invalid 1, delayed 1, unknown 1, failed 1, lost 1');
}


// Restrict only the disposable browser's read response, then fetch the unmodified policy.
export async function checkJobRevocation(page){
  await isolate(page);
  const {add,open,select,dialog,name,code}=await form(page);
  await open();await select();
  await name.fill('unsent-job-59');await code.fill('never_send_59');
  const endpoint=origin+'/api/v1/auth/me';
  const removeLaunch=async route=>{
    const response=await route.fetch();
    const body=await response.json();
    body.data.permissions=body.data.permissions.filter(p=>!p.endsWith('jobs:job:launch'));
    await route.fulfill({response,json:body});
  };
  await page.route(endpoint,removeLaunch);
  const notify=()=>page.evaluate(()=>window.dispatchEvent(new Event('bdp-policy-changed')));
  await notify();await dialog.waitFor({state:'detached'});await add.waitFor({state:'detached'});
  await page.unroute(endpoint,removeLaunch);
  await notify();await add.waitFor();
  await open();
  assert.notEqual(await name.inputValue(),'unsent-job-59');
  assert.notEqual(await code.inputValue(),'never_send_59');
  assert.equal(await dialog.locator('[aria-pressed=true]').count(),0);
  assert.equal(await page.evaluate(()=>[localStorage,sessionStorage].some(s=>JSON.stringify(s).includes('never_send_59'))),false);
  console.log('scoped permission removal closes drawer, restored policy has no prior draft');
}
