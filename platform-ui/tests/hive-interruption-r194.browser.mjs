// Synthetic Worker terminal receipts. The only allowed POST is a stubbed range preview.
import assert from 'node:assert/strict';
import {selectionSite} from './selection-site.mjs';

const site=await selectionSite('r194',{touch:true,timezoneId:'UTC'});
const {actor,permissions,setup,browser,stop,server,port,writes,errors,task,queryTask,before,dest}=site;
const ts=Date.now()-300000;
const jobs=[task,queryTask].map(t=>({...t,publishedNo:2,state:'ACTIVE',draft:{...t.draft,edges:[],script:'SELECT 1'}}));
// Keep the mutable draft on another engine. Only the server's execution snapshot is relevant.
const rows=[
  ['KILLED','KILLED',true],
  ['TIMEOUT','TIMEOUT',true],
  ['TIMEOUT','SQL_PARTIAL_EXECUTION:SQL_CANCEL_UNCONFIRMED',true],
  ['KILLED','KILLED',false],
  ['SUCCESS','affectedRows=0',false],
  ['KILLED','KILLED',false],
].map(([state,reason,hiveInterrupted],i)=>({
  id:1946-i,taskId:i===3?9:8,versionNo:1,slot:'CRON',state,reason,hiveInterrupted,
  attemptNo:i===5?0:1,bizTime:ts-i*3600000,createdAt:ts,updatedAt:ts+3000
}));
async function check(locale,width,logs){
  const context=await setup(locale,width),page=await context.newPage();
  const press=el=>width===375?el.tap():el.press('Enter');
  const dialog=page.getByRole('dialog'),warning=dialog.getByTestId('hive-check');
  const list=page.locator('.bd-runs');
  const item=id=>list.getByRole('button',{name:'#'+id,exact:true});
  const cell=id=>list.locator('tbody tr').filter({has:page.getByRole('button',{name:'#'+id,exact:true})}).locator('td').last();
  const close=async()=>{await page.keyboard.press('Escape');await dialog.waitFor({state:'hidden'})};
  const shot=async tag=>{
    if(locale==='zh-TW')await site.screenshot(page,[before?'before':'after',locale,width,tag].join('-'));
  };
  const logReads=[],rejected=[],previews=[];
  await page.route('**/api/v1/**',async route=>{
    const req=route.request(),url=new URL(req.url()),path=url.pathname.slice(7);
    const reply=data=>route.fulfill({json:{success:true,data}});
    if(url.origin!==new URL(dest).origin){rejected.push(path);return route.abort()}
    if(req.method()==='POST'&&path==='/offline-tasks/batches/preview'){
      const payload=req.postDataJSON();
      previews.push(payload);
      return reply({taskIds:[payload.taskId],count:1,versions:{[payload.taskId]:2},fingerprint:'fixture'});
    }
    if(req.method()!=='GET'){rejected.push(path);return route.abort()}
    if(path==='/auth/me')return reply({...actor,permissions:[
      ...permissions.filter(v=>!v.includes('lineage')&&(logs||!v.endsWith(':log'))),'tab:scheduler:backfill',
      ...['scheduler:instance:rerun','scheduler:backfill:create'].flatMap(v=>[v,'button:'+v])
    ]});
    if(path==='/offline-tasks')return reply(jobs);
    if(path==='/offline-tasks/instances')return reply(rows);
    if(path.endsWith('/logs')){
      logReads.push(path);
      if(url.searchParams.get('after')!=='0')return reply([]);
      return reply(path.includes('1944')?[{seq:1,message:'SQL_CANCEL_UNCONFIRMED'}]:
        [{seq:1,message:'QUERY_CANCELLED'},{seq:2,message:'SQL_CANCEL_CONFIRMED'}]);
    }
    return route.fallback();
  });
  try{
    await page.goto(dest);
    const header=page.locator('[data-testid=offline-page] > header');
    await header.getByRole('checkbox').uncheck();
    await press(header.locator('button[aria-pressed]').last());
    await press(page.locator('.ops-views button').nth(2));
    await item(1946).waitFor();
    const compact=await cell(1946).innerText();
    await shot('list');
    if(before)assert.equal(compact,'KILLED');
    for(const row of rows){
      const label=await cell(row.id).innerText();
      if(!before)assert.equal(label.includes('Hive'),row.hiveInterrupted);
      if(row.id===1944)assert.match(label,/先前寫入|先前写入|prior writes|書き込み/);
    }
    for(const id of [1945,1944,1946]){
      await press(item(id));
      await warning.waitFor();
      if(logs)await dialog.locator('pre:visible').filter({hasText:id===1944?'SQL_CANCEL_UNCONFIRMED':'SQL_CANCEL_CONFIRMED'}).waitFor();
      assert.match(await warning.innerText(),/HiveServer2/);
      assert.equal(await warning.count(),1);
      const first=await warning.evaluate(el=>Boolean(el.compareDocumentPosition(
        el.closest('[role=dialog]').querySelector('[data-testid=detail-backfill]'))&Node.DOCUMENT_POSITION_FOLLOWING));
      assert.equal(first,!before);
      if(id!==1946)await close();
    }
    await shot('detail');
    for(const other of before?[false]:[false,true]){
      if(other && width===1366){
        // Enter the action as soon as the drawer mounts, before its scheduled initial focus.
        await page.evaluate(()=>{
          const observer=new MutationObserver(()=>{
            const action=document.querySelector('[data-testid=detail-backfill]');
            if(!action)return;
            observer.disconnect();
            action.focus();
            const entered=document.activeElement===action;
            requestAnimationFrame(()=>requestAnimationFrame(()=>{
              window.qa216Focus={entered,retained:document.activeElement===action,
                expandedButton:document.activeElement?.hasAttribute('aria-pressed')};
            }));
          });
          observer.observe(document.body,{subtree:true,childList:true});
        });
      }
      if(other)await press(item(1946));
      if(other && width===1366){
        await page.waitForFunction(()=>!!window.qa216Focus);
        const observed=await page.evaluate(()=>window.qa216Focus);
        console.log('early focus',locale,observed);
        assert.deepEqual(observed,{entered:true,retained:true,expandedButton:false});
        // No locator refocus can conceal a stolen keyboard target.
        await page.keyboard.press('Enter');
      }else await press(dialog.getByTestId('detail-backfill'));
      await dialog.locator('fieldset').waitFor();
      if(other)await dialog.locator('fieldset select').selectOption('9');
      for(let i=0;i<4;i++)await press(dialog.locator('button.primary').last());
      await dialog.locator('fieldset input[type=checkbox]').waitFor();
      assert.equal(previews.at(-1).taskId,other?9:8);
      assert.equal(previews.at(-1).rerunId,null);
      assert.equal(await warning.count(),Number(!before&&!other));
      assert.ok(await dialog.locator('button.primary').last().isDisabled());
      if(!other){
        if(!before){
          assert.match(await dialog.getByTestId('backfill-origin').innerText(),/#1946 · v1/);
          assert.match(await dialog.locator('fieldset').innerText(),/#8 .*v2/);
          await warning.scrollIntoViewIfNeeded();
        }
        await shot('range');
      }else assert.doesNotMatch(await dialog.locator('fieldset').innerText(),/#1946/);
      await close();
    }
    assert.deepEqual(rejected,[]);
    assert.equal(logReads.length>0,logs);
    assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
    console.log({locale,width,logs,compact,previews:previews.length});
  }catch(error){
    await site.screenshot(page,'inspect');throw error;
  }finally{await context.close()}
}
try{
  for(const locale of before?['zh-TW']:['zh-TW','zh-CN','en','ja']){
    for(const width of [375,1366])await check(locale,width,width===1366);
  }
  assert.deepEqual(writes,[]);assert.deepEqual(errors,[]);
}finally{await browser.close();await stop();console.log({port,closed:!server.listening,writes,errors})}
