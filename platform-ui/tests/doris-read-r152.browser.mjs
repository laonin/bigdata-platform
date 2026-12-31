import assert from 'node:assert/strict';
import {before, isolatedReview} from './isolated-review-site.mjs';

const grants = ['menu:datasources', 'tab:datasources:datasource', 'datasources:datasource:view', 'admin:cluster:view',
  ...['edit','test'].flatMap(action=>['datasources:datasource:'+action,'button:datasources:datasource:'+action])];
const cluster = {id:1,clusterName:'Warehouse',clusterCode:'lab',clusterType:'DORIS',environmentId:1,
  healthStatus:'UP',status:'ACTIVE',physicalClusterId:'lab-152',connectionConfig:{feHost:'fixture.invalid',username:'reader'}};
const asset = {id:15, datasourceType:'DORIS',datasourceName:'Orders',datasourceCode:'orders',environmentId:1,
  environmentCode:'lab',clusterCode:'lab',clusterId:1,status:'ACTIVE',physicalVerified:true,version:1,
  schemaMetadata:{fields:{user_id:'BIGINT'}},candidateDimensions:['user_id'],tableName:'items',
  connectionConfig:{database:'warehouse',tableName:'items'}};
const locales=[
  ['zh-TW','測試連線',/找不到資料表/,/缺少/,/讀取權限/,/不符/,/可讀/],
  ['zh-CN','测试连接',/找不到数据表/,/缺少/,/读取权限/,/不符/,/可读/],
  ['en','Test Connection',/Table not found/,/missing/i,/denied/i,/mismatch/i,/readable/],
  ['ja','接続テスト',/テーブルが見つかりません/,/列が見つかりません/,/読み取り権限/,/一致しません/,/読み取り可能/],
];
const results=['DORIS_TABLE_MISSING','DORIS_COLUMN_MISSING','DORIS_READ_DENIED','DORIS_IDENTITY_MISMATCH','DORIS_FIELDS_READABLE'];
await isolatedReview('r152','/datasources',async visit=>{
  for(const width of [1366,375]) for(const [locale,label,...expected] of locales) {
    if(before && locale!=='zh-TW') continue;
    const calls=[];
    const api=async({path,req,reply})=>{
      if(req.method()==='GET' && path==='/datasources')return reply([asset]);
      if(req.method()==='GET' && path==='/clusters')return reply([cluster]);
      assert.equal(req.method(),'POST');
      assert.equal(path,'/datasources/test-connection');
      calls.push(req.postDataJSON());
      const diagnostic=before?'Doris JDBC connection succeeded':results[calls.length-1];
      return reply({reachable:before||diagnostic==='DORIS_FIELDS_READABLE',endpoint:'fixture.invalid:9030',latencyMs:7,diagnostic});
    };
    await visit(width,grants,api,async({id,click,shot})=>{
      const row=id('asset-row-15');
      await click(row.locator('.asset-title'));
      await click(row.locator('.asset-detail button').first());
      const modal=id('ds-modal-overlay'),probe=modal.getByRole('button',{name:label});
      for(let i=0;i<(before?1:results.length);i++) {
        await click(probe);
        const notice=modal.getByRole('status');
        await notice.getByText(before?/Doris JDBC/:expected[i]).first().waitFor();
        assert.equal(calls.length,i+1);
        assert.equal(calls[i].tableName,'items');
        if(before) assert.equal(calls[i].schemaMetadata.fields,undefined);
        else {
          assert.deepEqual(calls[i].schemaMetadata.fields,{user_id:'BIGINT'});
          assert.deepEqual(calls[i].candidateDimensions,['user_id']);
          assert.doesNotMatch(await notice.innerText(),/DORIS_|JDBC/);
        }
        if(i===0 && locale==='zh-TW') await shot('read',notice);
      }
      await id('ds-table-name-input').fill('changed');
      assert.equal(await modal.getByRole('status').count(),0);
      console.log(locale,width,calls.length,'probes, no saves');
    },locale);
  }
},{ephemeral:true});
