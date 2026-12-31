// Serve only the isolated build and read-only synthetic fixtures. Never forward API traffic.
import {createServer} from 'node:http';
import {createRequire} from 'node:module';
import {fileURLToPath} from 'node:url';
import {readFileSync,mkdirSync} from 'node:fs';
import assert from 'node:assert/strict';
const {chromium}=createRequire(import.meta.url)(process.env.BDP_PW||'playwright');
const dist=fileURLToPath(new URL('../dist/',import.meta.url));
const shots=fileURLToPath(new URL('../../target/r68-shots/',import.meta.url));
mkdirSync(shots,{recursive:true});
const asset=(id,type,code)=>({id,datasourceCode:code,datasourceName:code,datasourceType:type,environmentId:2,
  clusterId:id+1,clusterCode:'qa_'+type,tableName:code,eventFormat:'flat-json',version:1,status:'ACTIVE',
  physicalVerified:true,schemaMetadata:{fields:{user_id:'LONG',channel:'STRING',currency:'STRING'}},
  candidateDimensions:['channel','user_id','currency'],connectionConfig:{},storageBinding:{}});
const assets=[asset(92,'KAFKA','ledger_events'),asset(80,'KAFKA','orders'),asset(4,'HBASE_SINK','user_features'),asset(5,'DORIS_SINK','daily_results')];
const capabilities=['jobs:job:launch','features:feature:draft','scheduler:task:create','scheduler:task:edit'];
const permissions=['menu:scheduler','tab:scheduler:task','scheduler:task:view','tab:scheduler:instance','scheduler:instance:view',
  'menu:jobs','tab:jobs:job','jobs:job:view','menu:features','tab:features:feature','features:feature:view',
  'menu:datasources','tab:datasources:datasource','datasources:datasource:view',...capabilities.flatMap(x=>[x,'button:'+x])];
const actor={id:1,status:'ACTIVE',username:'synthetic',displayName:'Design QA',role:'DATA_DEVELOPER',permissions};
const clusters=[{id:30,clusterCode:'qa_flink',clusterType:'FLINK',clusterName:'QA Flink',environmentId:2,status:'ACTIVE',health:'UNKNOWN',physicalVerified:true,physicalClusterId:'sandbox'}];
const data={'/auth/me':actor,'/auth/csrf':{},'/environments':[{id:2,envCode:'sandbox',envName:'Sandbox',defaultEnv:true,status:'ACTIVE'},
  {id:3,envCode:'sandbox2',envName:'Isolated',status:'ACTIVE'}],'/datasources':assets,'/offline-tasks/runtime':{enabled:false},'/clusters':clusters};
