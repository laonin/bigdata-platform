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
try{
 for(const locale of before?['zh-TW']:['zh-TW','zh-CN','en','ja'])for(const width of before?[390]:[390,1366])await dayCase(locale,width);
 assert.deepEqual(writes,[]);assert.deepEqual(errors,[]);
}finally{await browser.close();await stop();console.log({port,closed:!server.listening,writes,errors});}