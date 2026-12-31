package com.bdp.server;

import com.bdp.common.domain.DatasourceType;
import com.bdp.datasource.dto.DatasourceRequest;
import com.bdp.feature.repository.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(properties={"bdp.ai.provider=mock-llm","bdp.knowledge.sync-on-startup=false",
        "spring.datasource.url=jdbc:h2:mem:qa136_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=15000",
        "bdp.scheduler.enabled=false","bdp.ops.background-probe.enabled=false","bdp.seed.components.enabled=false"})
@Import(AiFeatureDialogueTest.MockProviderConfig.class)
@AutoConfigureMockMvc
@ActiveProfiles("h2")
class AiCandidateR136IT extends FeatureTestAssets {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired BdpFeatureMetaRepository features;
    @Autowired BdpFeatureKnowledgeRepository knowledge;
    @Autowired BdpFeatureDraftRepository drafts;
    @Autowired BdpFeatureAiTurnRepository turns;
    @Autowired BdpFeatureAiSessionRepository sessions;

    private final Cookie owner = new Cookie("BDP_AI_OWNER", UUID.randomUUID().toString().replace("-", ""));
    private String session;
    private String path;
    private JsonNode first;
    private long job;
    private static final String KB = "/api/v1/knowledge/features";

    @BeforeEach
    void start() throws Exception {
        try (var connection = jdbc.getDataSource().getConnection()) {
            assertTrue(connection.getMetaData().getURL().startsWith("jdbc:h2:mem:"));
        }
        AiFeatureDialogueTest.MockProviderConfig.HANDLER.set(messages -> {throw new AssertionError("Unexpected model");});
        turns.deleteAll();
        sessions.deleteAll();
        drafts.deleteAll();
        knowledge.deleteAll();
        features.deleteAll();
        jdbc.update("DELETE FROM bdp_compute_job");
        jdbc.update("DELETE FROM bdp_datasource");
        jdbc.update("INSERT INTO bdp_compute_job(environment_id,job_code,job_name,datasource_ids_json) VALUES(1,'qa136','QA 132','[]')");
        job = jdbc.queryForObject("SELECT id FROM bdp_compute_job WHERE job_code='qa136'",Long.class);

        var kafka = asset("kafka_fin_ledger_rt", DatasourceType.KAFKA);
        kafka.setEventFormat("flat-json");
        kafka.setDiscriminatorField("table_name");
        kafka.setConnectionConfig(Map.of("topic","qa136"));
        kafka.setSchemaMetadata(Map.of("tableName","fin_ledger","fields",Map.of(
                "user_id","STRING","currency","STRING","amount","DECIMAL","biz_type","STRING","event_time","BIGINT")));
        kafka.setCandidateDimensions(List.of("user_id","currency"));
        assets.create(kafka);
        hbaseSinkId = storage(DatasourceType.HBASE_SINK,"bdp_rt_feature_store");
        var fx = asset("dim_fx_rate", DatasourceType.HBASE_LOOKUP);
        fx.setConnectionConfig(Map.of("tableName","dim_fx_rate","cacheTtlSeconds",60));
        fx.setSchemaMetadata(Map.of("tableName","dim_fx_rate","rowKeyRule","${currency}",
                "columnFamily","cf","qualifiers",List.of("usd_rate")));
        assets.create(fx);
        session = ok(post("/api/v1/ai/sessions"),Map.of("locale","zh-CN","sinkDatasourceId",hbaseSinkId))
                .path("sessionId").asText();
        first = turn("最近3天用户出金的最大折U金额").path("draft");
        assertEquals(1,first.path("revision").asInt());
        assertEquals(259200,window(first));
        path = "/api/v1/features/draft/"+first.path("draftId").asText();
        assertEquals(0,features.count());
        assertEquals(0,knowledge.count());
    }

    private DatasourceRequest asset(String code, DatasourceType type) {
        var req = new DatasourceRequest();
        req.setDatasourceCode(code);
        req.setDatasourceName(code);
        req.setDatasourceType(type);
        req.setVerifyConnectivity(false);
        return req;
    }

