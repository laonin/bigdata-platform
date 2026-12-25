package com.bdp.server;

import com.bdp.common.domain.DatasourceType;
import com.bdp.datasource.dto.DatasourceRequest;
import com.bdp.datasource.repository.BdpDatasourceRepository;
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
 * Task 1.2 verification: /api/v1/datasources multi-format Kafka, HBASE_LOOKUP versioning,
 * real connectivity verification, and invalid/unreachable parameter rejection.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("h2")
class DatasourceAssetApiTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private BdpDatasourceRepository datasourceRepository;

    @BeforeEach
    void cleanDb() {
        datasourceRepository.deleteAll();
    }

    @Test
    void registersFlatJsonKafkaAndHotLoadableHBaseLookupWithVersionBump() throws Exception {
        LiveWsl.require(9092, 2181);
        // 1. Register flat-json Kafka source against live WSL2 Kafka 127.0.0.1:9092
        DatasourceRequest kafkaReq = new DatasourceRequest();
        kafkaReq.setDatasourceCode("kafka_fin_ledger");
        kafkaReq.setDatasourceName("Financial Ledger Multi-Table Stream");
        kafkaReq.setDatasourceType(DatasourceType.KAFKA);
        kafkaReq.setEventFormat("flat-json");
        kafkaReq.setDiscriminatorField("table_name");
        kafkaReq.setCandidateDimensions(List.of("user_id", "currency", "channel"));
        kafkaReq.setConnectionConfig(Map.of("bootstrapServers", "127.0.0.1:9092", "topic", "bdp_fin_events"));
        kafkaReq.setSchemaMetadata(Map.of(
                "tableName", "fin_ledger",
                "fields", Map.of("user_id", "STRING", "currency", "STRING", "amount", "DECIMAL", "biz_type", "STRING", "event_time", "BIGINT")
        ));
        kafkaReq.setStorageBinding(Map.of("offlineType", "DORIS", "database", "bdp_dw", "table", "dwd_fin_ledger"));
        kafkaReq.setVerifyConnectivity(true);

        MvcResult kafkaRes = mockMvc.perform(post("/api/v1/datasources").header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(kafkaReq)))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode kafkaJson = objectMapper.readTree(kafkaRes.getResponse().getContentAsString());
        assertEquals("OK", kafkaJson.path("code").asText());
        assertEquals("flat-json", kafkaJson.path("data").path("eventFormat").asText());
        assertEquals("table_name", kafkaJson.path("data").path("discriminatorField").asText());
        assertEquals(3, kafkaJson.path("data").path("candidateDimensions").size());
        assertEquals(1, kafkaJson.path("data").path("version").asInt());

        // 2. Register HBASE_LOOKUP asset against live WSL2 ZooKeeper 127.0.0.1:2181
        DatasourceRequest hbaseReq = new DatasourceRequest();
        hbaseReq.setDatasourceCode("dim_fx_rate");
        hbaseReq.setDatasourceName("HBase Live FX Rate Lookup");
        hbaseReq.setDatasourceType(DatasourceType.HBASE_LOOKUP);
        hbaseReq.setConnectionConfig(Map.of(
                "zkQuorum", "127.0.0.1",
                "zkPort", 2181,
                "tableName", "dim_fx_rate",
                "cacheTtlSeconds", 30
        ));
        hbaseReq.setSchemaMetadata(Map.of(
                "rowKeyRule", "${currency}",
                "columnFamily", "cf",
                "qualifiers", List.of("rate_usd", "updated_at")
        ));
        hbaseReq.setVerifyConnectivity(true);

        MvcResult hbaseRes = mockMvc.perform(post("/api/v1/datasources").header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(hbaseReq)))
                .andExpect(status().isOk())
                .andReturn();

        long hbaseId = objectMapper.readTree(hbaseRes.getResponse().getContentAsString()).path("data").path("id").asLong();
        assertTrue(hbaseId > 0);

        // 3. Update HBASE_LOOKUP and verify monotonic version increment (1 -> 2) for Flink hot-reload
        hbaseReq.setDatasourceName("HBase Live FX Rate Lookup v2");
        MvcResult updatedRes = mockMvc.perform(put("/api/v1/datasources/" + hbaseId).header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(hbaseReq)))
                .andExpect(status().isOk())
                .andReturn();

        assertEquals(2, objectMapper.readTree(updatedRes.getResponse().getContentAsString())
                .path("data").path("version").asInt());
    }

    @Test
    void rejectsIncompleteOrUnreachableDatasourceWithoutPersisting() throws Exception {
        // 1. Missing discriminatorField for flat-json -> 400
        DatasourceRequest incomplete = new DatasourceRequest();
        incomplete.setDatasourceCode("bad_flat_kafka");
        incomplete.setDatasourceName("Incomplete Flat Kafka");
        incomplete.setDatasourceType(DatasourceType.KAFKA);
        incomplete.setEventFormat("flat-json");
        incomplete.setConnectionConfig(Map.of("bootstrapServers", "127.0.0.1:9092", "topic", "t1"));
        incomplete.setCandidateDimensions(List.of("user_id"));

        mockMvc.perform(post("/api/v1/datasources").header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(incomplete)))
                .andExpect(status().isBadRequest());
        assertEquals(0, datasourceRepository.count());

        // 2. Unreachable endpoint -> 400 and no DB write
        DatasourceRequest unreachable = new DatasourceRequest();
        unreachable.setDatasourceCode("unreachable_kafka");
        unreachable.setDatasourceName("Unreachable Broker");
        unreachable.setDatasourceType(DatasourceType.KAFKA);
        unreachable.setEventFormat("canal-json");
        unreachable.setCandidateDimensions(List.of("user_id"));
        unreachable.setConnectionConfig(Map.of("bootstrapServers", "127.0.0.1:19999", "topic", "t1"));
        unreachable.setVerifyConnectivity(true);

        MvcResult res = mockMvc.perform(post("/api/v1/datasources").header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(unreachable)))
                .andExpect(status().isBadRequest())
                .andReturn();
        assertEquals("DATASOURCE_UNREACHABLE",
                objectMapper.readTree(res.getResponse().getContentAsString()).path("code").asText());
        assertEquals(0, datasourceRepository.count());
    }
}
