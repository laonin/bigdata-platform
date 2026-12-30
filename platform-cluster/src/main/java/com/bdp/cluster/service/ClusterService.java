package com.bdp.cluster.service;

import com.bdp.cluster.config.ClusterModuleConfig;
import com.bdp.cluster.connectivity.ClusterPhysicalProber;
import com.bdp.cluster.connectivity.HBaseConfigurationFactory;
import com.bdp.cluster.context.EnvironmentContextResolver;
import com.bdp.cluster.dto.ClusterProbeResponse;
import com.bdp.cluster.dto.ClusterRequest;
import com.bdp.cluster.dto.ClusterResponse;
import com.bdp.cluster.dto.ClusterTestConnectionRequest;
import com.bdp.cluster.dto.ResolvedClusterConfig;
import com.bdp.cluster.entity.BdpClusterEntity;
import com.bdp.cluster.entity.BdpEnvironmentEntity;
import com.bdp.cluster.entity.BdpStorageCoordinateLockEntity;
import com.bdp.cluster.repository.BdpClusterRepository;
import com.bdp.cluster.repository.BdpEnvironmentRepository;
import com.bdp.common.exception.BdpException;
import com.bdp.common.security.KeytabMaterializer;
import com.bdp.common.security.SecretCipher;
import com.bdp.common.spi.ops.ComponentOpsRegistry;
import com.bdp.common.spi.plugin.BdpComponentPlugin;
import com.bdp.common.spi.plugin.ComponentPluginDescriptor;
import com.bdp.common.spi.plugin.ComponentPluginRegistry;
import com.bdp.common.spi.plugin.PluginJsonSchemaValidator;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Multi-environment cluster registry service implementing:
 * <ul>
 *   <li>Plugin registry & JSON Schema validation ({@code 400 UNSUPPORTED_CLUSTER_PLUGIN} / {@code PLUGIN_SCHEMA_VALIDATION_FAILED}).</li>
 *   <li>AES-256-GCM secret encryption, {@code "******"} public masking, and patch preservation.</li>
 *   <li>{@code PENDING_VERIFICATION} activation gate ({@code 409 CLUSTER_VERIFICATION_REQUIRED}).</li>
 *   <li>Single-transaction {@code SELECT ... FOR UPDATE} atomic physical storage coordinate lock re-keying ({@code 409 CROSS_ENV_STORAGE_COLLISION}).</li>
 *   <li>Health probe vs {@code config_version} separation and background drift collision fencing ({@code FENCED_COLLISION} + service token revocation).</li>
 *   <li>Strict plugin capability guard ({@code 400 UNSUPPORTED_PLUGIN_CAPABILITY}, zero fallback to built-in sinks).</li>
 * </ul>
 */
@Service
public class ClusterService {

