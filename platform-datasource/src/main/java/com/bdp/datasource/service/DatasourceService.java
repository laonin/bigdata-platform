package com.bdp.datasource.service;

import com.bdp.common.domain.HBaseTableName;
import com.bdp.cluster.connectivity.ClusterPhysicalProber;
import com.bdp.cluster.context.EnvironmentContext;
import com.bdp.cluster.context.EnvironmentContextHolder;
import com.bdp.cluster.context.EnvironmentContextResolver;
import com.bdp.cluster.dto.ClusterProbeResponse;
import com.bdp.cluster.dto.ResolvedClusterConfig;
import com.bdp.cluster.entity.BdpClusterEntity;
import com.bdp.cluster.entity.BdpEnvironmentEntity;
import com.bdp.cluster.plugin.BuiltInComponentPlugins;
import com.bdp.cluster.plugin.PluginCapabilities;
import com.bdp.cluster.repository.BdpClusterRepository;
import com.bdp.cluster.repository.BdpEnvironmentRepository;
import com.bdp.cluster.service.ClusterService;
import com.bdp.cluster.service.MaintenanceGateService;
import com.bdp.cluster.service.StorageCoordinateLockService;
import com.bdp.common.domain.DatasourceType;
import com.bdp.common.domain.EventFormat;
import com.bdp.common.dto.flink.ResolvedStorageSpecDto;
import com.bdp.common.exception.BdpException;
import com.bdp.common.security.SecretCipher;
import com.bdp.datasource.dto.DatasourceImpactedConsumer;
import com.bdp.datasource.dto.DatasourceRequest;
import com.bdp.datasource.dto.DatasourceResponse;
import com.bdp.datasource.dto.ResolvedDatasourceSpec;
import com.bdp.datasource.entity.BdpDatasourceEntity;
import com.bdp.datasource.repository.BdpDatasourceRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Multi-environment, cluster-aware shared data source asset service implementing:
 * <ul>
 *   <li>Environment-scoped uniqueness {@code (environment_id, datasource_code)} and cross-env reference denial ({@code 400 CROSS_ENV_REFERENCE_DENIED}).</li>
 *   <li>Plugin capability enforcement ({@code 400 UNSUPPORTED_PLUGIN_CAPABILITY}).</li>
 *   <li>Authoritative single {@code tableName} / {@code topic} validation ({@code 400 INVALID_TABLE_NAME}).</li>
 *   <li>{@code PENDING_VERIFICATION} activation gate ({@code 409 DATASOURCE_VERIFICATION_REQUIRED}) and {@code MaintenanceGateService} check ({@code 503 UPGRADE_MAINTENANCE_LOCKED}).</li>
 *   <li>Atomic physical storage coordinate locks via {@link StorageCoordinateLockService} ({@code 409 CROSS_ENV_STORAGE_COLLISION}).</li>
 *   <li>AES-256-GCM {@code secret_config} encryption, legacy {@code connection_config} secret scrubbing, {@code "******"} masking, and patch preservation.</li>
 * </ul>
 */
@Service
public class DatasourceService implements com.bdp.common.spi.VerifiedDatasourceResolver {


    public static final Set<String> LEGACY_SECRET_KEYS = Set.of(
            "password",
            "dorisPassword",
            "saslPassword",
            "basicAuthPassword",
            "keytabBase64",
            "truststorePassword",
            "keystorePassword",
            "keyPassword",
            "truststorePem",
            "keystoreCertChainPem",
            "keystorePrivateKeyPem",
            "truststoreBase64",
            "keystoreBase64", "keytabBytes", "sasl.jaas.config", "ssl.keystore.key",
            "ssl.truststore.certificates", "ssl.keystore.certificate.chain", "ssl.truststore.password",
            "ssl.keystore.password", "ssl.key.password", "basicAuthUsername"
    );

    private static final Set<String> CLUSTER_TRANSPORT_KEYS = Set.of(
            "bootstrapServers",
            "securityProtocol",
            "saslMechanism",
            "saslUsername",
            "saslKerberosServiceName",
            "sslEndpointIdentificationAlgorithm",
            "zkQuorum",
            "zkPort",
            "znodeParent",
            "authMode",
            "kerberosPrincipal",
            "masterPrincipal",
            "regionServerPrincipal",
            "krb5ConfPath",
            "feHost",
            "queryPort",
            "feHttpPort",
            "beHttpPort",
            "tlsEnabled",
            "allowedRedirectEndpoints"
    );

