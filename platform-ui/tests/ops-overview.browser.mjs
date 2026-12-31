import assert from 'node:assert/strict';

// Run in an isolated browser with the 20-component, 12-job fixture.
export async function verifyOverview(page,shot=async()=>{}){
const base='http://127.0.0.1:56472';
assert.equal(new URL(page.url()).origin,base);
const size=(width,height)=>page.setViewportSize({width,height});
const wait=ms=>page.waitForTimeout(ms);
const goto48=async(w,l)=>{
await size(w,w===375?812:w===390?844:768);
await page.evaluate(locale=>{localStorage.setItem('bdp.console.locale',locale);localStorage.setItem('bdp-theme',locale==='ja'?'light':'dark')},l);
await page.goto(base+'/ops',{waitUntil:'domcontentloaded'});await page.locator('.ops-instances article').first().waitFor();await wait(720);
};const metrics48=async()=>{const box=await page.locator('.ops-instances article').first().boundingBox();return Math.round(box.y)};
const unknown=page.locator('.ops-summary [data-group=unknown]');const qaKafka=page.locator('#instance-qa-kafka');
for(const [w,l] of [[1366,'zh-TW'],[390,'ja'],[375,'zh-TW']]){
await goto48(w,l);console.log('after',w,await metrics48());assert((await metrics48())<(w===1366?320:360));assert.equal(await page.locator('.ops-summary>div').count(),0);
await shot('r48-'+w+'-after');await unknown.press('Enter');await wait(240);assert.equal(await unknown.getAttribute('aria-pressed'),'true');assert.match(await qaKafka.innerText(),/12.*5/);assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));await shot('r48-'+w+'-unknown-after');
await qaKafka.press('Enter');await wait(180);const target=page.locator('.ops-context button').filter({hasText:'交易彙總'}).first();await target.click({timeout:3900});await wait(300);assert.equal(await page.locator('#job-1').getAttribute('aria-expanded'),'true');if(w===375)await shot('r48-detail');await page.locator('.ops-context button').filter({hasText:'←'}).first().press('Enter');await wait(300);
assert.equal(await unknown.getAttribute('aria-pressed'),'true');assert(await qaKafka.evaluate(e=>document.activeElement===e));if(w===375)await shot('r48-back');
}
await page.route('**/api/v1/jobs',r=>r.fulfill({status:503,json:{success:false,message:'QA unavailable'}}));
await goto48(375,'zh-TW');assert.equal(await page.locator('.ops-linked').count(),0);console.log('unloaded links hidden');
await page.unroute('**/api/v1/jobs');
await page.route('**/api/v1/ops/components',async r=>{const res=await r.fetch(),data=await res.json();for(const c of data.data){c.checkedAt=new Date().toISOString();c.latencyMs=27;if(c.componentType==='FLINK'){c.status='UP';c.metrics={slotsTotal:96,slotsAvailable:30}}}return r.fulfill({json:data})});
await goto48(390,'ja');assert.equal(await page.getByTestId('slot-capacity').innerText(),'66/96');assert.match(await page.locator('.ops-summary').innerText(),/27 ms/);await shot('r48-samples');console.log('capacity and probe visible');
}
