import React, { useCallback, useEffect, useRef, useState } from 'react';
import { PermissionContext, useScopedPermissions } from './security/PermissionGate';
import { canAct, mayOpen, mobileItems } from './security/policy';
import { Workflow } from 'lucide-react';
import { createPortal } from 'react-dom';
import {
  LayoutGrid,
  Database,
  Activity,
  SlidersHorizontal,
  PanelLeftClose,
  PanelLeftOpen,
  Layers,
  RefreshCw,
  Globe,
  Lock,
  Menu,
  X,
  Sparkles,
  Search,
  Compass,
  Shield,
  LogOut,
  ChevronDown,
  Loader2,
} from 'lucide-react';
import {
  ApiError,
  reconcileEnvironment,
  bdpApi,
  getActiveEnvironment,
  isAbortError,
  setUnauthorizedHandler,
  switchEnvironmentContext,
} from './api/client';
import type {
  AuthUser,
  ClusterItem,
  ComponentHealthReport,
  ComputeJob,
  DatasourceAsset,
  EnvironmentItem,
  FeatureMeta,
  OpsProviderInfo,
} from './types/api';
import { ToastContainer, type ToastMessage } from './components/Toast';
import { ThemeToggle } from './components/ThemeToggle';
import { CommandPalette } from './components/CommandPalette';
import { useModalBehavior } from './hooks/useModalBehavior';
import { ClusterOpsPage } from './pages/ClusterOpsPage';
const DatasourcesPage = React.lazy(() => import('./pages/DatasourcesPage').then(mod => ({default: mod.DatasourcesPage})));
const ComputeJobsPage = React.lazy(() => import('./pages/ComputeJobsPage').then(mod => ({default: mod.ComputeJobsPage})));
const FeatureStudioPage = React.lazy(() => import('./pages/FeatureStudioPage').then(mod => ({default: mod.FeatureStudioPage})));
const DataExplorerPage = React.lazy(() => import('./pages/explorer/DataExplorerPage').then(mod => ({default: mod.DataExplorerPage})));
const AdminPage = React.lazy(() => import('./pages/AdminPage').then(mod => ({default: mod.AdminPage})));
import { LoginPage } from './pages/LoginPage';
import { LOCALE_OPTIONS, useI18n, type Locale, type TranslationKey } from './i18n/I18nContext';
import { isLocalBrowserHost } from './utils/network';

const OfflinePage = React.lazy(() => import('./pages/offline/OfflinePage'));

export type NavModule = 'scheduler' | 'ops' | 'datasources' | 'jobs' | 'features' | 'explorer' | 'admin';

const SIDEBAR_STORAGE_KEY = 'bdp-sidebar-collapsed';

const PATH_TO_NAV: Array<{ prefix: string; nav: NavModule }> = [
  { prefix: '/offline-tasks', nav: 'scheduler' },
  { prefix: '/admin', nav: 'admin' },
  { prefix: '/datasources', nav: 'datasources' },
  { prefix: '/jobs', nav: 'jobs' },
  { prefix: '/features', nav: 'features' },
  { prefix: '/explorer', nav: 'explorer' },
  { prefix: '/ops', nav: 'ops' },
];

function resolveNavFromPathname(pathname: string): NavModule {
  const clean = pathname || '/';
  for (const entry of PATH_TO_NAV) {
    if (clean === entry.prefix || clean.startsWith(`${entry.prefix}/`)) {
      return entry.nav;
    }
  }
  return 'ops';
}

interface ResourceLoadState {
  initialized: boolean;
  error: string | null;
}

type NavItemMeta = {
  id: NavModule;
  shortKey: TranslationKey;
  fullKey: TranslationKey;
  icon: React.FC<{ className?: string }>;
  accent: string;
};

/**
 * Strictly 5 primary items in the mobile floating bottom bar so 390x844 mobile layout NEVER overflows.
 */
const navPath = (id: NavModule) => id === 'scheduler' ? '/offline-tasks' : '/' + id;
const NAV_ITEMS: NavItemMeta[] = [
  { id: 'ops', shortKey: 'nav.ops', fullKey: 'nav.opsFull', icon: LayoutGrid, accent: 'from-sky-500 to-cyan-400' },
  { id: 'datasources', shortKey: 'nav.datasources', fullKey: 'nav.datasourcesFull', icon: Database, accent: 'from-emerald-500 to-teal-400' },
  { id: 'jobs', shortKey: 'nav.jobs', fullKey: 'nav.jobsFull', icon: Activity, accent: 'from-indigo-500 to-violet-400' },
  { id: 'scheduler', shortKey: 'nav.scheduler', fullKey: 'nav.schedulerFull', icon: Workflow, accent: 'from-cyan-600 to-blue-500' },
  { id: 'features', shortKey: 'nav.features', fullKey: 'nav.featuresFull', icon: SlidersHorizontal, accent: 'from-amber-500 to-orange-400' },
  { id: 'explorer', shortKey: 'nav.explorer', fullKey: 'nav.explorerFull', icon: Compass, accent: 'from-cyan-500 to-sky-400' },
];

const ADMIN_NAV_ITEM: NavItemMeta = {
  id: 'admin',
  shortKey: 'nav.admin',
  fullKey: 'nav.adminFull',
  icon: Shield,
  accent: 'from-violet-500 to-indigo-500',
};