    private record Reply(int status,JsonNode body) {}
    private Reply call(MockHttpServletRequestBuilder request,Object body) throws Exception {
        request.header("X-BDP-Environment","default").cookie(owner);
        if(body!=null) request.contentType("application/json").content(json.writeValueAsBytes(body));
        var response = mvc.perform(request).andReturn().getResponse();
        return new Reply(response.getStatus(),json.readTree(response.getContentAsByteArray()));
    }
    private JsonNode ok(MockHttpServletRequestBuilder request,Object body) throws Exception {
        var r = call(request,body);
        assertEquals(200,r.status(),r.body().path("code").asText());
        return r.body().path("data");
    }
    private JsonNode turn(String message) throws Exception {
        return ok(post("/api/v1/ai/sessions/"+session+"/turns"),Map.of("message",message,"locale","zh-CN",
                "storageType","HBASE","sinkDatasourceId",hbaseSinkId,"targetTable","bdp_rt_feature_store"));
    }
    private long window(JsonNode draft) {
        return draft.path("coreLogicSummary").path("windowSizeSeconds").asLong();
    }
    private JsonNode change() throws Exception {
        var second = turn("改成7天").path("draft");
        assertEquals(first.path("draftId"),second.path("draftId"));
        assertEquals(2,second.path("revision").asInt());
        assertEquals(604800,window(second));
        return second;
    }
    private Map<String,Object> approval(boolean dryRun) {
        return Map.of("expectedRevision",first.path("revision").asInt(),"confirmedBy","qa136","dryRunBackfill",dryRun,"jobId",job);
    }

    @Test
    void normalReviewAndDuplicateSubmission() throws Exception {
        ok(post(path+"/confirm"),approval(true));
        assertEquals(0,features.count());
        assertEquals(0,knowledge.count());
        var created = ok(post(path+"/confirm"),approval(false));
        assertEquals(259200,created.path("windowSizeSeconds").asLong());
        assertEquals(1,features.count());
        assertEquals(1,knowledge.count());
        var again = call(post(path+"/confirm"),approval(false));
        assertEquals(409,again.status());
        assertEquals("DRAFT_ALREADY_CONFIRMED",again.body().path("code").asText());
        assertEquals(1,features.count());
    }

    @Test
    void resetRevokesTheCandidate() throws Exception {
        ok(post("/api/v1/ai/sessions/"+session+"/reset"),null);
        assertEquals(404,call(get(path),null).status());
        assertEquals(404,call(post(path+"/confirm"),approval(false)).status());
        assertEquals(0,features.count());
        assertEquals(0,knowledge.count());
    }

    @Test
    void staleApprovalMustNotPublishAnotherRevision() throws Exception {
        var preview = ok(post(path+"/confirm"),approval(true));
        assertEquals(259200,preview.path("windowSizeSeconds").asLong());
        var oldApproval = approval(false);
        change();
        var r = call(post(path+"/confirm"),oldApproval);
        System.out.printf("R136 stale-confirm http=%d reviewed=259200 latest=604800 saved=%s knowledge=%d%n",
                r.status(),features.findAll().stream().map(f -> f.getWindowSizeSeconds()).toList(),knowledge.count());
        assertEquals(0,features.count(),"Unreviewed revision was published");
        assertEquals(0,knowledge.count());
        denied(r,409,"DRAFT_REVISION_CONFLICT");
        assertEquals(2,ok(get(path),null).path("revision").asInt());
    }

    @Test
    void staleEditorMustNotRestoreOldScriptOverNewSummary() throws Exception {
        var oldScript = first.path("groovyScript").asText();
        var second = change();
        assertFalse(oldScript.isBlank());
        assertNotEquals(oldScript,second.path("groovyScript").asText());
        System.out.printf("R136 scripts differ groovy=true python=%s code=%s%n",
                !first.path("pythonScript").equals(second.path("pythonScript")),
                !first.path("coreLogicSummary").path("featureCode").equals(second.path("coreLogicSummary").path("featureCode")));
        var r = call(put(path),Map.of("expectedRevision",first.path("revision").asInt(),"editedGroovyScript",oldScript));
        var current = ok(get(path),null);
        System.out.printf("R136 stale-edit http=%d revision=%d summary=%d oldScript=%s%n",r.status(),
                current.path("revision").asInt(),window(current),oldScript.equals(current.path("groovyScript").asText()));
        if (r.status()==200) {
            var accepted = call(post(path+"/confirm"),approval(false));
            System.out.printf("R136 mixed-confirm http=%d rows=%d oldGroovySaved=%s newPythonSaved=%s%n",
                    accepted.status(),features.count(),
                    features.findAll().stream().anyMatch(f -> oldScript.equals(f.getGroovyScript())),
                    features.findAll().stream().anyMatch(f -> second.path("pythonScript").asText().equals(f.getPythonScript())));
        }
        denied(r,409,"DRAFT_REVISION_CONFLICT");
        assertEquals(0,knowledge.count());
        assertEquals(second.path("pythonScript"),current.path("pythonScript"));
        assertEquals(604800,window(current));
        assertEquals(2,current.path("revision").asInt());
        assertEquals(second.path("groovyScript"),current.path("groovyScript"));
        assertEquals(0,features.count());
    }

