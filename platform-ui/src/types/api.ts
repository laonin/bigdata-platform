export interface ApiResponse<T> {
  success: boolean;
  code?: string;
  message?: string;
  data: T;
  details?: unknown;
}

export type UserRole = 'ADMIN' | 'OPERATOR' | 'VIEWER';

export interface AuthUser {
  permissions?: string[];
  permissionVersion?: number;
  id: number;
  username: string;
  displayName: string;
  role: UserRole;
  status: string;
  authEnabled?: boolean;
}

export interface LoginRequest {
  username: string;
  password: string;
}

export interface EnvironmentItem {
  id: number;
  envCode: string;
  envName: string;
  description?: string | null;
  defaultEnv: boolean;
  status: string;
  optVersion?: number;
  createdAt?: string;
  updatedAt?: string;
}

export interface EnvironmentRequest {
  envCode: string;
  envName: string;
  description?: string;
  defaultEnv?: boolean;
  status?: string;
  optVersion?: number;
}

export interface JsonSchemaProperty {
  type?: 'string' | 'integer' | 'number' | 'boolean' | 'array' | 'object' | string;
  title?: string;
  description?: string;
  default?: unknown;
  enum?: string[];
  format?: 'password' | 'textarea' | string;
  minimum?: number;
  maximum?: number;
  minLength?: number;
  maxLength?: number;
  pattern?: string;
  items?: {
    type?: string;
    pattern?: string;
    enum?: string[];
  };
}

export interface JsonSchemaObject {
  type?: string;
  title?: string;
  description?: string;
  required?: string[];
  properties?: Record<string, JsonSchemaProperty>;
}

export interface ComponentPluginDescriptor {
  typeCode: string;
  displayName: string;
  category: string;
  defaultVersion?: string;
  experimental: boolean;
  capabilities: string[];
  supportedDeploymentModes: string[];
  connectionSchema: JsonSchemaObject;
  secretSchema: JsonSchemaObject;
}

export type ClusterStatus = 'PENDING_VERIFICATION' | 'ACTIVE' | 'DISABLED' | 'FENCED_COLLISION' | string;

export interface ClusterItem {
  id: number;
  environmentId: number;
  environmentCode: string;
  clusterCode: string;
  clusterName: string;
  clusterType: string;
  version?: string | null;
  deploymentMode?: string | null;
  connectionConfig: Record<string, unknown>;
  secretConfig: Record<string, unknown>;
  secretKeys: string[];
  physicalClusterId?: string | null;
  defaultCluster: boolean;
  status: ClusterStatus;
  configVersion: number;
  optVersion?: number;
  healthStatus: string;
  lastHealth?: Record<string, unknown> | null;
  lastCheckedAt?: string | null;
  createdAt?: string;
  updatedAt?: string;
}

export interface ClusterRequest {
  environmentCode?: string;
  clusterCode: string;
  clusterName: string;
  clusterType: string;
  version?: string;
  deploymentMode?: string;
  connectionConfig: Record<string, unknown>;
  secretConfig?: Record<string, unknown>;
  defaultCluster?: boolean;
  status?: string;
  verifyNow?: boolean;
  optVersion?: number;
}

export interface ClusterTestConnectionRequest {
  environmentCode?: string;
  clusterCode?: string;
  clusterType: string;
  connectionConfig: Record<string, unknown>;
  secretConfig?: Record<string, unknown>;
}

export interface ClusterProbeResponse {
  clusterId?: number | null;
  clusterCode?: string | null;
  clusterType: string;
  reachable: boolean;
  healthStatus: string;
  clusterStatus?: string | null;
  physicalClusterId?: string | null;
  detectedVersion?: string | null;
  message: string;
  latencyMs: number;
  configVersion?: number | null;
  fencedCollision: boolean;
  metrics: Record<string, unknown>;
  checkedAt: string;
}

export interface UserItem {
  id: number;
  username: string;
  displayName: string;
  role: UserRole;
  status: 'ACTIVE' | 'DISABLED' | string;
  lastLoginAt?: string | null;
  createdAt?: string;
  updatedAt?: string;
}

export interface UserCreateRequest {
  username: string;
  displayName: string;
  password: string;
  role: UserRole;
  status?: string;
}

export interface UserUpdateRequest {
  displayName?: string;
  password?: string;
  role?: UserRole;
  status?: string;
}

