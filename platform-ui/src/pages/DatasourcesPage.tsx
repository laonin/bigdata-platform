import { usePermission } from '../security/PermissionGate';
import React, { useEffect, useMemo, useState } from 'react';
import { createPortal } from 'react-dom';
import {
  Plus,
  Search,
  PlugZap,
  Trash2,
  Edit3,
  X,
  CheckCircle2,
  AlertTriangle,
  Flame,
  Database,
  Radio,
  HardDrive,
  Sparkles,
  Server,
  ShieldAlert,
  ShieldCheck,
  ChevronDown,
  ChevronRight,
  Fingerprint,
  Lock,
} from 'lucide-react';
import { bdpApi, isAbortError } from '../api/client';
import type {
  ClusterItem,
  ConnectivityCheckResult,
  DatasourceAsset,
  DatasourceRequest,
  DatasourceType,
  UserRole,
} from '../types/api';
import { SECRET_MASK } from '../components/DynamicSchemaForm';
import { useI18n, type TranslationKey } from '../i18n/I18nContext';
import { ConfirmDialog } from '../components/ConfirmDialog';
import { useModalBehavior } from '../hooks/useModalBehavior';

interface DatasourcesPageProps {
  datasources: DatasourceAsset[];
  clusters?: ClusterItem[];
  userRole?: UserRole;
  initialized?: boolean;
  loadError?: string | null;
  onRefresh: () => Promise<void>;
  onNotify: (type: 'success' | 'error' | 'info', title: string, detail?: string) => void;
}

const TYPE_FILTERS: Array<{ key: 'ALL' | DatasourceType; labelKey: TranslationKey }> = [
  { key: 'ALL', labelKey: 'ds.filterAll' },
  { key: 'KAFKA', labelKey: 'ds.filterKafka' },
  { key: 'HBASE_LOOKUP', labelKey: 'ds.filterHbaseLookup' },
  { key: 'DORIS', labelKey: 'ds.filterDoris' },
  { key: 'HBASE_SINK', labelKey: 'ds.filterHbaseSink' },
  { key: 'DORIS_SINK', labelKey: 'ds.filterDorisSink' },
];

const DS_THEME: Record<
  DatasourceType,
  {
    icon: React.FC<{ className?: string }>;
    avatar: string;
    strip: string;
    pill: string;
  }
> = {
  KAFKA: {
    icon: Radio,
    avatar: 'from-sky-500 to-cyan-500',
    strip: 'from-sky-500 to-cyan-400',
    pill: 'bg-sky-50 text-sky-700 border-sky-200 dark:bg-sky-500/15 dark:text-sky-300 dark:border-sky-500/35',
  },
  HBASE_LOOKUP: {
    icon: Flame,
    avatar: 'from-emerald-500 to-teal-500',
    strip: 'from-emerald-500 to-teal-400',
    pill: 'bg-emerald-50 text-emerald-700 border-emerald-200 dark:bg-emerald-500/15 dark:text-emerald-300 dark:border-emerald-500/35',
  },
  HBASE_SINK: {
    icon: HardDrive,
    avatar: 'from-teal-500 to-cyan-600',
    strip: 'from-teal-500 to-cyan-500',
    pill: 'bg-teal-50 text-teal-700 border-teal-200 dark:bg-teal-500/15 dark:text-teal-300 dark:border-teal-500/35',
  },
  DORIS: {
    icon: Database,
    avatar: 'from-amber-500 to-orange-500',
    strip: 'from-amber-500 to-orange-400',
    pill: 'bg-amber-50 text-amber-800 border-amber-200 dark:bg-amber-500/15 dark:text-amber-300 dark:border-amber-500/35',
  },
  DORIS_SINK: {
    icon: Database,
    avatar: 'from-orange-500 to-rose-500',
    strip: 'from-orange-500 to-rose-400',
    pill: 'bg-orange-50 text-orange-800 border-orange-200 dark:bg-orange-500/15 dark:text-orange-300 dark:border-orange-500/35',
  },
};

function requiredClusterTypeForDatasource(dsType: DatasourceType): string {
  if (dsType === 'KAFKA') return 'KAFKA';
  if (dsType === 'HBASE_LOOKUP' || dsType === 'HBASE_SINK') return 'HBASE';
  return 'DORIS';
}

