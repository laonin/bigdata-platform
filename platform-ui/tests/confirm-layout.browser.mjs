// A synthetic, read-only browser fixture. Only the preview response is stubbed.
import assert from 'node:assert/strict';
import {selectionSite} from './selection-site.mjs';

const {setup, before, dest, screenshot, writes, errors, browser, stop, server, port, statement:shortQuery, script:original, queryTask} =
  await selectionSite('r121', {touch:true, timezoneId:'Asia/Taipei'});
// Match the length of a real aggregate with two business-date parameters and filters.
const statement=shortQuery.replace('MAX(amount)', 'MAX(amount) AS max_withdraw_amount,COUNT(*) AS withdraw_count')
  .replace(' GROUP BY', " AND UPPER(TRIM(biz_type))='WITHDRAW' AND amount>0 AND NULLIF(TRIM(user_id),'') IS NOT NULL AND NULLIF(TRIM(currency),'') IS NOT NULL GROUP BY");
const script=original.replace(shortQuery,statement);
queryTask.draft.script=script;
const measurements = [];
async function check(locale,width,height) {
  const ctx=await setup(locale,width);
  const p=await ctx.newPage();
  await p.setViewportSize({width,height});
  const by=id=>p.getByTestId(id);
  const shot=label=>screenshot(p,[before?'before':'after',locale,width,label].join('-'));
  const editor=p.locator('.bd-editor .cm-content');
  const buttons=by('confirm-sql').locator('..').getByRole('button');
  const visible=async stage=>{
    const bounds=await buttons.evaluateAll(list=>list.map(el=>{
      const r=el.getBoundingClientRect();
      const inside=r.top>=0&&r.left>=0&&r.bottom<=innerHeight+.01&&r.right<=innerWidth+.01;
      const hit=inside&&[r.top+3,r.bottom-3].every(y=>el.contains(document.elementFromPoint(r.x+r.width/2,y)));
      return {hit,bottom:Math.ceil(r.bottom),height:Math.round(r.height)};
    }));
    assert.equal(bounds.length,2);
    measurements.push({locale,width,height,stage,bounds});
    if(!before){
      assert.ok(bounds.every(x=>x.hit&&x.height>=44),JSON.stringify(measurements.at(-1)));
      assert.ok(await p.getByRole('dialog').evaluate(d=>d.scrollWidth<=d.clientWidth+1));
    }
  };
  const previews=[];
  await p.route('**/9/editor-preview',async r=>{
    const {context}=r.request().postDataJSON();
    previews.push(context.template);
    const businessDay=new Date(context.bizTime+28800000).toISOString().slice(0,10);
    const expanded=statement.replaceAll('${yyyy-MM-dd}',businessDay);
    return r.fulfill({json:{success:true,data:{script:expanded,write:false,limited:false,mysqlCast:false}}});
  });
  try{
    await p.goto(dest);
    await p.getByRole('button',{name:/qa_doris #9/}).first().click();
    await editor.focus();
    for(const key of ['Control+Home','ArrowDown','Home','Shift+End'])await p.keyboard.press(key);
    await by('editor-run').click();
    await by('expanded-sql').waitFor();
    await visible('preview');
    if(locale==='zh-TW')await shot('preview');
    await by('editor-review').locator('details').first().locator('summary').click();
    await visible('details');
    if(locale==='en')await shot('details');
    if(before)return;
    assert.equal(await by('expanded-sql').evaluate(el=>getComputedStyle(el).wordBreak),'normal');
    await by('expanded-sql').scrollIntoViewIfNeeded();
    assert.ok(await by('expanded-sql').evaluate(el=>el.scrollWidth<=el.clientWidth+1));
    if(width===320&&locale==='zh-TW'){
      await by('expanded-sql').evaluate(async el=>{
        await document.fonts.ready;
        el.scrollTop=0;
        await new Promise(r=>requestAnimationFrame(()=>requestAnimationFrame(r)));
      });
      assert.match(await by('expanded-sql').innerText(),/^SELECT user_id/);
      await shot('scrolled');
    }
    await by('editor-business').fill('2026-12-26T05:40');
    assert.ok(await by('confirm-sql').isDisabled());
    await by('day-start').click();
    assert.ok(await by('confirm-sql').isDisabled());
    await by('expand-sql').click();
    await by('expanded-sql').waitFor();
    assert.match(await by('expanded-sql').innerText(),/2026-12-26/);
    assert.deepEqual(previews,[statement,statement]);
    assert.ok(await by('confirm-sql').isEnabled());
    const last=by('editor-review').locator('details').last().locator('summary');
    await last.focus();
    await p.keyboard.press('Enter');
    await last.scrollIntoViewIfNeeded();
    await visible('rules');
    await p.keyboard.press('Tab');
    assert.equal(await buttons.first().evaluate(el=>document.activeElement===el),true);
    await p.keyboard.press('Enter');
    await by('editor-review').waitFor({state:'hidden'});
    assert.equal(await editor.innerText(),script);
    await p.goto(dest);
    await p.getByRole('button',{name:/qa_counts #8/}).first().click();
    await editor.focus();await p.keyboard.press('Control+a');
    await p.keyboard.insertText('UPDATE qa_rollup SET n=2 WHERE id=21');
    await p.keyboard.press('Control+End');
    await by('editor-run').click();
    const ack=by('editor-review').getByRole('checkbox');
    await ack.waitFor();
    assert.ok(await by('confirm-sql').isDisabled());
    await ack.scrollIntoViewIfNeeded();
    await ack.check();
    assert.ok(await by('confirm-sql').isEnabled());
    await visible('write');
    await ack.uncheck();
    assert.ok(await by('confirm-sql').isDisabled());
    await p.keyboard.press('Escape');await by('editor-review').waitFor({state:'hidden'});
  }catch(e){await shot('inspect');throw e}
  finally{await ctx.close()}
}
try{
  for(const locale of ['zh-TW','en','ja','zh-CN']){
    for(const [w,h] of [[375,812],[320,480],[1366,768]])await check(locale,w,h);
  }
  for(const stage of ['preview','details','rules','write']){
    const runs=measurements.filter(m=>m.stage===stage);
    if(!runs.length)continue;
    const clipped=runs.filter(r=>r.bounds.some(b=>!b.hit));
    console.log(stage,'clipped',clipped.length,'/',runs.length,'worst bottom overflow',Math.max(0,...runs.map(r=>Math.max(...r.bounds.map(b=>b.bottom-r.height)))));
    if(stage==='preview')console.log(JSON.stringify(runs[0]));
  }
  assert.equal(measurements.length,before?24:48);
  if(before)assert.ok(measurements.some(r=>r.bounds.some(b=>!b.hit)));
  assert.deepEqual(writes,[]);assert.deepEqual(errors,[]);
}finally{
  await browser.close();await stop();
  console.log({port,closed:!server.listening,writes,errors});
}
