// UI regression for session expiry, two independent tabs, synthetic identity and isolated APIs only.
import assert from 'node:assert/strict';
import { before, isolatedReview, latch } from './isolated-review-site.mjs';

const read=['menu:features','tab:features:feature','features:feature:view'];
const edit=[...read,'features:feature:draft','button:features:feature:draft'];
const base={id:7,username:'synthetic',displayName:'QA',status:'ACTIVE',role:'PLATFORM_OPS',authEnabled:true,permissions:edit};
const scopes=['default','lab_b'].map((envCode,i)=>({id:i+1,envCode,envName:envCode,defaultEnv:i===0,status:'ACTIVE'}));
const labels={'zh-TW':'恢復文字','zh-CN':'恢复文字',en:'Restore text',ja:'テキストを復元'};
const marker='F67 note';
const api=async({req,reply})=>{assert.equal(req.method(),'GET');return reply([]);};
const configure=async p=>{
  const state={user:base,envs:scopes,expired:false,writes:[],leaks:[]};
  p.on('request',req=>{
    if(req.method()!=='GET')state.writes.push(new URL(req.url()).pathname);
    if(decodeURIComponent(req.url()).includes(marker)||req.postData()?.includes(marker))state.leaks.push(req.method());
  });
  await p.route('**/api/v1/**',async r=>{
    const path=new URL(r.request().url()).pathname.slice(7);
    const reply=(data,status=200)=>r.fulfill({status,json:{success:status===200,data}});
    if(path==='/auth/me'){
      if(state.expired)return reply(null,401);
      if(state.hold){state.hold.start.release();await state.hold.go.wait}
      return reply(state.user);
    }
    if(path==='/auth/login'){state.expired=false;return reply(state.user)}
    if(path==='/auth/logout')return reply(null);
    if(path==='/environments')return reply(state.envs);
    return r.fallback();
  });
  return state;
};
const watch=async(p,state,mobile)=>{
  const id=k=>p.getByTestId(k),hit=async el=>{if(mobile)await el.tap();else await el.press('Enter')};
  const tab=id('features-tab-studio'),box=p.locator('#rule-prompt'),login=id('login-page'),banner=id('manual-recovery');
  const hidden=async()=>{
    assert.equal(await banner.count(),0);
    assert.ok(!(await p.locator('body').textContent()).includes(marker));
    assert.equal(await box.count(),0);
  };
  const privateText=async()=>{
    assert.equal(await p.evaluate(m=>JSON.stringify([localStorage,sessionStorage,history.state,location.href]).includes(m),marker),false);
    assert.deepEqual(state.leaks,[]);
    assert.deepEqual(state.writes.filter(s=>!['/api/v1/auth/login','/api/v1/auth/logout'].includes(s)),[]);
  };
  const refresh=async()=>{
    const done=p.waitForResponse(r=>r.url().endsWith('/auth/me'));
    await p.evaluate(()=>window.dispatchEvent(new Event('bdp-policy-changed')));
    await done;
  };
  async function expire(){
    state.expired=true;await refresh();await login.waitFor();await hidden();await privateText();
  }
  async function signIn(){
    await id('login-username-input').fill(state.user.username);
    await id('login-password-input').fill(crypto.randomUUID());
    await hit(id('login-submit-btn'));
    await login.waitFor({state:'hidden'});
  }
  await hit(tab);
  const initial=await box.inputValue();
  return {p,state,hit,id,tab,box,login,banner,expire,signIn,hidden,refresh,privateText,initial};
};

