// Read-only synthetic scheduler history. No worker, database or application proxy.
import assert from 'node:assert/strict';
import {selectionSite} from './selection-site.mjs';
const {setup,queryTask,dest,screenshot,writes,errors,browser,stop,port,server,actor,permissions}=
  await selectionSite('r124',{touch:true,timezoneId:'UTC'});
const baseline=process.argv.includes('before');
const now=Date.now();
const partial='SQL_PARTIAL_EXECUTION:';
const rows=[
  ['SUCCESS','affectedRows=0'],
  ['FAILED',partial+'SQL_EXECUTION_FAILED'],
  ['TIMEOUT',partial+'SQL_CANCEL_UNCONFIRMED'],
  ['SUCCESS',null],
  ['SUCCESS','affectedRows=12'],
  ['FAILED','SQL_EXECUTION_FAILED'],
  ['SUCCESS','affectedRows=9223372036854775807'],
  ['SUCCESS','rowCount=0'], // Not an instance counter, including for a successful task.
  ['LOST',null],
  ['TIMEOUT',partial+'SQL_CANCEL_CONFIRMED']
].map(([state,reason],i)=>({
  id:625-i,taskId:i===9?10:9,versionNo:1,slot:'CRON',state,reason,attemptNo:i===0||i===2?2:1,
  bizTime:now-i*3600000,createdAt:now-2000,updatedAt:now-500,attemptStartedAt:now-1500,
  attemptFinishedAt:now-500,hiveInterrupted:i===9
}));
async function check(locale,width,restricted){
  const ctx=await setup(locale,width),p=await ctx.newPage();
  const hit=el=>width===375?el.tap():el.press('Enter');
  const shot=name=>screenshot(p,[baseline?'before':'after',locale,width,restricted?'reader':'logs',name].join('-'));
  const header=p.locator('[data-testid=offline-page] > header'),dialog=p.getByRole('dialog');
  const views=p.locator('.ops-views button');
  const list=p.locator('.bd-runs');
  const item=id=>list.getByRole('button',{name:'#'+id,exact:true});
  const cell=id=>list.locator('tbody tr').filter({has:p.getByRole('button',{name:'#'+id,exact:true})}).locator('td').last();
  const open=async id=>{await hit(item(id));await dialog.waitFor();await dialog.locator('h3.bd-caption').filter({hasText:'#'+id+' '}).waitFor()};
  const back=async()=>{await p.keyboard.press('Escape');await dialog.waitFor({state:'hidden'})};
  const logs=[],blocked=[];
  let history=rows;
  await p.route('**/api/v1/**',async route=>{
    const req=route.request(),url=new URL(req.url()),path=url.pathname.slice(7);
    if(url.origin!==new URL(dest).origin || req.method()!=='GET'){blocked.push(path);return route.abort()}
    const reply=data=>route.fulfill({json:{success:true,data}});
    if(path==='/auth/me')return reply({...actor,permissions:permissions.filter(v=>
      !v.includes('lineage')&&(!restricted||(!v.endsWith(':log')&&!v.includes('explorer'))))});
    if(path==='/offline-tasks')return reply([{...queryTask,state:'ACTIVE',publishedNo:1,
      draft:{...queryTask.draft,script:'SELECT 1',edges:[]}}]);
    if(path==='/offline-tasks/instances')return reply(history);
    if(path.endsWith('/logs')){
      const id=Number(path.split('/').at(-2)),attempt=Number(url.searchParams.get('attempt'));
      logs.push([id,attempt]);
      return reply(url.searchParams.get('after')==='0' && id===623 ?
        [{seq:1,message:'statement 1 affected '+(attempt===2?0:13)}]:[]);
    }
    return route.fallback();
  });
  try{
    await p.goto(dest);await header.getByRole('checkbox').uncheck();
    await hit(header.locator('button[aria-pressed]').last());
    await hit(views.nth(2));await item(625).waitFor();
    const read=id=>cell(id).innerText();
    const zero=await read(625),failure=await read(624),unknown=await read(623);
    console.log(locale,width,restricted?'reader':'logs',JSON.stringify({zero,failure,unknown}));
    await cell(625).scrollIntoViewIfNeeded();await shot('list');
    for(const [id,kind] of [[625,'zero'],[622,'absent'],[621,'positive'],[619,'positive'],[618,'absent']]){
      assert.equal(await cell(id).locator('[data-affected]').getAttribute('data-affected'),kind);
      if(kind==='absent')assert.doesNotMatch(await read(id),/0/);
    }
    assert.match(await read(619),/9223372036854775807/);
    assert.match(await read(621),/12/);
    assert.match(await read(620),/SQL_EXECUTION_FAILED/);
    for(const id of [624,623,620,617,616])assert.equal(await cell(id).locator('[data-affected]').count(),0);
    await cell(623).scrollIntoViewIfNeeded();await shot('interrupted');
    if(baseline){
      assert.equal(await read(617),'—');
      assert.match(failure,/SQL_PARTIAL_EXECUTION/);
      assert.match(unknown,/SQL_PARTIAL_EXECUTION/);
      assert.equal(unknown,await read(616));
    }else{
      assert.match(await read(617),/執行結果未知|执行结果未知|Outcome unknown|実行結果は不明/);
      assert.match(zero,/預設值|默认值|default|既定値/);
      assert.doesNotMatch(await read(621),/預設值|默认值|default|既定値/);
      for(const id of [625,621,619])assert.match(await read(id),/產出列數未知|产出行数未知|output counts unknown|出力件数は不明/);
      assert.doesNotMatch(unknown,/SQL_PARTIAL_EXECUTION/);
      assert.match(unknown,/遠端停止尚未確認|远端停止尚未确认|Remote stop unconfirmed|リモートの停止は未確認/);
      assert.notEqual(unknown,await read(616));
      for(const id of [623,624,616]){
        assert.match(await read(id),/核對先前寫入|核对先前写入|Check prior writes|書き込みを確認/);
        assert.equal(await cell(id).locator('[data-unconfirmed]').isVisible(),id===623);
      }
      assert.equal(await list.locator('[data-run-risk]').count(),3);
      const summary=cell(623).locator('summary'),code=cell(623).locator('code');
      await hit(summary);await code.waitFor();
      assert.equal(await code.innerText(),rows[2].reason);
      await code.scrollIntoViewIfNeeded();await shot('code');await hit(summary);await code.waitFor({state:'hidden'});
      await cell(622).scrollIntoViewIfNeeded();await shot('counts');
    }
    await open(625);
    const output=dialog.locator('[data-affected=zero]');
    await output.waitFor();await output.scrollIntoViewIfNeeded();await shot('zero');
    if(!restricted){
      const select=dialog.getByRole('combobox');
      await select.selectOption('1');assert.equal(await output.count(),0);
      await select.selectOption('0');await output.waitFor();
    }
    await back();
    await open(623);
    if(!restricted)await dialog.getByText('statement 1 affected 0',{exact:true}).waitFor();
    await dialog.locator(restricted?'[role=note]':'[role=alert]').last().scrollIntoViewIfNeeded();
    await shot('detail');
    if(!restricted){
      const select=dialog.getByRole('combobox');
      await select.selectOption('1');await dialog.getByText('statement 1 affected 13',{exact:true}).waitFor();
      assert.doesNotMatch(await dialog.innerText(),/SQL_PARTIAL_EXECUTION/);
      assert.equal(await dialog.locator('[data-affected]').count(),0);
    }
    await back();
    await hit(views.last());await item(623).waitFor();
    assert.equal(await item(625).count(),0);
    await cell(623).scrollIntoViewIfNeeded();await shot('failures');
    assert.equal(await read(623),unknown);
    if(!baseline){
      await cell(616).scrollIntoViewIfNeeded();
      await shot('confirmed');
      assert.notEqual(await read(616),unknown);
      // A stop that is unverified alone is not evidence of prior statement completion.
      history=[{...rows[2],id:615,reason:'SQL_CANCEL_UNCONFIRMED'},
        {...rows[8],id:614,reason:'WORKER_ERROR'},
        {...rows[8],id:613,reason:partial+'SQL_CANCEL_UNCONFIRMED'}];
      await hit(header.locator('button:has(.lucide-refresh-cw)'));await item(615).waitFor();
      await cell(615).locator('[data-unconfirmed]').waitFor();
      assert.equal(await cell(615).locator('[data-partial]').count(),0);
      assert.match(await read(614),/執行結果未知|执行结果未知|Outcome unknown|実行結果は不明/);
      await hit(cell(614).locator('summary'));
      await cell(614).locator('code').waitFor();
      assert.equal(await cell(614).locator('code').innerText(),'WORKER_ERROR');
      await cell(613).locator('[data-unconfirmed]').waitFor();
      await cell(613).locator('[data-partial]').waitFor();
      await cell(613).scrollIntoViewIfNeeded();await shot('lost');
    }
    assert.ok(await p.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
    assert.deepEqual(blocked,[]);
    if(restricted)assert.deepEqual(logs,[]);
    else assert.ok(logs.some(([id,attempt])=>id===623&&attempt===2));
  }catch(error){await shot('inspect');throw error}
  finally{await ctx.close()}
}
try{
  for(const locale of baseline||process.argv.includes('--quick')?['zh-TW']:['zh-TW','zh-CN','en','ja'])
    for(const width of [375,1366])for(const restricted of [false,true])await check(locale,width,restricted);
  assert.deepEqual(writes,[]);assert.deepEqual(errors,[]);
}finally{await browser.close();await stop();console.log({port,closed:!server.listening,writes,errors})}
