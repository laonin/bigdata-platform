import { launchRequest } from '../utils/jobContracts';
import { usePermission } from '../security/PermissionGate';
import React, { useEffect, useMemo, useState } from 'react';
import { createPortal } from 'react-dom';
import {
  Play,
  RefreshCw,
  StopCircle,
  ExternalLink,
  CheckSquare,
  Square,
  Plus,
  MoreHorizontal,
  X,
  Lock,
  Copy,
  Check,
  ChevronDown,
  ChevronRight,
  Activity,
  Cpu,
  AlertTriangle,
  FlaskConical,
  ShieldCheck,
  Server,
} from 'lucide-react';
import { bdpApi, isAbortError } from '../api/client';
import type { ClusterItem, ComputeJob, DatasourceAsset, UserRole } from '../types/api';
import { useI18n } from '../i18n/I18nContext';
import { isRemoteBlockedLocalUrl } from '../utils/network';
import { ConfirmDialog } from '../components/ConfirmDialog';
import { useModalBehavior } from '../hooks/useModalBehavior';

const EXPERIMENTAL_FLINK_MODES = new Set(['YARN_APPLICATION', 'KUBERNETES_APPLICATION']);
const ACTIVE_JOB_STATES = new Set(['SUBMITTING', 'REPLAYING', 'WARMING_UP', 'RUNNING', 'ONLINE']);

function resolveKafkaClusterIdentity(ds: DatasourceAsset): string {
  if (ds.clusterId !== undefined && ds.clusterId !== null) {
    return `cluster:${ds.clusterId}`;
  }
  return `bootstrap:${String(ds.connectionConfig?.bootstrapServers || '').trim().toLowerCase()}`;
}

function resolveKafkaTopic(ds: DatasourceAsset): string {
  return String(ds.connectionConfig?.topic || ds.tableName || '').trim();
}

interface ComputeJobsPageProps {
  jobs: ComputeJob[];
  datasources: DatasourceAsset[];
  clusters?: ClusterItem[];
  userRole?: UserRole;
  initialized?: boolean;
  loadError?: string | null;
  onRefresh: () => Promise<void>;
  onNotify: (type: 'success' | 'error' | 'info', title: string, detail?: string) => void;
}

