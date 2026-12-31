package com.bdp.server;

import com.bdp.common.domain.DatasourceType;
import com.bdp.datasource.dto.DatasourceRequest;
import com.bdp.datasource.dto.DatasourceResponse;
import com.bdp.datasource.repository.BdpDatasourceRepository;
import com.bdp.datasource.service.DatasourceService;
import com.bdp.feature.dto.*;
import com.bdp.feature.repository.BdpFeatureLoadAckRepository;
import com.bdp.feature.repository.BdpFeatureMetaRepository;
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
 * Task 2.4 verification:
 * - Two-stage mandatory Core Logic & Code Review confirmation gate (ZERO writes to bdp_feature_meta before confirm)
 * - Draft revision & unsafe edit blocking
 * - Explicit confirm writes status = 0, locks T0, triggers Python backfill runner to READY
 * - Idempotent Flink subtask ACK callback transitions status 0 -> 1 (ONLINE)
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("h2")
class FeatureReviewGateAndBackfillTest extends BackfillTestAssets {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private DatasourceService datasourceService;

    @Autowired
    private BdpDatasourceRepository datasourceRepository;

    @Autowired
    private BdpFeatureMetaRepository featureMetaRepository;

    @Autowired
    private BdpFeatureLoadAckRepository loadAckRepository;

    @Autowired private com.bdp.jobops.service.AttemptPersistenceService persistence;
    @Autowired private com.bdp.jobops.repository.BdpComputeJobRepository jobs;
    @Autowired private com.bdp.feature.service.FeatureOnboardingService onboarding;

    private DatasourceResponse kafkaSource;

    @BeforeEach
    void setup() throws Exception {
        loadAckRepository.deleteAll();
        featureMetaRepository.deleteAll();
        datasourceRepository.deleteAll();

        DatasourceRequest kafka = new DatasourceRequest();
        kafka.setDatasourceCode("kafka_fin_ledger");
        kafka.setDatasourceName("Financial Ledger");
        kafka.setDatasourceType(DatasourceType.KAFKA);
        kafka.setEventFormat("flat-json");
        kafka.setDiscriminatorField("table_name");
        kafka.setCandidateDimensions(List.of("user_id", "currency", "channel"));
        kafka.setConnectionConfig(Map.of("bootstrapServers", "127.0.0.1:9092", "topic", "bdp_fin_events"));
        kafka.setSchemaMetadata(Map.of("tableName", "fin_ledger", "fields", Map.of("amount", "DECIMAL")));
        kafka.setVerifyConnectivity(false);
        kafkaSource = datasourceService.create(kafka);

        DatasourceRequest hbase = new DatasourceRequest();
        hbase.setDatasourceCode("dim_fx_rate");
        hbase.setDatasourceName("FX Rate");
        hbase.setDatasourceType(DatasourceType.HBASE_LOOKUP);
        hbase.setConnectionConfig(Map.of("zkQuorum", "127.0.0.1", "zkPort", 2181, "tableName", "dim_fx_rate"));
        hbase.setSchemaMetadata(Map.of("rowKeyRule", "${currency}", "columnFamily", "cf", "qualifiers", List.of("rate_usd")));
        hbase.setVerifyConnectivity(false);
        datasourceService.create(hbase);
        hbaseSinkId = storage(DatasourceType.HBASE_SINK, "bdp_rt_feature_store");
        offlineId = storage(DatasourceType.DORIS, "fin_ledger");
        activeAttempt(2, "flink-job-abc");
    }