export const DatasourcesPage: React.FC<DatasourcesPageProps> = ({
  datasources,
  clusters: propClusters,
  userRole = 'ADMIN',
  initialized = true,
  loadError = null,
  onRefresh,
  onNotify,
}) => {
  const { t, formatNumber } = useI18n();
  const { act } = usePermission();
  const create = act('datasources:datasource:create');
  const edit = act('datasources:datasource:edit');
  const remove = act('datasources:datasource:delete');
  const canMutate = create || edit || remove;

  const [fetchedClusters, setFetchedClusters] = useState<ClusterItem[]>([]);
  const clusters = propClusters && propClusters.length > 0 ? propClusters : fetchedClusters;

  useEffect(() => {
    if (propClusters && propClusters.length > 0) return;
    let mounted = true;
    bdpApi
      .listClusters()
      .then((list) => {
        if (mounted) setFetchedClusters(list);
      })
      .catch((err) => {
        if (!isAbortError(err)) {
          // Non-fatal fallback
        }
      });
    return () => {
      mounted = false;
    };
  }, [propClusters]);

  const clusterById = useMemo(() => new Map(clusters.map((c) => [c.id, c])), [clusters]);

  const [filterType, setFilterType] = useState<'ALL' | DatasourceType>('ALL');
  const [search, setSearch] = useState('');
  const [modalOpen, setModalOpen] = useState(false);
  const [editingAsset, setEditingAsset] = useState<DatasourceAsset | null>(null);
  const [deleteTarget, setDeleteTarget] = useState<DatasourceAsset | null>(null);
  const [deleting, setDeleting] = useState(false);
  const modalRef = useModalBehavior(modalOpen, () => setModalOpen(false));

  // Modal form state (zero hardcoded 127.0.0.1 defaults)
  const [dsType, setDsType] = useState<DatasourceType>('KAFKA');
  const [selectedClusterId, setSelectedClusterId] = useState<number | null>(null);
  const [manualOverrideOpen, setManualOverrideOpen] = useState(false);
  const [dsCode, setDsCode] = useState('');
  const [dsName, setDsName] = useState('');
  const [eventFormat, setEventFormat] = useState('flat-json');
  const [discriminatorField, setDiscriminatorField] = useState('table_name');
  const [bootstrapServers, setBootstrapServers] = useState('');
  const [topic, setTopic] = useState('bdp_fin_ledger_rt');
  const [tableName, setTableName] = useState('fin_ledger');
  const [dimensions, setDimensions] = useState<string[]>(['user_id', 'currency', 'channel']);
  const [newDimInput, setNewDimInput] = useState('');

  // HBase fields
  const [zkQuorum, setZkQuorum] = useState('');
  const [zkPort, setZkPort] = useState(2181);
  const [rowKeyRule, setRowKeyRule] = useState('${currency}');
  const [columnFamily, setColumnFamily] = useState('cf');
  const [qualifiers, setQualifiers] = useState<string[]>(['usd_rate']);
  const [newQualInput, setNewQualInput] = useState('');
  const [cacheTtl, setCacheTtl] = useState(60);

  // Doris fields
  const [dorisHost, setDorisHost] = useState('');
  const [dorisQueryPort, setDorisQueryPort] = useState(9030);
  const [dorisFeHttpPort, setDorisFeHttpPort] = useState(8030);
  const [dorisDb, setDorisDb] = useState('bdp_demo');
  const [secretPassword, setSecretPassword] = useState('');

  const [verifyConn, setVerifyConn] = useState(true);
  const [testing, setTesting] = useState(false);
  const [saving, setSaving] = useState(false);
  const [probeResult, setProbeResult] = useState<ConnectivityCheckResult | null>(null);

  const compatibleClusters = useMemo(() => {
    const targetType = requiredClusterTypeForDatasource(dsType);
    return clusters.filter((c) => c.clusterType === targetType);
  }, [clusters, dsType]);

  const applyClusterEndpoints = (cluster: ClusterItem | undefined | null) => {
    if (!cluster) return;
    const cfg = cluster.connectionConfig || {};
    if (cluster.clusterType === 'KAFKA' && typeof cfg.bootstrapServers === 'string') {
      setBootstrapServers(cfg.bootstrapServers);
    } else if (cluster.clusterType === 'HBASE') {
      if (typeof cfg.zkQuorum === 'string') setZkQuorum(cfg.zkQuorum);
      if (cfg.zkPort !== undefined) setZkPort(Number(cfg.zkPort) || 2181);
    } else if (cluster.clusterType === 'DORIS') {
      if (typeof cfg.feHost === 'string') setDorisHost(cfg.feHost);
      if (cfg.queryPort !== undefined) setDorisQueryPort(Number(cfg.queryPort) || 9030);
      if (cfg.feHttpPort !== undefined) setDorisFeHttpPort(Number(cfg.feHttpPort) || 8030);
      if (typeof cfg.database === 'string' && cfg.database.trim()) setDorisDb(cfg.database.trim());
    }
  };

  const selectDefaultClusterForType = (targetDsType: DatasourceType) => {
    const reqType = requiredClusterTypeForDatasource(targetDsType);
    const matches = clusters.filter((c) => c.clusterType === reqType);
    const preferred =
      matches.find((c) => c.defaultCluster && c.status === 'ACTIVE') ||
      matches.find((c) => c.status === 'ACTIVE') ||
      matches.find((c) => c.defaultCluster) ||
      matches[0] ||
      null;
    setSelectedClusterId(preferred ? preferred.id : null);
    setManualOverrideOpen(!preferred);
    applyClusterEndpoints(preferred);
  };

  const filtered = datasources.filter((d) => {
    if (filterType !== 'ALL' && d.datasourceType !== filterType) return false;
    if (search.trim()) {
      const q = search.toLowerCase();
      return (
        d.datasourceCode.toLowerCase().includes(q) ||
        d.datasourceName.toLowerCase().includes(q) ||
        d.datasourceType.toLowerCase().includes(q) ||
        (d.tableName || '').toLowerCase().includes(q)
      );
    }
    return true;
  });

  const typeLabel = (type: DatasourceType) => {
    const found = TYPE_FILTERS.find((f) => f.key === type);
    return found ? t(found.labelKey) : type;
  };

  const openCreateModal = (presetType: DatasourceType = 'KAFKA') => {
    if (!create) return;
    setEditingAsset(null);
    setDsType(presetType);
    setDsCode(
      presetType === 'HBASE_LOOKUP'
        ? 'dim_fx_rate'
        : presetType === 'HBASE_SINK'
          ? 'hbase_feature_sink'
          : presetType === 'DORIS_SINK'
            ? 'doris_feature_sink'
            : presetType === 'DORIS'
              ? 'doris_fin_ledger'
              : 'kafka_fin_ledger',
    );
    setDsName(
      presetType === 'HBASE_LOOKUP'
        ? t('ds.presetHbaseName')
        : presetType === 'DORIS'
          ? t('ds.presetDorisName')
          : t('ds.presetKafkaName'),
    );
    setEventFormat('flat-json');
    setDiscriminatorField('table_name');
    setBootstrapServers('');
    setTopic('bdp_fin_ledger_rt');
    setTableName(
      presetType === 'HBASE_LOOKUP'
        ? 'dim_fx_rate'
        : presetType === 'HBASE_SINK'
          ? 'bdp_rt_feature_store'
          : presetType === 'DORIS_SINK'
            ? 'ads_bdp_feature_result'
            : 'fin_ledger',
    );
    setDimensions(['user_id', 'currency', 'channel']);
    setZkQuorum('');
    setZkPort(2181);
    setRowKeyRule('${currency}');
    setColumnFamily('cf');
    setQualifiers(['usd_rate']);
    setCacheTtl(60);
    setDorisHost('');
    setDorisQueryPort(9030);
    setDorisFeHttpPort(8030);
    setDorisDb('bdp_demo');
    setSecretPassword('');
    selectDefaultClusterForType(presetType);
    setVerifyConn(true);
    setProbeResult(null);
    setModalOpen(true);
  };

  const openEditModal = (asset: DatasourceAsset) => {
    if (!edit) return;
    setEditingAsset(asset);
    setDsType(asset.datasourceType);
    const cid = asset.clusterId ?? null;
    setSelectedClusterId(cid);
    setManualOverrideOpen(!cid);
    setDsCode(asset.datasourceCode);
    setDsName(asset.datasourceName);
    setEventFormat(asset.eventFormat || 'flat-json');
    setDiscriminatorField(asset.discriminatorField || 'table_name');
    setBootstrapServers(String(asset.connectionConfig?.bootstrapServers || ''));
    setTopic(String(asset.connectionConfig?.topic || asset.tableName || ''));
    setTableName(
      String(
        asset.tableName ||
          asset.connectionConfig?.tableName ||
          asset.connectionConfig?.table ||
          asset.schemaMetadata?.tableName ||
          '',
      ),
    );
    setDimensions(asset.candidateDimensions?.length ? [...asset.candidateDimensions] : ['user_id', 'currency']);
    setZkQuorum(String(asset.connectionConfig?.zkQuorum || ''));
    setZkPort(Number(asset.connectionConfig?.zkPort || 2181));
    setRowKeyRule(String(asset.schemaMetadata?.rowKeyRule || asset.connectionConfig?.rowKeyRule || '${currency}'));
    setColumnFamily(String(asset.schemaMetadata?.columnFamily || asset.connectionConfig?.columnFamily || 'cf'));
    const quals = Array.isArray(asset.schemaMetadata?.qualifiers)
      ? asset.schemaMetadata.qualifiers.map(String)
      : ['usd_rate'];
    setQualifiers(quals);
    setCacheTtl(Number(asset.connectionConfig?.cacheTtlSeconds || 60));
    setDorisHost(String(asset.connectionConfig?.host || asset.connectionConfig?.feHost || ''));
    setDorisQueryPort(Number(asset.connectionConfig?.queryPort || 9030));
    setDorisFeHttpPort(Number(asset.connectionConfig?.feHttpPort || 8030));
    setDorisDb(String(asset.connectionConfig?.database || 'bdp_demo'));

    const hasStoredSecret =
      (asset.secretKeys || []).includes('password') || asset.secretConfig?.password === SECRET_MASK;
    setSecretPassword(hasStoredSecret ? SECRET_MASK : '');
    if (cid) {
      applyClusterEndpoints(clusterById.get(cid));
    }
    setVerifyConn(true);
    setProbeResult(null);
    setModalOpen(true);
  };

  const handleSwitchType = (nextType: DatasourceType) => {
    setDsType(nextType);
    if (nextType === 'HBASE_SINK' && (!tableName || tableName === 'fin_ledger')) {
      setTableName('bdp_rt_feature_store');
    } else if (nextType === 'DORIS_SINK' && (!tableName || tableName === 'fin_ledger')) {
      setTableName('ads_bdp_feature_result');
    }
    selectDefaultClusterForType(nextType);
  };

  const buildPayload = (): DatasourceRequest => {
    const boundCluster = selectedClusterId ? clusterById.get(selectedClusterId) : null;
    const cc = boundCluster?.connectionConfig || {};
    const secretPayload =
      secretPassword.trim() !== '' ? { password: secretPassword.trim() } : undefined;

    if (dsType === 'KAFKA') {
      const resolvedBootstrap = bootstrapServers.trim() || String(cc.bootstrapServers || '');
      const cleanTopic = topic.trim();
      const cleanLogicalTable = tableName.trim() || cleanTopic;
      const connCfg: Record<string, unknown> = { topic: cleanTopic };
      if (resolvedBootstrap) connCfg.bootstrapServers = resolvedBootstrap;

      return {
        clusterId: selectedClusterId,
        tableName: cleanTopic,
        datasourceCode: dsCode.trim(),
        datasourceName: dsName.trim(),
        datasourceType: 'KAFKA',
        eventFormat,
        discriminatorField: eventFormat === 'flat-json' ? discriminatorField.trim() : null,
        connectionConfig: connCfg,
        secretConfig: secretPayload,
        schemaMetadata: {
          tableName: cleanLogicalTable,
          fields: {
            user_id: 'STRING',
            currency: 'STRING',
            channel: 'STRING',
            amount: 'DECIMAL',
            biz_type: 'STRING',
            event_time: 'BIGINT',
          },
        },
        candidateDimensions: dimensions,
        verifyConnectivity: verifyConn,
      };
    }

    const cleanSingleTable = tableName.trim();

    if (dsType === 'HBASE_LOOKUP') {
      const resolvedZk = zkQuorum.trim() || String(cc.zkQuorum || '');
      const resolvedPort = zkPort || Number(cc.zkPort || 2181);
      const connCfg: Record<string, unknown> = {
        zkPort: resolvedPort,
        tableName: cleanSingleTable,
        cacheTtlSeconds: cacheTtl,
        negativeCacheTtlSeconds: 10,
      };
      if (resolvedZk) connCfg.zkQuorum = resolvedZk;

      return {
        clusterId: selectedClusterId,
        tableName: cleanSingleTable,
        datasourceCode: dsCode.trim(),
        datasourceName: dsName.trim(),
        datasourceType: 'HBASE_LOOKUP',
        connectionConfig: connCfg,
        secretConfig: secretPayload,
        schemaMetadata: {
          tableName: cleanSingleTable,
          rowKeyRule: rowKeyRule.trim(),
          columnFamily: columnFamily.trim(),
          qualifiers,
        },
        verifyConnectivity: verifyConn,
      };
    }

    if (dsType === 'HBASE_SINK') {
      const resolvedZk = zkQuorum.trim() || String(cc.zkQuorum || '');
      const resolvedPort = zkPort || Number(cc.zkPort || 2181);
      const connCfg: Record<string, unknown> = {
        zkPort: resolvedPort,
        tableName: cleanSingleTable,
      };
      if (resolvedZk) connCfg.zkQuorum = resolvedZk;

      return {
        clusterId: selectedClusterId,
        tableName: cleanSingleTable,
        datasourceCode: dsCode.trim(),
        datasourceName: dsName.trim(),
        datasourceType: 'HBASE_SINK',
        connectionConfig: connCfg,
        secretConfig: secretPayload,
        schemaMetadata: { tableName: cleanSingleTable, columnFamily: columnFamily.trim() },
        verifyConnectivity: verifyConn,
      };
    }

    const resolvedHost = dorisHost.trim() || String(cc.feHost || cc.host || '');
    const connCfg: Record<string, unknown> = {
      queryPort: dorisQueryPort || Number(cc.queryPort || 9030),
      feHttpPort: dorisFeHttpPort || Number(cc.feHttpPort || 8030),
      database: dorisDb.trim(),
      table: cleanSingleTable,
      tableName: cleanSingleTable,
    };
    if (resolvedHost) connCfg.host = resolvedHost;
    if (typeof cc.username === 'string' && cc.username) connCfg.username = cc.username;

    return {
      clusterId: selectedClusterId,
      tableName: cleanSingleTable,
      datasourceCode: dsCode.trim(),
      datasourceName: dsName.trim(),
      datasourceType: dsType,
      connectionConfig: connCfg,
      secretConfig: secretPayload,
      schemaMetadata: { tableName: cleanSingleTable },
      verifyConnectivity: verifyConn,
    };
  };

  const handleTestConnection = async () => {
    setTesting(true);
    setProbeResult(null);
    try {
      const res = await bdpApi.testDatasourceConnection(buildPayload());
      setProbeResult(res);
    } catch (err) {
      onNotify('error', t('ds.toastTestFail'), err instanceof Error ? err.message : String(err));
    } finally {
      setTesting(false);
    }
  };

  const handleSave = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!(editingAsset ? edit : create)) return;
    setSaving(true);
    try {
      const payload = buildPayload();
      if (editingAsset) {
        const updated = await bdpApi.updateDatasource(editingAsset.id, payload);
        onNotify(
          'success',
          t('ds.toastUpdateOk', { version: updated.version }),
          updated.datasourceType === 'HBASE_LOOKUP' ? t('ds.toastUpdateHbaseDetail') : updated.datasourceCode,
        );
      } else {
        const created = await bdpApi.createDatasource(payload);
        onNotify(
          'success',
          t('ds.toastCreateOk', { code: created.datasourceCode }),
          created.datasourceType === 'HBASE_LOOKUP'
            ? t('ds.toastCreateHbaseDetail')
            : `#${created.id} · ${created.datasourceType} (${created.status})`,
        );
      }
      setModalOpen(false);
      await onRefresh();
    } catch (err) {
      onNotify('error', t('ds.toastSaveFail'), err instanceof Error ? err.message : String(err));
    } finally {
      setSaving(false);
    }
  };

  const handleConfirmDelete = async () => {
    if (!deleteTarget || !remove) return;
    setDeleting(true);
    try {
      await bdpApi.deleteDatasource(deleteTarget.id);
      onNotify('info', t('ds.toastDeleteOk', { code: deleteTarget.datasourceCode }));
      setDeleteTarget(null);
      await onRefresh();
    } catch (err) {
      onNotify('error', t('ds.toastDeleteFail'), err instanceof Error ? err.message : String(err));
    } finally {
      setDeleting(false);
    }
  };

  const addDimension = () => {
    const clean = newDimInput.trim();
    if (clean && !dimensions.includes(clean)) {
      setDimensions([...dimensions, clean]);
    }
    setNewDimInput('');
  };

  const addQualifier = () => {
    const clean = newQualInput.trim();
    if (clean && !qualifiers.includes(clean)) {
      setQualifiers([...qualifiers, clean]);
    }
    setNewQualInput('');
  };

  const renderStatusBadges = (ds: DatasourceAsset) => {
    const boundCluster = ds.clusterCode || (ds.clusterId ? clusterById.get(ds.clusterId)?.clusterCode : null);
    return (
      <div className="flex items-center gap-1.5 flex-wrap mt-1.5">
        {boundCluster && (
          <span className="inline-flex items-center gap-1 px-2 py-0.5 rounded-md bg-slate-100 dark:bg-slate-800 text-[11px] font-mono text-slate-700 dark:text-slate-300">
            <Server className="w-3 h-3 text-sky-500 shrink-0" />
            <span>{boundCluster}</span>
          </span>
        )}
        {ds.status === 'PENDING_VERIFICATION' ? (
          <span
            title={t('badge.pendingVerificationHint')}
            className="inline-flex items-center gap-1 px-2 py-0.5 rounded-full text-[11px] font-semibold bg-amber-50 text-amber-800 border border-amber-300 dark:bg-amber-500/15 dark:text-amber-300 dark:border-amber-500/40"
          >
            <AlertTriangle className="w-3 h-3 shrink-0" />
            {t('badge.pendingVerification')}
          </span>
        ) : ds.status === 'FENCED_COLLISION' ? (
          <span
            title={t('badge.fencedCollisionHint')}
            className="inline-flex items-center gap-1 px-2 py-0.5 rounded-full text-[11px] font-semibold bg-rose-50 text-rose-700 border border-rose-300 dark:bg-rose-500/20 dark:text-rose-300 dark:border-rose-500/40"
          >
            <ShieldAlert className="w-3 h-3 shrink-0" />
            {t('badge.fencedCollision')}
          </span>
        ) : (
          <span className="inline-flex items-center gap-1 px-2 py-0.5 rounded-full text-[11px] font-semibold bg-emerald-50 text-emerald-700 border border-emerald-200 dark:bg-emerald-500/15 dark:text-emerald-300 dark:border-emerald-500/35">
            {ds.status || t('badge.active')}
          </span>
        )}
        {ds.physicalVerified && (
          <span className="inline-flex items-center gap-1 px-2 py-0.5 rounded-full text-[11px] font-medium bg-emerald-50/70 text-emerald-800 border border-emerald-200 dark:bg-emerald-500/10 dark:text-emerald-300 dark:border-emerald-500/25">
            <Fingerprint className="w-3 h-3 shrink-0" />
            <span>{t('badge.physicalVerified')}</span>
          </span>
        )}
      </div>
    );
  };

  const renderPurposeSummary = (ds: DatasourceAsset) => {
    const authoritativeTable =
      ds.tableName ||
      String(ds.connectionConfig?.tableName || ds.connectionConfig?.table || ds.schemaMetadata?.tableName || '—');

    if (ds.datasourceType === 'KAFKA') {
      return (
        <div className="space-y-1.5 text-[13px] min-w-0">
          <div className="text-slate-800 dark:text-slate-200 font-mono break-all">
            {String(ds.connectionConfig?.topic || ds.tableName || '—')}{' '}
            <span className="text-slate-500 dark:text-slate-400">
              ({ds.eventFormat || 'flat-json'}
              {ds.discriminatorField ? ` · ${ds.discriminatorField}` : ''})
            </span>
          </div>
          {ds.candidateDimensions?.length > 0 && (
            <div className="flex flex-wrap gap-1.5">
              {ds.candidateDimensions.map((dim) => (
                <span
                  key={dim}
                  className="px-2 py-0.5 rounded-md bg-sky-50 text-sky-700 border border-sky-200/80 dark:bg-sky-500/15 dark:text-cyan-300 dark:border-sky-500/30 font-mono text-xs"
                >
                  {dim}
                </span>
              ))}
            </div>
          )}
        </div>
      );
    }

    if (ds.datasourceType === 'HBASE_LOOKUP') {
      return (
        <div className="space-y-1 text-[13px] min-w-0">
          <div className="font-mono text-slate-800 dark:text-slate-200 break-all">
            {authoritativeTable} · {String(ds.schemaMetadata?.rowKeyRule || '—')}
          </div>
          <div className="text-xs text-slate-500 dark:text-slate-400 font-mono">
            {String(ds.schemaMetadata?.columnFamily || 'cf')} · TTL{' '}
            {formatNumber(Number(ds.connectionConfig?.cacheTtlSeconds || 60))}s
            {Array.isArray(ds.schemaMetadata?.qualifiers) && ds.schemaMetadata.qualifiers.length > 0
              ? ` · ${(ds.schemaMetadata.qualifiers as string[]).join(', ')}`
              : ''}
          </div>
        </div>
      );
    }

    if (ds.datasourceType === 'DORIS' || ds.datasourceType === 'DORIS_SINK') {
      const hostLabel = String(ds.connectionConfig?.host || ds.connectionConfig?.feHost || '');
      return (
        <div className="space-y-1 text-[13px] min-w-0">
          <div className="font-mono text-slate-800 dark:text-slate-200 break-all">
            {String(ds.connectionConfig?.database || '—')}.{authoritativeTable}
          </div>
          {hostLabel && (
            <div className="text-xs font-mono text-slate-500 dark:text-slate-400 break-all">
              {hostLabel}:{String(ds.connectionConfig?.queryPort || 9030)}
            </div>
          )}
        </div>
      );
    }

    return (
      <div className="text-[13px] font-mono text-slate-800 dark:text-slate-200 break-all">
        {authoritativeTable}
      </div>
    );
  };

  const isSinkType = dsType === 'HBASE_SINK' || dsType === 'DORIS_SINK';
  const inputClass =
    'min-h-[42px] w-full px-3 rounded-xl bg-white dark:bg-slate-950/75 border border-slate-300/80 dark:border-slate-700 text-sm text-slate-900 dark:text-slate-100 placeholder-slate-400 focus:outline-none focus:ring-2 focus:ring-sky-500/35 focus:border-sky-500';

  return (
    <div className="space-y-5">
      {/* Header */}
      <div className="flex flex-col sm:flex-row sm:items-start justify-between gap-3">
        <div className="min-w-0">
          <div className="flex items-center gap-2.5 flex-wrap">
            <h1 className="text-xl sm:text-2xl font-bold tracking-tight text-slate-900 dark:text-white">
              {t('ds.title')}
            </h1>
            {!canMutate && (
              <span className="inline-flex items-center gap-1 px-2.5 py-0.5 rounded-full text-xs font-medium bg-slate-100 text-slate-600 border border-slate-200 dark:bg-slate-800 dark:text-slate-300 dark:border-slate-700">
                <ShieldCheck className="w-3.5 h-3.5 text-emerald-500 shrink-0" />
                <span>{t('rbac.viewerReadOnly')}</span>
              </span>
            )}
          </div>
          <p className="text-sm text-slate-500 dark:text-slate-400 mt-1">{t('ds.subtitle')}</p>
        </div>

        {create && (
          <div className="flex flex-wrap items-center gap-2 shrink-0">
            <button
              type="button"
              onClick={() => openCreateModal('HBASE_LOOKUP')}
              className="min-h-[42px] px-3.5 rounded-xl bg-emerald-50 hover:bg-emerald-100 text-emerald-800 border border-emerald-200 dark:bg-emerald-500/15 dark:hover:bg-emerald-500/25 dark:text-emerald-200 dark:border-emerald-500/35 text-sm font-semibold inline-flex items-center gap-2 transition"
            >
              <Flame className="w-4 h-4 text-emerald-600 dark:text-emerald-400" />
              <span>{t('ds.hotRegisterHbase')}</span>
            </button>
            <button
              type="button"
              onClick={() => openCreateModal('KAFKA')}
              data-testid="ds-add-btn"
              className="min-h-[42px] px-4 rounded-xl bg-gradient-to-r from-sky-500 to-indigo-500 hover:from-sky-400 hover:to-indigo-400 text-white text-sm font-semibold inline-flex items-center gap-1.5 shadow-md shadow-sky-500/20 transition"
            >
              <Plus className="w-4 h-4" />
              <span>{t('ds.registerBtn')}</span>
            </button>
          </div>
        )}
      </div>

      {/* Filter Bar */}
      <div className="flex flex-col md:flex-row md:items-center justify-between gap-3">
        <select
          aria-label={t('ds.formType')}
          value={filterType}
          onChange={(e) => setFilterType(e.target.value as 'ALL' | DatasourceType)}
          className="md:hidden min-h-[44px] w-full px-3.5 rounded-xl bg-white/90 dark:bg-slate-900/85 border border-slate-200 dark:border-slate-700 text-sm text-slate-900 dark:text-slate-100 focus:outline-none focus:border-sky-500"
        >
          {TYPE_FILTERS.map((f) => (
            <option key={f.key} value={f.key} className="bg-white dark:bg-slate-900">
              {t(f.labelKey)}
            </option>
          ))}
        </select>

        <div className="hidden md:flex flex-wrap gap-1.5">
          {TYPE_FILTERS.map((f) => {
            const active = filterType === f.key;
            return (
              <button
                key={f.key}
                type="button"
                onClick={() => setFilterType(f.key)}
                className={`min-h-[38px] px-3.5 rounded-xl text-[13px] font-medium border transition ${
                  active
                    ? 'bg-sky-50 text-sky-700 border-sky-300 dark:bg-sky-500/20 dark:text-cyan-300 dark:border-sky-500/40 shadow-sm'
                    : 'bg-white/80 text-slate-600 border-slate-200/80 hover:text-slate-900 dark:bg-slate-900/60 dark:text-slate-400 dark:border-slate-800 dark:hover:text-slate-100'
                }`}
              >
                {t(f.labelKey)}
              </button>
            );
          })}
        </div>

        <div className="relative w-full md:w-72">
          <Search className="w-4 h-4 text-slate-400 absolute left-3.5 top-1/2 -translate-y-1/2 pointer-events-none" />
          <input
            type="text"
            value={search}
            onChange={(e) => setSearch(e.target.value)}
            placeholder={t('ds.searchPlaceholder')}
            className="min-h-[42px] w-full pl-10 pr-3.5 rounded-xl bg-white/90 dark:bg-slate-900/80 border border-slate-200 dark:border-slate-700/80 text-sm text-slate-900 dark:text-slate-100 placeholder-slate-400 focus:outline-none focus:ring-2 focus:ring-sky-500/30 focus:border-sky-500"
          />
        </div>
      </div>

      {/* Error Banner */}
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

      {/* Content */}
      {!initialized ? (
        <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-4">
          {[0, 1, 2].map((idx) => (
            <div key={idx} className="surface-card rounded-2xl p-5 animate-pulse space-y-3">
              <div className="h-4 w-2/5 rounded bg-slate-200 dark:bg-slate-800" />
              <div className="h-3 w-4/5 rounded bg-slate-200 dark:bg-slate-800" />
              <div className="h-3 w-3/5 rounded bg-slate-200 dark:bg-slate-800" />
            </div>
          ))}
        </div>
      ) : filtered.length === 0 ? (
        <div className="surface-card rounded-2xl p-10 text-center space-y-2">
          <Database className="w-9 h-9 text-slate-400 mx-auto" />
          <div className="text-base font-semibold text-slate-900 dark:text-white">{t('ds.emptyTitle')}</div>
          <p className="text-sm text-slate-500 dark:text-slate-400">{t('ds.emptyHint')}</p>
        </div>
      ) : (
        <>
          {/* Desktop Aligned Table (>= lg) */}
          <div className="hidden lg:block surface-card rounded-2xl overflow-hidden">
            <table className="w-full text-left border-collapse">
              <thead>
                <tr className="border-b border-slate-200/80 dark:border-slate-800 bg-slate-50/90 dark:bg-slate-900/80 text-[13px] text-slate-500 dark:text-slate-400">
                  <th className="py-3.5 px-4 font-semibold">{t('ds.colName')}</th>
                  <th className="py-3.5 px-4 font-semibold w-56">{t('ds.colType')}</th>
                  <th className="py-3.5 px-4 font-semibold">{t('ds.colPurpose')}</th>
                  {canMutate && <th className="py-3.5 px-4 font-semibold text-right w-44">{t('ds.colActions')}</th>}
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-200/70 dark:divide-slate-800 text-sm">
                {filtered.map((ds) => {
                  const theme = DS_THEME[ds.datasourceType] || DS_THEME.KAFKA;
                  const TypeIcon = theme.icon;
                  return (
                    <tr key={ds.id} className="hover:bg-slate-50/80 dark:hover:bg-slate-800/40 transition">
                      <td className="py-3.5 px-4 align-top">
                        <div className="flex items-start gap-3">
                          <span
                            className={`w-9 h-9 rounded-xl bg-gradient-to-br ${theme.avatar} text-white flex items-center justify-center shadow-sm shrink-0 mt-0.5`}
                          >
                            <TypeIcon className="w-4 h-4" />
                          </span>
                          <div className="min-w-0">
                            <div className="font-semibold text-slate-900 dark:text-white">{ds.datasourceName}</div>
                            <div className="text-xs font-mono text-slate-500 dark:text-slate-400 mt-0.5">
                              #{ds.id} · {ds.datasourceCode}
                            </div>
                            {renderStatusBadges(ds)}
                          </div>
                        </div>
                      </td>
                      <td className="py-3.5 px-4 align-top">
                        <div className="flex items-center gap-2 flex-wrap">
                          <span className={`text-xs font-semibold px-2.5 py-0.5 rounded-full border ${theme.pill}`}>
                            {typeLabel(ds.datasourceType)}
                          </span>
                          <span className="text-xs font-mono text-slate-500 dark:text-slate-400">v{ds.version}</span>
                        </div>
                        {ds.datasourceType === 'HBASE_LOOKUP' && (
                          <div className="inline-flex items-center gap-1 text-[11px] font-semibold text-emerald-600 dark:text-emerald-400 mt-1.5">
                            <Sparkles className="w-3 h-3" />
                            <span>{t('ds.hotLoadTag')}</span>
                          </div>
                        )}
                      </td>
                      <td className="py-3.5 px-4 align-top">{renderPurposeSummary(ds)}</td>
                      {canMutate && (
                        <td className="py-3.5 px-4 align-top text-right">
                          <div className="inline-flex items-center justify-end gap-2">
                            {edit && (<button
                              type="button"
                              onClick={() => openEditModal(ds)}
                              className="min-h-[38px] px-3 rounded-xl bg-sky-50 hover:bg-sky-100 text-sky-700 border border-sky-200 dark:bg-sky-500/15 dark:hover:bg-sky-500/25 dark:border-sky-500/35 dark:text-cyan-300 text-[13px] font-medium inline-flex items-center gap-1.5 transition"
                            >
                              <Edit3 className="w-3.5 h-3.5" />
                              <span>{t('common.edit')}</span>
                            </button>)}
                            {remove && (<button
                              type="button"
                              onClick={() => setDeleteTarget(ds)}
                              aria-label={t('common.delete')}
                              className="min-h-[38px] px-2.5 rounded-xl bg-slate-100 hover:bg-rose-50 border border-slate-200 hover:border-rose-300 text-slate-500 hover:text-rose-600 dark:bg-slate-800/80 dark:hover:bg-rose-500/15 dark:border-slate-700 dark:hover:border-rose-500/40 dark:text-slate-400 dark:hover:text-rose-300 text-[13px] inline-flex items-center transition"
                            >
                              <Trash2 className="w-4 h-4" />
                            </button>)}
                          </div>
                        </td>
                      )}
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>

          {/* Mobile & Tablet Single-Column Cards (< lg) */}
          <div className="lg:hidden space-y-3">
            {filtered.map((ds) => {
              const theme = DS_THEME[ds.datasourceType] || DS_THEME.KAFKA;
              const TypeIcon = theme.icon;
              return (
                <div key={ds.id} className="surface-card rounded-2xl overflow-hidden relative">
                  <div className={`h-1 bg-gradient-to-r ${theme.strip}`} />
                  <div className="p-4 space-y-3">
                    <div className="flex items-start gap-3">
                      <span
                        className={`w-10 h-10 rounded-xl bg-gradient-to-br ${theme.avatar} text-white flex items-center justify-center shadow-sm shrink-0`}
                      >
                        <TypeIcon className="w-5 h-5" />
                      </span>
                      <div className="min-w-0 flex-1">
                        <div className="flex items-center gap-1.5 flex-wrap">
                          <span className={`text-[11px] font-semibold px-2 py-0.5 rounded-full border ${theme.pill}`}>
                            {typeLabel(ds.datasourceType)}
                          </span>
                          <span className="text-xs font-mono text-slate-500 dark:text-slate-400">v{ds.version}</span>
                          {ds.datasourceType === 'HBASE_LOOKUP' && (
                            <span className="inline-flex items-center gap-1 text-[11px] font-semibold text-emerald-600 dark:text-emerald-400">
                              <Sparkles className="w-3 h-3" />
                              {t('ds.hotLoadTag')}
                            </span>
                          )}
                        </div>
                        <h3 className="text-[15px] font-bold text-slate-900 dark:text-white mt-1.5 break-words">
                          {ds.datasourceName}
                        </h3>
                        <div className="text-xs font-mono text-slate-500 dark:text-slate-400 mt-0.5 break-all">
                          #{ds.id} · {ds.datasourceCode}
                        </div>
                        {renderStatusBadges(ds)}
                      </div>
                    </div>

                    <div className="pt-2.5 border-t border-slate-200/80 dark:border-slate-800">
                      {renderPurposeSummary(ds)}
                    </div>

                    {canMutate && (
                      <div className="pt-2.5 border-t border-slate-200/80 dark:border-slate-800 flex items-center justify-between gap-2">
                        {edit && (<button
                          type="button"
                          onClick={() => openEditModal(ds)}
                          className="min-h-[42px] flex-1 px-3 rounded-xl bg-sky-50 hover:bg-sky-100 text-sky-700 border border-sky-200 dark:bg-sky-500/15 dark:hover:bg-sky-500/25 dark:border-sky-500/35 dark:text-cyan-300 text-sm font-semibold inline-flex items-center justify-center gap-1.5 transition"
                        >
                          <Edit3 className="w-4 h-4" />
                          <span>{ds.datasourceType === 'HBASE_LOOKUP' ? t('ds.editHotUpgrade') : t('common.edit')}</span>
                        </button>)}
                        {remove && (<button
                          type="button"
                          onClick={() => setDeleteTarget(ds)}
                          className="min-h-[42px] px-3.5 rounded-xl bg-slate-100 hover:bg-rose-50 border border-slate-200 text-slate-600 hover:text-rose-600 dark:bg-slate-800/80 dark:hover:bg-rose-500/15 dark:border-slate-700 dark:text-slate-300 dark:hover:text-rose-300 text-sm inline-flex items-center justify-center gap-1.5 transition"
                        >
                          <Trash2 className="w-4 h-4" />
                          <span>{t('common.delete')}</span>
                        </button>)}
                      </div>
                    )}
                  </div>
                </div>
              );
            })}
          </div>
        </>
      )}

      {/* Responsive Create / Edit Modal */}
      {modalOpen &&
        createPortal(
          <div
            className="fixed inset-0 !mt-0 z-50 bg-slate-900/50 dark:bg-black/75 backdrop-blur-sm flex items-end sm:items-center justify-center p-0 sm:p-4"
            role="dialog"
            aria-modal="true"
            data-testid="ds-modal-overlay"
            onClick={() => setModalOpen(false)}
          >
            <div
              ref={modalRef}
              onClick={(e) => e.stopPropagation()}
              className="bg-white dark:bg-slate-900 border-t sm:border border-slate-200 dark:border-slate-700/80 w-full sm:max-w-2xl h-[94dvh] sm:h-auto sm:max-h-[90vh] rounded-t-3xl sm:rounded-2xl flex flex-col shadow-2xl overflow-hidden"
            >
              <div className="h-1 bg-gradient-to-r from-sky-500 via-emerald-400 to-amber-400 shrink-0" />
              <div className="px-4 sm:px-6 py-4 border-b border-slate-200 dark:border-slate-800 flex items-start justify-between gap-3 shrink-0">
                <div className="min-w-0">
                  <h2 className="text-base sm:text-lg font-bold text-slate-900 dark:text-white">
                    {editingAsset
                      ? t('ds.modalEditTitle', {
                          code: editingAsset.datasourceCode,
                          from: editingAsset.version,
                          to: editingAsset.version + 1,
                        })
                      : t('ds.modalCreateTitle')}
                  </h2>
                  <p className="text-[13px] text-slate-500 dark:text-slate-400 mt-0.5">{t('ds.modalHint')}</p>
                </div>
                <button
                  type="button"
                  onClick={() => setModalOpen(false)}
                  aria-label={t('common.close')}
                  className="min-w-[42px] min-h-[42px] -mr-2 -mt-1 rounded-xl text-slate-400 hover:text-slate-900 dark:hover:text-white hover:bg-slate-100 dark:hover:bg-slate-800 flex items-center justify-center"
                >
                  <X className="w-5 h-5" />
                </button>
              </div>

              <form onSubmit={handleSave} className="flex-1 overflow-y-auto px-4 sm:px-6 py-4 space-y-4">
                {/* Type selector */}
                <div>
                  <label className="block text-[13px] font-medium text-slate-700 dark:text-slate-300 mb-1.5">
                    {t('ds.formType')}
                  </label>
                  <div className="grid grid-cols-2 sm:grid-cols-5 gap-2">
                    {(['KAFKA', 'HBASE_LOOKUP', 'DORIS', 'HBASE_SINK', 'DORIS_SINK'] as DatasourceType[]).map(
                      (type) => (
                        <button
                          key={type}
                          type="button"
                          disabled={Boolean(editingAsset)}
                          onClick={() => handleSwitchType(type)}
                          className={`min-h-[40px] px-2 rounded-xl text-xs font-mono font-semibold border transition ${
                            dsType === type
                              ? 'bg-sky-50 text-sky-700 border-sky-400 dark:bg-sky-500/20 dark:text-cyan-300 dark:border-cyan-400'
                              : 'bg-slate-50 text-slate-600 border-slate-200 hover:border-slate-300 dark:bg-slate-950/60 dark:text-slate-400 dark:border-slate-800'
                          } disabled:opacity-55`}
                        >
                          {type}
                        </button>
                      ),
                    )}
                  </div>
                </div>

                {/* Registered Environment Cluster Binding */}
                <div className="rounded-2xl bg-sky-50/60 dark:bg-sky-500/10 border border-sky-200/80 dark:border-sky-500/25 p-3.5 space-y-2">
                  <label className="block text-[13px] font-semibold text-slate-800 dark:text-slate-100">
                    {t('ds.formCluster')} ({requiredClusterTypeForDatasource(dsType)})
                  </label>
                  <select
                    value={selectedClusterId ?? ''}
                    onChange={(e) => {
                      const val = e.target.value ? Number(e.target.value) : null;
                      setSelectedClusterId(val);
                      if (val) {
                        applyClusterEndpoints(clusterById.get(val));
                      } else {
                        setManualOverrideOpen(true);
                      }
                    }}
                    data-testid="ds-cluster-select"
                    className={`${inputClass} font-mono`}
                  >
                    <option value="">{t('ds.formClusterNone')}</option>
                    {compatibleClusters.map((c) => (
                      <option key={c.id} value={c.id}>
                        {c.clusterName} ({c.clusterCode}) · {c.status}
                        {c.defaultCluster ? ` [${t('env.defaultBadge')}]` : ''}
                      </option>
                    ))}
                  </select>
                  {selectedClusterId && (
                    <p className="text-xs text-sky-700 dark:text-cyan-300">{t('ds.formClusterInherited')}</p>
                  )}
                </div>

                <div className="grid grid-cols-1 sm:grid-cols-2 gap-3.5">
                  <div>
                    <label className="block text-[13px] text-slate-600 dark:text-slate-300 mb-1">
                      {t('ds.formCode')}
                    </label>
                    <input
                      required
                      disabled={Boolean(editingAsset)}
                      value={dsCode}
                      onChange={(e) => setDsCode(e.target.value)}
                      className={`${inputClass} font-mono disabled:opacity-60`}
                    />
                  </div>
                  <div>
                    <label className="block text-[13px] text-slate-600 dark:text-slate-300 mb-1">
                      {t('ds.formName')}
                    </label>
                    <input
                      required
                      value={dsName}
                      onChange={(e) => setDsName(e.target.value)}
                      className={inputClass}
                    />
                  </div>
                </div>

                {/* KAFKA Config */}
                {dsType === 'KAFKA' && (
                  <div className="space-y-3.5 rounded-2xl bg-slate-50 dark:bg-slate-950/60 border border-slate-200/80 dark:border-slate-800 p-4">
                    <div className="grid grid-cols-1 sm:grid-cols-3 gap-3">
                      <div>
                        <label className="block text-[13px] text-slate-600 dark:text-slate-300 mb-1">
                          {t('ds.formTopic')} *
                        </label>
                        <input
                          required
                          pattern="^[^,\s]+$"
                          value={topic}
                          onChange={(e) => setTopic(e.target.value)}
                          className={`${inputClass} font-mono`}
                        />
                      </div>
                      <div>
                        <label className="block text-[13px] text-slate-600 dark:text-slate-300 mb-1">
                          {t('ds.formEventFormat')}
                        </label>
                        <select
                          value={eventFormat}
                          onChange={(e) => setEventFormat(e.target.value)}
                          className={`${inputClass} font-mono`}
                        >
                          <option value="flat-json">flat-json</option>
                          <option value="canal-json">canal-json</option>
                        </select>
                      </div>
                      <div>
                        <label className="block text-[13px] text-slate-600 dark:text-slate-300 mb-1">
                          {t('ds.formLogicalTable')}
                        </label>
                        <input
                          value={tableName}
                          onChange={(e) => setTableName(e.target.value)}
                          className={`${inputClass} font-mono`}
                        />
                      </div>
                    </div>

                    {eventFormat === 'flat-json' && (
                      <div>
                        <label className="block text-[13px] text-slate-600 dark:text-slate-300 mb-1">
                          {t('ds.formDiscriminator')}
                        </label>
                        <input
                          value={discriminatorField}
                          onChange={(e) => setDiscriminatorField(e.target.value)}
                          className={`${inputClass} font-mono`}
                        />
                      </div>
                    )}

                    {/* Candidate Dimensions */}
                    <div>
                      <label className="block text-[13px] text-slate-600 dark:text-slate-300 mb-1.5">
                        {t('ds.formCandidateDims')}
                      </label>
                      <div className="flex flex-wrap gap-1.5 mb-2">
                        {dimensions.map((d) => (
                          <span
                            key={d}
                            className="inline-flex items-center gap-1.5 px-2.5 py-1 rounded-lg bg-sky-50 text-sky-700 border border-sky-200 dark:bg-sky-500/15 dark:text-cyan-300 dark:border-sky-500/35 text-xs font-mono"
                          >
                            {d}
                            <button
                              type="button"
                              onClick={() => setDimensions(dimensions.filter((x) => x !== d))}
                              className="hover:text-rose-500"
                            >
                              <X className="w-3.5 h-3.5" />
                            </button>
                          </span>
                        ))}
                      </div>
                      <div className="flex gap-2">
                        <input
                          value={newDimInput}
                          onChange={(e) => setNewDimInput(e.target.value)}
                          onKeyDown={(e) => {
                            if (e.key === 'Enter') {
                              e.preventDefault();
                              addDimension();
                            }
                          }}
                          placeholder={t('ds.formAddDimPlaceholder')}
                          className={`${inputClass} font-mono flex-1 min-w-0`}
                        />
                        <button
                          type="button"
                          onClick={addDimension}
                          className="min-h-[40px] px-3.5 rounded-xl bg-sky-50 hover:bg-sky-100 text-sky-700 border border-sky-200 dark:bg-slate-800 dark:hover:bg-slate-700 dark:border-slate-700 dark:text-cyan-300 text-sm font-medium shrink-0"
                        >
                          {t('ds.formAddDimBtn')}
                        </button>
                      </div>
                    </div>

                    {/* Collapsible Manual Bootstrap Fallback */}
                    <div>
                      <button
                        type="button"
                        onClick={() => setManualOverrideOpen((v) => !v)}
                        className="text-xs font-medium text-slate-600 dark:text-slate-400 inline-flex items-center gap-1 hover:underline"
                      >
                        {manualOverrideOpen ? <ChevronDown className="w-3.5 h-3.5" /> : <ChevronRight className="w-3.5 h-3.5" />}
                        <span>{t('ds.formClusterManualFallback')}</span>
                      </button>
                      {manualOverrideOpen && (
                        <div className="mt-2">
                          <label className="block text-[13px] text-slate-600 dark:text-slate-300 mb-1">
                            {t('ds.formBootstrap')}
                          </label>
                          <input
                            required={!selectedClusterId}
                            value={bootstrapServers}
                            onChange={(e) => setBootstrapServers(e.target.value)}
                            placeholder="kafka-broker-1:9092"
                            className={`${inputClass} font-mono`}
                          />
                        </div>
                      )}
                    </div>
                  </div>
                )}

                {/* HBASE Config */}
                {(dsType === 'HBASE_LOOKUP' || dsType === 'HBASE_SINK') && (
                  <div className="space-y-3.5 rounded-2xl bg-slate-50 dark:bg-slate-950/60 border border-slate-200/80 dark:border-slate-800 p-4">
                    <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
                      <div>
                        <label className="block text-[13px] text-slate-600 dark:text-slate-300 mb-1">
                          {t('ds.formHbaseTable')} *
                        </label>
                        <input
                          required
                          pattern="^[^,\s]+$"
                          value={tableName}
                          onChange={(e) => setTableName(e.target.value)}
                          data-testid="ds-table-name-input"
                          className={`${inputClass} font-mono`}
                        />
                      </div>
                      <div>
                        <label className="block text-[13px] text-slate-600 dark:text-slate-300 mb-1">
                          {t('ds.formCf')}
                        </label>
                        <input
                          value={columnFamily}
                          onChange={(e) => setColumnFamily(e.target.value)}
                          className={`${inputClass} font-mono`}
                        />
                      </div>
                    </div>

                    {isSinkType && (
                      <p className="text-xs text-amber-800 dark:text-amber-300 font-medium">
                        {t('ds.formSingleTableRequired')}
                      </p>
                    )}

                    {dsType === 'HBASE_LOOKUP' && (
                      <>
                        <div>
                          <label className="block text-[13px] text-slate-600 dark:text-slate-300 mb-1">
                            {t('ds.formRowKey')}
                          </label>
                          <input
                            value={rowKeyRule}
                            onChange={(e) => setRowKeyRule(e.target.value)}
                            className={`${inputClass} font-mono`}
                          />
                        </div>
                        <div>
                          <div className="flex items-center justify-between text-[13px] text-slate-600 dark:text-slate-300 mb-1">
                            <span>{t('ds.formCacheTtl')}</span>
                            <span className="font-mono font-semibold text-sky-600 dark:text-cyan-300">
                              {t('ds.formSeconds', { n: cacheTtl })}
                            </span>
                          </div>
                          <input
                            type="range"
                            min={10}
                            max={600}
                            step={10}
                            value={cacheTtl}
                            onChange={(e) => setCacheTtl(Number(e.target.value))}
                            className="w-full accent-sky-500"
                          />
                        </div>
                        <div>
                          <label className="block text-[13px] text-slate-600 dark:text-slate-300 mb-1.5">
                            {t('ds.formQualifiers')}
                          </label>
                          <div className="flex flex-wrap gap-1.5 mb-2">
                            {qualifiers.map((q) => (
                              <span
                                key={q}
                                className="inline-flex items-center gap-1.5 px-2.5 py-1 rounded-lg bg-emerald-50 text-emerald-700 border border-emerald-200 dark:bg-emerald-500/15 dark:text-emerald-300 dark:border-emerald-500/35 text-xs font-mono"
                              >
                                {columnFamily}:{q}
                                <button
                                  type="button"
                                  onClick={() => setQualifiers(qualifiers.filter((x) => x !== q))}
                                  className="hover:text-rose-500"
                                >
                                  <X className="w-3.5 h-3.5" />
                                </button>
                              </span>
                            ))}
                          </div>
                          <div className="flex gap-2">
                            <input
                              value={newQualInput}
                              onChange={(e) => setNewQualInput(e.target.value)}
                              placeholder={t('ds.formAddQualPlaceholder')}
                              className={`${inputClass} font-mono flex-1 min-w-0`}
                            />
                            <button
                              type="button"
                              onClick={addQualifier}
                              className="min-h-[40px] px-3.5 rounded-xl bg-emerald-50 hover:bg-emerald-100 text-emerald-700 border border-emerald-200 dark:bg-slate-800 dark:hover:bg-slate-700 dark:border-slate-700 dark:text-emerald-300 text-sm font-medium shrink-0"
                            >
                              {t('ds.formAddQualBtn')}
                            </button>
                          </div>
                        </div>
                      </>
                    )}

                    {/* Collapsible Manual ZK Fallback */}
                    <div>
                      <button
                        type="button"
                        onClick={() => setManualOverrideOpen((v) => !v)}
                        className="text-xs font-medium text-slate-600 dark:text-slate-400 inline-flex items-center gap-1 hover:underline"
                      >
                        {manualOverrideOpen ? <ChevronDown className="w-3.5 h-3.5" /> : <ChevronRight className="w-3.5 h-3.5" />}
                        <span>{t('ds.formClusterManualFallback')}</span>
                      </button>
                      {manualOverrideOpen && (
                        <div className="grid grid-cols-1 sm:grid-cols-2 gap-3 mt-2">
                          <div>
                            <label className="block text-[13px] text-slate-600 dark:text-slate-300 mb-1">
                              {t('ds.formZkQuorum')}
                            </label>
                            <input
                              required={!selectedClusterId}
                              value={zkQuorum}
                              onChange={(e) => setZkQuorum(e.target.value)}
                              placeholder="zk-node-1,zk-node-2"
                              className={`${inputClass} font-mono`}
                            />
                          </div>
                          <div>
                            <label className="block text-[13px] text-slate-600 dark:text-slate-300 mb-1">
                              {t('ds.formZkPort')}
                            </label>
                            <input
                              type="number"
                              value={zkPort}
                              onChange={(e) => setZkPort(Number(e.target.value))}
                              className={`${inputClass} font-mono`}
                            />
                          </div>
                        </div>
                      )}
                    </div>
                  </div>
                )}

                {/* DORIS Config */}
                {(dsType === 'DORIS' || dsType === 'DORIS_SINK') && (
                  <div className="space-y-3.5 rounded-2xl bg-slate-50 dark:bg-slate-950/60 border border-slate-200/80 dark:border-slate-800 p-4">
                    <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
                      <div>
                        <label className="block text-[13px] text-slate-600 dark:text-slate-300 mb-1">
                          {t('ds.formDorisDb')} *
                        </label>
                        <input
                          required
                          value={dorisDb}
                          onChange={(e) => setDorisDb(e.target.value)}
                          className={`${inputClass} font-mono`}
                        />
                      </div>
                      <div>
                        <label className="block text-[13px] text-slate-600 dark:text-slate-300 mb-1">
                          {t('ds.formTableName')} *
                        </label>
                        <input
                          required
                          pattern="^[^,\s]+$"
                          value={tableName}
                          onChange={(e) => setTableName(e.target.value)}
                          data-testid="ds-table-name-input"
                          className={`${inputClass} font-mono`}
                        />
                      </div>
                    </div>

                    {isSinkType && (
                      <p className="text-xs text-amber-800 dark:text-amber-300 font-medium">
                        {t('ds.formSingleTableRequired')}
                      </p>
                    )}

                    {/* Collapsible Manual Doris Endpoint & Masked Password Override */}
                    <div>
                      <button
                        type="button"
                        onClick={() => setManualOverrideOpen((v) => !v)}
                        className="text-xs font-medium text-slate-600 dark:text-slate-400 inline-flex items-center gap-1 hover:underline"
                      >
                        {manualOverrideOpen ? <ChevronDown className="w-3.5 h-3.5" /> : <ChevronRight className="w-3.5 h-3.5" />}
                        <span>{t('ds.formClusterManualFallback')}</span>
                      </button>
                      {manualOverrideOpen && (
                        <div className="grid grid-cols-1 sm:grid-cols-2 gap-3 mt-2">
                          <div>
                            <label className="block text-[13px] text-slate-600 dark:text-slate-300 mb-1">
                              {t('ds.formDorisHost')}
                            </label>
                            <input
                              required={!selectedClusterId}
                              value={dorisHost}
                              onChange={(e) => setDorisHost(e.target.value)}
                              placeholder="doris-fe.internal"
                              className={`${inputClass} font-mono`}
                            />
                          </div>
                          <div>
                            <label className="block text-[13px] text-slate-600 dark:text-slate-300 mb-1">
                              {t('ds.formDorisPort')}
                            </label>
                            <input
                              type="number"
                              value={dorisQueryPort}
                              onChange={(e) => setDorisQueryPort(Number(e.target.value))}
                              className={`${inputClass} font-mono`}
                            />
                          </div>
                          <div className="sm:col-span-2">
                            <label className="flex items-center gap-1.5 text-[13px] text-slate-600 dark:text-slate-300 mb-1">
                              <Lock className="w-3.5 h-3.5 text-amber-500" />
                              <span>{t('ds.formSecretPassword')}</span>
                            </label>
                            <input
                              type="password"
                              autoComplete="new-password"
                              value={secretPassword}
                              onChange={(e) => setSecretPassword(e.target.value)}
                              placeholder={SECRET_MASK}
                              className={`${inputClass} font-mono`}
                            />
                          </div>
                        </div>
                      )}
                    </div>
                  </div>
                )}

                {/* Connectivity Probe Result */}
                {probeResult && (
                  <div
                    className={`rounded-xl px-4 py-3 border text-sm flex items-start gap-2.5 ${
                      probeResult.reachable
                        ? 'bg-emerald-50 border-emerald-200 text-emerald-900 dark:bg-emerald-500/10 dark:border-emerald-500/35 dark:text-emerald-200'
                        : 'bg-rose-50 border-rose-200 text-rose-900 dark:bg-rose-500/10 dark:border-rose-500/35 dark:text-rose-200'
                    }`}
                  >
                    {probeResult.reachable ? (
                      <CheckCircle2 className="w-5 h-5 text-emerald-500 dark:text-emerald-400 shrink-0 mt-0.5" />
                    ) : (
                      <AlertTriangle className="w-5 h-5 text-rose-500 dark:text-rose-400 shrink-0 mt-0.5" />
                    )}
                    <div className="min-w-0">
                      <div className="font-semibold">
                        {probeResult.reachable
                          ? t('ds.connReachable', { ms: formatNumber(probeResult.latencyMs) })
                          : t('ds.connUnreachable')}
                      </div>
                      <div className="text-xs font-mono opacity-85 mt-0.5 break-all">
                        {probeResult.endpoint} — {probeResult.diagnostic}
                      </div>
                    </div>
                  </div>
                )}

                <label className="inline-flex items-center gap-2.5 text-sm text-slate-700 dark:text-slate-300 cursor-pointer">
                  <input
                    type="checkbox"
                    checked={verifyConn}
                    onChange={(e) => setVerifyConn(e.target.checked)}
                    className="w-4 h-4 rounded border-slate-300 dark:border-slate-600 accent-sky-500"
                  />
                  <span>{t('ds.formVerifyOnSave')}</span>
                </label>

                <div className="pt-3 border-t border-slate-200 dark:border-slate-800 flex flex-col-reverse sm:flex-row sm:items-center justify-between gap-2.5 safe-bottom">
                  {act('datasources:datasource:test') && (<button
                    type="button"
                    onClick={handleTestConnection}
                    disabled={testing}
                    className="min-h-[44px] px-4 rounded-xl bg-sky-50 hover:bg-sky-100 text-sky-700 border border-sky-200 dark:bg-sky-500/15 dark:hover:bg-sky-500/25 dark:border-sky-500/35 dark:text-cyan-300 text-sm font-semibold inline-flex items-center justify-center gap-2 transition disabled:opacity-60"
                  >
                    <PlugZap className="w-4 h-4" />
                    <span>{testing ? t('ds.testingConn') : t('ds.testConn')}</span>
                  </button>)}
                  <div className="flex flex-col-reverse sm:flex-row gap-2.5">
                    <button
                      type="button"
                      onClick={() => setModalOpen(false)}
                      className="min-h-[44px] px-4 rounded-xl bg-slate-100 hover:bg-slate-200 text-slate-700 border border-slate-200 dark:bg-slate-800 dark:hover:bg-slate-700 dark:border-slate-700 dark:text-slate-200 text-sm font-medium"
                    >
                      {t('common.cancel')}
                    </button>
                    <button
                      type="submit"
                      disabled={saving}
                      data-testid="ds-modal-save"
                      className="min-h-[44px] px-5 rounded-xl bg-gradient-to-r from-sky-500 to-indigo-500 hover:from-sky-400 hover:to-indigo-400 text-white text-sm font-semibold shadow-md shadow-sky-500/20 transition disabled:opacity-60"
                    >
                      {saving ? t('common.saving') : t('common.save')}
                    </button>
                  </div>
                </div>
              </form>
            </div>
          </div>,
          document.body,
        )}

      {/* Delete Confirmation Dialog */}
      <ConfirmDialog
        open={Boolean(deleteTarget)}
        title={t('ds.deleteConfirmTitle')}
        description={
          deleteTarget
            ? t('ds.deleteConfirmDesc', { name: deleteTarget.datasourceName, code: deleteTarget.datasourceCode })
            : ''
        }
        confirmLabel={deleting ? t('common.deleting') : t('ds.deleteConfirmBtn')}
        cancelLabel={t('common.cancel')}
        destructive
        busy={deleting}
        onCancel={() => setDeleteTarget(null)}
        onConfirm={handleConfirmDelete}
      />
    </div>
  );
};
