package com.bdp.explorer.cluster;

import org.springframework.transaction.annotation.Transactional;
import com.bdp.cluster.context.EnvironmentContext;
import com.bdp.cluster.context.EnvironmentContextHolder;
import com.bdp.cluster.context.EnvironmentContextResolver;
import com.bdp.cluster.dto.ResolvedClusterConfig;
import com.bdp.cluster.entity.BdpClusterEntity;
import com.bdp.cluster.plugin.BuiltInComponentPlugins;
import com.bdp.cluster.plugin.PluginCapabilities;
import com.bdp.cluster.repository.BdpClusterRepository;
import com.bdp.cluster.service.ClusterService;
import com.bdp.common.domain.DatasourceType;
import com.bdp.common.dto.flink.ResolvedStorageSpecDto;
import com.bdp.common.exception.BdpException;
import com.bdp.common.spi.plugin.ComponentPluginDescriptor;
import com.bdp.common.spi.plugin.ComponentPluginRegistry;
import com.bdp.datasource.dto.DatasourceResponse;
import com.bdp.datasource.service.DatasourceService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Multi-environment Kafka and HBase cluster discovery and credential resolution for Data Explorer.
 * <p>
 * Discovers clusters registered in {@code bdp_cluster} for the active environment with
 * {@code DATA_EXPLORER_KAFKA} / {@code DATA_EXPLORER_HBASE} capabilities (or {@code KAFKA} / {@code HBASE}
 * types), falling back to environment-scoped datasources only when no {@code bdp_cluster} row exists
 * in test fixtures, and strictly blocking cross-environment cluster access.
 */
@Service
public class ExplorerClusterRegistry {

    public static final String DEFAULT_ID = "default";
    private static final TypeReference<LinkedHashMap<String, Object>> MAP_TYPE = new TypeReference<>() {};

