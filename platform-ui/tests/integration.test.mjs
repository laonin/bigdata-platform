import test from 'node:test';
import assert from 'node:assert/strict';
import {pin,inspect,saveDesign,readDesign,designKey} from '../src/pages/offline/integration/design.ts';

const input={id:92,clusterId:7,version:1,datasourceType:'KAFKA',status:'ACTIVE',environmentId:2,
  physicalVerified:true,eventFormat:'flat-json',candidateDimensions:['user_id','missing','channel'],
  schemaMetadata:{fields:{user_id:'LONG',amount:'DECIMAL',channel:'STRING'}},connectionConfig:{topic:'notStored'}};
const output={...input,id:5,clusterId:8,datasourceType:'DORIS_SINK'};
const assets=[input,output],scope={actor:1,environment:2};
const draft={input:pin(input),output:pin(output),dimensions:['user_id']};
const memory=()=>{const map=new Map();return {getItem:k=>map.get(k)??null,setItem:(k,v)=>map.set(k,v)}};
test('Both event parsers and result engines support approved dimensions only',()=>{
  for(const eventFormat of ['flat-json','canal-json','FLAT_JSON','CANAL_JSON','  Canal_Json  '])for(const datasourceType of ['DORIS_SINK','HBASE_SINK']){
    const check=inspect(draft,[{...input,eventFormat},{...output,datasourceType}],2);
    assert.equal(check.issue,undefined);
    assert.deepEqual(check.fields,['user_id','channel']);
  }
  for(const dimensions of [[],['amount'],['missing'],['user_id','user_id']])assert.ok(inspect({...draft,dimensions},assets,2).issue);
  assert.equal(inspect(draft,[{...input,eventFormat:'csv'},output],2).issue,'invalidFormat');
});
test('Unknown formats block storing or passing the mapping to the next step',()=>{
  for(const eventFormat of ['flat json','flat-json-v2','FLAT__JSON',null,undefined,'', 'csv',{}]){
    const inventory=[{...input,eventFormat},output];
    assert.equal(inspect(draft,inventory,2).issue,'invalidFormat');
    assert.throws(()=>saveDesign(memory(),scope,inventory,draft,0));
  }
});
test('No wrong-role, cross-scope, unverified, duplicate or replaced asset can pass',()=>{
  for(const change of [{version:2},{physicalVerified:false},{environmentId:3},{clusterId:15},{status:'DISABLED'},{datasourceType:'DORIS'}]){
    assert.equal(inspect(draft,[{...input,...change},output],2).issue,'staleInput');
    assert.equal(inspect(draft,[input,{...output,...change}],2).issue,'staleOutput');
  }
  assert.equal(inspect(draft,[...assets,input],2).issue,'staleInput');
  assert.throws(()=>saveDesign(memory(),scope,[output],draft,0));
});
test('Explicit save reopens within scope, omits config, checks stale revisions and malformed storage',()=>{
  const store=memory();
  const saved=saveDesign(store,scope,assets,{...draft,extra:'notStored'},0);
  assert.deepEqual(readDesign(store,scope),saved);
  assert.doesNotMatch(store.getItem(designKey(scope)),/notStored|connection|schema/);
  assert.equal(readDesign(store,{actor:2,environment:2}),undefined);
  assert.equal(readDesign(store,{actor:1,environment:1}),undefined);
  assert.throws(()=>saveDesign(store,scope,assets,draft,0),/stale/);
  assert.equal(saveDesign(store,scope,assets,draft,1).revision,2);
  store.setItem(designKey(scope),'{}');
  assert.throws(()=>readDesign(store,scope));
  assert.throws(()=>readDesign(store,{actor:0,environment:2}));
});
