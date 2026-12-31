// Run from platform-ui. No dev server, production account or external services.
import {createServer} from 'node:http';
import {createRequire} from 'node:module';
import {readFileSync, mkdirSync} from 'node:fs';
import {fileURLToPath} from 'node:url';
import assert from 'node:assert/strict';
import {setTimeout as delay} from 'node:timers/promises';

const {chromium}=createRequire(import.meta.url)(process.env.BDP_PW || 'playwright');
const phase=process.argv[2] || 'after';
assert.ok(['before','after'].includes(phase));
const before=phase==='before';
const dist=new URL(before?'../../target/r127/before/':'../dist/',import.meta.url);
readFileSync(new URL('index.html',dist));
const shots=fileURLToPath(new URL(process.argv.includes('--record')?
  '../../docs/ux-review/r127/':'../../target/r127/replay/',import.meta.url));
mkdirSync(shots,{recursive:true});
const errors=[];
const grants=['menu:jobs','tab:jobs:job','jobs:job:view','jobs:job:sync','button:jobs:job:sync',
  'jobs:job:cancel','button:jobs:job:cancel'];
const job=(status='RUNNING',activeAttemptId=1271)=>({
  id:127,environmentId:1,jobCode:'qa127',jobName:'QA 127',engineType:'FLINK',flinkClusterId:13,
  flinkClusterCode:'QA',flinkJobId:'',datasourceIds:[],sinkIds:[],parallelism:1,jobConfig:{},
  updatedAt:'2026-01-01T00:00:00Z',status,activeAttemptId,attemptStatus:status,
});

let fixture;
function makeFixture(viewer){
  let current=job('RUNNING',1270),cut=false,held;
  const calls=[];
  return {
    calls, select:next=>{current=next;},cut:()=>{cut=true;},
    hold(path,data,status=200){
      assert.ok(!held);
      const gate=held={path,data,status,arrived:Promise.withResolvers(),resume:Promise.withResolvers(),done:Promise.withResolvers()};
      return {
        arrived:()=>Promise.race([gate.arrived.promise,delay(6000,null,{ref:false}).then(()=>assert.fail('Missing '+path))]),
        release:async()=>{gate.resume.resolve();await gate.done.promise;},
      };
    },
    async api(req,res,path){
      function reply(data,status=200){
        res.writeHead(status,{'Content-Type':'application/json','Cache-Control':'no-store'});
        res.end(JSON.stringify(status===200?{success:true,data}:{success:false,message:'RAW_QA127',code:'QA_ERROR'}));
      }
      if(req.method==='GET'){
        if(path==='/auth/me')return reply({id:7,username:'synthetic',displayName:'QA',role:'DATA_DEVELOPER',
          status:'ACTIVE',permissions:viewer?grants.slice(0,3):grants});
        if(path==='/auth/csrf')return reply({});
        if(path==='/environments')return reply([{id:1,envCode:'lab',envName:'Lab',defaultEnv:true,status:'ACTIVE'}]);
        if(path==='/clusters')return reply([{id:13,clusterType:'FLINK',clusterCode:'QA',clusterName:'QA',
          status:'ACTIVE',environmentId:1,healthStatus:'UP',deploymentMode:'SESSION_REST'}]);
        if(path==='/datasources'||path==='/cluster-plugins')return reply([]);
      }
      assert.equal(req.headers['x-bdp-environment'],'lab');
      assert.ok(req.method==='GET'?path==='/jobs':req.method==='POST' && /^\/jobs\/127\/(sync|cancel)$/.test(path));
      calls.push(path);
      if(cut && path==='/jobs'){
        cut=false;
        // Cut a real chunked JSON response after the first item, before the closing array.
        res.writeHead(200,{'Content-Type':'application/json','Cache-Control':'no-store'});
        res.write('{"success":true,"data":['+JSON.stringify(job('CANCELED',9999)));
        await delay(90);
        res.destroy();
        return;
      }
      if(held?.path===path){
        const gate=held;
        held=undefined;
        gate.arrived.resolve();
        await gate.resume.promise;
        reply(gate.data,gate.status);
        gate.done.resolve();
        return;
      }
      assert.equal(path,'/jobs','Unplanned POST');
      reply([current]);
    },
  };
}

