package com.bdp.server;

import com.bdp.common.domain.DatasourceType;
import com.bdp.jobops.service.ComputeJobService;
import com.bdp.jobops.service.KafkaLaunchSnapshotService;
import com.bdp.jobops.submitter.FlinkJobSubmitter;
import com.bdp.jobops.submitter.RuntimeArguments;
import com.bdp.jobops.submitter.SubmissionResult;
import com.bdp.datasource.dto.DatasourceRequest;
import com.bdp.datasource.dto.DatasourceResponse;
import com.bdp.datasource.repository.BdpDatasourceRepository;
import com.bdp.datasource.service.DatasourceService;
import com.bdp.feature.dto.*;
import com.bdp.feature.repository.BdpFeatureLoadAckRepository;
import com.bdp.feature.repository.BdpFeatureMetaRepository;
import com.bdp.feature.repository.BdpFeatureVerifyLogRepository;
import com.bdp.feature.service.FeatureStorageAccessor;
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

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Task 4.1 verification:
 * - Single & composite dimension live value query matching CompositeKeyEncoder ordering
 * - Doris offline recalculation reconciliation PASSED vs FAILED tolerance checks
 * - Persistence and retrieval of bdp_feature_verify_log history
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("h2")
class FeatureInspectionAndReconciliationTest extends BackfillTestAssets {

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

    @Autowired
    private BdpFeatureVerifyLogRepository verifyLogRepository;


    private DatasourceResponse kafkaSource;
    private long compositeFeatureId;
    private String compositeFeatureCode;
    private long singleDimFeatureId;
    private String singleDimFeatureCode;

    @BeforeEach
    void setup() throws Exception {
        verifyLogRepository.deleteAll();
        loadAckRepository.deleteAll();
        featureMetaRepository.deleteAll();
        datasourceRepository.deleteAll();

        DatasourceRequest kafka = new DatasourceRequest();
        kafka.setDatasourceCode("kafka_fin_ledger_41");
        kafka.setDatasourceName("Financial Ledger Kafka");
        kafka.setDatasourceType(DatasourceType.KAFKA);
        kafka.setEventFormat("flat-json");
        kafka.setDiscriminatorField("table_name");
        kafka.setCandidateDimensions(List.of("user_id", "currency", "channel"));
        kafka.setConnectionConfig(Map.of("bootstrapServers", "127.0.0.1:9092", "topic", "bdp_fin_ledger_rt"));
        kafka.setSchemaMetadata(Map.of("tableName", "fin_ledger", "fields", Map.of("amount", "DECIMAL")));
        kafka.setVerifyConnectivity(false);
        kafkaSource = datasourceService.create(kafka);

        DatasourceRequest doris = new DatasourceRequest();
        doris.setDatasourceCode("doris_fin_ledger_41");
        doris.setDatasourceName("Doris Offline Ledger");
        doris.setDatasourceType(DatasourceType.DORIS);
        doris.setConnectionConfig(Map.of("host", "127.0.0.1", "queryPort", 9030, "database", "bdp_demo", "table", "fin_ledger"));
        doris.setSchemaMetadata(Map.of("tableName", "fin_ledger"));
        doris.setVerifyConnectivity(false);
        offlineId = datasourceService.create(doris).getId();

        DatasourceRequest hbaseFx = new DatasourceRequest();
        hbaseFx.setDatasourceCode("dim_fx_rate");
        hbaseFx.setDatasourceName("HBase FX Rate");
        hbaseFx.setDatasourceType(DatasourceType.HBASE_LOOKUP);
        hbaseFx.setConnectionConfig(Map.of("zkQuorum", "127.0.0.1", "zkPort", 2181, "tableName", "dim_fx_rate"));
        hbaseFx.setSchemaMetadata(Map.of("rowKeyRule", "${currency}", "columnFamily", "cf", "qualifiers", List.of("usd_rate")));
        hbaseFx.setVerifyConnectivity(false);
        datasourceService.create(hbaseFx);

        hbaseSinkId = storage(DatasourceType.HBASE_SINK, "bdp_rt_feature_store");
        dorisSinkId = storage(DatasourceType.DORIS_SINK, "ads_bdp_feature_result");
        activeAttempt(1, "flink-job-41");

        // Create & confirm composite-dimension feature ["user_id", "currency"] on HBASE
        JsonNode compFeature = createAndConfirmOnlineFeature(
                "user_currency_usd_withdraw_sum",
                List.of("user_id", "currency"),
                "HBASE",
                "bdp_rt_feature_store",
                "按用戶和幣種關聯 HBase 匯率表計算歷史至今 USD 出金總額"
        );
        compositeFeatureId = compFeature.path("id").asLong();
        compositeFeatureCode = compFeature.path("featureCode").asText();

        // Create & confirm single-dimension feature ["user_id"] on DORIS
        JsonNode singleFeature = createAndConfirmOnlineFeature(
                "user_withdraw_sum_doris",
                List.of("user_id"),
                "DORIS",
                "ads_bdp_feature_result",
                "按用戶計算歷史至今出金總額"
        );
        singleDimFeatureId = singleFeature.path("id").asLong();
        singleDimFeatureCode = singleFeature.path("featureCode").asText();
    }

