import assert from 'node:assert/strict';

const origin='http://127.0.0.1:56472';
const path='/api/v1/knowledge/features';
const focused=loc=>loc.evaluate(n=>document.activeElement===n);
const row=(code,status=1)=>[{
  featureCode:code,featureName:'QA '+code,featureStatus:status,featureVersion:1,
  sourceDatasourceCode:'qa_kafka',sourceTable:'events',dimensions:['user_id','currency'],
  targetTable:'qa_sink',storageType:'DORIS',windowType:'LIFETIME',backfillStatus:'READY',
  metricType:'COUNT',formulaDescription:'COUNT(1)',filterConditions:['amount > 0'],
  syncedAt:'2026-12-30T04:00:00Z'
}];

async function fixture(page,{mock=false,permissions}={}){
  assert.equal(new URL(page.url()).origin,origin);
  page.setDefaultTimeout(7500);
  const get=id=>page.getByTestId(id);
  const input=get('kb-search-input'),status=get('kb-status-filter');
  const calls=[],unexpected=[];
  // Only the loopback fixture's GET requests can reach a server.
  await page.route('**/*',async route=>{
    const req=route.request(),url=new URL(req.url());
    if(url.origin!==origin)return route.abort();
    if(mock && (url.pathname===path || url.pathname===path+'/rebuild')){
      const gate=Promise.withResolvers();
      calls.push({method:req.method(),q:url.searchParams.get('q'),s:url.searchParams.get('status'),gate});
      const value=await gate.promise;
      return value==='fail'?route.fulfill({status:503,json:{success:false,message:'QA unavailable'}})
        :route.fulfill({json:{success:true,code:'OK',data:value}});
    }
    if(req.method()!=='GET'){unexpected.push(url.pathname);return route.abort()}
    if(permissions && url.pathname==='/api/v1/auth/me'){
      const response=await route.fetch(),json=await response.json();
      json.data.permissions=json.data.permissions.filter(permissions);
      return route.fulfill({response,json});
    }
    return route.continue();
  });
  async function open(lang='zh-TW',width=375,theme='dark'){
    await page.setViewportSize({width,height:width===375?812:768});
    await page.evaluate(([l,t])=>{localStorage.setItem('bdp.console.locale',l);localStorage.setItem('bdp-theme',t)},[lang,theme]);
    await page.goto(origin+'/features',{waitUntil:'domcontentloaded'});
    await get('features-tab-knowledge').press('Enter');
    await input.waitFor();
  }
  const call=async(i,q=null,s=null,method='GET')=>{
    for(let n=0;n<150 && !calls[i];n++)await page.waitForTimeout(32);
    const c=calls[i];
    assert.ok(c,'expected request '+i);
    assert.deepEqual([c.q,c.s,c.method],[q,s,method],'request '+i);
    return async val=>{c.gate.resolve(val);await page.waitForTimeout(180)};
  };
  return {get,open,call,input,status,calls,unexpected};
}

export async function empty(page,shot){
  const {get,open,input,status,unexpected}=await fixture(page);
  for(const [locale,search,label] of [
    ['zh-TW','搜尋特徵知識庫','特徵狀態'],['zh-CN','搜索特征知识库','特征状态'],
    ['ja','特徴量ナレッジを検索','特徴量の状態'],['en','Search the feature knowledge base','Feature status']
  ]){
    for(const width of [375,1366]){
      await open(locale,width,locale==='zh-TW'||locale==='ja'?'dark':'light');
      await get('kb-empty').waitFor();
      await page.getByRole('searchbox',{name:search,exact:true}).waitFor();
      await page.getByRole('combobox',{name:label,exact:true}).waitFor();
      const before=await input.boundingBox();
      await input.fill('fx_multi_no_match');
      await status.selectOption('2');
      await get('kb-no-match').waitFor();
      assert.equal(await get('kb-rebuild-btn').count(),0);
      assert.ok(Math.abs((await input.boundingBox()).y-before.y)<1,'search row stays in place');
      assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1));
      await status.press('Tab');
      assert.ok(await focused(get('kb-clear')));
      const name=locale==='zh-TW'?(width===375?'phone-after':'desktop-after'):locale+'-'+width;
      await shot('r61-'+name);
      await get('kb-clear').press('Enter');
      await get('kb-empty').waitFor();
      assert.equal(await input.inputValue(),'');
      assert.equal(await status.inputValue(),'ALL');
      assert.ok(await focused(input));
      if(locale==='zh-TW'&&width===375)await shot('r61-empty');
      await get('features-tab-registry').click();
      await get('features-tab-knowledge').click();
      await get('kb-empty').waitFor();
      console.log(locale,width,'labels, no match, clear, focus, return OK');
    }
  }
  assert.deepEqual(unexpected,[]);
}

