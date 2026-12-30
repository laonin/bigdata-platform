import assert from 'node:assert/strict';
import {isolatedReview,before} from './isolated-review-site.mjs';

const grants=['menu:explorer','tab:explorer:doris','explorer:doris:view','explorer:doris:sql','button:explorer:doris:sql'];
const key='bdp.console.typography.v1';
const original={ui:'jheng',code:'menlo'};
const changed={ui:'yahei',code:'courier'};
const defaults={ui:'auto',code:'auto'};
const sql='-- 訂單 订单 注文 Orders\nSELECT 100.50 AS amount';
async function api({req,path,reply}){
  assert.equal(req.method(),'GET');
  if(path==='/explorer/clusters')return reply({kafka:[],hbase:[],doris:[
    {id:'qa',name:'QA',feHost:'fixture.invalid',queryPort:1,source:'QA',defaultDatabase:'lab'}]});
  if(path.endsWith('/databases'))return reply([{name:'lab',system:false}]);
  if(path.endsWith('/tables'))return reply([]);
  assert.fail('Unexpected API '+path);
}
function options(width){
  const theme=width===375?'dark':'light';
  return {theme, setup:async p=>{
    await p.emulateMedia({reducedMotion:'reduce',forcedColors:width===320?'active':'none',colorScheme:theme});
    await p.addInitScript(({key,original})=>{
      if(!localStorage.getItem(key))localStorage.setItem(key,JSON.stringify(original));
    },{key,original});
  }};
}
const computed=loc=>loc.evaluate(el=>getComputedStyle(el).fontFamily);
const getFocus=p=>p.evaluate(()=>document.activeElement?.dataset.testid||document.activeElement?.className);
const focused=(p,key)=>p.waitForFunction(key=>document.activeElement?.dataset.testid===key,key);


async function renderedFonts(p){
  // Inspect only glyphs rendered by our synthetic page in a disposable context.
  const client=await p.context().newCDPSession(p);
  try {
    await client.send('DOM.enable');
    await client.send('CSS.enable');
    const {root}=await client.send('DOM.getDocument');
    async function rendered(testId) {
      const {nodeId}=await client.send('DOM.querySelector',{nodeId:root.nodeId,selector:'[data-testid="'+testId+'"]'});
      const read=async nodeId=>(await client.send('CSS.getPlatformFontsForNode',{nodeId})).fonts;
      const fonts=await read(nodeId);
      if(!fonts.length && testId==='doris-sql-editor'){
        const {node}=await client.send('DOM.describeNode',{nodeId,depth:-1,pierce:true});
        const backendNodeIds=[];
        function visit(n){
          if(n.nodeType===1)backendNodeIds.push(n.backendNodeId);
          n.children?.forEach(visit);
        }
        node.shadowRoots?.forEach(visit);
        if(backendNodeIds.length){
          const {nodeIds}=await client.send('DOM.pushNodesByBackendIdsToFrontend',{backendNodeIds});
          for(const inner of nodeIds)if(inner)fonts.push(...await read(inner));
        }
      }
      return [...new Set(fonts.filter(f=>f.glyphCount>0).map(f=>f.familyName))];
    }
    return {ui:await rendered('preview-ui'),code:await rendered('preview-code'),editor:await rendered('doris-sql-editor')};
  } finally {await client.detach();}
}

