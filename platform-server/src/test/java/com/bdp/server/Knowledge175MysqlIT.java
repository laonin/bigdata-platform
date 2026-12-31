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
import java.nio.file.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import java.util.Map;
import java.util.UUID;
import com.bdp.feature.service.FeatureStorageAccessor;
import org.springframework.boot.test.mock.mockito.MockBean;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(properties={"bdp.ai.provider=mock-llm","bdp.knowledge.sync-on-startup=false",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.MySQLDialect",
        "bdp.scheduler.enabled=false","bdp.ops.background-probe.enabled=false","bdp.seed.components.enabled=false"})
@Import(AiFeatureDialogueTest.MockProviderConfig.class)
@AutoConfigureMockMvc
@ActiveProfiles("h2")
@EnabledIfEnvironmentVariable(named="R175_DIR",matches=".+")
class Knowledge175MysqlIT extends FeatureTestAssets {
    @DynamicPropertySource
    static void isolated(DynamicPropertyRegistry r) throws Exception {
        Path root = Path.of("..","target").toRealPath();
        Path dir = Path.of(System.getenv("R175_DIR")).toRealPath();
        assertEquals(root,dir.getParent());
        assertTrue(dir.getFileName().toString().startsWith("qa175-"));
        long pid = Long.parseLong(System.getenv("R175_PID"));
        assertEquals(pid,Long.parseLong(Files.readString(dir.resolve("db.pid")).trim()));
        assertTrue(ProcessHandle.of(pid).orElseThrow().isAlive());
        int port = Integer.parseInt(System.getenv("R175_PORT"));
        assertTrue(port>=20000 && port<=65535);
        String schema="qa175x0";
        var source = new DriverManagerDataSource("jdbc:mysql://127.0.0.1:"+port+"/"+schema+
                "?sslMode=VERIFY_CA&trustCertificateKeyStoreType=PKCS12&fallbackToSystemTrustStore=false"+
                "&trustCertificateKeyStoreUrl="+dir.resolve("trust.p12").toUri()+
                "&trustCertificateKeyStorePassword=publicca&connectTimeout=3000&socketTimeout=15000",
                "qa175",System.getenv("R175_PASSWORD"));
        var identity=new JdbcTemplate(source).queryForMap(
                "select @@port p,@@datadir d,database() db,current_user() u,version() v");
        assertEquals(port,((Number)identity.get("p")).intValue());
        assertEquals(dir.resolve("data").toRealPath(),Path.of((String)identity.get("d")).toRealPath());
        assertEquals(schema,identity.get("db"));
        assertEquals("qa175@127.0.0.1",identity.get("u"));
        assertTrue(identity.get("v").toString().startsWith("9.7.1"));
        r.add("spring.datasource.url",source::getUrl);
        r.add("spring.datasource.driver-class-name",()->"com.mysql.cj.jdbc.Driver");
        r.add("spring.datasource.username",source::getUsername);
        r.add("spring.datasource.password",source::getPassword);
    }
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
        var cols = jdbc.queryForList("""
                SELECT table_name, column_name, collation_name FROM information_schema.columns
                 WHERE table_schema=database() AND table_name IN ('bdp_feature_meta','bdp_feature_knowledge')
                   AND column_name IN ('feature_code','backfill_status') ORDER BY table_name,column_name
                """);
        assertEquals(4,cols.size());
        System.out.println("R175 Flyway columns "+cols);
        assertEquals(2,jdbc.queryForObject("""
                SELECT COUNT(DISTINCT collation_name) FROM information_schema.columns
                WHERE table_schema=database() AND table_name IN ('bdp_feature_meta','bdp_feature_knowledge')
                  AND column_name='feature_code'
                """,Integer.class));
        AiFeatureDialogueTest.MockProviderConfig.HANDLER.set(messages -> {throw new AssertionError("Unexpected model");});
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
    @MockBean FeatureStorageAccessor storage;

    @Test void turnAndCurrentKnowledgeSurviveMixedCollations() throws Exception {
        assertEquals(1, turns.count());
        assertEquals(1, drafts.count());
        ok(post(path+"/confirm"),approval(first,false));
        var f=features.findAll().get(0);
        String code=f.getFeatureCode(), q="請查看 "+code+" 的計算口徑";
        assertEquals(1,turn(q).path("referencedKnowledge").size());
        assertEquals(1,ok(get(KB),null).size());
        assertEquals(code,ok(get(KB+"/"+code.toUpperCase(java.util.Locale.ROOT)),null).get("featureCode").asText());
        assertTrue(knowledge.currentEntries(2L).isEmpty());
        assertTrue(knowledge.currentEntry(2L,code).isEmpty());
        var entry=knowledge.findAll().get(0);
        for (Runnable drift: List.<Runnable>of(
                ()->entry.setFeatureCode("X"+code.substring(1)),
                ()->entry.setBackfillStatus("STALE"),
                ()->entry.setFeatureVersion(f.getVersion()+1),
                ()->entry.setFeatureStatus(f.getStatus()+1),
                ()->entry.setEnvironmentId(2L))) {
            drift.run();
            knowledge.saveAndFlush(entry);
            assertTrue(knowledge.currentEntries(1L).isEmpty());
            assertTrue(knowledge.currentEntry(1L,code).isEmpty());
            assertTrue(knowledge.currentEntries(2L).isEmpty());
            entry.setFeatureCode(code);
            entry.setBackfillStatus(f.getBackfillStatus());
            entry.setFeatureVersion(f.getVersion());
            entry.setFeatureStatus(f.getStatus());
            entry.setEnvironmentId(1L);
        }
        knowledge.saveAndFlush(entry);
        assertEquals(1,ok(get(KB),null).size());
        features.deleteAll();
        assertTrue(turn(q).path("referencedKnowledge").isEmpty());
        assertEquals(404,call(get(KB+"/"+code),null).status());
        assertEquals(1,knowledge.count());
    }
}
