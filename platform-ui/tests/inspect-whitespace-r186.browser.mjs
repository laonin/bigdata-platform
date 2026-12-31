// Dist only. Every API call is intercepted and no model or database is used.
import assert from 'node:assert/strict';
import {createRequire} from 'node:module';
import {mkdirSync} from 'node:fs';
import {startIsolatedUi} from './ai-isolated.browser.mjs';
const {chromium}=createRequire(import.meta.url)('playwright');
const phase=process.argv[2]||'after';
assert.ok(['before','after'].includes(phase));
process.env.AI_TEST_EPHEMERAL='1';
const out='../target/r186-ui';
mkdirSync(out,{recursive:true});
const row={environmentId:1,datasourceId:11,sinkDatasourceId:22,jobId:4,storageType:'HBASE',targetTable:'test_summary',
  featureCode:'native',featureName:'Native',metricType:'MAX',amountField:'amount',dimensions:['user_id','currency'],
  windowType:'ROLLING',windowSizeSeconds:259200,id:2,version:7,status:1,lifecycleStage:'ONLINE',backfillStatus:'NONE',lookupDatasourceIds:[]};
const data={
  '/auth/me':{id:1,username:'synthetic',role:'VIEWER',permissions:['menu:features','tab:features:feature',
    'features:feature:view','features:feature:query','button:features:feature:query']},
  '/environments':[{id:1,envCode:'default',envName:'Lab',status:'ACTIVE'}],
  '/features':[row],'/features/2':row,'/features/2/verify-logs':[],'/auth/csrf':{},
  '/clusters':[],'/cluster-plugins':[],'/datasources':[],'/jobs':[],
};
async function run(browser,origin,width,lang){
  const mobile=width===375,errors=[],calls=[];
  const ctx=await browser.newContext({viewport:{width,height:mobile?812:768},isMobile:mobile,hasTouch:mobile,serviceWorkers:'block'});
  const page=await ctx.newPage();
  page.setDefaultTimeout(8000);
  await page.addInitScript(l=>localStorage.setItem('bdp.console.locale',l),lang);
  page.on('pageerror',e=>errors.push(e.message));
  const gate=Promise.withResolvers();
  await ctx.route('**/*',async route=>{
    const req=route.request(),url=new URL(req.url()),path=url.pathname.replace(/^\/api\/v1/,'');
    if(url.origin!==origin){errors.push('external request');return route.abort();}
    const ok=data=>route.fulfill({json:{success:true,data}});
    if(req.method()==='GET'){
      if(url.pathname==='/features'||url.pathname.startsWith('/assets/'))return route.continue();
      if(Object.hasOwn(data,path))return ok(data[path]);
    }
    if(path==='/features/2/query-value'&&req.method()==='POST'){
      const {dimensions:d}=req.postDataJSON();calls.push(d);
      if(d.currency==='HOLD')await gate.promise;
      const amount=d.currency==='\u00a0BTC'?4:d.currency==='BTC'?5:9;
      return ok({compositeKey:'user_id='+d.user_id+'#currency='+d.currency,found:true,baseVal:amount,rtDelta:0,totalVal:amount});
    }
    errors.push(req.method()+' '+path);
    return route.abort();
  });
  const id=k=>page.getByTestId(k),input=id('inspect-dim-input-currency'),submit=id('inspect-query-submit'),result=id('inspect-query-result');
  const activate=loc=>mobile?loc.tap():loc.press('Enter');
  const shot=tag=>page.screenshot({path:out+'/'+[phase,lang,width,tag].join('-')+'.png'});
  try{
    await page.goto(origin+'/features');
    await activate(id('feature-query-btn-2'));
    await input.fill('\u2003');
    await input.press('Enter');
    if(phase==='before'){
      await result.waitFor();
      assert.equal(calls[0].currency,'\u2003');
      await shot('space');
    }else{
      const hint={en:'blank',ja:'空白','zh-TW':'空白','zh-CN':'空白'}[lang];
      await page.getByText(hint,{exact:false}).first().waitFor();
      await shot('space');
      for(const v of [' ','\u00a0','\u3000','\u2003\u202f',' \u0085','\u1680','\u205f','\u2028\u2029']){
        await input.fill(v);
        await input.press('Enter');
        assert.equal(await input.getAttribute('aria-invalid'),'true');
        assert.ok(await submit.isDisabled());
      }
      assert.deepEqual(calls,[]);
      await input.fill('\u00a0BTC');
      await page.getByText('U+00A0',{exact:false}).first().waitFor();
      await activate(submit);
      await result.waitFor();
      assert.equal(await id('inspect-total-val').textContent(),'4');
      await shot('key');
      await input.fill('BTC');
      assert.equal(await result.count(),0);
      await activate(submit);
      await result.waitFor();
      assert.equal(await id('inspect-total-val').textContent(),'5');
      assert.deepEqual(calls.map(x=>x.currency),['\u00a0BTC','BTC']);
      await input.fill('HOLD');
      const pending=page.waitForRequest(r=>r.url().endsWith('/query-value'));
      await activate(submit);
      await pending;
      const read=page.waitForResponse(r=>r.url().endsWith('/query-value'));
      await id('inspect-dim-input-user_id').fill('\u3000');
      gate.resolve();
      await (await read).finished();
      await page.evaluate(()=>new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(resolve))));
      assert.ok(await submit.isDisabled());
      assert.equal(await result.count(),0);
      assert.equal(calls.length,3);
      assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
    }
    assert.deepEqual(errors,[]);
    console.log(phase,width,lang,'PASS',calls.length,'mock queries');
  }catch(error){
    console.error(errors,(await page.locator('body').innerText()).slice(-390));
    throw error;
  }finally{gate.resolve();await ctx.close();}
}
const site=await startIsolatedUi('dist','R186');
let browser;
try{
  browser=await chromium.launch({channel:'msedge',args:['--disable-background-networking','--disable-sync',
    '--disable-component-update','--disable-gpu','--renderer-process-limit=1',
    '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1']});
  for(const width of [375,1366])for(const lang of ['zh-TW','zh-CN','en','ja'])await run(browser,site.origin,width,lang);
}finally{await browser?.close();site.close();}