const server=createServer(async(req,res)=>{
  try{
    const path=new URL(req.url,'http://127.0.0.1').pathname;
    if(path.startsWith('/api/v1/'))return await fixture.api(req,res,path.slice(7));
    assert.equal(req.method,'GET');
    assert.ok(path==='/jobs'||/^\/assets\/[\w.-]+\.(js|css)$/.test(path),path);
    const asset=path==='/jobs'?'index.html':path.slice(1);
    res.writeHead(200,{'Content-Type':asset.endsWith('js')?'text/javascript':asset.endsWith('css')?'text/css':'text/html',
      'Cache-Control':'no-store'});
    res.end(readFileSync(new URL(asset,dist)));
  }catch(e){errors.push(e.message);res.destroy();}
});
const listen=()=>new Promise((resolve,reject)=>{
  server.once('error',reject);
  server.listen(0,'127.0.0.1',()=>{server.off('error',reject);resolve('http://127.0.0.1:'+server.address().port);});
});
const stop=()=>new Promise(resolve=>{server.close(resolve);server.closeAllConnections();});
const sync='/jobs/127/sync',cancel='/jobs/127/cancel';
async function scenario(browser,origin,width,locale,viewer=false){
  const mobile=width<=375;
  const ctx=await browser.newContext({viewport:{width,height:mobile?812:850},isMobile:mobile,hasTouch:mobile,serviceWorkers:'block'});
  ctx.setDefaultTimeout(9000);
  const f=fixture=makeFixture(viewer);
  await ctx.addInitScript(lang=>{
    if(location.protocol==='http:'){
      localStorage.setItem('bdp.console.locale',lang);
      localStorage.setItem('bdp-theme','light');
    }
  },locale);
  await ctx.route('**/*',route=>{
    if(new URL(route.request().url()).origin===origin)return route.continue();
    errors.push('Off-site request blocked');
    return route.abort();
  });
  const p=await ctx.newPage();
  p.on('pageerror',e=>errors.push(e.message));
  const id=key=>p.getByTestId(key), row=p.locator('#job-ref-127'),identity=id('job-identity'),
    refresh=p.locator('.jobs-tools button[aria-label]').first(),more=id('job-more-btn-127'),
    confirm=id('confirm-dialog-confirm'),stay=id('confirm-dialog-cancel'),modal=id('confirm-dialog-overlay'),
    syncBtn=p.locator('.job-inspect button:has(svg.lucide-refresh-cw)'),notice=id('job-action-status');
  const click=loc=>mobile?loc.tap():loc.click();
  const frame=()=>p.evaluate(()=>new Promise(r=>requestAnimationFrame(()=>requestAnimationFrame(()=>r()))));
  async function deliver(gate,path){
    const received=p.waitForResponse(res=>new URL(res.url()).pathname==='/api/v1'+path);
    await gate.release();
    await (await received).finished();
    await frame();
  }
  const picture=async(name,loc)=>{
    if(loc)await loc.evaluate(el=>el.scrollIntoView({block:'center',behavior:'instant'}));
    await frame();
    if(locale==='zh-TW')await p.screenshot({path:shots+phase+'-'+width+'-'+name+'.png',animations:'disabled'});
    if(!before)assert.ok(await p.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
  };
  const state=s=>id('job-card-127').locator('[data-state="'+s+'"]').waitFor();
  const open=async()=>{await click(more);await click(id('job-stop-menu-item-127'));await modal.waitFor();};
  try{
    await p.goto(origin+'/jobs');
    await click(row);
    await identity.filter({hasText:'#1270'}).waitFor();
    if(viewer){
      assert.equal(await more.count(),0);
      assert.equal(await syncBtn.count(),0);
      assert.deepEqual(f.calls,['/jobs']);
      assert.deepEqual(errors,[]);
      console.log('PASS viewer',width,locale);
      return;
    }
    const wait=id('job-stop-waiting'),read=id('job-read-again'),hint=id('job-stop-unconfirmed');
    const texts={
      'zh-TW':['停止等待','重新查詢狀態','再次請求停止','尚未確認'],
      'zh-CN':['停止等待','重新查询状态','再次请求停止','尚未确认'],
      en:['Stop waiting','Check status again','Request stop again','unconfirmed'],
      ja:['待機を終了','状態を再照会','再度停止を要求','未確認'],
    }[locale];
    await open();
    await p.keyboard.press('Escape');
    await modal.waitFor({state:'hidden'});
    assert.deepEqual(f.calls,['/jobs']);
    await open();
    const stop1=f.hold(cancel,job('CANCEL_REQUESTED',1270));
    await click(confirm);
    await stop1.arrived();
    if(before){
      await p.keyboard.press('Escape');
      assert.ok(await stay.isDisabled() && await confirm.isDisabled());
      await picture('waiting');
    }else{
      await wait.waitFor();
      assert.equal(await modal.count(),0);
      assert.equal(await wait.innerText(),texts[0]);
      assert.ok(await syncBtn.isDisabled());
      assert.equal(await more.count(),0);
      await picture('waiting',notice);
    }
    f.select(job('CANCEL_REQUESTED',1270));
    await stop1.release();
    await state('CANCEL_REQUESTED');
    if(before){
      await p.getByText('已向 Flink 集群發送停止指令').first().waitFor();
      await click(more);
      await id('job-stop-menu-item-127').waitFor();
      await picture('requested',identity);
      await p.keyboard.press('Escape');
    }
    if(!before){
      await hint.waitFor();
      assert.ok((await hint.innerText()).includes(texts[3]));
      await click(more);
      assert.equal(await id('job-stop-menu-item-127').innerText(),texts[2]);
      await picture('requested',identity);
      await click(id('job-stop-menu-item-127'));
      await modal.waitFor();
      assert.match(await modal.innerText(),/#1270/);
      assert.equal(await confirm.innerText(),texts[2]);
      await click(stay);
      assert.equal(f.calls.filter(c=>c===cancel).length,1);
      await open();
      const delayed=f.hold(cancel,job('CANCELED',1270));
      await click(confirm);
      await delayed.arrived();
      const n=f.calls.length;
      await click(wait);
      assert.equal(await read.innerText(),texts[1]);
      assert.ok((await notice.innerText()).includes(texts[3]));
      assert.equal(await more.count(),0);
      await picture('detached',notice);
      await deliver(delayed,cancel);
      assert.equal(f.calls.length,n);
      await state('CANCEL_REQUESTED');
      assert.ok(await read.isVisible());
      f.select(job('CANCELED',1270));
      await click(read);
      await state('CANCELED');
      assert.deepEqual(f.calls.slice(n),['/jobs']);
      assert.equal(await more.count(),0);
    }
    f.select(job());
    await click(refresh);
    await state('RUNNING');
    await open();
    const lost=f.hold(cancel,null,503);
    await click(confirm);
    await lost.arrived();
    await lost.release();
    if(before){
      await p.getByText('RAW_QA127').first().waitFor();
      assert.ok(await confirm.isEnabled());
      await picture('failed');
      await click(stay);
    }else{
      await read.waitFor();
      assert.equal(await modal.count(),0);
      assert.doesNotMatch(await p.locator('body').innerText(),/RAW_QA127/);
      assert.equal(await more.count(),0);
      await picture('failed',notice);
      const n=f.calls.length;
      await click(read);
      await state('RUNNING');
      assert.deepEqual(f.calls.slice(n),['/jobs']);
      const badSync=f.hold(sync,null,503);
      await click(syncBtn);
      await badSync.arrived();
      await badSync.release();
      await read.waitFor();
      assert.doesNotMatch(await p.locator('body').innerText(),/RAW_QA127/);
      await click(read);
      await state('RUNNING');
      const mismatch=f.hold(sync,job('FAILED',9999));
      await click(syncBtn);
      await mismatch.arrived();
      await mismatch.release();
      await read.waitFor();
      assert.doesNotMatch(await identity.innerText(),/#9999/);
      await click(read);
      await state('RUNNING');
    }
    const slow=f.hold(sync,job());
    await click(syncBtn);
    await slow.arrived();
    f.select(job('FINISHED',1272));
    await click(refresh);
    await identity.filter({hasText:'#1272'}).waitFor();
    const count=f.calls.length;
    await deliver(slow,sync);
    if(before){
      await p.getByText(/狀態已同步.*運行中/).first().waitFor();
      await state('FINISHED');
      await picture('late',identity);
      assert.equal(f.calls.length,count+1);
    }else{
      await frame();
      await picture('late',identity);
      assert.equal(f.calls.length,count);
      assert.equal(await notice.count(),0);
      assert.match(await identity.innerText(),/#1272/);
      assert.doesNotMatch(await p.locator('body').innerText(),/狀態已同步.*運行中/);
      assert.equal(await more.count(),0);
    }
    f.cut();
    await click(refresh);
    const retry=p.locator('.jobs-workspace [role=alert] button').last();
    await retry.waitFor();
    assert.equal(await row.count(),0);
    await picture('cut',retry);
    await click(retry);
    await state('FINISHED');
    assert.equal(await identity.count(),0);
    if(!before){
      const old=f.hold('/jobs',[job('RUNNING',1271)]);
      await click(refresh);
      await old.arrived();
      await id('job-list-reading').waitFor();
      f.select(job('RUNNING',1273));
      await click(refresh);
      await state('RUNNING');
      await click(row);
      await identity.filter({hasText:'#1273'}).waitFor();
      await deliver(old,'/jobs');
      assert.match(await identity.innerText(),/#1273/);
      await picture('recovered',identity);
      const fresh=f.hold(sync,job('ONLINE',1273));
      await click(syncBtn);
      await fresh.arrived();
      f.select(job('ONLINE',1273));
      await fresh.release();
      await state('ONLINE');
      // The attempt can finish on its own between reading the list and requesting cancellation.
      await open();
      const noop=f.hold(cancel,job('FINISHED',1273));
      await click(confirm);
      await noop.arrived();
      f.select(job('FINISHED',1273));
      await noop.release();
      await state('FINISHED');
      assert.equal(await more.count(),0);
      assert.doesNotMatch(await p.locator('body').innerText(),/已向 Flink 集群發送停止指令/);
      assert.deepEqual(f.calls.filter(c=>c!=='/jobs'),[cancel,cancel,cancel,sync,sync,sync,sync,cancel]);
      assert.equal(f.calls.filter(c=>c==='/jobs').length,14);
    }
    assert.deepEqual(errors,[]);
    console.log(width,locale,viewer?'viewer':phase,f.calls.join(' '));
  }catch(e){console.log(errors,f.calls,(await p.locator('body').innerText()).slice(-780));throw e;}
  finally{await ctx.close();}
}

console.log('Start',await listen());
await stop();
const origin=await listen();
console.log('Restart',origin);
let browser;
try{
  browser=await chromium.launch({channel:'msedge',headless:true,args:['--disable-background-networking',
    '--disable-sync','--disable-component-update','--disable-gpu','--renderer-process-limit=1',
    '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1']});
  console.log('Edge',browser.version());
  for(const width of [1366,375])for(const lang of before?['zh-TW']:['zh-TW','zh-CN','en','ja'])
    await scenario(browser,origin,width,lang);
  if(!before)await scenario(browser,origin,375,'zh-TW',true);
  assert.deepEqual(errors,[]);
}finally{await browser?.close();await stop();console.log('Closed',origin);}
