import test from 'node:test';
import assert from 'node:assert/strict';
import {workerEvidence} from '../src/pages/offline/model.ts';

test('worker evidence distinguishes stale, recent peers and incomplete clocks without assigning a run',()=>{
 const now=1000000;
 const report=(workerState,...values)=>workerEvidence({workerState,workers:values.map(heartbeat=>({heartbeat}))},now);
 assert.equal(report('ready',now-60000),'recent');
 assert.equal(report('ready',now-60001),'stale');
 assert.equal(report('ready',now-60001,now-1),'recent');
 assert.equal(report('ready',now-60001,now+5001),'uncertain');
 assert.equal(report('ready',NaN),'uncertain');
 assert.equal(report('ready'),'empty');
 assert.equal(report('loading',now),'loading');
 assert.equal(report('error',now),'error');
});