const writes=[],errors=[];
const server=createServer((req,res)=>{
  const path=new URL(req.url,'http://127.0.0.1').pathname;
  res.setHeader('Cache-Control','no-store');
  if(req.method!=='GET'){writes.push(path);res.writeHead(405);return res.end()}
  if(path.startsWith('/api/v1/')){
    res.setHeader('Content-Type','application/json');
    return res.end(JSON.stringify({success:true,data:data[path.slice(7)]??[]}));
  }
  if(/^\/assets\/[\w.-]+\.(js|css)$/.test(path)){
    res.setHeader('Content-Type',path.endsWith('.css')?'text/css':'text/javascript');
    return res.end(readFileSync(dist+path.slice(1)));
  }
  if(!['/','/offline-tasks','/jobs','/features','/datasources','/login'].includes(path)){res.writeHead(404);return res.end()}
  res.setHeader('Content-Type','text/html; charset=utf-8');return res.end(readFileSync(dist+'index.html'));
});
const serve=port=>new Promise(resolve=>server.listen(port,'127.0.0.1',resolve));
const stop=()=>new Promise(resolve=>{server.close(resolve);server.closeAllConnections()});
await serve(0);
const port=server.address().port;
const origin='http://127.0.0.1:'+port;
const dest=origin+'/offline-tasks?view=integration';
const browser=await chromium.launch({channel:'msedge',headless:true});
const get=(page,id)=>page.getByTestId('stream-'+id);
async function screenshot(p,key){await p.bringToFront();await p.screenshot({path:shots+key+'.png',animations:'disabled',timeout:15000})}
const legacyKey='bdp.integration.1.1.2';
async function setup(locale,width){
  const ctx=await browser.newContext({viewport:{width,height:width===375?812:768},serviceWorkers:'block'});
  await ctx.route('**/*',route=>new URL(route.request().url()).origin===origin?route.continue():route.abort());
  ctx.setDefaultTimeout(9000);
  ctx.on('page',p=>p.on('pageerror',error=>errors.push(error.message)));
  await ctx.addInitScript(([locale,width])=>{
    if (location.protocol !== 'http:' && location.protocol !== 'https:') return;
    if(!localStorage.getItem('bdp.console.locale'))localStorage.setItem('bdp.console.locale',locale);
    localStorage.setItem('bdp-theme',width===375?'dark':'light');
  },[locale,width]);
  return ctx;
}
async function bind(page,source,sink,field){
  await get(page,'input').selectOption(String(source));
  await get(page,'output').selectOption(String(sink));
  await get(page,'design').locator('input[value="'+field+'"]').check();
}
async function baseline(){
  const ctx=await setup('zh-TW',1366);
  const p=await ctx.newPage();await p.goto(dest);
  await bind(p,92,5,'channel');await get(p,'save').click();
  const first=await p.evaluate(k=>localStorage.getItem(k),legacyKey);
  await bind(p,80,4,'user_id');await get(p,'save').click();
  await p.reload();await get(p,'input').waitFor();
  const last=await p.evaluate(k=>localStorage.getItem(k),legacyKey);
  assert.equal(JSON.parse(first).input.id,92);
  assert.equal(JSON.parse(last).input.id,80);
  assert.equal(JSON.parse(last).revision,2);
  assert.equal(await get(p,'new').count(),0);
  await screenshot(p,'before');
  console.log('R66 single slot #92 → #80 r2. No previous design after reload.');
  await ctx.close();
}
async function verify(){
  await stop();await serve(port);console.log('R68 isolated restart',port);
  if(process.argv.includes('--jobs')||process.argv.includes('--checks')){
    process.env.BDP_JOB_TEST_PORT=String(port);
    const {checkJobForm,checkJobSubmit,checkJobRevocation}=await import('./create-job.browser.mjs');
    for(const check of process.argv.includes('--checks')?[checkJobSubmit,checkJobRevocation]:[checkJobForm]){
      const ctx=await setup('zh-TW',1366);
      const page=await ctx.newPage();await page.goto(dest);
      try{await check(page,async()=>{});console.log(check.name,'OK')}
      catch(error){console.error((await page.locator('body').innerText()).slice(-450));throw error}
      finally{await ctx.close()}
    }
    return;
  }
  for(const locale of process.argv.includes('--short')?['zh-TW']:['zh-TW','zh-CN','en','ja']){
    for(const width of [375,1366]){
      const ctx=await setup(locale,width),p=await ctx.newPage();
      const key=locale+'-'+width;
      const field=get(p,'name'),rows=get(p,'row');
      const openList=async()=>{
        if(await get(p,'library').getAttribute('aria-expanded')==='false')await get(p,'library').click();
        await rows.first().waitFor();
      };
      const pick=async name=>{await openList();await rows.filter({hasText:name}).first().click()};
      const save=async name=>{
        await field.fill(name);
        await get(p,'save').click();
        await p.waitForFunction(n=>document.getElementById('stream-status').innerText.includes(n),name);
      };
      const confirm=p.getByTestId('confirm-dialog-confirm');
      const checkWidth=async()=>assert.ok(await p.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
      let first='Ledger · 日結';const second='Orders · 注文';
      const original=JSON.stringify({input:{id:92,cluster:93,version:1},output:{id:5,cluster:6,version:1},
        dimensions:['user_id'],revision:7,changed:1735718400000});
      try{
        await p.goto(origin+'/');await p.evaluate(([k,v])=>localStorage.setItem(k,v),[legacyKey,original]);
        await p.goto(dest);
        await get(p,'open').waitFor();
        assert.match(await p.locator('#stream-status').innerText(),/r7/);
        assert.equal(await get(p,'input').inputValue(),'92');
        assert.ok(await get(p,'design').locator('input[value="user_id"]').isChecked());
        await save(first);assert.match(await p.locator('#stream-status').innerText(),/r1/);
        await get(p,'new').click();
        assert.equal(await field.inputValue(),'');
        await bind(p,80,4,'channel');
        await field.fill(first);await get(p,'save').click();
        await p.locator('#stream-name[aria-invalid=true]').waitFor();
        assert.ok(await field.evaluate(node=>node===document.activeElement));
        await save(second);
        if(locale==='en'&&width===1366){
          const switcher=p.getByTestId('header-env-switcher');
          await field.fill('unsaved before switching');
          p.once('dialog',dialog=>dialog.dismiss());
          await switcher.selectOption('sandbox2');
          assert.equal(await field.inputValue(),'unsaved before switching');
          p.once('dialog',dialog=>dialog.accept());
          await switcher.selectOption('sandbox2');
          await p.waitForFunction(()=>document.querySelector('#stream-name')?.value==='');
          assert.equal(await rows.count(),0);
          await switcher.selectOption('sandbox');
          await p.waitForFunction(n=>document.querySelector('#stream-name')?.value===n,second);
          console.log('scope switch cancelled, confirmed, restored last saved design');
        }
        assert.equal(await p.evaluate(k=>localStorage.getItem(k),legacyKey),original);
        await openList();assert.equal(await rows.count(),3);
        await get(p,'search').fill('#80');assert.equal(await rows.count(),1);
        await get(p,'search').fill('nothing_matches');
        assert.equal(await rows.count(),0);
        await p.locator('.stream-find button').click();
        assert.ok(await get(p,'search').evaluate(node=>node===document.activeElement));
        await p.mouse.move(5,300);await p.mouse.wheel(0,-2000);await p.waitForTimeout(300);await checkWidth();await screenshot(p,key+'-list');
        await field.fill('pending');
        await pick(first);await confirm.waitFor();
        assert.ok(await p.getByTestId('confirm-dialog-cancel').evaluate(node=>node===document.activeElement));
        await p.keyboard.press('Escape');await confirm.waitFor({state:'hidden'});
        assert.equal(await field.inputValue(),'pending');
        await get(p,'new').click();await confirm.waitFor();await p.keyboard.press('Escape');
        assert.equal(await field.inputValue(),'pending');
        await pick(first);await confirm.click();
        assert.equal(await field.inputValue(),first);
        await p.reload();await field.waitFor();
        assert.equal(await field.inputValue(),first);
        assert.equal(await get(p,'output').inputValue(),'5');
        await get(p,'monitor').click();await p.getByTestId('jobs-new-btn').waitFor();
        assert.equal(await p.getByRole('dialog').count(),0);
        await p.getByTestId('return-design').click();
        assert.equal(await field.inputValue(),first);
        await get(p,'prepare').click();await p.locator('#job-code').waitFor();
        assert.equal(await p.getByRole('dialog').locator('[aria-pressed=true]').count(),2);
        await p.goBack();await field.waitFor();
        if(locale==='zh-TW' && width===1366){
          const q=await ctx.newPage();await q.goto(dest);await get(q,'name').waitFor();
          await get(q,'row').filter({hasText:first}).click();
          await get(q,'name').fill('parallel B');await field.fill('parallel A');
          // Both tabs edit revision 1. Exactly one save may advance the record.
          await Promise.all([p,q].map(tab=>get(tab,'save').evaluate(node=>node.click())));
          const hasAlert=tab=>tab.locator('#stream-status [role=alert]').waitFor({timeout:3500});
          await Promise.race([hasAlert(p),hasAlert(q)]);
          const [lost,won]=await p.locator('#stream-status [role=alert]').count()?[p,q]:[q,p];
          assert.ok(await get(lost,'save').isDisabled());assert.ok(await get(lost,'prepare').isDisabled());
          const winner=await get(won,'name').inputValue(),loser=await get(lost,'name').inputValue();
          assert.notEqual(winner,loser);
          assert.match(await won.locator('#stream-status').innerText(),/r2/);
          first=winner;
          await screenshot(lost,'conflict');
          await get(lost,'copy').click();await get(lost,'name').fill('recovered');await get(lost,'save').click();
          await lost.waitForFunction(()=>document.getElementById('stream-status').innerText.includes('recovered'));
          await Promise.all([p.reload(),q.reload()]);
          await Promise.all([get(p,'name').waitFor(),get(q,'name').waitFor()]);
          assert.equal(await get(won,'name').inputValue(),winner);assert.equal(await get(lost,'name').inputValue(),'recovered');
          assert.equal(await rows.count(),4);
          await q.close();console.log('two tabs retained winner and revision 1 copy');
        }
        await pick('Orders');
        assets[1].version++;assets[2].status='DISABLED';
        await get(p,'design').locator('.stream-main .stream-head button').click();
        await p.waitForFunction(()=>document.querySelector('[data-testid=stream-input]')?.value==='');
        assert.ok(await get(p,'prepare').isDisabled());assert.ok(await get(p,'save').isDisabled());
        await openList();
        const bad=rows.filter({hasText:'Orders'}).locator('.stream-problem');
        assert.match(await bad.innerText(),/v1.*v2/);assert.equal(await bad.locator('span').count(),2);
        await p.mouse.move(5,300);await p.mouse.wheel(0,-2000);await p.waitForTimeout(300);await checkWidth();await screenshot(p,key+'-stale');
        assets[1].version--;assets[2].status='ACTIVE';
        actor.permissions=permissions.filter(p=>!p.startsWith('button:'));await p.reload();await field.waitFor();
        assert.ok(await field.evaluate(node=>node.readOnly));
        assert.equal(await get(p,'save').count()+await get(p,'new').count()+await get(p,'copy').count(),0);
        await pick(first);assert.equal(await field.inputValue(),first);
        actor.permissions=permissions.filter(perm=>perm!=='datasources:datasource:view');
        await p.evaluate(()=>window.dispatchEvent(new Event('bdp-policy-changed')));await field.waitFor({state:'detached'});
        actor.id=2;actor.permissions=permissions;await p.reload();await field.waitFor();
        assert.equal(await field.inputValue(),'');assert.equal(await rows.count(),0);
        actor.id=1;
        console.log(key,'legacy, duplicate, search, dirty Esc, reload, monitor, prepare, stale, read-only, revoked, actor OK');
      }catch(error){
        console.error(key,p.url(),(await p.locator('body').innerText()).slice(-460));
        console.error(error.message);await screenshot(p,'error').catch(()=>{});throw error;
      }finally{await ctx.close()}
    }
  }
}
try{
  if(process.argv.includes('--before'))await baseline();
  else await verify();
  assert.deepEqual(writes,[]);assert.deepEqual(errors,[]);
}finally{await browser.close();await stop();console.log('loopback closed',port,'writes',writes.length,'errors',errors.length)}