export interface AuditLogItem {
  id: number;
  requestId: string;
  environmentCode?: string | null;
  actorUsername: string;
  actorRole?: string | null;
  action: string;
  resourceType: string;
  resourceId?: string | null;
  outcome: 'SUCCESS' | 'DENIED' | 'FAILED' | string;
  changedFieldsJson?: string | null;
  clientIp?: string | null;
  detailMessage?: string | null;
  createdAt: string;
}

export interface ComponentHealthReport {
  instanceCode: string;
  componentType: 'KAFKA' | 'HBASE' | 'FLINK' | 'DORIS' | string;
  displayName: string;
  version: string;
  status: 'UP' | 'DEGRADED' | 'DOWN' | 'UNKNOWN' | string;
  endpointSummary: string;
  latencyMs: number;
  message: string;
  metrics: Record<string, unknown>;
  checkedAt: string;
}

export interface OpsProviderInfo {
  componentType: string;
  providerClass: string;
  supportedOperations: string[];
}

export type DatasourceType = 'KAFKA' | 'HBASE_LOOKUP' | 'DORIS' | 'HBASE_SINK' | 'DORIS_SINK';

export interface DatasourceAsset {
  catalogIssue?: 'DORIS_USERNAME_REQUIRED';
  id: number;
  environmentId?: number;
  environmentCode?: string;
  clusterId?: number | null;
  clusterCode?: string | null;
  tableName?: string | null;
  datasourceCode: string;
  datasourceName: string;
  datasourceType: DatasourceType;
  eventFormat?: string | null;
  discriminatorField?: string | null;
  connectionConfig: Record<string, unknown>;
  secretConfig?: Record<string, unknown>;
  secretKeys?: string[];
  schemaMetadata: Record<string, unknown>;
  candidateDimensions: string[];
  storageBinding: Record<string, unknown>;
  physicalVerified?: boolean;
  version: number;
  status: string;
  createdAt?: string;
  updatedAt?: string;
}

export interface DatasourceRequest {
  expectedVersion?: number;
  clusterId?: number | null;
  tableName?: string | null;
  datasourceCode: string;
  datasourceName: string;
  datasourceType: DatasourceType;
  eventFormat?: string | null;
  discriminatorField?: string | null;
  connectionConfig: Record<string, unknown>;
  secretConfig?: Record<string, unknown>;
  schemaMetadata?: Record<string, unknown>;
  candidateDimensions?: string[];
  storageBinding?: Record<string, unknown>;
  status?: string;
  verifyConnectivity?: boolean;
}

export interface ConnectivityCheckResult {
  reachable: boolean;
  endpoint: string;
  latencyMs: number;
  diagnostic: string;
  physicalClusterId?: string | null;
  physicalVerified?: boolean;
  status?: string;
}

export interface DatasourceImpactedConsumer {
  type: 'STREAMING_JOB' | 'OFFLINE_TASK' | 'FEATURE' | string;
  id: number;
  code: string;
  name?: string | null;
  state: string;
}

export interface AttemptLogResponse {
  jobId: number;
  jobCode: string;
  attemptId: number;
  attemptNo?: number | null;
  attemptStatus?: string | null;
  errorSource: 'ATTEMPT' | 'JOB_SUMMARY' | string;
  errorMessage: string;
  totalLines: number;
  query: string;
  matchedLineNumbers: number[];
}

export interface ComputeJob {
  id: number;
  environmentId?: number;
  flinkClusterId?: number | null;
  flinkClusterCode?: string | null;
  deploymentMode?: string | null;
  submissionMode?: string | null;
  activeAttemptId?: number | null;
  attemptNo?: number | null;
  errorAttemptId?: number | null;
  errorSource?: 'ATTEMPT' | 'JOB_SUMMARY' | string | null;
  attemptStatus?: string | null;
  externalAppId?: string | null;
  jobCode: string;
  jobName: string;
  engineType: string;
  flinkJobId: string;
  flinkRestUrl?: string | null;
  datasourceIds: number[];
  sinkIds: number[];
  parallelism: number;
  jobConfig: Record<string, unknown>;
  status: string;
  errorMessage?: string | null;
  createdAt?: string;
  updatedAt?: string;
}

