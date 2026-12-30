import assert from 'node:assert/strict';

// Use only the disposable R55 loopback fixture. No confirmation ever reaches the backend.
export async function reviewFx(page, shot) {
  const base='http://127.0.0.1:56472';
  assert.equal(new URL(page.url()).origin,base);
  const get=id=>page.getByTestId(id);
  const panel=page.locator('#manual-review'), impact=get('fx-impact'), column=get('fx-qualifier');
  let blocked=0;
  await page.route('**/features/draft/*/confirm', async route=>{
    blocked++;
    await route.fulfill({status:409,json:{success:false,code:'FX_REVIEW_REQUIRED',message:'recheck'}});
  });
  for (const [locale,warning] of [['zh-TW','合計可能偏低'],['zh-CN','合计可能偏低'],['en','too low'],['ja','過少']]) {
    await page.evaluate(l=>{
      localStorage.setItem('bdp.console.locale',l);
      localStorage.setItem('bdp-theme',l==='zh-TW'||l==='ja'?'dark':'light');
    },locale);
    await page.setViewportSize({width:375,height:812});
    await page.goto(base+'/features',{waitUntil:'domcontentloaded'});
    await get('features-tab-studio').click({timeout:9000});
    await page.getByRole('button',{name:/^fx_multi /}).click({timeout:7500});
    assert.equal(await column.inputValue(),'');
    await column.press('End');
    assert.equal(await column.inputValue(),'usd_rate');
    const response=page.waitForResponse(r=>r.url()===base+'/api/v1/features/draft' && r.request().method()==='POST',{timeout:25000});
    await get('studio-generate-btn').press('Enter');
    const res=await response;
    assert.equal(res.status(),200);
    const {data}=await res.json();
    assert.equal(data.coreLogicSummary.fxQualifier,'usd_rate');
    assert.equal(data.coreLogicSummary.fxTable,'fx_multi');
    assert.equal(data.fxReviewRequired,false);
    assert(data.groovyScript.includes('usd_rate') && data.pythonScript.includes('usd_rate'));
    await impact.waitFor({timeout:6500});
    await page.waitForTimeout(430);
    assert((await impact.innerText()).includes(warning));
    assert((await impact.innerText()).includes('fx_multi.usd_rate'));
    const y=await impact.locator('.fx-warning').evaluate(e=>e.getBoundingClientRect().bottom);
    assert(y<741 && y>60);
    assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
    console.log(locale,'warning bottom',Math.round(y));
    await shot('r55-'+(locale==='zh-TW'?'375-after':locale));
    const summary=impact.locator('summary');
    await summary.press('Enter');
    assert.equal(await impact.locator('code').innerText(),data.coreLogicSummary.formulaDescription);
    await summary.press('Space');
    if(locale==='zh-TW') {
      await page.setViewportSize({width:1366,height:768});
      await panel.evaluate(el=>el.scrollIntoView({block:'start'}));
      await page.waitForTimeout(400);
      await shot('r55-1366-after');
      await page.setViewportSize({width:375,height:812});
    }
    if(locale==='ja') {
      await panel.getByRole('checkbox').last().check();
      await get('studio-confirm-btn').press('Enter',{timeout:3000});
      await impact.getByRole('alert').waitFor({timeout:4000});
      await page.waitForTimeout(350);
      assert(await impact.getByRole('alert').evaluate(e=>e===document.activeElement));
      assert(await get('studio-confirm-btn').isDisabled());
      await shot('r55-blocked');
    }
    await get('fx-return').press('Enter');
    await page.waitForTimeout(280);
    assert(await column.evaluate(e=>e===document.activeElement));
    assert.equal(await column.inputValue(),locale==='ja'?'':'usd_rate');
    await column.selectOption('points');
    await get('open-review').press('Enter');
    assert(await get('studio-confirm-btn').isDisabled());
    assert((await panel.innerText()).includes('usd_rate'));
  }
  assert.equal(blocked,1);
}
