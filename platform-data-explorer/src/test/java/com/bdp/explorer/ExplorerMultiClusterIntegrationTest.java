package com.bdp.explorer;

import com.bdp.cluster.connectivity.ClusterPhysicalProber;
import com.bdp.cluster.context.EnvironmentContextResolver;
import com.bdp.cluster.dto.ClusterRequest;
import com.bdp.cluster.dto.EnvironmentRequest;
import com.bdp.cluster.dto.EnvironmentResponse;
import com.bdp.cluster.entity.BdpClusterEntity;
import com.bdp.cluster.repository.BdpClusterRepository;
import com.bdp.cluster.service.ClusterService;
import com.bdp.cluster.service.EnvironmentService;
import com.bdp.common.exception.BdpException;
import com.bdp.explorer.cluster.ExplorerClusterRegistry;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(
        classes = {ExplorerTestApplication.class, ExplorerMultiClusterIntegrationTest.ProberConfig.class},
        properties = {
                "spring.jpa.hibernate.ddl-auto=validate",
                "bdp.security.dev-mode=false",
                "bdp.security.master-key=0123456789abcdef0123456789abcdef",
                "bdp.upgrade.runner.enabled=false"
        }
)
@AutoConfigureMockMvc
class ExplorerMultiClusterIntegrationTest {