export interface ComputeJobLaunchRequest {
  createOnly: true;
  jobCode: string;
  jobName: string;
  flinkClusterId?: number | null;
  flinkRestUrl?: string;
  datasourceIds: number[];
  sinkIds: number[];
  expectedSourceVersions: Record<string,number>;
  expectedSinkVersions: Record<string,number>;
  parallelism?: number;
  jobConfig?: Record<string, unknown>;
}

export interface ScriptViolation {
  language: 'GROOVY' | 'PYTHON' | string;
  ruleCode: string;
  lineNumber: number;
  message: string;
}

export interface ScriptValidationResult {
  valid: boolean;
  violations: ScriptViolation[];
}

export interface CoreLogicSummary {
  versionOperation?: 'INITIAL_PUBLISH' | 'REBUILD' | 'ROLLBACK' | string | null;
  restoredFromVersion?: number | null;
  rollbackReason?: string | null;
  naming?: {nameTemplate?: string | null; automaticCode: boolean; alignedFrom?: string | null} | null;
  featureCode: string;
  featureName: string;
  sourceDatasourceCode: string;
  sourceTable: string;
  dimensions: string[];
  filterConditions: string[];
  hbaseLookups: string[];
  offlineFxTable?: string | null;
  offlineDatabase?: string | null;
  fxTable?: string | null;
  amountField?: string | null;
  filterBizType?: string | null;
  fxQualifier?: string | null;
  metricType: string;
  accumulatorType: string;
  windowType: string;
  windowSizeSeconds?: number | null;
  windowDescription: string;
  formulaDescription: string;
  cutoffStrategy: string;
  verifiedCutoverTs?: number | null;
  requiresOfflineBackfill: boolean;
  targetStorage: string;
  targetTable: string;
  generationMode?: string;
  generationModeNotice?: string;
  providerId?: string | null;
  modelName?: string | null;
  skillVersion?: string | null;
  dialogueSessionId?: string | null;
  dialogueTurnIndex?: number | null;
}

export interface FeatureDraftResponse {
  environmentId?: number;
  fxReviewRequired?: boolean;
  fxReviewPolicy?: string | null;
  reviewedUtcBucketMs?: number | null;
  aggregationReview?: {
    declared: string;
    realtime: string | null;
    offline: string | null;
    conflict: boolean;
    canAlign: boolean;
    suggestedName?: string | null;
    suggestedCode?: string | null;
  } | null;
  draftId: string;
  stage: 'DRAFT_REVIEW' | 'CONFIRMED' | string;
  revision: number;
  datasourceId: number;
  sinkDatasourceId?: number | null;
  jobId?: number | null;
  lookupDatasourceIds: number[];
  coreLogicSummary: CoreLogicSummary;
  groovyScript: string;
  pythonScript: string;
  templateDigest?: string | null;
  scriptOrigin?: 'COMPILER_TEMPLATE' | 'ADMIN_CUSTOM' | string;
  validationResult: ScriptValidationResult;
  createdAt?: string;
  updatedAt?: string;
}

export interface FeatureDraftRequest {
  prompt: string;
  featureCode?: string;
  featureName?: string;
  datasourceId?: number;
  sinkDatasourceId?: number;
  jobId?: number;
  sourceTable?: string;
  dimensions?: string[];
  lookupDatasourceIds?: number[];
  fxQualifier?: string;
  metricType?: string;
  windowType?: string;
  windowSizeSeconds?: number;
  storageType?: string;
  targetTable?: string;
  amountField?: string;
  filterTypeValue?: string;
}

export interface RebackfillRequest {
  expectedVersion: number;
  cutoffTs?: number;
  jobId?: number;
}

export interface FeatureVersionSnapshot {
  snapshotId: string;
  featureId: number;
  version: number;
  active: boolean;
  operation: 'INITIAL_PUBLISH' | 'REBUILD' | 'ROLLBACK' | string;
  restoredFromVersion?: number | null;
  reason?: string | null;
  cutoffTs?: number | null;
  scriptOrigin?: 'COMPILER_TEMPLATE' | 'ADMIN_CUSTOM' | string | null;
  templateDigest?: string | null;
  sinkDatasourceId?: number | null;
  targetTable?: string | null;
  storageType?: string | null;
  coreLogicSummary?: CoreLogicSummary | null;
  groovyScript: string;
  pythonScript?: string | null;
  actor?: string | null;
  createdAt?: string | null;
}

