export type UtcWindowUnit = 'minute' | 'hour' | 'day';

export type UtcWindowExample = {
  unit: UtcWindowUnit;
  count: number;
  startMs: number;
  endMs: number;
  exactStartMs: number;
};

const MINUTE_SECONDS = 60;
const HOUR_SECONDS = 3600;
const DAY_SECONDS = 86400;
const MAX_SECONDS = 365 * DAY_SECONDS;
const MAX_DATE_MS = 8_640_000_000_000_000;

export function utcWindowExample(
  seconds: number,
  anchorMs: number,
): UtcWindowExample | null {
  if (
    !Number.isSafeInteger(seconds) ||
    seconds < MINUTE_SECONDS ||
    seconds > MAX_SECONDS ||
    !Number.isSafeInteger(anchorMs) ||
    anchorMs < 0 ||
    anchorMs > MAX_DATE_MS
  ) {
    return null;
  }

  let unit: UtcWindowUnit;
  let bucketSeconds: number;

  if (seconds <= HOUR_SECONDS) {
    unit = 'minute';
    bucketSeconds = MINUTE_SECONDS;
  } else if (seconds <= DAY_SECONDS) {
    unit = 'hour';
    bucketSeconds = HOUR_SECONDS;
  } else {
    unit = 'day';
    bucketSeconds = DAY_SECONDS;
  }

  if (seconds % bucketSeconds !== 0) {
    return null;
  }

  const count = seconds / bucketSeconds;
  const bucketMs = bucketSeconds * 1000;
  const endMs = anchorMs === 0 ? 0 : anchorMs;
  const bucketStartMs = endMs - (endMs % bucketMs);
  const startMs = bucketStartMs - (count - 1) * bucketMs;
  const exactStartMs = endMs - seconds * 1000;

  if (
    !Number.isSafeInteger(startMs) ||
    !Number.isSafeInteger(exactStartMs) ||
    Math.abs(startMs) > MAX_DATE_MS ||
    Math.abs(exactStartMs) > MAX_DATE_MS
  ) {
    return null;
  }

  return {
    unit,
    count,
    startMs,
    endMs,
    exactStartMs,
  };
}
