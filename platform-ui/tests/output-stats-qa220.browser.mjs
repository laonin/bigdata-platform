// Read-only synthetic scheduler history. No worker, database or application proxy.
import assert from 'node:assert/strict';
import {selectionSite} from './selection-site.mjs';
const {setup,queryTask,dest,screenshot,writes,errors,browser,stop,port,server,actor,permissions}=
  await selectionSite('qa220-stats',{touch:true,timezoneId:'UTC'});
const now=Date.now();
const rows=[
  {resultSet:'PRESENT',returnedRows:'0'},
  {resultSet:'PRESENT',returnedRows:'2'},
  {resultSet:'NONE',affectedRows:'0',rule:'AFFECTED_WARN',outcome:'ZERO'},
  {resultSet:'NONE'},
  {resultSet:'UNKNOWN',rule:'RETURNED_BLOCK',outcome:'UNKNOWN'},
  null, null,
  {resultSet:'NONE',affectedRows:'9223372036854775807',rule:'AFFECTED_BLOCK',outcome:'PASS'}
].map((rowStats,i)=>({
  id:625-i,taskId:9,versionNo:1,slot:'CRON',state:i===6?'SKIPPED':'SUCCESS',rowStats,
  reason:i===5?'affectedRows=0':i===6?'UPSTREAM_QUALITY':null,attemptNo:i===6?0:1,
  bizTime:now-i*3600000,createdAt:now-2000,updatedAt:now-500
}));
async function check(locale,width,restricted){
  const ctx=await setup(locale,width),p=await ctx.newPage();
  const hit=el=>width===375?el.tap():el.press('Enter');
  const shot=name=>screenshot(p,['after',locale,width,restricted?'reader':'logs',name].join('-'));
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
    assert.match(await read(625),/0/);
    assert.match(await read(624),/2/);
    assert.notEqual(await read(625),await read(623));
    assert.doesNotMatch(await read(622),/0/);
    assert.notEqual(await read(622),await read(621));
    assert.match(await read(618),/9223372036854775807/);
    assert.doesNotMatch(await read(619),/UPSTREAM_QUALITY/);
    assert.equal(await cell(625).locator('[data-quality]').count(),0);
    assert.equal(await cell(620).locator('[data-affected=zero]').count(),1);
    for(const [id,quality] of [[623,'ZERO'],[621,'UNKNOWN'],[619,'SKIPPED'],[618,'PASS']]){
      assert.equal(await cell(id).locator('[data-quality]').getAttribute('data-quality'),quality);
    }
    await cell(625).scrollIntoViewIfNeeded();
    await shot('list');
    for(const [id,k] of [[625,'PRESENT'],[623,'NONE'],[621,'UNKNOWN']]){
      await open(id);
      const body=dialog.locator('[data-result="'+k+'"]');
      await body.waitFor();
      await body.scrollIntoViewIfNeeded();
      assert((await body.innerText()).includes((await read(id)).split('\n')[0]));
      if(id===621)await shot('detail');
      await back();
    }
    if(restricted)assert.deepEqual(logs,[]);
    assert.deepEqual(blocked,[]);
    assert.ok(await p.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
    console.log(locale,width,restricted?'reader':'logs','8 receipts, 3 details');
  }catch(error){await shot('inspect');throw error}
  finally{await ctx.close()}
}
async function settings(locale,width){
  const ctx=await setup(locale,width),p=await ctx.newPage();
  try {
    await p.goto(dest);
    await p.getByRole('button',{name:/qa_doris #9/}).first().click();
    await p.locator('.bd-engine').click();
    const field=p.getByTestId('quality-rule');
    await field.waitFor();
    assert.equal(await field.inputValue(),'');
    for(const rule of ['RETURNED_WARN','RETURNED_BLOCK','AFFECTED_WARN','AFFECTED_BLOCK','']){
      await field.selectOption(rule);
      assert.equal(await field.inputValue(),rule);
      if(rule==='RETURNED_BLOCK'){
        await field.scrollIntoViewIfNeeded();
        await screenshot(p,'settings-'+locale+'-'+width);
      }
    }
  }finally{await ctx.close()}
}
try{
  for(const width of [375,1366])await settings('zh-TW',width);
  for(const locale of process.argv.includes('--quick')?['zh-TW']:['zh-TW','zh-CN','en','ja'])
    for(const width of [375,1366])for(const restricted of [false,true])await check(locale,width,restricted);
  assert.deepEqual(writes,[]);assert.deepEqual(errors,[]);
}finally{await browser.close();await stop();console.log({port,closed:!server.listening,writes,errors})}