export interface FeatureRollbackRequest {
  expectedVersion: number;
  targetVersion: number;
  cutoffTs: number;
  jobId?: number;
  approvalConfirmed: boolean;
  reason: string;
}

export type FeatureConfirmation = FeatureMeta | (Omit<FeatureMeta, 'id'> & {
  id?: null;
  backfillStatus: 'DRY_RUN_COMPLETED' | 'DRY_RUN_FAILED';
});

export interface FeatureMeta {
  id: number;
  environmentId?: number;
  featureCode: string;
  featureName: string;
  version: number;
  datasourceId: number;
  sinkDatasourceId?: number | null;
  jobId?: number | null;
  sourceTable: string;
  dimensions: string[];
  lookupDatasourceIds: number[];
  metricType: string;
  windowType: string;
  windowSizeSeconds?: number | null;
  cutoffTs?: number | null;
  storageType: string;
  targetTable: string;
  coreLogicSummary?: CoreLogicSummary | null;
  groovyScript: string;
  pythonScript: string;
  templateDigest?: string | null;
  scriptOrigin?: 'COMPILER_TEMPLATE' | 'ADMIN_CUSTOM' | string;
  lifecycleStage?: 'REPLAYING' | 'WARMING_UP' | 'ONLINE' | 'PENDING_LOAD' | 'FAILED' | 'DISABLED' | string;
  lateDroppedEvents?: number;
  status: number; // 0=PENDING_LOAD, 1=ONLINE, 2=FAILED, 3=DISABLED
  baselineValid?: boolean;
  baselineInvalidReason?: string | null;
  backfillStatus: string;
  backfillMessage?: string | null;
  errorMessage?: string | null;
  ackedSubtasks: number;
  totalSubtasks: number;
  latestVerifyStatus?: string | null;
  latestVerifiedAt?: string | null;
  createdAt?: string;
  updatedAt?: string;
}

export interface FeatureValueQueryResponse {
  featureId: number;
  featureCode: string;
  featureName: string;
  status: number;
  storageType: string;
  targetTable: string;
  compositeKey: string;
  dimensions: Record<string, string>;
  found: boolean;
  baseVal: number | string;
  rtDelta: number | string;
  totalVal: number | string;
  version?: number;
  cutoffTs?: number;
  updatedAt?: number;
  message: string;
}

export interface FeatureVerifyItem {
  compositeKey: string;
  onlineValue: number | string | null;
  offlineExpectedValue: number | string | null;
  baseVal?: number | string | null;
  rtDelta?: number | string | null;
  delta: number | string;
  passed: boolean;
  note: string;
}

export interface FeatureVerifyResponse {
  logId: number;
  featureId: number;
  featureCode: string;
  storageType: string;
  verifyStatus: 'PASSED' | 'FAILED' | string;
  tolerance: number | string;
  sampleCount: number;
  mismatchCount: number;
  verifiedAt: string;
  offlineSql?: string;
  items: FeatureVerifyItem[];
}

export interface AiDiscoveredModel {
  name: string;
  providerId: string;
  family?: string | null;
  parameterSize?: string | null;
  quantizationLevel?: string | null;
  sizeBytes?: number | null;
  modifiedAt?: string | null;
  active: boolean;
}

export interface AiCliProviderInfo {
  providerId: string;
  displayName: string;
  modelName: string;
  enabled: boolean;
  available: boolean;
  localOnly: boolean;
  destination: 'MAY_LEAVE' | string;
  endpointSummary: string;
  disclosure: string;
  models?: string[];
}

export interface AiStatusResponse {
  environmentId?: number | null;
  environmentCode?: string | null;
  optVersion?: number | null;
  enabled: boolean;
  reachable: boolean;
  modelAvailable: boolean;
  localOnly: boolean;
  modelDestination?: 'LOOPBACK' | 'LOCAL_ONLY' | 'MAY_LEAVE' | 'UNKNOWN' | 'DISABLED';
  providerId: string;
  availableProviders: string[];
  localCliEnabled?: boolean;
  cliProviders?: AiCliProviderInfo[];
  modelName: string;
  endpointSummary: string;
  configSource?: 'SERVER_DEFAULT' | 'RUNTIME_OVERRIDE' | string;
  installedModels?: AiDiscoveredModel[];
  skillId: string;
  skillVersion: string;
  skillChecksum: string;
  maxTurnsPerSession: number;
  message: string;
}