    @Test
    void orphanKnowledgeIsRemovedByRebuild() throws Exception {
        ok(post(path+"/confirm"),approval(false));
        var row = features.findAll().get(0);
        String code = row.getFeatureCode();
        assertEquals(1,ok(get(KB+"/"+code),null).path("featureVersion").asInt());
        // Fault injection only in isolated H2. No public feature delete is assumed.
        features.deleteAll();
        features.flush();
        var old = call(get(KB+"/"+code),null);
        var qa = turn("請查看 "+code+" 的計算口徑");
        assertEquals("KNOWLEDGE_ANSWER",qa.path("status").asText());
        assertFalse(qa.hasNonNull("draft"));
        var rebuild = ok(post(KB+"/rebuild"),null);
        System.out.printf("R136 orphan httpBefore=%d removed=%d%n",old.status(),rebuild.path("removedOrphanCount").asInt());
        assertEquals(0,knowledge.count());
        assertEquals(404,call(get(KB+"/"+code),null).status());
        assertEquals(1,rebuild.path("removedOrphanCount").asInt());
        assertEquals(0,ok(post(KB+"/rebuild"),null).path("removedOrphanCount").asInt());
        var now = turn("請查看 "+code+" 的計算口徑");
        assertEquals("KNOWLEDGE_ANSWER",now.path("status").asText());
        assertEquals(0,now.path("referencedKnowledge").size());
        System.out.printf("R136 orphan knowledge references before=%d after=%d%n",
                qa.path("referencedKnowledge").size(),now.path("referencedKnowledge").size());
    }

    @Test
    void clarificationInvalidatesApprovalAfterKnowledgeQuery() throws Exception {
        var question = turn("目前有哪些已上線特徵？");
        assertEquals("KNOWLEDGE_ANSWER",question.path("status").asText());
        assertFalse(question.hasNonNull("draft"));
        assertEquals("NEEDS_CLARIFICATION",turn("只看成功").path("status").asText());
        assertEquals(404,call(get(path),null).status());
        assertEquals(404,call(post(path+"/confirm"),approval(false)).status());
        assertEquals(0,features.count());
        assertEquals(0,knowledge.count());
    }

    @Test
    void sameCodeIsBlockedEvenIfKnowledgeIsOneVersionBehind() throws Exception {
        var existing = new com.bdp.feature.entity.BdpFeatureMetaEntity();
        existing.setEnvironmentId(1L);
        String code = first.path("coreLogicSummary").path("featureCode").asText();
        existing.setFeatureCode(code);
        existing.setFeatureName("QA original");
        existing.setVersion(8);
        existing.setDatasourceId(first.path("datasourceId").asLong());
        existing.setSinkDatasourceId(hbaseSinkId);
        existing.setTargetTable("bdp_rt_feature_store");
        existing.setStorageType("HBASE");
        existing.setSourceTable("fin_ledger");
        existing.setDimensionsJson("[\"user_id\"]");
        existing.setMetricType("SUM");
        existing.setWindowType("ROLLING");
        existing.setWindowSizeSeconds(604800L);
        existing.setCoreLogicSummary("{}");
        existing.setGroovyScript("synthetic original");
        existing = features.saveAndFlush(existing);
        ok(post(KB+"/rebuild"),null);
        // Deliberate index lag in H2, not a product version update endpoint.
        existing.setVersion(9);
        existing.setFeatureName("QA latest");
        features.saveAndFlush(existing);
        var answer = turn("請查看 "+code+" 的計算口徑");
        assertEquals("KNOWLEDGE_ANSWER",answer.path("status").asText());
        assertFalse(answer.hasNonNull("draft"));
        System.out.printf("R136 confirmed=9 knowledgeBefore=%d%n",
                answer.path("referencedKnowledge").path(0).path("featureVersion").asInt());
        for (boolean dry : List.of(true,false)) {
            var denied = call(post(path+"/confirm"),approval(dry));
            assertEquals(409,denied.status());
            assertEquals("FEATURE_DUPLICATE_CODE",denied.body().path("code").asText());
        }
        assertEquals(1,features.count());
        var kept = features.findById(existing.getId()).orElseThrow();
        assertEquals(9,kept.getVersion());
        assertEquals("synthetic original",kept.getGroovyScript());
        assertEquals(1,ok(get(path),null).path("revision").asInt());
        ok(post(KB+"/rebuild"),null);
        var updated = ok(get(KB+"/"+code),null);
        assertEquals(9,updated.path("featureVersion").asInt());
        assertEquals("QA latest",updated.path("featureName").asText());
        assertEquals(1,knowledge.count());
    }

