import assert from 'node:assert/strict';
import {selectionSite} from './selection-site.mjs';
const {setup,before,task,dest,screenshot,writes,errors,browser,stop,port,server,actor,permissions}=
 await selectionSite('r98',{preferredPort:18181,touch:true,timezoneId:'UTC'});
const now=Date.parse('2026-12-31T14:00Z');
const states=['RETRY_WAIT','WAITING_DEPENDENCY','LOST','QUEUED','CANCEL_REQUESTED','FAILED','SUCCESS'];
const rows=states.map((state,i)=>{
 const attemptNo=[2,0,1,0,1,4,1][i];
 return {id:301+i,taskId:8,state,versionNo:1,slot:'CRON',attemptNo,bizTime:now-(i+1)*3600000,
  createdAt:now-120000,updatedAt:now-60000,reason:i===0?'PROCESS_FAILED':null,
  attemptStartedAt:attemptNo?now-80000:null,attemptFinishedAt:attemptNo&&i!==4?now-60000:null};
});
async function check(locale,width,restricted=false){
 const c=await setup(locale,width),p=await c.newPage(),hit=el=>width===375?el.tap():el.click();
 await p.clock.setFixedTime(now);
 const shot=id=>screenshot(p,[before?'before':'after',locale,width,id].join('-'));
 const grants=[...permissions.filter(x=>!x.includes('lineage')&&!x.includes(':log')&&(!restricted||!x.includes('task:view'))),
  ...restricted?[]:['tab:scheduler:backfill','scheduler:instance:rerun','button:scheduler:instance:rerun','scheduler:backfill:create','button:scheduler:backfill:create']];
 let signal='stale',reads=0;
 await p.route('**/api/v1/**',r=>{
   const req=r.request(),path=new URL(req.url()).pathname;
   if(req.method()!=='GET')return r.fallback();
   const send=data=>r.fulfill({json:{success:true,data}});
   if(path.endsWith('/auth/me'))return send({...actor,permissions:grants});
   if(path.endsWith('/offline-tasks'))return send([{...task,state:'ACTIVE',publishedNo:1,draft:{...task.draft,maxRetries:7}}]);
   if(path.endsWith('/instances'))return send(rows);
   if(path.endsWith('/workers')){
     reads++;
     if(signal==='error')return r.fulfill({status:503,json:{success:false,code:'NO_DATA'}});
     return send(signal==='empty'?[]:[{workerId:'node-local',heartbeat:now-(signal==='recent'?1000:61000),capacity:2}]);
   }
   if(path.endsWith('/versions'))return send([{versionNo:1,snapshot:{...task.draft,idempotent:true,maxRetries:3,zone:'UTC'}}]);
   return r.fallback();
 });
 const dlg=p.getByRole('dialog'),view=p.locator('.ops-views'),list=p.locator('.bd-runs');
 const diag=p.getByTestId('recovery'),beat=p.getByTestId('check-workers');
 const open=async id=>{await hit(list.getByRole('button',{name:'#'+id,exact:true}));await dlg.waitFor()};
 const close=async()=>{await p.keyboard.press('Escape');await dlg.waitFor({state:'hidden'})};
 try{
   await p.goto(dest);const header=p.locator('[data-testid=offline-page] > header');
   await hit(header.locator('button[aria-pressed]').last());
   await hit(header.getByRole('checkbox'));
   await p.locator('.worker-activity [data-signal="stale"]').first().waitFor();
   if(!restricted)await shot('overview');
   if(!before&&!restricted){
     await hit(p.getByTestId('retry-drill'));await list.waitFor();
     assert.equal(await list.locator('tbody tr').count(),1);
   }else await hit(view.locator('button').nth(restricted?1:2));
   await open(301);
   if(!restricted)await hit(p.getByTestId('load-schedule'));
   if(!restricted)await dlg.getByText(/UTC.*UTC|UTC$/).first().waitFor();
   if(!before&&!restricted)await diag.getByText(/1\s*\/\s*3/).waitFor();
   await shot(restricted?'readonly':'retry');
   if(before){
     console.log('baseline',width,(await dlg.innerText()).slice(-270));await close();
     await open(303);await shot('lost');return;
   }
   assert.equal(await diag.getAttribute('data-state'),'RETRY_WAIT');
   if(restricted){
     assert.equal(await dlg.getByTestId('load-schedule').count(),0);
     assert.equal(await dlg.getByTestId('manual-replay').count(),0);
     assert.doesNotMatch(await diag.innerText(),/1\s*\/\s*(3|7)/);return;
   }
   assert.equal(await dlg.getByTestId('manual-replay').count(),0);
   assert.equal(await dlg.getByTestId('detail-backfill').count(),0);
   await hit(beat);await dlg.locator('[data-signal="stale"]').first().waitFor();
   await dlg.locator('.worker-grid bdi').scrollIntoViewIfNeeded();
   assert.equal(await dlg.locator('.worker-grid bdi').innerText(),'node-local');
   await shot('stale');
   for(signal of ['error','empty','recent']){
     const prev=reads;
     await hit(p.getByTestId('refresh-reports'));
     await p.locator('[data-testid=recovery][data-report="'+signal+'"]').waitFor();
     if(locale==='zh-TW')await shot(signal);
     assert.equal(reads,prev+1);assert.match(await dlg.innerText(),/RETRY_WAIT/);
   }
   await close();await hit(view.locator('button').first());await hit(view.locator('button').nth(2));
   for(const id of [302,303,304,305,306,307]){
     await open(id);
     if(id===307)assert.equal(await diag.count(),0);
     else assert.equal(await diag.getAttribute('data-state'),states[id-301]);
     if([302,304,305].includes(id))assert.equal(await dlg.getByTestId('manual-replay').count(),0);
     if(id===303){await shot('lost');assert.equal(await dlg.getByTestId('manual-replay').count(),1)}
     if(id===306){assert.equal(await dlg.getByTestId('detail-backfill').count(),1);await hit(p.getByTestId('load-schedule'));await diag.getByText(/3\s*\/\s*3/).waitFor();await shot('failed')}
     await close();
   }
   console.log(locale,width,reads);
 }catch(e){console.log((await p.locator('body').innerText()).slice(-480));await shot('inspect');throw e}
 finally{await c.close()}
}
try{
 for(const locale of before?['zh-TW']:['zh-TW','zh-CN','en','ja'])for(const width of [375,1366])await check(locale,width);
 if(!before)await check('zh-TW',375,true);
 assert.deepEqual(writes,[]);assert.deepEqual(errors,[]);
}finally{await browser.close();await stop();console.log({port,closed:!server.listening,writes,errors})}
