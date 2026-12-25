package com.bdp.cluster;

import com.bdp.cluster.connectivity.ClusterPhysicalProber;
import com.bdp.cluster.context.EnvironmentContextResolver;
import com.bdp.cluster.dto.ClusterProbeResponse;
import com.bdp.cluster.dto.ClusterRequest;
import com.bdp.cluster.dto.ClusterResponse;
import com.bdp.cluster.dto.EnvironmentRequest;
import com.bdp.cluster.dto.EnvironmentResponse;
import com.bdp.cluster.dto.ResolvedClusterConfig;
import com.bdp.cluster.entity.BdpClusterEntity;
import com.bdp.cluster.entity.BdpStorageCoordinateLockEntity;
import com.bdp.cluster.plugin.BuiltInComponentPlugins;
import com.bdp.cluster.plugin.PluginCapabilities;
import com.bdp.cluster.repository.BdpClusterRepository;
import com.bdp.cluster.repository.BdpStorageCoordinateLockRepository;
import com.bdp.cluster.service.ClusterService;
import com.bdp.cluster.service.EnvironmentService;
import com.bdp.cluster.service.StorageCoordinateLockService;
import com.bdp.common.exception.BdpException;
import com.bdp.common.spi.ops.ComponentHealthReport;
import com.bdp.common.spi.ops.ComponentOpsProvider;
import com.bdp.common.spi.ops.ComponentOpsRegistry;
import com.bdp.common.spi.plugin.BdpComponentPlugin;
import com.bdp.common.spi.plugin.ComponentPluginDescriptor;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(
        classes = {ClusterTestApplication.class, ClusterRegistryIntegrationTest.ProberTestConfig.class},
        properties = {
                "spring.jpa.hibernate.ddl-auto=validate",
                "bdp.security.dev-mode=false",
                "bdp.security.master-key=0123456789abcdef0123456789abcdef",
                "bdp.upgrade.runner.enabled=false"
        }
)
@AutoConfigureMockMvc
class ClusterRegistryIntegrationTest {

    @TestConfiguration
    static class ProberTestConfig {
        @Bean
        @Primary
        ProgrammableProber programmableProber(ComponentOpsRegistry opsRegistry) {
            return new ProgrammableProber(opsRegistry);
        }
    }

    static class ProgrammableProber implements ClusterPhysicalProber {
        private final ComponentOpsRegistry opsRegistry;
        private final Map<String, BiFunction<Map<String, Object>, Map<String, Object>, ProbeOutcome>> handlers =
                new ConcurrentHashMap<>();

        ProgrammableProber(ComponentOpsRegistry opsRegistry) {
            this.opsRegistry = opsRegistry;
        }

        void whenCluster(String clusterCode, BiFunction<Map<String, Object>, Map<String, Object>, ProbeOutcome> fn) {
            handlers.put(clusterCode, fn);
        }

        void clear() {
            handlers.clear();
        }

