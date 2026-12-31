import assert from 'node:assert/strict';
import {isolatedReview} from './isolated-review-site.mjs';

assert.equal(process.argv[2],'after','Read platform-ui/dist from an isolated build');
const baseline=process.argv.includes('--r131');
const stage=baseline?'r131':'r140';
const widths=baseline?[375]:[375,1366];
const languages=baseline?['zh-TW']:['zh-TW','zh-CN','en','ja'];
const grants=['menu:explorer','tab:explorer:kafka','explorer:kafka:view','tab:explorer:hbase','explorer:hbase:view',
  'tab:explorer:doris','explorer:doris:view',...['hbase','doris'].flatMap(engine=>['explorer:'+engine+':sql','button:explorer:'+engine+':sql'])];
const decoded=text=>({text,format:'TEXT',truncated:false,originalBytes:text.length});
const topic={name:'events',partitionCount:2,replicationFactor:1,messageCount:4,internal:false};
const db='sales';
const clusters={kafka:[{id:'east',name:'East',bootstrapServers:'fixture.invalid:1'}],
  hbase:[{id:'east',name:'East',zkQuorum:'fixture.invalid',zkPort:1,source:'QA'}],
  doris:[{id:'east',name:'East',feHost:'fixture.invalid',queryPort:1,defaultDatabase:db,source:'QA'}]};
