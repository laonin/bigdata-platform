import assert from 'node:assert/strict';

// The QA site has a synthetic HBase registry. Only the missing-cluster branch filters discovery.
// Do not register a cluster, request probes or initiate a broker/table read.
export async function checkRegistry(page,shot) {
  const base='http://127.0.0.1:56472';
  assert.equal(new URL(page.url()).origin,base);
  const wait=ms=>page.waitForTimeout(ms);
  const size=(width,height)=>page.setViewportSize({width,height});
  const get=k=>page.getByTestId(k);
  const active=()=>page.evaluate(()=>document.activeElement.getAttribute('data-testid')||document.activeElement.tagName);
  const writes=[];
  let empty=true;
  await page.route('**/api/v1/**',async route=>{
    const req=route.request(),path=new URL(req.url()).pathname;
    if(req.method()!=='GET'){
      writes.push(path);return route.abort();
    }
    if(path.endsWith('/explorer/clusters')&&empty){
      const response=await route.fetch(),json=await response.json();
      json.data.hbase=[];
      return route.fulfill({response,json});
    }
    if(/\/explorer\/(kafka|hbase)\//.test(path))return route.abort();
    return route.continue();
  });
  page.setDefaultTimeout(5500);
  const open=get('open-registry'),create=get('admin-cluster-create-btn'),back=get('back-to-explorer');
  const modal=get('admin-cluster-modal'),code=get('cluster-code-input'),zk=get('cluster-conn-zkQuorum');
  const seen=new Set();
  for (const [locale,width,theme] of [['zh-TW',375,'dark'],['zh-CN',390,'light'],['ja',375,'light'],['en',1366,'dark']]){
    await size(width,width===375?812:width===390?844:768);
    await page.evaluate(([language,mode])=>{
      localStorage.setItem('bdp.console.locale',language);
      localStorage.setItem('bdp-theme',mode);
    },[locale,theme]);
    empty=locale!=='zh-CN';
    await page.goto(base+'/explorer',{waitUntil:'domcontentloaded'});
    const tab=get('explorer-tab-hbase');
    await tab.click();
    await open.press('Enter');await create.waitFor();await wait(500);
    console.log(locale,await active());
    assert.equal(await active(),'back-to-explorer');
    assert.equal(await page.locator('.reg-tools select').first().inputValue(),'HBASE');
    if(locale==='zh-TW')await shot('r54-arrival-after');
    await create.press('Enter');await modal.waitFor();await wait(210);
    assert.equal(await active(),'cluster-code-input');
    assert.equal(await get('cluster-type-btn-HBASE').getAttribute('aria-pressed'),'true');
    assert.equal(await page.evaluate(()=>document.documentElement.classList.contains('dark')),theme==='dark');
    assert.doesNotMatch(await modal.innerText(),/X-BDP|Plugin typeCode|JSON Schema|quorum hosts/);
    assert(await zk.evaluate(el=>el.required&&el.labels.length&&el.getBoundingClientRect().bottom<innerHeight));
    assert(await modal.locator('form').evaluate(el=>el.scrollWidth===el.clientWidth));
    const title=await zk.getAttribute('aria-label');
    assert(title);seen.add(title);
    await shot('r54-'+(locale==='ja'?'ja':width)+'-after');
    if(locale==='zh-TW'){
      await size(1366,768);await wait(180);await shot('r54-desktop-after');
      await size(width,812);
    }
    await code.fill('qa-keyboard');
    await page.keyboard.press('Tab');
    assert.equal(await active(),'cluster-name-input');
    await zk.fill('test.invalid');
    await get('cluster-type-btn-HBASE').press('Enter');
    assert.equal(await zk.inputValue(),'test.invalid');
    const port=get('cluster-conn-zkPort');
    await port.fill('65536');
    assert(await port.evaluate(el=>el.validity.rangeOverflow));
    await port.fill('2181');
    const auth=get('cluster-conn-authMode');
    assert.equal(await auth.inputValue(),'SIMPLE');
    await auth.selectOption('KERBEROS');
    assert(await get('cluster-conn-krb5ConfPath').isVisible());
    const notes=get('cluster-conn-reference');
    await notes.locator('summary').press('Enter');
    assert.match(await notes.innerText(),/zkQuorum/);
    if(locale==='en')await shot('r54-advanced');
    await page.keyboard.press('Escape');
    await get('confirm-dialog-cancel').press('Enter');
    assert.equal(await zk.inputValue(),'test.invalid');
    await page.keyboard.press('Escape');
    await page.waitForFunction(()=>document.activeElement?.dataset?.testid==='confirm-dialog-cancel');
    await page.keyboard.press('Tab');
    assert.equal(await active(),'confirm-dialog-confirm');
    await page.keyboard.press('Enter');
    await modal.waitFor({state:'hidden'});await wait(180);
    assert.equal(await active(),'admin-cluster-create-btn');
    if(locale==='zh-TW'||locale==='en')await page.goBack({waitUntil:'domcontentloaded'});
    else await back.press('Enter');
    await open.waitFor();await wait(300);
    assert.equal(await tab.getAttribute('aria-selected'),'true');
    assert.equal(await active(),'open-registry');
    if(locale==='zh-TW')await shot('r54-return');
    console.log(locale,'focus, constraints and return OK',empty?'empty discovery':'registered');
  }
  assert.equal(seen.size,4);
  await page.goto(base+'/admin',{waitUntil:'domcontentloaded'});
  await create.waitFor();
  assert.equal(await back.count(),0);
  for(const [a,b,w1,w2] of [['header-user-menu-btn','mobile-menu-btn',1280,375],['mobile-menu-btn','header-user-menu-btn',375,1280]]) {
  await size(w1,812);
  const fonts=()=>page.evaluate(()=>['--bdp-ui','--bdp-code'].map(k=>document.documentElement.style.getPropertyValue(k)));
  const original=await fonts();
  await get(a).click({timeout:5000});
  await get('font-settings').click({timeout:4000});
  await get('font-ui').waitFor({timeout:4000});
  for(const [kind,name] of [['ui','Noto Sans TC'],['code','Consolas']]){
    const sel=get('font-'+kind);const option=sel.locator('option').filter({hasText:name}).first();
    assert.equal(await option.count(),1);
    await sel.selectOption(await option.getAttribute('value'));
  }
  const applied=await fonts();
  assert.match(applied[0],/^"Noto Sans TC"/);
  assert.match(applied[1],/^"Consolas"/);
  await size(w2,812);await wait(200);await get('font-cancel').click();const focus=()=>page.evaluate(()=>document.activeElement.getAttribute('data-testid')||document.activeElement.tagName);
  console.log(w1,w2,await focus());await wait(500);console.log('settled',await focus());assert.equal(await focus(),b);
  assert.deepEqual(await fonts(),original);
}
  assert.deepEqual(writes,[]);
  console.log('Direct admin entry, font return and no writes OK');
}