    private static final Logger log = LoggerFactory.getLogger(ClusterService.class);
    private static final Pattern CLUSTER_CODE_PATTERN = Pattern.compile("^[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}$");
    private static final TypeReference<LinkedHashMap<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private record BoundDatasourceRow(
            Long id,
            String datasourceType,
            Map<String, Object> connectionConfig,
            String tableName,
            String status
    ) {}

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    private final BdpClusterRepository clusterRepository;
    private final BdpEnvironmentRepository environmentRepository;
    private final EnvironmentContextResolver environmentContextResolver;
    private final ComponentPluginRegistry pluginRegistry;
    private final ComponentOpsRegistry opsRegistry;
    private final SecretCipher secretCipher;
    private final KeytabMaterializer keytabMaterializer;
    private final HBaseConfigurationFactory hbaseConfigurationFactory;
    private final ClusterPhysicalProber clusterPhysicalProber;
    private final StorageCoordinateLockService storageCoordinateLockService;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public ClusterService(BdpClusterRepository clusterRepository,
                          BdpEnvironmentRepository environmentRepository,
                          EnvironmentContextResolver environmentContextResolver,
                          ComponentPluginRegistry pluginRegistry,
                          ComponentOpsRegistry opsRegistry,
                          SecretCipher secretCipher,
                          KeytabMaterializer keytabMaterializer,
                          HBaseConfigurationFactory hbaseConfigurationFactory,
                          ClusterPhysicalProber clusterPhysicalProber,
                          StorageCoordinateLockService storageCoordinateLockService,
                          JdbcTemplate jdbcTemplate,
                          ObjectMapper objectMapper) {
        this.clusterRepository = clusterRepository;
        this.environmentRepository = environmentRepository;
        this.environmentContextResolver = environmentContextResolver;
        this.pluginRegistry = pluginRegistry;
        this.opsRegistry = opsRegistry;
        this.secretCipher = secretCipher;
        this.keytabMaterializer = keytabMaterializer;
        this.hbaseConfigurationFactory = hbaseConfigurationFactory;
        this.clusterPhysicalProber = clusterPhysicalProber;
        this.storageCoordinateLockService = storageCoordinateLockService;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    public void registerPlugin(BdpComponentPlugin plugin) {
        ClusterModuleConfig.registerPluginWithOps(pluginRegistry, opsRegistry, plugin);
    }

    public List<ClusterResponse> listClusters(Long environmentId, String clusterType) {
        Objects.requireNonNull(environmentId, "environmentId must not be null");
        String envCode = resolveEnvCode(environmentId);
        List<BdpClusterEntity> entities;
        if (clusterType != null && !clusterType.isBlank()) {
            entities = clusterRepository.findByEnvironmentIdAndClusterTypeOrderByIdAsc(
                    environmentId, clusterType.trim().toUpperCase(Locale.ROOT));
        } else {
            entities = clusterRepository.findByEnvironmentIdOrderByIdAsc(environmentId);
        }
        return entities.stream().map(e -> toPublicResponse(e, envCode)).toList();
    }

    public List<ClusterResponse> listAllClusters() {
        Map<Long, String> envCodes = new LinkedHashMap<>();
        for (BdpEnvironmentEntity env : environmentRepository.findAll()) {
            envCodes.put(env.getId(), env.getEnvCode());
        }
        return clusterRepository.findAllByOrderByIdAsc()
                .stream()
                .map(e -> toPublicResponse(e, envCodes.get(e.getEnvironmentId())))
                .toList();
    }

    public ClusterResponse getCluster(Long environmentId, Long clusterId) {
        BdpClusterEntity entity = requireClusterEntity(clusterId);
        if (environmentId != null) {
            environmentContextResolver.requireSameEnvironment(environmentId, entity.getEnvironmentId(), "CLUSTER", clusterId);
        }
        return toPublicResponse(entity, resolveEnvCode(entity.getEnvironmentId()));
    }

    public ClusterResponse getClusterByCode(Long environmentId, String clusterCode) {
        BdpClusterEntity entity = clusterRepository.findByClusterCode(clusterCode)
                .orElseThrow(() -> new BdpException("CLUSTER_NOT_FOUND", "Cluster not found: " + clusterCode, 404));
        if (environmentId != null) {
            environmentContextResolver.requireSameEnvironment(environmentId, entity.getEnvironmentId(), "CLUSTER", clusterCode);
        }
        return toPublicResponse(entity, resolveEnvCode(entity.getEnvironmentId()));
    }

    @Transactional
    public ClusterResponse createCluster(Long environmentId, ClusterRequest request) {
        Objects.requireNonNull(environmentId, "environmentId must not be null");
        if (request == null) {
            throw new BdpException("INVALID_CLUSTER_REQUEST", "Request body is required", 400);
        }
        lockEnvironment(environmentId);
        environmentContextResolver.resolveActiveById(environmentId);

        String clusterCode = validateClusterCode(request.getClusterCode());
        if (clusterRepository.existsByClusterCode(clusterCode)) {
            throw new BdpException("CLUSTER_DUPLICATE_CODE", "Cluster code already exists: " + clusterCode, 409);
        }
        String clusterName = validateClusterName(request.getClusterName());
        ComponentPluginDescriptor descriptor = requireRegisteredDescriptor(request.getClusterType());
        String typeCode = descriptor.getTypeCode();

        Map<String, Object> connConfig = request.getConnectionConfig() == null
                ? new LinkedHashMap<>()
                : new LinkedHashMap<>(request.getConnectionConfig());
        Map<String, Object> plainSecrets = SecretCipher.mergeSecretPatch(Map.of(), request.getSecretConfig());

        PluginJsonSchemaValidator.validateDescriptorConfigsOrThrow(descriptor, connConfig, plainSecrets);

        String requestedStatus = normalizeRequestedStatus(request.getStatus());
        if (BdpClusterEntity.STATUS_ACTIVE.equals(requestedStatus) && !request.isVerifyNow()) {
            throw new BdpException(
                    "CLUSTER_VERIFICATION_REQUIRED",
                    "Cluster '" + clusterCode + "' cannot be created directly as ACTIVE without live physical verification",
                    409
            );
        }

        BdpClusterEntity entity = new BdpClusterEntity();
        entity.setEnvironmentId(environmentId);
        entity.setClusterCode(clusterCode);
        entity.setClusterName(clusterName);
        entity.setClusterType(typeCode);
        entity.setVersion(firstNonBlank(request.getVersion(), descriptor.getDefaultVersion()));
        entity.setDeploymentMode(resolveDeploymentMode(request.getDeploymentMode(), connConfig, descriptor));
        entity.setConnectionConfig(writeJson(connConfig));
        entity.setSecretConfig(secretCipher.encryptJsonMap(plainSecrets));
        entity.setConfigVersion(1);
        entity.setPhysicalClusterId(null);
        entity.setStatus(BdpClusterEntity.STATUS_DISABLED.equals(requestedStatus)
                ? BdpClusterEntity.STATUS_DISABLED
                : BdpClusterEntity.STATUS_PENDING_VERIFICATION);
        entity.setHealthStatus("UNKNOWN");

        if (request.isVerifyNow()) {
            ClusterPhysicalProber.ProbeOutcome probe = clusterPhysicalProber.probe(
                    clusterCode, typeCode, 1, connConfig, plainSecrets);
            Instant checkedAt = Instant.now();
            applyProbeSnapshot(entity, probe, checkedAt);

            if (probe.reachable() && probe.physicalClusterId() != null && !probe.physicalClusterId().isBlank()) {
                entity.setPhysicalClusterId(probe.physicalClusterId().trim());
                if (!BdpClusterEntity.STATUS_DISABLED.equals(requestedStatus)) {
                    entity.setStatus(BdpClusterEntity.STATUS_ACTIVE);
                }
                if ((request.getVersion() == null || request.getVersion().isBlank())
                        && probe.detectedVersion() != null && !probe.detectedVersion().isBlank()) {
                    entity.setVersion(probe.detectedVersion().trim());
                }
            } else if (BdpClusterEntity.STATUS_ACTIVE.equals(requestedStatus)) {
                throw new BdpException(
                        "CLUSTER_VERIFICATION_REQUIRED",
                        "Cluster '" + clusterCode + "' verification failed or returned no physicalClusterId: " + probe.message(),
                        409
                );
            }
        }

        var peers = clusterRepository.findByEnvironmentIdAndClusterTypeOrderByIdAsc(environmentId, typeCode);
        boolean active = BdpClusterEntity.STATUS_ACTIVE.equals(entity.getStatus());
        boolean makeDefault = !BdpClusterEntity.STATUS_DISABLED.equals(requestedStatus)
                && (active || peers.stream().noneMatch(ClusterService::usable))
                && (Boolean.TRUE.equals(request.getDefaultCluster())
                    || peers.stream().noneMatch(c -> c.isDefaultCluster() && (!active || usable(c))));
        if (makeDefault) clearDefaultClustersForType(environmentId, typeCode, null);
        entity.setDefaultCluster(makeDefault);
        BdpClusterEntity saved = clusterRepository.saveAndFlush(entity);
        return toPublicResponse(saved, resolveEnvCode(environmentId));
    }

    /**
     * Single-transaction {@code SELECT ... FOR UPDATE} cluster update with atomic coordinate lock re-keying.
     */
    @Transactional
    public ClusterResponse updateCluster(Long environmentId, Long clusterId, ClusterRequest request) {
        Objects.requireNonNull(environmentId, "environmentId must not be null");
        if (request == null) {
            throw new BdpException("INVALID_CLUSTER_REQUEST", "Request body is required", 400);
        }

        lockEnvironment(environmentId);
        BdpClusterEntity entity = clusterRepository.findByIdForUpdate(clusterId)
                .orElseThrow(() -> new BdpException("CLUSTER_NOT_FOUND", "Cluster not found: " + clusterId, 404));
        environmentContextResolver.requireSameEnvironment(environmentId, entity.getEnvironmentId(), "CLUSTER", clusterId);

        if (request.getOptVersion() != null && !Objects.equals(request.getOptVersion(), entity.getOptVersion())) {
            throw new BdpException("OPTIMISTIC_LOCK_CONFLICT",
                    "Cluster '" + entity.getClusterCode() + "' was modified concurrently", 409);
        }

        if (request.getClusterType() != null && !request.getClusterType().isBlank()) {
            String incomingType = request.getClusterType().trim().toUpperCase(Locale.ROOT);
            if (!incomingType.equals(entity.getClusterType())) {
                throw new BdpException("CLUSTER_TYPE_IMMUTABLE", "clusterType cannot be changed after creation", 400);
            }
        }
        if (request.getClusterCode() != null && !request.getClusterCode().isBlank()
                && !request.getClusterCode().trim().equals(entity.getClusterCode())) {
            throw new BdpException("CLUSTER_CODE_IMMUTABLE", "clusterCode cannot be changed after creation", 400);
        }

        ComponentPluginDescriptor descriptor = requireRegisteredDescriptor(entity.getClusterType());

        Map<String, Object> existingConn = validatedConnection(entity);
        Map<String, Object> existingSecrets = secretCipher.decryptJsonMap(entity.getSecretConfig());

        Map<String, Object> newConn = request.getConnectionConfig() != null
                ? new LinkedHashMap<>(request.getConnectionConfig())
                : new LinkedHashMap<>(existingConn);
        Map<String, Object> mergedSecrets = SecretCipher.mergeSecretPatch(existingSecrets, request.getSecretConfig());

        PluginJsonSchemaValidator.validateDescriptorConfigsOrThrow(descriptor, newConn, mergedSecrets);

        if (request.getClusterName() != null && !request.getClusterName().isBlank()) {
            entity.setClusterName(validateClusterName(request.getClusterName()));
        }
        if (request.getVersion() != null && !request.getVersion().isBlank()) {
            entity.setVersion(request.getVersion().trim());
        }
        String oldDeploymentMode = entity.getDeploymentMode();
        entity.setDeploymentMode(resolveDeploymentMode(
                request.getDeploymentMode() != null || newConn.containsKey("deploymentMode")
                        ? request.getDeploymentMode() : entity.getDeploymentMode(),
                newConn,
                descriptor
        ));

        boolean wasDefault = entity.isDefaultCluster();
        if (Boolean.TRUE.equals(request.getDefaultCluster()) && !entity.isDefaultCluster()
                && !BdpClusterEntity.STATUS_DISABLED.equalsIgnoreCase(request.getStatus())
                && (!BdpClusterEntity.STATUS_DISABLED.equals(entity.getStatus())
                    || BdpClusterEntity.STATUS_ACTIVE.equalsIgnoreCase(request.getStatus()))) {
            clearDefaultClustersForType(environmentId, entity.getClusterType(), entity.getId());
            entity.setDefaultCluster(true);
        } else if (Boolean.FALSE.equals(request.getDefaultCluster())) {
            entity.setDefaultCluster(false);
        }

        String requestedStatus = normalizeRequestedStatus(request.getStatus());
        boolean connChanged = !existingConn.equals(newConn);
        boolean secretChanged = !existingSecrets.equals(mergedSecrets);
        boolean configChanged = connChanged || secretChanged || !Objects.equals(oldDeploymentMode, entity.getDeploymentMode());
        int oldConfigVersion = entity.getConfigVersion();
        int effectiveConfigVersion = oldConfigVersion;

        List<BoundDatasourceRow> boundDatasources = queryBoundDatasources(entity.getId());
        boolean wasActiveOrFenced = BdpClusterEntity.STATUS_ACTIVE.equals(entity.getStatus())
                || BdpClusterEntity.STATUS_FENCED_COLLISION.equals(entity.getStatus());

        if (configChanged) {
            effectiveConfigVersion = oldConfigVersion + 1;
            entity.setConfigVersion(effectiveConfigVersion);
            entity.setConnectionConfig(writeJson(newConn));
            entity.setSecretConfig(secretCipher.encryptJsonMap(mergedSecrets));

            String codeToRetire = entity.getClusterCode();
            registerAfterCommit(() -> {
                hbaseConfigurationFactory.retireVersion(codeToRetire, oldConfigVersion);
                keytabMaterializer.retireVersion("kafka-" + codeToRetire, oldConfigVersion);
                keytabMaterializer.retireVersion(codeToRetire, oldConfigVersion);
                keytabMaterializer.retireVersion("doris-truststore-" + codeToRetire, oldConfigVersion);
            });
        }

        if (configChanged && !request.isVerifyNow() && !wasActiveOrFenced && boundDatasources.isEmpty()) {
            entity.setPhysicalClusterId(null);
            entity.setStatus(BdpClusterEntity.STATUS_PENDING_VERIFICATION);
            entity.setHealthStatus("UNKNOWN");
            entity.setLastHealthJson(null);
            entity.setLastCheckedAt(null);
        }

        boolean mustProbeAndRekey = request.isVerifyNow()
                || (configChanged && (wasActiveOrFenced || !boundDatasources.isEmpty()))
                || (BdpClusterEntity.STATUS_ACTIVE.equals(requestedStatus)
                    && (entity.getPhysicalClusterId() == null || entity.getPhysicalClusterId().isBlank()
                        || BdpClusterEntity.STATUS_FENCED_COLLISION.equals(entity.getStatus())));

        if (mustProbeAndRekey) {
            if (!request.isVerifyNow()
                    && !configChanged
                    && BdpClusterEntity.STATUS_ACTIVE.equals(requestedStatus)
                    && (entity.getPhysicalClusterId() == null || entity.getPhysicalClusterId().isBlank())) {
                // Explicit status=ACTIVE without verifyNow=true on unverified cluster MUST be rejected 409!
                throw new BdpException(
                        "CLUSTER_VERIFICATION_REQUIRED",
                        "Cluster '" + entity.getClusterCode() + "' is PENDING_VERIFICATION and cannot be set to ACTIVE before verification",
                        409
                );
            }

            ClusterPhysicalProber.ProbeOutcome probe = clusterPhysicalProber.probe(
                    entity.getClusterCode(),
                    entity.getClusterType(),
                    effectiveConfigVersion,
                    newConn,
                    mergedSecrets
            );
            applyProbeSnapshot(entity, probe, Instant.now());

            if (!probe.reachable() || probe.physicalClusterId() == null || probe.physicalClusterId().isBlank()) {
                if (wasActiveOrFenced || !boundDatasources.isEmpty() || BdpClusterEntity.STATUS_ACTIVE.equals(requestedStatus)) {
                    throw new BdpException(
                            "CLUSTER_VERIFICATION_REQUIRED",
                            "Updated cluster '" + entity.getClusterCode() + "' failed physical verification: " + probe.message(),
                            409
                    );
                }
                entity.setPhysicalClusterId(null);
                entity.setStatus(BdpClusterEntity.STATUS_PENDING_VERIFICATION);
            } else {
                String newPhysicalClusterId = probe.physicalClusterId().trim();
                // Atomic re-keying of all bound datasources inside this SAME SELECT ... FOR UPDATE transaction!
                rekeyBoundDatasourceLocks(entity, newPhysicalClusterId, boundDatasources);
                entity.setPhysicalClusterId(newPhysicalClusterId);
                if (BdpClusterEntity.STATUS_DISABLED.equals(requestedStatus)) {
                    entity.setStatus(BdpClusterEntity.STATUS_DISABLED);
                } else {
                    entity.setStatus(BdpClusterEntity.STATUS_ACTIVE);
                }
            }
        } else if (requestedStatus != null) {
            if (BdpClusterEntity.STATUS_ACTIVE.equals(requestedStatus)) {
                if (entity.getPhysicalClusterId() == null || entity.getPhysicalClusterId().isBlank()) {
                    throw new BdpException(
                            "CLUSTER_VERIFICATION_REQUIRED",
                            "Cluster '" + entity.getClusterCode() + "' cannot transition to ACTIVE without verified physicalClusterId",
                            409
                    );
                }
                if (BdpClusterEntity.STATUS_FENCED_COLLISION.equals(entity.getStatus())) {
                    throw new BdpException(
                            "CLUSTER_FENCED_COLLISION",
                            "Cluster '" + entity.getClusterCode() + "' is FENCED_COLLISION; verify a non-colliding endpoint first",
                            409
                    );
                }
                entity.setStatus(BdpClusterEntity.STATUS_ACTIVE);
            } else if (BdpClusterEntity.STATUS_DISABLED.equals(requestedStatus)) {
                entity.setStatus(BdpClusterEntity.STATUS_DISABLED);
            }
        }

        if (BdpClusterEntity.STATUS_DISABLED.equals(entity.getStatus())) entity.setDefaultCluster(false);
        BdpClusterEntity saved = clusterRepository.saveAndFlush(entity);
        ensureActiveDefault(saved, wasDefault && Boolean.FALSE.equals(request.getDefaultCluster()));
        return toPublicResponse(saved, resolveEnvCode(environmentId));
    }

    private static boolean usable(BdpClusterEntity cluster) {
        return BdpClusterEntity.STATUS_ACTIVE.equals(cluster.getStatus()) && cluster.getPhysicalClusterId() != null;
    }

    // Caller holds the environment lock. Flush the former default before claiming the unique slot.
    private void ensureActiveDefault(BdpClusterEntity changed, boolean preferOther) {
        var peers = clusterRepository.findByEnvironmentIdAndClusterTypeOrderByIdAsc(
                changed.getEnvironmentId(), changed.getClusterType());
        if (peers.stream().anyMatch(c -> usable(c) && c.isDefaultCluster())) return;
        var active = peers.stream().filter(ClusterService::usable).toList();
        if (active.isEmpty()) return;
        var selected = active.stream().filter(c -> !preferOther || !c.getId().equals(changed.getId()))
                .findFirst().orElse(active.get(0));
        clearDefaultClustersForType(changed.getEnvironmentId(), changed.getClusterType(), selected.getId());
        selected.setDefaultCluster(true);
        clusterRepository.saveAndFlush(selected);
    }

    @Transactional
    public void deleteCluster(Long environmentId, Long clusterId) {
        Objects.requireNonNull(environmentId, "environmentId must not be null");
        lockEnvironment(environmentId);
        BdpClusterEntity entity = clusterRepository.findByIdForUpdate(clusterId)
                .orElseThrow(() -> new BdpException("CLUSTER_NOT_FOUND", "Cluster not found: " + clusterId, 404));
        environmentContextResolver.requireSameEnvironment(environmentId, entity.getEnvironmentId(), "CLUSTER", clusterId);

        long dsRefs = countReferences("SELECT COUNT(1) FROM bdp_datasource WHERE cluster_id = ?", clusterId);
        long jobRefs = countReferences("SELECT COUNT(1) FROM bdp_compute_job WHERE flink_cluster_id = ?", clusterId);
        if (dsRefs > 0 || jobRefs > 0) {
            throw new BdpException(
                    "CLUSTER_IN_USE",
                    "Cannot delete cluster '" + entity.getClusterCode() + "': referenced by "
                            + dsRefs + " datasource(s) and " + jobRefs + " compute job(s)",
                    409
            );
        }

        storageCoordinateLockService.releaseLocksForCluster(clusterId);
        String clusterCode = entity.getClusterCode();
        clusterRepository.delete(entity);
        clusterRepository.flush();
        if (entity.isDefaultCluster()) ensureActiveDefault(entity, true);

        registerAfterCommit(() -> {
            hbaseConfigurationFactory.evictCluster(clusterCode);
            keytabMaterializer.retireAllForKey("kafka-" + clusterCode);
            keytabMaterializer.retireAllForKey(clusterCode);
            keytabMaterializer.retireAllForKey("doris-truststore-" + clusterCode);
        });
    }

    /**
     * Ad-hoc connection probe prior to cluster creation (zero DB writes).
     */
    public ClusterProbeResponse testAdHocConnection(Long environmentId, ClusterTestConnectionRequest request) {
        if (environmentId != null) {
            environmentContextResolver.resolveActiveById(environmentId);
        }
        if (request == null) {
            throw new BdpException("INVALID_CLUSTER_REQUEST", "Request body is required", 400);
        }
        ComponentPluginDescriptor descriptor = requireRegisteredDescriptor(request.getClusterType());
        Map<String, Object> conn = request.getConnectionConfig() == null ? Map.of() : request.getConnectionConfig();
        Map<String, Object> sec = SecretCipher.mergeSecretPatch(Map.of(), request.getSecretConfig());
        PluginJsonSchemaValidator.validateDescriptorConfigsOrThrow(descriptor, conn, sec);

        String code = (request.getClusterCode() == null || request.getClusterCode().isBlank())
                ? "adhoc-" + descriptor.getTypeCode().toLowerCase(Locale.ROOT)
                : request.getClusterCode().trim();
        Instant now = Instant.now();
        ClusterPhysicalProber.ProbeOutcome probe = clusterPhysicalProber.probe(
                code, descriptor.getTypeCode(), 1, conn, sec);

        return new ClusterProbeResponse(
                null,
                code,
                descriptor.getTypeCode(),
                probe.reachable(),
                probe.healthStatus(),
                BdpClusterEntity.STATUS_PENDING_VERIFICATION,
                probe.physicalClusterId(),
                probe.detectedVersion(),
                probe.message(),
                probe.latencyMs(),
                1,
                false,
                probe.metrics(),
                now
        );
    }

    /**
     * Verifies a persisted cluster under {@code SELECT ... FOR UPDATE}, atomically locks any bound
     * datasources against {@code physicalClusterId}, and transitions {@code PENDING_VERIFICATION -> ACTIVE}
     * WITHOUT incrementing {@code configVersion}.
     */
    @Transactional
    public ClusterProbeResponse verifyCluster(Long environmentId, Long clusterId, boolean activate) {
        if (activate && environmentId != null) lockEnvironment(environmentId);
        BdpClusterEntity entity = clusterRepository.findByIdForUpdate(clusterId)
                .orElseThrow(() -> new BdpException("CLUSTER_NOT_FOUND", "Cluster not found: " + clusterId, 404));
        if (environmentId != null) {
            environmentContextResolver.requireSameEnvironment(environmentId, entity.getEnvironmentId(), "CLUSTER", clusterId);
        }

        Map<String, Object> conn = validatedConnection(entity);
        Map<String, Object> sec = secretCipher.decryptJsonMap(entity.getSecretConfig());

        Instant checkedAt = Instant.now();
        ClusterPhysicalProber.ProbeOutcome probe = clusterPhysicalProber.probe(
                entity.getClusterCode(),
                entity.getClusterType(),
                entity.getConfigVersion(),
                conn,
                sec
        );
        applyProbeSnapshot(entity, probe, checkedAt);

        if (probe.reachable() && probe.physicalClusterId() != null && !probe.physicalClusterId().isBlank()) {
            String verifiedPhysicalId = probe.physicalClusterId().trim();
            List<BoundDatasourceRow> boundDatasources = queryBoundDatasources(entity.getId());
            rekeyBoundDatasourceLocks(entity, verifiedPhysicalId, boundDatasources);
            entity.setPhysicalClusterId(verifiedPhysicalId);
            if ((entity.getVersion() == null || entity.getVersion().isBlank())
                    && probe.detectedVersion() != null && !probe.detectedVersion().isBlank()) {
                entity.setVersion(probe.detectedVersion().trim());
            }
            if (activate && !BdpClusterEntity.STATUS_DISABLED.equals(entity.getStatus())) {
                entity.setStatus(BdpClusterEntity.STATUS_ACTIVE);
            }
        }

        BdpClusterEntity saved = clusterRepository.saveAndFlush(entity);
        ensureActiveDefault(saved, false);
        return new ClusterProbeResponse(
                saved.getId(),
                saved.getClusterCode(),
                saved.getClusterType(),
                probe.reachable(),
                saved.getHealthStatus(),
                saved.getStatus(),
                saved.getPhysicalClusterId(),
                probe.detectedVersion(),
                probe.message(),
                probe.latencyMs(),
                saved.getConfigVersion(),
                false,
                probe.metrics(),
                checkedAt
        );
    }

    /**
     * Health-only inspection probe:
     * <ul>
     *   <li>Updates {@code healthStatus}, {@code lastHealthJson}, and {@code lastCheckedAt}
     *       <b>WITHOUT incrementing {@code configVersion}</b>.</li>
     *   <li>If an {@code ACTIVE} cluster's remote {@code physicalClusterId} drifted and collides
     *       with another environment's {@code bdp_storage_coordinate_lock}, immediately fences the
     *       cluster to {@code FENCED_COLLISION}, revokes active {@code bdp_service_identity} tokens
     *       for that environment, and commits.</li>
     * </ul>
     */
    @Transactional
    public ClusterProbeResponse probeHealthOnly(Long clusterId) {
        return probeHealthOnly(null, clusterId);
    }

    @Transactional
    public ClusterProbeResponse probeHealthOnly(Long expectedEnvironmentId, Long clusterId) {
        BdpClusterEntity entity = clusterRepository.findByIdForUpdate(clusterId)
                .orElseThrow(() -> new BdpException("CLUSTER_NOT_FOUND", "Cluster not found: " + clusterId, 404));
        if (expectedEnvironmentId != null) {
            environmentContextResolver.requireSameEnvironment(
                    expectedEnvironmentId, entity.getEnvironmentId(), "CLUSTER", clusterId);
        }

        Map<String, Object> conn = validatedConnection(entity);
        Map<String, Object> sec = secretCipher.decryptJsonMap(entity.getSecretConfig());

        Instant checkedAt = Instant.now();
        ClusterPhysicalProber.ProbeOutcome probe = clusterPhysicalProber.probe(
                entity.getClusterCode(),
                entity.getClusterType(),
                entity.getConfigVersion(),
                conn,
                sec
        );

        boolean fencedCollision = false;
        String effectiveMessage = probe.message();

        if (BdpClusterEntity.STATUS_ACTIVE.equals(entity.getStatus())
                && probe.reachable()
                && probe.physicalClusterId() != null
                && !probe.physicalClusterId().isBlank()) {
            String remotePhysicalId = probe.physicalClusterId().trim();
            if (entity.getPhysicalClusterId() != null && !entity.getPhysicalClusterId().equals(remotePhysicalId)) {
                List<BoundDatasourceRow> boundDatasources = queryBoundDatasources(entity.getId());
                Optional<BdpStorageCoordinateLockEntity> conflictOpt =
                        detectCrossEnvDriftConflict(entity, remotePhysicalId, boundDatasources);

                if (conflictOpt.isPresent()) {
                    fencedCollision = true;
                    BdpStorageCoordinateLockEntity conflict = conflictOpt.get();
                    effectiveMessage = "FENCED_COLLISION: Remote physicalClusterId drifted from '"
                            + entity.getPhysicalClusterId() + "' to '" + remotePhysicalId
                            + "' and collided with coordinate '" + conflict.getCoordinateKey()
                            + "' owned by environmentId=" + conflict.getEnvironmentId();
                    entity.setStatus(BdpClusterEntity.STATUS_FENCED_COLLISION);
                    entity.setHealthStatus("DOWN");
                    int revokedTokens = revokeActiveServiceIdentities(entity.getEnvironmentId());
                    log.error("{} (revoked {} active service token(s))", effectiveMessage, revokedTokens);
                } else {
                    rekeyBoundDatasourceLocks(entity, remotePhysicalId, boundDatasources);
                    entity.setPhysicalClusterId(remotePhysicalId);
                }
            }
        }

        if (!fencedCollision) {
            applyProbeSnapshot(entity, probe, checkedAt);
        } else {
            Map<String, Object> fencedSnapshot = new LinkedHashMap<>();
            fencedSnapshot.put("reachable", probe.reachable());
            fencedSnapshot.put("healthStatus", "DOWN");
            fencedSnapshot.put("fencedCollision", true);
            fencedSnapshot.put("driftedPhysicalClusterId", probe.physicalClusterId());
            fencedSnapshot.put("message", effectiveMessage);
            fencedSnapshot.put("latencyMs", probe.latencyMs());
            fencedSnapshot.put("checkedAt", checkedAt.toString());
            entity.setLastHealthJson(writeJson(fencedSnapshot));
            entity.setLastCheckedAt(checkedAt);
        }

        // Note: configVersion is strictly untouched!
        BdpClusterEntity saved = clusterRepository.saveAndFlush(entity);
        ensureActiveDefault(saved, false);
        return new ClusterProbeResponse(
                saved.getId(),
                saved.getClusterCode(),
                saved.getClusterType(),
                probe.reachable(),
                saved.getHealthStatus(),
                saved.getStatus(),
                saved.getPhysicalClusterId(),
                probe.detectedVersion(),
                effectiveMessage,
                probe.latencyMs(),
                saved.getConfigVersion(),
                fencedCollision,
                probe.metrics(),
                checkedAt
        );
    }

    /**
     * Internal-only decrypted cluster lookup for security connection factories and authenticated attempt resolvers.
     */
    public ResolvedClusterConfig resolveDecryptedCluster(Long clusterId) {
        BdpClusterEntity entity = requireClusterEntity(clusterId);
        return toResolvedConfig(entity);
    }

    public ResolvedClusterConfig resolveDecryptedClusterByCode(String clusterCode) {
        BdpClusterEntity entity = clusterRepository.findByClusterCode(clusterCode)
                .orElseThrow(() -> new BdpException("CLUSTER_NOT_FOUND", "Cluster not found: " + clusterCode, 404));
        return toResolvedConfig(entity);
    }

    public Optional<ResolvedClusterConfig> findDefaultDecryptedCluster(Long environmentId, String clusterType) {
        if (environmentId == null || clusterType == null || clusterType.isBlank()) {
            return Optional.empty();
        }
        return clusterRepository
                .findFirstByEnvironmentIdAndClusterTypeAndDefaultClusterTrueOrderByIdAsc(
                        environmentId, clusterType.trim().toUpperCase(Locale.ROOT))
                .map(this::toResolvedConfig);
    }

    public ResolvedClusterConfig requireActiveVerifiedCluster(Long expectedEnvironmentId, Long clusterId) {
        BdpClusterEntity entity = requireClusterEntity(clusterId);
        if (expectedEnvironmentId != null) {
            environmentContextResolver.requireSameEnvironment(
                    expectedEnvironmentId, entity.getEnvironmentId(), "CLUSTER", clusterId);
        }
        if (BdpClusterEntity.STATUS_FENCED_COLLISION.equals(entity.getStatus())) {
            throw new BdpException(
                    "CLUSTER_FENCED_COLLISION",
                    "Cluster '" + entity.getClusterCode() + "' is fenced due to cross-environment physical storage collision",
                    409
            );
        }
        if (!BdpClusterEntity.STATUS_ACTIVE.equals(entity.getStatus())
                || entity.getPhysicalClusterId() == null
                || entity.getPhysicalClusterId().isBlank()) {
            throw new BdpException(
                    "CLUSTER_VERIFICATION_REQUIRED",
                    "Cluster '" + entity.getClusterCode() + "' must be ACTIVE with a verified physicalClusterId (current status="
                            + entity.getStatus() + ")",
                    409
            );
        }
        return toResolvedConfig(entity);
    }

    /**
     * Strict plugin capability guard ensuring unregistered subsystem capabilities (such as using a
     * health-only {@code STARROCKS} plugin as a {@code DORIS_SINK}) fail explicitly with HTTP 400
     * instead of silently falling back to built-in factories.
     */
    public ComponentPluginDescriptor requirePluginCapability(Long clusterId, String requiredCapability) {
        BdpClusterEntity entity = requireClusterEntity(clusterId);
        return requirePluginCapability(entity.getClusterType(), requiredCapability);
    }

    public ComponentPluginDescriptor requirePluginCapability(String clusterType, String requiredCapability) {
        ComponentPluginDescriptor descriptor = requireRegisteredDescriptor(clusterType);
        if (requiredCapability == null || requiredCapability.isBlank()
                || !descriptor.getCapabilities().contains(requiredCapability.trim())) {
            throw new BdpException(
                    "UNSUPPORTED_PLUGIN_CAPABILITY",
                    "Component plugin '" + descriptor.getTypeCode() + "' does not support capability '"
                            + requiredCapability + "' (declared capabilities: " + descriptor.getCapabilities() + ")",
                    400
            );
        }
        return descriptor;
    }

    public BdpClusterEntity requireClusterEntity(Long clusterId) {
        if (clusterId == null) {
            throw new BdpException("INVALID_CLUSTER_ID", "clusterId must not be null", 400);
        }
        return clusterRepository.findById(clusterId)
                .orElseThrow(() -> new BdpException("CLUSTER_NOT_FOUND", "Cluster not found: " + clusterId, 404));
    }

    private void rekeyBoundDatasourceLocks(BdpClusterEntity cluster,
                                           String verifiedPhysicalClusterId,
                                           List<BoundDatasourceRow> boundDatasources) {
        if (Objects.equals(cluster.getPhysicalClusterId(), verifiedPhysicalClusterId)) {
            storageCoordinateLockService.releaseLocksForDatasources(boundDatasources.stream()
                    .map(BoundDatasourceRow::id).toList());
        } else {
            storageCoordinateLockService.releaseLocksForCluster(cluster.getId());
        }
        for (BoundDatasourceRow ds : boundDatasources) {
            List<String> coordinateKeys = storageCoordinateLockService.buildCoordinateKeysForDatasource(
                    cluster.getClusterType(),
                    verifiedPhysicalClusterId,
                    ds.datasourceType(),
                    ds.connectionConfig(),
                    ds.tableName()
            );
            if (coordinateKeys.isEmpty()) {
                throw new BdpException("INVALID_STORAGE_COORDINATE", "Bound datasource has no coordinate", 409);
            }
            for (String key : coordinateKeys) {
                storageCoordinateLockService.acquireOrVerifyLock(
                        key,
                        cluster.getEnvironmentId(),
                        cluster.getId(),
                        ds.id()
                );
            }
            markDatasourcePhysicalVerified(ds.id(), true);
        }
    }

    private Optional<BdpStorageCoordinateLockEntity> detectCrossEnvDriftConflict(
            BdpClusterEntity cluster,
            String remotePhysicalId,
            List<BoundDatasourceRow> boundDatasources) {
        for (BoundDatasourceRow ds : boundDatasources) {
            List<String> coordinateKeys = storageCoordinateLockService.buildCoordinateKeysForDatasource(
                    cluster.getClusterType(),
                    remotePhysicalId,
                    ds.datasourceType(),
                    ds.connectionConfig(),
                    ds.tableName()
            );
            for (String key : coordinateKeys) {
                Optional<BdpStorageCoordinateLockEntity> conflict =
                        storageCoordinateLockService.findConflictingEnvironmentLock(key, cluster.getEnvironmentId());
                if (conflict.isPresent()) {
                    return conflict;
                }
            }
        }
        return Optional.empty();
    }

    private List<BoundDatasourceRow> queryBoundDatasources(Long clusterId) {
        return jdbcTemplate.query("""
                SELECT id, datasource_type, connection_config, table_name, status
                FROM bdp_datasource WHERE cluster_id = ? ORDER BY id FOR UPDATE
                """, (rs, rowNum) -> new BoundDatasourceRow(
                        rs.getLong("id"), rs.getString("datasource_type"),
                        readMap(rs.getString("connection_config")), rs.getString("table_name"),
                        rs.getString("status")), clusterId);
    }

    private void markDatasourcePhysicalVerified(Long datasourceId, boolean verified) {
        int changed = jdbcTemplate.update("""
                UPDATE bdp_datasource SET physical_verified = ?, updated_at = CURRENT_TIMESTAMP WHERE id = ?
                """, verified ? 1 : 0, datasourceId);
        if (changed != 1) {
            throw new BdpException("DATASOURCE_BINDING_CHANGED", "Datasource verification update failed", 409);
        }
    }

    private int revokeActiveServiceIdentities(Long environmentId) {
        return jdbcTemplate.update("""
                UPDATE bdp_service_identity SET status = 'REVOKED', revoked_at = CURRENT_TIMESTAMP
                WHERE environment_id = ? AND status = 'ACTIVE'
                """, environmentId);
    }

    private long countReferences(String sql, Long clusterId) {
        return Objects.requireNonNull(jdbcTemplate.queryForObject(sql, Long.class, clusterId));
    }

    /** Serialize binding changes and resolve the verified physical endpoint under a write lock. */
    @Transactional
    public ResolvedClusterConfig reserveKafkaTopic(Long environmentId, Long clusterId, Long datasourceId, String topic) {
        BdpClusterEntity cluster = clusterRepository.findByIdForUpdate(clusterId)
                .orElseThrow(() -> new BdpException("CLUSTER_NOT_FOUND", "Cluster not found", 404));
        entityManager.refresh(cluster, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        ResolvedClusterConfig verified = requireActiveVerifiedCluster(environmentId, cluster.getId());
        String key = storageCoordinateLockService.buildCoordinateKey("KAFKA", verified.physicalClusterId(), null, topic);
        storageCoordinateLockService.acquireOrVerifyLock(key, environmentId, clusterId, datasourceId == null ? 0L : datasourceId);
        return verified;
    }

    @Transactional
    public void lockEnvironment(Long environmentId) {
        environmentRepository.findByIdForUpdate(environmentId)
                .orElseThrow(() -> new BdpException("ENVIRONMENT_NOT_FOUND", "Environment not found", 404));
    }

    private void clearDefaultClustersForType(Long environmentId, String clusterType, Long excludeClusterId) {
        List<BdpClusterEntity> currentDefaults = clusterRepository
                .findByEnvironmentIdAndClusterTypeAndDefaultClusterTrue(environmentId, clusterType);
        for (BdpClusterEntity existing : currentDefaults) {
            if (excludeClusterId == null || !Objects.equals(existing.getId(), excludeClusterId)) {
                existing.setDefaultCluster(false);
                clusterRepository.saveAndFlush(existing);
            }
        }
    }

    private ComponentPluginDescriptor requireRegisteredDescriptor(String rawClusterType) {
        if (rawClusterType == null || rawClusterType.isBlank()) {
            throw new BdpException("UNSUPPORTED_CLUSTER_PLUGIN", "clusterType is required", 400);
        }
        return pluginRegistry.getDescriptor(rawClusterType.trim().toUpperCase(Locale.ROOT))
                .orElseThrow(() -> new BdpException(
                        "UNSUPPORTED_CLUSTER_PLUGIN",
                        "Unsupported clusterType '" + rawClusterType + "': no plugin registered in ComponentPluginRegistry",
                        400
                ));
    }

    private void applyProbeSnapshot(BdpClusterEntity entity,
                                    ClusterPhysicalProber.ProbeOutcome probe,
                                    Instant checkedAt) {
        String health = (probe.healthStatus() == null || probe.healthStatus().isBlank())
                ? (probe.reachable() ? "UP" : "DOWN")
                : probe.healthStatus().trim().toUpperCase(Locale.ROOT);
        entity.setHealthStatus(health);
        entity.setLastCheckedAt(checkedAt);

        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("reachable", probe.reachable());
        snapshot.put("healthStatus", health);
        snapshot.put("physicalClusterId", probe.physicalClusterId());
        snapshot.put("detectedVersion", probe.detectedVersion());
        snapshot.put("message", probe.message());
        snapshot.put("latencyMs", probe.latencyMs());
        snapshot.put("metrics", probe.metrics());
        snapshot.put("checkedAt", checkedAt.toString());
        entity.setLastHealthJson(writeJson(snapshot));
    }

    /** Diagnostic only. A missing required field contributes exactly one violation, including blank strings. */
    public boolean isSoleMissingRequiredField(BdpClusterEntity entity, String field) {
        Map<String, Object> schema = requireRegisteredDescriptor(entity.getClusterType()).getConnectionSchema();
        if (!(schema.get("required") instanceof java.util.Collection<?> required) || !required.contains(field)) {
            return false;
        }
        Map<String, Object> connection = readMap(entity.getConnectionConfig());
        Object value = connection.get(field);
        return (value == null || value instanceof String text && text.isBlank())
                && PluginJsonSchemaValidator.validate(schema, connection).size() == 1;
    }

    public Map<String, Object> validatedConnection(BdpClusterEntity entity) {
        Map<String, Object> connection = readMap(entity.getConnectionConfig());
        ComponentPluginDescriptor descriptor = requireRegisteredDescriptor(entity.getClusterType());
        PluginJsonSchemaValidator.validateOrThrow(descriptor.getConnectionSchema(), connection);
        return connection;
    }

    private ResolvedClusterConfig toResolvedConfig(BdpClusterEntity entity) {
        return new ResolvedClusterConfig(
                entity.getId(),
                entity.getEnvironmentId(),
                entity.getClusterCode(),
                entity.getClusterName(),
                entity.getClusterType(),
                entity.getVersion(),
                entity.getDeploymentMode(),
                entity.getPhysicalClusterId(),
                entity.isDefaultCluster(),
                entity.getStatus(),
                entity.getConfigVersion(),
                validatedConnection(entity),
                secretCipher.decryptJsonMap(entity.getSecretConfig())
        );
    }

    public ClusterResponse toPublicResponse(BdpClusterEntity entity, String environmentCode) {
        Map<String, Object> plainSecrets = secretCipher.decryptJsonMap(entity.getSecretConfig());
        ClusterResponse resp = new ClusterResponse();
        resp.setId(entity.getId());
        resp.setEnvironmentId(entity.getEnvironmentId());
        resp.setEnvironmentCode(environmentCode);
        resp.setClusterCode(entity.getClusterCode());
        resp.setClusterName(entity.getClusterName());
        resp.setClusterType(entity.getClusterType());
        resp.setVersion(entity.getVersion());
        resp.setDeploymentMode(entity.getDeploymentMode());
        resp.setConnectionConfig(validatedConnection(entity));
        resp.setSecretConfig(SecretCipher.maskSecretMap(plainSecrets));
        resp.setSecretKeys(SecretCipher.extractSecretKeys(plainSecrets));
        resp.setPhysicalClusterId(entity.getPhysicalClusterId());
        resp.setDefaultCluster(entity.isDefaultCluster());
        resp.setStatus(entity.getStatus());
        resp.setConfigVersion(entity.getConfigVersion());
        resp.setOptVersion(entity.getOptVersion());
        resp.setHealthStatus(entity.getHealthStatus());
        resp.setLastHealth(entity.getLastHealthJson() == null ? null : readMap(entity.getLastHealthJson()));
        resp.setLastCheckedAt(entity.getLastCheckedAt());
        resp.setCreatedAt(entity.getCreatedAt());
        resp.setUpdatedAt(entity.getUpdatedAt());
        return resp;
    }

    private String resolveEnvCode(Long environmentId) {
        if (environmentId == null) {
            return null;
        }
        return environmentRepository.findById(environmentId)
                .map(BdpEnvironmentEntity::getEnvCode)
                .orElse(null);
    }

    private static String resolveDeploymentMode(String explicitMode,
                                                Map<String, Object> connConfig,
                                                ComponentPluginDescriptor descriptor) {
        if (explicitMode != null && !explicitMode.isBlank()) {
            String mode = explicitMode.trim().toUpperCase(Locale.ROOT);
            if (connConfig.containsKey("deploymentMode") && !mode.equals(connConfig.get("deploymentMode"))) {
                throw new BdpException("INVALID_DEPLOYMENT_MODE", "Conflicting deployment modes", 400);
            }
            return mode;
        }
        Object fromConn = connConfig.get("deploymentMode");
        if (fromConn != null && !String.valueOf(fromConn).isBlank()) {
            return String.valueOf(fromConn).trim().toUpperCase(Locale.ROOT);
        }
        if (!descriptor.getSupportedDeploymentModes().isEmpty()) {
            return descriptor.getSupportedDeploymentModes().get(0);
        }
        return null;
    }

    private static String validateClusterCode(String rawCode) {
        if (rawCode == null || rawCode.isBlank()) {
            throw new BdpException("INVALID_CLUSTER_CODE", "clusterCode is required", 400);
        }
        String trimmed = rawCode.trim();
        if (!CLUSTER_CODE_PATTERN.matcher(trimmed).matches()) {
            throw new BdpException(
                    "INVALID_CLUSTER_CODE",
                    "Invalid clusterCode '" + rawCode + "': must match ^[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}$",
                    400
            );
        }
        return trimmed;
    }

    private static String validateClusterName(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            throw new BdpException("INVALID_CLUSTER_NAME", "clusterName is required", 400);
        }
        return rawName.trim();
    }

    private static String normalizeRequestedStatus(String rawStatus) {
        if (rawStatus == null || rawStatus.isBlank()) {
            return null;
        }
        String upper = rawStatus.trim().toUpperCase(Locale.ROOT);
        if (!BdpClusterEntity.STATUS_PENDING_VERIFICATION.equals(upper)
                && !BdpClusterEntity.STATUS_ACTIVE.equals(upper)
                && !BdpClusterEntity.STATUS_DISABLED.equals(upper)) {
            throw new BdpException("INVALID_CLUSTER_STATUS",
                    "Unsupported requested cluster status: " + rawStatus, 400);
        }
        return upper;
    }

    private static String firstNonBlank(String primary, String fallback) {
        if (primary != null && !primary.isBlank()) {
            return primary.trim();
        }
        return (fallback == null || fallback.isBlank()) ? null : fallback.trim();
    }

    private static void registerAfterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new BdpException("JSON_SERIALIZE_ERROR", "Failed serializing cluster JSON", ex);
        }
    }

    private Map<String, Object> readMap(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(json, MAP_TYPE);
            return parsed == null ? new LinkedHashMap<>() : parsed;
        } catch (Exception ex) {
            throw new BdpException("INVALID_CONNECTION_CONFIG", "Stored connection configuration is invalid", 409);
        }
    }
}