export default function App() {
  const { locale, setLocale, t } = useI18n();

  // ==================== Authentication & Route State ====================
  const [currentUser, setCurrentUser] = useState<AuthUser | null>(null);
  const [authChecking, setAuthChecking] = useState<boolean>(true);
  const [isLoginRoute, setIsLoginRoute] = useState<boolean>(() => window.location.pathname === '/login');
  const [sessionExpiredNotice, setSessionExpiredNotice] = useState<boolean>(false);
  const [userMenuOpen, setUserMenuOpen] = useState<boolean>(false);
  const returnPathRef = useRef<string>(
    window.location.pathname && window.location.pathname !== '/login' ? window.location.pathname : '/ops',
  );
  const hadAuthenticatedUserRef = useRef<boolean>(false);

  // ==================== Global Environment & Anti-Race Epoch State ====================
  const [environments, setEnvironments] = useState<EnvironmentItem[]>([]);
  const [activeEnvCode, setActiveEnvCode] = useState<string>(() => getActiveEnvironment() || '');
  const [envReady, setEnvReady] = useState<boolean>(false);
  const envEpochRef = useRef<number>(0);
  const activeEnvId = useRef<number | null>(null);
  const [envGeneration, setEnvGeneration] = useState(0);

  const [activeNav, setActiveNav] = useState<NavModule>(() => resolveNavFromPathname(window.location.pathname));
  const [sidebarCollapsed, setSidebarCollapsed] = useState<boolean>(() => {
    try {
      const previous=window.localStorage.getItem(SIDEBAR_STORAGE_KEY);
      return previous===null ? window.innerWidth < 1500 : previous==='1';
    } catch {
      return false;
    }
  });
  // 工作區只在同一環境世代保留。登出、撤權及環境切換都會卸載內容。
  const assetFilters=useRef<import('./pages/DatasourcesPage').AssetFilters>();
  const [assetTarget,setAssetTarget]=useState<{code:string;generation:number}>();
  // App 分頁內記憶體。主動離開時清空，只有重新授權後的 Studio 可讀。
  const unsaved=useRef<import('./pages/offline/Studio').Recovery>();
  const [target,setTarget]=useState<{id:number;generation:number;source?:import('./pages/offline/model').Source}>();
  const [visited,setVisited]=useState<number>();
  useEffect(()=>{if(activeNav==='scheduler')setVisited(envGeneration);},[activeNav,envGeneration]);
  const [mobileDrawerOpen, setMobileDrawerOpen] = useState(false);
  const [commandOpen, setCommandOpen] = useState(false);

  const mobileDrawerRef = useModalBehavior(mobileDrawerOpen, () => setMobileDrawerOpen(false));

  // Close user menu popover when clicking outside
  useEffect(() => {
    if (!userMenuOpen) return;
    const onDocClick = () => setUserMenuOpen(false);
    window.addEventListener('click', onDocClick);
    return () => window.removeEventListener('click', onDocClick);
  }, [userMenuOpen]);

  const [toasts, setToasts] = useState<ToastMessage[]>([]);

  const notify = useCallback((type: 'success' | 'error' | 'info', title: string, detail?: string) => {
    const id = `${Date.now()}-${Math.random().toString(36).slice(2, 7)}`;
    const duration = type === 'error' ? 8000 : 4000;
    setToasts((prev) => [...prev, { id, type, title, detail }].slice(-4));
    setTimeout(() => {
      setToasts((prev) => prev.filter((item) => item.id !== id));
    }, duration);
  }, []);

  const navigate = useCallback((id: NavModule) => {
    // 只有使用者主動導航才可取消。撤權及會話失效不能被未儲存提示攔截。
    // 同環境切頁會保留 Studio。登出與切換環境仍由各自的離開檢查保護。
    if(id!=='datasources') setAssetTarget(undefined);
    setActiveNav(id);
    setIsLoginRoute(false);
    const targetPath = navPath(id);
    returnPathRef.current = targetPath;
    if (window.location.pathname !== targetPath) {
      window.history.pushState({ nav: id }, '', targetPath);
    }
  }, [activeNav]);

  const transitionToLogin = useCallback((expired = false) => {
    if(!expired) unsaved.current=undefined;
    const curPath = window.location.pathname;
    if (curPath && curPath !== '/login') {
      returnPathRef.current = curPath;
    }
    envEpochRef.current += 1;
    switchEnvironmentContext(getActiveEnvironment() ?? '');
    setCurrentUser(null);
    setEnvironments([]);
    activeEnvId.current = null;
    setEnvReady(false);
    setUserMenuOpen(false);
    setMobileDrawerOpen(false);
    setIsLoginRoute(true);
    if (expired) {
      setSessionExpiredNotice(true);
    }
    if (window.location.pathname !== '/login') {
      window.history.pushState({ login: true }, '', '/login');
    }
  }, []);

  // Register global HTTP 401 handler
  useEffect(() => {
    setUnauthorizedHandler(() => {
      transitionToLogin(hadAuthenticatedUserRef.current);
    });
    return () => setUnauthorizedHandler(null);
  }, [transitionToLogin]);

  // Bootstrap current authenticated session via GET /api/v1/auth/me
  useEffect(() => {
    let mounted = true;
    (async () => {
      try {
        const me = await bdpApi.session();
        if (!mounted) return;
        hadAuthenticatedUserRef.current = true;
        setCurrentUser(me);
        setSessionExpiredNotice(false);
        if (window.location.pathname === '/login') {
          const restored = resolveNavFromPathname(returnPathRef.current);
          setActiveNav(restored);
          setIsLoginRoute(false);
          window.history.replaceState({ nav: restored }, '', navPath(restored));
        } else {
          setIsLoginRoute(false);
        }
      } catch (err) {
        if (!mounted) return;
        if (err instanceof ApiError && err.status === 401) {
          transitionToLogin(false);
        } else {
          transitionToLogin(false);
        }
      } finally {
        if (mounted) {
          setAuthChecking(false);
        }
      }
    })();
    return () => {
      mounted = false;
    };
  }, [transitionToLogin]);

  const toggleSidebar = useCallback(() => {
    setSidebarCollapsed((prev) => {
      const next = !prev;
      try {
        window.localStorage.setItem(SIDEBAR_STORAGE_KEY, next ? '1' : '0');
      } catch {
        // ignore storage errors
      }
      return next;
    });
  }, []);

  useEffect(() => {
    const onPopState = () => {
      if (window.location.pathname === '/login') {
        setIsLoginRoute(true);
      } else {
        setIsLoginRoute(false);
        setActiveNav(resolveNavFromPathname(window.location.pathname));
      }
    };
    window.addEventListener('popstate', onPopState);
    return () => window.removeEventListener('popstate', onPopState);
  }, []);

  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'k' && currentUser) {
        e.preventDefault();
        setCommandOpen((prev) => !prev);
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [currentUser]);

  // ==================== Environment-Scoped Data States ====================
  const [components, setComponents] = useState<ComponentHealthReport[]>([]);
  const [providers, setProviders] = useState<OpsProviderInfo[]>([]);
  const [clusters, setClusters] = useState<ClusterItem[]>([]);
  const [datasources, setDatasources] = useState<DatasourceAsset[]>([]);
  const [jobs, setJobs] = useState<ComputeJob[]>([]);
  const [features, setFeatures] = useState<FeatureMeta[]>([]);

  const [loadingOps, setLoadingOps] = useState(false);
  const [probingAllOps, setProbingAllOps] = useState(false);
  const [opsInitialized, setOpsInitialized] = useState(false);
  const [opsError, setOpsError] = useState<string | null>(null);
  const [lastOpsUpdatedAt, setLastOpsUpdatedAt] = useState<number | null>(null);
  const [loadState, setLoadState] = useState<{
    datasources: ResourceLoadState;
    jobs: ResourceLoadState;
    features: ResourceLoadState;
  }>({
    datasources: { initialized: false, error: null },
    jobs: { initialized: false, error: null },
    features: { initialized: false, error: null },
  });

  const [autoRefresh, setAutoRefresh] = useState(true);

  const clearEnvironmentData = useCallback(() => {
    assetFilters.current=undefined;
    setAssetTarget(undefined);
    setTarget(undefined);
    setLoadingOps(false);
    setProbingAllOps(false);
    setComponents([]);
    setProviders([]);
    setClusters([]);
    setDatasources([]);
    setJobs([]);
    setFeatures([]);
    setOpsInitialized(false);
    setOpsError(null);
    setLastOpsUpdatedAt(null);
    setLoadState({
      datasources: { initialized: false, error: null },
      jobs: { initialized: false, error: null },
      features: { initialized: false, error: null },
    });
  }, []);

  // 變更權限時中止整批在途查詢。舊讀取即使已到達 JavaScript 也會因世代不同被捨棄。
  const invalidate = useCallback(() => {
    envEpochRef.current += 1;
    switchEnvironmentContext(getActiveEnvironment() ?? '');
    clearEnvironmentData();
    setEnvGeneration(value => value + 1);
    setToasts([]);
    setCommandOpen(false);
  }, [clearEnvironmentData]);
  const policy = useScopedPermissions(currentUser && (envReady || !activeEnvCode)
    ? [currentUser.id, activeEnvCode, envGeneration].join('/') : '', invalidate);
  const { grants } = policy;
  const draftScope=JSON.stringify([currentUser?.id,currentUser?.username,activeEnvId.current,activeEnvCode,[...grants].sort()]);
  useEffect(()=>{
    if(currentUser && envReady && !('pending' in policy) && !policy.error && unsaved.current?.scope!==draftScope)
      unsaved.current=undefined;
  },[policy,currentUser,envReady,draftScope]);
  const canProbe = canAct(grants, 'ops:components:probe');
  const refreshSequence = useRef(0);
  const applyEnvironment = useCallback((next: string, id: number | null) => {
    if (next !== (getActiveEnvironment() ?? '') || id !== activeEnvId.current) {
      activeEnvId.current = id;
      setEnvGeneration(value => value + 1);
      envEpochRef.current += 1;
      switchEnvironmentContext(next);
      clearEnvironmentData();
      setToasts([]);
      setCommandOpen(false);
      setActiveEnvCode(next);
    }
    setEnvReady(Boolean(next));
  }, [clearEnvironmentData]);

  const refreshEnvironments = useCallback(async () => {
    const sequence = ++refreshSequence.current;
    const epoch = envEpochRef.current;
    try {
      const envs = await bdpApi.listEnvironments();
      if (sequence !== refreshSequence.current || epoch !== envEpochRef.current) return;
      setEnvironments(envs);
      const next = reconcileEnvironment(envs, getActiveEnvironment());
      applyEnvironment(next, envs.find(env => env.envCode === next)?.id ?? null);
    } catch (err) {
      if (sequence !== refreshSequence.current || epoch !== envEpochRef.current || isAbortError(err)) return;
      notify('error', t('env.none'), err instanceof Error ? err.message : String(err));
    }
  }, [applyEnvironment, notify, t]);

  useEffect(() => {
    if (!currentUser) return;
    void refreshEnvironments();
    return () => { refreshSequence.current += 1; };
  }, [currentUser, refreshEnvironments]);

  const handleSwitchEnvironment = useCallback(
    (nextEnvCode: string) => {
      if (!nextEnvCode || nextEnvCode === activeEnvCode) return;
      const envMeta = environments.find((e) => e.envCode === nextEnvCode && e.status === 'ACTIVE');
      if (!envMeta || !window.dispatchEvent(new Event('bdp-before-leave',{cancelable:true}))) return;
      unsaved.current=undefined;
      applyEnvironment(nextEnvCode, envMeta.id);
      notify(
        'info',
        t('env.switchedToast', {
          name: envMeta?.envName || nextEnvCode,
          code: nextEnvCode,
        }),
      );
    },
    [activeEnvCode, applyEnvironment, environments, notify, t],
  );

  // Pure Read-Only Ops Refresh (safe for VIEWER & Auto-Refresh)
  const refreshOps = useCallback(async () => {
    if (!grants.has('ops:components:view')) return;
    const epoch = envEpochRef.current;
    setLoadingOps(true);
    try {
      const [comps, provs] = await Promise.all([
        bdpApi.inspectAllComponents(),
        bdpApi.listOpsProviders(),
      ]);
      if (epoch !== envEpochRef.current) return;
      setComponents(comps);
      setProviders(provs);
      setOpsError(null);
      setLastOpsUpdatedAt(Date.now());
    } catch (err) {
      if (isAbortError(err) || epoch !== envEpochRef.current) return;
      const msg = err instanceof Error ? err.message : String(err);
      setOpsError(msg);
      notify('error', t('ops.toastProbeFailed'), msg);
    } finally {
      if (epoch === envEpochRef.current) {
        setOpsInitialized(true);
        setLoadingOps(false);
      }
    }
  }, [notify, t, grants]);

  const refreshClusters = useCallback(async () => {
    if (!grants.has('admin:cluster:view')) return;
    const epoch = envEpochRef.current;
    try {
      const list = await bdpApi.listClusters();
      if (epoch !== envEpochRef.current) return;
      setClusters(list);
    } catch (err) {
      if (isAbortError(err) || epoch !== envEpochRef.current) return;
    }
  }, [grants]);

  const refreshDatasources = useCallback(async () => {
    if (!grants.has('datasources:datasource:view')) return;
    const epoch = envEpochRef.current;
    try {
      const list = await bdpApi.listDatasources();
      if (epoch !== envEpochRef.current) return;
      setDatasources(list);
      setLoadState((prev) => ({ ...prev, datasources: { initialized: true, error: null } }));
    } catch (err) {
      if (isAbortError(err) || epoch !== envEpochRef.current) return;
      const msg = err instanceof Error ? err.message : String(err);
      setLoadState((prev) => ({ ...prev, datasources: { initialized: true, error: msg } }));
    }
  }, [grants]);

  const refreshJobs = useCallback(async () => {
    if (!grants.has('jobs:job:view')) return;
    const epoch = envEpochRef.current;
    try {
      const list = await bdpApi.listJobs();
      if (epoch !== envEpochRef.current) return;
      setJobs(list);
      setLoadState((prev) => ({ ...prev, jobs: { initialized: true, error: null } }));
    } catch (err) {
      if (isAbortError(err) || epoch !== envEpochRef.current) return;
      const msg = err instanceof Error ? err.message : String(err);
      setLoadState((prev) => ({ ...prev, jobs: { initialized: true, error: msg } }));
    }
  }, [grants]);

  const refreshFeatures = useCallback(async () => {
    if (!grants.has('features:feature:view')) return;
    const epoch = envEpochRef.current;
    try {
      const list = await bdpApi.listFeatures();
      if (epoch !== envEpochRef.current) return;
      setFeatures(list);
      setLoadState((prev) => ({ ...prev, features: { initialized: true, error: null } }));
    } catch (err) {
      if (isAbortError(err) || epoch !== envEpochRef.current) return;
      const msg = err instanceof Error ? err.message : String(err);
      setLoadState((prev) => ({ ...prev, features: { initialized: true, error: msg } }));
    }
  }, [grants]);

  const refreshAll = useCallback(async () => {
    if (!currentUser || !envReady) return;
    await Promise.all([
      refreshOps(),
      refreshClusters(),
      refreshDatasources(),
      refreshJobs(),
      refreshFeatures(),
    ]);
  }, [currentUser, envReady, refreshOps, refreshClusters, refreshDatasources, refreshJobs, refreshFeatures]);

  useEffect(() => {
    if (!currentUser || !envReady || !activeEnvCode) return;
    refreshAll();
  }, [currentUser, envReady, activeEnvCode, envGeneration, refreshAll]);

  // Auto-Refresh strictly calls read-only GET /api/v1/ops/components and GET /api/v1/features
  useEffect(() => {
    if (!autoRefresh || !currentUser || !envReady) return;
    const timer = setInterval(() => {
      if (document.visibilityState !== 'visible') return;
      refreshOps();
      refreshFeatures();
    }, 10000);
    const onVisibilityChange = () => {
      if (document.visibilityState === 'visible') {
        refreshOps();
        refreshFeatures();
      }
    };
    document.addEventListener('visibilitychange', onVisibilityChange);
    return () => {
      clearInterval(timer);
      document.removeEventListener('visibilitychange', onVisibilityChange);
    };
  }, [autoRefresh, currentUser, envReady, refreshOps, refreshFeatures]);

  // Active Probe All (OPERATOR / ADMIN only -> POST /api/v1/ops/components/probe)
  const handleProbeAll = useCallback(async () => {
    if (!canProbe) return;
    const epoch = envEpochRef.current;
    setProbingAllOps(true);
    try {
      const comps = await bdpApi.probeAllComponents();
      if (epoch !== envEpochRef.current) return;
      setComponents(comps);
      setOpsError(null);
      setLastOpsUpdatedAt(Date.now());
      await refreshClusters();
    } catch (err) {
      if (isAbortError(err) || epoch !== envEpochRef.current) return;
      notify('error', t('ops.toastProbeFailed'), err instanceof Error ? err.message : String(err));
    } finally {
      if (epoch === envEpochRef.current) {
        setProbingAllOps(false);
      }
    }
  }, [canProbe, notify, refreshClusters, t]);

  // Active Probe Single Instance (OPERATOR / ADMIN only -> POST /api/v1/ops/components/{instanceCode}/probe)
  const handleProbeOne = async (code: string) => {
    if (!canProbe) return;
    const epoch = envEpochRef.current;
    try {
      const report = await bdpApi.probeComponent(code);
      if (epoch !== envEpochRef.current) return;
      setComponents((prev) => prev.map((c) => (c.instanceCode === code ? report : c)));
      setLastOpsUpdatedAt(Date.now());
      const statusText =
        report.status === 'UP'
          ? t('ops.statusUp')
          : report.status === 'DOWN'
            ? t('ops.statusDown')
            : report.status === 'DEGRADED'
              ? t('ops.statusDegraded')
              : t('ops.statusUnknown');
      notify(
        'info',
        t('ops.toastSingleOk', { name: report.displayName || report.instanceCode, status: statusText }),
        `${report.message} (${report.latencyMs} ms)`,
      );
      await refreshClusters();
    } catch (err) {
      if (isAbortError(err) || epoch !== envEpochRef.current) return;
      notify('error', t('ops.toastSingleFail', { code }), err instanceof Error ? err.message : String(err));
    }
  };

  const handleLoginSuccess = (user: AuthUser) => {
    hadAuthenticatedUserRef.current = true;
    envEpochRef.current += 1;
    clearEnvironmentData();
    if(unsaved.current && (unsaved.current.actor!==user.username || unsaved.current.id!==user.id))unsaved.current=undefined;
    setCurrentUser(user);
    setSessionExpiredNotice(false);
    setIsLoginRoute(false);
    const restoredNav = resolveNavFromPathname(returnPathRef.current);
    setActiveNav(restoredNav);
    const restoredPath = navPath(restoredNav);
    if (window.location.pathname !== restoredPath) {
      window.history.replaceState({ nav: restoredNav }, '', restoredPath);
    }
  };

  const handleLogout = async () => {
    if (!window.dispatchEvent(new Event('bdp-before-leave',{cancelable:true}))) return;
    unsaved.current=undefined;
    setUserMenuOpen(false);
    setMobileDrawerOpen(false);
    try {
      await bdpApi.logout();
    } catch {
      // ignore logout error, proceed to clear local state
    }
    hadAuthenticatedUserRef.current = false;
    envEpochRef.current += 1;
    clearEnvironmentData();
    returnPathRef.current = '/ops';
    transitionToLogin(false);
    notify('info', t('auth.signedOutToast'));
  };

  const isAdmin = mayOpen(grants, 'admin');
  const sidebarNavItems = [...NAV_ITEMS, ADMIN_NAV_ITEM].filter(menu => mayOpen(grants, menu.id));

  const upCount = components.filter((c) => c.status === 'UP').length;
  const totalComponents = components.length;
  const runningJobs = jobs.filter(
    (j) =>
      j.status === 'RUNNING' ||
      j.status === 'REPLAYING' ||
      j.status === 'WARMING_UP' ||
      j.attemptStatus === 'RUNNING' ||
      j.attemptStatus === 'REPLAYING' ||
      j.attemptStatus === 'WARMING_UP',
  ).length;
  const onlineFeatures = features.filter((f) => f.status === 1 || f.lifecycleStage === 'ONLINE').length;
  const isLocal = isLocalBrowserHost();
  const healthRatio = totalComponents > 0 ? Math.round((upCount / totalComponents) * 100) : 0;

  const activeNavMeta =
    activeNav === 'admin' ? ADMIN_NAV_ITEM : NAV_ITEMS.find((n) => n.id === activeNav) || NAV_ITEMS[0];

  useEffect(() => {
    if (!currentUser || isLoginRoute) {
      document.title = `${t('auth.signInTitle')} · ${t('app.documentTitle')}`;
    } else {
      document.title = `${t(activeNavMeta.fullKey)} [${activeEnvCode || t('env.none')}] · ${t('app.documentTitle')}`;
    }
  }, [activeNavMeta.fullKey, activeEnvCode, currentUser, isLoginRoute, t]);

  // Initial Auth Loading Screen
  if (authChecking) {
    return (
      <div className="min-h-screen app-canvas flex items-center justify-center text-slate-600 dark:text-slate-300">
        <div className="surface-card rounded-2xl px-6 py-4 flex items-center gap-3 shadow-lg">
          <Loader2 className="w-5 h-5 text-sky-500 animate-spin" />
          <span className="text-sm font-medium">{t('common.loading')}</span>
        </div>
      </div>
    );
  }

  // Unauthenticated or /login Route -> Render Enterprise LoginPage
  if (!currentUser || isLoginRoute) {
    return (
      <>
        <LoginPage
          sessionExpiredNotice={sessionExpiredNotice}
          onLoginSuccess={handleLoginSuccess}
        />
        <ToastContainer
          toasts={toasts}
          onDismiss={(id) => setToasts((prev) => prev.filter((item) => item.id !== id))}
        />
      </>
    );
  }

  const statusToneClass = opsError
    ? 'text-amber-600 dark:text-amber-300'
    : totalComponents === 0
      ? 'text-slate-500 dark:text-slate-400'
      : upCount === totalComponents
        ? 'text-emerald-600 dark:text-emerald-400'
        : 'text-amber-600 dark:text-amber-300';

  const getBadgeForNav = (id: NavModule) =>
    id === 'ops'
      ? `${upCount}/${totalComponents}`
      : id === 'datasources'
        ? String(datasources.length)
        : id === 'jobs'
          ? String(runningJobs)
          : id === 'features'
            ? String(features.length)
            : id === 'admin'
              ? String(clusters.length)
              : id === 'scheduler' ? 'DAG' : 'SQL';

  const clusterDotClass = opsError
    ? 'bg-amber-400'
    : totalComponents === 0
      ? 'bg-slate-400'
      : upCount === totalComponents
        ? 'bg-emerald-500 dark:bg-emerald-400'
        : 'bg-amber-500';

  const roleBadgeCls =
    currentUser.role === 'ADMIN'
      ? 'bg-violet-50 text-violet-700 border-violet-200 dark:bg-violet-500/20 dark:text-violet-300 dark:border-violet-500/35'
      : currentUser.role === 'OPERATOR'
        ? 'bg-sky-50 text-sky-700 border-sky-200 dark:bg-sky-500/20 dark:text-cyan-300 dark:border-sky-500/35'
        : 'bg-slate-100 text-slate-700 border-slate-200 dark:bg-slate-800 dark:text-slate-300 dark:border-slate-700';

  const selectableEnvs = environments.filter((e) => e.status === 'ACTIVE' || e.envCode === activeEnvCode);

  return (
    <PermissionContext.Provider value={grants}>
    <div className="min-h-screen flex app-canvas text-slate-900 dark:text-slate-100 overflow-x-clip">
      {/* Tablet & Desktop Frosted Glass Sidebar (hidden on mobile < 768px) */}
      <aside
        className={`hidden md:flex shrink-0 flex-col justify-between border-r border-slate-200/80 dark:border-slate-800/80 bg-white/80 dark:bg-[#0a101e]/85 backdrop-blur-xl transition-all duration-200 sticky top-0 h-screen overflow-y-auto z-30 ${
          sidebarCollapsed ? 'w-[64px]' : 'w-[216px]'
        }`}
      >
        <div>
          {/* Brand Header */}
          <div
            className={`h-16 border-b border-slate-200/80 dark:border-slate-800/80 flex items-center ${
              sidebarCollapsed ? 'justify-center px-2' : 'justify-between px-4'
            }`}
          >
            {!sidebarCollapsed && (
              <div className="flex items-center gap-3 min-w-0">
                <span className="w-9 h-9 rounded-xl bg-gradient-to-br from-sky-500 via-indigo-500 to-cyan-400 flex items-center justify-center text-white shadow-md shadow-sky-500/25 shrink-0">
                  <Layers className="w-5 h-5" />
                </span>
                <div className="min-w-0">
                  <div className="text-[15px] font-bold tracking-tight text-slate-900 dark:text-white truncate">
                    {t('app.title')}
                  </div>
                  <div className="text-[9.5px] font-mono uppercase tracking-[0.04em] text-sky-600 dark:text-cyan-400 truncate">
                    {t('app.subtitle')}
                  </div>
                </div>
              </div>
            )}
            <button
              type="button"
              onClick={toggleSidebar}
              aria-label={sidebarCollapsed ? t('app.expandSidebar') : t('app.collapseSidebar')}
              title={sidebarCollapsed ? t('app.expandSidebar') : t('app.collapseSidebar')}
              className="w-9 h-9 rounded-xl text-slate-500 hover:text-slate-900 hover:bg-slate-100 dark:text-slate-400 dark:hover:text-white dark:hover:bg-slate-800/80 flex items-center justify-center transition shrink-0"
            >
              {sidebarCollapsed ? <PanelLeftOpen className="w-4 h-4" /> : <PanelLeftClose className="w-4 h-4" />}
            </button>
          </div>

          {/* Primary + Admin Nav */}
          <nav className="p-3 space-y-1.5" aria-label="Main navigation">
            {sidebarNavItems.map((item) => {
              const Icon = item.icon;
              const active = activeNav === item.id;
              const badge = getBadgeForNav(item.id);

              return (
                <button
                  key={item.id}
                  type="button"
                  onClick={() => navigate(item.id)}
                  title={t(item.fullKey)}
                  data-testid={`sidebar-nav-${item.id}`}
                  aria-current={active ? 'page' : undefined}
                  className={`relative w-full min-h-[44px] flex items-center rounded-xl transition-all duration-150 ${
                    sidebarCollapsed ? 'justify-center px-0' : 'gap-3 px-3'
                  } ${
                    active
                      ? 'bg-gradient-to-r from-sky-500/15 via-indigo-500/10 to-transparent text-sky-700 dark:text-cyan-300 border border-sky-300/60 dark:border-cyan-500/30 shadow-sm'
                      : 'text-slate-600 hover:text-slate-900 hover:bg-slate-100/80 dark:text-slate-400 dark:hover:text-slate-100 dark:hover:bg-slate-800/60 border border-transparent'
                  }`}
                >
                  {active && (
                    <span
                      className={`absolute left-0 top-2 bottom-2 w-1 rounded-r-full bg-gradient-to-b ${item.accent}`}
                    />
                  )}
                  <span
                    className={`w-8 h-8 rounded-lg flex items-center justify-center shrink-0 transition ${
                      active
                        ? `bg-gradient-to-br ${item.accent} text-white shadow-sm`
                        : 'bg-slate-100 text-slate-500 dark:bg-slate-800/80 dark:text-slate-400'
                    }`}
                  >
                    <Icon className="w-4 h-4" />
                  </span>
                  {!sidebarCollapsed && (
                    <>
                      <span className="flex-1 text-left text-sm font-medium truncate">{t(item.fullKey)}</span>
                      <span
                        className={`text-xs font-mono tabular-nums px-2 py-0.5 rounded-full ${
                          active
                            ? 'bg-sky-100 text-sky-700 dark:bg-cyan-500/20 dark:text-cyan-200 font-semibold'
                            : 'bg-slate-100 text-slate-600 dark:bg-slate-800 dark:text-slate-400'
                        }`}
                      >
                        {badge}
                      </span>
                    </>
                  )}
                </button>
              );
            })}
          </nav>
        </div>

        {/* Bottom Runtime Summary */}
        {!sidebarCollapsed && (
          <div className="p-3.5 border-t border-slate-200/80 dark:border-slate-800/80">
            <div className="rounded-2xl bg-slate-50/90 dark:bg-slate-900/80 border border-slate-200/80 dark:border-slate-800 p-3.5 space-y-2.5">
              <div className="flex items-center justify-between text-xs">
                <span className="font-medium text-slate-600 dark:text-slate-400">{t('app.engineBase')}</span>
                <span className={`inline-flex items-center gap-1.5 font-semibold tabular-nums ${statusToneClass}`}>
                  <span className="relative flex h-2 w-2">
                    <span className={`animate-ping absolute inline-flex h-full w-full rounded-full opacity-60 ${clusterDotClass}`} />
                    <span className={`relative inline-flex rounded-full h-2 w-2 ${clusterDotClass}`} />
                  </span>
                  {totalComponents === 0
                    ? t('ops.unconfiguredShort')
                    : t('app.onlineSummary', { up: upCount, total: totalComponents })}
                </span>
              </div>
              <div className="h-1.5 rounded-full bg-slate-200 dark:bg-slate-800 overflow-hidden">
                <div
                  className="h-full rounded-full bg-gradient-to-r from-sky-500 via-indigo-500 to-emerald-400 transition-all duration-500"
                  style={{ width: `${totalComponents > 0 ? healthRatio : 0}%` }}
                />
              </div>
              <div className="text-[11px] font-mono text-slate-500 dark:text-slate-400 truncate">
                env:{activeEnvCode || t('env.none')} · Kafka · HBase · Flink · Doris
              </div>
            </div>
          </div>
        )}
      </aside>

      {/* Main Column */}
      <div className="flex-1 flex flex-col min-w-0">
        {/* Sticky Glass Top Header (Desktop + Mobile 390px Safe) */}
        <header className="shrink-0 h-14 md:h-16 px-2.5 sm:px-4 md:px-6 border-b border-slate-200/80 dark:border-slate-800/80 bg-white/80 dark:bg-[#080d1a]/80 backdrop-blur-xl flex items-center justify-between gap-1.5 sm:gap-2 sticky top-0 z-30">
          {/* Left: Brand + Active Module on Mobile; Page Title on Desktop */}
          <div className="flex items-center gap-2 min-w-0">
            <div className="flex md:hidden items-center gap-2 min-w-0">
              <span className="hidden sm:flex w-8 h-8 rounded-xl bg-gradient-to-br from-sky-500 via-indigo-500 to-cyan-400 items-center justify-center text-white shadow-sm shrink-0">
                <Layers className="w-4 h-4" />
              </span>
              <div className="min-w-0">
                <div className="flex items-center gap-1.5">
                  <span className="text-sm font-bold text-slate-900 dark:text-white truncate">
                    {t(activeNavMeta.shortKey)}
                  </span>
                  <span className={`w-2 h-2 rounded-full shrink-0 ${clusterDotClass}`} />
                </div>
                <div className="text-[10px] font-mono text-sky-600 dark:text-cyan-400 leading-none truncate">
                  {activeEnvCode || t('env.none')}
                </div>
              </div>
            </div>

            <div className="hidden md:flex items-center gap-3 min-w-0">
              <span
                className={`w-8 h-8 rounded-xl bg-gradient-to-br ${activeNavMeta.accent} text-white flex items-center justify-center shadow-sm shrink-0`}
              >
                <activeNavMeta.icon className="w-4 h-4" />
              </span>
              <div className="min-w-0">
                <div className="text-[15px] font-bold text-slate-900 dark:text-white truncate leading-tight">
                  {t(activeNavMeta.fullKey)}
                </div>
              </div>
            </div>
          </div>

          {/* Right Controls: Environment Switcher, Network, Ctrl+K, Theme, Locale, Refresh, User Menu / Mobile Menu */}
          <div className="flex items-center gap-1.5 sm:gap-2 shrink-0">
            {/* Global Environment Switcher Pill */}
            <label className="relative inline-flex items-center">
              <span className="w-2 h-2 rounded-full bg-emerald-500 pointer-events-none absolute left-2.5" />
              <select
                aria-label={t('env.selectAria')}
                data-testid="header-env-switcher"
                value={activeEnvCode}
                onChange={(e) => handleSwitchEnvironment(e.target.value)}
                className="min-h-[36px] sm:min-h-[38px] max-w-[92px] sm:max-w-[124px] xl:max-w-[180px] pl-6 pr-2 sm:pr-6 py-1 rounded-xl bg-emerald-50/90 hover:bg-emerald-100/80 dark:bg-emerald-950/85 dark:hover:bg-emerald-900/75 border border-emerald-300/80 dark:border-emerald-500/40 text-xs font-mono font-semibold text-emerald-900 dark:text-emerald-200 focus:outline-none focus:ring-2 focus:ring-emerald-500/30 cursor-pointer truncate"
              >
                {selectableEnvs.length > 0 ? (
                  selectableEnvs.map((env) => (
                    <option
                      key={env.envCode}
                      value={env.envCode}
                      className="bg-white dark:bg-slate-900 text-slate-900 dark:text-slate-100"
                    >
                      {env.envCode} · {env.envName}
                    </option>
                  ))
                ) : (
                  <option value={activeEnvCode} className="bg-white dark:bg-slate-900">
                    {activeEnvCode || t('env.none')}
                  </option>
                )}
              </select>
            </label>

            <div className="hidden 2xl:inline-flex items-center gap-1.5 text-xs text-slate-600 dark:text-slate-300 px-2.5 py-1.5 rounded-full bg-slate-100/90 dark:bg-slate-800/80 border border-slate-200/80 dark:border-slate-700/80">
              <Lock className="w-3.5 h-3.5 text-emerald-600 dark:text-emerald-400" />
              <span>{isLocal ? t('app.localHost') : t('app.privateNetwork')}</span>
            </div>

            {/* Command Palette Trigger (Ctrl+K) */}
            <button
              type="button"
              onClick={() => setCommandOpen(true)}
              aria-label={t('cmd.open')}
              data-testid="command-palette-btn"
              className="hidden lg:inline-flex min-h-[38px] items-center gap-2 px-2.5 rounded-xl bg-white/90 hover:bg-slate-50 dark:bg-slate-800/90 dark:hover:bg-slate-700/80 border border-slate-200 dark:border-slate-700 text-xs text-slate-500 dark:text-slate-400 transition shadow-sm"
            >
              <Search className="w-3.5 h-3.5" />
              <kbd className="font-mono text-[10px] px-1.5 py-0.5 rounded bg-slate-100 text-slate-600 border border-slate-200 dark:bg-slate-900 dark:text-slate-300 dark:border-slate-700">
                Ctrl K
              </kbd>
            </button>

            {/* Day / Night Segmented Pill Toggle */}
            <ThemeToggle compact className="xl:hidden" />
            <ThemeToggle className="hidden xl:inline-flex" />

            {/* Global 4-Language Switcher (Desktop/Tablet inline; also inside Mobile Drawer) */}
            <label className="relative hidden md:inline-flex items-center">
              <Globe className="w-3.5 h-3.5 text-slate-500 dark:text-slate-400 pointer-events-none absolute left-2.5" />
              <select
                aria-label={t('app.language')}
                data-testid="locale-selector"
                value={locale}
                onChange={(e) => setLocale(e.target.value as Locale)}
                className="min-h-[38px] pl-8 pr-2.5 py-1 rounded-xl bg-white/90 hover:bg-slate-50 dark:bg-slate-800/90 dark:hover:bg-slate-800 border border-slate-200 dark:border-slate-700 text-xs text-slate-800 dark:text-slate-100 focus:outline-none focus:ring-2 focus:ring-sky-500/30 cursor-pointer"
              >
                {LOCALE_OPTIONS.map((opt) => (
                  <option key={opt.code} value={opt.code} className="bg-white dark:bg-slate-900 text-slate-900 dark:text-slate-100">
                    {opt.label}
                  </option>
                ))}
              </select>
            </label>

            {/* Sync Button (Pure Read-Only GETs) */}
            <button
              type="button"
              onClick={refreshAll}
              disabled={loadingOps}
              aria-label={t('app.sync')}
              data-testid="header-refresh-btn"
              className="min-h-[36px] min-w-[36px] sm:min-h-[38px] sm:px-3 rounded-xl bg-white/90 hover:bg-slate-50 dark:bg-slate-800/90 dark:hover:bg-slate-700/80 border border-slate-200 dark:border-slate-700 text-sky-600 dark:text-cyan-300 inline-flex items-center justify-center gap-1.5 text-sm font-medium transition disabled:opacity-60 shadow-sm"
            >
              <RefreshCw className={`w-4 h-4 ${loadingOps ? 'animate-spin' : ''}`} />
              <span className="hidden xl:inline">{loadingOps ? t('app.syncing') : t('app.sync')}</span>
            </button>

            {/* Desktop User Menu Popover (>= md) */}
            <div className="relative hidden md:block" onClick={(e) => e.stopPropagation()}>
              <button
                type="button"
                onClick={() => setUserMenuOpen((v) => !v)}
                data-testid="header-user-menu-btn"
                aria-expanded={userMenuOpen}
                aria-haspopup="menu"
                className="min-h-[38px] px-2.5 rounded-xl bg-white/90 hover:bg-slate-50 dark:bg-slate-800/90 dark:hover:bg-slate-700/80 border border-slate-200 dark:border-slate-700 inline-flex items-center gap-2 text-xs transition shadow-sm"
              >
                <span className="w-6 h-6 rounded-lg bg-gradient-to-br from-sky-500 to-indigo-500 text-white font-bold flex items-center justify-center text-[11px] shrink-0">
                  {(currentUser.displayName || currentUser.username || 'U').slice(0, 1).toUpperCase()}
                </span>
                <span className="font-semibold text-slate-800 dark:text-slate-100 max-w-[96px] truncate hidden xl:inline">
                  {currentUser.displayName || currentUser.username}
                </span>
                <span className={`hidden lg:inline px-1.5 py-0.5 rounded-md text-[10px] font-mono font-bold border ${roleBadgeCls}`}>
                  {currentUser.role}
                </span>
                <ChevronDown className="w-3.5 h-3.5 text-slate-400" />
              </button>

              {userMenuOpen && (
                <div
                  role="menu"
                  data-testid="header-user-menu-popover"
                  className="absolute right-0 mt-1.5 w-60 rounded-2xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-700 shadow-2xl p-2 z-40 space-y-1.5"
                >
                  <div className="px-3 py-2 border-b border-slate-200/80 dark:border-slate-800 space-y-1">
                    <div className="text-sm font-bold text-slate-900 dark:text-white truncate">
                      {currentUser.displayName}
                    </div>
                    <div className="text-xs font-mono text-slate-500 dark:text-slate-400 truncate">
                      @{currentUser.username}
                    </div>
                    <div className="pt-1">
                      <span className={`inline-block px-2 py-0.5 rounded-full text-[11px] font-mono font-semibold border ${roleBadgeCls}`}>
                        {currentUser.role}
                      </span>
                    </div>
                  </div>

                  {isAdmin && (
                    <button
                      type="button"
                      role="menuitem"
                      onClick={() => {
                        setUserMenuOpen(false);
                        navigate('admin');
                      }}
                      className="w-full min-h-[38px] px-3 rounded-xl text-xs font-medium text-slate-700 dark:text-slate-200 hover:bg-slate-100 dark:hover:bg-slate-800 flex items-center gap-2 transition"
                    >
                      <Shield className="w-4 h-4 text-violet-500" />
                      <span>{t('nav.adminFull')}</span>
                    </button>
                  )}

                  {currentUser.authEnabled !== false && (
                    <button
                      type="button"
                      role="menuitem"
                      onClick={handleLogout}
                      data-testid="header-logout-btn"
                      className="w-full min-h-[38px] px-3 rounded-xl text-xs font-semibold text-rose-600 dark:text-rose-300 hover:bg-rose-50 dark:hover:bg-rose-500/15 flex items-center gap-2 transition"
                    >
                      <LogOut className="w-4 h-4" />
                      <span>{t('auth.signOutBtn')}</span>
                    </button>
                  )}
                </div>
              )}
            </div>

            {/* Mobile Slide-Over Menu Button (< md) */}
            <button
              type="button"
              onClick={() => setMobileDrawerOpen(true)}
              aria-label={t('app.menu')}
              data-testid="mobile-menu-btn"
              className="md:hidden min-h-[36px] min-w-[36px] rounded-xl bg-white/90 hover:bg-slate-50 dark:bg-slate-800/90 border border-slate-200 dark:border-slate-700 text-slate-700 dark:text-slate-200 inline-flex items-center justify-center transition shadow-sm"
            >
              <Menu className="w-4 h-4" />
            </button>
          </div>
        </header>

        {/* Main Page Workspace (keyed by activeEnvCode to cleanly reset selections on env switch) */}
        <main key={envGeneration} className="flex-1 w-full max-w-[1680px] mx-auto px-3.5 sm:px-5 md:px-6 pt-4 md:pt-6 pb-24 md:pb-10 min-w-0">
          {'pending' in policy ? (
            <div role="status" className="p-6 text-sm">{t('common.loading')}</div>
          ) : policy.error ? (
            <button className="p-4" onClick={invalidate}>{t('common.loadFailed')} · {t('common.retry')}<span className="block text-xs">{t('ux.stay')}</span></button>
          ) : !mayOpen(grants, activeNav) ? (
            <section className="surface-card mx-auto my-10 max-w-xl rounded-2xl p-8 text-center" role="alert">
              <Lock className="mx-auto mb-4 text-amber-500"/>
              <h1 className="font-bold text-xl">403 · {t(activeNavMeta.fullKey)}</h1>
              <p className="mt-2 text-sm">{t('perm.denied')}</p>
              {sidebarNavItems[0] && <button className="mt-4 text-sky-600" onClick={() => navigate(sidebarNavItems[0].id)}>
                {t(sidebarNavItems[0].fullKey)} →
              </button>}
            </section>
          ) : !envReady && activeNav !== 'admin' ? (
            <button className="p-4" onClick={refreshEnvironments}>{t('env.none')} · {t('common.refresh')}</button>
          ) : <React.Suspense fallback={<p role="status">{t('common.loading')}</p>}>
          {(activeNav === 'scheduler' || visited===envGeneration) && mayOpen(grants,'scheduler') && (
            <div hidden={activeNav!=='scheduler'}>
              <React.Suspense fallback={<p>{t('common.loading')}</p>}>
                <OfflinePage recovery={unsaved} scope={draftScope} integrate={mayOpen(grants,'jobs')?()=>navigate('jobs'):undefined} find={()=>setCommandOpen(true)} user={currentUser} env={activeEnvCode} datasources={datasources}
                  target={target?.generation===envGeneration?target:undefined} />
              </React.Suspense>
            </div>
          )}
          {activeNav === 'ops' && (
            <ClusterOpsPage
              assets={mayOpen(grants,'datasources')?datasources:[]}
              onAsset={code=>{setAssetTarget({code,generation:envGeneration});navigate('datasources');}}
              develop={mayOpen(grants,'scheduler') && grants.has('scheduler:task:view')?()=>navigate('scheduler'):undefined}
              key={`ops-${activeEnvCode}`}
              components={components}
              providers={providers}
              clusters={clusters}
              jobs={jobs}
              stats={{
                datasources: datasources.length,
                runningJobs,
                onlineFeatures,
              }}
              canProbe={canProbe}
              loading={loadingOps}
              probingAll={probingAllOps}
              initialized={opsInitialized}
              loadError={opsError}
              lastUpdatedAt={lastOpsUpdatedAt}
              autoRefresh={autoRefresh}
              onToggleAutoRefresh={() => setAutoRefresh((v) => !v)}
              onRefreshAll={refreshOps}
              onProbeAll={handleProbeAll}
              onInspectOne={handleProbeOne}
              onNavigate={navigate}
            />
          )}

          {activeNav === 'datasources' && (
            <DatasourcesPage filters={assetFilters}
              environment={activeEnvCode}
              develop={mayOpen(grants,'scheduler') && grants.has('tab:scheduler:task') && grants.has('scheduler:task:view') && canAct(grants,'scheduler:task:create')
                ? source=>{setTarget({id:0,generation:envGeneration,source});navigate('scheduler');} : undefined}
              target={assetTarget?.generation===envGeneration?assetTarget:undefined}
              key={`ds-${activeEnvCode}`}
              datasources={datasources}
              clusters={clusters}
              userRole={currentUser.role}
              initialized={loadState.datasources.initialized}
              loadError={loadState.datasources.error}
              onRefresh={refreshDatasources}
              onNotify={notify}
            />
          )}

          {activeNav === 'jobs' && mayOpen(grants,'scheduler') && <div className="flex gap-3 items-center flex-wrap mb-3">
            <button className="bd-btn" onClick={()=>navigate('scheduler')}>← {t('nav.schedulerFull')}</button>
            <strong className="text-sm">{t('ux.integrate')}</strong>
            <span className="text-xs">{t('ux.flow')}</span>
            {mayOpen(grants,'features') && <button className="bd-btn" onClick={()=>navigate('features')}>{t('nav.featuresFull')} →</button>}</div>}
          {activeNav === 'jobs' && (
            <ComputeJobsPage
              key={`jobs-${activeEnvCode}`}
              jobs={jobs}
              datasources={datasources}
              clusters={clusters}
              userRole={currentUser.role}
              initialized={loadState.jobs.initialized}
              loadError={loadState.jobs.error}
              onRefresh={refreshJobs}
              onNotify={notify}
            />
          )}

          {activeNav === 'features' && (
            <FeatureStudioPage
              key={`feat-${activeEnvCode}`}
              datasources={datasources}
              jobs={jobs}
              features={features}
              userRole={currentUser.role}
              initialized={loadState.features.initialized}
              loadError={loadState.features.error}
              onRefreshFeatures={refreshFeatures}
              onNotify={notify}
            />
          )}

          {activeNav === 'explorer' && (
            <DataExplorerPage
              key={`exp-${activeEnvCode}`}
              userRole={currentUser.role}
              onNotify={notify}
            />
          )}

          {activeNav === 'admin' && (
            <AdminPage
              key={`admin-${activeEnvCode}`}
              currentUser={currentUser}
              environments={environments}
              activeEnvCode={activeEnvCode}
              clusters={clusters}
              onSwitchEnvironment={handleSwitchEnvironment}
              onRefreshEnvironments={refreshEnvironments}
              onRefreshClusters={refreshClusters}
              onRefreshOps={refreshOps}
              onNavigate={navigate}
              onNotify={notify}
            />
          )}
          </React.Suspense>}
        </main>
      </div>

      {/* Mobile Floating Glass Bottom Tab Bar (< 768px — strictly 5 items!) */}
      <nav
        aria-label="Mobile bottom navigation"
        data-testid="mobile-bottom-nav"
        className="md:hidden fixed bottom-0 inset-x-0 z-40 px-3 pb-2 pt-1 pointer-events-none safe-bottom-nav"
      >
        <div className="pointer-events-auto max-w-md mx-auto rounded-2xl bg-white/90 dark:bg-slate-900/90 backdrop-blur-xl border border-slate-200/90 dark:border-slate-700/80 shadow-xl shadow-slate-900/10 dark:shadow-black/50 p-1 grid grid-cols-5 gap-0.5">
          {mobileItems(sidebarNavItems, activeNav).map((item) => {
            const Icon = item.icon;
            const active = activeNav === item.id;
            const badge = getBadgeForNav(item.id);
            return (
              <button
                key={item.id}
                type="button"
                onClick={() => navigate(item.id)}
                data-testid={`mobile-nav-${item.id}`}
                aria-current={active ? 'page' : undefined}
                className={`relative min-h-[50px] flex flex-col items-center justify-center gap-1 rounded-xl transition-all duration-150 ${
                  active
                    ? 'bg-gradient-to-br from-sky-500/15 to-indigo-500/15 text-sky-700 dark:text-cyan-300 font-semibold shadow-sm ring-1 ring-sky-500/25 dark:ring-cyan-400/25'
                    : 'text-slate-500 hover:text-slate-800 dark:text-slate-400 dark:hover:text-slate-100'
                }`}
              >
                <div className="relative">
                  <Icon className="w-[18px] h-[18px]" />
                  <span
                    className={`absolute -top-1.5 -right-3 text-[9px] font-mono font-bold px-1 rounded-full leading-tight ${
                      active
                        ? 'bg-sky-600 text-white dark:bg-cyan-400 dark:text-slate-950'
                        : 'bg-slate-200 text-slate-600 dark:bg-slate-800 dark:text-slate-400'
                    }`}
                  >
                    {badge}
                  </span>
                </div>
                <span className="text-[10px] leading-none truncate max-w-full px-0.5">{t(item.shortKey)}</span>
              </button>
            );
          })}
        </div>
      </nav>

      {/* Mobile Slide-Over Navigation Drawer (< md) */}
      {mobileDrawerOpen &&
        createPortal(
          <div
            className="fixed inset-0 z-50 md:hidden bg-slate-900/50 dark:bg-black/70 backdrop-blur-sm flex justify-end"
            onClick={() => setMobileDrawerOpen(false)}
          >
            <div
              ref={mobileDrawerRef}
              role="dialog"
              aria-modal="true"
              aria-label={t('app.menu')}
              className="w-[84vw] max-w-xs h-full bg-white dark:bg-slate-950 border-l border-slate-200 dark:border-slate-800 shadow-2xl flex flex-col justify-between p-4 safe-bottom overflow-y-auto"
              onClick={(e) => e.stopPropagation()}
            >
              <div className="space-y-4">
                <div className="flex items-center justify-between pb-3 border-b border-slate-200 dark:border-slate-800">
                  <div className="flex items-center gap-2.5 min-w-0">
                    <span className="w-8 h-8 rounded-xl bg-gradient-to-br from-sky-500 to-indigo-500 text-white flex items-center justify-center shadow-sm shrink-0">
                      <Layers className="w-4 h-4" />
                    </span>
                    <div className="min-w-0">
                      <div className="text-sm font-bold text-slate-900 dark:text-white truncate">{t('app.title')}</div>
                      <div className="text-[10px] font-mono text-sky-600 dark:text-cyan-400 truncate">
                        {t('app.subtitle')}
                      </div>
                    </div>
                  </div>
                  <button
                    type="button"
                    onClick={() => setMobileDrawerOpen(false)}
                    aria-label={t('common.close')}
                    className="min-w-[38px] min-h-[38px] rounded-xl bg-slate-100 dark:bg-slate-800 text-slate-600 dark:text-slate-300 flex items-center justify-center shrink-0"
                  >
                    <X className="w-4 h-4" />
                  </button>
                </div>

                {/* User Identity & Logout Card inside Mobile Drawer */}
                <div className="rounded-xl bg-slate-50 dark:bg-slate-900 border border-slate-200 dark:border-slate-800 p-3 flex items-center justify-between gap-2">
                  <div className="min-w-0">
                    <div className="flex items-center gap-1.5 flex-wrap">
                      <span className="text-xs font-bold text-slate-900 dark:text-white truncate">
                        {currentUser.displayName || currentUser.username}
                      </span>
                      <span className={`px-1.5 py-0.2 rounded text-[10px] font-mono font-bold border ${roleBadgeCls}`}>
                        {currentUser.role}
                      </span>
                    </div>
                    <div className="text-[11px] font-mono text-slate-500 dark:text-slate-400 truncate">
                      @{currentUser.username}
                    </div>
                  </div>
                  {currentUser.authEnabled !== false && (
                    <button
                      type="button"
                      onClick={handleLogout}
                      data-testid="drawer-logout-btn"
                      className="min-h-[34px] px-2.5 rounded-lg bg-rose-50 hover:bg-rose-100 text-rose-700 border border-rose-200 dark:bg-rose-500/15 dark:text-rose-300 dark:border-rose-500/30 text-xs font-semibold inline-flex items-center gap-1 shrink-0"
                    >
                      <LogOut className="w-3.5 h-3.5" />
                      <span>{t('auth.signOutBtn')}</span>
                    </button>
                  )}
                </div>

                {/* Environment Switcher inside Mobile Drawer */}
                <div>
                  <label className="block text-xs font-medium text-slate-500 dark:text-slate-400 mb-1">
                    {t('env.label')}
                  </label>
                  <select
                    aria-label={t('env.selectAria')}
                    data-testid="drawer-env-switcher"
                    value={activeEnvCode}
                    onChange={(e) => {
                      handleSwitchEnvironment(e.target.value);
                      setMobileDrawerOpen(false);
                    }}
                    className="min-h-[40px] w-full px-3 rounded-xl bg-emerald-50/80 dark:bg-emerald-950/85 border border-emerald-300/80 dark:border-emerald-500/35 text-xs font-mono font-semibold text-emerald-900 dark:text-emerald-200"
                  >
                    {selectableEnvs.length > 0 ? (
                      selectableEnvs.map((env) => (
                        <option key={env.envCode} value={env.envCode}>
                          {env.envCode} · {env.envName}
                        </option>
                      ))
                    ) : (
                      <option value={activeEnvCode}>{activeEnvCode || t('env.none')}</option>
                    )}
                  </select>
                </div>

                {/* Nav List (includes /admin when currentUser.role === 'ADMIN') */}
                <div className="space-y-1.5">
                  {sidebarNavItems.map((item) => {
                    const Icon = item.icon;
                    const active = activeNav === item.id;
                    return (
                      <button
                        key={item.id}
                        type="button"
                        data-testid={`drawer-nav-${item.id}`}
                        onClick={() => {
                          navigate(item.id);
                          setMobileDrawerOpen(false);
                        }}
                        className={`w-full min-h-[44px] px-3 rounded-xl flex items-center gap-3 transition ${
                          active
                            ? 'bg-sky-50 text-sky-700 border border-sky-200 dark:bg-sky-500/15 dark:text-cyan-300 dark:border-cyan-500/30 font-semibold'
                            : 'text-slate-700 hover:bg-slate-100 dark:text-slate-300 dark:hover:bg-slate-900'
                        }`}
                      >
                        <Icon className="w-4 h-4 shrink-0" />
                        <span className="flex-1 text-left text-sm">{t(item.fullKey)}</span>
                        <span className="text-xs font-mono px-2 py-0.5 rounded-full bg-slate-100 dark:bg-slate-800 text-slate-600 dark:text-slate-300">
                          {getBadgeForNav(item.id)}
                        </span>
                      </button>
                    );
                  })}
                </div>

                {/* Theme & Language Controls inside Drawer */}
                <div className="pt-3 border-t border-slate-200 dark:border-slate-800 space-y-3">
                  <div className="flex items-center justify-between">
                    <span className="text-xs font-medium text-slate-500 dark:text-slate-400 inline-flex items-center gap-1.5">
                      <Sparkles className="w-3.5 h-3.5" />
                      {t('theme.day')} / {t('theme.night')}
                    </span>
                    <ThemeToggle />
                  </div>

                  <div>
                    <label className="block text-xs font-medium text-slate-500 dark:text-slate-400 mb-1.5">
                      {t('app.language')}
                    </label>
                    <select
                      aria-label={t('app.language')}
                      value={locale}
                      onChange={(e) => setLocale(e.target.value as Locale)}
                      className="min-h-[40px] w-full px-3 rounded-xl bg-slate-50 dark:bg-slate-900 border border-slate-200 dark:border-slate-700 text-sm text-slate-900 dark:text-slate-100"
                    >
                      {LOCALE_OPTIONS.map((opt) => (
                        <option key={opt.code} value={opt.code}>
                          {opt.label}
                        </option>
                      ))}
                    </select>
                  </div>
                </div>
              </div>

              {/* Drawer Footer Status */}
              <div className="mt-4 rounded-xl bg-slate-50 dark:bg-slate-900 border border-slate-200 dark:border-slate-800 p-3 space-y-1.5">
                <div className="flex items-center justify-between text-xs">
                  <span className="text-slate-500 dark:text-slate-400">{t('app.engineBase')}</span>
                  <span className={`font-mono font-semibold ${statusToneClass}`}>
                    {totalComponents === 0
                      ? t('ops.unconfiguredShort')
                      : t('app.onlineSummary', { up: upCount, total: totalComponents })}
                  </span>
                </div>
                <div className="text-[11px] font-mono text-slate-500 dark:text-slate-400 truncate">
                  env:{activeEnvCode || t('env.none')} · Kafka · HBase · Flink · Doris
                </div>
              </div>
            </div>
          </div>,
          document.body,
        )}

      <CommandPalette
        key={envGeneration}
        open={commandOpen}
        assets={datasources} onAsset={code=>{setAssetTarget({code,generation:envGeneration});navigate('datasources');}}
        onTask={id=>{setTarget({id,generation:envGeneration});navigate('scheduler');}}
        onClose={() => setCommandOpen(false)}
        isAdmin={isAdmin}
        environments={environments}
        activeEnvCode={activeEnvCode}
        features={features}
        autoRefresh={autoRefresh}
        onNavigate={navigate}
        onSwitchEnvironment={handleSwitchEnvironment}
        onRefreshAll={refreshAll}
        onToggleAutoRefresh={() => setAutoRefresh((v) => !v)}
      />

      <ToastContainer
        toasts={toasts}
        onDismiss={(id) => setToasts((prev) => prev.filter((item) => item.id !== id))}
      />
    </div>
    </PermissionContext.Provider>
  );
}
