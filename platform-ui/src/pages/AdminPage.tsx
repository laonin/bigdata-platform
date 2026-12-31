import { flinkForm, missingApplicationFields } from '../utils/jobContracts';
import React, { useCallback, useEffect, useState } from 'react';
import { createPortal } from 'react-dom';
import {
  ArrowLeft,
  ChevronDown,
  ChevronRight,
  Edit3,
  FileSearch,
  Fingerprint,
  Globe2,
  KeyRound,
  Lock,
  PlugZap,
  Plus,
  RefreshCw,
  Search,
  Server,
  Shield,
  ShieldAlert,
  ShieldCheck,
  Trash2,
  Users,
  X,
} from 'lucide-react';
import { ApiError, bdpApi, getActiveEnvironmentSignal, isAbortError, request } from '../api/client';
import type {
  AuditLogItem,
  AuthUser,
  ClusterItem,
  ClusterRequest,
  ComputeJob,
  ComponentPluginDescriptor,
  EnvironmentItem,
  EnvironmentRequest,
  UserItem,
  UserRole,
} from '../types/api';
import { DynamicSchemaForm, SECRET_MASK, buildSchemaDefaults } from '../components/DynamicSchemaForm';
import { ConfirmDialog } from '../components/ConfirmDialog';
import { useModalBehavior } from '../hooks/useModalBehavior';
import { useI18n } from '../i18n/I18nContext';
import type { NavModule } from '../App';

import { usePermission } from '../security/PermissionGate';
import { AccessPanel } from './access/AccessPanel';
import { offlineAuditLabel } from './offlineAuditLabel';

type AdminTab = 'rbac' | 'environments' | 'clusters' | 'users' | 'audit';

const EXPERIMENTAL_MODES = new Set(['YARN_APPLICATION', 'KUBERNETES_APPLICATION']);
const auditResourceTypes = ['AI_SESSION', 'API', 'AUDIT_LOG', 'AUTH', 'CLUSTER', 'COMPONENT', 'COMPUTE_JOB',
  'DATASOURCE', 'ENVIRONMENT', 'EXPLORER', 'FEATURE', 'FLINK_ATTEMPT', 'KNOWLEDGE', 'OFFLINE_TASK', 'OFFLINE_BATCH', 'USER'];

import {mayOpen,type Grants} from '../security/policy';
import { clusterLinks, matchesEdit, sameRevision, versioned, type ClusterLinks } from './clusterEdit';
import {editCopy,type EditIssue} from './clusterEditCopy';
import {ClusterRegistry,type UsageData} from './ClusterRegistry';

// Reads are isolated from the registry's cached rows. A failed check must never
// turn a previously visible reference into a confirmed zero.
async function readClusterReview(cluster: ClusterItem, actor: number | undefined, grants: Grants) {
  const signal = AbortSignal.timeout(12000);
  const me = await bdpApi.getMe(signal);
  const current = new Set(me.permissions);
  if (!actor || actor !== me.id || current.size !== grants.size || [...grants].some(key=>!current.has(key))) {
    window.dispatchEvent(new Event('bdp-policy-changed'));
    throw new Error('scope');
  }
  const sources = mayOpen(grants,'datasources'), jobs = mayOpen(grants,'jobs');
  const [row,assets,runs] = await Promise.all([
    request<ClusterItem>(`/api/v1/clusters/${cluster.id}`,{signal,cache:'no-store'}),
    sources ? bdpApi.listDatasources(undefined,signal) : undefined,
    jobs ? request<ComputeJob[]>('/api/v1/jobs',{signal,cache:'no-store'}) : undefined,
  ]);
  if (!row || (sources && !Array.isArray(assets)) || (jobs && !Array.isArray(runs))) throw new Error('incomplete');
  const links = clusterLinks(cluster,assets,runs);
  if ((sources && !links.assets) || (jobs && !links.direct) ||
      (sources && jobs && (!links.inputs || !links.outputs))) throw new Error('incomplete');
  return {row,links};
}

function ClusterImpact({links}: {links: ClusterLinks}) {
  const {t} = useI18n();
  const summary = (ids?: number[]) => {
    if (!ids) return t('common.unknown');
    if (!ids.length) return '0';
    return ids.length + ' (' + ids.slice(0, 3).map(id => '#' + id).join(', ') + (ids.length > 3 ? '…)' : ')');
  };
  return <span className="block space-y-1 break-words" data-testid="cluster-impact">
    <strong>{t('ux.regImpact', {assets: summary(links.assets), jobs: summary(links.direct)})}</strong>
    <span className="block">{t('ux.regRoutes', {inputs: summary(links.inputs), outputs: summary(links.outputs)})}</span>
    <span className="block">{t('ux.regLimits')}</span>
  </span>;
}

interface AdminPageProps extends UsageData {
  registryType?:string;
  onRefreshUsage?:()=>Promise<unknown>;
  currentUser: AuthUser | null;
  environments: EnvironmentItem[];
  activeEnvCode: string;
  clusters: ClusterItem[];
  onSwitchEnvironment: (envCode: string) => void;
  onRefreshEnvironments: () => Promise<void>;
  onEnvironmentChanged: (id?: number) => void;
  environmentRefreshPending: boolean;
  onRefreshClusters: () => Promise<void>;
  onRefreshOps: () => Promise<void>;
  onNavigate: (nav: NavModule) => void;
  onNotify: (type: 'success' | 'error' | 'info', title: string, detail?: string) => void;
}

