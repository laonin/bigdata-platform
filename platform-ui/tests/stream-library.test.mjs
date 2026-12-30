import test from 'node:test';
import assert from 'node:assert/strict';
import {compatible,prepare,endpoint,legacyId,lastOpened,remember} from '../src/pages/offline/integration/library.ts';
import {designKey,pin} from '../src/pages/offline/integration/design.ts';

const source={id:92,clusterId:7,version:1,environmentId:2,datasourceType:'KAFKA',physicalVerified:true,status:'ACTIVE',
  eventFormat:'flat-json',schemaMetadata:{fields:{user_id:'STRING'}},candidateDimensions:['user_id'],connectionConfig:{topic:'NOT_PERSISTED'}};
const target={...source,id:5,datasourceType:'DORIS_SINK'};
const assets=[source,target],scope={actor:1,environment:2};
const draft={input:pin(source),output:pin(target),dimensions:['user_id']};
const one=prepare([],undefined,'one',' 流水 ',draft,assets,2);
test('legacy keeps its pins, mapping, revision and original bytes, and cannot be overwritten',()=>{
  const original=JSON.stringify({...draft,revision:7,changed:6});
  const storage={getItem:k=>k===designKey(scope)?original:null};
  const old=compatible(storage,scope);
  assert.deepEqual(old,{...draft,revision:7,changed:6,id:legacyId,name:''});
  assert.equal(compatible(storage,{...scope,actor:9}),undefined);
  assert.throws(()=>prepare([old],old,legacyId,'修改',old,assets,2),/conflict/);
  assert.equal(prepare([old],undefined,'two','新設計',old,assets,2).revision,1);
  assert.equal(storage.getItem(designKey(scope)),original);
});
test('names, identity, revision and selectable fields are validated together',()=>{
  assert.equal(one.name,'流水');
  const two=prepare([one],undefined,'two','QA',draft,assets,2);
  const next=prepare([one,two],one,'one','流水 2',draft,assets,2);
  assert.equal(next.revision,2);assert.equal(two.revision,1);
  assert.throws(()=>prepare([next,two],one,'one','stale',draft,assets,2),/conflict/);
  assert.throws(()=>prepare([one,two],one,'two','oops',draft,assets,2),/conflict/);
  assert.throws(()=>prepare([next,two],undefined,'three',' Ｑａ ',draft,assets,2),/duplicate/);
  for(const name of [' ','x'.repeat(81),'x\ny'])assert.throws(()=>prepare([],undefined,'x',name,draft,assets,2),/badName/);
  assert.throws(()=>prepare([],undefined,'x','x',draft,assets,3),/invalid/);
  assert.doesNotMatch(JSON.stringify(next),/NOT_PERSISTED|connectionConfig/);
});
test('catalog mismatch is explained by endpoint, without cross-environment names',()=>{
  for(const [change,reason] of [[{clusterId:9},'changedCluster'],[{version:2},'changedVersion'],[{status:'DISABLED'},'inactive'],[{physicalVerified:false},'unverified'],[{datasourceType:'HBASE_LOOKUP'},'changedRole']]){
    assert.equal(endpoint(draft.input,'input',[{...source,...change}],2).reason,reason);
  }
  assert.equal(endpoint(draft.output,'output',[target,target],2).reason,'ambiguous');
  assert.deepEqual(endpoint(draft.input,'input',assets,3),{reason:'missing'});
});
test('last selection is scoped per actor and environment',t=>{
  const map=new Map();
  globalThis.sessionStorage={getItem:k=>map.get(k),setItem:(k,v)=>map.set(k,v)};
  t.after(()=>delete globalThis.sessionStorage);
  const rows=[{...one,id:'two'},one];
  remember(scope,'one');assert.equal(lastOpened(scope,rows),one);
  assert.equal(lastOpened({...scope,actor:3},rows),rows[0]);
  assert.equal(lastOpened({...scope,environment:4},rows),rows[0]);
});
