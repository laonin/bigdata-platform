// Run from platform-ui after the R135 build.
import assert from 'node:assert/strict';
import {isolated} from '../../../platform-ui/tests/ai-isolated.browser.mjs';

process.env.AI_TEST_BUILD='dist';
process.env.AI_TEST_EPHEMERAL='1';
const views=['zh-TW','zh-CN','ja','en'].map(lang=>[lang,375,812]);
const features=Array.from({length:123},(_,id)=>({
  id:id+1,version:1,status:1,featureCode:'fixture_'+id,featureName:'Test metric '+id,
  dimensions:['user_id'],metricType:'MAX',storageType:'HBASE',windowType:'ROLLING',windowSizeSeconds:259200
}));
await isolated('r135','resize',async({page,open,input,send,get,lang,shot})=>{
  await open(({req,ok})=>{assert.equal(req.method(),'GET');return ok([])},11,22,false,{
    permissions:p=>[...p,'tab:features:knowledge','features:knowledge:view'],
    catalog:({path,ok})=>ok(path==='/features'?features:[])
  });
  const unsent='  只保留這段文字\n不傳送  ';
  await input.fill(unsent);
  await get('features-tab-ai').focus();
  await page.keyboard.press('Tab');
  await page.keyboard.press('Tab');
  await page.keyboard.press('Enter');
  await page.locator('#rule-prompt').waitFor();
  const manual=get('features-tab-studio');
  for(const width of [320,375,390,430,479,480,767,768,1366,320]){
    await page.setViewportSize({width,height:812});
    const info=await page.locator('.feature-studio .module-tabs').evaluate(el=>{
      const buttons=Array.from(el.querySelectorAll('button')),last=buttons.at(-1);
      return {overflow:el.scrollWidth-el.clientWidth,labels:buttons.map(b=>b.innerText),
        active:last.ariaPressed==='true',focus:last.matches(':focus-visible'),
        height:el.getBoundingClientRect().height,offset:getComputedStyle(last).outlineOffset};
    });
    assert.equal(info.overflow,0,JSON.stringify(info));
    assert.equal(info.height,width<768?41:39);
    assert.ok(info.active&&info.focus);
    if(width<768)assert.equal(info.offset,'-2px');
    assert.match(info.labels[0],/123/);
    assert.equal(await page.getByRole('button',{name:info.labels[3],exact:true}).and(manual).count(),1);
    assert.equal(info.labels[3].includes('（')||info.labels[3].includes('('),width>=480);
    if(width===320)await shot('manual');
    console.log(lang,width,info.labels.join(' | '),info.height,info.overflow);
  }
  await page.keyboard.press('Shift+Tab');
  await page.keyboard.press('Shift+Tab');
  await page.keyboard.press('Space');
  await send.and(page.locator(':enabled')).waitFor();
  assert.equal(await input.inputValue(),unsent);
  assert.ok(await get('features-tab-ai').evaluate(el=>el.matches(':focus-visible')&&el.ariaPressed==='true'));
  await shot('returned');
},undefined,views);
