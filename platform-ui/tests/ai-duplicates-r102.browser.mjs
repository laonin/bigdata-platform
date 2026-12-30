import assert from 'node:assert/strict';
import {ruleFlow,original} from './ai-rule-flow.browser.mjs';

const featureCode='user_id_usd_withdraw_max_3d';
function catalogFixture(ui,source,sink){
  const row={id:71,environmentId:1,featureName:'Daily settlement · earlier version',featureCode,version:8,
    datasourceId:+source,sinkDatasourceId:+sink,sourceTable:'fin_ledger',dimensions:['user_id'],
    metricType:'SUM',windowType:'ROLLING',windowSizeSeconds:604800,storageType:'HBASE',
    targetTable:'bdp_rt_feature_store',lookupDatasourceIds:[],status:3,lifecycleStage:'DISABLED',
    backfillStatus:'NOT_REQUIRED',ackedSubtasks:0,totalSubtasks:0,groovyScript:'',pythonScript:''};
  const state={row,rows:[row],reads:0,writes:[],denied:false,fail:false,gate:null,
    permissions:grants=>state.denied?grants.filter(k=>k!=='features:feature:view'):grants,
    async catalog({path,req,route,ok}){
      if(req.method()==='GET'&&path==='/features'){
        state.reads++;
        if(state.gate)await state.gate;
        if(state.forbidden)return route.fulfill({status:403,json:{success:false,code:'FORBIDDEN',message:'synthetic'}});
        if(state.fail)return route.fulfill({status:503,json:{success:false,code:'UNAVAILABLE',message:'synthetic'}});
        return ok(state.rows);
      }
      state.writes.push(path);
      assert.match(path,/^\/features\/draft\/[\w-]+\/confirm$/);
      assert.equal(req.postDataJSON().dryRunBackfill,true);
      return route.fulfill({status:409,json:{success:false,code:'FEATURE_DUPLICATE_CODE',message:'Synthetic conflict'}});
    }};
  return state;
}

await ruleFlow('r102',async({get,activate,lang,before,turns,requests,shot,input,send,fixtures:f,page,source})=>{
  const panel=get('ai-draft-review-panel'),confirm=get('ai-confirm-btn');
  const preview=panel.locator('input[type=checkbox]').last();
  const draft=turns[0].draft;
  assert.equal(draft.coreLogicSummary.featureCode,featureCode);
  assert.equal(draft.environmentId,1);
  assert.ok(f.reads>0);
  if(before){
    assert.doesNotMatch(await panel.innerText(),/Daily settlement/);
    await shot('review');
    await preview.check();
    assert.ok(await confirm.isEnabled());
    await shot('preview');
    await activate(confirm);
    await page.waitForTimeout(300);
    assert.equal(f.writes.length,1);
    assert.ok(await panel.isVisible());
    return;
  }
  page.setDefaultTimeout(8000);
  const check=get('ai-list-check'),compare=get('ai-list-compare'),close=get('ai-list-close');
  const state=kind=>page.locator('[data-testid=ai-list-check][data-state='+kind+']').waitFor();
  const refresh=async kind=>{
    await activate(get('ai-list-refresh'));
    await state(kind);
  };
  const center=()=>check.evaluate(el=>el.scrollIntoView({block:'center',behavior:'instant'}));
  const reads=f.reads;
  await state('code');
  await shot('review');
  await center();
  await shot('conflict');
  const consent=get('ai-fx-consent').locator('input');
  await consent.check();
  assert.ok(await confirm.isDisabled());
  await compare.focus();
  await page.keyboard.press('Enter');
  const focused=id=>page.locator('[data-testid='+id+']:focus').waitFor();
  await focused('ai-list-close');
  await page.keyboard.press('Tab');
  await focused('ai-list-close');
  const table=await get('ai-existing-71').innerText();
  for(const value of ['v8','SUM','MAX',featureCode,'Daily settlement'])assert.ok(table.includes(value),value);
  assert.ok(await get('ai-list-dialog').evaluate(el=>el.scrollWidth<=el.clientWidth));
  await shot('compare');
  await page.keyboard.press('Escape');
  await focused('ai-list-compare');
  assert.ok(await consent.isChecked());
  await activate(get('ai-review-back'));
  const text='  未送出\nkeep this text  ';
  await input.fill(text);
  await activate(page.locator('.ai-review-jump'));
  await activate(compare);
  await activate(close);
  assert.equal(await input.inputValue(),text);
  assert.equal(f.reads,reads);
  assert.equal(f.writes.length,0);
  assert.equal(requests.length,2);
  assert.ok(await confirm.isDisabled());
  await input.fill('');
  await preview.check();
  assert.ok(await confirm.isDisabled());
  await activate(get('ai-list-jump'));
  await focused('ai-list-check');
  f.rows=[{...f.row,featureName:draft.coreLogicSummary.featureName,featureCode:'another_code'}];
  await refresh('name');
  assert.ok(await confirm.isEnabled());
  await center();
  await shot('name');
  f.fail=true;
  await refresh('error');
  assert.equal(await compare.count(),0);
  await shot('error');
  f.fail=false;
  f.rows=[{...f.row,environmentId:2}];
  await refresh('incomplete');
  assert.equal(await compare.count(),0);
  assert.doesNotMatch(await check.innerText(),/Daily settlement/);
  f.rows=[];
  await refresh('clear');
  await shot('clear');
  assert.equal(f.writes.length,0);
  await activate(confirm);
  await state('reported');
  assert.equal(f.writes.length,1);
  assert.ok(await confirm.isDisabled());
  await center();
  await shot('reported');
  f.rows=[f.row];
  await refresh('code');
  assert.equal(f.writes.length,1);
  assert.equal(requests.length,2);
  if(lang==='zh-TW'||lang==='en'){
    const reload=async()=>{
      await page.reload();
      await activate(get('features-tab-ai'));
      await input.fill(original);
      await activate(send);
      await get('ai-source-select').selectOption(source);
      await activate(send);
      await get('usd-scope').waitFor();
    };
    let release;
    f.gate=new Promise(resolve=>{release=resolve});
    try{
      await reload();
      await state('loading');
      await center();
      await shot('loading');
    }finally{release()}
    await state('code');
    f.forbidden=true;
    await refresh('denied');
    await center();
    await shot('denied');
    assert.equal(await compare.count(),0);
    assert.equal(await get('ai-list-refresh').count(),0);
    assert.doesNotMatch(await check.innerText(),/Daily settlement/);
    const count=f.reads;
    f.denied=true;
    await page.reload();
    await page.getByRole('heading',{name:/403/}).waitFor();
    assert.equal(f.reads,count);
    assert.equal(await get('features-tab-ai').count(),0);
    await shot('no-access');
  }
  assert.equal(f.writes.length,1);
},catalogFixture);