await isolatedReview('r108','/explorer',async visit=>{
  for(const width of [320,375,1366])for(const lang of before?['en']:['zh-TW','zh-CN','en','ja']){
    await visit(width,grants,api,async({p,id,click,mobile,shot})=>{
      const menu=mobile?'mobile-menu-btn':'header-user-menu-btn';
      const open=async(keyboard=false)=>{
        if(keyboard){
          await id(menu).press('Enter');
          await id('font-settings').waitFor();
          await frame();
          for(let i=0;i<8 && await getFocus(p)!=='font-settings';i++)await p.keyboard.press('Tab');
          assert.equal(await getFocus(p),'font-settings');
          await p.keyboard.press('Enter');
        }else{
          await click(id(menu));
          await click(id('font-settings'));
        }
        await focused(p,'font-ui');
        await code.locator('option[value=menlo]:disabled').waitFor({state:'attached'});
      };
      const ui=id('font-ui'),code=id('font-code'),editor=id('doris-sql-editor'),
        sheet=p.locator('.type-sheet'),save=id('font-save'),reset=id('font-reset');
      const frame=()=>p.evaluate(()=>new Promise(r=>requestAnimationFrame(()=>requestAnimationFrame(()=>r()))));
      const store=()=>p.evaluate(key=>JSON.parse(localStorage.getItem(key)),key);
      const values=async()=>({ui:await ui.inputValue(),code:await code.inputValue()});
      const visibleFooter=()=>sheet.evaluate(el=>{
        const clip=el.getBoundingClientRect();
        return [...el.querySelectorAll('footer button')].every(b=>{
          const r=b.getBoundingClientRect();
          return r.bottom+4<=clip.bottom && r.top-4>=clip.top && r.right<=clip.right && r.left>=clip.left;
        });
      });
      const checkEditor=async()=>{
        assert.equal(await editor.inputValue(),sql);
        assert.equal(await computed(editor),await computed(id('preview-code')));
        assert.equal(await computed(id('preview-ui')),await computed(p.locator('body')));
      };
      const picture=async name=>{if(lang==='en'||name==='preview')await shot(name+'-'+lang);};
      await editor.fill(sql);
      await open();
      await frame();
      assert.deepEqual(await values(),original);
      await checkEditor();
      await picture('missing');
      const fonts=await renderedFonts(p);
      const initialFooter=await visibleFooter();
      const sizes=await p.evaluate(()=>['preview-code','doris-sql-editor'].map(k=>getComputedStyle(document.querySelector('[data-testid="'+k+'"]')).fontSize));
      if(lang==='en') console.log(width,lang,fonts,'size',sizes,'footer',initialFooter);
      assert.ok(fonts.code.includes('Consolas') && fonts.editor.includes('Consolas'));
      assert.deepEqual(sizes,before?['14px','13px']:mobile?['16px','16px']:['14px','14px']);
      const ring=async loc=>{
        const ok=await loc.evaluate(el=>{
          const style=getComputedStyle(el);
          const clip=el.closest('footer')?el.closest('.type-sheet'):el.closest('.type-content');
          const r=el.getBoundingClientRect(), rect=clip.getBoundingClientRect();
          const outer=parseFloat(style.outlineWidth)+parseFloat(style.outlineOffset);
          return document.activeElement===el && el.matches(':focus-visible') && style.outlineStyle==='solid'
            && parseFloat(style.outlineWidth)>=(matchMedia('(forced-colors:active)').matches?3:2)
            && r.top-outer>=rect.top && r.bottom+outer<=rect.bottom && r.left-outer>=rect.left && r.right+outer<=rect.right;
        });
        assert.ok(ok,'Unclear focus: '+await getFocus(p));
      };
      if(!before){
        assert.ok(await p.locator('#font-code-fallback').isVisible());
        assert.equal(await code.getAttribute('aria-describedby'),'font-code-fallback');
        assert.deepEqual(fonts.editor.slice().sort(),fonts.code.slice().sort());
        assert.equal(await id('preview-code').textContent(),sql);
      }
      assert.equal(initialFooter,!before || width!==320);
      if(!before){
        assert.ok(await sheet.locator('footer button').evaluateAll(buttons=>buttons.every(b=>b.getBoundingClientRect().height>=44)));
      }
      await p.keyboard.press('Tab');
      assert.equal(await getFocus(p),'font-code');
      const fullSample=async()=>assert.ok(await id('preview-code').evaluate(el=>{
        const viewport=el.closest('.type-content').getBoundingClientRect();
        const sample=el.getBoundingClientRect();
        return sample.bottom<=viewport.bottom && sample.top>=viewport.top;
      }),'Keyboard focus must reveal the SQL sample');
      if(!before){
        await ring(code);
        await fullSample();
      }
      await p.keyboard.press('Tab');
      assert.equal(await getFocus(p),'font-reset');
      await picture('footer');
      if(before && width===320){
        assert.equal(await visibleFooter(),false);
      }
      if(!before){
        await ring(reset);
        for(const button of [id('font-cancel'),save,ui]){
          await p.keyboard.press('Tab');await ring(button);
        }
        await p.keyboard.press('Shift+Tab');await ring(save);
      }
      await p.keyboard.press('Escape');
      await focused(p,menu);
      assert.deepEqual(await store(),original);
      await open(true);
      if(!before)await ring(ui);
      await click(reset);
      await picture('reset');
      assert.deepEqual(await values(),defaults);
      assert.deepEqual(await store(),original);
      await p.keyboard.press('Escape');
      await focused(p,menu);
      await open();
      await ui.selectOption(changed.ui);
      await code.selectOption(changed.code);
      await frame();
      await checkEditor();
      if(!before){
        await code.focus();
        await fullSample();
      }
      await picture('preview');
      assert.deepEqual(await values(),changed);
      assert.deepEqual(await store(),original);
      if(before){
        assert.equal(await id('font-undo-code').count(),0);
        assert.ok(await code.locator('option[value=menlo]').evaluate(e=>e.disabled));
        await click(id('font-cancel'));
        await focused(p,menu);
        assert.deepEqual(await store(),original);
        return;
      }
      const live=await renderedFonts(p);
      assert.ok(live.code.includes('Courier New') && live.editor.includes('Courier New'));
      assert.deepEqual(live.code.slice().sort(),live.editor.slice().sort());
      assert.notDeepEqual(live.ui,fonts.ui);
      assert.match(await computed(p.locator('body')),/Microsoft YaHei/);
      assert.equal(await id('preview-ui').textContent(),'訂單 · 订单 · 注文 · Orders 0123456789');
      assert.ok(await sheet.evaluate(el=>[el,...el.querySelectorAll('button, .type-content, .type-preview, footer')].every(n=>n.scrollWidth<=n.clientWidth+1)));
      await code.focus();
      await p.keyboard.press('Tab');
      await ring(id('font-undo-code'));
      await p.keyboard.press('Enter');
      await focused(p,'font-code');
      assert.deepEqual(await values(),{ui:changed.ui,code:original.code});
      assert.equal((await store()).code,original.code);
      await click(id('font-undo-ui'));
      assert.deepEqual(await values(),original);
      await ui.press('ArrowDown');
      assert.equal(await ui.inputValue(),changed.ui);
      await click(save);
      await focused(p,menu);
      assert.deepEqual(await store(),{ui:changed.ui,code:original.code});
      assert.equal(await editor.inputValue(),sql);
      await open();
      await code.selectOption(changed.code);
      await save.press('Enter');
      await focused(p,menu);
      assert.equal(await editor.inputValue(),sql);
      assert.deepEqual(await store(),changed);
      assert.match(await computed(editor),/Courier New/);
      if(lang==='en')await shot('editor-en',editor);
      await open();
      await click(reset);
      await click(id('font-cancel'));
      await focused(p,menu);
      assert.deepEqual(await store(),changed);
      assert.match(await computed(editor),/Courier New/);
      if(lang==='en'){
        await open();
        await click(reset);
        const other=mobile?1366:375;
        await p.setViewportSize({width:other,height:812});
        await frame();
        await p.keyboard.press('Escape');
        await focused(p,mobile?'header-user-menu-btn':'mobile-menu-btn');
        assert.deepEqual(await store(),changed);
        assert.equal(await editor.inputValue(),sql);
        await p.setViewportSize({width,height:width===320?568:mobile?812:850});
        await frame();
        await open();
        await click(reset);
        await p.evaluate(key=>{
          const original=Storage.prototype.setItem;
          Storage.prototype.setItem=function(k,v){
            if(k===key)throw new DOMException('QA only','QuotaExceededError');
            return original.call(this,k,v);
          };
        },key);
        await click(save);
        await id('font-once').waitFor();
        assert.ok(await visibleFooter());
        await shot('temporary-en');
        await click(id('font-once'));
        await focused(p,menu);
        assert.deepEqual(await store(),changed);
        assert.doesNotMatch(await computed(editor),/Courier New/);
      }
      // Clear only the synthetic draft before reloading the isolated page.
      await editor.fill('');
      await p.reload();
      await editor.waitFor();
      await open();
      assert.deepEqual(await values(),changed);
      await click(reset);
      await click(save);
      await focused(p,menu);
      assert.deepEqual(await store(),defaults);
      assert.doesNotMatch(await computed(editor),/Courier New/);
      assert.deepEqual(await p.evaluate(()=>[localStorage.getItem('bdp-theme'),localStorage.getItem('bdp.console.locale'),
        matchMedia('(prefers-reduced-motion:reduce)').matches,matchMedia('(forced-colors:active)').matches]),
        [options(width).theme,lang,true,width===320]);
      console.log(width,lang,'passed');
    },lang,undefined,options(width));
  }
});
