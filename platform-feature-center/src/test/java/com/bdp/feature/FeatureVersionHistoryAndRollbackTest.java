package com.bdp.feature;

import com.bdp.cluster.context.EnvironmentContextHolder;
import com.bdp.cluster.service.MaintenanceGateService;
import com.bdp.common.exception.BdpException;
import com.bdp.common.spi.script.ScriptValidationResult;
import com.bdp.feature.dto.*;
import com.bdp.feature.entity.BdpFeatureMetaEntity;
import com.bdp.feature.repository.BdpFeatureDraftRepository;
import com.bdp.feature.repository.BdpFeatureMetaRepository;
import com.bdp.feature.service.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Acceptance #24 integration suite:
 * - Immutable per-version snapshot ledger in bdp_system_state (state_key = FEAT_VER::{envId}::{featureId}::{version})
 * - Keeps bdp_feature_draft strictly pure (draft rows only, zero version snapshot rows)
 * - Draft APIs strictly reject version snapshot IDs (404 DRAFT_NOT_FOUND)
 * - Full lifecycle: v1 (INITIAL_PUBLISH) -> v2 (REBUILD) -> v3 (ADMIN_CUSTOM) -> rollback guards -> v4 (ROLLBACK <- v1)
 * - Clean failure reversal when rollback offline backfill returns FAILED or throws an exception
 * - Legacy un-snapshotted feature synthesis on-read & pre-mutation backfill
 * - ROLLING feature rollback & cross-environment isolation
 */
@SpringBootTest(classes = FeatureTestApplication.class, properties = {
        "spring.jpa.hibernate.ddl-auto=validate", "bdp.security.dev-mode=false",
        "bdp.security.master-key=0123456789abcdef0123456789abcdef", "bdp.upgrade.runner.enabled=false",
        "bdp.knowledge.sync-on-startup=false", "bdp.ai.provider=disabled"})
@AutoConfigureMockMvc
class FeatureVersionHistoryAndRollbackTest {

    @Autowired JdbcTemplate jdbc;
    @Autowired FeatureOnboardingService service;
    @Autowired BdpFeatureMetaRepository features;
    @Autowired BdpFeatureDraftRepository drafts;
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

    @BeforeEach
    void seed() throws Exception {
        EnvironmentContextHolder.clear();
        for (String table : List.of("bdp_feature_load_ack", "bdp_feature_verify_log", "bdp_feature_knowledge",
                "bdp_feature_ai_turn", "bdp_feature_ai_session", "bdp_feature_draft", "bdp_feature_meta",
                "bdp_job_submission_attempt", "bdp_compute_job", "bdp_datasource", "bdp_cluster")) {
            jdbc.update("DELETE FROM " + table);
        }
        jdbc.update("DELETE FROM bdp_system_state WHERE state_key LIKE 'FEAT_VER::%'");
        jdbc.update("DELETE FROM bdp_environment WHERE id <> 1");
        jdbc.update("INSERT INTO bdp_environment(id,env_code,env_name,status) VALUES (2,'other','Other','ACTIVE')");
        gate.unlockGate(Map.of());

        when(actor.currentUserId()).thenReturn(1L);
        when(actor.currentUsername()).thenReturn("admin");
        when(actor.currentRole()).thenReturn("ADMIN");
        when(actor.isAdmin()).thenReturn(true);
        when(validator.validateDualScripts(any(), any())).thenReturn(ScriptValidationResult.passed());

        for (int env = 1; env <= 2; env++) {
            int base = env * 10;
            jdbc.update("INSERT INTO bdp_cluster(id,environment_id,cluster_code,cluster_name,cluster_type,connection_config,physical_cluster_id,status) VALUES (?,?,?,?,?,?,?,'ACTIVE')",
                    base, env, "cluster" + env, "Cluster", "DORIS",
                    "{\"feHost\":\"doris.example\",\"username\":\"test\",\"database\":\"warehouse\"}", "physical" + env);
            datasource(base + 1, env, base, "KAFKA", "events", "events");
            jdbc.update("UPDATE bdp_datasource SET event_format='flat-json',discriminator_field='table_name',connection_config='{\"topic\":\"events\"}' WHERE id=?", base + 1);
            datasource(base + 2, env, base, "DORIS_SINK", "sink", "feature_values");
            datasource(base + 3, env, base, "DORIS", "offline", "dwd_events");
            jdbc.update("INSERT INTO bdp_compute_job(id,environment_id,job_code,job_name,datasource_ids_json,parallelism,status) VALUES (?,?,'job','Job','[]',2,'CREATED')",
                    base, env);
        }

        stubSuccessfulBackfill();
    }

