import assert from 'node:assert/strict';

const base='http://127.0.0.1:56472';

// Only run in a disposable browser context, with a user allowed to view Operations.
export async function sidebarCheck(page,shot) {
  assert.equal(new URL(page.url()).origin,base);
  page.setDefaultTimeout(9000);
  const cases=[
    ['zh-TW','BDP 統一大數據平臺','auto','dark',1366,768,'調度運維','執行節點','平台尚無節點心跳記錄'],
    ['en','BDP Unified Data Platform','segoe','light',1280,720,'Operations','Workers','No worker heartbeats recorded'],
    ['zh-CN','BDP 统一大数据平台','yahei','light',1280,720,'调度运维','执行节点','平台暂无节点心跳记录'],
    ['ja','BDP 統合ビッグデータ基盤','jp','dark',1366,768,'運用管理','ワーカー','ハートビートの記録がありません'],
  ];
  const rail=page.locator('aside:has(#primary-sidebar-nav)');
  const toggle=page.getByTestId('sidebar-toggle');
  const focused=()=>toggle.evaluate(e=>e===document.activeElement);
  const delay=()=>page.waitForTimeout(360);
  const workers=page.locator('.worker-activity:visible');
  const checkWidth=async width=>assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth),width);
  for(const [lang,name,font,theme,width,height,ops,tab,empty] of cases){
    await page.setViewportSize({width,height});
    await page.evaluate(([lang,ui,theme])=>{
      localStorage.setItem('bdp-sidebar-collapsed','0');
      localStorage.setItem('bdp.console.locale',lang);
      localStorage.setItem('bdp-theme',theme);
      localStorage.setItem('bdp.console.typography.v1',JSON.stringify({ui,code:ui==='auto'?'auto':'consolas'}));
    },[lang,font,theme]);
    await page.goto(base+'/offline-tasks',{waitUntil:'domcontentloaded'});
    await rail.getByRole('img',{name,exact:true}).waitFor();
    await toggle.press('Enter');await delay();
    assert.ok(await focused());
    assert.equal((await rail.boundingBox()).width,64);
    await page.reload({waitUntil:'domcontentloaded'});
    await toggle.waitFor();await delay();
    assert.equal(await toggle.getAttribute('aria-expanded'),'false');
    await toggle.press('Space');await delay();
    assert.ok(await focused());
    assert.equal((await rail.boundingBox()).width,216);
    assert.equal(await page.evaluate(()=>localStorage.getItem('bdp-sidebar-collapsed')),'0');
    const sizes=await rail.locator('.rail-brand span,nav span').evaluateAll(es=>es.map(e=>[e.clientWidth,e.scrollWidth,e.clientHeight,e.scrollHeight]));
    assert.ok(sizes.length>=9 && sizes.every(([w,sw,h,sh])=>sw<=w+1 && sh<=h+1),JSON.stringify(sizes));
    assert.equal((await rail.locator('.rail-brand').innerText()).replace(/\s+/g,' ').trim(),name);
    await checkWidth(width);
    await page.locator('[data-empty-create]').click();await delay();
    const {width:w,height:h}=await page.locator('.bd-studio .cm-editor').first().boundingBox();
    assert.ok(w>=(width===1366?552:466) && h>=(height===768?462:414),JSON.stringify([w,h]));
    console.log(lang,sizes[1].join('/'),w,h,await rail.locator('.rail-brand span').last().evaluate(e=>getComputedStyle(e).fontFamily.split(',')[0]));
    await shot('r58-'+(lang==='zh-TW'?'desktop':lang)+'-after');
    await page.locator('[data-testid=offline-page]>header button').filter({hasText:ops}).first().press('Enter');
    await workers.getByText(empty,{exact:false}).waitFor();await delay();
    if(lang==='zh-TW')await shot('r58-overview-after');
    await page.locator('.ops-views button').filter({hasText:tab}).press('Space');
    await workers.getByText(empty,{exact:false}).waitFor();await delay();
    assert.equal(await workers.locator('table,ul').count(),0);
    if(lang==='zh-TW')await shot('r58-nodes-after');
    await page.setViewportSize({width:375,height:812});await delay();
    assert.equal(await rail.isVisible(),false);
    await checkWidth(375);
    assert.equal(await workers.evaluate(e=>e.scrollWidth<=e.clientWidth+1),true);
    await shot('r58-'+(lang==='zh-TW'?'mobile':'mobile-'+lang)+'-after');
  }
}
