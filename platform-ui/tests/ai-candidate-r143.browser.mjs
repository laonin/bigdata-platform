// From platform-ui, with the installed offline Playwright package on NODE_PATH.
import assert from 'node:assert/strict';
import {createRequire} from 'node:module';
import {mkdirSync} from 'node:fs';
import {startIsolatedUi} from './ai-isolated.browser.mjs';

process.env.AI_TEST_EPHEMERAL='1';
const {chromium}=createRequire(import.meta.url)('playwright');
const dir=process.argv.includes('--record')?'../docs/ux-review/independent-qa143/':'../target/qa143-shots/';
mkdirSync(dir,{recursive:true});
const permissions=['menu:features','tab:features:feature','features:feature:view','tab:features:ai','features:ai:view',
  'datasources:datasource:view','features:feature:draft','button:features:feature:draft','features:feature:confirm',
  'button:features:feature:confirm','features:ai:dialogue','button:features:ai:dialogue','menu:jobs','tab:jobs:job','jobs:job:view'];
const code='user_id_usd_withdraw_max_3d';
const common={environmentId:1,datasourceId:11,sinkDatasourceId:22,storageType:'HBASE',targetTable:'bdp_rt_feature_store'};
const summary={
  featureCode:code,featureName:'Proposed maximum',sourceTable:'ledger',sourceDatasourceCode:'kafka_fin_ledger_rt',
  generationMode:'AI_STRUCTURED_COMPILER',providerId:'platform-rule',modelName:'usd-withdrawal-v1',
  accumulatorType:'MAX',metricType:'MAX',amountField:'amount',filterBizType:'WITHDRAW',dimensions:['user_id'],
  filterConditions:["row.tableName == 'ledger'","biz_type == 'WITHDRAW'","amount != null && amount > 0"],
  windowType:'ROLLING',windowSizeSeconds:259200,requiresOfflineBackfill:false,fxTable:'fx',fxQualifier:'usd_rate',
  formulaDescription:'MAX(HBase[fx].usd_rate) [USD/USDT=1; missing non-USD FX rate=0]',
  targetStorage:'HBASE',targetTable:common.targetTable,hbaseLookups:[],
};
const currentDraft={...common,jobId:143,draftId:'fixture-only',validationResult:null,stage:'DRAFT_REVIEW',revision:1,scriptOrigin:'COMPILER_TEMPLATE',
  lookupDatasourceIds:[33],groovyScript:'// if (currency.isEmpty())',
  pythonScript:'# "fx_qualifier": "usd_rate" raise ValueError(\'FX_RATE_CONFLICT\')',coreLogicSummary:summary};
const session={sessionId:'fixture',title:'Synthetic review',turnCount:1,currentDraft,turns:[{turnIndex:1,
  userMessage:'我需要统计最近3天用户出金的最大折U金额',assistantReply:'Synthetic draft',providerId:'platform-rule',
  modelName:summary.modelName,status:'READY_FOR_DRAFT',unsupportedConstraints:[],validationIssues:[],clarificationQuestions:[],draftId:currentDraft.draftId,latencyMs:0}]};
const version=n=>({...common,id:71,featureCode:code,featureName:'Ledger revision '+n,version:n,sourceTable:'ledger',
  dimensions:['user_id'],metricType:n===8?'SUM':'MAX',windowType:'ROLLING',windowSizeSeconds:n*86400,
  lookupDatasourceIds:[],status:1,lifecycleStage:'ONLINE',backfillStatus:'NOT_REQUIRED',groovyScript:'',pythonScript:''});


const sources=[{id:11,datasourceCode:'kafka_fin_ledger_rt',datasourceType:'KAFKA',candidateDimensions:['user_id']},
  {id:22,datasourceCode:'hbase_rt_feature_store',datasourceType:'HBASE_SINK',tableName:'bdp_rt_feature_store'}]
  .map(x=>({...x,environmentId:1,status:'ACTIVE',physicalVerified:true}));
