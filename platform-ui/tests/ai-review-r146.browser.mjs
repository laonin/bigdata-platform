// Run from platform-ui against a local dist. All identities and responses are synthetic.
import assert from 'node:assert/strict';
import {mkdirSync} from 'node:fs';
import {createRequire} from 'node:module';
import {startIsolatedUi} from './ai-isolated.browser.mjs';

process.env.AI_TEST_EPHEMERAL='1';
const {chromium}=createRequire(import.meta.url)('playwright');
const out='../target/r146/';
mkdirSync(out,{recursive:true});
const permissions=['menu:features','tab:features:feature','features:feature:view','tab:features:ai','features:ai:view',
  'datasources:datasource:view','features:feature:draft','button:features:feature:draft','features:feature:confirm',
  'button:features:feature:confirm','features:ai:dialogue','button:features:ai:dialogue','menu:jobs','tab:jobs:job','jobs:job:view'];
const common={environmentId:1,datasourceId:11,sinkDatasourceId:22,jobId:4,storageType:'HBASE',targetTable:'test_summary'};
const job={id:4,environmentId:1,jobName:'Review job',jobCode:'review',activeAttemptId:1,
  status:'RUNNING',attemptStatus:'RUNNING',datasourceIds:[11],sinkIds:[22]};
const summary={featureCode:'sample_3d',featureName:'Maximum',sourceTable:'sample',metricType:'MAX',amountField:'amount',
  accumulatorType:'MAX',formulaDescription:'MAX(amount)',sourceDatasourceCode:'sample',
  windowType:'ROLLING',windowSizeSeconds:259200,dimensions:['user_id'],filterConditions:[],hbaseLookups:[],
  targetStorage:'HBASE',targetTable:common.targetTable,fxTable:'rates',fxQualifier:'usd_rate'};