export interface AiModelConfigResponse {
  environmentId?: number | null;
  environmentCode: string;
  configSource: 'SERVER_DEFAULT' | 'RUNTIME_OVERRIDE' | string;
  optVersion: number;
  updatedBy?: string | null;
  updatedAt?: string | null;
  provider: 'ollama' | 'openai-compatible' | 'disabled' | 'agy' | 'codex-cli' | 'claude-cli' | string;
  availableProviders: string[];
  localCliEnabled?: boolean;
  cliProviders?: AiCliProviderInfo[];
  ollama: {
    baseUrl: string;
    model: string;
    timeoutSeconds: number;
    numCtx: number;
    temperature: number;
    think: boolean;
    allowedHosts: string[];
  };
  openai: {
    baseUrl: string;
    model: string;
    hasApiKey: boolean;
    apiKeyMasked: string;
    timeoutSeconds: number;
    temperature: number;
    maxTokens: number;
    structuredOutputMode: 'json_schema' | 'json_object' | string;
    allowInsecureHttp: boolean;
    allowedHosts: string[];
  };
  localCli?: {
    agyModel?: string;
    codexModel?: string;
    claudeModel?: string;
  };
}

export interface AiModelConfigUpdateRequest {
  environmentId?: number | null;
  environmentCode?: string | null;
  optVersion: number;
  provider: string;
  verifyConnectivity?: boolean;
  ollama?: {
    baseUrl?: string;
    model?: string;
    timeoutSeconds?: number;
    numCtx?: number;
    temperature?: number;
    think?: boolean;
  };
  openai?: {
    baseUrl?: string;
    model?: string;
    apiKey?: string | null;
    timeoutSeconds?: number;
    temperature?: number;
    maxTokens?: number;
    structuredOutputMode?: string;
  };
  localCli?: {
    agyModel?: string;
    codexModel?: string;
    claudeModel?: string;
  };
}

export interface UnsupportedConstraint {
  requestedConcept: string;
  missingFieldOrCapability: string;
  reason: string;
}

export interface StructuredFeatureIntent {
  sourceDatasourceCode: string;
  sourceTable: string;
  dimensions: string[];
  metricType: string;
  amountField: string;
  windowType: string;
  windowValue?: number;
  windowUnit?: string;
  windowSizeSeconds?: number;
  filterBizType?: string;
  additionalFilterFields?: string[];
  useFxConversion: boolean;
  fxLookupCode?: string;
  targetCurrency?: string;
  storageType?: string;
  targetTable?: string;
  featureName?: string;
}

export interface AiDialogueTurnRecord {
  turnIndex: number;
  userMessage: string;
  status: 'READY_FOR_DRAFT' | 'NEEDS_CLARIFICATION' | 'REJECTED' | 'KNOWLEDGE_ANSWER' | string;
  assistantReply: string;
  clarificationQuestions: string[];
  unsupportedConstraints: UnsupportedConstraint[];
  validationIssues: string[];
  referencedKnowledge?: FeatureKnowledgeItem[];
  draftId?: string | null;
  providerId?: string | null;
  modelName?: string | null;
  configOptVersion?: number | null;
  skillVersion?: string | null;
  latencyMs: number;
  createdAt?: string;
}

export interface AiSessionSummary {
  sessionId: string;
  title: string;
  status: string;
  modelName: string;
  skillVersion: string;
  turnCount: number;
  currentDraftId?: string | null;
  currentDraftStage?: string | null;
  lastMessageAt?: string;
  createdAt?: string;
  updatedAt?: string;
}

export interface AiSessionResponse {
  sessionId: string;
  title?: string;
  status?: string;
  providerId: string;
  modelName: string;
  skillId: string;
  skillVersion: string;
  turnCount: number;
  maxTurns: number;
  defaultDatasourceId?: number | null;
  defaultSinkDatasourceId?: number | null;
  defaultJobId?: number | null;
  defaultStorageType?: string | null;
  defaultTargetTable?: string | null;
  currentIntent?: StructuredFeatureIntent | null;
  currentDraftId?: string | null;
  currentDraft?: FeatureDraftResponse | null;
  turns: AiDialogueTurnRecord[];
  lastMessageAt?: string;
  createdAt?: string;
  updatedAt?: string;
}

