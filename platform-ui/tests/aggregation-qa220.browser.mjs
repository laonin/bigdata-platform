// From platform-ui, with the installed offline Playwright package on NODE_PATH.
import assert from 'node:assert/strict';
import {createRequire} from 'node:module';
import {mkdirSync} from 'node:fs';
import {startIsolatedUi} from './ai-isolated.browser.mjs';

process.env.AI_TEST_EPHEMERAL='1';
const {chromium}=createRequire(import.meta.url)('playwright');
const before=process.argv.includes('before');
const dir='../target/qa222-shots/'+(before?'before-':'after-');
mkdirSync("../target/qa222-shots",{recursive:true});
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
const sources=[{id:11,datasourceCode:'kafka_fin_ledger_rt',datasourceType:'KAFKA',candidateDimensions:['user_id']},
  {id:22,datasourceCode:'hbase_rt_feature_store',datasourceType:'HBASE_SINK',tableName:'bdp_rt_feature_store'}]
  .map(x=>({...x,environmentId:1,status:'ACTIVE',physicalVerified:true}));
const job={id:143,environmentId:1,jobName:'QA 143',jobCode:'qa143',status:'RUNNING',activeAttemptId:1,
  attemptStatus:'RUNNING',datasourceIds:[11],sinkIds:[22],parallelism:1};