        @Override
        public ProbeOutcome probe(String clusterCode,
                                  String clusterType,
                                  int configVersion,
                                  Map<String, Object> connectionConfig,
                                  Map<String, Object> secretConfig) {
            BiFunction<Map<String, Object>, Map<String, Object>, ProbeOutcome> fn = handlers.get(clusterCode);
            if (fn != null) {
                return fn.apply(connectionConfig, secretConfig);
            }
            Optional<ComponentOpsProvider> opsOpt = opsRegistry.getProvider(clusterType);
            if (opsOpt.isPresent()) {
                ComponentHealthReport rep = opsOpt.get().checkHealth(
                        new com.bdp.common.spi.ops.ComponentInstanceSpec(
                                clusterCode, clusterType, clusterCode, null, configVersion, connectionConfig, secretConfig));
                boolean up = "UP".equalsIgnoreCase(rep.getStatus()) || "DEGRADED".equalsIgnoreCase(rep.getStatus());
                return new ProbeOutcome(
                        up,
                        rep.getStatus(),
                        rep.getPhysicalClusterId(),
                        rep.getVersion(),
                        rep.getMessage(),
                        rep.getLatencyMs(),
                        rep.getMetrics()
                );
            }
            return new ProbeOutcome(false, "DOWN", null, null, "No mock outcome configured for " + clusterCode, 5L, Map.of());
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private EnvironmentService environmentService;

    @Autowired
    private ClusterService clusterService;

    @Autowired
    private StorageCoordinateLockService coordinateLockService;

    @Autowired
    private BdpClusterRepository clusterRepository;

    @Autowired
    private BdpStorageCoordinateLockRepository lockRepository;

    @Autowired
    private ProgrammableProber prober;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void resetMocks() {
        prober.clear();
    }

    @Test
    void unprobedClusterStaysPendingVerificationAndRejectsActiveActivationWith409() throws Exception {
        // Coordinate lock service strictly rejects null/blank physicalClusterId with 409
        BdpException missingPid = assertThrows(BdpException.class, () ->
                coordinateLockService.buildCoordinateKey("DORIS", "   ", "bdp_demo", "feat_tbl"));
        assertEquals("PHYSICAL_CLUSTER_ID_REQUIRED", missingPid.getErrorCode());
        assertEquals(409, missingPid.getHttpStatus());

        // Missing X-BDP-Environment header on POST /api/v1/clusters -> 400 MISSING_ENV_HEADER
        ClusterRequest createReq = new ClusterRequest();
        createReq.setClusterCode("kafka-unprobed-1");
        createReq.setClusterName("Unprobed Kafka");
        createReq.setClusterType("KAFKA");
        createReq.setConnectionConfig(Map.of("bootstrapServers", "10.0.0.11:9092"));
        createReq.setVerifyNow(false);

        mockMvc.perform(post("/api/v1/clusters")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(createReq)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MISSING_ENV_HEADER"));

        // Valid creation with verifyNow=false stays PENDING_VERIFICATION with null physicalClusterId
        MvcResult createdRes = mockMvc.perform(post("/api/v1/clusters")
                        .header(EnvironmentContextResolver.HEADER_NAME, "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(createReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(BdpClusterEntity.STATUS_PENDING_VERIFICATION))
                .andExpect(jsonPath("$.data.physicalClusterId").isEmpty())
                .andReturn();

        Long clusterId = objectMapper.readTree(createdRes.getResponse().getContentAsString())
                .path("data").path("id").asLong();

        // Attempting to transition unverified cluster to ACTIVE via PUT -> 409 CLUSTER_VERIFICATION_REQUIRED
        ClusterRequest activateReq = new ClusterRequest();
        activateReq.setStatus("ACTIVE");
        activateReq.setVerifyNow(false);

        mockMvc.perform(put("/api/v1/clusters/" + clusterId)
                        .header(EnvironmentContextResolver.HEADER_NAME, "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(activateReq)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CLUSTER_VERIFICATION_REQUIRED"));

        // requireActiveVerifiedCluster also blocks job/datasource binding with 409
        Long defaultEnvId = environmentService.getByCode("default").getId();
        BdpException bindDenied = assertThrows(BdpException.class, () ->
                clusterService.requireActiveVerifiedCluster(defaultEnvId, clusterId));
        assertEquals("CLUSTER_VERIFICATION_REQUIRED", bindDenied.getErrorCode());
        assertEquals(409, bindDenied.getHttpStatus());
    }

    @Test
    void endpointUpdateCausingCrossEnvStorageCollisionReturns409AndAtomicallyRollsBackEverything() throws Exception {
        EnvironmentResponse env1 = createEnvIfAbsent("env_atomic_1", "Atomic Env 1");
        EnvironmentResponse env2 = createEnvIfAbsent("env_atomic_2", "Atomic Env 2");

        prober.whenCluster("doris-env1", (conn, sec) -> {
            String host = String.valueOf(conn.get("feHost"));
            if ("10.1.0.10".equals(host)) {
                return new ClusterPhysicalProber.ProbeOutcome(
                        true, "UP", "doris-physical-alpha", "4.2.0", "OK", 8L, Map.of());
            }
            // Endpoint 10.2.0.20 points to the SAME physical Doris cluster as env2!
            return new ClusterPhysicalProber.ProbeOutcome(
                    true, "UP", "doris-physical-beta", "4.2.0", "OK", 8L, Map.of());
        });
        prober.whenCluster("doris-env2", (conn, sec) ->
                new ClusterPhysicalProber.ProbeOutcome(
                        true, "UP", "doris-physical-beta", "4.2.0", "OK", 8L, Map.of()));

        // 1. Create & verify doris-env1 (physicalClusterId = doris-physical-alpha) and doris-env2 (doris-physical-beta)
        ClusterRequest c1Req = new ClusterRequest();
        c1Req.setClusterCode("doris-env1");
        c1Req.setClusterName("Doris Env1");
        c1Req.setClusterType("DORIS");
        c1Req.setConnectionConfig(Map.of("feHost", "10.1.0.10", "queryPort", 9030, "username", "root"));
        c1Req.setSecretConfig(Map.of("password", "env1Pass"));
        c1Req.setVerifyNow(true);
        ClusterResponse c1 = clusterService.createCluster(env1.getId(), c1Req);
        assertEquals("ACTIVE", c1.getStatus());
        assertEquals("doris-physical-alpha", c1.getPhysicalClusterId());

        ClusterRequest c2Req = new ClusterRequest();
        c2Req.setClusterCode("doris-env2");
        c2Req.setClusterName("Doris Env2");
        c2Req.setClusterType("DORIS");
        c2Req.setConnectionConfig(Map.of("feHost", "10.2.0.20", "queryPort", 9030, "username", "root"));
        c2Req.setSecretConfig(Map.of("password", "env2Pass"));
        c2Req.setVerifyNow(true);
        ClusterResponse c2 = clusterService.createCluster(env2.getId(), c2Req);
        assertEquals("ACTIVE", c2.getStatus());
        assertEquals("doris-physical-beta", c2.getPhysicalClusterId());

        // 2. Bind same logical table (bdp_demo.rt_user_feat) in env1 (on alpha) and env2 (on beta)
        Long ds1Id = insertBoundDatasource(env1.getId(), c1.getId(), "ds_doris_feat", "DORIS_SINK",
                "{\"feHost\":\"10.1.0.10\",\"database\":\"bdp_demo\",\"tableName\":\"rt_user_feat\"}", "rt_user_feat");
        String lockKeyAlpha = coordinateLockService.buildCoordinateKey(
                "DORIS", "doris-physical-alpha", "bdp_demo", "rt_user_feat");
        coordinateLockService.acquireOrVerifyLock(lockKeyAlpha, env1.getId(), c1.getId(), ds1Id);

        Long ds2Id = insertBoundDatasource(env2.getId(), c2.getId(), "ds_doris_feat", "DORIS_SINK",
                "{\"feHost\":\"10.2.0.20\",\"database\":\"bdp_demo\",\"tableName\":\"rt_user_feat\"}", "rt_user_feat");
        String lockKeyBeta = coordinateLockService.buildCoordinateKey(
                "DORIS", "doris-physical-beta", "bdp_demo", "rt_user_feat");
        coordinateLockService.acquireOrVerifyLock(lockKeyBeta, env2.getId(), c2.getId(), ds2Id);

        // 3. Attempt PUT /api/v1/clusters/{c1.id} repointing env1's Doris cluster to 10.2.0.20 (doris-physical-beta)!
        ClusterRequest collidingUpdate = new ClusterRequest();
        collidingUpdate.setConnectionConfig(Map.of("feHost", "10.2.0.20", "queryPort", 9030, "username", "root"));
        collidingUpdate.setSecretConfig(Map.of("password", "******"));

        mockMvc.perform(put("/api/v1/clusters/" + c1.getId())
                        .header(EnvironmentContextResolver.HEADER_NAME, env1.getEnvCode())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(collidingUpdate)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CROSS_ENV_STORAGE_COLLISION"));

        // 4. Verify 100% atomic rollback of env1's cluster endpoint, configVersion, physicalClusterId, and original lock!
        ClusterResponse afterRollback = clusterService.getCluster(env1.getId(), c1.getId());
        assertEquals("10.1.0.10", afterRollback.getConnectionConfig().get("feHost"),
                "feHost must roll back to original 10.1.0.10");
        assertEquals(1, afterRollback.getConfigVersion(),
                "configVersion must roll back to 1");
        assertEquals("doris-physical-alpha", afterRollback.getPhysicalClusterId(),
                "physicalClusterId must roll back to doris-physical-alpha");
        assertEquals("ACTIVE", afterRollback.getStatus());

        Optional<BdpStorageCoordinateLockEntity> intactAlphaLock = lockRepository.findById(lockKeyAlpha);
        assertTrue(intactAlphaLock.isPresent(), "Original coordinate lock on alpha must remain intact after rollback");
        assertEquals(env1.getId(), intactAlphaLock.get().getEnvironmentId());
        assertEquals(ds1Id, intactAlphaLock.get().getDatasourceId());

        Optional<BdpStorageCoordinateLockEntity> intactBetaLock = lockRepository.findById(lockKeyBeta);
        assertTrue(intactBetaLock.isPresent());
        assertEquals(env2.getId(), intactBetaLock.get().getEnvironmentId());

        // Also verify delete protection (409 CLUSTER_IN_USE) while ds1 is bound
        mockMvc.perform(delete("/api/v1/clusters/" + c1.getId())
                        .header(EnvironmentContextResolver.HEADER_NAME, env1.getEnvCode()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CLUSTER_IN_USE"));
    }

    @Test
    void backgroundProbeDriftCollisionFencesClusterAndRevokesActiveServiceIdentities() {
        EnvironmentResponse driftEnvA = createEnvIfAbsent("env_drift_a", "Drift Env A");
        EnvironmentResponse driftEnvB = createEnvIfAbsent("env_drift_b", "Drift Env B");

        AtomicStringHolder remoteHbaseIdForEnvA = new AtomicStringHolder("hbase-uuid-111");
        prober.whenCluster("hbase-drift-a", (conn, sec) ->
                new ClusterPhysicalProber.ProbeOutcome(
                        true, "UP", remoteHbaseIdForEnvA.value, "3.0.1", "OK", 6L, Map.of()));
        prober.whenCluster("hbase-drift-b", (conn, sec) ->
                new ClusterPhysicalProber.ProbeOutcome(
                        true, "UP", "hbase-uuid-222", "3.0.1", "OK", 6L, Map.of()));

        ClusterRequest reqA = new ClusterRequest();
        reqA.setClusterCode("hbase-drift-a");
        reqA.setClusterName("HBase Drift A");
        reqA.setClusterType("HBASE");
        reqA.setConnectionConfig(Map.of("zkQuorum", "zk-a.local", "zkPort", 2181));
        reqA.setVerifyNow(true);
        ClusterResponse clusterA = clusterService.createCluster(driftEnvA.getId(), reqA);

        ClusterRequest reqB = new ClusterRequest();
        reqB.setClusterCode("hbase-drift-b");
        reqB.setClusterName("HBase Drift B");
        reqB.setClusterType("HBASE");
        reqB.setConnectionConfig(Map.of("zkQuorum", "zk-b.local", "zkPort", 2181));
        reqB.setVerifyNow(true);
        ClusterResponse clusterB = clusterService.createCluster(driftEnvB.getId(), reqB);

        Long dsA = insertBoundDatasource(driftEnvA.getId(), clusterA.getId(), "hbase_sink_a", "HBASE_SINK",
                "{\"zkQuorum\":\"zk-a.local\",\"tableName\":\"rt_feat\"}", "rt_feat");
        coordinateLockService.acquireOrVerifyLock(
                coordinateLockService.buildCoordinateKey("HBASE", "hbase-uuid-111", "default", "rt_feat"),
                driftEnvA.getId(), clusterA.getId(), dsA);

        Long dsB = insertBoundDatasource(driftEnvB.getId(), clusterB.getId(), "hbase_sink_b", "HBASE_SINK",
                "{\"zkQuorum\":\"zk-b.local\",\"tableName\":\"rt_feat\"}", "rt_feat");
        coordinateLockService.acquireOrVerifyLock(
                coordinateLockService.buildCoordinateKey("HBASE", "hbase-uuid-222", "default", "rt_feat"),
                driftEnvB.getId(), clusterB.getId(), dsB);

        // Issue an ACTIVE Flink attempt service token in driftEnvA
        jdbcTemplate.update(
                "INSERT INTO bdp_service_identity (token_id, token_hash, identity_type, environment_id, status) "
                        + "VALUES ('tok_drift_a_1', 'sha256_hash_drift_a_1', 'FLINK_ATTEMPT', ?, 'ACTIVE')",
                driftEnvA.getId()
        );

        // Simulate external DNS/VIP drift: hbase-drift-a now resolves to physical cluster hbase-uuid-222!
        remoteHbaseIdForEnvA.value = "hbase-uuid-222";

        ClusterProbeResponse driftResp = clusterService.probeHealthOnly(clusterA.getId());
        assertTrue(driftResp.fencedCollision(), "Probe response must flag fencedCollision=true");
        assertEquals(BdpClusterEntity.STATUS_FENCED_COLLISION, driftResp.clusterStatus());
        assertEquals(1, driftResp.configVersion(), "Health probe must not increment configVersion");

        // Verify FENCED_COLLISION and token revocation were committed to DB
        BdpClusterEntity persisted = clusterRepository.findById(clusterA.getId()).orElseThrow();
        assertEquals(BdpClusterEntity.STATUS_FENCED_COLLISION, persisted.getStatus());

        Map<String, Object> tokenRow = jdbcTemplate.queryForMap(
                "SELECT status, revoked_at FROM bdp_service_identity WHERE token_id = 'tok_drift_a_1'"
        );
        assertEquals("REVOKED", tokenRow.get("status"));
        assertNotNull(tokenRow.get("revoked_at"), "revoked_at timestamp must be populated on fencing");
    }

    @Test
    void healthProbeDoesNotIncrementConfigVersionWhileSecretAndConnectionUpdatesIncrementAndPreserveMaskedSecrets() throws Exception {
        EnvironmentResponse env = createEnvIfAbsent("env_ver_sep", "Version Separation Env");
        prober.whenCluster("doris-ver-1", (conn, sec) ->
                new ClusterPhysicalProber.ProbeOutcome(
                        true, "UP", "doris-ver-phys-1", "4.2.0", "Healthy", 11L, Map.of("feCount", 3)));

        ClusterRequest createReq = new ClusterRequest();
        createReq.setClusterCode("doris-ver-1");
        createReq.setClusterName("Doris Versioned");
        createReq.setClusterType("DORIS");
        createReq.setConnectionConfig(Map.of("feHost", "10.9.0.1", "queryPort", 9030, "username", "doris_user"));
        createReq.setSecretConfig(Map.of("password", "InitialDorisSecret#1"));
        createReq.setVerifyNow(true);

        ClusterResponse created = clusterService.createCluster(env.getId(), createReq);
        assertEquals(1, created.getConfigVersion());
        assertEquals("******", created.getSecretConfig().get("password"));
        assertEquals(Set.of("password"), created.getSecretKeys());

        // Raw DB column must hold AES-256-GCM v1: ciphertext, never plaintext!
        BdpClusterEntity rawEntity = clusterRepository.findById(created.getId()).orElseThrow();
        assertTrue(rawEntity.getSecretConfig().startsWith("v1:"));
        assertFalse(rawEntity.getSecretConfig().contains("InitialDorisSecret#1"));

        // Run 2 health probes via REST & service -> configVersion MUST remain 1!
        mockMvc.perform(post("/api/v1/clusters/" + created.getId() + "/test-connection")
                        .header(EnvironmentContextResolver.HEADER_NAME, env.getEnvCode()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.configVersion").value(1))
                .andExpect(jsonPath("$.data.healthStatus").value("UP"));

        ClusterProbeResponse health2 = clusterService.probeHealthOnly(created.getId());
        assertEquals(1, health2.configVersion());
        ClusterResponse afterProbes = clusterService.getCluster(env.getId(), created.getId());
        assertEquals(1, afterProbes.getConfigVersion());
        assertNotNull(afterProbes.getLastHealth());
        assertEquals(3, ((Number) ((Map<?, ?>) afterProbes.getLastHealth().get("metrics")).get("feCount")).intValue());

        // Update connectionConfig while sending masked "******" in secretConfig -> configVersion bumps to 2 & preserves password!
        ClusterRequest connUpdate = new ClusterRequest();
        connUpdate.setConnectionConfig(Map.of(
                "feHost", "10.9.0.1",
                "queryPort", 9030,
                "feHttpPort", 18030,
                "username", "doris_user"
        ));
        connUpdate.setSecretConfig(Map.of("password", "******"));

        ClusterResponse updatedV2 = clusterService.updateCluster(env.getId(), created.getId(), connUpdate);
        assertEquals(2, updatedV2.getConfigVersion());
        assertEquals("******", updatedV2.getSecretConfig().get("password"));

        ResolvedClusterConfig decryptedV2 = clusterService.resolveDecryptedCluster(created.getId());
        assertEquals("InitialDorisSecret#1", decryptedV2.secretConfig().get("password"),
                "Sending '******' on update must preserve the original encrypted secret");

        // Rotate secret password -> configVersion bumps to 3
        ClusterRequest secretRotate = new ClusterRequest();
        secretRotate.setSecretConfig(Map.of("password", "RotatedDorisSecret#2"));
        ClusterResponse updatedV3 = clusterService.updateCluster(env.getId(), created.getId(), secretRotate);
        assertEquals(3, updatedV3.getConfigVersion());
        assertEquals("******", updatedV3.getSecretConfig().get("password"));
        assertEquals("RotatedDorisSecret#2",
                clusterService.resolveDecryptedCluster(created.getId()).secretConfig().get("password"));
    }

    @Test
    void customStarrocksPluginWorksEndToEndForDiscoveryAndHealthProbeWhileRejectingUnregisteredDorisSinkCapability() throws Exception {
        ComponentPluginDescriptor starrocksDesc = ComponentPluginDescriptor.builder()
                .typeCode("STARROCKS")
                .displayName("StarRocks OLAP")
                .category("OLAP")
                .defaultVersion("3.3.0")
                .experimental(true)
                .capabilities(Set.of(PluginCapabilities.OPS_HEALTH))
                .supportedDeploymentModes(List.of("EXTERNAL_CLUSTER"))
                .connectionSchema(Map.of(
                        "type", "object",
                        "required", List.of("feHttpUrl"),
                        "properties", Map.of(
                                "feHttpUrl", Map.of("type", "string", "minLength", 5),
                                "queryPort", Map.of("type", "integer", "minimum", 1, "maximum", 65535)
                        )
                ))
                .secretSchema(Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "password", Map.of("type", "string")
                        )
                ))
                .build();

        ComponentOpsProvider starrocksOps = new ComponentOpsProvider() {
            @Override
            public String supportedTypeCode() {
                return "STARROCKS";
            }

            @Override
            public ComponentHealthReport checkHealth(com.bdp.common.spi.ops.ComponentInstanceSpec spec) {
                ComponentHealthReport report = new ComponentHealthReport();
                report.setInstanceCode(spec.getInstanceCode());
                report.setComponentType("STARROCKS");
                report.setDisplayName(spec.getDisplayName());
                report.setVersion("3.3.4");
                report.setStatus("UP");
                report.setLatencyMs(4L);
                report.setPhysicalClusterId("starrocks-cluster-9901");
                report.setMessage("StarRocks FE healthy");
                report.setMetrics(Map.of("aliveBeNodes", 4, "feHttpUrl", spec.getStringEndpoint("feHttpUrl", "")));
                return report;
            }
        };

        clusterService.registerPlugin(new BdpComponentPlugin() {
            @Override
            public String typeCode() {
                return "STARROCKS";
            }

            @Override
            public ComponentPluginDescriptor descriptor() {
                return starrocksDesc;
            }

            @Override
            public Optional<ComponentOpsProvider> createOpsProvider() {
                return Optional.of(starrocksOps);
            }
        });

        // 1. Verify /api/v1/cluster-plugins lists built-in plugins + STARROCKS
        MvcResult listPluginsRes = mockMvc.perform(get("/api/v1/cluster-plugins"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode pluginsArray = objectMapper.readTree(listPluginsRes.getResponse().getContentAsString()).path("data");
        boolean foundStarrocks = false;
        for (JsonNode item : pluginsArray) {
            if ("STARROCKS".equals(item.path("typeCode").asText())) {
                foundStarrocks = true;
                break;
            }
        }
        assertTrue(foundStarrocks, "/api/v1/cluster-plugins must expose dynamically registered STARROCKS plugin");

        mockMvc.perform(get("/api/v1/cluster-plugins/STARROCKS"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.typeCode").value("STARROCKS"))
                .andExpect(jsonPath("$.data.category").value("OLAP"));

        // 2. Schema validation rejects missing required 'feHttpUrl' with HTTP 400 PLUGIN_SCHEMA_VALIDATION_FAILED
        ClusterRequest invalidSr = new ClusterRequest();
        invalidSr.setClusterCode("sr-invalid-1");
        invalidSr.setClusterName("Invalid StarRocks");
        invalidSr.setClusterType("STARROCKS");
        invalidSr.setConnectionConfig(Map.of("queryPort", 9030));

        mockMvc.perform(post("/api/v1/clusters")
                        .header(EnvironmentContextResolver.HEADER_NAME, "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalidSr)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PLUGIN_SCHEMA_VALIDATION_FAILED"));

        // 3. Valid STARROCKS cluster creation + live ComponentOpsProvider health check works end-to-end!
        ClusterRequest validSr = new ClusterRequest();
        validSr.setClusterCode("sr-analytics-1");
        validSr.setClusterName("StarRocks Analytics 1");
        validSr.setClusterType("STARROCKS");
        validSr.setConnectionConfig(Map.of("feHttpUrl", "http://sr-fe.bdp.local:8030", "queryPort", 9030));
        validSr.setSecretConfig(Map.of("password", "srSecretPw"));
        validSr.setVerifyNow(true);

        MvcResult createdSrRes = mockMvc.perform(post("/api/v1/clusters")
                        .header(EnvironmentContextResolver.HEADER_NAME, "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validSr)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.clusterType").value("STARROCKS"))
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andExpect(jsonPath("$.data.healthStatus").value("UP"))
                .andExpect(jsonPath("$.data.physicalClusterId").value("starrocks-cluster-9901"))
                .andExpect(jsonPath("$.data.version").value("3.3.4"))
                .andExpect(jsonPath("$.data.secretConfig.password").value("******"))
                .andReturn();

        Long srClusterId = objectMapper.readTree(createdSrRes.getResponse().getContentAsString())
                .path("data").path("id").asLong();

        // 4. OPS_HEALTH capability succeeds, while DORIS_SINK capability is strictly rejected with HTTP 400!
        assertNotNull(clusterService.requirePluginCapability(srClusterId, PluginCapabilities.OPS_HEALTH));
        BdpException capEx = assertThrows(BdpException.class, () ->
                clusterService.requirePluginCapability(srClusterId, PluginCapabilities.DORIS_SINK));
        assertEquals("UNSUPPORTED_PLUGIN_CAPABILITY", capEx.getErrorCode());
        assertEquals(400, capEx.getHttpStatus());
    }

    @Test
    void enforcesEnvironmentHeaderMismatchCrossEnvIsolationAndUniqueDefaultClusters() throws Exception {
        EnvironmentResponse envX = createEnvIfAbsent("env_iso_x", "Isolation X");
        EnvironmentResponse envY = createEnvIfAbsent("env_iso_y", "Isolation Y");

        // Header vs Query mismatch on GET -> 400 ENV_CONTEXT_MISMATCH
        mockMvc.perform(get("/api/v1/clusters")
                        .header(EnvironmentContextResolver.HEADER_NAME, envX.getEnvCode())
                        .param("environment", envY.getEnvCode()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("ENV_CONTEXT_MISMATCH"));

        // Create two KAFKA clusters in envX -> unique defaultCluster per (environmentId, clusterType)
        ClusterRequest k1 = new ClusterRequest();
        k1.setClusterCode("kafka-x-1");
        k1.setClusterName("Kafka X1");
        k1.setClusterType(BuiltInComponentPlugins.TYPE_KAFKA);
        k1.setConnectionConfig(Map.of("bootstrapServers", "10.10.0.1:9092"));
        k1.setDefaultCluster(true);
        ClusterResponse r1 = clusterService.createCluster(envX.getId(), k1);
        assertTrue(r1.isDefaultCluster());

        ClusterRequest k2 = new ClusterRequest();
        k2.setClusterCode("kafka-x-2");
        k2.setClusterName("Kafka X2");
        k2.setClusterType(BuiltInComponentPlugins.TYPE_KAFKA);
        k2.setConnectionConfig(Map.of("bootstrapServers", "10.10.0.2:9092"));
        k2.setDefaultCluster(true);
        ClusterResponse r2 = clusterService.createCluster(envX.getId(), k2);
        assertTrue(r2.isDefaultCluster());
        assertFalse(clusterService.getCluster(envX.getId(), r1.getId()).isDefaultCluster(),
                "Promoting kafka-x-2 to default must clear defaultCluster on kafka-x-1");

        // Reading envX cluster while passing X-BDP-Environment: env_iso_y -> 400 CROSS_ENV_REFERENCE_DENIED
        mockMvc.perform(get("/api/v1/clusters/" + r2.getId())
                        .header(EnvironmentContextResolver.HEADER_NAME, envY.getEnvCode()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CROSS_ENV_REFERENCE_DENIED"));
    }

    private EnvironmentResponse createEnvIfAbsent(String code, String name) {
        try {
            return environmentService.getByCode(code);
        } catch (BdpException notFound) {
            EnvironmentRequest req = new EnvironmentRequest();
            req.setEnvCode(code);
            req.setEnvName(name);
            req.setDefaultEnv(false);
            return environmentService.create(req);
        }
    }

    private Long insertBoundDatasource(Long envId,
                                       Long clusterId,
                                       String code,
                                       String type,
                                       String connJson,
                                       String tableName) {
        jdbcTemplate.update(
                "INSERT INTO bdp_datasource (environment_id, cluster_id, datasource_code, datasource_name, datasource_type, connection_config, table_name, physical_verified, version, status) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, 1, 1, 'ACTIVE')",
                envId, clusterId, code, code, type, connJson, tableName
        );
        return jdbcTemplate.queryForObject(
                "SELECT id FROM bdp_datasource WHERE environment_id = ? AND datasource_code = ?",
                Long.class,
                envId, code
        );
    }

    private static final class AtomicStringHolder {
        volatile String value;

        AtomicStringHolder(String value) {
            this.value = value;
        }
    }

    private static ClusterRequest kafkaRequest(String code) {
        ClusterRequest request = new ClusterRequest();
        request.setClusterCode(code);
        request.setClusterName(code);
        request.setClusterType("KAFKA");
        request.setConnectionConfig(Map.of("bootstrapServers", "broker:9092"));
        return request;
    }

    @Test
    void disabledEndpointCannotReuseOldVerificationAndPublicSecretsAreRejected() {
        Long env = createEnvIfAbsent("invalidated", "Endpoint identity").getId();
        ClusterRequest req = kafkaRequest("disabled-endpoint");
        req.setConnectionConfig(Map.of("bootstrapServers", "broker:9092", "saslPassword", "never-public"));
        BdpException leaked = assertThrows(BdpException.class, () -> clusterService.createCluster(env, req));
        assertEquals("PLUGIN_SCHEMA_VALIDATION_FAILED", leaked.getErrorCode());
        assertFalse(leaked.getMessage().contains("never-public"));
        assertFalse(clusterRepository.existsByClusterCode("disabled-endpoint"));
        req.setConnectionConfig(Map.of("bootstrapServers", "old:9092"));
        req.setStatus("DISABLED");
        req.setVerifyNow(true);
        prober.whenCluster("disabled-endpoint", (conn, sec) ->
                new ClusterPhysicalProber.ProbeOutcome(true, "UP", "old-id", null, "OK", 1, Map.of()));
        ClusterResponse created = clusterService.createCluster(env, req);
        assertEquals("old-id", created.getPhysicalClusterId());
        ClusterRequest edit = new ClusterRequest();
        edit.setConnectionConfig(Map.of("bootstrapServers", "new:9092"));
        ClusterResponse pending = clusterService.updateCluster(env, created.getId(), edit);
        assertNull(pending.getPhysicalClusterId());
        assertEquals("PENDING_VERIFICATION", pending.getStatus());
        ClusterRequest activate = new ClusterRequest();
        activate.setStatus("ACTIVE");
        assertEquals(409, assertThrows(BdpException.class,
                () -> clusterService.updateCluster(env, created.getId(), activate)).getHttpStatus());
    }

    @Test
    void applicationRequiresConfirmationAndConfigurationAloneCannotVerifyEndpoint() {
        var schema = BuiltInComponentPlugins.flinkDescriptor().getConnectionSchema();
        var conn = new java.util.HashMap<String, Object>();
        conn.put("deploymentMode", "YARN_APPLICATION");
        conn.put("flinkHome", "/opt/flink");
        conn.put("jarUri", "hdfs:///runtime.jar");
        conn.put("yarnQueue", "default");
        Runnable validate = () -> com.bdp.common.spi.plugin.PluginJsonSchemaValidator.validateOrThrow(schema, conn);
        assertThrows(BdpException.class, validate::run);
        conn.put("providedConnectorsVerified", false);
        assertThrows(BdpException.class, validate::run);
        conn.put("providedConnectorsVerified", true);
        validate.run();
        var live = new com.bdp.cluster.connectivity.LiveClusterPhysicalProber(null, null, null,
                new com.bdp.cluster.connectivity.FlinkEndpointResolver(true), null, objectMapper);
        var outcome = live.probe("app", "FLINK", 1, conn, Map.of());
        assertFalse(outcome.reachable());
        assertNull(outcome.physicalClusterId());
        conn.put("deploymentMode", "KUBERNETES_APPLICATION");
        assertThrows(BdpException.class, validate::run);
    }

    @Test
    void verifiedApplicationPlatformsDoNotNeedSessionRest() throws Exception {
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/", exchange -> {
            String body = switch (exchange.getRequestURI().getPath()) {
                case "/ws/v1/cluster/info" -> """
                        {"clusterInfo":{"id":1234,"state":"STARTED","haState":"ACTIVE"}}
                        """;
                case "/api/v1/namespaces/bdp" -> """
                        {"kind":"Namespace","metadata":{"name":"bdp","uid":"a1-b2"},"status":{"phase":"Active"}}
                        """;
                default -> "{}";
            };
            if (exchange.getRequestHeaders().containsKey("Authorization")) body = "{}";
            byte[] response = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            var live = new com.bdp.cluster.connectivity.LiveClusterPhysicalProber(null, null, null,
                    new com.bdp.cluster.connectivity.FlinkEndpointResolver(true), null, objectMapper);
            var base = "http://127.0.0.1:" + server.getAddress().getPort();
            Map<String,Object> secret = Map.of("basicAuthUsername","session","basicAuthPassword","private");
            var yarn = live.probe("app", "FLINK", 1, Map.of("deploymentMode","YARN_APPLICATION",
                    "yarnResourceManagerUrl",base), secret);
            assertTrue(yarn.reachable());
            assertEquals("yarn-1234", yarn.physicalClusterId());
            var k8s = live.probe("app", "FLINK", 1, Map.of("deploymentMode","KUBERNETES_APPLICATION",
                    "k8sNamespace","bdp","k8sApiUrl",base), secret);
            assertEquals("k8s-namespace-a1-b2", k8s.physicalClusterId());
            assertFalse(live.probe("app","FLINK",1,Map.of("deploymentMode","KUBERNETES_APPLICATION",
                    "k8sNamespace","missing","k8sApiUrl",base),secret).reachable());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void firstActiveAndOnlyActiveStayDefaultEvenWhenExplicitlyUnchecked() {
        Long env = createEnvIfAbsent("required_default","Required").getId();
        var edit = new ClusterRequest();
        edit.setDefaultCluster(false);
        for (String code : List.of("first-required","next-required")) {
            prober.whenCluster(code, (conn,sec) ->
                    new ClusterPhysicalProber.ProbeOutcome(true,"UP",code,null,"OK",1,Map.of()));
            var req = kafkaRequest(code);
            req.setDefaultCluster(false);
            req.setVerifyNow(true);
            var saved = clusterService.createCluster(env,req);
            if (code.equals("first-required")) {
                assertTrue(saved.isDefaultCluster());
                assertTrue(clusterService.updateCluster(env,saved.getId(),edit).isDefaultCluster());
            } else {
                assertFalse(saved.isDefaultCluster());
                var first = clusterService.getClusterByCode(env,"first-required");
                assertFalse(clusterService.updateCluster(env,first.getId(),edit).isDefaultCluster());
                assertTrue(clusterService.getCluster(env,saved.getId()).isDefaultCluster());
            }
        }
    }

    @Test
    void verifiedDefaultsAreReplacedOnDisableAndDeletion() {
        Long env = createEnvIfAbsent("defaults_auto","Defaults").getId();
        var disabled = kafkaRequest("disabled-first");
        disabled.setStatus("DISABLED");
        assertFalse(clusterService.createCluster(env, disabled).isDefaultCluster());
        var ids = new java.util.ArrayList<Long>();
        for (String code : List.of("active-first", "active-next", "active-last")) {
            prober.whenCluster(code, (conn,sec) ->
                    new ClusterPhysicalProber.ProbeOutcome(true,"UP",code,null,"OK",1,Map.of()));
            var req = kafkaRequest(code);
            req.setVerifyNow(true);
            ids.add(clusterService.createCluster(env, req).getId());
        }
        assertTrue(clusterService.getCluster(env, ids.get(0)).isDefaultCluster());
        var disable = new ClusterRequest();
        disable.setStatus("DISABLED");
        clusterService.updateCluster(env, ids.get(0), disable);
        assertTrue(clusterService.getCluster(env, ids.get(1)).isDefaultCluster());
        clusterService.deleteCluster(env, ids.get(1));
        assertTrue(clusterService.getCluster(env, ids.get(2)).isDefaultCluster());
    }

    @Test
    void concurrentCreateAndSwitchKeepExactlyOneDefault() throws Exception {
        Long env = createEnvIfAbsent("default_race", "Default race").getId();
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var start = new java.util.concurrent.CyclicBarrier(2);
            var futures = new java.util.ArrayList<java.util.concurrent.Future<ClusterResponse>>();
            for (String code : List.of("race-left", "race-right")) {
                futures.add(pool.submit(() -> {
                    start.await(5, java.util.concurrent.TimeUnit.SECONDS);
                    return clusterService.createCluster(env, kafkaRequest(code));
                }));
            }
            var ids = List.of(futures.get(0).get().getId(), futures.get(1).get().getId());
            assertEquals(1, clusterRepository.findByEnvironmentIdAndClusterTypeAndDefaultClusterTrue(env, "KAFKA").size());
            futures.clear();
            for (Long id : ids) {
                futures.add(pool.submit(() -> {
                    ClusterRequest edit = new ClusterRequest();
                    edit.setDefaultCluster(true);
                    start.await(5, java.util.concurrent.TimeUnit.SECONDS);
                    return clusterService.updateCluster(env, id, edit);
                }));
            }
            for (var future : futures) {
                assertTrue(future.get().isDefaultCluster());
            }
            assertEquals(1, clusterRepository.findByEnvironmentIdAndClusterTypeAndDefaultClusterTrue(env, "KAFKA").size());
            assertThrows(org.springframework.dao.DataIntegrityViolationException.class,
                    () -> jdbcTemplate.update("UPDATE bdp_cluster SET is_default=1 WHERE environment_id=?", env));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void springAssemblyFailsOnBuiltInTypeCollision() {
        try (var context = new org.springframework.context.annotation.AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource(
                    "test", Map.of("bdp.security.dev-mode", true)));
            context.registerBean("duplicateKafka", BdpComponentPlugin.class, () -> BuiltInComponentPlugins.all().stream()
                    .filter(plugin -> "KAFKA".equals(plugin.typeCode())).findFirst().orElseThrow());
            context.register(com.bdp.cluster.config.ClusterModuleConfig.class);
            var conflict = assertThrows(org.springframework.beans.factory.BeanCreationException.class, context::refresh);
            assertInstanceOf(IllegalStateException.class, conflict.getMostSpecificCause());
            assertTrue(conflict.getMostSpecificCause().getMessage().contains("KAFKA"));
            assertTrue(conflict.getMostSpecificCause().getMessage().contains("BuiltInComponentPlugins"));
        }
    }

    @Test
    void multipleBindingsOnOneClusterMoveTogetherAndQueryFailureRollsBack() {
        Long env = createEnvIfAbsent("same_coord", "Multiple bindings").getId();
        var request = kafkaRequest("multi-binding");
        request.setVerifyNow(true);
        prober.whenCluster("multi-binding", (conn, sec) -> new ClusterPhysicalProber.ProbeOutcome(
                true, "UP", conn.get("bootstrapServers").equals("broker:9092") ? "original" : "moved",
                null, "OK", 1, Map.of()));
        Long id = clusterService.createCluster(env, request).getId();
        String key = "KAFKA::original::-::shared";
        for (String code : List.of("first_binding", "second_binding")) {
            Long ds = insertBoundDatasource(env, id, code, "KAFKA", "{}", "shared");
            coordinateLockService.acquireOrVerifyLock(key, env, id, ds);
            assertEquals(1, lockRepository.findByDatasourceId(ds).size());
        }
        var edit = new ClusterRequest();
        edit.setConnectionConfig(Map.of("bootstrapServers", "other:9092"));
        jdbcTemplate.execute("ALTER TABLE bdp_datasource RENAME TO unavailable_datasources");
        try {
            assertThrows(org.springframework.dao.DataAccessException.class, () -> clusterService.updateCluster(env, id, edit));
        } finally {
            jdbcTemplate.execute("ALTER TABLE unavailable_datasources RENAME TO bdp_datasource");
        }
        assertEquals("original", clusterService.getCluster(env, id).getPhysicalClusterId());
        assertTrue(lockRepository.existsById(key));
        clusterService.updateCluster(env, id, edit);
        assertFalse(lockRepository.existsById(key));
        assertEquals(2, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM bdp_storage_coordinate_ref WHERE coordinate_key='KAFKA::moved::-::shared'",
                Integer.class));
    }
}
