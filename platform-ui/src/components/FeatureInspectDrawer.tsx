import React, { useEffect, useState } from 'react';
import { createPortal } from 'react-dom';
import {
  X,
  CheckCircle2,
  Clock,
  AlertTriangle,
  Search,
  Scale,
  Code2,
  RefreshCw,
  ArrowRight,
  Database,
  Sparkles,
  History,
} from 'lucide-react';
import { ApiError, bdpApi } from '../api/client';
import type {
  FeatureMeta,
  FeatureValueQueryResponse,
  FeatureVerifyResponse,
  UserRole,
} from '../types/api';
import { CodeViewer } from './CodeViewer';
import { FeatureBackfillNotice, type BackfillActions } from './FeatureBackfillNotice';
import { FeatureVersionHistoryPanel } from './FeatureVersionHistoryPanel';
import { fxOfflineBinding, hasFeatureFailure } from '../utils/featureConfirmation';
import { useI18n } from '../i18n/I18nContext';
import { useModalBehavior } from '../hooks/useModalBehavior';

import { usePermission } from '../security/PermissionGate';
export type InspectTab = 'query' | 'verify' | 'scripts' | 'versions';

// Match the existing Java key format. String.trim() in JS would merge NBSP + BTC into BTC.
function dimensionInput(raw: string) {
  let start = 0, end = raw.length;
  while (start < end && raw.charCodeAt(start) <= 0x20) start++;
  while (end > start && raw.charCodeAt(end - 1) <= 0x20) end--;
  const key = raw.slice(start, end);
  const blank = !/[^\p{White_Space}]/u.test(key);
  const edges = blank ? [] : [key[0], key[key.length - 1]].filter(c => /\p{White_Space}/u.test(c));
  const marks = Array.from(new Set(edges), c => 'U+' + c.charCodeAt(0).toString(16).toUpperCase().padStart(4, '0'));
  return { key, blank, marks };
}

interface FeatureInspectDrawerProps {
  feature: FeatureMeta;
  userRole?: UserRole;
  initialTab?: InspectTab;
  onClose: () => void;
  onFeatureUpdated: (updated: FeatureMeta) => void;
  backfillActions: BackfillActions;
  onNotify: (type: 'success' | 'error' | 'info', title: string, detail?: string) => void;
}