export const AdminPage: React.FC<AdminPageProps> = ({
  registryType,assetUsage,jobUsage,assetError,jobError,clusterState,onRefreshUsage,
  currentUser,
  environments,
  activeEnvCode,
  clusters,
  onSwitchEnvironment,
  onRefreshEnvironments,
  onEnvironmentChanged,
  environmentRefreshPending,
  onRefreshClusters,
  onRefreshOps,
  onNavigate,
  onNotify,
}) => {
  const { t, locale, formatDateTime, formatNumber } = useI18n();
  const editText = editCopy(locale);
  const { has, act, grants } = usePermission();
  const tabs: Record<AdminTab, string> = {
    clusters: 'cluster', environments: 'environment', users: 'user', rbac: 'rbac', audit: 'audit',
  };
  const visible = (id: AdminTab) => has('tab:admin:' + tabs[id]) && has('admin:' + tabs[id] + ':view');
  const isAdmin = has('menu:admin') && (Object.keys(tabs) as AdminTab[]).some(visible);
  const [tab, setTab] = useState<AdminTab | undefined>(() =>
    !activeEnvCode && visible('environments') ? 'environments' : (Object.keys(tabs) as AdminTab[]).find(visible));

  // ==================== 1. Environments Tab State ====================
  const [envModalOpen, setEnvModalOpen] = useState(false);
  const [editingEnv, setEditingEnv] = useState<EnvironmentItem | null>(null);
  const [envCodeInput, setEnvCodeInput] = useState('');
  const [envNameInput, setEnvNameInput] = useState('');
  const [envDescInput, setEnvDescInput] = useState('');
  const [envDefaultInput, setEnvDefaultInput] = useState(false);
  const [envStatusInput, setEnvStatusInput] = useState('ACTIVE');
  const envForm = React.useRef(0);
  const [savingForm, setSavingForm] = useState<number | null>(null);
  const [envNotice, setEnvNotice] = useState<{code: string; saved: boolean; conflict?: boolean}>();
  const submitting = savingForm === envForm.current;
  const [deleteEnvTarget, setDeleteEnvTarget] = useState<EnvironmentItem | null>(null);
  const [envDeleting, setEnvDeleting] = useState(false);
  const envModalRef = useModalBehavior(envModalOpen, () => setEnvModalOpen(false));

  // ==================== 2. Clusters & Plugins Tab State ====================
  const [plugins, setPlugins] = useState<ComponentPluginDescriptor[]>([]);
  const [pluginsLoading, setPluginsLoading] = useState(false);
  const [clusterModalOpen, setClusterModalOpen] = useState(false);
  const [editingCluster, setEditingCluster] = useState<ClusterItem | null>(null);
  const [clusterType, setClusterType] = useState('KAFKA');
  const [clusterCode, setClusterCode] = useState('');
  const [clusterName, setClusterName] = useState('');
  const [clusterVersion, setClusterVersion] = useState('');
  const [deploymentMode, setDeploymentMode] = useState('');
  const [defaultCluster, setDefaultCluster] = useState(false);
  const [verifyNow, setVerifyNow] = useState(false);
  const [connValues, setConnValues] = useState<Record<string, unknown>>({});
  const [secretValues, setSecretValues] = useState<Record<string, unknown>>({});
  const [secretExpanded, setSecretExpanded] = useState(false);
  const [clusterTesting, setClusterTesting] = useState(false);
  const [modalProbeResult, setModalProbeResult] = useState<'ok' | 'failed' | 'invalid' | 'collision' | null>(null);
  const probeRevision = React.useRef(0);
  const [clusterSaving, setClusterSaving] = useState(false);
  const [verifyingClusterId, setVerifyingClusterId] = useState<number | null>(null);
  const [deleteClusterTarget, setDeleteClusterTarget] = useState<ClusterItem | null>(null);
  const [clusterDeleting, setClusterDeleting] = useState(false);
  const codeField = React.useRef<HTMLInputElement>(null);
  const nameField = React.useRef<HTMLInputElement>(null);
  const backToExplorer = React.useRef<HTMLButtonElement>(null);
  useEffect(() => {
    if (!registryType) return;
    const frame = requestAnimationFrame(() => backToExplorer.current?.focus());
    return () => cancelAnimationFrame(frame);
  }, [registryType]);
  const canManageCluster = visible('clusters') && has('menu:admin') && act('admin:cluster:manage');
  const canTestCluster = act('admin:cluster:test');
  const [review, setReview] = useState<'save' | 'discard' | null>(null);
  const [saveIssue, setSaveIssue] = useState<'regRejected' | 'regUncertain' | EditIssue | null>(null);
  const [checkingReview,setCheckingReview] = useState(false);
  const [checkedLinks,setCheckedLinks] = useState<ClusterLinks>();
  const [dirty, setDirty] = useState(false);
  const [connectionEdited, setConnectionEdited] = useState(false);
  const revision = React.useRef(0);
  const connection = React.useMemo(() => ({clusterType, deploymentMode, connValues, secretValues}),
    [clusterType, deploymentMode, connValues, secretValues]);
  const initialConnection = React.useRef<typeof connection | null>(null);
  // Object identity also catches schema buttons (e.g. restoring a masked field) and A → B → A.
  React.useLayoutEffect(() => {
    const wasOpen = !!initialConnection.current;
    if (!clusterModalOpen || !canManageCluster) {
      initialConnection.current = null;
      setCheckedLinks(undefined);
      if (wasOpen) {
        setEditingCluster(null);
        setSecretValues({});
        setConnValues({});
      }
      setClusterModalOpen(false);
      setClusterSaving(false);
      setDirty(false);
      setConnectionEdited(false);
      setReview(null);
    } else if (!wasOpen) {
      initialConnection.current = connection;
    } else {
      setDirty(true);
      if (initialConnection.current !== connection) setConnectionEdited(true);
    }
    setModalProbeResult(null);
    setClusterTesting(false);
    setSaveIssue(null);
    setCheckingReview(false);
    return () => { revision.current++; };
  }, [clusterModalOpen, canManageCluster, connection, clusterCode, clusterName, clusterVersion, defaultCluster, verifyNow]);

  React.useLayoutEffect(() => {
    if (!canTestCluster) {
      probeRevision.current++;
      setModalProbeResult(null);
      setClusterTesting(false);
    }
  }, [canTestCluster]);

  const dismissClusterEditor = () => {
    setClusterModalOpen(false);
    // Review can discover that the registry behind the editor is already stale.
    if (editingCluster && checkedLinks) void Promise.allSettled([onRefreshClusters(), onRefreshUsage?.()]);
  };

  const closeCluster = () => {
    if (clusterSaving || review) return;
    if (checkingReview) {
      revision.current++;
      setCheckingReview(false);
    }
    if (dirty) setReview('discard');
    else dismissClusterEditor();
  };
  const clusterModalRef = useModalBehavior(clusterModalOpen, closeCluster,
    { initialFocusRef: editingCluster ? nameField : codeField });

  useEffect(() => {
    if (!clusterModalOpen || (!dirty && !clusterSaving)) return;
    const unload = (event: BeforeUnloadEvent) => { event.preventDefault(); event.returnValue = true; };
    const leave = (event: Event) => {
      if (clusterSaving || !window.confirm(t('ux.regDiscard'))) event.preventDefault();
    };
    // Back between SPA pages does not dispatch beforeunload. Restore this entry if the user stays.
    const {href} = window.location;
    const entry = window.history.state;
    const back = (event: Event) => {
      if (window.location.href === href) return;
      if (!clusterSaving && window.confirm(t('ux.regDiscard'))) return;
      event.preventDefault();
      window.history.pushState(entry, '', href);
    };
    window.addEventListener('bdp-cluster-history', back);
    window.addEventListener('bdp-cluster-navigation', leave);
    window.addEventListener('beforeunload', unload);
    window.addEventListener('bdp-before-leave', leave);
    return () => {
      window.removeEventListener('bdp-cluster-history', back);
      window.removeEventListener('bdp-cluster-navigation', leave);
      window.removeEventListener('beforeunload', unload);
      window.removeEventListener('bdp-before-leave', leave);
    };
  }, [clusterModalOpen, dirty, clusterSaving, t]);

  // ==================== 3. Users Tab State ====================
  const [users, setUsers] = useState<UserItem[]>([]);
  const [usersLoading, setUsersLoading] = useState(false);
  const [userModalOpen, setUserModalOpen] = useState(false);
  const [editingUser, setEditingUser] = useState<UserItem | null>(null);
  const [userUsername, setUserUsername] = useState('');
  const [userDisplayName, setUserDisplayName] = useState('');
  const [userPassword, setUserPassword] = useState('');
  const [userRole, setUserRole] = useState<UserRole>('OPERATOR');
  const [userStatus, setUserStatus] = useState('ACTIVE');
  const [userSaving, setUserSaving] = useState(false);
  const userModalRef = useModalBehavior(userModalOpen, () => setUserModalOpen(false));

  // ==================== 4. Audit Logs Tab State ====================
  const [auditLogs, setAuditLogs] = useState<AuditLogItem[]>([]);
  const [auditLoading, setAuditLoading] = useState(false);
  const [auditFailed, setAuditFailed] = useState(false);
  const [auditResourceFilter, setAuditResourceFilter] = useState('ALL');
  const [auditOutcomeFilter, setAuditOutcomeFilter] = useState('ALL');
  const [auditSearch, setAuditSearch] = useState('');
  const [auditActor, setAuditActor] = useState('');
  const [auditLimit, setAuditLimit] = useState(200);
  const [auditTotal, setAuditTotal] = useState<number | null>(null);
  const [auditRefresh, setAuditRefresh] = useState(0);
  const [expandedAuditId, setExpandedAuditId] = useState<number | null>(null);

  const loadPlugins = useCallback(async () => {
    setPluginsLoading(true);
    try {
      const list = await bdpApi.listClusterPlugins();
      setPlugins(list);
    } catch (err) {
      if (!isAbortError(err)) {
        onNotify('error', t('common.loadFailed'), err instanceof Error ? err.message : String(err));
      }
    } finally {
      setPluginsLoading(false);
    }
  }, [onNotify, t]);

  const loadUsers = useCallback(async () => {
    if (!isAdmin) return;
    setUsersLoading(true);
    try {
      setUsers(await bdpApi.listUsers());
    } catch (err) {
      if (!isAbortError(err)) {
        onNotify('error', t('common.loadFailed'), err instanceof Error ? err.message : String(err));
      }
    } finally {
      setUsersLoading(false);
    }
  }, [isAdmin, onNotify, t]);

  useEffect(() => {
    if (!isAdmin || tab !== 'audit') return;
    const controller = new AbortController();
    const { signal } = controller;
    setAuditLoading(true);
    setAuditFailed(false);
    setAuditLogs([]);
    setAuditTotal(null);
    setExpandedAuditId(null);
    const timer = window.setTimeout(async () => {
      try {
        const logs = await bdpApi.listAuditLogs({
          resourceType: auditResourceFilter,
          outcome: auditOutcomeFilter,
          actorUsername: auditActor,
          keyword: auditSearch,
          limit: auditLimit,
        }, { signal, onTotal: setAuditTotal });
        if (!signal.aborted) setAuditLogs(logs);
      } catch (err) {
        if (!signal.aborted && !isAbortError(err)) {
          setAuditFailed(true);
          onNotify('error', t('common.loadFailed'), err instanceof Error ? err.message : String(err));
        }
      } finally {
        if (!signal.aborted) setAuditLoading(false);
      }
    }, 300);
    return () => {
      window.clearTimeout(timer);
      controller.abort();
    };
  }, [isAdmin, tab, activeEnvCode, auditResourceFilter, auditOutcomeFilter, auditActor, auditSearch,
    auditLimit, auditRefresh, onNotify, t]);

  useEffect(() => {
    if (!isAdmin || tab !== 'clusters') return;
    loadPlugins();
  }, [isAdmin, loadPlugins, tab]);

  useEffect(() => {
    if (!isAdmin) return;
    if (tab === 'users') {
      loadUsers();
    }
  }, [isAdmin, tab, loadUsers]);

  // If non-ADMIN navigates directly to /admin, render 403 Forbidden card
  if (!isAdmin) {
    return (
      <div
        data-testid="admin-forbidden-card"
        className="max-w-xl mx-auto my-10 surface-card rounded-3xl overflow-hidden shadow-xl"
      >
        <div className="h-1.5 bg-gradient-to-r from-rose-500 via-amber-500 to-orange-400" />
        <div className="p-6 sm:p-8 text-center space-y-4">
          <span className="w-14 h-14 rounded-2xl bg-rose-100 text-rose-600 dark:bg-rose-500/15 dark:text-rose-300 border border-rose-200 dark:border-rose-500/30 flex items-center justify-center mx-auto">
            <ShieldAlert className="w-7 h-7" />
          </span>
          <h1 className="text-xl font-bold text-slate-900 dark:text-white">{t('rbac.adminOnlyTitle')}</h1>
          <p className="text-sm text-slate-600 dark:text-slate-300 leading-relaxed">{t('rbac.adminOnlyDesc')}</p>
          <button
            type="button"
            onClick={() => onNavigate('ops')}
            data-testid="admin-forbidden-back-btn"
            className="min-h-[44px] px-5 rounded-xl bg-gradient-to-r from-sky-500 to-indigo-500 hover:from-sky-400 hover:to-indigo-400 text-white text-sm font-semibold inline-flex items-center gap-2 shadow-md shadow-sky-500/20 transition"
          >
            <ArrowLeft className="w-4 h-4" />
            <span>{t('rbac.backToOps')}</span>
          </button>
        </div>
      </div>
    );
  }


  const selectedDescriptor = plugins.find((p) => p.typeCode === clusterType) || null;

  // ==================== Environment Handlers ====================
  const openCreateEnvModal = () => {
    envForm.current++;
    setEnvNotice(undefined);
    setEditingEnv(null);
    setEnvCodeInput('');
    setEnvNameInput('');
    setEnvDescInput('');
    setEnvDefaultInput(false);
    setEnvStatusInput('ACTIVE');
    setEnvModalOpen(true);
  };

  const openEditEnvModal = (env: EnvironmentItem) => {
    envForm.current++;
    setEnvNotice(undefined);
    setEditingEnv(env);
    setEnvCodeInput(env.envCode);
    setEnvNameInput(env.envName);
    setEnvDescInput(env.description || '');
    setEnvDefaultInput(env.defaultEnv);
    setEnvStatusInput(env.status || 'ACTIVE');
    setEnvModalOpen(true);
  };

  const handleSaveEnv = async (e: React.FormEvent) => {
    e.preventDefault();
    if (savingForm !== null || envNotice?.conflict) return;
    const form = envForm.current;
    const scope = getActiveEnvironmentSignal();
    const code = envCodeInput.trim();
    setEnvNotice(undefined);
    setSavingForm(form);
    try {
      const payload: EnvironmentRequest = {
        envCode: code,
        envName: envNameInput.trim(),
        description: envDescInput.trim() || undefined,
        defaultEnv: envDefaultInput,
        status: envStatusInput,
        optVersion: editingEnv?.optVersion,
      };
      if (editingEnv) {
        await bdpApi.updateEnvironment(editingEnv.id, payload);
      } else {
        await bdpApi.createEnvironment(payload);
      }
      onEnvironmentChanged(editingEnv?.id);
      if (scope?.aborted) return;
      if (form === envForm.current) setEnvModalOpen(false);
      else setEnvNotice({code, saved: true});
      onNotify('success', t('common.save'), `${payload.envName} (${payload.envCode})`);
    } catch (err) {
      if (scope?.aborted) return;
      if (err instanceof ApiError && err.code === 'OPTIMISTIC_LOCK_CONFLICT') {
        if (form === envForm.current) setEnvNotice({code, saved: false, conflict: true});
        onNotify('error', t('env.conflict', {code}));
        onEnvironmentChanged();
        return;
      }
      setEnvNotice({code, saved: false});
      onNotify('error', t('env.saveUnconfirmed', {code}), err instanceof Error ? err.message : String(err));
    } finally {
      setSavingForm(null);
    }
  };

  const handleConfirmDeleteEnv = async () => {
    if (!deleteEnvTarget) return;
    const scope = getActiveEnvironmentSignal();
    setEnvDeleting(true);
    try {
      await bdpApi.deleteEnvironment(deleteEnvTarget.id);
      onEnvironmentChanged(deleteEnvTarget.id);
      if (scope?.aborted) return;
      setDeleteEnvTarget(null);
      onNotify('info', t('common.delete'), deleteEnvTarget.envCode);
    } catch (err) {
      if (scope?.aborted) return;
      if (err instanceof ApiError && err.code === 'ENVIRONMENT_IN_USE') {
        setDeleteEnvTarget(null);
        onNotify('error', t('env.inUse', {code: deleteEnvTarget.envCode}));
      } else onNotify('error', t('common.loadFailed'), err instanceof Error ? err.message : String(err));
    } finally {
      setEnvDeleting(false);
    }
  };

  // ==================== Cluster Handlers ====================
  const applyPluginTypeDefaults = (typeCode: string) => {
    if (clusterType === typeCode) return;
    const oldName = plugins.find(p => p.typeCode === clusterType)?.displayName || clusterType;
    const env = activeEnvCode || 'default';
    if (clusterCode === clusterType.toLowerCase() + '-' + env + '-1') setClusterCode(typeCode.toLowerCase() + '-' + env + '-1');
    if (clusterName === oldName + ' (' + env + ')') setClusterName((plugins.find(p => p.typeCode === typeCode)?.displayName || typeCode) + ' (' + env + ')');
    setClusterType(typeCode);
    const desc = plugins.find((p) => p.typeCode === typeCode);
    setClusterVersion(desc?.defaultVersion || '');
    const defaultMode = desc?.supportedDeploymentModes?.[0] || '';
    setDeploymentMode(defaultMode);
    const defaults = buildSchemaDefaults(desc?.connectionSchema);
    if (defaultMode && desc?.connectionSchema?.properties?.deploymentMode) {
      defaults.deploymentMode = defaultMode;
    }
    setConnValues(defaults);
    setSecretValues({});
    setModalProbeResult(null);
  };

  const openCreateClusterModal = (presetType?: string) => {
    const initialType = presetType || plugins[0]?.typeCode || 'KAFKA';
    const desc = plugins.find((p) => p.typeCode === initialType);
    setEditingCluster(null);
    setClusterType(initialType);
    setClusterCode(`${initialType.toLowerCase()}-${activeEnvCode || 'default'}-1`);
    setClusterName(`${desc?.displayName || initialType} (${activeEnvCode || 'default'})`);
    setClusterVersion(desc?.defaultVersion || '');
    const defaultMode = desc?.supportedDeploymentModes?.[0] || '';
    setDeploymentMode(defaultMode);
    setDefaultCluster(!clusters.some((c) => c.clusterType === initialType));
    setVerifyNow(false);
    const defaults = buildSchemaDefaults(desc?.connectionSchema);
    if (defaultMode && desc?.connectionSchema?.properties?.deploymentMode) {
      defaults.deploymentMode = defaultMode;
    }
    setConnValues(defaults);
    setSecretValues({});
    setSecretExpanded(false);
    setModalProbeResult(null);
    setClusterModalOpen(true);
  };

  const openEditClusterModal = (cluster: ClusterItem) => {
    setEditingCluster(cluster);
    setClusterType(cluster.clusterType);
    setClusterCode(cluster.clusterCode);
    setClusterName(cluster.clusterName);
    setClusterVersion(cluster.version || '');
    const mode = cluster.deploymentMode ||
        (typeof cluster.connectionConfig?.deploymentMode === 'string'
          ? cluster.connectionConfig.deploymentMode
          : '');
    setDeploymentMode(mode);
    setDefaultCluster(cluster.defaultCluster);
    setVerifyNow(false);
    setConnValues({ ...(cluster.connectionConfig || {}),
      ...(cluster.clusterType === 'FLINK' && mode ? { deploymentMode: mode } : {}) });
    const prefilledSecrets: Record<string, unknown> = { ...(cluster.secretConfig || {}) };
    for (const sk of cluster.secretKeys || []) {
      prefilledSecrets[sk] = SECRET_MASK;
    }
    setSecretValues(prefilledSecrets);
    setSecretExpanded((cluster.secretKeys || []).length > 0);
    setModalProbeResult(null);
    setClusterModalOpen(true);
  };

  const syncDeploymentModeChange = (nextMode: string) => {
    setDeploymentMode(nextMode);
    if (selectedDescriptor?.connectionSchema?.properties?.deploymentMode) {
      setConnValues((prev) => ({ ...prev, deploymentMode: nextMode,
        ...(clusterType === 'FLINK' ? { providedConnectorsVerified: false } : {}) }));
    }
  };

  const validateApplication = () => {
    const missing = clusterType === 'FLINK' ? missingApplicationFields(deploymentMode, connValues) : [];
    if (missing.length) onNotify('error', t('admin.requiredApplication'), missing.join(', '));
    return missing.length === 0;
  };

  const recheck = !!editingCluster && connectionEdited;
  const willVerify = recheck || verifyNow;
  const canSave = canManageCluster && !clusterSaving && !clusterTesting && !checkingReview && !!selectedDescriptor;
  const initialLinks = editingCluster && clusterLinks(editingCluster,
    !assetError && mayOpen(grants,'datasources') ? assetUsage : undefined,
    !jobError && mayOpen(grants,'jobs') ? jobUsage : undefined);
  const impact = initialLinks && <ClusterImpact links={checkedLinks ?? initialLinks}/>;
  const verifyLabel: 'regKeepDisabled' | 'regRecheck' | 'regActivate' = editingCluster?.status === 'DISABLED' ? 'regKeepDisabled'
    : editingCluster?.status === 'ACTIVE' ? 'regRecheck' : 'regActivate';

  // Check the opening revision both before review and after the user confirms.
  // The PUT always carries the original optVersion, never the version just read.
  const checkEdit = async (base: ClusterItem, expected?: ClusterLinks) => {
    const form = revision.current;
    try {
      if (!versioned(base) || base.environmentCode !== activeEnvCode) throw new Error('invalid base');
      const {row,links} = await readClusterReview(base,currentUser?.id,grants);
      if (form !== revision.current) return false;
      if (!versioned(row)) throw new Error('invalid revision');
      setCheckedLinks(links);
      if (!sameRevision(base,row)) {
        setSaveIssue('conflict');
        return false;
      }
      if (expected && expected.signature !== links.signature) {
        setSaveIssue('links');
        return false;
      }
      return true;
    } catch {
      if (form === revision.current) {
        setCheckedLinks(clusterLinks(base));
        setSaveIssue('unavailable');
      }
      return false;
    }
  };

  const requestReview = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!canSave || review || !validateApplication()) return;
    if (editingCluster) {
      const form = revision.current;
      setCheckingReview(true);
      setSaveIssue(null);
      const ready = await checkEdit(editingCluster);
      if (form !== revision.current) return;
      setCheckingReview(false);
      if (!ready) {
        setModalProbeResult(null);
        return;
      }
    }
    setReview('save');
  };

  const handleTestClusterInModal = async () => {
    if (!canSave || !canTestCluster || review || !validateApplication()) return;
    const request = ++probeRevision.current;
    const form = revision.current;
    const current = () => form === revision.current && request === probeRevision.current;
    setClusterTesting(true);
    setModalProbeResult(null);
    try {
      const res = await bdpApi.testClusterConnection({
        environmentCode: activeEnvCode,
        clusterCode: clusterCode.trim(),
        clusterType,
        connectionConfig: connValues,
        secretConfig: secretValues,
      });
      if (current()) {
        const matched = res?.clusterType === clusterType && (!res.clusterCode || res.clusterCode === clusterCode.trim());
        setModalProbeResult(!matched ? 'invalid' : res.fencedCollision === true ? 'collision'
          : res.reachable === false ? 'failed'
          : res.reachable === true && res.fencedCollision === false ? 'ok' : 'invalid');
      }
    } catch {
      if (current()) setModalProbeResult('invalid');
    } finally {
      if (current()) setClusterTesting(false);
    }
  };

  const handleSaveCluster = async () => {
    if (!canSave || review !== 'save') return;
    const form = revision.current;
    setClusterSaving(true);
    setSaveIssue(null);
    setModalProbeResult(null);
    try {
      if (editingCluster && (!checkedLinks || !await checkEdit(editingCluster,checkedLinks))) return;
      if (form !== revision.current) return;
      const effectiveMode =
        (typeof connValues.deploymentMode === 'string' && connValues.deploymentMode) ||
        deploymentMode ||
        undefined;
      const payload: ClusterRequest = {
        environmentCode: activeEnvCode,
        clusterCode: clusterCode.trim(),
        clusterName: clusterName.trim(),
        clusterType,
        version: clusterVersion.trim() || undefined,
        deploymentMode: effectiveMode,
        connectionConfig: connValues,
        secretConfig: Object.keys(secretValues).length > 0 ? secretValues : undefined,
        defaultCluster,
        // FENCED_COLLISION is a server-side state, never a requested status.
        status: editingCluster?.status === 'DISABLED' ? 'DISABLED' : undefined,
        verifyNow: willVerify,
        optVersion: editingCluster?.optVersion,
      };
      const saved = editingCluster
        ? await bdpApi.updateCluster(editingCluster.id, payload)
        : await bdpApi.createCluster(payload);
      if (form !== revision.current) return;
      if (!saved || saved.environmentCode !== activeEnvCode || saved.clusterCode !== payload.clusterCode ||
          saved.clusterType !== clusterType || (editingCluster && saved.id !== editingCluster.id)) {
        setSaveIssue('regUncertain');
        return;
      }
      if (editingCluster) {
        if (!matchesEdit(editingCluster, saved, payload, connectionEdited)) {
          setSaveIssue('unconfirmed');
          return;
        }
        // A 2xx response alone does not establish which revision is currently visible.
        let latest: Awaited<ReturnType<typeof readClusterReview>>;
        try {
          latest = await readClusterReview(editingCluster,currentUser?.id,grants);
        } catch {
          if (form === revision.current) {
            setCheckedLinks(clusterLinks(editingCluster));
            setSaveIssue('unconfirmed');
          }
          return;
        }
        if (form !== revision.current) return;
        setCheckedLinks(latest.links);
        if (!sameRevision(saved,latest.row) || latest.links.signature !== checkedLinks?.signature) {
          setSaveIssue('superseded');
          return;
        }
      }
      const active = saved.status === 'ACTIVE' && !!saved.physicalClusterId?.trim();
      const status = active ? 'badge.active' : saved.status === 'DISABLED' ? 'badge.disabled'
        : saved.status === 'PENDING_VERIFICATION' ? 'badge.pendingVerification'
        : saved.status === 'FENCED_COLLISION' ? 'badge.fencedCollision' : 'common.unknown';
      onNotify(active ? 'success' : 'info', t('ux.regSaved', {code:saved.clusterCode, status:t(status)}),
        saved.status === 'PENDING_VERIFICATION' ? t('ux.notVerified') : t('ux.regWriteUnknown'));
      setClusterModalOpen(false);
      void Promise.allSettled([onRefreshClusters(), onRefreshOps(), editingCluster && onRefreshUsage?.()]);
    } catch (err) {
      if (form === revision.current) {
        setSaveIssue(editingCluster && err instanceof ApiError && err.code === 'OPTIMISTIC_LOCK_CONFLICT' ? 'conflict'
          : err instanceof ApiError && [400,403,404,409,422].includes(err.status ?? 0)
          ? 'regRejected' : 'regUncertain');
      }
    } finally {
      if (form === revision.current) {
        setClusterSaving(false);
        setReview(null);
      }
    }
  };

  const handleVerifyPersistedCluster = async (cluster: ClusterItem) => {
    const scope = getActiveEnvironmentSignal();
    setVerifyingClusterId(cluster.id);
    try {
      const healthOnly = cluster.status === 'ACTIVE';
      const probe = await bdpApi.verifyClusterConnection(cluster.id, true, healthOnly);
      if (scope?.aborted) return;
      onNotify(
        probe.reachable && !probe.fencedCollision ? 'success' : 'error',
        `${cluster.clusterName}: ${probe.clusterStatus || probe.healthStatus}`,
        `${probe.message}${probe.physicalClusterId ? ` · ID: ${probe.physicalClusterId}` : ''} (${probe.latencyMs} ms)`,
      );
      await Promise.all([onRefreshClusters(), onRefreshOps()]);
    } catch (err) {
      if (scope?.aborted || isAbortError(err)) return;
      onNotify('error', `${t('ds.toastTestFail')} · ${activeEnvCode} / ${cluster.clusterCode}`, err instanceof Error ? err.message : String(err));
    } finally {
      setVerifyingClusterId(null);
    }
  };

  const handleConfirmDeleteCluster = async () => {
    if (!deleteClusterTarget) return;
    setClusterDeleting(true);
    try {
      await bdpApi.deleteCluster(deleteClusterTarget.id);
      setDeleteClusterTarget(null);
      await Promise.all([onRefreshClusters(), onRefreshOps()]);
      onNotify('info', t('common.delete'), deleteClusterTarget.clusterCode);
    } catch (err) {
      onNotify('error', t('common.loadFailed'), err instanceof Error ? err.message : String(err));
    } finally {
      setClusterDeleting(false);
    }
  };

  // ==================== User Handlers ====================
  const openCreateUserModal = () => {
    setEditingUser(null);
    setUserUsername('');
    setUserDisplayName('');
    setUserPassword('');
    setUserRole('OPERATOR');
    setUserStatus('ACTIVE');
    setUserModalOpen(true);
  };

  const openEditUserModal = (u: UserItem) => {
    setEditingUser(u);
    setUserUsername(u.username);
    setUserDisplayName(u.displayName);
    setUserPassword('');
    setUserRole(u.role);
    setUserStatus(u.status);
    setUserModalOpen(true);
  };

  const handleSaveUser = async (e: React.FormEvent) => {
    e.preventDefault();
    setUserSaving(true);
    try {
      if (editingUser) {
        await bdpApi.updateUser(editingUser.id, {
          displayName: userDisplayName.trim(),
          role: userRole,
          status: userStatus,
          password: userPassword ? userPassword : undefined,
        });
      } else {
        await bdpApi.createUser({
          username: userUsername.trim(),
          displayName: userDisplayName.trim(),
          password: userPassword,
          role: userRole,
          status: userStatus,
        });
      }
      setUserModalOpen(false);
      await loadUsers();
      onNotify('success', t('common.save'), editingUser ? editingUser.username : userUsername.trim());
    } catch (err) {
      onNotify('error', t('common.loadFailed'), err instanceof Error ? err.message : String(err));
    } finally {
      setUserSaving(false);
    }
  };

  const renderRoleBadge = (role: string) => {
    if (role === 'ADMIN') {
      return (
        <span className="px-2.5 py-0.5 rounded-full text-xs font-semibold bg-violet-50 text-violet-700 border border-violet-200 dark:bg-violet-500/15 dark:text-violet-300 dark:border-violet-500/35">
          ADMIN · {t('rbac.roleAdmin')}
        </span>
      );
    }
    if (role === 'OPERATOR') {
      return (
        <span className="px-2.5 py-0.5 rounded-full text-xs font-semibold bg-sky-50 text-sky-700 border border-sky-200 dark:bg-sky-500/15 dark:text-cyan-300 dark:border-sky-500/35">
          OPERATOR · {t('rbac.roleOperator')}
        </span>
      );
    }
    return (
      <span className="px-2.5 py-0.5 rounded-full text-xs font-semibold bg-slate-100 text-slate-700 border border-slate-200 dark:bg-slate-800 dark:text-slate-300 dark:border-slate-700">
        VIEWER · {t('rbac.roleViewer')}
      </span>
    );
  };

  const inputClass =
    'min-h-[42px] w-full px-3 rounded-xl bg-white dark:bg-slate-950/75 border border-slate-300/80 dark:border-slate-700 text-sm text-slate-900 dark:text-slate-100 placeholder-slate-400 focus:outline-none focus:ring-2 focus:ring-sky-500/35 focus:border-sky-500';

  const adminTabs: Array<{ id: AdminTab; label: string; icon: React.FC<{ className?: string }>; count?: number | '—' }> = [
    { id: 'environments', label: t('admin.tabEnvironments'), icon: Globe2, count: environments.length },
    { id: 'clusters', label: t('admin.tabClusters'), icon: Server, count: clusterState === 'ready' ? clusters.length : '—' },
    { id: 'users', label: t('admin.tabUsers'), icon: Users, count: users.length || undefined },
    { id: 'rbac', label: t('perm.title'), icon: KeyRound },
    { id: 'audit', label: t('admin.tabAudit'), icon: FileSearch },
  ];

  return (
    <div className="space-y-5" data-testid="admin-page">
      <div className="module-heading">
        <div className="module-tabs">
          {adminTabs.filter(item => visible(item.id)).map((item) => {
            const Icon = item.icon;
            const active = tab === item.id;
            return (
              <button
                key={item.id}
                type="button"
                onClick={() => setTab(item.id)}
                data-testid={`admin-tab-${item.id}`} aria-pressed={active}
                className={`min-h-[38px] inline-flex items-center gap-1.5 px-3 rounded-xl text-xs sm:text-sm font-medium whitespace-nowrap transition shrink-0 ${
                  active
                    ? 'bg-gradient-to-r from-sky-500 to-indigo-500 text-white shadow-sm'
                    : 'text-slate-600 hover:text-slate-900 dark:text-slate-400 dark:hover:text-slate-100'
                }`}
              >

                <span>{item.label}</span>
                {item.count!==undefined && <small>{item.count}</small>}
              </button>
            );
          })}
        </div>
      </div>

      {/* ==================== TAB 1: ENVIRONMENTS ==================== */}
      {tab === 'rbac' && <AccessPanel environments={environments} />}
      {tab === 'environments' && (
        <div className="space-y-4" data-testid="admin-environments-panel">
          {environmentRefreshPending && <p role="status" data-testid="env-refresh-pending" className="text-sm">
            {t('env.refreshPending')}
          </p>}
          <div className="flex items-center justify-between gap-2 flex-wrap">
            <button
              type="button"
              onClick={onRefreshEnvironments}
              className="min-h-[38px] px-3 rounded-xl bg-white/90 dark:bg-slate-800 border border-slate-200 dark:border-slate-700 text-xs font-medium text-slate-700 dark:text-slate-200 inline-flex items-center gap-1.5"
            >
              <RefreshCw className="w-3.5 h-3.5" />
              <span>{t('common.refresh')}</span>
            </button>
            {act('admin:environment:manage') && (<button
              type="button"
              onClick={openCreateEnvModal}
              data-testid="admin-env-create-btn"
              className="min-h-[40px] px-4 rounded-xl bg-gradient-to-r from-sky-500 to-indigo-500 hover:from-sky-400 hover:to-indigo-400 text-white text-sm font-semibold inline-flex items-center gap-1.5 shadow-md shadow-sky-500/20 transition"
            >
              <Plus className="w-4 h-4" />
              <span>{t('admin.envCreateBtn')}</span>
            </button>)}
          </div>

          <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
            {environments.map((env) => {
              const isCurrent = env.envCode === activeEnvCode;
              return (
                <div
                  key={env.id}
                  data-testid={`admin-env-card-${env.envCode}`}
                  className="surface-card surface-interactive rounded-2xl overflow-hidden flex flex-col justify-between"
                >
                  <div
                    className={`h-1 bg-gradient-to-r ${
                      isCurrent ? 'from-sky-500 via-indigo-500 to-emerald-400' : 'from-slate-400 to-slate-500'
                    }`}
                  />
                  <div className="p-4 sm:p-5 space-y-3">
                    <div className="flex items-start justify-between gap-2">
                      <div className="min-w-0">
                        <div className="flex items-center gap-2 flex-wrap">
                          <span className="text-base font-bold text-slate-900 dark:text-white">{env.envName}</span>
                          <span className="px-2 py-0.5 rounded-md bg-slate-100 dark:bg-slate-800 text-xs font-mono text-sky-700 dark:text-cyan-300">
                            {env.envCode}
                          </span>
                        </div>
                        {env.description && (
                          <p className="text-xs text-slate-500 dark:text-slate-400 mt-1 break-words">
                            {env.description}
                          </p>
                        )}
                      </div>
                      <div className="flex items-center gap-1.5 flex-wrap shrink-0">
                        {env.defaultEnv && (
                          <span className="px-2 py-0.5 rounded-full text-[11px] font-semibold bg-indigo-50 text-indigo-700 border border-indigo-200 dark:bg-indigo-500/15 dark:text-indigo-300 dark:border-indigo-500/35">
                            {t('env.defaultBadge')}
                          </span>
                        )}
                        {isCurrent && (
                          <span className="px-2 py-0.5 rounded-full text-[11px] font-semibold bg-sky-50 text-sky-700 border border-sky-200 dark:bg-sky-500/15 dark:text-cyan-300 dark:border-sky-500/35">
                            {t('admin.envCurrentBadge')}
                          </span>
                        )}
                        <span
                          className={`px-2 py-0.5 rounded-full text-[11px] font-semibold border ${
                            env.status === 'ACTIVE'
                              ? 'bg-emerald-50 text-emerald-700 border-emerald-200 dark:bg-emerald-500/15 dark:text-emerald-300 dark:border-emerald-500/35'
                              : 'bg-slate-100 text-slate-600 border-slate-200 dark:bg-slate-800 dark:text-slate-400 dark:border-slate-700'
                          }`}
                        >
                          {env.status}
                        </span>
                      </div>
                    </div>

                    <div className="pt-3 border-t border-slate-200/80 dark:border-slate-800 flex flex-wrap items-center justify-between gap-2">
                      <div className="flex items-center gap-2">
                        {!isCurrent && env.status === 'ACTIVE' && (
                          <button
                            type="button"
                            onClick={() => onSwitchEnvironment(env.envCode)}
                            className="min-h-[36px] px-3 rounded-xl bg-emerald-50 hover:bg-emerald-100 text-emerald-700 border border-emerald-200 dark:bg-emerald-500/15 dark:text-emerald-300 dark:border-emerald-500/35 text-xs font-semibold transition"
                          >
                            {t('admin.envSwitchBtn')}
                          </button>
                        )}
                      </div>
                      <div className="flex items-center gap-2">
                        {act('admin:environment:manage') && (<button
                          type="button"
                          onClick={() => openEditEnvModal(env)}
                          className="min-h-[36px] px-3 rounded-xl bg-sky-50 hover:bg-sky-100 text-sky-700 border border-sky-200 dark:bg-sky-500/15 dark:text-cyan-300 dark:border-sky-500/35 text-xs font-semibold inline-flex items-center gap-1"
                        >
                          <Edit3 className="w-3.5 h-3.5" />
                          <span>{t('common.edit')}</span>
                        </button>)}
                        {!env.defaultEnv && act('admin:environment:manage') && (<button
                            type="button"
                            onClick={() => setDeleteEnvTarget(env)}
                            aria-label={t('common.delete')}
                            className="min-h-[36px] px-2.5 rounded-xl bg-slate-100 hover:bg-rose-50 text-slate-600 hover:text-rose-600 border border-slate-200 dark:bg-slate-800 dark:text-slate-300 dark:border-slate-700 text-xs inline-flex items-center"
                          >
                            <Trash2 className="w-3.5 h-3.5" />
                          </button>)}
                      </div>
                    </div>
                  </div>
                </div>
              );
            })}
          </div>
        </div>
      )}

      {/* ==================== TAB 2: CLUSTERS & DYNAMIC SCHEMA ==================== */}
      {tab === 'clusters' && (
        <div className="space-y-4" data-testid="admin-clusters-panel">
          {registryType && <button type="button" ref={backToExplorer} className="ops-link inline-flex items-center gap-2 min-h-[38px]"
            data-testid="back-to-explorer" onClick={() => window.history.back()}>
            <ArrowLeft size={16}/>{t('ux.backExplorer')} · {registryType}
          </button>}
          <ClusterRegistry initialType={registryType} clusters={clusters} env={activeEnvCode} plugins={plugins}
            assetUsage={assetUsage} jobUsage={jobUsage} clusterState={clusterState} assetError={assetError} jobError={jobError}
            loading={pluginsLoading} checking={verifyingClusterId}
            refresh={()=>Promise.all([onRefreshClusters(),loadPlugins(),onRefreshUsage?.()])}
            create={openCreateClusterModal} edit={openEditClusterModal} remove={setDeleteClusterTarget} probe={handleVerifyPersistedCluster}/>
        </div>
      )}

      {/* ==================== TAB 3: USERS & RBAC ==================== */}
      {tab === 'users' && (
        <div className="space-y-4" data-testid="admin-users-panel">
          <div className="flex items-center justify-between gap-2 flex-wrap">
            <button
              type="button"
              onClick={loadUsers}
              disabled={usersLoading}
              className="min-h-[38px] px-3 rounded-xl bg-white dark:bg-slate-800 border border-slate-200 dark:border-slate-700 text-xs font-medium text-slate-700 dark:text-slate-200 inline-flex items-center gap-1.5"
            >
              <RefreshCw className={`w-3.5 h-3.5 ${usersLoading ? 'animate-spin' : ''}`} />
              <span>{t('common.refresh')}</span>
            </button>

            {act('admin:user:manage') && act('admin:rbac:manage') && (<button
              type="button"
              onClick={openCreateUserModal}
              data-testid="admin-user-create-btn"
              className="min-h-[40px] px-4 rounded-xl bg-gradient-to-r from-sky-500 to-indigo-500 hover:from-sky-400 hover:to-indigo-400 text-white text-sm font-semibold inline-flex items-center gap-1.5 shadow-md shadow-sky-500/20 transition"
            >
              <Plus className="w-4 h-4" />
              <span>{t('admin.userCreateBtn')}</span>
            </button>)}
          </div>

          <div className="grid grid-cols-1 md:grid-cols-2 gap-3.5">
            {users.map((u) => (
              <div
                key={u.id}
                data-testid={`admin-user-card-${u.username}`}
                className="surface-card rounded-2xl p-4 flex items-start justify-between gap-3"
              >
                <div className="space-y-1.5 min-w-0">
                  <div className="flex items-center gap-2 flex-wrap">
                    <span className="text-base font-bold text-slate-900 dark:text-white">{u.displayName}</span>
                    <span className="text-xs font-mono text-slate-500 dark:text-slate-400">@{u.username}</span>
                  </div>
                  <div className="flex items-center gap-2 flex-wrap">
                    {renderRoleBadge(u.role)}
                    <span
                      className={`px-2 py-0.5 rounded-full text-xs font-semibold border ${
                        u.status === 'ACTIVE'
                          ? 'bg-emerald-50 text-emerald-700 border-emerald-200 dark:bg-emerald-500/15 dark:text-emerald-300 dark:border-emerald-500/35'
                          : 'bg-rose-50 text-rose-700 border-rose-200 dark:bg-rose-500/15 dark:text-rose-300 dark:border-rose-500/35'
                      }`}
                    >
                      {u.status}
                    </span>
                  </div>
                  <div className="text-xs font-mono text-slate-500 dark:text-slate-400">
                    {t('admin.userLastLogin')}: {u.lastLoginAt ? formatDateTime(u.lastLoginAt) : '—'}
                  </div>
                </div>

                {act('admin:user:manage') && (<button
                  type="button"
                  onClick={() => openEditUserModal(u)}
                  data-testid={`admin-user-edit-${u.username}`}
                  className="min-h-[38px] px-3 rounded-xl bg-sky-50 hover:bg-sky-100 text-sky-700 border border-sky-200 dark:bg-sky-500/15 dark:text-cyan-300 dark:border-sky-500/35 text-xs font-semibold inline-flex items-center gap-1 shrink-0"
                >
                  <Edit3 className="w-3.5 h-3.5" />
                  <span>{t('common.edit')}</span>
                </button>)}
              </div>
            ))}
          </div>
        </div>
      )}

      {/* ==================== TAB 4: AUDIT LOGS ==================== */}
      {tab === 'audit' && (
        <div className="space-y-4" data-testid="admin-audit-panel">
          <div className="surface-card rounded-2xl p-4 space-y-3">
            <div className="flex items-center justify-between gap-2 flex-wrap">
              <span className="inline-flex items-center gap-1.5 text-xs font-medium text-emerald-700 dark:text-emerald-300">
                <ShieldCheck className="w-4 h-4 shrink-0" />
                <span>{t('ux.auditHelp')}</span>
              </span>
              <button
                type="button"
                onClick={() => setAuditRefresh(value => value + 1)}
                disabled={auditLoading}
                className="min-h-[36px] px-3 rounded-xl bg-slate-100 dark:bg-slate-800 border border-slate-200 dark:border-slate-700 text-xs font-medium text-slate-700 dark:text-slate-200 inline-flex items-center gap-1.5"
              >
                <RefreshCw className={`w-3.5 h-3.5 ${auditLoading ? 'animate-spin' : ''}`} />
                <span>{t('common.refresh')}</span>
              </button>
            </div>

            <div className="grid grid-cols-1 sm:grid-cols-2 xl:grid-cols-6 gap-2.5">
              <div>
                <label htmlFor="audit-resource" className="block text-[11px] text-slate-500 dark:text-slate-400 mb-1">
                  {t('admin.auditFilterResource')}
                </label>
                <select
                  id="audit-resource"
                  value={auditResourceFilter}
                  onChange={(e) => setAuditResourceFilter(e.target.value)}
                  className={inputClass}
                >
                  <option value="ALL">ALL</option>
                  {auditResourceTypes.map((rt) => (
                    <option key={rt} value={rt}>
                      {offlineAuditLabel(locale,rt)}
                    </option>
                  ))}
                </select>
              </div>
              <div>
                <label htmlFor="audit-outcome" className="block text-[11px] text-slate-500 dark:text-slate-400 mb-1">
                  {t('admin.auditFilterOutcome')}
                </label>
                <select
                  id="audit-outcome"
                  value={auditOutcomeFilter}
                  onChange={(e) => setAuditOutcomeFilter(e.target.value)}
                  className={inputClass}
                >
                  <option value="ALL">ALL</option>
                  <option value="SUCCESS">SUCCESS</option>
                  <option value="DENIED">DENIED</option>
                  <option value="FAILED">FAILED</option>
                </select>
              </div>
              <label>
                <span className="block text-[11px] text-slate-500 dark:text-slate-400 mb-1">{t('admin.auditColActor')}</span>
                <input type="search" value={auditActor} onChange={e => setAuditActor(e.target.value)}
                  placeholder={t('admin.auditExactActor')} className={inputClass} />
              </label>
              <label>
                <span className="block text-[11px] text-slate-500 dark:text-slate-400 mb-1">{t('admin.auditLimit')}</span>
                <select value={auditLimit} onChange={e => setAuditLimit(Number(e.target.value))} className={inputClass}>
                  {[200, 500, 1000].map(limit => <option key={limit} value={limit}>{formatNumber(limit)}</option>)}
                </select>
              </label>
              <div className="sm:col-span-2">
                <label htmlFor="audit-keyword" className="block text-[11px] text-slate-500 dark:text-slate-400 mb-1">
                  {t('admin.auditKeyword')}
                </label>
                <div className="relative">
                  <Search className="w-4 h-4 text-slate-400 absolute left-3 top-1/2 -translate-y-1/2 pointer-events-none" />
                  <input
                    id="audit-keyword"
                    type="search"
                    value={auditSearch}
                    onChange={(e) => setAuditSearch(e.target.value)}
                    placeholder={t('admin.auditSearchPlaceholder')}
                    className={`${inputClass} pl-9`}
                  />
                </div>
              </div>
            </div>
            {!auditLoading && auditTotal !== null && (
              <p role="status" className="text-xs text-slate-500 dark:text-slate-400">
                {t('admin.auditMatches', { shown: formatNumber(auditLogs.length), total: formatNumber(auditTotal) })}
              </p>
            )}
          </div>

          {auditLogs.length === 0 ? (
            <div className="surface-card rounded-2xl p-8 text-center text-sm text-slate-500 dark:text-slate-400">
              {auditLoading ? t('common.loading') : auditFailed ? t('common.loadFailed') : t('admin.auditEmpty')}
            </div>
          ) : (
            <div className="surface-card rounded-2xl divide-y divide-slate-200/80 dark:divide-slate-800 overflow-hidden">
              {auditLogs.map((item) => {
                const open = expandedAuditId === item.id;
                const outcomeBadge =
                  item.outcome === 'SUCCESS'
                    ? 'bg-emerald-50 text-emerald-700 border-emerald-200 dark:bg-emerald-500/15 dark:text-emerald-300 dark:border-emerald-500/30'
                    : item.outcome === 'DENIED'
                      ? 'bg-amber-50 text-amber-800 border-amber-200 dark:bg-amber-500/15 dark:text-amber-300 dark:border-amber-500/35'
                      : 'bg-rose-50 text-rose-700 border-rose-200 dark:bg-rose-500/15 dark:text-rose-300 dark:border-rose-500/35';

                return (
                  <div key={item.id} className="p-3.5 sm:p-4 space-y-2">
                    <button
                      type="button"
                      onClick={() => setExpandedAuditId(open ? null : item.id)}
                      className="w-full text-left flex flex-col sm:flex-row sm:items-center justify-between gap-2"
                    >
                      <div className="flex items-center gap-2 flex-wrap min-w-0">
                        {open ? (
                          <ChevronDown className="w-4 h-4 text-slate-400 shrink-0" />
                        ) : (
                          <ChevronRight className="w-4 h-4 text-slate-400 shrink-0" />
                        )}
                        <span className={`px-2 py-0.5 rounded-full text-[11px] font-mono font-semibold border ${outcomeBadge}`}>
                          {item.outcome}
                        </span>
                        <span className="text-xs font-mono font-bold text-slate-900 dark:text-white">
                          {offlineAuditLabel(locale,item.resourceType,item.action)}
                        </span>
                        <span className="px-2 py-0.5 rounded bg-slate-100 dark:bg-slate-800 text-xs font-mono text-sky-700 dark:text-cyan-300">
                          {item.resourceType}
                          {item.resourceId ? `:${item.resourceId}` : ''}
                        </span>
                        {item.environmentCode && (
                          <span className="px-2 py-0.5 rounded bg-indigo-50 dark:bg-indigo-500/15 text-[11px] font-mono text-indigo-700 dark:text-indigo-300">
                            env:{item.environmentCode}
                          </span>
                        )}
                      </div>

                      <div className="flex items-center gap-2.5 text-xs font-mono text-slate-500 dark:text-slate-400 shrink-0">
                        <span>
                          {item.actorUsername}
                          {item.actorRole ? ` (${item.actorRole})` : ''}
                        </span>
                        <span>·</span>
                        <span>{formatDateTime(item.createdAt)}</span>
                      </div>
                    </button>

                    {open && (
                      <div className="rounded-xl bg-slate-50 dark:bg-slate-950/70 border border-slate-200/80 dark:border-slate-800 p-3 text-xs font-mono space-y-1.5 break-all">
                        <div>
                          <span className="text-slate-400">requestId: </span>
                          <span className="text-slate-800 dark:text-slate-200">{item.requestId}</span>
                          {item.clientIp && (
                            <>
                              <span className="text-slate-400 ml-3">clientIp: </span>
                              <span className="text-slate-800 dark:text-slate-200">{item.clientIp}</span>
                            </>
                          )}
                        </div>
                        {item.changedFieldsJson && (
                          <div>
                            <span className="text-slate-400">{t('admin.auditColChanged')}: </span>
                            <span className="text-sky-700 dark:text-cyan-300">{item.changedFieldsJson}</span>
                          </div>
                        )}
                        {item.detailMessage && (
                          <div>
                            <span className="text-slate-400">detail: </span>
                            <span className="text-slate-700 dark:text-slate-300">{item.detailMessage}</span>
                          </div>
                        )}
                      </div>
                    )}
                  </div>
                );
              })}
            </div>
          )}
        </div>
      )}

      {/* ==================== MODAL 1: CREATE / EDIT ENVIRONMENT ==================== */}
      {envModalOpen &&
        createPortal(
          <div
            className="fixed inset-0 !mt-0 z-50 bg-slate-900/50 dark:bg-black/75 backdrop-blur-sm flex items-end sm:items-center justify-center p-0 sm:p-4"
            role="dialog"
            aria-modal="true"
            onClick={() => setEnvModalOpen(false)}
          >
            <div
              ref={envModalRef}
              onClick={(e) => e.stopPropagation()}
              className="bg-white dark:bg-slate-900 border-t sm:border border-slate-200 dark:border-slate-700 w-full sm:max-w-lg rounded-t-3xl sm:rounded-2xl shadow-2xl overflow-hidden"
            >
              <div className="h-1 bg-gradient-to-r from-sky-500 to-indigo-500" />
              <form onSubmit={handleSaveEnv} className="p-5 sm:p-6 space-y-4 max-h-[95dvh] overflow-y-auto">
                <div className="flex items-center justify-between">
                  <h2 className="text-lg font-bold text-slate-900 dark:text-white">
                    {editingEnv ? t('admin.envEditTitle') : t('admin.envCreateTitle')}
                  </h2>
                  <button
                    type="button"
                    onClick={() => setEnvModalOpen(false)}
                    className="p-2 rounded-xl text-slate-400 hover:bg-slate-100 dark:hover:bg-slate-800"
                  >
                    <X className="w-4 h-4" />
                  </button>
                </div>

                <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
                  <div>
                    <label className="block text-xs font-medium text-slate-600 dark:text-slate-300 mb-1">
                      {t('admin.envCode')} *
                    </label>
                    <input
                      required
                      disabled={Boolean(editingEnv) || submitting}
                      value={envCodeInput}
                      onChange={(e) => setEnvCodeInput(e.target.value)}
                      placeholder="staging"
                      className={`${inputClass} font-mono disabled:opacity-60`}
                    />
                  </div>
                  <div>
                    <label className="block text-xs font-medium text-slate-600 dark:text-slate-300 mb-1">
                      {t('admin.envName')} *
                    </label>
                    <input
                      required
                      value={envNameInput}
                      disabled={submitting}
                      onChange={(e) => setEnvNameInput(e.target.value)}
                      placeholder="Staging Environment"
                      className={inputClass}
                    />
                  </div>
                </div>

                <div>
                  <label className="block text-xs font-medium text-slate-600 dark:text-slate-300 mb-1">
                    {t('admin.envDesc')}
                  </label>
                  <input
                    value={envDescInput}
                    disabled={submitting}
                    onChange={(e) => setEnvDescInput(e.target.value)}
                    className={inputClass}
                  />
                </div>

                <div className="grid grid-cols-1 sm:grid-cols-2 gap-3 items-center">
                  <div>
                    <label className="block text-xs font-medium text-slate-600 dark:text-slate-300 mb-1">
                      {t('env.status')}
                    </label>
                    <select
                      value={envStatusInput}
                      disabled={submitting}
                      onChange={(e) => setEnvStatusInput(e.target.value)}
                      className={inputClass}
                    >
                      <option value="ACTIVE">ACTIVE</option>
                      <option value="DISABLED">DISABLED</option>
                    </select>
                  </div>
                  <label className="inline-flex items-center gap-2 text-sm text-slate-700 dark:text-slate-200 cursor-pointer pt-4">
                    <input
                      type="checkbox"
                      checked={envDefaultInput}
                      disabled={submitting}
                      onChange={(e) => setEnvDefaultInput(e.target.checked)}
                      className="w-4 h-4 rounded accent-sky-500"
                    />
                    <span>{t('admin.envSetDefault')}</span>
                  </label>
                </div>

                {envNotice && <p role="status" data-testid="env-save-notice" className="text-sm break-words">
                  {t(envNotice.conflict ? 'env.conflict' : envNotice.saved ? 'env.saveConfirmed' : 'env.saveUnconfirmed', {code: envNotice.code})}
                </p>}
                {savingForm !== null && <p role="status" className="text-sm">
                  {t(submitting ? 'env.savingBackground' : 'env.otherSaving')}
                </p>}
                <div className="flex justify-end gap-2.5 pt-3 border-t border-slate-200 dark:border-slate-800">
                  <button
                    type="button"
                    onClick={() => setEnvModalOpen(false)}
                    className="min-h-[42px] px-4 rounded-xl bg-slate-100 dark:bg-slate-800 text-sm font-medium"
                  >
                    {t(submitting ? 'common.close' : 'common.cancel')}
                  </button>
                  <button
                    type="submit"
                    disabled={savingForm !== null || envNotice?.conflict}
                    className="min-h-[42px] px-5 rounded-xl bg-gradient-to-r from-sky-500 to-indigo-500 text-white text-sm font-semibold disabled:opacity-60"
                  >
                    {submitting ? t('common.saving') : t('common.save')}
                  </button>
                </div>
              </form>
            </div>
          </div>,
          document.body,
        )}

      {/* ==================== MODAL 2: CREATE / EDIT CLUSTER (DYNAMIC SCHEMA FORM) ==================== */}
      {clusterModalOpen && canManageCluster &&
        createPortal(
          <div
            className="fixed inset-0 !mt-0 z-50 bg-slate-900/50 dark:bg-black/75 backdrop-blur-sm flex items-end sm:items-center justify-center p-0 sm:p-4"
            role="dialog"
            aria-modal="true"
            data-testid="admin-cluster-modal" aria-labelledby="registry-form-title"
            onClick={closeCluster}
          >
            <div
              ref={clusterModalRef}
              onClick={(e) => e.stopPropagation()}
              className="bg-white dark:bg-slate-900 border-t sm:border border-slate-200 dark:border-slate-700 w-full sm:max-w-3xl h-[94dvh] sm:h-auto sm:max-h-[90vh] rounded-t-3xl sm:rounded-2xl flex flex-col shadow-2xl overflow-hidden"
            >
              <div className="cluster-heading">
                <div>
                  <h2 id="registry-form-title">
                    {editingCluster
                      ? t('admin.clusterEditTitle', {
                          code: editingCluster.clusterCode,
                          ver: editingCluster.configVersion,
                        })
                      : t('admin.clusterCreateTitle')}
                  </h2>
                  <p>
                    {t('env.label')} · {activeEnvCode} · {clusterType}
                  </p>
                </div>
                <button
                  type="button"
                  aria-label={t('common.close')} onClick={closeCluster}
                  className="min-w-[40px] min-h-[40px] rounded-xl text-slate-400 hover:bg-slate-100 dark:hover:bg-slate-800 flex items-center justify-center"
                >
                  <X className="w-5 h-5" />
                </button>
              </div>

              <form onSubmit={requestReview} className="cluster-form" {...(review || clusterSaving ? {inert: ''} : {})}>
                {/* Component Plugin Type Selector */}
                <div>
                  <label className="block text-[13px] font-semibold text-slate-700 dark:text-slate-200 mb-1.5">
                    {t('ux.componentType')}
                  </label>
                  <div className="flex flex-wrap gap-2" role="group" aria-label={t('ux.componentType')}>
                    {(plugins.length > 0
                      ? plugins
                      : [{ typeCode: clusterType, displayName: clusterType, experimental: false }]
                    ).map((p) => {
                      const active = clusterType === p.typeCode;
                      return (
                        <button
                          key={p.typeCode}
                          type="button"
                          disabled={Boolean(editingCluster)} aria-pressed={active}
                          onClick={() => applyPluginTypeDefaults(p.typeCode)}
                          data-testid={`cluster-type-btn-${p.typeCode}`}
                          className={`min-h-[38px] px-3 rounded-xl text-xs font-mono font-semibold border inline-flex items-center gap-1.5 transition disabled:opacity-60 ${
                            active
                              ? 'bg-sky-50 text-sky-700 border-sky-400 dark:bg-sky-500/20 dark:text-cyan-300 dark:border-cyan-400'
                              : 'bg-slate-50 text-slate-600 border-slate-200 dark:bg-slate-950/60 dark:text-slate-400 dark:border-slate-800'
                          }`}
                        >
                          <span>{p.typeCode}</span>
                          {p.experimental && (
                            <span className="px-1.5 py-0.2 rounded text-[10px] bg-amber-100 text-amber-800 dark:bg-amber-500/20 dark:text-amber-300">
                              {t('badge.experimental')}
                            </span>
                          )}
                        </button>
                      );
                    })}
                  </div>
                </div>

                {/* Core Cluster Identity */}
                <div className="cluster-identity">
                  <div>
                    <label htmlFor="registry-Code" className="block text-[13px] text-slate-600 dark:text-slate-300 mb-1">
                      {t('admin.clusterCode')} *
                    </label>
                    <input
                      required
                      disabled={Boolean(editingCluster)}
                      id="registry-Code" ref={codeField} value={clusterCode}
                      onChange={(e) => setClusterCode(e.target.value)}
                      data-testid="cluster-code-input"
                      className={`${inputClass} font-mono disabled:opacity-60`}
                    />
                  </div>
                  <div>
                    <label htmlFor="registry-Name" className="block text-[13px] text-slate-600 dark:text-slate-300 mb-1">
                      {t('admin.clusterName')} *
                    </label>
                    <input
                      required
                      id="registry-Name" ref={nameField} value={clusterName}
                      onChange={(e) => setClusterName(e.target.value)}
                      data-testid="cluster-name-input"
                      className={inputClass}
                    />
                  </div>
                  <div>
                    <label htmlFor="registry-Version" className="block text-[13px] text-slate-600 dark:text-slate-300 mb-1">
                      {t('admin.clusterVersion')}
                    </label>
                    <input
                      id="registry-Version" value={clusterVersion}
                      onChange={(e) => setClusterVersion(e.target.value)}
                      placeholder={selectedDescriptor?.defaultVersion || ''}
                      className={`${inputClass} font-mono`}
                    />
                  </div>
                  {selectedDescriptor && selectedDescriptor.supportedDeploymentModes.length > 0 && (
                    <div>
                      <label htmlFor="registry-DeploymentMode" className="block text-[13px] text-slate-600 dark:text-slate-300 mb-1">
                        {t('admin.clusterDeploymentMode')}
                      </label>
                      <select
                        id="registry-DeploymentMode" value={deploymentMode}
                        onChange={(e) => syncDeploymentModeChange(e.target.value)}
                        className={`${inputClass} font-mono`}
                      >
                        {selectedDescriptor.supportedDeploymentModes.map((m) => (
                          <option key={m} value={m}>
                            {m}
                            {EXPERIMENTAL_MODES.has(m) ? ` [${t('badge.experimental')}]` : ''}
                          </option>
                        ))}
                      </select>
                    </div>
                  )}
                </div>

                {/* Dynamic Connection Schema Form */}
                {selectedDescriptor?.connectionSchema && (
                  <div className="cluster-fields">
                    <div className="font-medium">
                      {t('ux.connectFields')}
                    </div>
                    <DynamicSchemaForm
                      schema={clusterType === 'FLINK'
                        ? flinkForm(selectedDescriptor.connectionSchema, deploymentMode)
                        : selectedDescriptor.connectionSchema}
                      values={connValues}
                      onChange={(next) => {
                        if (clusterType === 'FLINK' && ['jarUri', 'flinkHome', 'k8sContainerImage'].some(
                          key => next[key] !== connValues[key])) next.providedConnectorsVerified = false;
                        setConnValues(next);
                      }}
                      clusterKind={clusterType} key={clusterType}
                      testIdPrefix="cluster-conn"
                    />
                  </div>
                )}

                {/* Collapsible Dynamic Secret Schema Form */}
                {selectedDescriptor?.secretSchema &&
                  Object.keys(selectedDescriptor.secretSchema.properties || {}).length > 0 && (
                    <div className="rounded-2xl bg-slate-50/90 dark:bg-slate-950/60 border border-slate-200/80 dark:border-slate-800 overflow-hidden">
                      <button
                        type="button"
                        aria-expanded={secretExpanded} onClick={() => setSecretExpanded((v) => !v)}
                        className="w-full px-4 py-3 flex items-center justify-between gap-2 text-left hover:bg-slate-100/70 dark:hover:bg-slate-900 transition"
                      >
                        <div className="flex items-center gap-2 text-xs font-bold uppercase tracking-wider text-amber-700 dark:text-amber-300">
                          <Lock className="w-3.5 h-3.5" />
                          <span>{t('admin.clusterSecretSection')}</span>
                        </div>
                        {secretExpanded ? (
                          <ChevronDown className="w-4 h-4 text-slate-400" />
                        ) : (
                          <ChevronRight className="w-4 h-4 text-slate-400" />
                        )}
                      </button>
                      {secretExpanded && (
                        <div className="px-4 pb-4 pt-2 border-t border-slate-200/70 dark:border-slate-800">
                          <DynamicSchemaForm
                            schema={selectedDescriptor.secretSchema}
                            values={secretValues}
                            onChange={setSecretValues}
                            isSecret
                            existingSecretKeys={editingCluster?.secretKeys || []}
                            clusterKind={clusterType} key={clusterType}
                            testIdPrefix="cluster-secret"
                          />
                        </div>
                      )}
                    </div>
                  )}

                {/* Checkboxes: Default Cluster & Verify Now */}
                <div className="space-y-2">
                  <label className="flex items-center gap-2.5 text-sm text-slate-700 dark:text-slate-300 cursor-pointer">
                    <input
                      type="checkbox"
                      checked={defaultCluster}
                      onChange={(e) => setDefaultCluster(e.target.checked)}
                      className="w-4 h-4 rounded accent-sky-500"
                    />
                    <span>{t('admin.clusterSetDefault')}</span>
                  </label>
                  {recheck ? <p className="font-semibold">{t('ux.regRequired')}</p> :
                    <label className="flex items-center gap-2.5 text-sm cursor-pointer">
                      <input type="checkbox" checked={verifyNow}
                        onChange={(e) => setVerifyNow(e.target.checked)}
                        className="w-4 h-4 rounded accent-sky-500" />
                      <span>{t(`ux.${verifyLabel}`)}</span>
                    </label>}
                </div>

                {impact && <div className="border-l-2 border-amber-500 pl-3 text-sm">{impact}</div>}
                <div role="status" className="space-y-1 text-sm">
                  {modalProbeResult && <strong data-testid={`cluster-probe-${modalProbeResult}`}
                    className={modalProbeResult === 'ok' ? 'text-sky-700 dark:text-sky-300' : 'text-rose-700 dark:text-rose-300'}>
                    {t(modalProbeResult === 'ok' ? 'ux.regReachable' : modalProbeResult === 'collision' ? 'badge.fencedCollision'
                      : modalProbeResult === 'failed' ? 'ds.connUnreachable' : 'ux.regTestFailed')}
                  </strong>}
                  <p>{t('ux.regProbeOnly')}</p>
                  {!selectedDescriptor && <p>{t('ux.regSchemaMissing')}</p>}
                  {saveIssue && <div role="alert" data-testid="cluster-save-issue">{saveIssue === 'regRejected' || saveIssue === 'regUncertain' ? t(`ux.${saveIssue}`) : editText(saveIssue)}</div>}
                </div>

                <div className="cluster-actions">
                  {act('admin:cluster:test') && (<button
                    type="button"
                    disabled={!canSave}
                    onClick={handleTestClusterInModal}
                    data-testid="cluster-modal-test-btn"
                    className="px-4 bg-sky-50 hover:bg-sky-100 text-sky-700 border border-sky-200 dark:bg-sky-500/15 dark:text-cyan-300 dark:border-sky-500/35 text-sm font-semibold inline-flex items-center justify-center gap-2 transition disabled:opacity-60"
                  >
                    <PlugZap className="w-4 h-4" />
                    <span>{clusterTesting ? t('admin.clusterTestingBtn') : t('admin.clusterTestBtn')}</span>
                  </button>)}
                  <div>
                    <button
                      type="button"
                      onClick={closeCluster}
                      className="px-4 bg-slate-100 dark:bg-slate-800 text-sm font-medium"
                    >
                      {t('common.cancel')}
                    </button>
                    <button
                      type="submit"
                      disabled={!canSave}
                      data-testid="cluster-modal-save-btn"
                      className="px-5 bg-blue-700 hover:bg-blue-800 text-white text-sm font-semibold disabled:opacity-60"
                    >
                      {checkingReview ? editText('checking') : clusterSaving ? t('common.saving') : t('ux.regReview')}
                    </button>
                  </div>
                </div>
              </form>
            </div>
          </div>,
          document.body,
        )}
      <ConfirmDialog
        open={!!review && clusterModalOpen && canManageCluster}
        busy={clusterSaving}
        destructive={review === 'discard'}
        title={t(review === 'discard' ? 'ux.regDiscard' : 'ux.regReview')}
        description={<>
          <strong className="cluster-review-target">{activeEnvCode} · {clusterType} · {clusterCode.trim()}</strong>
          {review === 'save' && <>
            {editingCluster && <span className="block mt-2">{editText('revision')} · {editingCluster.optVersion}</span>}
            {checkedLinks && checkedLinks.signature !== initialLinks?.signature &&
              <strong className="block mt-2">{editText('refreshed')}</strong>}
            {impact && <span className="block mt-2">{impact}</span>}
            {(defaultCluster || editingCluster?.defaultCluster) && <span className="block mt-2">{t('ux.regDefault')}</span>}
            <span className="block mt-2 font-semibold">{willVerify ? t(`ux.${verifyLabel}`) :
              t(editingCluster ? 'ux.regUpdate' : 'ux.regPending')}</span>
            <span className="block mt-2">{t('ux.regWriteUnknown')}</span>
          </>}
        </>}
        confirmDisabled={review === 'save' && !canSave}
        confirmLabel={t(review === 'discard' ? 'ux.discardDraft' : willVerify ? 'ux.regVerifyCommit' : 'common.save')}
        cancelLabel={t('common.cancel')}
        onCancel={() => setReview(null)}
        onConfirm={() => {
          if (review === 'discard') dismissClusterEditor();
          else void handleSaveCluster();
        }}
      />


      {/* ==================== MODAL 3: CREATE / EDIT USER ==================== */}
      {userModalOpen &&
        createPortal(
          <div
            className="fixed inset-0 !mt-0 z-50 bg-slate-900/50 dark:bg-black/75 backdrop-blur-sm flex items-end sm:items-center justify-center p-0 sm:p-4"
            role="dialog"
            aria-modal="true"
            onClick={() => setUserModalOpen(false)}
          >
            <div
              ref={userModalRef}
              onClick={(e) => e.stopPropagation()}
              className="bg-white dark:bg-slate-900 border-t sm:border border-slate-200 dark:border-slate-700 w-full sm:max-w-lg rounded-t-3xl sm:rounded-2xl shadow-2xl overflow-hidden"
            >
              <div className="h-1 bg-gradient-to-r from-violet-500 via-indigo-500 to-sky-500" />
              <form onSubmit={handleSaveUser} className="p-5 sm:p-6 space-y-4">
                <div className="flex items-center justify-between">
                  <h2 className="text-lg font-bold text-slate-900 dark:text-white">
                    {editingUser
                      ? t('admin.userEditTitle', { username: editingUser.username })
                      : t('admin.userCreateTitle')}
                  </h2>
                  <button
                    type="button"
                    onClick={() => setUserModalOpen(false)}
                    className="p-2 rounded-xl text-slate-400 hover:bg-slate-100 dark:hover:bg-slate-800"
                  >
                    <X className="w-4 h-4" />
                  </button>
                </div>

                {!editingUser && (
                  <div>
                    <label className="block text-xs font-medium text-slate-600 dark:text-slate-300 mb-1">
                      {t('auth.username')} *
                    </label>
                    <input
                      required
                      value={userUsername}
                      onChange={(e) => setUserUsername(e.target.value)}
                      className={`${inputClass} font-mono`}
                    />
                  </div>
                )}

                <div>
                  <label className="block text-xs font-medium text-slate-600 dark:text-slate-300 mb-1">
                    {t('admin.userDisplayName')} *
                  </label>
                  <input
                    required
                    value={userDisplayName}
                    onChange={(e) => setUserDisplayName(e.target.value)}
                    className={inputClass}
                  />
                </div>

                <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
                  <div>
                    <label className="block text-xs font-medium text-slate-600 dark:text-slate-300 mb-1">
                      {t('admin.userRole')}
                    </label>
                    <select
                      disabled={!act('admin:rbac:manage')} value={userRole}
                      onChange={(e) => setUserRole(e.target.value as UserRole)}
                      className={inputClass}
                    >
                      <option value="ADMIN">ADMIN ({t('rbac.roleAdmin')})</option>
                      <option value="OPERATOR">OPERATOR ({t('rbac.roleOperator')})</option>
                      <option value="VIEWER">VIEWER ({t('rbac.roleViewer')})</option>
                    </select>
                  </div>
                  <div>
                    <label className="block text-xs font-medium text-slate-600 dark:text-slate-300 mb-1">
                      {t('admin.userStatus')}
                    </label>
                    <select
                      disabled={!act('admin:rbac:manage')} value={userStatus}
                      onChange={(e) => setUserStatus(e.target.value)}
                      className={inputClass}
                    >
                      <option value="ACTIVE">ACTIVE</option>
                      <option value="DISABLED">DISABLED</option>
                    </select>
                  </div>
                </div>

                <div>
                  <label className="block text-xs font-medium text-slate-600 dark:text-slate-300 mb-1">
                    {editingUser ? t('admin.userPasswordReset') : `${t('auth.password')} *`}
                  </label>
                  <input
                    type="password"
                    required={!editingUser}
                    autoComplete="new-password"
                    disabled={!act('admin:rbac:manage')} value={userPassword}
                    onChange={(e) => setUserPassword(e.target.value)}
                    className={`${inputClass} font-mono`}
                  />
                </div>

                {editingUser && (
                  <div className="rounded-xl bg-amber-50 dark:bg-amber-500/10 border border-amber-200 dark:border-amber-500/30 px-3 py-2 text-xs text-amber-900 dark:text-amber-200">
                    {t('admin.userSessionRevokeNotice')}
                  </div>
                )}

                <div className="flex justify-end gap-2.5 pt-3 border-t border-slate-200 dark:border-slate-800">
                  <button
                    type="button"
                    onClick={() => setUserModalOpen(false)}
                    className="min-h-[42px] px-4 rounded-xl bg-slate-100 dark:bg-slate-800 text-sm font-medium"
                  >
                    {t('common.cancel')}
                  </button>
                  <button
                    type="submit"
                    disabled={userSaving}
                    className="min-h-[42px] px-5 rounded-xl bg-gradient-to-r from-sky-500 to-indigo-500 text-white text-sm font-semibold disabled:opacity-60"
                  >
                    {userSaving ? t('common.saving') : t('common.save')}
                  </button>
                </div>
              </form>
            </div>
          </div>,
          document.body,
        )}

      {/* Confirm Delete Environment */}
      <ConfirmDialog
        open={Boolean(deleteEnvTarget)}
        title={t('admin.envDeleteTitle')}
        description={
          deleteEnvTarget
            ? t('admin.envDeleteDesc', { name: deleteEnvTarget.envName, code: deleteEnvTarget.envCode })
            : ''
        }
        confirmLabel={envDeleting ? t('common.deleting') : t('common.delete')}
        cancelLabel={t('common.cancel')}
        destructive
        busy={envDeleting}
        onCancel={() => setDeleteEnvTarget(null)}
        onConfirm={handleConfirmDeleteEnv}
      />

      {/* Confirm Delete Cluster */}
      <ConfirmDialog
        open={Boolean(deleteClusterTarget)}
        title={t('admin.clusterDeleteTitle')}
        description={
          deleteClusterTarget
            ? (deleteClusterTarget.defaultCluster?t('ux.regDefault')+' ':'') + t('admin.clusterDeleteDesc', {
                name: deleteClusterTarget.clusterName,
                code: deleteClusterTarget.clusterCode,
              })
            : ''
        }
        confirmLabel={clusterDeleting ? t('common.deleting') : t('common.delete')}
        cancelLabel={t('common.cancel')}
        destructive
        busy={clusterDeleting}
        onCancel={() => setDeleteClusterTarget(null)}
        onConfirm={handleConfirmDeleteCluster}
      />
    </div>
  );
};
