import assert from 'node:assert/strict';
import test from 'node:test';
import { clusterLinks, matchesEdit, sameRevision, versioned } from '../src/pages/clusterEdit.ts';
import { editCopy } from '../src/pages/clusterEditCopy.ts';

const base = {
  id:11, environmentId:2, environmentCode:'a', clusterCode:'qa', clusterType:'DORIS',
  clusterName:'Demo', defaultCluster:false, status:'ACTIVE', physicalClusterId:'qa',
  optVersion:0, configVersion:3, connectionConfig:{host:'demo.invalid',options:{one:1,two:2}},
};
const source = id => ({id, environmentId:2, clusterId:11, datasourceType:'DORIS_SINK'});
const job = (id, sinkIds) => ({id, environmentId:2, datasourceIds:[], sinkIds});

test('zero is a real revision, missing, negative and rounded revisions are unsafe', () => {
  assert.ok(versioned(base));
  for (const optVersion of [undefined, null, -1, 0.25, '1', Number.MAX_SAFE_INTEGER+1]) {
    assert.equal(versioned({...base,optVersion}), false);
  }
  assert.equal(versioned({...base,configVersion:undefined}), false);
});

test('same revision includes identity, settings and status but tolerates health and key order changes', () => {
  assert.ok(sameRevision(base,{...base,healthStatus:'DOWN',connectionConfig:{options:{two:2,one:1},host:'demo.invalid'}}));
  for (const delta of [{id:12},{environmentCode:'b'},{environmentId:3},{clusterCode:'alt'},{clusterType:'KAFKA'},
    {clusterName:'changed'},{optVersion:1},{configVersion:4},{status:'DISABLED'},{defaultCluster:true},
    {connectionConfig:{host:'old.invalid'}},{physicalClusterId:'other'}]) {
    assert.equal(sameRevision(base,{...base,...delta}),false);
  }
});

test('metadata only needs new optVersion, connection edit needs new configVersion and matching public fields', () => {
  const sent={...base,clusterName:'renamed'};
  const saved={...sent,optVersion:1};
  assert.ok(matchesEdit(base,saved,sent,false));
  assert.equal(matchesEdit(base,saved,sent,true),false);
  const changed={...sent,connectionConfig:{host:'new.invalid'}};
  const receipt={...changed,optVersion:1,configVersion:4};
  assert.ok(matchesEdit(base,receipt,changed,true));
  for (const delta of [{defaultCluster:true},{clusterName:'other'},{optVersion:0},{physicalClusterId:null},
    {connectionConfig:base.connectionConfig},{status:'UNEXPECTED'}]) {
    assert.equal(matchesEdit(base,{...receipt,...delta},changed,true),false);
  }
  assert.equal(matchesEdit({...base,status:'DISABLED'},receipt,changed,true),false);
});

test('detect changes beyond the displayed three IDs and rewiring even with identical visible counts', () => {
  const assets=[1,2,3,4].map(source);
  const jobs=[job(6,[1,2]),job(9,[3])];
  const before=clusterLinks(base,assets,jobs);
  assert.deepEqual(before.outputs,[6,9]);
  assert.deepEqual(clusterLinks(base,assets.toReversed(),[jobs[1],job(6,[2,1])]),before);
  assert.notEqual(clusterLinks(base,[1,2,3,5].map(source),jobs).signature,before.signature);
  assert.notEqual(clusterLinks(base,assets,[job(6,[1,3]),job(9,[2])]).signature,before.signature);
});

test('unknown, empty, cross-environment and malformed references do not become interchangeable', () => {
  const empty=clusterLinks(base,[],[]);
  assert.notEqual(clusterLinks(base).signature,empty.signature);
  assert.deepEqual(clusterLinks(base,[{...source(2),environmentId:3}],[]),empty);
  assert.equal(clusterLinks(base,[source(1)],[job(3,undefined)]).outputs,undefined);
  assert.equal(clusterLinks(base,[],[{...job(3,[]),environmentId:3}]).direct,undefined);
  assert.equal(clusterLinks(base,[{...source(1),clusterId:'11'}],[]).assets,undefined);
  assert.deepEqual(clusterLinks(base,[],[{...job(1,[]),flinkClusterId:11}]).direct,[1]);
});

test('private prompts are present and distinct in all four locales', () => {
  for (const key of ['checking','revision','conflict','unavailable','links','refreshed','unconfirmed','superseded']) {
    const labels=['zh-TW','zh-CN','en','ja'].map(locale=>editCopy(locale)(key));
    assert.ok(labels.every(Boolean));
    assert.equal(new Set(labels).size,4);
  }
});