const row={...common,...summary,id:2,version:7,status:1,lifecycleStage:'ONLINE',backfillStatus:'NONE',lookupDatasourceIds:[]};
const local='// 7d local edits',note='  未送信 146  ';
async function run(browser,origin,width,lang,scenario) {
  const mobile=width===375;
  const ctx=await browser.newContext({viewport:{width,height:mobile?812:768},isMobile:mobile,hasTouch:mobile,serviceWorkers:'block'});
  const page=await ctx.newPage();
  page.setDefaultTimeout(8500);
  await page.addInitScript(l=>localStorage.setItem('bdp.console.locale',l),lang);
  const id=k=>page.getByTestId(k),errors=[],writes=[];
  page.on('pageerror',e=>errors.push(e.message));
  const fxRequired=scenario!=='no-fx';
  const draft={...common,draftId:'test',revision:3,stage:'DRAFT_REVIEW',validationResult:null,groovyScript:'// original',
    pythonScript:'# test',lookupDatasourceIds:[],coreLogicSummary:{...summary,fxQualifier:fxRequired?'usd_rate':undefined}};
  const session={sessionId:'s',currentDraft:draft,title:'Review',turnCount:1,turns:[{turnIndex:1,userMessage:'3d',
    assistantReply:'Review',status:'READY_FOR_DRAFT',draftId:'test',unsupportedConstraints:[],latencyMs:0,validationIssues:[],clarificationQuestions:[]}]};
  let rows=[],held=false,revoked=false,revokedReads=0,attempt=1;
  const gate=Promise.withResolvers(),started=Promise.withResolvers();
  const validate=scenario==='validate';
  const pathToHold=validate?'/features/validate':'/jobs';
  const data={
    '/environments':[{id:1,envCode:'default',envName:'Lab',status:'ACTIVE'}],
    '/ai/status':{environmentId:1,enabled:false,reachable:false,modelAvailable:false,localOnly:true},
    '/ai/sessions':[session],'/ai/sessions/s':session,'/clusters':[],'/cluster-plugins':[],'/auth/csrf':{},
    '/datasources':[{id:11,datasourceCode:'sample',datasourceType:'KAFKA',candidateDimensions:['user_id']},
      {id:22,datasourceCode:'result',datasourceType:'HBASE_SINK',tableName:common.targetTable}]
      .map(x=>({...x,environmentId:1,status:'ACTIVE',physicalVerified:true})),
    '/features/2':row,'/features/2/verify-logs':[],
  };
  await ctx.route('**/*',async route=>{
    const req=route.request(),url=new URL(req.url()),path=url.pathname.replace(/^\/api\/v1/,'');
    if(url.origin!==origin){errors.push('external request');return route.abort();}
    const get=req.method()==='GET';
    if(get&&(url.pathname==='/features'||url.pathname.startsWith('/assets/')))return route.continue();
    const ok=data=>route.fulfill({json:{success:true,data}});
    if(held&&path===pathToHold){held=false;started.resolve();await gate.promise;}
    if(get){
      if(path==='/auth/me'){
        if(revoked)revokedReads++;
        return ok({id:1,username:'test',role:'ADMIN',permissions:revoked?permissions.filter(p=>!p.endsWith(':confirm')):permissions});
      }
      if(path==='/features')return ok(rows);
      if(path==='/jobs')return ok([{...job,activeAttemptId:attempt}]);
      if(Object.hasOwn(data,path))return ok(data[path]);
    }
    if(path==='/features/validate'&&req.method()==='POST')return ok({valid:true,violations:[]});
    if(!get){
      const body=req.postDataJSON();
      writes.push({path,method:req.method(),body});
      if(path==='/features/draft/test/confirm')return ok(row);
      if(path==='/features/draft/test')return ok({...draft,revision:4,groovyScript:body.editedGroovyScript});
    }
    errors.push(req.method()+' '+path);
    return route.abort();
  });
  const confirm=id('ai-confirm-btn'),chat=id('ai-input'),panel=id('ai-draft-review-panel');
  const fx=id('ai-fx-consent').locator('input'),editor=panel.locator('textarea');
  const activate=async loc=>{
    await loc.evaluate(el=>el.scrollIntoView({block:'center',behavior:'instant'}));
    if(mobile)await loc.tap();else await loc.press('Enter');
  };
  const refresh=async duplicate=>{
    rows=duplicate?[row]:[];
    const read=page.waitForResponse(r=>r.url()===origin+'/api/v1/features');
    await page.evaluate(()=>document.dispatchEvent(new Event('visibilitychange')));
    await read;
    await page.locator('[data-testid="ai-list-check"][data-state="'+(duplicate?'code':'clear')+'"]').waitFor();
  };
  const editing=scenario==='save'||validate;
  try {
    await page.goto(origin+'/features');
    for(const k of ['features-tab-ai','ai-history-btn','ai-history-item-s'])await activate(id(k));
    await panel.waitFor();
    await activate(page.locator('.ai-review-jump'));
    if(editing){
      await activate(panel.getByRole('button',{name:/Edit Code|編輯代碼/}));
      await editor.fill(local);
    }
    await confirm.locator('..').locator('input[type=checkbox]').uncheck();
    if(fxRequired)await fx.check();
    else assert.equal(await fx.count(),0);
    assert.ok(await confirm.isEnabled());
    held=true;
    await activate(validate?id('ai-validate-btn'):confirm);
    await Promise.race([started.promise,page.waitForTimeout(6000).then(()=>assert.fail('missing check'))]);
    assert.ok(await confirm.isDisabled());
    if(scenario==='duplicate-back'){
      await refresh(true);
      assert.equal(await fx.isChecked(),false);
      await refresh(false);
    }else if(scenario==='revoke')revoked=true;
    else if(scenario==='attempt')attempt++;
    else if(scenario==='unchanged')await refresh(false);
    else {
      await chat.fill(note);
      assert.equal(await chat.inputValue(),note);
      if(fxRequired)assert.equal(await fx.isChecked(),false);
      if(!editing)await chat.fill('');
    }
    assert.deepEqual(writes,[]);
    gate.resolve();
    if(scenario==='revoke'){
      await panel.waitFor({state:'hidden'});
      assert.ok(revokedReads>0);
    }else if(scenario==='unchanged'){
      await id('feature-inspect-drawer').waitFor();
    }else{
      await page.locator('[data-testid="ai-draft-review-panel"] .feature-job').filter({hasText:'Review job'}).waitFor();
      if(scenario==='attempt')await page.locator('[data-testid="ai-history-btn"]:enabled').waitFor();
      else await id('review-interrupted').waitFor();
      assert.deepEqual(writes,[]);
      if(fxRequired){
        assert.equal(await fx.isChecked(),false);
        assert.ok(await confirm.isDisabled());
      }
      if(editing){
        assert.equal(await editor.inputValue(),local);
        assert.equal(await chat.inputValue(),note);
      }
      if(['save','duplicate-back'].includes(scenario)){
        await confirm.evaluate(el=>el.scrollIntoView({block:'center',behavior:'instant'}));
        assert.ok(await confirm.evaluate(el=>{
          const {left,top,width,height}=el.getBoundingClientRect();
          return el.contains(document.elementFromPoint(left+width/2,top+height/2));
        }),'confirm button covered');
        await page.screenshot({path:out+scenario+'-'+width+'.png',animations:'disabled'});
      }
      if(scenario==='input-back'){
        await fx.check();
        assert.ok(await confirm.isEnabled());
        await activate(confirm);
        await id('feature-inspect-drawer').waitFor();
      }
    }
    if(['input-back','unchanged'].includes(scenario)){
      assert.equal(writes.length,1);
      const [{method,path,body}]=writes;
      assert.deepEqual([method,path,body.expectedRevision,body.jobId,body.dryRunBackfill],
        ['POST','/features/draft/test/confirm',3,4,false]);
    }else assert.deepEqual(writes,[]);
    assert.deepEqual(errors,[]);
    assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
    console.log(width,scenario,'PASS',writes.length,'writes');
  }catch(error){
    console.error(width,scenario,errors,writes,(await page.locator('body').innerText()).slice(-400));
    throw error;
  }finally{gate.resolve();await ctx.close();}
}

const site=await startIsolatedUi('dist','R146');
let browser;
try{
  browser=await chromium.launch({channel:'msedge',headless:true,args:['--disable-background-networking','--disable-sync',
    '--disable-component-update','--disable-gpu','--renderer-process-limit=1',
    '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1']});
  for(const scenario of ['input-back','duplicate-back','save','validate','no-fx','attempt','revoke','unchanged']){
    for(const [width,lang] of [[1366,'en'],[375,'zh-TW']])await run(browser,site.origin,width,lang,scenario);
  }
}finally{await browser?.close();site.close();}
