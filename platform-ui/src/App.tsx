import React, { useCallback, useEffect, useRef, useState } from 'react';
import { PermissionContext, useScopedPermissions } from './security/PermissionGate';
import {jobState} from './utils/jobSearch';
import {assetIssue,revisionIssue,type Review} from './pages/offline/integration/deployment';
import {featureJobSeed} from './utils/jobContracts';
import { canAct, loginDestination, mayOpen, mobileItems } from './security/policy';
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
  MoreHorizontal,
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
import {ModuleBoundary} from './components/ModuleBoundary';
import { ThemeToggle } from './components/ThemeToggle';
import { CommandPalette } from './components/CommandPalette';
import { useManualEnvironmentSwitch } from './pages/features/useManualEnvironmentSwitch';
import { useModalBehavior } from './hooks/useModalBehavior';
import { ClusterOpsPage } from './pages/ClusterOpsPage';
const DatasourcesPage = React.lazy(() => import('./pages/DatasourcesPage').then(mod => ({default: mod.DatasourcesPage})));
const ComputeJobsPage = React.lazy(() => import('./pages/ComputeJobsPage').then(mod => ({default: mod.ComputeJobsPage})));
const FeatureStudioPage = React.lazy(() => import('./pages/FeatureStudioPage').then(mod => ({default: mod.FeatureStudioPage})));
const DataExplorerPage = React.lazy(() => import('./pages/explorer/DataExplorerPage').then(mod => ({default: mod.DataExplorerPage})));
const AdminPage = React.lazy(() => import('./pages/AdminPage').then(mod => ({default: mod.AdminPage})));
import { FontButton } from './theme/FontSettings';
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
  const clean = pathname.split('?')[0] || '/';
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
const integrationPath='/offline-tasks?view=integration';
const currentPath=()=>window.location.pathname==='/offline-tasks' && new URLSearchParams(window.location.search).get('view')==='integration'
  ? integrationPath : window.location.pathname;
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
    window.location.pathname && window.location.pathname !== '/login' ? currentPath() : '',
  );
  const hadAuthenticatedUserRef = useRef<boolean>(false);
  const lastActor = useRef<number>();
  const defaultLanding = useRef(false);

  // ==================== Global Environment & Anti-Race Epoch State ====================
  const [environmentList, setEnvironments] = useState<EnvironmentItem[]>([]);
  const [pendingEnvironments, setPendingEnvironments] = useState<number[] | null>(null);
  const environments = pendingEnvironments
    ? environmentList.filter(env => !pendingEnvironments.includes(env.id)) : environmentList;
  const loginGeneration = useRef(0);
  const [activeEnvCode, setActiveEnvCode] = useState<string>(() => getActiveEnvironment() || '');
  const [envReady, setEnvReady] = useState<boolean>(false);
  const envEpochRef = useRef<number>(0);
  const activeEnvId = useRef<number | null>(null);
  const [envGeneration, setEnvGeneration] = useState(0);

  const [design,setDesign]=useState(()=>currentPath()===integrationPath);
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
  const [registryTarget,setRegistryTarget]=useState<{type:string;scope:string}>();
  const [assetTarget,setAssetTarget]=useState<{code:string;generation:number;id?:number;origin?:'ops'|'jobs'|'lookup';scope?:string}>();
  // App 分頁內記憶體。主動離開時清空，只有重新授權後的 Studio 可讀。
  const unsaved=useRef<import('./pages/offline/Studio').Recovery>();
  // The live notes object is retired with the workspace. Across a 401 only
  // carry the operator's edited text, never a review, AI conversation or binding.
  const liveManual = useRef<{scope:string; notes:{manual?:string; manualOrigin?:string}}>();
  const [interrupted, setInterrupted] = useState<{scope:string; text:string}>();
  const [target,setTarget]=useState<{id:number;generation:number;source?:import('./pages/offline/model').Source}>();
  const queryGuard = useRef<import('./pages/explorer/useQueryDraft').SwitchQuery>(null);
  const [explorerScope, setExplorerScope] = useState<string>();
  const [overview,setOverview]=useState<number>();
  useEffect(()=>{if(activeNav==='ops')setOverview(envGeneration);},[activeNav,envGeneration]);
  const [visited,setVisited]=useState<number>();
  useEffect(()=>{if(activeNav==='scheduler')setVisited(envGeneration);},[activeNav,envGeneration]);
  const [mobileDrawerOpen, setMobileDrawerOpen] = useState(false);
  const [commandOpen, setCommandOpen] = useState(false);

  const mobileDrawerRef = useModalBehavior(mobileDrawerOpen, () => setMobileDrawerOpen(false));
  useEffect(()=>{
    if(!mobileDrawerOpen)return;
    const desktop=window.matchMedia('(min-width:768px)');
    const restoreRail=()=>{
      if(!desktop.matches)return;
      setMobileDrawerOpen(false);
      requestAnimationFrame(()=>document.querySelector<HTMLElement>('.app-rail-item[aria-current=page],main')?.focus());
    };
    desktop.addEventListener('change',restoreRail);
    restoreRail();
    return ()=>desktop.removeEventListener('change',restoreRail);
  },[mobileDrawerOpen]);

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

  const navigate = useCallback((id: NavModule,stream=false) => {
    // 只有使用者主動導航才可取消。撤權及會話失效不能被未儲存提示攔截。
    // 同環境切頁會保留 Studio。登出與切換環境仍由各自的離開檢查保護。
    if (activeNav === 'admin' && id !== 'admin' &&
        !window.dispatchEvent(new Event('bdp-cluster-navigation', {cancelable:true}))) return;
    if(id!=='admin')setRegistryTarget(undefined);
    if(id!=='datasources') setAssetTarget(undefined);
    setActiveNav(id);
    setIsLoginRoute(false);
    const targetPath = id==='scheduler' && stream ? integrationPath : navPath(id);
    setDesign(targetPath===integrationPath);
    returnPathRef.current = targetPath;
    if (currentPath() !== targetPath) {
      window.history.pushState({ nav: id }, '', targetPath);
    }
  }, [activeNav]);

  const transitionToLogin = useCallback((expired = false, signedOut = false) => {
    setExplorerScope(undefined);
    const live = liveManual.current;
    liveManual.current = undefined;
    if (!expired) setInterrupted(undefined);
    else if (live && live.notes.manualOrigin !== undefined && live.notes.manual !== undefined) {
      setInterrupted({scope:live.scope, text:live.notes.manual});
    }
    if(!expired) unsaved.current=undefined;
    const curPath = currentPath();
    setDesign(false);
    if(signedOut){
      lastActor.current=undefined;
      returnPathRef.current='';
      setSessionExpiredNotice(false);
      setCommandOpen(false);
      setToasts([]);
    } else if (curPath && curPath !== '/login') {
      returnPathRef.current = curPath;
    }
    envEpochRef.current += 1;
    switchEnvironmentContext(getActiveEnvironment() ?? '');
    setCurrentUser(null);
    loginGeneration.current++;
    setPendingEnvironments(null);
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
      if(signedOut)window.history.replaceState({login:true},'', '/login');
      else window.history.pushState({ login: true }, '', '/login');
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
        lastActor.current=me.id;
        setCurrentUser(me);
        setSessionExpiredNotice(false);
        if (window.location.pathname === '/login') {
          defaultLanding.current=!returnPathRef.current;
          const restored = resolveNavFromPathname(returnPathRef.current);
          setActiveNav(restored);
          setIsLoginRoute(false);
          setDesign(returnPathRef.current===integrationPath);
          window.history.replaceState({ nav: restored }, '', returnPathRef.current===integrationPath?integrationPath:navPath(restored));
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
      // The cluster editor must be able to keep its draft before route state unmounts it.
      if (!window.dispatchEvent(new Event('bdp-cluster-history', {cancelable:true}))) return;
      setDesign(currentPath()===integrationPath);
      returnPathRef.current=currentPath();
      setMobileDrawerOpen(false);
      setRegistryTarget(undefined);
      if(resolveNavFromPathname(window.location.pathname)!=='datasources')setAssetTarget(undefined);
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
        setMobileDrawerOpen(false);
        setCommandOpen((prev) => !prev);
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [currentUser]);

  // ==================== Environment-Scoped Data States ====================
  const [components, setComponents] = useState<ComponentHealthReport[]>([]);
  const [providers, setProviders] = useState<OpsProviderInfo[]>([]);
  const [clusterState,setClusterState]=useState<'loading'|'error'|'ready'>('loading');
  const clusterSequence=useRef(0);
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
    jobs: ResourceLoadState & { countsChanged?: boolean; readAt?: number };
    features: ResourceLoadState & { forbidden?: boolean };
  }>({
    datasources: { initialized: false, error: null },
    jobs: { initialized: false, error: null },
    features: { initialized: false, error: null },
  });

  const [autoRefresh, setAutoRefresh] = useState(true);

  const clearEnvironmentData = useCallback(() => {
    setRegistryTarget(undefined);
    assetFilters.current=undefined;
    setAssetTarget(undefined);
    setTarget(undefined);
    setLoadingOps(false);
    setProbingAllOps(false);
    setComponents([]);
    setProviders([]);
    setClusters([]);
    setClusterState('loading');
    clusterSequence.current++;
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
    liveManual.current = undefined;
    setInterrupted(undefined);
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
  const queryScope = envGeneration + ':' + draftScope;
  const canDesign=mayOpen(grants,'scheduler') && mayOpen(grants,'jobs') && mayOpen(grants,'datasources');
  // Track access to the list only. Losing an action does not imply a change in row visibility.
  const jobAccess=React.useRef<{scope:string; visible:boolean}>();
  const [reduced,setReduced]=useState('');
  useEffect(()=>{
    if(!currentUser){jobAccess.current=undefined;setReduced('');return}
    if(!envReady || 'pending' in policy || policy.error)return;
    const scope=JSON.stringify([currentUser.id,activeEnvCode]);
    const visible=mayOpen(grants,'jobs');
    const previous=jobAccess.current;
    if(previous?.scope===scope && previous.visible && !visible)setReduced(queryScope);
    jobAccess.current={scope,visible};
  },[currentUser,envReady,activeEnvCode,policy,grants,queryScope]);
  const jobView=React.useMemo<import('./pages/ComputeJobsPage').JobView>(()=>({}),[queryScope]);
  // Drilling into the job list must not overwrite normal workspace filters or split the launch gate.
  const trip=React.useMemo<{
    token?:string; filters?:import('./pages/ComputeJobsPage').JobFilters;
    scroll?:number; inList?:boolean;
  }>(()=>({}),[queryScope]);
  const inspection=activeNav==='jobs' && trip.token && window.history.state?.inspection===trip.token
    ? trip.filters : undefined;
  function openJobs(term:string,statusFilter:string){
    if(!mayOpen(grants,'jobs') || activeNav!=='ops')return;
    trip.token=crypto.getRandomValues(new Uint32Array(4)).join('-');
    trip.filters={term,statusFilter};
    trip.scroll=window.scrollY;
    window.history.replaceState({...window.history.state,jobSource:trip.token},'');
    navigate('jobs');
    window.history.replaceState({...window.history.state,inspection:trip.token},'');
  }
  const designOrigin=React.useMemo(()=>crypto.getRandomValues(new Uint32Array(4)).join('-'),[queryScope]);
  const fromDesign=canDesign && window.history.state?.designOrigin===designOrigin;
  const leaveDesign=(target:'jobs'|'features'|'datasources')=>{
    navigate(target);
    window.history.replaceState({...window.history.state,designOrigin},'');
  };
  const requirements = React.useMemo<NonNullable<React.ComponentProps<typeof FeatureStudioPage>['notes']>>(()=>({}),[queryScope]);
  const policyReady = !!currentUser && envReady && !('pending' in policy);
  const manualAllowed = policyReady && !policy.error && !loadState.features.forbidden &&
    activeEnvId.current != null && environments.some(e => e.id === activeEnvId.current && e.envCode === activeEnvCode && e.status === 'ACTIVE') &&
    mayOpen(grants,'features') && canAct(grants,'features:feature:draft');
  const matchingNote = manualAllowed && interrupted?.scope === draftScope ? interrupted : undefined;
  React.useLayoutEffect(() => {
    liveManual.current = manualAllowed ? {scope:draftScope, notes:requirements} : undefined;
    if (policyReady && interrupted && !matchingNote) setInterrupted(undefined);
  }, [manualAllowed, draftScope, requirements, policyReady, interrupted, matchingNote]);
  useEffect(() => {
    if (activeNav === 'explorer' && currentUser && envReady && mayOpen(grants, 'explorer')) {
      setExplorerScope(queryScope);
    }
  }, [activeNav, currentUser, envReady, grants, queryScope]);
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
      setPendingEnvironments(null);
      const next = reconcileEnvironment(envs, getActiveEnvironment());
      if (!next) setInterrupted(undefined);
      applyEnvironment(next, envs.find(env => env.envCode === next)?.id ?? null);
    } catch (err) {
      if (sequence !== refreshSequence.current || epoch !== envEpochRef.current || isAbortError(err)) return;
      notify('error', t('common.loadFailed'), err instanceof Error ? err.message : String(err));
    }
  }, [applyEnvironment, notify, t]);

  useEffect(() => {
    if (!currentUser) return;
    void refreshEnvironments();
    return () => { refreshSequence.current += 1; };
  }, [currentUser, refreshEnvironments]);

  // A global write may finish after a switch. Invalidate only within the same login.
  // Quarantine changed rows from all switchers until a current read succeeds.
  const sessionAtRender = loginGeneration.current;
  const environmentChanged = (id?: number) => {
    if (sessionAtRender !== loginGeneration.current) return;
    refreshSequence.current++;
    setPendingEnvironments(previous => id == null ? [...(previous ?? [])] : [...(previous ?? []), id]);
  };
  useEffect(() => {
    if (currentUser && pendingEnvironments) void refreshEnvironments();
  }, [currentUser, pendingEnvironments, envGeneration, refreshEnvironments]);

  const switchAfterManualCheck = useCallback(
    (nextEnvCode: string) => {
      if (!nextEnvCode || nextEnvCode === activeEnvCode) return;
      const envMeta = environments.find((e) => e.envCode === nextEnvCode && e.status === 'ACTIVE');
      if (!envMeta || !window.dispatchEvent(new Event('bdp-before-leave',{cancelable:true}))) return;
      const change = () => {
        liveManual.current = undefined;
        setInterrupted(undefined);
        unsaved.current=undefined;
        applyEnvironment(nextEnvCode, envMeta.id);
        notify('info', t('env.switchedToast', {name: envMeta.envName || nextEnvCode, code: nextEnvCode}));
      };
      if (queryGuard.current) queryGuard.current(change, 'scope');
      else change();
    },
    [activeEnvCode, applyEnvironment, environments, notify, t],
  );

  const { handleSwitchEnvironment, manualSwitchDialog } = useManualEnvironmentSwitch(
    requirements, queryScope, activeEnvCode, environments, switchAfterManualCheck, !!matchingNote,
  );

  // Pure Read-Only Ops Refresh (safe for VIEWER & Auto-Refresh)
  const opsSequence = useRef(0);
  const refreshOps = useCallback(async () => {
    if (!grants.has('ops:components:view')) return;
    const epoch = envEpochRef.current;
    const sequence = ++opsSequence.current;
    const isCurrent = () => epoch === envEpochRef.current && sequence === opsSequence.current;
    setLoadingOps(true);
    try {
      const [comps, provs] = await Promise.all([
        bdpApi.inspectAllComponents(),
        bdpApi.listOpsProviders(),
      ]);
      if (!isCurrent()) return;
      setComponents(comps);
      setProviders(provs);
      setOpsError(null);
      setLastOpsUpdatedAt(Date.now());
    } catch (err) {
      if (isAbortError(err) || !isCurrent()) return;
      const msg = err instanceof Error ? err.message : String(err);
      setOpsError(msg);
      // Resolve the visible route when the request settles, not when polling started.
      if (resolveNavFromPathname(window.location.pathname) === 'ops') {
        notify('error', t('ops.loadErrorTitle'), t('ops.loadErrorHint'));
      }
    } finally {
      if (isCurrent()) {
        setOpsInitialized(true);
        setLoadingOps(false);
      }
    }
  }, [grants, notify, t]);

  const refreshClusters = useCallback(async () => {
    if (!grants.has('admin:cluster:view')) return;
    const sequence=++clusterSequence.current;
    const epoch = envEpochRef.current;
    try {
      const list = await bdpApi.listClusters();
      if (epoch !== envEpochRef.current || sequence!==clusterSequence.current) return;
      setClusters(list);
      setClusterState('ready');
    } catch (err) {
      if (isAbortError(err) || epoch !== envEpochRef.current || sequence!==clusterSequence.current) return;
      setClusterState('error');
    }
  }, [grants]);

  const catalogSequence=useRef(0);
  const readCatalog = useCallback(async (signal?:AbortSignal) => {
    if (!grants.has('datasources:datasource:view')) return;
    const sequence=++catalogSequence.current;
    const epoch = envEpochRef.current;
    try {
      const list = await bdpApi.listDatasources(undefined,signal);
      if(!Array.isArray(list))throw new Error('Invalid catalog');
      if (epoch !== envEpochRef.current || sequence!==catalogSequence.current) return;
      // Some legacy assets omit scope. A declared conflict invalidates the whole catalog.
      const code=getActiveEnvironment();
      if(list.some(row=>(row.environmentId!=null && row.environmentId!==activeEnvId.current) ||
          (row.environmentCode!=null && row.environmentCode!==code))){
        setDatasources([]);
        throw new Error('CATALOG_ENVIRONMENT_MISMATCH');
      }
      setDatasources(list);
      setLoadState((prev) => ({ ...prev, datasources: { initialized: true, error: null } }));
      return list;
    } catch (err) {
      if (isAbortError(err) || epoch !== envEpochRef.current) return;
      const msg = err instanceof Error ? err.message : String(err);
      if(sequence===catalogSequence.current)setLoadState((prev) => ({ ...prev, datasources: { initialized: true, error: msg } }));
    }
  }, [grants]);

  const refreshDatasources=useCallback(async()=>{await readCatalog()},[readCatalog]);
  const reviewDeployment:Review=async plan=>{
    const epoch=envEpochRef.current;
    if(!canDesign || !canAct(grants,'jobs:job:launch') || plan.actor!==currentUser?.id ||
       plan.environment!==activeEnvId.current)return 'checkFailed';
    try {
      const signal=AbortSignal.timeout(15_000);
      const me=await bdpApi.getMe(signal);
      if(epoch!==envEpochRef.current)return 'checkFailed';
      const now=new Set(me.permissions??[]);
      if(me.id!==plan.actor || now.size!==grants.size || [...grants].some(g=>!now.has(g))){
        window.dispatchEvent(new Event('bdp-policy-changed'));
        return 'checkFailed';
      }
      const assets=await readCatalog(signal);
      if(!assets)return 'checkFailed';
      const order=catalogSequence.current;
      const issue=assetIssue(plan,assets)??await revisionIssue(plan);
      if(signal.aborted || epoch!==envEpochRef.current || order!==catalogSequence.current)return 'checkFailed';
      return issue;
    }catch{return 'checkFailed'}
  };

  const jobSequence=useRef(0);
  const jobReadPending=useRef<'poll'|'manual'>();
  React.useLayoutEffect(()=>{
    // Never let a pre-action poll commit after a round trip through the jobs page.
    if(activeNav!=='ops' && jobReadPending.current==='poll'){
      jobSequence.current++;
      jobReadPending.current=undefined;
    }
  },[activeNav]);
  const comparison=React.useMemo<{last?:string}>(()=>({}),[queryScope]);
  const readJobs = useCallback(async (signal?:AbortSignal,review=false,background=false) => {
    if (!grants.has('jobs:job:view') || (background && jobReadPending.current)) return;
    jobReadPending.current=background?'poll':'manual';
    const seq=++jobSequence.current;
    const epoch = envEpochRef.current;
    // A poll must not unmount open diagnostics or supersede a user-initiated read.
    if(!background)setLoadState(prev=>({...prev,jobs:{initialized:false,error:null}}));
    const current=()=>seq===jobSequence.current && epoch===envEpochRef.current &&
      (!background || resolveNavFromPathname(window.location.pathname)==='ops');
    async function verifyVisibility(){
      const me=await bdpApi.getMe(signal);
      if(!current())return;
      const visible=new Set(me.permissions??[]);
      if(me.id!==currentUser?.id || visible.size!==grants.size || [...grants].some(g=>!visible.has(g))){
        window.dispatchEvent(new Event('bdp-policy-changed'));
        throw new Error('Job visibility changed');
      }
    }
    try {
      if(review)await verifyVisibility();
      if(!current())return;
      const list = await bdpApi.listJobs(signal);
      if(!current())return;
      // A withdrawal during a slow list read may not have reached the periodic policy check.
      if(review)await verifyVisibility();
      if(!current())return;
      if(!Array.isArray(list) || list.some(j=>j.environmentId!=null && j.environmentId!==activeEnvId.current))
        throw new Error('Invalid job list');
      const counts=list.length+'/'+list.filter(j=>jobState(j)==='FAILED').length;
      const countsChanged=review && comparison.last!=null && comparison.last!==counts;
      comparison.last=counts;
      setJobs(list);
      setLoadState((prev) => ({ ...prev, jobs: { initialized: true, error: null,countsChanged,readAt:Date.now() } }));
      return list;
    } catch (err) {
      if (!current() || isAbortError(err))return;
      comparison.last=undefined;
      const msg = err instanceof Error ? err.message : String(err);
      setLoadState((prev) => ({ ...prev, jobs: { initialized: true, error: msg } }));
    } finally {
      if(seq===jobSequence.current)jobReadPending.current=undefined;
    }
  }, [grants,currentUser?.id,comparison]);

  const refreshJobs = useCallback(async()=>{await readJobs()},[readJobs]);
  const reviewJobs=useCallback(()=>readJobs(AbortSignal.timeout(15_000),true),[readJobs]);
  React.useLayoutEffect(()=>{
    const returning=trip.inList && activeNav==='ops' && window.history.state?.jobSource===trip.token;
    trip.inList=!!inspection;
    if(!inspection && !returning)return;
    // Clear the previous snapshot before paint. Sequence and generation checks fence late responses.
    let alive=true;
    void reviewJobs().then(()=>{
      if(!returning || !alive)return;
      requestAnimationFrame(()=>{
        if(!alive)return;
        window.scrollTo(0,trip.scroll??0);
        document.querySelector<HTMLElement>('[data-testid=ops-open-jobs]')?.focus({preventScroll:true});
      });
    });
    return ()=>{alive=false};
  },[activeNav,inspection,trip,reviewJobs]);
  const previousModule=useRef(activeNav);
  useEffect(()=>{
    if(previousModule.current==='jobs' && activeNav==='features' && envReady && currentUser)void refreshJobs();
    previousModule.current=activeNav;
  },[activeNav,refreshJobs,envReady,currentUser]);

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
      setLoadState((prev) => ({ ...prev, features: { initialized: true, error: msg, forbidden: err instanceof ApiError && err.status === 403 } }));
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

  // Read-only polling. Only the visible overview needs the job counters.
  useEffect(() => {
    if (!autoRefresh || !currentUser || !envReady) return;
    const poll = () => {
      if (document.visibilityState !== 'visible') return;
      refreshOps();
      refreshFeatures();
      if (resolveNavFromPathname(window.location.pathname)==='ops' &&
          mayOpen(grants,'ops') && mayOpen(grants,'jobs')) {
        void readJobs(AbortSignal.timeout(15_000),true,true);
      }
    };
    const timer = setInterval(poll, 10000);
    document.addEventListener('visibilitychange', poll);
    return () => {
      clearInterval(timer);
      document.removeEventListener('visibilitychange', poll);
    };
  }, [autoRefresh, currentUser, envReady, refreshOps, refreshFeatures, grants, readJobs]);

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
    const destination=loginDestination(returnPathRef.current,lastActor.current,user.id);
    lastActor.current=user.id;
    defaultLanding.current=!destination;
    const restoredNav = resolveNavFromPathname(destination??'/ops');
    setActiveNav(restoredNav);
    setDesign(destination===integrationPath);
    const restoredPath = destination===integrationPath?integrationPath:navPath(restoredNav);
    if (window.location.pathname !== restoredPath) {
      window.history.replaceState({ nav: restoredNav }, '', restoredPath);
    }
  };

  const handleLogout = () => {
    if (!window.dispatchEvent(new Event('bdp-before-leave',{cancelable:true}))) return;
    if (queryGuard.current) queryGuard.current(logout, 'scope');
    else void logout();
  };

  const logout = async () => {
    liveManual.current = undefined;
    setInterrupted(undefined);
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
    transitionToLogin(false,true);
    notify('info', t('auth.signedOutToast'));
  };

  const isAdmin = mayOpen(grants, 'admin');
  const sidebarNavItems = [...NAV_ITEMS, ADMIN_NAV_ITEM].filter(menu => mayOpen(grants, menu.id));

  const landing=sidebarNavItems[0]?.id;
  const resolvingHome=defaultLanding.current && !!currentUser && !isLoginRoute &&
    !('pending' in policy) && !policy.error && !!landing && !mayOpen(grants,activeNav);
  useEffect(()=>{
    if(!defaultLanding.current||!currentUser||isLoginRoute||'pending' in policy||policy.error)return;
    defaultLanding.current=false;
    if(resolvingHome&&landing){
      setActiveNav(landing);
      window.history.replaceState({nav:landing},'',navPath(landing));
    }
  },[currentUser,isLoginRoute,policy,landing,resolvingHome]);
  const {primary,more}=mobileItems(sidebarNavItems);
  const activeInMore=more.some(item=>item.id===activeNav);
  const upCount = components.filter((c) => c.status === 'UP').length;
  const totalComponents = components.length;
  const runningJobs = jobs.filter(
    j=>['RUNNING','REPLAYING','WARMING_UP'].includes(jobState(j)),
  ).length;
  const onlineFeatures = features.filter((f) => f.status === 1 || f.lifecycleStage === 'ONLINE').length;
  const isLocal = isLocalBrowserHost();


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
        aria-label={t('app.title')}
        className={`hidden md:flex shrink-0 flex-col justify-between border-r border-slate-200/80 dark:border-slate-800/80 bg-white/80 dark:bg-[#0a101e]/85 backdrop-blur-xl transition-all duration-200 sticky top-0 h-screen overflow-y-auto z-30 ${
          sidebarCollapsed ? 'w-[64px]' : 'w-[216px]'
        }`}
      >
        <div>
          <div className="rail-heading">
            {!sidebarCollapsed && (
              <div role="img" className="rail-brand" aria-label={t('app.title')} title={t('app.title')}>
                <span className="sign-brand"><Layers size={21} aria-hidden/>BDP</span>
                <span>{t('app.title').replace(/^BDP\s+/,'')}</span>
              </div>
            )}
            <button
              type="button"
              data-testid="sidebar-toggle"
              aria-controls="primary-sidebar-nav"
              aria-expanded={!sidebarCollapsed}
              onClick={toggleSidebar}
              aria-label={sidebarCollapsed ? t('app.expandSidebar') : t('app.collapseSidebar')}
              title={sidebarCollapsed ? t('app.expandSidebar') : t('app.collapseSidebar')}
              className="w-9 h-9 rounded-md text-slate-500 hover:text-slate-900 hover:bg-slate-100 dark:text-slate-400 dark:hover:text-white dark:hover:bg-slate-800/80 flex items-center justify-center transition shrink-0"
            >
              {sidebarCollapsed ? <PanelLeftOpen size={18}/> : <PanelLeftClose size={18}/>}
            </button>
          </div>

          {/* Primary + Admin Nav */}
          <nav id="primary-sidebar-nav" className="p-3 space-y-1.5" aria-label={t('ux.primaryNav')}>
            {sidebarNavItems.map((item) => {
              const Icon = item.icon;
              const active = activeNav === item.id;


              return (
                <button
                  key={item.id}
                  type="button"
                  onClick={() => navigate(item.id)}
                  title={t(item.fullKey)}
                  data-testid={`sidebar-nav-${item.id}`}
                  aria-current={active ? 'page' : undefined}
                  className="app-rail-item"
                  aria-label={t(item.fullKey)}
                >
                  <Icon className="size-[18px] shrink-0"/>
                  {!sidebarCollapsed && <span>{t(item.fullKey)}</span>}
                </button>
              );
            })}
          </nav>
        </div>

      </aside>

      {/* Main Column */}
      <div className="flex-1 flex flex-col min-w-0">
        {/* Sticky Glass Top Header (Desktop + Mobile 390px Safe) */}
        <header style={{backgroundColor:'var(--ws-paper)'}} className="shrink-0 h-14 md:h-16 px-2.5 sm:px-4 md:px-6 border-b border-slate-200/80 dark:border-slate-800/80 flex items-center justify-between gap-1.5 sm:gap-2 sticky top-0 z-30">
          {/* Left: Brand + Active Module on Mobile; Page Title on Desktop */}
          <div className="flex items-center gap-2 min-w-0">
            <span className="mobile-page-title md:hidden" data-testid="mobile-page-title">
              {t(activeNavMeta.fullKey)}
            </span>
            <div className="hidden md:flex items-center gap-3 min-w-0">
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
                title={[selectableEnvs.find(e=>e.envCode===activeEnvCode)?.envName,activeEnvCode].filter(Boolean).join(' · ')}
                value={activeEnvCode}
                onChange={(e) => handleSwitchEnvironment(e.target.value)}
                className="min-h-[36px] sm:min-h-[38px] max-w-[92px] sm:max-w-[124px] xl:max-w-[180px] pl-6 pr-2 sm:pr-6 py-1 rounded-xl bg-emerald-50/90 hover:bg-emerald-100/80 dark:bg-emerald-950/85 dark:hover:bg-emerald-900/75 border border-emerald-300/80 dark:border-emerald-500/40 text-xs font-mono font-semibold text-emerald-900 dark:text-emerald-200 focus:outline-none focus:ring-2 focus:ring-emerald-500/30 cursor-pointer truncate"
              >
                {selectableEnvs.length > 0 && !selectableEnvs.some(e => e.envCode === activeEnvCode) &&
                  <option disabled value={activeEnvCode}>{activeEnvCode || t('env.none')}</option>}
                {selectableEnvs.length > 0 ? (
                  selectableEnvs.map((env) => (
                    <option
                      key={env.envCode}
                      value={env.envCode}
                      className="bg-white dark:bg-slate-900 text-slate-900 dark:text-slate-100"
                    >
                      {env.envCode} · #{env.id}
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

            {activeNav==='datasources' && <button
              type="button"
              onClick={refreshAll}
              disabled={loadingOps}
              aria-label={t('app.sync')}
              data-testid="header-refresh-btn"
              className="min-h-[36px] min-w-[36px] sm:min-h-[38px] sm:px-3 rounded-xl bg-white/90 hover:bg-slate-50 dark:bg-slate-800/90 dark:hover:bg-slate-700/80 border border-slate-200 dark:border-slate-700 text-sky-600 dark:text-cyan-300 inline-flex items-center justify-center gap-1.5 text-sm font-medium transition disabled:opacity-60 shadow-sm"
            >
              <RefreshCw className={`w-4 h-4 ${loadingOps ? 'animate-spin' : ''}`} />
              <span className="hidden xl:inline">{loadingOps ? t('app.syncing') : t('app.sync')}</span>
            </button>}

            {/* Desktop User Menu Popover (>= md) */}
            <div className="relative hidden md:block" onClick={(e) => e.stopPropagation()}
              onBlur={e=>{if(!e.currentTarget.contains(e.relatedTarget as Node))setUserMenuOpen(false);}}
              onKeyDown={e=>{if(e.key==='Escape'){setUserMenuOpen(false);e.currentTarget.querySelector('button')?.focus();}}}>
              <button
                type="button"
                onClick={() => setUserMenuOpen((v) => !v)}
                data-testid="header-user-menu-btn"
                aria-expanded={userMenuOpen}
                aria-controls={userMenuOpen?'account-options':undefined}
                className="min-h-[38px] px-2.5 rounded-xl bg-white/90 hover:bg-slate-50 dark:bg-slate-800/90 dark:hover:bg-slate-700/80 border border-slate-200 dark:border-slate-700 inline-flex items-center gap-2 text-xs transition shadow-sm"
              >
                <span className="w-6 h-6 rounded-lg bg-gradient-to-br from-sky-500 to-indigo-500 text-white font-bold flex items-center justify-center text-[11px] shrink-0">
                  {(currentUser.displayName || currentUser.username || 'U').slice(0, 1).toUpperCase()}
                </span>
                <span className="font-semibold text-slate-800 dark:text-slate-100 max-w-[96px] truncate hidden xl:inline">
                  {currentUser.displayName || currentUser.username}
                </span>
                <ChevronDown className="w-3.5 h-3.5 text-slate-400" />
              </button>

              {userMenuOpen && (
                <div
                  role="group" onMouseDown={e=>{if(e.target===e.currentTarget)e.preventDefault();}}
                  id="account-options" data-testid="header-user-menu-popover"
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

                  <div className="grid gap-2 p-2">
                    <FontButton onClick={()=>{
                      setUserMenuOpen(false);
                      document.querySelector<HTMLButtonElement>('[data-testid=header-user-menu-btn]')?.focus();
                    }}/>
                    <ThemeToggle/>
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

          </div>
        </header>

        {/* Main Page Workspace (keyed by activeEnvCode to cleanly reset selections on env switch) */}
        <main aria-label={t(activeNavMeta.fullKey)} tabIndex={-1} key={envGeneration} className="flex-1 w-full max-w-[1680px] mx-auto px-3.5 sm:px-5 md:px-6 pt-4 md:pt-6 pb-24 md:pb-10 min-w-0">
          {'pending' in policy || resolvingHome ? (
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
              <ModuleBoundary>
                <OfflinePage active={activeNav==='scheduler'} recovery={unsaved} scope={draftScope} changeView={open=>navigate('scheduler',open)}
                  integration={canDesign && activeEnvId.current ? {
                    actor:currentUser.id,environment:activeEnvId.current,visible:design,handoff:jobView,
                    assets:datasources,initialized:loadState.datasources.initialized,error:!!loadState.datasources.error,
                    refresh:refreshDatasources,reviewDeployment,manage:()=>leaveDesign('datasources'),
                    observe:()=>leaveDesign('jobs'),
                    launch:!canAct(grants,'jobs:job:launch')?undefined:jobView.gate?.draft||jobView.gate?.sending?false:
                      (source,sink,deployment)=>{
                        const seed=featureJobSeed(source,sink,activeEnvId.current);
                        if(!seed||jobView.gate?.draft||jobView.gate?.sending)return;
                        jobView.seed={...seed,deployment};
                        leaveDesign('jobs');
                      },
                    rule:!mayOpen(grants,'features')||!canAct(grants,'features:feature:draft')?undefined:
                      requirements.review||requirements.manual!==undefined?false:(source,sink,dimensions)=>{
                        if(requirements.review||requirements.manual!==undefined||!featureJobSeed(source,sink,activeEnvId.current))return;
                        requirements.resumeManual=true;
                        requirements.manual='';
                        requirements.review={prompt:'',draft:null,reviewing:false,selectedKafkaId:source.id,
                          selectedSinkId:sink.id,selectedDims:[...dimensions],selectedLookups:[],metricOverride:'',
                          windowOverride:'',editedGroovy:'',editedPython:'',codeTab:'groovy',validation:null,dryRunBackfill:true};
                        leaveDesign('features');
                      }
                  }:undefined} find={()=>setCommandOpen(true)} user={currentUser} env={activeEnvCode} datasources={datasources}
                  target={target?.generation===envGeneration?target:undefined} />
              </ModuleBoundary>
            </div>
          )}
          {(activeNav==='ops'||overview===envGeneration) && mayOpen(grants,'ops') && (
            <div hidden={activeNav!=='ops'}>
            <ClusterOpsPage active={activeNav==='ops'}
              jobsState={loadState.jobs} environment={activeEnvCode} reduced={reduced===queryScope}
              reviewJobs={reviewJobs} openJobs={openJobs}
              clustersReady={clusterState === 'ready'}
              associationsReady={mayOpen(grants,'datasources') &&
                loadState.datasources.initialized && !loadState.datasources.error && loadState.jobs.initialized && !loadState.jobs.error}
              assets={mayOpen(grants,'datasources')?datasources:[]}
              onAsset={(code,id)=>{setAssetTarget({code,id,generation:envGeneration,origin:'ops',scope:queryScope});navigate('datasources');}}
              develop={mayOpen(grants,'scheduler') && grants.has('scheduler:task:view')?()=>navigate('scheduler'):undefined}
              key={`ops-${activeEnvCode}`}
              components={components}
              providers={providers}
              clusters={clusters}
              jobs={jobs}
              stats={{
                datasources: loadState.datasources.initialized && !loadState.datasources.error ? datasources.length : undefined,
                runningJobs,
                onlineFeatures: loadState.features.initialized && !loadState.features.error ? onlineFeatures : undefined,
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
            /></div>
          )}

          {(activeNav === 'explorer' || explorerScope === queryScope) && mayOpen(grants, 'explorer') && (
            <div hidden={activeNav !== 'explorer'} key={queryScope}>
              <ModuleBoundary back={visited===envGeneration && mayOpen(grants,'scheduler') ? ()=>navigate('scheduler'):undefined}>
                <DataExplorerPage openRegistry={isAdmin&&grants.has('tab:admin:cluster')&&grants.has('admin:cluster:view')&&canAct(grants,'admin:cluster:manage')
                  ?type=>{setRegistryTarget({type,scope:queryScope});navigate('admin')}:undefined}
                active={activeNav === 'explorer'} switchRef={queryGuard}
                  userRole={currentUser.role} onNotify={notify} />
              </ModuleBoundary>
            </div>
          )}
          {fromDesign && ['features','jobs','datasources'].includes(activeNav) &&
            <button type="button" className="ops-link mb-2" data-testid="return-design" onClick={()=>navigate('scheduler',true)}>← {t('ux.integrate')}</button>}
          <ModuleBoundary key={activeNav} back={visited===envGeneration && mayOpen(grants,'scheduler') ? ()=>navigate('scheduler'):undefined}>
          {activeNav === 'datasources' && (
            <DatasourcesPage filters={assetFilters}
              environment={activeEnvCode}
              develop={mayOpen(grants,'scheduler') && grants.has('tab:scheduler:task') && grants.has('scheduler:task:view') && canAct(grants,'scheduler:task:create')
                ? source=>{setTarget({id:0,generation:envGeneration,source});navigate('scheduler');} : undefined}
              target={assetTarget?.generation===envGeneration&&(!assetTarget.scope||assetTarget.scope===queryScope)?assetTarget:undefined}
              returnToRule={assetTarget?.origin==='lookup'&&assetTarget.scope===queryScope&&mayOpen(grants,'features')?()=>navigate('features'):undefined}
              returnToJobs={assetTarget?.origin==='jobs'&&assetTarget.scope===queryScope&&mayOpen(grants,'jobs')?()=>navigate('jobs'):undefined}
              returnToOps={assetTarget?.origin==='ops'&&assetTarget.scope===queryScope&&mayOpen(grants,'ops')?()=>navigate('ops'):undefined}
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

          {activeNav === 'jobs' && (
            <ComputeJobsPage
              key={queryScope} view={jobView} inspection={inspection} environment={activeEnvCode} environmentId={activeEnvId.current}
              inspectAsset={mayOpen(grants,'datasources') && loadState.datasources.initialized &&
                !loadState.datasources.error && !loadState.jobs.error ? (code,id)=>{
                  setAssetTarget({code,id,generation:envGeneration,origin:'jobs',scope:queryScope});
                  navigate('datasources');
                }:undefined}
              goStudio={mayOpen(grants,'scheduler')?()=>navigate('scheduler'):undefined}
              returnDesign={canDesign ? plan=>{
                if(plan.actor!==currentUser.id || plan.environment!==activeEnvId.current)return;
                jobView.returnPlan=plan;
                navigate('scheduler',true);
              }:undefined}
              returnToFeature={mayOpen(grants,'features') && jobView.featureOrigin &&
                window.history.state?.featureOrigin===jobView.featureOrigin ? ()=>{
                  requirements.returnToJob=true;
                  requirements.resumeManual=true;
                  navigate('features');
                }:undefined}
              goFeatures={mayOpen(grants,'features')?()=>navigate('features'):undefined}
              jobs={jobs}
              datasources={mayOpen(grants,'datasources')?datasources:[]}
              clusters={clusters}
              userRole={currentUser.role}
              initialized={loadState.jobs.initialized} countsChanged={loadState.jobs.countsChanged}
              loadError={loadState.jobs.error}
              onRefresh={inspection?async()=>{await reviewJobs()}:refreshJobs} readJobs={readJobs} reviewDeployment={reviewDeployment}
              reloadBindings={readCatalog}
              onNotify={notify}
            />
          )}

          {activeNav === 'features' && (
            <FeatureStudioPage
              key={queryScope}
              notes={requirements} clusters={clusters}
              interruptedText={matchingNote && loadState.features.initialized && !loadState.features.error ? matchingNote.text : undefined}
              clearInterrupted={() => setInterrupted(undefined)}
              aiCatalog={!grants.has('datasources:datasource:view')?'denied':loadState.datasources.error!=null?'error':loadState.datasources.initialized?'ready':'loading'}
              retryAiCatalog={refreshDatasources}
              lookupPage={mayOpen(grants,'datasources')?()=>{
                setAssetTarget({code:'',generation:envGeneration,origin:'lookup',scope:queryScope});
                navigate('datasources');
              }:undefined}
              sourcesPage={mayOpen(grants,'datasources')?()=>navigate('datasources'):undefined}
              jobsPage={mayOpen(grants,'jobs')?()=>navigate('jobs'):undefined}
              prepareJob={mayOpen(grants,'jobs') && mayOpen(grants,'datasources') && canAct(grants,'jobs:job:launch') &&
                loadState.datasources.initialized && !loadState.datasources.error && !jobView.gate?.sending && !jobView.gate?.draft ? (source,sink)=>{
                  const seed=featureJobSeed(source,sink,activeEnvId.current);
                  return seed?()=>{
                    // History holds no asset or draft data. Only the current scope can resolve the marker.
                    jobView.featureOrigin=crypto.getRandomValues(new Uint32Array(4)).join('-');
                    jobView.seed=seed;
                    navigate('jobs');
                    window.history.replaceState({...window.history.state,featureOrigin:jobView.featureOrigin},'');
                  }:undefined;
                }:undefined}
              datasources={datasources}
              jobs={jobs}
              jobRead={!grants.has('jobs:job:view')?'denied':loadState.jobs.error?'error':loadState.jobs.initialized?'ready':'loading'}
              readJobs={grants.has('jobs:job:view')?readJobs:undefined}
              features={features}
              userRole={currentUser.role}
              initialized={loadState.features.initialized}
              loadError={loadState.features.error}
              listEnvironment={activeEnvId.current}
              listForbidden={loadState.features.forbidden}
              onRefreshFeatures={refreshFeatures}
              onNotify={notify}
            />
          )}

          {activeNav === 'admin' && (
            <AdminPage
              key={`admin-${activeEnvCode}`}
              registryType={registryTarget?.scope===queryScope && mayOpen(grants,'explorer') && canAct(grants,'admin:cluster:manage')
                ? registryTarget.type : undefined}
              clusterState={clusterState}
              onRefreshUsage={()=>Promise.all([mayOpen(grants,'datasources')&&refreshDatasources(),mayOpen(grants,'jobs')&&refreshJobs()])}
              assetError={!!loadState.datasources.error} jobError={!!loadState.jobs.error}
              assetUsage={mayOpen(grants,'datasources') && loadState.datasources.initialized && !loadState.datasources.error ? datasources : undefined}
              jobUsage={mayOpen(grants,'jobs') && loadState.jobs.initialized && !loadState.jobs.error ? jobs : undefined}
              currentUser={currentUser}
              environments={environments}
              activeEnvCode={activeEnvCode}
              clusters={clusters}
              onSwitchEnvironment={handleSwitchEnvironment}
              onRefreshEnvironments={refreshEnvironments}
              onEnvironmentChanged={environmentChanged}
              environmentRefreshPending={pendingEnvironments !== null}
              onRefreshClusters={refreshClusters}
              onRefreshOps={refreshOps}
              onNavigate={navigate}
              onNotify={notify}
            />
          )}
          </ModuleBoundary>
          </React.Suspense>}
        </main>
      </div>

      <nav aria-label={t('ux.primaryNav')} data-testid="mobile-bottom-nav" className="md:hidden safe-bottom-nav">
        <div className="mobile-dock" style={{gridTemplateColumns:'repeat('+(primary.length+1)+',minmax(0,1fr))'}}>
          {primary.map(item=>{
            const Icon=item.icon;
            const label=item.id==='datasources'?t('ux.navAssets'):item.id==='scheduler'?t('ux.navDevelop'):t(item.shortKey);
            return <button type="button" key={item.id} onClick={()=>navigate(item.id)}
              data-testid={'mobile-nav-'+item.id} aria-label={t(item.fullKey)}
              aria-current={activeNav===item.id?'page':undefined}>
              <Icon className="size-[19px]" aria-hidden/><span>{label}</span>
            </button>;
          })}
          <button type="button" data-testid="mobile-menu-btn" aria-haspopup="dialog" aria-expanded={mobileDrawerOpen}
            aria-controls={mobileDrawerOpen?'mobile-more':undefined} data-active={activeInMore}
            aria-label={t('ux.navMore')+(activeInMore?' · '+t(activeNavMeta.fullKey):'')}
            onClick={e=>{e.currentTarget.focus();setMobileDrawerOpen(true)}}>
            <MoreHorizontal size={19} aria-hidden/><span>{t('ux.navMore')}</span>
          </button>
        </div>
      </nav>

      {mobileDrawerOpen && createPortal(
        <div className="mobile-more-backdrop md:hidden" onClick={()=>setMobileDrawerOpen(false)}>
          <div id="mobile-more" ref={mobileDrawerRef} className="mobile-more" role="dialog" aria-modal="true"
            aria-labelledby="mobile-more-title" onClick={e=>e.stopPropagation()}>
            <div className="flex items-center justify-between">
              <h2 id="mobile-more-title">{t('ux.navMore')}</h2>
              <button type="button" className="mobile-close" onClick={()=>setMobileDrawerOpen(false)} aria-label={t('common.close')}><X size={19}/></button>
            </div>
            {more.length>0 && <nav aria-label={t('ux.moreNav')}>
              {more.map(item=>{
                const Icon=item.icon;
                return <button key={item.id} type="button" className="mobile-option" data-testid={'drawer-nav-'+item.id}
                  aria-current={activeNav===item.id?'page':undefined}
                  onClick={()=>{
                    setMobileDrawerOpen(false);
                    navigate(item.id);
                    requestAnimationFrame(()=>document.querySelector<HTMLElement>('main')?.focus());
                  }}>
                  <Icon className="size-[18px]" aria-hidden/><span>{t(item.fullKey)}</span>
                  {activeNav===item.id&&<small>{t('ux.currentPage')}</small>}
                </button>;
              })}
            </nav>}
            <button type="button" className="mobile-option" onClick={()=>{setMobileDrawerOpen(false);setCommandOpen(true)}}>
              <Search size={18} aria-hidden/>{t('cmd.open')}
            </button>
            <div className="mobile-preferences">
              <FontButton onClick={()=>setMobileDrawerOpen(false)}/>
              <ThemeToggle/>
              <label>{t('app.language')}
                <select value={locale} onChange={e=>setLocale(e.target.value as Locale)}>
                  {LOCALE_OPTIONS.map(opt=><option key={opt.code} value={opt.code}>{opt.label}</option>)}
                </select>
              </label>
            </div>
            <div className="mobile-identity">
              <span>{currentUser.displayName || currentUser.username}</span>
              {currentUser.authEnabled!==false&&<button type="button" data-testid="drawer-logout-btn" onClick={handleLogout}>
                <LogOut size={16} aria-hidden/>{t('auth.signOutBtn')}
              </button>}
            </div>
          </div>
        </div>,document.body)}

      {manualSwitchDialog}
      <CommandPalette
        key={envGeneration}
        open={commandOpen}
        onDesign={canDesign?()=>navigate('scheduler',true):undefined}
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
