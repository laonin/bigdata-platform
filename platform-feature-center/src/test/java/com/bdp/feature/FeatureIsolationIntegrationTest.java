package com.bdp.feature;

import com.bdp.cluster.context.*;
import com.bdp.cluster.service.MaintenanceGateService;
import com.bdp.common.dto.flink.FeatureLoadAckRequestDto;
import com.bdp.common.dto.flink.FlinkMetadataSnapshotDto;
import com.bdp.common.domain.FeatureMetadataDto;
import com.bdp.flink.control.TransientRuntimeCredentialManager;
import com.bdp.flink.state.BaselineRow;
import com.bdp.flink.lookup.HBaseConnectionPool;
import org.springframework.test.util.ReflectionTestUtils;
import com.bdp.flink.state.StorageBaselineLoader;
import com.bdp.flink.state.ClusterAwareBaselineLoader;
import java.math.BigDecimal;
import com.bdp.common.exception.BdpException;
import com.bdp.common.spi.script.ScriptValidationResult;
import com.bdp.feature.dto.*;
import com.bdp.feature.entity.*;
import com.bdp.feature.repository.*;
import com.bdp.feature.service.*;
import com.bdp.feature.ai.service.AiFeatureDialogueService;
import com.bdp.feature.ai.dto.AiSessionCreateRequest;
import com.bdp.feature.knowledge.service.FeatureKnowledgeService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.apache.hadoop.hbase.client.*;
import org.apache.hadoop.hbase.util.Bytes;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = FeatureTestApplication.class, properties = {
        "spring.jpa.hibernate.ddl-auto=validate", "bdp.security.dev-mode=false",
        "bdp.security.master-key=0123456789abcdef0123456789abcdef", "bdp.upgrade.runner.enabled=false",
        "bdp.knowledge.sync-on-startup=false", "bdp.ai.provider=disabled"})
