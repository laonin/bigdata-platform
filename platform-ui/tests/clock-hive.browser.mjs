import assert from 'node:assert/strict';
import {selectionSite} from './selection-site.mjs';
const {setup,before,data,actor,permissions,task,source,ignored,doris,other,statement,script,dest,screenshot,writes,errors,browser,stop,port,server,queryTask}=await selectionSite('r75');
async function dayCase(locale,width){
  const ctx=await setup(locale,width),p=await ctx.newPage(),test=id=>p.getByTestId(id);
  const prefix=(before?'before':'after')+'-'+locale+'-'+width;
  const previews=[];
  await p.route('**/9/editor-preview',async route=>{
    const body=route.request().postDataJSON();previews.push(body);
    assert.equal(body.context.template,statement);
    const day=new Date(body.context.bizTime+28800000).toISOString().slice(0,10);
    return route.fulfill({json:{success:true,data:{script:statement.replaceAll('${yyyy-MM-dd}',day),write:false,limited:false,mysqlCast:false}}});
  });
  try{
    await p.goto(dest);
    await p.getByRole('button',{name:/qa_doris #9/}).first().click();
    const editor=p.locator('.bd-editor .cm-content');
    await editor.focus();
    for(const key of ['Control+Home','ArrowDown','Home','Shift+End'])await p.keyboard.press(key);
    await test('editor-run').click();await test('expanded-sql').waitFor();
    const utc=test('editor-business'),calendar=test('task-day'),confirm=test('confirm-sql');
    await utc.fill('2026-12-26T05:40');await test('expand-sql').click();
    await test('expanded-sql').waitFor();
    assert.equal(await calendar.inputValue(),'2026-12-26');
    await calendar.fill('2026-12-26');
    assert.equal(await utc.inputValue(),'2026-12-26T05:40');
    assert.ok(await confirm.isEnabled());assert.equal(previews.length,2);
    await screenshot(p,prefix+'-time');
    if(before){assert.equal(await test('day-start').count(),0);return;}
    await test('day-start').focus();await p.keyboard.press('Enter');
    assert.equal(await utc.inputValue(),'2026-12-25T16:00');
    assert.ok(await confirm.isDisabled());assert.equal(previews.length,2);
    assert.match(await test('business-instant').innerText(),/2026-12-25 16:00/);
    await test('expand-sql').click();await test('expanded-sql').waitFor();
    assert.ok(await confirm.isEnabled());
    assert.equal(previews[2].context.bizTime,Date.parse('2026-12-25T16:00Z'));
    await screenshot(p,prefix+'-start');
    await p.keyboard.press('Escape');await test('editor-review').waitFor({state:'hidden'});
    assert.equal(await editor.innerText(),script);
  }finally{await ctx.close()}
}
async function hiveCase(locale,width,logs){
 const ctx=await setup(locale,width),p=await ctx.newPage();
 const key='after-'+locale+'-'+width+'-',hud=p.locator('[data-testid="hive-check"]:visible');
 const labels={
  'zh-TW':['調度運維','週期實例','補數據','重跑','級聯重跑'],
  'zh-CN':['调度运维','周期实例','补数据','重跑','级联重跑'],
  en:['Operations','Instances','Backfill','Rerun','Rerun downstream'],
  ja:['運用管理','実行履歴','再処理','再実行','下流も再実行']
 }[locale];
 const permissions75=[...permissions.filter(x=>logs||!x.endsWith('scheduler:instance:log')),
    'tab:scheduler:backfill',...['scheduler:instance:rerun','scheduler:instance:cascade','scheduler:backfill:create'].flatMap(x=>[x,'button:'+x])];
 const now=Date.UTC(2026,11,26);
 const base={taskId:8,versionNo:1,slot:'C',batchId:null,bizTime:now,attemptNo:1,createdAt:now,updatedAt:now+3000};
 const list=[
   {...base,id:105,state:'TIMEOUT',reason:'SQL_PARTIAL_EXECUTION:SQL_CANCEL_UNCONFIRMED',hiveInterrupted:true},
   {...base,id:104,state:'KILLED',reason:'KILLED',hiveInterrupted:true},
   {...base,id:103,state:'SUCCESS',reason:'affectedRows=1',hiveInterrupted:false},
   {...base,id:102,state:'TIMEOUT',taskId:9,reason:'TIMEOUT',hiveInterrupted:false},
 ];
 const batch={id:95,createdAt:now,state:'DONE',total:505,success:503,failed:2,waiting:0,retryable:2,
   retryTasks:2,partial:1,unconfirmed:1,firstBiz:now,lastBiz:now,hiveInterruptions:1};
 const plans=[],read=[];
 await p.route('**/api/v1/**',async r=>{
   const req=r.request(),path=new URL(req.url()).pathname.slice(7);
   const send=data=>r.fulfill({json:{success:true,data}});
   if(req.method()==='POST'&&path==='/offline-tasks/batches/preview'){
     const plan=req.postDataJSON();plans.push(plan);
     assert.equal(plan.rerunId,105);
     return send({taskIds:plan.cascade?[8,9]:[8],count:plan.cascade?2:1,versions:{8:1,9:1},fingerprint:'test'});
   }
   if(req.method()!=='GET')return r.fallback();
   if(path==='/auth/me')return send({...actor,permissions:permissions75});
   if(path==='/offline-tasks')return send([task,queryTask].map(t=>({...t,publishedNo:1,state:'ACTIVE'})));
   if(path==='/offline-tasks/instances')return send(list);
   if(path==='/offline-tasks/batches')return send([batch]);
   if(path.endsWith('/downstream'))return send([8,9]);
   if(path.endsWith('/logs')){
     read.push(path);
     if(new URL(req.url()).searchParams.get('after')!=='0')return send([]);
     return send(path.includes('104')?[{seq:1,message:'QUERY_CANCELLED'},{seq:2,message:'SQL_CANCEL_CONFIRMED'}]:[]);
   }
   return r.fallback();
 });
 const dialog=p.getByRole('dialog'),button=name=>p.getByRole('button',{name,exact:true});
 async function close(){await p.keyboard.press('Escape');await dialog.waitFor({state:'hidden'})}
 try{
   await p.goto(dest);await button(labels[0]).click();await button(labels[1]).click();
   for(const id of [103,102,104,105]){
     await p.locator('.bd-runs').getByRole('button',{name:'#'+id,exact:true}).click();
     await dialog.waitFor();
     if(id>=104){
       await hud.waitFor();assert.match(await hud.innerText(),/HiveServer2/);
       if(logs&&id===104)await dialog.getByText('SQL_CANCEL_CONFIRMED',{exact:false}).first().waitFor();
       await hud.scrollIntoViewIfNeeded();await screenshot(p,key+(id===104?'killed':'timeout'));
     }else assert.equal(await hud.count(),0);
     await close();
   }
   for(const fn of [3,4]){
     await p.locator('.bd-runs').getByRole('button',{name:'#105',exact:true}).click();
     await dialog.getByRole('button',{name:labels[fn],exact:true}).click();
     await dialog.locator('fieldset').waitFor();
     for(let step=0;step<4;step++)await dialog.locator('button.primary').last().click();
     await hud.waitFor();await dialog.locator('fieldset input[type="checkbox"]').waitFor();
     assert.equal(plans.at(-1).cascade,fn===4);
     assert.ok(await dialog.locator('button.primary').last().isDisabled());
     await hud.scrollIntoViewIfNeeded();await screenshot(p,key+(fn===3?'rerun':'cascade'));await close();
   }
   await p.locator('.ops-views').getByRole('button',{name:labels[2],exact:true}).click();
   await p.locator('.bd-batches tbody tr button').last().click();await hud.waitFor();
   assert.match(await hud.innerText(),/1 · Hive/);
   await screenshot(p,key+'batch');
   const title=p.locator('#confirm-dialog-title');
   assert.match(await title.innerText(),/#95/);
   assert.ok(await title.evaluate(el=>{
     const r=el.getBoundingClientRect();
     return el.contains(document.elementFromPoint(r.x+r.width/2,r.y+2));
   }),'batch number must remain visible when Cancel gets focus');
   await p.keyboard.press('Escape');await hud.waitFor({state:'hidden'});
   assert.equal(plans.length,2);assert.equal(read.length>0,logs);
   assert.ok(await p.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
   console.log('hive',locale,width,logs,plans.length);
 }catch(e){console.log((await p.locator('body').innerText()).slice(-560));await screenshot(p,'inspect');throw e}
 finally{await ctx.close()}
}
try{
 for(const locale of before?['zh-TW']:['zh-TW','zh-CN','en','ja'])for(const width of before?[390]:[390,1366])await dayCase(locale,width);
 if(!before)for(const locale of ['en','ja','zh-TW','zh-CN'])for(const width of [390,1366])await hiveCase(locale,width,width===1366);
 assert.deepEqual(writes,[]);assert.deepEqual(errors,[]);
}finally{await browser.close();await stop();console.log({port,closed:!server.listening,writes,errors});}