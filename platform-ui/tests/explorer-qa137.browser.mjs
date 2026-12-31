import assert from 'node:assert/strict';
import {isolatedReview,latch} from './isolated-review-site.mjs';

assert.equal(process.argv[2],'after','Use the isolated dist build');
const round='independent-qa137-explorer';
const widths=[1366,375];
const failures=[];
const check=(width,name,ok)=>{
  console.log(width,ok?'PASS':'FAIL',name);
  if(!ok)failures.push(width+' '+name);
};
const envs=['qa_a','qa_b'].map((envCode,i)=>({id:i+1,envCode,envName:envCode,defaultEnv:!i,status:'ACTIVE'}));
const grants=['menu:explorer','tab:explorer:kafka','explorer:kafka:view','tab:explorer:hbase','explorer:hbase:view',
  'tab:explorer:doris','explorer:doris:view','explorer:doris:sql','button:explorer:doris:sql'];
const topics=['deposits','withdrawals'].map(name=>({name,partitionCount:1,replicationFactor:1,messageCount:1,internal:false}));
const decoded=text=>({text,format:'TEXT',truncated:false,originalBytes:text.length});
// Bound fixture handshakes so a missing request fails instead of hanging the run.
async function waitForGate(gate){
  let timer;
  try{
    await Promise.race([gate.wait,new Promise((_,reject)=>{
      timer=setTimeout(()=>reject(new Error('Timed out awaiting synthetic response')),12000);
    })]);
  }finally{clearTimeout(timer)}
}
const dismiss=async p=>{
  while(await p.locator('.toast-enter button').count())await p.locator('.toast-enter button').first().click();
};
const tick=p=>p.evaluate(()=>new Promise(r=>requestAnimationFrame(()=>requestAnimationFrame(()=>r()))));
await isolatedReview(round,'/explorer',async visit=>{
  for(const width of widths){
    let mode='ok';
    const delayed=latch(),release=latch(),done=latch();
    const api=async({req,path,reply,url})=>{
      const env=req.headers()['x-bdp-environment'];
      const [, ,engine,cluster,,name]=path.split('/');
      if(engine==='doris' && path.endsWith('/sql')){
        assert.equal(req.method(),'POST');
        const {sql,database}=req.postDataJSON();
        assert.equal(sql,'SELECT amount FROM totals');
        if(mode==='wrong-db')assert.equal(database,'books');
        const reported=mode==='wrong-db'?'ledger':database;
        console.log(width,'Doris',mode,env,cluster,database,'=>',reported);
        return reply({database:reported,statementType:'SELECT',elapsedMs:6,columns:['amount'],
          rows:[{amount:reported==='ledger'?'900':'15'}],rowCount:1,truncated:false},mode==='503'?503:200);
      }
      assert.equal(req.method(),'GET');
      if(path==='/explorer/clusters')return reply({
        kafka:['east','west'].map(id=>({id,name:id,bootstrapServers:'fixture.invalid:1'})),doris:[{id:'east',name:'East',feHost:'fixture.invalid',queryPort:1,source:'QA',defaultDatabase:'ledger'}],
        hbase:[{id:'east',name:'East',zkQuorum:'fixture.invalid',zkPort:1,source:'QA'}]});
      if(engine==='kafka'){
        if(path.endsWith('/overview'))return reply({brokers:[],totalTopics:2,totalPartitions:2});
        if(path.endsWith('/topics'))return reply(topics);
        const topic=topics.find(t=>t.name===name);
        assert.ok(topic,path);
        if(!path.endsWith('/messages'))return reply({...topic,partitions:[{partition:0,earliestOffset:7,latestOffset:8,
          leader:1,replicas:[1],isr:[1],messageCount:1}],configs:[],consumerGroups:[]});
        const scenario=mode;
        if(scenario==='503'){console.log(width,'Kafka 503',env,cluster,name);return reply(null,503)}
        const old=scenario==='wrong-topic'||scenario==='wrong-item';
        const envelope=scenario==='wrong-topic'?'deposits':name;
        const item=old?'deposits':name;
        const text=old?'CREDIT_900':scenario==='delay'?'LATE_500':env+'_'+cluster+'_'+(name==='withdrawals'?'DEBIT_15':'CREDIT_900');
        const response={topic:envelope,partition:Number(url.searchParams.get('partition')),seek:url.searchParams.get('seek'),
          messages:[{topic:item,partition:0,offset:7,timestamp:1700000000000,timestampType:'CREATE_TIME',headers:{},
          key:decoded('account_7'),value:decoded(text)}],scannedCount:1,truncated:false,elapsedMs:1};
        console.log(width,'Kafka',scenario,env,cluster,name,'=>',envelope,item,text);
        if(scenario==='delay'){delayed.release();await waitForGate(release)}
        await reply(response);
        if(scenario==='delay')done.release();
        return;
      }
      if(engine==='hbase'){
        const tables=['credits','debits'].map(name=>({name,enabled:true,columnFamilies:['info'],regionCount:1}));
        if(path.endsWith('/namespaces'))return reply([{name:'default'}]);
        if(path.endsWith('/tables'))return reply(tables);
        const table=tables.find(t=>t.name===name);
        assert.ok(table,path);
        if(path.endsWith('/rows')){
          const actual=mode==='wrong-table'?'credits':name;
          console.log(width,'HBase',mode,name,'=>',actual);
          return reply({table:actual,columns:[],rows:[{rowkey:actual==='credits'?'CREDIT_900':'DEBIT_15',rowkeyBinary:false,cells:{}}],
            elapsedMs:3,hasMore:false},mode==='503'?503:200);
        }
        return reply(table);
      }
      if(engine==='doris'){
        if(path.endsWith('/databases'))return reply(['ledger','books'].map(name=>({name,system:false})));
        if(path.endsWith('/tables'))return reply([]);
      }
      assert.fail(path);
    };
    await visit(width,grants,api,async({p,id,click,shot})=>{
      const list=id('kafka-messages-list'),fetch=id('kafka-fetch-messages-btn');
      const shown=text=>list.filter({hasText:text}).waitFor();
      const read=async scenario=>{
        mode=scenario;
        const result=p.waitForResponse(r=>r.url().includes('/withdrawals/messages?'));
        await click(fetch);
        const response=await result;
        assert.equal(response.status(),scenario==='503'?503:200);
        await response.finished();
        await tick(p);
      };
      await shown('qa_a_east_CREDIT_900');
      mode='delay';
      await click(fetch);
      await waitForGate(delayed);
      mode='ok';
      await click(id('kafka-topic-withdrawals'));
      await shown('qa_a_east_DEBIT_15');
      const late=p.waitForResponse(r=>r.url().includes('/deposits/messages?'));
      release.release();
      await (await late).finished();
      await waitForGate(done);
      await tick(p);
      assert.match(await list.innerText(),/DEBIT_15/);
      await shot('kafka-normal',list);
      for(const scenario of ['wrong-topic','wrong-item']){
        await read(scenario);
        await shot('kafka-'+scenario,fetch);
        check(width,'Kafka '+scenario+' must not show deposit as withdrawal',!(await p.locator('body').innerText()).includes('CREDIT_900'));
      }
      await read('503');
      await p.locator('[data-testid=kafka-budget] + [role=alert]').waitFor();
      assert.equal(await list.count(),0);
      await read('ok');
      await shown('qa_a_east_DEBIT_15');
      await id('explorer-kafka-cluster-select').selectOption('west');
      await shown('qa_a_west_CREDIT_900');
      await id('header-env-switcher').selectOption('qa_b');
      await shown('qa_b_east_CREDIT_900');
      assert.doesNotMatch(await list.innerText(),/qa_a|LATE/);
      console.log(width,'PASS Kafka late arrival, 503, retry, cluster and environment');
      await dismiss(p);
      await click(id('explorer-tab-hbase'));
      const grid=id('hbase-rows-grid'),search=id('hbase-search');
      await grid.filter({hasText:'CREDIT_900'}).waitFor();
      if(width===375)await click(id('hb-catalog'));
      mode='wrong-table';
      await click(id('hbase-table-debits'));
      await p.getByText(/回應與所選資料表不符/).waitFor();
      assert.equal(await grid.locator('tbody tr').count(),0);
      assert.doesNotMatch(await grid.innerText(),/CREDIT_900|DEBIT_15/);
      await shot('hbase-guard',search);
      mode='503';
      await click(search);
      await p.getByText(/回應與所選資料表不符/).waitFor({state:'detached'});
      await p.waitForFunction(()=>!document.querySelector('[data-testid=hbase-search]').disabled);
      assert.equal(await grid.locator('tbody tr').count(),0);
      assert.doesNotMatch(await grid.innerText(),/CREDIT_900|DEBIT_15/);
      mode='ok';
      await click(search);
      await grid.filter({hasText:'DEBIT_15'}).waitFor();
      await dismiss(p);
      await shot('hbase-retry',grid);
      console.log(width,'PASS HBase table change, wrong table rejected, 503 and retry');

      await click(id('explorer-tab-doris'));
      const editor=id('doris-sql-editor'),db=id('doris-database-select'),run=id('doris-sql-run-btn');
      const result=id('doris-sql-result'),banner=id('doris-executed-sql-banner');
      await db.locator('option[value=books]').waitFor({state:'attached'});
      await editor.fill('SELECT amount FROM totals');
      const submit=async scenario=>{
        mode=scenario;
        const sent=p.waitForResponse(r=>r.url().endsWith('/doris/east/sql'));
        await click(run);
        const response=await sent;
        assert.equal(response.status(),scenario==='503'?503:200);
        await response.finished();
        await id('doris-pending-query').waitFor({state:'detached'});
        await tick(p);
      };
      await submit('ok');
      await result.filter({hasText:'900'}).waitFor();
      if(width===375)await click(p.locator('.catalog-toggle'));
      await db.selectOption('books');
      if(width===375)await click(p.locator('.catalog-toggle'));
      assert.equal(await result.count(),0);
      assert.ok(await run.isDisabled());
      await click(p.locator('.query-switch[role=alert] button'));
      await submit('ok');
      assert.match(await banner.innerText(),/qa_b \/ east \/ books/);
      assert.ok((await result.getByText('15',{exact:true}).count())>0);
      await shot('doris-normal',banner);
      await submit('wrong-db');
      await shot('doris-wrong-db',await banner.isVisible()?banner:run);
      if(await banner.isVisible())console.log(width,'Doris visible', (await result.innerText()).replaceAll('\n',' '));
      check(width,'Doris books must not display ledger 900 as current result',!await result.getByText('900',{exact:true}).count());
      await submit('503');
      await id('doris-sql-error').waitFor();
      assert.equal(await result.count(),0);
      await submit('ok');
      await result.getByText('15',{exact:true}).first().waitFor();
      assert.equal(await id('doris-sql-error').count(),0);
      console.log(width,'PASS Doris database change, explicit rebind, 503, retry');
    },'zh-TW',envs);
  }
},{ephemeral:true});
const manage=['menu:datasources','tab:datasources:datasource','datasources:datasource:view','admin:cluster:view'];
await isolatedReview(round,'/datasources',async visit=>{
  for(const width of widths){
    let mode='ok';
    const pending=latch(),resume=latch(),released=latch();
    const asset=(code,caption)=>({
      id:code==='qa_a'?71:72,datasourceName:caption,datasourceCode:caption,datasourceType:'KAFKA',
      environmentCode:code,environmentId:code==='qa_a'?1:2,clusterId:code==='qa_a'?11:12,clusterCode:code+'_broker',
      version:1,status:'ACTIVE',physicalVerified:true,eventFormat:'flat-json',schemaMetadata:{fields:{amount:'LONG'}},
      candidateDimensions:['amount'],tableName:caption,connectionConfig:{topic:caption}
    });
    const api=async({path,req,reply})=>{
      assert.equal(req.method(),'GET');
      const env=req.headers()['x-bdp-environment'];
      if(path==='/clusters')return reply([]);
      assert.equal(path,'/datasources');
      const scenario=mode;
      console.log(width,'catalog',env,scenario);
      if(scenario==='late'){
        pending.release();
        await waitForGate(resume);
        try{await reply([asset('qa_a','A_LATE')])}finally{released.release()}
        return;
      }
      if(scenario==='503')return reply(null,503);
      if(scenario==='mixed')assert.equal(env,'qa_b');
      const current=asset(env,env==='qa_a'?'A_EVENTS':'B_EVENTS');
      return reply(scenario==='mixed'?[current,asset('qa_a','A_ONLY_DEPOSITS')]:[current]);
    };
    await visit(width,manage,api,async({p,id,click,shot})=>{
      const refresh=id('header-refresh-btn'),env=id('header-env-switcher'),a=id('asset-row-71'),b=id('asset-row-72');
      const read=async scenario=>{
        mode=scenario;
        const response=p.waitForResponse(r=>r.url().endsWith('/api/v1/datasources'));
        await click(refresh);
        const res=await response;
        assert.equal(res.status(),scenario==='503'?503:200);
        await res.finished();
        await tick(p);
      };
      await a.filter({hasText:'A_EVENTS'}).waitFor();
      mode='late';
      await click(refresh);
      await waitForGate(pending);
      mode='ok';
      await env.selectOption('qa_b');
      await b.filter({hasText:'B_EVENTS'}).waitFor();
      resume.release();
      await waitForGate(released);
      await tick(p);
      assert.equal(await a.count(),0);
      assert.match(await b.innerText(),/B_EVENTS/);
      await dismiss(p);
      await shot('assets-normal',b);
      await read('503');
      const retry=p.getByRole('alert').getByRole('button',{name:'重試'});
      await retry.waitFor();
      assert.equal(await b.count(),0);
      await shot('assets-error',retry);
      mode='ok';
      await click(retry);
      await b.filter({hasText:'B_EVENTS'}).waitFor();
      console.log(width,'PASS catalog environment change, late A, 503, retry B');
      await dismiss(p);
      await read('mixed');
      assert.equal(await env.inputValue(),'qa_b');
      await shot('assets-mixed');
      check(width,'qa_b catalog must not offer qa_a asset',!(await p.locator('body').innerText()).includes('A_ONLY_DEPOSITS'));
      await read('ok');
      await b.filter({hasText:'B_EVENTS'}).waitFor();
      assert.equal(await a.count(),0);
    },'zh-TW',envs);
  }
},{ephemeral:true});
console.log('Completed both viewports. Result identity violations:',failures.length);
assert.deepEqual(failures,[],'Result identity violations');
