import assert from 'node:assert/strict';
import {lab} from '../r107/lab.mjs';
import {measureActions,assertActionLayout} from '../../../platform-ui/tests/cluster-actions.browser.mjs';

// Optional integration run. Only HTML and bundled JS/CSS can come from the named static loopback server.
// The R107 lab still owns the browser origin and intercepts every API with synthetic responses.
const staticOrigin=process.env.R113_STATIC_ORIGIN;
if(staticOrigin){
  assert.match(staticOrigin,/^http:\/\/127\.0\.0\.1:[1-9]\d{0,4}$/);
  const port=Number(new URL(staticOrigin).port);
  assert(port>=1024 && port!==18080);
}
async function useStaticBuild(page){
  await page.route('**/*',async route=>{
    const req=route.request(), u=new URL(req.url());
    if(u.hostname!=='127.0.0.1' || req.method()!=='GET' ||
      !/^\/(admin|jobs|assets\/[\w.-]+\.(js|css))$/.test(u.pathname))return route.fallback();
    const response=await fetch(staticOrigin+u.pathname,{redirect:'error',credentials:'omit',signal:AbortSignal.timeout(10000)});
    assert.equal(response.status,200);
    await route.fulfill({body:Buffer.from(await response.arrayBuffer()),contentType:response.headers.get('content-type')});
  });
}

