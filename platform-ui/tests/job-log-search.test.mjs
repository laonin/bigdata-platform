import test from 'node:test';
import assert from 'node:assert/strict';
import {
  findFirstSubstringMatch,
  findMatchingLineIndices,
  nextSearchMatchLine,
  resolveLogProvenance,
} from '../src/pages/jobLogSearch.ts';

test('cross-segment substring search finds ASCII, CJK, Japanese, and regex metacharacters across all 20-line pages', () => {
  const lines = Array.from({ length: 65 }, (_, i) => {
    if (i === 4) return 'INFO startup [stage-1] 訂單初始化';
    if (i === 26) return `A115 ${'0123456789abcdef'.repeat(40)} エラー：訂單轉換失敗 (code=500)`;
    if (i === 43) return 'WARN retry [stage-1] 訂單重試';
    if (i === 61) return 'ERROR final エラー summary';
    return `trace line ${i + 1}`;
  });

  assert.deepEqual(findMatchingLineIndices(lines, '訂單'), [4, 26, 43]);
  assert.deepEqual(findMatchingLineIndices(lines, 'エラー'), [26, 61]);
  assert.deepEqual(findMatchingLineIndices(lines, '[STAGE-1]'), [4, 43]);
  assert.deepEqual(findMatchingLineIndices(lines, '(code=500)'), [26]);
  assert.deepEqual(findMatchingLineIndices(lines, '   '), []);

  const hit = findFirstSubstringMatch(lines[26], 'エラー：訂單轉換失敗');
  assert.ok(hit && hit.index > 600);
  assert.equal(lines[26].slice(hit.index, hit.index + hit.length), 'エラー：訂單轉換失敗');
});

test('cross-segment navigation jumps forward and backward across segment boundaries with wrap-around', () => {
  const matches = [4, 26, 43, 61];
  assert.equal(nextSearchMatchLine(matches, undefined, 0, 20, 1), 4);
  assert.equal(nextSearchMatchLine(matches, 4, 0, 20, 1), 26);
  assert.equal(nextSearchMatchLine(matches, 26, 20, 20, 1), 43);
  assert.equal(nextSearchMatchLine(matches, 61, 60, 20, 1), 4);
  assert.equal(nextSearchMatchLine(matches, 4, 0, 20, -1), 61);
  assert.equal(nextSearchMatchLine(matches, 43, 40, 20, -1), 26);
  assert.equal(nextSearchMatchLine([], undefined, 0, 20, 1), undefined);
});

test('log provenance distinguishes attempt-attributed excerpts from job-level summaries', () => {
  assert.equal(
    resolveLogProvenance({ activeAttemptId: 101, errorAttemptId: 101, errorSource: 'ATTEMPT' }),
    'attempt',
  );
  assert.equal(
    resolveLogProvenance({ activeAttemptId: 101, errorAttemptId: null, errorSource: 'JOB_SUMMARY' }),
    'job-summary',
  );
  assert.equal(
    resolveLogProvenance({ activeAttemptId: 101, errorAttemptId: 99, errorSource: 'ATTEMPT' }),
    'job-summary',
  );
  assert.equal(
    resolveLogProvenance({ activeAttemptId: null, errorAttemptId: null, errorSource: 'ATTEMPT' }),
    'job-summary',
  );
  assert.equal(
    resolveLogProvenance({ activeAttemptId: 101 }),
    'job-summary',
  );
});