    @Test
    void queriesSingleAndCompositeDimensionLiveValuesWithDeterministicKeyEncoding() throws Exception {
        // Composite key lookup: supply map in reverse order {"currency": "BTC", "user_id": "U1001"}
        // Must deterministically encode as "user_id=U1001#currency=BTC" matching feature.dimensions order!
        when(storageAccessor.readOnlineValue(
                eq(1L), eq(hbaseSinkId),
                eq(compositeFeatureCode), eq("user_id=U1001#currency=BTC")))
                .thenReturn(Optional.of(new FeatureStorageAccessor.StoredFeatureValue(
                        "user_id=U1001#currency=BTC",
                        new BigDecimal("100000.00000000"),
                        new BigDecimal("50000.00000000"),
                        new BigDecimal("150000.00000000"),
                        1,
                        1766400000000L,
                        1766400123000L
                )));

        Map<String, String> reversedDims = new LinkedHashMap<>();
        reversedDims.put("currency", "BTC");
        reversedDims.put("user_id", "U1001");
        FeatureValueQueryRequest compReq = new FeatureValueQueryRequest();
        compReq.setDimensions(reversedDims);

        MvcResult res = mockMvc.perform(post("/api/v1/features/" + compositeFeatureId + "/query-value").header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(compReq)))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode data = objectMapper.readTree(res.getResponse().getContentAsString()).path("data");
        assertTrue(data.path("found").asBoolean());
        assertEquals("user_id=U1001#currency=BTC", data.path("compositeKey").asText());
        assertEquals(0, new BigDecimal("100000").compareTo(new BigDecimal(data.path("baseVal").asText())));
        assertEquals(0, new BigDecimal("50000").compareTo(new BigDecimal(data.path("rtDelta").asText())));
        assertEquals(0, new BigDecimal("150000").compareTo(new BigDecimal(data.path("totalVal").asText())));

        // Single-dimension lookup on DORIS
        when(storageAccessor.readOnlineValue(
                eq(1L), eq(dorisSinkId),
                eq(singleDimFeatureCode), eq("user_id=U2002")))
                .thenReturn(Optional.of(new FeatureStorageAccessor.StoredFeatureValue(
                        "user_id=U2002",
                        new BigDecimal("250.00"),
                        new BigDecimal("75.50"),
                        new BigDecimal("325.50"),
                        1,
                        1766400000000L,
                        1766400200000L
                )));

        FeatureValueQueryRequest singleReq = new FeatureValueQueryRequest();
        singleReq.setDimensions(Map.of("user_id", "U2002"));