const locales={'zh-TW':'編輯','zh-CN':'编辑',en:'Edit',ja:'編集'};
const issues=[];
const output=staticOrigin?new URL('../r83/.local/r113-integration/browser.mjs',import.meta.url):import.meta.url;
await lab(output,async ({page,run,state,shot,after,open,click,tid})=>{
  if(staticOrigin){
    run.staticOrigin=staticOrigin;
    await useStaticBuild(page);
  }
  const modal=tid('admin-cluster-modal'),dialog=tid('confirm-dialog-overlay');
  const create=tid('admin-cluster-create-btn'),card=tid('admin-cluster-card-qa-k');
  const test=tid('cluster-modal-test-btn'),review=tid('cluster-modal-save-btn');
  const conn=tid('cluster-conn-bootstrapServers'),cancel=tid('confirm-dialog-cancel'),confirm=tid('confirm-dialog-confirm');
  const hidden=el=>el.waitFor({state:'hidden'});
  const act=el=>run.mobile?click(el):el.press('Enter');
  const esc=()=>page.keyboard.press('Escape');
  const focused=id=>page.waitForFunction(id=>document.activeElement?.dataset?.testid===id,id);
  const start=async (language,editing)=>{
    if(editing){
      await act(card);
      await page.waitForFunction(()=>document.activeElement.id==='registry-back');
      await act(page.getByRole('button',{name:locales[language],exact:true}));
    } else await act(create);
    await focused(editing?'cluster-name-input':'cluster-code-input');
    await conn.fill('changed.invalid:9092');
    assert.equal(await conn.inputValue(),'changed.invalid:9092');
  };
  const viewport=async (width,height)=>{
    await page.setViewportSize({width,height});
    await page.evaluate(()=>new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(()=>resolve()))));
  };
  run.layouts=[];
  const check=async (lang,kind,capture)=>{
    const {width,height}=page.viewportSize();
    const result=await measureActions(page,kind==='review'||kind==='discard');
    const name=[lang,kind,width+'x'+height].join('-');
    const row={name,mode:await tid('cluster-code-input').isDisabled()?'edit':'create',...result};
    run.layouts.push(row);
    try {assertActionLayout(result)}
    catch(error){
      row.failure=error.message;
      issues.push(name+': '+error.message);
    }
    if(capture)await shot(name);
  };
  const sizes=run.mobile?[[375,812],[320,360],[360,480],[390,664]]:[[1366,768],[1366,360]];
  for(const language of Object.keys(locales)){
    await viewport(...sizes[0]);
    if(language!=='zh-TW')await page.evaluate(lang=>localStorage.setItem('bdp.console.locale',lang),language);
    await open('/admin');
    for(const editing of [false,true]){
      await start(language,editing);
      for(const size of sizes){
        await viewport(...size);
        await check(language,editing?'edit':'create',language==='zh-TW' && size===sizes[0] ||
          language==='en' && editing && size===sizes[1]);
      }
      await act(review);
      await focused('confirm-dialog-cancel');
      for(const size of [sizes[0],sizes[1]]){
        await viewport(...size);
        await check(language,'review',editing && language==='zh-TW' && size===sizes[0]);
      }
      await esc();
      await hidden(dialog);
      assert.equal(await conn.inputValue(),'changed.invalid:9092');
      await esc();
      await focused('confirm-dialog-cancel');
      await check(language,'discard',false);
      await act(confirm);
      await hidden(modal);
      await viewport(...sizes[0]);
    }
  }
  assert.equal(run.posts.length,0);
  run.layoutFailures=run.layouts.filter(r=>r.failure).length;
  console.log(run.width,run.layoutFailures,'layout failures /',run.layouts.length);
  if(!after)return;
  // Hold each synthetic response until repeated physical input and browser Back have been checked.
  await page.evaluate(()=>localStorage.setItem('bdp.console.locale','zh-TW'));
  await open('/jobs');
  await act(tid(run.mobile?'mobile-nav-admin':'sidebar-nav-admin'));
  await start('zh-TW',true);
  const point=async button=>{
    await button.scrollIntoViewIfNeeded();
    const {x,y,width,height}=await button.boundingBox();
    return [x+width/2,y+height/2];
  };
  const hit=([x,y])=>run.mobile?page.touchscreen.tap(x,y):page.mouse.click(x,y);
  const probe=Promise.withResolvers();
  state.test=()=>probe.promise;
  await review.scrollIntoViewIfNeeded();
  const target=await point(test);
  await Promise.all([page.waitForRequest(r=>r.url().endsWith('/test-connection')),hit(target)]);
  await hit(target);
  await hit(target);
  assert(await test.isDisabled() && await review.isDisabled());
  await review.scrollIntoViewIfNeeded();
  await shot('testing');
  await esc();
  await focused('confirm-dialog-cancel');
  await esc();
  await hidden(dialog);
  const dismiss=page.waitForEvent('dialog').then(async d=>{assert.equal(d.type(),'confirm');await d.dismiss()});
  await Promise.all([dismiss,page.goBack()]);
  assert.equal(await conn.inputValue(),'changed.invalid:9092');
  assert.equal(run.posts.length,1);
  probe.resolve({json:{success:true,data:{clusterType:'KAFKA',clusterCode:'qa-k',reachable:true,fencedCollision:false}}});
  await tid('cluster-probe-ok').waitFor();
  await conn.fill('final.invalid:9092');
  await hidden(tid('cluster-probe-ok'));
  const write=Promise.withResolvers();
  state.save=()=>write.promise;
  const trigger=await point(review);
  await hit(trigger);
  await focused('confirm-dialog-cancel');
  assert.equal(run.posts.length,1);
  if(run.mobile){
    await hit(trigger);
    assert.equal(run.posts.length,1,'a second tap in the review position must not submit');
    if(!await dialog.isVisible()){
      await act(review);
      await focused('confirm-dialog-cancel');
    }
  }
  const destination=await point(confirm);
  await Promise.all([page.waitForRequest(r=>r.method()==='PUT'),hit(destination)]);
  await hit(destination);
  await hit(destination);
  await esc();
  await page.goBack();
  // goBack resolves on the initial navigation, before the app restores the guarded route.
  await page.waitForURL('**/admin');
  assert.equal(await page.evaluate(()=>location.pathname),'/admin');
  assert(await dialog.isVisible() && await confirm.isDisabled() && await cancel.isDisabled());
  await shot('saving');
  assert.equal(run.posts.length,2);
  write.resolve({status:409,json:{success:false,message:'Synthetic conflict'}});
  await tid('cluster-save-issue').waitFor();
  assert.equal(await conn.inputValue(),'final.invalid:9092');
  assert(await test.isEnabled() && await review.isEnabled());
  state.save=body=>({json:{success:true,data:{...body,id:11,status:'ACTIVE',physicalClusterId:'mock-id'}}});
  await act(review);
  await focused('confirm-dialog-cancel');
  await page.keyboard.press('Tab');
  await focused('confirm-dialog-confirm');
  await page.keyboard.press('Enter');
  await hidden(modal);
  assert.deepEqual(run.posts.map(p=>p.name),['/clusters/test-connection','/clusters/11','/clusters/11']);
  for(const update of run.posts.slice(1)){
    assert.equal(update.verifyNow,true);
    assert.equal(update.optVersion,7);
    assert.equal(update.status,undefined);
  }
  state.manageOnly=true;
  await open('/admin');
  await start('zh-TW',false);
  assert.equal(await test.count(),0);
  await viewport(...sizes[1]);
  const restricted=await measureActions(page);
  assertActionLayout(restricted);
  run.manageOnly=restricted;
  await esc();
  await focused('confirm-dialog-cancel');
  await act(confirm);
  await hidden(modal);
  assert.equal(run.posts.length,3);
  run.busyChecks=['3 probe taps → 1 request','Escape + Back retained draft','probe cleared after edit',
    '3 save taps → 1 PUT','busy Escape + Back blocked','409 retained draft','explicit keyboard retry'];
});
assert.equal(issues.length,0,issues.slice(0,6).join('\n'));