const settle=p=>p.evaluate(()=>new Promise(r=>requestAnimationFrame(()=>requestAnimationFrame(r))));
const watch=async(p,end,action)=>{
  const response=p.waitForResponse(r=>new URL(r.url()).pathname.endsWith(end));
  await action();
  await (await response).finished();
  await settle(p);
};
const messages={'zh-TW':/不符/,'zh-CN':/不符/,en:/match/i,ja:/一致/};
await isolatedReview('r140','/explorer',async visit=>{
  for(const width of widths)for(const lang of languages){
    let fault='',foreignReads=0;
    const api=async({req,path,url,reply})=>{
      const [,,engine]=path.split('/');
      if(path.endsWith('/sql')){
        assert.equal(req.method(),'POST');
        const {sql,database}=req.postDataJSON();
        assert.equal(sql,engine==='hbase'?'SELECT * FROM lab.debits LIMIT 1':'SELECT amount FROM totals');
        const wrong=fault==='wrong';
        const result={statementType:'SELECT',columns:['amount'],rows:[{amount:wrong?'900':'15'}],elapsedMs:1,rowCount:1,truncated:false};
        if(engine==='hbase')return reply({...result,plan:{statementType:'SELECT',operation:'SCAN',table:wrong?'lab:credits':'lab:debits'}});
        assert.equal(engine,'doris');
        assert.equal(database,db);
        return reply({...result,database:wrong?'other':db});
      }
      assert.equal(req.method(),'GET');
      if(path==='/explorer/clusters')return reply(clusters);
      if(engine==='kafka'){
        if(path.endsWith('/consumer-groups'))return reply([{groupId:'qa_group',state:'Stable',memberCount:1,topicCount:1,totalLag:1}]);
        if(path.endsWith('/consumer-groups/qa_group'))return reply({groupId:fault==='group'?'elsewhere':'qa_group',
          offsets:[{topic:fault==='group'?'WRONG_LAG':'RIGHT_LAG',partition:0,currentOffset:1,endOffset:2,lag:1}]});
        if(path.endsWith('/topics'))return reply([topic]);
        if(path.endsWith('/overview'))return reply({brokers:[],totalTopics:1,totalPartitions:2});
        if(path.endsWith('/topics/events'))return reply({...topic,configs:[],consumerGroups:[],partitions:[0,1].map(partition=>({
          partition,leader:1,earliestOffset:0,latestOffset:2,messageCount:2,replicas:[1],isr:[1]}))});
        assert.ok(path.endsWith('/topics/events/messages'));
        const partition=Number(url.searchParams.get('partition'));
        const items=[0,1].map(offset=>({topic:'events',partition:partition<0?offset:partition,offset,
          timestamp:1700000000000,timestampType:'CREATE_TIME',key:decoded('K'),value:decoded('ROW_'+offset),headers:{}}));
        if(fault==='item')items[1].topic='other';
        if(fault==='partition')items[1].partition=1;
        if(fault==='empty')items.length=0;
        return reply({topic:'events',partition,seek:fault==='seek'?'EARLIEST':'LATEST',messages:items,
          elapsedMs:1,truncated:false,scannedCount:items.length});
      }
      if(engine==='hbase'){
        if(path.endsWith('/namespaces'))return reply([{name:'lab'}]);
        if(path.endsWith('/tables')){
          const wrong=fault==='namespace' && url.searchParams.get('namespace')==='lab';
          return reply([{name:wrong||fault==='qualified'?'other:totals':'lab:totals',namespace:wrong?'other':'lab',qualifier:'totals',enabled:true,columnFamilies:['info'],regionCount:1}]);
        }
        if(decodeURIComponent(path).includes('/tables/other:totals'))foreignReads++;
        if(path.endsWith('/rows'))return reply({table:'lab:totals',rows:[],columns:[],hasMore:false,elapsedMs:1});
        if(path.includes('/tables/'))return reply({name:'lab:totals',regions:[],columnFamilies:[]});
      }
      if(engine==='doris'){
        if(path.endsWith('/databases'))return reply([{name:db,system:false}]);
        if(path.endsWith('/tables'))return reply([{name:'totals',database:fault==='catalog'?'other':db,tableType:'BASE TABLE'}]);
        if(path.endsWith('/schema'))return reply({database:db,table:fault==='schema'?'credits':'totals',columns:[]});
      }
      assert.fail(path);
    };
    await visit(width,grants,api,async({p,id,click,shot,mobile})=>{
      const capture=(name,focus)=>shot(stage+'-'+lang+'-'+name,focus);
      const list=id('kafka-messages-list'),fetch=id('kafka-fetch-messages-btn');
      await list.filter({hasText:'ROW_1'}).waitFor();
      const part=p.locator('select').filter({has:p.locator('option[value="-1"]')});
      await part.selectOption('0');
      const read=async mode=>{fault=mode;await watch(p,'/messages',()=>click(fetch))};
      for(const mode of ['item','partition','seek']){
        await read(mode);
        assert.equal(await part.inputValue(),'0');
        if(baseline)assert.match(await list.innerText(),/ROW_1/);
        else{
          assert.equal(await list.count(),0);
          assert.equal(await id('kafka-empty-page').count(),0);
          assert.match(await p.locator('[data-testid=kafka-budget] + [role=alert]').innerText(),messages[lang]);
        }
        if(mode==='item')await capture('kafka',fetch);
      }
      await read('empty');
      await id('kafka-empty-page').waitFor();
      await read('');
      await list.filter({hasText:'ROW_1'}).waitFor();

      if(!baseline){
        await click(id('kafka-sub-groups'));
        const group=p.getByText('qa_group',{exact:true});
        fault='group';
        await watch(p,'/consumer-groups/qa_group',()=>click(group));
        const warning=p.locator('.toast-enter').filter({hasText:messages[lang]});
        await warning.waitFor();
        assert.equal(await p.getByText('WRONG_LAG').count(),0);
        await click(warning.locator('button'));
        fault='';
        await click(group);
        await p.getByText('RIGHT_LAG').waitFor();
        await click(id('explorer-tab-hbase'));
        const table=id('hbase-table-lab:totals');
        if(mobile)await click(id('hb-catalog'));
        await table.waitFor();
        fault='namespace';
        await watch(p,'/tables',()=>p.locator('#hb-tables select').selectOption('lab'));
        const refresh=p.locator('#hb-tables button[aria-label]');
        for(const mode of ['namespace','qualified']){
          if(mode==='qualified'){
            fault=mode;
            await watch(p,'/tables',()=>click(refresh));
          }
          const alert=p.locator('.hb-table-list [role=alert]');
          if(mode==='qualified')await capture('hbase-namespace',refresh);
          assert.equal(await id('hbase-table-other:totals').count(),0,'Unexpected table offered for '+mode);
          assert.match(await alert.innerText(),messages[lang]);
          fault='';
          await click(refresh);
          await table.waitFor();
          assert.equal(foreignReads,0);
        }
        console.log(stage,width,lang,'PASS group and namespace guards');
      }

      const sql=async(engine,query)=>{
        const editor=id(engine+'-sql-editor'),run=id(engine+'-sql-run-btn'),result=id(engine+'-sql-result'),error=id(engine+'-sql-error');
        await editor.fill(query);
        const runSql=async mode=>{fault=mode;await watch(p,'/'+engine+'/east/sql',()=>click(run))};
        await runSql('');
        await result.getByText('15',{exact:true}).first().waitFor();
        await runSql('wrong');
        assert.equal(await editor.inputValue(),query);
        if(baseline)await result.getByText('900',{exact:true}).first().waitFor();
        else{
          assert.equal(await result.count(),0);
          assert.match(await error.innerText(),messages[lang]);
        }
        await capture(engine,baseline?result:error);
        await runSql('');
        await result.getByText('15',{exact:true}).first().waitFor();
        assert.equal(await error.count(),0);
        assert.equal(await editor.inputValue(),query);
        await editor.fill('');
      };
      await click(id('explorer-tab-sql'));
      await sql('hbase','SELECT * FROM lab.debits LIMIT 1');
      fault='catalog';
      await watch(p,'/tables',()=>click(id('explorer-tab-doris')));
      if(mobile)await click(p.locator('.catalog-toggle'));
      const tables=id('doris-table-list');
      if(!baseline){
        await id('retry-catalog').waitFor();
        assert.match(await id('retry-catalog').locator('..').innerText(),messages[lang]);
        assert.equal(await tables.getByText('totals').count(),0);
        fault='';
        await click(id('retry-catalog'));
      }
      await tables.getByText('totals').waitFor();
      const schema=id('doris-table-schema-card');
      if(!baseline){
        const inspect=tables.getByRole('button').nth(2);
        fault='schema';
        await watch(p,'/schema',()=>click(inspect));
        assert.equal(await schema.count(),0);
        const warning=p.locator('.toast-enter').filter({hasText:messages[lang]});
        await warning.waitFor();
        await click(warning.locator('button'));
        fault='';
        await click(inspect);
        await schema.waitFor();
      }
      if(mobile)await click(p.locator('.catalog-toggle'));
      await sql('doris','SELECT amount FROM totals');
      console.log(stage,width,lang,baseline?'reproduced':'PASS','Kafka second item/partition/seek, HBase SQL, Doris SQL and catalog');
    },lang);
  }
},{ephemeral:true});
if(!baseline)await isolatedReview('r140','/datasources',async visit=>{
  const view=['menu:datasources','tab:datasources:datasource','datasources:datasource:view'];
  for(const lang of languages)for(const width of widths){
    let conflict='';
    const api=async({path,req,reply})=>{
      assert.equal(req.method(),'GET');
      if(path==='/clusters')return reply([]);
      assert.equal(path,'/datasources');
      const item={id:12,environmentId:1,environmentCode:'lab',datasourceName:'Events',datasourceCode:'events',
        status:'ACTIVE',version:1,datasourceType:'KAFKA',tableName:'events',schemaMetadata:{fields:{}},candidateDimensions:[]};
      return reply(conflict?[item,{...item,id:13,datasourceName:'FOREIGN',...conflict}]:[item]);
    };
    await visit(width,view,api,async({id,p,click,shot})=>{
      const row=id('asset-row-12');
      await row.waitFor();
      for(const field of [{environmentId:9},{environmentCode:'other'}]){
        conflict=field;
        await watch(p,'/datasources',()=>click(id('header-refresh-btn')));
        const warning=p.getByRole('alert').filter({hasText:messages[lang]});
        await warning.waitFor();
        assert.equal(await row.count(),0);
        assert.equal(await id('asset-row-13').count(),0);
        if(field.environmentId)await shot(stage+'-'+lang+'-assets',warning);
        conflict='';
        await click(warning.getByRole('button'));
        await row.waitFor();
        assert.equal(await warning.count(),0);
      }
      console.log(stage,width,lang,'PASS mixed environment ID or code rejected, retry OK');
    },lang);
  }
},{ephemeral:true});
