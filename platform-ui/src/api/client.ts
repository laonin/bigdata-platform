import type {
  AiDialogueTurnResponse,
  AiDiscoveredModel,
  AiModelConfigResponse,
  AiModelConfigUpdateRequest,
  AiSessionResponse,
  AiSessionSummary,
  AiStatusResponse,
  ApiResponse,
  AuditLogItem,
  AuthUser,
  ClusterItem,
  ClusterProbeResponse,
  ClusterRequest,
  ClusterTestConnectionRequest,
  ComponentHealthReport,
  ComponentPluginDescriptor,
  ComputeJob,
  ComputeJobLaunchRequest,
  ConnectivityCheckResult,
  DatasourceAsset,
  DatasourceRequest,
  DatasourceType,
  DorisDatabaseInfo,
  DorisSqlQueryResponse,
  DorisTableSchemaResponse,
  DorisTableSummary,
  EnvironmentItem,
  EnvironmentRequest,
  ExplorerClustersResponse,
  FeatureDraftRequest,
  FeatureDraftResponse,
  FeatureKnowledgeItem,
  FeatureKnowledgeRebuildResponse,
  FeatureMeta,
  FeatureConfirmation,
  FeatureRollbackRequest,
  FeatureVersionSnapshot,
  RebackfillRequest,
  FeatureValueQueryResponse,
  FeatureVerifyResponse,
  HBaseNamespaceInfo,
  HBaseRowPageResponse,
  HBaseSqlQueryResponse,
  HBaseTableDetail,
  HBaseTableSummary,
  KafkaConsumerGroupDetail,
  KafkaConsumerGroupSummary,
  KafkaCreateTopicRequest,
  KafkaMessageBrowseResponse,
  KafkaOverview,
  KafkaProduceRequest,
  KafkaProduceResponse,
  KafkaTopicDetail,
  KafkaTopicSummary,
  LoginRequest,
  OpsProviderInfo,
  ScriptValidationResult,
  UserCreateRequest,
  UserItem,
  UserUpdateRequest,
} from '../types/api';

export const ENV_STORAGE_KEY = 'bdp-env';

export class ApiError extends Error {
  code?: string;
  details?: unknown;
  status?: number;
  requestId?: string;

  constructor(message: string, code?: string, details?: unknown, status?: number, requestId?:string) {

    super(message);
    this.code = code;
    this.details = details;
    this.status = status;
    if(requestId && /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(requestId)) this.requestId=requestId;
  }
}

export function isAbortError(err: unknown): boolean {
  return (
    (typeof DOMException !== 'undefined' && err instanceof DOMException && err.name === 'AbortError') ||
    (err instanceof Error && err.name === 'AbortError')
  );
}

function readInitialEnvCode(): string | null {
  if (typeof window === 'undefined') return null;
  try {
    const saved = window.localStorage.getItem(ENV_STORAGE_KEY);
    return saved && saved.trim() ? saved.trim() : null;
  } catch {
    return null;
  }
}

let currentEnvCode: string | null = readInitialEnvCode();
let activeEnvAbortController: AbortController | null =
  typeof AbortController !== 'undefined' ? new AbortController() : null;
let unauthorizedHandler: (() => void) | null = null;

export function getActiveEnvironment(): string | null {
  return currentEnvCode;
}

export function setActiveEnvironment(envCode: string | null, persist = true): void {
  const clean = envCode && envCode.trim() ? envCode.trim() : null;
  currentEnvCode = clean;
  if (persist && typeof window !== 'undefined') {
    try {
      if (clean) {
        window.localStorage.setItem(ENV_STORAGE_KEY, clean);
      } else {
        window.localStorage.removeItem(ENV_STORAGE_KEY);
      }
    } catch {
      // ignore storage restrictions
    }
  }
}

/**
 * Aborts all in-flight environment-scoped requests, rotates to a fresh AbortController,
 * and atomically updates the active X-BDP-Environment code.
 */
