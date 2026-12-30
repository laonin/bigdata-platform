import {test} from 'node:test';
import assert from 'node:assert/strict';
import {checkRange} from '../src/pages/explorer/kafkaRange.ts';

const zero={partition:0,leader:0,earliestOffset:12,latestOffset:16};
const one={partition:1,leader:1,earliestOffset:30,latestOffset:32};
const detail={partitionCount:2,partitions:[zero,one]};
test('partition ranges use independent starts and exclusive ends',()=>{
  for(const offset of ['12','15']) assert.equal(checkRange(detail,2,0,offset).blocked,false);
  for(const offset of ['11','16','17']) assert.deepEqual(checkRange(detail,2,0,offset).outside,[zero]);
  assert.deepEqual(checkRange(detail,2,-1,'13').outside,[one]);
  assert.equal(checkRange({...detail,partitions:[{...zero,latestOffset:12}]},1,0,'12').blocked,true);
});
test('missing, inconsistent or leaderless metadata never authorizes a specific seek',()=>{
  assert.equal(checkRange(detail,2,2,'31').blocked,true);
  for(const partitions of [[],[zero],[zero,zero],[zero,{...one,partition:3}]]){
    assert.equal(checkRange({...detail,partitions},2,-1,'13').missing,true);
  }
  const offline={...detail,partitions:[zero,{...one,leader:-1}]};
  assert.equal(checkRange(offline,2,-1).blocked,true);
  assert.equal(checkRange(offline,2,0).blocked,false);
  assert.equal(checkRange(offline,2,1).blocked,true);
});
test('invalid and imprecise input is never rounded into an offset',()=>{
  for(const input of ['', '1e2','1.5','-1','9007199254740993']) assert.ok(checkRange(detail,2,0,input).invalid);
  for(const latestOffset of [-1,11,Number.MAX_SAFE_INTEGER+1]){
    assert.ok(checkRange({...detail,partitions:[{...zero,latestOffset}]},1,0,'12').blocked);
  }
});
