// Serve only the isolated build and read-only synthetic fixtures. Never forward API traffic.
import {createServer} from 'node:http';
import {createRequire} from 'node:module';
import {fileURLToPath} from 'node:url';
import {readFileSync,mkdirSync} from 'node:fs';
import assert from 'node:assert/strict';
const {chromium}=createRequire(import.meta.url)(process.env.BDP_PW||'playwright');
const dist=fileURLToPath(new URL('../dist/',import.meta.url));
const shots=fileURLToPath(new URL('../../target/r69-shots/',import.meta.url));
mkdirSync(shots,{recursive:true});
const before=process.argv.includes('--before');
const statement='SELECT user_id, count(*) FROM qa.events GROUP BY user_id';
const script='DELETE FROM qa.events WHERE id = 9;\n'+statement+'\n; SELECT 2';
const source={id:85,name:'QA Sandbox',type:'MYSQL_SQL',availability:'MAPPED',database:'qa',physicalClusterId:'qa'};
const task={id:8,code:'qa_counts',revision:9,publishedNo:0,state:'DRAFT',draft:{name:'每日事件彙總',type:source.type,folderId:0,
  datasourceId:85,owner:'synthetic',script,cron:'0 0 * * * ?',zone:'UTC',priority:1,params:{},edges:[],tags:'',description:'',
  timeoutSeconds:60,retrySeconds:60,maxRetries:0,maxParallel:1,idempotent:false,confirmed:true}};
const capabilities=['scheduler:task:testrun','scheduler:task:create','scheduler:task:edit','scheduler:task:publish',
  'features:ai:dialogue','scheduler:lineage:view','scheduler:instance:log'];
const permissions=['menu:scheduler','tab:scheduler:task','scheduler:task:view','tab:scheduler:instance','scheduler:instance:view',
  ...capabilities.flatMap(x=>[x,'button:'+x])];
const actor={id:1,status:'ACTIVE',username:'synthetic',displayName:'Studio QA',role:'DATA_DEVELOPER',permissions};
const data={'/auth/me':actor,'/auth/csrf':{},'/environments':[{id:2,envCode:'sandbox',envName:'Sandbox',defaultEnv:true,status:'ACTIVE'}],
  '/offline-tasks':[task],'/offline-tasks/sources':[source],'/offline-tasks/runtime':{enabled:true}};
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
const dest=origin+'/offline-tasks';
await stop();await serve(port);
const browser=await chromium.launch({channel:'msedge',headless:true});

