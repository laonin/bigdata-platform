import assert from 'node:assert/strict';
import {selectionSite} from './selection-site.mjs';
const boundary=process.argv.includes('--boundary');
const {setup,before,actor,permissions,task,queryTask,dest,screenshot,writes,errors,browser,stop,port,server}=await selectionSite(boundary?'r89':'r87');
async function check(locale,width){
 const ctx=await setup(locale,width),p=await ctx.newPage(),shot=id=>screenshot(p,(before?'before':'after')+'-'+locale+'-'+width+'-'+id);
 const grants=[...permissions,'tab:scheduler:backfill',...['scheduler:instance:cascade','scheduler:backfill:create','scheduler:backfill:cancel'].flatMap(x=>[x,'button:'+x])];
 const batch={id:95,state:'ACTIVE',createdAt:Date.UTC(2026,11,30),total:3,success:1,failed:0,waiting:2,retryable:0};
 const requests=[];
 await p.route('**/api/v1/**',r=>{
  const req=r.request(),path=new URL(req.url()).pathname;
  const send=data=>r.fulfill({json:{success:true,data}});
  if(path.endsWith('/auth/me'))return send({...actor,permissions:grants});
  if(path.endsWith('/offline-tasks'))return send([task,queryTask].map(x=>({...x,publishedNo:1,state:'ACTIVE'})));
  if(path.endsWith('/batches'))return req.method()==='GET'?send([batch]):r.fallback();
  if(path.endsWith('/downstream'))return send([8,9]);
  if(path.endsWith('/batches/preview')){
   const plan=req.postDataJSON();requests.push(plan);
   if(!before&&requests.length===1)return r.fulfill({status:409,json:{success:false,code:'BATCH_OVERLAP',message:'conflict',details:{batchId:95,taskId:9,bizTime:Date.parse(plan.from+'T00:00:00+08:00')}}});
   if(boundary&&requests.length===2)return r.fulfill({status:409,json:{success:false,code:'BATCH_OVERLAP_UNVERIFIED',message:'unverified'}});
   return send({taskIds:[8,9],count:2,versions:{8:1,9:1},fingerprint:'synthetic'});
  }
  return r.fallback();
 });
 const dialog=p.getByRole('dialog'),next=()=>dialog.locator('button.primary').last().click();
 try{
  await p.goto(dest);await p.locator('[data-testid=offline-page] > header button[aria-pressed]').last().click();
  await p.locator('.ops-views button').nth(3).click();
  await p.locator('.bd-batches tbody button.danger').last().click();
  await dialog.waitFor();await shot('cancel');
  if(!before){
    await dialog.getByTestId('cancel-scope').waitFor();
    assert.match(await dialog.getByTestId('cancel-scope').innerText(),/(未完成|未完了|Unfinished) 2/);
    assert.ok(await dialog.locator('button:focus').evaluate(el=>!el.matches('.danger')&&/保留|Keep batch|維持/.test(el.textContent)));
  }
  await p.keyboard.press('Escape');await dialog.waitFor({state:'hidden'});
  await p.locator('[data-testid=offline-page] .bd-btn.primary.ml-auto').first().click();
  await dialog.locator('select').first().selectOption('8');
  await dialog.locator('fieldset input[type=checkbox]').first().check();
  await dialog.getByText(/Doris/).last().waitFor();
  await next();await next();await next();
  if(!before){
    const error=dialog.getByRole('alert');await error.waitFor();assert.match(await error.innerText(),/#95/);assert.match(await error.innerText(),/#9\b/);
    await shot('conflict');await next();
    if(boundary){
      await error.waitFor();
      assert.match(await error.innerText(),/未能核對|未能核对|Could not verify|確認できません/);
      assert.doesNotMatch(await error.innerText(),/#95/);
      await shot('limit');await next();
    }
  }
  await dialog.locator('h3').waitFor();
  if(!before){
    assert.match(await dialog.innerText(),/(起點|起点|Start) · #8/);
    assert.match(await dialog.innerText(),/(下游|下流|Downstream) · #9/);
    assert.equal(await p.evaluate(()=>document.documentElement.scrollWidth>innerWidth),false);
  }
  await shot('impact');await next();
  await dialog.locator('fieldset input[type=checkbox]').last().waitFor();
  assert.ok(await dialog.locator('button.primary').last().isDisabled());await p.keyboard.press('Escape');
  assert.equal(requests.length,before?1:boundary?3:2);assert.ok(requests.every(x=>x.cascade&&x.taskId===8));
  console.log(locale,width,requests.length);
 }catch(e){console.log((await p.locator('body').innerText()).slice(-430));await shot('inspect');throw e}
 finally{await ctx.close()}
}
try{for(const locale of before?['zh-TW']:['zh-TW','zh-CN','ja','en'])for(const width of [375,1366])await check(locale,width);
assert.deepEqual(writes,[]);assert.deepEqual(errors,[])}
finally{await browser.close();await stop();console.log({port,closed:!server.listening,writes,errors})}
