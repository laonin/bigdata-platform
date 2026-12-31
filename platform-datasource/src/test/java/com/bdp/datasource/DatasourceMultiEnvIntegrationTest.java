package com.bdp.datasource;

import com.bdp.cluster.connectivity.ClusterPhysicalProber;
import com.bdp.cluster.connectivity.DorisJdbcFactory;
import com.bdp.cluster.connectivity.HBaseConfigurationFactory;
import com.bdp.cluster.context.EnvironmentContextResolver;
import com.bdp.cluster.dto.ClusterRequest;
import com.bdp.cluster.dto.ClusterResponse;
import com.bdp.cluster.dto.EnvironmentRequest;
import com.bdp.cluster.dto.EnvironmentResponse;
import com.bdp.cluster.entity.BdpClusterEntity;
import com.bdp.cluster.plugin.PluginCapabilities;
import com.bdp.cluster.repository.BdpStorageCoordinateLockRepository;
import com.bdp.cluster.service.ClusterService;
import com.bdp.cluster.service.EnvironmentService;
import com.bdp.cluster.service.MaintenanceGateService;
import com.bdp.common.domain.DatasourceType;
import com.bdp.common.dto.flink.ResolvedStorageSpecDto;
import com.bdp.common.exception.BdpException;
import com.bdp.common.security.KeytabMaterializer;
import com.bdp.common.spi.plugin.BdpComponentPlugin;
import com.bdp.common.spi.plugin.ComponentPluginDescriptor;
import com.bdp.datasource.dto.DatasourceRequest;
import com.bdp.datasource.entity.BdpDatasourceEntity;
import com.bdp.datasource.repository.BdpDatasourceRepository;
import com.bdp.datasource.service.DatasourceConnectivityChecker;
import com.bdp.datasource.service.DatasourceService;
import com.bdp.datasource.service.DefaultDatasourceConnectivityChecker;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.hadoop.hbase.ClusterMetrics;
import org.apache.hadoop.hbase.client.Admin;
import org.apache.hadoop.hbase.client.Connection;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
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

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(
        classes = {DatasourceTestApplication.class, DatasourceMultiEnvIntegrationTest.MockProberConfig.class},
        properties = {
                "spring.jpa.hibernate.ddl-auto=validate",
                "bdp.security.dev-mode=false",
                "bdp.security.master-key=0123456789abcdef0123456789abcdef",
                "bdp.upgrade.runner.enabled=false"
        }
)
@AutoConfigureMockMvc
class DatasourceMultiEnvIntegrationTest {

    @TestConfiguration
    static class MockProberConfig {
        @Bean
        @Primary
        StubClusterProber stubClusterProber() {
            return new StubClusterProber();
        }
    }

    static class StubClusterProber implements ClusterPhysicalProber {
        private final Map<String, ProbeOutcome> outcomes = new ConcurrentHashMap<>();

        void setOutcome(String clusterCode, ProbeOutcome outcome) {
            outcomes.put(clusterCode, outcome);
        }

        void clear() {
            outcomes.clear();
        }

        @Override
        public ProbeOutcome probe(String clusterCode,
                                  String clusterType,
                                  int configVersion,
                                  Map<String, Object> connectionConfig,
                                  Map<String, Object> secretConfig) {
            return outcomes.getOrDefault(
                    clusterCode,
                    new ProbeOutcome(false, "DOWN", null, null, "Unconfigured stub probe for " + clusterCode, 3L, Map.of())
            );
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
    private DatasourceService datasourceService;

    @Autowired
    private BdpDatasourceRepository datasourceRepository;

    @Autowired
    private BdpStorageCoordinateLockRepository lockRepository;

    @Autowired
    private MaintenanceGateService maintenanceGateService;

    @Autowired
    private StubClusterProber prober;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        prober.clear();
        maintenanceGateService.unlockGate(Map.of("test", "ready"));
        jdbcTemplate.update("DELETE FROM bdp_feature_meta");
        jdbcTemplate.update("DELETE FROM bdp_compute_job");
        lockRepository.deleteAll();
        datasourceRepository.deleteAll();
    }

