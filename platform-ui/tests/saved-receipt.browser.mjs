// Static dist only. The site denies every write except the explicit in-memory fixtures below.
import assert from 'node:assert/strict';
import {selectionSite} from './selection-site.mjs';

const {setup,before,actor,permissions,task,dest,screenshot,writes,errors,browser,stop,port,server}=
  await selectionSite('r201',{touch:true,timezoneId:'UTC'});
const template="SELECT ordinal, label, '${yyyy-MM-dd}' AS biz, '${hour}' AS hr, '${tag}' AS kind FROM lab64.qa_rows WHERE ordinal <= 3 ORDER BY ordinal";
const now=Date.parse('2026-12-30T16:15:00.000Z');
const expanded=tag=>"SELECT ordinal, label, '2026-12-31' AS biz, '00' AS hr, '"+tag+"' AS kind FROM lab64.qa_rows WHERE ordinal <= 3 ORDER BY ordinal";
const whole={'zh-TW':'執行已存全稿','zh-CN':'执行已存全稿',en:'Run saved script',ja:'保存済み全文を実行'};
const sent={'zh-TW':'本次送出的 SQL','zh-CN':'本次提交的 SQL',en:'Submitted SQL',ja:'送信した SQL'};
async function exercise(locale,width){
  const ctx=await setup(locale,width);
  const mobile=width===375,hit=el=>mobile?el.tap():el.press('Enter');
  const shot=(page,key)=>screenshot(page,[before?'before':'after',locale,width,key].join('-'));
  const visits=[],previews=[],runs=[];
  let rev=1,me=actor,fail=false;
  const snapshot=()=>({...task,revision:rev,draft:{...task.draft,edges:[],script:template,
    params:{tag:rev===1?'Alpha':'Gamma',irrelevant:'QA_NOT_FOR_PREVIEW'}}});
  const instance=(id,slot)=>({id,taskId:8,versionNo:0,attemptNo:1,state:'SUCCESS',reason:'affectedRows=0',slot,
    createdAt:now+id,updatedAt:now+1000,bizTime:now,firstDispatchAt:now+15,attemptStartedAt:now+15,attemptFinishedAt:now+1000});
  const open=async page=>{
    await page.goto(dest);
    await page.getByRole('button',{name:/qa_counts #8/}).first().click();
    await page.locator('.bd-editor .cm-content').waitFor();
    await page.getByTestId('offline-page').locator('header input[type=checkbox]').first().uncheck();
  };
  const submit=async(page,id)=>{
    await page.bringToFront();
    const btn=page.locator('.bd-actions button').filter({hasText:whole[locale]}).first();
    await hit(btn);
    await page.getByTestId('saved-scope').waitFor();
    assert.equal(await page.getByRole('dialog').locator('code').textContent(),template);
    const ack=page.getByRole('dialog').getByRole('checkbox');
    if(await ack.count())await ack.check();
    await hit(page.getByTestId('confirm-dialog-confirm'));
    await page.locator('.bd-receipt summary').waitFor();
    assert.equal(await page.locator('.bd-run-head select').inputValue(),String(id));
    await hit(page.locator('.bd-console-tabs button.ml-auto'));
    await hit(page.locator('.bd-receipt summary'));
    const rec=page.locator('.bd-receipt');
    await rec.locator('pre').first().waitFor();
    assert.equal(await rec.locator('pre').first().textContent(),template);
    assert.match(await rec.locator('summary').innerText(),new RegExp('r'+rev));
    await page.locator('[data-affected=zero]').waitFor();
    if(before){
      assert.ok((await rec.locator('summary').innerText()).includes(sent[locale]));
      assert.equal(await rec.getByRole('button').count(),0);
      await shot(page,'r'+rev);return;
    }
    assert.ok(!(await rec.locator('summary').innerText()).includes(sent[locale]));
    assert.match(await page.locator('[data-affected=zero]').innerText(),/查詢列數未知|查询行数未知|Query row count unknown|検索件数は不明/);
    assert.equal(await page.locator('.bd-results table').count(),0);
    assert.match(await rec.innerText(),/Asia\/Taipei/);
    assert.match(await rec.innerText(),/2026-12-30T16:15:00.000Z/);
    assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
  };
  const preview=async(page,tag)=>{
    const rec=page.locator('.bd-receipt');
    const render=rec.getByRole('button');
    await hit(render);
    if(fail){
      await rec.getByRole('alert').waitFor();
      assert.doesNotMatch(await rec.innerText(),/SERVER_DIAGNOSTICS/);
      assert.equal(await rec.locator('pre').count(),1);fail=false;
      await hit(render);
    }
    const result=rec.locator('pre').nth(1);
    await result.waitFor();
    assert.equal(await result.textContent(),expanded(tag));
    await result.scrollIntoViewIfNeeded();
    assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
    assert.doesNotMatch(await page.evaluate(()=>JSON.stringify([localStorage,sessionStorage,history.state,location.href])),/Alpha|Gamma|QA_NOT_FOR_PREVIEW|qa_rows/);
    await shot(page,'r'+(tag==='Alpha'?1:2));
  };
  await ctx.route('**/api/v1/**',route=>{
    const req=route.request(),url=new URL(req.url()),path=url.pathname;
    if(url.origin!==new URL(dest).origin)return route.abort();
    const ok=data=>route.fulfill({json:{success:true,data}});
    if(req.method()==='GET'){
      if(path.endsWith('/auth/me'))return ok(me);
      if(path.endsWith('/offline-tasks'))return ok([snapshot()]);
      if(path.endsWith('/instances'))return ok(runs);
      if(path.endsWith('/logs'))return ok([]);
    }
    if(req.method()==='POST' && path.endsWith('/8/testrun')){
      visits.push([url.searchParams.get('revision'),!!url.searchParams.get('requestId'),req.postData()]);
      const id=rev===1?7:12;
      runs.unshift(instance(id,'T'+'1'.repeat(40)+':'+rev));
      return ok(id);
    }
    if(req.method()==='POST' && path.endsWith('/preview')){
      const body=req.postDataJSON();previews.push(body);
      if(fail)return route.fulfill({status:503,json:{success:false,message:'SERVER_DIAGNOSTICS'}});
      return ok({script:expanded(body.draft.params.tag),fires:[]});
    }
    return route.fallback();
  });
  try{
    const a=await ctx.newPage();await open(a);await submit(a,7);
    rev=2;
    const b=await ctx.newPage();await open(b);await submit(b,12);
    assert.equal(previews.length,0);
    if(!before){
      await preview(b,'Gamma');
      await a.bringToFront();
      const refresh=a.getByTestId('offline-page').locator('header button:has(.lucide-refresh-cw)').first();
      await hit(refresh);
      await a.locator('.bd-run-head option[value="12"]').waitFor({state:'attached'});
      assert.equal(await a.locator('.bd-run-head select').inputValue(),'7');
      fail=locale==='zh-TW';await preview(a,'Alpha');
      assert.deepEqual(previews.map(x=>x.draft.params.tag),locale==='zh-TW'?['Gamma','Alpha','Alpha']:['Gamma','Alpha']);
      for(const body of previews){
        assert.equal(body.bizTime,now);assert.equal(body.draft.zone,'Asia/Taipei');assert.equal(body.draft.script,template);
        assert.deepEqual(Object.keys(body.draft.params),['tag']);assert.doesNotMatch(JSON.stringify(body),/QA_NOT_FOR_PREVIEW/);
      }
      await a.locator('.bd-run-head select').selectOption('12');
      assert.equal(await a.locator('.bd-receipt').count(),0);
      await a.getByTestId('trial-reference').waitFor();
      assert.match(await a.getByTestId('trial-reference').innerText(),/r2/);
      if(locale==='zh-TW'){
        await b.bringToFront();
        const old=await b.locator('.bd-studio').elementHandle();
        me={...actor,permissions:permissions.filter(v=>v!=='button:scheduler:task:edit')};
        await b.evaluate(()=>window.dispatchEvent(new Event('focus')));
        await old.waitForElementState('hidden');
        await b.locator('.bd-studio').waitFor();
        assert.equal(await b.locator('.bd-receipt').count(),0);
        me=actor;
      }
      await b.close();await open(a);
      const history=a.locator('.bd-console-tabs button').filter({hasText:'(2)'});
      if(await history.getAttribute('aria-expanded')!=='true')await hit(history);
      await a.locator('.bd-run-head select').selectOption('7');
      assert.match(await a.getByTestId('trial-reference').innerText(),/r1/);
      assert.equal(await a.locator('.bd-receipt').count(),0);
      assert.doesNotMatch(await a.locator('.bd-results').innerText(),/Alpha|Gamma|qa_rows/);
      await hit(a.getByTestId('trial-reference').locator('summary'));
      await a.getByTestId('trial-reference').locator('p').waitFor();
      await shot(a,'history');
      me={...actor,permissions:permissions.filter(v=>!v.includes(':testrun')&&!v.includes(':log'))};
      await open(a);
      assert.equal(await a.getByTestId('editor-run').count(),0);
      if(await history.getAttribute('aria-expanded')!=='true')await hit(history);
      await a.locator('[data-affected=zero]').waitFor();
      assert.equal(await a.locator('.bd-receipt').count(),0);
      assert.doesNotMatch(await a.locator('.bd-results').innerText(),/Alpha|Gamma|qa_rows/);
    }
    assert.deepEqual(visits,[['1',true,null],['2',true,null]]);
    assert.equal(previews.length,before?0:locale==='zh-TW'?3:2);
    console.log(locale,width,'trials',visits.length,'previews',previews.length);
  }catch(e){
    const page=ctx.pages().at(-1);
    if(page)await shot(page,'failed');
    throw e;
  }finally{await ctx.close()}
}
try{
  console.log({port,before});
  for(const locale of ['zh-TW','zh-CN','en','ja'])for(const width of [375,1366])await exercise(locale,width);
  assert.deepEqual(errors,[]);assert.deepEqual(writes,[]);
}finally{await browser.close();await stop();assert.equal(server.listening,false)}
