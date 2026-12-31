import assert from 'node:assert/strict';
import {before,isolatedReview} from './isolated-review-site.mjs';

const grants=['menu:datasources','tab:datasources:datasource','datasources:datasource:view','admin:cluster:view',
  ...['edit','delete'].flatMap(action=>['datasources:datasource:'+action,'button:datasources:datasource:'+action])];
const cluster={id:1,clusterName:'Lab',clusterCode:'lab',clusterType:'KAFKA',environmentId:1,
  healthStatus:'UP',status:'ACTIVE',physicalClusterId:'lab-154',connectionConfig:{bootstrapServers:'fixture.invalid:9092'}};
const asset={id:15,datasourceType:'KAFKA',datasourceName:'Orders',datasourceCode:'orders',environmentId:1,
  environmentCode:'lab',clusterCode:'lab',clusterId:1,status:'ACTIVE',physicalVerified:true,version:3,
  schemaMetadata:{fields:{user_id:'BIGINT'},tableName:'orders_src'},candidateDimensions:['user_id'],tableName:'topic_a',
  eventFormat:'canal-json',connectionConfig:{topic:'topic_a'}};
const latest={...asset,version:4,tableName:'topic_new',connectionConfig:{topic:'topic_new'},
  discriminatorField:'kind',eventFormat:'flat-json',schemaMetadata:{...asset.schemaMetadata,fields:{customer_id:'STRING'}},
  candidateDimensions:['customer_id']};

await isolatedReview('r154','/datasources',async visit=>{
  for(const width of [1366,375]) for(const locale of ['zh-TW','zh-CN','en','ja']) {
    if(before && locale!=='zh-TW')continue;
    let reads=0;
    const calls=[];
    const api=async({path,req,reply})=>{
      assert.equal(req.method(),'GET');
      if(path==='/datasources')return reply([++reads===1?asset:latest]);
      if(path==='/clusters')return reply([cluster]);
      throw Error('Unexpected route '+path);
    };
    await visit(width,grants,api,async({p,id,click,shot})=>{
      await p.route('**/api/v1/datasources/15',async route=>{
        const req=route.request();
        if(req.method()!=='PUT'||new URL(req.url()).origin!==new URL(p.url()).origin)
          return route.abort();
        const payload=req.postDataJSON();
        calls.push(payload);
        if(!before && calls.length===1)return route.fulfill({status:409,json:{
          success:false,code:'DATASOURCE_VERSION_CONFLICT',message:'DO_NOT_RENDER_154'}});
        return route.fulfill({json:{success:true,data:{...latest,...payload,version:5}}});
      });
      const row=id('asset-row-15');
      await click(row.locator('.asset-title'));
      await click(row.locator('.asset-detail button').first());
      const modal=id('ds-modal-overlay'),save=id('ds-modal-save');
      const name=modal.locator('input[value="Orders"]');
      await name.fill('Local 154');
      if(before)await shot('copy',save);
      await click(save);
      if(before){
        await modal.waitFor({state:'hidden'});
        assert.equal(calls[0].expectedVersion,undefined);
        assert.equal(calls[0].connectionConfig.topic,'topic_a');
        return;
      }
      const compare=id('ds-conflict-compare'), use=id('ds-conflict-replace');
      await compare.waitFor();
      assert.ok(await save.isDisabled());
      assert.equal(calls[0].expectedVersion,3);
      assert.equal(await modal.locator('input[value="Local 154"]').count(),1);
      assert.doesNotMatch(await modal.innerText(),/DO_NOT_RENDER/);
      await compare.focus();await compare.press('Enter');
      await use.waitFor();
      assert.match(await id('ds-conflict').innerText(),/topic_new/);
      assert.equal(await modal.locator('input[value="topic_a"]').count(),1);
      assert.equal(calls.length,1);
      if(locale==='zh-TW')await shot('copy',use);
      await click(use);
      assert.equal(calls.length,1);
      assert.equal(await modal.locator('input[value="topic_new"]').count(),1);
      await name.fill('Rechecked');
      await click(save);
      await modal.waitFor({state:'hidden'});
      assert.equal(calls.length,2);
      assert.equal(calls[1].expectedVersion,4);
      assert.equal(calls[1].connectionConfig.topic,'topic_new');
      assert.equal(calls[1].eventFormat,'flat-json');
      assert.deepEqual(calls[1].schemaMetadata,latest.schemaMetadata);
      console.log(width,locale,'stale blocked, latest reviewed, explicit rename');
    },locale);
    if(before)continue;
    const doris={...asset,datasourceType:'DORIS',tableName:'orders',connectionConfig:{database:'warehouse'}};
    await visit(width,grants,async({path,req,reply})=>{
      assert.equal(req.method(),'GET');
      if(path==='/datasources')return reply([doris]);
      if(path==='/clusters')return reply([{...cluster,clusterType:'DORIS'}]);
      throw Error('Unexpected route '+path);
    },async({p,id,click,shot})=>{
      let requests=0;
      await p.route('**/api/v1/datasources/15',async route=>{
        const req=route.request();
        if(req.method()!=='DELETE'||new URL(req.url()).origin!==new URL(p.url()).origin)
          return route.abort();
        requests++;
        return route.fulfill({status:409,json:{success:false,code:'DATASOURCE_OFFLINE_PUBLISHED',message:'DO_NOT_RENDER_154'}});
      });
      const row=id('asset-row-15');
      await click(row.locator('.asset-title'));
      await click(row.getByRole('button',{name:/^(刪除|删除|削除|Delete)$/}));
      await click(id('confirm-dialog-confirm'));
      const reason=id('confirm-dialog-overlay').getByRole('alert');
      await reason.waitFor();
      assert.match(await reason.innerText(),/暫停|暂停|Pausing|一時停止/);
      assert.ok(await id('confirm-dialog-confirm').isDisabled());
      if(locale==='zh-TW')await shot('publication',reason);
      await click(id('confirm-dialog-cancel'));
      assert.equal(requests,1);
      console.log(width,locale,'published binding protected');
    },locale);
  }
},{ephemeral:true});
