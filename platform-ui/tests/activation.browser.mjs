import assert from 'node:assert/strict';

// Dedicated loopback QA only. Install interception before any workflow or mutation.
async function setup(page, respond=()=>null){
  const origin='http://127.0.0.1:56472';
  assert.equal(new URL(page.url()).origin,origin);
  page.setDefaultTimeout(6000);
  const get=id=>page.getByTestId(id);
  const writes=[];
  await page.route('**/api/v1/**',async route=>{
    const req=route.request(),url=new URL(req.url());
    if(url.origin!==origin)return route.abort();
    const method=req.method(),path=url.pathname.slice('/api/v1'.length);
    const mock=await respond(method,path,req,route);
    if(mock==='handled')return;
    if(mock!=null)return route.fulfill({json:{success:true,code:'OK',data:mock}});
    if(method!=='GET'){writes.push(path);return route.abort()}
    return route.continue();
  });
  async function open(width=375,lang='zh-TW',theme='dark'){
    await page.setViewportSize({width,height:width<600?812:768});
    await page.evaluate(([l,t])=>{localStorage.setItem('bdp.console.locale',l);localStorage.setItem('bdp-theme',t)},[lang,theme]);
    await page.goto(origin+'/features',{waitUntil:'domcontentloaded'});
    await get('features-tab-studio').click();
    await page.getByRole('button',{name:/^fx_multi /}).click();
    await get('fx-qualifier').press('End');
    await get('binding-draft').locator('button:not(:disabled)').waitFor();
  }
  async function center(loc){
    await loc.evaluate(n=>n.scrollIntoView({block:'center'}));
    await page.waitForTimeout(260);
    assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1));
  }
  return {get,open,center,writes};
}

