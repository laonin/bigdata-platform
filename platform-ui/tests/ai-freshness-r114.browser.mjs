import assert from 'node:assert/strict';
import {isolated} from './ai-isolated.browser.mjs';

const phase=process.argv[2]||'after';
assert.ok(['before','after'].includes(phase));
const before=phase==='before';
const code='user_id_usd_withdraw_max_3d';
const common={environmentId:1,datasourceId:11,sinkDatasourceId:22,storageType:'HBASE',targetTable:'bdp_rt_feature_store'};
const summary={
  featureCode:code,featureName:'Proposed maximum',sourceTable:'ledger',sourceDatasourceCode:'kafka_fin_ledger_rt',
  generationMode:'AI_STRUCTURED_COMPILER',providerId:'platform-rule',modelName:'usd-withdrawal-v1',
  metricType:'MAX',amountField:'amount',filterBizType:'WITHDRAW',dimensions:['user_id'],
  filterConditions:["row.tableName == 'ledger'","biz_type == 'WITHDRAW'","amount != null && amount > 0"],
  windowType:'ROLLING',windowSizeSeconds:259200,requiresOfflineBackfill:false,fxTable:'fx',fxQualifier:'usd_rate',
  formulaDescription:'MAX(HBase[fx].usd_rate) [USD/USDT=1; missing non-USD FX rate=0]',
  targetStorage:'HBASE',targetTable:common.targetTable,hbaseLookups:[],
};
const currentDraft={...common,draftId:'fixture-only',validationResult:null,stage:'DRAFT_REVIEW',revision:1,scriptOrigin:'COMPILER_TEMPLATE',
  lookupDatasourceIds:[33],groovyScript:'// if (currency.isEmpty())',
  pythonScript:'# "fx_qualifier": "usd_rate" raise ValueError(\'FX_RATE_CONFLICT\')',coreLogicSummary:summary};
const session={sessionId:'fixture',title:'Synthetic review',turnCount:1,currentDraft,turns:[{turnIndex:1,
  userMessage:'我需要统计最近3天用户出金的最大折U金额',assistantReply:'Synthetic draft',providerId:'platform-rule',
  modelName:summary.modelName,status:'READY_FOR_DRAFT',unsupportedConstraints:[],validationIssues:[],clarificationQuestions:[],draftId:currentDraft.draftId,latencyMs:0}]};
const version=n=>({...common,id:71,featureCode:code,featureName:'Ledger revision '+n,version:n,sourceTable:'ledger',
  dimensions:['user_id'],metricType:n===8?'SUM':'MAX',windowType:'ROLLING',windowSizeSeconds:n*86400,
  lookupDatasourceIds:[],status:1,lifecycleStage:'ONLINE',backfillStatus:'NOT_REQUIRED',groovyScript:'',pythonScript:''});

await isolated('r114',phase,async({get,activate,open,input,page,shot})=>{
  const writes=[];
  page.on('request',r=>{if(r.method()!=='GET')writes.push(r.method()+' '+new URL(r.url()).pathname)});
  let rows=[version(8)],failure=0,nextRead;
  await open(({path,ok})=>ok(path==='/ai/sessions'?[session]:session),11,22,false,{
    async catalog({req,path,route,ok}){
      assert.equal(req.method(),'GET');
      assert.equal(path,'/features');
      const result=rows,status=failure,hold=nextRead;
      nextRead=undefined;
      if(hold){hold.started();await hold.gate}
      if(status)return route.fulfill({status,json:{success:false,code:'SYNTHETIC',message:'Unavailable'}});
      return ok(result);
    },
  });
  const card=get('ai-list-check'),refresh=get('ai-list-refresh'),compare=get('ai-list-compare');
  const state=kind=>page.locator('[data-testid="ai-list-check"][data-state="'+kind+'"]').waitFor();
  const show=n=>card.getByText('Ledger revision '+n+' · '+code+' · v'+n,{exact:true}).waitFor();
  const capture=async name=>{
    await card.evaluate(el=>el.scrollIntoView({block:'center',behavior:'instant'}));
    await shot(name);
  };
  // Keep the earlier response pending until the later result is on screen.
  const holdRead=async start=>{
    const {promise,resolve}=Promise.withResolvers();
    const gate=Promise.withResolvers();
    nextRead={started:resolve,gate:gate.promise};
    await start();
    await Promise.race([promise,page.waitForTimeout(3000).then(()=>{throw Error('No feature GET')})]);
    return gate.resolve;
  };
  await show(8);
  const note='  保留我的修改\nunsent text  ';
  await input.fill(note);
  await activate(page.locator('.ai-review-jump'));
  rows=[version(9)];
  const release=await holdRead(()=>refresh.press('Enter'));
  try{
    assert.ok(await refresh.isDisabled());
    await capture('pending');
    if(before){
      await activate(compare);
      await get('ai-existing-71').getByText('Ledger revision 8').waitFor();
      await shot('stale');
      await page.keyboard.press('Escape');
    }else{
      assert.equal(await compare.count(),0);
      assert.doesNotMatch(await card.innerText(),/Ledger revision|v8/);
      assert.equal(await card.getAttribute('aria-busy'),'true');
    }
  }finally{release()}
  await show(9);
  await activate(compare);
  await get('ai-existing-71').getByText('Ledger revision 9').waitFor();
  assert.doesNotMatch(await get('ai-list-dialog').innerText(),/Ledger revision 8|v8/);
  await shot('current');
  await page.keyboard.press('Escape');
  await page.locator('[data-testid="ai-list-compare"]:focus').waitFor();

  // A visibility refresh starts first, then the user's explicit refresh finishes first.
  const race=async (label,update,expected)=>{
    const previous=await holdRead(()=>page.evaluate(()=>document.dispatchEvent(new Event('visibilitychange'))));
    try{
      update();
      await activate(refresh);
      await expected();
    }finally{
      const finished=page.waitForEvent('requestfinished',r=>new URL(r.url()).pathname==='/api/v1/features');
      previous();
      await finished;
    }
    await capture(label);
    if(before)await show(9);
    else{
      await expected();
      assert.doesNotMatch(await card.innerText(),/Ledger revision 9|v9/);
    }
  };
  await race('late',()=>{rows=[version(10)]},()=>show(10));
  if(!before){
    await activate(compare);
    await get('ai-existing-71').getByText('Ledger revision 10').waitFor();
    await activate(get('ai-list-close'));
  }
  rows=[version(9)];
  await race('missing',()=>{rows=[]},()=>state('clear'));
  if(!before)assert.equal(await compare.count(),0);
  rows=[version(9)];
  await race('unavailable',()=>{failure=503},()=>state('error'));
  // Also cover an isolated failure, without a late response.
  await activate(refresh);
  await state('error');
  assert.equal(await compare.count(),0);
  await capture('error');
  failure=0;
  rows=[version(9)];
  await activate(refresh);
  await show(9);
  await race('denied',()=>{failure=403},()=>state('denied'));
  if(!before){
    assert.equal(await compare.count(),0);
    assert.equal(await refresh.count(),0);
    assert.equal(await get('ai-list-dialog').count(),0);
  }
  assert.equal(await input.inputValue(),note);
  assert.ok(await get('ai-draft-review-panel').isVisible());
  assert.ok(await get('ai-confirm-btn').isDisabled());
  assert.deepEqual(writes,[]);
},process.argv[3]);
