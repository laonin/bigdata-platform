import assert from 'node:assert/strict';
import {test} from 'node:test';
import {matchesKafkaPage, matchesHBasePlan} from '../src/pages/explorer/resultScope.ts';

const row={topic:'events',partition:0};
const page={...row,seek:'LATEST',messages:[row,row]};
const fixed=response=>matchesKafkaPage(response,'events',0,'LATEST');
test('Kafka validates the request echo even for an empty page',()=>{
  assert.ok(fixed(page));
  assert.ok(fixed({...page,messages:[]}));
  for(const fault of [{topic:'EVENTS'},{partition:1},{seek:'EARLIEST'},{topic:undefined}]){
    assert.equal(fixed({...page,...fault,messages:[]}),false);
  }
});
test('Kafka rejects a mixed page even when the first message is correct',()=>{
  for(const bad of [null,{topic:'events'},{partition:0},{...row,partition:1},{...row,topic:'other'}]){
    assert.equal(fixed({...page,messages:[row,bad]}),false);
  }
});
test('Kafka aggregate accepts distinct concrete partitions only',()=>{
  const all=partition=>matchesKafkaPage({...page,partition:-1,messages:[row,{...row,partition}]},'events',-1,'LATEST');
  assert.ok(all(1));
  for(const invalid of [-1,0.5,null,'1'])assert.equal(all(invalid),false);
});
const response=(statementType,table)=>({statementType,plan:{statementType,table},rows:[]});
test('HBase resolves the submitted table for single-table SQL and metadata',()=>{
  for(const [sql,type,table] of [
    ['SELECT * FROM lab.debits LIMIT 1','SELECT','lab:debits'],
    ['SELECT "from" /* FROM bad */ FROM "lab"."a.b"','SELECT','lab:a.b'],
    ['-- FROM bad\nSELECT COUNT(*) FROM `lab:debits`','COUNT','lab:debits'],
    ['SELECT * FROM raw WHERE rowkey = \'FROM bad\'','SELECT','raw'],
    ['DESC lab.debits;','DESCRIBE','lab:debits'],
    ['DESCRIBE "lab:debits"','DESCRIBE','lab:debits']
  ]){
    assert.ok(matchesHBasePlan(sql,response(type,table)),sql);
    assert.equal(matchesHBasePlan(sql,response(type,'other')),false,sql);
  }
  for(const bad of [{},response('SELECT'),response('DESCRIBE','raw')]){
    assert.equal(matchesHBasePlan('SELECT * FROM raw',bad),false);
  }
});
test('SHOW TABLES honors the namespace on both the summary and rows',()=>{
  const all=response('SHOW_TABLES');
  assert.ok(matchesHBasePlan('show tables',all));
  const standard={...all,plan:{...all.plan,namespace:'default'},rows:[{table:'raw',namespace:'default'}]};
  assert.ok(matchesHBasePlan('show tables in default',standard));
  for(const sql of ['show tables in lab','SHOW TABLES FROM "lab"']){
    const scoped={...all,plan:{...all.plan,namespace:'lab'},rows:[{namespace:'lab',table:'lab:t'}]};
    assert.ok(matchesHBasePlan(sql,scoped));
    assert.equal(matchesHBasePlan(sql,all),false);
    assert.equal(matchesHBasePlan(sql,{...scoped,rows:[...scoped.rows,{namespace:'other',table:'other:t'}]}),false);
    assert.equal(matchesHBasePlan(sql,{...scoped,rows:[{namespace:'lab',table:'other:t'}]}),false);
    assert.equal(matchesHBasePlan('show tables',scoped),false);
  }
});