    @Test
    void supersededRebuildMustNotMoveCutoffBackwardsSilently() throws Exception {
        var v1 = ok(post(path+"/confirm"),approval(false));
        assertEquals(1,v1.path("version").asInt());
        assertEquals("NONE",v1.path("backfillStatus").asText());
        String endpoint = "/api/v1/features/"+v1.path("id").asLong()+"/rebackfill";
        String lookup = KB+"/"+v1.path("featureCode").asText();
        long earlier = System.currentTimeMillis();
        var held = Map.of("expectedVersion",v1.path("version").asInt(),"jobId",job,"cutoffTs",earlier);
        var v2 = ok(post(endpoint),Map.of("expectedVersion",v1.path("version").asInt(),"jobId",job,"cutoffTs",earlier+1));
        assertEquals(2,v2.path("version").asInt());
        assertEquals(2,ok(get(lookup),null).path("featureVersion").asInt());
        var old = call(post(endpoint),held);
        var current = features.findById(v1.path("id").asLong()).orElseThrow();
        System.out.printf("R136 stale-rebuild http=%d version=%d olderCutoff=%s knowledge=%d%n",
                old.status(),current.getVersion(),current.getCutoffTs()==earlier,
                ok(get(lookup),null).path("featureVersion").asInt());
        denied(old,409,"FEATURE_VERSION_CONFLICT");
        assertEquals(2,ok(get(lookup),null).path("featureVersion").asInt());
        assertEquals(2,current.getVersion(),"An older v1 request must not replace a later v2 without renewed approval");
        assertEquals(earlier+1,current.getCutoffTs());
        assertEquals(1,features.count());
    }
    private void denied(Reply reply, int status, String code) {
        assertEquals(status, reply.status());
        assertEquals(code, reply.body().path("code").asText());
    }

    @Test
    void missingOrInvalidReviewNeverAuthorizesWritesOrPreview() throws Exception {
        for (var absent : List.of(Map.of(), Map.of("expectedRevision", 0), Map.of("expectedRevision", 1.5),
                Map.of("expectedRevision", "1"), Map.of("expectedRevision", 4294967297L))) {
            denied(call(put(path), absent), 400, "DRAFT_REVISION_REQUIRED");
            for (boolean dry : List.of(true, false)) {
                var req = new java.util.HashMap<String,Object>(approval(dry));
                req.remove("expectedRevision");
                absent.forEach((k,v)->req.put(k.toString(),v));
                denied(call(post(path+"/confirm"), req), 400, "DRAFT_REVISION_REQUIRED");
            }
        }
        assertEquals(first.path("revision"), ok(get(path), null).path("revision"));
        assertEquals(0, features.count());
        assertEquals(0, knowledge.count());
        var v1 = ok(post(path+"/confirm"), approval(false));
        var endpoint = "/api/v1/features/"+v1.path("id").asLong()+"/rebackfill";
        denied(call(post(endpoint), Map.of("cutoffTs",456L,"jobId",job)), 400, "FEATURE_VERSION_REQUIRED");
        for (var version : List.of(-1,1.5,"1")) {
            denied(call(post(endpoint), Map.of("cutoffTs",456L,"jobId",job,"expectedVersion",version)),
                    400, "FEATURE_VERSION_REQUIRED");
        }
        assertEquals(v1.path("cutoffTs"), ok(get("/api/v1/features/"+v1.path("id").asLong()),null).path("cutoffTs"));
        assertEquals(1,features.findAll().get(0).getVersion());
        assertEquals(1,ok(get(KB+"/"+v1.path("featureCode").asText()),null).path("featureVersion").asInt());
    }

