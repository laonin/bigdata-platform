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
import java.util.concurrent.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.Map;
import java.util.UUID;
import com.bdp.feature.ai.service.AiFeatureDialogueService;
import com.bdp.feature.service.FeatureStorageAccessor;
import org.springframework.boot.test.mock.mockito.MockBean;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(properties={"bdp.ai.provider=mock-llm","bdp.knowledge.sync-on-startup=false",
        "spring.datasource.url=jdbc:h2:mem:qa79b_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "bdp.scheduler.enabled=false","bdp.ops.background-probe.enabled=false","bdp.seed.components.enabled=false"})
@Import(AiFeatureDialogueTest.MockProviderConfig.class)
@AutoConfigureMockMvc
@ActiveProfiles("h2")
class FeatureHistory157Test extends FeatureTestAssets {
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
        jdbc.update("INSERT INTO bdp_compute_job(environment_id,job_code,job_name,datasource_ids_json) VALUES(1,'qa79b','QA 143','[]')");
        job = jdbc.queryForObject("SELECT id FROM bdp_compute_job WHERE job_code='qa79b'",Long.class);

        var kafka = asset("kafka_fin_ledger_rt", DatasourceType.KAFKA);
        kafka.setEventFormat("flat-json");
        kafka.setDiscriminatorField("table_name");
        kafka.setConnectionConfig(Map.of("topic","qa79b"));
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
    // Carry the revision seen at review time, never re-read it when submitting.
    private int revision(JsonNode d) {
        assertTrue(d.path("revision").isIntegralNumber());
        return d.get("revision").intValue();
    }
    private Map<String,Object> approval(JsonNode d, boolean preview) {
        return Map.of("confirmedBy","qa79b","jobId",job,"dryRunBackfill",preview,"expectedRevision",revision(d));
    }
    @Autowired AiFeatureDialogueService dialogue;
    @Autowired PlatformTransactionManager transactions;
    @MockBean FeatureStorageAccessor storage;

    @Test void archivedConversationDoesNotPublishPendingDraft() throws Exception {
        var pending=approval(first,false);
        assertEquals(1,dialogue.archiveUnclaimedLegacySessions(1L));
        assertEquals(0,dialogue.archiveUnclaimedLegacySessions(1L));
        assertEquals("ARCHIVED",sessions.findById(session).orElseThrow().getStatus());
        var edit=call(post("/api/v1/ai/sessions/"+session+"/turns"),Map.of("message","改成7天","sinkDatasourceId",hbaseSinkId));
        var sign=call(post(path+"/confirm"),pending);
        System.out.printf("QA79B #17 ARCHIVED turns=%d sign=%d meta=%d kb=%d%n",edit.status(),sign.status(),features.count(),knowledge.count());
        assertEquals(409,edit.status());
        assertEquals(409,sign.status());
        assertEquals("AI_SESSION_ARCHIVED",sign.body().path("code").asText());
        assertEquals(0,features.count());
        assertEquals(0,knowledge.count());
    }

    @Test void archiveWinsWhileApprovalIsWaitingOnTheSameRow() throws Exception {
        var pool=Executors.newSingleThreadExecutor();
        try {
            var result=new TransactionTemplate(transactions).execute(tx->{
                assertEquals(1,dialogue.archiveUnclaimedLegacySessions(1L));
                sessions.flush();
                var pending=pool.submit(()->call(post(path+"/confirm"),approval(first,false)));
                // H2-only barrier. Release the archive transaction only once
                // the other connection really is blocked on the session row.
                long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);
                while (System.nanoTime()<end && !pending.isDone()) {
                    if (jdbc.queryForObject("""
                            select count(*) from information_schema.sessions
                             where blocker_id=session_id() and lower(executing_statement) like '%bdp_feature_ai_session%'
                            """,Integer.class)>0) return pending;
                    java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
                }
                throw new AssertionError("Approval did not wait on the archive transaction");
            });
            var sign=result.get(10,TimeUnit.SECONDS);
            assertEquals(409,sign.status());
            assertEquals("AI_SESSION_ARCHIVED",sign.body().path("code").asText());
            assertEquals(0,features.count());
            assertEquals(0,knowledge.count());
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10,TimeUnit.SECONDS));
        }
    }

    @Test void archivedAiHistoryStaysReadableButCannotBeRevised() throws Exception {
        assertEquals(1,dialogue.archiveUnclaimedLegacySessions(1L));
        assertEquals(200,call(get(path),null).status());
        var edit=call(put(path),Map.of("expectedRevision",1,"editedGroovyScript",first.path("groovyScript").asText()));
        assertEquals(409,edit.status());
        assertEquals("AI_SESSION_ARCHIVED",edit.body().path("code").asText());
        assertEquals(1,drafts.findAll().get(0).getRevision());
    }

    @Test void orphanAndVersionLagDoNotLookCurrent() throws Exception {
        ok(post(path+"/confirm"),approval(first,false));
        var f=features.findAll().get(0);
        String q="請查看 "+f.getFeatureCode()+" 的計算口徑";
        assertEquals(1,turn(q).path("referencedKnowledge").size());
        assertEquals(1,ok(get(KB),null).size());
        f.setVersion(2);f.setFeatureName("changed B");
        features.saveAndFlush(f);
        var old=turn(q);
        assertEquals("KNOWLEDGE_ANSWER",old.path("status").asText());
        assertEquals(404,call(get(KB+"/"+f.getFeatureCode()),null).status());
        assertEquals(0,ok(get(KB),null).size());
        assertEquals(1,knowledge.count()); // reads must not repair or erase drift
        ok(post(KB+"/rebuild"),null);
        assertEquals(2,ok(get(KB+"/"+f.getFeatureCode()),null).get("featureVersion").asInt());
        assertEquals(2,turn(q).at("/referencedKnowledge/0/featureVersion").asInt());
        features.deleteAll();features.flush();
        var orphan=turn(q);
        assertEquals("KNOWLEDGE_ANSWER",orphan.path("status").asText());
        assertEquals(404,call(get(KB+"/"+f.getFeatureCode()),null).status());
        assertEquals(0,ok(get(KB),null).size());
        int count=ok(post(KB+"/rebuild"),null).get("removedOrphanCount").asInt();
        assertEquals(1,count);
        assertEquals(0,turn(q).path("referencedKnowledge").size());
        for(var answer: List.of(old,orphan)){
            String reply=answer.path("assistantReply").asText();
            assertTrue(reply.contains("核实") && reply.contains("特征列表"),
                    "Unknown feature must point the user back to the authoritative list");
            System.out.printf("QA79B #20 references=%d guidance=check-current-features%n",
                    answer.path("referencedKnowledge").size());
        }
        System.out.println("QA79B #20 rebuild converged v2; orphan removed=1 afterRefs=0");
        assertTrue(old.path("referencedKnowledge").isEmpty(),"Old version cited after catalog drift");
        assertTrue(orphan.path("referencedKnowledge").isEmpty(),"Deleted feature cited after catalog drift");
    }

}