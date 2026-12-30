// Start, restart and close an isolated static build. No backend or dev proxy.
import {createServer} from 'node:http';
import {createRequire} from 'node:module';
import {readFileSync, mkdirSync} from 'node:fs';
import {fileURLToPath} from 'node:url';
import assert from 'node:assert/strict';

const {chromium} = createRequire(import.meta.url)(process.env.BDP_PW || 'playwright');
const before = process.argv.includes('--before');
const replay = process.argv.includes('--r100');
const dist = new URL(replay ? '../../target/r100/after/' : before ? '../../target/r88/baseline/' : '../dist/', import.meta.url);
const shots = fileURLToPath(new URL(replay ? '../../target/r100/r88-replay/' : '../../target/r88/replay/', import.meta.url));
mkdirSync(shots, {recursive:true});
const errors = [];
const server = createServer((req,res) => {
  const path = new URL(req.url,'http://127.0.0.1').pathname;
  const asset = /^\/assets\/[\w.-]+\.(js|css)$/.test(path);
  if (req.method !== 'GET' || (!asset && !['/explorer','/ops','/'].includes(path))) {
    errors.push('Rejected HTTP '+path);
    return res.writeHead(404).end();
  }
  const type = !asset ? 'text/html' : path.endsWith('.css') ? 'text/css' : 'text/javascript';
  res.writeHead(200, {'Cache-Control':'no-store','Content-Type':type+'; charset=utf-8'});
  res.end(readFileSync(new URL(asset ? path.slice(1) : 'index.html',dist)));
});
function listen(port) {
  return new Promise((resolve,reject) => {
    server.once('error', reject);
    server.listen(port,'127.0.0.1', () => {
      server.off('error', reject);
      resolve(server.address().port);
    });
  });
}
function stop() {
  return new Promise(resolve => { server.close(resolve); server.closeAllConnections(); });
}
async function start(port) {
  try { return await listen(port); }
  catch (err) { if(err.code !== 'EADDRINUSE') throw err; return listen(0); }
}
const first = await start(18184);
await stop();
const origin = 'http://127.0.0.1:'+await start(first);
console.log('Restarted',origin,before?'baseline':'regression');
const permissions = ['menu:explorer','tab:explorer:doris','explorer:doris:view','explorer:doris:sql',
  'button:explorer:doris:sql','menu:ops','tab:ops:components','ops:components:view'];
const actor = {id:88,status:'ACTIVE',username:'synthetic',displayName:'QA 88',role:'DATA_DEVELOPER',permissions};
const environments = ['qa_a','qa_b'].map((envCode,i) =>
  ({id:i+1,envCode,envName:'QA '+(i?'B':'A'),defaultEnv:!i,status:'ACTIVE'}));
const sources = ['same','other'].map(id =>
  ({id,name:id,feHost:'fixture.invalid',queryPort:1,source:'QA',defaultDatabase:'ledger'}));
const draft = 'SELECT 88 AS qa88_draft';
function latch() {
  let release;
  const waiting = new Promise(resolve => {release=resolve;});
  return {waiting,release};
}

