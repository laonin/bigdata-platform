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
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(properties={"bdp.ai.provider=mock-llm","bdp.knowledge.sync-on-startup=false",
        "spring.datasource.url=jdbc:h2:mem:qa143_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "bdp.scheduler.enabled=false","bdp.ops.background-probe.enabled=false","bdp.seed.components.enabled=false"})
@Import(AiFeatureDialogueTest.MockProviderConfig.class)
@AutoConfigureMockMvc
@ActiveProfiles("h2")
class AiCandidateR143IT extends FeatureTestAssets {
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
        jdbc.update("INSERT INTO bdp_compute_job(environment_id,job_code,job_name,datasource_ids_json) VALUES(1,'qa143','QA 143','[]')");
        job = jdbc.queryForObject("SELECT id FROM bdp_compute_job WHERE job_code='qa143'",Long.class);

        var kafka = asset("kafka_fin_ledger_rt", DatasourceType.KAFKA);
        kafka.setEventFormat("flat-json");
        kafka.setDiscriminatorField("table_name");
        kafka.setConnectionConfig(Map.of("topic","qa143"));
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
    // Carry the revision seen at review time, never re-read it when submitting.
    private int revision(JsonNode d) {
        assertTrue(d.path("revision").isIntegralNumber());
        return d.get("revision").intValue();
    }
    private Map<String,Object> approval(JsonNode d, boolean preview) {
        return Map.of("confirmedBy","qa143","jobId",job,"dryRunBackfill",preview,"expectedRevision",revision(d));
    }
    private Map<String,Object> edit(JsonNode d, String script) {
        return Map.of("expectedRevision",revision(d),"editedGroovyScript",script);
    }
    private Map<String,Object> rebuild(JsonNode f,long t) {
        assertTrue(f.path("version").isIntegralNumber());
        return Map.of("expectedVersion",f.get("version").intValue(),"jobId",job,"cutoffTs",t);
    }
    private String url(JsonNode feature) {
        assertTrue(feature.path("id").asLong()>0);
        return "/api/v1/features/"+feature.get("id").asLong();
    }
    private void reject(Reply r,int status,String code) {
        assertEquals(status,r.status(),r.body().path("code").asText());
        assertEquals(code,r.body().path("code").asText());
    }
    private void noPublish(JsonNode expected) throws Exception {
        assertEquals(0,features.count());
        assertEquals(0,knowledge.count());
        var actual=ok(get(path),null);
        for (String key : List.of("revision","draftId","stage","coreLogicSummary","groovyScript","pythonScript")) {
            assertTrue(expected.hasNonNull(key),key);
            assertEquals(expected.get(key),actual.get(key),key);
        }
    }
    private JsonNode registered(JsonNode response, int version) throws Exception {
        assertEquals(1,features.count());
        assertEquals(1,knowledge.count());
        var row=features.findAll().get(0);
        JsonNode read=ok(get(url(response)),null);
        assertEquals(row.getId().longValue(),read.path("id").asLong());
        assertEquals(version,row.getVersion());
        assertEquals(version,read.path("version").asInt());
        var kb=ok(get(KB+"/"+row.getFeatureCode()),null);
        assertEquals(version,kb.path("featureVersion").asInt());
        assertEquals(row.getCutoffTs().longValue(),read.path("cutoffTs").asLong());
        return read;
    }
    private JsonNode publish(JsonNode d) throws Exception {
        var sent=ok(post(path+"/confirm"),approval(d,false));
        var read=registered(sent,1);
        var row=features.findAll().get(0);
        assertEquals(window(d),row.getWindowSizeSeconds());
        assertEquals(d.path("coreLogicSummary").path("featureCode").asText(),row.getFeatureCode());
        assertEquals(d.path("groovyScript").asText(),row.getGroovyScript());
        assertEquals(d.path("pythonScript").asText(),row.getPythonScript());
        return read;
    }
    @Test
    void r132OldApprovalAndPreviewFailThenExplicitReviewSucceeds() throws Exception {
        var held=approval(first,false);
        var preview=ok(post(path+"/confirm"),approval(first,true));
        assertEquals(259200,preview.path("windowSizeSeconds").asLong());
        noPublish(first);
        var second=change();
        reject(call(post(path+"/confirm"),held),409,"DRAFT_REVISION_CONFLICT");
        reject(call(post(path+"/confirm"),approval(first,true)),409,"DRAFT_REVISION_CONFLICT");
        noPublish(second);
        var fresh=ok(get(path),null);
        assertEquals(604800,ok(post(path+"/confirm"),approval(fresh,true)).path("windowSizeSeconds").asLong());
        noPublish(fresh);
        var saved=publish(fresh);
        reject(call(post(path+"/confirm"),approval(fresh,false)),409,"DRAFT_ALREADY_CONFIRMED");
        registered(saved,1);
        System.out.println("QA143 stale-confirm=409 old-preview=409 reapproved=604800 meta=1 kb=1 duplicate=409");
    }
    @Test
    void r132ExactOldGroovyCannotMixWithNewPython() throws Exception {
        var held=edit(first,first.get("groovyScript").asText());
        var second=change();
        for (String key : List.of("groovyScript","pythonScript")) assertNotEquals(first.get(key),second.get(key));
        reject(call(put(path),held),409,"DRAFT_REVISION_CONFLICT");
        noPublish(second);
        publish(ok(get(path),null));
        System.out.println("QA143 stale-edit=409 r2 unchanged; approved r2 both scripts + code + window matched");
    }
    @Test
    void r132OlderRebuildBlockedThenDeliberateEarlierCutoffAllowed() throws Exception {
        var one=publish(first);
        long t=System.currentTimeMillis()-5000;
        var held=rebuild(one,t);
        String endpoint=url(one)+"/rebackfill";
        ok(post(endpoint),rebuild(one,t+1));
        var two=registered(one,2);
        reject(call(post(endpoint),held),409,"FEATURE_VERSION_CONFLICT");
        assertEquals(t+1,registered(one,2).get("cutoffTs").asLong());
        ok(post(endpoint),rebuild(two,t));
        assertEquals(t,registered(one,3).get("cutoffTs").asLong());
        System.out.println("QA143 v1 replay=409 v2=T+1 kb=2; newly approved v2->v3=T kb=3");
    }
    @Test
    void legacyRequestsAreNotEvidenceOfStaleVersionProtection() throws Exception {
        var second=change();
        reject(call(put(path),Map.of("editedGroovyScript",first.get("groovyScript").asText())),400,"DRAFT_REVISION_REQUIRED");
        for(boolean dry:List.of(true,false)) {
            reject(call(post(path+"/confirm"),Map.of("jobId",job,"confirmedBy","qa143","dryRunBackfill",dry)),
                    400,"DRAFT_REVISION_REQUIRED");
        }
        noPublish(second);
        var saved=publish(second);
        reject(call(post(url(saved)+"/rebackfill"),Map.of("jobId",job,"cutoffTs",123L)),400,"FEATURE_VERSION_REQUIRED");
        assertEquals(saved.get("cutoffTs"),registered(saved,1).get("cutoffTs"));
        System.out.println("QA143 no-version PUT/preview/confirm/rebuild=400/400/400/400; accepted v1 intact");
    }
    @Test
    void cleanEditRequiresItsOwnReview() throws Exception {
        var script=first.get("groovyScript").asText()+"\n// local-143";
        var saved=ok(put(path),edit(first,script));
        assertEquals(2,revision(saved));
        assertEquals(script,saved.get("groovyScript").asText());
        reject(call(post(path+"/confirm"),approval(first,false)),409,"DRAFT_REVISION_CONFLICT");
        noPublish(saved);
        publish(saved);
    }

    private int race(String label, Callable<Reply> left, Callable<Reply> right,String error) throws Exception {
        var pool=Executors.newFixedThreadPool(2);
        var start=new CyclicBarrier(2);
        try {
            var a=pool.submit(()->{start.await(15,TimeUnit.SECONDS);return left.call();});
            var b=pool.submit(()->{start.await(15,TimeUnit.SECONDS);return right.call();});
            var pair=List.of(a.get(60,TimeUnit.SECONDS),b.get(60,TimeUnit.SECONDS));
            System.out.printf("QA143 %s A=%d B=%d%n",label,pair.get(0).status(),pair.get(1).status());
            int winner=pair.get(0).status()==200?0:1;
            assertEquals(200,pair.get(winner).status());
            reject(pair.get(1-winner),409,error);
            return winner;
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(15,TimeUnit.SECONDS));
        }
    }
    @Test
    void simultaneousEditsPublishOnlyWinningPair() throws Exception {
        var changed=change();
        String base=changed.get("groovyScript").asText();
        var scripts=List.of(base+"\n// alpha",base+"\n// beta");
        int win=race("r2 edits",()->call(put(path),edit(changed,scripts.get(0))),
                ()->call(put(path),edit(changed,scripts.get(1))),"DRAFT_REVISION_CONFLICT");
        var live=ok(get(path),null);
        assertEquals(3,revision(live));
        assertEquals(scripts.get(win),live.get("groovyScript").asText());
        assertEquals(changed.get("pythonScript"),live.get("pythonScript"));
        assertEquals(604800,window(live));
        noPublish(live);
        publish(live);
    }
    @Test
    void concurrentApprovalsAndRebuildsAgreeWithStoredWinner() throws Exception {
        var second=change();
        var a=new java.util.HashMap<>(approval(second,false));
        var b=new java.util.HashMap<>(approval(second,false));
        long t=System.currentTimeMillis()-30000;
        a.put("cutoffTs",t);
        b.put("cutoffTs",t+1);
        int winner=race("r2 confirmations",()->call(post(path+"/confirm"),a),
                ()->call(post(path+"/confirm"),b),"DRAFT_ALREADY_CONFIRMED");
        var row=features.findAll().get(0);
        assertEquals(t+winner,row.getCutoffTs());
        assertEquals(second.get("groovyScript").asText(),row.getGroovyScript());
        assertEquals(second.get("pythonScript").asText(),row.getPythonScript());
        var v1=registered(json.createObjectNode().put("id",row.getId().longValue()),1);
        var endpoint=url(v1)+"/rebackfill";
        int win=race("v1 rebuilds",()->call(post(endpoint),rebuild(v1,t+100)),
                ()->call(post(endpoint),rebuild(v1,t+101)),"FEATURE_VERSION_CONFLICT");
        assertEquals(t+100+win,registered(v1,2).get("cutoffTs").asLong());
        reject(call(post(endpoint),rebuild(v1,t+200)),409,"FEATURE_VERSION_CONFLICT");
        assertEquals(t+100+win,registered(v1,2).get("cutoffTs").asLong());
    }
}
