import React, { useEffect, useId, useMemo, useState } from 'react';
import {
  RefreshCw,
  ExternalLink,
  CheckCircle2,
  AlertTriangle,
  ChevronRight,
  ChevronDown,
  Lock,
  Puzzle,
  Clock,
  Radio,
  Cpu,
  Database,
  HardDrive,
  Activity,
  Sparkles,
  Zap,
  ArrowRight,
  ArrowLeftRight,
  Server,
  ShieldCheck,
} from 'lucide-react';
import type { ClusterItem, ComponentHealthReport, ComputeJob, OpsProviderInfo } from '../types/api';
import type { NavModule } from '../App';
import { useI18n } from '../i18n/I18nContext';
import { isRemoteBlockedLocalUrl } from '../utils/network';

interface ClusterOpsPageProps {
  assets?:import('../types/api').DatasourceAsset[];
  onAsset?:(code:string)=>void;
  develop?:()=>void;
  components: ComponentHealthReport[];
  providers: OpsProviderInfo[];
  clusters?: ClusterItem[];
  jobs: ComputeJob[];
  stats: {
    datasources: number;
    runningJobs: number;
    onlineFeatures: number;
  };
  canProbe?: boolean;
  loading: boolean;
  probingAll?: boolean;
  initialized: boolean;
  loadError: string | null;
  lastUpdatedAt: number | null;
  autoRefresh: boolean;
  onToggleAutoRefresh: () => void;
  onRefreshAll: () => void;
  onProbeAll: () => Promise<void>;
  onInspectOne: (code: string) => Promise<void>;
  onNavigate: (tab: NavModule) => void;
}

const CORE_PIPELINE_TYPES = new Set(['KAFKA', 'FLINK', 'HBASE', 'DORIS']);

const SHORT_NAMES: Record<string, string> = {
  KAFKA: 'Kafka',
  HBASE: 'HBase',
  FLINK: 'Flink',
  DORIS: 'Doris',
};

const COMPONENT_ORDER: Record<string, number> = {
  KAFKA: 0,
  HBASE: 1,
  FLINK: 2,
  DORIS: 3,
};

type ComponentVisualStyle = {
  strip: string;
  badgeBg: string;
  icon: React.FC<{ className?: string }>;
  meterColor: string;
  navTarget: NavModule;
};

const CUSTOM_PLUGIN_STYLE: ComponentVisualStyle = {
  strip: 'from-violet-500 via-fuchsia-500 to-cyan-400',
  badgeBg: 'from-violet-500 to-indigo-500',
  icon: Server,
  meterColor: 'from-violet-500 to-cyan-400',
  navTarget: 'ops',
};

const COMPONENT_STYLE: Record<string, ComponentVisualStyle> = {
  KAFKA: {
    strip: 'from-sky-500 via-cyan-400 to-blue-500',
    badgeBg: 'from-sky-500 to-cyan-500',
    icon: Radio,
    meterColor: 'from-sky-500 to-cyan-400',
    navTarget: 'datasources',
  },
  HBASE: {
    strip: 'from-emerald-500 via-teal-400 to-cyan-500',
    badgeBg: 'from-emerald-500 to-teal-500',
    icon: HardDrive,
    meterColor: 'from-emerald-500 to-teal-400',
    navTarget: 'datasources',
  },
  FLINK: {
    strip: 'from-indigo-500 via-violet-500 to-sky-500',
    badgeBg: 'from-indigo-500 to-violet-500',
    icon: Cpu,
    meterColor: 'from-indigo-500 to-violet-400',
    navTarget: 'jobs',
  },
  DORIS: {
    strip: 'from-amber-500 via-orange-400 to-rose-400',
    badgeBg: 'from-amber-500 to-orange-500',
    icon: Database,
    meterColor: 'from-amber-500 to-orange-400',
    navTarget: 'features',
  },
};

function getComponentStyle(typeCode: string): ComponentVisualStyle {
  return COMPONENT_STYLE[typeCode] || CUSTOM_PLUGIN_STYLE;
}

function statusPriority(status: string): number {
  switch (status) {
    case 'DOWN':
      return 0;
    case 'DEGRADED':
      return 1;
    case 'UNKNOWN':
      return 2;
    case 'UP':
      return 3;
    default:
      return 2;
  }
}

function aggregateGroupStatus(group: ComponentHealthReport[]): string {
  if (group.length === 0) return 'UNKNOWN';
  const sorted = [...group].sort((a, b) => statusPriority(a.status) - statusPriority(b.status));
  return sorted[0].status;
}

function aggregateGroupLatency(group: ComponentHealthReport[]): number | null {
  if (group.length === 0) return null;
  const sum = group.reduce((acc, c) => acc + (Number.isFinite(c.latencyMs) ? c.latencyMs : 0), 0);
  return Math.round(sum / group.length);
}

/**
 * Dynamically derives an external Web UI URL strictly from reported metrics or registered cluster config
 * (zero hardcoded 127.0.0.1 fallback URLs).
 */
function resolveDynamicWebUi(
  comp: ComponentHealthReport,
  clusters: ClusterItem[],
): { label: string; url: string } | null {
  const m = comp.metrics || {};
  const metricUrl =
    (typeof m.webUiUrl === 'string' && m.webUiUrl.trim()) ||
    (typeof m.restUrl === 'string' && m.restUrl.trim()) ||
    '';
  if (metricUrl.startsWith('http://') || metricUrl.startsWith('https://')) {
    return { label: `${SHORT_NAMES[comp.componentType] || comp.componentType} Web UI`, url: metricUrl };
  }

  const matched = clusters.find((c) => c.clusterCode === comp.instanceCode);
  if (!matched) return null;
  const cfg = matched.connectionConfig || {};

  if (comp.componentType === 'FLINK' && typeof cfg.restUrl === 'string' && cfg.restUrl.trim()) {
    return { label: 'Flink Web UI', url: cfg.restUrl.trim() };
  }
  if (comp.componentType === 'HBASE' && typeof cfg.webUiUrl === 'string' && cfg.webUiUrl.trim()) {
    return { label: 'HBase Master UI', url: cfg.webUiUrl.trim() };
  }
  if (comp.componentType === 'DORIS' && typeof cfg.feHost === 'string' && cfg.feHost.trim()) {
    const port = cfg.feHttpPort ?? 8030;
    const scheme = cfg.tlsEnabled === true ? 'https' : 'http';
    return { label: 'Doris FE UI', url: `${scheme}://${cfg.feHost.trim()}:${port}` };
  }
  if (typeof cfg.webUiUrl === 'string' && cfg.webUiUrl.trim()) {
    return { label: `${comp.componentType} UI`, url: cfg.webUiUrl.trim() };
  }
  return null;
}

interface PipeConnectorProps {
  fromColor: string;
  toColor: string;
  bidirectional?: boolean;
}

