import test from 'node:test';
import assert from 'node:assert/strict';
import { utcWindowExample } from '../src/utils/utcWindowExample.ts';

const MAX_DATE_MS = 8_640_000_000_000_000;
const MAX_SECONDS = 365 * 86400;

test('valid minute buckets: 1, 15, and 60 minutes', () => {
  const anchorMs = Date.UTC(2025, 5, 15, 12, 34, 56, 789);

  assert.deepStrictEqual(utcWindowExample(60, anchorMs), {
    unit: 'minute',
    count: 1,
    startMs: Date.UTC(2025, 5, 15, 12, 34, 0, 0),
    endMs: anchorMs,
    exactStartMs: Date.UTC(2025, 5, 15, 12, 33, 56, 789),
  });

  assert.deepStrictEqual(utcWindowExample(15 * 60, anchorMs), {
    unit: 'minute',
    count: 15,
    startMs: Date.UTC(2025, 5, 15, 12, 20, 0, 0),
    endMs: anchorMs,
    exactStartMs: Date.UTC(2025, 5, 15, 12, 19, 56, 789),
  });

  assert.deepStrictEqual(utcWindowExample(60 * 60, anchorMs), {
    unit: 'minute',
    count: 60,
    startMs: Date.UTC(2025, 5, 15, 11, 35, 0, 0),
    endMs: anchorMs,
    exactStartMs: Date.UTC(2025, 5, 15, 11, 34, 56, 789),
  });
});

test('valid hour and day buckets across UTC day boundary: 18h, 24h, 48h', () => {
  const anchorMs = Date.UTC(2025, 4, 10, 2, 30, 15, 500);

  assert.deepStrictEqual(utcWindowExample(18 * 3600, anchorMs), {
    unit: 'hour',
    count: 18,
    startMs: Date.UTC(2025, 4, 9, 9, 0, 0, 0),
    endMs: anchorMs,
    exactStartMs: Date.UTC(2025, 4, 9, 8, 30, 15, 500),
  });

  assert.deepStrictEqual(utcWindowExample(24 * 3600, anchorMs), {
    unit: 'hour',
    count: 24,
    startMs: Date.UTC(2025, 4, 9, 3, 0, 0, 0),
    endMs: anchorMs,
    exactStartMs: Date.UTC(2025, 4, 9, 2, 30, 15, 500),
  });

  assert.deepStrictEqual(utcWindowExample(48 * 3600, anchorMs), {
    unit: 'day',
    count: 2,
    startMs: Date.UTC(2025, 4, 9, 0, 0, 0, 0),
    endMs: anchorMs,
    exactStartMs: Date.UTC(2025, 4, 8, 2, 30, 15, 500),
  });
});

test('valid day buckets across leap day: 3 days and 365 days', () => {
  const leapAnchorMs = Date.UTC(2024, 2, 1, 10, 15, 30, 0);

  assert.deepStrictEqual(utcWindowExample(3 * 86400, leapAnchorMs), {
    unit: 'day',
    count: 3,
    startMs: Date.UTC(2024, 1, 28, 0, 0, 0, 0),
    endMs: leapAnchorMs,
    exactStartMs: Date.UTC(2024, 1, 27, 10, 15, 30, 0),
  });

  const afterLeapYearAnchorMs = Date.UTC(2025, 0, 1, 0, 0, 0, 0);
  assert.deepStrictEqual(utcWindowExample(MAX_SECONDS, afterLeapYearAnchorMs), {
    unit: 'day',
    count: 365,
    startMs: Date.UTC(2024, 0, 3, 0, 0, 0, 0),
    endMs: afterLeapYearAnchorMs,
    exactStartMs: Date.UTC(2024, 0, 2, 0, 0, 0, 0),
  });
});

