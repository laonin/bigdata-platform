// R155: static dist, fresh contexts and synthetic replies only.
import assert from 'node:assert/strict';
import {selectionSite} from './selection-site.mjs';

const site = await selectionSite('r155',{touch:true});
const origin = new URL(site.dest).origin;
const grants = ['menu:admin','tab:admin:environment','admin:environment:view',
  'admin:environment:manage','button:admin:environment:manage'];
site.actor.permissions = grants;
const initial = { id:2, envCode:'sandbox', envName:'Sandbox', defaultEnv:true, status:'ACTIVE', optVersion:0 };
const other = {...initial,id:3,envCode:'lab',envName:'Lab',defaultEnv:false};
const copy = {
  'zh-TW':['本次修改未儲存','仍在使用中','請重新登入'],
  'zh-CN':['本次修改未保存','仍在使用中','请重新登录'],
  en:['were not saved','is in use','Please sign in again'],
  ja:['保存できませんでした','使用中です','再ログインしてください']
};

console.log('loopback', site.port);
try {
  for (const locale of Object.keys(copy)) for (const width of [375,1366]) {
    const ctx = await site.setup(locale,width);
    const [conflict,inUse,login] = copy[locale];
    const page = await ctx.newPage();
    let reread = 0;
    const writes = [];
    const reply=(route,status,code,data)=>route.fulfill({status,json:{success:status===200,code,data,message:'synthetic-detail'}});
    await page.route(origin+'/admin',r=>r.continue({url:origin+'/'}));
    await page.route(/\/api\/v1\/environments(?:\/\d+)?$/, r=>{
      const req = r.request(), method=req.method();
      if (method==='GET') {
        if(writes.length) reread++;
        return reply(r,200,'OK',[initial,writes.length?{...other,envName:'Lab revision 2',optVersion:1}:other]);
      }
      writes.push([method,new URL(req.url()).pathname,req.postDataJSON()]);
      return method==='PUT'?reply(r,409,'OPTIMISTIC_LOCK_CONFLICT'):reply(r,409,'ENVIRONMENT_IN_USE');
    });
    try {
      await page.goto(origin+'/admin');
      const card=page.getByTestId('admin-env-card-lab');
      const edit=card.getByRole('button').nth(1);
      await edit.click();
      const form=page.locator('form').filter({has:page.locator('input[type="checkbox"]')});
      const field=form.locator('input').nth(1);
      await field.fill('Retain my edits');
      await form.locator('input[type="checkbox"]').check();
      await form.locator('[type="submit"]').focus();
      await page.keyboard.press('Enter');
      const notice=page.getByTestId('env-save-notice');
      await notice.filter({hasText:conflict}).waitFor();
      assert.equal(await field.inputValue(),'Retain my edits');
      assert.ok(await form.locator('[type="submit"]').isDisabled());
      assert.equal(writes[0][2].optVersion,0);
      assert.equal(writes[0][2].defaultEnv,true);
      assert.ok(!(await page.locator('body').innerText()).includes('synthetic-detail'));
      await notice.scrollIntoViewIfNeeded();
      if (locale==='zh-TW') await site.screenshot(page,'conflict-'+width);
      await page.keyboard.press('Escape');
      await card.getByText('Lab revision 2').waitFor();
      assert.ok(reread>0);
      await card.getByRole('button').last().click();
      const dialog=page.locator('[role="alertdialog"],[role="dialog"]');
      await dialog.getByRole('button').last().click();
      await page.getByText(inUse,{exact:false}).first().waitFor();
      assert.deepEqual(writes.map(([m,p])=>m+' '+p),['PUT /api/v1/environments/3','DELETE /api/v1/environments/3']);
      await page.route(origin+'/api/v1/environments/3',r=>reply(r,401,'UNAUTHORIZED'));
      await edit.click();
      await form.locator('[type="submit"]').click();
      await page.getByText(login,{exact:false}).first().waitFor();
      assert.equal(await card.count(),0);
      console.log(locale,width,'409 edits kept, list refreshed, delete blocked, 401 sign-in notice');
    } catch(error) {
      console.error(locale,width,page.url(),site.writes,writes.length,(await page.locator('body').innerText()).slice(-400));
      throw error;
    } finally {await ctx.close()}
  }
  assert.deepEqual(site.errors,[]);
  assert.deepEqual(site.writes,[]);
} finally {await site.browser.close(); await site.stop()}
