import assert from 'node:assert/strict';
import {isolated} from './lab.mjs';

const phase=process.argv[2]||'after';
assert.ok(['before','after'].includes(phase));
const before=phase==='before';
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
const currentDraft={...common,jobId:9,draftId:'fixture-only',validationResult:null,stage:'DRAFT_REVIEW',revision:1,scriptOrigin:'COMPILER_TEMPLATE',
  lookupDatasourceIds:[33],groovyScript:'// if (currency.isEmpty())',
  pythonScript:'# "fx_qualifier": "usd_rate" raise ValueError(\'FX_RATE_CONFLICT\')',coreLogicSummary:summary};
const session={sessionId:'fixture',title:'Synthetic review',turnCount:1,currentDraft,turns:[{turnIndex:1,
  userMessage:'我需要统计最近3天用户出金的最大折U金额',assistantReply:'Synthetic draft',providerId:'platform-rule',
  modelName:summary.modelName,status:'READY_FOR_DRAFT',unsupportedConstraints:[],validationIssues:[],clarificationQuestions:[],draftId:currentDraft.draftId,latencyMs:0}]};
const version=n=>({...common,id:71,featureCode:code,featureName:'Ledger revision '+n,version:n,sourceTable:'ledger',
  dimensions:['user_id'],metricType:n===8?'SUM':'MAX',windowType:'ROLLING',windowSizeSeconds:n*86400,
  lookupDatasourceIds:[],status:1,lifecycleStage:'ONLINE',backfillStatus:'NOT_REQUIRED',groovyScript:'',pythonScript:''});