await isolatedReview('r171','/features',async visit=>{
  for(const width of [375,1366])for(const [locale,label] of Object.entries(labels)){
    if(before&&locale!=='zh-TW')continue;
    let state;
    await visit(width,edit,api,async({p,shot,mobile})=>{
      const shoot=async(name,loc)=>{if(locale==='zh-TW')await shot(name,loc)};
      const first=await watch(p,state,mobile);
      const other=await p.context().newPage(),state2=await configure(other);
      await other.goto(p.url());
      const second=await watch(other,state2,mobile);
      const tabs=[first,second];
      for(const [i,t] of tabs.entries()){
        t.note=marker+' '+(i+1)+' · 逐筆核對\n  需求未提交';
        await t.box.fill(t.note);
      }
      await shoot('edit',first.box);
      for(const t of tabs)await t.expire();
      await shoot('expired',first.login);
      if(before){
        for(const t of tabs){
          await t.signIn();await t.hit(t.tab);assert.equal(await t.box.inputValue(),t.initial);
          assert.equal(await t.banner.count(),0);await t.privateText();
        }
        await shoot('returned',first.box);
        console.log(width,'baseline lost both manual edits after normal sign-in');return;
      }
      const confirm = t=>t.id('confirm-dialog-confirm'), cancel=t=>t.id('confirm-dialog-cancel');
      // The dialog initially focuses Cancel on the next animation frame.
      // Complete that focus move before using Enter to activate a deliberate choice.
      const choose=async(t,button)=>{
        await focus(t,cancel(t));
        await t.hit(button(t));
        await t.id('confirm-dialog-overlay').waitFor({state:'detached'});
      };
      const restore=t=>t.id('manual-restore'),discard=t=>t.id('manual-discard');
      const view=t=>t.id('manual-recovery-text'),env=t=>t.id('header-env-switcher');
      const focus=async (t,el)=>t.p.waitForFunction(e=>e===document.activeElement,await el.elementHandle());
      for(const t of tabs){
        // Hold the new permission snapshot after the login response. No recovery
        // action or text may appear until authorization and environment resolve.
        t.state.hold={start:latch(),go:latch()};
        await t.signIn();await t.state.hold.start.wait;await t.hidden();
        t.state.hold.go.release();t.state.hold=undefined;
        await t.banner.waitFor();
        assert.equal(await restore(t).innerText(),label);
        assert.ok(!(await t.p.locator('body').textContent()).includes(marker));
        if(t===first)await shoot('returned',t.banner);
        await t.p.bringToFront();
        await t.hit(restore(t));await focus(t,cancel(t));
        assert.equal(await view(t).textContent(),t.note);
        if(t===first)await shoot('preview',view(t));
        await t.p.keyboard.press('Escape');await focus(t,restore(t));
        assert.equal(await view(t).count(),0);
        await t.hit(t.tab);assert.equal(await t.box.inputValue(),t.initial);
        await t.hit(restore(t));await choose(t,confirm);await focus(t,t.box);
        assert.equal(await t.box.inputValue(),t.note);
        assert.equal(await t.banner.count(),0);await t.privateText();
        if(t===first)await shoot('restored',t.box);
      }
      // Restored text is still unsaved. R164 must still guard environment switches.
      await p.bringToFront();await env(first).selectOption('lab_b');await choose(first,cancel);
      assert.equal(await first.box.inputValue(),first.note);
      assert.equal(await env(first).inputValue(),'default');

      // A repeated expiry must offer independent decisions on both tabs.
      for(const t of tabs){await t.expire();await t.signIn();await t.banner.waitFor()}
      await first.hit(first.tab);
      const newer=marker+' new text';
      await first.box.fill(newer);
      await first.hit(restore(first));await choose(first,cancel);
      assert.equal(await first.box.inputValue(),newer);
      await first.hit(discard(first));await choose(first,cancel);
      await first.hit(discard(first));await choose(first,confirm);
      await first.banner.waitFor({state:'detached'});
      assert.equal(await first.box.inputValue(),newer);
      await first.box.fill(first.initial);await first.expire();await first.signIn();
      await first.hit(first.tab);
      assert.equal(await first.banner.count(),0);assert.equal(await first.box.inputValue(),first.initial);

      // Pending recovery also participates in the environment switch guard.
      await other.bringToFront();await env(second).selectOption('lab_b');await choose(second,cancel);
      await second.banner.waitFor();
      await env(second).selectOption('lab_b');await choose(second,confirm);
      const settled=async(t,code)=>{
        await t.p.waitForFunction(code=>document.querySelector('[data-testid=header-env-switcher]')?.value===code,code);
        await t.tab.waitFor();
        await t.hit(t.tab);
        assert.equal(await t.banner.count(),0);assert.equal(await t.box.inputValue(),t.initial);
      };
      await settled(second,'lab_b');await env(second).selectOption('default');await settled(second,'default');
      await second.privateText();await other.close();
      console.log(locale,width,'two tabs, delayed grants, Esc, restore, switch guard, discard, no generation');

      if(locale==='zh-TW'){
        const t=first;
        const noCopy=async()=>{
          await t.hit(t.tab);assert.equal(await t.box.inputValue(),t.initial);
          assert.equal(await t.banner.count(),0);await t.privateText();
        };
        const seed=async()=>{await t.box.fill(t.note);await t.expire()};
        // Reuse the username with a different ID. Neither login sees the stale note.
        await seed();state.user={...base,id:8};await t.signIn();await noCopy();
        await t.expire();state.user=base;await t.signIn();await noCopy();
        await seed();state.user={...base,username:'renamed'};await t.signIn();await noCopy();
        await t.expire();state.user=base;await t.signIn();await noCopy();
        // Same environment code, replacement ID.
        await seed();state.envs=[{...scopes[0],id:70}];await t.signIn();await noCopy();
        await t.expire();state.envs=scopes;await t.signIn();await noCopy();
        // Same actor, one extra unrelated permission. Require the same grant set.
        await seed();state.user={...base,permissions:[...edit,'synthetic:extra']};await t.signIn();await noCopy();
        await t.expire();state.user=base;await t.signIn();await noCopy();
        // Withdrawal at sign-in and while a restore dialog is visible.
        const revoke=async()=>{
          await t.tab.waitFor();await t.hit(t.tab);await t.hidden();await t.privateText();
          state.user=base;await t.refresh();
          await p.waitForFunction(()=>document.querySelector('[data-testid=features-tab-studio]')?.getAttribute('aria-pressed')==='false');
          await noCopy();
        };
        await seed();state.user={...base,permissions:read};await t.signIn();await revoke();
        await seed();await t.signIn();await t.hit(restore(t));await view(t).waitFor();
        state.user={...base,permissions:read};await t.refresh();await view(t).waitFor({state:'detached'});
        await revoke();
        // An explicit logout retires both a pending recovery and live edits.
        await seed();await t.signIn();await t.banner.waitFor();
        await t.hit(t.tab);await t.box.fill(newer);
        await t.hit(t.id(mobile?'mobile-menu-btn':'header-user-menu-btn'));
        await t.hit(t.id(mobile?'drawer-logout-btn':'header-logout-btn'));
        await t.login.waitFor();await t.hidden();await t.signIn();await noCopy();
        assert.equal(state.writes.filter(s=>s==='/api/v1/auth/logout').length,1);
        console.log(locale,width,'identity, replacement environment, changed grants, revoked dialog, sign-out');
      }
      await first.privateText();
    },locale,scopes,{setup:async p=>{state=await configure(p)}});
  }
},{ephemeral:true});