export const FeatureInspectDrawer: React.FC<FeatureInspectDrawerProps> = ({
  feature,
  userRole = 'ADMIN',
  initialTab = 'query',
  onClose,
  onFeatureUpdated,
  backfillActions,
  onNotify,
}) => {
  const { t, formatNumber, formatDateTime } = useI18n();
  const { act } = usePermission();
  const isViewer = !act('features:feature:verify');
  const isFailed = hasFeatureFailure(feature);
  const retrying = backfillActions.retryingId === feature.id;

  const [activeTab, setActiveTab] = useState<InspectTab>(initialTab);
  const [scriptLang, setScriptLang] = useState<'groovy' | 'python'>('groovy');

  const [dimInputs, setDimInputs] = useState<Record<string, string>>(() => {
    const init: Record<string, string> = {};
    for (const d of feature.dimensions || []) {
      init[d] = d === 'user_id' ? 'U1001' : d === 'currency' ? 'BTC' : d === 'channel' ? 'APP' : '';
    }
    return init;
  });
  const queryEpoch = React.useRef(0);
  const inputPrefix = React.useId();
  const [querying, setQuerying] = useState(false);
  const [queryResult, setQueryResult] = useState<FeatureValueQueryResponse | null>(null);

  const [fxConflict, setFxConflict] = useState(false);
  const binding = fxOfflineBinding(feature.coreLogicSummary);
  const conflictRef = React.useRef<HTMLDivElement>(null);
  const scriptRef = React.useRef<HTMLButtonElement>(null);
  const [verifying, setVerifying] = useState(false);
  const [verifyResult, setVerifyResult] = useState<FeatureVerifyResponse | null>(null);
  const [verifyLogs, setVerifyLogs] = useState<FeatureVerifyResponse[]>([]);

  useEffect(() => {
    setActiveTab(initialTab);
  }, [initialTab, feature.id]);

  const drawerRef = useModalBehavior(true, onClose);

  useEffect(() => {
    let active = true;
    const loadLogs = async () => {
      try {
        const logs = await bdpApi.listVerifyLogs(feature.id);
        if (active) {
          setVerifyLogs(logs);
          if (logs.length > 0) {
            setVerifyResult(logs[0]);
          } else {
            setVerifyResult(null);
          }
        }
      } catch {
        // ignore initial load errors
      }
    };
    loadLogs();

    const shouldPoll =
      feature.status === 0 ||
      feature.lifecycleStage === 'REPLAYING' ||
      feature.lifecycleStage === 'WARMING_UP' ||
      feature.lifecycleStage === 'PENDING_LOAD';
    if (!shouldPoll || isFailed || retrying) {
      return () => {
        active = false;
      };
    }
    const timer = setInterval(async () => {
      if (document.visibilityState !== 'visible') return;
      try {
        const latest = await bdpApi.getFeature(feature.id);
        if (active) onFeatureUpdated(latest);
      } catch {
        // ignore poll error
      }
    }, 3000);
    return () => {
      active = false;
      clearInterval(timer);
    };
  }, [feature.id, feature.status, feature.lifecycleStage, isFailed, retrying]);

  const fields = (feature.dimensions || []).map(dim => ({
    dim, ...dimensionInput(dimInputs[dim] || ''),
  }));
  const missingKey = !fields.length || fields.some(field => field.blank);
  const compositeKeyPreview = fields
    .map(({ dim, blank, key }) => `${dim}=${blank ? '?' : key}`)
    .join('#');

  const handleQuery = async (e: React.FormEvent) => {
    e.preventDefault();
    if (missingKey || querying) return;
    const epoch = ++queryEpoch.current;
    setQueryResult(null);
    setQuerying(true);
    try {
      const res = await bdpApi.queryFeatureValue(feature.id, { dimensions: dimInputs });
      if (epoch === queryEpoch.current) setQueryResult(res);
    } catch (err) {
      if (epoch !== queryEpoch.current) return;
      onNotify('error', t('inspect.toastQueryFail'), err instanceof Error ? err.message : String(err));
    } finally {
      if (epoch === queryEpoch.current) setQuerying(false);
    }
  };

  const handleVerify = async () => {
    if (isViewer || verifying) return;
    setVerifying(true);
    try {
      const res = await bdpApi.verifyFeature(feature.id, {
        tolerance: 0,
        sampleLimit: 20,
      });
      setFxConflict(false);
      setVerifyResult(res);
      const logs = await bdpApi.listVerifyLogs(feature.id);
      setVerifyLogs(logs);
      const latestFeature = await bdpApi.getFeature(feature.id);
      onFeatureUpdated(latestFeature);
      const statusText = res.verifyStatus === 'PASSED' ? t('feat.verifyPassed') : t('feat.verifyFailed');
      onNotify(
        res.verifyStatus === 'PASSED' ? 'success' : 'error',
        t('inspect.toastVerifyOk', { status: statusText }),
        t('inspect.toastVerifyDetail', {
          total: formatNumber(res.sampleCount),
          mismatch: formatNumber(res.mismatchCount),
          tol: String(res.tolerance),
        }),
      );
    } catch (err) {
      if (err instanceof ApiError && err.code === 'FX_RATE_CONFLICT') {
        setFxConflict(true);
        requestAnimationFrame(() => {
          conflictRef.current?.focus({preventScroll:true});
          conflictRef.current?.scrollIntoView({block:'nearest'});
        });
        return;
      }
      onNotify('error', t('inspect.toastVerifyFail'), err instanceof Error ? err.message : String(err));
    } finally {
      setVerifying(false);
    }
  };

  const handleRefreshFeature = async () => {
    try {
      const latest = await bdpApi.getFeature(feature.id);
      onFeatureUpdated(latest);
    } catch {
      // ignore
    }
  };

  const online=feature.status===1 && feature.lifecycleStage==='ONLINE' && !isFailed && feature.errorMessage!=='REDEPLOY_REQUIRED';
  const statusMeta = isFailed
    ? {
        text: t('feat.statusFailed'),
        cls: 'bg-rose-50 text-rose-700 border-rose-200 dark:bg-rose-500/15 dark:text-rose-300 dark:border-rose-500/35',
      }
    : feature.lifecycleStage === 'REPLAYING'
      ? {
          text: t('feat.lifecycleReplaying'),
          cls: 'bg-indigo-50 text-indigo-700 border-indigo-200 dark:bg-indigo-500/15 dark:text-indigo-300 dark:border-indigo-500/35',
        }
      : feature.lifecycleStage === 'WARMING_UP'
        ? {
            text: t('feat.lifecycleWarmingUp'),
            cls: 'bg-amber-50 text-amber-800 border-amber-300 dark:bg-amber-500/15 dark:text-amber-300 dark:border-amber-500/40',
          }
        : online
          ? {
              text: t('feat.statusOnline'),
              cls: 'bg-emerald-50 text-emerald-700 border-emerald-200 dark:bg-emerald-500/15 dark:text-emerald-300 dark:border-emerald-500/35',
            }
          : {
              text: t(feature.status===3 || feature.lifecycleStage==='DISABLED'?'feat.statusDisabled':'feat.statusPending'),
              cls: 'bg-amber-50 text-amber-700 border-amber-200 dark:bg-amber-500/15 dark:text-amber-300 dark:border-amber-500/35',
            };

  const step1Done = true;
  const step2Done = !isFailed &&
    (feature.backfillStatus === 'READY' || feature.backfillStatus === 'NONE' || online);
  const step3Done = !isFailed &&
    (online || (feature.totalSubtasks>0 && feature.ackedSubtasks > 0 && feature.ackedSubtasks >= feature.totalSubtasks));
  const step4Done = online;

  const steps = [
    { idx: 1, title: t('inspect.step1'), sub: t('inspect.step1Sub'), done: step1Done, active: false },
    {
      idx: 2,
      title: t('inspect.step2'),
      sub:
        feature.backfillStatus === 'NONE'
          ? t('inspect.step2None')
          : t('inspect.step2Status', { status: feature.backfillStatus }),
      done: step2Done,
      active: !step2Done && !isFailed,
    },
    {
      idx: 3,
      title: t('inspect.step3'),
      sub:
        feature.totalSubtasks > 0
          ? t('inspect.step3Ack', { acked: feature.ackedSubtasks, total: feature.totalSubtasks })
          : step4Done
            ? t('inspect.step3Done')
            : t('inspect.step3Wait'),
      done: step3Done,
      active: step2Done && !step3Done && !isFailed,
    },
    {
      idx: 4,
      title: t('inspect.step4'),
      sub: statusMeta.text,
      done: step4Done,
      active: false,
    },
  ];

  const completedSteps = steps.filter((s) => s.done).length;
  const progressPct = Math.round((completedSteps / steps.length) * 100);

  return createPortal(
    <div
      className="fixed inset-0 !mt-0 z-50 bg-slate-900/50 dark:bg-black/75 backdrop-blur-sm flex justify-end"
      role="dialog"
      aria-modal="true"
      data-testid="feature-inspect-drawer"
      onClick={onClose}
    >
      <div
        ref={drawerRef}
        className="w-full max-w-full sm:max-w-3xl bg-[#f7f9fe] dark:bg-[#0a101d] border-l border-slate-200 dark:border-slate-800 h-[100dvh] flex flex-col shadow-2xl overflow-hidden"
        onClick={(e) => e.stopPropagation()}
      >
        {/* Top Luminous Accent Bar */}
        <div className="h-1 bg-gradient-to-r from-sky-500 via-indigo-500 to-emerald-400 shrink-0" />

        {/* Drawer Header */}
        <div className="px-4 sm:px-6 py-4 border-b border-slate-200/80 dark:border-slate-800 flex items-start justify-between gap-3 bg-white/90 dark:bg-slate-900/90 backdrop-blur-md shrink-0">
          <div className="min-w-0">
            <div className="flex items-center gap-2 flex-wrap">
              <span className={`inline-flex items-center gap-1.5 px-2.5 py-0.5 rounded-full text-xs font-medium border ${statusMeta.cls}`}>
                <span className="w-1.5 h-1.5 rounded-full bg-current" />
                {statusMeta.text}
              </span>
              <span className="text-xs font-mono px-2 py-0.5 rounded-md bg-slate-100 text-slate-600 dark:bg-slate-800 dark:text-slate-300">
                v{feature.version}
              </span>
              <span className="text-xs font-mono text-slate-500 dark:text-slate-400">
                {feature.metricType} · {feature.windowType}
              </span>
              {(feature.lateDroppedEvents ?? 0) > 0 && (
                <span className="px-2 py-0.5 rounded-full text-[11px] font-mono font-semibold bg-amber-50 text-amber-800 border border-amber-300 dark:bg-amber-500/15 dark:text-amber-300 dark:border-amber-500/35">
                  {t('feat.lateDroppedBadge', { count: formatNumber(feature.lateDroppedEvents) })}
                </span>
              )}
              {feature.scriptOrigin && (
                <span className="px-2 py-0.5 rounded-md text-[11px] font-mono bg-slate-100 text-slate-600 dark:bg-slate-800 dark:text-slate-300">
                  {feature.scriptOrigin === 'ADMIN_CUSTOM'
                    ? t('feat.scriptOriginCustom')
                    : t('feat.scriptOriginTemplate')}
                </span>
              )}
            </div>
            <h2 className="text-base sm:text-lg font-semibold text-slate-900 dark:text-slate-100 mt-1.5 break-words">
              {feature.featureName}
            </h2>
            <div className="text-xs font-mono text-slate-500 dark:text-slate-400 mt-0.5 break-all">
              #{feature.id} · {feature.featureCode}
            </div>
          </div>

          <div className="flex items-center gap-1.5 shrink-0">
            <button
              type="button"
              onClick={handleRefreshFeature}
              disabled={retrying}
              aria-label={t('common.refresh')}
              className="min-w-[42px] min-h-[42px] rounded-xl bg-slate-100 hover:bg-slate-200 text-slate-600 dark:bg-slate-800 dark:hover:bg-slate-700 dark:text-slate-200 flex items-center justify-center transition"
            >
              <RefreshCw className="w-4 h-4" />
            </button>
            <button
              type="button"
              onClick={onClose}
              aria-label={t('common.close')}
              data-testid="inspect-drawer-close"
              className="min-w-[42px] min-h-[42px] rounded-xl bg-slate-100 hover:bg-slate-200 text-slate-600 dark:bg-slate-800 dark:hover:bg-slate-700 dark:text-slate-200 flex items-center justify-center transition"
            >
              <X className="w-5 h-5" />
            </button>
          </div>
        </div>

        {/* Drawer Tabs */}
        <div className="px-4 sm:px-6 border-b border-slate-200/80 dark:border-slate-800 flex items-center gap-1 bg-white/75 dark:bg-slate-900/70 shrink-0 overflow-x-auto no-scrollbar">
          {(
            [
              { id: 'query', label: t('inspect.tabQuery'), icon: Search },
              { id: 'verify', label: t('inspect.tabVerify'), icon: Scale },
              { id: 'scripts', label: t('inspect.tabScripts'), icon: Code2 },
              { id: 'versions', label: t('inspect.tabVersions'), icon: History },
            ] as const
          ).filter(tab => tab.id !== 'query' || act('features:feature:query')).map((tab) => {
            const Icon = tab.icon;
            const active = activeTab === tab.id;
            return (
              <button
                key={tab.id}
                type="button"
                onClick={() => setActiveTab(tab.id)}
                data-testid={`inspect-tab-${tab.id}`}
                className={`min-h-[46px] inline-flex items-center gap-2 px-3.5 text-sm font-medium border-b-2 whitespace-nowrap transition ${
                  active
                    ? 'border-sky-500 text-sky-600 dark:border-cyan-400 dark:text-cyan-300'
                    : 'border-transparent text-slate-500 hover:text-slate-900 dark:text-slate-400 dark:hover:text-slate-100'
                }`}
              >
                <Icon className="w-4 h-4 shrink-0" />
                <span>{tab.label}</span>
              </button>
            );
          })}
        </div>

        {/* Tab Body */}
        <div className="flex-1 overflow-y-auto px-4 sm:px-6 py-5 space-y-5 safe-bottom">
          <FeatureBackfillNotice key={feature.id} feature={feature} {...backfillActions} inDrawer />
          {/* TAB 1: Live Value Query */}
          {activeTab === 'query' && act('features:feature:query') && (
            <div className="space-y-4">
              <form onSubmit={handleQuery} className="surface-card rounded-2xl p-4 sm:p-5 space-y-4">
                <div className="space-y-1">
                  <h3 className="text-base font-semibold text-slate-900 dark:text-slate-100">{t('inspect.queryTitle')}</h3>
                  <div className="inline-flex items-center gap-1.5 text-xs font-mono px-2.5 py-1 rounded-lg bg-slate-100 dark:bg-slate-800/90 text-sky-700 dark:text-cyan-300 break-all">
                    {compositeKeyPreview}
                  </div>
                </div>

                <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
                  {fields.map(({ dim, blank, marks }, i) => (
                    <div key={dim}>
                      <label htmlFor={`${inputPrefix}-${i}`} className="block text-[13px] font-mono text-slate-600 dark:text-slate-300 mb-1">{dim}</label>
                      <input
                        required
                        id={`${inputPrefix}-${i}`}
                        aria-invalid={blank}
                        aria-describedby={blank || marks.length ? `${inputPrefix}-hint-${i}` : undefined}
                        value={dimInputs[dim] || ''}
                        onChange={(e) => {
                          queryEpoch.current++;
                          setQuerying(false);
                          setQueryResult(null);
                          setDimInputs({ ...dimInputs, [dim]: e.target.value });
                        }}
                        placeholder={t('inspect.queryPlaceholder', { dim })}
                        data-testid={`inspect-dim-input-${dim}`}
                        className="min-h-[44px] w-full px-3.5 rounded-xl bg-white dark:bg-slate-950/70 border border-slate-300/80 dark:border-slate-700 text-sm font-mono text-slate-900 dark:text-slate-100 focus:outline-none focus:ring-2 focus:ring-sky-500/35 focus:border-sky-500"
                      />
                      {(blank || marks.length > 0) && (
                        <p id={`${inputPrefix}-hint-${i}`} role="status"
                           className="mt-1 text-sm text-amber-800 dark:text-amber-200">
                          {blank ? t('inspect.blankKey') : t('inspect.keyEdge', { codes: marks.join(', ') })}
                        </p>
                      )}
                    </div>
                  ))}
                </div>

                <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-2.5 pt-1">
                  <span className="text-xs font-mono text-slate-500 dark:text-slate-400 break-all">
                    {feature.storageType} · {feature.targetTable}
                  </span>
                  <button
                    type="submit"
                    disabled={querying || missingKey}
                    data-testid="inspect-query-submit"
                    className="min-h-[44px] px-5 rounded-xl bg-gradient-to-r from-sky-500 to-indigo-500 hover:from-sky-400 hover:to-indigo-400 text-white text-sm font-semibold inline-flex items-center justify-center gap-2 shadow-md shadow-sky-500/20 transition disabled:opacity-60 shrink-0"
                  >
                    <Search className="w-4 h-4" />
                    <span>{querying ? t('inspect.querying') : t('inspect.querySubmit')}</span>
                  </button>
                </div>
              </form>

              {queryResult && (
                <div className="surface-card rounded-2xl p-4 sm:p-5 space-y-4" data-testid="inspect-query-result">
                  <div className="flex flex-wrap items-center justify-between gap-2">
                    <div className="flex items-center gap-2">
                      {queryResult.found ? (
                        <CheckCircle2 className="w-5 h-5 text-emerald-500 dark:text-emerald-400 shrink-0" />
                      ) : (
                        <AlertTriangle className="w-5 h-5 text-amber-500 dark:text-amber-400 shrink-0" />
                      )}
                      <span className="text-sm font-semibold text-slate-900 dark:text-slate-100">
                        {queryResult.found ? t('inspect.queryFound') : t('inspect.queryNotFound')}
                      </span>
                    </div>
                    <span className="text-xs font-mono text-slate-500 dark:text-slate-400 break-all">
                      {queryResult.compositeKey}
                    </span>
                  </div>

                  <div className="grid grid-cols-1 sm:grid-cols-3 gap-3">
                    <div className="rounded-2xl bg-slate-50 dark:bg-slate-900/70 border border-slate-200/80 dark:border-slate-800 p-4">
                      <div className="text-xs font-medium text-slate-500 dark:text-slate-400">{t('inspect.tileBase')}</div>
                      <div className="text-2xl font-bold font-mono tabular-nums text-slate-900 dark:text-slate-100 mt-1.5 break-all">
                        {formatNumber(queryResult.baseVal, { maximumFractionDigits: 6 })}
                      </div>
                      <div className="text-xs text-slate-500 dark:text-slate-400 mt-1">{t('inspect.tileBaseSub')}</div>
                    </div>

                    <div className="rounded-2xl bg-sky-50/70 dark:bg-sky-500/10 border border-sky-200/80 dark:border-sky-500/25 p-4">
                      <div className="text-xs font-medium text-sky-700 dark:text-sky-300">{t('inspect.tileDelta')}</div>
                      <div className="text-2xl font-bold font-mono tabular-nums text-sky-600 dark:text-cyan-300 mt-1.5 break-all">
                        +{formatNumber(queryResult.rtDelta, { maximumFractionDigits: 6 })}
                      </div>
                      <div className="text-xs text-sky-700/70 dark:text-sky-300/70 mt-1">{t('inspect.tileDeltaSub')}</div>
                    </div>

                    <div className="rounded-2xl bg-gradient-to-br from-emerald-50 to-teal-50/70 dark:from-emerald-500/15 dark:to-teal-500/10 border border-emerald-300/70 dark:border-emerald-500/35 p-4 shadow-sm">
                      <div className="flex items-center gap-1.5 text-xs font-semibold text-emerald-700 dark:text-emerald-300">
                        <Sparkles className="w-3.5 h-3.5" />
                        <span>{t('inspect.tileTotal')}</span>
                      </div>
                      <div
                        data-testid="inspect-total-val"
                        className="text-2xl font-bold font-mono tabular-nums text-emerald-950 dark:text-white mt-1.5 break-all"
                      >
                        {formatNumber(queryResult.totalVal, { maximumFractionDigits: 6 })}
                      </div>
                      <div className="text-xs font-mono text-emerald-700/80 dark:text-emerald-200/70 mt-1">
                        v{queryResult.version || feature.version} ·{' '}
                        {queryResult.updatedAt ? formatDateTime(queryResult.updatedAt) : t('common.unknown')}
                      </div>
                    </div>
                  </div>
                </div>
              )}
            </div>
          )}

          {/* TAB 2: Independent Doris Reconciliation */}
          {activeTab === 'verify' && (
            <div className="space-y-4">
              <div className="surface-card rounded-2xl p-4 sm:p-5 flex flex-col sm:flex-row sm:items-end justify-between gap-4">
                <div className="space-y-1 min-w-0">
                  <h3 className="text-base font-semibold text-slate-900 dark:text-slate-100">{t('inspect.verifyTitle')}</h3>
                  <p className="text-sm text-slate-600 dark:text-slate-400">{t('inspect.verifyDesc')}</p>
                </div>

                {!isViewer && (
                  <div className="flex items-end gap-2.5 shrink-0">
                    <div>
                      <label className="block text-xs text-slate-500 dark:text-slate-400 mb-1">{t('inspect.verifyTolerance')}</label>
                      <input
                        value="0" readOnly
                        className="min-h-[44px] w-28 px-3 rounded-xl bg-white dark:bg-slate-950/70 border border-slate-300/80 dark:border-slate-700 text-sm font-mono text-slate-900 dark:text-slate-100"
                      />
                    </div>
                    <button
                      type="button"
                      disabled={verifying}
                      data-testid="inspect-verify-submit"
                      onClick={handleVerify}
                      className="min-h-[44px] px-4 rounded-xl bg-gradient-to-r from-sky-500 to-indigo-500 hover:from-sky-400 hover:to-indigo-400 text-white text-sm font-semibold inline-flex items-center gap-2 shadow-md shadow-sky-500/20 transition disabled:opacity-60"
                    >
                      <Scale className="w-4 h-4" />
                      <span>{verifying ? t('inspect.verifyRunning') : t('inspect.verifyRun')}</span>
                    </button>
                  </div>
                )}
              </div>

              {fxConflict && <div ref={conflictRef} tabIndex={-1} role="alert"
                  className="fx-conflict" data-testid="inspect-fx-conflict">
                <h3>{t('ux.fxConflictTitle')}</h3>
                <p>{t('ux.fxConflictRule')}</p>
                <p>{t('ux.fxConflictFix')}</p>
                {binding && <p>{t('ux.fxDetails')} · <code>{binding}</code></p>}
                <code>FX_RATE_CONFLICT</code>
                {(feature.pythonScript || feature.groovyScript) && <button type="button" className="bd-btn"
                  onClick={()=>{
                    setScriptLang(feature.pythonScript ? 'python' : 'groovy');
                    setActiveTab('scripts');
                    requestAnimationFrame(()=>{
                      scriptRef.current?.focus({preventScroll:true});
                      scriptRef.current?.scrollIntoView({block:'center'});
                    });
                  }}>{t('ux.fxCheckScripts')}</button>}
              </div>}
              {fxConflict && verifyResult && <h3 className="font-semibold">{t('ux.fxPastResult')}</h3>}
              {!verifyResult ? fxConflict ? null : (
                <div className="surface-card rounded-2xl p-8 text-center text-sm text-slate-500 dark:text-slate-400">
                  {t('inspect.verifyEmpty')}
                </div>
              ) : (
                <div className="surface-card rounded-2xl p-4 sm:p-5 space-y-4">
                  <div className="flex flex-wrap items-center justify-between gap-2">
                    <div className="flex items-center gap-2.5 flex-wrap">
                      <span
                        className={`px-3 py-1 rounded-full text-xs font-semibold border ${
                          verifyResult.verifyStatus === 'PASSED'
                            ? 'bg-emerald-50 text-emerald-700 border-emerald-200 dark:bg-emerald-500/15 dark:text-emerald-300 dark:border-emerald-500/35'
                            : 'bg-rose-50 text-rose-700 border-rose-200 dark:bg-rose-500/15 dark:text-rose-300 dark:border-rose-500/35'
                        }`}
                      >
                        {verifyResult.verifyStatus === 'PASSED' ? t('feat.verifyPassed') : t('feat.verifyFailed')}
                      </span>
                      <span className="text-[13px] text-slate-700 dark:text-slate-300 tabular-nums">
                        {t('inspect.verifySummary', {
                          total: formatNumber(verifyResult.sampleCount),
                          passed: formatNumber(verifyResult.sampleCount - verifyResult.mismatchCount),
                          mismatch: formatNumber(verifyResult.mismatchCount),
                          tol: String(verifyResult.tolerance),
                        })}
                      </span>
                    </div>
                    <span className="text-xs font-mono text-slate-500 dark:text-slate-400 tabular-nums">
                      #{verifyResult.logId} · {formatDateTime(verifyResult.verifiedAt)}
                    </span>
                  </div>

                  {/* Mobile Stacked Comparison Cards (< sm) */}
                  <div className="sm:hidden space-y-2.5">
                    {verifyResult.items.map((item) => (
                      <div
                        key={item.compositeKey}
                        className={`rounded-xl border p-3 space-y-2 ${
                          item.passed
                            ? 'bg-slate-50/80 border-slate-200 dark:bg-slate-900/60 dark:border-slate-800'
                            : 'bg-rose-50/80 border-rose-200 dark:bg-rose-500/10 dark:border-rose-500/35'
                        }`}
                      >
                        <div className="flex items-center justify-between gap-2">
                          <span className="text-xs font-mono text-sky-700 dark:text-cyan-300 break-all">
                            {item.compositeKey}
                          </span>
                          <span
                            className={`px-2 py-0.5 rounded text-xs font-medium shrink-0 ${
                              item.passed
                                ? 'bg-emerald-100 text-emerald-700 dark:bg-emerald-500/15 dark:text-emerald-300'
                                : 'bg-rose-100 text-rose-700 dark:bg-rose-500/15 dark:text-rose-300'
                            }`}
                          >
                            {item.passed ? t('inspect.verifyItemPass') : t('inspect.verifyItemFail')}
                          </span>
                        </div>
                        <div className="grid grid-cols-3 gap-2 text-xs font-mono tabular-nums">
                          <div>
                            <div className="text-[11px] font-sans text-slate-500 dark:text-slate-400">
                              {t('inspect.verifyColOnline')}
                            </div>
                            <div className="text-slate-900 dark:text-slate-100 font-medium">
                              {item.onlineValue !== null ? formatNumber(item.onlineValue, { maximumFractionDigits: 4 }) : 'NULL'}
                            </div>
                          </div>
                          <div>
                            <div className="text-[11px] font-sans text-slate-500 dark:text-slate-400">
                              {t('inspect.verifyColOffline')}
                            </div>
                            <div className="text-slate-900 dark:text-slate-100 font-medium">
                              {item.offlineExpectedValue !== null
                                ? formatNumber(item.offlineExpectedValue, { maximumFractionDigits: 4 })
                                : 'NULL'}
                            </div>
                          </div>
                          <div>
                            <div className="text-[11px] font-sans text-slate-500 dark:text-slate-400">
                              {t('inspect.verifyColDelta')}
                            </div>
                            <div className={item.passed ? 'text-emerald-600 dark:text-emerald-300 font-medium' : 'text-rose-600 dark:text-rose-300 font-medium'}>
                              {formatNumber(item.delta, { minimumFractionDigits: 4, maximumFractionDigits: 6 })}
                            </div>
                          </div>
                        </div>
                      </div>
                    ))}
                  </div>

                  {/* Desktop & Tablet Comparison Table (>= sm) */}
                  <div className="hidden sm:block overflow-x-auto rounded-xl border border-slate-200 dark:border-slate-800">
                    <table className="w-full text-left border-collapse text-[13px]">
                      <thead>
                        <tr className="bg-slate-100/80 dark:bg-slate-900/90 text-slate-600 dark:text-slate-400 border-b border-slate-200 dark:border-slate-800">
                          <th className="py-2.5 px-3 font-medium whitespace-nowrap">{t('inspect.verifyColKey')}</th>
                          <th className="py-2.5 px-3 font-medium text-right whitespace-nowrap">
                            {t('inspect.verifyColOnline')}
                          </th>
                          <th className="py-2.5 px-3 font-medium text-right whitespace-nowrap">
                            {t('inspect.verifyColOffline')}
                          </th>
                          <th className="py-2.5 px-3 font-medium text-right whitespace-nowrap">
                            {t('inspect.verifyColDelta')}
                          </th>
                          <th className="py-2.5 px-3 font-medium text-center whitespace-nowrap">
                            {t('inspect.verifyColResult')}
                          </th>
                        </tr>
                      </thead>
                      <tbody className="divide-y divide-slate-200/70 dark:divide-slate-800 font-mono tabular-nums">
                        {verifyResult.items.map((item) => (
                          <tr
                            key={item.compositeKey}
                            className={
                              item.passed
                                ? 'hover:bg-slate-50 dark:hover:bg-slate-800/40'
                                : 'bg-rose-50/70 dark:bg-rose-500/10'
                            }
                          >
                            <td className="py-2.5 px-3 text-sky-700 dark:text-cyan-300 whitespace-nowrap">
                              {item.compositeKey}
                            </td>
                            <td className="py-2.5 px-3 text-right text-slate-900 dark:text-slate-100">
                              {item.onlineValue !== null
                                ? formatNumber(item.onlineValue, { maximumFractionDigits: 6 })
                                : 'NULL'}
                            </td>
                            <td className="py-2.5 px-3 text-right text-slate-900 dark:text-slate-100">
                              {item.offlineExpectedValue !== null
                                ? formatNumber(item.offlineExpectedValue, { maximumFractionDigits: 6 })
                                : 'NULL'}
                            </td>
                            <td
                              className={`py-2.5 px-3 text-right font-medium ${
                                item.passed ? 'text-emerald-600 dark:text-emerald-300' : 'text-rose-600 dark:text-rose-300'
                              }`}
                            >
                              {formatNumber(item.delta, { minimumFractionDigits: 6, maximumFractionDigits: 6 })}
                            </td>
                            <td className="py-2.5 px-3 text-center font-sans">
                              <span
                                className={`inline-block px-2 py-0.5 rounded-md text-xs font-medium ${
                                  item.passed
                                    ? 'bg-emerald-100 text-emerald-700 dark:bg-emerald-500/15 dark:text-emerald-300'
                                    : 'bg-rose-100 text-rose-700 dark:bg-rose-500/15 dark:text-rose-300'
                                }`}
                              >
                                {item.passed ? t('inspect.verifyItemPass') : t('inspect.verifyItemFail')}
                              </span>
                            </td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  </div>

                  {verifyResult.offlineSql && (
                    <div>
                      <div className="text-xs font-medium text-slate-500 dark:text-slate-400 mb-1.5">
                        {t('inspect.verifySqlLabel')}
                      </div>
                      <CodeViewer code={verifyResult.offlineSql} language="sql" maxHeightClass="max-h-40" />
                    </div>
                  )}
                </div>
              )}

              {verifyLogs.length > 1 && (
                <div className="space-y-2">
                  <div className="text-[13px] font-medium text-slate-600 dark:text-slate-400">
                    {t('inspect.verifyHistory', { count: verifyLogs.length })}
                  </div>
                  <div className="space-y-2">
                    {verifyLogs.map((log) => (
                      <button
                        key={log.logId}
                        type="button"
                        onClick={() => setVerifyResult(log)}
                        className="w-full min-h-[48px] text-left rounded-xl surface-card surface-interactive px-4 py-2.5 flex items-center justify-between gap-2 text-[13px]"
                      >
                        <div className="flex items-center gap-2.5 min-w-0">
                          <span
                            className={`px-2 py-0.5 rounded text-xs font-medium shrink-0 ${
                              log.verifyStatus === 'PASSED'
                                ? 'bg-emerald-100 text-emerald-700 dark:bg-emerald-500/15 dark:text-emerald-300'
                                : 'bg-rose-100 text-rose-700 dark:bg-rose-500/15 dark:text-rose-300'
                            }`}
                          >
                            {log.verifyStatus === 'PASSED' ? t('feat.verifyPassed') : t('feat.verifyFailed')}
                          </span>
                          <span className="font-mono text-slate-700 dark:text-slate-300 truncate">
                            #{log.logId} · {formatNumber(log.sampleCount)} / {formatNumber(log.mismatchCount)}
                          </span>
                        </div>
                        <span className="text-xs text-slate-500 dark:text-slate-400 font-mono tabular-nums inline-flex items-center gap-1 shrink-0">
                          {formatDateTime(log.verifiedAt)}
                          <ArrowRight className="w-3.5 h-3.5" />
                        </span>
                      </button>
                    ))}
                  </div>
                </div>
              )}
            </div>
          )}

          {/* TAB 3: Scripts & Technical Details */}
          {activeTab === 'scripts' && (
            <div className="space-y-5">
              {/* Rich 4-Stage Pipeline Progress Card */}
              <div className="surface-card rounded-2xl p-4 space-y-3.5">
                <div className="flex items-center justify-between text-xs">
                  <span className="font-semibold text-slate-700 dark:text-slate-200">
                    Pipeline Status
                  </span>
                  <span className="font-mono font-semibold text-sky-600 dark:text-cyan-300">
                    {progressPct}%
                  </span>
                </div>
                <div className="h-2 rounded-full bg-slate-200/80 dark:bg-slate-800 overflow-hidden">
                  <div
                    className={`h-full rounded-full transition-all duration-500 ${
                      isFailed
                        ? 'bg-gradient-to-r from-rose-500 to-amber-500'
                        : 'bg-gradient-to-r from-sky-500 via-indigo-500 to-emerald-400'
                    }`}
                    style={{ width: `${progressPct}%` }}
                  />
                </div>
                <div className="grid grid-cols-2 lg:grid-cols-4 gap-2.5">
                  {steps.map((s) => (
                    <div
                      key={s.idx}
                      className={`rounded-xl px-3 py-2.5 border flex items-center gap-2.5 ${
                        s.done
                          ? 'bg-emerald-50/80 border-emerald-200 dark:bg-emerald-500/10 dark:border-emerald-500/30'
                          : s.active
                            ? 'bg-sky-50/80 border-sky-200 dark:bg-sky-500/10 dark:border-sky-500/35'
                            : 'bg-slate-50 border-slate-200 dark:bg-slate-900/60 dark:border-slate-800'
                      }`}
                    >
                      <div
                        className={`w-6 h-6 rounded-full flex items-center justify-center text-xs font-semibold shrink-0 ${
                          s.done
                            ? 'bg-emerald-500 text-white'
                            : s.active
                              ? 'bg-sky-500 text-white animate-pulse'
                              : 'bg-slate-200 text-slate-600 dark:bg-slate-800 dark:text-slate-400'
                        }`}
                      >
                        {s.done ? <CheckCircle2 className="w-3.5 h-3.5" /> : s.active ? <Clock className="w-3.5 h-3.5" /> : s.idx}
                      </div>
                      <div className="min-w-0">
                        <div className="text-xs font-semibold text-slate-900 dark:text-slate-100 truncate">{s.title}</div>
                        <div className="text-[11px] text-slate-500 dark:text-slate-400 truncate">{s.sub}</div>
                      </div>
                    </div>
                  ))}
                </div>
              </div>

              {/* Technical Metadata Block */}
              <div className="surface-card rounded-2xl p-4 space-y-3">
                <div className="text-sm font-semibold text-slate-900 dark:text-slate-100 flex items-center gap-2">
                  <Database className="w-4 h-4 text-sky-600 dark:text-cyan-400" />
                  <span>{t('inspect.techMetaTitle')}</span>
                </div>
                <div className="grid grid-cols-1 sm:grid-cols-2 gap-3 text-sm">
                  <div className="rounded-xl bg-slate-50 dark:bg-slate-900/60 border border-slate-200/70 dark:border-slate-800 p-3">
                    <div className="text-xs text-slate-500 dark:text-slate-400">{t('inspect.techStorage')}</div>
                    <div className="font-mono text-slate-900 dark:text-slate-100 mt-0.5 break-all">
                      {feature.storageType} · {feature.targetTable}
                    </div>
                  </div>
                  <div className="rounded-xl bg-slate-50 dark:bg-slate-900/60 border border-slate-200/70 dark:border-slate-800 p-3">
                    <div className="text-xs text-slate-500 dark:text-slate-400">{t('inspect.techAck')}</div>
                    <div className="font-mono tabular-nums text-slate-900 dark:text-slate-100 mt-0.5">
                      {feature.totalSubtasks > 0 ? `${feature.ackedSubtasks} / ${feature.totalSubtasks}` : t('common.unknown')}
                    </div>
                  </div>
                  <div className="rounded-xl bg-slate-50 dark:bg-slate-900/60 border border-slate-200/70 dark:border-slate-800 p-3">
                    <div className="text-xs text-slate-500 dark:text-slate-400">{t('inspect.techBackfill')}</div>
                    <div className="text-slate-900 dark:text-slate-100 mt-0.5 break-words">
                      <span className="font-mono">{feature.backfillStatus}</span>
                      {feature.backfillMessage ? ` — ${feature.backfillMessage}` : ''}
                    </div>
                  </div>
                  <div className="rounded-xl bg-slate-50 dark:bg-slate-900/60 border border-slate-200/70 dark:border-slate-800 p-3">
                    <div className="text-xs text-slate-500 dark:text-slate-400">{t('inspect.techCutoff')}</div>
                    <div className="font-mono tabular-nums text-slate-900 dark:text-slate-100 mt-0.5">
                      {feature.cutoffTs ? formatDateTime(feature.cutoffTs) : t('common.none')}
                    </div>
                  </div>
                </div>
              </div>

              {/* Groovy / Python Source Viewer */}
              <div className="space-y-3">
                <div className="flex flex-wrap items-center gap-2">
                  <button
                    type="button"
                    ref={scriptLang==='groovy' ? scriptRef : undefined}
                    onClick={() => setScriptLang('groovy')}
                    className={`min-h-[40px] px-3.5 rounded-xl text-sm font-medium border transition ${
                      scriptLang === 'groovy'
                        ? 'bg-sky-50 text-sky-700 border-sky-300 dark:bg-sky-500/15 dark:text-cyan-300 dark:border-sky-500/40'
                        : 'bg-white text-slate-600 border-slate-200 dark:bg-slate-900 dark:text-slate-400 dark:border-slate-800'
                    }`}
                  >
                    {t('feat.codeGroovyTab')}
                  </button>
                  <button
                    type="button"
                    ref={scriptLang==='python' ? scriptRef : undefined}
                    onClick={() => setScriptLang('python')}
                    className={`min-h-[40px] px-3.5 rounded-xl text-sm font-medium border transition ${
                      scriptLang === 'python'
                        ? 'bg-sky-50 text-sky-700 border-sky-300 dark:bg-sky-500/15 dark:text-cyan-300 dark:border-sky-500/40'
                        : 'bg-white text-slate-600 border-slate-200 dark:bg-slate-900 dark:text-slate-400 dark:border-slate-800'
                    }`}
                  >
                    {t('feat.codePythonTab')}
                  </button>
                </div>
                <CodeViewer
                  code={scriptLang === 'groovy' ? feature.groovyScript : feature.pythonScript}
                  language={scriptLang}
                  maxHeightClass="max-h-[480px]"
                />
              </div>
            </div>
          )}

          {/* TAB 4: Historical Versions, Diff & Audited Rollback */}
          {activeTab === 'versions' && (
            <FeatureVersionHistoryPanel
              feature={feature}
              userRole={userRole}
              onFeatureUpdated={onFeatureUpdated}
              onNotify={onNotify}
            />
          )}
        </div>
      </div>
    </div>,
    document.body,
  );
};
