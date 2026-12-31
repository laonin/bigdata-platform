// Synthetic control plane and persisted logs only, no calls to a Worker.
import assert from 'node:assert/strict';
import {selectionSite} from './selection-site.mjs';

const site=await selectionSite('qa220-reconcile',{touch:true});
const {setup,before,queryTask,dest,screenshot,actor,permissions}=site;
const now=Date.parse('2026-12-30T16:10:00Z');
const runs=['LOST','SUCCESS'].map((state,i)=>({
  id:401+i,taskId:9,versionNo:1,attemptNo:2,slot:'CRON',state,reason:i?'affectedRows=1':'WORKER_UNAVAILABLE',
  bizTime:now-i*3600000,createdAt:now+100,updatedAt:now+61100,attemptStartedAt:now+200,attemptFinishedAt:now+61100
}));
async function check(locale,width,denied=false){
  const ctx=await setup(locale,width),p=await ctx.newPage(),test=id=>p.getByTestId(id);
  const shot=name=>screenshot(p,[before?'before':'after',locale,width,name].join('-'));
  const hit=el=>width===375?el.tap():el.press('Enter');
  const header=p.locator('[data-testid=offline-page] > header'),dialog=p.getByRole('dialog');
  const row=id=>p.locator('.bd-runs tbody tr').filter({hasText:'#'+id});
  const open=async id=>{await hit(row(id).getByRole('button',{name:'#'+id,exact:true}));await dialog.waitFor()};
  const esc=async()=>{await p.keyboard.press('Escape');await dialog.waitFor({state:'hidden'})};
  const button=test('check-lost'),status=test('lost-report');
  const lines=['Starting','Reading','Writing','Connection interrupted'].map((message,i)=>({seq:i+1,message}));
  const calls=[];
  let logReads=0;
  await p.route('**/api/v1/**',r=>{
    const req=r.request(),url=new URL(req.url()),path=url.pathname;
    const send=data=>r.fulfill({json:{success:true,data}});
    if(req.method()==='GET'){
      if(path.endsWith('/auth/me')&&denied)return send({...actor,permissions:permissions.filter(x=>!x.endsWith(':log'))});
      if(path.endsWith('/offline-tasks'))return send([{...queryTask,publishedNo:1,state:'ACTIVE',draft:{...queryTask.draft,script:'SELECT 1',edges:[]}}]);
      if(path.endsWith('/instances'))return send(runs);
      if(path.endsWith('/logs')){
        logReads++;
        return send((url.searchParams.get('attempt')==='1'?[{seq:1,message:'Prior attempt'}]:lines)
          .filter(l=>l.seq>Number(url.searchParams.get('after'))));
      }
    }
    if(req.method()==='POST' && path==='/api/v1/offline-tasks/instances/401/reconcile'){
      calls.push([url.search,req.postData()]);
      if(calls.length===1)return r.fulfill({status:503,json:{success:false,code:'WORKER_UNAVAILABLE',message:'SENSITIVE_RAW'}});
      if(calls.length===2)lines.push({seq:5,message:'statement 1 affected 1'});
      return send({status:'SUCCESS',checkedAt:now,added:calls.length===2?1:0,hasMore:false});
    }
    return r.fallback();
  });
  try{
    await p.goto(dest);
    await header.getByRole('checkbox').uncheck();
    await hit(header.locator('button[aria-pressed]').last());await hit(p.locator('.ops-views button').nth(2));
    await row(401).waitFor();await open(401);await test('recovery').waitFor();
    if(denied){assert.equal(await button.count(),0);assert.equal(logReads,0);console.log(width,'no log grant');return;}
    const logs=dialog.locator('pre').filter({hasText:'Connection interrupted'});
    await logs.waitFor();await logs.scrollIntoViewIfNeeded();
    assert.equal((await logs.innerText()).split('\n').length,4);
    assert.equal(calls.length,0);
    if(before){
      assert.equal(await button.count(),0);
      await shot('disconnected');console.log(locale,width,'4/5 lines, no recovery');return;
    }
    const attempts=dialog.getByRole('combobox');
    const verifyLine=()=>dialog.locator('pre').filter({hasText:'statement 1 affected 1'}).waitFor();
    await button.waitFor();
    await attempts.selectOption('1');
    await dialog.locator('pre').filter({hasText:'Prior attempt'}).waitFor();
    assert.equal(await button.count(),0);
    await attempts.selectOption('0');await logs.waitFor();
    assert.equal(calls.length,0);
    await hit(button);await status.waitFor();
    assert.equal(await status.getAttribute('role'),'alert');
    assert.doesNotMatch(await status.innerText(),/SENSITIVE_RAW/);
    assert.equal((await logs.innerText()).split('\n').length,4);
    await shot('retry');
    await hit(button);await verifyLine();
    assert.match(await status.innerText(),/SUCCESS/);
    assert.match(await test('lost-check').innerText(),/LOST/);
    assert.match(await status.innerText(),/ 1 *$/);
    assert.equal((await logs.innerText()).split('\n').length,5);
    assert.equal(calls.length,2);
    assert.ok(await dialog.evaluate(d=>d.scrollWidth<=d.clientWidth+1));
    await logs.scrollIntoViewIfNeeded();await shot('recovered');
    await hit(button);await status.filter({hasText:/\s0\s*$/}).waitFor();
    assert.equal((await logs.innerText()).split('\n').length,5);
    assert.deepEqual(calls,Array(3).fill(['?attempt=2',null]));
    await attempts.selectOption('1');assert.equal(await status.count(),0);
    await esc();await open(402);await test('run-clock').waitFor();
    assert.equal(await button.count(),0);
    await esc();await open(401);await verifyLine();
    assert.equal(await status.count(),0);assert.equal(calls.length,3);
    console.log(locale,width,'3 explicit checks, recovered 4→5, LOST preserved');
  }catch(error){await shot('failure');throw error;}
  finally{await ctx.close();}
}
try {
  console.log('port',site.port);
  for(const locale of before?['zh-TW']:['zh-TW','zh-CN','en','ja'])for(const width of [375,1366])await check(locale,width);
  if(!before)for(const width of [375,1366])await check('zh-TW',width,true);
  assert.deepEqual(site.errors,[]);assert.deepEqual(site.writes,[]);
}finally{await site.browser.close();await site.stop();console.log('closed',!site.server.listening)}
