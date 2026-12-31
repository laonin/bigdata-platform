// From platform-ui, with the installed offline Playwright package on NODE_PATH.
import assert from 'node:assert/strict';
import {createRequire} from 'node:module';
import {mkdirSync} from 'node:fs';
import {startIsolatedUi} from './ai-isolated.browser.mjs';

process.env.AI_TEST_EPHEMERAL='1';
const {chromium}=createRequire(import.meta.url)('playwright');
const before=process.argv.includes('--before');
const dir='../target/qa216-scripts-shots/';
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
const sources=[{id:11,datasourceCode:'kafka_fin_ledger_rt',datasourceType:'KAFKA',candidateDimensions:['user_id']},
  {id:22,datasourceCode:'hbase_rt_feature_store',datasourceType:'HBASE_SINK',tableName:'bdp_rt_feature_store'}]
  .map(x=>({...x,environmentId:1,status:'ACTIVE',physicalVerified:true}));
const job={id:143,environmentId:1,jobName:'QA 143',jobCode:'qa143',status:'RUNNING',activeAttemptId:1,
  attemptStatus:'RUNNING',datasourceIds:[11],sinkIds:[22],parallelism:1};

const site=await startIsolatedUi('dist','QA216-Scripts');
let browser;
async function review(lang,width){
  const mobile=width===375;
  const ctx=await browser.newContext({viewport:{width,height:mobile?812:768},hasTouch:mobile,isMobile:mobile,serviceWorkers:'block'});
  const errors=[],edits=[];
  const pathDraft='/features/draft/'+currentDraft.draftId;
  const data={
    '/auth/me':{id:1,username:'owner',role:'ADMIN',permissions},
    '/environments':[{id:1,envCode:'default',envName:'QA',status:'ACTIVE'}],
    '/datasources':sources,'/ai/sessions':[session],'/ai/sessions/fixture':session,
    '/ai/status':{environmentId:1,enabled:false,reachable:false,modelAvailable:false,localOnly:true},
    '/clusters':[], '/cluster-plugins':[], '/auth/csrf':{},'/features':[], '/jobs':[job],
  };
  let current=currentDraft;
  await ctx.addInitScript(lang=>{
    if (location.protocol !== 'http:' && location.protocol !== 'https:') return;
    localStorage.setItem('bdp.console.locale',lang);
    window.copies=[];
    Object.defineProperty(navigator,'clipboard',{value:{writeText:async text=>{
      if(window.denyCopy)throw new Error('blocked');
      window.copies.push(text);
    }}});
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
      if(req.method()==='PUT'&&path===pathDraft){
        const body=req.postDataJSON();
        edits.push(body);
        if(body.expectedRevision!==current.revision)return r.fulfill({status:409,json:{success:false,code:'DRAFT_REVISION_CONFLICT',message:'stale'}});
        current={...current,revision:current.revision+1,groovyScript:body.editedGroovyScript,pythonScript:body.editedPythonScript};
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
    const a=await open('Groovy'),b=await open('Python');
    const local=currentDraft.pythonScript+'\n# B · 只在本機\n',remote=currentDraft.groovyScript+'\n// A · r2';
    await a.text.fill(remote);await b.text.fill(local);
    await a.store(200);
    assert.equal(current.revision,2);
    assert.equal(current.pythonScript,currentDraft.pythonScript);
    await b.store(409);
    const {id,page,text,save}=b;
    const conflict=id('draft-conflict');
    await press(id('draft-read-latest'));await id('draft-use-latest').waitFor();
    assert.equal(await text.inputValue(),local);assert(await save.isDisabled());
    if(before){
      await press(conflict.locator('summary'));
      const pre=conflict.locator('pre');
      assert.equal(await pre.textContent(),remote+'\n'+currentDraft.pythonScript);
    }else{
      const g=id('revision-Groovy'),p=id('revision-Python');
      assert.equal(await g.getAttribute('data-change'),'remote');
      assert.equal(await p.getAttribute('data-change'),'local');
      await press(p.locator('summary'));
      await p.locator('mark').first().waitFor();
      assert.equal(await p.locator('pre').first().textContent(),local);
      assert.equal(await p.locator('pre').last().textContent(),currentDraft.pythonScript);
      assert.deepEqual(await page.evaluate(()=>window.copies),[]);
      const copy=p.locator('button');
      await page.evaluate(()=>{window.denyCopy=true});
      await press(copy);await p.getByRole('alert').waitFor();
      assert.deepEqual(await page.evaluate(()=>window.copies),[]);
      await page.evaluate(()=>{window.denyCopy=false});
      await press(copy);await p.getByRole('status').waitFor();
      assert.deepEqual(await page.evaluate(()=>window.copies),[local]);
      assert.equal(await text.inputValue(),local);
      assert.equal(current.revision,2);
      assert(await save.isDisabled());
    }
    await conflict.evaluate(n=>n.scrollIntoView({block:'center',behavior:'instant'}));
    await page.screenshot({path:dir+(before?'before':'after')+'-'+lang+'-'+width+'.png',animations:'disabled'});
    assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
    assert.deepEqual(edits.map(e=>e.expectedRevision),[1,1]);
    await press(id('draft-use-latest'));
    await conflict.waitFor({state:'hidden'});
    assert.equal(edits.length,2);
    assert(await save.locator('..').locator('input[type=checkbox]').isChecked());
    if(!before){
      await press(page.getByRole('button',{name:/^Python/}).first());
      assert.equal(await text.inputValue(),currentDraft.pythonScript);
      await text.fill(await page.evaluate(()=>window.copies[0]));
      await b.store(200);
      assert.deepEqual(edits.map(e=>e.expectedRevision),[1,1,2]);
      assert.equal(current.revision,3);assert.equal(current.groovyScript,remote);assert.equal(current.pythonScript,local);
      assert(await save.locator('..').locator('input[type=checkbox]').isChecked());
    }
    assert.deepEqual(errors,[]);
    console.log(lang,width,'PUT',edits.map(e=>e.expectedRevision),'last revision',current.revision,'zero confirms');
  }catch(e){console.log(errors);throw e}finally{await ctx.close()}
}
try{
  browser=await chromium.launch({channel:'msedge',headless:true,args:['--disable-background-networking','--disable-gpu']});
  for(const lang of before?['zh-TW']:['zh-TW','zh-CN','en','ja'])for(const width of [375,1366])await review(lang,width);
}finally{await browser?.close();site.close()}