    @Test
    void ownershipIsCheckedBeforeStaleOrMissingVersion() throws Exception {
        change();
        for (var request : List.of(put(path),post(path+"/confirm"))) {
            var response = mvc.perform(request.header("X-BDP-Environment","default")
                    .cookie(new Cookie("BDP_AI_OWNER",UUID.randomUUID().toString().replace("-","")))
                    .contentType("application/json").content("{}")).andReturn().getResponse();
            assertEquals(403,response.getStatus());
            assertEquals("AI_DRAFT_FORBIDDEN",json.readTree(response.getContentAsByteArray()).path("code").asText());
        }
        assertEquals(0, features.count());
        assertEquals(0, knowledge.count());
        assertEquals(2,ok(get(path),null).path("revision").asInt());
    }

    @Test
    void onlyExplicitReviewOfNewRevisionCanPublishIt() throws Exception {
        var revised = change();
        denied(call(post(path+"/confirm"), approval(true)), 409, "DRAFT_REVISION_CONFLICT");
        assertEquals(0,features.count());
        assertEquals(0,knowledge.count());
        var edit = ok(put(path), Map.of("expectedRevision",revised.path("revision").asInt(),
                "editedGroovyScript",revised.path("groovyScript").asText()+"\n// reviewed"));
        assertEquals(3,edit.path("revision").asInt());
        var req = new java.util.HashMap<>(approval(false));
        req.put("expectedRevision",2);
        denied(call(post(path+"/confirm"),req),409,"DRAFT_REVISION_CONFLICT");
        req.put("expectedRevision",3);
        var v1 = ok(post(path+"/confirm"),req);
        assertEquals(604800,v1.path("windowSizeSeconds").asLong());
        assertEquals(edit.path("groovyScript").asText(),features.findAll().get(0).getGroovyScript());
        assertEquals(1,knowledge.count());
    }

    private List<Reply> together(java.util.concurrent.Callable<Reply> left,
                                 java.util.concurrent.Callable<Reply> right) throws Exception {
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        var ready = new java.util.concurrent.CyclicBarrier(2);
        try {
            var a = pool.submit(() -> { ready.await(10,java.util.concurrent.TimeUnit.SECONDS); return left.call(); });
            var b = pool.submit(() -> { ready.await(10,java.util.concurrent.TimeUnit.SECONDS); return right.call(); });
            var results = List.of(a.get(30,java.util.concurrent.TimeUnit.SECONDS), b.get(30,java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(List.of(200,409),results.stream().map(Reply::status).sorted().toList());
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void twoEditorsAndTwoPublishersCannotBothWin() throws Exception {
        String script = first.path("groovyScript").asText();
        var edits = together(
                () -> call(put(path),Map.of("expectedRevision",1,"editedGroovyScript",script+"\n// A")),
                () -> call(put(path),Map.of("expectedRevision",1,"editedGroovyScript",script+"\n// B")));
        var latest = ok(get(path),null);
        assertEquals(2,latest.path("revision").asInt());
        assertEquals(script+(edits.get(0).status()==200?"\n// A":"\n// B"),latest.path("groovyScript").asText());
        var req = new java.util.HashMap<>(approval(false));
        req.put("expectedRevision",2);
        together(() -> call(post(path+"/confirm"),req), () -> call(post(path+"/confirm"),req));
        assertEquals(1,features.count());
        assertEquals(1,knowledge.count());
        assertEquals(latest.path("groovyScript").asText(), features.findAll().get(0).getGroovyScript());
        var endpoint="/api/v1/features/"+features.findAll().get(0).getId()+"/rebackfill";
        long t = System.currentTimeMillis();
        var attempts = together(
                () -> call(post(endpoint),Map.of("expectedVersion",1,"cutoffTs",t,"jobId",job)),
                () -> call(post(endpoint),Map.of("expectedVersion",1,"cutoffTs",t+1,"jobId",job)));
        var row=features.findAll().get(0);
        assertEquals(2,row.getVersion());
        assertEquals(attempts.get(0).status()==200?t:t+1,row.getCutoffTs());
        assertEquals(2,ok(get(KB+"/"+row.getFeatureCode()),null).path("featureVersion").asInt());
    }

    @Test
    void editVersusConfirmHasOnlyOneConsistentOutcome() throws Exception {
        var race=together(() -> call(put(path),Map.of("expectedRevision",1,"editedGroovyScript",
                        first.path("groovyScript").asText()+"\n// newer")),
                () -> call(post(path+"/confirm"),approval(false)));
        boolean published = race.get(1).status()==200;
        assertEquals(published?1:0,features.count());
        assertEquals(features.count(),knowledge.count());
        assertEquals(published?1:2,ok(get(path),null).path("revision").asInt());
        if(published) assertEquals(first.path("groovyScript").asText(),features.findAll().get(0).getGroovyScript());
    }
}