    private void datasource(long id, long env, long cluster, String type, String code, String table) {
        jdbc.update("INSERT INTO bdp_datasource(id,environment_id,cluster_id,datasource_code,datasource_name,datasource_type,connection_config,table_name,status,physical_verified,schema_metadata,candidate_dimensions,storage_binding_json) VALUES (?,?,?,?,?,?,'{}',?,'ACTIVE',true,?,'[\"user_id\"]','{}')",
                id, env, cluster, code, code, type, table,
                "{\"columnFamily\":\"cf\",\"tableName\":\"events\",\"fields\":{\"user_id\":\"STRING\",\"amount\":\"DECIMAL\",\"event_time\":\"BIGINT\"}}");
    }

    private void stubSuccessfulBackfill() throws Exception {
        reset(executor, storage);
        when(executor.mode()).thenReturn("MOCK_WORKER");
        when(storage.resolveCutover(anyLong(), any(), anyLong())).thenAnswer(inv -> inv.getArgument(2));
        when(storage.writeDorisBaselines(anyLong(), anyLong(), anyString(), anyInt(), anyList(), any()))
                .thenAnswer(inv -> ((List<?>) inv.getArgument(4)).size());
        when(storage.writeHBaseBaselines(anyLong(), anyLong(), anyString(), anyInt(), anyList(), any()))
                .thenAnswer(inv -> ((List<?>) inv.getArgument(4)).size());
        when(executor.execute(anyMap())).thenAnswer(inv -> {
            Map<String, Object> payload = inv.getArgument(0);
            return Map.of(
                    "status", "READY",
                    "dry_run", false,
                    "taskId", payload.get("taskId"),
                    "feature_code", payload.get("featureCode"),
                    "feature_version", payload.get("featureVersion"),
                    "cutoff_ts", payload.get("cutoffTs"),
                    "rows_written", 1,
                    "baseline_rows", List.of(Map.of(
                            "feature_code", payload.get("featureCode"),
                            "feature_version", payload.get("featureVersion"),
                            "cutoff_ts", payload.get("cutoffTs"),
                            "composite_key", "user_id=u1",
                            "dimensions", Map.of("user_id", "u1"),
                            "base_val", "100.00"
                    ))
            );
        });
    }

    private FeatureDraftRequest lifetimeRequest(String code) {
        FeatureDraftRequest req = new FeatureDraftRequest();
        req.setDatasourceId(11L);
        req.setSinkDatasourceId(12L);
        req.setJobId(10L);
        req.setFeatureCode(code);
        req.setFeatureName("Lifetime Feature " + code);
        req.setSourceTable("events");
        req.setDimensions(List.of("user_id"));
        req.setMetricType("SUM");
        req.setWindowType("LIFETIME");
        return req;
    }

    private FeatureConfirmRequest confirmReq(int expectedRevision, long cutoffTs) {
        FeatureConfirmRequest req = new FeatureConfirmRequest();
        req.setExpectedRevision(expectedRevision);
        req.setCutoffTs(cutoffTs);
        req.setDryRunBackfill(false);
        return req;
    }

    private FeatureConfirmRequest rebackfillReq(int expectedVersion, long cutoffTs) {
        FeatureConfirmRequest req = new FeatureConfirmRequest();
        req.setExpectedVersion(expectedVersion);
        req.setCutoffTs(cutoffTs);
        req.setDryRunBackfill(false);
        return req;
    }

    private FeatureRollbackRequest rollbackReq(int expectedVersion, int targetVersion, long cutoffTs,
                                               boolean approved, String reason) {
        FeatureRollbackRequest req = new FeatureRollbackRequest();
        req.setExpectedVersion(expectedVersion);
        req.setTargetVersion(targetVersion);
        req.setCutoffTs(cutoffTs);
        req.setApprovalConfirmed(approved);
        req.setReason(reason);
        return req;
    }

