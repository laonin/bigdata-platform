import assert from 'node:assert/strict';

const base='http://127.0.0.1:56472';

// Intercept only two read endpoints in this isolated browser, never create a node.
export async function workerChecks(page,shot) {
  assert.equal(new URL(page.url()).origin,base);
  page.setDefaultTimeout(8000);
  const now=Date.parse('2026-12-30T08:20:00Z');
  await page.clock.setFixedTime(new Date(now));
  const key='qa-compute-node-長名稱-'+ 'team_north_'.repeat(8)+'end-9831';
  const samples=[
    {workerId:'boundary-05',heartbeat:now+5000,capacity:1},
    {workerId:'node-east',heartbeat:now-3200,capacity:3},
    {workerId:'boundary-60',heartbeat:now-60000,capacity:2},
    {workerId:key,heartbeat:now-97000,capacity:0},
    {workerId:'no-time',heartbeat:null,capacity:null},
  ];
  let release;
  const barrier=new Promise(resolve=>{release=resolve});
  let mode='delay', runtime=false;
  const send=(route,data)=>data===null ? route.fulfill({status:503,json:{success:false,code:'UNAVAILABLE'}})
    : route.fulfill({json:{success:true,code:'OK',data}});
  await page.route(base+'/api/v1/offline-tasks/runtime',route=>send(route,runtime===null?null:{enabled:runtime}));
  await page.route(base+'/api/v1/offline-tasks/workers',async route=>{
    if(mode==='delay')await barrier;
    return send(route,mode==='error'?null:mode==='empty'?[]:mode==='many'?
      [...samples,...Array.from({length:95},(_,i)=>({workerId:'node-'+i,heartbeat:now-120000-i,capacity:8}))]:samples);
  });
  await page.evaluate(()=>{
    localStorage.setItem('bdp.console.locale','zh-TW');
    localStorage.setItem('bdp-theme','dark');
    localStorage.setItem('bdp-sidebar-collapsed','0');
  });
  await page.goto(base+'/offline-tasks',{waitUntil:'domcontentloaded'});
  const head=page.locator('[data-testid=offline-page]>header');
  await head.locator('input[type=checkbox]').uncheck();
  await head.locator('button').filter({hasText:'調度運維'}).click();
  const panel=page.locator('.worker-activity:visible');
  const refresh=head.locator('button').last();
  const expectText=async text=>panel.getByText(text,{exact:false}).first().waitFor();
  const rows=panel.locator('li');
  const signals=()=>rows.locator('[data-signal]').evaluateAll(els=>els.map(el=>el.dataset.signal));
  await expectText('讀取平台心跳記錄');
  await expectText('本機調度未啟用');
  assert.equal(await rows.count(),0);
  await shot('r58-loading');
  mode='mixed';release();
  await rows.nth(4).waitFor();
  await expectText('本機調度未啟用');
  assert.deepEqual(await signals(),['recent','recent','recent','stale','missing']);
  await page.locator('.ops-views button').filter({hasText:'執行節點'}).click();
  await rows.nth(4).waitFor();
  await page.clock.setFixedTime(new Date(now+1));
  await page.waitForTimeout(1200);
  assert.deepEqual(await signals(),['recent','recent','stale','stale','missing']);
  await page.clock.setFixedTime(new Date(now-1));
  await page.waitForTimeout(1200);
  assert.deepEqual(await signals(),['ahead','recent','recent','stale','missing']);
  await panel.locator('summary').press('Enter');
  await expectText('最多回傳最近 100 筆');
  await shot('r58-mixed');
  await panel.locator('summary').press('Space');
  await page.setViewportSize({width:375,height:812});await page.waitForTimeout(360);
  assert.equal(await rows.nth(3).locator('bdi').innerText(),key);
  assert.ok(await panel.evaluate(e=>e.scrollWidth<=e.clientWidth && [...e.querySelectorAll('li,bdi')].every(x=>x.scrollWidth<=x.clientWidth+1)));
  await shot('r58-mixed-phone');
  await rows.nth(3).evaluate(e=>e.scrollIntoView({block:'center'}));await page.waitForTimeout(360);
  await shot('r58-long');
  mode='error';runtime=true;
  await refresh.click();await expectText('無法讀取平台心跳');await expectText('本機調度已啟用');
  assert.equal(await rows.count(),0);
  assert.doesNotMatch(await panel.innerText(),/尚無|end-9831/);
  await shot('r58-error');
  mode='empty';
  await refresh.press('Enter');await expectText('平台尚無節點心跳記錄');
  assert.doesNotMatch(await panel.innerText(),/向管理員核對調度設定/);
  await shot('r58-empty-on');
  runtime=null;mode='many';
  await refresh.click();await expectText('無法讀取本機調度設定');await rows.nth(99).waitFor({state:'attached'});
  assert.equal(await rows.count(),100);
  await shot('r58-runtime-error');
  await rows.last().scrollIntoViewIfNeeded();await page.waitForTimeout(350);
  assert.ok(await rows.last().evaluate(e=>e.getBoundingClientRect().bottom<innerHeight-68));
  console.log('5 records, ±1ms clock crossings, partial failure, retry, 100 rows, final row above navigation');
}

// A five-second poll can finish after a manual refresh. Its older data must stay hidden.
export async function pollRace(page) {
  assert.equal(new URL(page.url()).origin,base);
  page.setDefaultTimeout(11000);
  let slow=false,hold,intercept;
  const pending=new Promise(r=>{intercept=r});
  const gate=new Promise(r=>{hold=r});
  const endpoint=base+'/api/v1/offline-tasks/workers';
  await page.route(endpoint,async route=>{
    const lag=slow;
    if (lag) {intercept();await gate;}
    return route.fulfill({json:{success:true,data:[{workerId:lag?'outdated':'latest',heartbeat:Date.now(),capacity:2}]}});
  });
  await page.evaluate(()=>localStorage.setItem('bdp.console.locale','en'));
  await page.goto(base+'/offline-tasks',{waitUntil:'domcontentloaded'});
  const head=page.locator('[data-testid=offline-page]>header');
  await head.locator('button').filter({hasText:'Operations'}).click();
  await page.locator('.ops-views button').filter({hasText:'Workers'}).click();
  const row=page.locator('.worker-activity li bdi');
  await row.waitFor();
  slow=true;
  await Promise.race([pending,page.waitForTimeout(9000).then(()=>{throw new Error('missing background poll')})]);
  slow=false;
  await head.locator('input[type=checkbox]').uncheck();
  const received=page.waitForResponse(endpoint);
  await head.getByRole('button',{name:'Refresh',exact:true}).click();
  await (await received).finished();
  const late=page.waitForResponse(endpoint);
  hold();
  await (await late).finished();
  await page.waitForTimeout(450);
  assert.equal(await row.textContent(),'latest');
  console.log('manual refresh wins over late polling response');
}
