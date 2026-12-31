export interface SubstringMatch {
  index: number;
  length: number;
}

/**
 * Finds all 0-based line indices matching a literal case-insensitive substring across all log segments.
 */
export function findMatchingLineIndices(lines: readonly string[], query: string): number[] {
  const needle = query.trim().toLowerCase();
  if (!needle) return [];
  const matches: number[] = [];
  for (let i = 0; i < lines.length; i++) {
    if (lines[i].toLowerCase().includes(needle)) {
      matches.push(i);
    }
  }
  return matches;
}

/**
 * Locates the first literal case-insensitive match within a single line for highlighting.
 */
export function findFirstSubstringMatch(line: string, query: string): SubstringMatch | null {
  const needle = query.trim();
  if (!needle) return null;
  const idx = line.toLowerCase().indexOf(needle.toLowerCase());
  return idx >= 0 ? { index: idx, length: needle.length } : null;
}

/**
 * Resolves the next or previous matching line index across segments with wrap-around.
 */
export function nextSearchMatchLine(
  matches: readonly number[],
  currentLine: number | undefined,
  windowStart: number,
  windowSize: number,
  direction: 1 | -1,
): number | undefined {
  if (!matches.length) return undefined;
  if (direction === 1) {
    const anchor = currentLine ?? windowStart - 1;
    return matches.find((idx) => idx > anchor) ?? matches[0];
  }
  const anchor = currentLine ?? windowStart + windowSize;
  for (let i = matches.length - 1; i >= 0; i--) {
    if (matches[i] < anchor) return matches[i];
  }
  return matches[matches.length - 1];
}

export type LogProvenance = 'attempt' | 'job-summary';

/**
 * Determines whether an error excerpt is explicitly attributed to the active attempt
 * or falls back to a job-level summary without confirmed attempt provenance.
 */
export function resolveLogProvenance(job: {
  activeAttemptId?: number | null;
  errorAttemptId?: number | null;
  errorSource?: string | null;
}): LogProvenance {
  if (
    job.activeAttemptId != null &&
    job.errorSource === 'ATTEMPT' &&
    (job.errorAttemptId == null || job.errorAttemptId === job.activeAttemptId)
  ) {
    return 'attempt';
  }
  return 'job-summary';
}
