import assert from 'node:assert/strict';
import {isolatedReview,before} from './isolated-review-site.mjs';

const labels={
  "zh-TW": [
    "留在此頁",
    "保留草稿並切換（需重綁）",
    "放棄草稿並切換"
  ],
  "zh-CN": [
    "留在此页",
    "保留草稿并切换（需重新绑定）",
    "放弃草稿并切换"
  ],
  "en": [
    "Stay on this page",
    "Keep draft and switch (rebind required)",
    "Discard draft and switch"
  ],
  "ja": [
    "このページに留まる",
    "下書きを保持して切り替える（再設定が必要）",
    "下書きを破棄して切り替える"
  ]
};
const grants=['menu:explorer','tab:explorer:doris','explorer:doris:view','explorer:doris:sql',
  'button:explorer:doris:sql','menu:ops','tab:ops:components','ops:components:view',
  'tab:explorer:kafka','explorer:kafka:view'];
const envs=['qa_a','qa_b'].map((envCode,i)=>({id:i+1,envCode,envName:envCode,defaultEnv:!i,status:'ACTIVE'}));
const draft='SELECT 100 AS qa100_draft';
async function api({req,path,reply}){
  assert.equal(req.method(),'GET');
  const b=req.headers()['x-bdp-environment']==='qa_b';
  if(path==='/explorer/clusters')return reply({kafka:[],hbase:[],
    doris:(b?['other','same']:['same','other']).map(id=>({id,name:id,feHost:'fixture.invalid',
      queryPort:1,source:'QA',defaultDatabase:b?'books':'ledger'}))});
  if(path.endsWith('/databases'))return reply([{name:b?'books':'ledger',system:false}]);
  if(path.endsWith('/tables')||path.startsWith('/ops/'))return reply([]);
  assert.fail('Unknown request '+path);
}
await isolatedReview('r100','/explorer',async visit=>{
  for(const width of [1366,375])for(const locale of before?['zh-TW']:Object.keys(labels)){
    await visit(width,grants,api,async({p,id,click,shot,mobile})=>{
      const editor=id('doris-sql-editor'),env=id('header-env-switcher'),modal=id('confirm-dialog-overlay'),
        keep=id('keep-doris-draft'),stay=id('confirm-dialog-cancel'),drop=id('confirm-dialog-confirm'),
        cluster=id('explorer-doris-cluster-select'),bind=id('bind-doris-draft');
      const focus=key=>p.waitForFunction(key=>document.activeElement?.dataset.testid===key,key);
      const nav=dest=>click(id((mobile?'mobile':'sidebar')+'-nav-'+dest));
      const open=async(code='qa_b')=>{
        await env.focus();
        await env.selectOption(code);
        await modal.waitFor();
        await focus('confirm-dialog-cancel');
      };
      const checkA=async()=>{
        await modal.waitFor({state:'detached'});
        assert.equal(await env.inputValue(),'qa_a');
        assert.equal(await editor.inputValue(),draft);
        assert.equal(await cluster.inputValue(),'same');
      };
      await click(id('explorer-tab-doris'));
      await editor.fill(draft);
      await open();
      await shot(locale==='zh-TW'?'dialog':'dialog-'+locale);
      if(before) {
        assert.equal(await keep.isChecked(),false);
        assert.equal(await drop.innerText(),'放棄並繼續');
      } else {
        assert.match(await modal.innerText(),/qa_b/);
        assert.deepEqual(await modal.getByRole('button').allInnerTexts(),labels[locale]);
        assert.equal(await modal.getByRole('checkbox').count(),0);
        for(const btn of [stay,keep,drop]){
          const box=await btn.boundingBox();
          assert.ok(box.height>=44 && box.y>=0 && box.y+box.height<=p.viewportSize().height);
        }
      }
      await p.keyboard.press('Enter');
      await checkA();
      await focus('header-env-switcher');
      if(!before && !mobile){
        await env.press('ArrowDown');
        await focus('confirm-dialog-cancel');
        await keep.waitFor();
      } else await open();
      if(!before){
        await p.keyboard.press('Shift+Tab');
        await focus('confirm-dialog-confirm');
        await p.keyboard.press('Tab');
        await focus('confirm-dialog-cancel');
        await p.keyboard.press('Tab');
        await focus('keep-doris-draft');
      }
      await p.keyboard.press('Escape');
      await checkA();
      await focus('header-env-switcher');
      await open();
      await click(stay);
      await checkA();
      if(!before){
        await open();
        if(mobile)await p.touchscreen.tap(12,20);
        else await p.mouse.click(12,20);
        await checkA();
        await focus('header-env-switcher');
      }
      await cluster.selectOption('other');
      await drop.waitFor();
      assert.equal(await keep.count(),0);
      await p.keyboard.press('Escape');
      await checkA();
      await click(id('explorer-tab-kafka'));
      await drop.waitFor();
      assert.equal(await keep.count(),0);
      await click(stay);
      await checkA();
      await nav('ops');
      await editor.waitFor({state:'hidden'});
      await open();
      assert.equal(await keep.count(),0);
      await click(stay);
      await nav('explorer');
      await checkA();
      if(!before) {
        await open();
        await click(keep);
        await bind.waitFor();
        assert.equal(await env.inputValue(),'qa_b');
        assert.equal(await cluster.inputValue(),'other');
        assert.equal(await editor.inputValue(),draft);
        assert.match(await id('doris-rebind').innerText(),/qa_a \/ same \/ ledger[\s\S]*qa_b \/ other \/ books/);
        assert.match(await id('toggle-sql-history').innerText(),/\(0\)/);
        assert.equal(await id('doris-sql-result').count(),0);
        assert.ok(await id('doris-sql-run-btn').isDisabled());
        await editor.press('Control+Enter');
        await nav('ops');
        await p.goBack();
        await bind.waitFor();
        assert.equal(await editor.inputValue(),draft);
        assert.ok(await id('doris-sql-run-btn').isDisabled());
        if(locale==='zh-TW')await shot('rebind',bind);
        await open('qa_a');
        await click(drop);
        await modal.waitFor({state:'detached'});
        await click(id('explorer-tab-doris'));
        await editor.waitFor();
        assert.equal(await env.inputValue(),'qa_a');
        assert.notEqual(await editor.inputValue(),draft);
        assert.equal(await bind.count(),0);
        assert.doesNotMatch(await p.evaluate(()=>JSON.stringify([localStorage,sessionStorage,history.state,location.href])),/qa100_draft/);
        await editor.fill(draft);
      }
      await click(id(mobile?'mobile-menu-btn':'header-user-menu-btn'));
      await click(id(mobile?'drawer-logout-btn':'header-logout-btn'));
      await drop.waitFor();
      assert.equal(await keep.count(),before?1:0);
      await focus('confirm-dialog-cancel');
      if(locale==='zh-TW')await shot('logout');
      const reachable=await stay.evaluate(el=>{
        const box=el.getBoundingClientRect();
        return el.contains(document.elementFromPoint(box.x+box.width/2,box.y+box.height/2));
      });
      assert.equal(reachable,!(before && mobile));
      if(reachable)await click(stay);
      else await p.keyboard.press('Escape');
      await checkA();
      console.log(width,locale,before?'unchecked keep even at logout':'three actions, rebind, discard',
        'Enter/Esc safe, view guards, logout cancelled, GET only');
    },locale,envs);
  }
});
