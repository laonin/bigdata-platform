import assert from 'node:assert/strict';
import {before,isolatedReview} from './isolated-review-site.mjs';

const grants=['menu:admin','tab:admin:audit','admin:audit:view'];
const rows=[
  ['cancel','OFFLINE_BATCH','CANCEL','7','HTTP 200'],
  ['admit','OFFLINE_BATCH','SUBMIT','7','HTTP 200 count=1 task=21@v4'],
  ['preview','OFFLINE_BATCH','PREVIEW',null,'HTTP 200 count=1 task=21@v4'],
  ['publish','OFFLINE_TASK','PUBLISH','21','HTTP 200 version=4'],
].map(([requestId,resourceType,action,resourceId,detailMessage],index)=>({
  id:4-index,requestId:'r163-'+requestId,resourceType:before?'OFFLINE_TASK':resourceType,
  action:before && (action==='SUBMIT'||action==='PREVIEW')?'CREATE':action, resourceId,
  detailMessage:before?'HTTP 200':detailMessage,createdAt:'2026-12-30T03:09:4'+(8-index)+'.000Z',
  actorUsername:'audit163',environmentCode:'lab',outcome:'SUCCESS',changedFieldsJson:'[]'
}));

await isolatedReview('r163','/admin',async visit=>{
  for (const width of [1366,375])for(const locale of ['zh-TW','zh-CN','en','ja']) {
    if(before&&locale!=='zh-TW')continue;
    const routes=[];
    const api=async({path,url,req,reply})=>{
      assert.equal(req.method(),'GET');
      assert.equal(path,'/audit-logs');
      const resource=url.searchParams.get('resourceType');
      routes.push(resource);
      return reply(rows.filter(row=>!resource||row.resourceType===resource));
    };
    await visit(width,grants,api,async({id,click,shot,p})=>{
      const panel=id('admin-audit-panel'),filter=p.locator('#audit-resource');
      const row=action=>panel.getByRole('button').filter({hasText:action});
      await row('PUBLISH').waitFor();
      if(before) {
        assert.equal(await row('CREATE').count(),2);
        assert.equal(await filter.locator('option[value=OFFLINE_BATCH]').count(),0);
        await shot('events',row('CREATE').first());
        return;
      }
      const names={'zh-TW':'提交補算','zh-CN':'提交补算',en:'Submit backfill',ja:'バックフィルの申請'};
      assert.ok((await row('SUBMIT').innerText()).includes(names[locale]));
      await click(row('SUBMIT'));
      await panel.getByText(/task=21@v4/).waitFor();
      if(locale==='zh-TW')await shot('events',row('SUBMIT'));
      await filter.selectOption('OFFLINE_BATCH');
      await row('PUBLISH').waitFor({state:'hidden'});
      await row('CANCEL').waitFor();
      assert.equal(await row('PREVIEW').count(),1);
      assert.match(await row('SUBMIT').innerText(),/OFFLINE_BATCH:7/);
      await filter.selectOption('OFFLINE_TASK');
      await row('PUBLISH').waitFor();
      await row('PUBLISH').press('Enter');
      await panel.getByText(/version=4/).waitFor();
      assert.equal(await row('SUBMIT').count(),0);
      assert.deepEqual(routes.slice(-2),['OFFLINE_BATCH','OFFLINE_TASK']);
      console.log(width,locale,'inspect, filter and expand OK');
    },locale);
  }
},{ephemeral:true});
