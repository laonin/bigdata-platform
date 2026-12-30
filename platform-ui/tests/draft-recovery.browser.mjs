// Fully synthetic site. Login and catalog transitions are page interactions against intercepted responses only.
import assert from 'node:assert/strict';
import {readdirSync,readFileSync} from 'node:fs';
import {selectionSite} from './selection-site.mjs';
const {setup,before,actor,permissions,task,queryTask,source,doris,dest,screenshot,writes,errors,browser,stop,port,server}=
  await selectionSite('r112',{preferredPort:18181,touch:true});
const A='SELECT 1128 AS qa112_local_a', B='SELECT 1129 AS qa112_local_b', fresh='SELECT 1120 AS qa112_new';
const marker=/qa112_/;
const catalog=[task,queryTask].map(t=>({...t,draft:{...t.draft,script:'SELECT '+t.id}}));
const envs=[{id:2,envCode:'sandbox',envName:'Sandbox',defaultEnv:true,status:'ACTIVE'},
  {id:3,envCode:'alternate',envName:'Alternate',defaultEnv:false,status:'ACTIVE'}];
async function exercise(locale,width,scenario){
  const ctx=await setup(locale,width),p=await ctx.newPage(),mobile=width===375;
  const id=name=>p.getByTestId(name),hit=el=>mobile?el.tap():el.press('Enter');
  const shot=key=>screenshot(p,[before?'before':'after',locale,width,scenario,key].join('-'));
  const studio=p.locator('.bd-studio'),editor=studio.locator('.bd-editor .cm-content');
  const tabs=p.locator('.bd-strip > div:first-child button[title]'),login=id('login-page');
  const refresh=id('offline-page').locator('header button:has(.lucide-refresh-cw)').first();
  const plus=studio.locator('button:has(.lucide-plus)').first();
  const reads=[],posts=[],leaks=[];
  let expire=false,me={...actor,authEnabled:true},list=catalog,sources=[source,doris],gate,fail='',accept=false;
  const dialogs=[];
  p.on('dialog',async dialog=>{dialogs.push(dialog.type());if(accept)await dialog.accept();else await dialog.dismiss()});
  await p.route('**/api/v1/**',async r=>{
    const req=r.request(),url=new URL(req.url()),path=url.pathname.slice(7);
    if(url.origin!==new URL(dest).origin)return r.abort();
    const reply=(data,status=200)=>r.fulfill({status,json:{success:status===200,data}});
    if(req.method()!=='GET'){
      posts.push(path);
      if(path==='/auth/login')return reply(me);
      if(path==='/auth/logout')return reply(null);
      return reply(null,405);
    }
    if(marker.test(url.href))leaks.push(path);
    if(path==='/auth/me')return reply(me);
    if(path==='/environments')return reply(envs);
    if(path==='/offline-tasks'){
      reads.push(req.headers()['x-bdp-environment']);
      if(expire){expire=false;return reply(null,401)}
      if(gate){gate.started.resolve();await gate.resume.promise}
      if(fail==='catalog')return reply(null,503);
      return reply(list);
    }
    if(path==='/offline-tasks/sources')return fail==='source'?reply(null,503):reply(sources);
    return r.fallback();
  });
  const clean=async()=>{
    assert.doesNotMatch(await p.evaluate(()=>JSON.stringify([localStorage,sessionStorage,history.state,location.href])),marker);
    assert.deepEqual(leaks,[]);
    assert.deepEqual(posts.filter(x=>!['/auth/login','/auth/logout'].includes(x)),[]);
  };
  const hidden=async()=>{
    assert.doesNotMatch(await p.locator('body').textContent(),marker);
    assert.equal(await p.locator('.bd-strip').count(),0);
    await clean();
  };
  const text=()=>editor.evaluate(e=>Array.from(e.querySelectorAll('.cm-line'),l=>l.textContent).join('\n'));
  const check=async expected=>{await editor.waitFor();assert.equal(await text(),expected);await clean()};
  const fill=async sql=>{
    await editor.focus();await p.keyboard.press('Control+a');await p.keyboard.insertText(sql);
    await check(sql);
  };
  const open=async code=>{
    if(mobile && await editor.isVisible())await hit(studio.locator('.bd-narrow button').first());
    await hit(p.getByRole('button',{name:code}).first());await editor.waitFor();
  };
  const seed=async()=>{
    await open(/qa_counts #8/);await fill(A);
    await open(/qa_doris #9/);await fill(B);
    assert.equal(await tabs.count(),2);
  };
  const expired=async()=>{
    expire=true;await hit(refresh);await login.waitFor();await hidden();
    assert.equal(await editor.count(),0);
  };
  const signIn=async()=>{
    await id('login-username-input').fill(me.username);
    // An arbitrary one-use dummy value for native required-field validation. No real login.
    await id('login-password-input').fill(crypto.randomUUID());
    await hit(id('login-submit-btn'));await login.waitFor({state:'hidden'});
  };
  const ready=async()=>{await studio.waitFor();await p.waitForFunction(()=>document.querySelector('[data-testid=offline-page] header button:has(.lucide-refresh-cw)')?.disabled===false)};
  const delay=()=>{gate={started:Promise.withResolvers(),resume:Promise.withResolvers()}};
  const resume=()=>{gate.resume.resolve();gate=undefined};
  const create=async()=>{
    if(mobile && await editor.isVisible())await hit(studio.locator('.bd-narrow button').first());
    await hit(plus);
    if(mobile)await hit(studio.locator('.bd-narrow button').nth(1));
    await fill(fresh);
  };
  try{
    await p.goto(dest);await ready();await seed();
    await expired();if(scenario==='delay')await shot('login');
    if(scenario==='delay'){
      list=[catalog[0],{...catalog[1],revision:10,draft:{...catalog[1].draft,script:'SELECT 100 AS server_revision'}}];
      delay();await signIn();await gate.started.promise;await hidden();
      if(before){
        await create();await shot('typing');
        resume();await ready();await check(B);
        assert.equal(await tabs.count(),2);
        assert.doesNotMatch(await p.locator('body').textContent(),/qa112_new/);
        if(!mobile)console.log('baseline result tabs',await p.locator('.bd-console-tabs').boundingBox());
        await shot('overwritten');
      }else{
        await id('draft-recovery-pending').waitFor();
        assert.equal(await editor.count(),0);await shot('pending');
        assert.equal(await plus.count(),0);resume();await ready();await check(B);
        assert.equal(await tabs.count(),2);await shot('restored');
        if(!mobile){
          const rect=await p.locator('.bd-console-tabs').boundingBox();
          console.log(locale,'result bottom',rect.y+rect.height);
          assert.ok(rect.y+rect.height<=768);
        }
        const compare=p.getByRole('dialog');
        const openCompare=async()=>{
          if(mobile)await hit(studio.locator('.bd-actions button:has(.lucide-save)').first());
          else await editor.press('Control+s');
          await compare.waitFor();
        };
        if(locale==='en' && width===1366){
          // Hold only the lazy MergeView chunk until the dialog is visible without either SQL line.
          const assets=new URL('../dist/assets/',import.meta.url);
          const chunks=readdirSync(assets).filter(file=>file.endsWith('.js') &&
            readFileSync(new URL(file,assets),'utf8').includes('cm-mergeViewEditors'));
          assert.equal(chunks.length,1,'Expected one MergeView chunk for the delayed comparison');
          const url=new URL('/assets/'+chunks[0],dest).href;
          const release=Promise.withResolvers();
          await p.route(url,async route=>{await release.promise;await route.continue()},{times:1});
          try{
            await Promise.all([p.waitForRequest(url),openCompare()]);
            assert.doesNotMatch(await compare.innerText(),/server_revision|qa112_local_b/);
            await shot('merge-pending');
            console.log(locale,width,'MergeView held at visible dialog',chunks[0]);
          }finally{release.resolve()}
        }else await openCompare();
        const sides=compare.locator('.cm-mergeViewEditor');
        await Promise.all([
          sides.nth(0).getByText('SELECT 100 AS server_revision',{exact:true}).waitFor({state:'visible'}),
          sides.nth(1).getByText(B,{exact:true}).waitFor({state:'visible'})
        ]);
        assert.match(await compare.innerText(),/server_revision/);
        assert.match(await compare.innerText(),/qa112_local_b/);await shot('compare');
        await p.keyboard.press('Escape');await compare.waitFor({state:'hidden'});await check(B);
        await hit(tabs.first());await check(A);
        await hit(tabs.last());await check(B);
      }
    }else if(scenario==='dismiss'){
      fail='catalog';await signIn();const error=id('offline-action-error');
      await error.waitFor();await hidden();await shot('error');
      await hit(error.locator('button').last());await error.waitFor({state:'hidden'});await hidden();
      fail='';
      if(before){
        await hit(refresh);await ready();
        assert.equal(await tabs.count(),0);await hidden();await shot('lost');
      }else{
        await id('draft-recovery-retry').waitFor();await shot('retry');await hit(id('draft-recovery-retry'));
        await ready();await check(B);assert.equal(await tabs.count(),2);await shot('back');
      }
    }else if(scenario==='limited'){
      sources=[source];await signIn();await ready();await check(A);assert.equal(await tabs.count(),1);
      assert.doesNotMatch(await p.locator('body').textContent(),/qa112_local_b/);
      if(!before)assert.match(await id('draft-recovery-result').innerText(),/部分|Only some|一部/);
      await shot('partial');
      sources=[source,doris];await hit(refresh);await ready();
      assert.equal(await tabs.count(),1);await open(/qa_doris #9/);await check('SELECT 9');
      await expired();list=[catalog[1]];await signIn();await ready();await hidden();
      if(!before)assert.equal(await id('draft-recovery-result').count(),1);
      assert.equal(await tabs.count(),0);
      list=catalog;await hit(refresh);await ready();await open(/qa_counts #8/);await check('SELECT 8');
    }else if(scenario==='scope'){
      await signIn();await ready();await check(B);
      // Change the returned grants and let the normal foreground check refresh the workspace.
      const updateGrants=async next=>{
        me=next;
        const old=await studio.elementHandle();
        await p.evaluate(()=>window.dispatchEvent(new Event('focus')));
        await old.waitForElementState('hidden');await ready();await hidden();
      };
      await updateGrants({...me,permissions:permissions.filter(v=>v!=='button:scheduler:task:edit')});
      await shot('revoked');await updateGrants({...me,permissions});
      await seed();const env=p.locator('select:has(option[value="alternate"])').first();
      await env.selectOption('alternate');assert.equal(await env.inputValue(),'sandbox');await check(B);
      accept=true;
      const switchTo=async code=>{
        const old=await studio.elementHandle();await env.selectOption(code);
        await old.waitForElementState('hidden');await ready();await hidden();assert.equal(reads.at(-1),code);
      };
      await switchTo('alternate');await switchTo('sandbox');
      await seed();await hit(id(mobile?'mobile-menu-btn':'header-user-menu-btn'));
      await hit(id(mobile?'drawer-logout-btn':'header-logout-btn'));await login.waitFor();await hidden();
      await signIn();await ready();await hidden();
      assert.ok(posts.includes('/auth/logout'));assert.deepEqual(dialogs,['confirm','confirm','confirm']);
      await seed();await expired();me={...me,id:44,username:'synthetic-other'};await signIn();await ready();await hidden();
      await open(/qa_doris #9/);await check('SELECT 9');await shot('other-user');
    }else if(scenario==='source'){
      fail='source';await signIn();const retry=id('offline-page').getByRole('alert').getByRole('button').first();
      await retry.waitFor();await hidden();fail='';await hit(retry);await ready();await check(B);
      await create();await expired();await signIn();await ready();await check(fresh);
      assert.equal(await tabs.count(),3);await hit(tabs.nth(1));await check(B);await hit(tabs.first());await check(A);
      await shot('three');
      const other=await ctx.newPage();await other.goto(dest);
      await other.getByRole('button',{name:/qa_doris #9/}).first().waitFor();
      assert.doesNotMatch(await other.locator('body').textContent(),marker);
      assert.equal(await other.locator('.bd-strip').count(),0);await other.close();
    }
    await clean();
    assert.deepEqual(posts,scenario==='scope'?['/auth/login','/auth/logout','/auth/login','/auth/login']:
      ['limited','source'].includes(scenario)?['/auth/login','/auth/login']:['/auth/login']);
    assert.ok(await p.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
    console.log(locale,width,scenario,reads.join(','),posts.join(','));
  }catch(e){console.log(scenario,(await p.locator('body').innerText()).slice(-480));await shot('inspect');throw e}
  finally{if(gate)resume();await ctx.close()}
}
try{
  for(const locale of before||process.argv.includes('--quick')?['zh-TW']:['zh-TW','zh-CN','en','ja'])
    for(const width of [1366,375])
      for(const scenario of ['delay','dismiss','limited','scope','source'])await exercise(locale,width,scenario);
  assert.deepEqual(writes,[]);assert.deepEqual(errors,[]);
}finally{await browser.close();await stop();console.log({port,closed:!server.listening,writes,errors})}