export interface AiDialogueTurnResponse {
  bucketOfferId?: string | null;
  restorableTurnIndex?: number | null;
  restateTurnIndex?: number | null;
  reviewVersions?: {source:number; sink:number} | null;
  sessionId: string;
  turnIndex: number;
  maxTurns: number;
  status: 'READY_FOR_DRAFT' | 'NEEDS_CLARIFICATION' | 'REJECTED' | 'KNOWLEDGE_ANSWER' | string;
  assistantReply: string;
  clarificationQuestions: string[];
  unsupportedConstraints: UnsupportedConstraint[];
  validationIssues: string[];
  referencedKnowledge?: FeatureKnowledgeItem[];
  structuredIntent?: StructuredFeatureIntent | null;
  compiledDraftRequest?: FeatureDraftRequest | null;
  draft?: FeatureDraftResponse | null;
  providerId: string;
  modelName: string;
  skillId: string;
  skillVersion: string;
  skillChecksum: string;
  latencyMs: number;
  createdAt?: string;
}

export interface FeatureKnowledgeItem {
  id: number;
  featureId: number;
  featureCode: string;
  featureName: string;
  featureVersion: number;
  featureStatus: number;
  backfillStatus: string;
  sourceDatasourceCode: string;
  sourceTable: string;
  dimensions: string[];
  hbaseLookups: string[];
  metricType: string;
  accumulatorType?: string | null;
  windowType: string;
  windowSizeSeconds?: number | null;
  windowDescription?: string | null;
  formulaDescription?: string | null;
  filterConditions: string[];
  cutoffStrategy?: string | null;
  storageType: string;
  targetTable: string;
  summaryText: string;
  featureCreatedAt?: string | null;
  featureUpdatedAt?: string | null;
  syncedAt?: string | null;
}

export interface FeatureKnowledgeRebuildResponse {
  totalConfirmedFeatures: number;
  upsertedCount: number;
  removedOrphanCount: number;
  rebuiltAt: string;
}

// 7. Data Explorer (Kafka UI + HBase Browser & SQL + Doris SQL)
export interface ExplorerClusterKafka {
  id: string;
  name: string;
  bootstrapServers: string;
  source: string;
}

export interface ExplorerClusterHBase {
  id: string;
  name: string;
  zkQuorum: string;
  zkPort: number;
  source: string;
}

export interface ExplorerClusterDoris {
  id: string;
  name: string;
  feHost: string;
  queryPort: number;
  defaultDatabase?: string;
  source: string;
}

export interface ExplorerClustersResponse {
  kafka: ExplorerClusterKafka[];
  hbase: ExplorerClusterHBase[];
  doris?: ExplorerClusterDoris[];
}

export interface KafkaBrokerInfo {
  id: number;
  host: string;
  port: number;
  rack?: string | null;
}

export interface KafkaOverview {
  clusterId: string;
  kafkaClusterId: string;
  bootstrapServers: string;
  controllerId?: number | null;
  brokerCount: number;
  brokers: KafkaBrokerInfo[];
  topicCount: number;
  internalTopicCount: number;
  totalPartitions: number;
  consumerGroupCount: number;
}

export interface KafkaTopicSummary {
  name: string;
  partitionCount: number;
  replicationFactor: number;
  messageCount: number;
  internal: boolean;
}

export interface KafkaCreateTopicRequest {
  name: string;
  partitions?: number;
  replicationFactor?: number;
  configs?: Record<string, string>;
}

export interface KafkaPartitionInfo {
  partition: number;
  leader: number;
  replicas: number[];
  isr: number[];
  earliestOffset: number;
  latestOffset: number;
  messageCount: number;
}

export interface KafkaConfigEntry {
  name: string;
  value: string | null;
  source: string;
  sensitive: boolean;
  readOnly: boolean;
}

export interface KafkaTopicConsumerGroupSummary {
  groupId: string;
  state: string;
  totalLag: number | null;
  memberCount: number;
}

export interface KafkaTopicDetail {
  name: string;
  internal: boolean;
  partitionCount: number;
  replicationFactor: number;
  messageCount: number;
  partitions: KafkaPartitionInfo[];
  configs: KafkaConfigEntry[];
  consumerGroups: KafkaTopicConsumerGroupSummary[];
}