export function switchEnvironmentContext(nextEnvCode: string): AbortSignal | undefined {
  if (activeEnvAbortController) {
    activeEnvAbortController.abort();
  }
  activeEnvAbortController = typeof AbortController !== 'undefined' ? new AbortController() : null;
  setActiveEnvironment(nextEnvCode, true);
  return activeEnvAbortController?.signal;
}

export function getActiveEnvironmentSignal(): AbortSignal | undefined {
  return activeEnvAbortController?.signal;
}

export function setUnauthorizedHandler(handler: (() => void) | null): void {
  unauthorizedHandler = handler;
}

export function readCookie(name: string): string | null {
  if (typeof document === 'undefined' || !document.cookie) return null;
  const parts = document.cookie.split(';');
  for (const part of parts) {
    const trimmed = part.trim();
    if (trimmed.startsWith(`${name}=`)) {
      const raw = trimmed.slice(name.length + 1);
      try {
        return decodeURIComponent(raw);
      } catch {
        return raw;
      }
    }
  }
  return null;
}

function isGlobalEnvExemptUrl(url: string): boolean {
  return (
    url === '/api/v1/auth' ||
    (url.startsWith('/api/v1/auth/') && url !== '/api/v1/auth/me') ||
    url.startsWith('/api/v1/auth?') ||
    url.startsWith('/api/v1/environments') ||
    url.startsWith('/api/v1/cluster-plugins')
  );
}

async function refreshCsrfCookie(): Promise<void> {
  try {
    const res = await fetch('/api/v1/auth/csrf', {
      method: 'GET',
      credentials: 'same-origin',
      cache: 'no-store',
    });
    // Consume body to ensure Set-Cookie headers are committed cleanly
    await res.text();
  } catch {
    // Non-fatal during offline / dev mode checks
  }
}

export function combineSignals(caller?: AbortSignal | null, environment?: AbortSignal): AbortSignal | undefined {
  if (!caller) return environment;
  if (!environment) return caller;
  return AbortSignal.any([caller, environment]);
}

export function reconcileEnvironment(envs: EnvironmentItem[], preferred: string | null): string {
  const available = envs.filter(env => env.status === 'ACTIVE');
  return (available.find(env => env.envCode === preferred) ?? available.find(env => env.defaultEnv)
    ?? available[0])?.envCode ?? '';
}

export async function request<T>(url: string, options?: RequestInit, onHeaders?: (headers: Headers) => void): Promise<T> {
  const method = (options?.method || 'GET').toUpperCase();
  const mergedHeaders = new Headers(options?.headers || {});

  if (options?.body !== undefined && options?.body !== null && !mergedHeaders.has('Content-Type')) {
    mergedHeaders.set('Content-Type', 'application/json');
  }

  if (['POST', 'PUT', 'DELETE', 'PATCH'].includes(method) && !mergedHeaders.has('X-XSRF-TOKEN')) {
    const csrfToken = readCookie('XSRF-TOKEN');
    if (csrfToken) {
      mergedHeaders.set('X-XSRF-TOKEN', csrfToken);
    }
  }

  if (currentEnvCode && !isGlobalEnvExemptUrl(url) && !mergedHeaders.has('X-BDP-Environment')) {
    mergedHeaders.set('X-BDP-Environment', currentEnvCode);
  }

  const envSignal = isGlobalEnvExemptUrl(url) ? undefined : getActiveEnvironmentSignal();
  const signal = combineSignals(options?.signal, envSignal);

  const res = await fetch(url, {
    credentials: 'same-origin',
    ...options,
    headers: mergedHeaders,
    signal,
  });

  signal?.throwIfAborted();
  if (res.status === 401 && !url.startsWith('/api/v1/auth/login')) {
    unauthorizedHandler?.();
  }

  const text = await res.text();
  signal?.throwIfAborted();
  if (res.ok && !text) {
    return undefined as T;
  }

  const requestId=res.headers?.get?.('X-Request-Id')??undefined;
  let parsed: ApiResponse<T> | null = null;
  try {
    parsed = text ? (JSON.parse(text) as ApiResponse<T>) : null;
  } catch {
    throw new ApiError(`HTTP ${res.status}: ${text || res.statusText}`, 'HTTP_ERROR', undefined, res.status, requestId);
  }

  if (res.status === 403 && url !== '/api/v1/auth/me' && typeof window !== 'undefined') {
    window.dispatchEvent(new Event('bdp-policy-changed'));
  }
  if (!res.ok || (parsed && parsed.success === false)) {
    throw new ApiError(
      parsed?.message || `HTTP ${res.status} ${res.statusText}`,
      parsed?.code,
      parsed?.details ?? parsed?.data,
      res.status, requestId,
    );
  }
  onHeaders?.(res.headers);
  return (parsed as ApiResponse<T>).data;
}

