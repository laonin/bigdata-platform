import assert from 'node:assert/strict';
import {selectionSite} from './selection-site.mjs';
const {permissions,data,task,queryTask,setup,errors,writes,screenshot,browser,stop,dest,port,server}=await selectionSite('r139',{touch:true});
permissions.push('scheduler:lineage:manage','button:scheduler:lineage:manage');
const down={...task,draft:{...task.draft,cron:'0 10 * * * *',zone:'UTC',script:'SELECT 1',edges:[{upstreamId:9,cycleOffset:0,decision:'MANUAL_PINNED'}]}};
const up={...queryTask,publishedNo:1,state:'ACTIVE',draft:{...queryTask.draft,zone:'UTC',cron:'0 5 * * * *',script:'SELECT 2',edges:[]}};
data['/offline-tasks']=[down,up];
async function run(locale,width){
 const ctx=await setup(locale,width),p=await ctx.newPage(),id=x=>p.getByTestId(x);
 const hit=el=>width===375?el.tap():el.press('Enter');
 const shot=x=>screenshot(p,locale+'-'+width+'-'+x);
 let attempts=0, confirmed, saved;
 await p.route('**/api/v1/offline-tasks/**',r=>{
   const req=r.request(),url=new URL(req.url());
   const ok=data=>r.fulfill({json:{success:true,data}});
   if(req.method()==='GET')return r.fallback();
   if(req.method()==='PUT'&&url.pathname.endsWith('/8')){
     saved=req.postDataJSON();
     return ok({...down,revision:10,draft:saved.draft});
   }
   if(url.pathname.endsWith('/preview'))return ok({fires:[Date.UTC(2026,1,9,10,10)]});
   if(url.pathname.endsWith('/lineage'))return ok({edges:down.draft.edges,inputs:[],outputs:[],internal:[],added:[],removed:[],unresolved:[],confidence:'AST',multiple:{},warnings:[]});
   if(url.pathname.endsWith('/8/publish')){
     attempts++;
     confirmed=url.searchParams.get('revision');
     return r.fulfill({status:409,json:{success:false,code:'DEPENDENCY_SLOT_MISMATCH',message:'do_not_render',details:{upstreamId:9,downstreamId:8,bizTime:Date.UTC(2026,1,9,10,10),zone:'UTC'}}});
   }
   return r.fallback();
 });
 try{
   await p.goto(dest);await hit(p.getByRole('button',{name:/qa_counts #8/}).first());
   const publish=p.locator('.bd-studio button:has(.lucide-cloud-upload),.bd-studio button:has(.lucide-upload-cloud)').first();
   await hit(publish);
   await id('confirm-dialog-confirm').waitFor();
   await p.keyboard.press('Escape');
   await p.getByRole('dialog').waitFor({state:'hidden'});
   assert.equal(attempts,0);
   await hit(publish);await hit(id('confirm-dialog-confirm'));
   const alert=id('offline-action-error');await alert.waitFor();
   assert.equal(attempts,1);assert.equal(confirmed,'9');
   const msg=await alert.innerText();
   assert(msg.includes('#8')&&msg.includes('#9')&&msg.includes('10:10')&&msg.includes('UTC')&&!msg.includes('do_not_render'),msg);
   await shot('blocked');
   await hit(id('open-slot-settings'));
   await p.waitForFunction(()=>document.activeElement?.matches('[data-field=dependencies] summary'));
   const help=id('dependency-offset-help');await help.scrollIntoViewIfNeeded();
   assert((await help.innerText()).includes('−12'));
   const section=help.locator('xpath=ancestor::details[1]');
   const input=section.locator('input[type=number]');
   await section.locator('select').selectOption('9');
   const pin=section.locator('button.bd-btn').first();
   for(const offset of [-367,-1.5,1]){
      await input.fill(String(offset));assert(await pin.isDisabled());
   }
   await input.fill('-1');assert(await pin.isEnabled());
   await shot('help');
   await hit(section.locator('button:has(.lucide-x)').first());
   await hit(pin);
   if(width===375)await hit(p.locator('.bd-narrow button').nth(1));
   const response=p.waitForResponse(r=>r.request().method()==='PUT');
   await hit(p.locator('button[title="Ctrl+S"]'));await response;
   assert.deepEqual(saved.draft.edges,[{upstreamId:9,cycleOffset:-1,decision:'MANUAL_PINNED'}]);
   assert.equal(attempts,1);
   assert(await p.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
   console.log('PASS',locale,width,'cancel 0, mismatch 1, saved T-1, no republish');
 }catch(e){console.log(locale,width,(await p.locator('body').innerText()).slice(-280));await shot('investigate');throw e}
 finally{await ctx.close()}
}
try{for(const locale of ['zh-TW','zh-CN','en','ja'])for(const width of [375,1366])await run(locale,width);
assert.deepEqual(writes,[]);assert.deepEqual(errors,[]);
}finally{await browser.close();await stop();console.log({port,closed:!server.listening,writes,errors})}