    @Test
    void allowsCrossEnvDuplicateDatasourceCodeRejectsMissingHeaderAndCrossEnvClusterRef() throws Exception {
        EnvironmentResponse dev = ensureEnv("dev_ds", "Dev Env");
        EnvironmentResponse prod = ensureEnv("prod_ds", "Prod Env");

        ClusterResponse devKafka = createVerifiedCluster(
                dev.getId(), "kafka-dev-ds", "KAFKA", "kafka-phys-dev", Map.of("bootstrapServers", "10.10.1.1:9092"));
        ClusterResponse prodKafka = createVerifiedCluster(
                prod.getId(), "kafka-prod-ds", "KAFKA", "kafka-phys-prod", Map.of("bootstrapServers", "10.20.1.1:9092"));

        DatasourceRequest req = new DatasourceRequest();
        req.setClusterId(devKafka.getId());
        req.setDatasourceCode("shared_ledger_code");
        req.setDatasourceName("Ledger Stream");
        req.setDatasourceType(DatasourceType.KAFKA);
        req.setEventFormat("canal-json");
        req.setCandidateDimensions(List.of("user_id", "currency"));
        req.setTableName("fin_events_topic");
        req.setVerifyConnectivity(false);

        // 1. Missing X-BDP-Environment on POST -> 400 MISSING_ENV_HEADER
        mockMvc.perform(post("/api/v1/datasources")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MISSING_ENV_HEADER"));

        // 2. Create in dev_ds succeeds
        MvcResult devCreated = mockMvc.perform(post("/api/v1/datasources")
                        .header(EnvironmentContextResolver.HEADER_NAME, "dev_ds")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.environmentCode").value("dev_ds"))
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andExpect(jsonPath("$.data.physicalVerified").value(true))
                .andExpect(jsonPath("$.data.tableName").value("fin_events_topic"))
                .andReturn();
        long devDsId = objectMapper.readTree(devCreated.getResponse().getContentAsString()).path("data").path("id").asLong();

        // 3. Same datasourceCode in same env -> 409 DATASOURCE_DUPLICATE_CODE
        mockMvc.perform(post("/api/v1/datasources")
                        .header(EnvironmentContextResolver.HEADER_NAME, "dev_ds")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DATASOURCE_DUPLICATE_CODE"));

        // 4. Same datasourceCode in prod_ds (with prod cluster & different physical cluster) -> 200 OK!
        req.setClusterId(prodKafka.getId());
        mockMvc.perform(post("/api/v1/datasources")
                        .header(EnvironmentContextResolver.HEADER_NAME, "prod_ds")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.environmentCode").value("prod_ds"))
                .andExpect(jsonPath("$.data.datasourceCode").value("shared_ledger_code"));

        // 5. Cross-environment cluster reference (dev_ds referencing prodKafka) -> 400 CROSS_ENV_REFERENCE_DENIED
        DatasourceRequest crossRef = new DatasourceRequest();
        crossRef.setClusterId(prodKafka.getId());
        crossRef.setDatasourceCode("bad_cross_ref");
        crossRef.setDatasourceName("Bad Cross Ref");
        crossRef.setDatasourceType(DatasourceType.KAFKA);
        crossRef.setEventFormat("canal-json");
        crossRef.setCandidateDimensions(List.of("user_id"));
        crossRef.setTableName("other_topic");
        crossRef.setVerifyConnectivity(false);

        mockMvc.perform(post("/api/v1/datasources")
                        .header(EnvironmentContextResolver.HEADER_NAME, "dev_ds")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(crossRef)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CROSS_ENV_REFERENCE_DENIED"));

        // 6. Cross-environment GET /{id} (prod_ds reading devDsId) -> 400 CROSS_ENV_REFERENCE_DENIED
        mockMvc.perform(get("/api/v1/datasources/" + devDsId)
                        .header(EnvironmentContextResolver.HEADER_NAME, "prod_ds"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CROSS_ENV_REFERENCE_DENIED"));

        // 7. Conflicting header & query param on GET -> 400 ENV_CONTEXT_MISMATCH
        mockMvc.perform(get("/api/v1/datasources")
                        .header(EnvironmentContextResolver.HEADER_NAME, "dev_ds")
                        .param("environment", "prod_ds"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("ENV_CONTEXT_MISMATCH"));
    }

    @Test
    void enforcesSingleTableNameAndPluginCapabilities() throws Exception {
        EnvironmentResponse env = ensureEnv("env_tbl_cap", "Table & Capability Env");
        ClusterResponse hbaseCluster = createVerifiedCluster(
                env.getId(), "hbase-tbl-1", "HBASE", "hbase-phys-tbl-1", Map.of("zkQuorum", "10.1.1.10", "zkPort", 2181));
        ClusterResponse dorisCluster = createVerifiedCluster(
                env.getId(), "doris-tbl-1", "DORIS", "doris-phys-tbl-1",
                Map.of("feHost", "10.1.1.20", "queryPort", 9030, "username", "root"));

        // 1. HBASE_SINK missing tableName -> 400 INVALID_TABLE_NAME
        DatasourceRequest missingHbaseTbl = new DatasourceRequest();
        missingHbaseTbl.setClusterId(hbaseCluster.getId());
        missingHbaseTbl.setDatasourceCode("hb_missing_tbl");
        missingHbaseTbl.setDatasourceName("Missing HBase Table");
        missingHbaseTbl.setDatasourceType(DatasourceType.HBASE_SINK);
        missingHbaseTbl.setVerifyConnectivity(false);

        mockMvc.perform(post("/api/v1/datasources")
                        .header(EnvironmentContextResolver.HEADER_NAME, "env_tbl_cap")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(missingHbaseTbl)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_TABLE_NAME"));

        // 2. HBASE_SINK multi-table / comma string -> 400 INVALID_TABLE_NAME
        missingHbaseTbl.setTableName("tbl_a,tbl_b");
        mockMvc.perform(post("/api/v1/datasources")
                        .header(EnvironmentContextResolver.HEADER_NAME, "env_tbl_cap")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(missingHbaseTbl)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_TABLE_NAME"));

        // 3. DORIS_SINK wildcard tableName -> 400 INVALID_TABLE_NAME
        DatasourceRequest wildcardDoris = new DatasourceRequest();
        wildcardDoris.setClusterId(dorisCluster.getId());
        wildcardDoris.setDatasourceCode("doris_wildcard");
        wildcardDoris.setDatasourceName("Wildcard Doris");
        wildcardDoris.setDatasourceType(DatasourceType.DORIS_SINK);
        wildcardDoris.setConnectionConfig(Map.of("database", "bdp_dw", "tableName", "ads_feat_*"));
        wildcardDoris.setVerifyConnectivity(false);

        mockMvc.perform(post("/api/v1/datasources")
                        .header(EnvironmentContextResolver.HEADER_NAME, "env_tbl_cap")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(wildcardDoris)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_TABLE_NAME"));

        // 4. Register health-only STARROCKS plugin and verify DORIS_SINK rejects it with 400 UNSUPPORTED_PLUGIN_CAPABILITY
        clusterService.registerPlugin(new BdpComponentPlugin() {
            @Override
            public String typeCode() {
                return "STARROCKS_DS_TEST";
            }

            @Override
            public ComponentPluginDescriptor descriptor() {
                ComponentPluginDescriptor d = new ComponentPluginDescriptor();
                d.setTypeCode("STARROCKS_DS_TEST");
                d.setDisplayName("StarRocks Health-Only Plugin");
                d.setCategory("OLAP");
                d.setDefaultVersion("3.3.0");
                d.setCapabilities(Set.of(PluginCapabilities.OPS_HEALTH));
                d.setConnectionSchema(Map.of("type", "object"));
                d.setSecretSchema(Map.of("type", "object"));
                return d;
            }
        });
        ClusterResponse srCluster = createUnverifiedCluster(
                env.getId(), "sr-health-only-1", "STARROCKS_DS_TEST", Map.of("feHost", "10.9.9.9"));

        DatasourceRequest srSink = new DatasourceRequest();
        srSink.setClusterId(srCluster.getId());
        srSink.setDatasourceCode("sr_illegal_sink");
        srSink.setDatasourceName("Illegal StarRocks Sink");
        srSink.setDatasourceType(DatasourceType.DORIS_SINK);
        srSink.setConnectionConfig(Map.of("database", "bdp_dw", "tableName", "ads_sr_out"));
        srSink.setVerifyConnectivity(false);

        mockMvc.perform(post("/api/v1/datasources")
                        .header(EnvironmentContextResolver.HEADER_NAME, "env_tbl_cap")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(srSink)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_PLUGIN_CAPABILITY"));
    }

    @Test
    void enforcesPendingVerificationGateCrossEnvCoordinateLocksDeleteProtectionAndMaintenanceGate() throws Exception {
        EnvironmentResponse envA = ensureEnv("env_lock_a", "Lock Env A");
        EnvironmentResponse envB = ensureEnv("env_lock_b", "Lock Env B");

        // 1. Unverified cluster keeps datasource in PENDING_VERIFICATION and blocks explicit ACTIVE
        ClusterResponse unverifiedHbase = createUnverifiedCluster(
                envA.getId(), "hbase-pending-a", "HBASE", Map.of("zkQuorum", "10.30.0.10", "zkPort", 2181));

        DatasourceRequest forceActive = new DatasourceRequest();
        forceActive.setClusterId(unverifiedHbase.getId());
        forceActive.setDatasourceCode("hb_force_active");
        forceActive.setDatasourceName("Force Active HBase");
        forceActive.setDatasourceType(DatasourceType.HBASE_SINK);
        forceActive.setSchemaMetadata(Map.of("columnFamily", "cf"));
        forceActive.setTableName("rt_pending_tbl");
        forceActive.setStatus("ACTIVE");
        forceActive.setVerifyConnectivity(false);

        mockMvc.perform(post("/api/v1/datasources")
                        .header(EnvironmentContextResolver.HEADER_NAME, "env_lock_a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(forceActive)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DATASOURCE_VERIFICATION_REQUIRED"));

        // Creating without explicit ACTIVE saves as PENDING_VERIFICATION with zero coordinate locks
        forceActive.setStatus(null);
        MvcResult pendingRes = mockMvc.perform(post("/api/v1/datasources")
                        .header(EnvironmentContextResolver.HEADER_NAME, "env_lock_a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(forceActive)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(BdpDatasourceEntity.STATUS_PENDING_VERIFICATION))
                .andExpect(jsonPath("$.data.physicalVerified").value(false))
                .andReturn();
        long pendingDsId = objectMapper.readTree(pendingRes.getResponse().getContentAsString()).path("data").path("id").asLong();
        assertEquals(0, lockRepository.findByDatasourceId(pendingDsId).size());

        BdpException runtimeDenied = assertThrows(BdpException.class, () ->
                datasourceService.requireActiveVerifiedDatasource(envA.getId(), pendingDsId));
        assertEquals("DATASOURCE_VERIFICATION_REQUIRED", runtimeDenied.getErrorCode());
        assertEquals(409, runtimeDenied.getHttpStatus());

        // 2. Two verified clusters in envA and envB pointing to the SAME physical Doris cluster
        ClusterResponse dorisA = createVerifiedCluster(
                envA.getId(), "doris-shared-a", "DORIS", "doris-physical-shared-99",
                Map.of("feHost", "10.50.0.1", "queryPort", 9030, "username", "root"));
        ClusterResponse dorisB = createVerifiedCluster(
                envB.getId(), "doris-shared-b", "DORIS", "doris-physical-shared-99",
                Map.of("feHost", "10.50.0.1", "queryPort", 9030, "username", "root"));

        DatasourceRequest sinkA = new DatasourceRequest();
        sinkA.setClusterId(dorisA.getId());
        sinkA.setDatasourceCode("doris_sink_shared");
        sinkA.setDatasourceName("Doris Sink A");
        sinkA.setDatasourceType(DatasourceType.DORIS_SINK);
        sinkA.setTableName("bdp_dw.ads_feature_out");
        sinkA.setVerifyConnectivity(false);

        MvcResult sinkARes = mockMvc.perform(post("/api/v1/datasources")
                        .header(EnvironmentContextResolver.HEADER_NAME, "env_lock_a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(sinkA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andExpect(jsonPath("$.data.physicalVerified").value(true))
                .andExpect(jsonPath("$.data.tableName").value("ads_feature_out"))
                .andExpect(jsonPath("$.data.connectionConfig.database").value("bdp_dw"))
                .andReturn();
        long sinkAId = objectMapper.readTree(sinkARes.getResponse().getContentAsString()).path("data").path("id").asLong();
        assertTrue(lockRepository.findById("DORIS::doris-physical-shared-99::bdp_dw::ads_feature_out").isPresent());

        // envB attempting to lock the SAME physical database.table -> 409 CROSS_ENV_STORAGE_COLLISION!
        DatasourceRequest sinkBCollide = new DatasourceRequest();
        sinkBCollide.setClusterId(dorisB.getId());
        sinkBCollide.setDatasourceCode("doris_sink_collide");
        sinkBCollide.setDatasourceName("Doris Sink B Collide");
        sinkBCollide.setDatasourceType(DatasourceType.DORIS_SINK);
        sinkBCollide.setConnectionConfig(Map.of("database", "bdp_dw"));
        sinkBCollide.setTableName("ads_feature_out");
        sinkBCollide.setVerifyConnectivity(false);

        mockMvc.perform(post("/api/v1/datasources")
                        .header(EnvironmentContextResolver.HEADER_NAME, "env_lock_b")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(sinkBCollide)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CROSS_ENV_STORAGE_COLLISION"));
        assertTrue(datasourceRepository.findByEnvironmentIdAndDatasourceCode(envB.getId(), "doris_sink_collide").isEmpty());

        // 3. Delete protection when referenced by bdp_compute_job -> 409 DATASOURCE_IN_USE
        jdbcTemplate.update(
                "INSERT INTO bdp_compute_job (environment_id, job_code, job_name, flink_rest_url, datasource_ids_json, sink_ids_json, status) "
                        + "VALUES (?, 'job_ref_1', 'Ref Job', 'http://127.0.0.1:8081', '[]', ?, 'CREATED')",
                envA.getId(),
                "[" + sinkAId + "]"
        );
        mockMvc.perform(delete("/api/v1/datasources/" + sinkAId)
                        .header(EnvironmentContextResolver.HEADER_NAME, "env_lock_a"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DATASOURCE_IN_USE"));

        // Remove job reference -> DELETE succeeds and releases coordinate lock so envB can now claim it
        jdbcTemplate.update("DELETE FROM bdp_compute_job WHERE environment_id = ?", envA.getId());
        mockMvc.perform(delete("/api/v1/datasources/" + sinkAId)
                        .header(EnvironmentContextResolver.HEADER_NAME, "env_lock_a"))
                .andExpect(status().isOk());
        assertTrue(lockRepository.findById("DORIS::doris-physical-shared-99::bdp_dw::ads_feature_out").isEmpty());

        mockMvc.perform(post("/api/v1/datasources")
                        .header(EnvironmentContextResolver.HEADER_NAME, "env_lock_b")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(sinkBCollide)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ACTIVE"));

        // 4. MaintenanceGateService LOCKED blocks datasource mutations with 503 UPGRADE_MAINTENANCE_LOCKED
        maintenanceGateService.lockGate(Map.of("reason", "upgrade-in-progress"));
        mockMvc.perform(delete("/api/v1/datasources/" + pendingDsId)
                        .header(EnvironmentContextResolver.HEADER_NAME, "env_lock_a"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("UPGRADE_MAINTENANCE_LOCKED"));
    }

    @Test
    void masksSecretsScrubsLegacyConnectionPasswordsAndPreservesMaskedPatchUpdates() throws Exception {
        EnvironmentResponse env = ensureEnv("env_sec_ds", "Secret Masking Env");
        ClusterResponse dorisCluster = createVerifiedClusterWithSecret(
                env.getId(), "doris-sec-1", "DORIS", "doris-phys-sec-1",
                Map.of("feHost", "10.60.0.10", "queryPort", 9030, "username", "cluster_admin"),
                Map.of("password", "cluster-default-pass")
        );

        // Pass BOTH secretConfig.password AND legacy connectionConfig.dorisPassword
        DatasourceRequest req = new DatasourceRequest();
        req.setClusterId(dorisCluster.getId());
        req.setDatasourceCode("doris_masked_ds");
        req.setDatasourceName("Doris Masked Datasource");
        req.setDatasourceType(DatasourceType.DORIS_SINK);
        req.setConnectionConfig(Map.of(
                "database", "bdp_sec",
                "tableName", "ads_sec_tbl",
                "dorisPassword", "legacy-leak-attempt"
        ));
        req.setSecretConfig(Map.of("password", "ds-override-s3cr3t"));
        req.setVerifyConnectivity(false);

        MvcResult createRes = mockMvc.perform(post("/api/v1/datasources")
                        .header(EnvironmentContextResolver.HEADER_NAME, "env_sec_ds")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isOk())
                .andReturn();

        String bodyStr = createRes.getResponse().getContentAsString();
        assertFalse(bodyStr.contains("ds-override-s3cr3t"), "Plaintext secret must never appear in public response");
        assertFalse(bodyStr.contains("legacy-leak-attempt"), "Legacy password in connectionConfig must never appear");
        assertFalse(bodyStr.contains("v1:"), "Raw AES-GCM ciphertext must never appear in public response");

        JsonNode data = objectMapper.readTree(bodyStr).path("data");
        long dsId = data.path("id").asLong();
        assertEquals("******", data.path("secretConfig").path("password").asText());
        assertEquals("******", data.path("secretConfig").path("dorisPassword").asText());
        assertFalse(data.path("connectionConfig").has("dorisPassword"));
        assertFalse(data.path("connectionConfig").has("password"));

        // Verify DB raw columns: connection_config scrubbed, secret_config AES-256-GCM encrypted
        BdpDatasourceEntity rawEntity = datasourceRepository.findById(dsId).orElseThrow();
        assertFalse(rawEntity.getConnectionConfig().contains("legacy-leak-attempt"));
        assertTrue(rawEntity.getSecretConfig().startsWith("v1:"));

        // Update with "******" placeholder preserves existing secret while empty string deletes legacy key
        DatasourceRequest patchReq = new DatasourceRequest();
        patchReq.setDatasourceName("Doris Masked Datasource v2");
        patchReq.setSecretConfig(Map.of("password", "******", "dorisPassword", ""));
        patchReq.setVerifyConnectivity(false);

        mockMvc.perform(put("/api/v1/datasources/" + dsId)
                        .header(EnvironmentContextResolver.HEADER_NAME, "env_sec_ds")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(patchReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(2))
                .andExpect(jsonPath("$.data.secretConfig.password").value("******"))
                .andExpect(jsonPath("$.data.secretConfig.dorisPassword").doesNotExist());

        // Internal resolver merges cluster endpoints + decrypted datasource override password
        ResolvedStorageSpecDto resolved = datasourceService.resolveDecryptedDatasource(env.getId(), dsId);
        assertEquals("doris-sec-1", resolved.getClusterCode());
        assertEquals("ads_sec_tbl", resolved.getTableName());
        assertEquals("10.60.0.10", resolved.getConnectionConfig().get("feHost"));
        assertEquals("ds-override-s3cr3t", resolved.getSecretConfig().get("password"));
        assertFalse(resolved.getSecretConfig().containsKey("dorisPassword"));
        assertFalse(resolved.toString().contains("ds-override-s3cr3t"));
    }

    @Test
    void defaultDatasourceConnectivityCheckerSupportsSecurityFactoriesAndRedactsSecrets(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path directory) throws Exception {
        try (KeytabMaterializer materializer = new KeytabMaterializer(directory.resolve("secrets"))) {
            // 1. DorisJdbcFactory path: verifies JDBC SELECT 1 and scrubs secret on SQL failure
            java.sql.Connection mockSqlConn = Mockito.mock(java.sql.Connection.class);
            Statement mockStmt = Mockito.mock(Statement.class);
            Mockito.when(mockSqlConn.createStatement()).thenReturn(mockStmt);

            DorisJdbcFactory okDorisFactory = new DorisJdbcFactory(materializer, (url, props) -> mockSqlConn);
            DorisJdbcFactory failDorisFactory = new DorisJdbcFactory(materializer, (url, props) -> {
                throw new SQLException("Access denied using password=" + props.getProperty("password"));
            });

            // 2. HBaseConfigurationFactory path: verifies isolated Kerberos UGI lease check
            Connection mockHbaseConn = Mockito.mock(Connection.class);
            Admin mockHbaseAdmin = Mockito.mock(Admin.class);
            Mockito.when(mockHbaseConn.getAdmin()).thenReturn(mockHbaseAdmin);
            Mockito.when(mockHbaseAdmin.getClusterMetrics()).thenReturn(Mockito.mock(ClusterMetrics.class));

            HBaseConfigurationFactory.UgiProvider stubUgiProvider = new HBaseConfigurationFactory.UgiProvider() {
                @Override
                public HBaseConfigurationFactory.UgiHandle loginFromKeytab(
                        org.apache.hadoop.conf.Configuration conf, String principal, java.nio.file.Path keytabPath) {
                    return new HBaseConfigurationFactory.UgiHandle() {
                        @Override
                        public String principal() {
                            return principal;
                        }

                        @Override
                        public void checkTgtAndRelogin() {
                        }

                        @Override
                        public <T> T doAs(java.security.PrivilegedExceptionAction<T> action) {
                            try {
                                return action.run();
                            } catch (Exception e) {
                                throw new RuntimeException(e);
                            }
                        }
                    };
                }

                @Override
                public HBaseConfigurationFactory.UgiHandle createSimpleUser(String username) {
                    return loginFromKeytab(null, username, null);
                }
            };

            try (HBaseConfigurationFactory hbaseFactory =
                         new HBaseConfigurationFactory(materializer, stubUgiProvider, (conf, ugi) -> mockHbaseConn)) {
                DefaultDatasourceConnectivityChecker okChecker =
                        new DefaultDatasourceConnectivityChecker(materializer, hbaseFactory, okDorisFactory);

                DatasourceConnectivityChecker.ConnectivityCheckResult dorisOk = okChecker.check(
                        DatasourceType.DORIS_SINK,
                        "doris-c1",
                        1,
                        Map.of("feHost", "10.0.0.5", "queryPort", 9030, "database", "bdp_dw"),
                        Map.of("password", "top-secret-doris-pw")
                );
                assertTrue(dorisOk.reachable());

                DefaultDatasourceConnectivityChecker failChecker =
                        new DefaultDatasourceConnectivityChecker(materializer, hbaseFactory, failDorisFactory);
                DatasourceConnectivityChecker.ConnectivityCheckResult dorisFail = failChecker.check(
                        DatasourceType.DORIS_SINK,
                        "doris-c1",
                        1,
                        Map.of("feHost", "10.0.0.5", "queryPort", 9030, "database", "bdp_dw"),
                        Map.of("password", "top-secret-doris-pw")
                );
                assertFalse(dorisFail.reachable());
                assertFalse(dorisFail.diagnostic().contains("top-secret-doris-pw"));

                String fakeKeytabB64 = Base64.getEncoder().encodeToString("fake-keytab-bytes".getBytes(StandardCharsets.UTF_8));
                DatasourceConnectivityChecker.ConnectivityCheckResult hbaseKrbOk = okChecker.check(
                        DatasourceType.HBASE_SINK,
                        "hbase-krb-1",
                        1,
                        Map.of("zkQuorum", "10.0.0.8", "zkPort", 2181, "authMode", "KERBEROS",
                                "kerberosPrincipal", "hbase-user@BDP.LOCAL"),
                        Map.of("keytabBase64", fakeKeytabB64)
                );
                assertTrue(hbaseKrbOk.reachable(), hbaseKrbOk.diagnostic());
                assertFalse(hbaseFactory.isContextAlive("hbase-krb-1", 1));
            }
        }
    }

    private EnvironmentResponse ensureEnv(String code, String name) {
        try {
            return environmentService.getByCode(code);
        } catch (BdpException ex) {
            EnvironmentRequest req = new EnvironmentRequest();
            req.setEnvCode(code);
            req.setEnvName(name);
            req.setDefaultEnv(false);
            return environmentService.create(req);
        }
    }

    private ClusterResponse createVerifiedCluster(Long envId,
                                                  String code,
                                                  String type,
                                                  String physicalClusterId,
                                                  Map<String, Object> conn) {
        return createVerifiedClusterWithSecret(envId, code, type, physicalClusterId, conn, Map.of());
    }

    private ClusterResponse createVerifiedClusterWithSecret(Long envId,
                                                            String code,
                                                            String type,
                                                            String physicalClusterId,
                                                            Map<String, Object> conn,
                                                            Map<String, Object> secret) {
        prober.setOutcome(code, new ClusterPhysicalProber.ProbeOutcome(
                true, "UP", physicalClusterId, "1.0", "OK", 5L, Map.of()));
        ClusterRequest req = new ClusterRequest();
        req.setClusterCode(code);
        req.setClusterName("Cluster " + code);
        req.setClusterType(type);
        req.setConnectionConfig(conn);
        req.setSecretConfig(secret);
        req.setVerifyNow(true);
        req.setStatus(BdpClusterEntity.STATUS_ACTIVE);
        return clusterService.createCluster(envId, req);
    }

    private ClusterResponse createUnverifiedCluster(Long envId,
                                                    String code,
                                                    String type,
                                                    Map<String, Object> conn) {
        ClusterRequest req = new ClusterRequest();
        req.setClusterCode(code);
        req.setClusterName("Unverified " + code);
        req.setClusterType(type);
        req.setConnectionConfig(conn);
        req.setVerifyNow(false);
        return clusterService.createCluster(envId, req);
    }

    private DatasourceRequest binding(Long clusterId, String code, DatasourceType type, String table) {
        DatasourceRequest req = new DatasourceRequest();
        req.setDatasourceCode(code);
        req.setDatasourceName(code);
        req.setDatasourceType(type);
        req.setClusterId(clusterId);
        req.setTableName(table);
        req.setVerifyConnectivity(false);
        req.setCandidateDimensions(List.of("user_id"));
        req.setEventFormat("canal-json");
        return req;
    }

    @Test
    void catalogIsolatesOnlyMissingDorisUsername() throws Exception {
        var method = com.bdp.datasource.controller.DatasourceController.class
                .getMethod("list", String.class, String.class, DatasourceType.class);
        assertEquals("datasources:datasource:view",
                method.getAnnotation(com.bdp.common.security.RequirePermission.class).value());
        Long env = ensureEnv("catalog78", "Catalog").getId();
        Long other = ensureEnv("other78", "Other").getId();
        var kafka = createVerifiedCluster(env, "input78", "KAFKA", "p-input78", Map.of("bootstrapServers", "stub.invalid:9092"));
        var hbase = createVerifiedCluster(env, "output78", "HBASE", "p-output78", Map.of("zkQuorum", "stub.invalid"));
        var valid = Map.<String, Object>of("feHost", "hidden78.invalid", "username", "stub", "database", "hidden78");
        var doris = createVerifiedCluster(env, "warehouse78", "DORIS", "p-doris78", valid);
        var input = datasourceService.create(env, binding(kafka.getId(), "input78", DatasourceType.KAFKA, "events78"));
        var req = binding(doris.getId(), "broken78", DatasourceType.DORIS_SINK, "private78");
        req.setSecretConfig(Map.of("password", "synthetic78"));
        req.setSchemaMetadata(Map.of("note", "private78"));
        var broken = datasourceService.create(env, req);
        var sink = binding(hbase.getId(), "output78", DatasourceType.HBASE_SINK, "sink78");
        sink.setSchemaMetadata(Map.of("columnFamily", "cf"));
        var output = datasourceService.create(env, sink);
        var source = datasourceService.create(env, binding(doris.getId(), "source78", DatasourceType.DORIS, "source78"));
        String update = "UPDATE bdp_cluster SET connection_config=? WHERE id=?";
        String url = "/api/v1/datasources";
        String header = EnvironmentContextResolver.HEADER_NAME;
        jdbcTemplate.update(update, "{\"feHost\":\"hidden78.invalid\",\"database\":\"hidden78\"}", doris.getId());

        String json = mockMvc.perform(get(url).header(header, "catalog78"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(4))
                .andExpect(jsonPath("$.data[0].id").value(input.getId()))
                .andExpect(jsonPath("$.data[0].physicalVerified").value(true))
                .andExpect(jsonPath("$.data[0].catalogIssue").doesNotExist())
                .andExpect(jsonPath("$.data[1].id").value(broken.getId()))
                .andExpect(jsonPath("$.data[1].clusterCode").value("warehouse78"))
                .andExpect(jsonPath("$.data[1].catalogIssue").value("DORIS_USERNAME_REQUIRED"))
                .andExpect(jsonPath("$.data[1].connectionConfig").isEmpty())
                .andExpect(jsonPath("$.data[1].secretConfig").isEmpty())
                .andExpect(jsonPath("$.data[1].secretKeys").isEmpty())
                .andExpect(jsonPath("$.data[1].storageBinding").isEmpty())
                .andExpect(jsonPath("$.data[1].schemaMetadata").isEmpty())
                .andExpect(jsonPath("$.data[1].candidateDimensions").isEmpty())
                .andExpect(jsonPath("$.data[1].physicalVerified").value(false))
                .andExpect(jsonPath("$.data[1].status").value("PENDING_VERIFICATION"))
                .andExpect(jsonPath("$.data[2].id").value(output.getId()))
                .andExpect(jsonPath("$.data[2].physicalVerified").value(true))
                .andExpect(jsonPath("$.data[3].id").value(source.getId()))
                .andExpect(jsonPath("$.data[3].catalogIssue").value("DORIS_USERNAME_REQUIRED"))
                .andReturn().getResponse().getContentAsString();
        for (String forbidden : List.of("hidden78", "synthetic78", "private78", "password", "Missing required",
                "PLUGIN_SCHEMA", "Exception", "******")) assertFalse(json.contains(forbidden), forbidden);
        mockMvc.perform(get(url).header(header, "other78")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
        mockMvc.perform(get(url).header(header, "catalog78").param("type", "KAFKA"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(1));
        mockMvc.perform(get(url + "/" + broken.getId()).header(header, "catalog78"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("PLUGIN_SCHEMA_VALIDATION_FAILED"));
        assertThrows(BdpException.class, () -> datasourceService.list(env, null));
        assertThrows(BdpException.class, () -> datasourceService.requireActiveVerifiedDatasource(env, broken.getId()));
        assertThrows(BdpException.class, () -> datasourceService.resolveDatasourceFullSpec(env, source.getId()));
        var patch = new DatasourceRequest();
        var rejected = binding(doris.getId(), "rejected78", DatasourceType.DORIS_SINK, "rejected78");
        assertEquals("PLUGIN_SCHEMA_VALIDATION_FAILED",
                assertThrows(BdpException.class, () -> datasourceService.create(env, rejected)).getErrorCode());
        assertFalse(datasourceRepository.existsByEnvironmentIdAndDatasourceCode(env, "rejected78"));
        patch.setDatasourceName("must_not_persist");
        assertThrows(BdpException.class, () -> datasourceService.update(env, broken.getId(), patch));
        var stored = datasourceRepository.findById(broken.getId()).orElseThrow();
        assertEquals(broken.getVersion(), stored.getVersion());
        assertEquals("broken78", stored.getDatasourceName());
        assertTrue(stored.isPhysicalVerified());
        assertEquals("ACTIVE", stored.getStatus());

        jdbcTemplate.update(update, "{\"feHost\":\"stub.invalid\",\"username\":\"   \"}", doris.getId());
        mockMvc.perform(get(url).header(header, "catalog78").param("type", "DORIS_SINK"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].catalogIssue").value("DORIS_USERNAME_REQUIRED"));
        for (String invalid : List.of("{}", "{\"feHost\":\"stub.invalid\",\"username\":12}",
                "{\"feHost\":\"stub.invalid\",\"queryPort\":0}", "{\"feHost\":\"stub.invalid\",\"private78\":true}")) {
            jdbcTemplate.update(update, invalid, doris.getId());
            mockMvc.perform(get(url).header(header, "catalog78")).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("PLUGIN_SCHEMA_VALIDATION_FAILED"))
                    .andExpect(jsonPath("$.data").isEmpty())
                    .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("private78"))));
        }
        jdbcTemplate.update(update, "{", doris.getId());
        mockMvc.perform(get(url).header(header, "catalog78")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_CONNECTION_CONFIG"));
        jdbcTemplate.update(update, objectMapper.writeValueAsString(valid), doris.getId());
        mockMvc.perform(get(url).header(header, "catalog78"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[1].catalogIssue").doesNotExist())
                .andExpect(jsonPath("$.data[1].physicalVerified").value(true))
                .andExpect(jsonPath("$.data[1].status").value("ACTIVE"));
        assertNotNull(datasourceService.requireActiveVerifiedDatasource(env, broken.getId()));
        jdbcTemplate.update(update, "{\"feHost\":\"private78.invalid\",\"username\":null}", doris.getId());
        mockMvc.perform(get(url).header(header, "catalog78").param("type", "DORIS"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].catalogIssue").value("DORIS_USERNAME_REQUIRED"));
        jdbcTemplate.update("UPDATE bdp_cluster SET environment_id=? WHERE id=?", other, doris.getId());
        mockMvc.perform(get(url).header(header, "catalog78")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CROSS_ENV_REFERENCE_DENIED"));
        jdbcTemplate.update("UPDATE bdp_cluster SET environment_id=?, connection_config=? WHERE id=?",
                env, objectMapper.writeValueAsString(valid), doris.getId());
    }

    @Test
    void maximumKafkaTopicFitsAndFailedDecryptionPreservesCiphertextAndVersion() {
        Long env = ensureEnv("topic_limit", "Topic limit").getId();
        String physical = "p".repeat(256);
        var cluster = createVerifiedCluster(env, "topic-limit", "KAFKA", physical, Map.of("bootstrapServers", "host:9092"));
        String topic = "t".repeat(249);
        var req = binding(cluster.getId(), "max_topic", DatasourceType.KAFKA, topic);
        var created = datasourceService.create(env, req);
        assertEquals(topic, datasourceService.getById(env, created.getId()).getTableName());
        assertTrue(lockRepository.existsById("KAFKA::" + physical + "::-::" + topic));
        req.setDatasourceCode("too_long");
        req.setTableName(topic + "x");
        assertEquals(400, assertThrows(BdpException.class, () -> datasourceService.create(env, req)).getHttpStatus());

        jdbcTemplate.update("UPDATE bdp_datasource SET secret_config = 'v1:damaged' WHERE id = ?", created.getId());
        var patch = new DatasourceRequest();
        patch.setDatasourceName("do not save");
        patch.setSecretConfig(Map.of("password", "replacement"));
        BdpException failure = assertThrows(BdpException.class, () -> datasourceService.update(env, created.getId(), patch));
        assertEquals("DATASOURCE_SECRET_DECRYPT_FAILED", failure.getErrorCode());
        assertFalse(failure.getMessage().contains("damaged"));
        var persisted = datasourceRepository.findById(created.getId()).orElseThrow();
        assertEquals("v1:damaged", persisted.getSecretConfig());
        assertEquals(created.getVersion(), persisted.getVersion());
        assertEquals("max_topic", datasourceService.getById(env, created.getId()).getDatasourceName());
        assertThrows(BdpException.class, () -> datasourceService.requireActiveVerifiedDatasource(env, created.getId()));
    }

    @Test
    void hbaseBindingsRequireAndResolveFamilyAndCarryIndependentVersion() {
        Long env = ensureEnv("family", "Family").getId();
        var cluster = createVerifiedCluster(env, "family-test", "HBASE", "family-id", Map.of("zkQuorum", "one"));
        for (var type : List.of(DatasourceType.HBASE_SINK, DatasourceType.HBASE_LOOKUP)) {
            var req = binding(cluster.getId(), type.name(), type, "metrics");
            req.setSchemaMetadata(Map.of("rowKeyRule", "user_id"));
            assertEquals(400, assertThrows(BdpException.class, () -> datasourceService.create(env, req)).getHttpStatus());
            req.setSchemaMetadata(Map.of("rowKeyRule", "user_id", "columnFamily", "cf"));
            var ds = datasourceService.create(env, req);
            var first = datasourceService.resolveDecryptedDatasource(env, ds.getId());
            assertEquals("cf", first.getConnectionConfig().get("columnFamily"));
            req.setSchemaMetadata(Map.of("rowKeyRule", "user_id", "columnFamily", "bad:family"));
            assertEquals(400, assertThrows(BdpException.class,
                    () -> datasourceService.update(env, ds.getId(), req)).getHttpStatus());
            req.setSchemaMetadata(Map.of("rowKeyRule", "user_id", "columnFamily", "new_cf"));
            datasourceService.update(env, ds.getId(), req);
            var next = datasourceService.resolveDecryptedDatasource(env, ds.getId());
            assertEquals("new_cf", next.getConnectionConfig().get("columnFamily"));
            assertEquals(first.getConfigVersion(), next.getConfigVersion());
            assertEquals(first.getDatasourceVersion() + 1, next.getDatasourceVersion());
        }
    }

    @Test
    void sharedNamespaceClaimsSurviveSiblingClusterRekeyUntilFinalRelease() {
        Long env = ensureEnv("shared_ns", "Shared namespace").getId();
        var first = createVerifiedCluster(env, "shared-first", "HBASE", "shared-id", Map.of("zkQuorum", "one"));
        var second = createVerifiedCluster(env, "shared-second", "HBASE", "shared-id", Map.of("zkQuorum", "two"));
        var req = binding(first.getId(), "ns_first", DatasourceType.HBASE_SINK, "metrics");
        req.setSchemaMetadata(Map.of("columnFamily", "cf"));
        req.setConnectionConfig(Map.of("namespace", "finance"));
        var sink = datasourceService.create(env, req);
        assertEquals("finance:metrics", sink.getTableName());
        assertEquals("finance:metrics", datasourceService.requireActiveVerifiedDatasource(env, sink.getId()).getTableName());
        req.setClusterId(second.getId());
        req.setDatasourceCode("ns_second");
        req.setTableName("finance:metrics");
        var sibling = datasourceService.create(env, req);
        String key = "HBASE::shared-id::finance::metrics";
        assertEquals(2, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM bdp_storage_coordinate_ref WHERE coordinate_key=?", Integer.class, key));
        prober.setOutcome("shared-second", new ClusterPhysicalProber.ProbeOutcome(
                true, "UP", "other-id", "1.0", "OK", 1, Map.of()));
        ClusterRequest move = new ClusterRequest();
        move.setConnectionConfig(Map.of("zkQuorum", "three"));
        clusterService.updateCluster(env, second.getId(), move);
        assertEquals(sink.getId(), lockRepository.findById(key).orElseThrow().getDatasourceId());
        assertEquals(sibling.getId(), lockRepository.findById("HBASE::other-id::finance::metrics")
                .orElseThrow().getDatasourceId());
        datasourceService.delete(env, sink.getId());
        assertFalse(lockRepository.existsById(key));
    }

    @Test
    void createWaitsForConcurrentClusterRekeyAndUsesCommittedEndpoint() throws Exception {
        Long env = ensureEnv("binding_race", "Binding race").getId();
        var cluster = createVerifiedCluster(env, "race-binding", "KAFKA", "before", Map.of("bootstrapServers", "old:9092"));
        var tx = new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        var pool = java.util.concurrent.Executors.newSingleThreadExecutor();
        var entered = new java.util.concurrent.CountDownLatch(1);
        try {
            var pending = tx.execute(status -> {
                jdbcTemplate.queryForObject("SELECT id FROM bdp_cluster WHERE id=? FOR UPDATE", Long.class, cluster.getId());
                var future = pool.submit(() -> {
                    entered.countDown();
                    return datasourceService.create(env, binding(cluster.getId(), "racing_topic", DatasourceType.KAFKA, "events"));
                });
                assertTrue(assertDoesNotThrow(() -> entered.await(5, java.util.concurrent.TimeUnit.SECONDS)));
                assertThrows(java.util.concurrent.TimeoutException.class,
                        () -> future.get(250, java.util.concurrent.TimeUnit.MILLISECONDS));
                jdbcTemplate.update("UPDATE bdp_cluster SET physical_cluster_id='after' WHERE id=?", cluster.getId());
                return future;
            });
            assertNotNull(pending.get(5, java.util.concurrent.TimeUnit.SECONDS));
            assertTrue(lockRepository.existsById("KAFKA::after::-::events"));
            assertFalse(lockRepository.existsById("KAFKA::before::-::events"));
        } finally {
            pool.shutdownNow();
        }
    }

    @Autowired
    private org.springframework.transaction.PlatformTransactionManager transactionManager;

    private DatasourceRequest statusPatch(String status, Integer version) {
        var req = new DatasourceRequest();
        req.setStatus(status);
        req.setExpectedVersion(version);
        req.setVerifyConnectivity(false);
        return req;
    }

    @Test
    void referencedKafkaStatusRequiresVersionAndCannotDisableLiveJob() throws Exception {
        var env = ensureEnv("edit189", "Edit 189").getId();
        var cluster = createVerifiedCluster(env, "events189", "KAFKA", "kafka189",
                Map.of("bootstrapServers", "fixture.invalid:9092"));
        var initial = binding(cluster.getId(), "same189", DatasourceType.KAFKA, "topic_a");
        initial.setConnectionConfig(Map.of("topic", "topic_a"));
        long id = datasourceService.create(env, initial).getId();
        assertEquals("DISABLED", datasourceService.update(env, id, statusPatch("DISABLED", null)).getStatus());
        assertEquals(3, datasourceService.update(env, id, statusPatch("ACTIVE", 2)).getVersion());
        jdbcTemplate.update("INSERT INTO bdp_compute_job "
                        + "(environment_id,job_code,job_name,flink_rest_url,datasource_ids_json,sink_ids_json,status) "
                        + "VALUES (?, 'live189','Live','http://fixture.invalid',?,'[]','RUNNING')",
                env, "[" + id + "]");
        var changed = binding(cluster.getId(), "same189", DatasourceType.KAFKA, "topic_new");
        changed.setExpectedVersion(3);
        changed.setConnectionConfig(Map.of("topic", "topic_new"));
        changed.setEventFormat("flat-json");
        changed.setDiscriminatorField("type");
        assertEquals(4, datasourceService.update(env, id, changed).getVersion());
        assertEquals("DATASOURCE_VERSION_REQUIRED", assertThrows(BdpException.class,
                () -> datasourceService.update(env, id, statusPatch("DISABLED", null))).getErrorCode());
        assertEquals("DATASOURCE_VERSION_CONFLICT", assertThrows(BdpException.class,
                () -> datasourceService.update(env, id, statusPatch("DISABLED", 3))).getErrorCode());
        assertEquals("DATASOURCE_JOB_IN_USE", assertThrows(BdpException.class,
                () -> datasourceService.update(id, statusPatch("DISABLED", 4))).getErrorCode());
        changed.setStatus("DISABLED");
        changed.setExpectedVersion(4);
        mockMvc.perform(put("/api/v1/datasources/" + id)
                        .header(EnvironmentContextResolver.HEADER_NAME, "edit189")
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(changed)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DATASOURCE_JOB_IN_USE"));
        assertEquals("topic_new", datasourceService.getById(env, id).getTableName());
        assertEquals(4, datasourceService.getById(env, id).getVersion());
        datasourceService.requireActiveVerifiedDatasource(env, id);
        assertEquals("RUNNING", jdbcTemplate.queryForObject(
                "SELECT status FROM bdp_compute_job WHERE job_code='live189'", String.class));

        jdbcTemplate.update("UPDATE bdp_compute_job SET status='FINISHED' WHERE job_code='live189'");
        assertEquals("DISABLED", datasourceService.update(env, id, changed).getStatus());
        assertEquals("DATASOURCE_VERSION_REQUIRED", assertThrows(BdpException.class,
                () -> datasourceService.update(env, id, statusPatch("ACTIVE", null))).getErrorCode());
        assertEquals("DATASOURCE_VERSION_CONFLICT", assertThrows(BdpException.class,
                () -> datasourceService.update(env, id, statusPatch("ACTIVE", 4))).getErrorCode());
        assertEquals("ACTIVE", datasourceService.update(env, id, statusPatch("ACTIVE", 5)).getStatus());
        datasourceService.requireActiveVerifiedDatasource(env, id);
    }

    @Test
    void statusGuardCoversPendingVerificationAttemptDriftAndOnlyMatchingEnvironmentAndId() {
        long env = ensureEnv("attempt189", "Attempt 189").getId();
        long other = ensureEnv("other189", "Other 189").getId();
        var cluster = createVerifiedCluster(env, "attempt_k189", "KAFKA", "kafka189a",
                Map.of("bootstrapServers", "fixture.invalid:9092"));
        var another = createVerifiedCluster(other, "other_k189", "KAFKA", "kafka189b",
                Map.of("bootstrapServers", "fixture.invalid:9092"));
        long id = datasourceService.create(env, binding(cluster.getId(), "same189", DatasourceType.KAFKA, "events")).getId();
        long sibling = datasourceService.create(other, binding(another.getId(), "same189", DatasourceType.KAFKA, "events")).getId();
        jdbcTemplate.update("""
                INSERT INTO bdp_compute_job(environment_id,job_code,job_name,datasource_ids_json,status)
                VALUES (?, 'unresolved189', 'Test', ?, 'FAILED')
                """, env, "[\"" + id + "\"]");
        long job = jdbcTemplate.queryForObject("SELECT id FROM bdp_compute_job WHERE job_code='unresolved189'", Long.class);
        jdbcTemplate.update("""
                INSERT INTO bdp_job_submission_attempt(environment_id,job_id,submission_mode,idempotency_key,correlation_id,status)
                VALUES (?,?,'SESSION_REST','attempt189','test189','UNKNOWN')
                """, env, job);
        long attempt = jdbcTemplate.queryForObject(
                "SELECT id FROM bdp_job_submission_attempt WHERE job_id=?", Long.class, job);
        assertEquals("CROSS_ENV_REFERENCE_DENIED", assertThrows(BdpException.class,
                () -> datasourceService.update(other, id, statusPatch("DISABLED", 1))).getErrorCode());
        assertEquals("DISABLED", datasourceService.update(other, sibling, statusPatch("DISABLED", null)).getStatus());
        for (Long pointer : java.util.Arrays.asList(null, attempt, attempt + 100)) {
            jdbcTemplate.update("UPDATE bdp_compute_job SET active_attempt_id=? WHERE id=?", pointer, job);
            assertEquals("DATASOURCE_JOB_IN_USE", assertThrows(BdpException.class,
                    () -> datasourceService.update(env, id, statusPatch(" pending_verification ", 1))).getErrorCode());
        }
        jdbcTemplate.update("UPDATE bdp_job_submission_attempt SET status='CANCELED' WHERE id=?", attempt);
        assertEquals("DATASOURCE_JOB_IN_USE", assertThrows(BdpException.class,
                () -> datasourceService.update(env, id, statusPatch("DISABLED", 1))).getErrorCode());
        jdbcTemplate.update("UPDATE bdp_compute_job SET active_attempt_id=? WHERE id=?", attempt, job);
        assertEquals("DISABLED", datasourceService.update(env, id, statusPatch("DISABLED", 1)).getStatus());
    }

    @Test
    void staleAndUnversionedKafkaEditorsCannotRestoreOldTopicWhileJobReferencesSource() throws Exception {
        var env = ensureEnv("edit154", "Edit 154").getId();
        var cluster = createVerifiedCluster(env, "events154", "KAFKA", "kafka154",
                Map.of("bootstrapServers", "fixture.invalid:9092"));
        var initial = binding(cluster.getId(), "same154", DatasourceType.KAFKA, "topic_a");
        initial.setConnectionConfig(Map.of("topic", "topic_a"));
        var saved = datasourceService.create(env, initial);
        jdbcTemplate.update("INSERT INTO bdp_compute_job "
                        + "(environment_id,job_code,job_name,flink_rest_url,datasource_ids_json,sink_ids_json,status) "
                        + "VALUES (?, 'live154','Live','http://fixture.invalid',?,'[]','RUNNING')",
                env, "[" + saved.getId() + "]");
        var changed = Map.of("expectedVersion", saved.getVersion(), "tableName", "topic_new",
                "connectionConfig", Map.of("topic", "topic_new"), "eventFormat", "flat-json",
                "discriminatorField", "type", "verifyConnectivity", false);
        var next = datasourceService.update(env, saved.getId(), objectMapper.convertValue(changed, DatasourceRequest.class));
        assertEquals("topic_new", next.getTableName());
        var stale = Map.of("expectedVersion", saved.getVersion(), "tableName", "topic_a",
                "connectionConfig", Map.of("topic", "topic_a"), "eventFormat", "canal-json",
                "datasourceName", "stale name", "verifyConnectivity", false);
        mockMvc.perform(put("/api/v1/datasources/" + saved.getId())
                        .header(EnvironmentContextResolver.HEADER_NAME, "edit154")
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(stale)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DATASOURCE_VERSION_CONFLICT"));
        assertEquals("DATASOURCE_VERSION_REQUIRED", assertThrows(BdpException.class,
                () -> datasourceService.update(env, saved.getId(), initial)).getErrorCode());
        var current = datasourceService.getById(env, saved.getId());
        assertEquals("topic_new", current.getTableName());
        assertEquals(next.getVersion(), current.getVersion());
        assertEquals("flat-json", current.getEventFormat());
        assertEquals("same154", current.getDatasourceName());
        var fresh = new DatasourceRequest();
        fresh.setDatasourceName("fresh rename");
        fresh.setExpectedVersion(current.getVersion());
        fresh.setVerifyConnectivity(false);
        var renamed = datasourceService.update(env, saved.getId(), fresh);
        assertEquals("fresh rename", renamed.getDatasourceName());
        assertEquals("topic_new", renamed.getTableName());
        assertEquals(next.getVersion()+1, renamed.getVersion());
        assertEquals("DATASOURCE_IN_USE", assertThrows(BdpException.class,
                () -> datasourceService.delete(env,saved.getId())).getErrorCode());
        jdbcTemplate.update("DELETE FROM bdp_compute_job WHERE job_code='live154'");
        // Legacy clients without version support can still change unreferenced bindings.
        assertEquals("topic_a", datasourceService.update(env, saved.getId(), initial).getTableName());
    }

    @Test
    void disableAndDeleteConflictsExposeEnvironmentScopedImpactedConsumersWithoutCrossEnvLeak() throws Exception {
        long envA = ensureEnv("where_used_a", "Where Used A").getId();
        long envB = ensureEnv("where_used_b", "Where Used B").getId();
        var clusterA = createVerifiedCluster(envA, "wu-kafka-a", "KAFKA", "wu-phys-a",
                Map.of("bootstrapServers", "fixture.invalid:9092"));
        var clusterB = createVerifiedCluster(envB, "wu-kafka-b", "KAFKA", "wu-phys-b",
                Map.of("bootstrapServers", "fixture.invalid:9092"));

        var dsA = datasourceService.create(envA, binding(clusterA.getId(), "wu_src", DatasourceType.KAFKA, "wu_events_a"));
        var dsB = datasourceService.create(envB, binding(clusterB.getId(), "wu_src", DatasourceType.KAFKA, "wu_events_b"));

        // Same-env active streaming job + same-env feature referencing dsA
        jdbcTemplate.update("""
                INSERT INTO bdp_compute_job(environment_id,job_code,job_name,flink_rest_url,datasource_ids_json,sink_ids_json,status)
                VALUES (?, 'wu_job_live', 'Ledger Live Stream', 'http://fixture.invalid', ?, '[]', 'RUNNING')
                """, envA, "[" + dsA.getId() + "]");
        jdbcTemplate.update("""
                INSERT INTO bdp_feature_meta(environment_id,feature_code,feature_name,version,datasource_id,source_table,
                  dimensions_json,metric_type,window_type,storage_type,target_table,core_logic_summary,groovy_script,python_script,status,lifecycle_stage)
                VALUES (?, 'wu_feat_sum', 'Daily Withdraw Sum', 1, ?, 'fin_ledger', '["user_id"]', 'SUM', 'TUMBLING',
                  'DORIS', 'ads_feat', '{}', '// groovy', '# python', 1, 'ONLINE')
                """, envA, dsA.getId());
        // Cross-env job & feature referencing dsB (must NEVER appear in envA conflict payload!)
        jdbcTemplate.update("""
                INSERT INTO bdp_compute_job(environment_id,job_code,job_name,flink_rest_url,datasource_ids_json,sink_ids_json,status)
                VALUES (?, 'foreign_env_job', 'Foreign Env Job', 'http://fixture.invalid', ?, '[]', 'RUNNING')
                """, envB, "[" + dsB.getId() + "]");
        jdbcTemplate.update("""
                INSERT INTO bdp_feature_meta(environment_id,feature_code,feature_name,version,datasource_id,source_table,
                  dimensions_json,metric_type,window_type,storage_type,target_table,core_logic_summary,groovy_script,python_script,status,lifecycle_stage)
                VALUES (?, 'foreign_env_feat', 'Foreign Env Feat', 1, ?, 'fin_ledger', '["user_id"]', 'SUM', 'TUMBLING',
                  'DORIS', 'ads_feat', '{}', '// groovy', '# python', 1, 'ONLINE')
                """, envB, dsB.getId());

        // 1. Disable blocked by streaming job -> 409 DATASOURCE_JOB_IN_USE with structured consumers list
        String disableBody = mockMvc.perform(put("/api/v1/datasources/" + dsA.getId())
                        .header(EnvironmentContextResolver.HEADER_NAME, "where_used_a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(statusPatch("DISABLED", dsA.getVersion()))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DATASOURCE_JOB_IN_USE"))
                .andExpect(jsonPath("$.data.consumers.length()").value(1))
                .andExpect(jsonPath("$.data.consumers[0].type").value("STREAMING_JOB"))
                .andExpect(jsonPath("$.data.consumers[0].code").value("wu_job_live"))
                .andExpect(jsonPath("$.data.consumers[0].name").value("Ledger Live Stream"))
                .andExpect(jsonPath("$.data.consumers[0].state").value("RUNNING"))
                .andReturn().getResponse().getContentAsString();
        assertFalse(disableBody.contains("foreign_env_job"));
        assertFalse(disableBody.contains("foreign_env_feat"));

        // 2. Delete blocked by both streaming job and feature -> 409 DATASOURCE_IN_USE with both consumers
        String deleteBody = mockMvc.perform(delete("/api/v1/datasources/" + dsA.getId())
                        .header(EnvironmentContextResolver.HEADER_NAME, "where_used_a"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DATASOURCE_IN_USE"))
                .andExpect(jsonPath("$.data.consumers.length()").value(2))
                .andExpect(jsonPath("$.data.consumers[0].type").value("STREAMING_JOB"))
                .andExpect(jsonPath("$.data.consumers[0].code").value("wu_job_live"))
                .andExpect(jsonPath("$.data.consumers[1].type").value("FEATURE"))
                .andExpect(jsonPath("$.data.consumers[1].code").value("wu_feat_sum"))
                .andExpect(jsonPath("$.data.consumers[1].name").value("Daily Withdraw Sum"))
                .andExpect(jsonPath("$.data.consumers[1].state").value("ONLINE"))
                .andReturn().getResponse().getContentAsString();
        assertFalse(deleteBody.contains("foreign_env_job"));
        assertFalse(deleteBody.contains("foreign_env_feat"));
    }
}