async function run(browser,width,locale='zh-TW',viewer=false) {
  const mobile = width===375;
  const ctx = await browser.newContext({viewport:{width,height:mobile?812:850},
    isMobile:mobile,hasTouch:mobile,serviceWorkers:'block'});
  ctx.setDefaultTimeout(10000);
  await ctx.addInitScript(locale => {
    if(location.protocol!=='http:') return;
    localStorage.setItem('bdp.console.locale',locale);
    localStorage.setItem('bdp-theme','light');
  }, locale);
  let slow, mode='full', inventory='ok';
  const calls = [];
  await ctx.route('**/*', async route => {
    const req=route.request(), url=new URL(req.url());
    if(url.origin!==origin) { errors.push('Off-site request blocked'); return route.abort(); }
    if(!url.pathname.startsWith('/api/v1/')) return route.continue();
    const path=url.pathname.slice(7), env=req.headers()['x-bdp-environment'];
    let data;
    if(req.method()==='POST' && /^\/explorer\/doris\/(same|other)\/sql$/.test(path)) {
      const body=req.postDataJSON();
      calls.push({env,source:path.split('/')[3],...body});
      const gate=slow;
      slow=undefined;
      const truncated=mode==='cut';
      const marker=gate?'QA88_LATE':env+'_QA88_RESULT';
      data={database:body.database,statementType:'SELECT',elapsedMs:9,columns:['marker','memo'],
        rowCount:truncated?body.limit:1,truncated,
        rows:Array.from({length:truncated?body.limit:1},(_,i)=>({marker,
          memo:truncated && i===1?'z'.repeat(8192)+'...[truncated]':'literal...[truncated]'}))};
      if(gate) {gate.started.release();await gate.waiting;}
      try {await route.fulfill({json:{success:true,data}});}
      finally {gate?.done.release();}
      return;
    }
    if(req.method()!=='GET') {errors.push('Unexpected write '+path);return route.abort();}
    if(path==='/auth/me') {
      const grants = viewer ? permissions.filter(code=>!code.endsWith(':sql')) : permissions;
      data={...actor,permissions:locale==='ja'?[...grants,'tab:explorer:kafka','explorer:kafka:view']:grants};
    }
    else if(path==='/auth/csrf') data={};
    else if(path==='/environments') data=environments;
    else if(path==='/explorer/clusters') {
      if(inventory==='fail') return route.fulfill({status:503,json:{success:false,message:'Fixture unavailable'}});
      data={doris:inventory==='empty'?[]:sources,kafka:[],hbase:[]};
    } else if(path.endsWith('/databases')) data=[{name:'ledger',system:false},{name:'books',system:false}];
    else if(path.endsWith('/tables')) data=[{database:path.split('/')[5],name:'entries',tableType:'BASE TABLE'}];
    else if(path.startsWith('/ops/')) data=[];
    else { errors.push('Unknown API '+path);return route.abort(); }
    await route.fulfill({json:{success:true,data}});
  });
  const p=await ctx.newPage();
  p.on('pageerror',e=>errors.push(e.message));
  const id=name=>p.getByTestId(name), editor=id('doris-sql-editor'), runBtn=id('doris-sql-run-btn'),
    env=id('header-env-switcher'), cluster=id('explorer-doris-cluster-select'), result=id('doris-sql-result'),
    keep=id('keep-doris-draft'), confirm=id('confirm-dialog-confirm'), bind=id('bind-doris-draft');
  const nav=dest=>id((mobile?'mobile':'sidebar')+'-nav-'+dest).click();
  const directKeep=()=>keep.evaluate(el=>el.tagName==='BUTTON');
  const approveKeep=async()=>{
    if(await directKeep()) return keep.click();
    assert.equal(await keep.isChecked(),false);
    await keep.check();
    await confirm.click();
  };
  const shot=async name=>{
    if(locale!=='zh-TW') return;
    await p.screenshot({path:shots+(before?'before':'after')+'-'+width+'-'+name+'.png',animations:'disabled'});
  };
  const center=loc=>loc.evaluate(el=>el.scrollIntoView({block:'center',behavior:'instant'}));
  const settled=()=>p.evaluate(()=>new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(()=>resolve()))));
  const startSlow=async()=>{
    const gate=slow={...latch(),started:latch(),done:latch()};
    await runBtn.click();
    await Promise.race([gate.started.waiting,p.waitForTimeout(3000).then(()=>{throw Error('SQL missing');})]);
    return async()=>{gate.release();await gate.done.waiting;await settled();};
  };
  try {
    await p.goto(origin+'/explorer');
    if(locale==='ja') await id('explorer-tab-doris').click();
    await editor.fill(draft);
    if(viewer) {
      assert.equal(await runBtn.count(),0);
      await editor.press('Control+Enter');
      await env.selectOption('qa_b');
      await confirm.waitFor();
      assert.equal(await keep.count(),0);
      await id('confirm-dialog-cancel').click();
      assert.equal(await editor.inputValue(),draft);
      assert.equal(calls.length,0);
      console.log(width,'view-only: zero SQL fixtures');
      return;
    }
    await id('doris-sql-limit-select').selectOption('100');
    mode='cut';
    await runBtn.click();
    await result.waitFor();
    assert.deepEqual(calls[0],{env:'qa_a',source:'same',sql:draft,database:'ledger',limit:100});
    await center(result);
    await shot('cut');
    assert.equal(await id('doris-truncation').isVisible(),!before);
    if(!before) assert.match(await id('doris-truncation').innerText(),/100[\s\S]*8192[\s\S]*memo[\s\S]*2/);
    mode='full';
    const release=await startSlow();
    await nav('ops');
    await editor.waitFor({state:'hidden'});
    await release();
    await p.goBack();
    await editor.waitFor();
    assert.equal(await editor.inputValue(),draft);
    await settled();
    if(before) {
      assert.match(await result.innerText(),/QA88_LATE/);
      await center(result);
    } else {
      assert.equal(await result.count(),0);
      await id('doris-interrupted').waitFor();
      assert.match(await id('toggle-sql-history').innerText(),/\(1\)/);
      await center(editor);
    }
    await shot('late');
    await nav('ops');
    await nav('explorer');
    assert.equal(await editor.inputValue(),draft);
    await env.selectOption('qa_b');
    await confirm.waitFor();
    await shot('dialog');
    if(before) assert.equal(await keep.count(),0);
    else if(!(await directKeep())) await keep.check();
    else assert.ok(await keep.isVisible());
    await id('confirm-dialog-cancel').click();
    assert.equal(await env.inputValue(),'qa_a');
    assert.equal(await editor.inputValue(),draft);
    const finish=await startSlow();
    await env.selectOption('qa_b');
    if(before) await confirm.click();
    else await approveKeep();
    await p.waitForFunction(()=>document.querySelector('[data-testid=header-env-switcher]')?.value==='qa_b');
    await editor.waitFor();
    await finish();
    assert.equal(await result.count(),0);
    assert.equal(calls.length,3);
    if(before) {
      assert.notEqual(await editor.inputValue(),draft);
      await shot('discard');
      console.log(width,'baseline: back shows late result, no keep option, discard resets SQL, no range alert');
      return;
    }
    assert.equal(await editor.inputValue(),draft);
    await bind.waitFor();
    assert.match(await id('doris-rebind').innerText(),/qa_a \/ same \/ ledger[\s\S]*qa_b \/ same \/ ledger/);
    assert.match(await id('toggle-sql-history').innerText(),/\(0\)/);
    const dismiss=p.locator('.toast-enter button').first();
    if(await dismiss.isVisible()) await dismiss.click();
    await center(bind);
    await shot('bind');
    assert.equal(await p.evaluate(()=>document.documentElement.scrollWidth),width);
    if(locale==='zh-TW') {
      if(mobile) await p.locator('.catalog-toggle').click();
      const shortcuts=id('doris-table-list').locator('button');
      await shortcuts.first().waitFor();
      assert.deepEqual(await shortcuts.evaluateAll(buttons=>buttons.map(b=>b.disabled)),[true,true,false,true]);
      if(mobile) await p.locator('.catalog-toggle').click();
    }
    assert.ok(await runBtn.isDisabled());
    await editor.press('Control+Enter');
    await settled();
    assert.equal(calls.length,3);
    await bind.click();
    assert.equal(calls.length,3);
    await runBtn.click();
    await result.waitFor();
    assert.deepEqual(calls[3],{env:'qa_b',source:'same',sql:draft,database:'ledger',limit:200});
    assert.match(await result.innerText(),/qa_b_QA88_RESULT/);
    assert.equal(await id('doris-truncation').count(),0);
    assert.equal(await p.evaluate(()=>document.documentElement.scrollWidth),width);
    if(locale!=='zh-TW') {
      console.log(width,locale,'passed',calls.length,'SQL fixtures');
      return;
    }

    // Retain the existing guard for a bound cluster and for a hidden console.
    await cluster.selectOption('other');
    await confirm.waitFor();
    await p.keyboard.press('Escape');
    assert.equal(await cluster.inputValue(),'same');
    await nav('ops');
    await env.selectOption('qa_a');
    await id('confirm-dialog-cancel').click();
    await nav('explorer');
    assert.equal(await editor.inputValue(),draft);
    assert.match(await result.innerText(),/qa_b_QA88_RESULT/);

    // B → A → B while B's old generation is still waiting for SQL.
    const transfer=async code=>{
      await env.selectOption(code);
      await approveKeep();
      await p.waitForFunction(code=>document.querySelector('[data-testid=header-env-switcher]')?.value===code,code);
    };
    const edited=draft+' /* unsaved */';
    await editor.fill(edited);
    const staleB=await startSlow();
    assert.equal(await id('doris-executed-sql-banner').innerText().then(text=>text.includes(draft)),true);
    assert.doesNotMatch(await id('doris-executed-sql-banner').innerText(),/unsaved/);
    inventory='empty';
    await transfer('qa_a');
    await id('explorer-setup').waitFor();
    assert.equal(await id('held-sql').inputValue(),edited);
    assert.equal(await runBtn.count(),0);
    inventory='fail';
    await transfer('qa_b');
    await p.locator('.explorer-warning').waitFor();
    assert.equal(await id('held-sql').inputValue(),edited);
    inventory='ok';
    await p.locator('.explorer-warning button').click();
    await bind.waitFor();
    await staleB();
    assert.equal(await result.count(),0);
    assert.equal(await editor.inputValue(),edited);
    assert.match(await id('toggle-sql-history').innerText(),/\(0\)/);
    await cluster.selectOption('other');
    await cluster.selectOption('same');
    await cluster.selectOption('other');
    await bind.waitFor();
    assert.match(await id('doris-rebind').innerText(),/qa_b \/ same \/ ledger[\s\S]*qa_b \/ other \/ ledger/);
    const db=id('doris-database-select');
    if(mobile) await p.locator('.catalog-toggle').click();
    await db.selectOption('');
    assert.ok(await bind.isDisabled());
    await db.selectOption('books');
    await db.selectOption('ledger');
    await db.selectOption('books');
    assert.equal(await editor.inputValue(),edited);
    assert.ok(await runBtn.isDisabled());
    await editor.press('Control+Enter');
    await settled();
    assert.equal(calls.length,5);
    await bind.click();
    await editor.press('Control+Enter');
    await result.waitFor();
    assert.deepEqual(calls[5],{env:'qa_b',source:'other',sql:edited,database:'books',limit:200});
    assert.match(await result.innerText(),/qa_b_QA88_RESULT/);
    await center(result);
    if(await dismiss.isVisible()) await dismiss.click();
    await shot('rebound');
    assert.doesNotMatch(await p.evaluate(()=>JSON.stringify([localStorage,sessionStorage,history.state,location.href])),
      /qa88_draft|QA88_RESULT|QA88_LATE/);
    await env.selectOption('qa_a');
    if(await directKeep()) assert.ok(await keep.isVisible());
    else assert.equal(await keep.isChecked(),false);
    await confirm.click();
    await editor.waitFor();
    assert.notEqual(await editor.inputValue(),edited);
    assert.equal(await result.count(),0);
    assert.equal(await bind.count(),0);
    assert.equal(await env.inputValue(),'qa_a');
    assert.equal(calls.length,6);
    console.log(width,locale,'passed',calls.length,'SQL fixtures');
  } catch(e) {
    console.log('Diagnostic',p.url(),errors,(await p.locator('body').innerText()).slice(0,480));
    throw e;
  } finally {await ctx.close();}
}

let browser;
try {
  browser=await chromium.launch({channel:'msedge',headless:true,args:['--disable-background-networking',
    '--disable-sync','--disable-component-update','--disable-gpu','--renderer-process-limit=1','--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1']});
  console.log('Edge',browser.version());
  for(const width of [1366,375]) await run(browser,width);
  if(!before) for(const locale of ['zh-CN','en','ja']) await run(browser,375,locale);
  if(!before) await run(browser,375,'zh-TW',true);
  assert.deepEqual(errors,[]);
} finally {await browser?.close();await stop();}
