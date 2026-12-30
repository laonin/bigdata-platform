// Node + local Edge. Read dist directly. No application server or API proxy.
import assert from 'node:assert/strict';
import {selectionSite} from './selection-site.mjs';
const baseline=process.argv.includes('before')||process.argv.includes('--before');
const {setup,task,queryTask,actor,permissions,dest,screenshot,writes,errors,browser,stop,port,server}=
  await selectionSite('r117',{preferredPort:18181,touch:true,timezoneId:'UTC'});
const time=Date.UTC(2026,11,31,12);
const rows=Array.from({length:1127},(_,i)=>({
  id:4000-2*i,taskId:i===500?9:i===1000?10:8,versionNo:2,slot:'CRON',batchId:null,
  state:i===500?'FAILED':'SUCCESS',attemptNo:1,bizTime:time-i*1000,createdAt:time-i*1000,updatedAt:time,
  reason:i===500?'QA_FAILED':null
}));
const tasks=[task,{...queryTask,code:'east_unit_501',draft:{...queryTask.draft,name:'East totals'}},
  {...task,id:10,code:'west_unit_1001',draft:{...task.draft,name:'West totals'}}];
async function run(locale,width,kind){
  const c=await setup(locale,width),p=await c.newPage(),mobile=width===375;
  const hit=el=>mobile?el.tap():el.press('Enter'),id=name=>p.getByTestId(name);
  const shot=name=>screenshot(p,[baseline?'before':'after',locale,width,kind,name].join('-'));
  const header=p.locator('[data-testid=offline-page] > header'),views=p.locator('.ops-views button');
  const list=p.locator('.bd-runs'),search=p.locator('[data-testid=offline-page] input[type=search]:visible');
  const row=n=>list.getByRole('button',{name:'#'+n,exact:true}),dlg=p.getByRole('dialog');
  const refresh=header.locator('button:has(.lucide-refresh-cw)');
  const requests=[],bad=[];
  let dataset=kind==='boundary'?rows.slice(0,500):rows,fail=false,hold,overlap=false;
  const delay=()=>{hold={started:Promise.withResolvers(),resume:Promise.withResolvers()}};
  const release=()=>{hold.resume.resolve();hold=undefined};
  await p.route('**/api/v1/**',async r=>{
    const req=r.request(),url=new URL(req.url()),path=url.pathname.slice(7);
    if(req.method()!=='GET'||url.origin!==new URL(dest).origin){bad.push(req.method());return r.abort()}
    const send=data=>r.fulfill({json:{success:true,data}});
    if(path==='/auth/me')return send({...actor,permissions:permissions.filter(v=>!v.includes('lineage')&&!v.includes(':log'))});
    if(path==='/offline-tasks')return send(tasks);
    if(path==='/offline-tasks/instances'){
      const before=Number(url.searchParams.get('before'))||0;
      requests.push(before);
      const chunk=dataset.filter(v=>!before||v.id<before).slice(0,500);
      const reject=fail;
      if(hold && !hold.inUse){const pending=hold;pending.inUse=true;pending.started.resolve();await pending.resume.promise}
      if(reject)return r.fulfill({status:503,json:{success:false,message:'hidden-fixture-detail'}});
      if(before && overlap && chunk.length)chunk.splice(1,0,chunk[0],rows.find(v=>v.id===before));
      return send(chunk);
    }
    return r.fallback();
  });
  const count=()=>list.locator('tbody tr').count();
  const open=async n=>{
    await hit(row(n));await dlg.waitFor();
    assert.ok((await dlg.locator('h3.bd-caption').innerText()).startsWith('#'+n+' '));
  };
  const close=async()=>{await p.keyboard.press('Escape');await dlg.waitFor({state:'hidden'})};
  const ready=()=>p.waitForFunction(()=>document.querySelector('[data-testid=offline-page] header button:has(.lucide-refresh-cw)')?.disabled===false);
  try{
    if(kind==='initial'){delay();fail=true}
    await p.goto(dest);await hit(header.locator('button[aria-pressed]').last());
    if(kind!=='initial')await ready();
    await header.getByRole('checkbox').uncheck();await hit(views.nth(2));await list.waitFor();
    const oldNext=p.getByRole('button',{name:'下一步',exact:true});
    if(baseline){
      assert.equal(await count(),500);
      if(kind==='boundary'){
        await search.fill('not_found');await shot('unknown');await hit(oldNext);
        await oldNext.waitFor({state:'hidden'});await shot('end');
        assert.deepEqual(requests,[0,3002]);assert.equal(await count(),0);
      }else{
        await search.fill('east_unit_501');await shot('not-loaded');await hit(oldNext);
        await p.waitForFunction(()=>document.body.innerText.includes('0 / 1000'));
        await shot('code');await search.fill('#3000');assert.equal(await count(),0);
        await search.fill('East totals');await open(3000);await close();
        dataset=rows.map(v=>v.id===3000?{...v,state:'SUCCESS',reason:null}:v);
        await hit(refresh);await ready();await open(3000);
        assert.match(await dlg.locator('h3.bd-caption').innerText(),/FAILED/);
        await shot('stale');await close();
        fail=true;await hit(oldNext);await p.getByRole('alert').first().waitFor();await shot('error');
        fail=false;await hit(refresh);await ready();
        assert.deepEqual(requests,[0,3002,0,2002,0]);
        assert.equal(await count(),1);
      }
    }else{
      const next=id('runs-next'),prev=id('runs-prev'),range=id('runs-range');
      const idle=async()=>{await p.waitForFunction(()=>document.querySelector('.bd-runs')?.getAttribute('aria-busy')==='false')};
      const page=async n=>{await p.waitForFunction(n=>document.querySelector('[data-testid=instance-pages]')?.dataset.page===String(n),n);await idle()};
      const refreshPage=async()=>{await hit(refresh);await ready();await idle()};
      const step=async (control,n)=>{await hit(control);await page(n)};
      const snap=async name=>{await search.scrollIntoViewIfNeeded();await shot(name)};
      const ids=async()=>list.locator('tbody tr td:first-child button').allTextContents();
      if(kind==='initial'){
        await hold.started.promise;
        assert.equal(await list.getAttribute('aria-busy'),'true');
        assert.equal(await list.locator('.ops-empty').count(),0);await shot('loading');
        release();await id('offline-action-error').waitFor();await ready();
        assert.equal(await list.locator('.ops-empty').count(),0);await shot('error');
        fail=false;dataset=[];await hit(id('offline-action-error').locator('button').first());
        await ready();await list.locator('.ops-empty').waitFor();await shot('empty');
        assert.deepEqual(requests,[0,0]);
      }
      await page(1);
      if(kind==='boundary'){
        await search.fill('not_found');await snap('unknown');
        assert.ok(await next.isEnabled());const old=await list.innerText();
        delay();await hit(next);await hold.started.promise;
        assert.equal(await list.locator('.ops-empty').count(),0);await shot('pending');
        release();await idle();await shot('end');
        assert.notEqual(await list.innerText(),old);assert.equal(await count(),0);
        assert.deepEqual(requests,[0,3002]);assert.equal(await next.isEnabled(),false);
        await hit(id('runs-clear'));assert.equal(await count(),500);
        assert.ok(await search.evaluate(e=>e===document.activeElement));
        assert.equal((await ids()).at(-1),'#3002');
      }else if(kind==='history'){
        await search.fill('east_unit_501');await snap('not-loaded');
        await step(next,2);await row(3000).waitFor();assert.equal(await count(),1);
        await snap('code');
        await search.fill('#3000');assert.equal(await count(),1);await open(3000);
        assert.match(await dlg.innerText(),/east_unit_501/);await shot('details');await close();
        await p.waitForFunction(()=>document.activeElement?.innerText==='#3000');
        dataset=rows.map(v=>v.id===3000?{...v,state:'SUCCESS',reason:null}:v);
        await refreshPage();await row(3000).filter({hasText:'3000'}).waitFor();
        await open(3000);assert.match(await dlg.locator('h3.bd-caption').innerText(),/SUCCESS/);
        await shot('refreshed');await close();
        await search.fill('west_unit_1001');fail=true;await hit(next);await id('runs-retry').waitFor();
        assert.doesNotMatch(await p.locator('body').innerText(),/hidden-fixture-detail/);
        assert.equal(await list.locator('.ops-empty').count(),0);await snap('error');
        fail=false;await step(id('runs-retry'),3);await row(2000).waitFor();
        assert.deepEqual(requests.filter(Boolean),[3002,3002,2002,2002]);
        assert.match(await range.innerText(),/1 \/ 127/);await snap('west');
        await open(2000);assert.match(await dlg.innerText(),/west_unit_1001/);await close();
        await step(prev,2);assert.equal(await search.inputValue(),'west_unit_1001');
        await id('runs-hit').waitFor();await step(id('runs-hit'),3);await row(2000).waitFor();
        await search.fill('East totals');await step(prev,2);await row(3000).waitFor();
        await step(prev,1);assert.equal(await search.inputValue(),'East totals');
        assert.equal(await count(),0);await step(id('runs-hit'),2);await row(3000).waitFor();
      }else if(kind==='race'){
        const first=await ids();
        delay();await hit(next);await hold.started.promise;await search.fill('East totals');
        await idle();assert.equal(await count(),0);
        overlap=true;await step(next,2);await row(3000).waitFor();
        await hit(id('runs-clear'));const second=await ids();
        assert.equal(second.length,500);assert.equal(new Set([...first,...second]).size,1000);
        overlap=false;await step(next,3);const third=await ids();
        assert.deepEqual([...first,...second,...third],rows.map(r=>'#'+r.id));
        const late=p.waitForResponse(r=>r.url().endsWith('instances?before=3002'));
        release();await (await late).finished();
        await p.evaluate(()=>new Promise(done=>requestAnimationFrame(()=>requestAnimationFrame(done))));
        await page(3);assert.deepEqual(await ids(),third);await snap('last');
        await step(prev,2);assert.deepEqual(await ids(),second);
        fail=true;delay();await hit(next);await hold.started.promise;
        await step(prev,1);
        const lateError=p.waitForResponse(r=>r.url().endsWith('instances?before=2002'));
        release();await (await lateError).finished();await page(1);
        assert.equal(await id('runs-retry').count(),0);assert.deepEqual(await ids(),first);
        fail=false;dataset=[{...rows[0],id:4010},...rows];
        await refreshPage();await step(next,2);
        assert.equal((await ids())[0],'#3002');assert.equal(requests.at(-1),3004);
      }
    }
    assert.deepEqual(bad,[]);
    assert.ok(await p.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1));
    console.log(locale,width,kind,requests.join(','));
  }catch(e){console.log(locale,width,kind,requests,(await p.locator('body').innerText()).slice(0,480));await shot('inspect');throw e}
  finally{if(hold)release();await c.close()}
}
try{
  for(const locale of baseline||process.argv.includes('--quick')?['zh-TW']:['zh-TW','zh-CN','en','ja'])
    for(const width of [375,1366])
      for(const kind of baseline?['history','boundary']:['history','boundary','race','initial'])await run(locale,width,kind);
  assert.deepEqual(writes,[]);assert.deepEqual(errors,[]);
}finally{await browser.close();await stop();console.log({port,closed:!server.listening,writes,errors})}
