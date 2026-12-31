import { CatalogIssue } from '../components/CatalogIssue';
import { AssetChecks, assetCopy } from './AssetChecks';
import { consumerTypeLabel, extractImpactedConsumers, referenceReason, revisionCopy } from './datasourceRevision';
import { assetProbeKey,registrationKey } from '../utils/assetStatus';
import { offlineApi } from '../api/offline';
import { developmentSource,type Source } from './offline/model';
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
import { dorisReadCopy, dorisReadMessage } from './dorisReadCopy';
import { ApiError, bdpApi, isAbortError } from '../api/client';
import type {
  ClusterItem,
  ConnectivityCheckResult,
  DatasourceAsset,
  DatasourceImpactedConsumer,
  DatasourceRequest,
  DatasourceType,
  UserRole,
} from '../types/api';
import { SECRET_MASK } from '../components/DynamicSchemaForm';
import { useI18n, type TranslationKey } from '../i18n/I18nContext';
import { ConfirmDialog } from '../components/ConfirmDialog';
import { useModalBehavior } from '../hooks/useModalBehavior';

export interface AssetFilters {detail?:number;type:'ALL'|DatasourceType; search:string}
interface DatasourcesPageProps {
  filters:React.MutableRefObject<AssetFilters|undefined>;
  environment?:string;
  develop?:(source:Source)=>void;
  target?:{code:string;id?:number};
  returnToRule?:()=>void;
  returnToOps?:()=>void;
  returnToJobs?:()=>void;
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
  clusters: propClusters,target,filters,environment='',develop,returnToOps,returnToJobs,returnToRule,
  userRole = 'ADMIN',
  initialized = true,
  loadError = null,
  onRefresh,
  onNotify,
}) => {
  const { t, formatNumber, locale } = useI18n();
  const copy = assetCopy[locale];
  const revisionText = revisionCopy[locale];
  const { act } = usePermission();
  const create = act('datasources:datasource:create');
  const edit = act('datasources:datasource:edit');
  const remove = act('datasources:datasource:delete');
  const canMutate = create || edit || remove;
  const ready = initialized && !loadError;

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

  const [options,setOptions]=useState<Source[]>([]);
  const [pending,setPending]=useState(!!develop);
  const [optionsFailed,setOptionsFailed]=useState(false);
  const [retry,requestOptions]=useState(0);
  const canDevelop=!!develop;
  useEffect(()=>{
    let live=true;
    setOptions([]);setOptionsFailed(false);setPending(canDevelop);
    if(canDevelop)void offlineApi.sources().then(list=>{if(live)setOptions(list);})
      .catch(()=>{if(live)setOptionsFailed(true);}).finally(()=>{if(live)setPending(false);});
    return ()=>{live=false;};
  },[canDevelop,environment,datasources,retry]);

  const [category,setCategory]=useState<'ALL' | DatasourceType>(filters.current?.type??'ALL');
  const [typed,setTyped]=useState(filters.current?.search??'');
  const [released,setReleased]=useState<typeof target>();
  const lookup=!!target&&!!returnToRule&&target!==released;
  const [lookupQuery,setLookupQuery]=useState('');
  const originLink=React.useRef<HTMLButtonElement>(null);
  useEffect(()=>{if(lookup){setLookupQuery('');originLink.current?.focus()}},[lookup,target]);
  const pin=!lookup&&target!==released?target:undefined;
  const match=pin&&datasources.find(d=>d.datasourceCode===pin.code&&(pin.id==null||d.id===pin.id));
  const filterType=lookup?'HBASE_LOOKUP':pin?'ALL':category;
  const search=lookup?lookupQuery:pin?'':typed;
  const searchBox=React.useRef<HTMLInputElement>(null);
  const [detail,setDetail]=useState(filters.current?.detail);
  const aimed=React.useRef<typeof target>();
  useEffect(()=>{
    if(!pin||aimed.current===pin||!match)return;
    const frame=requestAnimationFrame(()=>{
      const item=document.getElementById('asset-name-'+match.id);
      if(item){aimed.current=pin;if(returnToJobs)setDetail(match.id);item.focus();item.scrollIntoView({block:'nearest'})}
    });
    return ()=>cancelAnimationFrame(frame);
  },[pin,match,initialized,returnToJobs]);
  useEffect(()=>{
    if(!pin&&!lookup)filters.current={type:category,search:typed,detail};
  },[category,typed,detail,filters,pin,lookup]);
  const changeSearch=(value:string)=>{if(lookup){setLookupQuery(value);return}setReleased(target);setTyped(value);setDetail(undefined);};
  const changeType=(type:'ALL'|DatasourceType)=>{setReleased(target);setCategory(type);setDetail(undefined);};
  const restoreList=()=>{
    setReleased(target);setDetail(filters.current?.detail);
    requestAnimationFrame(()=>searchBox.current?.focus());
  };
  const [modalOpen, setModalOpen] = useState(false);
  const [editingAsset, setEditingAsset] = useState<DatasourceAsset | null>(null);
  const [deleteTarget, setDeleteTarget] = useState<DatasourceAsset | null>(null);
  const [deleting, setDeleting] = useState(false);
  const [deleteReason, setDeleteReason] = useState('');
  const [deleteConsumers, setDeleteConsumers] = useState<DatasourceImpactedConsumer[]>([]);
  const [bindingError, setBindingError] = useState('');
  const [bindingConsumers, setBindingConsumers] = useState<DatasourceImpactedConsumer[]>([]);
  const [conflict,setConflict] = useState<'stale'|'loading'|'error'|DatasourceAsset>();
  const editScope = React.useRef(0);
  const review = React.useRef<HTMLDivElement>(null);
  const nameInput = React.useRef<HTMLInputElement>(null);
  React.useLayoutEffect(()=>{
    setConflict(undefined);
    setBindingError('');
    setBindingConsumers([]);
    return ()=>{ ++editScope.current; };
  },[modalOpen,editingAsset,environment,edit]);
  React.useLayoutEffect(()=>{
    if (conflict==='stale' || bindingError) review.current?.focus();
  },[conflict,bindingError]);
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
  const readCopy = dorisReadCopy[locale];
  const readNotice = dsType === 'DORIS' ? dorisReadMessage(locale, probeResult?.diagnostic) : undefined;
  // A probe belongs to one form revision, even when switching A → B → A.
  const probeRevision = React.useRef(0);
  React.useLayoutEffect(() => {
    setProbeResult(null);
    setTesting(false);
    return () => { ++probeRevision.current; };
  }, [modalOpen, editingAsset, dsType, selectedClusterId, clusterById.get(selectedClusterId ?? 0)?.configVersion,
    dsCode, dsName, eventFormat, discriminatorField, bootstrapServers, topic, tableName, dimensions,
    zkQuorum, zkPort, rowKeyRule, columnFamily, qualifiers, cacheTtl, dorisHost, dorisQueryPort,
    dorisFeHttpPort, dorisDb, secretPassword, verifyConn]);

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
      matches.find((c) => c.defaultCluster && c.status === 'ACTIVE' && c.healthStatus==='UP') ||
      matches.find((c) => c.status === 'ACTIVE' && c.healthStatus==='UP') ||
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
    if(pin)return d.id===match?.id;
    if (filterType !== 'ALL' && d.datasourceType !== filterType) return false;
    if (search.trim()) {
      const q = search.trim().toLowerCase();
      if(/^#\d+$/.test(q))return d.id===Number(q.slice(1));
      return (
        ('#'+d.id)===q || (d.clusterCode||'').toLowerCase().includes(q) ||
        String(d.connectionConfig?.database??'').toLowerCase().includes(q) ||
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
    setDsCode('');setDsName('');
    setEventFormat('flat-json');
    setDiscriminatorField('table_name');
    setBootstrapServers('');
    setTopic('');setTableName('');setDimensions([]);
    setZkQuorum('');
    setZkPort(2181);
    setRowKeyRule('');
    setColumnFamily('cf');
    setQualifiers([]);
    setCacheTtl(60);
    setDorisHost('');
    setDorisQueryPort(9030);
    setDorisFeHttpPort(8030);
    setDorisDb('');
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
        (asset.datasourceType === 'KAFKA' && asset.schemaMetadata?.tableName) ||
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
    setSecretPassword('');setProbeResult(null);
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
        schemaMetadata: editingAsset ? {
          ...editingAsset.schemaMetadata, tableName: cleanLogicalTable,
        } : {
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
      schemaMetadata: { ...(dsType === 'DORIS' ? editingAsset?.schemaMetadata : {}), tableName: cleanSingleTable },
      candidateDimensions: dsType === 'DORIS' ? editingAsset?.candidateDimensions : undefined,
      verifyConnectivity: dsType === 'DORIS' || verifyConn,
    };
  };

  const handleTestConnection = async () => {
    const revision = ++probeRevision.current;
    setTesting(true);
    setProbeResult(null);
    try {
      const res = await bdpApi.testDatasourceConnection(buildPayload());
      if (revision === probeRevision.current) setProbeResult(res);
    } catch (err) {
      if (revision !== probeRevision.current || isAbortError(err)) return;
      onNotify('error', t('ds.toastTestFail'), err instanceof Error ? err.message : String(err));
    } finally {
      if (revision === probeRevision.current) setTesting(false);
    }
  };

  const compareBinding = async () => {
    if (!edit || !editingAsset || conflict === 'loading') return;
    const scope = editScope.current;
    setConflict('loading');
    try {
      const options = await bdpApi.listDatasources(editingAsset.datasourceType);
      if (scope !== editScope.current) return;
      const latest = options.find(item =>
        item.id === editingAsset.id && item.datasourceCode === editingAsset.datasourceCode &&
        item.environmentId === editingAsset.environmentId && item.environmentCode === editingAsset.environmentCode &&
        item.datasourceType === editingAsset.datasourceType && !item.catalogIssue &&
        Number.isSafeInteger(item.version) && item.version > editingAsset.version);
      setConflict(latest ?? 'error');
    } catch {
      if (scope === editScope.current) setConflict('error');
    }
  };

  const handleSave = async (e: React.FormEvent) => {
    e.preventDefault();
    if (saving || conflict || !(editingAsset ? edit : create)) return;
    const scope = editScope.current;
    setBindingError('');
    setBindingConsumers([]);
    setSaving(true);
    try {
      const payload = buildPayload();
      if (editingAsset) {
        if (!Number.isSafeInteger(editingAsset.version) || editingAsset.version < 1) {
          setBindingError(revisionText.error);
          return;
        }
        const updated = await bdpApi.updateDatasource(editingAsset.id, {...payload, expectedVersion: editingAsset.version});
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
      if (scope === editScope.current) setModalOpen(false);
      await onRefresh();
    } catch (err) {
      if (scope !== editScope.current) return;
      if (editingAsset && err instanceof ApiError) {
        if (err.code === 'DATASOURCE_VERSION_CONFLICT' || err.code === 'DATASOURCE_VERSION_REQUIRED') {
          setConflict('stale');
          return;
        }
        const blocked = referenceReason(locale, err.code);
        if (blocked) {
          setBindingError(blocked);
          setBindingConsumers(extractImpactedConsumers(err.details));
          return;
        }
      }
      const reason = err instanceof ApiError && dsType === 'DORIS' ? dorisReadMessage(locale, err.code) : undefined;
      onNotify('error', t('ds.toastSaveFail'), reason ?? (err instanceof Error ? err.message : String(err)));
    } finally {
      setSaving(false);
    }
  };

  const handleConfirmDelete = async () => {
    if (!deleteTarget || !remove || deleteReason || deleting) return;
    setDeleting(true);
    try {
      await bdpApi.deleteDatasource(deleteTarget.id);
      onNotify('info', t('ds.toastDeleteOk', { code: deleteTarget.datasourceCode }));
      setDeleteTarget(null);
      await onRefresh();
    } catch (err) {
      const blocked = err instanceof ApiError && referenceReason(locale, err.code);
      if (blocked) {
        setDeleteReason(blocked);
        setDeleteConsumers(extractImpactedConsumers(err.details));
        return;
      }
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
            {String(ds.connectionConfig?.database || '—')}.<wbr/>{authoritativeTable}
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
    <div className="asset-workspace space-y-4">
      <div className="asset-head">
        <h1>{t('ux.inventory')} <span role="status" aria-atomic="true" data-testid="asset-count">
          {!initialized?t('common.loading'):loadError?'—':t('ux.assetMatches',{count:filtered.length,total:datasources.length})}
        </span></h1>
        {!canMutate && <span>{t('rbac.viewerReadOnly')}</span>}
        {create && (
          <div className="flex flex-wrap items-center gap-2 shrink-0">

            <button
              type="button"
              onClick={() => openCreateModal(filterType==='ALL'?'KAFKA':filterType)}
              data-testid="ds-add-btn"
              className="min-h-[42px] px-4 rounded-xl bg-gradient-to-r from-sky-500 to-indigo-500 hover:from-sky-400 hover:to-indigo-400 text-white text-sm font-semibold inline-flex items-center gap-1.5 shadow-md shadow-sky-500/20 transition"
            >
              <Plus className="w-4 h-4" />
              <span>{t('ds.registerBtn')}</span>
            </button>
          </div>
        )}
      </div>

      {(pin||returnToOps||returnToJobs||returnToRule)&&<div className="asset-origin">
        {returnToRule&&<button ref={originLink} type="button" className="ops-link" onClick={returnToRule} data-testid="return-rule">← {t('ux.backRule')}</button>}
        {lookup&&<><span>{t('ux.lookupPurpose')}</span>
          <button type="button" className="ops-link" onClick={restoreList}>{t('ux.backInventory')}</button></>}
        {returnToJobs&&<button type="button" className="ops-link" onClick={returnToJobs} data-testid="return-job">← {t('ux.backJob')}</button>}
        {returnToOps&&<button type="button" className="ops-link" onClick={returnToOps} data-testid="return-inspection">← {t('ux.backInspect')}</button>}
        {pin&&<><span>{t('ux.specifiedAsset')} · {match?'#'+match.id+' · '+match.datasourceCode:initialized && !loadError?t('ux.bindingUnavailable'):t('ux.regUnavailable')}</span>
          <button type="button" className="ops-link" onClick={restoreList}>{t('ux.backInventory')}</button></>}
      </div>}
      {/* Filter Bar */}
      <div className="flex flex-col md:flex-row md:items-center justify-between gap-3">
        <select
          aria-label={t('ds.formType')}
          value={filterType}
          onChange={(e) => changeType(e.target.value as 'ALL' | DatasourceType)}
          className="md:hidden min-h-[44px] w-full px-3.5 rounded-xl bg-white/90 dark:bg-slate-900/85 border border-slate-200 dark:border-slate-700 text-sm text-slate-900 dark:text-slate-100 focus:outline-none focus:border-sky-500"
        >
          {TYPE_FILTERS.map((f) => (
            <option key={f.key} value={f.key} className="bg-white dark:bg-slate-900">
              {t(f.labelKey)}
            </option>
          ))}
        </select>

        <div className="asset-types hidden md:flex flex-wrap">
          {TYPE_FILTERS.map((f) => {
            const active = filterType === f.key;
            return (
              <button
                key={f.key}
                type="button"
                aria-pressed={active} onClick={() => changeType(f.key)}
                className={`min-h-[38px] px-3.5 rounded-xl text-[13px] font-medium border transition ${
                  active
                    ? 'bg-sky-50 text-sky-700 border-sky-300 dark:bg-sky-500/20 dark:text-cyan-300 dark:border-sky-500/40 shadow-sm'
                    : 'bg-white/80 text-slate-600 border-slate-200/80 hover:text-slate-900 dark:bg-slate-900/60 dark:text-slate-400 dark:border-slate-800 dark:hover:text-slate-100'
                }`}
              >
                {t(f.labelKey)} <span aria-hidden="true">{!ready?'—':f.key==='ALL'?datasources.length:datasources.filter(x=>x.datasourceType===f.key).length}</span>
              </button>
            );
          })}
        </div>

        <div className="relative w-full md:w-72">
          <Search className="w-4 h-4 text-slate-400 absolute left-3.5 top-1/2 -translate-y-1/2 pointer-events-none" />
          <input
            type="text"
            ref={searchBox} value={search} style={{paddingRight:38}}
            onChange={(e) => changeSearch(e.target.value)}
            aria-label={t('ds.searchPlaceholder')} placeholder={t('ux.assetFind')}
            className="min-h-[42px] w-full pl-10 pr-3.5 rounded-xl bg-white/90 dark:bg-slate-900/80 border border-slate-200 dark:border-slate-700/80 text-sm text-slate-900 dark:text-slate-100 placeholder-slate-400 focus:outline-none focus:ring-2 focus:ring-sky-500/30 focus:border-sky-500"
          />
          {search&&<button type="button" aria-label={t('ux.clearSearchOnly')} title={t('ux.clearSearchOnly')}
            onClick={()=>{changeSearch('');searchBox.current?.focus()}} className="absolute right-1 inset-y-0 w-9">×</button>}
        </div>
      </div>

      {ready && optionsFailed && <p className="text-sm" role="alert">{t('ux.srcError')} <button className="underline" onClick={()=>requestOptions(n=>n+1)}>{t('common.retry')}</button></p>}
      {/* Content */}
      {loadError ? (
        <div
          role="alert"
          className="surface-card rounded-2xl border border-amber-300/70 bg-amber-50 text-amber-900 dark:border-amber-500/30 dark:bg-amber-500/10 dark:text-amber-200 p-4 flex flex-col sm:flex-row sm:items-center justify-between gap-3"
        >
          <div className="flex items-start gap-3 min-w-0">
            <AlertTriangle className="w-5 h-5 shrink-0 mt-0.5 text-amber-600 dark:text-amber-400" />
            <div className="min-w-0">
              <div className="text-sm font-semibold">{t('common.loadFailed')}</div>
              {loadError==='CATALOG_ENVIRONMENT_MISMATCH' ? <p className="text-sm">{copy.mismatch}</p> : <>
                <p className="text-xs opacity-90 mt-0.5">{t('common.loadFailedHint')}</p>
                <div className="font-mono text-xs opacity-75 mt-1 break-all">{loadError}</div>
              </>}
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
      ) : !initialized ? (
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
          {lookup&&!search?<><h2>{t('ux.noLookupAssets')}</h2>
            <p>{t(create?'ux.registerLookup':'ux.requestLookup')}</p></>:<>
          <div className="text-base font-semibold text-slate-900 dark:text-white">{t(datasources.length||search?'ux.noAssetsFound':'ds.emptyTitle')}</div>
          {datasources.length||search ? <button className="bd-btn" onClick={()=>{
            if(pin){restoreList();return}
            if(search)changeSearch('');else changeType('ALL');
            searchBox.current?.focus();
          }}>{t(pin?'ux.backInventory':search?'ux.clearSearchOnly':'ux.resetAssets')}</button> :
          <p className="text-sm text-slate-500 dark:text-slate-400">{t(create ? 'ds.emptyHint' : 'ds.emptyReadOnly')}</p>}</>}
        </div>
      ) : (
        <section className="asset-list" data-development={!!develop} aria-label={t('ds.title')}>
          <div className="asset-row asset-columns">
            <span>{t('ds.colName')}</span>
            <span>{t('ds.formType')}</span><span>{t('ux.objectPath')}</span>
            <span>{t('ux.probeColumn')}</span>
            {develop && <span>{t('ux.eligibility')}</span>}
            <span>{t('ds.colActions')}</span>
          </div>
          {filtered.map(ds=>{
            const cluster=clusterById.get(ds.clusterId??0);
            const health=cluster && (!ds.clusterCode || ds.clusterCode===cluster.clusterCode)
              && (ds.environmentId==null || ds.environmentId===cluster.environmentId)
              && cluster.clusterType===requiredClusterTypeForDatasource(ds.datasourceType)
              ? cluster.healthStatus : undefined;
            const source=!ds.catalogIssue && develop && developmentSource(ds,environment,cluster,options);
            const isDoris=ds.datasourceType==='DORIS';
            const db=ds.datasourceType.startsWith('DORIS')?String(ds.connectionConfig?.database||''):'';
            const object=String(ds.tableName||ds.connectionConfig?.topic||ds.connectionConfig?.tableName||ds.connectionConfig?.table||'—');
            const state=ds.catalogIssue?t('ux.regUnavailable'):source?(source.availability==='UNMAPPED'?copy.unmapped:copy.mapped):
              ds.datasourceType.endsWith('_SINK')?t('ux.outputOnly'):!isDoris?'—':pending?t('common.loading'):optionsFailed?t('common.loadFailed'):
              !ds.physicalVerified||(cluster && !cluster.physicalClusterId)?t('ux.notVerified'):t('ux.noDev');
            const expanded=detail===ds.id;
            const toggle=()=>setDetail(expanded?undefined:ds.id);
            return <article className="asset-row" data-testid={'asset-row-'+ds.id} key={ds.id}
              data-expanded={expanded} onKeyDown={e=>{if(e.key==='Escape' && expanded){
                setDetail(undefined);e.currentTarget.querySelector('button')?.focus();
              }}}>
              <button id={'asset-name-'+ds.id} onClick={toggle} aria-expanded={expanded} className="asset-title">
                {expanded?<ChevronDown size={15}/>:<ChevronRight size={15}/>}
                <span><b>{ds.datasourceName}</b><code>#{ds.id} · {ds.datasourceCode}</code></span>
              </button>
              <span>{typeLabel(ds.datasourceType)}</span>
              <code className="asset-purpose">{db && <>{db}.<wbr/></>}{object}</code>
              <div><code>{ds.clusterCode||cluster?.clusterCode||'—'}</code>
                {ds.catalogIssue ? <CatalogIssue asset={ds} /> :
                <small className="asset-health" data-state={health} title={health}>
                  {ds.clusterId==null && !ds.clusterCode?t('ux.noClusterBinding'):
                    copy.probe+' · '+t(assetProbeKey(health))}
                </small>}
              </div>
              {develop && <div className="asset-eligibility">
                <span>{state}</span>
              </div>}
              <div className="asset-actions">
                {source && <button type="button" className="asset-start" onClick={()=>develop?.(source)}>{t('ux.startSql')}</button>}
                {!ds.catalogIssue && (edit||remove) && <button type="button" aria-label={t('common.more')+' · '+ds.datasourceName} aria-expanded={expanded} onClick={toggle}>•••</button>}
              </div>
              {expanded && ds.catalogIssue && <section className="asset-detail" aria-label={ds.datasourceName}>
                <code>{environment} / #{ds.id} / {ds.clusterCode} (#{ds.clusterId})</code>
                <AssetChecks asset={ds} health={health}/>
                <button className="ops-link" type="button" onClick={onRefresh}>{t('common.retry')}</button>
              </section>}
              {expanded && !ds.catalogIssue && <section className="asset-detail" aria-label={ds.datasourceName}>
                <div><h3>{t('ds.colPurpose')}</h3>{renderPurposeSummary(ds)}</div>
                <div><h3 title={ds.status}>v{ds.version} · {t('ux.registration')} · {t(registrationKey(ds.status))}</h3>
                  <AssetChecks asset={ds} health={health}/>
                  {develop && isDoris && <div className="source-coordinate">
                    <code>{environment} / #{ds.id} / {cluster?.clusterCode || ds.clusterCode || '—'} / {db || '—'}</code>
                    <button className="ops-link" type="button" onClick={async()=>{
                      try {
                        await navigator.clipboard.writeText([environment,'#'+ds.id,ds.datasourceCode,cluster?.clusterCode,db].filter(Boolean).join(' / '));
                        onNotify('success',t('common.copied'));
                      } catch {onNotify('error',t('exp.d.copyFailed'));}
                    }}>{t('ux.copyCoord')}</button>
                  </div>}
                  {source && <>
                    <code>{source.type} / {source.physicalClusterId}</code>
                    {source.availability==='UNMAPPED' && <p>{t('ux.handoff')}</p>}
                  </>}
                  {develop && isDoris && !source && !pending && !optionsFailed &&
                    <p>{t(!ds.physicalVerified||(cluster && !cluster.physicalClusterId)?'ux.verifySource':options.length?'ux.srcConflict':'ux.noDev')}</p>}
                </div>
                <div className="asset-actions">
                  {edit && <button type="button" onClick={()=>openEditModal(ds)}><Edit3 size={14}/>{t('common.edit')}</button>}
                  {remove && <button type="button" onClick={()=>{setDeleteReason('');setDeleteConsumers([]);setDeleteTarget(ds);}}><Trash2 size={14}/>{t('common.delete')}</button>}
                  <button onClick={()=>{toggle();document.getElementById('asset-name-'+ds.id)?.focus();}} aria-label={t('common.close')}><X size={15}/></button>
                </div>
              </section>}
            </article>;
          })}
        </section>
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
                  <p className="text-[13px] text-slate-500 dark:text-slate-400 mt-0.5">{typeLabel(dsType)} · {t(dsType==='KAFKA'?'ux.kafkaUse':dsType==='DORIS'?'ux.dorisUse':dsType==='HBASE_LOOKUP'?'ds.modalHint':'ux.sinkUse')}</p>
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
                          aria-pressed={dsType===type} onClick={() => handleSwitchType(type)}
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
                        {c.clusterName} ({c.clusterCode}) · {t(registrationKey(c.status))} · {t('ux.regProbe')} {t(assetProbeKey(c.healthStatus))}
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
                      aria-label={t('ds.formCode')} placeholder={dsType.toLowerCase()+'_orders'} value={dsCode}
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
                      ref={nameInput} aria-label={t('ds.formName')} placeholder={typeLabel(dsType)} value={dsName}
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
                  <div role="status"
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
                        {readNotice ? (probeResult.reachable ? readCopy.passed : readCopy.failed) : probeResult.reachable
                          ? t('ds.connReachable', { ms: formatNumber(probeResult.latencyMs) })
                          : t('ds.connUnreachable')}
                      </div>
                      {readNotice ? <p className="mt-1 text-sm leading-5" data-testid="probe-scope">{readNotice}</p> : <>
                        <div className="text-xs font-mono opacity-85 mt-0.5 break-all">
                          {probeResult.endpoint} — {probeResult.diagnostic}
                        </div>
                        <p className="mt-1 text-xs leading-5" data-testid="probe-scope">{copy.scope}</p>
                      </>}
                    </div>
                  </div>
                )}

                {dsType === 'DORIS' ? <p className="text-sm bd-muted">{readCopy.note}</p> :
                <label className="inline-flex items-center gap-2.5 text-sm text-slate-700 dark:text-slate-300 cursor-pointer">
                  <input
                    type="checkbox"
                    checked={verifyConn}
                    onChange={(e) => setVerifyConn(e.target.checked)}
                    className="w-4 h-4 rounded border-slate-300 dark:border-slate-600 accent-sky-500"
                  />
                  <span>{t('ds.formVerifyOnSave')}</span>
                </label>}

                {(conflict || bindingError) && <div ref={review} tabIndex={-1} role="alert"
                  data-testid="ds-conflict" className="rounded-lg border border-amber-500 p-3 text-sm space-y-2 break-words">
                  <p>{bindingError || revisionText.stale}</p>
                  {bindingConsumers.length > 0 && (
                    <div className="space-y-1.5 pt-1" data-testid="ds-impacted-consumers">
                      <div className="text-xs font-semibold text-amber-900 dark:text-amber-200">{revisionText.whereUsedTitle}</div>
                      <ul className="space-y-1 text-xs">
                        {bindingConsumers.map((consumer) => (
                          <li key={`${consumer.type}-${consumer.id}-${consumer.state}`}
                            className="flex flex-wrap items-center justify-between gap-2 rounded-md bg-amber-50/80 dark:bg-amber-500/10 border border-amber-200/80 dark:border-amber-500/30 px-2.5 py-1.5">
                            <span className="font-medium text-slate-800 dark:text-slate-100 break-all">
                              <span className="inline-block mr-1.5 px-1.5 py-0.5 rounded bg-amber-100 dark:bg-amber-500/20 text-amber-900 dark:text-amber-200 font-semibold">
                                {consumerTypeLabel(locale, consumer.type)}
                              </span>
                              #{consumer.id} · {consumer.code}{consumer.name && consumer.name !== consumer.code ? ` (${consumer.name})` : ''}
                            </span>
                            <code className="text-[11px] font-mono text-amber-800 dark:text-amber-300">{consumer.state}</code>
                          </li>
                        ))}
                      </ul>
                    </div>
                  )}
                  {conflict && editingAsset && <>
                    {conflict === 'error' && <p>{revisionText.error}</p>}
                    <button type="button" data-testid="ds-conflict-compare" className="ops-link min-h-[40px]"
                      disabled={conflict==='loading'} onClick={compareBinding}>
                      {conflict==='loading' ? t('common.loading') : revisionText.compare}
                    </button>
                    {typeof conflict==='object' && <>
                      <p>{revisionText.current} · v{editingAsset.version} · {dsName} · {selectedClusterId ? '#'+selectedClusterId : '—'} · {dsType==='KAFKA' ? topic+' · '+eventFormat : tableName}</p>
                      <p>{revisionText.latest} · v{conflict.version} · {conflict.datasourceName} · {conflict.clusterId ? '#'+conflict.clusterId : '—'} · {conflict.tableName} {conflict.eventFormat}</p>
                      <button type="button" data-testid="ds-conflict-replace" className="ops-link min-h-[40px]"
                        onClick={()=>{openEditModal(conflict);nameInput.current?.focus();}}>
                        {revisionText.replace}
                      </button>
                    </>}
                  </>}
                </div>}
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
                      disabled={saving || !!conflict}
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
          deleteReason ? (
            <div role="alert" className="space-y-2">
              <p>{deleteReason}</p>
              {deleteConsumers.length > 0 && (
                <div className="space-y-1.5 pt-1" data-testid="ds-impacted-consumers">
                  <div className="text-xs font-semibold text-rose-800 dark:text-rose-200">{revisionText.whereUsedTitle}</div>
                  <ul className="space-y-1 text-xs">
                    {deleteConsumers.map((consumer) => (
                      <li key={`${consumer.type}-${consumer.id}-${consumer.state}`}
                        className="flex flex-wrap items-center justify-between gap-2 rounded-md bg-rose-50/80 dark:bg-rose-500/10 border border-rose-200/80 dark:border-rose-500/30 px-2.5 py-1.5">
                        <span className="font-medium text-slate-800 dark:text-slate-100 break-all">
                          <span className="inline-block mr-1.5 px-1.5 py-0.5 rounded bg-rose-100 dark:bg-rose-500/20 text-rose-800 dark:text-rose-200 font-semibold">
                            {consumerTypeLabel(locale, consumer.type)}
                          </span>
                          #{consumer.id} · {consumer.code}{consumer.name && consumer.name !== consumer.code ? ` (${consumer.name})` : ''}
                        </span>
                        <code className="text-[11px] font-mono text-rose-700 dark:text-rose-300">{consumer.state}</code>
                      </li>
                    ))}
                  </ul>
                </div>
              )}
            </div>
          ) : deleteTarget
            ? t('ds.deleteConfirmDesc', { name: deleteTarget.datasourceName, code: deleteTarget.datasourceCode })
            : ''
        }
        confirmLabel={deleting ? t('common.deleting') : t('ds.deleteConfirmBtn')}
        cancelLabel={t('common.cancel')}
        destructive
        confirmDisabled={!!deleteReason}
        busy={deleting}
        onCancel={() => { setDeleteTarget(null); setDeleteReason(''); setDeleteConsumers([]); }}
        onConfirm={handleConfirmDelete}
      />
    </div>
  );
};
