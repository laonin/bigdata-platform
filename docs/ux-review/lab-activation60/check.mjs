// Run with Node 24 from the repository root. No server, database or API calls.
import assert from 'node:assert/strict';
import { test } from 'node:test';
import {
  canUseJob, matchSourceJobs, sameJobAttempt, featureJobSeed,
} from '../../../platform-ui/src/utils/jobContracts.ts';

const source = { id: 42, environmentId: 1 };
// Kafka source matches. Feature result store #5 is independent of the job's #9.
const job = {
  id: 12, jobCode: 'fx', environmentId: 1, datasourceIds: [42], sinkIds: [9],
  status: 'RUNNING', activeAttemptId: 50, attemptStatus: 'RUNNING',
};
const changes = [
  { activeAttemptId: 55 }, { jobCode: 'fx2' }, { environmentId: 2 },
  { datasourceIds: [6] }, { id: 99 },
];

const scenarios = [
  { states: ['RUNNING', 'SUBMITTING', 'ONLINE', 'REPLAYING', 'WARMING_UP'],
    automatic: true, initial: true, rebuild: false },
  { states: ['FAILED', 'CANCELED', 'FINISHED', 'LEGACY_MIGRATED'],
    automatic: false, initial: true, rebuild: true },
  { states: ['UNKNOWN', 'CANCEL_REQUESTED', 'FUTURE_VALUE', undefined],
    automatic: false, initial: false, rebuild: false },
];

for (const { states, automatic, initial, rebuild } of scenarios) {
  for (const attemptStatus of states) {
    test('RUNNING summary with attempt ' + (attemptStatus ?? 'missing'), () => {
      const current = { ...job, attemptStatus };
      assert.equal(matchSourceJobs([current], source).job?.id, automatic ? 12 : undefined);
      assert.equal(matchSourceJobs([{ ...current, id: 99 }], source, 12).job, undefined);
      assert.equal(canUseJob(current), initial);
      assert.equal(canUseJob(current, true), rebuild);
      assert.equal(sameJobAttempt(current, [current], source), initial);
      assert.equal(sameJobAttempt(current, [current], source, true), rebuild);
      for (const delta of changes) {
        for (const retry of [false, true]) {
          assert.equal(sameJobAttempt(current, [{ ...current, ...delta }], source, retry),
            false, JSON.stringify({ delta, retry }));
        }
      }
    });
  }
}

test('a change to another eligible state requires a fresh review', () => {
  const stopped = { ...job, attemptStatus: 'FINISHED' };
  assert.equal(sameJobAttempt(job, [{ ...job, attemptStatus: 'ONLINE' }], source), false);
  assert.equal(sameJobAttempt(stopped, [{ ...job, attemptStatus: 'FAILED' }], source, true), false);
});

test('multiple choices and an absent choice cannot silently change the reviewed job', () => {
  const other = { ...job, id: 99, jobCode: 'another' };
  assert.equal(matchSourceJobs([job, other], source).job, undefined);
  assert.equal(matchSourceJobs([other, job], source, 12).job?.id, 12);
  assert.equal(matchSourceJobs([other], source, 12).job, undefined);
  assert.equal(sameJobAttempt(job, [], source), false);
});

test('an explicit lack of an active attempt differs from incomplete legacy data', () => {
  const waiting = { ...job, activeAttemptId: null, attemptStatus: undefined, status: 'FINISHED' };
  assert.equal(matchSourceJobs([waiting], source).job, undefined);
  assert.equal(canUseJob(waiting), true);
  assert.equal(canUseJob(waiting, true), true);
  const legacy = { ...job, attemptStatus: undefined, activeAttemptId: undefined };
  assert.equal(matchSourceJobs([legacy], source).job?.id, 12);
  assert.equal(canUseJob(legacy, true), false);
});

const kafka = {
  ...source, clusterId: 8, version: 1, datasourceCode: 'in', datasourceType: 'KAFKA',
  status: 'ACTIVE', physicalVerified: true, tableName: 'events',
  connectionConfig: { marker: 'QA-DO-NOT-COPY' },
};
const output = {
  ...kafka, id: 5, clusterId: 9, datasourceCode: 'out',
  datasourceType: 'DORIS_SINK', tableName: 'results',
};

test('prefill with a verified pair, independent of connection settings', () => {
  for (const datasourceType of ['DORIS_SINK', 'HBASE_SINK']) {
    const pair = featureJobSeed(kafka, { ...output, datasourceType }, 1);
    assert.equal(pair.input, 42);
    assert.equal(pair.output, 5);
    assert.doesNotMatch(JSON.stringify(pair), /QA-DO-NOT-COPY/);
  }
});

test('unavailable, unverified or foreign assets cannot prefill a job', () => {
  assert.equal(featureJobSeed(kafka, output, null), undefined);
  for (const delta of [
    { environmentId: 3 }, { clusterId: null }, { status: 'DISABLED' },
    { physicalVerified: false }, { version: undefined }, { datasourceType: 'DORIS' },
  ]) {
    assert.equal(featureJobSeed({ ...kafka, ...delta }, output, 1), undefined);
    assert.equal(featureJobSeed(kafka, { ...output, ...delta }, 1), undefined);
  }
});

test('a changed asset makes the original prefill stale', () => {
  const original = featureJobSeed(kafka, output, 1);
  for (const delta of [
    { version: 2 }, { clusterId: 55 }, { id: 999 },
    { tableName: 'other' }, { datasourceCode: 'other' },
  ]) {
    assert.notEqual(featureJobSeed({ ...kafka, ...delta }, output, 1)?.key, original.key);
    assert.notEqual(featureJobSeed(kafka, { ...output, ...delta }, 1)?.key, original.key);
  }
});
