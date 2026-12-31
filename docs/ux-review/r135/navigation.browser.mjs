// From platform-ui, with a local build in dist and Playwright available via NODE_PATH.
import assert from 'node:assert/strict';
import {createRequire} from 'node:module';
import {mkdir,writeFile,readFile} from 'node:fs/promises';
import {startIsolatedUi} from '../../../platform-ui/tests/ai-isolated.browser.mjs';

const {chromium}=createRequire(import.meta.url)('playwright');
const phase=process.argv[2],after=phase==='after';
assert.ok(after||phase==='before');
process.env.AI_TEST_EPHEMERAL='1';
const out='../target/r135/';
await mkdir(out,{recursive:true});
const baseline=after?JSON.parse(await readFile(out+'before.json','utf8')):{};
const site=await startIsolatedUi('dist',phase);
const results={};
let browser;
try{
  assert.ok(!['18080','18123'].includes(new URL(site.origin).port));
  browser=await chromium.launch({executablePath:process.env.R72_CHROME||'C:/Program Files/Google/Chrome/Application/chrome.exe',
    args:['--disable-background-networking','--disable-component-update','--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1']});
  for(const [width,height] of [[375,812],[320,568],[1366,768]]){
    for(const lang of ['zh-TW','en','ja','zh-CN']){
      for(const role of ['full','noKB','reader','noAI']){
        const key=[lang,width,role].join('-');
        const page=await browser.newPage({viewport:{width,height},hasTouch:width<768,serviceWorkers:'block'});
        page.setDefaultTimeout(6000);
        const errors=[],writes=[];
        page.on('pageerror',e=>errors.push(e.message));
        const get=id=>page.getByTestId(id),tab=id=>get('features-tab-'+id);
        const activate=el=>width<768?el.tap():el.click();
        const shot=async name=>page.screenshot({path:out+phase+'-'+key+'-'+name+'.png'});
        const reader=role==='reader',ai=role!=='noAI',kb=role!=='noKB';
        const ids=['registry',...(ai?['ai']:[]),...(kb?['knowledge']:[]),'studio'];
        const permissions=['menu:features','tab:features:feature','features:feature:view','datasources:datasource:view'];
        if(ai)permissions.push('tab:features:ai','features:ai:view');
        if(kb)permissions.push('tab:features:knowledge','features:knowledge:view');
        if(!reader){
          permissions.push('features:feature:draft','button:features:feature:draft');
          if(ai)permissions.push('features:ai:dialogue','button:features:ai:dialogue');
        }
        const long='synthetic_feature_for_daily_maximum_'.repeat(4);
        const catalog=role==='full'?[]:[{id:91,featureName:long,featureCode:'qa_metric',status:1,version:1,
          dimensions:['user_id'],metricType:'MAX',storageType:'HBASE',windowType:'ROLLING',windowSizeSeconds:259200}];
        const fixtures={
          '/auth/me':{id:1,username:'r135',role:'ADMIN',permissions},
          '/environments':[{id:1,envCode:'default',envName:'Test',status:'ACTIVE'}],
          '/features':catalog,
          '/datasources':[
            {id:11,datasourceCode:role==='full'?'kafka_fin_ledger_rt':long,datasourceType:'KAFKA',candidateDimensions:['user_id']},
            {id:22,datasourceCode:'qa_sink',datasourceType:'HBASE_SINK',tableName:'bdp_rt_feature_store'}
          ].map(v=>({...v,status:'ACTIVE',physicalVerified:true})),
          '/ai/status':{environmentId:1,enabled:false,reachable:false,modelAvailable:false,localOnly:true}
        };
        await page.route('**/*',route=>{
          const req=route.request(),url=new URL(req.url());
          if(req.method()!=='GET'){writes.push(url.pathname);return route.abort()}
          if(url.origin!==site.origin)return route.abort();
          if(url.pathname==='/features'||url.pathname.startsWith('/assets/'))return route.continue();
          return route.fulfill({json:{success:true,data:fixtures[url.pathname.replace(/^\/api\/v1/,'')]??[]}});
        });
        await page.addInitScript(l=>localStorage.setItem('bdp.console.locale',l),lang);
        async function measure(active,keyboard=false){
          await tab(active).and(page.locator('[aria-pressed=true]')).waitFor();
          const row=await page.locator('.feature-studio .module-tabs').evaluate(el=>{
            const rect=el.getBoundingClientRect();
            return {width:el.clientWidth,overflow:el.scrollWidth-el.clientWidth,height:rect.height,
              buttons:Array.from(el.querySelectorAll('button'),b=>{
                const box=b.getBoundingClientRect(),css=getComputedStyle(b);
                const range=document.createRange();range.selectNodeContents(b);
                const text=range.getBoundingClientRect();
                const hit=b.contains(document.elementFromPoint(box.x+box.width/2,box.y+box.height/2));
                return {id:b.dataset.testid.slice(13),active:b.ariaPressed==='true',label:b.innerText,
                  x:box.x,w:box.width,h:box.height,font:css.fontSize,
                  fits:box.left>=rect.left-0.5&&box.right<=rect.right+0.5&&text.left>=box.left-0.5&&text.right<=box.right+0.5&&
                    text.top>=box.top-0.5&&text.bottom<=box.bottom+0.5&&hit,
                  focused:b.matches(':focus-visible')&&css.outlineStyle!=='none'&&parseFloat(css.outlineWidth)>0};
              })};
          });
          assert.deepEqual(row.buttons.map(b=>b.id),ids);
          assert.deepEqual(row.buttons.filter(b=>b.active).map(b=>b.id),[active]);
          if(keyboard)assert.ok(row.buttons.find(b=>b.active).focused,'keyboard focus '+active);
          if(after){
            assert.equal(row.overflow,0);
            assert.ok(row.buttons.every(b=>b.fits&&b.w>=40&&b.h>=(width<768?40:38)),JSON.stringify(row));
          }
          return row;
        }
        const visible=async id=>assert.ok(await get(id).evaluate(el=>{
          const b=el.getBoundingClientRect();
          return b.top>=0&&b.bottom<=innerHeight&&b.left>=0&&b.right<=innerWidth&&
            el.contains(document.elementFromPoint(b.x+b.width/2,b.y+b.height/2));
        }),id);
        try{
          await page.goto(site.origin+'/features');
          const initial=await measure('registry');
          if(catalog.length)await get('feature-card-91').getByText(long,{exact:true}).waitFor();
          const target=ai?'ai':'knowledge';
          await activate(tab(target));
          const canType=ai&&!reader;
          const note='  最近3天用戶出金的最大折U金額\n保留未送文字  ';
          if(canType){
            await get('ai-input').fill(note);
            await get('ai-binding').waitFor();
            await get('ai-send-btn').and(page.locator(':enabled')).waitFor();
          }
          const row=await measure(target);
          const heights=async()=>page.locator('.ai-session,.ai-stream,.ai-compose').evaluateAll(els=>els.map(el=>el.clientHeight));
          const sizes=canType?await heights():[];
          if(canType)for(const id of ['ai-input','ai-send-btn','ai-history-btn','ai-new-chat-btn','ai-binding'])await visible(id);
          if(role==='full'||(width===320&&lang==='en'))await shot('input');
          await activate(tab('studio'));
          await measure('studio');
          await activate(tab(target));
          const back=await measure(target);
          if(canType)assert.equal(await get('ai-input').inputValue(),note);
          await tab('registry').focus();
          for(const id of ids.slice(1)){
            await page.keyboard.press('Tab');
            assert.equal(await page.locator(':focus').getAttribute('data-testid'),'features-tab-'+id);
            await page.keyboard.press('Enter');
            await measure(id,true);
          }
          if(role==='full')await shot('studio');
          for(const id of ids.slice(ids.indexOf(target),-1).reverse()){
            await page.keyboard.press('Shift+Tab');
            await page.keyboard.press('Space');
            await measure(id,true);
          }
          if(canType){
            assert.equal(await get('ai-input').inputValue(),note);
            assert.deepEqual(await heights(),sizes);
            await visible('ai-send-btn');
          }
          if(role==='full')await shot('return');
          assert.deepEqual(writes,[]);
          assert.deepEqual(errors,[]);
          assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
          const record={height,initial,row,back,sizes};
          if(after){
            const prev=baseline[key];
            assert.equal(row.height,prev.row.height);
            assert.deepEqual(row.buttons.map(b=>b.font),prev.row.buttons.map(b=>b.font));
            assert.deepEqual(sizes,prev.sizes);
            if(width>=768)assert.deepEqual(record,prev);
          }
          results[key]=record;
          console.log(key,row.width,row.overflow,row.buttons.map(b=>b.fits?'+':'-').join(''),sizes,'PASS');
        }catch(e){console.error(key,errors,writes);await shot('failure');throw e}
        finally{await page.close()}
      }
    }
  }
  await writeFile(out+phase+'.json',JSON.stringify(results,null,2));
}finally{await browser?.close();site.close()}