@AutoConfigureMockMvc
class FeatureIsolationIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired FeatureOnboardingService service;
    @Autowired FeatureSinkResolver sinks;
    @Autowired FeatureInspectionService inspection;
    @Autowired CrossSourceMetadataRetriever metadata;
    @Autowired FeatureScriptGeneratorService compiler;
    @Autowired BdpFeatureMetaRepository features;
    @Autowired BdpFeatureDraftRepository drafts;
    @Autowired BdpFeatureAiSessionRepository sessions;
    @Autowired BdpFeatureLoadAckRepository acks;
    @SpyBean FeatureKnowledgeService knowledge;
    @Autowired com.bdp.datasource.service.DatasourceService registry;
    @Autowired org.springframework.beans.factory.config.AutowireCapableBeanFactory beans;
    @Autowired AiFeatureDialogueService dialogue;
    @Autowired MaintenanceGateService gate;
    @Autowired ObjectMapper mapper;
    @Autowired MockMvc mvc;
    @MockBean com.bdp.cluster.connectivity.ClusterPhysicalProber prober;
    @MockBean com.bdp.cluster.connectivity.HBaseConfigurationFactory hbase;
    @MockBean com.bdp.cluster.connectivity.DorisJdbcFactory doris;
    @MockBean FeatureActorContext actor;
    @MockBean ScriptPreFlightValidator validator;
    @MockBean BackfillExecutor executor;
    @MockBean FeatureStorageAccessor storage;

    @BeforeEach void seed() {
        EnvironmentContextHolder.clear();
        for (String table : List.of("bdp_feature_load_ack", "bdp_feature_verify_log", "bdp_feature_knowledge", "bdp_feature_ai_turn", "bdp_feature_ai_session", "bdp_feature_draft", "bdp_feature_meta", "bdp_job_submission_attempt", "bdp_compute_job", "bdp_datasource", "bdp_cluster")) jdbc.update("DELETE FROM " + table);
        jdbc.update("DELETE FROM bdp_environment WHERE id <> 1");
        jdbc.update("INSERT INTO bdp_environment(id,env_code,env_name,status) VALUES (2,'other','Other','ACTIVE')");
        gate.unlockGate(Map.of());
        when(actor.currentUserId()).thenReturn(null);
        when(actor.isAdmin()).thenReturn(true); when(actor.currentRole()).thenReturn("ADMIN");
        when(validator.validateDualScripts(any(), any())).thenReturn(ScriptValidationResult.passed());
        for (int env = 1; env <= 2; env++) {
            int base = env * 10;
            jdbc.update("INSERT INTO bdp_cluster(id,environment_id,cluster_code,cluster_name,cluster_type,connection_config,physical_cluster_id,status) VALUES (?,?,?,?,?,?,?,'ACTIVE')",
                    base, env, "cluster" + env, "Cluster", "DORIS", "{\"feHost\":\"doris.example\",\"username\":\"test\",\"database\":\"warehouse\"}", "physical" + env);
            datasource(base + 1, env, base, "KAFKA", "events", "events", "ACTIVE", true);
            jdbc.update("UPDATE bdp_datasource SET event_format='flat-json',discriminator_field='table_name',connection_config='{\"topic\":\"events\"}' WHERE id=?",base+1);
            datasource(base + 2, env, base, "DORIS_SINK", "sink", "feature_values", "ACTIVE", true);
            datasource(base + 3, env, base, "DORIS", "offline", "dwd_events", "ACTIVE", true);
            jdbc.update("INSERT INTO bdp_compute_job(id,environment_id,job_code,job_name,datasource_ids_json,parallelism,status) VALUES (?,?,'job','Job','[]',2,'CREATED')", base, env);
        }
        datasource(14, 1, 10, "HBASE_SINK", "hbase", "hbase_features", "ACTIVE", true);
        datasource(15, 1, 10, "DORIS_SINK", "pending", "pending_values", "PENDING_VERIFICATION", false);
        datasource(16, 1, 10, "DORIS_SINK", "fenced", "fenced_values", "FENCED_COLLISION", false);
    }
    private void datasource(long id, long env, long cluster, String type, String code, String table, String status, boolean verified) {
        jdbc.update("INSERT INTO bdp_datasource(id,environment_id,cluster_id,datasource_code,datasource_name,datasource_type,connection_config,table_name,status,physical_verified,schema_metadata,candidate_dimensions,storage_binding_json) VALUES (?,?,?,?,?,?,'{}',?,?,?,?,'[\"user_id\"]','{}')",
                id, env, cluster, code, code, type, table, status, verified,
                "{\"columnFamily\":\"cf\",\"tableName\":\"events\",\"fields\":{\"user_id\":\"STRING\",\"amount\":\"DECIMAL\",\"event_time\":\"BIGINT\"}}");
    }
    private FeatureDraftRequest request(long sink) {
        FeatureDraftRequest request = new FeatureDraftRequest(); request.setDatasourceId(11L); request.setSinkDatasourceId(sink);
        request.setJobId(10L); request.setFeatureCode("same_code"); request.setFeatureName("Feature"); request.setSourceTable("events");
        request.setDimensions(List.of("user_id")); request.setMetricType("SUM"); request.setWindowType("ROLLING"); request.setWindowSizeSeconds(60L);
        return request;
    }
    private static void error(String code, int status, org.junit.jupiter.api.function.Executable call) {
        BdpException ex = assertThrows(BdpException.class, call); assertEquals(code, ex.getErrorCode()); assertEquals(status, ex.getHttpStatus());
    }
    @Test void metadataIsolatesIncompleteDorisWithoutChangingAuthoritativeReads() {
        jdbc.update("INSERT INTO bdp_cluster(id,environment_id,cluster_code,cluster_name,cluster_type,connection_config,physical_cluster_id,status) VALUES (90,1,'broken79','Broken','DORIS',?,'isolated79','ACTIVE')",
                "{\"feHost\":\"stub.invalid\"}");
        datasource(91, 1, 90, "DORIS", "bad_source79", "unavailable79", "ACTIVE", true);
        datasource(92, 1, 90, "DORIS_SINK", "bad_sink79", "unavailable_target79", "ACTIVE", true);
        var context = metadata.retrieve("unavailable79", 11L, List.of());
        assertEquals(1, context.getKafkaSources().size());
        assertEquals(1, context.getDorisSources().size());
        assertEquals(13L, context.getDorisSources().get(0).getDatasourceId());
        assertEquals(List.of("feature_values"), context.getApprovedTargetTables().get("DORIS"));
        error("PLUGIN_SCHEMA_VALIDATION_FAILED",400,() -> registry.getById(1L,91L));
        error("PLUGIN_SCHEMA_VALIDATION_FAILED",400,() -> registry.getById(1L,92L));
        error("PLUGIN_SCHEMA_VALIDATION_FAILED",400,() -> registry.list(1L,null));
    }
    @Test void authoritativeSinkAndEnvironmentIsolation() {
        var req = request(14); var draft = service.createDraft(req);
        assertEquals(14L, draft.getSinkDatasourceId()); assertEquals("HBASE", draft.getCoreLogicSummary().getTargetStorage());
        assertEquals("hbase_features", draft.getCoreLogicSummary().getTargetTable()); assertNotNull(draft.getTemplateDigest());
        FeatureDraftRequest mismatch = request(12); mismatch.setTargetTable("some_other_table");
        error("INVALID_TARGET_TABLE_OVERRIDE",400,() -> service.createDraft(mismatch));
        mismatch.setTargetTable(null); mismatch.setStorageType("HBASE");
        error("INVALID_TARGET_TABLE_OVERRIDE",400,() -> service.createDraft(mismatch));
        error("DATASOURCE_VERIFICATION_REQUIRED",409,() -> service.createDraft(request(15)));
        error("DATASOURCE_VERIFICATION_REQUIRED",409,() -> service.createDraft(request(16)));
        error("CROSS_ENV_REFERENCE_DENIED",400,() -> service.createDraft(request(22)));
        var otherJob = request(12); otherJob.setJobId(20L);
        error("CROSS_ENV_REFERENCE_DENIED",400,() -> service.createDraft(otherJob));
        var otherLookup = request(12); otherLookup.setLookupDatasourceIds(List.of(21L));
        error("CROSS_ENV_REFERENCE_DENIED",400,() -> service.createDraft(otherLookup));
        var legacy = request(12); legacy.setSinkDatasourceId(null); legacy.setTargetTable("feature_values");
        error("SINK_DATASOURCE_REQUIRED",400,() -> service.createDraft(legacy));
        legacy.setSinkDatasourceId(null); legacy.setTargetTable("not_registered");
        error("SINK_DATASOURCE_REQUIRED",400,() -> service.createDraft(legacy));
        error("CROSS_ENV_REFERENCE_DENIED",400,() -> service.getDraft(2L, draft.getDraftId(), null));
        var meta = service.confirmDraft(draft.getDraftId(), reviewed(1));
        assertEquals(1L, meta.getEnvironmentId()); assertEquals(14L,meta.getSinkDatasourceId());
        assertTrue(service.listFeatures(2L,null).isEmpty()); assertTrue(knowledge.search(2L,null,null,50).isEmpty());
    }
    @Test void pythonEditsRequireAdminAndKeepCompilerDigest() {
        var draft = service.createDraft(request(12)); String digest = draft.getTemplateDigest();
        FeatureDraftUpdateRequest update = editOf(1); update.setEditedPythonScript(draft.getPythonScript() + "\n# changed");
        when(actor.isAdmin()).thenReturn(false);
        error("CUSTOM_SCRIPT_REQUIRES_ADMIN",403,() -> service.reviseDraft(draft.getDraftId(), update));
        assertEquals("COMPILER_TEMPLATE", service.getDraft(draft.getDraftId()).getScriptOrigin());
        update.setEditedPythonScript("\r\n" + draft.getPythonScript().replace("\n", "\r\n") + "  ");
        assertEquals("COMPILER_TEMPLATE", service.reviseDraft(draft.getDraftId(), update).getScriptOrigin());
        update.setExpectedRevision(2);
        update.setEditedPythonScript(draft.getPythonScript() + "\n# changed"); when(actor.isAdmin()).thenReturn(true);
        assertEquals("ADMIN_CUSTOM", service.reviseDraft(draft.getDraftId(), update).getScriptOrigin());
        assertEquals(digest, service.getDraft(draft.getDraftId()).getTemplateDigest());
    }
    private Long featureWithAttempt() {
        Long id = service.confirmDraft(service.createDraft(request(12)).getDraftId(), reviewed(1)).getId();
        startAttempt();
        return id;
    }
    private void startAttempt() {
        jdbc.update("INSERT INTO bdp_job_submission_attempt(id,environment_id,job_id,submission_mode,idempotency_key,correlation_id,parallelism,status,end_offsets_json) VALUES(100,1,10,'SESSION_REST','one','one',2,'REPLAYING','{\"events:0\":10}')");
        jdbc.update("INSERT INTO bdp_job_submission_attempt(id,environment_id,job_id,submission_mode,idempotency_key,correlation_id,parallelism,status) VALUES(99,1,10,'SESSION_REST','old','old',2,'RUNNING')");
        jdbc.update("UPDATE bdp_compute_job SET active_attempt_id=100 WHERE id=10");
        jdbc.update("UPDATE bdp_job_submission_attempt SET source_bindings_json=? WHERE id=100", """
                {"sources":[{"datasourceId":11,"physicalClusterId":"physical1","topic":"events",
                "eventFormat":"flat-json","discriminatorField":"table_name"}],"stateTtlDays":35,"retentionInsufficient":false}
                """);
        jdbc.update("UPDATE bdp_feature_meta SET load_attempt_id=100,load_feature_version=version WHERE job_id=10");
    }
    private FeatureLoadAckRequestDto ack(Long feature, int subtask, boolean ready) {
        var ack = new FeatureLoadAckRequestDto(); ack.setFeatureId(feature); ack.setFeatureVersion(1); ack.setAttemptId(100L);
        ack.setSubtaskIndex(subtask); ack.setTotalSubtasks(1); ack.setAckStatus("SUCCESS"); ack.setCatchupCompleted(ready);
        if (ready) ack.setCheckpointId(7L); return ack;
    }
    @Test void staleFailureIsRejectedBeforeMutationAndCheckpointGatesEverySubtask() {
        Long id = featureWithAttempt(); var old = ack(id,0,false); old.setAttemptId(99L); old.setAckStatus("FAILED");
        error("STALE_ATTEMPT_OR_VERSION_ACK",409,() -> service.handleLoadAck(old));
        old.setAttemptId(100L); old.setFeatureVersion(0);
        error("STALE_ATTEMPT_OR_VERSION_ACK",409,() -> service.handleLoadAck(old));
        assertEquals(0, acks.count()); assertEquals(0, service.getFeature(id).getStatus());
        old.setFeatureVersion(1); old.setSubtaskIndex(2);
        error("STALE_ATTEMPT_OR_VERSION_ACK",409,() -> service.handleLoadAck(old));
        assertEquals("REPLAYING",service.handleLoadAck(ack(id,0,false)).getLifecycleStage());
        assertEquals(0,service.handleLoadAck(ack(id,1,false)).getStatus());
        assertEquals(0,service.handleLoadAck(ack(id,0,true)).getStatus());
        var ready = ack(id,1,true); ready.setLateDroppedEvents(4);
        assertEquals("ONLINE",service.handleLoadAck(ready).getLifecycleStage());
        assertEquals(4,service.handleLoadAck(ready).getLateDroppedEvents()); assertEquals(2,acks.count());
        var snapshot = service.buildMetadataSnapshotForJob(1L,10L,100L);
        assertEquals(12L,snapshot.getFeatures().get(0).getSinkDatasourceId());
        assertEquals("feature_values",snapshot.getSinkDatasources().get(12L).getTableName());
    }
    @Test void concurrentAcksSerializeWithoutLosingRows() throws Exception {
        Long id = featureWithAttempt(); ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> service.handleLoadAck(ack(id,0,true)));
            var second = pool.submit(() -> service.handleLoadAck(ack(id,1,true)));
            first.get(10,TimeUnit.SECONDS); second.get(10,TimeUnit.SECONDS);
            assertEquals(2,acks.count()); assertEquals("ONLINE",service.getFeature(id).getLifecycleStage());
        } finally { pool.shutdownNow(); }
    }
    @Test void controllerReadAndMutationEnvironmentContracts() throws Exception {
        mvc.perform(get("/api/v1/features").param("environment","other")).andExpect(status().isOk());
        mvc.perform(get("/api/v1/features").header("X-BDP-Environment","default").param("environment","other")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/features/draft").contentType("application/json").content(mapper.writeValueAsString(request(12)))).andExpect(status().isBadRequest());
        Long id = service.confirmDraft(service.createDraft(request(12)).getDraftId(),reviewed(1)).getId();
        when(storage.readOnlineValue(1L,12L,"same_code","user_id=u")).thenReturn(Optional.empty());
        mvc.perform(post("/api/v1/features/"+id+"/query-value").contentType("application/json").content("{\"compositeKey\":\"user_id=u\"}")).andExpect(status().isOk());
        assertNull(EnvironmentContextHolder.get());
        gate.lockGate(Map.of());
        error("UPGRADE_MAINTENANCE_LOCKED",503,() -> service.createDraft(request(12)));
    }
    @Test void legacyClaimsAndArchiveAreEnvironmentScoped() {
        var req = new AiSessionCreateRequest(); req.setSinkDatasourceId(12L);
        var session = dialogue.createSession("owner",req);
        when(actor.currentUserId()).thenReturn(7L);
        error("AI_SESSION_FORBIDDEN",403,() -> dialogue.claimLegacySession(1L,session.getSessionId(),"wrong",7L));
        assertEquals(session.getSessionId(),dialogue.claimLegacySession(1L,session.getSessionId(),"owner",7L).getSessionId());
        assertEquals(0,dialogue.archiveUnclaimedLegacySessions(1L));
        when(actor.currentUserId()).thenReturn(null);
        var legacy = dialogue.createSession("legacy",req);
        assertEquals(1,dialogue.archiveUnclaimedLegacySessions(1L));
        assertEquals("ARCHIVED",dialogue.getSession("legacy",legacy.getSessionId()).getStatus());
    }

    @Test void rejectOrdinaryDorisAndValidateActualGeneratedTemplate() {
        var req = request(12); req.setSinkDatasourceId(null); req.setTargetTable("dwd_events");
        error("SINK_DATASOURCE_REQUIRED",400,() -> service.createDraft(req));
        error("SINK_DATASOURCE_REQUIRED",400,() -> service.createDraft(request(13)));
        var draft = service.createDraft(request(12));
        assertEquals(12L, draft.getSinkDatasourceId());
        var realValidator = new ScriptPreFlightValidator(mapper, System.getProperty("os.name").startsWith("Windows") ? "python" : "python3");
        assertTrue(realValidator.validateDualScripts(draft.getGroovyScript(), draft.getPythonScript()).isValid());
        assertFalse(draft.getPythonScript().contains("INSERT INTO"));
        assertEquals(12L, service.confirmDraft(draft.getDraftId(),reviewed(1)).getSinkDatasourceId());
    }
    @Test void startupKnowledgeSyncSkipsMaintenanceAndAckTerminalAttemptIsRejected() {
        Long id = featureWithAttempt();
        jdbc.update("UPDATE bdp_job_submission_attempt SET status='CANCELED' WHERE id=100");
        var ack = ack(id,0,false); ack.setAckStatus("FAILED");
        error("STALE_ATTEMPT_OR_VERSION_ACK",409,() -> service.handleLoadAck(ack));
        assertEquals(0,acks.count()); assertEquals(0,service.getFeature(id).getStatus());
        gate.lockGate(Map.of());
        var mockRepository=mock(BdpFeatureKnowledgeRepository.class);
        var sync = new FeatureKnowledgeService(mockRepository, features, mock(com.bdp.datasource.service.DatasourceService.class),
                mapper,true,new FeatureEnvironmentSupport(mock(com.bdp.cluster.context.EnvironmentContextResolver.class),gate,jdbc));
        sync.onApplicationReady(); verifyNoInteractions(mockRepository);
    }
    @Test void aiRequiresExplicitSinkAndRetainsVerifiedIdAcrossReset() {
        service.confirmDraft(service.createDraft(request(12)).getDraftId(),reviewed(1));
        var req = new AiSessionCreateRequest(); req.setTargetTable("dwd_events");
        error("SINK_DATASOURCE_REQUIRED",400,() -> dialogue.createSession("legacy",req));
        req.setSinkDatasourceId(12L);
        req.setTargetTable("feature_values");
        var session = dialogue.createSession("legacy",req);
        assertEquals(12L,session.getSinkDatasourceId());
        var turn = new com.bdp.feature.ai.dto.AiDialogueTurnRequest(); turn.setMessage("list existing features"); turn.setLocale("en");
        assertEquals("KNOWLEDGE_ANSWER",dialogue.sendTurn("legacy",session.getSessionId(),turn).getStatus());
        assertEquals(12L,dialogue.resetSession("legacy",session.getSessionId()).getSinkDatasourceId());
        var explicit = new AiSessionCreateRequest(); explicit.setSinkDatasourceId(13L);
        error("SINK_DATASOURCE_REQUIRED",400,() -> dialogue.createSession("legacy",explicit));
    }

    // The dialogue service creates the parent before compiling and sets
    // currentDraftId before returning the draft to the caller.
    private FeatureDraftResponse compiledDialogueDraft(boolean withOrigin) {
        var origin = new BdpFeatureAiSessionEntity();
        origin.setEnvironmentId(1L);
        origin.setSessionId("session");
        origin.setOwnerKey("owner");
        origin.setTitle("Synthetic lifetime metric");
        if (withOrigin) origin = sessions.saveAndFlush(origin);
        startAttempt();
        var req = request(12);
        req.setWindowType("LIFETIME");
        var ctx = metadata.retrieve("", 11L, List.of());
        service.validateRequest(req);
        var intent = new com.bdp.feature.ai.dto.StructuredFeatureIntent();
        intent.setSinkDatasourceId(12L);
        intent.setStorageType("DORIS");
        intent.setTargetTable("feature_values");
        intent.setSourceTable("events");
        intent.setDimensions(List.of("user_id"));
        intent.setMetricType("SUM");
        intent.setWindowType("LIFETIME");
        intent.setAmountField("amount");
        var bundle = compiler.compileFromStructuredIntent(intent, ctx, ctx.getKafkaSources().get(0), null,
                new FeatureScriptGeneratorService.AiTraceabilityMeta("test", "test", "1", "session", 1));
        var draft = service.registerCompiledDraft(null, "owner", "session", req, bundle, ctx);
        assertEquals(bundle.summary().getFeatureCode(), draft.getCoreLogicSummary().getFeatureCode());
        if (withOrigin) {
            origin.setCurrentDraftId(draft.getDraftId());
            sessions.saveAndFlush(origin);
        }
        return draft;
    }

    private void deniedBeforeExecution(FeatureDraftResponse draft, String owner, String code, int status) {
        for (boolean preview : List.of(true, false)) {
            var confirm = reviewed(1);
            confirm.setCutoffTs(1000L);
            confirm.setDryRunBackfill(preview);
            error(code, status, () -> service.confirmDraft(draft.getDraftId(), confirm, owner));
            assertEquals("DRAFT_REVIEW", service.getDraft(draft.getDraftId(), "owner").getStage());
            assertEquals(0, features.count());
            verifyNoInteractions(executor, storage);
        }
    }

    @Test void orphanDialogueDraftDoesNotBecomeAManualDraft() {
        deniedBeforeExecution(compiledDialogueDraft(false), "owner", "AI_DRAFT_FORBIDDEN", 403);
    }

    @Test void boundDraftRequiresActiveMatchingOriginForPreviewAndConfirmation() {
        var draft = compiledDialogueDraft(true);
        deniedBeforeExecution(draft, "other", "AI_DRAFT_FORBIDDEN", 403);
        jdbc.update("update bdp_feature_ai_session set owner_key='other' where session_id='session'");
        deniedBeforeExecution(draft, "owner", "AI_DRAFT_FORBIDDEN", 403);
        jdbc.update("update bdp_feature_ai_session set owner_key='owner',current_draft_id='other' where session_id='session'");
        deniedBeforeExecution(draft, "owner", "DRAFT_REVISION_CONFLICT", 409);
        jdbc.update("update bdp_feature_ai_session set current_draft_id=?,status='ARCHIVED' where session_id='session'",
                draft.getDraftId());
        deniedBeforeExecution(draft, "owner", "AI_SESSION_ARCHIVED", 409);
    }

    @Test void previewKeepsDraftReviewableAndRealRunPublishesOnlyAnchoredBaseline() throws Exception {
        var draft = compiledDialogueDraft(true);
        var local = new LocalDevSubprocessBackfillExecutor(true,mapper,
                System.getProperty("os.name").startsWith("Windows") ? "python" : "python3",
                "offline-backfill-runner/backfill_runner.py",10);
        var dryResult = local.execute(Map.of("pythonScript",draft.getPythonScript(),"templateDigest",draft.getTemplateDigest(),
                "dryRun",true,"cutoffTs",1000L,"dorisHost","unused","dorisPort",9030,"dorisUser","test"));
        assertEquals("DRY_RUN_COMPLETED",dryResult.get("backfill_status"));
        assertNotEquals("READY",dryResult.get("status"));
        var confirm = reviewed(1);
        confirm.setCutoffTs(1000L);
        confirm.setDryRunBackfill(true);
        when(executor.execute(anyMap())).thenReturn(dryResult);
        var preview = service.confirmDraft(draft.getDraftId(), confirm, "owner");
        assertEquals("DRY_RUN_COMPLETED", preview.getBackfillStatus());
        assertNull(preview.getId());
        assertEquals(0, features.count());
        assertTrue(service.listReadyPendingFeatures().isEmpty());
        assertTrue(service.buildMetadataSnapshotForJob(1L,10L,100L).getFeatures().isEmpty());
        assertEquals("DRAFT_REVIEW",service.getDraft(draft.getDraftId(),"owner").getStage());
        verifyNoInteractions(storage);

        confirm.setDryRunBackfill(false);
        when(storage.resolveCutover(eq(1L),any(),eq(1000L))).thenReturn(900L);
        when(executor.execute(anyMap())).thenAnswer(call -> {
            Map<String,Object> payload = call.getArgument(0);
            assertEquals(900L, payload.get("cutoffTs"));
            assertEquals(false, payload.get("dryRun"));
            var row = Map.of("feature_code",draft.getCoreLogicSummary().getFeatureCode(),"composite_key","user_id=u",
                    "cutoff_ts",900L,"base_val","100","feature_version",payload.get("featureVersion"));
            return Map.of("status","READY","dry_run",false,"cutoff_ts",900,"feature_version",payload.get("featureVersion"),"rows_written",1,"baseline_rows",List.of(row));
        });
        when(storage.writeDorisBaselines(eq(1L),eq(12L),org.mockito.ArgumentMatchers.anyString(), anyInt(), anyList(), any(Runnable.class))).thenReturn(1);
        var result = service.confirmDraft(draft.getDraftId(), confirm, "owner");
        assertEquals("READY",result.getBackfillStatus());
        verify(storage).writeDorisBaselines(eq(1L),eq(12L),org.mockito.ArgumentMatchers.anyString(), eq(1), argThat(rows -> rows.size()==1 && rows.get(0).cutoffTs()==900L), any(Runnable.class));
        assertEquals("CONFIRMED",service.getDraft(draft.getDraftId(),"owner").getStage());
        assertEquals(900L,service.verifiedCutoverForJob(1L,10L).orElseThrow());
        assertEquals(900L, service.verify(1L, 10L, 1000L).offlineWatermarkMs());
        error("OFFLINE_CUTOVER_MISMATCH", 409, () -> service.verify(1L, 10L, 899L));
        jdbc.update("UPDATE bdp_feature_meta SET window_type='ROLLING',window_size_seconds=60 WHERE job_id=10");
        assertEquals(60_000L, service.verify(1L, 10L, 1000L).requiredLookbackMs());
        jdbc.update("UPDATE bdp_feature_meta SET window_type='LIFETIME',window_size_seconds=NULL WHERE job_id=10");
        assertEquals("REDEPLOY_REQUIRED", result.getErrorMessage());
        assertEquals("PENDING_LOAD", result.getLifecycleStage());
        assertTrue(service.buildMetadataSnapshotForJob(1L,10L,100L).getFeatures().isEmpty());
        error("STALE_ATTEMPT_OR_VERSION_ACK",409,() -> service.handleLoadAck(ack(result.getId(),0,true)));
        service.initializeAttempt(1L,10L,101L,subscription(false),900L,0L);
        jdbc.update("UPDATE bdp_job_submission_attempt SET id=101,cutover_ts=1000 WHERE id=100");
        jdbc.update("UPDATE bdp_compute_job SET active_attempt_id=101 WHERE id=10");
        error("OFFLINE_CUTOVER_MISMATCH",409,() -> service.buildMetadataSnapshotForJob(1L,10L,101L));
        jdbc.update("UPDATE bdp_job_submission_attempt SET cutover_ts=900 WHERE id=101");
        var snapshot = service.buildMetadataSnapshotForJob(1L,10L,101L);
        assertEquals(900L, snapshot.getCutoverTs());
        assertEquals(900L, snapshot.getFeatures().get(0).getCutoffTs());
    }

    @Test void windowPreviewAndLegacyDryRunCannotBecomeOnline() {
        var draft = service.createDraft(request(12));
        var preview = reviewed(1);
        preview.setDryRunBackfill(true);
        assertEquals("DRY_RUN_COMPLETED", service.confirmDraft(draft.getDraftId(),preview).getLifecycleStage());
        assertEquals(0,features.count());
        var id = service.confirmDraft(draft.getDraftId(),reviewed(1)).getId();
        startAttempt();
        jdbc.update("UPDATE bdp_feature_meta SET backfill_status='READY',backfill_message='Offline backfill completed (dryRun=true)'");
        assertTrue(service.buildMetadataSnapshotForJob(1L,10L,100L).getFeatures().isEmpty());
        assertEquals("DRY_RUN_COMPLETED",service.getFeature(id).getBackfillStatus());
        error("STALE_ATTEMPT_OR_VERSION_ACK",409,() -> service.handleLoadAck(ack(id,0,true)));
    }

    @Test void mutationRejectsHeaderAndBodyDisagreementAndConfirmOverride() throws Exception {
        for (String path : List.of("/api/v1/features/draft", "/api/v1/features/draft/id/confirm",
                "/api/v1/features/validate", "/api/v1/ai/sessions", "/api/v1/ai/sessions/id/turns",
                "/api/v1/ai/sessions/id/reset", "/api/v1/knowledge/features/rebuild",
                "/api/v1/features/1/verify", "/api/v1/features/callback/load-ack")) {
            for (String json : List.of("{\"environmentCode\":\"other\"}", "{\"environmentId\":2}"))
                mvc.perform(post(path).header("X-BDP-Environment","default").contentType("application/json").content(json))
                        .andExpect(status().isBadRequest()).andExpect(r -> assertTrue(r.getResponse().getContentAsString().contains("ENV_CONTEXT_MISMATCH")));
        }
        var draft = service.createDraft(request(12));
        var confirm = reviewed(1);
        confirm.setTargetTable("override");
        error("INVALID_TARGET_TABLE_OVERRIDE",400,() -> service.confirmDraft(draft.getDraftId(),confirm));
        confirm.setTargetTable(null);
        confirm.setSinkDatasourceId(14L);
        error("INVALID_TARGET_TABLE_OVERRIDE",400,() -> service.confirmDraft(draft.getDraftId(),confirm));
        gate.lockGate(Map.of());
        assertEquals(draft.getDraftId(), service.getDraft(draft.getDraftId()).getDraftId());
        error("UPGRADE_MAINTENANCE_LOCKED",503,() -> service.confirmDraft(draft.getDraftId(),confirm));
    }

    @Test void rejectTamperedOrUnsignedStoredTemplatesBeforePreflight() {
        when(actor.isAdmin()).thenReturn(false);
        var draft = service.createDraft(request(12));
        jdbc.update("UPDATE bdp_feature_draft SET python_script='modified'");
        error("CUSTOM_SCRIPT_REQUIRES_ADMIN",403,() -> service.confirmDraft(draft.getDraftId(),reviewed(1)));
        var regenerate = editOf(1);
        regenerate.setWindowSizeSeconds(120L);
        error("CUSTOM_SCRIPT_REQUIRES_ADMIN",403,() -> service.reviseDraft(draft.getDraftId(),regenerate));
        jdbc.update("UPDATE bdp_feature_draft SET python_script=?,template_digest=NULL",draft.getPythonScript());
        error("CUSTOM_SCRIPT_REQUIRES_ADMIN",403,() -> service.confirmDraft(draft.getDraftId(),reviewed(1)));
        error("CUSTOM_SCRIPT_REQUIRES_ADMIN",403,() -> service.reviseDraft(draft.getDraftId(),editOf(1)));
        verifyNoInteractions(executor);
    }

    @Test void everySelectedAssetMustRemainVerified() {
        var lookup = request(12);
        lookup.setLookupDatasourceIds(List.of(15L));
        error("DATASOURCE_VERIFICATION_REQUIRED",409,() -> service.createDraft(lookup));
        var draft = service.createDraft(request(12));
        jdbc.update("UPDATE bdp_datasource SET physical_verified=false WHERE id=11");
        error("DATASOURCE_VERIFICATION_REQUIRED",409,() -> service.confirmDraft(draft.getDraftId(),reviewed(1)));
        jdbc.update("UPDATE bdp_datasource SET physical_verified=true WHERE id=11");
        service.confirmDraft(draft.getDraftId(),reviewed(1));
        startAttempt();
        jdbc.update("UPDATE bdp_datasource SET physical_verified=false WHERE id=11");
        error("DATASOURCE_VERIFICATION_REQUIRED",409,() -> service.buildMetadataSnapshotForJob(1L,10L,100L));
    }

    @Test void replayNeedsValidOffsetsFreshPositiveCheckpointAndNoWarmingSubtask() {
        var id = featureWithAttempt();
        for (String offsets : Arrays.asList(null, "{}", "[]", "{\"events:0\":-1}", "{\"events:0\":\"10\"}")) {
            jdbc.update("UPDATE bdp_job_submission_attempt SET end_offsets_json=? WHERE id=100", offsets);
            error("INVALID_ATTEMPT_OFFSETS",409,() -> service.handleLoadAck(ack(id,0,true)));
            error("INVALID_ATTEMPT_OFFSETS",409,() -> service.buildMetadataSnapshotForJob(1L,10L,100L));
        }
        assertEquals(0,acks.count());
        jdbc.update("UPDATE bdp_job_submission_attempt SET end_offsets_json='{\"events:0\":10}' WHERE id=100");
        service.handleLoadAck(ack(id,0,true));
        var invalid = ack(id,0,true);
        invalid.setCheckpointId(0L);
        service.handleLoadAck(invalid);
        assertEquals(0,service.handleLoadAck(ack(id,1,true)).getStatus());
        var warming = ack(id,0,true);
        warming.setLifecycleStage("WARMING_UP");
        var result = service.handleLoadAck(warming);
        assertEquals("WARMING_UP",result.getLifecycleStage());
        assertEquals(0,result.getStatus());
        assertTrue(acks.findAll().stream().allMatch(a -> a.getMessage().contains("\"checkpointId\":7")));
        jdbc.update("UPDATE bdp_job_submission_attempt SET status='WARMING_UP' WHERE id=100");
        assertEquals(0,service.handleLoadAck(ack(id,0,true)).getStatus());
        jdbc.update("UPDATE bdp_job_submission_attempt SET status='RUNNING',end_offsets_json='{}' WHERE id=100");
        assertEquals(0,service.handleLoadAck(ack(id,0,false)).getStatus());
        assertEquals(1,service.handleLoadAck(ack(id,0,true)).getStatus());
    }

    @Test void ackFailureAndMetadataNeverEchoOpaqueValues() throws Exception {
        String marker = "private-marker";
        jdbc.update("UPDATE bdp_datasource SET storage_binding_json=?, schema_metadata=? WHERE id=11",
                "{\"password\":\"private-marker\"}", "{\"columnFamily\":\"cf\",\"tableName\":\"events\",\"other\":\"private-marker\",\"fields\":{\"amount\":\"DECIMAL\",\"x\":\"private-marker\"}}");
        var context = metadata.retrieve("",11L,List.of());
        assertFalse(mapper.writeValueAsString(context).contains(marker));
        assertTrue(context.getKafkaSources().get(0).getTableSchemas().containsKey("fields"));
        var id = featureWithAttempt();
        var failure = ack(id,0,false);
        failure.setMessage(marker);
        failure.setAckStatus("FAILED");
        var response = service.handleLoadAck(failure);
        assertEquals("FEATURE_LOAD_FAILED",response.getErrorMessage());
        assertFalse(mapper.writeValueAsString(response).contains(marker));
        assertFalse(acks.findAll().get(0).getMessage().contains(marker));
        assertEquals("FEATURE_LOAD_FAILED",features.findById(id).orElseThrow().getErrorMessage());
    }

    @Test void generatedCountStitchesLifetimeOnlyAndRejectsNonAdditiveLifetime() {
        var req = request(12);
        req.setMetricType("COUNT");
        var window = mock(com.bdp.common.spi.script.WindowView.class);
        when(window.getBaseValue()).thenReturn(new java.math.BigDecimal("100"));
        when(window.getCurrentCount()).thenReturn(3L);
        for (String type : List.of("ROLLING","TUMBLING","LIFETIME")) {
            req.setWindowType(type);
            var draft = service.createDraft(req);
            var script = new groovy.lang.GroovyShell().parse(draft.getGroovyScript());
            assertEquals(new java.math.BigDecimal(type.equals("LIFETIME") ? "103" : "3"), script.invokeMethod("postCompute",window));
            assertTrue(draft.getPythonScript().contains("COUNT(1)"));
            assertTrue(draft.getPythonScript().contains("t.event_time <= {int(cutoff_ts)}"));
        }
        req.setMetricType("STDDEV");
        error("UNSUPPORTED_LIFETIME_METRIC",400,() -> service.createDraft(req));
    }

    @Test void verificationUsesCompiledVolumeAndCurrentTumblingBucketAndResolvedSink() {
        var req = request(12);
        req.setWindowType("TUMBLING");
        req.setAmountField("volume");
        var id = service.confirmDraft(service.createDraft(req).getDraftId(),reviewed(1)).getId();
        var verify = new FeatureVerifyRequest();
        error("FEATURE_NOT_READY_FOR_VERIFICATION",409,() -> inspection.verifyFeature(id,verify));
        verify.setDiagnosticOnly(true);
        verify.setCustomOfflineSql("SELECT * FROM other_table");
        error("CUSTOM_OFFLINE_SQL_NOT_ALLOWED",400,() -> inspection.verifyFeature(id,verify));
        verifyNoInteractions(storage);
        verify.setCustomOfflineSql(null);
        verify.setAsOfTs(100000L);
        String sql = inspection.verifyFeature(id,verify).getOfflineSql();
        assertTrue(sql.contains("t.volume"));
        assertFalse(sql.contains("t.amount"));
        assertTrue(sql.contains("FLOOR(t.event_time / 60000)"));
        assertTrue(sql.contains("f.bucket_epoch >= a.curr_bucket - 0"));
        assertTrue(sql.contains("t.event_time <= 100000"));
        assertTrue(sql.contains("warehouse.dwd_events"));
        jdbc.update("UPDATE bdp_datasource SET table_name='moved_sink' WHERE id=12");
        assertEquals("moved_sink",service.getFeature(id).getTargetTable());
        var query = new FeatureValueQueryRequest();
        query.setCompositeKey("user_id=u");
        assertEquals("moved_sink",inspection.queryLiveValue(id,query).getTargetTable());
    }

    @Test void explicitOfflineBindingCannotChangeCompiledDatabase() {
        jdbc.update("UPDATE bdp_datasource SET storage_binding_json='{\"offlineDatasourceId\":13}' WHERE id=11");
        var req = request(12);
        req.setWindowType("LIFETIME");
        var draft = service.createDraft(req);
        jdbc.update("UPDATE bdp_datasource SET connection_config='{\"database\":\"other_db\"}' WHERE id=13");
        error("OFFLINE_BINDING_CHANGED",409,() -> service.confirmDraft(draft.getDraftId(),reviewed(1)));
        verifyNoInteractions(executor,storage);
    }

    private void fxColumns(String... names) throws Exception {
        jdbc.update("UPDATE bdp_datasource SET schema_metadata=? WHERE id=17",
                mapper.writeValueAsString(Map.of("columnFamily", "cf", "qualifiers", names)));
    }

    private String fxDraft(boolean legacy, String... names) throws Exception {
        datasource(17, 1, 10, "HBASE_LOOKUP", "fx", "daily_rates", "ACTIVE", true);
        fxColumns(names);
        var req = request(12);
        req.setLookupDatasourceIds(List.of(17L));
        req.setFxQualifier(names[0]);
        var id = service.createDraft(req).getDraftId();
        if (legacy) {
            var draft = drafts.findById(id).orElseThrow();
            var json = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(draft.getRequestSnapshotJson());
            json.remove("fxQualifier");
            draft.setRequestSnapshotJson(json.toString());
            drafts.save(draft);
        }
        return id;
    }

    @Test void fxReviewLegacyAmbiguityCannotPublishOrDryRun() throws Exception {
        var id = fxDraft(true, "points", "usd_rate");
        var confirm = reviewed(1);
        error("FX_REVIEW_REQUIRED", 409, () -> service.confirmDraft(id, confirm));
        confirm.setDryRunBackfill(true);
        error("FX_REVIEW_REQUIRED", 409, () -> service.confirmDraft(id, confirm));
        assertEquals(0, features.count());
        assertEquals("DRAFT_REVIEW", service.getDraft(id).getStage());
        assertTrue(service.getDraft(id).isFxReviewRequired());
        verifyNoInteractions(executor);
    }

    @Test void fxReviewCannotPinLegacyFirstColumnThroughScriptEdit() throws Exception {
        var id = fxDraft(true, "points", "usd_rate");
        var update = editOf(1);
        update.setEditedGroovyScript("// note\n" + service.getDraft(id).getGroovyScript());
        error("FX_REVIEW_REQUIRED", 409, () -> service.reviseDraft(id, update));
        assertEquals(1, service.getDraft(id).getRevision());
        assertFalse(drafts.findById(id).orElseThrow().getRequestSnapshotJson().contains("fxQualifier"));
    }

    @Test void fxReviewPinnedReorderAllowedButRemovedOrMismatchedColumnBlocked() throws Exception {
        var id = fxDraft(false, "usd_rate", "points");
        fxColumns("points");
        error("FX_REVIEW_REQUIRED", 409, () -> service.confirmDraft(id, reviewed(1)));
        fxColumns("points", "usd_rate");
        var draft = drafts.findById(id).orElseThrow();
        var snapshot = draft.getRequestSnapshotJson();
        draft.setRequestSnapshotJson(snapshot.replace("usd_rate", "points"));
        drafts.save(draft);
        error("FX_REVIEW_REQUIRED", 409, () -> service.confirmDraft(id, reviewed(1)));
        draft = drafts.findById(id).orElseThrow();
        draft.setRequestSnapshotJson(snapshot);
        drafts.save(draft);
        assertNotNull(service.confirmDraft(id, reviewed(1)).getId());
        fxColumns("points");
        error("DRAFT_ALREADY_CONFIRMED", 409, () -> service.confirmDraft(id, reviewed(1)));
    }

    @Test void fxReviewOwnerCheckedBeforeLegacyBinding() throws Exception {
        var id = fxDraft(true, "points", "usd_rate");
        var draft = drafts.findById(id).orElseThrow();
        draft.setOwnerKey("dialogue-owner");
        drafts.save(draft);
        error("AI_DRAFT_FORBIDDEN", 403, () -> service.confirmDraft(id, reviewed(1), "other"));
        error("AI_DRAFT_FORBIDDEN", 403, () -> service.getDraft(id, "other"));
        error("FX_REVIEW_REQUIRED", 409, () -> service.confirmDraft(id, reviewed(1), "dialogue-owner"));
        var regenerate = editOf(1);
        regenerate.setWindowSizeSeconds(120L);
        error("FX_REVIEW_REQUIRED", 409, () -> service.reviseDraft(id, regenerate, "dialogue-owner"));
        assertEquals(0, features.count());
    }

    @Test void fxReviewChangesInferredBindingOrOfflineTableRequireRegeneration() throws Exception {
        var id = fxDraft(true, "usd_rate");
        var draft = drafts.findById(id).orElseThrow();
        var json = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(draft.getRequestSnapshotJson());
        json.remove("lookupDatasourceIds");
        draft.setRequestSnapshotJson(json.toString());
        drafts.save(draft);
        assertFalse(service.getDraft(id).isFxReviewRequired());
        fxColumns("usd_rate", "points");
        error("FX_REVIEW_REQUIRED", 409, () -> service.confirmDraft(id, reviewed(1)));
        fxColumns("usd_rate");
        jdbc.update("UPDATE bdp_datasource SET storage_binding_json='{\"offlineTable\":\"other_rates\"}' WHERE id=17");
        error("FX_REVIEW_REQUIRED", 409, () -> service.confirmDraft(id, reviewed(1)));
    }

    @Test void fxReviewDoesNotChangeNoLookupFlow() {
        var draft = service.createDraft(request(12));
        assertFalse(service.getDraft(draft.getDraftId()).isFxReviewRequired());
        assertNotNull(service.confirmDraft(draft.getDraftId(), reviewed(1)).getId());
    }

    @Test void fxReviewLegacyMatchingSingleColumnCompatible() throws Exception {
        var id = fxDraft(true, "usd_rate");
        assertFalse(service.getDraft(id).isFxReviewRequired());
        assertNotNull(service.confirmDraft(id, reviewed(1)).getId());
    }

    @Test void lookupFailureIsPropagatedBeforeVerificationAndSnapshot() {
        datasource(17,1,10,"HBASE_LOOKUP","fx","daily_rates","ACTIVE",true);
        jdbc.update("UPDATE bdp_datasource SET schema_metadata='{\"columnFamily\":\"cf\",\"qualifiers\":[\"usd\"]}' WHERE id=17");
        var request = request(12);
        request.setLookupDatasourceIds(List.of(17L));
        var draft = service.createDraft(request);
        var id = service.confirmDraft(draft.getDraftId(),reviewed(1)).getId();
        startAttempt();
        var diagnostic = new FeatureVerifyRequest();
        diagnostic.setDiagnosticOnly(true);
        jdbc.update("UPDATE bdp_datasource SET physical_verified=false WHERE id=17");
        error("DATASOURCE_VERIFICATION_REQUIRED",409,() -> inspection.verifyFeature(id,diagnostic));
        error("DATASOURCE_VERIFICATION_REQUIRED",409,() -> service.buildMetadataSnapshotForJob(1L,10L,100L));
        verifyNoInteractions(storage);
        jdbc.update("UPDATE bdp_datasource SET physical_verified=true,schema_metadata='{\"columnFamily\":\"cf\"}' WHERE id=17");
        error("INVALID_FX_LOOKUP",409,() -> inspection.verifyFeature(id,diagnostic));
        verifyNoInteractions(storage);
    }

    @Test void invalidDraftRevisionCannotRebindToOrdinaryDorisOrAnotherEnvironment() throws Exception {
        var draft = service.createDraft(request(12));
        var update = editOf(1);
        update.setSinkDatasourceId(13L);
        error("SINK_DATASOURCE_REQUIRED",400,() -> service.reviseDraft(draft.getDraftId(),update));
        update.setEnvironmentId(2L);
        mvc.perform(put("/api/v1/features/draft/"+draft.getDraftId()).header("X-BDP-Environment","default")
                .contentType("application/json").content(mapper.writeValueAsString(update)))
                .andExpect(status().isBadRequest())
                .andExpect(r -> assertTrue(r.getResponse().getContentAsString().contains("ENV_CONTEXT_MISMATCH")));
        assertEquals(12L,service.getDraft(draft.getDraftId()).getSinkDatasourceId());
    }
    private static com.bdp.common.spi.JobCutoverProvider.Subscription subscription(boolean warming) {
        var source = new com.bdp.common.spi.JobCutoverProvider.Source(11L,"physical1","events","flat-json","table_name");
        return new com.bdp.common.spi.JobCutoverProvider.Subscription(List.of(source),35,warming);
    }

    @Test void bindingSnapshotRejectsOmissionParserAndTopicDriftAndResetsOnlineOnRetry() {
        var id = featureWithAttempt();
        service.handleLoadAck(ack(id,0,true));
        service.handleLoadAck(ack(id,1,true));
        assertEquals(1, service.getFeature(id).getStatus());
        var plan = subscription(false);
        assertEquals(60_000, service.validateSources(1L,10L,plan.sources()));
        error("ATTEMPT_SOURCE_MISMATCH",409,() -> service.validateSources(1L,10L,List.of()));
        jdbc.update("UPDATE bdp_datasource SET event_format='canal-json' WHERE id=11");
        error("ATTEMPT_SOURCE_MISMATCH",409,() -> service.buildMetadataSnapshotForJob(1L,10L,100L));
        jdbc.update("UPDATE bdp_datasource SET event_format='flat-json', connection_config='{\"topic\":\"other\"}' WHERE id=11");
        error("ATTEMPT_SOURCE_MISMATCH",409,() -> service.handleLoadAck(ack(id,0,true)));
        jdbc.update("UPDATE bdp_datasource SET connection_config='{\"topic\":\"events\"}' WHERE id=11");
        service.initializeAttempt(1L,10L,101L,subscription(true),1000000L,60000L);
        var f = features.findById(id).orElseThrow();
        assertEquals(0,f.getStatus());
        assertEquals("WARMING_UP",f.getLifecycleStage());
        assertEquals(101L,f.getLoadAttemptId());
        assertNull(f.getReadyCheckpointId());
        error("STALE_ATTEMPT_OR_VERSION_ACK",409,() -> service.handleLoadAck(ack(id,0,true)));
    }

    @Test void acceptanceIsBoundToCurrentVersionAndNewFeaturesNeedNewCheckpoints() {
        var id = featureWithAttempt();
        var request = new FeatureVerifyRequest();
        request.setAsOfTs(15000L);
        service.handleLoadAck(ack(id,0,true));
        error("FEATURE_NOT_READY_FOR_VERIFICATION",409,() -> inspection.verifyFeature(id,request));
        service.handleLoadAck(ack(id,1,true));
        var log = inspection.verifyFeature(id,request);
        assertEquals("CUTOVER_ACCEPTANCE",log.getVerificationMode());
        assertEquals(100L,log.getAttemptId());
        assertEquals(1,log.getFeatureVersion());
        assertEquals(7L,log.getCheckpointId());
        assertEquals(15000L,log.getAsOfTs());
        var next = request(12);
        next.setFeatureCode("new_feature");
        next.setFeatureName("New Feature");
        var second = service.confirmDraft(service.createDraft(next).getDraftId(),reviewed(1)).getId();
        error("FEATURE_NOT_READY_FOR_VERIFICATION",409,() -> inspection.verifyFeature(id,request));
        for (int i=0;i<2;i++) assertEquals(0,service.handleLoadAck(ack(second,i,true)).getStatus());
        for (int i=0;i<2;i++) {
            var fresh = ack(second,i,true);
            fresh.setCheckpointId(8L);
            fresh.setLifecycleStage("ONLINE");
            fresh.setCoveredEventTimeMs(59999L);
            assertEquals("WARMING_UP", service.handleLoadAck(fresh).getLifecycleStage());
            fresh.setCoveredEventTimeMs(60000L);
            assertEquals("WARMING_UP", service.handleLoadAck(fresh).getLifecycleStage());
            fresh.setCheckpointId(9L);
            service.handleLoadAck(fresh);
        }
        assertEquals(9L,jdbc.queryForObject("SELECT post_catchup_checkpoint_id FROM bdp_job_submission_attempt WHERE id=100 AND catchup_completed=1",Long.class));
        assertEquals(9L,inspection.verifyFeature(second,request).getCheckpointId());
        jdbc.update("UPDATE bdp_feature_meta SET version=2 WHERE id=?",second);
        error("FEATURE_NOT_READY_FOR_VERIFICATION",409,() -> inspection.verifyFeature(second,request));
        request.setDiagnosticOnly(true);
        assertEquals("DIAGNOSTIC",inspection.verifyFeature(second,request).getVerificationMode());
    }

    @Test void acceptanceRejectsStaleRowsAndNeverRoundsAwayDifferences() {
        var id = featureWithAttempt();
        service.handleLoadAck(ack(id,0,true));
        service.handleLoadAck(ack(id,1,true));
        var req = new FeatureVerifyRequest();
        req.setTolerance(new java.math.BigDecimal("0.001"));
        req.setCompositeKeys(List.of("user_id=u"));
        when(storage.runDorisOfflineRecalculation(eq(1L),eq(13L),anyString()))
                .thenReturn(Map.of("user_id=u",java.math.BigDecimal.TEN));
        var old = new FeatureStorageAccessor.StoredFeatureValue("user_id=u",null,null,java.math.BigDecimal.TEN,0,null,0L);
        var near = new FeatureStorageAccessor.StoredFeatureValue("user_id=u",null,null,new java.math.BigDecimal("10.0005"),1,null,0L);
        when(storage.readOnlineValue(eq(1L),eq(12L),anyString(),eq("user_id=u")))
                .thenReturn(Optional.of(old),Optional.of(near));
        var stale = inspection.verifyFeature(id,req);
        assertEquals("FAILED",stale.getVerifyStatus());
        assertEquals(1,stale.getMismatchCount());
        assertTrue(stale.getItems().get(0).getNote().contains("version"));
        req.setDiagnosticOnly(true);
        assertEquals("PASSED",inspection.verifyFeature(id,req).getVerifyStatus());
        req.setDiagnosticOnly(false);
        var formal = inspection.verifyFeature(id,req);
        assertEquals("FAILED",formal.getVerifyStatus());
        assertEquals(0,formal.getTolerance().signum());
    }

    @Test void automaticReplayUsesLaunchForWindowsAndRequiresAllLifetimeProofsToAgree() throws Exception {
        long launch = 5_000_000L;
        assertTrue(service.automaticReplay(1L,10L,launch).isEmpty());
        service.confirmDraft(service.createDraft(request(12)).getDraftId(),reviewed(1));
        var windows = service.automaticReplay(1L,10L,launch).orElseThrow();
        assertTrue(windows.windowOnly());
        assertEquals(launch, windows.offlineWatermarkMs());
        assertEquals(60_000L, windows.requiredLookbackMs());
        when(storage.resolveCutover(eq(1L),any(),anyLong())).thenAnswer(call -> call.getArgument(2));
        when(executor.execute(anyMap())).thenAnswer(call -> {
            Map<String,Object> payload = call.getArgument(0);
            return Map.of("status","READY","dry_run",false,"cutoff_ts",payload.get("cutoffTs"),
                    "feature_version",payload.get("featureVersion"),"rows_written",0,"baseline_rows",List.of());
        });
        var life = request(14);
        life.setWindowType("LIFETIME");
        var confirm = reviewed(1);
        for (long cutoff : List.of(2_000_000L, 3_000_000L)) {
            life.setFeatureCode("lifetime_" + cutoff);
            life.setFeatureName("Lifetime " + cutoff);
            confirm.setCutoffTs(cutoff);
            service.confirmDraft(service.createDraft(life).getDraftId(),confirm);
            if (cutoff == 2_000_000L) {
                var mixed = service.automaticReplay(1L,10L,launch).orElseThrow();
                assertFalse(mixed.windowOnly());
                error("KAFKA_RETENTION_INSUFFICIENT", 409,
                        () -> service.initializeAttempt(1L, 10L, 101L, subscription(true), cutoff, 60_000L));
                assertEquals(cutoff,mixed.offlineWatermarkMs());
                assertEquals(60_000L,mixed.requiredLookbackMs());
            }
        }
        error("OFFLINE_CUTOVER_MISMATCH",409,() -> service.automaticReplay(1L,10L,launch));
    }

    // Use the production replacement/read paths with an independent JDBC database and
    // an HBase table double. Neither store participates in Spring's control transaction.
    private String externalUrl;
    private MemoryHBaseTable memory;
    private java.util.function.Consumer<String> pause = ignored -> {};

    private LiveFeatureStorageAccessor externalSink(long sink) throws Exception {
        var live = new LiveFeatureStorageAccessor(registry, hbase, doris, mapper);
        if (sink == 12) {
            String url = "jdbc:h2:mem:sink_" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1";
            externalUrl = url;
            try (var conn = DriverManager.getConnection(url); var stmt = conn.createStatement()) {
                stmt.execute("""
                        CREATE TABLE feature_values(feature_code VARCHAR, composite_key VARCHAR,
                            dimensions_json VARCHAR, base_val DECIMAL(20,8), rt_delta DECIMAL(20,8),
                            final_val DECIMAL(20,8), cutoff_ts BIGINT, feature_version INT, updated_at BIGINT,
                            PRIMARY KEY(feature_code, composite_key))
                        """);
            }
            when(doris.openConnection(anyString(), anyInt(), anyMap(), anyMap()))
                    .thenAnswer(call -> monitoredConnection(url));
            doAnswer(org.mockito.AdditionalAnswers.delegatesTo(live)).when(storage)
                    .writeDorisBaselines(eq(1L), eq(sink), anyString(), anyInt(), anyList(), any(Runnable.class));
        } else {
            memory = new MemoryHBaseTable();
            memory.beforeMutation = point -> pause.accept(point);
            var connection = mock(Connection.class);
            when(connection.getTable(any())).thenAnswer(call -> {
                pause.accept("OPEN");
                return memory.table;
            });
            doAnswer(call -> ((com.bdp.cluster.connectivity.HBaseConfigurationFactory.HBaseAction<?>)
                    call.getArgument(1)).execute(connection, null)).when(hbase).executeWithLease(any(), any());
            doAnswer(org.mockito.AdditionalAnswers.delegatesTo(live)).when(storage)
                    .writeHBaseBaselines(eq(1L), eq(sink), anyString(), anyInt(), anyList(), any(Runnable.class));
        }
        when(storage.resolveCutover(eq(1L), any(), anyLong())).thenAnswer(call -> call.getArgument(2));
        return live;
    }

    private java.sql.Connection monitoredConnection(String url) throws Exception {
        var real = DriverManager.getConnection(url);
        pause.accept("OPEN");
        var connection = mock(java.sql.Connection.class, org.mockito.AdditionalAnswers.delegatesTo(real));
        doAnswer(call -> {
            String sql = call.getArgument(0);
            var ps = real.prepareStatement(sql);
            if (sql.startsWith("UPDATE")) pause.accept("BEFORE_FENCE");
            if (sql.startsWith("DELETE")) pause.accept("AFTER_FENCE");
            if (!sql.startsWith("INSERT") || sql.contains("AND NOT EXISTS")) return ps;
            var guarded = mock(java.sql.PreparedStatement.class, org.mockito.AdditionalAnswers.delegatesTo(ps));
            doAnswer(write -> {
                pause.accept("ROW");
                return ps.executeUpdate();
            }).when(guarded).executeUpdate();
            return guarded;
        }).when(connection).prepareStatement(anyString());
        return connection;
    }

    private void assertExternal(FeatureStorageAccessor live, long sink, int version, long amount) {
        var row = live.readOnlineValue(1L, sink, "same_code", "user_id=U1").orElseThrow();
        assertEquals(version, row.version());
        assertEquals(version * 1000L, row.cutoffTs());
        assertEquals(0, java.math.BigDecimal.valueOf(amount).compareTo(row.baseVal()));
    }

    private void versionedWorker() throws Exception {
        versionedWorker(version -> {});
    }

    private void versionedWorker(java.util.function.IntConsumer onDispatch) throws Exception {
        when(executor.execute(anyMap())).thenAnswer(call -> {
            Map<String,Object> payload = call.getArgument(0);
            int version = (Integer) payload.get("featureVersion");
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            var fence = features.findByEnvironmentIdAndFeatureCode(1L, "same_code").orElseThrow();
            assertEquals(version, fence.getVersion());
            assertEquals("RUNNING", fence.getBackfillStatus());
            assertNull(fence.getBaselineProofJson());
            assertNull(service.getFeature(fence.getId()).getCoreLogicSummary().getVerifiedCutoverTs());
            assertFalse(service.getFeature(fence.getId()).isBaselineValid());
            assertEquals("Offline backfill in progress", service.getFeature(fence.getId()).getBackfillMessage());
            error("OFFLINE_CUTOVER_MISMATCH", 409, () -> service.automaticReplay(1L, 10L, 5000L));
            onDispatch.accept(version);
            if (version == 4 && publishEmptyV4)
                return Map.of("status", "READY", "dry_run", false, "cutoff_ts", payload.get("cutoffTs"),
                        "feature_version", version, "rows_written", 0, "baseline_rows", List.of());
            var row = Map.of("feature_code", "same_code", "feature_version", version,
                    "composite_key", "user_id=U1", "cutoff_ts", payload.get("cutoffTs"), "base_val", version * 100);
            return Map.of("status", "READY", "dry_run", false, "cutoff_ts", payload.get("cutoffTs"),
                    "feature_version", version, "rows_written", 1, "baseline_rows", List.of(row));
        });
    }

    private void assertBlocked(Long id, int version) {
        var persisted = features.findById(id).orElseThrow();
        assertEquals(version, persisted.getVersion());
        assertNull(persisted.getBaselineProofJson());
        assertEquals("FAILED", persisted.getBackfillStatus());
        assertEquals("FAILED", persisted.getLifecycleStage());
        assertEquals(2, persisted.getStatus());
        assertEquals("BACKFILL_FAILED", persisted.getErrorMessage());
        assertFalse(service.getFeature(id).isBaselineValid());
        error("OFFLINE_CUTOVER_MISMATCH", 409, () -> service.automaticReplay(1L, 10L, 5000L));
        error("OFFLINE_CUTOVER_MISMATCH", 409, () -> service.verify(1L, 10L, 5000L));
        error("OFFLINE_CUTOVER_MISMATCH", 409, () -> service.initializeAttempt(
                1L, 10L, 101L, subscription(false), 1000L, 0L));
    }

    @ParameterizedTest
    @ValueSource(longs = {12L, 14L})
    void postWriteRollbackNeverResurrectsV1AndRetryPublishesV3(long sink) throws Exception {
        var live = externalSink(sink);
        versionedWorker();
        var req = request(sink);
        req.setWindowType("LIFETIME");
        var confirm = reviewed(1);
        confirm.setCutoffTs(1000L);
        var v1 = service.confirmDraft(service.createDraft(req).getDraftId(), confirm);
        assertTrue(v1.isBaselineValid());
        assertEquals(1000L, service.automaticReplay(1L, 10L, 5000L).orElseThrow().offlineWatermarkMs());
        Long id = v1.getId();
        var originalProof = features.findById(id).orElseThrow().getBaselineProofJson();
        assertExternal(live, sink, 1, 100);

        startAttempt();
        confirm.setCutoffTs(2000L);
        error("JOB_ACTIVE_ATTEMPT_EXISTS", 409, () -> service.rebackfill(id, confirm));
        assertEquals(originalProof, features.findById(id).orElseThrow().getBaselineProofJson());
        assertTrue(service.getFeature(id).isBaselineValid());
        assertExternal(live, sink, 1, 100);
        verify(executor, times(1)).execute(anyMap());
        jdbc.update("UPDATE bdp_job_submission_attempt SET status='CANCELED' WHERE job_id=10");

        var fault = new IllegalStateException("injected after flush");
        doAnswer(call -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            assertEquals("READY", jdbc.queryForObject("SELECT backfill_status FROM bdp_feature_meta WHERE id=?", String.class, id));
            assertExternal(live, sink, 2, 200);
            throw fault;
        }).doCallRealMethod().when(knowledge).syncFeature(any());
        assertSame(fault, assertThrows(IllegalStateException.class, () -> service.rebackfill(id, confirm)));
        assertExternal(live, sink, 2, 200);
        assertBlocked(id, 2);

        confirm.setExpectedVersion(2);
        confirm.setCutoffTs(3000L);
        var v3 = service.rebackfill(id, confirm);
        assertEquals(3, v3.getVersion());
        assertEquals("READY", v3.getBackfillStatus());
        assertTrue(v3.isBaselineValid());
        assertExternal(live, sink, 3, 300);
        assertEquals(3000L, service.automaticReplay(1L, 10L, 5000L).orElseThrow().offlineWatermarkMs());
        service.initializeAttempt(1L, 10L, 101L, subscription(false), 3000L, 0L);
        assertEquals(3, features.findById(id).orElseThrow().getLoadFeatureVersion());
    }

    @Test void firstPublicationRollbackLeavesRetryableFailedFeature() throws Exception {
        var live = externalSink(12);
        versionedWorker();
        var req = request(12);
        req.setWindowType("LIFETIME");
        var draft = service.createDraft(req);
        var confirm = reviewed(1);
        confirm.setCutoffTs(1000L);
        var fault = new IllegalStateException("commit rejected");
        doAnswer(call -> {
            var item = call.callRealMethod();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void beforeCommit(boolean readOnly) { throw fault; }
            });
            return item;
        }).doCallRealMethod().when(knowledge).syncFeature(any());
        assertSame(fault, assertThrows(IllegalStateException.class, () -> service.confirmDraft(draft.getDraftId(), confirm)));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM bdp_feature_knowledge", Integer.class));
        assertExternal(live, 12, 1, 100);
        Long id = features.findByEnvironmentIdAndFeatureCode(1L, "same_code").orElseThrow().getId();
        assertBlocked(id, 1);
        error("DRAFT_ALREADY_CONFIRMED", 409, () -> service.confirmDraft(draft.getDraftId(), confirm));
        confirm.setCutoffTs(2000L);
        assertTrue(service.rebackfill(id, confirm).isBaselineValid());
        assertExternal(live, 12, 2, 200);
    }

    @Test void concurrentReplacementIsRejectedAndPhysicalDriftFailsClosed() throws Exception {
        var req = request(12);
        req.setWindowType("LIFETIME");
        var confirm = reviewed(1);
        confirm.setCutoffTs(1000L);
        versionedWorker();
        when(storage.resolveCutover(eq(1L), any(), anyLong())).thenReturn(1000L);
        when(storage.writeDorisBaselines(eq(1L), eq(12L), anyString(), anyInt(), anyList(), any(Runnable.class))).thenAnswer(call -> {
            Long id = features.findByEnvironmentIdAndFeatureCode(1L, "same_code").orElseThrow().getId();
            error("BACKFILL_IN_PROGRESS", 409, () -> service.rebackfill(id, confirm));
            jdbc.update("UPDATE bdp_cluster SET physical_cluster_id='drifted' WHERE id=10");
            return 1;
        });
        var draft = service.createDraft(req);
        error("OFFLINE_CUTOVER_MISMATCH", 409, () -> service.confirmDraft(draft.getDraftId(), confirm));
        assertBlocked(features.findAll().get(0).getId(), 1);
    }

    private static FeatureDraftUpdateRequest editOf(int revision) {
        var edit = new FeatureDraftUpdateRequest();
        edit.setExpectedRevision(revision);
        return edit;
    }

    private static FeatureConfirmRequest reviewed(int revision) {
        var request = new FeatureConfirmRequest();
        request.setExpectedRevision(revision);
        request.setExpectedVersion(1);
        return request;
    }

    private static FeatureConfirmRequest cutoff(long time) {
        return cutoff(time, 1);
    }

    private static FeatureConfirmRequest cutoff(long time, int reviewedVersion) {
        var request = reviewed(1);
        request.setExpectedVersion(reviewedVersion);
        request.setCutoffTs(time);
        return request;
    }

    private FeatureDraftResponse lifetimeDraft() {
        var req = request(12);
        req.setWindowType("LIFETIME");
        return service.createDraft(req);
    }

    private String expireHeartbeat(Long id) {
        var marker = features.findById(id).orElseThrow().getBackfillMessage();
        assertTrue(marker.startsWith("RUNNING_LEASE:"));
        String expired = marker.substring(0, marker.lastIndexOf(':') + 1) + "1";
        assertEquals(1, jdbc.update("UPDATE bdp_feature_meta SET backfill_message=? WHERE id=?", expired, id));
        return expired;
    }

    private void assertRunningFence(Long id, int version) {
        var fence = features.findById(id).orElseThrow();
        assertEquals(version, fence.getVersion());
        assertEquals("RUNNING", fence.getBackfillStatus());
        assertNull(fence.getBaselineProofJson());
        assertFalse(service.getFeature(id).isBaselineValid());
        error("OFFLINE_CUTOVER_MISMATCH", 409, () -> service.automaticReplay(1L, 10L, 5000L));
        error("OFFLINE_CUTOVER_MISMATCH", 409, () -> service.verify(1L, 10L, 5000L));
        error("OFFLINE_CUTOVER_MISMATCH", 409, () -> service.initializeAttempt(
                1L, 10L, 101L, subscription(false), 1000L, 0L));
    }

    private boolean publishEmptyV4;

    @ParameterizedTest
    @ValueSource(strings = {"OPEN", "BEFORE_FENCE", "AFTER_FENCE", "ROW", "EMPTY"})
    void dorisLostLockCannotReplacePublishedBaseline(String point) throws Exception {
        lostSessionDuringWrite(12, point.equals("EMPTY") ? "ROW" : point, point.equals("EMPTY"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"OPEN", "DELETE same_code|user_id=U1", "PUT same_code|user_id=U1", "EMPTY"})
    void hbaseLostLockCannotReplacePublishedBaseline(String point) throws Exception {
        lostSessionDuringWrite(14, point.equals("EMPTY") ? "PUT same_code|user_id=U1" : point, point.equals("EMPTY"));
    }

    private void lostSessionDuringWrite(long sink, String point, boolean empty) throws Exception {
        var live = externalSink(sink);
        publishEmptyV4 = empty;
        versionedWorker();
        var req = request(sink);
        req.setWindowType("LIFETIME");
        Long id = service.confirmDraft(service.createDraft(req).getDraftId(), cutoff(1000)).getId();
        assertExternal(live, sink, 1, 100);
        var writer = beans.createBean(FeatureOnboardingService.class);
        var recovery = beans.createBean(FeatureOnboardingService.class);
        var session = new SimulatedMysqlSession();
        session.install(jdbc, writer, recovery);
        var entered = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var pool = Executors.newSingleThreadExecutor();
        try {
            var paused = pool.submit(() -> {
                Thread old = Thread.currentThread();
                pause = operation -> {
                    if (Thread.currentThread() != old || !operation.equals(point)) return;
                    entered.countDown();
                    try {
                        assertTrue(resume.await(40, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(e);
                    }
                };
                return writer.rebackfill(id, cutoff(2000));
            });
            try {
                assertTrue(entered.await(15, TimeUnit.SECONDS), point);
                expireHeartbeat(id);
                recovery.recoverOrphanedRunningBackfills();
                assertRunningFence(id, 2);
                session.drop();
                recovery.recoverOrphanedRunningBackfills();
                assertBlocked(id, 2);
                var replacement = service.rebackfill(id, cutoff(3000, 2));
                assertEquals(3, replacement.getVersion());
                assertEquals("READY", replacement.getBackfillStatus());
                assertTrue(replacement.isBaselineValid());
                assertExternal(live, sink, 3, 300);
                if (empty) {
                    var cleared = service.rebackfill(id, cutoff(4000, 3));
                    assertEquals(4, cleared.getVersion());
                    assertEquals("READY", cleared.getBackfillStatus());
                    assertTrue(cleared.isBaselineValid());
                }
            } finally {
                resume.countDown();
            }
            var failure = assertThrows(ExecutionException.class, () -> paused.get(15, TimeUnit.SECONDS));
            var stale = assertInstanceOf(BdpException.class, failure.getCause());
            assertEquals("STALE_BASELINE_WRITER_FENCED", stale.getErrorCode());
            assertEquals(409, stale.getHttpStatus());
            assertTrue(Arrays.stream(stale.getSuppressed()).anyMatch(ex -> "Backfill writer lock lost".equals(ex.getMessage())));
            var current = service.getFeature(id);
            assertEquals(empty ? 4 : 3, current.getVersion());
            assertEquals("READY", current.getBackfillStatus());
            assertTrue(current.isBaselineValid());
            assertTrue(live.readOnlineValue(1L, sink, "same_code", "__bdp_version_fence__").isEmpty());
            assertEquals(empty ? 0 : 1, live.listOnlineValues(1L, sink, "same_code", 5).size());
            if (empty) {
                assertTrue(live.readOnlineValue(1L, sink, "same_code", "user_id=U1").isEmpty());
            } else {
                assertExternal(live, sink, 3, 300);
                assertEquals(0, BigDecimal.valueOf(300).compareTo(
                        live.readOnlineValue(1L, sink, "same_code", "user_id=U1").orElseThrow().totalVal()));
            }
            if (sink == 14 && !empty && !point.equals("OPEN")) assertEquals(List.of(point), memory.rejected);
            assertRuntimeBaseline(sink, empty);
        } finally {
            resume.countDown();
            pool.shutdownNow();
            beans.destroyBean(writer);
            beans.destroyBean(recovery);
        }
    }

    private void assertRuntimeBaseline(long sink, boolean empty) throws Exception {
        var meta = new FeatureMetadataDto();
        meta.setVersion(3);
        meta.setCutoffTs(3000L);
        meta.setFeatureCode("same_code");
        meta.setSinkDatasourceId(sink);
        meta.setTargetTable("feature_values");
        String key = "user_id=U1";
        var expected = BigDecimal.valueOf(300);
        if (sink == 14) {
            assertEquals(empty ? "4" : "3", Bytes.toString(memory.rows.get("same_code|__bdp_version_fence__")
                    .getValue(Bytes.toBytes("cf"), Bytes.toBytes("feature_version"))));
            assertEquals(0, expected.compareTo(BaselineRow.fromHBase(meta, memory.rows.get("same_code@v3|" + key), "cf")));
            if (empty) assertFalse(memory.rows.containsKey("same_code|" + key));
            else assertEquals(0, expected.compareTo(BaselineRow.fromHBase(meta, memory.rows.get("same_code|" + key), "cf")));
            meta.setStorageType("HBASE");
            meta.setTargetTable("hbase_features");
            var connection = mock(Connection.class);
            when(connection.getTable(any())).thenReturn(memory.table);
            var pool = mock(HBaseConnectionPool.class);
            when(pool.getOrCreate(anyString(), anyInt(), anyString(), anyInt())).thenReturn(connection);
            doAnswer(call -> call.<HBaseConnectionPool.HBaseAction<?>>getArgument(1).run(connection))
                    .when(pool).execute(any(), any());
            var direct = new StorageBaselineLoader(null, 0, "cf", null, null, null);
            ReflectionTestUtils.setField(direct, "hbasePool", pool);
            assertEquals(0, expected.compareTo(direct.loadBaseline(meta, key)));
            var snapshot = new FlinkMetadataSnapshotDto();
            var spec = registry.requireActiveVerifiedDatasource(1L, sink);
            spec.setClusterType("HBASE");
            spec.setConnectionConfig(Map.of("columnFamily", "cf"));
            snapshot.setSinkDatasources(Map.of(sink, spec));
            var credentials = TransientRuntimeCredentialManager.getInstance();
            credentials.seedSnapshotForTesting(999L, snapshot);
            try (var scoped = new ClusterAwareBaselineLoader(999L)) {
                ReflectionTestUtils.setField(scoped, "hbasePool", pool);
                assertEquals(0, expected.compareTo(scoped.loadBaseline(meta, key)));
                assertEquals(BigDecimal.ZERO, scoped.loadBaseline(meta, "__bdp_version_fence__"));
            } finally {
                credentials.clearAttempt(999L);
            }
            return;
        }
        try (var conn = DriverManager.getConnection(externalUrl); var stmt = conn.createStatement()) {
            try (var rows = stmt.executeQuery("SELECT * FROM feature_values WHERE composite_key='user_id=U1'"
                    + " AND feature_code IN ('same_code','same_code@v3')")) {
                Set<String> codes = new HashSet<>();
                while (rows.next()) {
                    codes.add(rows.getString("feature_code"));
                    assertEquals(3, rows.getInt("feature_version"));
                    assertEquals(0, expected.compareTo(BaselineRow.fromDoris(meta, rows)));
                }
                assertEquals(empty ? Set.of("same_code@v3") : Set.of("same_code", "same_code@v3"), codes);
            }
            try (var rs = stmt.executeQuery("SELECT feature_version FROM feature_values WHERE feature_code='same_code'"
                    + " AND composite_key='__bdp_version_fence__'")) {
                assertTrue(rs.next());
                assertEquals(empty ? 4 : 3, rs.getInt(1));
            }
        }
        var direct = new StorageBaselineLoader(null, 0, null, externalUrl, "", "");
        assertEquals(0, expected.compareTo(direct.loadBaseline(meta, key)));
        var snapshot = new FlinkMetadataSnapshotDto();
        var spec = registry.requireActiveVerifiedDatasource(1L, sink);
        spec.setConnectionConfig(Map.of("jdbcUrl", externalUrl.split(";")[0], "username", "sa"));
        // H2's unnamed user owns this isolated fixture. Use a named reader for the scoped loader.
        try (var conn = DriverManager.getConnection(externalUrl); var stmt = conn.createStatement()) {
            stmt.execute("CREATE USER IF NOT EXISTS sa PASSWORD ''");
            stmt.execute("GRANT SELECT ON feature_values TO sa");
        }
        spec.setSecretConfig(Map.of());
        snapshot.setSinkDatasources(Map.of(sink, spec));
        var credentials = TransientRuntimeCredentialManager.getInstance();
        credentials.seedSnapshotForTesting(998L, snapshot);
        try (var scoped = new ClusterAwareBaselineLoader(998L)) {
            assertEquals(0, expected.compareTo(scoped.loadBaseline(meta, key)));
        } finally {
            credentials.clearAttempt(998L);
        }
    }

    @Test void pausedV2SurvivesRecoveryAndRejectsConcurrentRetryEvenWithStaleHeartbeat() throws Exception {
        var live = externalSink(12);
        var entered = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        versionedWorker(version -> {
            if (version != 2) return;
            entered.countDown();
            try {
                assertTrue(resume.await(30, TimeUnit.SECONDS));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError(interrupted);
            }
        });
        Long id = service.confirmDraft(lifetimeDraft().getDraftId(), cutoff(1000)).getId();
        var peer = beans.createBean(FeatureOnboardingService.class);
        var pool = Executors.newSingleThreadExecutor();
        try {
            var paused = pool.submit(() -> service.rebackfill(id, cutoff(2000)));
            try {
                assertTrue(entered.await(15, TimeUnit.SECONDS));
                String expired = expireHeartbeat(id);
                for (var node : List.of(service, peer)) {
                    node.recoverOrphanedRunningBackfills();
                    error("BACKFILL_IN_PROGRESS", 409, () -> node.rebackfill(id, cutoff(3000, 2)));
                    assertRunningFence(id, 2);
                }
                service.renewBackfillLeases();
                assertNotEquals(expired, features.findById(id).orElseThrow().getBackfillMessage());
                assertExternal(live, 12, 1, 100);
            } finally {
                resume.countDown();
            }
            assertTrue(paused.get(15, TimeUnit.SECONDS).isBaselineValid());
            assertExternal(live, 12, 2, 200);
        } finally {
            pool.shutdownNow();
            beans.destroyBean(peer);
        }
    }

    @Test void compensationDatabaseFailureAllowsImmediateSameOwnerV3Retry() throws Exception {
        var live = externalSink(12);
        versionedWorker();
        Long id = service.confirmDraft(lifetimeDraft().getDraftId(), cutoff(1000)).getId();
        var failure = new IllegalStateException("phase three failed");
        doThrow(failure).doCallRealMethod().when(knowledge).syncFeature(any());
        // Reject the compensation flush in the control DB, independently of phase three.
        jdbc.execute("ALTER TABLE bdp_feature_meta ADD CONSTRAINT reject_cleanup CHECK (backfill_status <> 'FAILED')");
        try {
            assertSame(failure, assertThrows(IllegalStateException.class, () -> service.rebackfill(id, cutoff(2000))));
            assertEquals(1, failure.getSuppressed().length);
            assertInstanceOf(org.springframework.dao.DataIntegrityViolationException.class, failure.getSuppressed()[0]);
        } finally {
            jdbc.execute("ALTER TABLE bdp_feature_meta DROP CONSTRAINT reject_cleanup");
        }
        assertRunningFence(id, 2);
        assertExternal(live, 12, 2, 200);
        var recovered = service.rebackfill(id, cutoff(3000, 2));
        assertEquals(3, recovered.getVersion());
        assertEquals("READY", recovered.getBackfillStatus());
        assertTrue(recovered.isBaselineValid());
        assertExternal(live, 12, 3, 300);
        assertEquals(3000L, service.automaticReplay(1L, 10L, 5000L).orElseThrow().offlineWatermarkMs());
    }

    @Test void restartRecoversInterruptedPhaseOneWithoutReopeningLaunch() throws Exception {
        var live = externalSink(12);
        versionedWorker();
        var draft = lifetimeDraft();
        var interruption = new IllegalStateException("process stopped after fence commit");
        when(validator.validateDualScripts(any(), any())).thenAnswer(call -> {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { throw interruption; }
            });
            return ScriptValidationResult.passed();
        }).thenReturn(ScriptValidationResult.passed());
        assertSame(interruption, assertThrows(IllegalStateException.class,
                () -> service.confirmDraft(draft.getDraftId(), cutoff(1000))));
        verify(executor, never()).execute(anyMap());
        Long id = features.findByEnvironmentIdAndFeatureCode(1L, "same_code").orElseThrow().getId();
        assertRunningFence(id, 1);
        var restarted = beans.createBean(FeatureOnboardingService.class);
        try {
            restarted.recoverOrphanedRunningBackfills();
            assertRunningFence(id, 1); // A fresh foreign owner is still protected.
            error("BACKFILL_IN_PROGRESS", 409, () -> restarted.rebackfill(id, cutoff(2000)));
            expireHeartbeat(id);
            restarted.recoverOrphanedRunningBackfills();
            assertBlocked(id, 1);
            var recovered = restarted.rebackfill(id, cutoff(2000));
            assertEquals(2, recovered.getVersion());
            assertEquals("READY", recovered.getBackfillStatus());
            assertTrue(recovered.isBaselineValid());
            assertExternal(live, 12, 2, 200);
        } finally {
            beans.destroyBean(restarted);
        }
    }

    @Test void lostOwnershipPreventsStorageWriteAndCompensationAgainstReplacement() throws Exception {
        var live = externalSink(12);
        String replacement = "RUNNING_LEASE:" + UUID.randomUUID() + ":" + UUID.randomUUID() + ":";
        versionedWorker(version -> {
            if (version == 2) {
                assertEquals(1, jdbc.update("UPDATE bdp_feature_meta SET backfill_message=? WHERE version=2",
                        replacement + System.currentTimeMillis()));
            }
        });
        Long id = service.confirmDraft(lifetimeDraft().getDraftId(), cutoff(1000)).getId();
        error("OFFLINE_CUTOVER_MISMATCH", 409, () -> service.rebackfill(id, cutoff(2000)));
        assertRunningFence(id, 2);
        assertTrue(features.findById(id).orElseThrow().getBackfillMessage().startsWith(replacement));
        assertExternal(live, 12, 1, 100);
    }

    @Test void legacyUnownedFenceIsRecoverableWithoutProof() throws Exception {
        externalSink(12);
        versionedWorker();
        Long id = service.confirmDraft(lifetimeDraft().getDraftId(), cutoff(1000)).getId();
        jdbc.update("""
                UPDATE bdp_feature_meta SET backfill_status='RUNNING', backfill_message=NULL,
                baseline_proof_json=NULL WHERE id=?
                """, id);
        service.recoverOrphanedRunningBackfills();
        assertBlocked(id, 1);
        assertTrue(service.rebackfill(id, cutoff(2000)).isBaselineValid());
    }

    @ParameterizedTest
    @ValueSource(strings = {"mismatch", "missing", "empty", "whitespace", "blank-script", "null-script", "custom"})
    void operatorRejectsInvalidStoredScriptBeforeAnyBaselineChange(String scenario) throws Exception {
        var live = externalSink(12);
        versionedWorker();
        var v1 = service.confirmDraft(lifetimeDraft().getDraftId(), cutoff(1000));
        assertTrue(v1.isBaselineValid());
        Long id = v1.getId();
        String script = switch (scenario) {
            case "mismatch" -> v1.getPythonScript() + "\n# changed";
            case "blank-script" -> "   ";
            case "null-script" -> null;
            default -> v1.getPythonScript();
        };
        String digest = switch (scenario) {
            case "missing" -> null;
            case "empty" -> "";
            case "whitespace" -> "   ";
            case "blank-script", "null-script" -> ScriptDigestHelper.sha256Normalized(script);
            default -> v1.getTemplateDigest();
        };
        jdbc.update("UPDATE bdp_feature_meta SET python_script=?, template_digest=?, script_origin=? WHERE id=?",
                script, digest, scenario.equals("custom") ? "ADMIN_CUSTOM" : "COMPILER_TEMPLATE", id);
        var before = jdbc.queryForMap("SELECT * FROM bdp_feature_meta WHERE id=?", id);
        when(actor.isAdmin()).thenReturn(false);
        when(actor.currentRole()).thenReturn("OPERATOR");
        clearInvocations(executor, storage);
        error("CUSTOM_SCRIPT_REQUIRES_ADMIN", 403, () -> service.rebackfill(id, cutoff(2000)));
        verifyNoInteractions(executor, storage);
        assertEquals(before, jdbc.queryForMap("SELECT * FROM bdp_feature_meta WHERE id=?", id));
        assertEquals(1, features.findById(id).orElseThrow().getVersion());
        assertExternal(live, 12, 1, 100);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void operatorRecompilesValidTemplateAndAdminCanRepairMismatch(boolean admin) throws Exception {
        var live = externalSink(12);
        versionedWorker();
        var v1 = service.confirmDraft(lifetimeDraft().getDraftId(), cutoff(1000));
        if (admin) jdbc.update("UPDATE bdp_feature_meta SET template_digest='mismatch' WHERE id=?", v1.getId());
        when(actor.isAdmin()).thenReturn(admin);
        when(actor.currentRole()).thenReturn(admin ? "ADMIN" : "OPERATOR");
        var v2 = service.rebackfill(v1.getId(), cutoff(2000));
        assertEquals(2, v2.getVersion());
        assertEquals("COMPILER_TEMPLATE", v2.getScriptOrigin());
        assertNotEquals(v1.getPythonScript(), v2.getPythonScript());
        assertEquals(ScriptDigestHelper.sha256Normalized(v2.getPythonScript()), v2.getTemplateDigest());
        assertTrue(v2.isBaselineValid());
        verify(executor, times(2)).execute(anyMap());
        assertExternal(live, 12, 2, 200);
    }

    @Test void preservedAdminTemplateRunsWithAuthoritativeVersionAndEmptyReplacement(@TempDir Path dir) throws Exception {
        var live = externalSink(12);
        // Exercise the real local executor, CLI, script import and result handling. Only the
        // offline cursor is substituted so this test needs no running Doris FE.
        Path runner = dir.resolve("offline_fixture.py");
        Path module = Path.of("../offline-backfill-runner").toAbsolutePath().normalize();
        Files.writeString(runner, """
                import sys
                sys.path.insert(0, %s)
                import backfill_runner
                class Cursor:
                    def execute(self, sql):
                        self.sql = sql
                    def fetchall(self):
                        return [] if '<= 3000' in self.sql else [('same_code', 'user_id=U1', 'U1', 200, 0, 0)]
                    def close(self):
                        pass
                backfill_runner.open_doris_cursor = lambda **kwargs: Cursor()
                sys.exit(backfill_runner.main())
                """.formatted(mapper.writeValueAsString(module.toString())));
        var local = new LocalDevSubprocessBackfillExecutor(true, mapper,
                System.getProperty("os.name").startsWith("Windows") ? "python" : "python3", runner.toString(), 10);
        beans.autowireBean(local);
        when(executor.execute(anyMap())).thenAnswer(call -> local.execute(call.getArgument(0)));
        var req = request(12);
        req.setWindowType("LIFETIME");
        var draft = service.createDraft(req);
        assertTrue(draft.getPythonScript().contains("\"feature_version\": 1,"));
        String custom = draft.getPythonScript().replace("str(base_val)", "str(base_val + Decimal('50'))");
        var edit = editOf(1);
        edit.setEditedPythonScript(custom);
        assertEquals("ADMIN_CUSTOM", service.reviseDraft(draft.getDraftId(), edit).getScriptOrigin());
        var confirm = reviewed(2);
        confirm.setCutoffTs(1000L);
        var v1 = service.confirmDraft(draft.getDraftId(), confirm);
        assertTrue(v1.isBaselineValid());
        assertExternal(live, 12, 1, 250);
        confirm.setCutoffTs(2000L);
        when(actor.isAdmin()).thenReturn(false);
        error("CUSTOM_SCRIPT_REQUIRES_ADMIN", 403, () -> service.rebackfill(v1.getId(), confirm));
        assertExternal(live, 12, 1, 250);
        when(actor.isAdmin()).thenReturn(true);
        for (int version : List.of(2, 3)) {
            confirm.setExpectedVersion(version - 1);
            confirm.setCutoffTs(1000L * version);
            var rebuilt = service.rebackfill(v1.getId(), confirm);
            assertEquals(version, rebuilt.getVersion());
            assertEquals("READY", rebuilt.getBackfillStatus());
            assertTrue(rebuilt.isBaselineValid());
            assertEquals("ADMIN_CUSTOM", rebuilt.getScriptOrigin());
            assertEquals(custom, rebuilt.getPythonScript());
            assertEquals(draft.getTemplateDigest(), rebuilt.getTemplateDigest());
            if (version == 2) assertExternal(live, 12, 2, 250);
            else assertTrue(live.readOnlineValue(1L, 12L, "same_code", "user_id=U1").isEmpty());
        }
    }

    @Test void failedFormalRunCanBeRebuiltInPlaceAndStorageDriftInvalidatesEvidence() throws Exception {
        var request = request(14);
        request.setWindowType("LIFETIME");
        var confirm = reviewed(1);
        confirm.setCutoffTs(1000L);
        when(storage.resolveCutover(eq(1L),any(),eq(1000L))).thenReturn(900L);
        when(executor.execute(anyMap())).thenReturn(Map.of("status","FAILED")).thenAnswer(call ->
                Map.of("status","READY","dry_run",false,"cutoff_ts",900L,"rows_written",0,"baseline_rows",List.of(),
                        "feature_version",call.<Map<String,Object>>getArgument(0).get("featureVersion")));
        var failed = service.confirmDraft(service.createDraft(request).getDraftId(), confirm);
        assertEquals("FAILED",failed.getLifecycleStage());
        assertEquals(2,failed.getStatus());
        assertEquals("FAILED",failed.getBackfillStatus());
        assertTrue(service.listReadyPendingFeatures().isEmpty());
        var id = failed.getId();
        var rebuilt = service.rebackfill(id, confirm);
        assertTrue(rebuilt.isBaselineValid());
        assertTrue(rebuilt.getPythonScript().contains("\"feature_version\": 2,"));
        assertEquals(2, rebuilt.getVersion());
        assertEquals(1, features.count());
        assertEquals("READY", rebuilt.getBackfillStatus());
        assertEquals(900L, service.verifiedCutoverForJob(1L,10L).orElseThrow());
        var proof = mapper.readTree(features.findById(id).orElseThrow().getBaselineProofJson());
        assertEquals("cf",proof.at("/sink/columnFamily").asText());
        assertEquals(13L,proof.at("/offline/datasourceId").asLong());
        assertEquals(900L,proof.get("offlineWatermarkMs").asLong());
        assertFalse(proof.get("batchId").asText().isEmpty());
        jdbc.update("UPDATE bdp_datasource SET connection_config='{\"columnFamily\":\"other\"}' WHERE id=14");
        error("OFFLINE_CUTOVER_MISMATCH",409,() -> service.verify(1L,10L,1000L));
        assertFalse(service.getFeature(id).isBaselineValid());
        assertEquals("OFFLINE_CUTOVER_MISMATCH",service.getFeature(id).getBaselineInvalidReason());
        error("OFFLINE_CUTOVER_MISMATCH",409,() -> service.automaticReplay(1L,10L,1000L));
        jdbc.update("UPDATE bdp_datasource SET table_name='ns:moved' WHERE id=14");
        confirm.setExpectedVersion(rebuilt.getVersion());
        assertEquals("ns:moved", service.rebackfill(id, confirm).getTargetTable());
        assertEquals(900L, service.verifiedCutoverForJob(1L,10L).orElseThrow());
        jdbc.update("UPDATE bdp_cluster SET physical_cluster_id='moved' WHERE id=10");
        error("OFFLINE_CUTOVER_MISMATCH",409,() -> service.verify(1L,10L,1000L));
        jdbc.update("UPDATE bdp_cluster SET physical_cluster_id='physical1' WHERE id=10");
        jdbc.update("UPDATE bdp_datasource SET version=version+1 WHERE id=13");
        error("OFFLINE_CUTOVER_MISMATCH",409,() -> service.verify(1L,10L,1000L));
        jdbc.update("UPDATE bdp_datasource SET table_name='renamed_fact' WHERE id=13");
        confirm.setExpectedVersion(3);
        assertEquals("renamed_fact",service.rebackfill(id,confirm).getCoreLogicSummary().getOfflineTable());
        jdbc.update("UPDATE bdp_datasource SET table_name='dwd_events' WHERE id=13");
        jdbc.update("UPDATE bdp_feature_meta SET baseline_proof_json=NULL,core_logic_summary='{}',job_id=NULL");
        confirm.setJobId(10L);
        confirm.setExpectedVersion(4);
        mvc.perform(post("/api/v1/features/"+id+"/rebackfill").header("X-BDP-Environment","default")
                .contentType("application/json").content(mapper.writeValueAsString(confirm))).andExpect(status().isOk());
        assertEquals(900L, service.verifiedCutoverForJob(1L,10L).orElseThrow());
        assertEquals(1,features.count());
    }

    @Test void namespacedLookupNeedsIndependentDorisMappingAndFullLengthTargetFits() {
        var target = "n".repeat(128) + ":" + "t".repeat(128);
        jdbc.update("UPDATE bdp_datasource SET table_name=? WHERE id=14",target);
        datasource(17,1,10,"HBASE_LOOKUP","fx","market:rates","ACTIVE",true);
        jdbc.update("UPDATE bdp_datasource SET schema_metadata='{\"columnFamily\":\"cf\",\"qualifiers\":[\"usd\"]}' WHERE id=17");
        var req = request(14);
        req.setLookupDatasourceIds(List.of(17L));
        error("OFFLINE_LOOKUP_TABLE_REQUIRED",400,() -> service.createDraft(req));
        jdbc.update("UPDATE bdp_datasource SET storage_binding_json='{\"offlineTable\":\"dwd_fx\"}' WHERE id=17");
        var draft = service.createDraft(req);
        assertEquals("market:rates",draft.getCoreLogicSummary().getFxTable());
        assertTrue(draft.getPythonScript().contains(".dwd_fx AS fx"));
        var f = service.confirmDraft(draft.getDraftId(),reviewed(1));
        assertEquals(target,features.findById(f.getId()).orElseThrow().getTargetTable());
        assertEquals(target,jdbc.queryForObject("SELECT target_table FROM bdp_feature_knowledge WHERE feature_id=?",String.class,f.getId()));
        var diagnostic = new FeatureVerifyRequest();
        diagnostic.setDiagnosticOnly(true);
        assertTrue(inspection.verifyFeature(f.getId(),diagnostic).getOfflineSql().contains("warehouse.dwd_fx AS fx"));
        jdbc.update("UPDATE bdp_datasource SET storage_binding_json='{}' WHERE id=17");
        error("OFFLINE_LOOKUP_TABLE_REQUIRED",400,() -> inspection.verifyFeature(f.getId(),diagnostic));
    }

    private void mockFirstBaselineWrite() throws Exception {
        when(storage.resolveCutover(eq(1L), any(), anyLong())).thenReturn(1000L);
        when(storage.writeDorisBaselines(eq(1L), eq(12L), anyString(), eq(1), anyList(), any(Runnable.class))).thenReturn(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"UNKNOWN", "CANCEL_REQUESTED", "DANGLING", "FOREIGN_JOB", "FOREIGN_ENV"})
    void lifetimeRejectsInvalidActiveAttemptBeforeReservation(String state) throws Exception {
        var id = lifetimeDraft().getDraftId();
        startAttempt();
        versionedWorker();
        mockFirstBaselineWrite();
        switch (state) {
            case "DANGLING" -> jdbc.update("UPDATE bdp_compute_job SET active_attempt_id=101 WHERE id=10");
            case "FOREIGN_JOB" -> jdbc.update("UPDATE bdp_job_submission_attempt SET job_id=20 WHERE id=100");
            case "FOREIGN_ENV" -> jdbc.update("UPDATE bdp_job_submission_attempt SET environment_id=2 WHERE id=100");
            default -> jdbc.update("UPDATE bdp_job_submission_attempt SET status=? WHERE id=100", state);
        }

        error("STALE_ATTEMPT_OR_VERSION_ACK", 409, () -> service.confirmDraft(id, cutoff(1000)));
        assertEquals("DRAFT_REVIEW", drafts.findById(id).orElseThrow().getStage());
        assertEquals(0, features.count());
        verifyNoInteractions(executor, storage);
    }

    @ParameterizedTest
    @ValueSource(strings = {"SUBMITTING", "REPLAYING", "RUNNING", "WARMING_UP", "ONLINE"})
    void lifetimeAllowsFirstBaselineButNotRebuildDuringActiveAttempt(String state) throws Exception {
        startAttempt();
        jdbc.update("UPDATE bdp_job_submission_attempt SET status=? WHERE id=100", state);
        jdbc.update("UPDATE bdp_compute_job SET status=?, sink_ids_json='[14]' WHERE id=10", state);
        versionedWorker();
        mockFirstBaselineWrite();

        var result = service.confirmDraft(lifetimeDraft().getDraftId(), cutoff(1000));
        assertEquals("READY", result.getBackfillStatus());
        assertEquals("PENDING_LOAD", result.getLifecycleStage());
        assertEquals("REDEPLOY_REQUIRED", result.getErrorMessage());
        assertEquals(12L, result.getSinkDatasourceId());
        error("JOB_ACTIVE_ATTEMPT_EXISTS", 409, () -> service.rebackfill(result.getId(), cutoff(2000)));
        verify(executor).execute(anyMap());
        assertTrue(service.getFeature(result.getId()).isBaselineValid());
    }

    @ParameterizedTest
    @ValueSource(strings = {"NONE", "CANCELED", "FINISHED", "FAILED", "LEGACY_MIGRATED"})
    void lifetimeWithoutLiveAttemptCanAwaitDeployment(String state) throws Exception {
        if (!"NONE".equals(state)) {
            startAttempt();
            jdbc.update("UPDATE bdp_job_submission_attempt SET status=? WHERE id=100", state);
        }
        versionedWorker();
        mockFirstBaselineWrite();

        var result = service.confirmDraft(lifetimeDraft().getDraftId(), cutoff(1000));
        assertEquals("READY", result.getBackfillStatus());
        assertEquals("PENDING_LOAD", result.getLifecycleStage());
        assertNull(result.getErrorMessage());
    }

    @Test void lifetimePreviewDoesNotRequireAnAttachableAttempt() throws Exception {
        startAttempt();
        jdbc.update("UPDATE bdp_job_submission_attempt SET status='UNKNOWN' WHERE id=100");
        var id = lifetimeDraft().getDraftId();
        var preview = cutoff(1000);
        preview.setDryRunBackfill(true);
        when(executor.execute(anyMap())).thenReturn(Map.of("dry_run", true, "backfill_status", "DRY_RUN_COMPLETED"));

        assertEquals("DRY_RUN_COMPLETED", service.confirmDraft(id, preview).getBackfillStatus());
        verify(executor).execute(argThat(payload -> Boolean.TRUE.equals(payload.get("dryRun"))));
        verifyNoInteractions(storage);
        assertEquals("DRAFT_REVIEW", drafts.findById(id).orElseThrow().getStage());
        assertEquals(0, features.count());
    }

    @ParameterizedTest
    @ValueSource(strings = {"UNKNOWN", "CANCEL_REQUESTED"})
    void attemptChangeDuringWriteStillFencesPublication(String state) throws Exception {
        startAttempt();
        jdbc.update("UPDATE bdp_job_submission_attempt SET status='SUBMITTING' WHERE id=100");
        var id = lifetimeDraft().getDraftId();
        versionedWorker();
        when(storage.resolveCutover(eq(1L), any(), anyLong())).thenReturn(1000L);
        when(storage.writeDorisBaselines(eq(1L), eq(12L), anyString(), eq(1), anyList(), any(Runnable.class)))
                .thenAnswer(call -> {
                    assertEquals(1, jdbc.update("UPDATE bdp_job_submission_attempt SET status=? WHERE id=100", state));
                    return 1;
                });

        error("STALE_ATTEMPT_OR_VERSION_ACK", 409, () -> service.confirmDraft(id, cutoff(1000)));
        assertEquals("CONFIRMED", drafts.findById(id).orElseThrow().getStage());
        var feature = features.findByEnvironmentIdAndFeatureCode(1L, "same_code").orElseThrow();
        assertBlocked(feature.getId(), 1);
        error("JOB_ACTIVE_ATTEMPT_EXISTS", 409, () -> service.rebackfill(feature.getId(), cutoff(2000)));
        verify(executor).execute(anyMap());
    }

    @Test void formalPublicationRequiresAnExplicitJob() {
        var req = request(12);
        req.setJobId(null);
        var draft = service.createDraft(req);
        var confirm = reviewed(1);
        error("FEATURE_JOB_REQUIRED",400,() -> service.confirmDraft(draft.getDraftId(),confirm));
        confirm.setJobId(10L);
        assertEquals(10L, service.confirmDraft(draft.getDraftId(),confirm).getJobId());
    }
}
