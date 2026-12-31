import React, { useCallback, useEffect, useMemo, useState } from 'react';
import {
  History,
  GitCompare,
  RotateCcw,
  ShieldAlert,
  AlertTriangle,
  CheckCircle2,
  RefreshCw,
  Info,
  Clock,
  User,
} from 'lucide-react';
import { ApiError, bdpApi, isAbortError } from '../api/client';
import type { FeatureMeta, FeatureVersionSnapshot, UserRole } from '../types/api';
import { useI18n } from '../i18n/I18nContext';
import { usePermission } from '../security/PermissionGate';
import { compareFeatureVersions, validateRollbackDraft } from '../utils/featureVersionDiff';

interface FeatureVersionHistoryPanelProps {
  feature: FeatureMeta;
  userRole: UserRole;
  onFeatureUpdated: (updated: FeatureMeta) => void;
  onNotify: (type: 'success' | 'error' | 'info', title: string, detail?: string) => void;
}

export const FeatureVersionHistoryPanel: React.FC<FeatureVersionHistoryPanelProps> = ({
  feature,
  userRole,
  onFeatureUpdated,
  onNotify,
}) => {
  const { t, formatDateTime } = useI18n();
  const { act } = usePermission();
  const canRollback = act('features:feature:backfill');
  const isAdmin = userRole === 'ADMIN';

  const [versions, setVersions] = useState<FeatureVersionSnapshot[]>([]);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [selectedVersion, setSelectedVersion] = useState<number | null>(null);
  const [diffLang, setDiffLang] = useState<'groovy' | 'python'>('groovy');

  // Audited Rollback Form State (explicitly preserved on 409 conflict or rollback failure)
  const [cutoffInput, setCutoffInput] = useState<string>(() =>
    feature.cutoffTs && feature.cutoffTs > 0 ? String(feature.cutoffTs) : String(Date.now()),
  );
  const [reason, setReason] = useState('');
  const [approvalConfirmed, setApprovalConfirmed] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [conflictState, setConflictState] = useState<{ expectedVersion: number; message: string } | null>(null);
  const [rollbackError, setRollbackError] = useState<{ code?: string; message: string; revertedVersion?: number } | null>(null);

  const fetchVersions = useCallback(async (preserveSelection = false) => {
    setLoading(true);
    setLoadError(null);
    try {
      const list = await bdpApi.listFeatureVersions(feature.id);
      setVersions(list);
      setSelectedVersion((prev) => {
        if (preserveSelection && prev != null && list.some((v) => v.version === prev)) {
          return prev;
        }
        const firstHistorical = list.find((v) => !v.active);
        return firstHistorical ? firstHistorical.version : (list[0]?.version ?? null);
      });
    } catch (err) {
      if (!isAbortError(err)) {
        setLoadError(err instanceof Error ? err.message : t('version.loadFailed'));
      }
    } finally {
      setLoading(false);
    }
  }, [feature.id, t]);

  useEffect(() => {
    void fetchVersions(false);
  }, [fetchVersions, feature.version]);

  const activeSnapshot = useMemo(
    () => versions.find((v) => v.active) ?? versions.find((v) => v.version === feature.version) ?? null,
    [versions, feature.version],
  );

  const selectedSnapshot = useMemo(
    () => versions.find((v) => v.version === selectedVersion) ?? null,
    [versions, selectedVersion],
  );

  const handleSelectVersion = (snap: FeatureVersionSnapshot) => {
    setSelectedVersion(snap.version);
    setConflictState(null);
    setRollbackError(null);
    if (!snap.active) {
      const defaultCutoff =
        snap.cutoffTs && snap.cutoffTs > 0
          ? String(snap.cutoffTs)
          : feature.cutoffTs && feature.cutoffTs > 0
            ? String(feature.cutoffTs)
            : String(Date.now());
      setCutoffInput(defaultCutoff);
    }
  };

  const diff = useMemo(() => {
    if (!activeSnapshot || !selectedSnapshot || selectedSnapshot.version === activeSnapshot.version) {
      return null;
    }
    return compareFeatureVersions(activeSnapshot, selectedSnapshot);
  }, [activeSnapshot, selectedSnapshot]);

  const validation = useMemo(
    () =>
      validateRollbackDraft({
        currentVersion: feature.version,
        targetVersion: selectedSnapshot ? selectedSnapshot.version : null,
        cutoffTsInput: cutoffInput,
        reason,
        approvalConfirmed,
        targetScriptOrigin: selectedSnapshot?.scriptOrigin,
        isAdmin,
      }),
    [feature.version, selectedSnapshot, cutoffInput, reason, approvalConfirmed, isAdmin],
  );

  const operationBadge = (snap: FeatureVersionSnapshot) => {
    if (snap.operation === 'ROLLBACK') {
      return {
        label:
          snap.restoredFromVersion != null
            ? `${t('version.opRollback')} · ${t('version.restoredFrom', { version: snap.restoredFromVersion })}`
            : t('version.opRollback'),
        cls: 'bg-violet-50 text-violet-700 border-violet-200 dark:bg-violet-500/15 dark:text-violet-300 dark:border-violet-500/35',
      };
    }
    if (snap.operation === 'REBUILD') {
      return {
        label: t('version.opRebuild'),
        cls: 'bg-amber-50 text-amber-800 border-amber-200 dark:bg-amber-500/15 dark:text-amber-300 dark:border-amber-500/35',
      };
    }
    return {
      label: t('version.opInitial'),
      cls: 'bg-sky-50 text-sky-700 border-sky-200 dark:bg-sky-500/15 dark:text-cyan-300 dark:border-sky-500/35',
    };
  };

  const handleReloadLatest = async () => {
    setConflictState(null);
    setRollbackError(null);
    try {
      const latest = await bdpApi.getFeature(feature.id);
      onFeatureUpdated(latest);
      await fetchVersions(true);
    } catch (err) {
      if (!isAbortError(err)) {
        onNotify('error', t('version.loadFailed'), err instanceof Error ? err.message : String(err));
      }
    }
  };

  const handleRollbackSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!canRollback || submitting || !selectedSnapshot || selectedSnapshot.active) return;
    if (!validation.valid || validation.parsedCutoffTs == null) return;

    setSubmitting(true);
    setConflictState(null);
    setRollbackError(null);
    try {
      const updated = await bdpApi.rollbackFeature(feature.id, {
        expectedVersion: feature.version,
        targetVersion: selectedSnapshot.version,
        cutoffTs: validation.parsedCutoffTs,
        approvalConfirmed: true,
        reason: reason.trim(),
      });
      onFeatureUpdated(updated);
      onNotify(
        'success',
        t('version.toastRollbackOk', { target: selectedSnapshot.version, next: updated.version }),
      );
      setReason('');
      setApprovalConfirmed(false);
      await fetchVersions(false);
    } catch (err) {
      if (isAbortError(err)) return;
      if (err instanceof ApiError && err.code === 'FEATURE_VERSION_CONFLICT') {
        // Preserve all user inputs so they can inspect the latest version and re-submit safely
        setConflictState({
          expectedVersion: feature.version,
          message: err.message,
        });
        return;
      }
      if (err instanceof ApiError && err.code === 'ROLLBACK_BACKFILL_FAILED') {
        const details = err.details as { restoredPreviousVersion?: number } | undefined;
        setRollbackError({
          code: err.code,
          message: err.message,
          revertedVersion: details?.restoredPreviousVersion ?? feature.version,
        });
        // Refresh feature and version list to confirm previous state was cleanly preserved
        try {
          const latest = await bdpApi.getFeature(feature.id);
          onFeatureUpdated(latest);
          await fetchVersions(true);
        } catch {
          // keep error banner visible
        }
        return;
      }
      setRollbackError({
        code: err instanceof ApiError ? err.code : undefined,
        message: err instanceof Error ? err.message : t('version.toastRollbackFail'),
      });
      onNotify('error', t('version.toastRollbackFail'), err instanceof Error ? err.message : String(err));
    } finally {
      setSubmitting(false);
    }
  };

  const activeScriptDiff = diff ? (diffLang === 'groovy' ? diff.groovy : diff.python) : null;

  return (
    <div className="space-y-4" data-testid="version-history-panel">
      {/* Clear Semantic Distinction Banner: Rebuild != Historical Rollback */}
      <div className="rounded-2xl border border-sky-200/80 dark:border-sky-500/30 bg-sky-50/75 dark:bg-sky-500/10 p-3.5 flex items-start gap-2.5 text-xs text-sky-900 dark:text-sky-200">
        <Info className="w-4 h-4 text-sky-600 dark:text-cyan-400 shrink-0 mt-0.5" />
        <p className="leading-relaxed">{t('version.distinctionNotice')}</p>
      </div>

      {/* Immutable Version Snapshots Timeline */}
      <div className="surface-card rounded-2xl p-4 space-y-3">
        <div className="flex items-center justify-between gap-2">
          <div className="flex items-center gap-2 text-sm font-semibold text-slate-900 dark:text-slate-100">
            <History className="w-4 h-4 text-sky-600 dark:text-cyan-400 shrink-0" />
            <span>{t('version.timelineTitle', { count: versions.length })}</span>
          </div>
          <button
            type="button"
            onClick={() => void fetchVersions(true)}
            disabled={loading || submitting}
            data-testid="version-history-refresh"
            className="min-h-[34px] px-2.5 rounded-lg bg-slate-100 hover:bg-slate-200 text-slate-700 dark:bg-slate-800 dark:hover:bg-slate-700 dark:text-slate-200 text-xs font-medium inline-flex items-center gap-1.5 transition"
          >
            <RefreshCw className={`w-3.5 h-3.5 ${loading ? 'animate-spin' : ''}`} />
            <span>{t('common.refresh')}</span>
          </button>
        </div>

        {loading && versions.length === 0 ? (
          <div className="py-6 text-center text-xs text-slate-500 dark:text-slate-400">
            {t('version.loading')}
          </div>
        ) : loadError ? (
          <div role="alert" className="rounded-xl border border-rose-200 bg-rose-50 dark:bg-rose-500/10 dark:border-rose-500/30 p-3 text-xs text-rose-700 dark:text-rose-300">
            {loadError}
          </div>
        ) : versions.length === 0 ? (
          <div className="py-6 text-center text-xs text-slate-500 dark:text-slate-400">
            {t('version.empty')}
          </div>
        ) : (
          <div className="space-y-2" data-testid="version-history-list">
            {versions.map((snap) => {
              const op = operationBadge(snap);
              const isSelected = snap.version === selectedVersion;
              return (
                <button
                  key={snap.snapshotId || `v${snap.version}`}
                  type="button"
                  onClick={() => handleSelectVersion(snap)}
                  data-testid={`version-item-v${snap.version}`}
                  aria-pressed={isSelected}
                  className={`w-full text-left rounded-xl p-3 border transition space-y-1.5 ${
                    isSelected
                      ? 'bg-sky-50/90 border-sky-400 ring-1 ring-sky-400/40 dark:bg-sky-500/15 dark:border-cyan-400'
                      : 'bg-slate-50/80 hover:bg-slate-100/80 border-slate-200/80 dark:bg-slate-900/60 dark:hover:bg-slate-800/70 dark:border-slate-800'
                  }`}
                >
                  <div className="flex flex-wrap items-center justify-between gap-2">
                    <div className="flex flex-wrap items-center gap-1.5">
                      <span className="font-mono text-sm font-bold text-slate-900 dark:text-slate-100">
                        v{snap.version}
                      </span>
                      {snap.active && (
                        <span
                          data-testid={`version-active-badge-v${snap.version}`}
                          className="inline-flex items-center gap-1 px-2 py-0.5 rounded-full text-[11px] font-semibold bg-emerald-50 text-emerald-700 border border-emerald-200 dark:bg-emerald-500/15 dark:text-emerald-300 dark:border-emerald-500/35"
                        >
                          <CheckCircle2 className="w-3 h-3" />
                          {t('version.activeBadge')}
                        </span>
                      )}
                      <span className={`px-2 py-0.5 rounded-full text-[11px] font-medium border ${op.cls}`}>
                        {op.label}
                      </span>
                      {snap.scriptOrigin && (
                        <span className="px-2 py-0.5 rounded-md text-[11px] font-mono bg-slate-100 text-slate-600 dark:bg-slate-800 dark:text-slate-300">
                          {snap.scriptOrigin === 'ADMIN_CUSTOM'
                            ? t('feat.scriptOriginCustom')
                            : t('feat.scriptOriginTemplate')}
                        </span>
                      )}
                    </div>
                    {!snap.active && (
                      <span className="text-[11px] text-sky-600 dark:text-cyan-300 font-medium">
                        {t('version.selectForDiff')}
                      </span>
                    )}
                  </div>

                  <div className="flex flex-wrap items-center gap-x-4 gap-y-1 text-xs text-slate-600 dark:text-slate-400 font-mono">
                    <span className="inline-flex items-center gap-1">
                      <Clock className="w-3 h-3 shrink-0" />
                      {t('version.cutoffLabel')}: {snap.cutoffTs ?? '—'}
                    </span>
                    <span className="inline-flex items-center gap-1">
                      <User className="w-3 h-3 shrink-0" />
                      {t('version.actorLabel')}: {snap.actor || 'system'}
                    </span>
                    {snap.createdAt && (
                      <span>{formatDateTime(snap.createdAt)}</span>
                    )}
                  </div>

                  {snap.reason && (
                    <div className="text-xs text-slate-700 dark:text-slate-300 bg-white/80 dark:bg-slate-950/60 rounded-lg px-2.5 py-1.5 border border-slate-200/70 dark:border-slate-800">
                      <span className="font-semibold">{t('version.reasonDisplay')}: </span>
                      <span>{snap.reason}</span>
                    </div>
                  )}
                </button>
              );
            })}
          </div>
        )}
      </div>

      {/* Diff Summary Panel */}
      {selectedSnapshot && activeSnapshot && (
        <div className="surface-card rounded-2xl p-4 space-y-3.5" data-testid="version-diff-panel">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div className="flex items-center gap-2 text-sm font-semibold text-slate-900 dark:text-slate-100">
              <GitCompare className="w-4 h-4 text-indigo-600 dark:text-indigo-400 shrink-0" />
              <span>
                {selectedSnapshot.active
                  ? t('version.diffSameSelected', { version: selectedSnapshot.version })
                  : t('version.diffTitle', { current: activeSnapshot.version, target: selectedSnapshot.version })}
              </span>
            </div>
          </div>

          {diff && (
            <>
              {!diff.hasAnyDifference && (
                <div className="rounded-xl bg-slate-50 dark:bg-slate-900/70 border border-slate-200 dark:border-slate-800 px-3 py-2 text-xs text-slate-600 dark:text-slate-400">
                  {t('version.diffNoChanges')}
                </div>
              )}

              {/* Structured Metadata Diff Table */}
              <div className="overflow-x-auto rounded-xl border border-slate-200 dark:border-slate-800">
                <table className="w-full text-left border-collapse text-xs">
                  <thead>
                    <tr className="bg-slate-100/80 dark:bg-slate-900/90 text-slate-600 dark:text-slate-400 border-b border-slate-200 dark:border-slate-800">
                      <th className="py-2 px-3 font-medium">{t('version.diffField')}</th>
                      <th className="py-2 px-3 font-medium">{t('version.diffCurrent', { version: activeSnapshot.version })}</th>
                      <th className="py-2 px-3 font-medium">{t('version.diffTarget', { version: selectedSnapshot.version })}</th>
                      <th className="py-2 px-3 font-medium text-right">{t('inspect.verifyColResult')}</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-slate-200/70 dark:divide-slate-800 font-mono">
                    <tr className={diff.cutoffTs.changed ? 'bg-amber-50/60 dark:bg-amber-500/10' : ''}>
                      <td className="py-2 px-3 font-sans text-slate-700 dark:text-slate-300">{t('version.cutoffLabel')}</td>
                      <td className="py-2 px-3 text-slate-900 dark:text-slate-100">{diff.cutoffTs.current ?? '—'}</td>
                      <td className="py-2 px-3 text-slate-900 dark:text-slate-100">{diff.cutoffTs.target ?? '—'}</td>
                      <td className="py-2 px-3 text-right font-sans">
                        <span className={`px-1.5 py-0.5 rounded text-[11px] font-medium ${diff.cutoffTs.changed ? 'bg-amber-100 text-amber-800 dark:bg-amber-500/20 dark:text-amber-300' : 'bg-slate-100 text-slate-600 dark:bg-slate-800 dark:text-slate-400'}`}>
                          {diff.cutoffTs.changed ? t('version.diffChanged') : t('version.diffUnchanged')}
                        </span>
                      </td>
                    </tr>
                    <tr className={diff.scriptOrigin.changed ? 'bg-amber-50/60 dark:bg-amber-500/10' : ''}>
                      <td className="py-2 px-3 font-sans text-slate-700 dark:text-slate-300">{t('version.diffScriptOrigin')}</td>
                      <td className="py-2 px-3 text-slate-900 dark:text-slate-100">{diff.scriptOrigin.current}</td>
                      <td className="py-2 px-3 text-slate-900 dark:text-slate-100">{diff.scriptOrigin.target}</td>
                      <td className="py-2 px-3 text-right font-sans">
                        <span className={`px-1.5 py-0.5 rounded text-[11px] font-medium ${diff.scriptOrigin.changed ? 'bg-amber-100 text-amber-800 dark:bg-amber-500/20 dark:text-amber-300' : 'bg-slate-100 text-slate-600 dark:bg-slate-800 dark:text-slate-400'}`}>
                          {diff.scriptOrigin.changed ? t('version.diffChanged') : t('version.diffUnchanged')}
                        </span>
                      </td>
                    </tr>
                    <tr className={diff.formulaDescription.changed ? 'bg-amber-50/60 dark:bg-amber-500/10' : ''}>
                      <td className="py-2 px-3 font-sans text-slate-700 dark:text-slate-300">{t('version.diffFormula')}</td>
                      <td className="py-2 px-3 text-slate-900 dark:text-slate-100 break-words max-w-[200px]">{diff.formulaDescription.current || '—'}</td>
                      <td className="py-2 px-3 text-slate-900 dark:text-slate-100 break-words max-w-[200px]">{diff.formulaDescription.target || '—'}</td>
                      <td className="py-2 px-3 text-right font-sans">
                        <span className={`px-1.5 py-0.5 rounded text-[11px] font-medium ${diff.formulaDescription.changed ? 'bg-amber-100 text-amber-800 dark:bg-amber-500/20 dark:text-amber-300' : 'bg-slate-100 text-slate-600 dark:bg-slate-800 dark:text-slate-400'}`}>
                          {diff.formulaDescription.changed ? t('version.diffChanged') : t('version.diffUnchanged')}
                        </span>
                      </td>
                    </tr>
                  </tbody>
                </table>
              </div>

              {/* Script Line Diff Viewer */}
              <div className="space-y-2">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <div className="flex items-center gap-1.5">
                    <button
                      type="button"
                      onClick={() => setDiffLang('groovy')}
                      data-testid="version-diff-tab-groovy"
                      className={`min-h-[34px] px-3 rounded-lg text-xs font-medium border transition ${
                        diffLang === 'groovy'
                          ? 'bg-sky-50 text-sky-700 border-sky-300 dark:bg-sky-500/15 dark:text-cyan-300 dark:border-sky-500/40'
                          : 'bg-white text-slate-600 border-slate-200 dark:bg-slate-900 dark:text-slate-400 dark:border-slate-800'
                      }`}
                    >
                      Groovy ({diff.groovy.added > 0 || diff.groovy.removed > 0 ? `+${diff.groovy.added}/-${diff.groovy.removed}` : '='})
                    </button>
                    <button
                      type="button"
                      onClick={() => setDiffLang('python')}
                      data-testid="version-diff-tab-python"
                      className={`min-h-[34px] px-3 rounded-lg text-xs font-medium border transition ${
                        diffLang === 'python'
                          ? 'bg-sky-50 text-sky-700 border-sky-300 dark:bg-sky-500/15 dark:text-cyan-300 dark:border-sky-500/40'
                          : 'bg-white text-slate-600 border-slate-200 dark:bg-slate-900 dark:text-slate-400 dark:border-slate-800'
                      }`}
                    >
                      Python ({diff.python.added > 0 || diff.python.removed > 0 ? `+${diff.python.added}/-${diff.python.removed}` : '='})
                    </button>
                  </div>
                  {activeScriptDiff && (
                    <span className="text-xs font-mono text-slate-500 dark:text-slate-400" data-testid="version-diff-stats">
                      {t('version.diffStats', { added: activeScriptDiff.added, removed: activeScriptDiff.removed })}
                    </span>
                  )}
                </div>

                {activeScriptDiff && (
                  <div
                    data-testid="version-diff-code"
                    className="rounded-xl border border-slate-200 dark:border-slate-800 bg-slate-950 text-slate-100 font-mono text-xs overflow-auto max-h-64 p-2 space-y-0.5"
                  >
                    {activeScriptDiff.lines.map((line, idx) => (
                      <div
                        key={idx}
                        className={`px-2 py-0.5 rounded whitespace-pre-wrap break-all ${
                          line.kind === 'add'
                            ? 'bg-emerald-500/20 text-emerald-200'
                            : line.kind === 'remove'
                              ? 'bg-rose-500/20 text-rose-200'
                              : 'text-slate-300/80'
                        }`}
                      >
                        <span className="inline-block w-4 select-none font-bold">
                          {line.kind === 'add' ? '+' : line.kind === 'remove' ? '-' : ' '}
                        </span>
                        {line.text}
                      </div>
                    ))}
                  </div>
                )}
              </div>
            </>
          )}
        </div>
      )}

      {/* Audited Approval & Historical Rollback Form (Explicitly Separate from Rebuild) */}
      {selectedSnapshot && !selectedSnapshot.active && (
        <div className="surface-card rounded-2xl p-4 sm:p-5 space-y-4 border-violet-200/80 dark:border-violet-500/30" data-testid="version-rollback-section">
          <div className="space-y-1">
            <h3 className="text-sm font-semibold text-slate-900 dark:text-slate-100 flex items-center gap-2">
              <RotateCcw className="w-4 h-4 text-violet-600 dark:text-violet-400 shrink-0" />
              <span>{t('version.rollbackTitle')}</span>
            </h3>
            <p className="text-xs text-slate-600 dark:text-slate-400">
              {t('version.rollbackSummary', {
                current: feature.version,
                target: selectedSnapshot.version,
                next: feature.version + 1,
              })}
            </p>
          </div>

          {!canRollback ? (
            <div className="rounded-xl border border-slate-200 dark:border-slate-800 bg-slate-50 dark:bg-slate-900/60 p-3 text-xs text-slate-600 dark:text-slate-400">
              {t('version.rollbackPermissionHint')}
            </div>
          ) : (
            <form onSubmit={handleRollbackSubmit} className="space-y-3.5" data-testid="version-rollback-form">
              {/* 409 Version Conflict Alert (preserving user input) */}
              {conflictState && (
                <div
                  role="alert"
                  data-testid="rollback-conflict-alert"
                  className="rounded-xl border border-amber-300 bg-amber-50 dark:bg-amber-500/15 dark:border-amber-500/40 p-3.5 text-xs text-amber-900 dark:text-amber-200 space-y-2"
                >
                  <div className="font-semibold flex items-center gap-1.5">
                    <AlertTriangle className="w-4 h-4 shrink-0" />
                    <span>{t('version.rollbackConflictTitle')}</span>
                  </div>
                  <p>{t('version.rollbackConflictDesc')}</p>
                  <button
                    type="button"
                    onClick={() => void handleReloadLatest()}
                    data-testid="rollback-reload-latest-btn"
                    className="min-h-[34px] px-3 rounded-lg bg-amber-600 hover:bg-amber-500 text-white font-semibold inline-flex items-center gap-1.5 transition"
                  >
                    <RefreshCw className="w-3.5 h-3.5" />
                    <span>{t('version.rollbackReloadBtn')}</span>
                  </button>
                </div>
              )}

              {/* Rollback Failure / Clean Reversal Alert (preserving user input) */}
              {rollbackError && (
                <div
                  role="alert"
                  data-testid="rollback-error-alert"
                  className="rounded-xl border border-rose-300 bg-rose-50 dark:bg-rose-500/15 dark:border-rose-500/40 p-3.5 text-xs text-rose-900 dark:text-rose-200 space-y-1"
                >
                  <div className="font-semibold flex items-center gap-1.5">
                    <ShieldAlert className="w-4 h-4 shrink-0" />
                    <span>{rollbackError.code || t('version.toastRollbackFail')}</span>
                  </div>
                  <p>
                    {rollbackError.code === 'ROLLBACK_BACKFILL_FAILED'
                      ? t('version.rollbackRevertedNotice', { version: rollbackError.revertedVersion ?? feature.version })
                      : rollbackError.message}
                  </p>
                </div>
              )}

              {/* Non-admin guard for ADMIN_CUSTOM target snapshot */}
              {validation.issues.includes('CUSTOM_SCRIPT_ADMIN_ONLY') && (
                <div
                  role="alert"
                  data-testid="rollback-admin-warning"
                  className="rounded-xl border border-rose-200 bg-rose-50 dark:bg-rose-500/10 dark:border-rose-500/30 p-3 text-xs text-rose-800 dark:text-rose-300 flex items-start gap-2"
                >
                  <ShieldAlert className="w-4 h-4 shrink-0 mt-0.5" />
                  <span>{t('version.rollbackAdminRequired')}</span>
                </div>
              )}

              <div>
                <label className="block text-xs font-medium text-slate-700 dark:text-slate-300 mb-1">
                  {t('version.rollbackCutoffLabel')}
                </label>
                <input
                  type="number"
                  min="1"
                  max={Number.MAX_SAFE_INTEGER}
                  step="1"
                  value={cutoffInput}
                  disabled={submitting}
                  onChange={(e) => setCutoffInput(e.target.value)}
                  data-testid="rollback-cutoff-input"
                  className="min-h-[42px] w-full px-3 rounded-xl bg-white dark:bg-slate-950/75 border border-slate-300/80 dark:border-slate-700 text-sm font-mono text-slate-900 dark:text-slate-100 focus:outline-none focus:ring-2 focus:ring-violet-500/35 focus:border-violet-500"
                />
              </div>

              <div>
                <div className="flex items-center justify-between mb-1">
                  <label className="block text-xs font-medium text-slate-700 dark:text-slate-300">
                    {t('version.rollbackReasonLabel')}
                  </label>
                  <span className={`text-[11px] font-mono ${reason.trim().length > 500 ? 'text-rose-600' : 'text-slate-500'}`}>
                    {reason.trim().length} / 500
                  </span>
                </div>
                <textarea
                  rows={3}
                  maxLength={520}
                  value={reason}
                  disabled={submitting}
                  onChange={(e) => setReason(e.target.value)}
                  placeholder={t('version.rollbackReasonPlaceholder', {
                    target: selectedSnapshot.version,
                    current: feature.version,
                  })}
                  data-testid="rollback-reason-input"
                  className="w-full px-3 py-2.5 rounded-xl bg-white dark:bg-slate-950/75 border border-slate-300/80 dark:border-slate-700 text-sm text-slate-900 dark:text-slate-100 focus:outline-none focus:ring-2 focus:ring-violet-500/35 focus:border-violet-500"
                />
              </div>

              <label className="flex items-start gap-2.5 text-xs text-slate-700 dark:text-slate-300 cursor-pointer select-none">
                <input
                  type="checkbox"
                  checked={approvalConfirmed}
                  disabled={submitting}
                  onChange={(e) => setApprovalConfirmed(e.target.checked)}
                  data-testid="rollback-approval-checkbox"
                  className="mt-0.5 rounded border-slate-300 dark:border-slate-600 text-violet-600 focus:ring-violet-500"
                />
                <span className="leading-relaxed">
                  {t('version.rollbackApprovalLabel', { target: selectedSnapshot.version })}
                </span>
              </label>

              <div className="flex items-center justify-end pt-1">
                <button
                  type="submit"
                  disabled={submitting || !validation.valid || Boolean(conflictState)}
                  data-testid="rollback-submit-btn"
                  className="min-h-[42px] px-4 rounded-xl bg-gradient-to-r from-violet-600 to-indigo-600 hover:from-violet-500 hover:to-indigo-500 text-white text-sm font-semibold inline-flex items-center gap-2 shadow-md shadow-violet-500/20 transition disabled:opacity-50"
                >
                  <RotateCcw className={`w-4 h-4 ${submitting ? 'animate-spin' : ''}`} />
                  <span>
                    {submitting
                      ? t('version.rollbackSubmitting')
                      : t('version.rollbackSubmit', { target: selectedSnapshot.version })}
                  </span>
                </button>
              </div>
            </form>
          )}
        </div>
      )}
    </div>
  );
};