await isolated(phase,async({get,activate,open,page,shot,width})=>{
  const writes=[];
  let failRead=false;
  let current=currentDraft;
  const updated={...currentDraft,revision:2,groovyScript:'// reviewed 7 days',pythonScript:'# reviewed 7 days',
    coreLogicSummary:{...summary,featureCode:'candidate_7d',windowSizeSeconds:604800}};
  let feature={...version(1),featureCode:'other',jobId:9,status:2,lifecycleStage:'FAILED',backfillStatus:'FAILED',cutoffTs:12345};
  const next={...feature,version:2,cutoffTs:23456};
  let routeDraft='/features/draft/'+currentDraft.draftId;
  const conflict=(route,code)=>route.fulfill({status:409,json:{success:false,code,message:'QA_INTERNAL'}});
  await open(({path,ok})=>ok(path==='/ai/sessions'?[session]:session),11,22,false,{
    async catalog({path,req,route,ok}){
      const body=req.postDataJSON()||{};
      if(req.method()==='GET'){
        if(path==='/features')return ok([feature]);
        if(path.endsWith('/verify-logs'))return ok([]);
        if(path==='/features/71')return ok(feature);
        if(path===routeDraft){
          if(failRead)return route.fulfill({status:503,json:{success:false,code:'TEMPORARY',message:'QA_INTERNAL'}});
          return ok(current);
        }
      }
      if(path==='/features/draft')return ok(current);
      if(path==='/features/validate')return ok({valid:true,violations:[]});
      writes.push({path,revision:body.expectedRevision,version:body.expectedVersion,dry:body.dryRunBackfill,cutoff:body.cutoffTs});
      if(path===routeDraft){
        if(body.expectedRevision!==current.revision && !before)return conflict(route,'DRAFT_REVISION_CONFLICT');
        current={...current,groovyScript:body.editedGroovyScript,revision:current.revision+1};
        return ok(current);
      }
      if(path===routeDraft+'/confirm'){
        if(body.expectedRevision!==current.revision && !before)return conflict(route,'DRAFT_REVISION_CONFLICT');
        if(body.dryRunBackfill)return ok({backfillStatus:'DRY_RUN_COMPLETED'});
        const row={...version(1),id:88,featureCode:current.coreLogicSummary.featureCode,windowSizeSeconds:current.coreLogicSummary.windowSizeSeconds,backfillStatus:'NONE'};
        return ok(row);
      }
      if(path==='/features/71/rebackfill'){
        if(body.expectedVersion!==feature.version && !before)return conflict(route,'FEATURE_VERSION_CONFLICT');
        feature={...feature,version:feature.version+1,cutoffTs:body.cutoffTs};
        return ok(feature);
      }
      writes.push({unexpected:path});return route.abort();
    }
  });
  const panel=get('ai-draft-review-panel'),confirm=get('ai-confirm-btn');
  const click=async el=>{
    if(width>375)return el.press('Enter');
    await el.evaluate(x=>x.scrollIntoView({block:'center',behavior:'instant'}));
    await page.waitForTimeout(240);
    await activate(el);
  };

  const capture=async(el,name)=>{
    if(['retain','conflict','manual'].includes(name))await page.waitForTimeout(4100);
    await el.evaluate(x=>x.scrollIntoView({block:'center'}));
    await shot(name);
  };
  await panel.waitFor();
  await activate(page.locator('.ai-review-jump'));
  const dry=confirm.locator('..').locator('input[type=checkbox]');
  await activate(dry);
  await capture(confirm,'review');
  const submit=async button=>{
    await button.evaluate(el=>el.scrollIntoView({block:'center',behavior:'instant'}));
    await page.waitForTimeout(260);
    assert(await button.isEnabled());
    await Promise.all([page.waitForResponse(r=>r.url().endsWith('/confirm')),click(button)]);
    await page.waitForTimeout(260);
  };
  await submit(confirm);
  assert.equal(writes.at(-1).dry,true);
  assert.equal(writes.at(-1).revision,before?undefined:1);
  current=updated;
  await activate(dry);
  await activate(get('ai-fx-consent').locator('input'));
  await submit(confirm);
  assert.equal(writes.at(-1).dry,false);
  assert.equal(writes.at(-1).revision,before?undefined:1);
  if(before){
    await panel.waitFor({state:'hidden'});
    await shot('accepted');
    assert.equal(writes.length,2);
    console.log(width,'stale accepted',writes.map(x=>[x.path,x.revision]));
    return;
  }
  const conflictBox=get('draft-conflict');
  await conflictBox.waitFor();
  assert(await confirm.isDisabled());
  assert.equal(writes.length,2);
  await capture(conflictBox,'conflict');
  await click(get('draft-read-latest'));
  await get('draft-use-latest').waitFor();
  assert.match(await conflictBox.innerText(),/604800/);
  assert.equal(writes.length,2);
  await click(get('draft-use-latest'));
  await conflictBox.waitFor({state:'hidden'});
  assert(await dry.isChecked());
  await submit(confirm);
  assert.equal(writes.at(-1).revision,2);
  assert.equal(writes.at(-1).dry,true);
  await capture(confirm,'rechecked');

  const edit=async (host,value)=>{
    await click(host.getByRole('button',{name:/Edit Code|編輯代碼/}));
    const code=host.locator('textarea');
    await code.fill(value);
    return code;
  };
  const note='// unsaved local 3-day rule';
  const codeInput=await edit(panel,note);
  current={...updated,revision:3};
  await click(get('ai-validate-btn'));
  await conflictBox.waitFor();
  assert.equal(writes.at(-1).revision,2);
  assert.equal(writes.length,4);
  assert.equal(await codeInput.inputValue(),note);
  assert(await confirm.isDisabled());
  failRead=true;
  await click(get('draft-read-latest'));
  await conflictBox.getByRole('alert').filter({hasText:/No editable|無法讀取/}).waitFor();
  assert.equal(await codeInput.inputValue(),note);
  assert.equal(writes.length,4);
  failRead=false;
  await click(get('draft-read-latest'));
  await get('draft-use-latest').waitFor();
  assert.equal(await codeInput.inputValue(),note);
  assert.doesNotMatch(await panel.innerText(),/QA_INTERNAL/);
  await capture(conflictBox,'retain');
  await click(get('draft-use-latest'));
  await conflictBox.waitFor({state:'hidden'});
  assert.equal(writes.length,4);
  assert.equal(await codeInput.inputValue(),updated.groovyScript);
  await codeInput.fill('// local correction');
  await Promise.all([page.waitForResponse(r=>r.request().method()==='PUT'),click(confirm)]);
  await page.waitForFunction(()=>!document.querySelector('[data-testid="ai-confirm-btn"]')?.disabled);
  assert.equal(writes.length,5);
  assert.equal(writes.at(-1).path,routeDraft);
  assert.equal(writes.at(-1).revision,3);
  await submit(confirm);
  assert.equal(writes.at(-1).revision,4);
  assert.equal(writes.at(-1).dry,true);
  await activate(dry);
  await activate(get('ai-fx-consent').locator('input'));
  await submit(confirm);
  assert.equal(writes.at(-1).revision,4);
  assert.equal(writes.at(-1).dry,false);
  await get('feature-inspect-drawer').waitFor();
  await click(get('inspect-drawer-close'));

  await click(get('features-tab-studio'));
  await page.locator('#rule-prompt').fill('Count events by user_id over 3 days');
  current={...currentDraft,draftId:'manual',coreLogicSummary:{...summary,providerId:'template',generationMode:'TEMPLATE'}};
  routeDraft='/features/draft/manual';
  await click(get('studio-generate-btn'));
  const manual=page.locator('#manual-review'), approve=get('studio-confirm-btn');
  await manual.waitFor();
  const script=await edit(manual,note);
  const toggle=approve.locator('..').locator('input[type=checkbox]');
  if(!await toggle.isChecked())await activate(toggle);
  await Promise.all([page.waitForResponse(r=>r.request().method()==='PUT'),click(approve)]);
  await page.waitForFunction(()=>!document.querySelector('[data-testid="studio-confirm-btn"]')?.disabled);
  assert.equal(writes.at(-1).path,routeDraft);
  assert.equal(writes.at(-1).revision,1);
  await submit(approve);
  assert.equal(writes.at(-1).revision,2);
  current={...updated,draftId:'manual',revision:3};
  await script.fill(note+' more');
  await click(manual.getByRole('button',{name:/Run AST Check|AST 安全預檢/}));
  await conflictBox.waitFor();
  assert.equal(await script.inputValue(),note+' more');
  assert.equal(writes.at(-1).revision,2);
  assert(await approve.isDisabled());
  await capture(conflictBox,'manual');

  await click(get('features-tab-registry'));
  const card=get('feature-card-71');
  await click(card.getByRole('button',{name:/Details & Code|詳情與源碼/}));
  const drawer=get('feature-inspect-drawer'),cutoff=drawer.locator('input[name=cutoffTs]');
  await cutoff.fill('12300');
  feature=next;
  const rebuild=get('inspect-rebackfill-btn-71');
  await click(rebuild);
  const warning=drawer.getByTestId('rebuild-conflict');
  await warning.waitFor();
  const count=writes.length;
  assert.equal(writes.at(-1).version,1);
  assert.equal(writes.at(-1).cutoff,12300);
  assert.equal(await cutoff.inputValue(),'12300');
  assert(await rebuild.isDisabled());
  await capture(warning,'rebuild');
  await click(drawer.getByTestId('rebuild-refresh'));
  await drawer.getByTestId('rebuild-use-latest').waitFor();
  assert.equal(await cutoff.inputValue(),'12300');
  assert(await rebuild.isDisabled());
  await click(drawer.getByTestId('rebuild-use-latest'));
  assert.equal(await cutoff.inputValue(),'');
  assert.equal(writes.length,count);
  await click(rebuild);
  await drawer.getByText(/v3 ·/).first().waitFor();
  assert.equal(writes.length,count+1);
  assert.equal(writes.at(-1).version,2);
  assert.equal(writes.at(-1).cutoff,23456);
  assert.equal(writes.length,12);
  await click(get('inspect-drawer-close'));
  const listRetry=get('feature-rebackfill-btn-71');
  await card.getByText(/v3 ·/).first().waitFor();
  feature={...feature,version:4,cutoffTs:34567};
  await click(listRetry);
  await card.getByTestId('rebuild-conflict').waitFor();
  assert.equal(writes.at(-1).version,3);
  assert.equal(writes.at(-1).cutoff,23456);
  assert(await listRetry.isDisabled());
  assert.equal(writes.length,13);

  session.currentDraft={...currentDraft,revision:undefined};
  await page.reload();
  await activate(get('features-tab-ai'));
  await panel.waitFor();
  await conflictBox.waitFor();
  assert(await confirm.isDisabled());
  assert(await get('ai-validate-btn').isDisabled());
  assert.equal(writes.length,13);
  assert.equal(writes.some(w=>w.unexpected),false);
  session.currentDraft=currentDraft;
  console.log(width,writes.map(x=>[x.path,x.revision??x.version,x.dry]).join(' '));
});
