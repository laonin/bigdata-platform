import assert from 'node:assert/strict';

// Requires the temporary #521–523 metadata fixtures. Generates one draft, never confirms it.
export async function verifyFx(page,shot) {
  const base='http://127.0.0.1:56472';
  assert.equal(new URL(page.url()).origin,base);
  const get = id=>page.getByTestId(id);
  const column=get('fx-qualifier'),generate=get('studio-generate-btn');
  const pick = name=>page.getByRole('button',{name:new RegExp('^'+name+' ')}).click({timeout:6000});
  await page.goto(base+'/features',{waitUntil:'domcontentloaded'});
  await get('features-tab-studio').click({timeout:8000});
  await pick('fx_multi');
  assert.equal(await column.inputValue(),'');
  assert(await generate.isDisabled());
  for (const [width,height] of [[1366,768],[375,812]]) {
    await page.setViewportSize({width,height});
    await page.getByRole('button',{name:/^fx_multi /}).evaluate(b=>b.scrollIntoView({block:'center'}));
    await page.waitForTimeout(250);
    assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
    await shot('r52-'+width+'-after');
  }
  await column.selectOption('usd_rate');
  assert(await generate.isEnabled());
  await pick('fx_other');
  assert.equal(await column.inputValue(),'');
  assert(await generate.isDisabled());
  await pick('fx_single');
  assert.equal(await column.inputValue(),'usd_rate');
  await pick('fx_multi');
  assert.equal(await column.inputValue(),'');
  await column.press('End');
  assert.equal(await column.inputValue(),'usd_rate');
  const response=page.waitForResponse(r=>r.url()===base+'/api/v1/features/draft' && r.request().method()==='POST',{timeout:25000});
  await generate.click();
  const res=await response, req=res.request().postDataJSON();
  assert.equal(req.fxQualifier,'usd_rate');
  assert.deepEqual(req.lookupDatasourceIds,[521]);
  const body=await res.json();
  console.log('manual draft',res.status(),body.code,body.data?.coreLogicSummary?.fxQualifier);
  assert.equal(res.status(),200);
  assert.equal(body.data.coreLogicSummary.fxQualifier,'usd_rate');
  assert(body.data.groovyScript.includes('usd_rate'));
  assert(body.data.pythonScript.includes('usd_rate'));
  const panel=page.locator('#manual-review');
  await panel.waitFor({timeout:5000});
  await page.waitForTimeout(350);
  assert.match(await panel.locator('.review-flow').innerText(),/usd_rate/);
  await shot('r52-review-phone');
  await page.setViewportSize({width:1366,height:768});
  await panel.evaluate(el=>el.scrollIntoView({block:'start'}));
  await page.waitForTimeout(250);
  await shot('r52-review');
  await page.locator('.rule-steps button').first().click();
  await column.selectOption('points');
  await get('open-review').click();
  assert(await panel.getByRole('alert').first().isVisible());
  assert(await get('studio-confirm-btn').isDisabled());
  assert.match(await panel.locator('.review-flow').innerText(),/usd_rate/);
  await shot('r52-stale');
  console.log('FX selection, generated code, snapshot and stale request passed');
}
