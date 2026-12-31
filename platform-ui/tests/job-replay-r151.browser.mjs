import assert from 'node:assert/strict';
import {selectionSite} from './selection-site.mjs';

// No real credentials, Kafka offsets, Flink cluster or job submissions.
const site=await selectionSite('r151',{touch:true});
const origin=new URL(site.dest).origin;
const {permissions,data}=site;
permissions.push('menu:jobs','tab:jobs:job','jobs:job:view','jobs:job:launch','button:jobs:job:launch','menu:datasources','tab:datasources:datasource');
data['/clusters']=['FLINK','KAFKA','DORIS'].map((clusterType,i)=>({
  id:i+1,clusterCode:'QA'+i,clusterType,environmentId:2,status:'ACTIVE',clusterName:clusterType,
  healthStatus:'UP',deploymentMode:i===0?'SESSION_REST':undefined
}));
data['/datasources']=['KAFKA','DORIS_SINK'].map((datasourceType,i)=>({
  id:i?5:92,datasourceCode:i?'result':'events',datasourceName:i?'Sink':'Source',
  datasourceType,status:'ACTIVE',environmentId:2,clusterId:i+2,physicalVerified:true,version:1,
  connectionConfig:i?{}:{topic:'events'}
}));
let count=0;
try {
  for (const [locale,gap,changed] of [
    ['zh-TW','留存範圍','核對主題'],['zh-CN','保留范围','核对主题'],['en','retention','review the topic'],['ja','保持範囲','トピック']
  ]) for (const width of [375,1366]) {
    const ctx=await site.setup(locale,width);
    const page=await ctx.newPage();
    const byId=id=>page.getByTestId(id);
    const requests=[];
    const [output,unverified,cluster]={
      'zh-TW':['核對輸出','核對兩端','核對 Flink'],'zh-CN':['核对输出','核对两端','核对 Flink'],
      en:['destination','both assets','Flink cluster'],ja:['出力先を確認','両方を確認','Flink を確認']
    }[locale];
    const cases=[['KAFKA_RETENTION_INSUFFICIENT',gap],['ATTEMPT_SOURCE_MISMATCH',changed],
      ['ATTEMPT_SINK_MISMATCH',output],['DATASOURCE_VERIFICATION_REQUIRED',unverified],['JOB_CLUSTER_MISMATCH',cluster]];
    await page.route(origin+'/api/v1/jobs',r=>{
      if(r.request().method()==='GET')return r.continue();
      requests.push(r.request().postDataJSON());
      return r.fulfill({status:409,json:{success:false,code:cases[requests.length-1]?.[0],message:'RAW_TEST_ERROR'}});
    });
    await page.goto(origin+'/jobs');
    await byId('jobs-new-btn').press('Enter');
    await byId('jobs-flink-cluster-select').selectOption('1');
    for(const id of [92,5])await page.locator('button[aria-pressed]').filter({hasText:'#'+id+' ·'}).press('Space');
    const submit=byId('jobs-submit-launch');
    const reject=page.locator('[data-area=rejected]');
    const original=await page.locator('#job-code').inputValue();
    for (const [i,[code,text]] of cases.entries()) {
      if(i){
        const button=page.locator('button[aria-pressed]').filter({hasText:'#92 ·'});
        await button.press('Space');
        await button.press('Space');
      }
      assert.ok(await submit.isEnabled());
      if(width===375)await submit.tap();else await submit.press('Enter');
      console.log(locale,width,code);
      await page.locator('[data-area=rejected]:focus').waitFor().catch(async e=>{
        console.log({requests:requests.length,focused:await page.locator(':focus').first().evaluate(el=>el.tagName),footer:await page.locator('.job-footer').innerText()});
        throw e;
      });
      const message=await reject.innerText();
      assert.ok(message.includes(text),message);
      assert.ok(!message.includes('RAW_TEST_ERROR'));
      assert.ok(await reject.evaluate(el=>el.getBoundingClientRect().bottom<=innerHeight && el.clientWidth>=el.scrollWidth-1));
      assert.ok(await submit.isDisabled());
      assert.equal(await page.locator('#job-code').inputValue(),original);
      assert.equal(requests.length,i+1);
      assert.equal(requests[i].createOnly,true);
      assert.deepEqual(requests[i].datasourceIds,[92]);
      assert.deepEqual(requests[i].sinkIds,[5]);
      assert.ok(!('confirmWindowWarmupForJobId' in requests[i]));
      if(locale==='zh-TW')await site.screenshot(page,width+'-'+code);
      count++;
    }
    await ctx.close();
  }
  assert.deepEqual(site.errors,[]);
  assert.deepEqual(site.writes,[]);
  console.log({port:site.port,intercepted:count,forwarded:site.writes.length});
} finally {
  await site.browser.close();
  await site.stop();
}
