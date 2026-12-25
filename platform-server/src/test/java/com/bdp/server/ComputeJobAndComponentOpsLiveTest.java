package com.bdp.server;

import com.bdp.common.domain.DatasourceType;
import com.bdp.datasource.dto.DatasourceRequest;
import com.bdp.datasource.dto.DatasourceResponse;
import com.bdp.datasource.repository.BdpDatasourceRepository;
import com.bdp.datasource.service.DatasourceService;
import com.bdp.jobops.dto.ComputeJobLaunchRequest;
import com.bdp.jobops.repository.BdpComputeJobRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Task 1.3 verification:
 * - Live ComponentOpsProvider SPI probes against running WSL2 Kafka 4.4.0, HBase 3.0.1, Flink 2.3.1, Doris 4.2.0
 * - Multi-source Flink compute job launch under /api/v1/jobs
 */
@SpringBootTest(properties = "bdp.cluster.seed.enabled=true")
@AutoConfigureMockMvc
@ActiveProfiles("h2")
class ComputeJobAndComponentOpsLiveTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private DatasourceService datasourceService;

    @Autowired
    private BdpDatasourceRepository datasourceRepository;

    @Autowired
    private BdpComputeJobRepository computeJobRepository;

    @Autowired
    private com.bdp.cluster.service.ClusterService clusters;

    @Autowired
    private com.bdp.jobops.submitter.RuntimeArguments runtimeArguments;

    @BeforeEach
    void setup() {
        computeJobRepository.deleteAll();
        datasourceRepository.deleteAll();
    }

    @Test
    void inspectsAllFourLiveWslComponentsViaOpsProviderSpi() throws Exception {
        LiveWsl.require(9092, 2181, 16010, 8081, 9030, 8030, 8040);
        // Verify 4 SPI providers are registered
        MvcResult providersRes = mockMvc.perform(get("/api/v1/ops/providers"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode providers = objectMapper.readTree(providersRes.getResponse().getContentAsString()).path("data");
        assertEquals(4, providers.size());

        // Probe all 4 live WSL2 components: Kafka 9092, HBase 16010/2181, Flink 8081, Doris 9030/8030/8040
        mockMvc.perform(post("/api/v1/ops/components/probe").header("X-BDP-Environment", "default"))
                .andExpect(status().isOk());
        MvcResult healthRes = mockMvc.perform(get("/api/v1/ops/components"))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode components = objectMapper.readTree(healthRes.getResponse().getContentAsString()).path("data");
        assertEquals(4, components.size());

        for (JsonNode comp : components) {
            String type = comp.path("componentType").asText();
            String status = comp.path("status").asText();
            assertEquals("UP", status,
                    "Expected live WSL2 component " + type + " to be UP, but got: " + comp.toPrettyString());
            if ("FLINK".equals(type)) {
                assertTrue(comp.path("metrics").path("slotsTotal").asInt() >= 1);
            } else if ("KAFKA".equals(type)) {
                assertTrue(comp.path("metrics").path("brokerCount").asInt() >= 1);
            } else if ("HBASE".equals(type)) {
                assertTrue(comp.path("metrics").path("zkReachable").asBoolean());
            } else if ("DORIS".equals(type)) {
                assertTrue(comp.path("metrics").path("queryPortReachable").asBoolean());
            }
        }
    }

    @Test
    void launchesMultiSourceFlinkJobAgainstLiveFlinkRestApi() throws Exception {
        LiveWsl.require(9092, 8081, 9030);
        // Flink main must fetch bootstrap-spec before the REST submission can complete.
        var callback = java.net.URI.create(runtimeArguments.validateCallback(Map.of()));
        int port = callback.getPort() > 0 ? callback.getPort() : ("https".equals(callback.getScheme()) ? 443 : 80);
        LiveWsl.require(callback.getHost(), port);
        for (String code : List.of("kafka-default", "doris-default", "flink-default")) {
            var cluster = clusters.getClusterByCode(1L, code);
            assertTrue(clusters.verifyCluster(1L, cluster.getId(), true).reachable());
        }
        DatasourceResponse ds1 = registerKafka("kafka_ledger_a", "flat-json", "table_name");
        DatasourceResponse ds2 = registerKafka("kafka_orders_b", "canal-json", null);

        DatasourceRequest dorisSinkReq = new DatasourceRequest();
        dorisSinkReq.setDatasourceCode("doris_feature_sink");
        dorisSinkReq.setDatasourceName("Doris Feature Sink");
        dorisSinkReq.setDatasourceType(DatasourceType.DORIS_SINK);
        dorisSinkReq.setConnectionConfig(Map.of("host", "127.0.0.1", "queryPort", 9030, "database", "bdp_dw", "table", "ads_bdp_feature_result"));
        dorisSinkReq.setVerifyConnectivity(true);
        DatasourceResponse sink = datasourceService.create(dorisSinkReq);

        ComputeJobLaunchRequest jobReq = new ComputeJobLaunchRequest();
        jobReq.setJobCode("bdp_rt_feature_job_01");
        jobReq.setJobName("Multi-Source Dynamic Feature Engine");
        jobReq.setFlinkClusterCode("flink-default");
        jobReq.setDatasourceIds(List.of(ds1.getId(), ds2.getId()));
        jobReq.setSinkIds(List.of(sink.getId()));
        jobReq.setParallelism(2);

        MvcResult res = mockMvc.perform(post("/api/v1/jobs").header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(jobReq)))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode data = objectMapper.readTree(res.getResponse().getContentAsString()).path("data");
        assertTrue(List.of("SUBMITTING", "RUNNING").contains(data.path("status").asText()));
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(45);
        do {
            var synced = mockMvc.perform(post("/api/v1/jobs/{id}/sync", data.path("id").asLong())
                            .header("X-BDP-Environment", "default"))
                    .andExpect(status().isOk()).andReturn();
            data = objectMapper.readTree(synced.getResponse().getContentAsString()).path("data");
            if (!"SUBMITTING".equals(data.path("status").asText())) break;
            Thread.sleep(500);
        } while (System.nanoTime() < deadline);
        assertEquals("RUNNING", data.path("status").asText());
        assertEquals(2, data.path("datasourceIds").size());
        assertNotNull(data.path("flinkJobId").asText());
        assertEquals("flink-default", data.path("flinkClusterCode").asText());
        var cluster = clusters.getCluster(1L, data.path("flinkClusterId").asLong());
        assertTrue(String.valueOf(cluster.getLastHealth().get("detectedVersion")).startsWith("2."));
    }

    private DatasourceResponse registerKafka(String code, String format, String discriminator) {
        DatasourceRequest req = new DatasourceRequest();
        req.setDatasourceCode(code);
        req.setDatasourceName(code);
        req.setDatasourceType(DatasourceType.KAFKA);
        req.setEventFormat(format);
        req.setDiscriminatorField(discriminator);
        req.setCandidateDimensions(List.of("user_id", "currency"));
        req.setConnectionConfig(Map.of("bootstrapServers", "127.0.0.1:9092", "topic", "topic_" + code));
        req.setVerifyConnectivity(true);
        return datasourceService.create(req);
    }
}
