import test from 'node:test';
import assert from 'node:assert/strict';
import {checkVisibleFeatures} from '../src/utils/aiFeatureMatches.ts';

const definition={featureName:'Per user',featureCode:'max_3d',dimensions:['user_id'],sourceTable:'ledger',
  metricType:'MAX',windowType:'ROLLING',windowSizeSeconds:259200};
const row={id:1,environmentId:7,datasourceId:3,version:8,...definition};
const draft={environmentId:7,datasourceId:3,coreLogicSummary:definition};
const check=(rows,extra={})=>checkVisibleFeatures({draft,rows,environmentId:7,allowed:true,initialized:true,...extra});

test('only a proven same-environment code blocks, even on a disabled feature',()=>{
  const result=check([{...row,status:3,featureName:'Another name',metricType:'SUM'}]);
  assert.equal(result.kind,'code');
  assert.equal(result.matches[0].feature.version,8);
  assert.equal(result.matches[0].sameName,false);
  assert.equal(check([{...row,featureCode:'different',metricType:'SUM'}]).kind,'name');
  assert.equal(check([{...row,featureCode:'different',featureName:'per USER'}]).kind,'near');
  assert.equal(check([{...row,featureCode:'different',featureName:'Another purpose'}]).kind,'scope');
  assert.equal(check([{...row,featureCode:'different',featureName:'Another purpose',dimensions:['other']}]).kind,'clear');
});

test('do not compare or disclose out-of-scope, inaccessible, stale or incomplete rows',()=>{
  for(const [kind,extra] of [['denied',{allowed:false}],['loading',{initialized:false}],['error',{loadError:'error'}],
    ['incomplete',{environmentId:8}],['incomplete',{environmentId:undefined}],['incomplete',{draft:{...draft,environmentId:undefined}}]]){
    const result=check([row],extra);
    assert.deepEqual([result.kind,result.matches],[kind,[]]);
  }
  for(const change of [{environmentId:8},{environmentId:null},{id:0},{featureCode:''}]){
    const result=check([{...row,...change}]);
    assert.deepEqual([result.kind,result.matches],['incomplete',[]]);
  }
  assert.equal(check([]).kind,'clear');
  const similar={...row,featureCode:'different',featureName:'Ｐｅｒ　user',metricType:'SUM'};
  assert.equal(check([similar]).kind,'near');
  const mixed=check([similar,{...row,id:2,environmentId:8}]);
  assert.equal(mixed.incomplete,true);
  assert.deepEqual(mixed.matches.map(m=>m.feature.id),[1]);
  assert.equal(check([{...row,featureName:'',featureCode:'other',dimensions:[]}]).kind,'incomplete');
  assert.equal(check([],{draft:{...draft,coreLogicSummary:{...definition,featureName:''}}}).kind,'incomplete');
});

test('a later code conflict takes priority over similar or exact names',()=>{
  const result=check([{...row,featureCode:'other'},{...row,id:2,featureName:'Elsewhere'}]);
  assert.equal(result.kind,'code');
  assert.deepEqual(result.matches.map(m=>m.feature.id),[2,1]);
  assert.equal(check([{...row,featureCode:'MAX_3D',featureName:'Other',metricType:'SUM'}]).kind,'near');
});