    @Test
    void enforcesMandatoryReviewGateTriggersBackfillAndHandlesIdempotentFlinkAck() throws Exception {
        // Step 1: Create DRAFT_REVIEW feature
        FeatureDraftRequest draftReq = new FeatureDraftRequest();
        draftReq.setPrompt("按用戶計算歷史至今 USD 出金總額（關聯 HBase 匯率表）");
        draftReq.setDatasourceId(kafkaSource.getId());
        draftReq.setJobId(10L);
        draftReq.setSinkDatasourceId(hbaseSinkId);
        draftReq.setDimensions(List.of("user_id"));

        MvcResult draftRes = mockMvc.perform(post("/api/v1/features/draft").header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(draftReq)))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode draftData = objectMapper.readTree(draftRes.getResponse().getContentAsString()).path("data");
        String draftId = draftData.path("draftId").asText();
        assertEquals("DRAFT_REVIEW", draftData.path("stage").asText());
        assertTrue(draftData.path("validationResult").path("valid").asBoolean());
        assertNotNull(draftData.path("coreLogicSummary").path("formulaDescription").asText());
        // CRITICAL GATE CHECK: Zero rows in bdp_feature_meta before explicit confirmation!
        assertEquals(0, featureMetaRepository.count());

        // Step 2: Reject unsafe manual edit during code review
        FeatureDraftUpdateRequest unsafeEdit = new FeatureDraftUpdateRequest();
        unsafeEdit.setExpectedRevision(draftData.path("revision").asInt());
        unsafeEdit.setEditedGroovyScript(draftData.path("groovyScript").asText()
                .replace("return enriched", "System.exit(0)\n    return enriched"));

