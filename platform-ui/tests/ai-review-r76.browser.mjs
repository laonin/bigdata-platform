import assert from 'node:assert/strict';
import {mkdir} from 'node:fs/promises';

const sizes=[[320,568],[375,812],[375,470],[1366,768]];

// Exercise the same synthetic draft at each width. R72 checks real API turns before and after this step.
export async function inspectReview(page,lang,phase){
  assert.ok(['before','after'].includes(phase));
  const directory='../target/r76/';
  await mkdir(directory,{recursive:true});
  const get=id=>page.getByTestId(id),panel=get('ai-draft-review-panel');
  const original=page.viewportSize();
  if(phase==='after')assert.ok(await panel.evaluate(n=>n===document.activeElement),'draft did not receive focus');
  const shot=async name=>page.screenshot({path:directory+phase+'-'+lang+'-'+name+'.png'});
  for(const [width,height] of sizes){
    await page.setViewportSize({width,height});
    await panel.evaluate(n=>n.scrollIntoView({block:'start'}));
    await page.waitForTimeout(130);
    const id=width+'x'+height;
    await shot(id);
    if(phase==='after')await verify(page,get,shot,id);
  }
  if(phase==='after'){
    await page.setViewportSize({width:375,height:812});
    await panel.evaluate(n=>n.scrollIntoView({block:'start'}));
    await page.evaluate(()=>document.documentElement.classList.replace('dark','light'));
    await page.waitForTimeout(300);
    await shot('light');
    await page.evaluate(()=>document.documentElement.classList.replace('light','dark'));
    const consent=get('ai-fx-consent').locator('input');
    await consent.check();
    const editor=panel.locator('.review-scripts textarea');
    await panel.locator('.review-scripts button').nth(3).click();
    const initial=await editor.inputValue();
    await editor.fill(initial+'\n// synthetic edit');
    assert.ok(await get('usd-scope').isHidden());
    assert.ok(await get('ai-review-fields').isHidden());
    assert.ok(await get('ai-confirm-btn').isDisabled());
    assert.ok(!await consent.isChecked());
    await editor.fill(initial);
    await get('usd-scope').waitFor();
    await panel.locator('.review-scripts button').nth(3).click();
  }
  await page.setViewportSize(original);
  await panel.evaluate(n=>n.scrollIntoView({block:'start'}));
}

async function verify(page,get,shot,id){
  const panel=get('ai-draft-review-panel'), back=get('ai-review-back');
  const scripts=get('ai-review-scripts'),fields=get('ai-review-fields'),details=get('ai-review-details');
  const card=get('draft-scope');
  assert.ok(await details.isHidden());
  const copy=await card.innerText();
  assert.equal(copy.split('USDT').length-1,1);
  assert.equal(copy.split('UTC').length-1,1);
  assert.doesNotMatch(copy,/user_id|biz_type|usd_rate|kafka_fin/);
  assert.match(copy,/USD/);
  assert.match(await get('usd-scope').innerText(),/3/);
  assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1));
  const inset=await page.addStyleTag({content:'.safe-bottom-nav{padding-bottom:34px!important}'});
  const clearance=[];
  for(const control of [back,scripts,fields]){
    const geometry=await control.evaluate(n=>{
      const r=n.getBoundingClientRect();
      const dock=document.querySelector('.mobile-dock')?.getBoundingClientRect();
      return {height:r.height,top:r.top,bottom:r.bottom,limit:dock?.height?dock.top:innerHeight,
        hit:n.contains(document.elementFromPoint(r.left+r.width/2,r.top+r.height/2))};
    });
    assert.ok(geometry.hit && geometry.height>=44 && geometry.top>=56 && geometry.bottom<=geometry.limit,
      id+' '+await control.innerText()+' '+JSON.stringify(geometry));
    clearance.push(Math.floor(geometry.limit-geometry.bottom));
  }
  console.error('R76',id,'min clearance',Math.min(...clearance),'px',await get('ai-review-status').innerText());
  if(id==='375x470')await shot('inset');
  await inset.evaluate(el=>el.remove());
  await back.focus();
  await page.keyboard.press('Tab');
  assert.ok(await scripts.evaluate(n=>document.activeElement===n));
  await page.keyboard.press('Tab');
  assert.ok(await fields.evaluate(n=>document.activeElement===n));
  await fields.press('Enter');
  assert.equal(await fields.getAttribute('aria-expanded'),'true');
  await details.waitFor();
  const technical=await details.innerText();
  for(const term of ['user_id','WITHDRAW','usd_rate','MAX(','bdp_rt_feature_store','kafka_fin_ledger_rt'])
    assert.ok(technical.includes(term),term);
  assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1));
  if(id==='375x812')await shot('formula');
  await fields.press('Space');
  assert.ok(await details.isHidden());
  await scripts.press('Enter');
  const active=panel.locator('.review-scripts button[aria-pressed=true]');
  assert.ok(await active.evaluate(n=>n===document.activeElement&&n.getBoundingClientRect().top>=56));
  if(id==='375x812'){
    await shot('scripts');
    await page.keyboard.press('Tab');
    await page.keyboard.press('Enter');
    assert.match(await active.innerText(),/Python/);
    await scripts.press('Enter');
    assert.ok(await active.evaluate(n=>n===document.activeElement));
    await panel.locator('.review-scripts button').first().press('Enter');
    assert.match(await active.innerText(),/Groovy/);
  }
  await back.press('Enter');
  assert.ok(await get('ai-input').evaluate(n=>document.activeElement===n));
  await page.locator('.ai-review-jump').press('Enter');
  assert.ok(await panel.evaluate(n=>document.activeElement===n));
}
