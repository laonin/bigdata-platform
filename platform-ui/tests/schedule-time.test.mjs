import test from 'node:test';
import assert from 'node:assert/strict';
import {instant,wallClock} from '../src/pages/offline/scheduleTime.ts';

test('an identical wall-clock hour on the fall transition identifies two distinct dispatches',()=>{
 const ny=wallClock('America/New_York');
 assert.equal(ny(new Date('2026-11-01T05:30Z')),'2026-11-01 01:30:00 UTC-04:00');
 assert.equal(ny(new Date('2026-11-01T06:30Z')),'2026-11-01 01:30:00 UTC-05:00');
});

test('spring gap, year rollover, and non-hour offset follow the schedule zone',()=>{
 const ny=wallClock('America/New_York');
 assert.match(ny(new Date('2026-03-08T06:59Z')),/01:59:00 UTC-05:00/);
 assert.match(ny(new Date('2026-03-08T07:00Z')),/03:00:00 UTC-04:00/);
 assert.equal(wallClock('Asia/Taipei')(new Date('2026-12-31T16:00Z')),'2027-01-01 00:00:00 UTC+08:00');
 assert.match(wallClock('Asia/Kathmandu')(new Date('2026-12-31T16:00Z')),/UTC\+05:45/);
});

test('missing evidence does not become a draft zone or an epoch dispatch',()=>{
 for(const zone of [undefined,'','Invalid/Test'])assert.equal(wallClock(zone),undefined);
 for(const value of [undefined,null,NaN,'1',Number.MAX_SAFE_INTEGER])assert.equal(instant(value),undefined);
 assert.equal(instant(0).getTime(),0);
});
