// Edge against a restarted static build. Every response is synthetic, no API proxy.
import assert from 'node:assert/strict';
import {selectionSite} from './selection-site.mjs';
const {setup,before,task,dest,screenshot,writes,errors,browser,stop,port,server,actor,permissions}=
  await selectionSite('r94',{preferredPort:18181,touch:true,timezoneId:'UTC'});
const run=(id,versionNo,biz,from,to)=>({id,versionNo,taskId:8,state:'FAILED',attemptNo:2,slot:'CRON',
  bizTime:Date.parse(biz),createdAt:Date.parse(from)-60000,updatedAt:Date.parse(to)+5000,reason:'SQL_EXECUTION_FAILED',
  firstDispatchAt:Date.parse(from)-30000,attemptStartedAt:Date.parse(from),attemptFinishedAt:Date.parse(to)});
const rows=[
 run(109,1,'2026-11-01T05:30Z','2026-11-01T06:30Z','2026-11-01T06:34Z'),
 run(108,1,'2026-11-01T06:30Z','2026-11-01T06:32Z','2026-11-01T06:34Z'),
 run(107,1,'2026-03-08T06:59Z','2026-03-08T07:00Z','2026-03-08T07:04Z'),
 run(106,2,'2026-12-31T16:15Z','2026-12-31T23:59Z','2027-01-01T00:01Z'),
 {...run(105,0,'2026-11-01T05:00Z','2026-11-01T06:00Z','2026-11-01T06:34Z'),
   state:'QUEUED',attemptNo:0,firstDispatchAt:null,attemptStartedAt:null,attemptFinishedAt:null,slot:'T105',reason:null}
];
async function inspect(locale,width,viewer=false){
 const c=await setup(locale,width),p=await c.newPage(),hit=el=>width===375?el.tap():el.click();
 const shot=name=>screenshot(p,[before?'before':'after',locale,width,name].join('-'));
 let reads=0;
 await p.route('**/api/v1/**',route=>{
   const r=route.request(),path=new URL(r.url()).pathname;
   if(r.method()!=='GET')return route.fallback();
   const send=data=>route.fulfill({json:{success:true,data}});
   if(path.endsWith('/auth/me'))return send({...actor,permissions:permissions.filter(x=>!x.includes('lineage')&&!x.includes(':log')&&(!viewer||!x.includes('task:view')))});
   if(path.endsWith('/offline-tasks'))return send([{...task,state:'ACTIVE',publishedNo:3,draft:{...task.draft,zone:'Asia/Tokyo'}}]);
   if(path.endsWith('/instances'))return send(rows);
   if(path.endsWith('/8/versions')){
     reads++;
     return send(['America/New_York','Asia/Taipei','Asia/Tokyo'].map((zone,i)=>({versionNo:i+1,
       snapshot:{...task.draft,zone,script:'SELECT '+(i+1)}})));
   }
   return route.fallback();
 });
 try{
   await p.goto(dest);
   await hit(p.locator('[data-testid=offline-page] > header button[aria-pressed]').last());
   await hit(p.locator('.ops-views button').nth(viewer?1:2));
   const list=p.locator('.bd-runs'),dlg=p.getByRole('dialog'),clock=p.getByTestId('run-clock');
   await list.waitFor();await shot(viewer?'viewer-list':'list');
   for(const id of viewer?[109]:[109,108,107,106,105]){
     await hit(list.getByRole('button',{name:'#'+id,exact:true}));await dlg.waitFor();
     if(before){
       if(id===109||id===106){await shot('run'+id);console.log(width,id,(await dlg.innerText()).slice(-145))}
     }else{
       await clock.waitFor();
       assert.ok(!(await clock.innerText()).includes('Asia/Tokyo'));
       if(!viewer&&id!==105){
         await hit(dlg.getByTestId('load-schedule'));
         const expected={109:['01:30:00 UTC-04:00','01:30:00 UTC-05:00'],108:['01:30:00 UTC-05:00'],
           107:['01:59:00 UTC-05:00','03:00:00 UTC-04:00'],106:['2027-01-01 00:15:00 UTC+08:00','2027-01-01 07:59:00 UTC+08:00']}[id];
         await clock.getByText(id===106?'Asia/Taipei':'America/New_York',{exact:false}).first().waitFor();
         const body=await clock.innerText();
         for(const text of expected)assert.ok(body.includes(text),text+' in '+body);
         assert.ok(!body.includes('Asia/Tokyo'));
         assert.equal(await clock.locator('time').first().getAttribute('datetime'),new Date(rows.find(r=>r.id===id).bizTime).toISOString());
         if(id!==108)await shot('run'+id);
       }else{
         assert.equal(await dlg.getByTestId('load-schedule').count(),0);
         assert.match(await clock.innerText(),/UTC/);
         assert.equal(await clock.locator('time').count(),viewer?3:1);
         await shot(viewer?'viewer':'trial');
       }
       assert.ok(await clock.evaluate(el=>el.scrollWidth<=el.clientWidth+1));
     }
     await p.keyboard.press('Escape');await dlg.waitFor({state:'hidden'});
   }
   assert.equal(reads,before||viewer?0:4);console.log(locale,width,{viewer,reads});
 }catch(e){console.log((await p.locator('body').innerText()).slice(-550));await shot('inspect');throw e}
 finally{await c.close()}
}
try{
 for(const locale of before?['zh-TW']:['zh-TW','zh-CN','en','ja'])for(const width of [375,1366])await inspect(locale,width);
 if(!before)await inspect('zh-TW',375,true);
 assert.deepEqual(writes,[]);assert.deepEqual(errors,[]);
}finally{await browser.close();await stop();console.log({port,closed:!server.listening,writes,errors})}
