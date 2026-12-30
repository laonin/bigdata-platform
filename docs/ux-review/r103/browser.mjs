import assert from 'node:assert/strict';
import { lab } from '../r83/lab.mjs';

await lab(import.meta.url,async ({page,run,state,shot,after,open,click,tid,loc})=>{
  page.setDefaultTimeout(30000);
  const job=(id,status)=>({id,environmentId:2,jobName:'QA '+id,jobCode:'qa'+id,
    engineType:'FLINK',flinkClusterCode:'FLINKa',flinkClusterId:13,flinkJobId:'',
    datasourceIds:[71],sinkIds:[72],jobConfig:{},parallelism:2,status:'RUNNING',
    activeAttemptId:id*10,attemptStatus:status,updatedAt:'2026-09-01T00:05:00Z',
    errorMessage:status==='FAILED'?'ERROR sample '+id:null});
  const first=job(103,'FAILED'),second=job(105,'FAILED'),other=job(104,'RUNNING');
  const rows=[first,second,other];
  const nav=id=>tid((run.mobile?'mobile':'sidebar')+'-nav-'+id);
  const failure=tid('ops-failed'),back=tid('ops-return');
  const opsSearch=loc('.ops-search input'),opsFilter=loc('.ops-search select').first();
  const openList=loc('.ops-search button').last();
  const term=loc('.job-find input'),status=loc('.job-find select').first();
  const total=loc('.job-find [role=status]');
  const filters=async()=>[await term.inputValue(),await status.inputValue()];
  const list=()=>loc('.job-index [data-testid^=job-card-]').evaluateAll(items=>items.map(i=>i.dataset.testid));
  const enter=async l=>{await l.focus();await l.press('Enter')};
  const ref=id=>loc('#job-ref-'+id);
  const overviewJob=id=>loc('#job-'+id);
  const waitText=(l,t)=>l.filter({hasText:t}).waitFor();
  const idle=()=>page.evaluate(()=>new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(()=>resolve()))));
  state.rows=rows;
  await open('/jobs');
  await ref(104).waitFor();
  await term.fill('qa104');
  await status.selectOption('RUNNING');
  await enter(ref(104));
  await loc('.job-inspect').waitFor();
  await click(nav('ops'));
  await waitText(failure,/2$/);
  await opsSearch.fill('test');
  await click(loc('.ops-summary [data-group=incident]'));
  await click(failure);
  await overviewJob(103).waitFor();
  assert.equal(await opsFilter.inputValue(),'FAILED');
  assert.equal(await opsSearch.inputValue(),'');
  await enter(overviewJob(103));
  await loc('#job-103[aria-expanded=true]').waitFor();
  await shot('inspection');
  const reads=run.reads.length;
  await enter(openList);
  await term.waitFor();
  await loc('.job-index').waitFor();
  run.opened={filters:await filters(),rows:await list(),oldDetail:await loc('#job-ref-104[aria-expanded=true]').isVisible(),
    reads:run.reads.length-reads};
  assert.deepEqual(run.opened.filters,after?['','FAILED']:['qa104','RUNNING']);
  assert.equal(run.opened.oldDetail,!after);
  assert.equal(run.opened.reads,after?1:0);
  if(after)assert.deepEqual(run.opened.rows.sort(),['job-card-103','job-card-105']);
  await shot('jobs');
  // Change the visible rows while the user is away. There is no evidence of why.
  state.rows=[second,other];
  const count=run.reads.length;
  await page.goBack();
  await overviewJob(105).waitFor();
  await idle();
  run.returned={filter:await opsFilter.inputValue(),oldDetail:await loc('#job-103[aria-expanded=true]').isVisible(),
    count:await tid('inspection-scope').innerText(),reads:run.reads.length-count};
  assert.equal(run.returned.oldDetail,!after);
  assert.equal(run.returned.reads,after?1:0);
  assert.equal(run.returned.filter,'FAILED');
  if(after){
    await tid('ops-count-change').waitFor();
    run.change=await tid('ops-count-change').innerText();
    assert.doesNotMatch(run.change,/權限|\d/);
    assert.equal(await tid('ops-access-change').count(),0);
  }
  await shot('returned');
  await page.goBack();
  if(!after){
    await ref(104).waitFor();
    run.secondBack=new URL(page.url()).pathname;
    assert.equal(run.secondBack,'/jobs');
    // The identity endpoint now reports a withdrawal, without a change event.
    await click(nav('ops'));
    await overviewJob(103).waitFor();
    await click(openList);
    await ref(104).waitFor();
    state.revoked=true;
    await page.goBack();
    await idle();
    run.revokedStillVisible=await overviewJob(103).isVisible();
    assert.equal(run.revokedStillVisible,true);
    await shot('revoked');
    return;
  }
  await loc('#ops-failed:focus').waitFor();
  run.secondBack=new URL(page.url()).pathname;
  assert.equal(run.secondBack,'/ops');
  assert.equal(await opsSearch.inputValue(),'test');
  assert.equal(await loc('.ops-summary [data-group=incident]').getAttribute('aria-pressed'),'true');
  await page.goForward();
  await overviewJob(105).waitFor();
  await page.goForward();
  await ref(105).waitFor();
  assert.deepEqual(await filters(),['','FAILED']);
  assert.deepEqual(await list(),['job-card-105']);
  const returnLink=tid('jobs-return-ops');
  const language=async code=>{
    if(run.mobile){
      await click(tid('mobile-menu-btn'));
      await loc('#mobile-more select').selectOption(code);
      await page.keyboard.press('Escape');
      await loc('#mobile-more').waitFor({state:'hidden'});
    }else{
      await enter(tid('header-user-menu-btn'));
      await tid('locale-selector').selectOption(code);
      await tid('locale-selector').press('Escape');
      await tid('locale-selector').waitFor({state:'hidden'});
    }
  };
  run.locales=[];
  for(const code of ['en','ja','zh-CN','zh-TW']){
    await language(code);
    run.locales.push(await returnLink.innerText());
    assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth-innerWidth),0);
  }
  assert.equal(new Set(run.locales).size,4);
  await enter(ref(105));
  await loc('.job-inspect').waitFor();
  await ref(105).press('Escape');
  assert.equal(await loc('.job-inspect').count(),0);
  await enter(returnLink);
  await loc('[data-testid=ops-open-jobs]:focus').waitFor();
  await enter(back);
  await loc('#ops-failed:focus').waitFor();
  // Late inspection data must not overwrite a newer job list.
  function hold(){
    const pending=Promise.withResolvers();
    state.read=route=>pending.resolve(route);
    return Promise.race([pending.promise,new Promise((_,reject)=>{
      const timer=setTimeout(()=>reject(new Error('GET jobs did not arrive')),30000);
      timer.unref();
    })]);
  }
  const held=hold();
  await failure.press('Space');
  const delayed=await held;
  delete state.read;
  assert.equal(await tid('inspection-scope').innerText(),'—');
  await enter(openList);
  await ref(105).waitFor();
  await delayed.fulfill({json:{success:true,data:rows}});
  await idle();
  assert.deepEqual(await list(),['job-card-105']);
  assert.equal(await total.innerText(),'1 / 2');
  run.lateInspection=await list();
  // Overlap a jobs read with browser Back and leave the newer list unresolved.
  const pending=hold();
  await click(loc('.jobs-tools button[aria-label]').first());
  const old=await pending;
  const returning=hold();
  await page.goBack();
  const latest=await returning;
  delete state.read;
  await old.fulfill({json:{success:true,data:rows}});
  await idle();
  assert.equal(await tid('inspection-scope').innerText(),'—');
  assert.equal(await loc('article .ops-job').count(),0);
  await shot('pending');
  await latest.fulfill({json:{success:true,data:[other]}});
  await waitText(tid('inspection-scope'),/0\s*\/\s*1/);
  assert.equal(await opsFilter.inputValue(),'FAILED');
  assert.equal(await loc('article .ops-job').count(),0);
  assert.equal(await tid('ops-access-change').count(),0);
  run.noFailure=await tid('inspection-scope').innerText();
  await shot('empty');
  state.fail=true;
  await click(openList);
  await loc('.jobs-workspace [role=alert]').waitFor();
  assert.equal(await total.innerText(),'—');
  assert.equal(await loc('.job-inspect').count(),0);
  state.fail=false;
  await click(loc('.jobs-workspace [role=alert] button'));
  await ref(105).waitFor();
  assert.deepEqual(await filters(),['','FAILED']);
  await click(returnLink);
  await overviewJob(105).waitFor();
  await click(back);
  await loc('#ops-failed:focus').waitFor();
  await click(tid('ops-total'));
  await overviewJob(104).waitFor();
  await click(openList);
  await ref(104).waitFor();
  run.total=await filters();
  assert.deepEqual(run.total,['','']);
  await click(returnLink);
  await overviewJob(104).waitFor();
  await opsFilter.selectOption('FAILED');
  await opsSearch.fill('qa105');
  await click(openList);
  await ref(105).waitFor();
  assert.deepEqual(await filters(),['qa105','FAILED']);
  assert.doesNotMatch(await page.evaluate(()=>JSON.stringify(history.state)),/qa105|FAILED|region/);
  // As on the baseline, no event precedes Back.
  state.revoked=true;
  const previous=run.reads.length;
  await page.goBack();
  await tid('ops-access-change').waitFor();
  assert.equal(run.reads.length,previous);
  assert.equal(await tid('ops-total').count(),0);
  assert.equal(await failure.count(),0);
  assert.equal(await loc('article .ops-job').count(),0);
  assert.equal(await tid('inspection-scope').count(),0);
  assert.doesNotMatch(await loc('main').innerText(),/QA 10[345]|qa10[345]|ERROR sample/);
  run.revokedStillVisible=await overviewJob(103).isVisible();
  run.access=await tid('ops-access-change').innerText();
  await shot('revoked');
  const policy=()=>page.evaluate(()=>window.dispatchEvent(new Event('bdp-policy-changed')));
  state.revoked=false;
  await policy();
  await waitText(failure,/1$/);
  await enter(failure);
  await overviewJob(105).waitFor();
  assert.equal(await opsSearch.inputValue(),'');
  const last=hold();
  await click(openList);
  const obsolete=await last;
  delete state.read;
  state.revoked=true;
  await policy();
  await waitText(loc('main'),'403');
  await obsolete.fulfill({json:{success:true,data:rows}});
  await idle();
  assert.equal(await loc('.job-index,.job-find,.job-inspect,[data-testid=ops-failed]').count(),0);
  assert.doesNotMatch(await loc('main').innerText(),/QA 10[345]|qa10[345]|ERROR sample/);
  await shot('denied');
  run.lateRevocation=true;
  assert.equal(run.posts.length,0);
});
