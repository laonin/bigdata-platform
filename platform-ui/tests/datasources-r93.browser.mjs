import assert from 'node:assert/strict';
import {before,isolatedReview,latch} from './isolated-review-site.mjs';

const grants=['menu:datasources','tab:datasources:datasource','datasources:datasource:view','admin:cluster:view'];
const editor=['edit','test'].flatMap(x=>['datasources:datasource:'+x,'button:datasources:datasource:'+x]);
const clusters=['UP','DOWN'].map((healthStatus,i)=>({
  id:i+1,clusterName:i?'West':'East',clusterCode:i?'west':'east',clusterType:'KAFKA',
  environmentId:1,healthStatus,status:'ACTIVE',physicalClusterId:'lab-'+i,
  connectionConfig:{bootstrapServers:'fixture.invalid:1'}
}));
const assets=clusters.map((c,i)=>({id:11+i,datasourceName:i?'Audit':'Events',datasourceCode:i?'audit':'events',
  datasourceType:'KAFKA',environmentId:1,environmentCode:'lab',clusterCode:c.clusterCode,clusterId:c.id,
  status:i?'ACTIVE':'PENDING_VERIFICATION',physicalVerified:!!i,version:1,eventFormat:'flat-json',
  schemaMetadata:{fields:i?{event_id:'STRING'}:{}},candidateDimensions:[],tableName:i?'audit_events':'events',
  connectionConfig:{topic:i?'audit_events':'events'}}));

await isolatedReview('r93','/datasources',async visit=>{
  for(const width of [1366,375]) {
    const calls=[];
    const started=latch(),release=latch(),returned=latch();
    const api=async({path,req,reply})=>{
      if(req.method()==='GET' && path==='/datasources')return reply(assets);
      if(req.method()==='GET' && path==='/clusters')return reply(clusters);
      assert.equal(req.method(),'POST');
      assert.equal(path,'/datasources/test-connection');
      calls.push(req.postDataJSON().clusterId);
      const num=calls.length;
      if(num===2){started.release();await release.wait;}
      await reply({reachable:num!==3,endpoint:'fixture-'+num,latencyMs:7,diagnostic:num===3?'No route':'TCP OK'});
      if(num===2)returned.release();
    };
    await visit(width,[...grants,...editor],api,async({p,id,click,shot})=>{
      const first=id('asset-row-11'),second=id('asset-row-12');
      await click(first.locator('.asset-title'));
      const details=first.locator('.asset-detail');
      const checks=id('asset-checks-11');
      assert.equal(await checks.count(),before?0:1);
      if(!before) {
        assert.equal(await checks.locator('dt').count(),4);
        assert.match(await checks.innerText(),/正常[\s\S]*未確認[\s\S]*未提供[\s\S]*無.*瀏覽/);
      }
      await shot('list',details);
      await click(second.locator('.asset-title'));
      if(!before)assert.match(await id('asset-checks-12').innerText(),/座標[\s\S]*未確認[\s\S]*已登記[\s\S]*未核對/);
      await click(first.locator('.asset-title'));
      await click(details.locator('button').first());
      const modal=id('ds-modal-overlay'), probe=modal.getByRole('button',{name:'測試連線'});
      const select=id('ds-cluster-select');
      await click(probe);
      await modal.getByText(/fixture-1/).waitFor();
      if(!before)assert.match(await id('probe-scope').innerText(),/不代表/);
      await select.selectOption('2');
      assert.equal(await modal.getByText(/fixture-1/).count(),before?1:0);
      if(before)await shot('stale',probe);
      await click(probe);
      await started.wait;
      await select.selectOption('1');
      release.release();
      await returned.wait;
      await probe.waitFor();
      await p.evaluate(()=>new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(()=>resolve()))));
      assert.equal(await modal.getByText(/fixture-2/).count(),before?1:0);
      if(!before){
        await click(probe);
        await modal.getByText(/fixture-3/).waitFor();
        await click(probe);
        await modal.getByText(/fixture-4/).waitFor();
        await shot('probe',id('probe-scope'));
        await select.selectOption('2');
        assert.equal(await id('probe-scope').count(),0);
        await shot('changed',probe);
      }
      assert.deepEqual(calls,before?[1,2]:[1,2,1,1]);
    });
    if(!before) {
      const readOnly=[...grants,'menu:explorer','tab:explorer:kafka','explorer:kafka:view',
        'menu:scheduler','tab:scheduler:task','scheduler:task:view','scheduler:task:create','button:scheduler:task:create'];
      const doris={...assets[1],id:13,datasourceType:'DORIS',datasourceName:'Reports',datasourceCode:'reports',
        clusterId:3,clusterCode:'reports',tableName:'sessions',connectionConfig:{database:'lab'}};
      const fixtures=async args=>{
        if(args.req.method()!=='GET')throw Error('Unexpected write');
        if(args.path==='/clusters')return args.reply([...clusters,{...clusters[0],id:3,clusterType:'DORIS',clusterCode:'reports'}]);
        if(args.path==='/datasources')return args.reply([{...assets[1],clusterCode:'other'},doris,
          {...doris,id:14,physicalVerified:false,catalogIssue:'DORIS_USERNAME_REQUIRED'}]);
        if(args.path==='/offline-tasks/sources')return args.reply([{id:13,name:'reports',type:'DORIS_SQL',
          database:'lab',physicalClusterId:'lab-0',cluster:'reports',availability:'MAPPED'}]);
        return api(args);
      };
      await visit(width,readOnly,fixtures,async({id,click,shot})=>{
        await click(id('asset-row-12').locator('.asset-title'));
        assert.match(await id('asset-checks-12').innerText(),/未知[\s\S]*可開啟瀏覽頁.*讀寫未確認/);
        assert.equal(await id('ds-add-btn').count(),0);
        const row=id('asset-row-13');
        await row.locator('.asset-start').waitFor();
        await click(row.locator('.asset-title'));
        assert.match(await row.innerText(),/執行端已映射[\s\S]*已登記型別，未核對實體/);
        await shot('worker',id('asset-checks-13'));
        await click(id('asset-row-14').locator('.asset-title'));
        assert.equal(await id('asset-row-14').locator('.asset-start').count(),0);
        assert.match(await id('asset-checks-14').innerText(),/未知/);
      });
    }
    console.log(width,before?'reproduced stale probe and missing checks':'diagnostics, stale probe, retry passed',calls);
  }
});
