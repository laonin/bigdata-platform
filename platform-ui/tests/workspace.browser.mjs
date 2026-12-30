import assert from 'node:assert/strict';

// Run on a fresh authenticated zh-TW QA page with the synthetic #85 / #89 sources.
// No login data, private API access, live writes or job submission.
export async function verifyDiscardTab(page) {
  assert.equal(new URL(page.url()).origin, 'http://127.0.0.1:56472');
  await page.setViewportSize({width:1366,height:768});
  const strip=page.locator('.bd-studio .bd-strip:visible').first();
  const active=strip.locator('button[aria-current=page]');
  const editor=page.locator('.bd-studio .cm-content:visible');
  async function draft(id,name,sql) {
    await page.getByTestId('sidebar-nav-datasources').click();
    await page.getByTestId('asset-row-'+id).locator('.asset-start').click();
    await strip.locator('button[aria-current=page][title*="#'+id+' "]').waitFor();
    await editor.click();
    await page.keyboard.press('Control+a');
    await page.keyboard.insertText(sql);
    await page.locator('[data-field=name]:visible').first().fill(name);
    await active.filter({hasText:name}).waitFor();
  }
  await draft(85,'手填日報 35','SELECT 3501');
  await draft(89,'保留日報 35','SELECT 3502');
  const close=strip.locator('button[aria-label*="手填日報 35"]');
  const dialog=page.getByTestId('confirm-dialog-overlay');
  await close.click();
  await dialog.getByText(/手填日報 35/).waitFor();
  await dialog.locator('button:focus').filter({hasText:'保留草稿'}).waitFor();
  await page.keyboard.press('Escape');
  await close.and(page.locator(':focus')).waitFor();
  await page.setViewportSize({width:375,height:812});
  await close.click();
  await dialog.waitFor();
  assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth-innerWidth),0);
  await dialog.getByText('捨棄並關閉',{exact:true}).click();
  await close.waitFor({state:'detached'});
  await active.filter({hasText:'保留日報 35'}).waitFor();
  assert.equal(await editor.innerText(),'SELECT 3502');
  assert(await page.evaluate(()=>!window.dispatchEvent(new Event('beforeunload',{cancelable:true}))));
}
