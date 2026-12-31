import test from 'node:test';
import assert from 'node:assert/strict';
import {assessProbes,capacity} from '../src/pages/measurements.ts';

const now=Date.parse('2026-12-31T03:02:51Z');
const row=(delta,latencyMs,status='UP')=>({status,latencyMs,checkedAt:new Date(now+delta).toISOString()});
test('The denominator includes measured failures and 0, never stale or unmeasured checks',()=>{
  const old=Object.freeze(row(-48*3600_000,900));
  const a=assessProbes([row(0,0),row(0,30),row(0,150,'DOWN'),{status:'UNKNOWN',latencyMs:0,checkedAt:null},old],now);
  assert.deepEqual(a.average,{time:now,ms:60});
  assert.equal(a.included,3);
  assert.deepEqual(a.excluded,{undated:1,stale:1,ahead:0,untimed:0});
  assert.equal(a.rows[4].status,'UNKNOWN');
  assert.equal(a.rows[4].recordedStatus,'UP');
  assert.equal(old.status,'UP');
  assert.equal(assessProbes([row(0,0)],now).average.ms,0);
});
test('Status and latency are independent, malformed and negative durations do not become zero',()=>{
  const a=assessProbes([null,undefined,NaN,-1,'0',Infinity].map(ms=>row(0,ms)),now);
  assert.equal(a.average,null);
  assert.equal(a.included,0);
  assert.equal(a.excluded.untimed,6);
  assert.ok(a.rows.every(r=>!r.timed && r.status==='UP'));
  assert.equal(assessProbes([{status:'UP',latencyMs:10,checkedAt:'broken'}],now).rows[0].status,'UNKNOWN');
  assert.equal(assessProbes([],now).nextChange,Infinity);
});
test('Device clock boundaries include exactly 180s old and 5s ahead, then expire without a fetch',()=>{
  const rows=[row(-180000,0),row(5000,20),row(5001,100,'DOWN')];
  const a=assessProbes(rows,now);
  assert.equal(a.nextChange,now+1);
  assert.equal(a.average.ms,10);
  assert.deepEqual(a.rows.map(r=>r.freshness),['recent','recent','ahead']);
  const b=assessProbes(rows,a.nextChange);
  assert.deepEqual(b.rows.map(r=>r.freshness),['stale','recent','recent']);
  assert.equal(b.average.ms,60);
  assert.equal(b.rows[2].status,'DOWN');
  const c=assessProbes(rows,now+185002);
  assert.equal(c.average,null);
  assert.equal(c.nextChange,Infinity);
});
test('A stale Flink report cannot supply live slot capacity',()=>{
  const data=[{...row(0,1),metrics:{slotsTotal:96,slotsAvailable:30}}];
  assert.deepEqual(capacity(assessProbes(data,now).rows),{total:96,used:66});
  assert.equal(capacity(assessProbes(data,now+180001).rows),null);
});