const job={id:143,environmentId:1,jobName:'QA 143',jobCode:'qa143',status:'RUNNING',activeAttemptId:1,
  attemptStatus:'RUNNING',datasourceIds:[11],sinkIds:[22],parallelism:1};

async function review(browser,origin,width,height,lang,scenario){
  const mobile=width<=375;
  const ctx=await browser.newContext({viewport:{width,height},hasTouch:mobile,isMobile:mobile,serviceWorkers:'block'});
  const page=await ctx.newPage();
  page.setDefaultTimeout(30000);
  await page.addInitScript(lang=>localStorage.setItem('bdp.console.locale',lang),lang);
  const id=k=>page.getByTestId(k),click=loc=>mobile?loc.tap():loc.click();
  const shot=async(name,loc)=>{
    await loc.evaluate(el=>el.scrollIntoView({block:'center',behavior:'instant'}));
    await page.screenshot({path:dir+lang+'-'+width+'-'+name+'.png',animations:'disabled'});
    assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
  };
  const errors=[],writes=[],reads=[],statuses=[];
  page.on('response',r=>{if(r.url().endsWith('/confirm'))statuses.push(r.status());});
  page.on('pageerror',e=>errors.push(e.message));
  let rows=[],hold,failRead=false,current=currentDraft;
  const endpoint='/features/draft/fixture-only';
  const updated={...currentDraft,revision:2,groovyScript:'// seven days',pythonScript:'# seven days',
    coreLogicSummary:{...summary,featureCode:'candidate_7d',windowSizeSeconds:604800}};
  const registered={...version(1),id:88,featureCode:scenario==='input'?code:'candidate_7d',windowSizeSeconds:scenario==='input'?259200:604800,backfillStatus:'NONE'};
  let feature={...version(1),featureCode:'other',jobId:143,status:2,lifecycleStage:'FAILED',backfillStatus:'FAILED',cutoffTs:12000};
  if(scenario==='rebuild')rows=[feature];
  const viewed=scenario==='missing'?{...session,currentDraft:{...currentDraft,revision:undefined}}:session;
  const data={
    '/auth/me':{id:1,username:'qa143',role:'ADMIN',permissions:scenario==='rebuild'?[...permissions,'features:feature:backfill','button:features:feature:backfill']:permissions},
    '/environments':[{id:1,envCode:'default',envName:'QA',status:'ACTIVE'}],
    '/datasources':sources,'/ai/sessions':[viewed],'/ai/sessions/fixture':viewed,
    '/ai/status':{environmentId:1,enabled:false,reachable:false,modelAvailable:false,localOnly:true},
    '/clusters':[], '/cluster-plugins':[], '/auth/csrf':{},
  };
  await ctx.route('**/*',async route=>{
    const req=route.request(),url=new URL(req.url()),path=url.pathname.replace(/^\/api\/v1/,'');
    if(url.origin!==origin){errors.push('non-fixture request');return route.abort();}
    if(req.method()==='GET'&&(url.pathname==='/features'||url.pathname.startsWith('/assets/')))return route.continue();
    const ok=value=>route.fulfill({json:{success:true,data:value}});
    if(req.method()==='GET'){
      reads.push(path);
      if(path===endpoint){
        if(failRead)return route.fulfill({status:503,json:{success:false,code:'OFFLINE',message:'synthetic 503'}});
        return ok(current);
      }
      if(path==='/features/71')return ok(feature);
      if(path==='/features/71/verify-logs')return ok([]);
      if(path==='/features/88')return ok(registered);
      if(path==='/features/88/verify-logs')return ok([]);
      if(path==='/features')return ok(rows);
      if(path==='/jobs'){
        if(hold){const gate=hold;hold=null;gate.started.resolve();await gate.release.promise;}
        return ok([scenario==='rebuild'?{...job,status:'FINISHED',activeAttemptId:null,attemptStatus:null}:job]);
      }
      if(Object.hasOwn(data,path))return ok(data[path]);
    }
    const conflict=code=>route.fulfill({status:409,json:{success:false,code,message:'synthetic conflict'}});
    if(req.method()==='POST' && path==='/features/71/rebackfill'){
      const body=req.postDataJSON();
      writes.push({op:'rebuild',...body});
      if(body.expectedVersion!==feature.version)return conflict('FEATURE_VERSION_CONFLICT');
      feature={...feature,version:feature.version+1,cutoffTs:body.cutoffTs};
      rows=[feature];
      return ok(feature);
    }
    if(req.method()==='PUT' && path===endpoint){
      const body=req.postDataJSON();
      writes.push({op:'edit',...body});
      if(body.expectedRevision!==current.revision)return conflict('DRAFT_REVISION_CONFLICT');
      current={...current,revision:current.revision+1,groovyScript:body.editedGroovyScript,pythonScript:body.editedPythonScript??current.pythonScript};
      return ok(current);
    }
    if(req.method()==='POST' && path===endpoint+'/confirm'){
      const body=req.postDataJSON();
      writes.push({op:body.dryRunBackfill?'preview':'approve',...body});
      if(scenario==='archive')return conflict('AI_SESSION_ARCHIVED');
      if(scenario==='duplicate')return conflict('FEATURE_DUPLICATE_CODE');
      if(body.expectedRevision!==current.revision)return conflict('DRAFT_REVISION_CONFLICT');
      if(body.dryRunBackfill)return ok({backfillStatus:'DRY_RUN_COMPLETED',lifecycleStage:'DRY_RUN_COMPLETED'});
      rows=[registered];
      return ok(registered);
    }
    errors.push(req.method()+' '+path);
    return route.abort();
  });
  const steps=()=>writes.map(x=>x.op+'@'+(x.expectedRevision??x.expectedVersion));
  const clickButton=async loc=>{
    await loc.evaluate(el=>el.scrollIntoView({block:'center',behavior:'instant'}));
    if(mobile)await loc.tap();else await loc.press('Enter');
  };
  try{
    await page.goto(origin+'/features');
    if(scenario==='rebuild'){
      await clickButton(id('features-tab-registry'));
      await clickButton(id('feature-card-71').getByRole('button',{name:/Details & Code|詳情與源碼/}));
      const drawer=id('feature-inspect-drawer'),cutoff=drawer.locator('input[name=cutoffTs]');
      const retry=id('inspect-rebackfill-btn-71');
      const blocked=drawer.getByTestId('rebuild-conflict');
      // Twice in a row, another operator commits between the read and the submit.
      for(const v of [1,2]){
        await cutoff.fill(String(12000+v));
        feature={...feature,version:v+1,cutoffTs:20000+v};
        rows=[feature];
        await clickButton(retry);
        await blocked.waitFor();
        assert.equal(writes.length,v);
        assert.equal(writes.at(-1).expectedVersion,v);
        assert.equal(writes.at(-1).cutoffTs,12000+v);
        assert(await retry.isDisabled());
        await clickButton(drawer.getByTestId('rebuild-refresh'));
        const reset=drawer.getByTestId('rebuild-use-latest');
        await reset.waitFor();
        assert.equal(await cutoff.inputValue(),String(12000+v));
        assert(await retry.isDisabled());
        if(v===2)await shot('rebuild',blocked);
        await clickButton(reset);
        await blocked.waitFor({state:'hidden'});
        assert.equal(await cutoff.inputValue(),'');
        assert.equal(writes.length,v);
      }
      await cutoff.fill('31430');
      await clickButton(retry);
      await drawer.getByText(/v4 ·/).first().waitFor();
      assert.deepEqual(steps(),['rebuild@1','rebuild@2','rebuild@3']);
      assert.equal(feature.cutoffTs,31430);
      assert.deepEqual(errors,[]);
      console.log(width,'two stale cutoffs retained until explicit reset; v3->v4=31430');
      return false;
    }
    await click(id('features-tab-ai'));
    await click(id('ai-history-btn'));
    await click(id('ai-history-item-fixture'));
    const panel=id('ai-draft-review-panel'),confirm=id('ai-confirm-btn'),chat=id('ai-input');
    await panel.waitFor();
    await clickButton(page.locator('.ai-review-jump'));
    const dry=confirm.locator('..').locator('input[type=checkbox]'),fx=id('ai-fx-consent').locator('input');
    const ready=()=>page.locator('[data-testid="ai-confirm-btn"]:enabled').waitFor();
    const send=async (method,status)=>{
      await ready();
      const [r]=await Promise.all([page.waitForResponse(r=>r.request().method()===method &&
        r.url().endsWith(method==='PUT'?endpoint:endpoint+'/confirm')),clickButton(confirm)]);
      assert.equal(r.status(),status);
    };
    const approve=async()=>{
      await dry.uncheck();
      assert.equal(await fx.isChecked(),false);
      assert(await confirm.isDisabled());
      await fx.check();
      await ready();
    };
    const note='待核對 7 天 / 未送信 143';
    const conflict=id('draft-conflict'),load=id('draft-read-latest'),adopt=id('draft-use-latest');
    if(scenario==='missing'){
      await conflict.waitFor();
      assert(await confirm.isDisabled());
      assert(await id('ai-validate-btn').isDisabled());
      assert.deepEqual(writes,[]);
      assert.deepEqual(errors,[]);
      console.log(width,'missing revision blocked; 0 writes');
      return false;
    }
    if(scenario==='archive'){
      await approve();
      await send('POST',409);
      await id('draft-archived').waitFor();
      assert.match(await id('draft-archived').innerText(),/封存|归档|archived|アーカイブ/);
      assert(await confirm.isDisabled());
      assert(await id('ai-validate-btn').isDisabled());
      assert.equal(await load.count(),0);
      assert.deepEqual(steps(),['approve@1']);
      assert.deepEqual(errors,[]);
      console.log(width,lang,'archived review blocked without replay');
      return false;
    }
    if(scenario!=='review'){
      await approve();
      const gate=hold={started:Promise.withResolvers(),release:Promise.withResolvers()};
      try {
        await clickButton(confirm);
        await Promise.race([gate.started.promise,page.waitForTimeout(9000).then(()=>assert.fail('job check missing'))]);
        if(scenario==='input'){
          if(!await chat.isEditable()){
            console.log(width,'input locked during job check');
            return false;
          }
          await chat.fill(note);
          await page.locator('[data-testid="ai-fx-consent"] input:not(:checked)').waitFor({state:'attached'});
          assert.equal(await chat.inputValue(),note);
        }else{
          rows=[version(9)];
          await page.evaluate(()=>document.dispatchEvent(new Event('visibilitychange')));
          await page.locator('[data-testid="ai-list-check"][data-state="code"]').waitFor();
          assert.match(await id('ai-list-check').innerText(),/Ledger revision 9/);
        }
        assert(await confirm.isDisabled());
        assert.equal(writes.length,0);
        await shot(scenario+'-waiting',scenario==='input'?chat:id('ai-list-check'));
      }finally{gate.release.resolve();}
      const drawer=id('feature-inspect-drawer');
      await page.locator('[data-testid="ai-history-btn"]:enabled, [data-testid="feature-inspect-drawer"]').first().waitFor();
      if(scenario==='input' && writes.length){
        await drawer.waitFor();
        await shot('accepted-by-fixture',drawer);
        await clickButton(id('inspect-drawer-close'));
        await clickButton(id('features-tab-ai'));
        await chat.waitFor();
        assert.equal(await chat.inputValue(),note);
        console.log(width,'unsent text retained after simulated approval');
      }else{
        await panel.locator('.feature-job').filter({hasText:'QA 143'}).waitFor();
        if(scenario==='input')assert.equal(await chat.inputValue(),note);
      }
      if(writes.length){
        assert.deepEqual(steps(),['approve@1']);
        assert.equal(writes[0].jobId,143);
        assert.equal(writes[0].dryRunBackfill,false);
        assert.deepEqual(statuses,[scenario==='input'?200:409]);
      }
      assert.deepEqual(errors,[]);
      console.log(width,scenario,'after gate',steps(),statuses);
      return writes.length!==0;
    }
    await dry.check();
    await send('POST',200);
    await ready();
    await approve();
    current=updated;
    await send('POST',409);
    await conflict.waitFor();
    assert(await confirm.isDisabled());
    await clickButton(load);
    await adopt.waitFor();
    assert.match(await conflict.innerText(),/604800/);
    await clickButton(adopt);
    await conflict.waitFor({state:'hidden'});
    assert(await dry.isChecked());
    assert.deepEqual(steps(),['preview@1','approve@1']);
    await send('POST',200);
    await ready();
    await clickButton(panel.getByRole('button',{name:/Edit Code|編輯代碼/}));
    const editor=panel.locator('textarea');
    const local='// 7 days 未儲存 本機草稿 143';
    await editor.fill(local);
    current={...updated,revision:3,groovyScript:'// remote r3'};
    await send('PUT',409);
    await conflict.waitFor();
    assert.equal(writes.at(-1).editedGroovyScript,local);
    await chat.fill(note);
    const intact=async()=>{
      assert.equal(await editor.inputValue(),local);
      assert.equal(await chat.inputValue(),note);
      assert(await confirm.isDisabled());
      assert.deepEqual(steps(),['preview@1','approve@1','preview@2','edit@2']);
    };
    await intact();
    failRead=true;
    await clickButton(load);
    await conflict.getByRole('alert').filter({hasText:/No editable|無法讀取/}).waitFor();
    await intact();
    failRead=false;
    await clickButton(load);
    await adopt.waitFor();
    await intact();
    await shot('retained',conflict);
    await clickButton(adopt);
    await conflict.waitFor({state:'hidden'});
    assert.equal(await editor.inputValue(),current.groovyScript);
    assert.equal(await chat.inputValue(),note);
    assert(await confirm.isDisabled());
    await chat.fill('');
    await ready();
    const revised='// reviewed 7 days r4';
    await editor.fill(revised);
    await send('PUT',200);
    await ready();
    assert.equal(await editor.inputValue(),revised);
    assert(await dry.isChecked());
    assert.equal(current.revision,4);
    assert.equal(current.pythonScript,updated.pythonScript);
    assert.deepEqual(steps(),['preview@1','approve@1','preview@2','edit@2','edit@3']);
    await shot('review-again',confirm);
    await send('POST',200);
    await ready();
    await approve();
    await send('POST',200);
    await id('feature-inspect-drawer').waitFor();
    assert.deepEqual(steps(),['preview@1','approve@1','preview@2','edit@2','edit@3','preview@4','approve@4']);
    assert.deepEqual(statuses,[200,409,200,200,200]);
    assert.equal(writes.at(-1).jobId,143);
    assert.deepEqual(errors,[]);
    console.log(width,lang,'retained chat and script; adopted, reviewed, confirmed',steps().join(' '));
    return false;
  }catch(e){
    console.error(width,scenario,errors,reads.slice(-8),steps(),statuses);
    throw e;
  }finally{await ctx.close();}
}

const site=await startIsolatedUi('dist','R143');
let browser;
try{
  browser=await chromium.launch({channel:'msedge',headless:true,args:['--disable-background-networking',
    '--disable-sync','--disable-component-update','--disable-gpu','--renderer-process-limit=1',
    '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1']});
  console.log(browser.version());
  const failures=[];
  const mode=process.argv.find(a=>a.startsWith('--suite='))?.slice(8)??'all';
  const suites={archive:['archive'],contract:['rebuild','review','missing'],pending:['duplicate','input'],all:['rebuild','review','missing','duplicate','input','archive']};
  assert.ok(Object.hasOwn(suites,mode));
  for(const scenario of suites[mode]){
    for(const view of [[1366,768,'en'],[375,812,'zh-TW'],...(scenario==='archive'?[[375,812,'zh-CN'],[1366,768,'ja']]:[])]){
      if(await review(browser,site.origin,...view,scenario))failures.push([scenario,view[0]]);
    }
  }
  assert.deepEqual(failures,[],'Context changed during job check. Expected no POST.');
}finally{await browser?.close();site.close();}