    /**
     * Internal-only decrypted Kafka target for {@link ExplorerClientCache}. Never serialized to REST responses.
     */
    public record ResolvedKafkaExplorerTarget(
            KafkaClusterInfo info,
            Map<String, Object> connectionConfig,
            Map<String, Object> secretConfig
    ) {
        public ResolvedKafkaExplorerTarget {
            Objects.requireNonNull(info, "KafkaClusterInfo must not be null");
            connectionConfig = connectionConfig == null
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(connectionConfig));
            secretConfig = secretConfig == null
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(secretConfig));
        }

        @Override
        public String toString() {
            return "ResolvedKafkaExplorerTarget{id='" + info.id()
                    + "', configVersion=" + info.configVersion()
                    + ", secretKeys=" + secretConfig.keySet() + "}";
        }
    }

    /**
     * Internal-only decrypted HBase target for {@link ExplorerClientCache}. Never serialized to REST responses.
     */
    public record ResolvedHBaseExplorerTarget(
            HBaseClusterInfo info,
            Map<String, Object> connectionConfig,
            Map<String, Object> secretConfig
    ) {
        public ResolvedHBaseExplorerTarget {
            Objects.requireNonNull(info, "HBaseClusterInfo must not be null");
            connectionConfig = connectionConfig == null
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(connectionConfig));
            secretConfig = secretConfig == null
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(secretConfig));
        }

        @Override
        public String toString() {
            return "ResolvedHBaseExplorerTarget{id='" + info.id()
                    + "', configVersion=" + info.configVersion()
                    + ", secretKeys=" + secretConfig.keySet() + "}";
        }
    }

    /**
     * Internal-only decrypted Doris target for Doris Explorer SQL execution. Never serialized to REST responses.
     */
    public record ResolvedDorisExplorerTarget(
            DorisClusterInfo info,
            Map<String, Object> connectionConfig,
            Map<String, Object> secretConfig
    ) {
        public ResolvedDorisExplorerTarget {
            Objects.requireNonNull(info, "DorisClusterInfo must not be null");
            connectionConfig = connectionConfig == null
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(connectionConfig));
            secretConfig = secretConfig == null
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(secretConfig));
        }

        @Override
        public String toString() {
            return "ResolvedDorisExplorerTarget{id='" + info.id()
                    + "', configVersion=" + info.configVersion()
                    + ", secretKeys=" + secretConfig.keySet() + "}";
        }
    }

    private final ClusterService clusterService;
    private final BdpClusterRepository clusterRepository;
    private final ComponentPluginRegistry pluginRegistry;
    private final EnvironmentContextResolver environmentContextResolver;
    private final DatasourceService datasourceService;
    private final ObjectMapper objectMapper;
    private final String defaultKafkaBootstrap;
    private final String defaultHBaseZkQuorum;
    private final int defaultHBaseZkPort;
    private final String defaultDorisFeHost;
    private final int defaultDorisQueryPort;

    public ExplorerClusterRegistry(
            ClusterService clusterService,
            BdpClusterRepository clusterRepository,
            ComponentPluginRegistry pluginRegistry,
            EnvironmentContextResolver environmentContextResolver,
            DatasourceService datasourceService,
            ObjectMapper objectMapper,
            @Value("${bdp.kafka.bootstrap:}") String defaultKafkaBootstrap,
            @Value("${bdp.hbase.zk-quorum:}") String defaultHBaseZkQuorum,
            @Value("${bdp.hbase.zk-port:2181}") int defaultHBaseZkPort) {
        this(clusterService, clusterRepository, pluginRegistry, environmentContextResolver,
                datasourceService, objectMapper, defaultKafkaBootstrap, defaultHBaseZkQuorum,
                defaultHBaseZkPort, "", 9030);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ExplorerClusterRegistry(
            ClusterService clusterService,
            BdpClusterRepository clusterRepository,
            ComponentPluginRegistry pluginRegistry,
            EnvironmentContextResolver environmentContextResolver,
            DatasourceService datasourceService,
            ObjectMapper objectMapper,
            @Value("${bdp.kafka.bootstrap:}") String defaultKafkaBootstrap,
            @Value("${bdp.hbase.zk-quorum:}") String defaultHBaseZkQuorum,
            @Value("${bdp.hbase.zk-port:2181}") int defaultHBaseZkPort,
            @Value("${bdp.doris.fe-host:}") String defaultDorisFeHost,
            @Value("${bdp.doris.query-port:9030}") int defaultDorisQueryPort) {
        this.clusterService = clusterService;
        this.clusterRepository = clusterRepository;
        this.pluginRegistry = pluginRegistry;
        this.environmentContextResolver = environmentContextResolver;
        this.datasourceService = datasourceService;
        this.objectMapper = objectMapper;
        this.defaultKafkaBootstrap = defaultKafkaBootstrap == null ? "" : defaultKafkaBootstrap.trim();
        this.defaultHBaseZkQuorum = defaultHBaseZkQuorum == null ? "" : defaultHBaseZkQuorum.trim();
        this.defaultHBaseZkPort = defaultHBaseZkPort;
        this.defaultDorisFeHost = defaultDorisFeHost == null ? "" : defaultDorisFeHost.trim();
        this.defaultDorisQueryPort = defaultDorisQueryPort;
    }

    public Long currentOrDefaultEnvironmentId() {
        EnvironmentContext bound = EnvironmentContextHolder.get();
        if (bound != null && bound.environmentId() != null) {
            return bound.environmentId();
        }
        return environmentContextResolver.resolveUniqueDefaultEnvironment().environmentId();
    }

    public List<KafkaClusterInfo> listKafka() {
        return listKafka(currentOrDefaultEnvironmentId());
    }

    public List<KafkaClusterInfo> listKafka(Long environmentId) {
        Objects.requireNonNull(environmentId, "environmentId must not be null");
        EnvironmentContext envCtx = environmentContextResolver.resolveActiveById(environmentId);

        List<BdpClusterEntity> registered = findRegisteredClusters(
                environmentId, BuiltInComponentPlugins.TYPE_KAFKA, PluginCapabilities.DATA_EXPLORER_KAFKA);
        if (!registered.isEmpty()) {
            List<KafkaClusterInfo> out = new ArrayList<>(registered.size());
            for (BdpClusterEntity entity : registered) {
                out.add(toKafkaClusterInfo(entity));
            }
            return out;
        }

        // Legacy fallback when zero bdp_cluster rows exist in this environment
        Map<String, KafkaClusterInfo> byId = new LinkedHashMap<>();
        Set<String> seenEndpoints = new LinkedHashSet<>();

        for (DatasourceResponse ds : datasourceService.list(environmentId, DatasourceType.KAFKA)) {
            if ("DISABLED".equalsIgnoreCase(ds.getStatus())) {
                continue;
            }
            Map<String, Object> conn = ds.getConnectionConfig();
            if (conn == null) {
                continue;
            }
            String bootstrap = firstNonBlank(conn, "bootstrapServers", "bootstrap.servers");
            if (bootstrap.isBlank()) {
                continue;
            }
            String ep = normalizeEndpoint(bootstrap);
            if (seenEndpoints.contains(ep)) {
                continue;
            }
            String id = "ds-" + ds.getId();
            String label = (ds.getDatasourceName() != null && !ds.getDatasourceName().isBlank())
                    ? ds.getDatasourceName()
                    : ds.getDatasourceCode();
            byId.put(id, new KafkaClusterInfo(
                    id, label, bootstrap, "datasource", null, environmentId,
                    Math.max(1, ds.getVersion()), ds.getStatus(), byId.isEmpty()));
            seenEndpoints.add(ep);
        }

        if (byId.isEmpty() && envCtx.defaultEnv() && !defaultKafkaBootstrap.isBlank()) {
            byId.put(DEFAULT_ID, new KafkaClusterInfo(
                    DEFAULT_ID, "Default Kafka", defaultKafkaBootstrap, "default",
                    null, environmentId, 1, "ACTIVE", true));
        }

        return new ArrayList<>(byId.values());
    }

    public List<HBaseClusterInfo> listHBase() {
        return listHBase(currentOrDefaultEnvironmentId());
    }

    public List<HBaseClusterInfo> listHBase(Long environmentId) {
        Objects.requireNonNull(environmentId, "environmentId must not be null");
        EnvironmentContext envCtx = environmentContextResolver.resolveActiveById(environmentId);

        List<BdpClusterEntity> registered = findRegisteredClusters(
                environmentId, BuiltInComponentPlugins.TYPE_HBASE, PluginCapabilities.DATA_EXPLORER_HBASE);
        if (!registered.isEmpty()) {
            List<HBaseClusterInfo> out = new ArrayList<>(registered.size());
            for (BdpClusterEntity entity : registered) {
                out.add(toHBaseClusterInfo(entity));
            }
            return out;
        }

        // Legacy fallback when zero bdp_cluster rows exist in this environment
        Map<String, HBaseClusterInfo> byId = new LinkedHashMap<>();
        Set<String> seenEndpoints = new LinkedHashSet<>();

        List<DatasourceResponse> candidates = new ArrayList<>();
        candidates.addAll(datasourceService.list(environmentId, DatasourceType.HBASE_SINK));
        candidates.addAll(datasourceService.list(environmentId, DatasourceType.HBASE_LOOKUP));

        for (DatasourceResponse ds : candidates) {
            if ("DISABLED".equalsIgnoreCase(ds.getStatus())) {
                continue;
            }
            Map<String, Object> conn = ds.getConnectionConfig();
            if (conn == null) {
                continue;
            }
            String zkQuorum = firstNonBlank(conn, "zkQuorum", "host");
            if (zkQuorum.isBlank()) {
                continue;
            }
            int zkPort = intVal(conn.get("zkPort"), defaultHBaseZkPort);
            String ep = normalizeEndpoint(zkQuorum + ":" + zkPort);
            if (seenEndpoints.contains(ep)) {
                continue;
            }
            String id = "ds-" + ds.getId();
            String label = (ds.getDatasourceName() != null && !ds.getDatasourceName().isBlank())
                    ? ds.getDatasourceName()
                    : ds.getDatasourceCode();
            byId.put(id, new HBaseClusterInfo(
                    id, label, zkQuorum, zkPort, "datasource", null, environmentId,
                    Math.max(1, ds.getVersion()), ds.getStatus(), byId.isEmpty()));
            seenEndpoints.add(ep);
        }

        if (byId.isEmpty() && envCtx.defaultEnv() && !defaultHBaseZkQuorum.isBlank()) {
            byId.put(DEFAULT_ID, new HBaseClusterInfo(
                    DEFAULT_ID, "Default HBase", defaultHBaseZkQuorum, defaultHBaseZkPort, "default",
                    null, environmentId, 1, "ACTIVE", true));
        }

        return new ArrayList<>(byId.values());
    }

    public KafkaClusterInfo kafka(String clusterId) {
        return resolveKafka(currentOrDefaultEnvironmentId(), clusterId).info();
    }

    public KafkaClusterInfo kafka(Long environmentId, String clusterId) {
        return resolveKafka(environmentId, clusterId).info();
    }

    public HBaseClusterInfo hbase(String clusterId) {
        return resolveHBase(currentOrDefaultEnvironmentId(), clusterId).info();
    }

    public HBaseClusterInfo hbase(Long environmentId, String clusterId) {
        return resolveHBase(environmentId, clusterId).info();
    }

    public List<DorisClusterInfo> listDoris() {
        return listDoris(currentOrDefaultEnvironmentId());
    }

    public List<DorisClusterInfo> listDoris(Long environmentId) {
        Objects.requireNonNull(environmentId, "environmentId must not be null");
        EnvironmentContext envCtx = environmentContextResolver.resolveActiveById(environmentId);

        List<BdpClusterEntity> registered = findRegisteredClusters(
                environmentId, BuiltInComponentPlugins.TYPE_DORIS, PluginCapabilities.DATA_EXPLORER_DORIS);
        if (!registered.isEmpty()) {
            List<DorisClusterInfo> out = new ArrayList<>(registered.size());
            for (BdpClusterEntity entity : registered) {
                out.add(toDorisClusterInfo(entity));
            }
            return out;
        }

        // Legacy fallback when zero bdp_cluster rows exist in this environment
        Map<String, DorisClusterInfo> byId = new LinkedHashMap<>();
        Set<String> seenEndpoints = new LinkedHashSet<>();

        List<DatasourceResponse> candidates = new ArrayList<>();
        candidates.addAll(datasourceService.list(environmentId, DatasourceType.DORIS));
        candidates.addAll(datasourceService.list(environmentId, DatasourceType.DORIS_SINK));

        for (DatasourceResponse ds : candidates) {
            if ("DISABLED".equalsIgnoreCase(ds.getStatus())) {
                continue;
            }
            Map<String, Object> conn = ds.getConnectionConfig();
            if (conn == null) {
                continue;
            }
            String feHost = firstNonBlank(conn, "feHost", "host");
            if (feHost.isBlank()) {
                continue;
            }
            int queryPort = intVal(conn.get("queryPort"), defaultDorisQueryPort);
            String defaultDb = firstNonBlank(conn, "database");
            String ep = normalizeEndpoint(feHost + ":" + queryPort);
            if (seenEndpoints.contains(ep)) {
                continue;
            }
            String id = "ds-" + ds.getId();
            String label = (ds.getDatasourceName() != null && !ds.getDatasourceName().isBlank())
                    ? ds.getDatasourceName()
                    : ds.getDatasourceCode();
            byId.put(id, new DorisClusterInfo(
                    id, label, feHost, queryPort, defaultDb, "datasource", null, environmentId,
                    Math.max(1, ds.getVersion()), ds.getStatus(), byId.isEmpty()));
            seenEndpoints.add(ep);
        }

        if (byId.isEmpty() && envCtx.defaultEnv() && !defaultDorisFeHost.isBlank()) {
            byId.put(DEFAULT_ID, new DorisClusterInfo(
                    DEFAULT_ID, "Default Doris", defaultDorisFeHost, defaultDorisQueryPort, "",
                    "default", null, environmentId, 1, "ACTIVE", true));
        }

        return new ArrayList<>(byId.values());
    }

    public DorisClusterInfo doris(String clusterId) {
        return resolveDoris(currentOrDefaultEnvironmentId(), clusterId).info();
    }

    public DorisClusterInfo doris(Long environmentId, String clusterId) {
        return resolveDoris(environmentId, clusterId).info();
    }

    public ResolvedDorisExplorerTarget resolveDoris(String clusterId) {
        return resolveDoris(currentOrDefaultEnvironmentId(), clusterId);
    }

    public ResolvedDorisExplorerTarget resolveDoris(Long environmentId, String clusterId) {
        return resolveDoris(environmentId,clusterId,null);
    }

    public ResolvedDorisExplorerTarget resolveDoris(Long environmentId,String clusterId,String expectedPhysical) {
        Objects.requireNonNull(environmentId, "environmentId must not be null");
        if (clusterId == null || clusterId.isBlank()) {
            throw new BdpException("CLUSTER_NOT_FOUND", "Doris clusterId is required", 400);
        }
        String trimmed = clusterId.trim();
        environmentContextResolver.resolveActiveById(environmentId);

        // 1. Direct lookup in bdp_cluster by clusterCode (enforcing cross-environment denial!)
        Optional<BdpClusterEntity> directClusterOpt = clusterRepository.findByClusterCode(trimmed);
        if (directClusterOpt.isPresent()) {
            BdpClusterEntity entity = directClusterOpt.get();
            environmentContextResolver.requireSameEnvironment(
                    environmentId, entity.getEnvironmentId(), "CLUSTER", trimmed);
            assertClusterUsableForExplorer(entity, BuiltInComponentPlugins.TYPE_DORIS, PluginCapabilities.DATA_EXPLORER_DORIS);
            ResolvedClusterConfig resolved = clusterService.resolveDecryptedCluster(entity.getId());
            if (expectedPhysical!=null && (!expectedPhysical.equals(resolved.physicalClusterId())
                    || !environmentId.equals(resolved.environmentId()) || !trimmed.equals(resolved.clusterCode())
                    || !BuiltInComponentPlugins.TYPE_DORIS.equals(resolved.clusterType())
                    || resolved.configVersion()!=(entity.getConfigVersion()==null?1:entity.getConfigVersion())))
                throw new BdpException("EDITOR_PREVIEW_CHANGED","Doris 叢集設定已變動",409);
            DorisClusterInfo info = toDorisClusterInfo(entity);
            return new ResolvedDorisExplorerTarget(
                    info,
                    normalizeDorisConnectionConfig(info, resolved.connectionConfig()),
                    resolved.secretConfig()
            );
        }

        if (expectedPhysical!=null)
            throw new BdpException("EDITOR_QUERY_SOURCE","找不到已核對的 Doris 叢集",409);

        // 2. "default" alias resolution if environment has a default registered DORIS cluster
        if (DEFAULT_ID.equals(trimmed)) {
            List<BdpClusterEntity> registered = findRegisteredClusters(
                    environmentId, BuiltInComponentPlugins.TYPE_DORIS, PluginCapabilities.DATA_EXPLORER_DORIS);
            if (!registered.isEmpty()) {
                BdpClusterEntity chosen = registered.get(0);
                ResolvedClusterConfig resolved = clusterService.resolveDecryptedCluster(chosen.getId());
                DorisClusterInfo info = toDorisClusterInfo(chosen);
                return new ResolvedDorisExplorerTarget(
                        info,
                        normalizeDorisConnectionConfig(info, resolved.connectionConfig()),
                        resolved.secretConfig()
                );
            }
        }

        // 3. Legacy datasource fallback ("ds-<id>") enforcing environment isolation
        if (trimmed.startsWith("ds-")) {
            Long dsId = parseDatasourceFallbackId(trimmed);
            ResolvedStorageSpecDto spec = datasourceService.resolveDecryptedDatasource(environmentId, dsId);
            if (!DatasourceType.DORIS.name().equalsIgnoreCase(spec.getDatasourceType())
                    && !DatasourceType.DORIS_SINK.name().equalsIgnoreCase(spec.getDatasourceType())) {
                throw new BdpException("CLUSTER_NOT_FOUND", "Datasource is not a Doris source: " + trimmed, 404);
            }
            String feHost = firstNonBlank(spec.getConnectionConfig(), "feHost", "host");
            int queryPort = intVal(spec.getConnectionConfig().get("queryPort"), defaultDorisQueryPort);
            String defaultDb = firstNonBlank(spec.getConnectionConfig(), "database");
            DorisClusterInfo info = new DorisClusterInfo(
                    trimmed,
                    spec.getDatasourceCode(),
                    feHost,
                    queryPort,
                    defaultDb,
                    "datasource",
                    null,
                    environmentId,
                    Math.max(1, spec.getConfigVersion()),
                    datasourceService.getById(environmentId, dsId).getStatus(),
                    false
            );
            return new ResolvedDorisExplorerTarget(
                    info,
                    normalizeDorisConnectionConfig(info, spec.getConnectionConfig()),
                    spec.getSecretConfig()
            );
        }

        // 4. Legacy property fallback only when listDoris(environmentId) exposes DEFAULT_ID
        for (DorisClusterInfo candidate : listDoris(environmentId)) {
            if (candidate.id().equals(trimmed)) {
                Map<String, Object> conn = new LinkedHashMap<>();
                conn.put("feHost", candidate.feHost());
                conn.put("queryPort", candidate.queryPort());
                conn.put("username", "root");
                return new ResolvedDorisExplorerTarget(candidate, conn, Map.of());
            }
        }

        throw new BdpException("CLUSTER_NOT_FOUND", "Doris cluster not found: " + trimmed, 404);
    }

    @Transactional
    public ResolvedKafkaExplorerTarget resolveKafkaForWrite(Long environmentId, String clusterId, String topic) {
        if (topic == null || !topic.matches("[a-zA-Z0-9._-]{1,249}") || ".".equals(topic) || "..".equals(topic)) {
            throw new BdpException("INVALID_ARGUMENT", "Invalid Kafka topic", 400);
        }
        if (clusterId == null || clusterId.isBlank()) {
            throw new BdpException("CLUSTER_NOT_FOUND", "Kafka clusterId is required", 400);
        }
        clusterService.lockEnvironment(environmentId);
        environmentContextResolver.resolveActiveById(environmentId);
        String code = clusterId.trim();
        BdpClusterEntity cluster = clusterRepository.findByClusterCodeForUpdate(code).orElse(null);
        if (cluster == null && DEFAULT_ID.equals(code)) {
            List<BdpClusterEntity> registered = findRegisteredClusters(environmentId,
                    BuiltInComponentPlugins.TYPE_KAFKA, PluginCapabilities.DATA_EXPLORER_KAFKA);
            if (!registered.isEmpty()) {
                cluster = clusterRepository.findByIdForUpdate(registered.get(0).getId()).orElseThrow();
            }
        }
        if (cluster != null) {
            environmentContextResolver.requireSameEnvironment(environmentId, cluster.getEnvironmentId(), "CLUSTER", code);
            assertClusterUsableForExplorer(cluster, BuiltInComponentPlugins.TYPE_KAFKA, PluginCapabilities.DATA_EXPLORER_KAFKA);
            ResolvedClusterConfig verified = clusterService.reserveKafkaTopic(environmentId, cluster.getId(), null, topic);
            return new ResolvedKafkaExplorerTarget(toKafkaClusterInfo(cluster), verified.connectionConfig(), verified.secretConfig());
        }
        if (!code.startsWith("ds-")) {
            throw new BdpException("CLUSTER_VERIFICATION_REQUIRED", "Registered verified Kafka cluster required", 409);
        }
        Long dsId = parseDatasourceFallbackId(code);
        DatasourceResponse binding = datasourceService.getById(environmentId, dsId);
        if (binding.getClusterId() == null) {
            throw new BdpException("DATASOURCE_VERIFICATION_REQUIRED", "Verified Kafka binding required", 409);
        }
        ResolvedStorageSpecDto spec = datasourceService.requireActiveVerifiedDatasource(environmentId, dsId);
        if (!DatasourceType.KAFKA.name().equals(spec.getDatasourceType()) || !topic.equals(spec.getTableName())) {
            throw new BdpException("INVALID_TOPIC_BINDING", "Topic does not match Kafka datasource", 400);
        }
        ResolvedClusterConfig verified = clusterService.reserveKafkaTopic(environmentId, binding.getClusterId(), dsId, topic);
        String identity = code + "@" + verified.id() + "-" + binding.getVersion();
        KafkaClusterInfo info = new KafkaClusterInfo(identity, spec.getDatasourceCode(),
                firstNonBlank(verified.connectionConfig(), "bootstrapServers"), "datasource",
                verified.id(), environmentId, verified.configVersion(), verified.status(), false);
        return new ResolvedKafkaExplorerTarget(info, spec.getConnectionConfig(), spec.getSecretConfig());
    }

    public ResolvedKafkaExplorerTarget resolveKafka(String clusterId) {
        return resolveKafka(currentOrDefaultEnvironmentId(), clusterId);
    }

    public ResolvedKafkaExplorerTarget resolveKafka(Long environmentId, String clusterId) {
        Objects.requireNonNull(environmentId, "environmentId must not be null");
        if (clusterId == null || clusterId.isBlank()) {
            throw new BdpException("CLUSTER_NOT_FOUND", "Kafka clusterId is required", 400);
        }
        String trimmed = clusterId.trim();
        environmentContextResolver.resolveActiveById(environmentId);

        // 1. Direct lookup in bdp_cluster by clusterCode (enforcing cross-environment denial!)
        Optional<BdpClusterEntity> directClusterOpt = clusterRepository.findByClusterCode(trimmed);
        if (directClusterOpt.isPresent()) {
            BdpClusterEntity entity = directClusterOpt.get();
            environmentContextResolver.requireSameEnvironment(
                    environmentId, entity.getEnvironmentId(), "CLUSTER", trimmed);
            assertClusterUsableForExplorer(entity, BuiltInComponentPlugins.TYPE_KAFKA, PluginCapabilities.DATA_EXPLORER_KAFKA);
            ResolvedClusterConfig resolved = clusterService.resolveDecryptedCluster(entity.getId());
            return new ResolvedKafkaExplorerTarget(
                    toKafkaClusterInfo(entity),
                    resolved.connectionConfig(),
                    resolved.secretConfig()
            );
        }

        // 2. "default" alias resolution if environment has a default registered KAFKA cluster
        if (DEFAULT_ID.equals(trimmed)) {
            List<BdpClusterEntity> registered = findRegisteredClusters(
                    environmentId, BuiltInComponentPlugins.TYPE_KAFKA, PluginCapabilities.DATA_EXPLORER_KAFKA);
            if (!registered.isEmpty()) {
                BdpClusterEntity chosen = registered.get(0);
                ResolvedClusterConfig resolved = clusterService.resolveDecryptedCluster(chosen.getId());
                return new ResolvedKafkaExplorerTarget(
                        toKafkaClusterInfo(chosen),
                        resolved.connectionConfig(),
                        resolved.secretConfig()
                );
            }
        }

        // 3. Legacy datasource fallback ("ds-<id>") enforcing environment isolation
        if (trimmed.startsWith("ds-")) {
            Long dsId = parseDatasourceFallbackId(trimmed);
            ResolvedStorageSpecDto spec = datasourceService.resolveDecryptedDatasource(environmentId, dsId);
            if (!DatasourceType.KAFKA.name().equalsIgnoreCase(spec.getDatasourceType())) {
                throw new BdpException("CLUSTER_NOT_FOUND", "Datasource is not a KAFKA source: " + trimmed, 404);
            }
            String bootstrap = firstNonBlank(spec.getConnectionConfig(), "bootstrapServers", "bootstrap.servers");
            KafkaClusterInfo info = new KafkaClusterInfo(
                    trimmed,
                    spec.getDatasourceCode(),
                    bootstrap,
                    "datasource",
                    null,
                    environmentId,
                    Math.max(1, spec.getConfigVersion()),
                    datasourceService.getById(environmentId, dsId).getStatus(),
                    false
            );
            return new ResolvedKafkaExplorerTarget(info, spec.getConnectionConfig(), spec.getSecretConfig());
        }

        // 4. Legacy property fallback only when listKafka(environmentId) exposes DEFAULT_ID
        for (KafkaClusterInfo candidate : listKafka(environmentId)) {
            if (candidate.id().equals(trimmed)) {
                return new ResolvedKafkaExplorerTarget(
                        candidate,
                        Map.of("bootstrapServers", candidate.bootstrapServers()),
                        Map.of()
                );
            }
        }

        throw new BdpException("CLUSTER_NOT_FOUND", "Kafka cluster not found: " + trimmed, 404);
    }

    public ResolvedHBaseExplorerTarget resolveHBase(String clusterId) {
        return resolveHBase(currentOrDefaultEnvironmentId(), clusterId);
    }

    public ResolvedHBaseExplorerTarget resolveHBase(Long environmentId, String clusterId) {
        Objects.requireNonNull(environmentId, "environmentId must not be null");
        if (clusterId == null || clusterId.isBlank()) {
            throw new BdpException("CLUSTER_NOT_FOUND", "HBase clusterId is required", 400);
        }
        String trimmed = clusterId.trim();
        environmentContextResolver.resolveActiveById(environmentId);

        // 1. Direct lookup in bdp_cluster by clusterCode (enforcing cross-environment denial!)
        Optional<BdpClusterEntity> directClusterOpt = clusterRepository.findByClusterCode(trimmed);
        if (directClusterOpt.isPresent()) {
            BdpClusterEntity entity = directClusterOpt.get();
            environmentContextResolver.requireSameEnvironment(
                    environmentId, entity.getEnvironmentId(), "CLUSTER", trimmed);
            assertClusterUsableForExplorer(entity, BuiltInComponentPlugins.TYPE_HBASE, PluginCapabilities.DATA_EXPLORER_HBASE);
            ResolvedClusterConfig resolved = clusterService.resolveDecryptedCluster(entity.getId());
            return new ResolvedHBaseExplorerTarget(
                    toHBaseClusterInfo(entity),
                    resolved.connectionConfig(),
                    resolved.secretConfig()
            );
        }

        // 2. "default" alias resolution if environment has a default registered HBASE cluster
        if (DEFAULT_ID.equals(trimmed)) {
            List<BdpClusterEntity> registered = findRegisteredClusters(
                    environmentId, BuiltInComponentPlugins.TYPE_HBASE, PluginCapabilities.DATA_EXPLORER_HBASE);
            if (!registered.isEmpty()) {
                BdpClusterEntity chosen = registered.get(0);
                ResolvedClusterConfig resolved = clusterService.resolveDecryptedCluster(chosen.getId());
                return new ResolvedHBaseExplorerTarget(
                        toHBaseClusterInfo(chosen),
                        resolved.connectionConfig(),
                        resolved.secretConfig()
                );
            }
        }

        // 3. Legacy datasource fallback ("ds-<id>") enforcing environment isolation
        if (trimmed.startsWith("ds-")) {
            Long dsId = parseDatasourceFallbackId(trimmed);
            ResolvedStorageSpecDto spec = datasourceService.resolveDecryptedDatasource(environmentId, dsId);
            if (!DatasourceType.HBASE_LOOKUP.name().equalsIgnoreCase(spec.getDatasourceType())
                    && !DatasourceType.HBASE_SINK.name().equalsIgnoreCase(spec.getDatasourceType())) {
                throw new BdpException("CLUSTER_NOT_FOUND", "Datasource is not an HBase source: " + trimmed, 404);
            }
            String zkQuorum = firstNonBlank(spec.getConnectionConfig(), "zkQuorum", "host");
            int zkPort = intVal(spec.getConnectionConfig().get("zkPort"), defaultHBaseZkPort);
            HBaseClusterInfo info = new HBaseClusterInfo(
                    trimmed,
                    spec.getDatasourceCode(),
                    zkQuorum,
                    zkPort,
                    "datasource",
                    null,
                    environmentId,
                    Math.max(1, spec.getConfigVersion()),
                    datasourceService.getById(environmentId, dsId).getStatus(),
                    false
            );
            return new ResolvedHBaseExplorerTarget(info, spec.getConnectionConfig(), spec.getSecretConfig());
        }

        // 4. Legacy property fallback only when listHBase(environmentId) exposes DEFAULT_ID
        for (HBaseClusterInfo candidate : listHBase(environmentId)) {
            if (candidate.id().equals(trimmed)) {
                Map<String, Object> conn = new LinkedHashMap<>();
                conn.put("zkQuorum", candidate.zkQuorum());
                conn.put("zkPort", candidate.zkPort());
                return new ResolvedHBaseExplorerTarget(candidate, conn, Map.of());
            }
        }

        throw new BdpException("CLUSTER_NOT_FOUND", "HBase cluster not found: " + trimmed, 404);
    }

    private List<BdpClusterEntity> findRegisteredClusters(Long environmentId,
                                                          String primaryType,
                                                          String requiredCapability) {
        List<BdpClusterEntity> allInEnv = clusterRepository.findByEnvironmentIdOrderByIdAsc(environmentId);
        List<BdpClusterEntity> matched = new ArrayList<>();
        for (BdpClusterEntity entity : allInEnv) {
            if (BdpClusterEntity.STATUS_DISABLED.equalsIgnoreCase(entity.getStatus())
                    || BdpClusterEntity.STATUS_FENCED_COLLISION.equalsIgnoreCase(entity.getStatus())) {
                continue;
            }
            if (supportsExplorerCapability(entity.getClusterType(), primaryType, requiredCapability)) {
                matched.add(entity);
            }
        }
        matched.sort(Comparator.comparing(BdpClusterEntity::isDefaultCluster).reversed()
                .thenComparingLong(e -> e.getId() == null ? Long.MAX_VALUE : e.getId()));
        return matched;
    }

    private void assertClusterUsableForExplorer(BdpClusterEntity entity,
                                                String primaryType,
                                                String requiredCapability) {
        if (!supportsExplorerCapability(entity.getClusterType(), primaryType, requiredCapability)) {
            throw new BdpException(
                    "UNSUPPORTED_PLUGIN_CAPABILITY",
                    "Cluster '" + entity.getClusterCode() + "' (type=" + entity.getClusterType()
                            + ") does not support Data Explorer capability '" + requiredCapability + "'",
                    400
            );
        }
        if (BdpClusterEntity.STATUS_FENCED_COLLISION.equalsIgnoreCase(entity.getStatus())) {
            throw new BdpException(
                    "CLUSTER_FENCED_COLLISION",
                    "Cluster '" + entity.getClusterCode() + "' is fenced due to physical storage collision",
                    409
            );
        }
        if (BdpClusterEntity.STATUS_DISABLED.equalsIgnoreCase(entity.getStatus())) {
            throw new BdpException(
                    "CLUSTER_DISABLED",
                    "Cluster '" + entity.getClusterCode() + "' is DISABLED",
                    400
            );
        }
    }

    private boolean supportsExplorerCapability(String clusterType,
                                               String primaryType,
                                               String requiredCapability) {
        if (clusterType == null || clusterType.isBlank()) {
            return false;
        }
        String norm = clusterType.trim().toUpperCase(Locale.ROOT);
        if (primaryType.equals(norm)) {
            return true;
        }
        Optional<ComponentPluginDescriptor> descOpt = pluginRegistry.getDescriptor(norm);
        return descOpt.isPresent()
                && descOpt.get().getCapabilities() != null
                && descOpt.get().getCapabilities().contains(requiredCapability);
    }

    private KafkaClusterInfo toKafkaClusterInfo(BdpClusterEntity entity) {
        Map<String, Object> conn = readMap(entity.getConnectionConfig());
        String bootstrap = firstNonBlank(conn, "bootstrapServers", "bootstrap.servers");
        return new KafkaClusterInfo(
                entity.getClusterCode(),
                entity.getClusterName(),
                bootstrap,
                "cluster",
                entity.getId(),
                entity.getEnvironmentId(),
                entity.getConfigVersion() == null ? 1 : entity.getConfigVersion(),
                entity.getStatus(),
                entity.isDefaultCluster()
        );
    }

    private HBaseClusterInfo toHBaseClusterInfo(BdpClusterEntity entity) {
        Map<String, Object> conn = readMap(entity.getConnectionConfig());
        String zkQuorum = firstNonBlank(conn, "zkQuorum", "host");
        int zkPort = intVal(conn.get("zkPort"), defaultHBaseZkPort);
        return new HBaseClusterInfo(
                entity.getClusterCode(),
                entity.getClusterName(),
                zkQuorum,
                zkPort,
                "cluster",
                entity.getId(),
                entity.getEnvironmentId(),
                entity.getConfigVersion() == null ? 1 : entity.getConfigVersion(),
                entity.getStatus(),
                entity.isDefaultCluster()
        );
    }

    private DorisClusterInfo toDorisClusterInfo(BdpClusterEntity entity) {
        Map<String, Object> conn = readMap(entity.getConnectionConfig());
        String feHost = firstNonBlank(conn, "feHost", "host");
        int queryPort = intVal(conn.get("queryPort"), defaultDorisQueryPort);
        String defaultDb = firstNonBlank(conn, "database");
        return new DorisClusterInfo(
                entity.getClusterCode(),
                entity.getClusterName(),
                feHost,
                queryPort,
                defaultDb,
                "cluster",
                entity.getId(),
                entity.getEnvironmentId(),
                entity.getConfigVersion() == null ? 1 : entity.getConfigVersion(),
                entity.getStatus(),
                entity.isDefaultCluster()
        );
    }

    private static Map<String, Object> normalizeDorisConnectionConfig(DorisClusterInfo info,
                                                                      Map<String, Object> rawConn) {
        Map<String, Object> normalized = new LinkedHashMap<>();
        if (rawConn != null) {
            normalized.putAll(rawConn);
        }
        normalized.put("feHost", info.feHost());
        normalized.put("queryPort", info.queryPort());
        if (info.defaultDatabase() != null && !info.defaultDatabase().isBlank()) {
            normalized.put("database", info.defaultDatabase());
        }
        return normalized;
    }

    private static Long parseDatasourceFallbackId(String raw) {
        try {
            return Long.parseLong(raw.substring("ds-".length()).trim());
        } catch (NumberFormatException ex) {
            throw new BdpException("CLUSTER_NOT_FOUND", "Invalid cluster identifier: " + raw, 404);
        }
    }

    private Map<String, Object> readMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, MAP_TYPE);
        } catch (Exception ex) {
            return Map.of();
        }
    }

    private static String normalizeEndpoint(String raw) {
        return raw.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
    }

    private static String firstNonBlank(Map<String, Object> map, String... keys) {
        if (map == null || map.isEmpty()) {
            return "";
        }
        for (String key : keys) {
            Object val = map.get(key);
            if (val != null) {
                String s = String.valueOf(val).trim();
                if (!s.isEmpty()) {
                    return s;
                }
            }
        }
        return "";
    }

    private static int intVal(Object val, int fallback) {
        if (val == null) {
            return fallback;
        }
        if (val instanceof Number n) {
            return n.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(val).trim());
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }
}
