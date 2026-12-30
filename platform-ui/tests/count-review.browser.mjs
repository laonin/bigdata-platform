import assert from 'node:assert/strict';

const base = 'http://127.0.0.1:56472';

// Produces synthetic drafts only. No save to the registry, preview or backfill.
export async function countReview(page,shot,before=false){
  assert.equal(new URL(page.url()).origin,base);
  const get=id=>page.getByTestId(id);
  const cases=before ? [['zh-TW','出金']] : [['zh-TW','出金'],['zh-CN','出金'],['en','withdrawal'],['ja','出金']];
  for(const [locale,business] of cases){
    await page.setViewportSize({width:375,height:812});
    await page.evaluate(l=>{
      localStorage.setItem('bdp.console.locale',l);
      localStorage.setItem('bdp-theme',['zh-TW','ja'].includes(l)?'dark':'light');
    },locale);
    await page.goto(base+'/features',{waitUntil:'domcontentloaded'});
    await get('features-tab-studio').click({timeout:12000});
    await page.getByRole('button',{name:/^fx_multi /}).click({timeout:10000});
    await get('fx-qualifier').press('End');
    await page.locator('#rule-prompt').fill('HBase fx_multi USD '+business+' COUNT by user_id + channel');
    const dim=name=>page.getByRole('button',{name,exact:true});
    await dim('currency').click();
    await dim('channel').click();
    await page.locator('select:has(option[value="COUNT"])').selectOption('COUNT');
    const response=page.waitForResponse(r=>r.url()===base+'/api/v1/features/draft'&&r.request().method()==='POST',{timeout:35000});
    await get('studio-generate-btn').press('Enter',{timeout:5500});
    const res=await response, {data,code}=await res.json();
    console.log(locale,res.status(),code,data?.coreLogicSummary?.featureName);
    assert.equal(res.status(),200);
    const s=data.coreLogicSummary;
    assert.equal(data.datasourceId,92);
    assert.equal(data.sinkDatasourceId,5);
    assert.deepEqual(data.lookupDatasourceIds,[521]);
    assert.equal(s.fxQualifier,'usd_rate');
    assert.deepEqual(s.dimensions,['user_id','channel']);
    assert.equal(s.featureCode,'user_id_channel_usd_withdraw_count');
    const panel=get('fx-impact');
    await panel.waitFor({timeout:5000});
    await panel.locator('summary').press('Enter');
    await page.waitForTimeout(350);
    if(before) {
      assert.match(s.formulaDescription,/COUNT\(BigDecimal/);
      assert.match(s.featureName,/USD折算/);
    } else {
      assert.equal(s.formulaDescription,'COUNT(1)');
      assert.doesNotMatch(s.featureName,/USD折算/);
      for(const script of [data.groovyScript,data.pythonScript]){
        assert(script.includes(s.featureName));
        assert(script.includes('COUNT(1) per matching event after amount > 0 and biz_type = WITHDRAW'));
        assert(!script.includes('COUNT(BigDecimal'));
      }
      assert(data.pythonScript.includes('FX_RATE_CONFLICT'));
      const text=await panel.innerText();
      assert(text.toLowerCase().includes(business));
      assert.match(text,/fx_multi.usd_rate/);
      assert.match(text,/COUNT\(1\)/);
      assert.doesNotMatch(text,/×|按 0|too low|過少/);
      assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
    }
    await shot('r57-'+(before?'before':locale));
    if(locale==='zh-TW'){
      await page.setViewportSize({width:1366,height:768});
      await page.locator('#manual-review').evaluate(e=>e.scrollIntoView({block:'start'}));
      await page.waitForTimeout(350);
      await shot('r57-desktop-'+(before?'before':'after'));
    }
    await get('fx-return').press('Enter');
    await page.waitForTimeout(270);
    assert(await get('fx-qualifier').evaluate(e=>e===document.activeElement));
  }
}

export async function noLookupCount(page,shot) {
  assert.equal(new URL(page.url()).origin,base);
  const get=id=>page.getByTestId(id);
  await page.setViewportSize({width:375,height:812});
  await page.goto(base+'/features',{waitUntil:'domcontentloaded'});
  await get('features-tab-studio').click({timeout:12000});
  await page.locator('#rule-prompt').fill('COUNT deposit by user_id and channel');
  await page.getByRole('button',{name:'currency',exact:true}).click();
  await page.getByRole('button',{name:'channel',exact:true}).click();
  await page.locator('select:has(option[value="COUNT"])').selectOption('COUNT');
  const response=page.waitForResponse(r=>r.url()===base+'/api/v1/features/draft'&&r.request().method()==='POST',{timeout:30000});
  await get('studio-generate-btn').press('Enter',{timeout:5500});
  const res=await response,{data}=await res.json();
  assert.equal(res.status(),200);
  assert.equal(data.coreLogicSummary.formulaDescription,'COUNT(1)');
  assert.equal(data.coreLogicSummary.filterBizType,'DEPOSIT');
  assert.deepEqual(data.lookupDatasourceIds,[]);
  const impact=get('fx-impact');
  await impact.waitFor({timeout:6000});
  await page.waitForTimeout(420);
  assert.equal(await get('fx-return').count(),0);
  assert.match(await impact.innerText(),/入金/);
  assert.doesNotMatch(await impact.innerText(),/出金|匯率|維表/);
  await shot('r57-deposit');
  console.log('DEPOSIT COUNT with no lookup and no rate CTA');
}