// The full feature list is refreshed on demand and on visibility changes. Only
// discard an older read once a newer result (including a denial/error) has arrived.
let featureRead = 0;
let settledFeatureRead = 0;

async function reviewedWrite<T>(url: string, method: 'PUT'|'POST', body: object,
                                version: number, missing: 'DRAFT_REVISION_REQUIRED'|'FEATURE_VERSION_REQUIRED') {
  if (!Number.isSafeInteger(version) || version < 1 || version > 2147483647) {
    throw new ApiError('Review a valid version before submitting', missing, undefined, 400);
  }
  return request<T>(url, {method, body: JSON.stringify(body)});
}

export const bdpApi = {
  // 0. Authentication & CSRF (/api/v1/auth/*)
  refreshCsrf: refreshCsrfCookie,
  // 首次只取身份，避免已被停用的本地環境妨礙登入後重新選擇。
  session: () => request<AuthUser>('/api/v1/auth/me?identity', { cache: 'no-store' }),
  getMe: (signal?: AbortSignal) => request<AuthUser>('/api/v1/auth/me', { cache: 'no-store', signal }),
  login: async (body: LoginRequest): Promise<AuthUser> => {
    if (!readCookie('XSRF-TOKEN')) {
      await refreshCsrfCookie();
    }
    const user = await request<AuthUser>('/api/v1/auth/login', {
      method: 'POST',
      body: JSON.stringify(body),
    });
    await refreshCsrfCookie();
    return user;
  },
  logout: async (): Promise<void> => {
    try {
      await request<void>('/api/v1/auth/logout', { method: 'POST' });
    } finally {
      await refreshCsrfCookie();
    }
  },

  // 0b. Multi-Environment, Multi-Cluster, Plugin Schema, Users & Audit (/api/v1/environments, /clusters, /users, /audit-logs)
  listEnvironments: () => request<EnvironmentItem[]>('/api/v1/environments'),
  createEnvironment: (body: EnvironmentRequest) =>
    request<EnvironmentItem>('/api/v1/environments', { method: 'POST', body: JSON.stringify(body) }),
  updateEnvironment: (id: number, body: EnvironmentRequest) =>
    request<EnvironmentItem>(`/api/v1/environments/${id}`, { method: 'PUT', body: JSON.stringify(body) }),
  deleteEnvironment: (id: number) => request<void>(`/api/v1/environments/${id}`, { method: 'DELETE' }),

  listClusterPlugins: () => request<ComponentPluginDescriptor[]>('/api/v1/cluster-plugins'),
  getClusterPlugin: (typeCode: string) =>
    request<ComponentPluginDescriptor>(`/api/v1/cluster-plugins/${encodeURIComponent(typeCode)}`),

  listClusters: (clusterType?: string) =>
    request<ClusterItem[]>(
      clusterType ? `/api/v1/clusters?clusterType=${encodeURIComponent(clusterType)}` : '/api/v1/clusters',
    ),
  getCluster: (id: number) => request<ClusterItem>(`/api/v1/clusters/${id}`),
  createCluster: (body: ClusterRequest) =>
    request<ClusterItem>('/api/v1/clusters', { method: 'POST', body: JSON.stringify(body) }),
  updateCluster: (id: number, body: ClusterRequest) =>
    request<ClusterItem>(`/api/v1/clusters/${id}`, { method: 'PUT', body: JSON.stringify(body) }),
  deleteCluster: (id: number) => request<void>(`/api/v1/clusters/${id}`, { method: 'DELETE' }),
  testClusterConnection: (body: ClusterTestConnectionRequest) =>
    request<ClusterProbeResponse>('/api/v1/clusters/test-connection', {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  verifyClusterConnection: (id: number, activate = true, healthOnly = false) =>
    request<ClusterProbeResponse>(
      `/api/v1/clusters/${id}/test-connection?activate=${activate ? 'true' : 'false'}&healthOnly=${healthOnly ? 'true' : 'false'}`,
      { method: 'POST' },
    ),

  listUsers: () => request<UserItem[]>('/api/v1/users'),
  createUser: (body: UserCreateRequest) =>
    request<UserItem>('/api/v1/users', { method: 'POST', body: JSON.stringify(body) }),
  updateUser: (id: number, body: UserUpdateRequest) =>
    request<UserItem>(`/api/v1/users/${id}`, { method: 'PUT', body: JSON.stringify(body) }),

  listAuditLogs: (params?: {
    environmentCode?: string;
    resourceType?: string;
    outcome?: string;
    actorUsername?: string;
    keyword?: string;
    limit?: number;
  }, options?: { signal?: AbortSignal; onTotal?: (total: number) => void }) => {
    const qs = new URLSearchParams();
    if (params?.environmentCode) qs.set('environmentCode', params.environmentCode);
    if (params?.resourceType && params.resourceType !== 'ALL') qs.set('resourceType', params.resourceType);
    if (params?.outcome && params.outcome !== 'ALL') qs.set('outcome', params.outcome);
    if (params?.actorUsername?.trim()) qs.set('actorUsername', params.actorUsername.trim());
    if (params?.keyword && params.keyword.trim()) qs.set('keyword', params.keyword.trim());
    if (params?.limit !== undefined) qs.set('limit', String(params.limit));
    const query = qs.toString();
    return request<AuditLogItem[]>(query ? `/api/v1/audit-logs?${query}` : '/api/v1/audit-logs',
      { signal: options?.signal }, headers => {
        const total = headers.get('X-Total-Count');
        if (total && /^\d+$/.test(total)) options?.onTotal?.(Number(total));
      });
  },

  // 1. Cluster Ops & Telemetry (GET = pure read-only cached health; POST /probe = active probe)
  inspectAllComponents: () => request<ComponentHealthReport[]>('/api/v1/ops/components'),
  inspectComponent: (instanceCode: string) =>
    request<ComponentHealthReport>(`/api/v1/ops/components/${encodeURIComponent(instanceCode)}/health`),
  probeAllComponents: () =>
    request<ComponentHealthReport[]>('/api/v1/ops/components/probe', { method: 'POST' }),
  probeComponent: (instanceCode: string) =>
    request<ComponentHealthReport>(`/api/v1/ops/components/${encodeURIComponent(instanceCode)}/probe`, {
      method: 'POST',
    }),
  listOpsProviders: () => request<OpsProviderInfo[]>('/api/v1/ops/providers'),

  // 2. Shared DataSource & HBase Asset Registry
  listDatasources: (type?: DatasourceType, signal?: AbortSignal) =>
    request<DatasourceAsset[]>(type ? `/api/v1/datasources?type=${type}` : '/api/v1/datasources',{signal,cache:'no-store'}),
  createDatasource: (body: DatasourceRequest) =>
    request<DatasourceAsset>('/api/v1/datasources', { method: 'POST', body: JSON.stringify(body) }),
  updateDatasource: (id: number, body: DatasourceRequest) =>
    request<DatasourceAsset>(`/api/v1/datasources/${id}`, { method: 'PUT', body: JSON.stringify(body) }),
  deleteDatasource: (id: number) => request<void>(`/api/v1/datasources/${id}`, { method: 'DELETE' }),
  testDatasourceConnection: (body: DatasourceRequest) =>
    request<ConnectivityCheckResult>('/api/v1/datasources/test-connection', {
      method: 'POST',
      body: JSON.stringify(body),
    }),

  // 3. Flink Compute Job Center
  listJobs: (signal?: AbortSignal) => request<ComputeJob[]>('/api/v1/jobs', {signal}),
  launchJob: (body: ComputeJobLaunchRequest, signal?: AbortSignal) =>
    request<ComputeJob>('/api/v1/jobs', { signal, method: 'POST', body: JSON.stringify(body) }),
  reconcileJob: (id: number, attemptId: number, externalAppId: string) =>
    request<ComputeJob>(`/api/v1/jobs/${id}/reconcile`, { method: 'POST', body: JSON.stringify({ attemptId, externalAppId }) }),
  syncJob: (id: number) => request<ComputeJob>(`/api/v1/jobs/${id}/sync`, { method: 'POST' }),
  cancelJob: (id: number) => request<ComputeJob>(`/api/v1/jobs/${id}/cancel`, { method: 'POST' }),

  // 4. AI Real-Time Feature Center
  listFeatures: (status?: number) => {
    if (status !== undefined) return request<FeatureMeta[]>(`/api/v1/features?status=${status}`);
    const read = ++featureRead;
    return request<FeatureMeta[]>('/api/v1/features').finally(() => {
      if (read < settledFeatureRead) throw new DOMException('Superseded feature list', 'AbortError');
      settledFeatureRead = read;
    });
  },
  getFeature: (id: number) => request<FeatureMeta>(`/api/v1/features/${id}`),
  rebackfillFeature: (id: number, body: RebackfillRequest) =>
    reviewedWrite<FeatureMeta>(`/api/v1/features/${id}/rebackfill`, 'POST', body, body?.expectedVersion, 'FEATURE_VERSION_REQUIRED'),
  listFeatureVersions: (id: number) =>
    request<FeatureVersionSnapshot[]>(`/api/v1/features/${id}/versions`, { cache: 'no-store' }),
  rollbackFeature: (id: number, body: FeatureRollbackRequest) =>
    reviewedWrite<FeatureMeta>(`/api/v1/features/${id}/rollback`, 'POST', body, body?.expectedVersion, 'FEATURE_VERSION_REQUIRED'),
  createDraft: (body: FeatureDraftRequest) =>
    request<FeatureDraftResponse>('/api/v1/features/draft', { method: 'POST', body: JSON.stringify(body) }),
  getDraft: (draftId: string) =>
    request<FeatureDraftResponse>(`/api/v1/features/draft/${encodeURIComponent(draftId)}`, {cache: 'no-store'}),
  reviseDraft: (
    draftId: string,
    body: {
      expectedRevision: number;
      alignAggregation?: string;
      promptAdjustment?: string;
      dimensions?: string[];
      metricType?: string;
      windowType?: string;
      sinkDatasourceId?: number;
      editedGroovyScript?: string;
      editedPythonScript?: string;
    },
  ) => reviewedWrite<FeatureDraftResponse>(`/api/v1/features/draft/${draftId}`, 'PUT', body, body?.expectedRevision, 'DRAFT_REVISION_REQUIRED'),
  validateScripts: (groovyScript: string, pythonScript: string) =>
    request<ScriptValidationResult>('/api/v1/features/validate', {
      method: 'POST',
      body: JSON.stringify({ groovyScript, pythonScript }),
    }),
  confirmDraft: (draftId: string, body: { expectedRevision: number; confirmedBy?: string; cutoffTs?: number; dryRunBackfill?: boolean; jobId?: number }) =>
    reviewedWrite<FeatureConfirmation>(`/api/v1/features/draft/${draftId}/confirm`, 'POST', body, body?.expectedRevision, 'DRAFT_REVISION_REQUIRED'),
  queryFeatureValue: (featureId: number, body: { dimensions?: Record<string, string>; compositeKey?: string }) =>
    request<FeatureValueQueryResponse>(`/api/v1/features/${featureId}/query-value`, {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  verifyFeature: (
    featureId: number,
    body: {
      diagnosticOnly?: boolean;
      tolerance?: number;
      sampleKeys?: Record<string, string>[];
      compositeKeys?: string[];
      sampleLimit?: number;
    },
  ) =>
    request<FeatureVerifyResponse>(`/api/v1/features/${featureId}/verify`, {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  listVerifyLogs: (featureId: number) => request<FeatureVerifyResponse[]>(`/api/v1/features/${featureId}/verify-logs`),

  // 5. Persistent Local Multi-Turn AI Feature Dialogue & Runtime Model Config (/api/v1/ai/*)
  getAiStatus: (signal?: AbortSignal) => request<AiStatusResponse>('/api/v1/ai/status', { signal }),
  listAiModels: (provider?: string, signal?: AbortSignal) => {
    const qs = provider && provider.trim() ? `?provider=${encodeURIComponent(provider.trim())}` : '';
    return request<AiDiscoveredModel[]>(`/api/v1/ai/models${qs}`, { signal });
  },
  getAiConfig: (signal?: AbortSignal) => request<AiModelConfigResponse>('/api/v1/ai/config', { signal }),
  updateAiConfig: (body: AiModelConfigUpdateRequest, signal?: AbortSignal) =>
    request<AiModelConfigResponse>('/api/v1/ai/config', {
      method: 'PUT',
      body: JSON.stringify(body),
      signal,
    }),
  testAiConfig: (body: AiModelConfigUpdateRequest, signal?: AbortSignal) =>
    request<AiStatusResponse>('/api/v1/ai/config/test', {
      method: 'POST',
      body: JSON.stringify(body),
      signal,
    }),
  resetAiConfig: (
    optVersion: number,
    environmentId?: number | null,
    environmentCode?: string | null,
    signal?: AbortSignal,
  ) => {
    const params = new URLSearchParams();
    params.set('optVersion', String(optVersion));
    if (typeof environmentId === 'number' && Number.isFinite(environmentId)) {
      params.set('environmentId', String(environmentId));
    }
    if (environmentCode && environmentCode.trim()) {
      params.set('environmentCode', environmentCode.trim());
    }
    return request<AiModelConfigResponse>(`/api/v1/ai/config?${params.toString()}`, {
      method: 'DELETE',
      signal,
    });
  },
  listAiSessions: (signal?: AbortSignal) => request<AiSessionSummary[]>('/api/v1/ai/sessions', {signal}),
  createAiSession: (body?: {
    datasourceId?: number;
    sinkDatasourceId?: number;
    jobId?: number;
    storageType?: string;
    targetTable?: string;
    locale?: string;
  }, signal?: AbortSignal) =>
    request<AiSessionResponse>('/api/v1/ai/sessions', {
      signal,
      method: 'POST',
      body: JSON.stringify(body || {}),
    }),
  getAiSession: (sessionId: string, signal?: AbortSignal) =>
    request<AiSessionResponse>(`/api/v1/ai/sessions/${encodeURIComponent(sessionId)}`, {signal}),
  sendAiTurn: (
    sessionId: string,
    body: {
      message: string;
      rulesOnly?: boolean;
      modelConsent?: {
        confirmed: true; environmentId?: number | null; optVersion?: number | null;
        providerId: string; modelName: string; destination: string; sessionId: string; turnCount: number;
        datasourceId?: number; sinkDatasourceId?: number; jobId?: number;
        datasourceVersion?: number; sinkDatasourceVersion?: number;
        lookupDatasourceId?: number; lookupDatasourceVersion?: number;
      };
      expectedTurnCount?: number;
      bucketOfferId?: string;
      datasourceId?: number;
      sinkDatasourceId?: number;
      jobId?: number;
      storageType?: string;
      targetTable?: string;
      locale?: string;
    },
    signal?: AbortSignal,
  ) =>
    request<AiDialogueTurnResponse>(`/api/v1/ai/sessions/${encodeURIComponent(sessionId)}/turns`, {
      signal, method: 'POST',
      body: JSON.stringify(body),
    }),
  resetAiSession: (sessionId: string) =>
    request<AiSessionResponse>(`/api/v1/ai/sessions/${encodeURIComponent(sessionId)}/reset`, {
      method: 'POST',
    }),

  // 6. Confirmed Feature Knowledge Base (/api/v1/knowledge/features)
  searchFeatureKnowledge: (q?: string, status?: number) => {
    const params = new URLSearchParams();
    if (q && q.trim()) params.set('q', q.trim());
    if (status !== undefined) params.set('status', String(status));
    const qs = params.toString();
    return request<FeatureKnowledgeItem[]>(qs ? `/api/v1/knowledge/features?${qs}` : '/api/v1/knowledge/features');
  },
  getFeatureKnowledge: (featureCode: string) =>
    request<FeatureKnowledgeItem>(`/api/v1/knowledge/features/${encodeURIComponent(featureCode)}`),
  rebuildFeatureKnowledge: () =>
    request<FeatureKnowledgeRebuildResponse>('/api/v1/knowledge/features/rebuild', { method: 'POST' }),

  // 7. Data Explorer (Kafka UI + HBase Browser & SQL)
  explorerClusters: (signal?:AbortSignal) => request<ExplorerClustersResponse>('/api/v1/explorer/clusters',{signal}),
  kafkaOverview: (clusterId: string) =>
    request<KafkaOverview>(`/api/v1/explorer/kafka/${encodeURIComponent(clusterId)}/overview`),
  kafkaTopics: (clusterId: string, includeInternal = false) =>
    request<KafkaTopicSummary[]>(
      `/api/v1/explorer/kafka/${encodeURIComponent(clusterId)}/topics?includeInternal=${includeInternal ? 'true' : 'false'}`,
    ),
  kafkaCreateTopic: (clusterId: string, body: KafkaCreateTopicRequest) =>
    request<KafkaTopicSummary>(`/api/v1/explorer/kafka/${encodeURIComponent(clusterId)}/topics`, {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  kafkaTopicDetail: (clusterId: string, topic: string) =>
    request<KafkaTopicDetail>(
      `/api/v1/explorer/kafka/${encodeURIComponent(clusterId)}/topics/${encodeURIComponent(topic)}`,
    ),
  kafkaBrowseMessages: (
    clusterId: string,
    topic: string,
    params: {
      partition?: number;
      seek?: 'LATEST' | 'EARLIEST' | 'OFFSET' | 'TIMESTAMP';
      offset?: number;
      timestamp?: number;
      limit?: number;
      keyword?: string;
    },
  ) => {
    const qs = new URLSearchParams();
    if (params.partition !== undefined) qs.set('partition', String(params.partition));
    if (params.seek) qs.set('seek', params.seek);
    if (params.offset !== undefined && !Number.isNaN(params.offset)) qs.set('offset', String(params.offset));
    if (params.timestamp !== undefined && !Number.isNaN(params.timestamp)) qs.set('timestamp', String(params.timestamp));
    if (params.limit !== undefined) qs.set('limit', String(params.limit));
    if (params.keyword && params.keyword.trim()) qs.set('keyword', params.keyword.trim());
    return request<KafkaMessageBrowseResponse>(
      `/api/v1/explorer/kafka/${encodeURIComponent(clusterId)}/topics/${encodeURIComponent(topic)}/messages?${qs.toString()}`,
    );
  },
  kafkaProduceMessage: (clusterId: string, topic: string, body: KafkaProduceRequest) =>
    request<KafkaProduceResponse>(
      `/api/v1/explorer/kafka/${encodeURIComponent(clusterId)}/topics/${encodeURIComponent(topic)}/messages`,
      { method: 'POST', body: JSON.stringify(body) },
    ),
  kafkaConsumerGroups: (clusterId: string) =>
    request<KafkaConsumerGroupSummary[]>(
      `/api/v1/explorer/kafka/${encodeURIComponent(clusterId)}/consumer-groups`,
    ),
  kafkaConsumerGroupDetail: (clusterId: string, groupId: string) =>
    request<KafkaConsumerGroupDetail>(
      `/api/v1/explorer/kafka/${encodeURIComponent(clusterId)}/consumer-groups/${encodeURIComponent(groupId)}`,
    ),
  hbaseNamespaces: (clusterId: string) =>
    request<HBaseNamespaceInfo[]>(`/api/v1/explorer/hbase/${encodeURIComponent(clusterId)}/namespaces`),
  hbaseTables: (clusterId: string, namespace?: string) => {
    const qs = namespace && namespace.trim() ? `?namespace=${encodeURIComponent(namespace.trim())}` : '';
    return request<HBaseTableSummary[]>(`/api/v1/explorer/hbase/${encodeURIComponent(clusterId)}/tables${qs}`);
  },
  hbaseTableDetail: (clusterId: string, table: string) =>
    request<HBaseTableDetail>(
      `/api/v1/explorer/hbase/${encodeURIComponent(clusterId)}/tables/${encodeURIComponent(table)}`,
    ),
  hbaseBrowseRows: (
    clusterId: string,
    table: string,
    params: { prefix?: string; limit?: number } & ({startRow?:string;cursor?:never}|{cursor:string;startRow?:never}),
    signal?: AbortSignal,
  ) => {
    const qs = new URLSearchParams();
    if (params.cursor !== undefined) qs.set('cursor',params.cursor);
    else if (params.startRow) qs.set('startRow', params.startRow);
    if (params.prefix) qs.set('prefix', params.prefix);
    if (params.limit !== undefined) qs.set('limit', String(params.limit));
    return request<HBaseRowPageResponse>(
      `/api/v1/explorer/hbase/${encodeURIComponent(clusterId)}/tables/${encodeURIComponent(table)}/rows?${qs.toString()}`, {signal},
    );
  },
  hbaseExecuteSql: (clusterId: string, sql: string, limit?: number, signal?:AbortSignal) =>
    request<HBaseSqlQueryResponse>(`/api/v1/explorer/hbase/${encodeURIComponent(clusterId)}/sql`, {
      method: 'POST',
      signal, body: JSON.stringify(limit !== undefined ? { sql, limit } : { sql }),
    }),
  dorisDatabases: (clusterId: string, includeSystem = false, options?: { signal?: AbortSignal }) =>
    request<DorisDatabaseInfo[]>(
      `/api/v1/explorer/doris/${encodeURIComponent(clusterId)}/databases?includeSystem=${includeSystem ? 'true' : 'false'}`,
      { signal: options?.signal },
    ),
  dorisTables: (clusterId: string, database: string, options?: { signal?: AbortSignal }) =>
    request<DorisTableSummary[]>(
      `/api/v1/explorer/doris/${encodeURIComponent(clusterId)}/databases/${encodeURIComponent(database)}/tables`,
      { signal: options?.signal },
    ),
  dorisTableSchema: (clusterId: string, database: string, table: string, options?: { signal?: AbortSignal }) =>
    request<DorisTableSchemaResponse>(
      `/api/v1/explorer/doris/${encodeURIComponent(clusterId)}/databases/${encodeURIComponent(database)}/tables/${encodeURIComponent(table)}/schema`,
      { signal: options?.signal },
    ),
  dorisExecuteSql: (
    clusterId: string,
    sql: string,
    options?: { database?: string; limit?: number; signal?: AbortSignal },
  ) => {
    const payload: { sql: string; database?: string; limit?: number } = { sql };
    if (options?.database !== undefined) {
      payload.database = options.database.trim();
    }
    if (options?.limit !== undefined) {
      payload.limit = options.limit;
    }
    return request<DorisSqlQueryResponse>(
      `/api/v1/explorer/doris/${encodeURIComponent(clusterId)}/sql`,
      {
        method: 'POST',
        body: JSON.stringify(payload),
        signal: options?.signal,
      },
    );
  },
};
