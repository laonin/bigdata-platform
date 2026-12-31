import assert from 'node:assert/strict';
import {fileURLToPath} from 'node:url';
import {selectionSite} from './selection-site.mjs';

const site=await selectionSite('r159',{touch:true,timezoneId:'Asia/Taipei'});
const {before,actor,data}=site;
const origin=new URL(site.dest).origin;
const phase=before?'before':'after';
const now=Date.parse('2026-12-31T03:02:51Z');
const iso=delta=>new Date(now+delta).toISOString();
const report=(name,latencyMs,status='UP',checkedAt=iso(0))=>({
  instanceCode:name,displayName:name,latencyMs,status,checkedAt,componentType:'KAFKA',metrics:{},
  message:status==='DOWN'?'TimeoutException':''
});
const rows=[report('zero',0),report('slow',150,'DOWN'),report('old',900,'UP',iso(-48*3600000)),
  report('new',30),report('never',0,'UNKNOWN',null)];
const locales=[
  ['zh-TW','已過期','未探測','近 3 分鐘'],
  ['zh-CN','已过期','未探测','近 3 分钟'],
  ['en','Stale','Not probed','Last 3 minutes'],
  ['ja','期限切れ','未測定','直近 3 分']
];
let probes=0;
const clockOnly=process.argv.includes('--clock-only');
try {
  for(const [locale,stale,none,scope] of clockOnly?[]:before?locales.slice(0,1):locales)for(const width of [375,1366]){
    const canProbe=locale==='zh-TW';
    actor.permissions=['menu:ops','tab:ops:components','ops:components:view',
      ...(canProbe?['ops:components:probe','button:ops:components:probe']:[])];
    data['/ops/components']=rows;
    const ctx=await site.setup(locale,width);
    const page=await ctx.newPage();
    await page.clock.setFixedTime(now);
    await page.route(origin+'/ops',r=>r.fulfill({path:fileURLToPath(new URL('../dist/index.html',import.meta.url))}));
    await page.route(origin+'/api/v1/ops/components/old/probe',r=>{
      assert.ok(canProbe);
      assert.equal(r.request().method(),'POST');
      probes++;
      const updated=report('old',60);
      data['/ops/components']=rows.map(row=>row.instanceCode==='old'?updated:row);
      return r.fulfill({json:{success:true,data:updated}});
    });
    const summary=page.locator('.ops-summary');
    const btn=name=>summary.locator('[data-group='+name+']');
    const row=name=>page.locator('#instance-'+name);
    const numbers=()=>summary.locator('button strong').allTextContents();
    const tap=locator=>width===375?locator.tap():locator.press('Enter');
    await page.goto(origin+'/ops');
    await row('old').waitFor();
    const auto=page.locator('.ops-tools input[type=checkbox]');
    if(await auto.isChecked())await auto.uncheck();
    if(locale==='zh-TW')await site.screenshot(page,phase+'-'+width+'-mixed');
    const text=await summary.innerText();
    console.log(phase,width,locale,await numbers(),text.replaceAll('\n',' '));
    if(before){
      assert.deepEqual(await numbers(),['5','1','1','3']);
      assert.match(text,/360 ms/);
      assert.doesNotMatch(await row('zero').innerText(),/0 ms/);
      await ctx.close();
      continue;
    }
    assert.deepEqual(await numbers(),['5','1','2','2']);
    assert.ok(text.includes('60 ms')&&text.includes('3/5'),text);
    assert.ok((await row('old').innerText()).includes(stale));
    assert.ok((await row('old').innerText()).includes('2026'));
    assert.ok((await row('never').innerText()).includes(none));
    assert.match(await row('zero').innerText(),/0 ms/);
    const help=page.getByTestId('probe-scope');
    assert.ok((await help.innerText()).includes(scope));
    await tap(help.locator('summary'));
    assert.ok((await help.innerText()).includes(stale));
    if(locale==='zh-TW')await site.screenshot(page,'after-'+width+'-scope');
    await tap(help.locator('summary'));
    await tap(btn('ok'));
    assert.equal(await row('old').count(),0);
    assert.equal(await row('zero').count(),1);
    await tap(btn('unknown'));
    await tap(row('old'));
    assert.match(await page.getByTestId('component-row-old').innerText(),/900 ms/);
    const single=page.getByTestId('probe-btn-old');
    if(canProbe){
      await tap(single);
      await row('old').waitFor({state:'hidden'});
      assert.deepEqual(await numbers(),['5','1','1','3']);
      assert.match(await summary.innerText(),/4\/5/);
    }else{
      assert.equal(await single.count(),0);
      assert.equal(await page.getByTestId('ops-hero-refresh').count(),0);
    }
    assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
    data['/ops/components']=[report('zero',0),report('none',null),report('ahead',15,'UP',iso(20000))];
    await page.reload();
    await row('ahead').waitFor();
    assert.match(await summary.innerText(),/\b0 ms/);
    assert.match(await summary.innerText(),/1\/3/);
    assert.equal(await row('ahead').locator('[data-group=unknown]').count(),1);
    assert.doesNotMatch(await row('none').innerText(),/0 ms/);
    await ctx.close();
  }
  if(!before){
    actor.permissions=['menu:ops','tab:ops:components','ops:components:view'];
    const ctx=await site.setup('zh-TW',375);
    const page=await ctx.newPage();
    await page.clock.install({time:now});
    await page.route(origin+'/ops',r=>r.fulfill({path:fileURLToPath(new URL('../dist/index.html',import.meta.url))}));
    data['/ops/components']=[{...report('flink',27),componentType:'FLINK',metrics:{slotsTotal:96,slotsAvailable:30}}];
    let reads=0;
    page.on('request',req=>{if(req.url().endsWith('/ops/components'))reads++});
    await page.goto(origin+'/ops');
    const capacity=page.getByTestId('slot-capacity');
    await capacity.waitFor();
    assert.equal(await capacity.innerText(),'66/96');
    await page.locator('.ops-tools input[type=checkbox]').uncheck();
    const initial=reads;
    await page.clock.fastForward(181000);
    await page.locator('#instance-flink [data-group=unknown]').waitFor();
    assert.equal(await capacity.count(),0);
    assert.equal(await page.getByTestId('ops-mean').count(),0);
    assert.equal(reads,initial);
    console.log('age 181 s: capacity and latency withdrawn, no polling');
    await ctx.close();
  }
  assert.equal(probes,before||clockOnly?0:2);
  assert.deepEqual(site.writes,[]);
  assert.deepEqual(site.errors,[]);
  console.log({port:site.port,probes,forwarded:site.writes.length});
} finally {
  await site.browser.close();
  await site.stop();
}
