import test from 'node:test';
import assert from 'node:assert/strict';
import {chooseField,inspect,pin} from '../src/pages/offline/integration/design.ts';
import {prepare} from '../src/pages/offline/integration/library.ts';

const input={id:71,clusterId:11,version:1,datasourceType:'KAFKA',environmentId:2,status:'ACTIVE',
  physicalVerified:true,eventFormat:'flat-json',candidateDimensions:['region','id','other'],
  schemaMetadata:{fields:{region:'STRING',id:'LONG',other:'NOT_SELECTED'}},connectionConfig:{topic:'NOT_STORED'}};
const output={...input,id:72,clusterId:12,datasourceType:'HBASE_SINK'};
const fields=patch=>({...input,schemaMetadata:{fields:{...input.schemaMetadata.fields,...patch}}});
const draft={input:pin(input),output:pin(output),dimensions:['region','id']};
const save=(design,source)=>prepare([],undefined,'one','QA',design,[source,output],2);
const original=save(draft,input);

test('Only explicitly acknowledged type changes can pass, even with unchanged asset version',()=>{
  assert.deepEqual(original.types,{region:'STRING',id:'LONG'});
  assert.doesNotMatch(JSON.stringify(original),/NOT_SELECTED|NOT_STORED|schemaMetadata|connectionConfig/);
  const changed=fields({region:'LONG',id:'STRING'});
  assert.deepEqual(inspect(original,[changed,output],2).changed,['region','id']);
  const accepted=chooseField(original,changed,'region',true);
  assert.deepEqual(inspect(accepted,[changed,output],2).changed,['id']);
  assert.throws(()=>save(accepted,changed),/invalid/);
  const reviewed=chooseField(accepted,changed,'id',true);
  assert.deepEqual(save(reviewed,changed).dimensions,['region','id']);
  assert.equal(inspect(original,[input,output],2).issue,undefined);
});

test('An unavailable endpoint retains choices, missing fields can be removed individually',()=>{
  for(const assets of [[output],[input],[{...input,environmentId:3},output],[{...input,version:2},output]]){
    const check=inspect(original,assets,2);
    assert.match(check.issue,/^stale/);
    assert.deepEqual(check.missing,[]);
  }
  for(const source of [fields({region:null}),fields({region:' '}),{...input,candidateDimensions:['id']}]){
    assert.deepEqual(inspect(original,[source,output],2).missing,['region']);
    assert.throws(()=>save(original,source),/invalid/);
    const next=chooseField(original,source,'region',false);
    assert.deepEqual(save(next,source).types,{id:'LONG'});
    assert.deepEqual(next.dimensions,['id']);
    assert.deepEqual(original.dimensions,['region','id']);
  }
});

test('Changing another checkbox does not rebind a stale type or accept a missing type',()=>{
  const changed=fields({region:'LONG'});
  const unselected=chooseField(original,changed,'id',false);
  assert.deepEqual(inspect(unselected,[changed,output],2).changed,['region']);
  assert.throws(()=>save({...original,types:{id:'LONG'}},input),/invalid/);
  const missing=fields({region:undefined});
  assert.equal(chooseField(unselected,missing,'region',true),unselected);
  assert.equal(inspect(original,[fields({other:'STRING'}),output],2).issue,undefined);
});
