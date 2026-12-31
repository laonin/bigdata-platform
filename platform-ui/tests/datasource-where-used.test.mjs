import test from 'node:test';
import assert from 'node:assert/strict';
import {
  consumerTypeLabel,
  extractImpactedConsumers,
  referenceReason,
} from '../src/pages/datasourceRevision.ts';

test('extractImpactedConsumers parses valid where-used entries and ignores malformed items', () => {
  const details = {
    consumers: [
      { type: 'STREAMING_JOB', id: 10, code: 'ledger_rt', name: 'Ledger Live', state: 'RUNNING' },
      { type: 'OFFLINE_TASK', id: 79, code: 'daily_dw', name: 'daily_dw', state: 'ACTIVE' },
      { type: 'FEATURE', id: 5, code: 'withdraw_sum', name: 'Withdraw Sum', state: 'ONLINE' },
      { type: 'STREAMING_JOB', id: -1, code: 'invalid_id', state: 'RUNNING' },
      { type: '', id: 2, code: 'missing_type', state: 'RUNNING' },
      null,
    ],
  };

  assert.deepEqual(extractImpactedConsumers(details), [
    { type: 'STREAMING_JOB', id: 10, code: 'ledger_rt', name: 'Ledger Live', state: 'RUNNING' },
    { type: 'OFFLINE_TASK', id: 79, code: 'daily_dw', name: 'daily_dw', state: 'ACTIVE' },
    { type: 'FEATURE', id: 5, code: 'withdraw_sum', name: 'Withdraw Sum', state: 'ONLINE' },
  ]);
  assert.deepEqual(extractImpactedConsumers(undefined), []);
  assert.deepEqual(extractImpactedConsumers({}), []);
});

test('all four locales localize datasource conflict reasons and consumer types', () => {
  for (const locale of ['zh-TW', 'zh-CN', 'en', 'ja']) {
    for (const code of [
      'DATASOURCE_IN_USE',
      'DATASOURCE_JOB_IN_USE',
      'DATASOURCE_OFFLINE_PUBLISHED',
      'DATASOURCE_OFFLINE_DRAFT',
      'DATASOURCE_OFFLINE_PENDING',
      'DATASOURCE_REFERENCE_UNKNOWN',
    ]) {
      const msg = referenceReason(locale, code);
      assert.ok(msg && msg.length > 5, `Missing ${code} for ${locale}`);
    }
    assert.ok(consumerTypeLabel(locale, 'STREAMING_JOB').length > 0);
    assert.ok(consumerTypeLabel(locale, 'OFFLINE_TASK').length > 0);
    assert.ok(consumerTypeLabel(locale, 'FEATURE').length > 0);
  }
});