    @TestConfiguration
    static class ProberConfig {
        @Bean
        @Primary
        ClusterPhysicalProber stubProber() {
            return (clusterCode, clusterType, configVersion, conn, sec) ->
                    new ClusterPhysicalProber.ProbeOutcome(
                            true, "UP", "phys-" + clusterCode, "1.0", "OK", 3L, Map.of());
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
    private BdpClusterRepository clusterRepository;

    @Autowired
    private ExplorerClusterRegistry explorerClusterRegistry;

    @BeforeEach
    void cleanClusters() {
        clusterRepository.deleteAll();
    }

    @Test
    void filtersExplorerClustersByActiveEnvironmentAndBlocksCrossEnvAndUnauthenticatedMutations() throws Exception {
        EnvironmentResponse dev = ensureEnv("dev_exp", "Explorer Dev");
        EnvironmentResponse prod = ensureEnv("prod_exp", "Explorer Prod");

        // Register 2 Kafka + 1 HBase + 1 Doris cluster in dev_exp, and 1 Kafka + 1 HBase in prod_exp
        createCluster(dev.getId(), "kafka-dev-secondary", "KAFKA", false,
                Map.of("bootstrapServers", "10.1.0.12:9092"), Map.of());
        createCluster(dev.getId(), "kafka-dev-primary", "KAFKA", true,
                Map.of(
                        "bootstrapServers", "10.1.0.11:9093",
                        "securityProtocol", "SASL_PLAINTEXT",
                        "saslMechanism", "PLAIN",
                        "saslUsername", "dev_user"
                ),
                Map.of("saslPassword", "dev-kafka-secret-999"));
        createCluster(dev.getId(), "hbase-dev-main", "HBASE", true,
                Map.of("zkQuorum", "10.1.0.21", "zkPort", 2181), Map.of());
        createCluster(dev.getId(), "doris-dev-50", "DORIS", false,
                Map.of("feHost", "10.1.0.32", "queryPort", 29030, "database", "soak_db", "username", "root"),
                Map.of("password", "doris5-sec"));
        createCluster(dev.getId(), "doris-dev-main", "DORIS", true,
                Map.of("feHost", "10.1.0.31", "database", "analytics", "username", "root"),
                Map.of("password", "doris-sec"));

        createCluster(prod.getId(), "kafka-prod-main", "KAFKA", true,
                Map.of("bootstrapServers", "10.2.0.11:9092"), Map.of());
        createCluster(prod.getId(), "hbase-prod-main", "HBASE", true,
                Map.of("zkQuorum", "10.2.0.21", "zkPort", 2181), Map.of());
        createCluster(prod.getId(), "doris-prod-main", "DORIS", true,
                Map.of("feHost", "10.2.0.31", "queryPort", 29030, "username", "root"),
                Map.of("password", "doris-prod-sec"));

        // 1. GET /api/v1/explorer/clusters in dev_exp returns ONLY dev_exp Kafka, HBase & Doris clusters (default first) and zero secrets
        MvcResult devRes = mockMvc.perform(get("/api/v1/explorer/clusters")
                        .header(EnvironmentContextResolver.HEADER_NAME, "dev_exp"))
                .andExpect(status().isOk())
                .andReturn();
        String devBody = devRes.getResponse().getContentAsString();
        assertFalse(devBody.contains("dev-kafka-secret-999"));
        assertFalse(devBody.contains("doris-sec"));
        assertFalse(devBody.contains("doris5-sec"));
        assertFalse(devBody.contains("doris-prod-sec"));
        assertFalse(devBody.contains("kafka-prod-main"));
        assertFalse(devBody.contains("doris-prod-main"));

        JsonNode devData = objectMapper.readTree(devBody).path("data");
        assertEquals(2, devData.path("kafka").size());
        assertEquals("kafka-dev-primary", devData.path("kafka").get(0).path("id").asText());
        assertEquals("kafka-dev-secondary", devData.path("kafka").get(1).path("id").asText());
        assertEquals(1, devData.path("hbase").size());
        assertEquals("hbase-dev-main", devData.path("hbase").get(0).path("id").asText());
        assertEquals(2, devData.path("doris").size());
        assertEquals("doris-dev-main", devData.path("doris").get(0).path("id").asText());
        assertEquals(9030, devData.path("doris").get(0).path("queryPort").asInt());
        assertEquals("analytics", devData.path("doris").get(0).path("defaultDatabase").asText());
        assertEquals("doris-dev-50", devData.path("doris").get(1).path("id").asText());
        assertEquals(29030, devData.path("doris").get(1).path("queryPort").asInt());

        // Verify normalized queryPort propagates into resolved connectionConfig even when omitted on entity creation
        ExplorerClusterRegistry.ResolvedDorisExplorerTarget resolvedDorisMain =
                explorerClusterRegistry.resolveDoris(dev.getId(), "doris-dev-main");
        assertEquals(9030, resolvedDorisMain.connectionConfig().get("queryPort"));
        ExplorerClusterRegistry.ResolvedDorisExplorerTarget resolvedDoris50 =
                explorerClusterRegistry.resolveDoris(dev.getId(), "doris-dev-50");
        assertEquals(29030, resolvedDoris50.connectionConfig().get("queryPort"));

        // 2. GET /api/v1/explorer/clusters?environment=prod_exp returns ONLY prod_exp clusters
        mockMvc.perform(get("/api/v1/explorer/clusters")
                        .param("environment", "prod_exp"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.kafka.length()").value(1))
                .andExpect(jsonPath("$.data.kafka[0].id").value("kafka-prod-main"))
                .andExpect(jsonPath("$.data.hbase.length()").value(1))
                .andExpect(jsonPath("$.data.hbase[0].id").value("hbase-prod-main"))
                .andExpect(jsonPath("$.data.doris.length()").value(1))
                .andExpect(jsonPath("$.data.doris[0].id").value("doris-prod-main"));

        // 3. Cross-environment cluster access (dev_exp accessing prod_exp Kafka/HBase/Doris) -> 400 CROSS_ENV_REFERENCE_DENIED
        mockMvc.perform(get("/api/v1/explorer/kafka/kafka-prod-main/topics")
                        .header(EnvironmentContextResolver.HEADER_NAME, "dev_exp"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CROSS_ENV_REFERENCE_DENIED"));

        mockMvc.perform(post("/api/v1/explorer/hbase/hbase-prod-main/sql")
                        .header(EnvironmentContextResolver.HEADER_NAME, "dev_exp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sql\":\"SHOW TABLES\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CROSS_ENV_REFERENCE_DENIED"));

        mockMvc.perform(get("/api/v1/explorer/doris/doris-prod-main/databases")
                        .header(EnvironmentContextResolver.HEADER_NAME, "dev_exp"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CROSS_ENV_REFERENCE_DENIED"));

        mockMvc.perform(post("/api/v1/explorer/doris/doris-prod-main/sql")
                        .header(EnvironmentContextResolver.HEADER_NAME, "dev_exp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sql\":\"SHOW DATABASES\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CROSS_ENV_REFERENCE_DENIED"));

        // 4. Read-only POST /sql works via resolveForRead (validates SQL before touching cluster when invalid SQL, and rejects cross-env when valid)
        mockMvc.perform(post("/api/v1/explorer/hbase/hbase-dev-main/sql")
                        .param("environment", "dev_exp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sql\":\"DELETE FROM tbl WHERE rowkey = '1'\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_SQL"));

        mockMvc.perform(post("/api/v1/explorer/doris/doris-dev-main/sql")
                        .param("environment", "dev_exp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sql\":\"DROP TABLE analytics.orders\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_SQL"));

        // 5. Mutating Kafka endpoints (POST /topics and POST /messages) REQUIRE X-BDP-Environment -> 400 MISSING_ENV_HEADER
        mockMvc.perform(post("/api/v1/explorer/kafka/kafka-dev-primary/topics")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"new_topic\",\"partitions\":1,\"replicationFactor\":1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MISSING_ENV_HEADER"));

        mockMvc.perform(post("/api/v1/explorer/kafka/kafka-dev-primary/topics/new_topic/messages")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"key\":\"k1\",\"value\":\"v1\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MISSING_ENV_HEADER"));

        // 6. Internal decrypted target resolution carries SASL credentials & configVersion without exposing them on public DTO
        ExplorerClusterRegistry.ResolvedKafkaExplorerTarget resolved =
                explorerClusterRegistry.resolveKafka(dev.getId(), "kafka-dev-primary");
        assertEquals(1, resolved.info().configVersion());
        assertEquals("dev-kafka-secret-999", resolved.secretConfig().get("saslPassword"));
        assertFalse(resolved.toString().contains("dev-kafka-secret-999"));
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

    private void createCluster(Long envId,
                               String code,
                               String type,
                               boolean makeDefault,
                               Map<String, Object> conn,
                               Map<String, Object> sec) {
        ClusterRequest req = new ClusterRequest();
        req.setClusterCode(code);
        req.setClusterName("Cluster " + code);
        req.setClusterType(type);
        req.setDefaultCluster(makeDefault);
        req.setConnectionConfig(conn);
        req.setSecretConfig(sec);
        req.setVerifyNow(true);
        req.setStatus(BdpClusterEntity.STATUS_ACTIVE);
        clusterService.createCluster(envId, req);
    }

    @Autowired
    private com.bdp.cluster.service.MaintenanceGateService gate;

    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbc;

    @Test
    void mutationsRequireVerifiedClusterAndRejectForeignTopicBeforeClientCreation() throws Exception {
        gate.unlockGate(Map.of());
        var env = ensureEnv("write_exp", "Write env");
        ClusterRequest request = new ClusterRequest();
        request.setClusterCode("pending-exp");
        request.setClusterName("Pending");
        request.setClusterType("KAFKA");
        request.setConnectionConfig(Map.of("bootstrapServers", "broker:9092"));
        var pending = clusterService.createCluster(env.getId(), request);
        String path = "/api/v1/explorer/kafka/pending-exp/topics";
        mockMvc.perform(post(path).header(EnvironmentContextResolver.HEADER_NAME, "write_exp")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"events\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CLUSTER_VERIFICATION_REQUIRED"));
        mockMvc.perform(post(path + "/events/messages").header(EnvironmentContextResolver.HEADER_NAME, "write_exp")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"value\":\"v\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CLUSTER_VERIFICATION_REQUIRED"));
        clusterService.verifyCluster(env.getId(), pending.getId(), true);
        explorerClusterRegistry.resolveKafkaForWrite(env.getId(), "pending-exp", "events");
        var foreign = ensureEnv("foreign_exp", "Foreign env");
        createCluster(foreign.getId(), "other-exp", "KAFKA", true, Map.of("bootstrapServers", "broker:9092"), Map.of());
        jdbc.update("UPDATE bdp_cluster SET physical_cluster_id='phys-pending-exp' WHERE cluster_code='other-exp'");
        BdpException ex = assertThrows(BdpException.class,
                () -> explorerClusterRegistry.resolveKafkaForWrite(foreign.getId(), "other-exp", "events"));
        assertEquals("CROSS_ENV_STORAGE_COLLISION", ex.getErrorCode());
        jdbc.update("""
                INSERT INTO bdp_datasource (environment_id,cluster_id,datasource_code,datasource_name,datasource_type,
                  connection_config,table_name,status,physical_verified) VALUES (?,?,'explorer_pending','Pending',
                  'KAFKA','{}','events','PENDING_VERIFICATION',0)
                """, env.getId(), pending.getId());
        String id = "ds-" + jdbc.queryForObject("SELECT id FROM bdp_datasource WHERE datasource_code='explorer_pending'", Long.class);
        assertEquals("DATASOURCE_VERIFICATION_REQUIRED", assertThrows(BdpException.class,
                () -> explorerClusterRegistry.resolveKafkaForWrite(env.getId(), id, "events")).getErrorCode());
    }
}
