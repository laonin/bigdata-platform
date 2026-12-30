package com.bdp.cluster.upgrade;

import com.bdp.common.domain.HBaseTableName;
import com.bdp.cluster.dto.ClusterProbeResponse;
import com.bdp.cluster.entity.BdpClusterEntity;
import com.bdp.cluster.entity.BdpEnvironmentEntity;
import com.bdp.cluster.plugin.BuiltInComponentPlugins;
import com.bdp.cluster.repository.BdpClusterRepository;
import com.bdp.cluster.repository.BdpEnvironmentRepository;
import com.bdp.cluster.service.ClusterService;
import com.bdp.cluster.service.MaintenanceGateService;
import com.bdp.common.security.SecretCipher;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Re-entrant V1/V2 -> V3 upgrade backfill coordinator:
 * <ol>
 *   <li>Activates {@code UPGRADE_MAINTENANCE_GATE = LOCKED} while legacy migration/verification is pending.</li>
 *   <li>Migrates legacy {@code bdp_component_instance} rows and synthesizes missing clusters from legacy
 *       {@code bdp_datasource} / {@code bdp_compute_job} rows under the {@code 'default'} environment.</li>
 *   <li>Extracts plaintext secrets ({@code password}, {@code dorisPassword}, {@code saslPassword}, etc.)
 *       into AES-256-GCM {@code secret_config} and scrubs them from {@code connection_config} JSON.</li>
 *   <li>Backfills {@code bdp_datasource.cluster_id}, {@code bdp_datasource.table_name},
 *       {@code bdp_compute_job.flink_cluster_id}, and {@code bdp_feature_meta.sink_datasource_id}.</li>
 *   <li>Probes clusters via {@link ClusterService#verifyCluster(Long, Long, boolean)} to populate
 *       {@code physical_cluster_id}, mark {@code physical_verified = 1}, and lock {@code bdp_storage_coordinate_lock}.</li>
 *   <li>Unlocks {@code UPGRADE_MAINTENANCE_GATE = READY} once all active datasources are verified & locked,
 *       or keeps {@code LOCKED} with structured diagnostics in {@code bdp_system_state.detail_json} for retry.</li>
 * </ol>
 */
@Component
public class UpgradeBackfillRunner {

    private static final Logger log = LoggerFactory.getLogger(UpgradeBackfillRunner.class);
    private static final TypeReference<LinkedHashMap<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private static final Set<String> SECRET_FIELD_KEYS = Set.of(
            "password",
            "dorisPassword",
            "saslPassword",
            "basicAuthPassword",
            "keytabBase64",
            "truststorePassword",
            "keystorePassword",
            "keyPassword", "truststorePem", "keystoreCertChainPem", "keystorePrivateKeyPem",
            "truststoreBase64", "keystoreBase64", "basicAuthUsername", "keytabBytes",
            "ssl.truststore.certificates", "ssl.keystore.key", "ssl.keystore.certificate.chain",
            "ssl.key.password", "ssl.truststore.password", "ssl.keystore.password", "sasl.jaas.config"
    );

    public record UpgradeBackfillReport(
            boolean gateUnlocked,
            int migratedClusters,
            int scrubbedDatasourceSecrets,
            int linkedDatasources,
            int linkedFeatures,
            int verifiedClusters,
            List<String> unresolvedDiagnostics
    ) {}

    private record LegacyComponentRow(
            Long id,
            String instanceCode,
            String componentType,
            String displayName,
            String version,
            String endpointConfig
    ) {}

    private record DatasourceRow(
            Long id,
            Long environmentId,
            Long clusterId,
            String datasourceCode,
            String datasourceName,
            String datasourceType,
            String connectionConfig,
            String secretConfig,
            String schemaMetadata,
            String tableName,
            int physicalVerified,
            String status
    ) {}

    private record FeatureRow(
            Long id,
            Long environmentId,
            String featureCode,
            String storageType,
            String targetTable,
            Long sinkDatasourceId
    ) {}

    private final BdpEnvironmentRepository environmentRepository;
    private final BdpClusterRepository clusterRepository;
    private final ClusterService clusterService;
    private final MaintenanceGateService maintenanceGateService;
    private final SecretCipher secretCipher;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final org.springframework.beans.factory.ObjectProvider<com.bdp.common.spi.VerifiedDatasourceResolver> resolvers;

    @Value("${bdp.upgrade.runner.enabled:true}")
    private boolean runnerEnabled;

    @Value("${bdp.cluster.seed.enabled:false}")
    private boolean seedInitialClusters;

    @Value("${bdp.cluster.seed.verify-now:false}")
    private boolean seedVerifyNow;

    @Value("${bdp.kafka.bootstrap:}")
    private String seedKafkaBootstrap;

    @Value("${bdp.hbase.zk-quorum:}")
    private String seedHbaseZkQuorum;

    @Value("${bdp.hbase.zk-port:2181}")
    private int seedHbaseZkPort;

    @Value("${bdp.flink.rest-url:}")
    private String seedFlinkRestUrl;

    @Value("${bdp.doris.fe-host:}")
    private String seedDorisFeHost;

    @Value("${bdp.doris.query-port:9030}")
    private int seedDorisQueryPort;

    @Value("${bdp.doris.fe-http-port:8030}")
    private int seedDorisFeHttpPort;

    @Value("${bdp.doris.be-http-port:8040}")
    private int seedDorisBeHttpPort;

    @Value("${bdp.doris.username:root}")
    private String seedDorisUsername;

    @Value("${bdp.doris.password:}")
    private String seedDorisPassword;

    public UpgradeBackfillRunner(BdpEnvironmentRepository environmentRepository,
                                 BdpClusterRepository clusterRepository,
                                 ClusterService clusterService,
                                 MaintenanceGateService maintenanceGateService,
                                 SecretCipher secretCipher,
                                 JdbcTemplate jdbcTemplate,
                                 ObjectMapper objectMapper,
                                 org.springframework.beans.factory.ObjectProvider<com.bdp.common.spi.VerifiedDatasourceResolver> resolvers) {
        this.resolvers = resolvers;
        this.environmentRepository = environmentRepository;
        this.clusterRepository = clusterRepository;
        this.clusterService = clusterService;
        this.maintenanceGateService = maintenanceGateService;
        this.secretCipher = secretCipher;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        if (!runnerEnabled) {
            return;
        }
        try {
            runUpgradeBackfill();
        } catch (Exception ex) {
            log.error("UpgradeBackfillRunner encountered unexpected failure; keeping maintenance gate LOCKED ({})", ex.getClass().getSimpleName());
            maintenanceGateService.lockGate(Map.of(
                    "error", ex.getClass().getSimpleName(),
                    "timestamp", Instant.now().toString()
            ));
        }
    }

    public synchronized UpgradeBackfillReport runUpgradeBackfill() {
        boolean wasLocked = maintenanceGateService.isLocked();
        maintenanceGateService.lockGate(Map.of("phase", "IN_PROGRESS", "startedAt", Instant.now().toString()));
        scrubJobConfigs();
        BdpEnvironmentEntity defaultEnv = ensureDefaultEnvironment();
        List<LegacyComponentRow> legacyComponents = queryLegacyComponents();
        List<DatasourceRow> datasources = queryDatasources();
        boolean missingJobs = hasUnlinkedJobs();
        boolean missingFeatures = !queryUnlinkedFeatures().isEmpty() || !legacyDorisDrafts().isEmpty();
        boolean fresh = clusterRepository.count() == 0 && legacyComponents.isEmpty()
                && datasources.isEmpty() && !missingJobs && !missingFeatures;
        boolean migratedSecrets = migratePublicClusterSecrets();
        if (fresh && seedInitialClusters) {
            seedDefaultEnvironmentClusters(defaultEnv.getId());
        }
        boolean emptyBootstrap = fresh && !(seedInitialClusters && seedVerifyNow);
        boolean alreadyComplete = !fresh && !wasLocked && !migratedSecrets && !missingJobs && !missingFeatures
                && datasources.stream().noneMatch(this::needsDatasourceBackfillOrScrub)
                && findUnresolvedActiveDatasources().isEmpty()
                && legacyComponents.stream().allMatch(this::isMigratedComponent);
        if (alreadyComplete) {
            var pending = new ArrayList<String>();
            migrateJobSinks(pending);
            validateSinks(pending);
            alreadyComplete = pending.isEmpty() && findUnresolvedActiveDatasources().isEmpty()
                    && !hasUnlinkedJobs();
        }
        if (emptyBootstrap || alreadyComplete) {
            maintenanceGateService.unlockGate(Map.of("mode", fresh ? "FRESH_BOOTSTRAP" : "VERIFIED"));
            return new UpgradeBackfillReport(true, 0, 0, 0, 0, 0, List.of());
        }

        int migratedClusters = 0;
        int scrubbedSecrets = 0;
        int linkedDatasources = 0;
        int linkedFeatures = 0;
        List<String> diagnostics = new ArrayList<>();

        // 2. Migrate legacy bdp_component_instance rows (read-only on bdp_component_instance!)
        for (LegacyComponentRow comp : legacyComponents) {
            if (upsertClusterFromLegacyComponent(defaultEnv.getId(), comp)) {
                migratedClusters++;
            }
        }

        // 3. Scrub plaintext passwords from bdp_datasource, encrypt secret_config, backfill cluster_id & table_name
        for (DatasourceRow ds : datasources) {
            DatasourceMigration migration = migrateDatasource(ds, defaultEnv.getId(), diagnostics);
            if (migration.scrubbed()) {
                scrubbedSecrets++;
            }
            if (migration.linked()) {
                linkedDatasources++;
            }
        }

        backfillComputeJobClusters(defaultEnv.getId());

        // 5. Backfill bdp_feature_meta.sink_datasource_id
        for (FeatureRow feat : queryUnlinkedFeatures()) {
            Long envId = feat.environmentId() != null ? feat.environmentId() : defaultEnv.getId();
            Long sinkDsId = findOrCreateSinkDatasourceForFeature(envId, feat);
            if (sinkDsId != null) {
                jdbcTemplate.update(
                        "UPDATE bdp_feature_meta SET sink_datasource_id = ?, target_table = ?, updated_at = CURRENT_TIMESTAMP WHERE id = ?",
                        sinkDsId, "DORIS".equalsIgnoreCase(feat.storageType()) ? unqualified(feat.targetTable()) : feat.targetTable(), feat.id()
                );
                linkedFeatures++;
            } else {
                diagnostics.add("Feature '" + feat.featureCode() + "' could not resolve sink_datasource_id for "
                        + feat.storageType() + ":" + feat.targetTable()
                        + ("HBASE".equals(feat.storageType()) ? " (explicit columnFamily required)" : ""));
            }
        }

        for (DraftRow draft : legacyDorisDrafts()) {
            Long sinkId = resolveDorisSink(draft.environmentId(), draft.sinkId(), draft.table());
            if (sinkId == null) {
                diagnostics.add("Unresolved Doris sink for draft " + draft.id());
                continue;
            }
            var request = draft.request();
            request.put("sinkDatasourceId", sinkId);
            request.put("storageType", "DORIS");
            request.put("targetTable", unqualified(draft.table()));
            jdbcTemplate.update("""
                    UPDATE bdp_feature_draft SET sink_datasource_id=?, request_snapshot_json=?,
                        opt_version=opt_version+1, updated_at=CURRENT_TIMESTAMP WHERE draft_id=? AND environment_id=?
                    """, sinkId, writeJson(request), draft.id(), draft.environmentId());
        }

        migrateJobSinks(diagnostics);
        // Imported component instances and explicitly requested seed probes are upgrade work.
        // Other clusters are needed only when a workload still references them.
        var importedCodes = legacyComponents.stream().map(row -> row.instanceCode().trim())
                .collect(java.util.stream.Collectors.toSet());
        int verifiedClusters = verifyRequiredClusters(diagnostics, importedCodes, fresh && seedVerifyNow);

        validateSinks(diagnostics);
        List<String> unresolvedDatasources = findUnresolvedActiveDatasources();
        diagnostics.addAll(unresolvedDatasources);
        if (hasUnlinkedJobs()) {
            diagnostics.add("Unresolved compute job cluster bindings");
        }
        if (!queryUnlinkedFeatures().isEmpty()) {
            diagnostics.add("Unresolved feature sink bindings");
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("migratedClusters", migratedClusters);
        summary.put("scrubbedDatasourceSecrets", scrubbedSecrets);
        summary.put("linkedDatasources", linkedDatasources);
        summary.put("linkedFeatures", linkedFeatures);
        summary.put("verifiedClusters", verifiedClusters);
        summary.put("unresolvedDiagnostics", diagnostics);
        summary.put("completedAt", Instant.now().toString());

        if (diagnostics.isEmpty()) {
            maintenanceGateService.unlockGate(summary);
            log.info("UpgradeBackfillRunner succeeded and unlocked UPGRADE_MAINTENANCE_GATE: {}", summary);
            return new UpgradeBackfillReport(
                    true, migratedClusters, scrubbedSecrets, linkedDatasources, linkedFeatures, verifiedClusters, diagnostics);
        }

        maintenanceGateService.lockGate(summary);
        log.warn("UpgradeBackfillRunner left UPGRADE_MAINTENANCE_GATE=LOCKED due to unresolved items: {}",
                diagnostics.size());
        return new UpgradeBackfillReport(
                false, migratedClusters, scrubbedSecrets, linkedDatasources, linkedFeatures, verifiedClusters, diagnostics);
    }

    private boolean isMigratedComponent(LegacyComponentRow row) {
        return java.util.Collections.disjoint(readMap(row.endpointConfig()).keySet(), SECRET_FIELD_KEYS)
                && clusterRepository.findByClusterCode(row.instanceCode())
                .filter(cluster -> BdpClusterEntity.STATUS_ACTIVE.equals(cluster.getStatus()))
                .filter(cluster -> cluster.getPhysicalClusterId() != null && !cluster.getPhysicalClusterId().isBlank())
                .isPresent();
    }

    private record DatasourceMigration(boolean scrubbed, boolean linked) {}

    private DatasourceMigration migrateDatasource(DatasourceRow ds, Long defaultEnvId, List<String> diagnostics) {
        Map<String, Object> conn = readMap(ds.connectionConfig());
        Map<String, Object> sec = secretCipher.decryptJsonMap(ds.secretConfig());
        boolean scrubbed = extractAndScrubSecrets(conn, sec);

        String resolvedTable = resolveDatasourceTableName(ds, conn);
        if (ds.datasourceType().startsWith("HBASE") && resolvedTable != null) {
            resolvedTable = HBaseTableName.parse(stringVal(conn, "namespace"), resolvedTable).canonical();
            conn.remove("table");
            conn.put("tableName", resolvedTable);
        }
        Long targetEnvId = ds.environmentId() != null ? ds.environmentId() : defaultEnvId;
        BdpClusterEntity matchedCluster = findOrSynthesizeClusterForDatasource(targetEnvId, ds, conn, sec);
        if (matchedCluster == null || !targetEnvId.equals(matchedCluster.getEnvironmentId())) {
            diagnostics.add("Missing or mismatched cluster for datasource " + ds.id());
            return new DatasourceMigration(false, false);
        }
        propagateCredentialsIfClusterMissingSecrets(matchedCluster, conn, sec);
        boolean linked = ds.clusterId() == null;
        boolean familyAdded = false;
        if ("HBASE_SINK".equals(ds.datasourceType()) && stringVal(conn,"columnFamily") == null) {
            String family = stringVal(readMap(ds.schemaMetadata()),"columnFamily");
            if (family == null) family = stringVal(readMap(matchedCluster.getConnectionConfig()),"columnFamily");
            if (family != null) {
                conn.put("columnFamily", family);
                familyAdded = true;
            }
        }
        if (scrubbed || linked || familyAdded || !Objects.equals(ds.tableName(), resolvedTable)) {
            String encrypted = sec.isEmpty() ? ds.secretConfig() : secretCipher.encryptJsonMap(sec);
            int changed = jdbcTemplate.update("""
                    UPDATE bdp_datasource SET cluster_id = ?, connection_config = ?, secret_config = ?,
                        table_name = ?, physical_verified = 0, updated_at = CURRENT_TIMESTAMP WHERE id = ?
                    """, matchedCluster.getId(), writeJson(conn), encrypted, resolvedTable, ds.id());
            if (changed != 1) {
                throw new IllegalStateException("Datasource changed during upgrade");
            }
        }
        return new DatasourceMigration(scrubbed, linked);
    }

    private int verifyRequiredClusters(List<String> diagnostics, Set<String> importedCodes, boolean verifySeeds) {
        int verifiedClusters = 0;
        var referenced = new java.util.HashSet<>(jdbcTemplate.queryForList("""
                SELECT cluster_id FROM bdp_datasource WHERE status='ACTIVE' AND cluster_id IS NOT NULL
                UNION
                SELECT flink_cluster_id FROM bdp_compute_job WHERE flink_cluster_id IS NOT NULL
                    AND status NOT IN ('DISABLED','CANCELED','FINISHED','FAILED')
                """, Long.class));
        for (BdpClusterEntity cluster : clusterRepository.findAllByOrderByIdAsc()) {
            boolean needed = referenced.contains(cluster.getId());
            if (BdpClusterEntity.STATUS_DISABLED.equals(cluster.getStatus())) {
                if (needed) diagnostics.add("Disabled cluster still referenced: " + cluster.getId());
                continue;
            }
            if (!needed && !verifySeeds && !importedCodes.contains(cluster.getClusterCode())) continue;
            if (!BdpClusterEntity.STATUS_ACTIVE.equals(cluster.getStatus())
                    || cluster.getPhysicalClusterId() == null
                    || cluster.getPhysicalClusterId().isBlank()
                    || hasUnverifiedBoundDatasources(cluster.getId())) {
                try {
                    ClusterProbeResponse probeResp = clusterService.verifyCluster(
                            cluster.getEnvironmentId(), cluster.getId(), true);
                    if (probeResp.reachable() && BdpClusterEntity.STATUS_ACTIVE.equals(probeResp.clusterStatus())
                            && probeResp.physicalClusterId() != null
                            && !probeResp.physicalClusterId().isBlank()) {
                        verifiedClusters++;
                    } else {
                        diagnostics.add("Cluster '" + cluster.getClusterCode() + "' (" + cluster.getClusterType()
                                + ") verification incomplete");
                    }
                } catch (Exception ex) {
                    diagnostics.add("Cluster '" + cluster.getClusterCode() + "' (" + cluster.getClusterType()
                            + ") probe/lock error: " + ex.getClass().getSimpleName());
                }
            }
        }

        return verifiedClusters;
    }

    private void scrubLegacyComponent(LegacyComponentRow component, Map<String, Object> conn) {
        jdbcTemplate.update("UPDATE bdp_component_instance SET endpoint_config = ? WHERE id = ?",
                writeJson(conn), component.id());
    }

    private boolean migratePublicClusterSecrets() {
        boolean migrated = false;
        for (BdpClusterEntity cluster : clusterRepository.findAllByOrderByIdAsc()) {
            Map<String, Object> conn = readMap(cluster.getConnectionConfig());
            Map<String, Object> secrets = new LinkedHashMap<>();
            if (extractAndScrubSecrets(conn, secrets)) {
                secrets.putAll(secretCipher.decryptJsonMap(cluster.getSecretConfig()));
                cluster.setConnectionConfig(writeJson(conn));
                cluster.setSecretConfig(secretCipher.encryptJsonMap(secrets));
                invalidateVerification(cluster);
                clusterRepository.saveAndFlush(cluster);
                migrated = true;
            }
            // Reject unknown public fields on legacy rows before READY, even if no probe was required.
            clusterService.validatedConnection(cluster);
        }
        return migrated;
    }

    private static void invalidateVerification(BdpClusterEntity cluster) {
        cluster.setConfigVersion(cluster.getConfigVersion() + 1);
        cluster.setPhysicalClusterId(null);
        if (!BdpClusterEntity.STATUS_DISABLED.equals(cluster.getStatus()))
            cluster.setStatus(BdpClusterEntity.STATUS_PENDING_VERIFICATION);
        cluster.setHealthStatus("UNKNOWN");
        cluster.setLastHealthJson(null);
    }

    private boolean hasUnlinkedJobs() {
        return jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM bdp_compute_job j LEFT JOIN bdp_cluster c
                ON c.id = j.flink_cluster_id AND c.environment_id = j.environment_id AND c.cluster_type = 'FLINK'
                WHERE c.id IS NULL OR (j.status NOT IN ('DISABLED','CANCELED','FINISHED','FAILED')
                    AND (c.status <> 'ACTIVE' OR c.physical_cluster_id IS NULL OR TRIM(c.physical_cluster_id)=''))
                """, Long.class) > 0;
    }

    private BdpEnvironmentEntity ensureDefaultEnvironment() {
        return environmentRepository.findByEnvCode("default")
                .orElseGet(() -> {
                    BdpEnvironmentEntity env = new BdpEnvironmentEntity();
                    env.setEnvCode("default");
                    env.setEnvName("Default Environment");
                    env.setDescription("Default platform environment");
                    env.setDefaultEnv(true);
                    env.setStatus("ACTIVE");
                    return environmentRepository.saveAndFlush(env);
                });
    }

    private boolean upsertClusterFromLegacyComponent(Long defaultEnvId, LegacyComponentRow comp) {
        if (comp.instanceCode() == null || comp.instanceCode().isBlank()) {
            throw new IllegalStateException("Missing legacy component code");
        }
        String clusterCode = comp.instanceCode().trim();
        String typeCode = comp.componentType() == null
                ? "CUSTOM"
                : comp.componentType().trim().toUpperCase(Locale.ROOT);

        Map<String, Object> conn = readMap(comp.endpointConfig());
        Map<String, Object> sec = new LinkedHashMap<>();
        boolean scrubbed = extractAndScrubSecrets(conn, sec);
        if (clusterRepository.existsByClusterCode(clusterCode)) {
            BdpClusterEntity current = clusterRepository.findByClusterCode(clusterCode).orElseThrow();
            if (!defaultEnvId.equals(current.getEnvironmentId()) || !typeCode.equals(current.getClusterType())) {
                throw new IllegalStateException("Legacy component binding mismatch");
            }
            if (scrubbed) {
                Map<String, Object> merged = secretCipher.decryptJsonMap(current.getSecretConfig());
                sec.forEach(merged::putIfAbsent);
                current.setSecretConfig(secretCipher.encryptJsonMap(merged));
                invalidateVerification(current);
                clusterRepository.saveAndFlush(current);
                scrubLegacyComponent(comp, conn);
            }
            return false;
        }
        normalizeLegacyClusterConnectionConfig(typeCode, conn);

        boolean firstOfType = clusterRepository
                .findByEnvironmentIdAndClusterTypeOrderByIdAsc(defaultEnvId, typeCode)
                .isEmpty();

        BdpClusterEntity entity = new BdpClusterEntity();
        entity.setEnvironmentId(defaultEnvId);
        entity.setClusterCode(clusterCode);
        entity.setClusterName(comp.displayName() == null || comp.displayName().isBlank() ? clusterCode : comp.displayName());
        entity.setClusterType(typeCode);
        entity.setVersion(comp.version());
        entity.setDeploymentMode(resolveLegacyDeploymentMode(typeCode, conn));
        entity.setConnectionConfig(writeJson(conn));
        entity.setSecretConfig(secretCipher.encryptJsonMap(sec));
        entity.setDefaultCluster(firstOfType);
        entity.setStatus(BdpClusterEntity.STATUS_PENDING_VERIFICATION);
        entity.setConfigVersion(1);
        entity.setHealthStatus("UNKNOWN");
        clusterRepository.saveAndFlush(entity);
        if (scrubbed) {
            scrubLegacyComponent(comp, conn);
        }
        return true;
    }

    private BdpClusterEntity findOrSynthesizeClusterForDatasource(Long envId,
                                                                  DatasourceRow ds,
                                                                  Map<String, Object> dsConn,
                                                                  Map<String, Object> dsSec) {
        if (ds.clusterId() != null) {
            return clusterRepository.findById(ds.clusterId()).orElse(null);
        }
        String clusterType = mapDatasourceTypeToClusterType(ds.datasourceType());
        List<BdpClusterEntity> candidates = clusterRepository
                .findByEnvironmentIdAndClusterTypeOrderByIdAsc(envId, clusterType);

        for (BdpClusterEntity candidate : candidates) {
            if (endpointsMatch(clusterType, readMap(candidate.getConnectionConfig()), dsConn)) {
                return candidate;
            }
        }

        // Synthesize missing cluster row from legacy datasource connection_config
        Map<String, Object> clusterConn = extractClusterConnectionFromDatasource(clusterType, dsConn);
        normalizeLegacyClusterConnectionConfig(clusterType, clusterConn);

        String baseCode = "legacy-" + clusterType.toLowerCase(Locale.ROOT) + "-" + ds.id();
        String clusterCode = baseCode;
        int suffix = 1;
        while (clusterRepository.existsByClusterCode(clusterCode)) {
            clusterCode = baseCode + "-" + (suffix++);
        }

        BdpClusterEntity created = new BdpClusterEntity();
        created.setEnvironmentId(envId);
        created.setClusterCode(clusterCode);
        created.setClusterName("Migrated " + clusterType + " Cluster (" + ds.datasourceCode() + ")");
        created.setClusterType(clusterType);
        created.setDeploymentMode(resolveLegacyDeploymentMode(clusterType, clusterConn));
        created.setConnectionConfig(writeJson(clusterConn));
        created.setSecretConfig(secretCipher.encryptJsonMap(dsSec));
        created.setDefaultCluster(candidates.isEmpty());
        created.setStatus(BdpClusterEntity.STATUS_PENDING_VERIFICATION);
        created.setConfigVersion(1);
        created.setHealthStatus("UNKNOWN");
        return clusterRepository.saveAndFlush(created);
    }

    private void propagateCredentialsIfClusterMissingSecrets(BdpClusterEntity cluster,
                                                             Map<String, Object> dsConn,
                                                             Map<String, Object> dsSec) {
        boolean updated = false;
        Map<String, Object> clusterSec = secretCipher.decryptJsonMap(cluster.getSecretConfig());
        if (clusterSec.isEmpty() && !dsSec.isEmpty()) {
            cluster.setSecretConfig(secretCipher.encryptJsonMap(dsSec));
            updated = true;
        }
        if (BuiltInComponentPlugins.TYPE_DORIS.equals(cluster.getClusterType())) {
            Map<String, Object> clusterConn = readMap(cluster.getConnectionConfig());
            String dsUser = stringVal(dsConn, "username");
            if (dsUser == null) {
                dsUser = stringVal(dsConn, "user");
            }
            if (dsUser != null && !dsUser.isBlank() && !Objects.equals(clusterConn.get("username"), dsUser)) {
                clusterConn.put("username", dsUser);
                cluster.setConnectionConfig(writeJson(clusterConn));
                updated = true;
            }
        }
        if (updated) {
            invalidateVerification(cluster);
            clusterRepository.saveAndFlush(cluster);
        }
    }

    private static final Set<String> JOB_NUMBERS = Set.of("cutoverTs", "maxOutOfOrdernessMs",
            "maxWindowLookbackMs", "maxMetadataStaleSeconds", "pollIntervalMs", "checkpointIntervalMs",
            "checkpointTimeoutMs", "checkpointMinPauseMs", "stateTtlDays");

    private void scrubJobConfigs() {
        var jobs = jdbcTemplate.queryForList("SELECT id, job_config_json FROM bdp_compute_job WHERE job_config_json IS NOT NULL");
        for (var job : jobs) {
            String raw = (String) job.get("job_config_json");
            Map<String,Object> safe = new LinkedHashMap<>();
            try {
                readMap(raw).forEach((key, value) -> {
                    if (JOB_NUMBERS.contains(key) && (value instanceof Integer || value instanceof Long)
                            && ((Number) value).longValue() >= 0) safe.put(key, value);
                    if ("retentionInsufficient".equals(key) && value instanceof Boolean) safe.put(key, value);
                    if ("platformCallbackUrl".equals(key) && value instanceof String url) {
                        try {
                            var uri = java.net.URI.create(url);
                            if (uri.getHost() != null && uri.getUserInfo() == null && uri.getRawQuery() == null
                                    && uri.getFragment() == null && Set.of("https","http").contains(uri.getScheme()))
                                safe.put(key, url);
                        } catch (IllegalArgumentException ignored) { /* discard invalid legacy URL */ }
                    }
                });
            } catch (IllegalStateException malformed) {
                safe.clear();
            }
            String cleaned = writeJson(safe);
            if (!cleaned.equals(raw))
                jdbcTemplate.update("UPDATE bdp_compute_job SET job_config_json=? WHERE id=?", cleaned, job.get("id"));
        }
    }

    private void migrateJobSinks(List<String> diagnostics) {
        Map<Long,Long> dorisSinkBySource = new LinkedHashMap<>();
        for (var job : jdbcTemplate.queryForList(
                "SELECT id, environment_id, sink_ids_json FROM bdp_compute_job WHERE sink_ids_json IS NOT NULL")) {
            Long env = ((Number) job.get("environment_id")).longValue();
            var ids = new ArrayList<Long>();
            boolean changed = false;
            try {
                var root = objectMapper.reader().with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                        .readTree((String) job.get("sink_ids_json"));
                if (!root.isArray()) throw new IllegalArgumentException();
                for (var item : root) {
                    if (!item.isIntegralNumber() || !item.canConvertToLong() || item.longValue() <= 0)
                        throw new IllegalArgumentException();
                    Long id = item.longValue();
                    var rows = queryDatasources("WHERE environment_id=? AND id=?", env, id);
                    if (rows.size() != 1) throw new IllegalArgumentException();
                    var ds = rows.get(0);
                    if ("DORIS".equals(ds.datasourceType())) {
                        id = dorisSinkBySource.computeIfAbsent(id, old -> resolveDorisSink(env, old, ds.tableName()));
                        if (id == null) throw new IllegalArgumentException();
                        changed = true;
                    } else if (!Set.of("DORIS_SINK", "HBASE_SINK").contains(ds.datasourceType())
                            || !"ACTIVE".equals(ds.status())) throw new IllegalArgumentException();
                    ids.add(id);
                }
                if (changed) jdbcTemplate.update("UPDATE bdp_compute_job SET sink_ids_json=? WHERE id=? AND environment_id=?",
                        writeJson(ids), job.get("id"), env);
            } catch (java.io.IOException | IllegalArgumentException invalid) {
                diagnostics.add("Invalid sink binding for job " + job.get("id"));
            }
        }
    }

    private void validateSinks(List<String> diagnostics) {
        var resolver = resolvers.getIfAvailable();
        for (var ds : queryDatasources("WHERE datasource_type IN ('HBASE_SINK','DORIS_SINK') AND status='ACTIVE'")) {
            try {
                var cluster = clusterService.requireActiveVerifiedCluster(ds.environmentId(), ds.clusterId());
                if (ds.physicalVerified() == 0 || !ds.datasourceType().equals(cluster.clusterType() + "_SINK")
                        || ds.tableName() == null || ds.tableName().isBlank()) throw new IllegalArgumentException();
                var conn = new LinkedHashMap<>(cluster.connectionConfig());
                conn.putAll(readMap(ds.connectionConfig()));
                if ("HBASE_SINK".equals(ds.datasourceType())) {
                    HBaseTableName.parse(stringVal(conn, "namespace"), ds.tableName());
                    com.bdp.common.domain.HBaseColumnFamily.resolve(conn, readMap(ds.schemaMetadata()));
                } else if (stringVal(conn,"database") == null) throw new IllegalArgumentException();
                // A structurally valid row does not prove the workload can resolve its storage.
                if (resolver == null) throw new IllegalStateException("Missing workload datasource resolver");
                var spec = resolver.requireActiveVerifiedDatasource(ds.environmentId(), ds.id());
                if (!ds.id().equals(spec.getDatasourceId()) || !ds.datasourceType().equals(spec.getDatasourceType())
                        || !ds.tableName().equals(spec.getTableName())) throw new IllegalArgumentException();
            } catch (RuntimeException invalid) {
                diagnostics.add("Cannot resolve " + ds.datasourceType() + " " + ds.id()
                        + ("HBASE_SINK".equals(ds.datasourceType()) ? " (check columnFamily)" : ""));
            }
        }
        for (String table : List.of("bdp_feature_meta", "bdp_feature_draft")) {
            var count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table + " f LEFT JOIN bdp_datasource d "
                    + "ON d.id=f.sink_datasource_id AND d.environment_id=f.environment_id AND d.status='ACTIVE' "
                    + "AND d.datasource_type IN ('DORIS_SINK','HBASE_SINK') WHERE f.sink_datasource_id IS NOT NULL AND d.id IS NULL"
                    + ("bdp_feature_meta".equals(table) ? " AND f.status IN (0,1)" : " AND f.stage='DRAFT_REVIEW'"), Long.class);
            if (count > 0) diagnostics.add("Unresolved sink references in " + table);
        }
    }

    private void backfillComputeJobClusters(Long defaultEnvId) {
        List<Map<String, Object>> jobs = jdbcTemplate.queryForList(
                "SELECT id, environment_id, job_code, flink_rest_url, flink_cluster_id FROM bdp_compute_job WHERE flink_cluster_id IS NULL"
        );
        for (Map<String, Object> job : jobs) {
            Long jobId = ((Number) job.get("id")).longValue();
            Long envId = job.get("environment_id") instanceof Number n ? n.longValue() : defaultEnvId;
            String restUrl = job.get("flink_rest_url") == null ? null : String.valueOf(job.get("flink_rest_url")).trim();

            List<BdpClusterEntity> flinkClusters = clusterRepository
                    .findByEnvironmentIdAndClusterTypeOrderByIdAsc(envId, BuiltInComponentPlugins.TYPE_FLINK);
            BdpClusterEntity matched = null;
            for (BdpClusterEntity fc : flinkClusters) {
                String cUrl = stringVal(readMap(fc.getConnectionConfig()), "restUrl");
                if (restUrl != null && cUrl != null && stripTrailingSlash(restUrl).equalsIgnoreCase(stripTrailingSlash(cUrl))) {
                    matched = fc;
                    break;
                }
            }
            if (matched == null && !flinkClusters.isEmpty() && (restUrl == null || restUrl.isBlank())) {
                matched = flinkClusters.get(0);
            }
            if (matched == null && restUrl != null && !restUrl.isBlank()) {
                Map<String, Object> conn = new LinkedHashMap<>();
                conn.put("deploymentMode", "SESSION_REST");
                conn.put("restUrl", stripTrailingSlash(restUrl));
                BdpClusterEntity synthesized = new BdpClusterEntity();
                synthesized.setEnvironmentId(envId);
                synthesized.setClusterCode("legacy-flink-job-" + jobId);
                synthesized.setClusterName("Migrated Flink Cluster (" + job.get("job_code") + ")");
                synthesized.setClusterType(BuiltInComponentPlugins.TYPE_FLINK);
                synthesized.setDeploymentMode("SESSION_REST");
                synthesized.setConnectionConfig(writeJson(conn));
                synthesized.setSecretConfig(secretCipher.encryptJsonMap(Map.of()));
                synthesized.setDefaultCluster(flinkClusters.isEmpty());
                synthesized.setStatus(BdpClusterEntity.STATUS_PENDING_VERIFICATION);
                matched = clusterRepository.saveAndFlush(synthesized);
            }
            if (matched != null) {
                jdbcTemplate.update(
                        "UPDATE bdp_compute_job SET flink_cluster_id = ?, updated_at = ? WHERE id = ?",
                        matched.getId(),
                        // Bind the same absolute time as the JPA callbacks. A database default
                        // may follow a different session zone from the connector.
                        java.sql.Timestamp.from(Instant.now()),
                        jobId
                );
            }
        }
    }

    private Long findOrCreateSinkDatasourceForFeature(Long envId, FeatureRow feat) {
        if (feat.targetTable() == null || feat.targetTable().isBlank()) {
            return null;
        }
        String storage = feat.storageType() == null ? "DORIS" : feat.storageType().trim().toUpperCase(Locale.ROOT);
        if ("DORIS".equals(storage)) return resolveDorisSink(envId, feat.sinkDatasourceId(), feat.targetTable());
        if (!"HBASE".equals(storage)) return null;
        String desiredDsType = "HBASE_SINK";
        String targetClusterType = BuiltInComponentPlugins.TYPE_HBASE;
        String targetTable = feat.targetTable().trim();

        List<Long> existingIds = jdbcTemplate.query(
                "SELECT id FROM bdp_datasource WHERE environment_id = ? AND datasource_type = ? AND table_name = ? ORDER BY id ASC",
                (rs, rowNum) -> rs.getLong("id"),
                envId, desiredDsType, targetTable
        );
        if (!existingIds.isEmpty()) {
            return existingIds.size() == 1 ? existingIds.get(0) : null;
        }

        List<BdpClusterEntity> clusters = clusterRepository
                .findByEnvironmentIdAndClusterTypeOrderByIdAsc(envId, targetClusterType);
        if (clusters.isEmpty()) {
            return null;
        }
        BdpClusterEntity cluster = clusters.stream()
                .filter(BdpClusterEntity::isDefaultCluster)
                .findFirst()
                .orElse(clusters.get(0));
        Map<String, Object> clusterConn = readMap(cluster.getConnectionConfig());

        Map<String, Object> dsConn = new LinkedHashMap<>();
        dsConn.put("zkQuorum", clusterConn.getOrDefault("zkQuorum", ""));
        dsConn.put("zkPort", clusterConn.getOrDefault("zkPort", 2181));
        String family = stringVal(clusterConn, "columnFamily");
        if (family == null) {
            var families = new java.util.LinkedHashSet<String>();
            for (var row : queryDatasources("WHERE environment_id=? AND cluster_id=? AND table_name=? AND datasource_type LIKE 'HBASE%'",
                    envId, cluster.getId(), targetTable)) {
                String candidate = stringVal(readMap(row.connectionConfig()), "columnFamily");
                if (candidate == null) candidate = stringVal(readMap(row.schemaMetadata()), "columnFamily");
                if (candidate != null) families.add(candidate);
            }
            if (families.size() != 1) return null;
            family = families.iterator().next();
        }
        dsConn.put("columnFamily", family);
        dsConn.put("tableName", targetTable);
        return createSink(envId, cluster.getId(), desiredDsType, targetTable, dsConn, cluster.getSecretConfig());
    }

    private Long createSink(Long envId, Long clusterId, String desiredDsType, String targetTable,
                            Map<String, Object> dsConn, String encryptedSecrets) {
        String sanitizedTable = targetTable.replaceAll("[^a-zA-Z0-9_]", "_");
        String code = "auto_" + desiredDsType.toLowerCase(Locale.ROOT) + "_" + sanitizedTable;
        if (code.length() > 60) {
            code = code.substring(0, 60);
        }
        int suffix = 1;
        String uniqueCode = code;
        while (datasourceCodeExists(envId, uniqueCode)) {
            uniqueCode = code + "_" + (suffix++);
        }

        jdbcTemplate.update(
                "INSERT INTO bdp_datasource (environment_id, cluster_id, datasource_code, datasource_name, datasource_type, connection_config, secret_config, table_name, physical_verified, version, status) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0, 1, 'ACTIVE')",
                envId,
                clusterId,
                uniqueCode,
                "Auto-Migrated " + uniqueCode,
                desiredDsType,
                writeJson(dsConn),
                encryptedSecrets,
                targetTable
        );

        List<Long> created = jdbcTemplate.query(
                "SELECT id FROM bdp_datasource WHERE environment_id = ? AND datasource_code = ?",
                (rs, rowNum) -> rs.getLong("id"),
                envId, uniqueCode
        );
        return created.isEmpty() ? null : created.get(0);
    }

    private record DraftRow(String id, Long environmentId, Long sinkId, String table, Map<String, Object> request) {}

    private List<DraftRow> legacyDorisDrafts() {
        List<DraftRow> drafts = new ArrayList<>();
        jdbcTemplate.query("""
                SELECT d.draft_id,d.environment_id,d.sink_datasource_id,d.request_snapshot_json,d.core_logic_summary_json
                FROM bdp_feature_draft d LEFT JOIN bdp_datasource s ON s.id=d.sink_datasource_id
                WHERE d.sink_datasource_id IS NULL OR s.datasource_type='DORIS'
                """, (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
            String id = rs.getString("draft_id");
            Long env = rs.getLong("environment_id");
            Long bound = rs.getObject("sink_datasource_id", Long.class);
            try {
                var request = readMap(rs.getString("request_snapshot_json"));
                var summary = readMap(rs.getString("core_logic_summary_json"));
                String type = stringVal(request, "storageType");
                String reviewedType = stringVal(summary, "targetStorage");
                if (type == null) type = reviewedType;
                if ("HBASE".equalsIgnoreCase(type) && bound == null
                        && (reviewedType == null || "HBASE".equalsIgnoreCase(reviewedType))) return;
                String table = stringVal(request, "targetTable");
                String reviewed = stringVal(summary, "targetTable");
                if (table == null) table = reviewed;
                String rawId = stringVal(request, "sinkDatasourceId");
                Long snapshotId = rawId == null ? null : Long.valueOf(rawId);
                Long reference = bound == null ? snapshotId : bound;
                if (table == null && reference != null) {
                    var names = jdbcTemplate.queryForList("""
                            SELECT table_name FROM bdp_datasource WHERE id=? AND environment_id=?
                                AND datasource_type IN ('DORIS','DORIS_SINK')
                            """, String.class, reference, env);
                    if (names.size() == 1) table = names.get(0);
                }
                if ((bound != null && snapshotId != null && !bound.equals(snapshotId))
                        || (reviewedType != null && !"DORIS".equalsIgnoreCase(reviewedType))
                        || (type != null && !"DORIS".equalsIgnoreCase(type))
                        || (reviewed != null && !reviewed.equals(table))) table = null;
                drafts.add(new DraftRow(id, env, reference, table, request));
            } catch (IllegalStateException | NumberFormatException malformed) {
                drafts.add(new DraftRow(id, env, null, null, Map.of()));
            }
        });
        return drafts;
    }

    private static String unqualified(String table) {
        return table.substring(table.lastIndexOf('.') + 1).trim();
    }

    private record DorisCoordinate(Long clusterId, String database) {}

    private Long resolveDorisSink(Long env, Long bound, String target) {
        if (target == null || !target.trim().matches("[A-Za-z0-9_]+([.][A-Za-z0-9_]+)?")) return null;
        String table = unqualified(target);
        String database = target.contains(".") ? target.substring(0, target.indexOf('.')).trim() : null;
        var matches = queryDatasources(
                "WHERE environment_id=? AND table_name=? AND datasource_type IN ('DORIS','DORIS_SINK')", env, table);
        // A historical ID identifies a single cluster/database. Without it, never choose
        // between distinct coordinates merely because one is the environment default.
        Map<DorisCoordinate, List<DatasourceRow>> groups = new LinkedHashMap<>();
        for (var ds : matches) {
            // MySQL metadata collations can ignore case while Doris table names differ.
            if (!table.equals(ds.tableName())) continue;
            var cluster = ds.clusterId() == null ? null : clusterRepository.findById(ds.clusterId()).orElse(null);
            if (cluster == null || !env.equals(cluster.getEnvironmentId()) || !"DORIS".equals(cluster.getClusterType()))
                return null;
            String db = stringVal(readMap(ds.connectionConfig()), "database");
            if (db == null) db = stringVal(readMap(cluster.getConnectionConfig()), "database");
            if (db == null) return null;
            if (database != null && !database.equals(db)) continue;
            groups.computeIfAbsent(new DorisCoordinate(ds.clusterId(), db), ignored -> new ArrayList<>()).add(ds);
        }
        if (bound != null) groups.values().removeIf(rows -> rows.stream().noneMatch(ds -> bound.equals(ds.id())));
        if (groups.size() != 1) return null;
        var coordinate = groups.keySet().iterator().next();
        var rows = groups.get(coordinate);
        var sinks = rows.stream().filter(ds -> "DORIS_SINK".equals(ds.datasourceType())).toList();
        if (!sinks.isEmpty()) {
            return sinks.size() == 1 && "ACTIVE".equals(sinks.get(0).status()) ? sinks.get(0).id() : null;
        }
        var sources = rows.stream().filter(ds -> bound == null || bound.equals(ds.id())).toList();
        if (sources.size() != 1 || !"ACTIVE".equals(sources.get(0).status())) return null;
        return createSink(env, coordinate.clusterId(), "DORIS_SINK", table,
                Map.of("database", coordinate.database(), "tableName", table), sources.get(0).secretConfig());
    }

    private boolean datasourceCodeExists(Long envId, String code) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(1) FROM bdp_datasource WHERE environment_id = ? AND datasource_code = ?",
                Integer.class,
                envId, code
        );
        return count != null && count > 0;
    }

    private void seedDefaultEnvironmentClusters(Long defaultEnvId) {
        seedSingleCluster(defaultEnvId, "kafka-default", "Kafka Cluster", BuiltInComponentPlugins.TYPE_KAFKA, "4.4.0",
                Map.of("bootstrapServers", seedKafkaBootstrap), Map.of());

        Map<String, Object> hbaseConn = new LinkedHashMap<>();
        hbaseConn.put("zkQuorum", seedHbaseZkQuorum);
        hbaseConn.put("zkPort", seedHbaseZkPort);
        hbaseConn.put("authMode", "SIMPLE");
        seedSingleCluster(defaultEnvId, "hbase-default", "HBase Cluster", BuiltInComponentPlugins.TYPE_HBASE, "3.0.1",
                hbaseConn, Map.of());

        Map<String, Object> flinkConn = new LinkedHashMap<>();
        flinkConn.put("deploymentMode", "SESSION_REST");
        flinkConn.put("restUrl", seedFlinkRestUrl);
        seedSingleCluster(defaultEnvId, "flink-default", "Flink Session Cluster", BuiltInComponentPlugins.TYPE_FLINK, "2.3.1",
                flinkConn, Map.of());

        Map<String, Object> dorisConn = new LinkedHashMap<>();
        dorisConn.put("feHost", seedDorisFeHost);
        dorisConn.put("queryPort", seedDorisQueryPort);
        dorisConn.put("feHttpPort", seedDorisFeHttpPort);
        dorisConn.put("beHttpPort", seedDorisBeHttpPort);
        dorisConn.put("username", seedDorisUsername);
        Map<String, Object> dorisSec = (seedDorisPassword == null || seedDorisPassword.isBlank())
                ? Map.of()
                : Map.of("password", seedDorisPassword);
        seedSingleCluster(defaultEnvId, "doris-default", "Doris Cluster", BuiltInComponentPlugins.TYPE_DORIS, "4.2.0",
                dorisConn, dorisSec);
    }

    private void seedSingleCluster(Long envId,
                                   String code,
                                   String name,
                                   String type,
                                   String version,
                                   Map<String, Object> conn,
                                   Map<String, Object> sec) {
        if (clusterRepository.existsByClusterCode(code)) {
            return;
        }
        BdpClusterEntity entity = new BdpClusterEntity();
        entity.setEnvironmentId(envId);
        entity.setClusterCode(code);
        entity.setClusterName(name);
        entity.setClusterType(type);
        entity.setVersion(version);
        entity.setDeploymentMode(resolveLegacyDeploymentMode(type, conn));
        entity.setConnectionConfig(writeJson(conn));
        entity.setSecretConfig(secretCipher.encryptJsonMap(sec));
        entity.setDefaultCluster(true);
        entity.setStatus(BdpClusterEntity.STATUS_PENDING_VERIFICATION);
        clusterRepository.saveAndFlush(entity);
    }

    private boolean needsDatasourceBackfillOrScrub(DatasourceRow ds) {
        if (ds.clusterId() == null) {
            return true;
        }
        if ("ACTIVE".equalsIgnoreCase(ds.status()) && ds.physicalVerified() == 0) {
            return true;
        }
        Map<String, Object> conn = readMap(ds.connectionConfig());
        for (String key : SECRET_FIELD_KEYS) {
            if (conn.containsKey(key)) {
                return true;
            }
        }
        return false;
    }

    private boolean hasUnverifiedBoundDatasources(Long clusterId) {
        Integer count = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*) FROM bdp_datasource d WHERE d.cluster_id = ? AND d.status = 'ACTIVE'
                AND (d.physical_verified = 0 OR NOT EXISTS (SELECT 1 FROM bdp_storage_coordinate_ref r
                     WHERE r.datasource_id = d.id AND r.cluster_id = d.cluster_id))
                """,
                Integer.class,
                clusterId
        );
        return count != null && count > 0;
    }

    private List<String> findUnresolvedActiveDatasources() {
        List<String> unresolved = new ArrayList<>();
        for (DatasourceRow ds : queryDatasources()) {
            if (!"ACTIVE".equalsIgnoreCase(ds.status())) {
                continue;
            }
            if (ds.clusterId() == null) {
                unresolved.add("Datasource '" + ds.datasourceCode() + "' (id=" + ds.id() + ") has null cluster_id");
                continue;
            }
            if (ds.physicalVerified() == 0) {
                unresolved.add("Datasource '" + ds.datasourceCode() + "' (id=" + ds.id() + ") is not physically verified");
                continue;
            }
            Integer locks = jdbcTemplate.queryForObject(
                    """
                    SELECT COUNT(*) FROM bdp_storage_coordinate_ref r
                    JOIN bdp_storage_coordinate_lock o ON o.coordinate_key = r.coordinate_key
                    JOIN bdp_cluster c ON c.id = r.cluster_id AND c.environment_id = o.environment_id
                    WHERE r.datasource_id = ? AND r.cluster_id = ? AND o.environment_id = ?
                      AND c.status = 'ACTIVE' AND c.physical_cluster_id IS NOT NULL
                    """, Integer.class, ds.id(), ds.clusterId(), ds.environmentId()
            );
            if (locks == null || locks == 0) {
                unresolved.add("Datasource '" + ds.datasourceCode() + "' (id=" + ds.id() + ") has zero storage coordinate locks");
            }
        }
        return unresolved;
    }

    private List<LegacyComponentRow> queryLegacyComponents() {
        return jdbcTemplate.query(
                "SELECT id, instance_code, component_type, display_name, version, endpoint_config FROM bdp_component_instance ORDER BY id ASC",
                (rs, rowNum) -> new LegacyComponentRow(
                        rs.getLong("id"),
                        rs.getString("instance_code"),
                        rs.getString("component_type"),
                        rs.getString("display_name"),
                        rs.getString("version"),
                        rs.getString("endpoint_config")
                )
        );
    }

    private List<DatasourceRow> queryDatasources() {
        return queryDatasources("");
    }

    private List<DatasourceRow> queryDatasources(String filter, Object... args) {
        return jdbcTemplate.query(
                "SELECT id, environment_id, cluster_id, datasource_code, datasource_name, datasource_type, "
                        + "connection_config, secret_config, schema_metadata, table_name, physical_verified, status "
                        + "FROM bdp_datasource " + filter + " ORDER BY id ASC",
                (rs, rowNum) -> new DatasourceRow(
                        rs.getLong("id"),
                        rs.getObject("environment_id") == null ? null : rs.getLong("environment_id"),
                        rs.getObject("cluster_id") == null ? null : rs.getLong("cluster_id"),
                        rs.getString("datasource_code"),
                        rs.getString("datasource_name"),
                        rs.getString("datasource_type"),
                        rs.getString("connection_config"),
                        rs.getString("secret_config"),
                        rs.getString("schema_metadata"),
                        rs.getString("table_name"),
                        rs.getInt("physical_verified"),
                        rs.getString("status")
                ), args
        );
    }

    private List<FeatureRow> queryUnlinkedFeatures() {
        return jdbcTemplate.query(
                "SELECT id, environment_id, feature_code, storage_type, target_table, sink_datasource_id "
                        + "FROM bdp_feature_meta f WHERE sink_datasource_id IS NULL OR EXISTS ("
                        + "SELECT 1 FROM bdp_datasource d WHERE d.id=f.sink_datasource_id AND d.datasource_type='DORIS') ORDER BY id ASC",
                (rs, rowNum) -> new FeatureRow(
                        rs.getLong("id"),
                        rs.getObject("environment_id") == null ? null : rs.getLong("environment_id"),
                        rs.getString("feature_code"),
                        rs.getString("storage_type"),
                        rs.getString("target_table"),
                        rs.getObject("sink_datasource_id", Long.class)
                )
        );
    }

    private static boolean extractAndScrubSecrets(Map<String, Object> conn, Map<String, Object> sec) {
        boolean modified = false;
        for (String key : SECRET_FIELD_KEYS) {
            if (conn.containsKey(key)) {
                Object val = conn.remove(key);
                modified = true;
                if (val != null && !String.valueOf(val).isEmpty() && !SecretCipher.MASKED_VALUE.equals(val)) {
                    String targetKey = "dorisPassword".equals(key) ? "password" : key;
                    sec.put(targetKey, val);
                }
            }
        }
        return modified;
    }

    private static void normalizeLegacyClusterConnectionConfig(String typeCode, Map<String, Object> conn) {
        switch (typeCode) {
            case BuiltInComponentPlugins.TYPE_DORIS -> {
                if (!conn.containsKey("feHost") && conn.containsKey("host")) {
                    conn.put("feHost", conn.get("host"));
                }
                conn.remove("host");
                if (!conn.containsKey("username") || String.valueOf(conn.get("username")).isBlank()) {
                    Object userAlias = conn.remove("user");
                    conn.put("username", (userAlias != null && !String.valueOf(userAlias).isBlank())
                            ? String.valueOf(userAlias).trim()
                            : "root");
                }
                conn.putIfAbsent("queryPort", 9030);
                conn.putIfAbsent("feHttpPort", 8030);
                conn.putIfAbsent("beHttpPort", 8040);
            }
            case BuiltInComponentPlugins.TYPE_HBASE -> {
                if (!conn.containsKey("zkQuorum") && conn.containsKey("host")) {
                    conn.put("zkQuorum", conn.remove("host"));
                }
                conn.putIfAbsent("zkPort", 2181);
                conn.putIfAbsent("authMode", "SIMPLE");
            }
            case BuiltInComponentPlugins.TYPE_FLINK -> {
                conn.putIfAbsent("deploymentMode", "SESSION_REST");
            }
            case BuiltInComponentPlugins.TYPE_KAFKA -> {
                if (!conn.containsKey("bootstrapServers") && conn.containsKey("bootstrap")) {
                    conn.put("bootstrapServers", conn.remove("bootstrap"));
                }
                conn.putIfAbsent("securityProtocol", "PLAINTEXT");
            }
            default -> {
            }
        }
    }

    private static Map<String, Object> extractClusterConnectionFromDatasource(String clusterType,
                                                                              Map<String, Object> dsConn) {
        Map<String, Object> out = new LinkedHashMap<>();
        switch (clusterType) {
            case BuiltInComponentPlugins.TYPE_KAFKA -> {
                copyIfPresent(dsConn, out, "bootstrapServers", "bootstrapServers");
                copyIfPresent(dsConn, out, "securityProtocol", "securityProtocol");
                copyIfPresent(dsConn, out, "saslMechanism", "saslMechanism");
            }
            case BuiltInComponentPlugins.TYPE_HBASE -> {
                copyIfPresent(dsConn, out, "zkQuorum", "zkQuorum");
                if (!out.containsKey("zkQuorum")) {
                    copyIfPresent(dsConn, out, "host", "zkQuorum");
                }
                copyIfPresent(dsConn, out, "zkPort", "zkPort");
                copyIfPresent(dsConn, out, "znodeParent", "znodeParent");
            }
            case BuiltInComponentPlugins.TYPE_DORIS -> {
                copyIfPresent(dsConn, out, "feHost", "feHost");
                if (!out.containsKey("feHost")) {
                    copyIfPresent(dsConn, out, "host", "feHost");
                }
                copyIfPresent(dsConn, out, "queryPort", "queryPort");
                copyIfPresent(dsConn, out, "feHttpPort", "feHttpPort");
                copyIfPresent(dsConn, out, "beHttpPort", "beHttpPort");
                copyIfPresent(dsConn, out, "database", "database");
                copyIfPresent(dsConn, out, "username", "username");
                if (!out.containsKey("username")) {
                    copyIfPresent(dsConn, out, "user", "username");
                }
            }
            default -> out.putAll(dsConn);
        }
        return out;
    }

    private static boolean endpointsMatch(String clusterType,
                                          Map<String, Object> clusterConn,
                                          Map<String, Object> dsConn) {
        return switch (clusterType) {
            case BuiltInComponentPlugins.TYPE_KAFKA -> {
                String cBoot = stringVal(clusterConn, "bootstrapServers");
                String dBoot = stringVal(dsConn, "bootstrapServers");
                yield cBoot != null && dBoot != null && cBoot.equalsIgnoreCase(dBoot);
            }
            case BuiltInComponentPlugins.TYPE_HBASE -> {
                String cZk = stringVal(clusterConn, "zkQuorum");
                String dZk = stringVal(dsConn, "zkQuorum");
                if (dZk == null) {
                    dZk = stringVal(dsConn, "host");
                }
                int cPort = intVal(clusterConn, "zkPort", 2181);
                int dPort = intVal(dsConn, "zkPort", 2181);
                yield cZk != null && dZk != null && cZk.equalsIgnoreCase(dZk) && cPort == dPort;
            }
            case BuiltInComponentPlugins.TYPE_DORIS -> {
                String cHost = stringVal(clusterConn, "feHost");
                String dHost = stringVal(dsConn, "feHost");
                if (dHost == null) {
                    dHost = stringVal(dsConn, "host");
                }
                int cPort = intVal(clusterConn, "queryPort", 9030);
                int dPort = intVal(dsConn, "queryPort", 9030);
                yield cHost != null && dHost != null && cHost.equalsIgnoreCase(dHost) && cPort == dPort;
            }
            default -> false;
        };
    }

    private String resolveDatasourceTableName(DatasourceRow ds, Map<String, Object> conn) {
        if (ds.tableName() != null && !ds.tableName().isBlank()) {
            return ds.tableName().trim();
        }
        String fromConn = stringVal(conn, "tableName");
        if (fromConn == null) {
            fromConn = stringVal(conn, "table");
        }
        if (fromConn == null) {
            fromConn = stringVal(conn, "topic");
        }
        if (fromConn != null && !fromConn.isBlank()) {
            return fromConn;
        }
        Map<String, Object> schema = readMap(ds.schemaMetadata());
        return stringVal(schema, "tableName");
    }

    private static String mapDatasourceTypeToClusterType(String datasourceType) {
        if (datasourceType == null) {
            return "CUSTOM";
        }
        String upper = datasourceType.trim().toUpperCase(Locale.ROOT);
        if (upper.startsWith("KAFKA")) {
            return BuiltInComponentPlugins.TYPE_KAFKA;
        }
        if (upper.startsWith("HBASE")) {
            return BuiltInComponentPlugins.TYPE_HBASE;
        }
        if (upper.startsWith("DORIS")) {
            return BuiltInComponentPlugins.TYPE_DORIS;
        }
        return upper;
    }

    private static String resolveLegacyDeploymentMode(String typeCode, Map<String, Object> conn) {
        String explicit = stringVal(conn, "deploymentMode");
        if (explicit != null) {
            return explicit.toUpperCase(Locale.ROOT);
        }
        return switch (typeCode) {
            case BuiltInComponentPlugins.TYPE_FLINK -> "SESSION_REST";
            case BuiltInComponentPlugins.TYPE_HBASE -> "STANDALONE";
            default -> "EXTERNAL_CLUSTER";
        };
    }

    private static void copyIfPresent(Map<String, Object> src, Map<String, Object> dst, String srcKey, String dstKey) {
        Object val = src.get(srcKey);
        if (val != null && !String.valueOf(val).isBlank()) {
            dst.put(dstKey, val);
        }
    }

    private static String stripTrailingSlash(String url) {
        String s = url.trim();
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    private static String stringVal(Map<String, Object> map, String key) {
        if (map == null) {
            return null;
        }
        Object val = map.get(key);
        if (val == null) {
            return null;
        }
        String s = String.valueOf(val).trim();
        return s.isEmpty() ? null : s;
    }

    private static int intVal(Map<String, Object> map, String key, int defaultValue) {
        if (map == null) {
            return defaultValue;
        }
        Object val = map.get(key);
        if (val instanceof Number n) {
            return n.intValue();
        }
        if (val != null) {
            try {
                return Integer.parseInt(String.valueOf(val).trim());
            } catch (NumberFormatException ignored) {
                return defaultValue;
            }
        }
        return defaultValue;
    }

    private String writeJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed serializing upgrade backfill JSON", ex);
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
            throw new IllegalStateException("Invalid stored upgrade configuration");
        }
    }
}