    private static final Pattern KAFKA_TOPIC_PATTERN = Pattern.compile("^[A-Za-z0-9._\\-]{1,249}$");
    private static final Pattern DORIS_IDENTIFIER_PATTERN = Pattern.compile("^[A-Za-z0-9_$\\-]{1,128}$");
    private static final TypeReference<LinkedHashMap<String, Object>> MAP_TYPE = new TypeReference<>() {};
    private static final TypeReference<ArrayList<String>> STRING_LIST_TYPE = new TypeReference<>() {};

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    private final BdpDatasourceRepository repository;
    private final BdpClusterRepository clusterRepository;
    private final BdpEnvironmentRepository environmentRepository;
    private final EnvironmentContextResolver environmentContextResolver;
    private final ClusterService clusterService;
    private final StorageCoordinateLockService storageCoordinateLockService;
    private final MaintenanceGateService maintenanceGateService;
    private final SecretCipher secretCipher;
    private final DatasourceConnectivityChecker connectivityChecker;
    private final ClusterPhysicalProber physicalProber;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public DatasourceService(BdpDatasourceRepository repository,
                             BdpClusterRepository clusterRepository,
                             BdpEnvironmentRepository environmentRepository,
                             EnvironmentContextResolver environmentContextResolver,
                             ClusterService clusterService,
                             StorageCoordinateLockService storageCoordinateLockService,
                             MaintenanceGateService maintenanceGateService,
                             SecretCipher secretCipher,
                             DatasourceConnectivityChecker connectivityChecker,
                             ClusterPhysicalProber physicalProber,
                             JdbcTemplate jdbcTemplate,
                             ObjectMapper objectMapper) {
        this.repository = repository;
        this.clusterRepository = clusterRepository;
        this.environmentRepository = environmentRepository;
        this.environmentContextResolver = environmentContextResolver;
        this.clusterService = clusterService;
        this.storageCoordinateLockService = storageCoordinateLockService;
        this.maintenanceGateService = maintenanceGateService;
        this.secretCipher = secretCipher;
        this.connectivityChecker = connectivityChecker;
        this.physicalProber = physicalProber;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    // -------------------------------------------------------------------------
    // Backward-compatible Java convenience methods (defaulting to current/default env)
    // -------------------------------------------------------------------------

    @Transactional
    public DatasourceResponse create(DatasourceRequest request) {
        Long envId = resolveImplicitEnvironmentId(request);
        return create(envId, request);
    }

    @Transactional
    public DatasourceResponse update(Long id, DatasourceRequest request) {
        BdpDatasourceEntity existing = requireEntity(id);
        EnvironmentContext boundCtx = EnvironmentContextHolder.get();
        Long envId = boundCtx != null ? boundCtx.environmentId() : existing.getEnvironmentId();
        return update(envId, id, request);
    }

    public DatasourceResponse getById(Long id) {
        BdpDatasourceEntity entity = requireEntity(id);
        EnvironmentContext boundCtx = EnvironmentContextHolder.get();
        if (boundCtx != null) {
            environmentContextResolver.requireSameEnvironment(
                    boundCtx.environmentId(), entity.getEnvironmentId(), "DATASOURCE", id);
        }
        return toResponse(entity);
    }

    public DatasourceResponse getByCode(String code) {
        Long envId = resolveImplicitReadEnvironmentId();
        return getByCode(envId, code);
    }

    public List<DatasourceResponse> list(DatasourceType type) {
        Long envId = resolveImplicitReadEnvironmentId();
        return list(envId, type);
    }

    @Transactional
    public DatasourceConnectivityChecker.ConnectivityCheckResult testConnection(DatasourceRequest request) {
        Long envId = resolveImplicitEnvironmentId(request);
        return testConnection(envId, request);
    }

    @Transactional
    public void delete(Long id) {
        BdpDatasourceEntity entity = requireEntity(id);
        EnvironmentContext boundCtx = EnvironmentContextHolder.get();
        Long envId = boundCtx != null ? boundCtx.environmentId() : entity.getEnvironmentId();
        delete(envId, id);
    }

    // -------------------------------------------------------------------------
    // Authoritative environment-scoped operations
    // -------------------------------------------------------------------------

    @Transactional
    public DatasourceResponse create(Long environmentId, DatasourceRequest request) {
        Objects.requireNonNull(environmentId, "environmentId must not be null");
        clusterService.lockEnvironment(environmentId);
        maintenanceGateService.assertReadyForMutation();
        EnvironmentContext envCtx = environmentContextResolver.resolveActiveById(environmentId);
        verifyRequestEnvironmentMatches(envCtx, request);

        if (request == null) {
            throw new BdpException("DATASOURCE_VALIDATION_FAILED", "Request body is required", 400);
        }
        if (request.getDatasourceCode() == null || request.getDatasourceCode().isBlank()) {
            throw new BdpException("DATASOURCE_VALIDATION_FAILED", "datasourceCode is required", 400);
        }
        String trimmedCode = request.getDatasourceCode().trim();
        if (repository.existsByEnvironmentIdAndDatasourceCode(environmentId, trimmedCode)) {
            throw new BdpException(
                    "DATASOURCE_DUPLICATE_CODE",
                    "Datasource code '" + trimmedCode + "' already exists in environment '" + envCtx.envCode() + "'",
                    409
            );
        }
        if (request.getDatasourceType() == null) {
            throw new BdpException("DATASOURCE_VALIDATION_FAILED", "datasourceType is required", 400);
        }

        String requestedStatus = normalizeRequestedStatus(request.getStatus());

        // Resolve bound cluster (explicit clusterId/clusterCode or environment default cluster for type)
        BdpClusterEntity cluster = resolveBoundCluster(environmentId, request.getDatasourceType(),
                request.getClusterId(), request.getClusterCode(), null, request.getConnectionConfig());

        // Prepare sanitized connectionConfig and merged encrypted secrets
        Map<String, Object> dsConn = request.getConnectionConfig() == null
                ? new LinkedHashMap<>()
                : new LinkedHashMap<>(request.getConnectionConfig());
        Map<String, Object> legacyExtractedSecrets = extractAndRemoveLegacySecrets(dsConn);
        Map<String, Object> mergedPlainSecrets = mergeIncomingSecrets(Map.of(), legacyExtractedSecrets, request.getSecretConfig());

        // Validate single authoritative tableName / topic and required fields against effective cluster+ds config
        Map<String, Object> clusterConn = cluster == null ? Map.of() : readMap(cluster.getConnectionConfig());
        String canonicalTable = validateAndCanonicalizeTable(request.getDatasourceType(), request.getTableName(), dsConn, clusterConn);
        validateRequestFields(request, dsConn, clusterConn, cluster != null, true);

        // Connectivity check & PENDING_VERIFICATION gate
        VerificationDecision verification = evaluateVerificationAndConnectivity(
                environmentId,
                request,
                cluster,
                dsConn,
                mergedPlainSecrets,
                requestedStatus,
                request.isVerifyConnectivity(),
                true
        );
        cluster = verification.cluster();

        BdpDatasourceEntity entity = new BdpDatasourceEntity();
        entity.setEnvironmentId(environmentId);
        entity.setClusterId(cluster != null ? cluster.getId() : null);
        entity.setDatasourceCode(trimmedCode);
        applyMutableFields(entity, request, dsConn, mergedPlainSecrets, canonicalTable);
        entity.setVersion(1);
        entity.setPhysicalVerified(verification.physicalVerified());
        entity.setStatus(verification.finalStatus());

        BdpDatasourceEntity saved = repository.saveAndFlush(entity);

        if (verification.acquireCoordinateLock() && cluster != null) {
            acquireDatasourceCoordinateLocks(environmentId, cluster, saved, dsConn);
        }

        return toResponse(saved, envCtx.envCode(), cluster);
    }

    @Transactional
    public DatasourceResponse update(Long environmentId, Long id, DatasourceRequest request) {
        Objects.requireNonNull(environmentId, "environmentId must not be null");
        clusterService.lockEnvironment(environmentId);
        maintenanceGateService.assertReadyForMutation();
        EnvironmentContext envCtx = environmentContextResolver.resolveActiveById(environmentId);
        verifyRequestEnvironmentMatches(envCtx, request);

        if (request == null) {
            throw new BdpException("DATASOURCE_VALIDATION_FAILED", "Request body is required", 400);
        }

        BdpDatasourceEntity entity = requireEntity(id);
        environmentContextResolver.requireSameEnvironment(environmentId, entity.getEnvironmentId(), "DATASOURCE", id);

        // The convenience overload may have loaded the entity before waiting for the environment lock.
        entityManager.refresh(entity, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        if (request.getExpectedVersion() != null && !request.getExpectedVersion().equals(entity.getVersion())) {
            throw new BdpException("DATASOURCE_VERSION_CONFLICT", "Review the latest datasource before saving", 409);
        }

        DatasourceType existingType = DatasourceType.valueOf(entity.getDatasourceType());
        if (request.getDatasourceType() != null && request.getDatasourceType() != existingType) {
            throw new BdpException("DATASOURCE_TYPE_IMMUTABLE", "datasourceType cannot be changed after creation", 400);
        }
        DatasourceType effectiveType = existingType;

        if (request.getDatasourceCode() != null && !request.getDatasourceCode().isBlank()
                && !request.getDatasourceCode().trim().equals(entity.getDatasourceCode())) {
            throw new BdpException("DATASOURCE_CODE_IMMUTABLE", "datasourceCode cannot be changed after creation", 400);
        }

        String requestedStatus = normalizeRequestedStatus(request.getStatus());

        Map<String, Object> existingConn = readMap(entity.getConnectionConfig());
        Map<String, Object> legacyFromExistingConn = extractAndRemoveLegacySecrets(existingConn);
        Map<String, Object> existingSecrets = decryptSecrets(entity.getSecretConfig());
        for (Map.Entry<String, Object> e : legacyFromExistingConn.entrySet()) {
            existingSecrets.putIfAbsent(e.getKey(), e.getValue());
        }

        Map<String, Object> incomingConn = (request.getConnectionConfig() == null || request.getConnectionConfig().isEmpty())
                ? new LinkedHashMap<>(existingConn)
                : new LinkedHashMap<>(request.getConnectionConfig());
        Map<String, Object> legacyFromIncoming = extractAndRemoveLegacySecrets(incomingConn);
        Map<String, Object> mergedPlainSecrets = mergeIncomingSecrets(
                existingSecrets, legacyFromIncoming, request.getSecretConfig());

        BdpClusterEntity cluster = resolveBoundCluster(
                environmentId,
                effectiveType,
                request.getClusterId(),
                request.getClusterCode(),
                entity.getClusterId(),
                incomingConn
        );

        DatasourceRequest effectiveReq = mergeRequestWithExisting(entity, request, effectiveType);
        Map<String, Object> clusterConn = cluster == null ? Map.of() : readMap(cluster.getConnectionConfig());
        String requestedTable = (request.getTableName() != null && !request.getTableName().isBlank())
                ? request.getTableName()
                : (hasExplicitTableInMap(effectiveType, request.getConnectionConfig()) ? null : entity.getTableName());
        String canonicalTable = validateAndCanonicalizeTable(effectiveType, requestedTable, incomingConn, clusterConn);
        validateRequestFields(effectiveReq, incomingConn, clusterConn, cluster != null, false);

        boolean moved = !Objects.equals(entity.getClusterId(), cluster == null ? null : cluster.getId())
                || !Objects.equals(entity.getTableName(), canonicalTable);
        if (effectiveType == DatasourceType.KAFKA && request.getExpectedVersion() == null
                && (moved || !Objects.equals(entity.getEventFormat(), effectiveReq.getEventFormat())
                    || !Objects.equals(entity.getDiscriminatorField(), effectiveReq.getDiscriminatorField()))
                && countJobReferences(environmentId, id) > 0) {
            // Old clients may rename an asset. A job's input cannot change on an unversioned edit.
            throw new BdpException("DATASOURCE_VERSION_REQUIRED", "Review the referenced Kafka binding before changing it", 409);
        }
        boolean checkOffline = effectiveType == DatasourceType.DORIS && (moved
                || !Objects.equals(firstNonBlank(existingConn, "database"), firstNonBlank(incomingConn, "database"))
                || (requestedStatus != null && !BdpDatasourceEntity.STATUS_ACTIVE.equals(requestedStatus)));
        if (checkOffline) {
            new OfflineDatasourceUsage(jdbcTemplate, objectMapper).requireUnused(environmentId, id);
        }

        VerificationDecision verification = evaluateVerificationAndConnectivity(
                environmentId,
                effectiveReq,
                cluster,
                incomingConn,
                mergedPlainSecrets,
                requestedStatus != null ? requestedStatus : entity.getStatus(),
                request.isVerifyConnectivity(),
                requestedStatus != null
        );
        cluster = verification.cluster();
        // A verification result can also downgrade an asset when the request omits status.
        if (!Objects.equals(entity.getStatus(), verification.finalStatus())) {
            checkJobStatusChange(environmentId, id, request.getExpectedVersion(), verification.finalStatus());
        }
        if (!checkOffline && effectiveType == DatasourceType.DORIS && BdpDatasourceEntity.STATUS_ACTIVE.equals(entity.getStatus())
                && !BdpDatasourceEntity.STATUS_ACTIVE.equals(verification.finalStatus())) {
            new OfflineDatasourceUsage(jdbcTemplate, objectMapper).requireUnused(environmentId, id);
        }

        entity.setClusterId(cluster != null ? cluster.getId() : null);
        applyMutableFields(entity, effectiveReq, incomingConn, mergedPlainSecrets, canonicalTable);
        entity.setPhysicalVerified(verification.physicalVerified());
        entity.setStatus(verification.finalStatus());
        // Monotonic version bump enables Flink periodic hot-reload detection without restart
        entity.setVersion((entity.getVersion() == null ? 0 : entity.getVersion()) + 1);

        // Release old locks for this datasource and re-acquire atomically in this transaction
        storageCoordinateLockService.releaseLocksForDatasource(entity.getId());
        BdpDatasourceEntity saved = repository.saveAndFlush(entity);

        if (verification.acquireCoordinateLock() && cluster != null) {
            acquireDatasourceCoordinateLocks(environmentId, cluster, saved, incomingConn);
        }

        return toResponse(saved, envCtx.envCode(), cluster);
    }

    public DatasourceResponse getById(Long environmentId, Long id) {
        BdpDatasourceEntity entity = requireEntity(id);
        if (environmentId != null) {
            environmentContextResolver.requireSameEnvironment(environmentId, entity.getEnvironmentId(), "DATASOURCE", id);
        }
        return toResponse(entity);
    }

    public DatasourceResponse getByCode(Long environmentId, String code) {
        Objects.requireNonNull(environmentId, "environmentId must not be null");
        if (code == null || code.isBlank()) {
            throw new BdpException("DATASOURCE_VALIDATION_FAILED", "datasourceCode must not be blank", 400);
        }
        BdpDatasourceEntity entity = repository.findByEnvironmentIdAndDatasourceCode(environmentId, code.trim())
                .orElseThrow(() -> new BdpException("DATASOURCE_NOT_FOUND", "Datasource not found: " + code, 404));
        return toResponse(entity);
    }

    public List<DatasourceResponse> list(Long environmentId, DatasourceType type) {
        Objects.requireNonNull(environmentId, "environmentId must not be null");
        String envCode = resolveEnvCode(environmentId);
        return catalogRows(environmentId, type).stream().map(e -> toResponse(e, envCode, null)).toList();
    }

    private List<BdpDatasourceEntity> catalogRows(Long environmentId, DatasourceType type) {
        return type == null
                ? repository.findByEnvironmentIdOrderByIdAsc(environmentId)
                : repository.findByEnvironmentIdAndDatasourceTypeOrderByIdAsc(environmentId, type.name());
    }

    /** Public inventory only. Internal consumers, single reads and writes retain strict resolution. */
    public List<DatasourceResponse> listCatalog(Long environmentId, DatasourceType type) {
        Objects.requireNonNull(environmentId, "environmentId must not be null");
        String envCode = resolveEnvCode(environmentId);
        return catalogRows(environmentId, type).stream().map(row -> catalogEntry(row, envCode)).toList();
    }

    private DatasourceResponse catalogEntry(BdpDatasourceEntity row, String envCode) {
        if (row.getClusterId() == null) {
            return toResponse(row, envCode, null);
        }
        BdpClusterEntity cluster = clusterService.requireClusterEntity(row.getClusterId());
        environmentContextResolver.requireSameEnvironment(row.getEnvironmentId(), cluster.getEnvironmentId(),
                "CLUSTER", row.getClusterId());
        try {
            return toResponse(row, envCode, cluster);
        } catch (BdpException error) {
            if (!"PLUGIN_SCHEMA_VALIDATION_FAILED".equals(error.getErrorCode()) || error.getHttpStatus() != 400) {
                throw error;
            }
            DatasourceType type = DatasourceType.valueOf(row.getDatasourceType());
            if ((type != DatasourceType.DORIS && type != DatasourceType.DORIS_SINK)
                    || !BuiltInComponentPlugins.TYPE_DORIS.equals(cluster.getClusterType())
                    || !clusterService.isSoleMissingRequiredField(cluster, "username")) {
                // Validation details may include arbitrary configuration keys.
                throw new BdpException(error.getErrorCode(), "Invalid cluster connection settings", 400);
            }
            clusterService.requirePluginCapability(cluster.getClusterType(), requiredCapabilityFor(type));
            return unavailableDorisEntry(row, envCode, cluster);
        }
    }

    private static DatasourceResponse unavailableDorisEntry(BdpDatasourceEntity row, String envCode,
                                                             BdpClusterEntity cluster) {
        // Build from identifiers only. Never reuse a partial response or merge unvalidated settings.
        DatasourceResponse entry = new DatasourceResponse();
        entry.setId(row.getId());
        entry.setEnvironmentId(row.getEnvironmentId());
        entry.setEnvironmentCode(envCode);
        entry.setDatasourceCode(row.getDatasourceCode());
        entry.setDatasourceName(row.getDatasourceName());
        entry.setDatasourceType(DatasourceType.valueOf(row.getDatasourceType()));
        entry.setClusterId(cluster.getId());
        entry.setClusterCode(cluster.getClusterCode());
        entry.setVersion(row.getVersion());
        entry.setStatus(BdpDatasourceEntity.STATUS_DISABLED.equals(row.getStatus())
                ? BdpDatasourceEntity.STATUS_DISABLED : BdpDatasourceEntity.STATUS_PENDING_VERIFICATION);
        entry.setPhysicalVerified(false);
        entry.setCatalogIssue(DatasourceResponse.CatalogIssue.DORIS_USERNAME_REQUIRED);
        return entry;
    }

    @Transactional
    public DatasourceConnectivityChecker.ConnectivityCheckResult testConnection(Long environmentId,
                                                                                DatasourceRequest request) {
        if (environmentId != null) {
            environmentContextResolver.resolveActiveById(environmentId);
        }
        if (request == null || request.getDatasourceType() == null) {
            throw new BdpException("DATASOURCE_VALIDATION_FAILED", "datasourceType is required", 400);
        }
        BdpClusterEntity cluster = null;
        if (environmentId != null) {
            cluster = resolveBoundCluster(environmentId, request.getDatasourceType(),
                    request.getClusterId(), request.getClusterCode(), null, request.getConnectionConfig());
        }
        Map<String, Object> dsConn = request.getConnectionConfig() == null
                ? new LinkedHashMap<>()
                : new LinkedHashMap<>(request.getConnectionConfig());
        Map<String, Object> legacySecrets = extractAndRemoveLegacySecrets(dsConn);
        Map<String, Object> dsSecrets = mergeIncomingSecrets(Map.of(), legacySecrets, request.getSecretConfig());

        ResolvedClusterConfig resolved = cluster == null ? null : clusterService.resolveDecryptedCluster(cluster.getId());
        if (request.getDatasourceType() == DatasourceType.DORIS) {
            validateAndCanonicalizeTable(DatasourceType.DORIS, request.getTableName(), dsConn,
                    resolved == null ? Map.of() : resolved.connectionConfig());
            if (request.getSecretConfig() != null && request.getSecretConfig().containsValue(SecretCipher.MASKED_VALUE)) {
                // An ad hoc request has no stored asset identity. Do not test the cluster's account instead.
                return new DatasourceConnectivityChecker.ConnectivityCheckResult(false, "", 0, "DORIS_MASKED_SECRET");
            }
            return checkDorisSource(request, resolved, dsConn, dsSecrets);
        }
        Map<String, Object> effectiveConn = buildEffectiveConnectionConfig(resolved, dsConn);
        Map<String, Object> effectiveSecrets = buildEffectiveSecretConfig(resolved, dsSecrets);
        String clusterCode = cluster != null ? cluster.getClusterCode() : null;
        int configVersion = cluster != null && cluster.getConfigVersion() != null ? cluster.getConfigVersion() : 1;

        return connectivityChecker.check(
                request.getDatasourceType(),
                clusterCode,
                configVersion,
                effectiveConn,
                effectiveSecrets
        );
    }

    @Transactional
    public void delete(Long environmentId, Long id) {
        Objects.requireNonNull(environmentId, "environmentId must not be null");
        clusterService.lockEnvironment(environmentId);
        maintenanceGateService.assertReadyForMutation();
        environmentContextResolver.resolveActiveById(environmentId);

        BdpDatasourceEntity entity = requireEntity(id);
        environmentContextResolver.requireSameEnvironment(environmentId, entity.getEnvironmentId(), "DATASOURCE", id);

        if (entity.getClusterId() != null) {
            lockCluster(entity.getClusterId());
        }
        List<DatasourceImpactedConsumer> featureConsumers = findFeatureConsumers(environmentId, id);
        List<DatasourceImpactedConsumer> jobConsumers = findJobConsumers(environmentId, id);
        if (!featureConsumers.isEmpty() || !jobConsumers.isEmpty()) {
            List<DatasourceImpactedConsumer> consumers = new ArrayList<>(jobConsumers.size() + featureConsumers.size());
            consumers.addAll(jobConsumers);
            consumers.addAll(featureConsumers);
            throw new BdpException(
                    "DATASOURCE_IN_USE",
                    "Cannot delete datasource '" + entity.getDatasourceCode() + "': referenced by "
                            + featureConsumers.size() + " feature(s) and " + jobConsumers.size() + " compute job(s)",
                    409,
                    Map.of("consumers", consumers)
            );
        }

        if (DatasourceType.DORIS.name().equals(entity.getDatasourceType())) {
            new OfflineDatasourceUsage(jdbcTemplate, objectMapper).requireUnused(environmentId, id);
        }
        storageCoordinateLockService.releaseLocksForDatasource(id);
        repository.delete(entity);
        repository.flush();
    }

    // -------------------------------------------------------------------------
    // Internal workload / Flink snapshot / backfill / query / verify resolvers
    // -------------------------------------------------------------------------

    /**
     * Resolves the decrypted {@link ResolvedStorageSpecDto} combining the bound {@code bdp_cluster}
     * configuration/secrets with datasource-specific table/topic/database overrides.
     * <p>
     * Internal backend use only — NEVER return directly from public management controllers.
     */
    public ResolvedStorageSpecDto resolveDecryptedDatasource(Long environmentId, Long datasourceId) {
        return resolveDatasourceFullSpec(environmentId, datasourceId).toStorageSpecDto();
    }

    /**
     * Strict runtime guard requiring that the datasource belongs to {@code environmentId},
     * is {@code ACTIVE} with {@code physicalVerified = true}, and is bound to an {@code ACTIVE}
     * verified {@code bdp_cluster} with a non-blank {@code physicalClusterId}.
     */
    public ResolvedStorageSpecDto requireActiveVerifiedDatasource(Long environmentId, Long datasourceId) {
        ResolvedDatasourceSpec spec = resolveDatasourceFullSpec(environmentId, datasourceId);
        if (!BdpDatasourceEntity.STATUS_ACTIVE.equalsIgnoreCase(spec.status()) || !spec.physicalVerified()) {
            throw new BdpException(
                    "DATASOURCE_VERIFICATION_REQUIRED",
                    "Datasource '" + spec.datasourceCode() + "' (id=" + datasourceId
                            + ") must be ACTIVE and physically verified before binding jobs, writes, or backfills (status="
                            + spec.status() + ", physicalVerified=" + spec.physicalVerified() + ")",
                    409
            );
        }
        if (spec.clusterId() == null) {
            throw new BdpException(
                    "DATASOURCE_VERIFICATION_REQUIRED",
                    "Datasource '" + spec.datasourceCode() + "' (id=" + datasourceId + ") is not bound to a verified cluster",
                    409
            );
        }
        clusterService.requireActiveVerifiedCluster(spec.environmentId(), spec.clusterId());
        return spec.toStorageSpecDto();
    }

    /**
     * Full internal decrypted datasource + cluster specification for downstream modules.
     */
    public ResolvedDatasourceSpec resolveDatasourceFullSpec(Long environmentId, Long datasourceId) {
        BdpDatasourceEntity entity = requireEntity(datasourceId);
        if (environmentId != null) {
            environmentContextResolver.requireSameEnvironment(
                    environmentId, entity.getEnvironmentId(), "DATASOURCE", datasourceId);
        }

        ResolvedClusterConfig resolvedCluster = null;
        if (entity.getClusterId() != null) {
            resolvedCluster = clusterService.resolveDecryptedCluster(entity.getClusterId());
            environmentContextResolver.requireSameEnvironment(
                    entity.getEnvironmentId(), resolvedCluster.environmentId(), "CLUSTER", resolvedCluster.id());
        }

        Map<String, Object> dsConn = readMap(entity.getConnectionConfig());
        Map<String, Object> legacySecrets = extractAndRemoveLegacySecrets(dsConn);
        Map<String, Object> dsSecrets = decryptSecrets(entity.getSecretConfig());
        for (Map.Entry<String, Object> e : legacySecrets.entrySet()) {
            dsSecrets.putIfAbsent(e.getKey(), e.getValue());
        }

        Map<String, Object> mergedConn = buildEffectiveConnectionConfig(resolvedCluster, dsConn);
        Map<String, Object> mergedSecrets = buildEffectiveSecretConfig(resolvedCluster, dsSecrets);

        DatasourceType dsType = DatasourceType.valueOf(entity.getDatasourceType());
        String effectiveTable = (entity.getTableName() != null && !entity.getTableName().isBlank())
                ? entity.getTableName().trim()
                : firstNonBlank(mergedConn, "tableName", "table", "topic");

        var schema = readMap(entity.getSchemaMetadata());
        if (dsType == DatasourceType.HBASE_LOOKUP || dsType == DatasourceType.HBASE_SINK) {
            mergedConn.put("columnFamily", com.bdp.common.domain.HBaseColumnFamily.resolve(mergedConn, schema));
        }
        effectiveTable = canonicalRuntimeTable(dsType, mergedConn, effectiveTable);
        String clusterCode = resolvedCluster != null ? resolvedCluster.clusterCode() : ("ds-" + entity.getId());
        String clusterType = resolvedCluster != null ? resolvedCluster.clusterType() : mapDatasourceTypeToClusterType(dsType);
        int configVersion = resolvedCluster != null ? resolvedCluster.configVersion() : (entity.getVersion() == null ? 1 : entity.getVersion());

        return new ResolvedDatasourceSpec(
                entity.getId(),
                entity.getEnvironmentId(),
                resolveEnvCode(entity.getEnvironmentId()),
                entity.getClusterId(),
                clusterCode,
                clusterType,
                resolvedCluster != null ? resolvedCluster.physicalClusterId() : null,
                configVersion,
                entity.getDatasourceCode(),
                entity.getDatasourceName(),
                dsType,
                entity.getEventFormat(),
                entity.getDiscriminatorField(),
                effectiveTable,
                entity.isPhysicalVerified(),
                entity.getVersion() == null ? 1 : entity.getVersion(),
                entity.getStatus(),
                mergedConn,
                mergedSecrets,
                schema,
                readStringList(entity.getCandidateDimensions()),
                readMap(entity.getStorageBindingJson())
        );
    }

    // -------------------------------------------------------------------------
    // Public DTO Mapping (Strictly Masked)
    // -------------------------------------------------------------------------

    public DatasourceResponse toResponse(BdpDatasourceEntity entity) {
        return toResponse(entity, resolveEnvCode(entity.getEnvironmentId()), null);
    }

    private DatasourceResponse toResponse(BdpDatasourceEntity entity,
                                          String knownEnvCode,
                                          BdpClusterEntity preloadedCluster) {
        BdpClusterEntity cluster = preloadedCluster;
        if (cluster == null && entity.getClusterId() != null) {
            cluster = clusterRepository.findById(entity.getClusterId()).orElse(null);
        }

        Map<String, Object> dsConn = readMap(entity.getConnectionConfig());
        Map<String, Object> legacySecrets = extractAndRemoveLegacySecrets(dsConn);
        Map<String, Object> plainSecrets;
        try {
            plainSecrets = decryptSecrets(entity.getSecretConfig());
        } catch (BdpException unavailable) {
            // Public metadata remains readable. Mutation and runtime resolution always fail closed.
            plainSecrets = new LinkedHashMap<>();
        }
        for (Map.Entry<String, Object> e : legacySecrets.entrySet()) {
            plainSecrets.putIfAbsent(e.getKey(), e.getValue());
        }

        Map<String, Object> publicConn;
        if (cluster != null) {
            Map<String, Object> clusterConn = clusterService.validatedConnection(cluster);
            extractAndRemoveLegacySecrets(clusterConn);
            publicConn = mergeClusterAndDatasourceConnection(clusterConn, dsConn);
        } else {
            publicConn = dsConn;
        }

        String effectiveTable = (entity.getTableName() != null && !entity.getTableName().isBlank())
                ? entity.getTableName().trim()
                : firstNonBlank(publicConn, "tableName", "table", "topic");

        DatasourceResponse resp = new DatasourceResponse();
        resp.setId(entity.getId());
        resp.setEnvironmentId(entity.getEnvironmentId());
        resp.setEnvironmentCode(knownEnvCode != null ? knownEnvCode : resolveEnvCode(entity.getEnvironmentId()));
        resp.setClusterId(entity.getClusterId());
        resp.setClusterCode(cluster != null ? cluster.getClusterCode() : null);
        resp.setDatasourceCode(entity.getDatasourceCode());
        resp.setDatasourceName(entity.getDatasourceName());
        resp.setDatasourceType(DatasourceType.valueOf(entity.getDatasourceType()));
        resp.setEventFormat(entity.getEventFormat());
        resp.setDiscriminatorField(entity.getDiscriminatorField());
        resp.setTableName(canonicalRuntimeTable(resp.getDatasourceType(), publicConn, effectiveTable));
        resp.setConnectionConfig(publicConn);
        resp.setSecretConfig(SecretCipher.maskSecretMap(plainSecrets));
        resp.setSecretKeys(SecretCipher.extractSecretKeys(plainSecrets));
        resp.setSchemaMetadata(readMap(entity.getSchemaMetadata()));
        resp.setCandidateDimensions(readStringList(entity.getCandidateDimensions()));
        resp.setStorageBinding(readMap(entity.getStorageBindingJson()));
        resp.setPhysicalVerified(entity.isPhysicalVerified());
        resp.setVersion(entity.getVersion() == null ? 1 : entity.getVersion());
        resp.setStatus(entity.getStatus());
        resp.setCreatedAt(entity.getCreatedAt());
        resp.setUpdatedAt(entity.getUpdatedAt());
        return resp;
    }

    // -------------------------------------------------------------------------
    // Internal Validation, Capability Guard & Coordinate Lock Helpers
    // -------------------------------------------------------------------------

    private record VerificationDecision(
            BdpClusterEntity cluster,
            String finalStatus,
            boolean physicalVerified,
            boolean acquireCoordinateLock
    ) {}

    private DatasourceConnectivityChecker.ConnectivityCheckResult checkDorisSource(
            DatasourceRequest request, ResolvedClusterConfig cluster, Map<String, Object> dsConn,
            Map<String, Object> dsSecrets) {
        if (cluster == null || !BdpClusterEntity.STATUS_ACTIVE.equals(cluster.status())
                || isBlank(cluster.physicalClusterId())) {
            return new DatasourceConnectivityChecker.ConnectivityCheckResult(false, "", 0, "DORIS_IDENTITY_UNKNOWN");
        }
        Map<String, Object> conn = buildEffectiveConnectionConfig(cluster, dsConn);
        Map<String, Object> secrets = buildEffectiveSecretConfig(cluster, dsSecrets);
        Set<String> columns = new LinkedHashSet<>();
        Object fields = request.getSchemaMetadata().get("fields");
        if (fields instanceof Map<?, ?> names) {
            names.keySet().forEach(key -> columns.add(String.valueOf(key)));
        } else if (fields != null) {
            return new DatasourceConnectivityChecker.ConnectivityCheckResult(false, "", 0, "DORIS_MAPPING_INVALID");
        }
        columns.addAll(request.getCandidateDimensions());

        // Compare without re-keying the registered cluster or saving a new probe snapshot.
        var remote = physicalProber.probe(cluster.clusterCode(), cluster.clusterType(), cluster.configVersion(),
                conn, secrets);
        if (!remote.reachable() || isBlank(remote.physicalClusterId())) {
            return new DatasourceConnectivityChecker.ConnectivityCheckResult(false, "", remote.latencyMs(),
                    remote.reachable() ? "DORIS_IDENTITY_UNKNOWN" : "DORIS_CONNECTION_FAILED");
        }
        if (!cluster.physicalClusterId().equals(remote.physicalClusterId().trim())) {
            return new DatasourceConnectivityChecker.ConnectivityCheckResult(false, "", remote.latencyMs(),
                    "DORIS_IDENTITY_MISMATCH");
        }
        var check = connectivityChecker.checkDorisRead(cluster.clusterCode(), cluster.configVersion(), conn, secrets, columns);
        return new DatasourceConnectivityChecker.ConnectivityCheckResult(check.reachable(), check.endpoint(),
                remote.latencyMs() + check.latencyMs(), check.diagnostic());
    }

    private VerificationDecision evaluateVerificationAndConnectivity(Long environmentId,
                                                                     DatasourceRequest request,
                                                                     BdpClusterEntity initialCluster,
                                                                     Map<String, Object> dsConn,
                                                                     Map<String, Object> dsPlainSecrets,
                                                                     String requestedStatus,
                                                                     boolean verifyConnectivity,
                                                                     boolean statusExplicitlyRequested) {
        DatasourceType type = request.getDatasourceType();
        BdpClusterEntity cluster = initialCluster;
        boolean explicitActiveDemand = statusExplicitlyRequested
                && BdpDatasourceEntity.STATUS_ACTIVE.equals(requestedStatus);

        if (cluster != null) {
            if (BdpClusterEntity.STATUS_FENCED_COLLISION.equals(cluster.getStatus())) {
                if (explicitActiveDemand) {
                    throw new BdpException(
                            "CLUSTER_FENCED_COLLISION",
                            "Bound cluster '" + cluster.getClusterCode() + "' is FENCED_COLLISION and cannot activate datasources",
                            409
                    );
                }
                return new VerificationDecision(cluster,
                        BdpDatasourceEntity.STATUS_DISABLED.equals(requestedStatus)
                                ? BdpDatasourceEntity.STATUS_DISABLED
                                : BdpDatasourceEntity.STATUS_PENDING_VERIFICATION,
                        false,
                        false);
            }

            if (BdpClusterEntity.STATUS_DISABLED.equals(cluster.getStatus())) {
                if (explicitActiveDemand) {
                    throw new BdpException(
                            "DATASOURCE_VERIFICATION_REQUIRED",
                            "Bound cluster '" + cluster.getClusterCode() + "' is DISABLED and cannot activate datasources",
                            409
                    );
                }
                return new VerificationDecision(cluster,
                        BdpDatasourceEntity.STATUS_DISABLED.equals(requestedStatus)
                                ? BdpDatasourceEntity.STATUS_DISABLED
                                : BdpDatasourceEntity.STATUS_PENDING_VERIFICATION,
                        false,
                        false);
            }

            boolean clusterAlreadyVerified = BdpClusterEntity.STATUS_ACTIVE.equals(cluster.getStatus())
                    && cluster.getPhysicalClusterId() != null
                    && !cluster.getPhysicalClusterId().isBlank();

            if (!clusterAlreadyVerified && verifyConnectivity) {
                ClusterProbeResponse probe = clusterService.verifyCluster(environmentId, cluster.getId(), true);
                cluster = clusterService.requireClusterEntity(cluster.getId());
                clusterAlreadyVerified = BdpClusterEntity.STATUS_ACTIVE.equals(cluster.getStatus())
                        && cluster.getPhysicalClusterId() != null
                        && !cluster.getPhysicalClusterId().isBlank();

                if (!probe.reachable()) {
                    if (explicitActiveDemand) {
                        throw new BdpException(
                                "DATASOURCE_VERIFICATION_REQUIRED",
                                "Cluster '" + cluster.getClusterCode() + "' failed physical verification: " + probe.message(),
                                409
                        );
                    }
                    throw new BdpException(
                            "DATASOURCE_UNREACHABLE",
                            "Connectivity check failed for " + type + " on cluster '" + cluster.getClusterCode()
                                    + "': " + probe.message(),
                            400
                    );
                }
            }
            if (type == DatasourceType.DORIS && clusterAlreadyVerified) {
                if (!verifyConnectivity) {
                    if (BdpDatasourceEntity.STATUS_ACTIVE.equals(requestedStatus)) {
                        throw new BdpException("DATASOURCE_VERIFICATION_REQUIRED",
                                "Verify the Doris table before activating this source", 409);
                    }
                    return new VerificationDecision(cluster, BdpDatasourceEntity.STATUS_DISABLED.equals(requestedStatus)
                            ? requestedStatus : BdpDatasourceEntity.STATUS_PENDING_VERIFICATION, false, false);
                }
                var check = checkDorisSource(request, clusterService.resolveDecryptedCluster(cluster.getId()),
                        dsConn, dsPlainSecrets);
                if (!check.reachable()) {
                    throw new BdpException(check.diagnostic(), "Doris source read verification failed",
                            "DORIS_IDENTITY_MISMATCH".equals(check.diagnostic()) ? 409 : 400, check);
                }
            } else if (clusterAlreadyVerified && verifyConnectivity && !dsPlainSecrets.isEmpty()) {
                // Datasource carries its own secret override: verify datasource-level credentials too
                ResolvedClusterConfig resolvedCluster = clusterService.resolveDecryptedCluster(cluster.getId());
                DatasourceConnectivityChecker.ConnectivityCheckResult check = connectivityChecker.check(
                        type,
                        cluster.getClusterCode(),
                        cluster.getConfigVersion(),
                        buildEffectiveConnectionConfig(resolvedCluster, dsConn),
                        buildEffectiveSecretConfig(resolvedCluster, dsPlainSecrets)
                );
                if (!check.reachable()) {
                    throw new BdpException(
                            "DATASOURCE_UNREACHABLE",
                            "Connectivity check failed for " + type + " (" + check.endpoint() + "): " + check.diagnostic(),
                            400,
                            check
                    );
                }
            }

            if (clusterAlreadyVerified) {
                String status = BdpDatasourceEntity.STATUS_DISABLED.equals(requestedStatus)
                        ? BdpDatasourceEntity.STATUS_DISABLED
                        : (BdpDatasourceEntity.STATUS_PENDING_VERIFICATION.equals(requestedStatus) && statusExplicitlyRequested
                            ? BdpDatasourceEntity.STATUS_PENDING_VERIFICATION
                            : BdpDatasourceEntity.STATUS_ACTIVE);
                return new VerificationDecision(cluster, status, true, true);
            }

            // Cluster is still PENDING_VERIFICATION or lacks physicalClusterId
            if (explicitActiveDemand) {
                throw new BdpException(
                        "DATASOURCE_VERIFICATION_REQUIRED",
                        "Datasource cannot transition to ACTIVE while bound cluster '" + cluster.getClusterCode()
                                + "' lacks a verified physicalClusterId (cluster status=" + cluster.getStatus() + ")",
                        409
                );
            }
            String pendingOrDisabled = BdpDatasourceEntity.STATUS_DISABLED.equals(requestedStatus)
                    ? BdpDatasourceEntity.STATUS_DISABLED
                    : BdpDatasourceEntity.STATUS_PENDING_VERIFICATION;
            return new VerificationDecision(cluster, pendingOrDisabled, false, false);
        }

        // Unbound standalone call (no bdp_cluster row exists in this environment for this type)
        if (type == DatasourceType.DORIS && verifyConnectivity) {
            throw new BdpException("DORIS_IDENTITY_UNKNOWN", "Select a verified Doris cluster", 400);
        }
        if (verifyConnectivity) {
            DatasourceConnectivityChecker.ConnectivityCheckResult result = connectivityChecker.check(
                    type, null, 1, dsConn, dsPlainSecrets);
            if (!result.reachable()) {
                throw new BdpException(
                        "DATASOURCE_UNREACHABLE",
                        "Connectivity check failed for " + type + " (" + result.endpoint() + "): " + result.diagnostic(),
                        400,
                        result
                );
            }
        }

        if (explicitActiveDemand) {
            throw new BdpException(
                    "DATASOURCE_VERIFICATION_REQUIRED",
                    "Datasource cannot be explicitly set to ACTIVE without a bound cluster with verified physicalClusterId",
                    409
            );
        }

        String standaloneStatus = BdpDatasourceEntity.STATUS_DISABLED.equals(requestedStatus)
                ? BdpDatasourceEntity.STATUS_DISABLED
                : BdpDatasourceEntity.STATUS_PENDING_VERIFICATION;
        return new VerificationDecision(null, standaloneStatus, false, false);
    }

    private void acquireDatasourceCoordinateLocks(Long environmentId,
                                                  BdpClusterEntity cluster,
                                                  BdpDatasourceEntity savedDatasource,
                                                  Map<String, Object> dsConn) {
        List<String> keys = storageCoordinateLockService.buildCoordinateKeysForDatasource(
                cluster.getClusterType(),
                cluster.getPhysicalClusterId(),
                savedDatasource.getDatasourceType(),
                dsConn,
                savedDatasource.getTableName()
        );
        if (keys.isEmpty()) {
            throw new BdpException("INVALID_STORAGE_COORDINATE", "Verified datasource requires a coordinate", 409);
        }
        for (String key : keys) {
            storageCoordinateLockService.acquireOrVerifyLock(
                    key,
                    environmentId,
                    cluster.getId(),
                    savedDatasource.getId()
            );
        }
    }

    private BdpClusterEntity lockCluster(Long id) {
        BdpClusterEntity cluster = clusterRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new BdpException("CLUSTER_NOT_FOUND", "Cluster not found", 404));
        // Refresh an entity already loaded during code/default resolution after waiting for a probe.
        entityManager.refresh(cluster, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        return cluster;
    }

    private BdpClusterEntity resolveBoundCluster(Long environmentId,
                                                 DatasourceType datasourceType,
                                                 Long requestedClusterId,
                                                 String requestedClusterCode,
                                                 Long existingClusterId,
                                                 Map<String, Object> dsConn) {
        String requiredCap = requiredCapabilityFor(datasourceType);
        BdpClusterEntity cluster = null;

        if (requestedClusterId != null) {
            cluster = clusterService.requireClusterEntity(requestedClusterId);
            if (requestedClusterCode != null && !requestedClusterCode.isBlank()
                    && !cluster.getClusterCode().equals(requestedClusterCode.trim())) {
                throw new BdpException(
                        "INVALID_CLUSTER_REFERENCE",
                        "clusterId=" + requestedClusterId + " ('" + cluster.getClusterCode()
                                + "') conflicts with clusterCode='" + requestedClusterCode + "'",
                        400
                );
            }
        } else if (requestedClusterCode != null && !requestedClusterCode.isBlank()) {
            cluster = clusterRepository.findByClusterCode(requestedClusterCode.trim())
                    .orElseThrow(() -> new BdpException(
                            "CLUSTER_NOT_FOUND",
                            "Cluster not found: " + requestedClusterCode.trim(),
                            404
                    ));
        } else if (existingClusterId != null) {
            cluster = clusterService.requireClusterEntity(existingClusterId);
        } else {
            // Legacy fallback: find default cluster in environmentId for this type
            String defaultType = mapDatasourceTypeToClusterType(datasourceType);
            cluster = clusterRepository
                    .findFirstByEnvironmentIdAndClusterTypeAndDefaultClusterTrueOrderByIdAsc(environmentId, defaultType)
                    .orElseGet(() -> {
                        List<BdpClusterEntity> sameType =
                                clusterRepository.findByEnvironmentIdAndClusterTypeOrderByIdAsc(environmentId, defaultType);
                        return sameType.isEmpty() ? null : sameType.get(0);
                    });
        }

        if (cluster != null) {
            environmentContextResolver.requireSameEnvironment(
                    environmentId, cluster.getEnvironmentId(), "CLUSTER", cluster.getId());
            if (existingClusterId != null && existingClusterId < cluster.getId()) {
                lockCluster(existingClusterId);
            }
            cluster = lockCluster(cluster.getId());
            if (existingClusterId != null && existingClusterId > cluster.getId()) {
                lockCluster(existingClusterId);
            }
            clusterService.requirePluginCapability(cluster.getId(), requiredCap);
        }
        return cluster;
    }

    private static String canonicalRuntimeTable(DatasourceType type, Map<String, Object> conn, String name) {
        if (type != DatasourceType.HBASE_LOOKUP && type != DatasourceType.HBASE_SINK) {
            return name;
        }
        String canonical = HBaseTableName.parse(firstNonBlank(conn, "namespace"), name).canonical();
        conn.remove("table");
        conn.put("tableName", canonical);
        return canonical;
    }

    private String validateAndCanonicalizeTable(DatasourceType type,
                                                String explicitTableName,
                                                Map<String, Object> dsConn,
                                                Map<String, Object> clusterConn) {
        String explicit = normalizeBlank(explicitTableName);

        return switch (type) {
            case KAFKA -> {
                Object rawTopics = dsConn.get("topics");
                if (rawTopics instanceof Collection<?> col && col.size() > 1) {
                    throw new BdpException("INVALID_TABLE_NAME",
                            "KAFKA datasource requires a single topic (multi-topic collections are not permitted)", 400);
                }
                String connTopic = firstNonBlank(dsConn, "topic");
                if (connTopic == null && rawTopics instanceof Collection<?> col && col.size() == 1) {
                    Object single = col.iterator().next();
                    connTopic = single == null ? null : normalizeBlank(String.valueOf(single));
                } else if (connTopic == null && rawTopics instanceof String s) {
                    connTopic = normalizeBlank(s);
                }
                if (explicit != null && connTopic != null && !explicit.equals(connTopic)) {
                    throw new BdpException("INVALID_TABLE_NAME",
                            "tableName '" + explicit + "' conflicts with connectionConfig.topic '" + connTopic + "'", 400);
                }
                String topic = explicit != null ? explicit : connTopic;
                if (topic == null) {
                    throw new BdpException("DATASOURCE_VALIDATION_FAILED",
                            "connectionConfig.topic (or tableName) is required for KAFKA datasource", 400);
                }
                rejectMultiOrWildcardIdentifier(topic, "topic");
                if (!KAFKA_TOPIC_PATTERN.matcher(topic).matches() || ".".equals(topic) || "..".equals(topic)) {
                    throw new BdpException("INVALID_TABLE_NAME",
                            "Invalid single Kafka topic identifier: '" + topic + "'", 400);
                }
                dsConn.remove("topics");
                dsConn.put("topic", topic);
                yield topic;
            }
            case HBASE_SINK, HBASE_LOOKUP -> {
                String connTableName = firstNonBlank(dsConn, "tableName");
                String connTable = firstNonBlank(dsConn, "table");
                String resolvedFromConn = mergeMatchingTableHints(connTableName, connTable, "connectionConfig.tableName", "connectionConfig.table");
                String rawTable = mergeMatchingTableHints(explicit, resolvedFromConn, "tableName", "connectionConfig.tableName");
                if (rawTable == null) {
                    throw new BdpException("INVALID_TABLE_NAME",
                            "Single non-blank tableName is required for " + type + " datasource", 400);
                }
                rejectMultiOrWildcardIdentifier(rawTable, "tableName");

                String canonical = HBaseTableName.parse(firstNonBlank(dsConn, "namespace"), rawTable).canonical();
                dsConn.remove("table");
                dsConn.put("tableName", canonical);
                yield canonical;
            }
            case DORIS_SINK, DORIS -> {
                String connTableName = firstNonBlank(dsConn, "tableName");
                String connTable = firstNonBlank(dsConn, "table");
                String resolvedFromConn = mergeMatchingTableHints(connTableName, connTable, "connectionConfig.tableName", "connectionConfig.table");
                String rawTable = mergeMatchingTableHints(explicit, resolvedFromConn, "tableName", "connectionConfig.table");
                if (rawTable == null) {
                    throw new BdpException("INVALID_TABLE_NAME",
                            "Single non-blank tableName is required for " + type + " datasource", 400);
                }
                rejectMultiOrWildcardIdentifier(rawTable, "tableName");

                String connDb = firstNonBlank(dsConn, "database");
                if (connDb == null) {
                    connDb = firstNonBlank(clusterConn, "database");
                    if (connDb != null) {
                        dsConn.put("database", connDb);
                    }
                }
                String canonical = rawTable;
                int dot = rawTable.indexOf('.');
                if (dot >= 0) {
                    if (dot == 0 || dot == rawTable.length() - 1 || rawTable.indexOf('.', dot + 1) >= 0) {
                        throw new BdpException("INVALID_TABLE_NAME",
                                "Invalid Doris table identifier: '" + rawTable + "'", 400);
                    }
                    String prefixDb = rawTable.substring(0, dot).trim();
                    String tbl = rawTable.substring(dot + 1).trim();
                    if (!DORIS_IDENTIFIER_PATTERN.matcher(prefixDb).matches()
                            || !DORIS_IDENTIFIER_PATTERN.matcher(tbl).matches()) {
                        throw new BdpException("INVALID_TABLE_NAME",
                                "Invalid Doris db.table identifier: '" + rawTable + "'", 400);
                    }
                    if (connDb != null && !connDb.equals(prefixDb)) {
                        throw new BdpException("INVALID_TABLE_NAME",
                                "Doris tableName database '" + prefixDb
                                        + "' conflicts with connectionConfig.database '" + connDb + "'", 400);
                    }
                    dsConn.put("database", prefixDb);
                    canonical = tbl;
                } else if (!DORIS_IDENTIFIER_PATTERN.matcher(rawTable).matches()) {
                    throw new BdpException("INVALID_TABLE_NAME",
                            "Invalid single Doris tableName: '" + rawTable + "'", 400);
                }

                dsConn.put("tableName", canonical);
                dsConn.put("table", canonical);
                yield canonical;
            }
        };
    }

    private static void rejectMultiOrWildcardIdentifier(String raw, String fieldLabel) {
        if (raw.indexOf(',') >= 0
                || raw.indexOf(';') >= 0
                || raw.indexOf('*') >= 0
                || raw.indexOf('?') >= 0
                || raw.indexOf(' ') >= 0
                || raw.indexOf('\t') >= 0
                || raw.indexOf('\n') >= 0
                || raw.indexOf('\r') >= 0) {
            throw new BdpException(
                    "INVALID_TABLE_NAME",
                    "Field '" + fieldLabel + "' must specify a single concrete identifier (wildcards, commas, and lists are forbidden): '"
                            + raw + "'",
                    400
            );
        }
    }

    private static String mergeMatchingTableHints(String primary,
                                                  String secondary,
                                                  String primaryLabel,
                                                  String secondaryLabel) {
        if (primary != null && secondary != null && !primary.equals(secondary)) {
            throw new BdpException(
                    "INVALID_TABLE_NAME",
                    primaryLabel + " '" + primary + "' conflicts with " + secondaryLabel + " '" + secondary + "'",
                    400
            );
        }
        return primary != null ? primary : secondary;
    }

    private void validateRequestFields(DatasourceRequest req,
                                       Map<String, Object> dsConn,
                                       Map<String, Object> clusterConn,
                                       boolean hasBoundCluster,
                                       boolean requireCode) {
        List<String> errors = new ArrayList<>();
        if (requireCode && (req.getDatasourceCode() == null || req.getDatasourceCode().isBlank())) {
            errors.add("datasourceCode is required");
        }
        if (req.getDatasourceName() == null || req.getDatasourceName().isBlank()) {
            errors.add("datasourceName is required");
        }
        if (req.getDatasourceType() == null) {
            errors.add("datasourceType is required");
        }

        Map<String, Object> effectiveConn = mergeClusterAndDatasourceConnection(clusterConn, dsConn);
        if (!hasBoundCluster && effectiveConn.isEmpty()) {
            errors.add("connectionConfig (or clusterId) is required");
        }

        if (req.getDatasourceType() != null) {
            switch (req.getDatasourceType()) {
                case KAFKA -> {
                    if (isBlank(effectiveConn.get("bootstrapServers")) && isBlank(effectiveConn.get("bootstrap.servers"))) {
                        errors.add("connectionConfig.bootstrapServers (or bound KAFKA cluster) is required");
                    }
                    if (req.getEventFormat() == null || req.getEventFormat().isBlank()) {
                        errors.add("eventFormat is required for KAFKA datasource (canal-json or flat-json)");
                    } else {
                        try {
                            EventFormat fmt = EventFormat.fromCode(req.getEventFormat());
                            if (fmt == EventFormat.FLAT_JSON
                                    && (req.getDiscriminatorField() == null || req.getDiscriminatorField().isBlank())) {
                                errors.add("discriminatorField (e.g. table_name) is required for flat-json Kafka source");
                            }
                        } catch (IllegalArgumentException ex) {
                            errors.add(ex.getMessage());
                        }
                    }
                    if (req.getCandidateDimensions() == null || req.getCandidateDimensions().isEmpty()) {
                        errors.add("candidateDimensions must contain at least one combinable dimension attribute");
                    }
                }
                case DORIS, DORIS_SINK -> {
                    if (isBlank(effectiveConn.get("host")) && isBlank(effectiveConn.get("feHost"))) {
                        errors.add("connectionConfig.feHost/host (or bound DORIS cluster) is required");
                    }
                    if (isBlank(effectiveConn.get("database"))) {
                        errors.add("connectionConfig.database is required for " + req.getDatasourceType() + " datasource");
                    }
                }
                case HBASE_LOOKUP -> {
                    if (isBlank(effectiveConn.get("zkQuorum")) && isBlank(effectiveConn.get("host"))) {
                        errors.add("connectionConfig.zkQuorum (or bound HBASE cluster) is required");
                    }
                    Map<String, Object> schema = req.getSchemaMetadata();
                    boolean hasRowKey = (schema != null && !isBlank(schema.get("rowKeyRule")))
                            || !isBlank(effectiveConn.get("rowKeyRule"));
                    com.bdp.common.domain.HBaseColumnFamily.resolve(effectiveConn, schema);
                    if (!hasRowKey) {
                        errors.add("rowKeyRule is required in schemaMetadata or connectionConfig for HBASE_LOOKUP");
                    }
                }
                case HBASE_SINK -> {
                    com.bdp.common.domain.HBaseColumnFamily.resolve(effectiveConn, req.getSchemaMetadata());
                    if (isBlank(effectiveConn.get("zkQuorum")) && isBlank(effectiveConn.get("host"))) {
                        errors.add("connectionConfig.zkQuorum (or bound HBASE cluster) is required");
                    }
                }
            }
        }

        if (!errors.isEmpty()) {
            throw new BdpException("DATASOURCE_VALIDATION_FAILED", String.join("; ", errors), 400, errors);
        }
    }

    private void applyMutableFields(BdpDatasourceEntity entity,
                                    DatasourceRequest req,
                                    Map<String, Object> sanitizedConn,
                                    Map<String, Object> mergedPlainSecrets,
                                    String canonicalTable) {
        entity.setDatasourceName(req.getDatasourceName().trim());
        entity.setDatasourceType(req.getDatasourceType().name());
        if (req.getEventFormat() != null && !req.getEventFormat().isBlank()) {
            entity.setEventFormat(EventFormat.fromCode(req.getEventFormat()).getCode());
        } else {
            entity.setEventFormat(null);
        }
        entity.setDiscriminatorField(req.getDiscriminatorField());
        entity.setTableName(canonicalTable);
        entity.setConnectionConfig(writeJson(sanitizedConn));
        entity.setSecretConfig(secretCipher.encryptJsonMap(mergedPlainSecrets));
        entity.setSchemaMetadata(writeJson(req.getSchemaMetadata()));
        entity.setCandidateDimensions(writeJson(req.getCandidateDimensions()));
        entity.setStorageBindingJson(writeJson(req.getStorageBinding()));
    }

    private DatasourceRequest mergeRequestWithExisting(BdpDatasourceEntity existing,
                                                       DatasourceRequest incoming,
                                                       DatasourceType effectiveType) {
        DatasourceRequest merged = new DatasourceRequest();
        merged.setEnvironmentId(existing.getEnvironmentId());
        merged.setClusterId(incoming.getClusterId() != null ? incoming.getClusterId() : existing.getClusterId());
        merged.setClusterCode(incoming.getClusterCode());
        merged.setDatasourceCode(existing.getDatasourceCode());
        merged.setDatasourceName((incoming.getDatasourceName() != null && !incoming.getDatasourceName().isBlank())
                ? incoming.getDatasourceName()
                : existing.getDatasourceName());
        merged.setDatasourceType(effectiveType);
        merged.setEventFormat((incoming.getEventFormat() != null && !incoming.getEventFormat().isBlank())
                ? incoming.getEventFormat()
                : existing.getEventFormat());
        merged.setDiscriminatorField(incoming.getDiscriminatorField() != null
                ? incoming.getDiscriminatorField()
                : existing.getDiscriminatorField());
        merged.setSchemaMetadata((incoming.getSchemaMetadata() != null && !incoming.getSchemaMetadata().isEmpty())
                ? incoming.getSchemaMetadata()
                : readMap(existing.getSchemaMetadata()));
        merged.setCandidateDimensions((incoming.getCandidateDimensions() != null && !incoming.getCandidateDimensions().isEmpty())
                ? incoming.getCandidateDimensions()
                : readStringList(existing.getCandidateDimensions()));
        merged.setStorageBinding((incoming.getStorageBinding() != null && !incoming.getStorageBinding().isEmpty())
                ? incoming.getStorageBinding()
                : readMap(existing.getStorageBindingJson()));
        merged.setStatus(incoming.getStatus());
        merged.setVerifyConnectivity(incoming.isVerifyConnectivity());
        return merged;
    }

    private static boolean hasExplicitTableInMap(DatasourceType type, Map<String, Object> conn) {
        if (conn == null || conn.isEmpty()) {
            return false;
        }
        return switch (type) {
            case KAFKA -> !isBlankStatic(conn.get("topic")) || !isBlankStatic(conn.get("topics"));
            case HBASE_LOOKUP, HBASE_SINK, DORIS, DORIS_SINK ->
                    !isBlankStatic(conn.get("tableName")) || !isBlankStatic(conn.get("table"));
        };
    }

    private static Map<String, Object> extractAndRemoveLegacySecrets(Map<String, Object> conn) {
        Map<String, Object> extracted = new LinkedHashMap<>();
        if (conn == null || conn.isEmpty()) {
            return extracted;
        }
        for (String key : LEGACY_SECRET_KEYS) {
            if (conn.containsKey(key)) {
                Object val = conn.remove(key);
                if (val != null) {
                    extracted.put(key, val);
                }
            }
        }
        return extracted;
    }

    private static Map<String, Object> mergeIncomingSecrets(Map<String, Object> existingPlain,
                                                            Map<String, Object> legacyFromConn,
                                                            Map<String, Object> explicitSecretPatch) {
        Map<String, Object> afterLegacy = SecretCipher.mergeSecretPatch(
                existingPlain,
                (legacyFromConn == null || legacyFromConn.isEmpty()) ? null : legacyFromConn
        );
        return SecretCipher.mergeSecretPatch(afterLegacy, explicitSecretPatch);
    }

    private static Map<String, Object> buildEffectiveConnectionConfig(ResolvedClusterConfig cluster,
                                                                      Map<String, Object> dsConn) {
        if (cluster == null) {
            return new LinkedHashMap<>(dsConn);
        }
        return mergeClusterAndDatasourceConnection(cluster.connectionConfig(), dsConn);
    }

    private static Map<String, Object> mergeClusterAndDatasourceConnection(Map<String, Object> clusterConn,
                                                                           Map<String, Object> dsConn) {
        Map<String, Object> merged = new LinkedHashMap<>();
        if (clusterConn != null) {
            merged.putAll(clusterConn);
        }
        if (dsConn != null) {
            for (Map.Entry<String, Object> entry : dsConn.entrySet()) {
                String k = entry.getKey();
                Object v = entry.getValue();
                if (clusterConn != null && !clusterConn.isEmpty()
                        && (CLUSTER_TRANSPORT_KEYS.contains(k) || "host".equals(k))) {
                    // Cluster transport endpoints remain authoritative when bound to a cluster
                    if (!merged.containsKey(k) && !"host".equals(k) && v != null) {
                        merged.put(k, v);
                    }
                } else if (v != null) {
                    merged.put(k, v);
                }
            }
        }
        if (merged.containsKey("feHost") && !isBlankStatic(merged.get("feHost"))) {
            merged.put("host", merged.get("feHost"));
        }
        return merged;
    }

    private static Map<String, Object> buildEffectiveSecretConfig(ResolvedClusterConfig cluster,
                                                                  Map<String, Object> dsSecrets) {
        Map<String, Object> merged = new LinkedHashMap<>();
        if (cluster != null && cluster.secretConfig() != null) {
            merged.putAll(cluster.secretConfig());
        }
        if (dsSecrets != null && !dsSecrets.isEmpty()) {
            merged.putAll(dsSecrets);
        }
        return merged;
    }

    private Map<String, Object> decryptSecrets(String ciphertext) {
        if (ciphertext == null || ciphertext.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return secretCipher.decryptJsonMap(ciphertext);
        } catch (Exception ex) {
            throw new BdpException("DATASOURCE_SECRET_DECRYPT_FAILED", "Cannot decrypt stored datasource credentials", 409);
        }
    }

    private List<DatasourceImpactedConsumer> findFeatureConsumers(Long environmentId, Long datasourceId) {
        return jdbcTemplate.query("""
                SELECT id, feature_code, feature_name, status, lifecycle_stage,
                       datasource_id, sink_datasource_id, lookup_datasource_ids
                FROM bdp_feature_meta
                WHERE environment_id = ?
                ORDER BY id
                """, rs -> {
            List<DatasourceImpactedConsumer> matches = new ArrayList<>();
            while (rs.next()) {
                Long srcId = rs.getObject("datasource_id", Long.class);
                Long sinkId = rs.getObject("sink_datasource_id", Long.class);
                String lookups = rs.getString("lookup_datasource_ids");
                if (Objects.equals(datasourceId, srcId)
                        || Objects.equals(datasourceId, sinkId)
                        || jsonArrayContainsLong(lookups, datasourceId)) {
                    String stage = rs.getString("lifecycle_stage");
                    String state = (stage != null && !stage.isBlank())
                            ? stage
                            : featureStatusName(rs.getInt("status"));
                    matches.add(new DatasourceImpactedConsumer(
                            "FEATURE",
                            rs.getLong("id"),
                            rs.getString("feature_code"),
                            rs.getString("feature_name"),
                            state
                    ));
                }
            }
            return matches;
        }, environmentId);
    }

    private static String featureStatusName(int status) {
        return switch (status) {
            case 1 -> "ONLINE";
            case 2 -> "FAILED";
            case 3 -> "DISABLED";
            default -> "PENDING_LOAD";
        };
    }

    private List<DatasourceImpactedConsumer> findJobConsumers(Long environmentId, Long datasourceId) {
        return jdbcTemplate.query("""
                SELECT id, job_code, job_name, status, datasource_ids_json, sink_ids_json
                FROM bdp_compute_job
                WHERE environment_id = ?
                ORDER BY id
                """, rs -> {
            List<DatasourceImpactedConsumer> matches = new ArrayList<>();
            while (rs.next()) {
                if (jsonArrayContainsLong(rs.getString("datasource_ids_json"), datasourceId)
                        || jsonArrayContainsLong(rs.getString("sink_ids_json"), datasourceId)) {
                    matches.add(new DatasourceImpactedConsumer(
                            "STREAMING_JOB",
                            rs.getLong("id"),
                            rs.getString("job_code"),
                            rs.getString("job_name"),
                            rs.getString("status")
                    ));
                }
            }
            return matches;
        }, environmentId);
    }

    private record JobBinding(long id, String code, String name, String status, Long attempt) {}

    /** Current reads, in job -> attempt lock order. A new launch rechecks its sources before submission. */
    private void checkJobStatusChange(long environmentId, long datasourceId, Integer version, String nextStatus) {
        List<JobBinding> jobs = jdbcTemplate.query("""
                SELECT id, job_code, job_name, status, active_attempt_id, datasource_ids_json, sink_ids_json
                FROM bdp_compute_job WHERE environment_id=? ORDER BY id FOR UPDATE
                """, rs -> {
            List<JobBinding> matches = new ArrayList<>();
            while (rs.next()) {
                if (jsonArrayContainsLong(rs.getString("datasource_ids_json"), datasourceId)
                        || jsonArrayContainsLong(rs.getString("sink_ids_json"), datasourceId)) {
                    matches.add(new JobBinding(
                            rs.getLong("id"),
                            rs.getString("job_code"),
                            rs.getString("job_name"),
                            rs.getString("status"),
                            rs.getObject("active_attempt_id", Long.class)));
                }
            }
            return matches;
        }, environmentId);
        if (jobs.isEmpty()) return; // Preserve legacy edits on unreferenced assets.
        if (version == null) {
            throw new BdpException("DATASOURCE_VERSION_REQUIRED",
                    "Review the referenced datasource before changing its status", 409);
        }
        if (BdpDatasourceEntity.STATUS_ACTIVE.equals(nextStatus)) return;
        List<DatasourceImpactedConsumer> blocking = new ArrayList<>();
        for (JobBinding job : jobs) {
            // An old job can have no attempt. A missing current attempt or an unknown state
            // is not evidence that processing stopped.
            boolean terminalJob = Set.of("CANCELED", "FAILED", "FINISHED", "CREATED").contains(job.status());
            String unresolvedState = unresolvedAttemptState(environmentId, job);
            if (!terminalJob || unresolvedState != null) {
                blocking.add(new DatasourceImpactedConsumer(
                        "STREAMING_JOB",
                        job.id(),
                        job.code(),
                        job.name(),
                        !terminalJob ? job.status() : unresolvedState
                ));
            }
        }
        if (!blocking.isEmpty()) {
            throw new BdpException("DATASOURCE_JOB_IN_USE",
                    "Reconcile the active or uncertain compute job before deactivating this asset",
                    409,
                    Map.of("consumers", blocking));
        }
    }

    private String unresolvedAttemptState(long environmentId, JobBinding job) {
        var attempts = jdbcTemplate.queryForList("""
                SELECT id, status FROM bdp_job_submission_attempt
                WHERE environment_id=? AND job_id=?
                  AND (id=? OR status NOT IN ('CANCELED','FAILED','FINISHED','LEGACY_MIGRATED'))
                FOR UPDATE
                """, environmentId, job.id(), job.attempt());
        if (job.attempt() == null) {
            return attempts.isEmpty() ? null : String.valueOf(attempts.get(0).get("status"));
        }
        if (attempts.size() == 1
                && ((Number) attempts.get(0).get("id")).longValue() == job.attempt()
                && Set.of("CANCELED", "FAILED", "FINISHED", "LEGACY_MIGRATED").contains(attempts.get(0).get("status"))) {
            return null;
        }
        for (var row : attempts) {
            String st = String.valueOf(row.get("status"));
            if (!Set.of("CANCELED", "FAILED", "FINISHED", "LEGACY_MIGRATED").contains(st)) {
                return st;
            }
        }
        return "UNKNOWN";
    }

    private long countJobReferences(Long environmentId, Long datasourceId) {
        List<Boolean> references = jdbcTemplate.query(
                "SELECT datasource_ids_json, sink_ids_json FROM bdp_compute_job WHERE environment_id = ?",
                (rs, index) -> jsonArrayContainsLong(rs.getString(1), datasourceId)
                        || jsonArrayContainsLong(rs.getString(2), datasourceId), environmentId);
        return references.stream().filter(Boolean.TRUE::equals).count();
    }

    private boolean jsonArrayContainsLong(String json, Long targetId) {
        if (json == null || json.isBlank() || targetId == null) {
            return false;
        }
        try {
            List<?> list = objectMapper.readValue(json, List.class);
            for (Object item : list) {
                if (item instanceof Number n && n.longValue() == targetId) {
                    return true;
                }
                if (item != null && String.valueOf(item).trim().equals(String.valueOf(targetId))) {
                    return true;
                }
            }
        } catch (Exception ignored) {
            throw new BdpException("INVALID_DATASOURCE_REFERENCE", "Invalid stored datasource reference", 409);
        }
        return false;
    }

    private Long resolveImplicitEnvironmentId(DatasourceRequest req) {
        if (req != null && req.getEnvironmentId() != null) {
            EnvironmentContext ctx = environmentContextResolver.resolveActiveById(req.getEnvironmentId());
            if (req.getEnvironmentCode() != null && !req.getEnvironmentCode().isBlank()
                    && !ctx.envCode().equals(req.getEnvironmentCode().trim())) {
                throw new BdpException(
                        "ENV_CONTEXT_MISMATCH",
                        "environmentId=" + req.getEnvironmentId() + " ('" + ctx.envCode()
                                + "') conflicts with environmentCode='" + req.getEnvironmentCode() + "'",
                        400
                );
            }
            return ctx.environmentId();
        }
        if (req != null && req.getEnvironmentCode() != null && !req.getEnvironmentCode().isBlank()) {
            return environmentContextResolver.resolveActiveByCode(req.getEnvironmentCode()).environmentId();
        }
        return resolveImplicitReadEnvironmentId();
    }

    private Long resolveImplicitReadEnvironmentId() {
        EnvironmentContext bound = EnvironmentContextHolder.get();
        if (bound != null && bound.environmentId() != null) {
            return bound.environmentId();
        }
        return environmentContextResolver.resolveUniqueDefaultEnvironment().environmentId();
    }

    private static void verifyRequestEnvironmentMatches(EnvironmentContext envCtx, DatasourceRequest req) {
        if (req == null) {
            return;
        }
        if (req.getEnvironmentId() != null && !Objects.equals(envCtx.environmentId(), req.getEnvironmentId())) {
            throw new BdpException(
                    "ENV_CONTEXT_MISMATCH",
                    "Resolved environment '" + envCtx.envCode() + "' (id=" + envCtx.environmentId()
                            + ") conflicts with request body environmentId=" + req.getEnvironmentId(),
                    400
            );
        }
        if (req.getEnvironmentCode() != null && !req.getEnvironmentCode().isBlank()
                && !envCtx.envCode().equals(req.getEnvironmentCode().trim())) {
            throw new BdpException(
                    "ENV_CONTEXT_MISMATCH",
                    "Resolved environment '" + envCtx.envCode()
                            + "' conflicts with request body environmentCode='" + req.getEnvironmentCode() + "'",
                    400
            );
        }
    }

    private BdpDatasourceEntity requireEntity(Long id) {
        if (id == null) {
            throw new BdpException("DATASOURCE_VALIDATION_FAILED", "Datasource id must not be null", 400);
        }
        return repository.findById(id)
                .orElseThrow(() -> new BdpException("DATASOURCE_NOT_FOUND", "Datasource not found: " + id, 404));
    }

    private String resolveEnvCode(Long environmentId) {
        if (environmentId == null) {
            return null;
        }
        return environmentRepository.findById(environmentId)
                .map(BdpEnvironmentEntity::getEnvCode)
                .orElse(null);
    }

    private static String requiredCapabilityFor(DatasourceType type) {
        return switch (type) {
            case KAFKA -> PluginCapabilities.KAFKA_SOURCE;
            case HBASE_LOOKUP -> PluginCapabilities.HBASE_LOOKUP;
            case HBASE_SINK -> PluginCapabilities.HBASE_SINK;
            case DORIS -> PluginCapabilities.DORIS_OFFLINE;
            case DORIS_SINK -> PluginCapabilities.DORIS_SINK;
        };
    }

    private static String mapDatasourceTypeToClusterType(DatasourceType type) {
        return switch (type) {
            case KAFKA -> BuiltInComponentPlugins.TYPE_KAFKA;
            case HBASE_LOOKUP, HBASE_SINK -> BuiltInComponentPlugins.TYPE_HBASE;
            case DORIS, DORIS_SINK -> BuiltInComponentPlugins.TYPE_DORIS;
        };
    }

    private static String normalizeRequestedStatus(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        if (!BdpDatasourceEntity.STATUS_ACTIVE.equals(upper)
                && !BdpDatasourceEntity.STATUS_PENDING_VERIFICATION.equals(upper)
                && !BdpDatasourceEntity.STATUS_DISABLED.equals(upper)) {
            throw new BdpException("DATASOURCE_VALIDATION_FAILED", "Unsupported datasource status: " + raw, 400);
        }
        return upper;
    }

    private static String normalizeBlank(String val) {
        if (val == null) {
            return null;
        }
        String trimmed = val.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String firstNonBlank(Map<String, Object> map, String... keys) {
        if (map == null || map.isEmpty()) {
            return null;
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
        return null;
    }

    private boolean isBlank(Object val) {
        return isBlankStatic(val);
    }

    private static boolean isBlankStatic(Object val) {
        return val == null || String.valueOf(val).isBlank();
    }

    private String writeJson(Object obj) {
        if (obj == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception ex) {
            throw new BdpException("JSON_SERIALIZE_ERROR", "Failed to serialize metadata JSON", ex);
        }
    }

    private Map<String, Object> readMap(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return objectMapper.readValue(json, MAP_TYPE);
        } catch (Exception ex) {
            return new LinkedHashMap<>();
        }
    }

    private List<String> readStringList(String json) {
        if (json == null || json.isBlank()) {
            return new ArrayList<>();
        }
        try {
            return objectMapper.readValue(json, STRING_LIST_TYPE);
        } catch (Exception ex) {
            return new ArrayList<>();
        }
    }
}