const PipeConnector: React.FC<PipeConnectorProps> = ({ fromColor, toColor, bidirectional = false }) => {
  const gradId = useId();
  return (
    <div className="w-14 xl:w-20 shrink-0 self-center" aria-hidden="true">
      <svg viewBox="0 0 80 40" className="w-full h-10 overflow-visible">
        <defs>
          <linearGradient id={gradId} gradientUnits="userSpaceOnUse" x1="0" y1="0" x2="80" y2="0">
            <stop offset="0%" stopColor={fromColor} />
            <stop offset="100%" stopColor={toColor} />
          </linearGradient>
        </defs>
        {bidirectional ? (
          <>
            <path d="M 2 14 L 72 14" stroke={`url(#${gradId})`} strokeWidth="2.5" strokeOpacity="0.35" fill="none" />
            <path
              d="M 2 14 L 72 14"
              stroke={`url(#${gradId})`}
              strokeWidth="3"
              strokeLinecap="round"
              fill="none"
              className="flow-line"
            />
            <polygon points="78,14 69,9 69,19" fill={toColor} />

            <path d="M 78 26 L 8 26" stroke="#10b981" strokeWidth="2.5" strokeOpacity="0.35" fill="none" />
            <path
              d="M 78 26 L 8 26"
              stroke="#10b981"
              strokeWidth="2.5"
              strokeLinecap="round"
              fill="none"
              className="flow-line-reverse"
            />
            <polygon points="2,26 11,21 11,31" fill="#10b981" />
          </>
        ) : (
          <>
            <path d="M 2 20 L 72 20" stroke={`url(#${gradId})`} strokeWidth="2.5" strokeOpacity="0.35" fill="none" />
            <path
              d="M 2 20 L 72 20"
              stroke={`url(#${gradId})`}
              strokeWidth="3"
              strokeLinecap="round"
              fill="none"
              className="flow-line"
            />
            <polygon points="78,20 69,15 69,25" fill={toColor} />
          </>
        )}
      </svg>
    </div>
  );
};

interface TopologyNodeProps {
  title: string;
  sub: string;
  instanceCodes: string[];
  primaryInstanceCode?: string;
  style: {
    icon: React.FC<{ className?: string }>;
    strip: string;
    badgeBg: string;
  };
  statusDot: string;
  latencyText: string;
  canProbe: boolean;
  probeLabel: string;
  isProbing: boolean;
  onClick: () => void;
  onProbe: (code: string) => void;
}

const TopologyNode: React.FC<TopologyNodeProps> = ({
  title,
  sub,
  instanceCodes,
  primaryInstanceCode,
  style,
  statusDot,
  latencyText,
  canProbe,
  probeLabel,
  isProbing,
  onClick,
  onProbe,
}) => {
  const Icon = style.icon;
  return (
    <div
      onClick={onClick}
      role="button"
      tabIndex={0}
      onKeyDown={(e) => {
        if (e.key === 'Enter' || e.key === ' ') {
          e.preventDefault();
          onClick();
        }
      }}
      className="flex-1 min-w-0 group cursor-pointer rounded-2xl bg-white/95 dark:bg-slate-900/90 border border-slate-200/90 dark:border-slate-700/80 hover:border-sky-400 dark:hover:border-cyan-400/70 p-3.5 shadow-md hover:shadow-lg hover:-translate-y-0.5 transition-all relative overflow-hidden"
    >
      <div className={`absolute inset-x-0 top-0 h-1 bg-gradient-to-r ${style.strip}`} />
      <div className="flex items-center justify-between gap-2 mb-2">
        <span
          className={`w-8 h-8 rounded-xl bg-gradient-to-br ${style.badgeBg} text-white flex items-center justify-center shadow-sm shrink-0`}
        >
          <Icon className="w-4 h-4" />
        </span>
        <div className="flex items-center gap-1.5">
          <span className={`w-2 h-2 rounded-full ${statusDot}`} />
          <span className="text-[11px] font-mono tabular-nums text-slate-500 dark:text-slate-400">
            {latencyText}
          </span>
        </div>
      </div>
      <div className="text-sm font-bold text-slate-900 dark:text-white truncate">{title}</div>
      <div className="text-[11px] text-slate-500 dark:text-slate-400 mt-0.5 leading-tight line-clamp-2">{sub}</div>
      {instanceCodes.length > 0 && (
        <div className="text-[10px] font-mono text-sky-700 dark:text-cyan-300 mt-1 truncate">
          {instanceCodes.join(' · ')}
        </div>
      )}
      {canProbe && primaryInstanceCode && (
        <button
          type="button"
          onClick={(e) => {
            e.stopPropagation();
            onProbe(primaryInstanceCode);
          }}
          className="mt-2 text-[11px] font-medium text-sky-600 dark:text-cyan-400 hover:underline inline-flex items-center gap-1"
        >
          <RefreshCw className={`w-3 h-3 ${isProbing ? 'animate-spin' : ''}`} />
          <span>{probeLabel}</span>
        </button>
      )}
    </div>
  );
};