        MvcResult singleRes = mockMvc.perform(post("/api/v1/features/" + singleDimFeatureId + "/query-value").header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(singleReq)))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode singleData = objectMapper.readTree(singleRes.getResponse().getContentAsString()).path("data");
        assertTrue(singleData.path("found").asBoolean());
        assertEquals("user_id=U2002", singleData.path("compositeKey").asText());
        assertEquals(0, new BigDecimal("325.50").compareTo(new BigDecimal(singleData.path("totalVal").asText())));

        // Missing required dimension -> HTTP 400
        FeatureValueQueryRequest incompleteReq = new FeatureValueQueryRequest();
        incompleteReq.setDimensions(Map.of("user_id", "U1001")); // missing currency
        mockMvc.perform(post("/api/v1/features/" + compositeFeatureId + "/query-value").header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(incompleteReq)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void minimalRelaunchRebuildsTheActualMixedJobAndRejectsStorageDrift(
            @Autowired com.bdp.jobops.repository.BdpJobSubmissionAttemptRepository attempts,
            @Autowired com.bdp.cluster.service.ClusterService clusters,
            @Autowired com.bdp.cluster.context.EnvironmentContextResolver environments,
            @Autowired com.bdp.cluster.service.MaintenanceGateService gate,
            @Autowired com.bdp.common.security.KeytabMaterializer files) throws Exception {
        var window = new FeatureDraftRequest();
        window.setFeatureCode("replay_window");
        window.setDatasourceId(kafkaSource.getId());
        window.setJobId(10L);
        window.setSinkDatasourceId(hbaseSinkId);
        window.setSourceTable("fin_ledger");
        window.setDimensions(List.of("user_id"));
        window.setWindowType("ROLLING");
        window.setWindowSizeSeconds(3600L);
        window.setMetricType("SUM");
        var draft = featureService.createDraft(window);
        var reviewed = new FeatureConfirmRequest();
        reviewed.setExpectedRevision(draft.getRevision());
        featureService.confirmDraft(draft.getDraftId(), reviewed);
        jdbc.update("UPDATE bdp_job_submission_attempt SET status='CANCELED' WHERE job_id=10");
        jdbc.update("""
                INSERT INTO bdp_cluster(environment_id,cluster_code,cluster_name,cluster_type,deployment_mode,
                    connection_config,physical_cluster_id,status,is_default)
                VALUES (1,'test-flink','Flink','FLINK','SESSION_REST','{"deploymentMode":"SESSION_REST","restUrl":"http://localhost:8081"}',
                    'physical-flink','ACTIVE',1)
                """);
        var kafka = org.mockito.Mockito.mock(KafkaLaunchSnapshotService.class);
        var remote = org.mockito.Mockito.mock(FlinkJobSubmitter.class);
        when(remote.supportedMode()).thenReturn("SESSION_REST");
        when(remote.submit(any())).thenReturn(new SubmissionResult(null,null,null,"SUBMITTING"));
        var offsets = Map.of("bdp_fin_ledger_rt:0",42L);
        when(kafka.capture(anyList(),anyLong())).thenReturn(new KafkaLaunchSnapshotService.Snapshot(offsets,false));
        var service = new ComputeJobService(jobRepository,attempts,assets,clusters,environments,gate,attemptPersistence,
                kafka,objectMapper,files,new RuntimeArguments(true,"http://localhost:18080",""),
                Optional.of(featureService),List.of(remote));
        var req = new com.bdp.jobops.dto.ComputeJobLaunchRequest();
        req.setJobCode("job");
        req.setJobName("Job");
        req.setDatasourceIds(List.of(kafkaSource.getId()));
        req.setSinkIds(List.of(hbaseSinkId,dorisSinkId));
        req.setJobConfig(Map.of("pollIntervalMs",5000));
        var launch = service.launchJob(req,"default");
        var boot = service.buildBootstrapSpec(launch.getActiveAttemptId());
        assertEquals(1766400000000L,boot.getCutoverTs());
        assertEquals(boot.getCutoverTs(),boot.getOfflineWatermarkMs());
        assertEquals(3600000L,boot.getMaxWindowLookbackMs());
        assertEquals(1766400000000L - 3600000L - 900000L,boot.getReplayStartTimestampMs());
        assertEquals(offsets,boot.getEndOffsetsAtLaunch());
        assertFalse(boot.isRetentionInsufficient());
        assertEquals(3,featureService.buildMetadataSnapshotForJob(1L,10L,launch.getActiveAttemptId()).getFeatures().size());
        jdbc.update("UPDATE bdp_job_submission_attempt SET status='CANCELED' WHERE id=?",launch.getActiveAttemptId());
        jdbc.update("UPDATE bdp_datasource SET version=version+1 WHERE id=?",offlineId);
        var invalid = assertThrows(com.bdp.common.exception.BdpException.class, () -> service.launchJob(req,"default"));
        assertEquals(409,invalid.getHttpStatus());
        assertEquals("OFFLINE_CUTOVER_MISMATCH",invalid.getErrorCode());
        org.mockito.Mockito.verify(kafka).capture(anyList(),eq(boot.getReplayStartTimestampMs()));
        org.mockito.Mockito.verify(remote).submit(any());
    }

    @Test
    void staleLifetimeCutoffFailsAcceptanceEvenWhenValueAndVersionMatch() throws Exception {
        String key = "user_id=U1001#currency=BTC";
        when(storageAccessor.runDorisOfflineRecalculation(eq(1L),eq(offlineId),anyString()))
                .thenReturn(Map.of(key, BigDecimal.TEN));
        when(storageAccessor.readOnlineValue(1L,hbaseSinkId,compositeFeatureCode,key))
                .thenReturn(Optional.of(new FeatureStorageAccessor.StoredFeatureValue(
                        key,BigDecimal.TEN,BigDecimal.ZERO,BigDecimal.TEN,1,1766399999999L,1766400123000L)));
        var request = new FeatureVerifyRequest();
        request.setCompositeKeys(List.of(key));
        var result = mockMvc.perform(post("/api/v1/features/" + compositeFeatureId + "/verify")
                        .header("X-BDP-Environment","default").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk()).andReturn();
        var data = objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
        assertEquals("FAILED",data.path("verifyStatus").asText());
        assertEquals(1,data.path("mismatchCount").asInt());
        assertEquals(0,data.path("tolerance").decimalValue().signum());
    }

    @Test
    void reconcilesOnlineValuesAgainstDorisOfflineAndLogsPassedAndFailedRuns() throws Exception {
        // Case 1: All sampled composite keys within tolerance -> PASSED
        String keyBtc = "user_id=U1001#currency=BTC";
        String keyEth = "user_id=U1001#currency=ETH";

        when(storageAccessor.runDorisOfflineRecalculation(eq(1L), eq(offlineId), anyString()))
                .thenReturn(Map.of(
                        keyBtc, new BigDecimal("150000.00000000"),
                        keyEth, new BigDecimal("12000.00050000")
                ));
        when(storageAccessor.readOnlineValue(eq(1L), eq(hbaseSinkId),
                eq(compositeFeatureCode), eq(keyBtc)))
                .thenReturn(Optional.of(new FeatureStorageAccessor.StoredFeatureValue(
                        keyBtc, new BigDecimal("100000"), new BigDecimal("50000"), new BigDecimal("150000.00000000"),
                        1, 1766400000000L, 1766400123000L)));
        when(storageAccessor.readOnlineValue(eq(1L), eq(hbaseSinkId),
                eq(compositeFeatureCode), eq(keyEth)))
                .thenReturn(Optional.of(new FeatureStorageAccessor.StoredFeatureValue(
                        keyEth, new BigDecimal("4000"), new BigDecimal("8000"), new BigDecimal("12000.00000000"),
                        1, 1766400000000L, 1766400123000L)));

        FeatureVerifyRequest passReq = new FeatureVerifyRequest();
        passReq.setDiagnosticOnly(true);
        passReq.setTolerance(new BigDecimal("0.001"));
        passReq.setSampleKeys(List.of(
                Map.of("user_id", "U1001", "currency", "BTC"),
                Map.of("user_id", "U1001", "currency", "ETH")
        ));

        MvcResult passRes = mockMvc.perform(post("/api/v1/features/" + compositeFeatureId + "/verify").header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(passReq)))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode passData = objectMapper.readTree(passRes.getResponse().getContentAsString()).path("data");
        assertEquals("PASSED", passData.path("verifyStatus").asText());
        assertEquals(2, passData.path("sampleCount").asInt());
        assertEquals(0, passData.path("mismatchCount").asInt());
        assertEquals(2, passData.path("items").size());

        passReq.setDiagnosticOnly(false);
        // Case 2: One composite key exceeds tolerance -> FAILED with mismatched key details
        when(storageAccessor.runDorisOfflineRecalculation(eq(1L), eq(offlineId), anyString()))
                .thenReturn(Map.of(
                        keyBtc, new BigDecimal("150000.00000000"),
                        keyEth, new BigDecimal("12500.00000000") // 500 USD mismatch!
                ));

        MvcResult failRes = mockMvc.perform(post("/api/v1/features/" + compositeFeatureId + "/verify").header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(passReq)))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode failData = objectMapper.readTree(failRes.getResponse().getContentAsString()).path("data");
        assertEquals("FAILED", failData.path("verifyStatus").asText());
        assertEquals(2, failData.path("sampleCount").asInt());
        assertEquals(1, failData.path("mismatchCount").asInt());

        JsonNode mismatched = null;
        for (JsonNode item : failData.path("items")) {
            if (keyEth.equals(item.path("compositeKey").asText())) {
                mismatched = item;
            }
        }
        assertNotNull(mismatched);
        assertFalse(mismatched.path("passed").asBoolean());
        assertEquals(0, new BigDecimal("500").compareTo(new BigDecimal(mismatched.path("delta").asText())));

        // Verify persisted logs in bdp_feature_verify_log via GET /verify-logs
        MvcResult logsRes = mockMvc.perform(get("/api/v1/features/" + compositeFeatureId + "/verify-logs"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode logs = objectMapper.readTree(logsRes.getResponse().getContentAsString()).path("data");
        assertEquals(2, logs.size());
    }

    @Test
    void reconciles7DayRollingStdDevAndChannelDoDWithAccurateOfflineSqlAndEdgeCases() throws Exception {
        // 1. Create & confirm 7-day rolling Welford STDDEV feature (user_id)
        FeatureDraftRequest stdDraftReq = new FeatureDraftRequest();
        stdDraftReq.setFeatureCode("user_usd_withdraw_7d_stddev_test");
        stdDraftReq.setPrompt("關聯 HBase 匯率表，按用戶 user_id 計算近7天 USD 出金金額標準差 (Welford STDDEV)");
        stdDraftReq.setDatasourceId(kafkaSource.getId());
        stdDraftReq.setDimensions(List.of("user_id"));
        stdDraftReq.setMetricType("STDDEV");
        stdDraftReq.setWindowType("ROLLING");
        stdDraftReq.setWindowSizeSeconds(604800L);
        stdDraftReq.setStorageType("HBASE");
        stdDraftReq.setTargetTable("bdp_rt_feature_store");

        JsonNode stdFeature = confirmAndAckFeature(stdDraftReq);
        long stdId = stdFeature.path("id").asLong();
        String stdCode = stdFeature.path("featureCode").asText();

        // Capture the generated offline SQL and verify it applies the 7-day rolling bucket window + STDDEV_POP
        when(storageAccessor.runDorisOfflineRecalculation(eq(1L), eq(offlineId), argThat(sql ->
                sql != null && sql.contains("STDDEV_POP") && sql.contains("key_anchors") && sql.contains("518400000"))))
                .thenReturn(Map.of(
                        "user_id=U1001", new BigDecimal("38791.10722833"),
                        "user_id=U1002", new BigDecimal("0.00000000") // single-sample edge case -> 0
                ));
        when(storageAccessor.readOnlineValue(eq(1L), eq(hbaseSinkId),
                eq(stdCode), eq("user_id=U1001")))
                .thenReturn(Optional.of(new FeatureStorageAccessor.StoredFeatureValue(
                        "user_id=U1001", BigDecimal.ZERO, new BigDecimal("162000"), new BigDecimal("38791.10722833"),
                        1, 1766400000000L, 1766400123000L)));
        when(storageAccessor.readOnlineValue(eq(1L), eq(hbaseSinkId),
                eq(stdCode), eq("user_id=U1002")))
                .thenReturn(Optional.of(new FeatureStorageAccessor.StoredFeatureValue(
                        "user_id=U1002", BigDecimal.ZERO, new BigDecimal("25000"), new BigDecimal("0.00000000"),
                        1, 1766400000000L, 1766400123000L)));

        FeatureVerifyRequest stdVerifyReq = new FeatureVerifyRequest();
        stdVerifyReq.setTolerance(new BigDecimal("0.001"));
        stdVerifyReq.setSampleKeys(List.of(Map.of("user_id", "U1001"), Map.of("user_id", "U1002")));

        MvcResult stdVerifyRes = mockMvc.perform(post("/api/v1/features/" + stdId + "/verify").header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(stdVerifyReq)))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode stdVerifyData = objectMapper.readTree(stdVerifyRes.getResponse().getContentAsString()).path("data");
        assertEquals("PASSED", stdVerifyData.path("verifyStatus").asText());
        assertEquals(2, stdVerifyData.path("sampleCount").asInt());
        assertEquals(0, stdVerifyData.path("mismatchCount").asInt());
        assertTrue(stdVerifyData.path("offlineSql").asText().contains("STDDEV_POP"));

        // 2. Create & confirm Channel DoD Daily Growth Rate feature (user_id + channel)
        FeatureDraftRequest dodDraftReq = new FeatureDraftRequest();
        dodDraftReq.setFeatureCode("user_channel_withdraw_dod_test");
        dodDraftReq.setPrompt("按用戶 user_id 與渠道 channel 統計出金金額日環比增長率 (DoD)");
        dodDraftReq.setDatasourceId(kafkaSource.getId());
        dodDraftReq.setDimensions(List.of("user_id", "channel"));
        dodDraftReq.setMetricType("DOD");
        dodDraftReq.setWindowType("PERIOD_COMPARE");
        dodDraftReq.setStorageType("HBASE");
        dodDraftReq.setTargetTable("bdp_rt_feature_store");

        JsonNode dodFeature = confirmAndAckFeature(dodDraftReq);
        long dodId = dodFeature.path("id").asLong();
        String dodCode = dodFeature.path("featureCode").asText();
        // Verify DoD no longer triggers raw-SUM baseline backfill that pollutes total_val
        assertEquals("NONE", dodFeature.path("backfillStatus").asText());

        // Verify generated offline SQL uses day buckets (86400000) + zero-division guard + ROUND((curr-prev)/prev, 6)
        when(storageAccessor.runDorisOfflineRecalculation(eq(1L), eq(offlineId), argThat(sql ->
                sql != null && sql.contains("86400000") && sql.contains("CASE WHEN COALESCE(p.bucket_sum, 0) = 0"))))
                .thenReturn(Map.of(
                        "user_id=U1001#channel=APP", new BigDecimal("0.50000000"),   // positive growth
                        "user_id=U1001#channel=WEB", new BigDecimal("-0.50000000"),  // negative growth
                        "user_id=U1002#channel=API", new BigDecimal("0.00000000")    // prev=0 zero-guarded
                ));
        when(storageAccessor.readOnlineValue(eq(1L), eq(hbaseSinkId),
                eq(dodCode), eq("user_id=U1001#channel=APP")))
                .thenReturn(Optional.of(new FeatureStorageAccessor.StoredFeatureValue(
                        "user_id=U1001#channel=APP", BigDecimal.ZERO, new BigDecimal("150"), new BigDecimal("0.500000"),
                        1, 1766400000000L, 1766400123000L)));
        when(storageAccessor.readOnlineValue(eq(1L), eq(hbaseSinkId),
                eq(dodCode), eq("user_id=U1001#channel=WEB")))
                .thenReturn(Optional.of(new FeatureStorageAccessor.StoredFeatureValue(
                        "user_id=U1001#channel=WEB", BigDecimal.ZERO, new BigDecimal("50"), new BigDecimal("-0.500000"),
                        1, 1766400000000L, 1766400123000L)));
        when(storageAccessor.readOnlineValue(eq(1L), eq(hbaseSinkId),
                eq(dodCode), eq("user_id=U1002#channel=API")))
                .thenReturn(Optional.of(new FeatureStorageAccessor.StoredFeatureValue(
                        "user_id=U1002#channel=API", BigDecimal.ZERO, new BigDecimal("2500"), new BigDecimal("0.000000"),
                        1, 1766400000000L, 1766400123000L)));

        FeatureVerifyRequest dodVerifyReq = new FeatureVerifyRequest();
        dodVerifyReq.setTolerance(new BigDecimal("0.0001"));
        dodVerifyReq.setSampleKeys(List.of(
                Map.of("user_id", "U1001", "channel", "APP"),
                Map.of("user_id", "U1001", "channel", "WEB"),
                Map.of("user_id", "U1002", "channel", "API")
        ));

        MvcResult dodVerifyRes = mockMvc.perform(post("/api/v1/features/" + dodId + "/verify").header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(dodVerifyReq)))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode dodVerifyData = objectMapper.readTree(dodVerifyRes.getResponse().getContentAsString()).path("data");
        assertEquals("PASSED", dodVerifyData.path("verifyStatus").asText());
        assertEquals(3, dodVerifyData.path("sampleCount").asInt());
        assertEquals(0, dodVerifyData.path("mismatchCount").asInt());
    }

    private JsonNode confirmAndAckFeature(FeatureDraftRequest draftReq) throws Exception {
        draftReq.setSinkDatasourceId("HBASE".equals(draftReq.getStorageType()) ? hbaseSinkId : dorisSinkId);
        draftReq.setJobId(10L);
        MvcResult draftRes = mockMvc.perform(post("/api/v1/features/draft").header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(draftReq)))
                .andExpect(status().isOk())
                .andReturn();
        String draftId = objectMapper.readTree(draftRes.getResponse().getContentAsString())
                .path("data").path("draftId").asText();

        FeatureConfirmRequest confirmReq = new FeatureConfirmRequest();
        confirmReq.setExpectedRevision(objectMapper.readTree(draftRes.getResponse().getContentAsString())
                .path("data").path("revision").asInt());
        confirmReq.setCutoffTs(1766400000000L);
        confirmReq.setDryRunBackfill(false);

        MvcResult confirmRes = mockMvc.perform(post("/api/v1/features/draft/" + draftId + "/confirm").header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(confirmReq)))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode confirmed = objectMapper.readTree(confirmRes.getResponse().getContentAsString()).path("data");
        long fid = confirmed.path("id").asLong();

        FeatureLoadAckRequest ack = new FeatureLoadAckRequest();
        ack.setFeatureId(fid);
        ack.setFeatureVersion(1);
        long attemptId = relaunchWithReplay();
        ack.setAttemptId(attemptId);
        ack.setJobId("flink-job-41");
        ack.setSubtaskIndex(0);
        ack.setTotalSubtasks(1);
        ack.setAckStatus("SUCCESS");
        ack.setCatchupCompleted(true);
        ack.setCheckpointId(fid);

        for (var meta : featureService.buildMetadataSnapshotForJob(1L,10L,attemptId).getFeatures()) {
            if (meta.getId() == fid) continue;
            ack.setFeatureId(meta.getId());
            featureService.handleLoadAck(ack);
        }
        ack.setFeatureId(fid);
        MvcResult ackRes = mockMvc.perform(post("/api/v1/features/callback/load-ack").header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(ack)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(ackRes.getResponse().getContentAsString()).path("data");
    }

    private JsonNode createAndConfirmOnlineFeature(String code,
                                                   List<String> dims,
                                                   String storageType,
                                                   String targetTable,
                                                   String prompt) throws Exception {
        FeatureDraftRequest draftReq = new FeatureDraftRequest();
        draftReq.setFeatureCode(code);
        draftReq.setPrompt(prompt);
        draftReq.setDatasourceId(kafkaSource.getId());
        draftReq.setDimensions(dims);
        draftReq.setStorageType(storageType);
        draftReq.setTargetTable(targetTable);

        return confirmAndAckFeature(draftReq);
    }
}