export const ComputeJobsPage: React.FC<ComputeJobsPageProps> = ({
  jobs,
  datasources,
  clusters: propClusters,
  userRole = 'ADMIN',
  initialized = true,
  loadError = null,
  onRefresh,
  onNotify,
}) => {
  const { t, formatDateTime, formatNumber } = useI18n();
  const { act } = usePermission();
  const launch = act('jobs:job:launch');
  const sync = act('jobs:job:sync');
  const reconcile = act('jobs:job:reconcile');
  const cancel = act('jobs:job:cancel');
  const canMutate = launch || sync || cancel || reconcile;

  const [fetchedFlinkClusters, setFetchedFlinkClusters] = useState<ClusterItem[]>([]);

  useEffect(() => {
    if (propClusters && propClusters.some((c) => c.clusterType === 'FLINK')) return;
    let mounted = true;
    bdpApi
      .listClusters('FLINK')
      .then((list) => {
        if (mounted) setFetchedFlinkClusters(list);
      })
      .catch((err) => {
        if (!isAbortError(err)) {
          // ignore
        }
      });
    return () => {
      mounted = false;
    };
  }, [propClusters]);

  const flinkClusters = useMemo(() => {
    const fromProps = (propClusters || []).filter((c) => c.clusterType === 'FLINK');
    return fromProps.length > 0 ? fromProps : fetchedFlinkClusters;
  }, [propClusters, fetchedFlinkClusters]);

  const kafkaSources = datasources.filter((d) => d.datasourceType === 'KAFKA');
  const verifiedSinkSources = datasources.filter(
    (d) =>
      (d.datasourceType === 'HBASE_SINK' || d.datasourceType === 'DORIS_SINK') &&
      d.status === 'ACTIVE' &&
      d.physicalVerified !== false,
  );

  const [createDrawerOpen, setCreateDrawerOpen] = useState(false);
  const createDrawerRef = useModalBehavior(createDrawerOpen, () => setCreateDrawerOpen(false));
  const [openMenuJobId, setOpenMenuJobId] = useState<number | null>(null);
  const [expandedJobId, setExpandedJobId] = useState<number | null>(null);
  const [stopTarget, setStopTarget] = useState<ComputeJob | null>(null);
  const [copiedId, setCopiedId] = useState<string | null>(null);

  // Launch form states (no hardcoded 127.0.0.1:8081)
  const [jobCode, setJobCode] = useState(`bdp_rt_engine_${Math.floor(Date.now() / 1000) % 10000}`);
  const [jobName, setJobName] = useState('');
  const [selectedFlinkClusterId, setSelectedFlinkClusterId] = useState<number | null>(null);
  const [selectedSources, setSelectedSources] = useState<number[]>([]);
  const [selectedSinkIds, setSelectedSinkIds] = useState<number[]>([]);
  const [parallelism, setParallelism] = useState(2);
  const [launching, setLaunching] = useState(false);
  const [busyJobId, setBusyJobId] = useState<number | null>(null);

  useEffect(() => {
    if (openMenuJobId === null) return;
    const onDocClick = () => setOpenMenuJobId(null);
    window.addEventListener('click', onDocClick);
    return () => window.removeEventListener('click', onDocClick);
  }, [openMenuJobId]);

  const sortedJobs = useMemo(() => {
    return [...jobs].sort((a, b) => {
      const aActive = ACTIVE_JOB_STATES.has(a.attemptStatus || a.status);
      const bActive = ACTIVE_JOB_STATES.has(b.attemptStatus || b.status);
      if (aActive && !bActive) return -1;
      if (!aActive && bActive) return 1;
      return b.id - a.id;
    });
  }, [jobs]);

  const selectedFlinkCluster = useMemo(
    () => flinkClusters.find((c) => c.id === selectedFlinkClusterId) || null,
    [flinkClusters, selectedFlinkClusterId],
  );

  const selectedFlinkMode = useMemo(() => {
    if (!selectedFlinkCluster) return 'SESSION_REST';
    return (
      selectedFlinkCluster.deploymentMode ||
      String(selectedFlinkCluster.connectionConfig?.deploymentMode || 'SESSION_REST')
    );
  }, [selectedFlinkCluster]);

  // Enforce single Kafka cluster & no duplicate topics across selected Kafka datasources
  const { lockedKafkaClusterKey, selectedKafkaTopics } = useMemo(() => {
    const chosen = kafkaSources.filter((k) => selectedSources.includes(k.id));
    const clusterKey = chosen.length > 0 ? resolveKafkaClusterIdentity(chosen[0]) : null;
    const topics = new Set(chosen.map(resolveKafkaTopic).filter(Boolean));
    return { lockedKafkaClusterKey: clusterKey, selectedKafkaTopics: topics };
  }, [kafkaSources, selectedSources]);

  const openCreateDrawer = () => {
    if (!launch) return;
    setJobCode(`bdp_rt_engine_${Math.floor(Date.now() / 1000) % 10000}`);
    setJobName(t('jobs.formDefaultJobName'));
    setSelectedFlinkClusterId(null);
    setSelectedSources([]);
    setSelectedSinkIds([]);
    setParallelism(2);
    setCreateDrawerOpen(true);
  };

  const toggleSource = (src: DatasourceAsset) => {
    if (selectedSources.includes(src.id)) {
      setSelectedSources((prev) => prev.filter((x) => x !== src.id));
      return;
    }
    const isUnverified =
      src.status === 'PENDING_VERIFICATION' || src.status === 'FENCED_COLLISION' || src.status === 'DISABLED';
    if (isUnverified) return;

    const srcClusterKey = resolveKafkaClusterIdentity(src);
    if (lockedKafkaClusterKey && srcClusterKey !== lockedKafkaClusterKey) return;

    const srcTopic = resolveKafkaTopic(src);
    if (srcTopic && selectedKafkaTopics.has(srcTopic)) return;

    setSelectedSources((prev) => [...prev, src.id]);
  };

  const toggleSink = (id: number) => {
    setSelectedSinkIds((prev) => (prev.includes(id) ? prev.filter((x) => x !== id) : [...prev, id]));
  };

  const readySource=(d:DatasourceAsset)=>d.status==='ACTIVE' && d.physicalVerified!==false;
  const missing=[
    (!selectedFlinkCluster || selectedFlinkCluster.status!=='ACTIVE' || selectedFlinkCluster.healthStatus==='DOWN') && t('jobs.formSelectFlinkCluster'),
    (!selectedSources.length || selectedSources.some(id=>!kafkaSources.some(d=>d.id===id && readySource(d)))) && t('jobs.formKafkaSources'),
    (!selectedSinkIds.length || selectedSinkIds.some(id=>!verifiedSinkSources.some(d=>d.id===id))) && t('ux.sinks'),
    (!jobCode.trim() || !jobName.trim()) && t('ux.identity')
  ].filter(Boolean);
  const chosen=(ids:number[])=>datasources.filter(d=>ids.includes(d.id)).map(d=>d.datasourceCode).join(', ') || '—';
  const handleLaunch = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!launch || missing.length || launching) return;
    setLaunching(true);
    try {
      const created = await bdpApi.launchJob(launchRequest({
        jobCode, jobName, flinkClusterId: selectedFlinkClusterId,
        datasourceIds: selectedSources, sinkIds: selectedSinkIds, parallelism,
      }));
      onNotify(
        'success',
        t('jobs.toastLaunchOk', { status: created.attemptStatus || created.status }),
        created.flinkJobId ? `Flink Job ID: ${created.flinkJobId}` : created.jobCode,
      );
      setCreateDrawerOpen(false);
      await onRefresh();
    } catch (err) {
      onNotify('error', t('jobs.toastLaunchFail'), err instanceof Error ? err.message : String(err));
    } finally {
      setLaunching(false);
    }
  };

  const handleSync = async (id: number, manual?: ComputeJob) => {
    if (!(manual ? reconcile : sync)) return;
    setBusyJobId(id);
    try {
      const appId = manual && window.prompt(t('jobs.applicationId'), manual.externalAppId ?? '')?.trim();
      if (manual && !appId) return;
      const updated = manual?.activeAttemptId && appId
        ? await bdpApi.reconcileJob(id, manual.activeAttemptId, appId)
        : await bdpApi.syncJob(id);
      onNotify(
        'info',
        t('jobs.toastSyncOk', { status: formatJobStatus(updated.attemptStatus || updated.status).text }),
        updated.flinkJobId || updated.jobCode,
      );
      await onRefresh();
    } catch (err) {
      onNotify('error', t('jobs.toastSyncFail'), err instanceof Error ? err.message : String(err));
    } finally {
      setBusyJobId(null);
    }
  };

  const handleConfirmStop = async () => {
    if (!stopTarget || !cancel) return;
    const targetId = stopTarget.id;
    setBusyJobId(targetId);
    try {
      await bdpApi.cancelJob(targetId);
      onNotify('info', t('jobs.toastStopOk'), stopTarget.jobName);
      setStopTarget(null);
      await onRefresh();
    } catch (err) {
      onNotify('error', t('jobs.toastStopFail'), err instanceof Error ? err.message : String(err));
    } finally {
      setBusyJobId(null);
    }
  };

  const handleCopyJobId = async (flinkJobId: string) => {
    try {
      await navigator.clipboard.writeText(flinkJobId);
      setCopiedId(flinkJobId);
      setTimeout(() => setCopiedId(null), 1600);
    } catch {
      // ignore clipboard errors
    }
  };

  const formatJobStatus = (status: string) => {
    switch (status) {
      case 'SUBMITTING':
        return {
          text: t('jobs.statusSubmitting'),
          color: 'text-sky-700 bg-sky-50 border-sky-200 dark:text-cyan-300 dark:bg-sky-500/15 dark:border-sky-500/35',
          strip: 'from-sky-500 via-indigo-500 to-cyan-400',
          pulse: true,
        };
      case 'REPLAYING':
        return {
          text: t('jobs.statusReplaying'),
          color: 'text-indigo-700 bg-indigo-50 border-indigo-200 dark:text-indigo-300 dark:bg-indigo-500/15 dark:border-indigo-500/35',
          strip: 'from-indigo-500 via-sky-500 to-cyan-400',
          pulse: true,
        };
      case 'WARMING_UP':
        return {
          text: t('jobs.statusWarmingUp'),
          color: 'text-amber-700 bg-amber-50 border-amber-200 dark:text-amber-300 dark:bg-amber-500/15 dark:border-amber-500/35',
          strip: 'from-amber-400 via-orange-400 to-sky-400',
          pulse: true,
        };
      case 'RUNNING':
      case 'ONLINE':
        return {
          text: t('jobs.statusRunning'),
          color: 'text-emerald-700 bg-emerald-50 border-emerald-200 dark:text-emerald-300 dark:bg-emerald-500/15 dark:border-emerald-500/35',
          strip: 'from-emerald-500 via-teal-400 to-cyan-400',
          pulse: true,
        };
      case 'CANCEL_REQUESTED':
        return {
          text: t('jobs.statusCancelRequested'),
          color: 'text-amber-800 bg-amber-50 border-amber-300 dark:text-amber-300 dark:bg-amber-500/15 dark:border-amber-500/35',
          strip: 'from-amber-500 to-slate-400',
          pulse: true,
        };
      case 'CANCELED':
      case 'CANCELLED':
        return {
          text: t('jobs.statusCanceled'),
          color: 'text-slate-600 bg-slate-100 border-slate-200 dark:text-slate-400 dark:bg-slate-800 dark:border-slate-700',
          strip: 'from-slate-400 to-slate-500',
          pulse: false,
        };
      case 'FAILED':
        return {
          text: t('jobs.statusFailed'),
          color: 'text-rose-700 bg-rose-50 border-rose-200 dark:text-rose-300 dark:bg-rose-500/15 dark:border-rose-500/35',
          strip: 'from-rose-500 to-amber-500',
          pulse: false,
        };
      case 'FINISHED':
        return {
          text: t('jobs.statusFinished'),
          color: 'text-sky-700 bg-sky-50 border-sky-200 dark:text-sky-300 dark:bg-sky-500/15 dark:border-sky-500/35',
          strip: 'from-sky-500 to-indigo-400',
          pulse: false,
        };
      default:
        return {
          text: status === 'UNKNOWN' ? 'UNKNOWN' : t('jobs.statusUnknown'),
          color: 'text-amber-800 bg-amber-50 border-amber-300 dark:text-amber-300 dark:bg-amber-500/15 dark:border-amber-500/40',
          strip: 'from-amber-500 to-orange-500',
          pulse: false,
        };
    }
  };

  const formatCheckpointSummary = (job: ComputeJob) => {
    const cfg = job.jobConfig || {};
    const cpTs = cfg.lastSuccessfulCheckpointAt ?? cfg.lastCheckpointTimestamp;
    if (cpTs && (typeof cpTs === 'number' || typeof cpTs === 'string')) {
      return formatDateTime(cpTs);
    }
    const completed = cfg.completedCheckpoints ?? cfg.checkpointsCompleted;
    if (typeof completed === 'number') {
      return formatNumber(completed);
    }
    return t('common.unknown');
  };

  const dsMap = new Map(datasources.map((d) => [d.id, d]));
  const flinkClusterMap = new Map(flinkClusters.map((c) => [c.id, c]));
  const inputClass =
    'min-h-[44px] w-full px-3.5 rounded-xl bg-white dark:bg-slate-950/75 border border-slate-300/80 dark:border-slate-700 text-sm text-slate-900 dark:text-slate-100 focus:outline-none focus:ring-2 focus:ring-sky-500/35 focus:border-sky-500';

  return (
    <div className="space-y-5">
      {/* Header */}
      <div className="flex flex-col sm:flex-row sm:items-start justify-between gap-3">
        <div className="min-w-0">
          <div className="flex items-center gap-2.5 flex-wrap">
            <h1 className="text-xl sm:text-2xl font-bold tracking-tight text-slate-900 dark:text-white">
              {t('jobs.title')}
            </h1>
            {!canMutate && (
              <span className="inline-flex items-center gap-1 px-2.5 py-0.5 rounded-full text-xs font-medium bg-slate-100 text-slate-600 border border-slate-200 dark:bg-slate-800 dark:text-slate-300 dark:border-slate-700">
                <ShieldCheck className="w-3.5 h-3.5 text-emerald-500 shrink-0" />
                <span>{t('rbac.viewerReadOnly')}</span>
              </span>
            )}
          </div>
          <p className="text-sm text-slate-500 dark:text-slate-400 mt-1">{t('jobs.subtitle')}</p>
        </div>

        <div className="flex items-center gap-2 shrink-0">
          <button
            type="button"
            onClick={onRefresh}
            aria-label={t('common.refresh')}
            className="min-w-[42px] min-h-[42px] px-3 rounded-xl bg-white/90 hover:bg-slate-50 dark:bg-slate-800/90 dark:hover:bg-slate-700 border border-slate-200 dark:border-slate-700 text-slate-600 hover:text-slate-900 dark:text-slate-300 dark:hover:text-white inline-flex items-center justify-center transition shadow-sm"
          >
            <RefreshCw className="w-4 h-4" />
          </button>
          {launch && (
            <button
              type="button"
              onClick={openCreateDrawer}
              data-testid="jobs-new-btn"
              className="min-h-[42px] px-4 rounded-xl bg-gradient-to-r from-indigo-500 via-sky-500 to-cyan-500 hover:from-indigo-400 hover:to-cyan-400 text-white text-sm font-semibold inline-flex items-center gap-1.5 shadow-md shadow-indigo-500/20 transition"
            >
              <Plus className="w-4 h-4" />
              <span>{t('jobs.newJobBtn')}</span>
            </button>
          )}
        </div>
      </div>

      {/* Managed Jobs List */}
      <section className="space-y-3">
        <div className="flex items-center justify-between px-0.5">
          <h2 className="text-base font-bold text-slate-900 dark:text-white">
            {t('jobs.listHeading', { count: sortedJobs.length })}
          </h2>
        </div>

        {loadError && (
          <div
            role="alert"
            className="rounded-2xl border border-amber-300/70 bg-amber-50 text-amber-900 dark:border-amber-500/30 dark:bg-amber-500/10 dark:text-amber-200 p-4 flex flex-col sm:flex-row sm:items-center justify-between gap-3"
          >
            <div className="flex items-start gap-3 min-w-0">
              <AlertTriangle className="w-5 h-5 shrink-0 mt-0.5 text-amber-600 dark:text-amber-400" />
              <div className="min-w-0">
                <div className="text-sm font-semibold">{t('common.loadFailed')}</div>
                <p className="text-xs opacity-90 mt-0.5">{t('common.loadFailedHint')}</p>
                <div className="font-mono text-xs opacity-75 mt-1 break-all">{loadError}</div>
              </div>
            </div>
            <button
              type="button"
              onClick={onRefresh}
              className="min-h-[38px] px-3.5 rounded-xl bg-amber-500 hover:bg-amber-400 text-white text-xs font-semibold shrink-0 transition"
            >
              {t('common.retry')}
            </button>
          </div>
        )}

        {!initialized ? (
          <div className="space-y-3.5">
            {[0, 1, 2].map((idx) => (
              <div key={idx} className="surface-card rounded-2xl p-5 animate-pulse space-y-3">
                <div className="h-4 w-1/3 rounded bg-slate-200 dark:bg-slate-800" />
                <div className="h-3 w-2/3 rounded bg-slate-200 dark:bg-slate-800" />
                <div className="h-3 w-1/2 rounded bg-slate-200 dark:bg-slate-800" />
              </div>
            ))}
          </div>
        ) : sortedJobs.length === 0 ? (
          <div className="surface-card rounded-2xl p-10 text-center space-y-2">
            <Activity className="w-9 h-9 text-slate-400 mx-auto" />
            <div className="text-base font-semibold text-slate-900 dark:text-white">{t('jobs.emptyTitle')}</div>
            <p className="text-sm text-slate-500 dark:text-slate-400">{t('jobs.emptyHint')}</p>
          </div>
        ) : (
          <div className="space-y-3.5">
            {sortedJobs.map((job) => {
              const effectiveStatus = job.attemptStatus || job.status;
              const isActive = ACTIVE_JOB_STATES.has(effectiveStatus);
              const isStoppable =
                isActive || effectiveStatus === 'UNKNOWN' || effectiveStatus === 'CANCEL_REQUESTED';
              const isRealFlinkJob = Boolean(job.flinkJobId && !job.flinkJobId.startsWith('bdp-flink-'));
              const statusMeta = formatJobStatus(effectiveStatus);
              const flinkUiUrl =
                job.flinkRestUrl && isRealFlinkJob
                  ? `${job.flinkRestUrl.replace(/\/$/, '')}/#/job/running/${job.flinkJobId}/overview`
                  : null;
              const flinkUiBlocked = flinkUiUrl ? isRemoteBlockedLocalUrl(flinkUiUrl) : false;
              const isExpanded = expandedJobId === job.id;
              const menuOpen = openMenuJobId === job.id;
              const boundCluster =
                job.flinkClusterCode ||
                (job.flinkClusterId ? flinkClusterMap.get(job.flinkClusterId)?.clusterCode : null);
              const mode =
                job.submissionMode ||
                job.deploymentMode ||
                (job.flinkClusterId ? flinkClusterMap.get(job.flinkClusterId)?.deploymentMode : null);

              return (
                <div
                  key={job.id}
                  data-testid={`job-card-${job.id}`}
                  className="surface-card surface-interactive rounded-2xl overflow-hidden relative"
                >
                  <div className={`h-1 bg-gradient-to-r ${statusMeta.strip}`} />
                  <div className="p-4 sm:p-5 space-y-3.5">
                    {/* Top Row */}
                    <div className="flex flex-col md:flex-row md:items-start justify-between gap-3">
                      <div className="flex items-start gap-3 min-w-0">
                        <span
                          className={`w-10 h-10 rounded-xl flex items-center justify-center shadow-sm shrink-0 ${
                            isActive
                              ? 'bg-gradient-to-br from-indigo-500 to-cyan-500 text-white'
                              : 'bg-slate-100 text-slate-500 dark:bg-slate-800 dark:text-slate-400'
                          }`}
                        >
                          <Cpu className="w-5 h-5" />
                        </span>
                        <div className="min-w-0 space-y-1">
                          <div className="flex items-center gap-2 flex-wrap">
                            <span
                              className={`inline-flex items-center gap-1.5 px-2.5 py-0.5 rounded-full text-xs font-semibold border ${statusMeta.color}`}
                            >
                              <span
                                className={`w-1.5 h-1.5 rounded-full bg-current ${statusMeta.pulse ? 'animate-pulse' : ''}`}
                              />
                              {statusMeta.text}
                            </span>
                            <span className="text-xs font-mono text-slate-500 dark:text-slate-400 break-all">
                              {job.jobCode}
                            </span>
                            {boundCluster && (
                              <span className="inline-flex items-center gap-1 px-2 py-0.5 rounded-md bg-slate-100 dark:bg-slate-800 text-[11px] font-mono text-slate-700 dark:text-slate-300">
                                <Server className="w-3 h-3 text-indigo-500 shrink-0" />
                                <span>{boundCluster}</span>
                              </span>
                            )}
                            {mode && (
                              <span className="px-2 py-0.5 rounded-md bg-indigo-50 dark:bg-indigo-500/15 text-[11px] font-mono text-indigo-700 dark:text-indigo-300">
                                {mode}
                              </span>
                            )}
                            {mode && EXPERIMENTAL_FLINK_MODES.has(mode) && (
                              <span className="inline-flex items-center gap-1 px-2 py-0.5 rounded-full text-[11px] font-semibold bg-amber-50 text-amber-700 border border-amber-200 dark:bg-amber-500/15 dark:text-amber-300 dark:border-amber-500/35">
                                <FlaskConical className="w-3 h-3" />
                                {t('badge.experimental')}
                              </span>
                            )}
                          </div>
                          <h3 className="text-base font-bold text-slate-900 dark:text-white break-words">
                            {job.jobName}
                          </h3>
                        </div>
                      </div>

                      {/* Action Bar */}
                      <div className="flex items-center gap-2 shrink-0">
                        {sync && (
                          <button
                            type="button"
                            disabled={busyJobId === job.id}
                            onClick={() => handleSync(job.id)}
                            className="min-h-[42px] px-3.5 rounded-xl bg-sky-50 hover:bg-sky-100 text-sky-700 border border-sky-200 dark:bg-sky-500/15 dark:hover:bg-sky-500/25 dark:border-sky-500/35 dark:text-cyan-300 text-sm font-semibold inline-flex items-center gap-2 transition disabled:opacity-60"
                          >
                            <RefreshCw className={`w-4 h-4 ${busyJobId === job.id ? 'animate-spin' : ''}`} />
                            <span>{t('jobs.syncBtn')}</span>
                          </button>
                        )}

                        {reconcile && isStoppable && job.activeAttemptId && mode && EXPERIMENTAL_FLINK_MODES.has(mode) && (
                          <button type="button" disabled={busyJobId === job.id}
                            className="text-sm font-semibold text-sky-700 dark:text-sky-300"
                            onClick={() => handleSync(job.id, job)}>{t('jobs.reconcile')}</button>
                        )}

                        {(flinkUiUrl || (cancel && isStoppable)) && (
                          <div className="relative" onClick={(e) => e.stopPropagation()}>
                            <button
                              type="button"
                              onClick={() => setOpenMenuJobId(menuOpen ? null : job.id)}
                              aria-label={t('common.more')}
                              aria-expanded={menuOpen}
                              aria-haspopup="menu"
                              data-testid={`job-more-btn-${job.id}`}
                              className="min-w-[42px] min-h-[42px] rounded-xl bg-slate-100 hover:bg-slate-200 dark:bg-slate-800 dark:hover:bg-slate-700 border border-slate-200 dark:border-slate-700 text-slate-700 dark:text-slate-200 flex items-center justify-center transition"
                            >
                              <MoreHorizontal className="w-5 h-5" />
                            </button>

                            {menuOpen && (
                              <div
                                role="menu"
                                className="absolute right-0 mt-1.5 w-60 rounded-2xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-700 shadow-2xl py-1.5 z-30"
                              >
                                {flinkUiUrl &&
                                  (flinkUiBlocked ? (
                                    <div
                                      role="menuitem"
                                      aria-disabled="true"
                                      title={t('common.localOnlyTitle')}
                                      data-testid={`job-flink-ui-disabled-${job.id}`}
                                      className="px-3.5 py-2.5 text-sm text-slate-400 dark:text-slate-500 flex items-center justify-between gap-2 cursor-not-allowed"
                                    >
                                      <span className="inline-flex items-center gap-2 min-w-0">
                                        <Lock className="w-4 h-4 shrink-0" />
                                        <span className="truncate">{t('jobs.openFlinkUi')}</span>
                                      </span>
                                      <span className="text-[11px] shrink-0">{t('common.localOnlyBadge')}</span>
                                    </div>
                                  ) : (
                                    <a
                                      role="menuitem"
                                      href={flinkUiUrl}
                                      target="_blank"
                                      rel="noreferrer"
                                      onClick={() => setOpenMenuJobId(null)}
                                      className="min-h-[42px] px-3.5 py-2.5 text-sm text-slate-800 dark:text-slate-100 hover:bg-slate-100 dark:hover:bg-slate-800 flex items-center justify-between gap-2 transition"
                                    >
                                      <span>{t('jobs.openFlinkUi')}</span>
                                      <ExternalLink className="w-4 h-4 text-sky-500 dark:text-cyan-400" />
                                    </a>
                                  ))}

                                {cancel && isStoppable && (
                                  <button
                                    type="button"
                                    role="menuitem"
                                    data-testid={`job-stop-menu-item-${job.id}`}
                                    onClick={() => {
                                      setOpenMenuJobId(null);
                                      setStopTarget(job);
                                    }}
                                    className="w-full min-h-[42px] px-3.5 py-2.5 text-sm text-rose-600 dark:text-rose-300 hover:bg-rose-50 dark:hover:bg-rose-500/15 flex items-center gap-2 text-left transition"
                                  >
                                    <StopCircle className="w-4 h-4 shrink-0" />
                                    <span>{t('jobs.stopJob')}</span>
                                  </button>
                                )}
                              </div>
                            )}
                          </div>
                        )}
                      </div>
                    </div>

                    {/* UNKNOWN Anti-Dual-Write Guard Banner */}
                    {effectiveStatus === 'UNKNOWN' && (
                      <div className="rounded-xl bg-amber-50 dark:bg-amber-500/10 border border-amber-300 dark:border-amber-500/35 px-3.5 py-2.5 text-xs text-amber-900 dark:text-amber-200 flex items-start gap-2">
                        <AlertTriangle className="w-4 h-4 text-amber-600 dark:text-amber-400 shrink-0 mt-0.5" />
                        <span>{t('jobs.statusUnknownHint')}</span>
                      </div>
                    )}

                    {job.errorMessage && (
                      <div className="rounded-xl bg-rose-50 dark:bg-rose-500/10 border border-rose-200 dark:border-rose-500/35 px-3.5 py-2 text-xs font-mono text-rose-800 dark:text-rose-200 break-words">
                        {job.errorMessage}
                      </div>
                    )}

                    {/* Key Operational Metadata Grid */}
                    <div className="grid grid-cols-2 sm:grid-cols-4 gap-2.5 pt-2.5 border-t border-slate-200/80 dark:border-slate-800 text-sm">
                      <div className="rounded-xl bg-slate-50 dark:bg-slate-900/60 border border-slate-200/70 dark:border-slate-800 px-3 py-2">
                        <div className="text-[11px] text-slate-500 dark:text-slate-400">{t('jobs.metaParallelism')}</div>
                        <div className="flex items-center gap-2 mt-1">
                          <span className="font-mono font-bold tabular-nums text-slate-900 dark:text-white">
                            {formatNumber(job.parallelism)}
                          </span>
                          <div className="flex gap-0.5">
                            {Array.from({ length: Math.min(Math.max(job.parallelism, 1), 8) }).map((_, i) => (
                              <span
                                key={i}
                                className={`w-1.5 h-3 rounded-sm ${
                                  isActive ? 'bg-indigo-500 dark:bg-cyan-400' : 'bg-slate-300 dark:bg-slate-700'
                                }`}
                              />
                            ))}
                          </div>
                        </div>
                      </div>
                      <div className="rounded-xl bg-slate-50 dark:bg-slate-900/60 border border-slate-200/70 dark:border-slate-800 px-3 py-2">
                        <div className="text-[11px] text-slate-500 dark:text-slate-400">{t('jobs.metaCheckpoint')}</div>
                        <div className="text-slate-900 dark:text-slate-100 font-medium mt-1 truncate">
                          {formatCheckpointSummary(job)}
                        </div>
                      </div>
                      <div className="rounded-xl bg-slate-50 dark:bg-slate-900/60 border border-slate-200/70 dark:border-slate-800 px-3 py-2">
                        <div className="text-[11px] text-slate-500 dark:text-slate-400">{t('jobs.metaEngine')}</div>
                        <div className="font-mono text-indigo-700 dark:text-indigo-300 font-semibold mt-1">
                          Flink {String(job.jobConfig?.clusterFlinkVersion || '2.3.1')}
                        </div>
                      </div>
                      <div className="rounded-xl bg-slate-50 dark:bg-slate-900/60 border border-slate-200/70 dark:border-slate-800 px-3 py-2">
                        <div className="text-[11px] text-slate-500 dark:text-slate-400">{t('jobs.metaUpdated')}</div>
                        <div className="text-xs font-mono tabular-nums text-slate-700 dark:text-slate-300 mt-1 truncate">
                          {job.updatedAt ? formatDateTime(job.updatedAt) : t('common.unknown')}
                        </div>
                      </div>
                    </div>

                    {/* Bound Sources + Expandable ID Details */}
                    <div className="flex flex-wrap items-center justify-between gap-2 pt-2 border-t border-slate-200/80 dark:border-slate-800">
                      <div className="flex flex-wrap items-center gap-1.5 min-w-0">
                        <span className="text-xs text-slate-500 dark:text-slate-400 mr-1">{t('jobs.metaSources')}:</span>
                        {(job.datasourceIds || []).map((id) => (
                          <span
                            key={id}
                            className="px-2 py-0.5 rounded-md bg-sky-50 text-sky-700 border border-sky-200/80 dark:bg-sky-500/15 dark:text-cyan-300 dark:border-sky-500/30 font-mono text-xs"
                          >
                            {dsMap.get(id)?.datasourceCode || `DS#${id}`}
                          </span>
                        ))}
                      </div>

                      <button
                        type="button"
                        onClick={() => setExpandedJobId(isExpanded ? null : job.id)}
                        className="min-h-[36px] px-2.5 rounded-lg text-xs font-medium text-slate-600 hover:text-slate-900 hover:bg-slate-100 dark:text-slate-400 dark:hover:text-white dark:hover:bg-slate-800 inline-flex items-center gap-1 transition"
                      >
                        <span>{isExpanded ? t('common.collapse') : t('common.details')}</span>
                        {isExpanded ? <ChevronDown className="w-3.5 h-3.5" /> : <ChevronRight className="w-3.5 h-3.5" />}
                      </button>
                    </div>

                    {isExpanded && (
                      <div className="rounded-xl bg-slate-50 dark:bg-slate-950/65 border border-slate-200/80 dark:border-slate-800 p-3.5 flex flex-col sm:flex-row sm:items-center justify-between gap-2">
                        <div className="min-w-0 space-y-1">
                          <div className="text-xs text-slate-500 dark:text-slate-400">{t('jobs.metaJobId')}</div>
                          <div className="text-xs font-mono text-slate-800 dark:text-slate-200 break-all">
                            {job.flinkJobId || '—'}
                            {job.externalAppId ? ` · appId: ${job.externalAppId}` : ''}
                          </div>
                        </div>
                        {job.flinkJobId && (
                          <button
                            type="button"
                            onClick={() => handleCopyJobId(job.flinkJobId)}
                            className="min-h-[38px] px-3 rounded-lg bg-white hover:bg-slate-50 dark:bg-slate-800 dark:hover:bg-slate-700 border border-slate-200 dark:border-slate-700 text-xs text-sky-600 dark:text-cyan-300 font-medium inline-flex items-center gap-1.5 self-start sm:self-center shrink-0"
                          >
                            {copiedId === job.flinkJobId ? (
                              <Check className="w-3.5 h-3.5 text-emerald-500" />
                            ) : (
                              <Copy className="w-3.5 h-3.5" />
                            )}
                            <span>{copiedId === job.flinkJobId ? t('common.copied') : t('common.copy')}</span>
                          </button>
                        )}
                      </div>
                    )}
                  </div>
                </div>
              );
            })}
          </div>
        )}
      </section>

      {/* Launch New Job Drawer */}
      {createDrawerOpen &&
        createPortal(
          <div
            className="fixed inset-0 !mt-0 z-50 bg-slate-900/50 dark:bg-black/75 backdrop-blur-sm flex justify-end"
            role="dialog"
            aria-modal="true"
            data-testid="jobs-drawer-overlay"
            onClick={() => setCreateDrawerOpen(false)}
          >
            <div
              ref={createDrawerRef}
              onClick={(e) => e.stopPropagation()}
              className="w-full sm:max-w-xl bg-white dark:bg-slate-900 border-l border-slate-200 dark:border-slate-800 h-[100dvh] flex flex-col shadow-2xl overflow-hidden"
            >
              <div className="h-1 bg-gradient-to-r from-indigo-500 via-sky-500 to-cyan-400 shrink-0" />
              <div className="px-4 sm:px-6 py-4 border-b border-slate-200 dark:border-slate-800 flex items-start justify-between gap-3">
                <div>
                  <h2 className="text-lg font-bold text-slate-900 dark:text-white">{t('jobs.drawerTitle')}</h2>
                  <p className="text-[13px] text-slate-500 dark:text-slate-400 mt-0.5">{t('ux.flow')}</p>
                </div>
                <button
                  type="button"
                  onClick={() => setCreateDrawerOpen(false)}
                  aria-label={t('common.close')}
                  className="min-w-[42px] min-h-[42px] -mr-2 -mt-1 rounded-xl text-slate-400 hover:text-slate-900 dark:hover:text-white hover:bg-slate-100 dark:hover:bg-slate-800 flex items-center justify-center"
                >
                  <X className="w-5 h-5" />
                </button>
              </div>

              <form onSubmit={handleLaunch} className="flex-1 overflow-y-auto px-4 sm:px-6 py-4 space-y-4">
                {/* Target Flink Cluster Selector (SESSION_REST vs Experimental YARN/K8s) */}
                <div className="rounded-2xl bg-indigo-50/60 dark:bg-indigo-500/10 border border-indigo-200/80 dark:border-indigo-500/25 p-3.5 space-y-2">
                  <div className="flex items-center justify-between gap-2 flex-wrap">
                    <label className="text-[13px] font-semibold text-slate-800 dark:text-slate-100">
                      {t('jobs.formSelectFlinkCluster')}
                    </label>
                    {selectedFlinkCluster &&
                      (EXPERIMENTAL_FLINK_MODES.has(selectedFlinkMode) ? (
                        <span className="inline-flex items-center gap-1 px-2 py-0.5 rounded-full text-[11px] font-semibold bg-amber-100 text-amber-800 border border-amber-300 dark:bg-amber-500/20 dark:text-amber-300 dark:border-amber-500/40">
                          <FlaskConical className="w-3 h-3" />
                          {selectedFlinkMode} · {t('badge.experimental')}
                        </span>
                      ) : (
                        <span className="px-2 py-0.5 rounded-full text-[11px] font-semibold bg-emerald-50 text-emerald-700 border border-emerald-200 dark:bg-emerald-500/15 dark:text-emerald-300 dark:border-emerald-500/35">
                          {selectedFlinkMode} · {selectedFlinkCluster.healthStatus || '—'}
                        </span>
                      ))}
                  </div>

                  {flinkClusters.length === 0 ? (
                    <div className="text-xs text-amber-800 dark:text-amber-300">{t('jobs.formNoFlinkCluster')}</div>
                  ) : (
                    <select
                      aria-label={t('jobs.formSelectFlinkCluster')} value={selectedFlinkClusterId ?? ''}
                      onChange={(e) => setSelectedFlinkClusterId(e.target.value ? Number(e.target.value) : null)}
                      data-testid="jobs-flink-cluster-select"
                      className={`${inputClass} font-mono`}
                    >
                      <option value="">{t('jobs.formSelectFlinkCluster')}</option>
                      {flinkClusters.map((fc) => {
                        const fcMode =
                          fc.deploymentMode || String(fc.connectionConfig?.deploymentMode || 'SESSION_REST');
                        const isExp = EXPERIMENTAL_FLINK_MODES.has(fcMode);
                        const isActiveCluster = fc.status === 'ACTIVE' && fc.healthStatus!=='DOWN';
                        return (
                          <option key={fc.id} value={fc.id} disabled={!isActiveCluster}>
                            {fc.clusterName} ({fc.clusterCode}) · {fcMode} · {t('ux.health')} {fc.healthStatus || '—'}
                            {isExp ? ` [${t('badge.experimental')}]` : ''}
                            {!isActiveCluster ? ` (${fc.status})` : ''}
                          </option>
                        );
                      })}
                    </select>
                  )}

                  {EXPERIMENTAL_FLINK_MODES.has(selectedFlinkMode) && (
                    <div className="text-xs text-amber-800 dark:text-amber-200 flex items-start gap-1.5 pt-1">
                      <FlaskConical className="w-3.5 h-3.5 shrink-0 mt-0.5" />
                      <span>{t('badge.experimentalHint')}</span>
                    </div>
                  )}
                </div>

                <div className="space-y-3.5">
                  <div>
                    <label className="block text-[13px] text-slate-600 dark:text-slate-300 mb-1">
                      {t('jobs.formJobCode')}
                    </label>
                    <input
                      required
                      aria-label={t('jobs.formJobCode')} value={jobCode}
                      onChange={(e) => setJobCode(e.target.value)}
                      className={`${inputClass} font-mono`}
                    />
                  </div>
                  <div>
                    <label className="block text-[13px] text-slate-600 dark:text-slate-300 mb-1">
                      {t('jobs.formJobName')}
                    </label>
                    <input
                      required
                      aria-label={t('jobs.formJobName')} value={jobName}
                      onChange={(e) => setJobName(e.target.value)}
                      className={inputClass}
                    />
                  </div>

                    <div>
                      <label className="block text-[13px] text-slate-600 dark:text-slate-300 mb-1">
                        {t('jobs.formParallelism')}
                      </label>
                      <input
                        type="number"
                        min={1}
                        max={32}
                        aria-label={t('jobs.formParallelism')} value={parallelism}
                        onChange={(e) => setParallelism(Number(e.target.value))}
                        className={`${inputClass} font-mono`}
                      />
                    </div>
                </div>

                {/* Kafka Multi-select (Single Kafka Cluster & No Duplicate Topic Guard) */}
                <div className="rounded-2xl bg-slate-50 dark:bg-slate-950/60 border border-slate-200/80 dark:border-slate-800 p-3.5 space-y-2.5">
                  <div>
                    <div className="text-[13px] font-semibold text-slate-700 dark:text-slate-200">
                      {t('jobs.formKafkaSources')}
                    </div>
                    <p className="text-xs text-slate-500 dark:text-slate-400 mt-0.5">
                      {t('jobs.formSingleKafkaClusterRule')}
                    </p>
                  </div>
                  {kafkaSources.length === 0 ? (
                    <div className="text-[13px] text-slate-500 dark:text-slate-400">{t('jobs.formNoKafka')}</div>
                  ) : (
                    <div className="flex flex-wrap gap-2">
                      {kafkaSources.map((src) => {
                        const checked = selectedSources.includes(src.id);
                        const isUnverified = !readySource(src);
                        const srcClusterKey = resolveKafkaClusterIdentity(src);
                        const srcTopic = resolveKafkaTopic(src);
                        const crossCluster =
                          !checked && Boolean(lockedKafkaClusterKey && srcClusterKey !== lockedKafkaClusterKey);
                        const dupTopic = !checked && Boolean(srcTopic && selectedKafkaTopics.has(srcTopic));
                        const disabled = isUnverified || crossCluster || dupTopic;
                        const reason = isUnverified
                          ? t('jobs.unverifiedDisabled')
                          : crossCluster
                            ? t('jobs.crossClusterDisabled')
                            : dupTopic
                              ? t('jobs.duplicateTopicDisabled')
                              : null;

                        return (
                          <button
                            key={src.id}
                            type="button"
                            aria-pressed={checked} disabled={disabled && !checked}
                            onClick={() => toggleSource(src)}
                            title={reason || srcTopic}
                            className={`min-h-[40px] px-3 rounded-xl text-xs font-mono border inline-flex items-center gap-2 transition ${
                              checked
                                ? 'bg-sky-50 text-sky-700 border-sky-400 dark:bg-sky-500/20 dark:text-cyan-300 dark:border-cyan-400'
                                : 'bg-white text-slate-600 border-slate-200 dark:bg-slate-900 dark:text-slate-400 dark:border-slate-700'
                            } disabled:opacity-45 disabled:cursor-not-allowed`}
                          >
                            {checked ? <CheckSquare className="w-4 h-4" /> : <Square className="w-4 h-4" />}
                            <span>{src.datasourceCode}</span>
                            {srcTopic && <span className="text-[10px] opacity-75">({srcTopic})</span>}
                            {reason && (
                              <span className="text-[10px] text-amber-600 dark:text-amber-300">[{reason}]</span>
                            )}
                          </button>
                        );
                      })}
                    </div>
                  )}
                </div>

                {/* Verified Target Sinks (HBASE_SINK / DORIS_SINK) */}
                <div className="rounded-2xl bg-slate-50 dark:bg-slate-950/60 border border-slate-200/80 dark:border-slate-800 p-3.5 space-y-2.5">
                  <div className="text-[13px] font-semibold text-slate-700 dark:text-slate-200">
                    {t('ux.sinks')}
                  </div>
                  {verifiedSinkSources.length === 0 ? (
                    <div className="text-[13px] text-slate-500 dark:text-slate-400">
                      {t('jobs.noSinks')}
                    </div>
                  ) : (
                    <div className="flex flex-wrap gap-2">
                      {verifiedSinkSources.map((sink) => {
                        const checked = selectedSinkIds.includes(sink.id);
                        const sinkTable =
                          sink.tableName ||
                          String(sink.connectionConfig?.tableName || sink.connectionConfig?.table || '');
                        return (
                          <button
                            key={sink.id}
                            type="button"
                            aria-pressed={checked} onClick={() => toggleSink(sink.id)}
                            className={`min-h-[40px] px-3 rounded-xl text-xs font-mono border inline-flex items-center gap-2 transition ${
                              checked
                                ? 'bg-sky-50 text-sky-700 border-sky-400 dark:bg-sky-500/20 dark:text-cyan-300 dark:border-cyan-400'
                                : 'bg-white text-slate-600 border-slate-200 dark:bg-slate-900 dark:text-slate-400 dark:border-slate-700'
                            }`}
                          >
                            {checked ? <CheckSquare className="w-4 h-4" /> : <Square className="w-4 h-4" />}
                            <span>{sink.datasourceCode}</span>
                            {sinkTable && <span className="text-[10px] opacity-75">→ {sinkTable}</span>}
                          </button>
                        );
                      })}
                    </div>
                  )}
                </div>

                <div role="status" className="break-all text-xs leading-5 rounded-lg bg-slate-100 dark:bg-slate-900 p-3">
                  {chosen(selectedSources)} → {selectedFlinkCluster?.clusterCode || '—'} → {chosen(selectedSinkIds)}
                  {selectedFlinkCluster && selectedFlinkCluster.healthStatus!=='UP' && <p className="text-amber-800 dark:text-amber-300">{selectedFlinkCluster.healthStatus || 'UNKNOWN'} · {t('ux.checkCluster')}</p>}
                  {missing.length>0 && <p className="text-amber-800 dark:text-amber-300">{t('ux.missing')} · {missing.join(' / ')}</p>}
                </div>
                <div className="pt-3 border-t border-slate-200 dark:border-slate-800 flex flex-col-reverse sm:flex-row sm:justify-end gap-2.5 safe-bottom">
                  <button
                    type="button"
                    onClick={() => setCreateDrawerOpen(false)}
                    className="min-h-[44px] px-4 rounded-xl bg-slate-100 hover:bg-slate-200 text-slate-700 border border-slate-200 dark:bg-slate-800 dark:hover:bg-slate-700 dark:border-slate-700 dark:text-slate-200 text-sm font-medium"
                  >
                    {t('common.cancel')}
                  </button>
                  <button
                    type="submit"
                    disabled={launching || !!missing.length}
                    data-testid="jobs-submit-launch"
                    className="min-h-[44px] px-5 rounded-xl bg-gradient-to-r from-indigo-500 via-sky-500 to-cyan-500 hover:from-indigo-400 hover:to-cyan-400 text-white text-sm font-semibold inline-flex items-center justify-center gap-2 shadow-md shadow-indigo-500/20 transition disabled:opacity-60"
                  >
                    <Play className="w-4 h-4 fill-current" />
                    <span>{launching ? t('jobs.formSubmitting') : t('jobs.formSubmit')}</span>
                  </button>
                </div>
              </form>
            </div>
          </div>,
          document.body,
        )}

      {/* Mandatory Two-Step Stop Confirmation Dialog */}
      <ConfirmDialog
        open={Boolean(stopTarget)}
        title={t('jobs.stopConfirmTitle')}
        description={
          stopTarget ? t('jobs.stopConfirmDesc', { name: stopTarget.jobName, code: stopTarget.jobCode }) : ''
        }
        confirmLabel={t('jobs.stopConfirmBtn')}
        cancelLabel={t('common.cancel')}
        destructive
        busy={stopTarget !== null && busyJobId === stopTarget.id}
        onCancel={() => setStopTarget(null)}
        onConfirm={handleConfirmStop}
      />
    </div>
  );
};