async function screenshot(p,key){await p.bringToFront();await p.screenshot({path:shots+key+'.png',animations:'disabled',timeout:15000})}
const legacyKey='bdp.integration.1.1.2';
async function setup(locale,width){
  const ctx=await browser.newContext({viewport:{width,height:width===375?812:width===390?844:768},serviceWorkers:'block'});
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
async function exercise(locale,width){
  const ctx=await setup(locale,width);
  const p=await ctx.newPage(), test=id=>p.getByTestId(id);
  const prefix=(before?'before':'after')+'-'+locale+'-'+width+'-';
  const record={locale,width};
  const journal=[], runs=[], keys=[];
  const instance=(id,state,reason=null)=>({id,taskId:8,state,reason,slot:'E'+id,attemptNo:state==='QUEUED'?0:1,createdAt:1798600000000,updatedAt:1798600015000,firstDispatchAt:1798600010000,attemptStartedAt:1798600010000,attemptFinishedAt:1798600015000,versionNo:0});
  const box=async s=>!(await s.count())?-1:Math.round((await s.boundingBox())?.y??-1);
  const measure=async stage=>{
    record[stage]=[await box(test('editor-run')),await box(p.locator('.bd-console')),await box(p.locator('.bd-results')),await p.evaluate(()=>document.activeElement.tagName)];
    if(locale==='zh-TW'||(width===375 && stage==='result'))await screenshot(p,prefix+stage);
  };
  await p.route('**/api/v1/offline-tasks/**',async route=>{
    const req=route.request(),path=new URL(req.url()).pathname;
    const reply=data=>route.fulfill({json:{success:true,data}});
    if(path.endsWith('/8/editor-runs')&&req.method()==='POST'){
      journal.push(req.postDataJSON());
      runs.unshift(instance(49,'FAILED','Syntax error at line 1'));
      return reply(49);
    }
    if(path.endsWith('/8/testrun')&&req.method()==='POST'){
      keys.push(new URL(req.url()).searchParams.get('requestId'));
      if(keys.length===1)return route.abort();
      runs.unshift({...instance(50,'QUEUED'),slot:'T-qa',firstDispatchAt:null,attemptStartedAt:null,attemptFinishedAt:null});
      return reply(50);
    }
    if(path.endsWith('/instances')){
      if(runs.length)await new Promise(r=>setTimeout(r,150));
      return reply(runs);
    }
    if(path.endsWith('/logs'))return reply([]);
    await route.fallback();
  });
  try{
    p.on('console',msg=>{if(/same key|React error/i.test(msg.text()))errors.push(msg.text())});
    await p.goto(dest);
    await p.getByRole('button',{name:/qa_counts #8/}).first().click();
    const editor=p.locator('.bd-editor .cm-content'),run=test('editor-run'),review=test('editor-review');
    await run.waitFor();
    await measure('open');
    const normal=p.viewportSize();
    if(width<600)await p.setViewportSize({width,height:width===375?460:490});
    await editor.focus();
    for(const key of ['Control+Home','ArrowDown','Home','Shift+End'])await p.keyboard.press(key);
    await measure('select');
    const exposed=locator=>locator.evaluate(e=>{
      const rect=e.getBoundingClientRect();
      return [2,rect.height-2].every(y=>e.contains(document.elementFromPoint(rect.x+rect.width/2,rect.top+y)));
    });
    if(!before)assert.ok(await exposed(run),'review action obscured');
    await run.click();
    assert.equal(await review.locator('pre').textContent(),statement);
    await p.keyboard.press('Escape');await review.waitFor({state:'hidden'});
    assert.equal(journal.length,0);
    await run.click();
    await review.locator('button').last().click();
    await p.locator('.bd-results').waitFor();
    await p.waitForTimeout(250);
    assert.equal(journal.length,1);assert.equal(journal[0].script,statement);assert.equal(journal[0].confirmWrite,false);
    await measure('result');
    if(!before){
      assert.equal(await p.locator('.bd-console').evaluate(e=>e===document.activeElement),true);
      const problem=p.locator('.bd-results .bd-error').first();
      record.reason=await box(problem);
      assert.ok(await exposed(problem),'reason obscured');
      const snapshot=p.locator('.bd-receipt');
      assert.match(await test('run-timing').innerText(),/10 s.*5 s.*15 s/);
      await snapshot.locator('summary').click();
      assert.equal(await snapshot.locator('pre').textContent(),statement);
      if(locale==='zh-TW'&&width===375)await screenshot(p,prefix+'receipt');
      await test('return-editor').click();
      await p.waitForFunction(()=>document.activeElement?.classList.contains('cm-content'));
      await p.waitForTimeout(120);
      await measure('back');
      await run.click();
      assert.equal(await review.locator('pre').textContent(),statement);
      await p.keyboard.press('Escape');await review.waitFor({state:'hidden'});
      assert.equal(journal.length,1);
      const full=p.locator('.bd-actions button[title]').filter({has:p.locator('svg.lucide-play')}).first();
      const confirm=test('confirm-dialog-confirm');
      await full.click();
      assert.equal(await test('confirm-dialog-overlay').locator('code').textContent(),script);
      assert.ok(await confirm.isDisabled());
      await test('confirm-dialog-cancel').click();
      assert.deepEqual(keys,[]);
      if(locale==='zh-TW'){
        for(let i=0;i<2;i++){
          await full.click();
          assert.ok(await confirm.isDisabled());
          await test('confirm-dialog-overlay').getByRole('checkbox').check();
          await confirm.click();
          if(i===0)await test('offline-action-error').waitFor();
        }
        await p.locator('.bd-results option[value="50"]').waitFor({state:'attached'});
        assert.equal(keys.length,2);assert.match(keys[0],/^[a-f0-9-]{36}$/);assert.equal(keys[0],keys[1]);
        assert.match(await test('run-timing').innerText(),/尚未派發/);
        assert.equal(await p.locator('[data-testid=offline-page] > .bd-badge.ok').count(),0);
        assert.equal(await p.locator('.bd-results input[type=search]').count(),0);
        await screenshot(p,prefix+'queued');
        Object.assign(runs[0],{state:'RUNNING',attemptNo:1,firstDispatchAt:1798600010000,attemptStartedAt:1798600010000});
        const refresh=p.locator('[data-testid=offline-page] > header > button').last();
        await refresh.click();await p.getByText(/已派發，尚未收到/).waitFor();
        Object.assign(runs[0],{state:'SUCCESS',attemptFinishedAt:1798600015000,reason:'affectedRows=1'});
        await refresh.click();await p.locator('.bd-results').getByText(/10 s.*5 s.*15 s/).waitFor();
        assert.equal(await p.locator('.bd-results select').inputValue(),'50');
        await p.locator('.bd-console').scrollIntoViewIfNeeded();
        if(width===1366)await screenshot(p,prefix+'success');
        assert.equal(keys.length,2);
      }
      await p.setViewportSize(normal);
      await editor.focus();await p.keyboard.press('Control+End');await p.keyboard.type(' /* keep */');
      await test('return-editor').click();
      await p.waitForFunction(()=>document.activeElement?.classList.contains('cm-content'));
      await p.keyboard.type('!');
      assert.ok((await editor.innerText()).endsWith(' /* keep */!'));
      assert.equal(journal.length,1);
      assert.ok(await p.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
    }
    console.log(JSON.stringify(record));
  }catch(e){console.error((await p.locator('body').innerText()).slice(-650));await screenshot(p,'inspect');throw e}
  finally{await ctx.close()}
}
try{
 for(const locale of before?['zh-TW']:['zh-TW','zh-CN','en','ja'])for(const width of [375,390,1366])await exercise(locale,width);
 assert.deepEqual(writes,[]);assert.deepEqual(errors,[]);
}finally{await browser.close();await stop();console.log({port,closed:!server.listening,writes,errors});}