        mockMvc.perform(put("/api/v1/features/draft/" + draftId).header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(unsafeEdit)))
                .andExpect(status().isBadRequest());
        assertEquals(0, featureMetaRepository.count());

        // Step 3: Valid revision expanding dimensions to ["user_id", "currency"]
        FeatureDraftUpdateRequest validRevision = new FeatureDraftUpdateRequest();
        validRevision.setExpectedRevision(draftData.path("revision").asInt());
        validRevision.setDimensions(List.of("user_id", "currency"));

        MvcResult revisedRes = mockMvc.perform(put("/api/v1/features/draft/" + draftId).header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validRevision)))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode revisedData = objectMapper.readTree(revisedRes.getResponse().getContentAsString()).path("data");
        assertEquals(2, revisedData.path("revision").asInt());
        assertEquals(2, revisedData.path("coreLogicSummary").path("dimensions").size());
        // Still ZERO rows in bdp_feature_meta before confirmation!
        assertEquals(0, featureMetaRepository.count());

        // Step 4: Explicit user confirmation -> persists status = 0, locks T0, runs Python backfill -> READY
        FeatureConfirmRequest confirmReq = new FeatureConfirmRequest();
        confirmReq.setExpectedRevision(revisedData.path("revision").asInt());
        confirmReq.setConfirmedBy("lead-engineer");
        confirmReq.setCutoffTs(1766400000000L);
        confirmReq.setDryRunBackfill(true);

        MvcResult preview = mockMvc.perform(post("/api/v1/features/draft/" + draftId + "/confirm")
                        .header("X-BDP-Environment", "default").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(confirmReq)))
                .andExpect(status().isOk()).andReturn();
        var result = objectMapper.readTree(preview.getResponse().getContentAsString()).path("data");
        assertEquals("DRY_RUN_COMPLETED", result.path("backfillStatus").asText());
        assertFalse(result.hasNonNull("id"));
        assertEquals(0, featureMetaRepository.count());
        confirmReq.setDryRunBackfill(false);
        MvcResult confirmRes = mockMvc.perform(post("/api/v1/features/draft/" + draftId + "/confirm").header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(confirmReq)))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode confirmed = objectMapper.readTree(confirmRes.getResponse().getContentAsString()).path("data");
        long featureId = confirmed.path("id").asLong();
        assertEquals(0, confirmed.path("status").asInt());
        assertEquals("READY", confirmed.path("backfillStatus").asText());
        assertEquals(1766400000000L, confirmed.path("cutoffTs").asLong());
        assertEquals(1, featureMetaRepository.count());

        assertEquals("REDEPLOY_REQUIRED",confirmed.path("errorMessage").asText());
        long replayId = relaunchWithReplay();
        // Step 5: Idempotent Flink subtask ACK callbacks (parallelism = 2)
        FeatureLoadAckRequest ack0 = new FeatureLoadAckRequest();
        ack0.setFeatureId(featureId);
        ack0.setFeatureVersion(1);
        ack0.setAttemptId(replayId);
        ack0.setJobId("flink-job-abc");
        ack0.setSubtaskIndex(0);
        ack0.setTotalSubtasks(2);
        ack0.setAckStatus("SUCCESS");
        ack0.setCatchupCompleted(true);
        ack0.setCheckpointId(7L);

        MvcResult ack0Res = mockMvc.perform(post("/api/v1/features/callback/load-ack").header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(ack0)))
                .andExpect(status().isOk())
                .andReturn();
        // Only 1 of 2 subtasks acked -> still status = 0
        assertEquals(0, objectMapper.readTree(ack0Res.getResponse().getContentAsString()).path("data").path("status").asInt());

        FeatureLoadAckRequest ack1 = new FeatureLoadAckRequest();
        ack1.setFeatureId(featureId);
        ack1.setFeatureVersion(1);
        ack1.setAttemptId(replayId);
        ack1.setJobId("flink-job-abc");
        ack1.setSubtaskIndex(1);
        ack1.setTotalSubtasks(2);
        ack1.setAckStatus("SUCCESS");
        ack1.setCatchupCompleted(true);
        ack1.setCheckpointId(7L);

        MvcResult ack1Res = mockMvc.perform(post("/api/v1/features/callback/load-ack").header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(ack1)))
                .andExpect(status().isOk())
                .andReturn();
        // Both subtasks acked -> status = 1 (ONLINE)
        assertEquals(1, objectMapper.readTree(ack1Res.getResponse().getContentAsString()).path("data").path("status").asInt());

        // Duplicate ACK retry -> idempotent, still 2 rows in ack table & status = 1
        mockMvc.perform(post("/api/v1/features/callback/load-ack").header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(ack1)))
                .andExpect(status().isOk());
        assertEquals(2, loadAckRepository.count());
        assertEquals(7L, jdbc.queryForObject("SELECT post_catchup_checkpoint_id FROM bdp_job_submission_attempt WHERE id=? AND catchup_completed=1", Long.class,replayId));

        // A rejected attempt must roll back job, attempt and feature changes as a unit.
        jdbc.update("UPDATE bdp_job_submission_attempt SET status='CANCELED' WHERE id=?",replayId);
        var job = jobs.findById(10L).orElseThrow();
        var source = assets.resolveDatasourceFullSpec(1L,kafkaSource.getId()).sourceBinding();
        var wrong = new com.bdp.common.spi.JobCutoverProvider.Subscription(List.of(),35,false);
        var offsets = objectMapper.writeValueAsString(Map.of(source.topic() + ":0", 12));
        var replay = new com.bdp.jobops.service.AttemptPersistenceService.ReplayPlan(
                1766400000000L,1766400000000L,0,1766399100000L);
        var failure = assertThrows(com.bdp.common.exception.BdpException.class, () ->
                persistence.createLaunchAttemptInNewTx(job,"SESSION_REST",replay,900000L,offsets,wrong));
        assertEquals("ATTEMPT_SOURCE_MISMATCH",failure.getErrorCode());
        assertEquals(replayId,jobs.findById(10L).orElseThrow().getActiveAttemptId());
        assertEquals(1,onboarding.getFeature(featureId).getStatus());
        var plan = new com.bdp.common.spi.JobCutoverProvider.Subscription(List.of(source),35,false);
        var next = persistence.createLaunchAttemptInNewTx(job,"SESSION_REST",replay,900000L,offsets,plan).attempt();
        assertEquals(next.getId(), jobs.findById(10L).orElseThrow().getActiveAttemptId());
        assertEquals(0,onboarding.getFeature(featureId).getStatus());
        assertFalse(next.isCatchupCompleted());
        assertNull(next.getPostCatchupCheckpointId());
        assertEquals(1,onboarding.buildMetadataSnapshotForJob(1L,10L,next.getId()).getFeatures().size());
        assertThrows(com.bdp.common.exception.BdpException.class, () -> onboarding.handleLoadAck(ack1));
    }
}