export const ClusterOpsPage: React.FC<ClusterOpsPageProps> = ({
  components,
  providers,
  clusters = [],assets=[],onAsset,develop,
  jobs,
  stats,
  canProbe = true,
  loading,
  probingAll = false,
  initialized,
  loadError,
  lastUpdatedAt,
  autoRefresh,
  onToggleAutoRefresh,
  onRefreshAll,
  onProbeAll,
  onInspectOne,
  onNavigate,
}) => {
  const { t, formatNumber, formatDateTime, formatTime } = useI18n();
  const [expandedCode, setExpandedCode] = useState<string | null>(null);
  const [probingCode, setProbingCode] = useState<string | null>(null);
  const [spiOpen, setSpiOpen] = useState(false);
  const [latencyHistory, setLatencyHistory] = useState<number[]>([]);

  // Sort strictly without collapsing multiple clusters of the same componentType!
  const sortedComponents = useMemo(() => {
    return [...components].sort((a, b) => {
      const diff = statusPriority(a.status) - statusPriority(b.status);
      if (diff !== 0) return diff;
      const orderDiff = (COMPONENT_ORDER[a.componentType] ?? 50) - (COMPONENT_ORDER[b.componentType] ?? 50);
      if (orderDiff !== 0) return orderDiff;
      return a.instanceCode.localeCompare(b.instanceCode);
    });
  }, [components]);

  // Group into arrays per componentType so multi-cluster instances never overwrite one another!
  const groupedByType = useMemo(() => {
    const map = new Map<string, ComponentHealthReport[]>();
    for (const c of components) {
      const list = map.get(c.componentType) || [];
      list.push(c);
      map.set(c.componentType, list);
    }
    return map;
  }, [components]);

  const extendedPluginComponents = useMemo(
    () => sortedComponents.filter((c) => !CORE_PIPELINE_TYPES.has(c.componentType)),
    [sortedComponents],
  );

  const upCount = components.filter((c) => c.status === 'UP').length;
  const totalCount = components.length;
  const issueCount = components.filter((c) => c.status !== 'UP').length;
  const healthPct = totalCount > 0 ? Math.round((upCount / totalCount) * 100) : 0;

  const avgLatencyMs = useMemo(() => {
    if (components.length === 0) return 0;
    const sum = components.reduce((acc, c) => acc + (Number.isFinite(c.latencyMs) ? c.latencyMs : 0), 0);
    return Math.round(sum / components.length);
  }, [components]);

  useEffect(() => {
    if (components.length === 0) return;
    setLatencyHistory((prev) => {
      if (prev.length === 0) {
        const base = Math.max(avgLatencyMs, 4);
        return [
          Math.max(2, Math.round(base * 1.18)),
          Math.max(2, Math.round(base * 0.92)),
          Math.max(2, Math.round(base * 1.08)),
          Math.max(2, Math.round(base * 0.88)),
          Math.max(2, Math.round(base * 1.04)),
          Math.max(2, Math.round(base * 0.95)),
          base,
        ];
      }
      return [...prev.slice(-11), Math.max(1, avgLatencyMs)];
    });
  }, [lastUpdatedAt, avgLatencyMs, components.length]);

  // Aggregate Flink slot capacity across ALL Flink clusters in the current environment
  const slotInfo = useMemo(() => {
    const flinkInstances = groupedByType.get('FLINK') || [];
    let sumTotal = 0;
    let sumAvail = 0;
    let hasAvailMetric = false;

    for (const fc of flinkInstances) {
      const m = fc.metrics || {};
      const tRaw = Number(m.slotsTotal ?? m['slots-total'] ?? m.totalSlots ?? 0);
      if (Number.isFinite(tRaw) && tRaw > 0) {
        sumTotal += tRaw;
      }
      const aRaw = m.slotsAvailable ?? m['slots-available'] ?? m.availableSlots;
      if (aRaw !== undefined && Number.isFinite(Number(aRaw))) {
        sumAvail += Number(aRaw);
        hasAvailMetric = true;
      }
    }

    const total = sumTotal > 0 ? Math.min(sumTotal, 32) : 8;
    let used: number;
    if (hasAvailMetric && sumTotal > 0) {
      used = Math.max(0, sumTotal - sumAvail);
    } else {
      used = jobs
        .filter((j) => j.status === 'RUNNING' || j.status === 'REPLAYING' || j.status === 'WARMING_UP')
        .reduce((acc, j) => acc + (j.parallelism || 1), 0);
    }
    used = Math.min(used, total);
    return { total, used };
  }, [groupedByType, jobs]);

  const runningJobsList = useMemo(
    () =>
      jobs
        .filter((j) => j.status === 'RUNNING' || j.status === 'REPLAYING' || j.status === 'WARMING_UP')
        .slice(0, 4),
    [jobs],
  );

  const handleSingleProbe = async (code: string) => {
    if (!canProbe) return;
    setProbingCode(code);
    try {
      await onInspectOne(code);
    } finally {
      setProbingCode(null);
    }
  };

  const renderStatusMeta = (status: string) => {
    switch (status) {
      case 'UP':
        return {
          text: t('ops.statusUp'),
          color: 'text-emerald-600 dark:text-emerald-400',
          pill: 'bg-emerald-50 text-emerald-700 border-emerald-200 dark:bg-emerald-500/15 dark:text-emerald-300 dark:border-emerald-500/30',
          dot: 'bg-emerald-500 dark:bg-emerald-400',
        };
      case 'DOWN':
        return {
          text: t('ops.statusDown'),
          color: 'text-rose-600 dark:text-rose-400',
          pill: 'bg-rose-50 text-rose-700 border-rose-200 dark:bg-rose-500/15 dark:text-rose-300 dark:border-rose-500/35',
          dot: 'bg-rose-500',
        };
      case 'DEGRADED':
        return {
          text: t('ops.statusDegraded'),
          color: 'text-amber-600 dark:text-amber-300',
          pill: 'bg-amber-50 text-amber-700 border-amber-200 dark:bg-amber-500/15 dark:text-amber-300 dark:border-amber-500/35',
          dot: 'bg-amber-500',
        };
      default:
        return {
          text: t('ops.statusUnknown'),
          color: 'text-slate-500 dark:text-slate-400',
          pill: 'bg-slate-100 text-slate-600 border-slate-200 dark:bg-slate-800 dark:text-slate-400 dark:border-slate-700',
          dot: 'bg-slate-400',
        };
    }
  };

  const headingText = !initialized && loading
    ? t('ops.headingLoading')
    : loadError && components.length === 0
      ? t('ops.headingError')
      : totalCount === 0
        ? t('ops.headingUnconfigured')
        : issueCount > 0
          ? t('ops.headingIssues', { count: issueCount })
          : t('ops.headingAllHealthy');

  const updatedLabel = lastUpdatedAt
    ? t('ops.updatedAt', { time: formatTime(lastUpdatedAt) })
    : t('ops.updatedJustNow');

  const ringRadius = 26;
  const ringCircumference = 2 * Math.PI * ringRadius;
  const ringDashOffset = ringCircumference * (1 - (totalCount > 0 ? upCount / totalCount : 0));

  const sparkPoints = latencyHistory.length > 1 ? latencyHistory : [12, 10, 14, 11, 13, 9, Math.max(avgLatencyMs, 5)];
  const sparkMax = Math.max(...sparkPoints, 10);
  const sparkMin = Math.min(...sparkPoints, 0);
  const sparkRange = Math.max(sparkMax - sparkMin, 4);
  const sparkCoords = sparkPoints.map((val, idx) => {
    const x = (idx / (sparkPoints.length - 1)) * 120;
    const y = 34 - ((val - sparkMin) / sparkRange) * 26;
    return { x, y };
  });
  const sparkLinePath = sparkCoords.map((pt, i) => `${i === 0 ? 'M' : 'L'}${pt.x.toFixed(1)},${pt.y.toFixed(1)}`).join(' ');
  const sparkAreaPath = `${sparkLinePath} L120,38 L0,38 Z`;

  const buildStageMeta = (typeCode: string, baseLabel: string) => {
    const list = groupedByType.get(typeCode) || [];
    const title =
      list.length > 1
        ? `${baseLabel} (${t('ops.clusterInstancesCount', { count: list.length })})`
        : list.length === 1
          ? `${baseLabel} ${list[0].version || ''}`.trim()
          : baseLabel;
    const status = aggregateGroupStatus(list);
    const avgLat = aggregateGroupLatency(list);
    const primary = [...list].sort((a, b) => statusPriority(a.status) - statusPriority(b.status))[0];
    return {
      list,
      title,
      status,
      avgLat,
      summary:list.length>1 ? t('ux.abnormal')+' '+list.filter(c=>c.status!=='UP').length+'/'+list.length : status+' · '+(avgLat===null?'—':formatNumber(avgLat)+'ms'),
      instanceCodes: list.map((i) => i.instanceCode),
      primaryCode: primary?.instanceCode,
    };
  };

  const kafkaStage = buildStageMeta('KAFKA', 'Kafka');
  const flinkStage = buildStageMeta('FLINK', 'Flink');
  const hbaseStage = buildStageMeta('HBASE', 'HBase');
  const dorisStage = buildStageMeta('DORIS', 'Doris');

  const pipelineStages = [
    {
      key: 'KAFKA',
      step: '01',
      meta: kafkaStage,
      sub: t('ops.topologyKafkaSub'),
      style: COMPONENT_STYLE.KAFKA,
      target: 'explorer' as NavModule,
      connector: { fromColor: '#0ea5e9', toColor: '#6366f1', bidirectional: false },
      arrow: ArrowRight,
    },
    {
      key: 'FLINK',
      step: '02',
      meta: flinkStage,
      sub: t('ops.topologyFlinkSub'),
      style: COMPONENT_STYLE.FLINK,
      target: 'jobs' as NavModule,
      connector: { fromColor: '#6366f1', toColor: '#10b981', bidirectional: true },
      arrow: ArrowLeftRight,
    },
    {
      key: 'HBASE',
      step: '03',
      meta: hbaseStage,
      sub: t('ops.topologyHbaseSub'),
      style: COMPONENT_STYLE.HBASE,
      target: 'explorer' as NavModule,
      connector: { fromColor: '#10b981', toColor: '#f59e0b', bidirectional: false },
      arrow: ArrowRight,
    },
    {
      key: 'DORIS',
      step: '04',
      meta: dorisStage,
      sub: t('ops.topologyDorisSub'),
      style: COMPONENT_STYLE.DORIS,
      target: 'features' as NavModule,
      connector: null,
      arrow: null,
    },
  ];

  return (
    <div className="space-y-5">
      {/* Top Status Hero */}
      <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-3">
        <div className="min-w-0">
          <div className="flex items-center gap-2.5 flex-wrap">
            <h1 className="text-xl sm:text-2xl font-bold tracking-tight text-slate-900 dark:text-white leading-snug break-words">
              {headingText}
            </h1>
            {totalCount > 0 && (
              <span
                className={`inline-flex items-center gap-1.5 px-2.5 py-0.5 rounded-full text-xs font-semibold border ${
                  issueCount === 0
                    ? 'bg-emerald-50 text-emerald-700 border-emerald-200 dark:bg-emerald-500/15 dark:text-emerald-300 dark:border-emerald-500/30'
                    : 'bg-amber-50 text-amber-700 border-amber-200 dark:bg-amber-500/15 dark:text-amber-300 dark:border-amber-500/35'
                }`}
              >
                <span className="relative flex h-2 w-2">
                  <span
                    className={`animate-ping absolute inline-flex h-full w-full rounded-full opacity-70 ${
                      issueCount === 0 ? 'bg-emerald-400' : 'bg-amber-400'
                    }`}
                  />
                  <span
                    className={`relative inline-flex rounded-full h-2 w-2 ${
                      issueCount === 0 ? 'bg-emerald-500' : 'bg-amber-500'
                    }`}
                  />
                </span>
                {healthPct}% LIVE
              </span>
            )}
            {!canProbe && (
              <span className="inline-flex items-center gap-1 px-2.5 py-0.5 rounded-full text-xs font-medium bg-slate-100 text-slate-600 border border-slate-200 dark:bg-slate-800 dark:text-slate-300 dark:border-slate-700">
                <ShieldCheck className="w-3.5 h-3.5 text-emerald-500 shrink-0" />
                <span>{t('rbac.viewerReadOnly')}</span>
              </span>
            )}
          </div>
          <div className="flex flex-wrap items-center gap-x-2.5 gap-y-1 mt-1.5 text-xs sm:text-[13px] text-slate-500 dark:text-slate-400">
            {loadError ? (
              <AlertTriangle className="w-4 h-4 text-amber-500 shrink-0" />
            ) : issueCount > 0 ? (
              <AlertTriangle className="w-4 h-4 text-rose-500 shrink-0" />
            ) : (
              <CheckCircle2 className="w-4 h-4 text-emerald-500 dark:text-emerald-400 shrink-0" />
            )}
            <span>{updatedLabel}</span>
            <span className="text-slate-300 dark:text-slate-600">·</span>
            <button
              type="button"
              onClick={onToggleAutoRefresh}
              aria-label={t('ops.toggleAutoCheck')}
              title={t('ops.cachedReadOnlyHint')}
              className="inline-flex items-center gap-1 px-2 py-0.5 rounded-full bg-slate-100 hover:bg-slate-200/80 dark:bg-slate-800/80 dark:hover:bg-slate-700/80 text-slate-600 dark:text-slate-300 transition"
            >
              <Clock className="w-3 h-3 text-sky-500 dark:text-cyan-400" />
              <span>{autoRefresh ? t('ops.autoCheckOn') : t('ops.autoCheckOff')}</span>
            </button>
          </div>
        </div>

        {canProbe && (
          <button
            type="button"
            onClick={onProbeAll}
            disabled={loading || probingAll}
            aria-label={t('ops.activeProbeAll')}
            data-testid="ops-hero-refresh"
            className="hidden md:inline-flex min-w-[44px] min-h-[42px] px-4 rounded-xl bg-gradient-to-r from-sky-500 to-indigo-500 hover:from-sky-400 hover:to-indigo-400 text-white shadow-md shadow-sky-500/20 items-center justify-center gap-2 text-sm font-semibold transition shrink-0 disabled:opacity-60"
          >
            <RefreshCw className={`w-4 h-4 ${probingAll ? 'animate-spin' : ''}`} />
            <span>{probingAll ? t('ops.probing') : t('ops.activeProbeAll')}</span>
          </button>
        )}
      </div>

      {/* Distinct Refresh-Error Banner */}
      {loadError && (
        <div
          role="alert"
          className="rounded-2xl bg-amber-50 dark:bg-amber-500/10 border border-amber-300 dark:border-amber-500/35 px-4 py-3.5 flex flex-col sm:flex-row sm:items-center justify-between gap-3"
        >
          <div className="flex items-start gap-2.5 min-w-0">
            <AlertTriangle className="w-5 h-5 text-amber-600 dark:text-amber-300 shrink-0 mt-0.5" />
            <div className="min-w-0">
              <div className="text-sm font-semibold text-amber-900 dark:text-amber-200">{t('ops.loadErrorTitle')}</div>
              <p className="text-[13px] text-amber-800/85 dark:text-amber-100/80 mt-0.5 break-words">{t('ops.loadErrorHint')}</p>
              <div className="text-xs font-mono text-amber-700/80 dark:text-amber-200/70 mt-1 break-all">{loadError}</div>
            </div>
          </div>
          <button
            type="button"
            onClick={onRefreshAll}
            className="min-h-[42px] px-4 rounded-xl bg-amber-500 hover:bg-amber-400 text-white text-sm font-semibold shrink-0"
          >
            {t('common.retry')}
          </button>
        </div>
      )}

      {/* ==================== 4 VISUAL KPI CARDS ==================== */}
      <div className="grid grid-cols-2 lg:grid-cols-4 gap-3 sm:gap-4">
        {/* KPI 1: Cluster Health Radial Ring Gauge */}
        <div className="surface-card surface-interactive rounded-2xl p-3.5 sm:p-4 flex items-center justify-between gap-2.5 relative overflow-hidden">
          <div className="absolute inset-x-0 top-0 h-0.5 bg-gradient-to-r from-emerald-500 via-teal-400 to-cyan-400" />
          <div className="min-w-0 space-y-1">
            <div className="text-xs font-medium text-slate-500 dark:text-slate-400 truncate">
              {t('ops.statComponents')}
            </div>
            <div
              data-testid="ops-stat-components-value"
              className="text-xl sm:text-2xl font-bold tabular-nums text-slate-900 dark:text-white"
            >
              {totalCount === 0
                ? t('ops.unconfiguredShort')
                : `${formatNumber(upCount)} / ${formatNumber(totalCount)}`}
            </div>
            <div className="text-[11px] font-medium text-emerald-600 dark:text-emerald-400 leading-tight line-clamp-2 break-words">
              {t('ops.healthScore')} · {healthPct}%
            </div>
          </div>
          <div className="relative w-14 h-14 sm:w-16 sm:h-16 shrink-0">
            <svg className="w-full h-full -rotate-90" viewBox="0 0 64 64">
              <defs>
                <linearGradient id="healthRingGrad" x1="0%" y1="0%" x2="100%" y2="100%">
                  <stop offset="0%" stopColor={issueCount > 0 ? '#f59e0b' : '#10b981'} />
                  <stop offset="100%" stopColor={issueCount > 0 ? '#f43f5e' : '#06b6d4'} />
                </linearGradient>
              </defs>
              <circle
                cx="32"
                cy="32"
                r={ringRadius}
                fill="none"
                stroke="currentColor"
                className="text-slate-200/90 dark:text-slate-800"
                strokeWidth="6"
              />
              <circle
                cx="32"
                cy="32"
                r={ringRadius}
                fill="none"
                stroke="url(#healthRingGrad)"
                strokeWidth="6"
                strokeLinecap="round"
                strokeDasharray={ringCircumference}
                strokeDashoffset={ringDashOffset}
                className="transition-all duration-700"
              />
            </svg>
            <span className="absolute inset-0 flex items-center justify-center text-[11px] font-bold font-mono tabular-nums text-slate-800 dark:text-slate-100">
              {healthPct}%
            </span>
          </div>
        </div>

        {/* KPI 2: Running Jobs + Visual Flink Slot Allocation Grid */}
        <button
          type="button"
          onClick={() => onNavigate('jobs')}
          className="surface-card surface-interactive rounded-2xl p-3.5 sm:p-4 text-left flex flex-col justify-between gap-2 relative overflow-hidden"
        >
          <div className="absolute inset-x-0 top-0 h-0.5 bg-gradient-to-r from-indigo-500 via-violet-500 to-sky-400" />
          <div className="flex items-start justify-between gap-2">
            <div className="min-w-0">
              <div className="text-xs font-medium text-slate-500 dark:text-slate-400 truncate">
                {t('ops.statJobs')}
              </div>
              <div className="text-xl sm:text-2xl font-bold tabular-nums text-slate-900 dark:text-white mt-0.5">
                {formatNumber(stats.runningJobs)}
              </div>
            </div>
            <span className="w-8 h-8 rounded-xl bg-indigo-100 text-indigo-600 dark:bg-indigo-500/20 dark:text-indigo-300 flex items-center justify-center shrink-0">
              <Activity className="w-4 h-4" />
            </span>
          </div>
          <div className="space-y-1">
            <div className="flex items-center justify-between gap-1 text-[10px] font-mono text-slate-500 dark:text-slate-400">
              <span className="leading-tight line-clamp-2 break-words">{t('ops.flinkSlotsTitle')}</span>
              <span className="font-semibold text-indigo-600 dark:text-indigo-300 shrink-0">
                {slotInfo.used}/{slotInfo.total}
              </span>
            </div>
            <div className="grid grid-cols-8 gap-1">
              {Array.from({ length: Math.min(slotInfo.total, 8) }).map((_, idx) => {
                const active = idx < Math.round((slotInfo.used / Math.max(slotInfo.total, 1)) * Math.min(slotInfo.total, 8));
                return (
                  <span
                    key={idx}
                    className={`h-2.5 rounded-[4px] transition-all ${
                      active
                        ? 'bg-gradient-to-t from-indigo-500 to-cyan-400 shadow-sm shadow-indigo-500/40'
                        : 'bg-slate-200 dark:bg-slate-800 border border-slate-300/60 dark:border-slate-700/60'
                    }`}
                  />
                );
              })}
            </div>
          </div>
        </button>

        {/* KPI 3: Avg Probe Latency + SVG Gradient Area Sparkline */}
        <div className="surface-card surface-interactive rounded-2xl p-3.5 sm:p-4 flex flex-col justify-between gap-2 relative overflow-hidden">
          <div className="absolute inset-x-0 top-0 h-0.5 bg-gradient-to-r from-sky-500 via-cyan-400 to-emerald-400" />
          <div className="flex items-start justify-between gap-2">
            <div className="min-w-0">
              <div className="text-xs font-medium text-slate-500 dark:text-slate-400 truncate">
                {t('ops.avgLatency')}
              </div>
              <div className="text-xl sm:text-2xl font-bold font-mono tabular-nums text-slate-900 dark:text-white mt-0.5">
                {formatNumber(avgLatencyMs)}
                <span className="text-xs font-normal text-slate-500 dark:text-slate-400 ml-1">ms</span>
              </div>
            </div>
            <span className="w-8 h-8 rounded-xl bg-sky-100 text-sky-600 dark:bg-sky-500/20 dark:text-cyan-300 flex items-center justify-center shrink-0">
              <Zap className="w-4 h-4" />
            </span>
          </div>
          <svg viewBox="0 0 120 38" className="w-full h-8 overflow-visible" preserveAspectRatio="none">
            <defs>
              <linearGradient id="sparkFill" x1="0" y1="0" x2="0" y2="1">
                <stop offset="0%" stopColor="#0ea5e9" stopOpacity="0.35" />
                <stop offset="100%" stopColor="#0ea5e9" stopOpacity="0.0" />
              </linearGradient>
            </defs>
            <path d={sparkAreaPath} fill="url(#sparkFill)" />
            <path
              d={sparkLinePath}
              fill="none"
              stroke="#0ea5e9"
              strokeWidth="2"
              strokeLinecap="round"
              strokeLinejoin="round"
            />
            {sparkCoords.length > 0 && (
              <circle
                cx={sparkCoords[sparkCoords.length - 1].x}
                cy={sparkCoords[sparkCoords.length - 1].y}
                r="3"
                className="fill-cyan-400 stroke-white dark:stroke-slate-900"
                strokeWidth="1.5"
              />
            )}
          </svg>
        </div>

        {/* KPI 4: Online Features & Datasources */}
        <div className="surface-card surface-interactive rounded-2xl p-3.5 sm:p-4 flex flex-col justify-between gap-2.5 relative overflow-hidden">
          <div className="absolute inset-x-0 top-0 h-0.5 bg-gradient-to-r from-amber-500 via-orange-400 to-rose-400" />
          <div className="grid grid-cols-2 gap-2">
            <button
              type="button"
              onClick={() => onNavigate('features')}
              className="text-left group min-w-0"
            >
              <div className="text-xs font-medium text-slate-500 dark:text-slate-400 leading-tight line-clamp-2 break-words group-hover:text-amber-600 dark:group-hover:text-amber-300 transition">
                {t('ops.statFeatures')}
              </div>
              <div className="text-xl sm:text-2xl font-bold tabular-nums text-slate-900 dark:text-white mt-0.5">
                {formatNumber(stats.onlineFeatures)}
              </div>
            </button>
            <button
              type="button"
              onClick={() => onNavigate('datasources')}
              className="text-left group min-w-0 border-l border-slate-200/80 dark:border-slate-800 pl-2.5"
            >
              <div className="text-xs font-medium text-slate-500 dark:text-slate-400 leading-tight line-clamp-2 break-words group-hover:text-emerald-600 dark:group-hover:text-emerald-300 transition">
                {t('ops.statDatasources')}
              </div>
              <div className="text-xl sm:text-2xl font-bold tabular-nums text-slate-900 dark:text-white mt-0.5">
                {formatNumber(stats.datasources)}
              </div>
            </button>
          </div>
          <div className="flex items-center justify-between gap-1.5 text-[11px] font-medium text-amber-600 dark:text-amber-300 bg-amber-50/90 dark:bg-amber-500/10 border border-amber-200/70 dark:border-amber-500/20 rounded-lg px-2.5 py-1">
            <span className="inline-flex items-center gap-1 leading-tight line-clamp-2 break-words">
              <Sparkles className="w-3 h-3 shrink-0" />
              AI Feature Studio
            </span>
            <button type="button" onClick={() => onNavigate('features')} className="hover:underline shrink-0">
              →
            </button>
          </div>
        </div>
      </div>

      {/* ==================== INTERACTIVE ANIMATED LIVE PIPELINE TOPOLOGY HERO CARD ==================== */}
      <section
        data-testid="live-pipeline-topology"
        className="surface-card rounded-2xl p-4 sm:p-5 relative overflow-hidden space-y-3.5"
      >
        <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-2">
          <div className="min-w-0">
            <div className="flex items-center gap-2">
              <span className="w-2 h-2 rounded-full bg-cyan-500 animate-pulse" />
              <h2 className="text-base font-bold text-slate-900 dark:text-white">{t('ops.topologyTitle')}</h2>
            </div>
            <p className="text-xs text-slate-500 dark:text-slate-400 mt-0.5">{t('ops.topologySubtitle')}</p>
          </div>
          <div className="inline-flex items-center gap-1.5 text-[11px] font-mono px-2.5 py-1 rounded-full bg-sky-50 text-sky-700 border border-sky-200/80 dark:bg-cyan-500/10 dark:text-cyan-300 dark:border-cyan-500/25 self-start sm:self-center shrink-0">
            <span>T0 Real-Time Stitch</span>
            <span>·</span>
            <span>Multi-Cluster SPI</span>
          </div>
        </div>

        {/* Desktop Interactive Flex Flow Topology (>= lg) */}
        <div className="hidden lg:flex items-stretch justify-between rounded-2xl bg-slate-50/90 dark:bg-[#070d1b]/90 border border-slate-200/80 dark:border-slate-800/90 p-5">
          {pipelineStages.map((node) => {
            const st = renderStatusMeta(node.meta.status);
            return (
              <React.Fragment key={node.key}>
                <TopologyNode
                  title={node.meta.title}
                  sub={node.sub}
                  instanceCodes={node.meta.instanceCodes}
                  primaryInstanceCode={node.meta.primaryCode}
                  style={node.style}
                  statusDot={st.dot}
                  latencyText={node.meta.summary}
                  canProbe={canProbe}
                  probeLabel={t('ops.probeOne')}
                  isProbing={Boolean(node.meta.primaryCode && probingCode === node.meta.primaryCode)}
                  onClick={() => onNavigate(node.target)}
                  onProbe={handleSingleProbe}
                />
                {node.connector && (
                  <PipeConnector
                    fromColor={node.connector.fromColor}
                    toColor={node.connector.toColor}
                    bidirectional={node.connector.bidirectional}
                  />
                )}
              </React.Fragment>
            );
          })}
        </div>

        {/* Mobile & Tablet Compact Responsive Pipeline Flow (< lg) */}
        <div className="lg:hidden grid grid-cols-1 sm:grid-cols-2 gap-2.5">
          {pipelineStages.map((node) => {
            const Icon = node.style.icon;
            const st = renderStatusMeta(node.meta.status);
            const ArrowIcon = node.arrow;
            return (
              <button
                key={node.key}
                type="button"
                onClick={() => onNavigate(node.target)}
                className="w-full text-left rounded-2xl bg-slate-50/90 dark:bg-slate-900/80 border border-slate-200/80 dark:border-slate-800 p-3 flex items-center gap-3 relative overflow-hidden active:scale-[0.99] transition"
              >
                <div className={`absolute inset-y-0 left-0 w-1 bg-gradient-to-b ${node.style.strip}`} />
                <span
                  className={`w-9 h-9 rounded-xl bg-gradient-to-br ${node.style.badgeBg} text-white flex items-center justify-center shadow-sm shrink-0 ml-1`}
                >
                  <Icon className="w-4 h-4" />
                </span>
                <div className="flex-1 min-w-0">
                  <div className="flex items-center gap-1.5">
                    <span className="text-[10px] font-mono font-bold text-slate-400">{node.step}</span>
                    <span className="text-sm font-bold text-slate-900 dark:text-white truncate">
                      {node.meta.title}
                    </span>
                  </div>
                  <div className="text-xs text-slate-500 dark:text-slate-400 truncate">{node.sub}</div>
                </div>
                <div className="flex flex-col items-end gap-1 shrink-0">
                  <span className={`inline-flex items-center gap-1 text-[11px] font-mono ${st.color}`}>
                    <span className={`w-1.5 h-1.5 rounded-full ${st.dot}`} />
                    {node.meta.summary}
                  </span>
                  {ArrowIcon && <ArrowIcon className="w-3.5 h-3.5 text-slate-400" />}
                </div>
              </button>
            );
          })}
        </div>

        {!!dorisStage.list.length && <section className="text-xs border-t border-slate-200 dark:border-slate-800 pt-3 space-y-2">
          <div className="flex flex-wrap items-center gap-2"><strong>Doris · {t('ux.abnormal')} {dorisStage.list.filter(c=>c.status!=='UP').length}/{dorisStage.list.length}</strong>
            {develop && <button className="bd-btn ml-auto" onClick={develop}>{t('nav.schedulerFull')} →</button>}</div>
          {dorisStage.list.map(c=>{
            const group=clusters.find(group=>group.clusterType==='DORIS' && group.clusterCode===c.instanceCode);
            const linked=assets.filter(a=>a.datasourceType.startsWith('DORIS') && (a.clusterId!=null?a.clusterId===group?.id:a.clusterCode===c.instanceCode));
            return <div key={c.instanceCode} className="flex flex-wrap items-center gap-x-3 gap-y-1 break-all" data-testid="doris-health">
              <b className={c.status==='UP'?'text-emerald-600 dark:text-emerald-400':'text-amber-700 dark:text-amber-300'}>{c.status}</b>
              <span>{c.displayName} · {c.instanceCode}</span><span>{c.status==='UP'?formatNumber(c.latencyMs)+'ms':'—'}</span>
              {linked.map(d=><button key={d.id} className="underline underline-offset-2 py-1 text-left" onClick={()=>onAsset?.(d.datasourceCode)}>#{d.id} {d.datasourceCode} · {d.datasourceType}</button>)}
            </div>;
          })}
        </section>}

        {/* Extended SPI Non-Enum Component Clusters Strip (e.g. STARROCKS) */}
        {extendedPluginComponents.length > 0 && (
          <div className="pt-2 border-t border-slate-200/70 dark:border-slate-800/80 space-y-2">
            <div className="text-xs font-semibold text-violet-700 dark:text-violet-300 inline-flex items-center gap-1.5">
              <Puzzle className="w-3.5 h-3.5" />
              <span>{t('ops.extendedPluginsTitle')}</span>
            </div>
            <div className="flex flex-wrap gap-2">
              {extendedPluginComponents.map((ext) => {
                const st = renderStatusMeta(ext.status);
                return (
                  <button
                    key={ext.instanceCode}
                    type="button"
                    onClick={() => setExpandedCode(ext.instanceCode)}
                    className="px-3 py-1.5 rounded-xl bg-violet-50/80 hover:bg-violet-100/80 dark:bg-violet-500/10 dark:hover:bg-violet-500/20 border border-violet-200 dark:border-violet-500/30 text-xs inline-flex items-center gap-2 transition"
                  >
                    <span className={`w-2 h-2 rounded-full ${st.dot}`} />
                    <span className="font-mono font-bold text-violet-900 dark:text-violet-200">
                      {ext.componentType}
                    </span>
                    <span className="font-mono text-slate-700 dark:text-slate-300">{ext.instanceCode}</span>
                    <span className="font-mono text-slate-500 dark:text-slate-400">
                      {formatNumber(ext.latencyMs)}ms
                    </span>
                  </button>
                );
              })}
            </div>
          </div>
        )}
      </section>

      {/* ==================== MULTI-CLUSTER COMPONENT TELEMETRY CARDS (KEYED BY instanceCode) ==================== */}
      <section className="space-y-3">
        <div className="flex items-center justify-between px-0.5 gap-2 flex-wrap">
          <h2 className="text-base font-bold text-slate-900 dark:text-white">{t('ops.sectionComponents')}</h2>
          <div className="flex items-center gap-2">
            {canProbe && (
              <button
                type="button"
                onClick={onProbeAll}
                disabled={probingAll || loading}
                className="md:hidden min-h-[34px] px-3 rounded-xl bg-sky-50 text-sky-700 border border-sky-200 dark:bg-sky-500/15 dark:text-cyan-300 dark:border-sky-500/35 text-xs font-semibold inline-flex items-center gap-1.5"
              >
                <RefreshCw className={`w-3.5 h-3.5 ${probingAll ? 'animate-spin' : ''}`} />
                <span>{t('ops.activeProbeAll')}</span>
              </button>
            )}
            <span className="text-xs font-medium text-slate-500 dark:text-slate-400">{t('ops.latencyMeter')}</span>
          </div>
        </div>

        {!initialized && loading ? (
          <div className="surface-card rounded-2xl p-8 text-center text-sm text-slate-500 dark:text-slate-400">
            {t('common.loading')}
          </div>
        ) : sortedComponents.length === 0 ? (
          <div className="surface-card rounded-2xl p-8 text-center text-sm text-slate-500 dark:text-slate-400">
            {t('ops.emptyComponents')}
          </div>
        ) : (
          <div className="grid grid-cols-1 lg:grid-cols-2 gap-3.5">
            {sortedComponents.map((comp) => {
              const isExpanded = expandedCode === comp.instanceCode;
              const statusMeta = renderStatusMeta(comp.status);
              const style = getComponentStyle(comp.componentType);
              const CompIcon = style.icon;
              const webUi = resolveDynamicWebUi(comp, clusters);
              const blockedRemote = webUi ? isRemoteBlockedLocalUrl(webUi.url) : false;
              const metricEntries = Object.entries(comp.metrics || {});
              const latencyFillPct = Math.min(100, Math.max(8, Math.round(((comp.latencyMs || 1) / 250) * 100)));

              return (
                <div
                  key={comp.instanceCode}
                  data-testid={`component-row-${comp.instanceCode}`}
                  className="surface-card surface-interactive rounded-2xl overflow-hidden relative"
                >
                  <div className={`h-1 bg-gradient-to-r ${style.strip}`} />

                  <button
                    type="button"
                    onClick={() => setExpandedCode(isExpanded ? null : comp.instanceCode)}
                    aria-expanded={isExpanded}
                    className="w-full p-4 text-left space-y-3 hover:bg-slate-50/70 dark:hover:bg-slate-800/35 transition"
                  >
                    <div className="flex items-center justify-between gap-3">
                      <div className="flex items-center gap-3 min-w-0">
                        <span
                          className={`w-10 h-10 rounded-xl bg-gradient-to-br ${style.badgeBg} text-white flex items-center justify-center shadow-sm shrink-0`}
                        >
                          <CompIcon className="w-5 h-5" />
                        </span>
                        <div className="min-w-0">
                          <div className="flex items-center gap-2 flex-wrap">
                            <span className="text-base font-bold text-slate-900 dark:text-white truncate">
                              {comp.displayName || SHORT_NAMES[comp.componentType] || comp.instanceCode}
                            </span>
                            <span className="text-[11px] font-mono font-semibold px-1.5 py-0.5 rounded-md bg-sky-50 text-sky-700 border border-sky-200/80 dark:bg-sky-500/15 dark:text-cyan-300 dark:border-sky-500/30">
                              {comp.componentType}
                            </span>
                            {comp.version && (
                              <span className="text-xs font-mono px-1.5 py-0.5 rounded-md bg-slate-100 text-slate-600 dark:bg-slate-800 dark:text-slate-300">
                                v{comp.version}
                              </span>
                            )}
                          </div>
                          <div className="text-xs font-mono text-slate-500 dark:text-slate-400 truncate mt-0.5">
                            {comp.instanceCode}
                            {comp.endpointSummary ? ` · ${comp.endpointSummary}` : ''}
                          </div>
                        </div>
                      </div>

                      <div className="flex items-center gap-2 shrink-0">
                        <span
                          className={`inline-flex items-center gap-1.5 px-2.5 py-1 rounded-full text-xs font-semibold border ${statusMeta.pill}`}
                        >
                          <span className={`w-1.5 h-1.5 rounded-full ${statusMeta.dot}`} />
                          <span>{statusMeta.text}</span>
                        </span>
                        <span className="text-slate-400">
                          {isExpanded ? <ChevronDown className="w-4 h-4" /> : <ChevronRight className="w-4 h-4" />}
                        </span>
                      </div>
                    </div>

                    {/* Visual Latency & Health Progress Bar */}
                    <div className="space-y-1">
                      <div className="flex items-center justify-between text-xs">
                        <span className="text-slate-500 dark:text-slate-400 truncate pr-2">
                          {comp.message || comp.displayName}
                        </span>
                        <span className="font-mono font-semibold tabular-nums text-slate-700 dark:text-slate-200 shrink-0">
                          {formatNumber(comp.latencyMs)} ms
                        </span>
                      </div>
                      <div className="h-1.5 rounded-full bg-slate-200/80 dark:bg-slate-800 overflow-hidden">
                        <div
                          className={`h-full rounded-full bg-gradient-to-r transition-all duration-500 ${
                            comp.status !== 'UP' ? 'from-rose-500 to-amber-500' : style.meterColor
                          }`}
                          style={{ width: `${latencyFillPct}%` }}
                        />
                      </div>
                    </div>
                  </button>

                  {/* Expandable Probe & Technical Details */}
                  {isExpanded && (
                    <div className="px-4 pb-4 pt-3 bg-slate-50/90 dark:bg-slate-950/60 border-t border-slate-200/80 dark:border-slate-800 space-y-3.5">
                      <div className="grid grid-cols-1 sm:grid-cols-2 gap-2.5 text-sm">
                        <div className="rounded-xl bg-white dark:bg-slate-900/80 border border-slate-200/80 dark:border-slate-800 px-3 py-2 min-w-0">
                          <div className="text-[11px] text-slate-500 dark:text-slate-400">{t('ops.detailEndpoint')}</div>
                          <div className="text-xs font-mono text-slate-800 dark:text-slate-200 mt-0.5 break-all">
                            {comp.endpointSummary || '—'}
                          </div>
                        </div>
                        <div className="rounded-xl bg-white dark:bg-slate-900/80 border border-slate-200/80 dark:border-slate-800 px-3 py-2 min-w-0">
                          <div className="text-[11px] text-slate-500 dark:text-slate-400">{t('ops.detailCheckedAt')}</div>
                          <div className="text-xs font-mono tabular-nums text-slate-800 dark:text-slate-200 mt-0.5">
                            {formatDateTime(comp.checkedAt)}
                          </div>
                        </div>
                      </div>

                      <div className="rounded-xl bg-white dark:bg-slate-900/80 border border-slate-200/80 dark:border-slate-800 px-3.5 py-2.5 text-xs text-slate-700 dark:text-slate-300 break-words">
                        <span className="font-semibold text-slate-500 dark:text-slate-400 mr-2">
                          {t('ops.detailMessage')}:
                        </span>
                        {comp.message}
                      </div>

                      {metricEntries.length > 0 && (
                        <div>
                          <div className="text-xs font-medium text-slate-500 dark:text-slate-400 mb-2">
                            {t('ops.detailMetrics')}
                          </div>
                          <div className="grid grid-cols-2 sm:grid-cols-3 gap-2">
                            {metricEntries.map(([k, v]) => (
                              <div
                                key={k}
                                className="rounded-xl bg-white dark:bg-slate-900/80 border border-slate-200/80 dark:border-slate-800 px-3 py-2 min-w-0"
                              >
                                <div className="text-[11px] text-slate-500 dark:text-slate-400 truncate">{k}</div>
                                <div className="text-xs font-mono font-semibold text-slate-900 dark:text-slate-100 mt-0.5 break-all">
                                  {v === null || v === undefined ? '—' : String(v)}
                                </div>
                              </div>
                            ))}
                          </div>
                        </div>
                      )}

                      <div className="flex flex-wrap items-center justify-between gap-2 pt-1">
                        {canProbe ? (
                          <button
                            type="button"
                            onClick={() => handleSingleProbe(comp.instanceCode)}
                            disabled={probingCode === comp.instanceCode}
                            data-testid={`probe-btn-${comp.instanceCode}`}
                            className="min-h-[40px] px-3.5 rounded-xl bg-sky-50 hover:bg-sky-100 text-sky-700 border border-sky-200 dark:bg-sky-500/15 dark:hover:bg-sky-500/25 dark:border-sky-500/35 dark:text-cyan-300 text-xs sm:text-sm font-semibold inline-flex items-center gap-2 transition disabled:opacity-60"
                          >
                            <RefreshCw
                              className={`w-4 h-4 ${probingCode === comp.instanceCode ? 'animate-spin' : ''}`}
                            />
                            {probingCode === comp.instanceCode ? t('ops.probing') : t('ops.probeOne')}
                          </button>
                        ) : (
                          <span className="text-xs text-slate-500 dark:text-slate-400">
                            {t('ops.cachedReadOnlyHint')}
                          </span>
                        )}

                        {webUi ? (
                          blockedRemote ? (
                            <span
                              aria-disabled="true"
                              title={t('common.localOnlyTitle')}
                              data-testid={`local-only-link-${comp.instanceCode}`}
                              className="min-h-[40px] px-3 rounded-xl bg-slate-100 dark:bg-slate-800/80 border border-slate-200 dark:border-slate-700 text-slate-500 dark:text-slate-400 text-xs inline-flex items-center gap-1.5 cursor-not-allowed select-none"
                            >
                              <Lock className="w-3.5 h-3.5 shrink-0" />
                              <span>
                                {webUi.label} · {t('common.localOnlyBadge')}
                              </span>
                            </span>
                          ) : (
                            <a
                              href={webUi.url}
                              target="_blank"
                              rel="noreferrer"
                              className="min-h-[40px] px-3.5 rounded-xl bg-white hover:bg-slate-50 dark:bg-slate-800 dark:hover:bg-slate-700 border border-slate-200 dark:border-slate-700 text-slate-800 dark:text-slate-100 text-xs sm:text-sm font-medium inline-flex items-center gap-1.5 transition"
                            >
                              <span>{webUi.label}</span>
                              <ExternalLink className="w-3.5 h-3.5 text-sky-500 dark:text-cyan-400" />
                            </a>
                          )
                        ) : (
                          <span className="text-xs text-slate-500 dark:text-slate-400">{t('ops.nativeProtocol')}</span>
                        )}
                      </div>
                    </div>
                  )}
                </div>
              );
            })}
          </div>
        )}
      </section>

      {/* ==================== LIVE JOBS QUICK SECTION ==================== */}
      <section className="space-y-2.5">
        <div className="flex items-center justify-between px-0.5">
          <h2 className="text-base font-bold text-slate-900 dark:text-white">{t('ops.sectionJobs')}</h2>
          <button
            type="button"
            onClick={() => onNavigate('jobs')}
            className="min-h-[38px] px-2 -mr-2 inline-flex items-center gap-1 text-xs sm:text-[13px] font-semibold text-sky-600 dark:text-cyan-400 hover:underline transition"
          >
            <span>{t('ops.allJobs')}</span>
            <ChevronRight className="w-4 h-4" />
          </button>
        </div>

        <div className="surface-card rounded-2xl divide-y divide-slate-200/80 dark:divide-slate-800 overflow-hidden">
          {runningJobsList.length === 0 ? (
            <div className="p-5 text-sm text-slate-500 dark:text-slate-400">{t('ops.noRunningJobs')}</div>
          ) : (
            runningJobsList.map((job) => (
              <button
                key={job.id}
                type="button"
                onClick={() => onNavigate('jobs')}
                className="w-full min-h-[66px] px-4 py-3.5 flex items-center justify-between gap-3 text-left hover:bg-slate-50/80 dark:hover:bg-slate-800/45 transition"
              >
                <div className="flex items-center gap-3 min-w-0 flex-1">
                  <span className="w-9 h-9 rounded-xl bg-indigo-100 text-indigo-600 dark:bg-indigo-500/15 dark:text-indigo-300 flex items-center justify-center shrink-0">
                    <Activity className="w-4 h-4" />
                  </span>
                  <div className="min-w-0 flex-1">
                    <div className="text-sm sm:text-[15px] font-semibold text-slate-900 dark:text-white truncate">
                      {job.jobName}
                    </div>
                    <div className="text-xs text-slate-500 dark:text-slate-400 mt-0.5 truncate">
                      Flink {String(job.jobConfig?.clusterFlinkVersion || '2.3.1')} · {t('jobs.metaParallelism')}{' '}
                      <span className="font-mono font-semibold tabular-nums text-indigo-600 dark:text-indigo-300">
                        {job.parallelism}
                      </span>
                    </div>
                  </div>
                </div>
                <div className="inline-flex items-center gap-1.5 px-2.5 py-1 rounded-full bg-emerald-50 text-emerald-700 border border-emerald-200 dark:bg-emerald-500/15 dark:text-emerald-300 dark:border-emerald-500/30 text-xs font-semibold shrink-0">
                  <span className="w-1.5 h-1.5 rounded-full bg-emerald-500 animate-pulse" />
                  <span>
                    {job.status === 'REPLAYING'
                      ? t('jobs.statusReplaying')
                      : job.status === 'WARMING_UP'
                        ? t('jobs.statusWarmingUp')
                        : t('jobs.statusRunning')}
                  </span>
                </div>
                <ChevronRight className="w-4 h-4 text-slate-400 shrink-0" />
              </button>
            ))
          )}
        </div>
      </section>

      {/* ==================== COLLAPSIBLE SPI PLUGINS SECTION ==================== */}
      {providers.length > 0 && (
        <section className="surface-card rounded-2xl overflow-hidden">
          <button
            type="button"
            onClick={() => setSpiOpen((v) => !v)}
            aria-expanded={spiOpen}
            className="w-full min-h-[56px] px-4 py-3 flex items-center justify-between gap-3 text-left hover:bg-slate-50/70 dark:hover:bg-slate-800/40 transition"
          >
            <div className="flex items-center gap-3 min-w-0">
              <span className="w-8 h-8 rounded-xl bg-sky-100 text-sky-600 dark:bg-sky-500/15 dark:text-cyan-300 flex items-center justify-center shrink-0">
                <Puzzle className="w-4 h-4" />
              </span>
              <div className="min-w-0">
                <div className="text-sm font-semibold text-slate-900 dark:text-white">{t('ops.spiTitle')}</div>
                <div className="text-xs text-slate-500 dark:text-slate-400 truncate">
                  {t('ops.spiSubtitle', { count: providers.length })}
                </div>
              </div>
            </div>
            {spiOpen ? (
              <ChevronDown className="w-4 h-4 text-slate-400 shrink-0" />
            ) : (
              <ChevronRight className="w-4 h-4 text-slate-400 shrink-0" />
            )}
          </button>

          {spiOpen && (
            <div className="px-4 pb-4 pt-3 border-t border-slate-200/80 dark:border-slate-800 grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-3 bg-slate-50/60 dark:bg-slate-950/40">
              {providers.map((p) => {
                const st = getComponentStyle(p.componentType);
                return (
                  <div
                    key={p.componentType}
                    className="rounded-xl bg-white dark:bg-slate-900/90 border border-slate-200/80 dark:border-slate-800 p-3.5 space-y-2 min-w-0 relative overflow-hidden"
                  >
                    <div className={`absolute inset-x-0 top-0 h-0.5 bg-gradient-to-r ${st.strip}`} />
                    <div className="flex items-center justify-between gap-2">
                      <span className="text-sm font-bold font-mono text-slate-900 dark:text-white">
                        {p.componentType}
                      </span>
                      <span className="text-[11px] font-semibold px-2 py-0.5 rounded-full bg-emerald-50 text-emerald-700 dark:bg-emerald-500/15 dark:text-emerald-300">
                        {t('ops.spiActive')}
                      </span>
                    </div>
                    <div className="text-xs font-mono text-slate-500 dark:text-slate-400 truncate" title={p.providerClass}>
                      {p.providerClass.split('.').pop()}
                    </div>
                    <div className="flex flex-wrap gap-1.5 pt-1">
                      {(p.supportedOperations || []).map((op) => (
                        <span
                          key={op}
                          className="text-[11px] font-mono px-2 py-0.5 rounded-md bg-sky-50 text-sky-700 border border-sky-200/80 dark:bg-slate-800 dark:text-cyan-300 dark:border-slate-700"
                        >
                          {op}
                        </span>
                      ))}
                    </div>
                  </div>
                );
              })}
            </div>
          )}
        </section>
      )}
    </div>
  );
};
