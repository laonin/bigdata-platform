import assert from 'node:assert/strict';

// Only the synthetic R52 lookup fixture. Draft generation is real, verification below is intercepted.
const base='http://127.0.0.1:56472';
const locales=['zh-TW','zh-CN','en','ja'];
async function open(page, locale) {
  assert.equal(new URL(page.url()).origin,base);
  await page.setViewportSize({width:375,height:812});
  await page.evaluate(l=>{
    localStorage.setItem('bdp.console.locale',l);
    localStorage.setItem('bdp-theme',['zh-TW','ja'].includes(l)?'dark':'light');
  },locale);
  await page.goto(base+'/features',{waitUntil:'domcontentloaded'});
}

export async function checkRates(page,shot) {
  const get=id=>page.getByTestId(id);
  const warning=get('fx-impact');
  for (const lang of [...locales,'channel','count']) {
    const variant=['channel','count'].includes(lang);
    await open(page,variant?'zh-TW':lang);
    await get('features-tab-studio').click({timeout:15000});
    await page.getByRole('button',{name:/^fx_multi /}).click({timeout:10000});
    await get('fx-qualifier').press('End');
    if(lang==='channel'){
      await page.locator('#rule-prompt').fill('Convert amount to USD and SUM by user_id and channel');
      const dim=name=>page.getByRole('button',{name,exact:true});
      await dim('currency').click();
      await dim('channel').click();
    }
    if(lang==='count')await page.locator('select:has(option[value="COUNT"])').selectOption('COUNT');
    const response=page.waitForResponse(r=>r.url()===base+'/api/v1/features/draft'&&r.request().method()==='POST',{timeout:35000});
    await get('studio-generate-btn').press('Enter',{timeout:6000});
    const res=await response;
    const {data,code}=await res.json();
    console.log(lang,res.status(),code,data?.scriptOrigin,data?.coreLogicSummary.metricType,data?.coreLogicSummary.dimensions);
    assert.equal(res.status(),200);
    assert(data.pythonScript.includes("raise ValueError('FX_RATE_CONFLICT')"));
    await warning.waitFor({timeout:8000});
    await page.waitForTimeout(360);
    const text=await warning.innerText();
    const bottom=await warning.locator('.fx-review-conflict').evaluate(e=>e.getBoundingClientRect().bottom);
    console.log('conflict rule bottom',Math.round(bottom));
    assert(bottom<741);
    assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
    if(lang==='count'){
      assert.match(text,/每筆計 1/);
      assert.doesNotMatch(text,/合計可能偏低|按 0|×/);
    } else assert.match(text,/fx_multi.usd_rate/);
    if(lang==='channel'){
      assert.match(text,/未按幣別分組/);
      assert(!data.coreLogicSummary.dimensions.includes('currency'));
    } else assert.match(text,/排除|excludes|除外/);
    await shot('r56-'+lang);
    await warning.locator('summary').press('Enter');
    assert.equal(await warning.locator('code').innerText(),data.coreLogicSummary.formulaDescription);
    await warning.locator('summary').press('Space');
    if(lang==='zh-TW'){
      await page.setViewportSize({width:1366,height:768});
      await page.locator('#manual-review').evaluate(e=>e.scrollIntoView({block:'start'}));
      await page.waitForTimeout(350);
      await shot('r56-desktop');
    }
    await get('fx-return').press('Enter');
    await page.waitForTimeout(300);
    assert(await get('fx-qualifier').evaluate(e=>document.activeElement===e));
  }
}

export async function checkConflict(page,shot) {
  const get=id=>page.getByTestId(id);
  const record={id:56001,featureName:'QA FX',featureCode:'qa_fx',environmentId:1,status:1,lifecycleStage:'ONLINE',
    metricType:'SUM',windowType:'LIFETIME',version:1,datasourceId:92,sinkDatasourceId:5,lookupDatasourceIds:[521],
    dimensions:['user_id','currency'],storageType:'DORIS',targetTable:'qa_sink',sourceTable:'qa_events',
    backfillStatus:'READY',baselineValid:true,cutoffTs:1700000000000,groovyScript:'// QA',pythonScript:'# QA fx_multi.usd_rate',
    coreLogicSummary:{verifiedCutoverTs:1700000000000,offlineDatabase:'bdp_demo',offlineFxTable:'fx_multi',fxQualifier:'usd_rate'}};
  const log={logId:56,sampleCount:1,mismatchCount:0,tolerance:0,items:[],verifyStatus:'PASSED',verifiedAt:'2026-12-29T06:00:00Z'};
  let intercepted=0;
  await page.route('**/api/v1/features**', async route=>{
    const url=new URL(route.request().url());
    const ok=data=>route.fulfill({json:{success:true,code:'OK',data}});
    if(url.pathname==='/api/v1/features'&&route.request().method()==='GET') return ok([record]);
    if(url.pathname.endsWith('/56001/verify-logs'))return ok([log]);
    if(url.pathname.endsWith('/56001/verify')){
      intercepted++;
      return route.fulfill({status:409,json:{success:false,code:'FX_RATE_CONFLICT',message:'technical diagnostic'}});
    }
    if(route.request().method()!=='GET')return route.abort();
    return route.continue();
  });
  for(const lang of locales){
    await open(page,lang);
    await get('feature-verify-btn-56001').click({timeout:12000});
    await get('inspect-verify-submit').press('Enter');
    const box=get('inspect-fx-conflict');
    await box.waitFor({timeout:6500});
    await page.waitForTimeout(400);
    assert(await box.evaluate(e=>e===document.activeElement));
    assert.match(await box.innerText(),/bdp_demo.fx_multi.usd_rate/);
    assert.match(await box.innerText(),/FX_RATE_CONFLICT/);
    assert.doesNotMatch(await box.innerText(),/technical diagnostic/);
    const drawer=get('feature-inspect-drawer');
    assert.match(await drawer.innerText(),/先前的|Previous verification|過去の/);
    assert(await box.evaluate(e=>e.scrollWidth<=e.clientWidth+1));
    assert.equal(await drawer.locator('form').count(),0);
    await box.evaluate(e=>e.scrollIntoView({block:'center'}));await page.waitForTimeout(240);
    await shot('r56-conflict-'+lang);
    await box.getByRole('button').press('Enter');
    await page.waitForTimeout(300);
    assert.match(await page.evaluate(()=>document.activeElement.innerText),/Python/);
    if(lang==='zh-TW') await shot('r56-scripts');
    await get('inspect-tab-verify').click();
    assert(await box.isVisible());
    await page.keyboard.press('Escape');
    await drawer.waitFor({state:'hidden',timeout:4000});
    console.log('409 localized, prior result separated, binding, script and return',lang);
  }
  assert.equal(intercepted,4);
}
