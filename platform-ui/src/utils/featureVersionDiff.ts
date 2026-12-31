import type { FeatureVersionSnapshot } from '../types/api';

export interface DiffLine {
  kind: 'same' | 'add' | 'remove';
  text: string;
  currentLine?: number;
  targetLine?: number;
}

export interface ScriptDiffResult {
  lines: DiffLine[];
  added: number;
  removed: number;
  unchanged: number;
  identical: boolean;
}

export interface FieldComparison<T> {
  changed: boolean;
  current: T;
  target: T;
}

export interface FeatureVersionDiff {
  currentVersion: number;
  targetVersion: number;
  cutoffTs: FieldComparison<number | null>;
  scriptOrigin: FieldComparison<string>;
  formulaDescription: FieldComparison<string>;
  groovy: ScriptDiffResult;
  python: ScriptDiffResult;
  hasAnyDifference: boolean;
}

export type RollbackValidationIssue =
  | 'TARGET_REQUIRED'
  | 'SAME_VERSION'
  | 'CUTOFF_REQUIRED'
  | 'REASON_REQUIRED'
  | 'REASON_TOO_LONG'
  | 'APPROVAL_REQUIRED'
  | 'CUSTOM_SCRIPT_ADMIN_ONLY';

const MAX_LCS_CELLS = 250_000;

function splitLines(text?: string | null): string[] {
  if (!text) return [];
  return text.replace(/\r\n/g, '\n').split('\n');
}

/**
 * Computes a deterministic unified line diff showing transitions from current active text
 * to the chosen historical target text (+ lines restored from target, - lines removed from current).
 */
export function computeLineDiff(currentText?: string | null, targetText?: string | null): ScriptDiffResult {
  const a = splitLines(currentText);
  const b = splitLines(targetText);

  if (a.length === b.length && a.every((line, idx) => line === b[idx])) {
    return {
      lines: a.map((text, idx) => ({ kind: 'same', text, currentLine: idx + 1, targetLine: idx + 1 })),
      added: 0,
      removed: 0,
      unchanged: a.length,
      identical: true,
    };
  }

  // Fallback for exceptionally huge scripts to guarantee O(n) responsiveness
  if (a.length * b.length > MAX_LCS_CELLS) {
    const lines: DiffLine[] = [];
    const maxLen = Math.max(a.length, b.length);
    let added = 0;
    let removed = 0;
    let unchanged = 0;
    for (let i = 0; i < maxLen; i++) {
      const ca = i < a.length ? a[i] : undefined;
      const tb = i < b.length ? b[i] : undefined;
      if (ca === tb && ca !== undefined) {
        lines.push({ kind: 'same', text: ca, currentLine: i + 1, targetLine: i + 1 });
        unchanged++;
      } else {
        if (ca !== undefined) {
          lines.push({ kind: 'remove', text: ca, currentLine: i + 1 });
          removed++;
        }
        if (tb !== undefined) {
          lines.push({ kind: 'add', text: tb, targetLine: i + 1 });
          added++;
        }
      }
    }
    return { lines, added, removed, unchanged, identical: added === 0 && removed === 0 };
  }

  const m = a.length;
  const n = b.length;
  const dp: Int32Array[] = Array.from({ length: m + 1 }, () => new Int32Array(n + 1));

  for (let i = m - 1; i >= 0; i--) {
    for (let j = n - 1; j >= 0; j--) {
      if (a[i] === b[j]) {
        dp[i][j] = dp[i + 1][j + 1] + 1;
      } else {
        dp[i][j] = dp[i + 1][j] >= dp[i][j + 1] ? dp[i + 1][j] : dp[i][j + 1];
      }
    }
  }

  const lines: DiffLine[] = [];
  let i = 0;
  let j = 0;
  let added = 0;
  let removed = 0;
  let unchanged = 0;

  while (i < m && j < n) {
    if (a[i] === b[j]) {
      lines.push({ kind: 'same', text: a[i], currentLine: i + 1, targetLine: j + 1 });
      unchanged++;
      i++;
      j++;
    } else if (dp[i + 1][j] >= dp[i][j + 1]) {
      lines.push({ kind: 'remove', text: a[i], currentLine: i + 1 });
      removed++;
      i++;
    } else {
      lines.push({ kind: 'add', text: b[j], targetLine: j + 1 });
      added++;
      j++;
    }
  }
  while (i < m) {
    lines.push({ kind: 'remove', text: a[i], currentLine: i + 1 });
    removed++;
    i++;
  }
  while (j < n) {
    lines.push({ kind: 'add', text: b[j], targetLine: j + 1 });
    added++;
    j++;
  }

  return {
    lines,
    added,
    removed,
    unchanged,
    identical: added === 0 && removed === 0,
  };
}