const site=await startIsolatedUi('dist','QA220-Aggregation');
let browser;
async function review(lang,width,manual=false){
  const oldName=manual?'手動 MAX 監控':'近3日每位用戶最大出金金額（逐筆折算 USD）';
  const newName=before||manual?oldName:oldName.replace('最大','最小');
  const oldCode=manual?'custom_max':code;
  const newCode=before||manual?oldCode:code.replace('_max_', '_min_');
  const names={featureCode:oldCode,featureName:oldName,naming:{
    automaticCode:!manual,nameTemplate:manual?null:'zh-TW',alignedFrom:null,
  }};
  let current={...currentDraft,coreLogicSummary:{...summary,...names}};
  const history={...session,currentDraft:current};
  const mobile=width===375;
  const ctx=await browser.newContext({viewport:{width,height:mobile?812:768},hasTouch:mobile,isMobile:mobile,serviceWorkers:'block'});
  const errors=[],edits=[];
  const pathDraft='/features/draft/'+currentDraft.draftId;
  const data={
    '/auth/me':{id:1,username:'owner',role:'ADMIN',permissions},
    '/environments':[{id:1,envCode:'default',envName:'QA',status:'ACTIVE'}],
    '/datasources':sources,'/ai/sessions':[history],'/ai/sessions/fixture':history,
    '/ai/status':{environmentId:1,enabled:false,reachable:false,modelAvailable:false,localOnly:true},
    '/clusters':[], '/cluster-plugins':[], '/auth/csrf':{},'/features':[], '/jobs':[job],
  };
  await ctx.addInitScript(lang=>{
    if (location.protocol !== 'http:' && location.protocol !== 'https:') return;
    localStorage.setItem('bdp.console.locale',lang);
  },lang);
  ctx.setDefaultTimeout(10000);
  ctx.on('page',p=>p.on('pageerror',e=>errors.push(e.message)));
  await ctx.route('**/*',r=>{
    const req=r.request(),url=new URL(req.url()),path=url.pathname.replace(/^\/api\/v1/,'');
    const ok=data=>r.fulfill({json:{success:true,data}});
    if(url.origin===site.origin){
      if(req.method()==='GET'){
        if(url.pathname==='/features'||url.pathname.startsWith('/assets/'))return r.continue();
        if(path===pathDraft)return ok(current);
        if(Object.hasOwn(data,path))return ok(data[path]);
      }
      if(req.method()==='POST' && path==='/features/validate')return ok({valid:true,violations:[]});
      if(req.method()==='PUT'&&path===pathDraft){
        const body=req.postDataJSON();
        edits.push(body);
        if(body.expectedRevision!==current.revision)return r.fulfill({status:409,json:{success:false,code:'DRAFT_REVISION_CONFLICT',message:'stale'}});
        current={...current,revision:current.revision+1,groovyScript:body.editedGroovyScript,pythonScript:body.editedPythonScript};
        const realtime=current.groovyScript.includes('getCurrentMin')?'MIN':'MAX';
        const declared=body.alignAggregation??'MAX';
        current={...current,scriptOrigin:'ADMIN_CUSTOM',coreLogicSummary:{...summary,...names,metricType:declared,accumulatorType:declared,
            ...(declared==='MIN'?{featureName:newName,featureCode:newCode,naming:{...names.naming,alignedFrom:'MAX'},
              formulaDescription:summary.formulaDescription.replace('MAX(', 'MIN(')}:{})},
          aggregationReview:{declared,realtime,suggestedName:newName,suggestedCode:newCode,offline:'MIN',conflict:declared!=='MIN',canAlign:declared!=='MIN'&&realtime==='MIN'}};
        return ok(current);
      }
    }
    errors.push(req.method()+' '+path);
    return r.abort();
  });
  async function press(el){
    await el.evaluate(n=>n.scrollIntoView({block:'center',behavior:'instant'}));
    if(mobile)await el.tap();else await el.press('Enter');
  }
  async function open(language){
    const page=await ctx.newPage();
    const id=name=>page.getByTestId(name);
    await page.goto(site.origin+'/features');
    await press(id('features-tab-ai'));await press(id('ai-history-btn'));await press(id('ai-history-item-fixture'));
    const panel=id('ai-draft-review-panel');
    await panel.waitFor();await press(page.locator('.ai-review-jump'));
    await id('ai-confirm-btn').locator('..').locator('input[type=checkbox]').check();
    await press(panel.getByRole('button',{name:new RegExp('^'+language)}).first());
    await press(panel.getByRole('button',{name:/Edit Code|編輯代碼|编辑代码|コードを編集/}));
    const text=panel.locator('textarea'),save=id('ai-confirm-btn');
    const store=async(status)=>{
      await page.locator('[data-testid="ai-confirm-btn"]:enabled').waitFor();
      const [res]=await Promise.all([page.waitForResponse(r=>r.request().method()==='PUT'),press(save)]);
      assert.equal(res.status(),status);
    };
    return {page,id,text,save,store};
  }
  try{
    const {page,id,text,save,store}=await open('Python');
    await text.fill('sql = """SELECT MIN(CASE WHEN ...) AS base_val"""');
    await store(200);
    const alert=id('aggregate-conflict');
    await alert.waitFor();
    assert.deepEqual(await alert.locator('dd').allTextContents(),['MAX','MAX','MIN']);
    const preview=save.locator('..').locator('input[type=checkbox]');
    assert(await preview.isChecked());
    assert(await save.isDisabled());
    await preview.uncheck();
    assert(await save.isDisabled());
    assert.equal(await id('ai-fx-consent').count(),0);
    assert.equal(await id('align-aggregation').count(),0);
    await alert.evaluate(n=>n.scrollIntoView({block:'center'}));
    assert(await alert.evaluate(n=>n.scrollWidth<=n.clientWidth+1));
    if(lang==='zh-TW') await page.screenshot({path:dir+width+'-blocked.png'});
    await preview.check();
    await press(id('ai-draft-review-panel').getByRole('button',{name:/^Groovy/}).first());
    await text.fill('return window.getCurrentMin()');
    await store(200);
    await id('align-aggregation').waitFor();
    assert.deepEqual(await alert.locator('dd').allTextContents(),['MAX','MIN','MIN']);
    assert(await save.isDisabled());
    assert.equal(edits[1].alignAggregation,undefined);
    if(!before){
      const preview=id('proposed-naming');
      assert((await preview.innerText()).includes(newName));
      assert((await preview.innerText()).includes(newCode));
      assert(await preview.evaluate(n=>n.scrollWidth<=n.clientWidth+1));
    }
    const [res]=await Promise.all([page.waitForResponse(r=>r.request().method()==='PUT'),press(id('align-aggregation'))]);
    assert.equal(res.status(),200);
    await alert.waitFor({state:'hidden'});
    assert.equal(edits[2].alignAggregation,'MIN');
    assert.equal(current.revision,4);
    const review=id('ai-draft-review-panel');
    const title=review.getByRole('heading').filter({hasText:newName}).first();
    await title.waitFor();
    assert((await review.innerText()).includes(newCode));
    if(!before){
      await id('aligned-naming').waitFor();
      assert.equal(await id('retained-naming').count(),manual?1:0);
      if(!manual)assert(!(await title.innerText()).includes('最大'));
    }
    assert.equal(await review.locator('.withdrawal-review').count(),0);
    if(lang==='zh-TW')await page.locator('.toast-enter').first().waitFor({state:'hidden'});
    await title.evaluate(n=>n.scrollIntoView({block:'center',behavior:'instant'}));
    if(lang==='zh-TW')await page.screenshot({path:dir+width+(manual?'-manual':'')+'-aligned.png'});
    assert(await save.isEnabled());
    await preview.uncheck();
    const consent=id('ai-fx-consent').locator('input');
    await consent.waitFor();
    assert(!await consent.isChecked());
    assert(await save.isDisabled());
    await consent.check();
    await page.locator('[data-testid="ai-confirm-btn"]:enabled').waitFor();
    if(!before&&!manual){
      // The same visible name is advisory. The revised code, not the former code, blocks registration.
      const duplicate={...common,featureName:newName,featureCode:oldCode,id:71,version:1,metricType:'MAX',status:0};
      for(const kind of ['name','code']){
        data['/features']=[{...duplicate,featureCode:kind==='name'?oldCode:newCode}];
        await press(id('ai-list-refresh'));
        await page.locator('[data-testid="ai-list-check"][data-state="'+kind+'"]').waitFor();
        assert(!await consent.isChecked()); // A refreshed list requires a fresh FX acknowledgement.
        await consent.check();
        assert.equal(await save.isDisabled(),kind==='code');
      }
      await press(id('ai-list-compare'));
      const dialog=id('ai-list-dialog');
      await dialog.waitFor();
      assert((await dialog.innerText()).includes(newCode));
      if(lang==='zh-TW')await page.screenshot({path:dir+width+'-duplicate.png'});
      await page.keyboard.press('Escape');
      await dialog.waitFor({state:'hidden'});
    }
    assert.deepEqual(edits.map(e=>e.expectedRevision),[1,2,3]);
    assert.deepEqual(errors,[]);
    console.log(lang,width,'PUT',edits.map(e=>e.expectedRevision),'last revision',current.revision,'zero confirms');
  }catch(e){console.log(errors);throw e}finally{await ctx.close()}
}
try{
  browser=await chromium.launch({channel:'msedge',headless:true,args:['--disable-background-networking','--disable-gpu','--disable-component-update','--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1','--renderer-process-limit=1']});
  for(const lang of (before?['zh-TW']:['zh-TW','zh-CN','en','ja']))for(const width of [375,1366])await review(lang,width);
  if(!before)await review('zh-TW',375,true);
}finally{await browser?.close();site.close()}