export async function handoff(page,shot){
  const {get,open,center,writes}=await setup(page);
  for(const [width,lang,theme,tag] of [[1366,'zh-TW','dark','desktop-after'],[375,'ja','light','ja'],[1366,'en','light','en'],[375,'zh-CN','light','cn'],[375,'zh-TW','dark','phone-after']]){
    await open(width,lang,theme);
    await get('prepare-feature-job').waitFor();
    await center(get('binding-draft'));
    assert.equal(await get('feature-job-select').count(),0);
    if(width<600){
      await get('studio-generate-btn').evaluate(n=>n.scrollIntoView({block:'center'}));
      await page.waitForTimeout(300);
      assert.ok(await get('studio-generate-btn').evaluate(n=>{const r=n.getBoundingClientRect();return n.contains(document.elementFromPoint(r.x+r.width/2,r.bottom-4))}));
    }
    await shot('r60-'+tag);
    console.log(tag,(await get('binding-draft').innerText()).split('\n').at(-1));
  }
  const chosen=page.locator('.job-drawer [aria-pressed=true]');
  const name=page.locator('#job-name'),flink=get('jobs-flink-cluster-select');
  await get('prepare-feature-job').press('Enter');
  await flink.waitFor();
  assert.equal(await chosen.count(),2);
  assert.equal(await flink.inputValue(),'');
  await name.fill('QA_BACK_R60');
  await shot('r60-seed');
  await page.goBack();
  await get('feature-jobs-link').waitFor();
  assert.equal(await get('fx-qualifier').inputValue(),'usd_rate');
  assert.equal(await get('prepare-feature-job').count(),0);
  await page.goForward();
  await get('jobs-new-btn').waitFor();
  assert.match(await get('jobs-new-btn').innerText(),/繼續/);
  await shot('r60-resume');
  await get('jobs-new-btn').press('Enter');
  assert.equal(await name.inputValue(),'QA_BACK_R60');
  assert.equal(await chosen.count(),2);
  assert.equal(await flink.inputValue(),'');
  await page.keyboard.press('Escape');
  await get('confirm-dialog-confirm').click();
  await get('jobs-drawer-overlay').waitFor({state:'hidden'});
  await get('jobs-new-btn').click();
  assert.notEqual(await name.inputValue(),'QA_BACK_R60');
  assert.equal(await chosen.count(),0);
  await get('jobs-cancel').click();
  await page.goBack();
  await get('prepare-feature-job').waitFor();
  assert.equal(await get('fx-qualifier').inputValue(),'usd_rate');
  await get('prepare-feature-job').click();
  await get('jobs-cancel').click();
  await get('confirm-dialog-confirm').click();
  await get('return-to-feature').click();
  await get('prepare-feature-job').waitFor();
  await page.waitForTimeout(300);
  assert.ok(await get('prepare-feature-job').evaluate(n=>n===document.activeElement));
  assert.equal(await get('fx-qualifier').inputValue(),'usd_rate');
  await get('feature-jobs-link').click();await get('jobs-new-btn').click();
  await name.fill('QA_BACK_R59');
  await page.locator('.job-drawer [aria-pressed]').filter({hasText:'#92 ·'}).press('Space');
  await page.goBack();await get('feature-jobs-link').waitFor();await page.goForward();
  await get('jobs-new-btn').press('Enter');assert.equal(await name.inputValue(),'QA_BACK_R59');
  assert.equal(await chosen.count(),1);assert.match(await chosen.innerText(),/#92/);
  await shot('r60-direct');
  await get('jobs-cancel').click();await get('confirm-dialog-confirm').click();
  assert.deepEqual(writes,[]);
  console.log('seed, back/forward, explicit restore, discard, focus and empty new OK');
}

const job=(id,attemptStatus)=>({id,environmentId:1,jobCode:'qa'+id,jobName:'QA · '+id,datasourceIds:[92],
  sinkIds:[],activeAttemptId:id*10,attemptStatus,status:'RUNNING',parallelism:2});
const summary={featureName:'QA · 匯總',featureCode:'qa60',sourceDatasourceCode:'qa_kafka',sourceTable:'events',
  targetStorage:'DORIS',targetTable:'qa_sink',metricType:'SUM',windowType:'LIFETIME',dimensions:['user_id','currency'],
  fxQualifier:'usd_rate',fxTable:'fx_multi',requiresOfflineBackfill:true,formulaDescription:'SUM(amount)',
  accumulatorType:'BigDecimal',verifiedCutoverTs:1000};
const draft={draftId:'review-60',stage:'DRAFT_REVIEW',revision:1,datasourceId:92,sinkDatasourceId:5,
  lookupDatasourceIds:[521],coreLogicSummary:summary,groovyScript:'// QA',pythonScript:'# QA',
  validationResult:{valid:true,violations:[]}};
const meta={...draft,...summary,id:60,environmentId:1,jobId:12,version:1,storageType:'DORIS',cutoffTs:1000,
  baselineValid:true,backfillStatus:'READY',lifecycleStage:'PENDING_LOAD',status:0,ackedSubtasks:0,totalSubtasks:2};
export async function activation(page,shot){
  let jobs=[job(12,'RUNNING'),job(99,'FINISHED')],features=[],fail=false,deny=false;
  const confirmations=[],retries=[],generated=[];
  const {get,open,center,writes}=await setup(page,async(method,path,req,route)=>{
    if(method==='GET'){
      if(deny && path==='/auth/me'){
        const response=await route.fetch(),json=await response.json();
        json.data.permissions=json.data.permissions.filter(p=>p!=='jobs:job:view');
        await route.fulfill({response,json});return 'handled';
      }
      if(path==='/jobs'){
        if(fail){await route.fulfill({status:503,json:{success:false,message:'QA unavailable'}});return 'handled'}
        return jobs;
      }
      if(path==='/features')return features;
      if(path.startsWith('/features/') && path.endsWith('/verify-logs'))return [];
      if(path==='/ai/sessions')return [{sessionId:'qa60',title:'QA'}];
      if(path==='/ai/sessions/qa60')return {sessionId:'qa60',turns:[],maxTurns:4,currentDraft:{...draft,jobId:12}};
    }
    if(method==='POST'){
      const payload=req.postDataJSON();
      if(path==='/features/draft'){generated.push(payload);return {...draft,jobId:payload.jobId}}
      if(path==='/features/draft/review-60/confirm'){
        assert.equal(payload.expectedRevision,draft.revision);
        confirmations.push(payload);
        if(payload.dryRunBackfill)return {backfillStatus:'DRY_RUN_COMPLETED',lifecycleStage:'DRY_RUN_COMPLETED'};
        features=[{...meta,errorMessage:'REDEPLOY_REQUIRED'}];return features[0];
      }
      if(path==='/features/7/rebackfill'){
        retries.push(payload);
        assert.equal(payload.expectedVersion,meta.version);
        features=[{...meta,id:7,version:meta.version+1}];return features[0];
      }
    }
  });
  const pause=()=>page.waitForTimeout(350);
  async function refresh(loc){
    await loc.locator('button').click();
    await loc.locator('button:not(:disabled)').waitFor();
    await pause();
  }
  await open();
  const form=get('binding-draft'),pick=get('feature-job-select');
  await pick.selectOption('12');
  jobs=[job(99,'RUNNING')];await refresh(form);
  assert.equal(await pick.inputValue(),'');
  assert.match(await form.innerText(),/#12/);
  await center(form);await shot('r60-missing');
  fail=true;await refresh(form);
  assert.match(await form.innerText(),/無法讀取/);
  fail=false;jobs=[job(12,'UNKNOWN')];await refresh(form);
  assert.equal(await pick.inputValue(),'12');
  assert.match(await form.innerText(),/未明/);
  await pick.selectOption('');
  await get('studio-generate-btn').click();
  const review=get('binding-review'),select=get('review-job-select'),send=get('studio-confirm-btn');
  await review.waitFor();
  assert.equal(generated[0].jobId,undefined);
  assert.ok(await send.isDisabled());
  const dry=page.locator('#manual-review input[type=checkbox]');
  await dry.check();await send.click();await pause();
  assert.equal(confirmations[0].dryRunBackfill,true);
  assert.equal(confirmations[0].jobId,undefined);
  await dry.uncheck();await select.selectOption('12');
  for(const s of ['UNKNOWN','CANCEL_REQUESTED','SUBMITTING']){
    jobs=[job(12,s)];await refresh(review);
    assert.equal(await send.isEnabled(),s==='SUBMITTING');
  }
  assert.match(await review.innerText(),/重新部署/);
  await center(review);await shot('r60-submitting');
  jobs=[job(12,'RUNNING')];await send.click();await pause();
  assert.equal(confirmations.length,1);
  assert.ok(await review.evaluate(n=>document.activeElement===n));
  await shot('r60-recheck');await send.click();await get('feature-inspect-drawer').waitFor();
  assert.equal(confirmations[1].jobId,12);
  const phase=get('feature-inspect-drawer').getByTestId('feature-phase');
  assert.match(await phase.innerText(),/重新部署/);
  await center(phase);await shot('r60-redeploy');
  console.log('manual, missing, unavailable, preview, SUBMITTING, changed attempt and pending load OK');
  const failed={...meta,id:7,status:2,baselineValid:false,lifecycleStage:'FAILED',backfillStatus:'FAILED'};
  features=[failed,{...failed,id:8,jobId:null,featureCode:'qa-unbound'}];
  await page.goto('http://127.0.0.1:56472/features',{waitUntil:'domcontentloaded'});
  const retry=get('feature-rebackfill-btn-7'),card=get('feature-card-7');
  await retry.waitFor();
  assert.ok(await retry.isDisabled());
  assert.match(await card.innerText(),/活動嘗試/);
  assert.equal(await get('rebuild-job-select').inputValue(),'');
  await center(retry);await shot('r60-active');
  await get('feature-query-btn-7').click();
  const drawer=get('feature-inspect-drawer'),inDrawer=get('inspect-rebackfill-btn-7');
  await inDrawer.waitFor();assert.ok(await inDrawer.isDisabled());
  jobs=[job(12,'FAILED')];await refresh(drawer.getByTestId('binding-rebuild'));
  assert.ok(await inDrawer.isEnabled());
  await center(inDrawer);await shot('r60-terminal');
  jobs=[job(12,'UNKNOWN')];await inDrawer.click();await pause();
  assert.equal(retries.length,0);assert.ok(await inDrawer.isDisabled());
  await get('inspect-drawer-close').click();
  jobs=[job(12,'FINISHED')];await refresh(card.getByTestId('binding-rebuild'));
  await retry.click();await pause();
  assert.equal(retries.length,1);assert.equal(retries[0].jobId,undefined);
  assert.match(await card.innerText(),/等待部署/);
  await center(card);await shot('r60-deploy');
  await get('features-tab-ai').click();
  await get('ai-confirm-btn').waitFor();
  assert.ok(await get('ai-confirm-btn').isEnabled());
  jobs=[job(99,'RUNNING')];await refresh(review);
  assert.equal(await select.count(),0);assert.ok(await get('ai-confirm-btn').isDisabled());
  assert.match(await review.innerText(),/#12/);
  await center(review);await shot('r60-ai');
  console.log('retry list, detail, changed attempt, terminal, AI historical binding OK');
  deny=true;
  await page.goto('http://127.0.0.1:56472/features',{waitUntil:'domcontentloaded'});
  await get('features-tab-studio').click();await form.waitFor();
  assert.match(await form.innerText(),/無權核對/);
  assert.equal(await pick.count(),0);
  await center(form);await shot('r60-denied');
  assert.deepEqual(writes,[]);
  console.log('denied without false empty state. No server writes');
}

export async function history(page,shot){
  let replaced=false,launch=true,posts=0;
  const {get,open,writes}=await setup(page,async(method,path,req,route)=>{
    if(method==='GET' && path==='/datasources' && replaced){
      const response=await route.fetch(),json=await response.json();
      for(const asset of json.data)if(asset.id===92)asset.version++;
      await route.fulfill({response,json});return 'handled';
    }
    if(method==='GET' && path==='/auth/me' && !launch){
      const response=await route.fetch(),json=await response.json();
      json.data.permissions=json.data.permissions.filter(p=>!p.endsWith('jobs:job:launch'));
      await route.fulfill({response,json});return 'handled';
    }
    if(method==='POST' && path==='/jobs'){
      posts++;
      const data=req.postDataJSON();assert.ok(data.createOnly);
      return {...data,id:60,status:'SUBMITTING'};
    }
  });
  const add=get('jobs-new-btn'),name=page.locator('#job-name'),drawer=get('jobs-drawer-overlay');
  await open(1366);
  await get('feature-jobs-link').click();
  await add.click();
  await name.fill('QA_BACK_R59');
  await drawer.locator('[aria-pressed]').filter({hasText:'#92 ·'}).press('Space');
  await page.goBack();await get('feature-jobs-link').waitFor();
  replaced=true;
  await get('sidebar-nav-datasources').click();
  await get('header-refresh-btn').waitFor();
  const updated=page.waitForResponse(r=>r.url().endsWith('/api/v1/datasources'));
  await get('header-refresh-btn').click();await updated;await page.waitForTimeout(400);
  await get('sidebar-nav-jobs').click();await add.click();
  assert.equal(await name.inputValue(),'QA_BACK_R59');
  assert.equal(await drawer.locator('[aria-pressed=true]').count(),0);
  assert.ok(await get('jobs-submit-launch').isDisabled());
  assert.match(await drawer.innerText(),/資產已變更/);
  await shot('r60-changed-assets');
  launch=false;
  await page.evaluate(()=>window.dispatchEvent(new Event('bdp-policy-changed')));
  await drawer.waitFor({state:'hidden'});
  await page.waitForTimeout(550);
  assert.equal(await add.count(),0);
  assert.doesNotMatch(await page.locator('main').innerText(),/QA_BACK_R59|點擊.*新建作業/);
  await shot('r60-no-launch');
  launch=true;
  await page.evaluate(()=>window.dispatchEvent(new Event('bdp-policy-changed')));
  await add.waitFor();await add.click();
  assert.notEqual(await name.inputValue(),'QA_BACK_R59');
  await name.fill('QA_receipt');
  await get('jobs-flink-cluster-select').selectOption({index:1});
  for(const id of [92,5])await drawer.locator('[aria-pressed]').filter({hasText:'#'+id+' ·'}).press('Space');
  await get('jobs-submit-launch').click();
  await get('jobs-inspect').waitFor();
  await page.goBack();await get('header-refresh-btn').waitFor();await page.goForward();
  await add.click();
  assert.notEqual(await name.inputValue(),'QA_receipt');
  assert.equal(posts,1);assert.deepEqual(writes,[]);
  console.log('asset revision, permission removal and return, controlled receipt purge OK');
}

export async function late(page){
  let old,release,started;
  const pending=new Promise(resolve=>{started=resolve});
  const blocked=new Promise(resolve=>{release=resolve});
  let jobs=[];
  const {get,open,writes}=await setup(page,async(method,path,req,route)=>{
    if(method==='GET'&&path==='/jobs'){
      if(old){old=false;started();await blocked;return [job(12,'RUNNING')]}
      return jobs;
    }
  });
  await open(1366);
  old=true;
  await get('binding-draft').locator('button').click();await pending;
  jobs=[job(99,'FAILED')];
  await get('sidebar-nav-jobs').click();
  await get('jobs-new-btn').waitFor();
  await page.goBack();
  await get('feature-job-select').waitFor();
  release(); await page.waitForTimeout(500);
  assert.match(await get('feature-job-select').innerText(),/#99/);
  assert.equal(await get('feature-job-select').inputValue(),'');
  assert.deepEqual(writes,[]);
  console.log('older RUNNING response ignored, newer terminal retained without automatic selection');
}