export function compareFeatureVersions(
  current: FeatureVersionSnapshot,
  target: FeatureVersionSnapshot,
): FeatureVersionDiff {
  const currentCutoff = current.cutoffTs ?? null;
  const targetCutoff = target.cutoffTs ?? null;
  const currentOrigin = current.scriptOrigin || 'COMPILER_TEMPLATE';
  const targetOrigin = target.scriptOrigin || 'COMPILER_TEMPLATE';
  const currentFormula = current.coreLogicSummary?.formulaDescription || '';
  const targetFormula = target.coreLogicSummary?.formulaDescription || '';

  const groovy = computeLineDiff(current.groovyScript, target.groovyScript);
  const python = computeLineDiff(current.pythonScript, target.pythonScript);

  const cutoffChanged = currentCutoff !== targetCutoff;
  const originChanged = currentOrigin !== targetOrigin;
  const formulaChanged = currentFormula !== targetFormula;

  return {
    currentVersion: current.version,
    targetVersion: target.version,
    cutoffTs: { changed: cutoffChanged, current: currentCutoff, target: targetCutoff },
    scriptOrigin: { changed: originChanged, current: currentOrigin, target: targetOrigin },
    formulaDescription: { changed: formulaChanged, current: currentFormula, target: targetFormula },
    groovy,
    python,
    hasAnyDifference: cutoffChanged || originChanged || formulaChanged || !groovy.identical || !python.identical,
  };
}

export function validateRollbackDraft(input: {
  currentVersion: number;
  targetVersion: number | null;
  cutoffTsInput: string;
  reason: string;
  approvalConfirmed: boolean;
  targetScriptOrigin?: string | null;
  isAdmin: boolean;
}): { valid: boolean; issues: RollbackValidationIssue[]; parsedCutoffTs: number | null } {
  const issues: RollbackValidationIssue[] = [];
  if (input.targetVersion == null || !Number.isSafeInteger(input.targetVersion) || input.targetVersion < 1) {
    issues.push('TARGET_REQUIRED');
  } else if (input.targetVersion === input.currentVersion) {
    issues.push('SAME_VERSION');
  }

  const trimmedCutoff = input.cutoffTsInput.trim();
  const parsed = trimmedCutoff ? Number(trimmedCutoff) : NaN;
  const validCutoff = Number.isSafeInteger(parsed) && parsed > 0;
  if (!validCutoff) {
    issues.push('CUTOFF_REQUIRED');
  }

  const trimmedReason = input.reason.trim();
  if (!trimmedReason) {
    issues.push('REASON_REQUIRED');
  } else if (trimmedReason.length > 500) {
    issues.push('REASON_TOO_LONG');
  }

  if (!input.approvalConfirmed) {
    issues.push('APPROVAL_REQUIRED');
  }

  if (input.targetScriptOrigin === 'ADMIN_CUSTOM' && !input.isAdmin) {
    issues.push('CUSTOM_SCRIPT_ADMIN_ONLY');
  }

  return {
    valid: issues.length === 0,
    issues,
    parsedCutoffTs: validCutoff ? parsed : null,
  };
}