    @Test
    void fullVersionHistoryDiffGuardsRollbackAndCleanFailureReversal() throws Exception {
        long t1 = 1766400000000L;
        long t2 = 1766486400000L;
        long t3 = 1766572800000L;
        long t4 = 1766659200000L;

        // 1. Initial publish -> v1 (INITIAL_PUBLISH)
        FeatureDraftResponse draft = service.createDraft(lifetimeRequest("lt_ver_hist"));
        FeatureMetaResponse v1 = service.confirmDraft(draft.getDraftId(), confirmReq(1, t1));
        Long featureId = v1.getId();
        assertEquals(1, v1.getVersion());
        assertEquals("READY", v1.getBackfillStatus());
        String v1Groovy = v1.getGroovyScript();
        String v1Python = v1.getPythonScript();
        String v1Digest = v1.getTemplateDigest();

        // Snapshot row lives in bdp_system_state (never bdp_feature_draft) and is rejected by draft APIs!
        String v1SnapId = "fver-" + featureId + "-v1";
        String v1StateKey = "FEAT_VER::1::" + featureId + "::1";
        assertEquals(1, drafts.count(), "bdp_feature_draft must contain ONLY the confirmed draft and zero version snapshot rows");
        assertFalse(drafts.existsById(v1SnapId));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM bdp_system_state WHERE state_key = ?", Integer.class, v1StateKey));
        assertEquals(0, service.getActiveDraftCount());
        assertFalse(service.discardUnconfirmedDraft(v1SnapId));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM bdp_system_state WHERE state_key = ?", Integer.class, v1StateKey));

        mvc.perform(get("/api/v1/features/draft/" + v1SnapId)
                        .header("X-BDP-Environment", "default"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("DRAFT_NOT_FOUND"));

        BdpException getSnapEx = assertThrows(BdpException.class, () -> service.getDraft(v1SnapId));
        assertEquals("DRAFT_NOT_FOUND", getSnapEx.getErrorCode());
        assertEquals(404, getSnapEx.getHttpStatus());

        FeatureDraftUpdateRequest mutateSnap = new FeatureDraftUpdateRequest();
        mutateSnap.setExpectedRevision(1);
        mutateSnap.setEditedGroovyScript("// tamper");
        BdpException reviseSnapEx = assertThrows(BdpException.class, () -> service.reviseDraft(v1SnapId, mutateSnap));
        assertEquals("DRAFT_NOT_FOUND", reviseSnapEx.getErrorCode());

        BdpException confirmSnapEx = assertThrows(BdpException.class, () -> service.confirmDraft(v1SnapId, confirmReq(1, t1)));
        assertEquals("DRAFT_NOT_FOUND", confirmSnapEx.getErrorCode());

        // 2. Rebuild -> v2 (REBUILD)
        when(actor.currentUsername()).thenReturn("alice");
        FeatureMetaResponse v2 = service.rebackfill(featureId, rebackfillReq(1, t2));
        assertEquals(2, v2.getVersion());
        assertEquals(t2, v2.getCutoffTs());
        assertEquals("READY", v2.getBackfillStatus());

        // 3. Simulate an ADMIN_CUSTOM edit advancing to v3 (e.g. admin-authored custom logic)
        BdpFeatureMetaEntity entity = features.findById(featureId).orElseThrow();
        entity.setVersion(3);
        entity.setCutoffTs(t3);
        entity.setGroovyScript(v1Groovy + "\n// v3 custom admin tweak");
        entity.setPythonScript(v1Python + "\n# v3 admin custom python tweak");
        entity.setScriptOrigin("ADMIN_CUSTOM");
        features.saveAndFlush(entity);

        // GET /api/v1/features/{id}/versions lists v3 (synthesized active), v2 (REBUILD), v1 (INITIAL_PUBLISH)
        String versionsJson = mvc.perform(get("/api/v1/features/" + featureId + "/versions")
                        .header("X-BDP-Environment", "default"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode versions = mapper.readTree(versionsJson).path("data");
        assertEquals(3, versions.size());
        assertEquals(3, versions.get(0).path("version").asInt());
        assertTrue(versions.get(0).path("active").asBoolean());
        assertEquals("ADMIN_CUSTOM", versions.get(0).path("scriptOrigin").asText());
        assertEquals(2, versions.get(1).path("version").asInt());
        assertFalse(versions.get(1).path("active").asBoolean());
        assertEquals("REBUILD", versions.get(1).path("operation").asText());
        assertEquals("alice", versions.get(1).path("actor").asText());
        assertEquals(1, versions.get(2).path("version").asInt());
        assertEquals("INITIAL_PUBLISH", versions.get(2).path("operation").asText());
        assertEquals(v1Groovy, versions.get(2).path("groovyScript").asText());
        assertNotEquals(versions.get(0).path("groovyScript").asText(), versions.get(2).path("groovyScript").asText());

        // 4. Guard checks on POST /api/v1/features/{id}/rollback
        // 4a. Stale expectedVersion -> 409 FEATURE_VERSION_CONFLICT
        mvc.perform(post("/api/v1/features/" + featureId + "/rollback")
                        .header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(rollbackReq(1, 1, t4, true, "stale base check"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("FEATURE_VERSION_CONFLICT"));

        // 4b. Missing approvalConfirmed -> 400 ROLLBACK_APPROVAL_REQUIRED
        mvc.perform(post("/api/v1/features/" + featureId + "/rollback")
                        .header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(rollbackReq(3, 1, t4, false, "not approved"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("ROLLBACK_APPROVAL_REQUIRED"));

        // 4c. Blank reason -> 400 ROLLBACK_APPROVAL_REQUIRED
        mvc.perform(post("/api/v1/features/" + featureId + "/rollback")
                        .header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(rollbackReq(3, 1, t4, true, "   "))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("ROLLBACK_APPROVAL_REQUIRED"));

        // 4d. targetVersion == currentVersion -> 400 INVALID_ROLLBACK_TARGET
        mvc.perform(post("/api/v1/features/" + featureId + "/rollback")
                        .header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(rollbackReq(3, 3, t4, true, "same version"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ROLLBACK_TARGET"));

        // 4e. Missing snapshot -> 404 FEATURE_VERSION_NOT_FOUND
        mvc.perform(post("/api/v1/features/" + featureId + "/rollback")
                        .header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(rollbackReq(3, 99, t4, true, "missing snap"))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("FEATURE_VERSION_NOT_FOUND"));

        // 4f. Active running job attempt blocks rollback -> 409 JOB_ACTIVE_ATTEMPT_EXISTS
        jdbc.update("INSERT INTO bdp_job_submission_attempt(id,environment_id,job_id,submission_mode,idempotency_key,correlation_id,parallelism,status) VALUES(201,1,10,'SESSION_REST','k201','c201',2,'RUNNING')");
        jdbc.update("UPDATE bdp_compute_job SET active_attempt_id=201 WHERE id=10");
        mvc.perform(post("/api/v1/features/" + featureId + "/rollback")
                        .header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(rollbackReq(3, 1, t4, true, "running job check"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("JOB_ACTIVE_ATTEMPT_EXISTS"));
        jdbc.update("UPDATE bdp_job_submission_attempt SET status='CANCELED' WHERE id=201");

        // 5. Successful rollback: non-admin OPERATOR rolls back from v3 (ADMIN_CUSTOM) to v1 (COMPILER_TEMPLATE) -> v4
        when(actor.isAdmin()).thenReturn(false);
        when(actor.currentRole()).thenReturn("OPERATOR");
        when(actor.currentUsername()).thenReturn("op-bob");

        String rollbackBody = mvc.perform(post("/api/v1/features/" + featureId + "/rollback")
                        .header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(rollbackReq(3, 1, t4, true, "Revert broken v3 custom rule to stable v1"))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode v4 = mapper.readTree(rollbackBody).path("data");
        assertEquals(4, v4.path("version").asInt());
        assertEquals("READY", v4.path("backfillStatus").asText());
        assertTrue(v4.path("baselineValid").asBoolean());
        assertEquals(t4, v4.path("cutoffTs").asLong());
        assertEquals(v1Groovy, v4.path("groovyScript").asText());
        assertEquals(v1Python, v4.path("pythonScript").asText());
        assertEquals(v1Digest, v4.path("templateDigest").asText());
        assertEquals("COMPILER_TEMPLATE", v4.path("scriptOrigin").asText());
        assertEquals("ROLLBACK", v4.path("coreLogicSummary").path("versionOperation").asText());
        assertEquals(1, v4.path("coreLogicSummary").path("restoredFromVersion").asInt());
        assertEquals("Revert broken v3 custom rule to stable v1", v4.path("coreLogicSummary").path("rollbackReason").asText());

        // Verify v3 snapshot was durably backfilled before v4, and v4 snapshot records ROLLBACK <- v1
        List<FeatureVersionSnapshotResponse> afterRollback = service.listFeatureVersions(featureId);
        assertEquals(4, afterRollback.size());
        assertEquals(4, afterRollback.get(0).getVersion());
        assertTrue(afterRollback.get(0).isActive());
        assertEquals("ROLLBACK", afterRollback.get(0).getOperation());
        assertEquals(1, afterRollback.get(0).getRestoredFromVersion());
        assertEquals("op-bob", afterRollback.get(0).getActor());
        assertEquals("Revert broken v3 custom rule to stable v1", afterRollback.get(0).getReason());
        assertEquals(3, afterRollback.get(1).getVersion());
        assertEquals("ADMIN_CUSTOM", afterRollback.get(1).getScriptOrigin());

        // 6. Non-admin CANNOT roll back to v3 (ADMIN_CUSTOM Python script) -> 403 CUSTOM_SCRIPT_REQUIRES_ADMIN
        mvc.perform(post("/api/v1/features/" + featureId + "/rollback")
                        .header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(rollbackReq(4, 3, t4, true, "non-admin custom script"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CUSTOM_SCRIPT_REQUIRES_ADMIN"));
        assertEquals(4, features.findById(featureId).orElseThrow().getVersion());

        // 7. CLEAN FAILURE REVERSAL (Case A: worker returns FAILED status)
        BdpFeatureMetaEntity beforeFail = features.findById(featureId).orElseThrow();
        String expectedProofBeforeFail = beforeFail.getBaselineProofJson();
        assertNotNull(expectedProofBeforeFail);

        doReturn(Map.of("status", "FAILED", "error", "simulated worker failure")).when(executor).execute(anyMap());
        mvc.perform(post("/api/v1/features/" + featureId + "/rollback")
                        .header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(rollbackReq(4, 2, t4 + 60000L, true, "rollback with worker failure"))))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("ROLLBACK_BACKFILL_FAILED"))
                .andExpect(jsonPath("$.data.revertedToPrevious").value(true))
                .andExpect(jsonPath("$.data.restoredPreviousVersion").value(4));

        BdpFeatureMetaEntity afterWorkerFail = features.findById(featureId).orElseThrow();
        assertEquals(4, afterWorkerFail.getVersion());
        assertEquals("READY", afterWorkerFail.getBackfillStatus());
        assertEquals(t4, afterWorkerFail.getCutoffTs());
        assertEquals(v1Groovy, afterWorkerFail.getGroovyScript());
        assertEquals(v1Python, afterWorkerFail.getPythonScript());
        assertEquals(expectedProofBeforeFail, afterWorkerFail.getBaselineProofJson());
        assertFalse(drafts.existsById("fver-" + featureId + "-v5"));
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM bdp_system_state WHERE state_key = ?", Integer.class,
                "FEAT_VER::1::" + featureId + "::5"));
        assertEquals(1, drafts.count());
        assertTrue(service.getFeature(featureId).isBaselineValid());

        // 8. CLEAN FAILURE REVERSAL (Case B: storage/worker throws RuntimeException)
        doThrow(new RuntimeException("simulated storage outage")).when(executor).execute(anyMap());
        mvc.perform(post("/api/v1/features/" + featureId + "/rollback")
                        .header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(rollbackReq(4, 2, t4 + 120000L, true, "rollback with storage exception"))))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("ROLLBACK_BACKFILL_FAILED"));

        BdpFeatureMetaEntity afterExceptionFail = features.findById(featureId).orElseThrow();
        assertEquals(4, afterExceptionFail.getVersion());
        assertEquals("READY", afterExceptionFail.getBackfillStatus());
        assertEquals(t4, afterExceptionFail.getCutoffTs());
        assertEquals(v1Groovy, afterExceptionFail.getGroovyScript());
        assertEquals(expectedProofBeforeFail, afterExceptionFail.getBaselineProofJson());
        assertFalse(drafts.existsById("fver-" + featureId + "-v5"));
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM bdp_system_state WHERE state_key = ?", Integer.class,
                "FEAT_VER::1::" + featureId + "::5"));
        assertEquals(1, drafts.count());
    }

    @Test
    void legacyFeatureSynthesizesVersionOnReadAndBackfillsBeforeRebackfillAndCrossEnvIsolation() throws Exception {
        long t1 = 1766400000000L;
        long t2 = 1766486400000L;

        // Create feature normally, then delete its snapshot row to simulate a pre-existing legacy feature
        FeatureDraftResponse draft = service.createDraft(lifetimeRequest("lt_legacy_feat"));
        FeatureMetaResponse v1 = service.confirmDraft(draft.getDraftId(), confirmReq(1, t1));
        Long featureId = v1.getId();
        String v1Key = "FEAT_VER::1::" + featureId + "::1";
        String v2Key = "FEAT_VER::1::" + featureId + "::2";
        jdbc.update("DELETE FROM bdp_system_state WHERE state_key = ?", v1Key);
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM bdp_system_state WHERE state_key = ?", Integer.class, v1Key));

        // Synthesizes v1 on-read
        List<FeatureVersionSnapshotResponse> legacyList = service.listFeatureVersions(featureId);
        assertEquals(1, legacyList.size());
        assertEquals(1, legacyList.get(0).getVersion());
        assertTrue(legacyList.get(0).isActive());
        assertEquals("INITIAL_PUBLISH", legacyList.get(0).getOperation());

        // Cross-environment isolation on versions & rollback
        mvc.perform(get("/api/v1/features/" + featureId + "/versions")
                        .header("X-BDP-Environment", "other"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CROSS_ENV_REFERENCE_DENIED"));
        mvc.perform(post("/api/v1/features/" + featureId + "/rollback")
                        .header("X-BDP-Environment", "other")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(rollbackReq(1, 1, t2, true, "cross env"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CROSS_ENV_REFERENCE_DENIED"));

        // Rebackfill backfills v1 snapshot durably before creating v2, keeping bdp_feature_draft pure
        FeatureMetaResponse v2 = service.rebackfill(featureId, rebackfillReq(1, t2));
        assertEquals(2, v2.getVersion());
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM bdp_system_state WHERE state_key = ?", Integer.class, v1Key));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM bdp_system_state WHERE state_key = ?", Integer.class, v2Key));
        assertEquals(1, drafts.count());
        assertEquals(2, service.listFeatureVersions(featureId).size());
    }

    @Test
    void rollingFeatureRollbackWithoutOfflineBackfillAnchorsCutoffAndPreservesHistory() throws Exception {
        long t1 = 1766400000000L;
        long t2 = 1766486400000L;
        long t3 = 1766572800000L;

        FeatureDraftRequest req = lifetimeRequest("rolling_ver_hist");
        req.setWindowType("ROLLING");
        req.setWindowSizeSeconds(300L);
        FeatureDraftResponse draft = service.createDraft(req);
        FeatureMetaResponse v1 = service.confirmDraft(draft.getDraftId(), confirmReq(1, t1));
        assertEquals(1, v1.getVersion());
        assertEquals("NONE", v1.getBackfillStatus());

        FeatureMetaResponse v2 = service.rebackfill(v1.getId(), rebackfillReq(1, t2));
        assertEquals(2, v2.getVersion());
        assertEquals("NONE", v2.getBackfillStatus());

        FeatureMetaResponse v3 = service.rollbackFeature(
                v1.getId(), rollbackReq(2, 1, t3, true, "Rollback rolling feature to v1"));
        assertEquals(3, v3.getVersion());
        assertEquals(t3, v3.getCutoffTs());
        assertEquals("NONE", v3.getBackfillStatus());
        assertEquals("ROLLBACK", v3.getCoreLogicSummary().getVersionOperation());
        assertEquals(1, v3.getCoreLogicSummary().getRestoredFromVersion());

        List<FeatureVersionSnapshotResponse> versions = service.listFeatureVersions(v1.getId());
        assertEquals(3, versions.size());
        assertEquals("ROLLBACK", versions.get(0).getOperation());
        assertEquals(1, versions.get(0).getRestoredFromVersion());
        assertEquals("REBUILD", versions.get(1).getOperation());
        assertEquals("INITIAL_PUBLISH", versions.get(2).getOperation());
    }
}
