import assert from 'node:assert/strict';
import {isolatedReview,before} from './isolated-review-site.mjs';
import {checkRows} from './hbase-rows.browser.mjs';
import {checkWorkspace} from './hbase-workspace.browser.mjs';

const grants=['menu:explorer','tab:explorer:hbase','explorer:hbase:view'];
await isolatedReview('r104','/explorer',async visit=>{
  for(const check of [checkRows,checkWorkspace]) {
    await visit(1366,grants,async({req,path,reply})=>{
      assert.equal(req.method(),'GET');
      assert.equal(path,'/explorer/clusters');
      await reply({kafka:[],doris:[],hbase:[]});
    },async({p})=>{
      // The original tests install their own HBase routes, then navigate afresh.
      await p.getByTestId('explorer-setup').waitFor();
      await check(p,async()=>{},false,new URL(p.url()).origin);
      console.log(check.name,before?'baseline':'regression','passed');
    });
  }
});
