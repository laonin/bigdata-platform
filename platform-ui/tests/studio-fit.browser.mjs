import assert from 'node:assert/strict';

// Isolated QA only. Unsaved draft, no publish or execution.
export async function verifyStudio(page,shot) {
  const base='http://127.0.0.1:56472';
  assert.equal(new URL(page.url()).origin,base);
  const wait=ms=>page.waitForTimeout(ms);
  const size=(width=1366,height=768)=>page.setViewportSize({width,height});
  await size();await page.goto(base+'/datasources',{waitUntil:'domcontentloaded'});await page.getByTestId('asset-row-85').locator('.asset-start').click({timeout:8000});
  const editor=page.locator('.bd-studio .cm-content');
  await editor.click({timeout:6000});await page.keyboard.press('Control+a');await page.keyboard.insertText('INSERT INTO `bdp_demo`.`qa49_sales_total` SELECT * FROM `bdp_demo`.`fin_ledger`');
  await page.getByRole('button',{name:'用寫入表命名'}).click({timeout:4500});
  await page.getByRole('button',{name:/採用目標/}).first().click({timeout:5500});
  await wait(350);
  if(await page.locator('[role=dialog]:visible').count())await page.keyboard.press('Escape');
  if(await page.getByRole('button',{name:'展開側欄'}).count())await page.getByRole('button',{name:'展開側欄'}).first().click();
  for(const b of [0,1]){const el=page.locator('.bd-layout button').nth(b);if(await el.getAttribute('aria-pressed')==='false')await el.click()}
  await wait(450);
  const initial=await editor.innerText();
  assert.match(initial,/qa49_sales_total/);
  assert.equal(await page.locator('.bd-studio [data-field="code"]').inputValue(),'bdp_demo.qa49_sales_total');
  const measure=async()=>page.evaluate(()=>{
const rect=s=>{const e=document.querySelector(s),b=e?.getBoundingClientRect();return b?[b.left,b.top,b.width,b.height,b.bottom,e.scrollHeight,e.clientHeight].map(Math.round):[]};
return {height:document.documentElement.scrollHeight,y:scrollY,top:rect('.app-canvas>div>header')[4],nav:rect('.bd-work>header'),studio:rect('.bd-studio'),mid:rect('.bd-studio>section'),edit:rect('.bd-studio .cm-editor'),tab:rect('.bd-console-tabs'),out:rect('.bd-output'),right:rect('.bd-studio>aside:last-of-type')};
});
  const tab=page.locator('.bd-console-tabs button').first();
  const max=page.locator('.bd-console-tabs button').last();
  const split=page.locator('.bd-split');
  const check=async height=>{
    await wait(150);
    const m=await measure();
    assert.equal(m.height,height);
    assert.equal(m.y,0);
    assert(m.nav[1]>=m.top && m.studio[4]<=height);
    assert(m.mid[5]<=m.mid[6]+1,'center scroll '+m.mid);
    assert(!m.tab.length || m.tab[4]<=height);
    assert(!m.out.length || m.out[4]<=height);
    return m;
  };
  for(const [w,h] of [[1366,768],[1440,900],[1280,720],[1920,1080]]){
    await size(w,h);await wait(210);await tab.focus();
    const before=await check(h);
    await shot('r53-'+w+'-after');
    await tab.press('Enter');
    const expanded=await check(h);
    assert(expanded.edit[3]<before.edit[3]);
    await split.press('ArrowUp');
    const raised=await check(h);
    assert(raised.out[3]>expanded.out[3]);
    await split.press('ArrowDown');
    if(w===1366){
      const box=await split.boundingBox();
      await page.mouse.move(box.x+12,box.y+3);
      await page.mouse.down();await page.mouse.move(box.x+12,box.y-45);await page.mouse.up();
      assert((await check(h)).out[3]>expanded.out[3]);
      await shot('r53-resized');
      await page.mouse.move(box.x+12,box.y-45);
      await page.mouse.down();await page.mouse.move(box.x+12,box.y+3);await page.mouse.up();
    }
    await max.press('Enter');
    const full=await check(h);
    assert(!await editor.isVisible() && full.out[3]>raised.out[3]);
    if(w===1366)await shot('r53-max');
    await max.press('Enter');await tab.press('Enter');
    await check(h);
    const focus=page.locator('.bd-layout button').last();
    await focus.press('Enter');
    const focused=await check(h);
    assert(focused.edit[2]>before.edit[2]);
    await focus.press('Enter');await check(h);
    assert.equal(await editor.innerText(),initial);
    console.log(w,h,'nav',before.nav[1],'tabs',before.tab[4],'editor',before.edit[2],before.edit[3],'expanded',expanded.edit[3],'max',full.out[3]);
  }
  await size(1366,768);
  await size(1280,720);
  for(const locale of ['en','ja','zh-CN','zh-TW']){
    const account=page.getByTestId('header-user-menu-btn');
    if(await account.getAttribute('aria-expanded')!=='true')await account.click();
    await page.getByTestId('locale-selector').selectOption(locale,{timeout:4000});
    await page.keyboard.press('Escape');
    await tab.focus();
    const layout=await check(720);
    assert.equal(await editor.innerText(),initial);
    console.log(locale,layout.height,layout.nav[1],layout.tab[4],layout.edit[3]);
  }
  await size(1366,768);
  for(const el of await page.locator('.bd-studio > aside').all()){
    assert(await el.evaluate(e=>{e.scrollTop=e.scrollHeight;return e.scrollTop>0}));
    await check(768);
  }
  await shot('r53-sides');
  await size(375,812);
  const buttons=page.locator('.bd-narrow button');
  await buttons.nth(2).click();
  assert(await page.locator('.bd-studio [data-field="code"]').isVisible());
  await buttons.nth(1).click();
  assert.equal(await editor.innerText(),initial);
  await tab.click();await page.locator('.bd-output input').focus();
  assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
  await shot('r53-phone');
  console.log('Scroll, keyboard, pointer, maximize, focus, mobile and draft retention OK');
}
