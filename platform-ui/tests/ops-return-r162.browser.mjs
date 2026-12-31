import {selectionSite} from './selection-site.mjs';
import {fileURLToPath} from 'node:url';
import assert from 'node:assert/strict';

const site=await selectionSite('r162',{touch:true});
const {actor,data,before,setup}=site;
const origin=new URL(site.dest).origin;
const target='instance-KAFKAa';
const phase=before?'before':'after';
actor.permissions=['menu:ops','tab:ops:components','ops:components:view',
  'menu:jobs','tab:jobs:job','jobs:job:view','menu:datasources','tab:datasources:datasource','datasources:datasource:view'];
const now=Date.parse('2026-12-31T04:00:00Z');
const health=instanceCode=>({instanceCode,displayName:instanceCode,componentType:'KAFKA',
  status:'UP',checkedAt:new Date(now).toISOString(),latencyMs:3,metrics:{}});
const components=[...Array.from({length:23},(_,i)=>health('a'+i)),health('KAFKAa')];
data['/datasources']=[{id:71,environmentId:2,datasourceType:'KAFKA',datasourceCode:'KAFKAa',clusterCode:'KAFKAa'}];
data['/jobs']=[711,712,713].map(id=>({id,jobCode:'job'+id,jobName:'A79-'+(id-710),environmentId:2,
  datasourceIds:[id===713?75:71],sinkIds:[],status:id===711?'FAILED':'RUNNING',parallelism:1,jobConfig:{}}));

function measure(el){
  const rect=el.getBoundingClientRect();
  const header=document.querySelector('.app-canvas > div > header').getBoundingClientRect().bottom;
  const dock=document.querySelector('.safe-bottom-nav')?.getBoundingClientRect();
  const bottom=dock?.height?dock.top:innerHeight;
  const inner=el.closest('.app-canvas > .flex-1');
  return {top:rect.top,bottom:rect.bottom,inner:inner?.scrollTop,outer:scrollY,
    visible:rect.top>=header-1 && rect.bottom<=bottom+1,focus:document.activeElement===el};
}
try {
  for(const locale of before?['zh-TW']:['zh-TW','zh-CN','en','ja'])for(const width of [375,1366]){
    const ctx=await setup(locale,width);
    const page=await ctx.newPage();
    await page.clock.setFixedTime(now);
    await page.route(origin+'/ops',r=>r.fulfill({path:fileURLToPath(new URL('../dist/index.html',import.meta.url))}));
    data['/ops/components']=components;
    const act=el=>width===375?el.tap():el.press('Enter');
    const row=page.locator('#'+target);
    const get=id=>page.getByTestId(id);
    await page.goto(origin+'/ops');
    await row.waitFor();
    await page.locator('.ops-tools input[type=checkbox]').uncheck();
    const search=page.locator('.ops-filters input');
    await search.fill('kafka');
    const ok=page.locator('.ops-summary [data-group=ok]');
    await act(ok);
    assert.equal(await page.locator('.ops-instances article').count(),24);
    await act(row);
    const link=get('component-row-KAFKAa').getByRole('button',{name:/A79-1/});
    await link.waitFor();
    await link.evaluate(el=>el.scrollIntoView({block:'center'}));
    const start=await row.evaluate(measure);
    assert.ok(start.visible,JSON.stringify(start));
    if(locale==='zh-TW')await site.screenshot(page,phase+'-'+width+'-source');
    await act(link);
    await page.locator('#job-711[aria-expanded=true]').waitFor();
    assert.equal(await page.locator('#job-713').count(),0);
    assert.equal(await page.locator('#job-712').count(),1);
    assert.match(await get('inspection-scope').innerText(),locale==='en'?/2 of 2 jobs/:locale==='ja'?/2 件中 2 件/:/2 \/ 2/);
    await act(get('ops-return'));
    await page.locator('#'+target+':focus').waitFor();
    const end=await row.evaluate(measure);
    console.log(phase,locale,width,JSON.stringify({start,end}));
    if(locale==='zh-TW')await site.screenshot(page,phase+'-'+width+'-return');
    assert.equal(end.focus,true);
    assert.equal(await ok.getAttribute('aria-pressed'),'true');
    assert.equal(await search.inputValue(),'kafka');
    assert.equal(await row.getAttribute('aria-expanded'),'true');
    if(before&&width===375){
      assert.equal(end.visible,false);
      assert.equal(end.inner,0);
    }else{
      assert.equal(end.visible,true);
      assert.ok(Math.abs(end.top-start.top)<=1);
    }
    if(!before && locale==='zh-TW'){
      // Hold only the read on return. Navigating elsewhere while it waits takes precedence.
      await act(link);
      await page.locator('#job-711[aria-expanded=true]').waitFor();
      const gate=Promise.withResolvers();
      const loading=page.waitForRequest(origin+'/api/v1/jobs');
      await page.route(origin+'/api/v1/jobs',async route=>{
        await gate.promise;
        await route.continue();
      },{times:1});
      try{
        await act(get('ops-return'));
        await loading;
        await search.click();
      }finally{gate.resolve()}
      await link.waitFor();
      await page.evaluate(()=>new Promise(done=>requestAnimationFrame(()=>requestAnimationFrame(()=>done()))));
      assert.ok(await search.evaluate(el=>el===document.activeElement));
      console.log(locale,width,'delayed refresh preserved new search focus');

      // A user may rotate the device or resize the browser before returning.
      await act(link);
      await page.locator('#job-711[aria-expanded=true]').waitFor();
      await page.setViewportSize(width===375?{width:1366,height:768}:{width:375,height:812});
      await get('ops-return').click();
      await page.locator('#'+target+':focus').waitFor();
      const resized=await row.evaluate(measure);
      assert.ok(resized.visible,JSON.stringify(resized));
      console.log(locale,width,'resized',JSON.stringify(resized));
    }
    await ctx.close();
  }
  assert.deepEqual(site.errors,[]);
  assert.deepEqual(site.writes,[]);
  console.log({port:site.port,forwarded:site.writes.length});
}finally{
  await site.browser.close();
  await site.stop();
}
