import { flinkForm, missingApplicationFields } from '../utils/jobContracts';
import React, { useCallback, useEffect, useState } from 'react';
import { createPortal } from 'react-dom';
import {
  AlertTriangle,
  ArrowLeft,
  CheckCircle2,
  ChevronDown,
  ChevronRight,
  Edit3,
  FileSearch,
  Fingerprint,
  FlaskConical,
  Globe2,
  KeyRound,
  Layers,
  Lock,
  PlugZap,
  Plus,
  Puzzle,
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
import { bdpApi, isAbortError } from '../api/client';
import type {
  AuditLogItem,
  AuthUser,
  ClusterItem,
  ClusterProbeResponse,
  ClusterRequest,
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

type AdminTab = 'rbac' | 'environments' | 'clusters' | 'users' | 'audit';

const EXPERIMENTAL_MODES = new Set(['YARN_APPLICATION', 'KUBERNETES_APPLICATION']);
const auditResourceTypes = ['AI_SESSION', 'API', 'AUDIT_LOG', 'AUTH', 'CLUSTER', 'COMPONENT', 'COMPUTE_JOB',
  'DATASOURCE', 'ENVIRONMENT', 'EXPLORER', 'FEATURE', 'FLINK_ATTEMPT', 'KNOWLEDGE', 'USER'];

interface AdminPageProps {
  currentUser: AuthUser | null;
  environments: EnvironmentItem[];
  activeEnvCode: string;
  clusters: ClusterItem[];
  onSwitchEnvironment: (envCode: string) => void;
  onRefreshEnvironments: () => Promise<void>;
  onRefreshClusters: () => Promise<void>;
  onRefreshOps: () => Promise<void>;
  onNavigate: (nav: NavModule) => void;
  onNotify: (type: 'success' | 'error' | 'info', title: string, detail?: string) => void;
}

export const AdminPage: React.FC<AdminPageProps> = ({
  currentUser,
  environments,
  activeEnvCode,
  clusters,
  onSwitchEnvironment,
  onRefreshEnvironments,
  onRefreshClusters,
  onRefreshOps,
  onNavigate,
  onNotify,
}) => {
  const { t, formatDateTime, formatNumber } = useI18n();
  const { has, act } = usePermission();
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
  const [envSaving, setEnvSaving] = useState(false);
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
  const [clusterStatus, setClusterStatus] = useState('PENDING_VERIFICATION');
  const [verifyNow, setVerifyNow] = useState(true);
  const [connValues, setConnValues] = useState<Record<string, unknown>>({});
  const [secretValues, setSecretValues] = useState<Record<string, unknown>>({});
  const [secretExpanded, setSecretExpanded] = useState(false);
  const [clusterTesting, setClusterTesting] = useState(false);
  const [modalProbeResult, setModalProbeResult] = useState<ClusterProbeResponse | null>(null);
  const [clusterSaving, setClusterSaving] = useState(false);
  const [verifyingClusterId, setVerifyingClusterId] = useState<number | null>(null);
  const [deleteClusterTarget, setDeleteClusterTarget] = useState<ClusterItem | null>(null);
  const [clusterDeleting, setClusterDeleting] = useState(false);
  const clusterModalRef = useModalBehavior(clusterModalOpen, () => setClusterModalOpen(false));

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

  const activeEnvObj = environments.find((e) => e.envCode === activeEnvCode);
  const selectedDescriptor = plugins.find((p) => p.typeCode === clusterType) || null;

  // ==================== Environment Handlers ====================
  const openCreateEnvModal = () => {
    setEditingEnv(null);
    setEnvCodeInput('');
    setEnvNameInput('');
    setEnvDescInput('');
    setEnvDefaultInput(false);
    setEnvStatusInput('ACTIVE');
    setEnvModalOpen(true);
  };

  const openEditEnvModal = (env: EnvironmentItem) => {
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
    setEnvSaving(true);
    try {
      const payload: EnvironmentRequest = {
        envCode: envCodeInput.trim(),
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
      setEnvModalOpen(false);
      await onRefreshEnvironments();
      onNotify('success', t('common.save'), `${payload.envName} (${payload.envCode})`);
    } catch (err) {
      onNotify('error', t('common.loadFailed'), err instanceof Error ? err.message : String(err));
    } finally {
      setEnvSaving(false);
    }
  };

  const handleConfirmDeleteEnv = async () => {
    if (!deleteEnvTarget) return;
    setEnvDeleting(true);
    try {
      await bdpApi.deleteEnvironment(deleteEnvTarget.id);
      setDeleteEnvTarget(null);
      await onRefreshEnvironments();
      onNotify('info', t('common.delete'), deleteEnvTarget.envCode);
    } catch (err) {
      onNotify('error', t('common.loadFailed'), err instanceof Error ? err.message : String(err));
    } finally {
      setEnvDeleting(false);
    }
  };

  // ==================== Cluster Handlers ====================
  const applyPluginTypeDefaults = (typeCode: string) => {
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
    setClusterStatus('PENDING_VERIFICATION');
    setVerifyNow(true);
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
    setClusterStatus(cluster.status);
    setVerifyNow(cluster.status === 'PENDING_VERIFICATION');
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

  const handleTestClusterInModal = async () => {
    if (!validateApplication()) return;
    setClusterTesting(true);
    setModalProbeResult(null);
    try {
      const res = await bdpApi.testClusterConnection({
        environmentCode: activeEnvCode,
        clusterCode: editingCluster ? editingCluster.clusterCode : clusterCode.trim(),
        clusterType,
        connectionConfig: connValues,
        secretConfig: secretValues,
      });
      setModalProbeResult(res);
    } catch (err) {
      onNotify('error', t('ds.toastTestFail'), err instanceof Error ? err.message : String(err));
    } finally {
      setClusterTesting(false);
    }
  };

  const handleSaveCluster = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!validateApplication()) return;
    setClusterSaving(true);
    try {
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
        status: editingCluster ? clusterStatus : undefined,
        verifyNow,
        optVersion: editingCluster?.optVersion,
      };
      if (editingCluster) {
        const updated = await bdpApi.updateCluster(editingCluster.id, payload);
        onNotify(
          'success',
          t('common.save'),
          `${updated.clusterCode} · ${updated.status}${updated.physicalClusterId ? ` (${updated.physicalClusterId})` : ''}`,
        );
      } else {
        const created = await bdpApi.createCluster(payload);
        onNotify(
          'success',
          t('common.save'),
          `${created.clusterCode} · ${created.status}${created.physicalClusterId ? ` (${created.physicalClusterId})` : ''}`,
        );
      }
      setClusterModalOpen(false);
      await Promise.all([onRefreshClusters(), onRefreshOps()]);
    } catch (err) {
      onNotify('error', t('common.loadFailed'), err instanceof Error ? err.message : String(err));
    } finally {
      setClusterSaving(false);
    }
  };

  const handleVerifyPersistedCluster = async (cluster: ClusterItem) => {
    setVerifyingClusterId(cluster.id);
    try {
      const healthOnly = cluster.status === 'ACTIVE';
      const probe = await bdpApi.verifyClusterConnection(cluster.id, true, healthOnly);
      onNotify(
        probe.reachable && !probe.fencedCollision ? 'success' : 'error',
        `${cluster.clusterName}: ${probe.clusterStatus || probe.healthStatus}`,
        `${probe.message}${probe.physicalClusterId ? ` · ID: ${probe.physicalClusterId}` : ''} (${probe.latencyMs} ms)`,
      );
      await Promise.all([onRefreshClusters(), onRefreshOps()]);
    } catch (err) {
      onNotify('error', t('ds.toastTestFail'), err instanceof Error ? err.message : String(err));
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

  const renderClusterStatusBadge = (status: string) => {
    switch (status) {
      case 'ACTIVE':
        return (
          <span className="inline-flex items-center gap-1.5 px-2.5 py-0.5 rounded-full text-xs font-semibold bg-emerald-50 text-emerald-700 border border-emerald-200 dark:bg-emerald-500/15 dark:text-emerald-300 dark:border-emerald-500/35">
            <span className="w-1.5 h-1.5 rounded-full bg-emerald-500" />
            {t('badge.active')}
          </span>
        );
      case 'PENDING_VERIFICATION':
        return (
          <span
            title={t('badge.pendingVerificationHint')}
            className="inline-flex items-center gap-1.5 px-2.5 py-0.5 rounded-full text-xs font-semibold bg-amber-50 text-amber-800 border border-amber-300 dark:bg-amber-500/15 dark:text-amber-300 dark:border-amber-500/40"
          >
            <AlertTriangle className="w-3.5 h-3.5 shrink-0" />
            {t('badge.pendingVerification')}
          </span>
        );
      case 'FENCED_COLLISION':
        return (
          <span
            title={t('badge.fencedCollisionHint')}
            className="inline-flex items-center gap-1.5 px-2.5 py-0.5 rounded-full text-xs font-semibold bg-rose-50 text-rose-700 border border-rose-300 dark:bg-rose-500/20 dark:text-rose-300 dark:border-rose-500/45"
          >
            <ShieldAlert className="w-3.5 h-3.5 shrink-0" />
            {t('badge.fencedCollision')}
          </span>
        );
      default:
        return (
          <span className="inline-flex items-center gap-1.5 px-2.5 py-0.5 rounded-full text-xs font-semibold bg-slate-100 text-slate-600 border border-slate-200 dark:bg-slate-800 dark:text-slate-400 dark:border-slate-700">
            {status}
          </span>
        );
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

  const adminTabs: Array<{ id: AdminTab; label: string; icon: React.FC<{ className?: string }>; count?: number }> = [
    { id: 'environments', label: t('admin.tabEnvironments'), icon: Globe2, count: environments.length },
    { id: 'clusters', label: t('admin.tabClusters'), icon: Server, count: clusters.length },
    { id: 'users', label: t('admin.tabUsers'), icon: Users, count: users.length || undefined },
    { id: 'rbac', label: t('perm.title'), icon: KeyRound },
    { id: 'audit', label: t('admin.tabAudit'), icon: FileSearch },
  ];

  return (
    <div className="space-y-5" data-testid="admin-page">
      {/* Header & 4-Tab Bar */}
      <div className="flex flex-col lg:flex-row lg:items-start justify-between gap-3">
        <div className="min-w-0">
          <div className="flex items-center gap-2.5 flex-wrap">
            <h1 className="text-xl sm:text-2xl font-bold tracking-tight text-slate-900 dark:text-white">
              {t('admin.title')}
            </h1>
            <span className="inline-flex items-center gap-1 px-2.5 py-0.5 rounded-full text-xs font-semibold bg-violet-50 text-violet-700 border border-violet-200 dark:bg-violet-500/15 dark:text-violet-300 dark:border-violet-500/35">
              <Shield className="w-3.5 h-3.5" />
              {currentUser?.role}
            </span>
          </div>
          <p className="text-sm text-slate-500 dark:text-slate-400 mt-1">{t('admin.subtitle')}</p>
        </div>

        <div className="flex items-center gap-1 p-1 rounded-2xl bg-white/85 dark:bg-slate-900/85 border border-slate-200/90 dark:border-slate-800 shadow-sm overflow-x-auto no-scrollbar max-w-full self-start">
          {adminTabs.filter(item => visible(item.id)).map((item) => {
            const Icon = item.icon;
            const active = tab === item.id;
            return (
              <button
                key={item.id}
                type="button"
                onClick={() => setTab(item.id)}
                data-testid={`admin-tab-${item.id}`}
                className={`min-h-[38px] inline-flex items-center gap-1.5 px-3 rounded-xl text-xs sm:text-sm font-medium whitespace-nowrap transition shrink-0 ${
                  active
                    ? 'bg-gradient-to-r from-sky-500 to-indigo-500 text-white shadow-sm'
                    : 'text-slate-600 hover:text-slate-900 dark:text-slate-400 dark:hover:text-slate-100'
                }`}
              >
                <Icon className="w-3.5 h-3.5 sm:w-4 sm:h-4 shrink-0" />
                <span>{item.label}</span>
                {item.count !== undefined && (
                  <span
                    className={`text-[11px] font-mono px-1.5 py-0.2 rounded-full ${
                      active
                        ? 'bg-white/20 text-white'
                        : 'bg-slate-100 text-slate-600 dark:bg-slate-800 dark:text-slate-300'
                    }`}
                  >
                    {item.count}
                  </span>
                )}
              </button>
            );
          })}
        </div>
      </div>

      {/* ==================== TAB 1: ENVIRONMENTS ==================== */}
      {tab === 'rbac' && <AccessPanel environments={environments} />}
      {tab === 'environments' && (
        <div className="space-y-4" data-testid="admin-environments-panel">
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
          {/* Active Environment Scope Banner + Create Button */}
          <div className="surface-card rounded-2xl p-4 flex flex-col sm:flex-row sm:items-center justify-between gap-3">
            <div className="flex items-center gap-2.5 min-w-0">
              <span className="w-9 h-9 rounded-xl bg-gradient-to-br from-sky-500 to-indigo-500 text-white flex items-center justify-center shrink-0">
                <Layers className="w-4 h-4" />
              </span>
              <div className="min-w-0">
                <div className="text-sm font-bold text-slate-900 dark:text-white truncate">
                  {t('admin.clusterScopedBanner', {
                    name: activeEnvObj?.envName || activeEnvCode,
                    code: activeEnvCode,
                  })}
                </div>
                <div className="text-xs text-slate-500 dark:text-slate-400">
                  {t('admin.clusterPluginCatalog', { count: plugins.length })}
                </div>
              </div>
            </div>

            <div className="flex items-center gap-2 shrink-0">
              <button
                type="button"
                onClick={() => Promise.all([onRefreshClusters(), loadPlugins()])}
                className="min-h-[40px] px-3 rounded-xl bg-white dark:bg-slate-800 border border-slate-200 dark:border-slate-700 text-slate-700 dark:text-slate-200 text-xs font-medium inline-flex items-center gap-1.5"
              >
                <RefreshCw className={`w-3.5 h-3.5 ${pluginsLoading ? 'animate-spin' : ''}`} />
                <span>{t('common.refresh')}</span>
              </button>
              {act('admin:cluster:manage') && (<button
                type="button"
                onClick={() => openCreateClusterModal()}
                data-testid="admin-cluster-create-btn"
                className="min-h-[40px] px-4 rounded-xl bg-gradient-to-r from-sky-500 to-indigo-500 hover:from-sky-400 hover:to-indigo-400 text-white text-sm font-semibold inline-flex items-center gap-1.5 shadow-md shadow-sky-500/20 transition"
              >
                <Plus className="w-4 h-4" />
                <span>{t('admin.clusterCreateBtn')}</span>
              </button>)}
            </div>
          </div>

          {/* Registered Plugin Quick Chips */}
          {plugins.length > 0 && (
            <div className="flex flex-wrap gap-2">
              {act('admin:cluster:manage') && plugins.map((p) => (
                <button
                  key={p.typeCode}
                  type="button"
                  onClick={() => openCreateClusterModal(p.typeCode)}
                  className="px-3 py-1.5 rounded-xl bg-white/85 hover:bg-sky-50 dark:bg-slate-900/80 dark:hover:bg-slate-800 border border-slate-200/90 dark:border-slate-800 text-xs inline-flex items-center gap-2 transition shadow-sm"
                >
                  <Puzzle className="w-3.5 h-3.5 text-sky-600 dark:text-cyan-400 shrink-0" />
                  <span className="font-mono font-bold text-slate-900 dark:text-white">{p.typeCode}</span>
                  <span className="text-slate-500 dark:text-slate-400">{p.displayName}</span>
                  {p.experimental && (
                    <span className="px-1.5 py-0.2 rounded text-[10px] font-semibold bg-amber-50 text-amber-700 border border-amber-200 dark:bg-amber-500/15 dark:text-amber-300 dark:border-amber-500/30">
                      {t('badge.experimental')}
                    </span>
                  )}
                </button>
              ))}
            </div>
          )}

          {/* Cluster Cards */}
          {clusters.length === 0 ? (
            <div className="surface-card rounded-2xl p-10 text-center space-y-2">
              <Server className="w-9 h-9 text-slate-400 mx-auto" />
              <div className="text-base font-semibold text-slate-900 dark:text-white">{t('admin.clusterEmpty')}</div>
            </div>
          ) : (
            <div className="grid grid-cols-1 lg:grid-cols-2 gap-4">
              {clusters.map((c) => {
                const pluginDesc = plugins.find((p) => p.typeCode === c.clusterType);
                const mode = c.deploymentMode || String(c.connectionConfig?.deploymentMode || '');
                const isExperimental = Boolean(pluginDesc?.experimental || EXPERIMENTAL_MODES.has(mode));
                const isVerifying = verifyingClusterId === c.id;

                return (
                  <div
                    key={c.id}
                    data-testid={`admin-cluster-card-${c.clusterCode}`}
                    className="surface-card surface-interactive rounded-2xl overflow-hidden flex flex-col justify-between"
                  >
                    <div
                      className={`h-1 bg-gradient-to-r ${
                        c.status === 'FENCED_COLLISION'
                          ? 'from-rose-600 via-rose-500 to-amber-500'
                          : c.status === 'PENDING_VERIFICATION'
                            ? 'from-amber-500 via-orange-400 to-yellow-400'
                            : 'from-sky-500 via-indigo-500 to-emerald-400'
                      }`}
                    />
                    <div className="p-4 sm:p-5 space-y-3.5">
                      <div className="flex items-start justify-between gap-2">
                        <div className="min-w-0">
                          <div className="flex items-center gap-2 flex-wrap">
                            <span className="px-2 py-0.5 rounded-md bg-sky-50 text-sky-700 border border-sky-200 dark:bg-sky-500/15 dark:text-cyan-300 dark:border-sky-500/30 text-xs font-mono font-bold">
                              {c.clusterType}
                            </span>
                            {c.version && (
                              <span className="text-xs font-mono text-slate-500 dark:text-slate-400">
                                v{c.version}
                              </span>
                            )}
                            {mode && (
                              <span className="px-2 py-0.5 rounded-md bg-slate-100 dark:bg-slate-800 text-[11px] font-mono text-slate-700 dark:text-slate-300">
                                {mode}
                              </span>
                            )}
                            {isExperimental && (
                              <span
                                title={t('badge.experimentalHint')}
                                className="inline-flex items-center gap-1 px-2 py-0.5 rounded-full text-[11px] font-semibold bg-amber-50 text-amber-700 border border-amber-200 dark:bg-amber-500/15 dark:text-amber-300 dark:border-amber-500/35"
                              >
                                <FlaskConical className="w-3 h-3" />
                                {t('badge.experimental')}
                              </span>
                            )}
                            {c.defaultCluster && (
                              <span className="px-2 py-0.5 rounded-full text-[11px] font-semibold bg-indigo-50 text-indigo-700 border border-indigo-200 dark:bg-indigo-500/15 dark:text-indigo-300 dark:border-indigo-500/35">
                                {t('env.defaultBadge')}
                              </span>
                            )}
                          </div>
                          <h3 className="text-base font-bold text-slate-900 dark:text-white mt-1.5 break-words">
                            {c.clusterName}
                          </h3>
                          <div className="text-xs font-mono text-slate-500 dark:text-slate-400 mt-0.5 break-all">
                            #{c.id} · {c.clusterCode} · cfg v{c.configVersion}
                          </div>
                        </div>

                        <div className="flex flex-col items-end gap-1.5 shrink-0">
                          {renderClusterStatusBadge(c.status)}
                          <span className="text-[11px] font-mono text-slate-500 dark:text-slate-400">
                            Health: {c.healthStatus}
                          </span>
                        </div>
                      </div>

                      {/* Warning Banners for PENDING_VERIFICATION or FENCED_COLLISION */}
                      {c.status === 'PENDING_VERIFICATION' && (
                        <div className="rounded-xl bg-amber-50/90 dark:bg-amber-500/10 border border-amber-200 dark:border-amber-500/30 px-3 py-2 text-xs text-amber-900 dark:text-amber-200 flex items-start gap-2">
                          <AlertTriangle className="w-4 h-4 text-amber-600 dark:text-amber-400 shrink-0 mt-0.5" />
                          <span>{t('badge.pendingVerificationHint')}</span>
                        </div>
                      )}
                      {c.status === 'FENCED_COLLISION' && (
                        <div className="rounded-xl bg-rose-50/90 dark:bg-rose-500/15 border border-rose-300 dark:border-rose-500/40 px-3 py-2 text-xs text-rose-900 dark:text-rose-200 flex items-start gap-2">
                          <ShieldAlert className="w-4 h-4 text-rose-600 dark:text-rose-400 shrink-0 mt-0.5" />
                          <span>{t('badge.fencedCollisionHint')}</span>
                        </div>
                      )}

                      {/* Physical Cluster ID & Connection Summary */}
                      <div className="flex flex-wrap items-center gap-2 text-xs">
                        <span
                          className={`inline-flex items-center gap-1.5 px-2.5 py-1 rounded-lg font-mono border ${
                            c.physicalClusterId
                              ? 'bg-emerald-50/80 text-emerald-800 border-emerald-200 dark:bg-emerald-500/10 dark:text-emerald-300 dark:border-emerald-500/30'
                              : 'bg-slate-100 text-slate-600 border-slate-200 dark:bg-slate-800 dark:text-slate-400 dark:border-slate-700'
                          }`}
                        >
                          <Fingerprint className="w-3.5 h-3.5 shrink-0" />
                          <span className="break-all">
                            {c.physicalClusterId || t('badge.physicalUnverified')}
                          </span>
                        </span>

                        {(c.secretKeys || []).length > 0 && (
                          <span className="inline-flex items-center gap-1 px-2.5 py-1 rounded-lg bg-slate-100 dark:bg-slate-800 text-slate-600 dark:text-slate-300 font-mono">
                            <KeyRound className="w-3 h-3 text-amber-500" />
                            <span>{c.secretKeys.length} secret(s)</span>
                          </span>
                        )}
                      </div>

                      <div className="rounded-xl bg-slate-50 dark:bg-slate-900/70 border border-slate-200/80 dark:border-slate-800 px-3 py-2 text-xs font-mono text-slate-600 dark:text-slate-300 break-all">
                        {Object.entries(c.connectionConfig || {})
                          .slice(0, 4)
                          .map(([k, v]) => `${k}=${Array.isArray(v) ? v.join(',') : String(v)}`)
                          .join(' · ') || '—'}
                      </div>

                      {/* Actions */}
                      <div className="pt-2.5 border-t border-slate-200/80 dark:border-slate-800 flex flex-wrap items-center justify-between gap-2">
                        {act('admin:cluster:test') && (<button
                          type="button"
                          disabled={isVerifying}
                          onClick={() => handleVerifyPersistedCluster(c)}
                          data-testid={`admin-cluster-verify-${c.clusterCode}`}
                          className={`min-h-[38px] px-3.5 rounded-xl text-xs font-semibold inline-flex items-center gap-1.5 border transition disabled:opacity-60 ${
                            c.status === 'ACTIVE'
                              ? 'bg-sky-50 hover:bg-sky-100 text-sky-700 border-sky-200 dark:bg-sky-500/15 dark:text-cyan-300 dark:border-sky-500/35'
                              : 'bg-amber-500 hover:bg-amber-400 text-white border-amber-500 shadow-sm'
                          }`}
                        >
                          <PlugZap className={`w-3.5 h-3.5 ${isVerifying ? 'animate-pulse' : ''}`} />
                          <span>
                            {isVerifying
                              ? t('admin.clusterTestingBtn')
                              : c.status === 'ACTIVE'
                                ? t('admin.clusterProbeHealthBtn')
                                : t('admin.clusterVerifyActivateBtn')}
                          </span>
                        </button>)}

                        <div className="flex items-center gap-2">
                          {act('admin:cluster:manage') && (<button
                            type="button"
                            onClick={() => openEditClusterModal(c)}
                            className="min-h-[38px] px-3 rounded-xl bg-slate-100 hover:bg-slate-200 text-slate-700 border border-slate-200 dark:bg-slate-800 dark:hover:bg-slate-700 dark:text-slate-200 dark:border-slate-700 text-xs font-semibold inline-flex items-center gap-1"
                          >
                            <Edit3 className="w-3.5 h-3.5" />
                            <span>{t('common.edit')}</span>
                          </button>)}
                          {act('admin:cluster:manage') && (<button
                            type="button"
                            onClick={() => setDeleteClusterTarget(c)}
                            aria-label={t('common.delete')}
                            className="min-h-[38px] px-2.5 rounded-xl bg-slate-100 hover:bg-rose-50 text-slate-600 hover:text-rose-600 border border-slate-200 dark:bg-slate-800 dark:text-slate-300 dark:border-slate-700 text-xs inline-flex items-center"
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
          )}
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
                <span>{t('admin.auditRedactedNotice')}</span>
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
                      {rt}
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
                          {item.action}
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
              <form onSubmit={handleSaveEnv} className="p-5 sm:p-6 space-y-4">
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
                      disabled={Boolean(editingEnv)}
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
                    onChange={(e) => setEnvDescInput(e.target.value)}
                    className={inputClass}
                  />
                </div>

                <div className="grid grid-cols-1 sm:grid-cols-2 gap-3 items-center">
                  <div>
                    <label className="block text-xs font-medium text-slate-600 dark:text-slate-300 mb-1">
                      Status
                    </label>
                    <select
                      value={envStatusInput}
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
                      onChange={(e) => setEnvDefaultInput(e.target.checked)}
                      className="w-4 h-4 rounded accent-sky-500"
                    />
                    <span>{t('admin.envSetDefault')}</span>
                  </label>
                </div>

                <div className="flex justify-end gap-2.5 pt-3 border-t border-slate-200 dark:border-slate-800">
                  <button
                    type="button"
                    onClick={() => setEnvModalOpen(false)}
                    className="min-h-[42px] px-4 rounded-xl bg-slate-100 dark:bg-slate-800 text-sm font-medium"
                  >
                    {t('common.cancel')}
                  </button>
                  <button
                    type="submit"
                    disabled={envSaving}
                    className="min-h-[42px] px-5 rounded-xl bg-gradient-to-r from-sky-500 to-indigo-500 text-white text-sm font-semibold disabled:opacity-60"
                  >
                    {envSaving ? t('common.saving') : t('common.save')}
                  </button>
                </div>
              </form>
            </div>
          </div>,
          document.body,
        )}

      {/* ==================== MODAL 2: CREATE / EDIT CLUSTER (DYNAMIC SCHEMA FORM) ==================== */}
      {clusterModalOpen &&
        createPortal(
          <div
            className="fixed inset-0 !mt-0 z-50 bg-slate-900/50 dark:bg-black/75 backdrop-blur-sm flex items-end sm:items-center justify-center p-0 sm:p-4"
            role="dialog"
            aria-modal="true"
            data-testid="admin-cluster-modal"
            onClick={() => setClusterModalOpen(false)}
          >
            <div
              ref={clusterModalRef}
              onClick={(e) => e.stopPropagation()}
              className="bg-white dark:bg-slate-900 border-t sm:border border-slate-200 dark:border-slate-700 w-full sm:max-w-3xl h-[94dvh] sm:h-auto sm:max-h-[90vh] rounded-t-3xl sm:rounded-2xl flex flex-col shadow-2xl overflow-hidden"
            >
              <div className="h-1 bg-gradient-to-r from-sky-500 via-indigo-500 to-emerald-400 shrink-0" />
              <div className="px-4 sm:px-6 py-4 border-b border-slate-200 dark:border-slate-800 flex items-start justify-between gap-3 shrink-0">
                <div>
                  <h2 className="text-base sm:text-lg font-bold text-slate-900 dark:text-white">
                    {editingCluster
                      ? t('admin.clusterEditTitle', {
                          code: editingCluster.clusterCode,
                          ver: editingCluster.configVersion,
                        })
                      : t('admin.clusterCreateTitle')}
                  </h2>
                  <p className="text-xs font-mono text-sky-600 dark:text-cyan-300 mt-0.5">
                    X-BDP-Environment: {activeEnvCode}
                  </p>
                </div>
                <button
                  type="button"
                  onClick={() => setClusterModalOpen(false)}
                  className="min-w-[40px] min-h-[40px] rounded-xl text-slate-400 hover:bg-slate-100 dark:hover:bg-slate-800 flex items-center justify-center"
                >
                  <X className="w-5 h-5" />
                </button>
              </div>

              <form onSubmit={handleSaveCluster} className="flex-1 overflow-y-auto px-4 sm:px-6 py-4 space-y-4">
                {/* Component Plugin Type Selector */}
                <div>
                  <label className="block text-[13px] font-semibold text-slate-700 dark:text-slate-200 mb-1.5">
                    {t('admin.clusterType')}
                  </label>
                  <div className="flex flex-wrap gap-2">
                    {(plugins.length > 0
                      ? plugins
                      : [{ typeCode: clusterType, displayName: clusterType, experimental: false }]
                    ).map((p) => {
                      const active = clusterType === p.typeCode;
                      return (
                        <button
                          key={p.typeCode}
                          type="button"
                          disabled={Boolean(editingCluster)}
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
                              EXP
                            </span>
                          )}
                        </button>
                      );
                    })}
                  </div>
                </div>

                {/* Core Cluster Identity */}
                <div className="grid grid-cols-1 sm:grid-cols-2 gap-3.5">
                  <div>
                    <label className="block text-[13px] text-slate-600 dark:text-slate-300 mb-1">
                      {t('admin.clusterCode')} *
                    </label>
                    <input
                      required
                      disabled={Boolean(editingCluster)}
                      value={clusterCode}
                      onChange={(e) => setClusterCode(e.target.value)}
                      data-testid="cluster-code-input"
                      className={`${inputClass} font-mono disabled:opacity-60`}
                    />
                  </div>
                  <div>
                    <label className="block text-[13px] text-slate-600 dark:text-slate-300 mb-1">
                      {t('admin.clusterName')} *
                    </label>
                    <input
                      required
                      value={clusterName}
                      onChange={(e) => setClusterName(e.target.value)}
                      data-testid="cluster-name-input"
                      className={inputClass}
                    />
                  </div>
                  <div>
                    <label className="block text-[13px] text-slate-600 dark:text-slate-300 mb-1">
                      {t('admin.clusterVersion')}
                    </label>
                    <input
                      value={clusterVersion}
                      onChange={(e) => setClusterVersion(e.target.value)}
                      placeholder={selectedDescriptor?.defaultVersion || ''}
                      className={`${inputClass} font-mono`}
                    />
                  </div>
                  {selectedDescriptor && selectedDescriptor.supportedDeploymentModes.length > 0 && (
                    <div>
                      <label className="block text-[13px] text-slate-600 dark:text-slate-300 mb-1">
                        {t('admin.clusterDeploymentMode')}
                      </label>
                      <select
                        value={deploymentMode}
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
                  <div className="rounded-2xl bg-slate-50/90 dark:bg-slate-950/60 border border-slate-200/80 dark:border-slate-800 p-4 space-y-3">
                    <div className="text-xs font-bold uppercase tracking-wider text-sky-700 dark:text-cyan-300">
                      {t('admin.clusterConnSection')}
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
                        onClick={() => setSecretExpanded((v) => !v)}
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
                  <label className="flex items-center gap-2.5 text-sm text-slate-700 dark:text-slate-300 cursor-pointer">
                    <input
                      type="checkbox"
                      checked={verifyNow}
                      onChange={(e) => setVerifyNow(e.target.checked)}
                      className="w-4 h-4 rounded accent-sky-500"
                    />
                    <span>{t('admin.clusterVerifyNow')}</span>
                  </label>
                </div>

                {/* Ad-Hoc Probe Result Card */}
                {modalProbeResult && (
                  <div
                    className={`rounded-xl px-4 py-3 border text-sm flex items-start gap-2.5 ${
                      modalProbeResult.reachable && !modalProbeResult.fencedCollision
                        ? 'bg-emerald-50 border-emerald-200 text-emerald-900 dark:bg-emerald-500/10 dark:border-emerald-500/35 dark:text-emerald-200'
                        : 'bg-rose-50 border-rose-200 text-rose-900 dark:bg-rose-500/10 dark:border-rose-500/35 dark:text-rose-200'
                    }`}
                  >
                    {modalProbeResult.reachable && !modalProbeResult.fencedCollision ? (
                      <CheckCircle2 className="w-5 h-5 text-emerald-500 shrink-0 mt-0.5" />
                    ) : (
                      <AlertTriangle className="w-5 h-5 text-rose-500 shrink-0 mt-0.5" />
                    )}
                    <div className="min-w-0 space-y-1">
                      <div className="font-semibold">
                        {modalProbeResult.reachable
                          ? t('ds.connReachable', { ms: formatNumber(modalProbeResult.latencyMs) })
                          : t('ds.connUnreachable')}
                        {modalProbeResult.detectedVersion ? ` · v${modalProbeResult.detectedVersion}` : ''}
                      </div>
                      {modalProbeResult.physicalClusterId && (
                        <div className="text-xs font-mono">
                          physicalClusterId: {modalProbeResult.physicalClusterId}
                        </div>
                      )}
                      <div className="text-xs font-mono opacity-85 break-all">{modalProbeResult.message}</div>
                    </div>
                  </div>
                )}

                <div className="pt-3 border-t border-slate-200 dark:border-slate-800 flex flex-col-reverse sm:flex-row sm:items-center justify-between gap-2.5 safe-bottom">
                  {act('admin:cluster:test') && (<button
                    type="button"
                    disabled={clusterTesting}
                    onClick={handleTestClusterInModal}
                    data-testid="cluster-modal-test-btn"
                    className="min-h-[42px] px-4 rounded-xl bg-sky-50 hover:bg-sky-100 text-sky-700 border border-sky-200 dark:bg-sky-500/15 dark:text-cyan-300 dark:border-sky-500/35 text-sm font-semibold inline-flex items-center justify-center gap-2 transition disabled:opacity-60"
                  >
                    <PlugZap className="w-4 h-4" />
                    <span>{clusterTesting ? t('admin.clusterTestingBtn') : t('admin.clusterTestBtn')}</span>
                  </button>)}
                  <div className="flex flex-col-reverse sm:flex-row gap-2.5">
                    <button
                      type="button"
                      onClick={() => setClusterModalOpen(false)}
                      className="min-h-[42px] px-4 rounded-xl bg-slate-100 dark:bg-slate-800 text-sm font-medium"
                    >
                      {t('common.cancel')}
                    </button>
                    <button
                      type="submit"
                      disabled={clusterSaving}
                      data-testid="cluster-modal-save-btn"
                      className="min-h-[42px] px-5 rounded-xl bg-gradient-to-r from-sky-500 to-indigo-500 text-white text-sm font-semibold shadow-md shadow-sky-500/20 disabled:opacity-60"
                    >
                      {clusterSaving ? t('common.saving') : t('common.save')}
                    </button>
                  </div>
                </div>
              </form>
            </div>
          </div>,
          document.body,
        )}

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
            ? t('admin.clusterDeleteDesc', {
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