export async function races(page,shot){
  const {get,open,input,status,call,calls,unexpected}=await fixture(page,{mock:true});
  const loading=get('kb-loading'),error=get('kb-error'),retry=get('kb-retry');
  await open();
  const before=await input.boundingBox();
  await (await call(0))('fail');
  await error.waitFor();
  assert.equal(await get('kb-empty').count(),0);
  assert.equal(await get('kb-no-match').count(),0);
  await retry.press('Enter');
  await loading.waitFor();
  await (await call(1))('fail');
  await error.waitFor();
  assert.ok(await focused(retry));
  await shot('r61-first-error');
  await retry.press('Enter');
  await (await call(2))(row('initial'));
  await get('kb-card-initial').waitFor();
  assert.ok(await focused(input));
  await input.fill('A');
  assert.equal(await get('kb-card-initial').count(),0);
  const first=await call(3,'A');
  await input.fill('B');
  const second=await call(4,'B');
  await second(row('B'));
  await first(row('A'));
  assert.ok(await get('kb-card-B').isVisible());
  assert.equal(await get('kb-card-A').count(),0);
  assert.ok(Math.abs((await input.boundingBox()).y-before.y)<1);
  await shot('r61-race-after');
  await input.fill('early');
  const third=await call(5,'early');
  await input.fill('late');
  const fourth=await call(6,'late');
  await third(row('early'));
  assert.ok(await loading.isVisible());
  assert.equal(await get('kb-card-early').count(),0);
  await shot('r61-loading');
  await fourth(row('late'));
  await status.selectOption('2');
  assert.equal(await get('kb-card-late').count(),0);
  const fifth=await call(7,'late','2');
  await input.fill('err');
  const sixth=await call(8,'err','2');
  await fifth('fail');
  assert.ok(await loading.isVisible());
  assert.equal(await error.count(),0);
  await sixth('fail');
  await error.waitFor();
  assert.equal(await page.locator('[data-testid^=kb-card-]').count(),0);
  assert.doesNotMatch(await page.locator('body').innerText(),/重建特徵知識庫失敗/);
  await shot('r61-error-after');
  await retry.click();
  const leave=await call(9,'err','2');
  await get('features-tab-registry').click();
  await get('features-tab-knowledge').click();
  await (await call(10,'err','2'))(row('err',2));
  await leave(row('offtab'));
  assert.ok(await get('kb-card-err').isVisible());
  assert.equal(await get('kb-card-offtab').count(),0);
  await input.fill('revise');
  const obsolete=await call(11,'revise','2');
  await status.selectOption('0');
  await (await call(12,'revise','0'))(row('latest',0));
  await obsolete('fail');
  assert.ok(await get('kb-card-latest').isVisible());
  assert.equal(await error.count(),0);
  assert.equal(calls.length,13);
  assert.deepEqual(unexpected,[]);
  console.log('First read, repeated error, retry focus, both orders, stale errors, hidden tab and status zero OK');
}

export async function maintenance(page,shot){
  let view=true,manage=true;
  const {get,open,input,status,call,calls,unexpected}=await fixture(page,{mock:true,permissions:p=>
    (view || p!=='features:knowledge:view') && (manage || !p.endsWith('features:knowledge:rebuild'))});
  await open('zh-TW',1366);
  await (await call(0))(row('kb-start'));
  const btn=get('kb-rebuild-btn');
  await page.locator('.kb-maintenance summary').press('Enter');
  await btn.press('Enter');
  const write=await call(1,null,null,'POST');
  assert.ok(await btn.isDisabled());
  await input.fill('latest');
  await status.selectOption('0');
  const prev=await call(2,'latest','0');
  await write({upsertedCount:1,removedOrphanCount:0});
  const fresh=await call(3,'latest','0');
  await fresh(row('latest',0));
  await prev(row('prior'));
  assert.ok(await get('kb-card-latest').isVisible());
  assert.equal(await get('kb-card-prior').count(),0);
  await shot('r61-rebuilt');
  await btn.click();
  const off=await call(4,null,null,'POST');
  await get('features-tab-registry').click();
  await off({upsertedCount:1,removedOrphanCount:0});
  assert.equal(calls.length,5);
  await get('features-tab-knowledge').press('Enter');
  await (await call(5,'latest','0'))(row('latest',0));
  assert.ok(await get('kb-card-latest').isVisible());
  await page.locator('.kb-maintenance summary').click();
  await btn.click();
  await (await call(6,null,null,'POST'))('fail');
  assert.ok(await get('kb-card-latest').isVisible());
  assert.match(await page.locator('body').innerText(),/重建特徵知識庫失敗/);
  assert.equal(calls.filter(r=>r.method==='POST').length,3);
  manage=false;
  await open('zh-TW',375);
  await (await call(7))([]);
  await get('kb-empty').waitFor();
  assert.equal(await btn.count(),0);
  assert.doesNotMatch(await get('feature-knowledge-panel').innerText(),/重建|維護/);
  await shot('r61-reader');
  await input.fill('suspended');
  const revoked=await call(8,'suspended');
  view=false;
  await page.evaluate(()=>window.dispatchEvent(new Event('bdp-policy-changed')));
  await get('features-tab-knowledge').waitFor({state:'hidden'});
  await revoked(row('not-visible'));
  assert.equal(await get('feature-knowledge-panel').count(),0);
  assert.equal(await get('kb-card-not-visible').count(),0);
  assert.deepEqual(unexpected,[]);
  console.log('3 intercepted maintenance writes, latest criteria, hidden tab, failure, no maintenance permission and revocation OK');
}

export async function desktopReplay(page,shot){
  const {get,open,input,status,call,unexpected}=await fixture(page,{mock:true});
  await open('zh-TW',1366);
  await (await call(0))([]);
  await input.fill('fx_multi_no_match');
  await status.selectOption('2');
  await (await call(1,'fx_multi_no_match','2'))([]);
  await input.fill('A');
  const delayed=await call(2,'A','2');
  await input.fill('B');
  await (await call(3,'B','2'))(row('B',2));
  await delayed(row('A',2));
  assert.equal(await get('kb-card-A').count(),0);
  assert.ok(await get('kb-card-B').isVisible());
  await shot('r61-race-desktop');
  await input.fill('err');
  await (await call(4,'err','2'))('fail');
  await get('kb-error').waitFor();
  assert.equal(await get('kb-card-B').count(),0);
  await shot('r61-error-desktop');
  assert.deepEqual(unexpected,[]);
  console.log('Same size desktop replay OK');
}
