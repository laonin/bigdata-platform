// Run after a local build. No API forwarding. POST is fulfilled only by this fixture.
import assert from 'node:assert/strict';
import {selectionSite} from './selection-site.mjs';

const labels={
  'zh-TW':['執行已存全稿','建立時間','業務時間','原時區未提供'],
  'zh-CN':['执行已存全稿','创建时间','业务时间','原时区未提供'],
  en:['Run saved script','Created','Business time','Original zone unavailable'],
  ja:['保存済み全文を実行','作成日時','業務日時','元の時間帯は不明'],
};
const createdAt=Date.parse('2027-01-01T16:15:00Z'), bizTime=Date.parse('2026-12-30T16:15:00Z');
const run=id=>({id,taskId:8,versionNo:0,attemptNo:1,state:'SUCCESS',slot:'T'+'a'.repeat(40)+':2',
  createdAt,updatedAt:createdAt+1000,bizTime});

for(const timezoneId of ['UTC','Asia/Taipei']){
  const {setup,before,task,dest,screenshot,writes,errors,browser,stop,port,server}=
    await selectionSite('qa204-clock',{touch:true,timezoneId});
  try{
    console.log({port,timezoneId,before});
    for(const locale of before?['zh-TW']:Object.keys(labels))for(const width of [375,1366]){
      const ctx=await setup(locale,width);
      try{
        const page=await ctx.newPage(),hit=el=>width===375?el.tap():el.press('Enter');
        const [submit,created,biz,unknown]=labels[locale];
        const shot=key=>screenshot(page,[before?'before':'after',locale,width,timezoneId.replace('/','-'),key].join('-'));
        let submissions=0,zone='Asia/Taipei';
        await ctx.route('**/api/v1/**',route=>{
          const req=route.request(),url=new URL(req.url());
          if(url.origin!==new URL(dest).origin)return route.abort();
          const ok=data=>route.fulfill({json:{success:true,data}});
          if(req.method()==='GET'){
            if(url.pathname.endsWith('/offline-tasks'))return ok([{...task,revision:2,draft:{...task.draft,
              zone,script:"SELECT '${yyyy-MM-dd}' AS biz",edges:[]}}]);
            if(url.pathname.endsWith('/instances'))return ok(submissions?[run(12),{...run(7),bizTime:null,createdAt:null}]:[]);
          }
          if(req.method()==='POST' && url.pathname.endsWith('/8/testrun')){
            submissions++;return ok(12);
          }
          return route.fallback();
        });
        const open=async()=>{
          await page.getByRole('button',{name:/qa_counts #8/}).first().click();
          await page.locator('.bd-editor .cm-content').waitFor();
        };
        await page.goto(dest);await open();
        await hit(page.locator('.bd-actions button').filter({hasText:submit}).first());
        await page.getByTestId('saved-scope').waitFor();
        const ack=page.getByRole('dialog').getByRole('checkbox');
        if(await ack.count())await ack.check();
        await hit(page.getByTestId('confirm-dialog-confirm'));
        await page.locator('.bd-receipt summary').waitFor();
        const select=page.locator('.bd-run-head select'),clocks=page.getByTestId('trial-clock');
        const check=async reload=>{
          await select.waitFor();
          const text=await select.locator('option:checked').innerText();
          const local=timezoneId==='UTC'?'2027-01-01 16:15:00 UTC':'2027-01-02 00:15:00 UTC+08:00 Asia/Taipei';
          assert.match(text,/#12/);
          if(before){
            assert.ok(!text.includes(created)&&!text.includes(timezoneId));
            assert.equal(await clocks.count(),0);
          }else{
            const expected=reload?'2026-12-30 16:15:00 UTC · '+unknown:'2026-12-31 00:15:00 UTC+08:00 Asia/Taipei';
            assert.ok(text.includes(created+' '+local),text);
            const visible=await clocks.innerText(),label=await select.getAttribute('aria-label');
            for(const value of [created+' '+local,biz+' '+expected]){
              assert.ok(visible.includes(value),visible);
              assert.ok(label.includes(value),label);
            }
            assert.doesNotMatch(visible,/New_York/);
            assert.ok(await clocks.evaluate(el=>{
              const {top,bottom}=el.getBoundingClientRect(),panel=el.closest('.bd-output').getBoundingClientRect();
              return el.scrollWidth<=el.clientWidth && top>=panel.top && bottom<=Math.min(panel.bottom,innerHeight);
            }));
          }
          if(locale==='zh-TW')await shot(reload?'history':'live');
        };
        await check(false);
        zone='America/New_York';
        await page.reload();await open();
        const history=page.locator('.bd-console-tabs button').filter({hasText:'(2)'});
        if(await history.getAttribute('aria-expanded')!=='true')await hit(history);
        await page.getByTestId('trial-reference').waitFor();
        await check(true);
        if(!before){
          await select.selectOption('7');
          assert.equal(await clocks.locator('span').first().innerText(),created+' —');
          assert.equal(await clocks.locator('span').last().innerText(),biz+' —');
          await select.selectOption('12');
          assert.match(await clocks.innerText(),new RegExp(unknown));
        }
        assert.equal(submissions,1);
        console.log(locale,width,'OK');
      }finally{await ctx.close()}
    }
    assert.deepEqual(errors,[]);assert.deepEqual(writes,[]);
  }finally{await browser.close();await stop();assert.equal(server.listening,false)}
}