export interface KafkaDecodedValue {
  text: string | null;
  format: 'NULL' | 'JSON' | 'TEXT' | 'BINARY' | string;
  truncated: boolean;
  originalBytes: number;
}

export interface KafkaMessageItem {
  topic: string;
  partition: number;
  offset: number;
  timestamp: number;
  timestampType: string;
  key: KafkaDecodedValue;
  value: KafkaDecodedValue;
  headers: Record<string, string | null>;
  headerEntries?: Array<{ key: string; value: string | null }>;
}

export interface KafkaMessageBrowseResponse {
  topic: string;
  partition: number;
  seek: string;
  messages: KafkaMessageItem[];
  scannedCount: number;
  truncated: boolean;
  elapsedMs: number;
}

export interface KafkaProduceRequest {
  key?: string | null;
  value: string;
  partition?: number | null;
  headers?: Record<string, string>;
}

export interface KafkaProduceResponse {
  topic: string;
  partition: number;
  offset: number;
  timestamp: number;
}

export interface KafkaConsumerGroupSummary {
  groupId: string;
  state: string;
  coordinator: string;
  memberCount: number;
  topicCount: number;
  totalLag: number | null;
}

export interface KafkaConsumerGroupMember {
  memberId: string;
  clientId: string;
  host: string;
  assignments: string[];
}

export interface KafkaConsumerGroupOffset {
  topic: string;
  partition: number;
  currentOffset: number | null;
  endOffset: number | null;
  lag: number | null;
}

export interface KafkaConsumerGroupDetail {
  groupId: string;
  state: string;
  coordinator: string;
  memberCount: number;
  totalLag: number | null;
  members: KafkaConsumerGroupMember[];
  offsets: KafkaConsumerGroupOffset[];
}

export interface HBaseNamespaceInfo {
  name: string;
  system: boolean;
}

export interface HBaseTableSummary {
  name: string;
  namespace: string;
  qualifier: string;
  columnFamilies: string[];
  enabled: boolean;
  regionCount: number;
  system: boolean;
}

export interface HBaseColumnFamilyDetail {
  name: string;
  maxVersions: number;
  minVersions: number;
  timeToLive: number;
  compression: string;
  bloomFilter: string;
  inMemory: boolean;
  blockCacheEnabled: boolean;
}

export interface HBaseRegionInfo {
  regionName: string;
  encodedName: string;
  startKey: string;
  endKey: string;
  startKeyBinary: boolean;
  endKeyBinary: boolean;
  offline: boolean;
  split: boolean;
}

export interface HBaseTableDetail {
  name: string;
  namespace: string;
  qualifier: string;
  enabled: boolean;
  columnFamilies: HBaseColumnFamilyDetail[];
  regions: HBaseRegionInfo[];
}

export interface HBaseCellValue {
  value: string;
  timestamp: number;
  binary: boolean;
  truncated: boolean;
  originalBytes: number;
}

export interface HBaseRowItem {
  rowkey: string;
  rowkeyBinary: boolean;
  cells: Record<string, HBaseCellValue>;
}

export interface HBaseRowPageResponse {
  table: string;
  columns: string[];
  rows: HBaseRowItem[];
  nextStartRow: string | null;
  nextCursor?: string | null;
  hasMore: boolean;
  elapsedMs: number;
}

export interface HBaseSqlQueryResponse {
  statementType: 'SELECT' | 'COUNT' | 'SHOW_TABLES' | 'DESCRIBE' | string;
  columns: string[];
  rows: Record<string, string | null>[];
  plan: Record<string, unknown>;
  rowCount: number;
  truncated: boolean;
  elapsedMs: number;
}

export interface DorisDatabaseInfo {
  name: string;
  system: boolean;
}

export interface DorisTableSummary {
  name: string;
  database: string;
  tableType: string;
}

export interface DorisColumnInfo {
  field: string;
  type: string;
  nullable: string;
  key: string;
  defaultValue: string | null;
  extra: string;
}

export interface DorisTableSchemaResponse {
  database: string;
  table: string;
  columns: DorisColumnInfo[];
}

export interface DorisSqlQueryResponse {
  statementType: 'SELECT' | 'WITH' | 'SHOW' | 'DESCRIBE' | 'EXPLAIN' | string;
  database: string;
  columns: string[];
  rows: Record<string, string | null>[];
  rowCount: number;
  truncated: boolean;
  elapsedMs: number;
}
