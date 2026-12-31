import assert from 'node:assert/strict';
import {before, isolatedReview} from './isolated-review-site.mjs';

const copy = {
  'zh-TW': ['消費組','未知','未提交'],
  'zh-CN': ['消费组','未知','未提交'],
  en: ['Consumer Groups','Unknown','No commit'],
  ja: ['コンシューマーグループ','不明','未コミット'],
};
const permissions=['menu:explorer','tab:explorer:kafka','explorer:kafka:view'];
const topic={name:'events',partitionCount:2,replicationFactor:1,messageCount:1,internal:false};
const partitions=[0,1].map(partition=>({partition,leader:1,replicas:[1],isr:[1],earliestOffset:0,
  latestOffset:partition,messageCount:partition}));
const groups=['fresh','partial','caught','behind','inactive'].map((groupId,index)=>({
  groupId,state:index===4?'Empty':'Stable',memberCount:index===4?0:1,
  topicCount:index>0 && index<4?1:0,totalLag:(before?[0,1,0,1,0]:[null,null,0,1,null])[index],
}));
async function api({path,req,reply}){
  assert.equal(req.method(),'GET');
  if(path==='/explorer/clusters')return reply({kafka:[{id:'qa',name:'Fixture'}],hbase:[],doris:[]});
  const root='/explorer/kafka/qa';
  if(path===root+'/overview')return reply({brokers:[],totalPartitions:2,totalTopics:1});
  if(path===root+'/topics')return reply([topic]);
  if(path===root+'/topics/events')return reply({...topic,partitions,configs:[],consumerGroups:groups.slice(0,4)});
  if(path===root+'/topics/events/messages')return reply({topic:'events',partition:-1,seek:'LATEST',messages:[],scannedCount:0,truncated:false});
  if(path===root+'/consumer-groups')return reply(groups);
  const group=groups.find(g=>path===root+'/consumer-groups/'+g.groupId);
  assert.ok(group);
  const current={fresh:[null,null],partial:[null,0],caught:[0,1],behind:[0,0],inactive:[]}[group.groupId];
  const offsets=current.map((currentOffset,partition)=>({topic:'events',partition,currentOffset,endOffset:partition,
    lag:currentOffset==null?null:partition-currentOffset})).filter(o=>!before || o.currentOffset!==null);
  return reply({...group,offsets,members:[]});
}

await isolatedReview('r153','/explorer',async visit=>{
  for(const width of [375,1366])for(const [locale,[tab,unknown,missing]] of Object.entries(copy)){
    if(before && locale!=='zh-TW')continue;
    await visit(width,permissions,api,async({p,click,id,shot,mobile})=>{
      const press=async loc=>{ if(mobile) await click(loc); else {await loc.focus();await loc.press('Enter');} };
      const row=name=>p.getByRole('row').filter({hasText:name});
      const item=name=>p.getByRole('button').filter({hasText:name});
      const topicGroups=id('kafka-detail-tab-groups');
      await topicGroups.waitFor();
      assert.equal(await topicGroups.innerText(),tab);
      await press(topicGroups);
      await row('fresh').waitFor();
      assert.equal(await row('fresh').locator('td').last().innerText(),before?'0':unknown);
      assert.equal(await row('caught').locator('td').last().innerText(),'0');
      assert.equal(await row('partial').locator('td').last().innerText(),before?'1':unknown);
      if(locale==='zh-TW')await shot('topic',row('partial'));
      await press(id('kafka-sub-groups'));
      await item('fresh').waitFor();
      await press(item('fresh'));
      await p.getByRole('table').waitFor();
      if(before)assert.equal(await row('events').count(),0);
      else{
        assert.ok((await item('fresh').innerText()).includes(unknown));
        assert.equal(await row('events').count(),2);
        assert.deepEqual(await row('events').last().locator('td').allInnerTexts(),['events','1',missing,'1',unknown]);
      }
      if(locale==='zh-TW')await shot('fresh',item('fresh'));
      if(before)return;
      await press(item('partial'));
      await row('events').filter({hasText:missing}).waitFor();
      assert.ok((await item('partial').innerText()).includes(unknown));
      assert.deepEqual(await row('events').last().locator('td').allInnerTexts(),['events','1','0','1','1']);
      if(locale==='zh-TW')await shot('partial',item('partial'));
      await press(item('caught'));
      await row('events').last().locator('td').nth(2).filter({hasText:'1'}).waitFor();
      assert.equal(await row('events').last().locator('td').last().innerText(),'0');
      await press(item('inactive'));
      await p.locator('p').filter({hasText:/查無|未找到|No assignments|ありません/}).first().waitFor();
      assert.equal(await p.getByRole('table').count(),0);
      console.log(locale,width,'topic, fresh, partial, zero and empty passed');
    },locale);
  }
},{ephemeral:true});