test('exact bucket boundary and +/-1ms for minute, hour, and day buckets', () => {
  const minuteBoundary = Date.UTC(2025, 0, 1, 0, 0, 0, 0);
  assert.deepStrictEqual(utcWindowExample(15 * 60, minuteBoundary - 1), {
    unit: 'minute',
    count: 15,
    startMs: Date.UTC(2024, 11, 31, 23, 45, 0, 0),
    endMs: minuteBoundary - 1,
    exactStartMs: Date.UTC(2024, 11, 31, 23, 44, 59, 999),
  });
  assert.deepStrictEqual(utcWindowExample(15 * 60, minuteBoundary), {
    unit: 'minute',
    count: 15,
    startMs: Date.UTC(2024, 11, 31, 23, 46, 0, 0),
    endMs: minuteBoundary,
    exactStartMs: Date.UTC(2024, 11, 31, 23, 45, 0, 0),
  });
  assert.deepStrictEqual(utcWindowExample(15 * 60, minuteBoundary + 1), {
    unit: 'minute',
    count: 15,
    startMs: Date.UTC(2024, 11, 31, 23, 46, 0, 0),
    endMs: minuteBoundary + 1,
    exactStartMs: Date.UTC(2024, 11, 31, 23, 45, 0, 1),
  });

  const leapBoundary = Date.UTC(2024, 2, 1, 0, 0, 0, 0);
  assert.deepStrictEqual(utcWindowExample(18 * 3600, leapBoundary - 1), {
    unit: 'hour',
    count: 18,
    startMs: Date.UTC(2024, 1, 29, 6, 0, 0, 0),
    endMs: leapBoundary - 1,
    exactStartMs: Date.UTC(2024, 1, 29, 5, 59, 59, 999),
  });
  assert.deepStrictEqual(utcWindowExample(18 * 3600, leapBoundary), {
    unit: 'hour',
    count: 18,
    startMs: Date.UTC(2024, 1, 29, 7, 0, 0, 0),
    endMs: leapBoundary,
    exactStartMs: Date.UTC(2024, 1, 29, 6, 0, 0, 0),
  });
  assert.deepStrictEqual(utcWindowExample(18 * 3600, leapBoundary + 1), {
    unit: 'hour',
    count: 18,
    startMs: Date.UTC(2024, 1, 29, 7, 0, 0, 0),
    endMs: leapBoundary + 1,
    exactStartMs: Date.UTC(2024, 1, 29, 6, 0, 0, 1),
  });

  assert.deepStrictEqual(utcWindowExample(48 * 3600, leapBoundary - 1), {
    unit: 'day',
    count: 2,
    startMs: Date.UTC(2024, 1, 28, 0, 0, 0, 0),
    endMs: leapBoundary - 1,
    exactStartMs: Date.UTC(2024, 1, 27, 23, 59, 59, 999),
  });
  assert.deepStrictEqual(utcWindowExample(48 * 3600, leapBoundary), {
    unit: 'day',
    count: 2,
    startMs: Date.UTC(2024, 1, 29, 0, 0, 0, 0),
    endMs: leapBoundary,
    exactStartMs: Date.UTC(2024, 1, 28, 0, 0, 0, 0),
  });
  assert.deepStrictEqual(utcWindowExample(48 * 3600, leapBoundary + 1), {
    unit: 'day',
    count: 2,
    startMs: Date.UTC(2024, 1, 29, 0, 0, 0, 0),
    endMs: leapBoundary + 1,
    exactStartMs: Date.UTC(2024, 1, 28, 0, 0, 0, 1),
  });
});

test('zero epoch and maximum valid JS Date upper bound', () => {
  assert.deepStrictEqual(utcWindowExample(60, 0), {
    unit: 'minute',
    count: 1,
    startMs: 0,
    endMs: 0,
    exactStartMs: -60_000,
  });

  assert.deepStrictEqual(utcWindowExample(48 * 3600, 0), {
    unit: 'day',
    count: 2,
    startMs: -86_400_000,
    endMs: 0,
    exactStartMs: -172_800_000,
  });

  assert.deepStrictEqual(utcWindowExample(24 * 3600, MAX_DATE_MS), {
    unit: 'hour',
    count: 24,
    startMs: 8_639_999_917_200_000,
    endMs: MAX_DATE_MS,
    exactStartMs: 8_639_999_913_600_000,
  });
});

test('invalid non-multiples, out-of-range, non-integers, and non-finite inputs', () => {
  const validAnchor = Date.UTC(2025, 0, 1, 12, 0, 0, 0);

  assert.strictEqual(utcWindowExample(90 * 60, validAnchor), null);
  assert.strictEqual(utcWindowExample(25 * 3600, validAnchor), null);
  assert.strictEqual(utcWindowExample(61, validAnchor), null);
  assert.strictEqual(utcWindowExample(3601, validAnchor), null);

  assert.strictEqual(utcWindowExample(0, validAnchor), null);
  assert.strictEqual(utcWindowExample(59, validAnchor), null);
  assert.strictEqual(utcWindowExample(-60, validAnchor), null);
  assert.strictEqual(utcWindowExample(MAX_SECONDS + 1, validAnchor), null);
  assert.strictEqual(utcWindowExample(366 * 86400, validAnchor), null);

  assert.strictEqual(utcWindowExample(60, -1), null);
  assert.strictEqual(utcWindowExample(60, MAX_DATE_MS + 1), null);
  assert.strictEqual(utcWindowExample(60, Number.MAX_SAFE_INTEGER), null);

  assert.strictEqual(utcWindowExample(60.5, validAnchor), null);
  assert.strictEqual(utcWindowExample(Number.NaN, validAnchor), null);
  assert.strictEqual(utcWindowExample(Number.POSITIVE_INFINITY, validAnchor), null);
  assert.strictEqual(utcWindowExample(Number.NEGATIVE_INFINITY, validAnchor), null);
  assert.strictEqual(utcWindowExample(Number.MAX_SAFE_INTEGER + 1, validAnchor), null);

  assert.strictEqual(utcWindowExample(60, 1000.5), null);
  assert.strictEqual(utcWindowExample(60, Number.NaN), null);
  assert.strictEqual(utcWindowExample(60, Number.POSITIVE_INFINITY), null);
  assert.strictEqual(utcWindowExample(60, Number.NEGATIVE_INFINITY), null);
  assert.strictEqual(utcWindowExample(60, Number.MAX_SAFE_INTEGER + 1), null);
});
