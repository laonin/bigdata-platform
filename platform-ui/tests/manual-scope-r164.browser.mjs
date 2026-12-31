import assert from 'node:assert/strict';
import {before,isolatedReview} from './isolated-review-site.mjs';

const read=['menu:features','tab:features:feature','features:feature:view'];
const edit=[...read,'features:feature:draft','button:features:feature:draft'];
const scopes=['default','lab_b'].map((envCode,i)=>({id:i+1,envCode,envName:envCode,defaultEnv:i===0,status:'ACTIVE'}));
const labels={'zh-TW':'捨棄並切換','zh-CN':'放弃并切换',en:'Discard and switch',ja:'破棄して切り替え'};
await isolatedReview('r164','/features',async visit=>{
  for(const width of [375,1366]) for(const [locale,label] of Object.entries(labels)){
    if(before && locale!=='zh-TW')continue;
    const seen=[],note='F79 operator note',posts=[];
    let revoked=false;
    const setup=async p=>{
      p.on('request',req=>{if(req.method()!=='GET')posts.push(req.url());});
      await p.route('**/api/v1/auth/me',async r=>{
        const scope=r.request().headers()['x-bdp-environment'];
        seen.push(scope);
        const readonly=scope==='lab_b'||revoked;
        return r.fulfill({json:{success:true,data:{id:7,username:'synthetic',status:'ACTIVE',displayName:'QA',
          role:readonly?'VIEWER':'PLATFORM_OPS',permissions:readonly?read:edit}}});
      });
    };
    const api=async({req,reply})=>{assert.equal(req.method(),'GET');return reply([]);};
    await visit(width,edit,api,async({p,id,click,shot,mobile})=>{
      const manual=id('features-tab-studio'),env=id('header-env-switcher'),prompt=p.locator('#rule-prompt');
      const overlay=id('confirm-dialog-overlay'),cancel=id('confirm-dialog-cancel'),confirm=id('confirm-dialog-confirm');
      const activate=async loc=>{if(mobile)await click(loc);else {await loc.focus();await loc.press('Enter');}};
      const shoot=async(name,loc)=>{if(locale==='zh-TW')await shot(name,loc);};
      const switchTo=async code=>{await env.focus();await env.selectOption(code);};
      const settled=async code=>{
        await p.waitForFunction(code=>document.querySelector('[data-testid="header-env-switcher"]')?.value===code,code);
        await manual.waitFor();
        await activate(manual);
        assert.ok(seen.includes(code));
      };
      await activate(manual);
      const start=await prompt.inputValue();
      await prompt.fill(note);
      await shoot('write',prompt);
      await switchTo('lab_b');
      if(!before){
        await overlay.waitFor();
        assert.equal(await confirm.innerText(),label);
        assert.match(await overlay.innerText(),/default.*lab_b/s);
        assert.ok(!(await overlay.innerText()).includes(note));
        await p.waitForFunction(()=>document.activeElement?.dataset.testid==='confirm-dialog-cancel');
        await shoot('guard',overlay);
        await p.keyboard.press('Escape');
        await overlay.waitFor({state:'detached'});
        await p.waitForFunction(()=>document.activeElement?.dataset.testid==='header-env-switcher');
        assert.equal(await env.inputValue(),'default');
        assert.equal(await prompt.inputValue(),note);
        assert.ok(!seen.includes('lab_b'));
        await activate(id('features-tab-registry'));
        await switchTo('lab_b');
        await activate(cancel);
        await activate(manual);
        assert.equal(await prompt.inputValue(),note);
        await switchTo('lab_b');
        await activate(confirm);
      }
      await settled('lab_b');
      assert.equal(await overlay.count(),0);
      assert.equal(await prompt.count(),0);
      assert.ok(!(await p.locator('body').innerText()).includes(note));
      await shoot('read-only',manual);
      await switchTo('default');
      await settled('default');
      assert.equal(await prompt.inputValue(),start);
      await shoot('return',prompt);
      assert.equal(posts.length,0);
      if(before){console.log(width,'baseline lost text after silent switch');return;}
      // Reverting a text edit must leave the environment picker free to change.
      await prompt.fill(note);
      await prompt.fill(start);
      await switchTo('lab_b');
      await settled('lab_b');
      await switchTo('default');
      await settled('default');
      // A policy refresh may happen during the confirmation. It must retire the
      // pending destination, not present it again when the grant is restored.
      await prompt.fill(note);
      await switchTo('lab_b');
      await overlay.waitFor();
      const refresh=async next=>{
        revoked=next;
        const me=p.waitForResponse(r=>r.url().endsWith('/auth/me'));
        await p.evaluate(()=>window.dispatchEvent(new Event('bdp-policy-changed')));
        await me;
      };
      await refresh(true);
      await overlay.waitFor({state:'detached'});
      await manual.waitFor();
      await activate(manual);
      assert.equal(await prompt.count(),0);
      assert.equal(await env.inputValue(),'default');
      await refresh(false);
      await p.waitForFunction(()=>document.querySelector('[data-testid="features-tab-studio"]')?.getAttribute('aria-pressed')==='false');
      await activate(manual);
      assert.equal(await prompt.inputValue(),start);
      assert.equal(await overlay.count(),0);
      assert.ok(await p.evaluate(s=>![localStorage,sessionStorage].some(storage=>JSON.stringify(storage).includes(s)),note));
      assert.deepEqual(posts,[]);
      console.log(locale,width,'Esc, cancel, discard, A-B-A, revert, revoke, restore; no writes');
    },locale,scopes,{setup});
  }
},{ephemeral:true});
