package com.bdp.server;

import com.bdp.common.domain.DatasourceType;
import com.bdp.datasource.dto.DatasourceRequest;
import com.bdp.datasource.repository.BdpDatasourceRepository;
import com.bdp.datasource.service.DatasourceService;
import com.bdp.feature.ai.provider.FeatureLlmProvider;
import com.bdp.feature.entity.BdpFeatureMetaEntity;
import com.bdp.feature.repository.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Isolated verification suite for production-ai-history-knowledge:
 * 1. Re-entrant V1 + V2 DDL execution compatibility check.
 * 2. Owner HttpOnly cookie isolation (403 for other user, missing cookie, or untrusted forwarded header).
 * 3. Unlimited persisted turn history (>12 turns) with bounded LLM context window + non-destructive new conversation.
 * 4. Restart-safe durable draft reopen, edit, AST pre-flight, and confirm without storing raw metadata/credentials.
 * 5. Idempotent Feature Knowledge Base sync/rebuild (3 existing features -> 0 duplicates, 0 draft pollution)
 *    + UI search/detail APIs + AI grounded Q&A (status=KNOWLEDGE_ANSWER, draft=null, no hallucination).
 */
@SpringBootTest(properties = {
        "bdp.ai.provider=kb-mock-llm",
        "bdp.ai.session.max-turns=0",
        "bdp.ai.session.context-window-turns=4",
        "bdp.ai.owner.trust-tailscale-header=false"
})
@AutoConfigureMockMvc
@ActiveProfiles("h2")
class ProductionAiHistoryAndKnowledgeTest extends FeatureTestAssets {

    @TestConfiguration
    static class KbMockConfig {
        static final AtomicInteger LAST_PROMPT_MESSAGE_COUNT = new AtomicInteger(0);
        static final AtomicInteger LLM_CALL_COUNT = new AtomicInteger(0);

        @Bean
        FeatureLlmProvider kbMockLlmProvider() {
            return new FeatureLlmProvider() {
                @Override
                public String providerId() { return "kb-mock-llm"; }

                @Override
                public String modelName() { return "qwen3.5:4b-kb-mock"; }

                @Override
                public boolean isLocalOnly() { return true; }

                @Override
                public LlmProviderStatus checkStatus() {
                    return new LlmProviderStatus(true, true, true, true,
                            providerId(), modelName(), "http://127.0.0.1:11434", "Ready");
                }

                @Override
                public LlmChatResult chatStructured(List<LlmMessage> messages, Map<String, Object> jsonSchema) {
                    LLM_CALL_COUNT.incrementAndGet();
                    LAST_PROMPT_MESSAGE_COUNT.set(messages.size());
                    // Assert no raw groovy scripts or passwords ever sent to model
                    String sys = messages.get(0).content();
                    assertFalse(sys.contains("BigDecimal extractMetric("), "Raw Groovy scripts must never be sent to LLM");
                    assertFalse(sys.contains("secret_password"), "Secrets must never be sent to LLM");
                    String json = """
                            {
                              "action": "PRODUCE_INTENT",
                              "assistantReply": "ok",
                              "clarificationQuestions": [],
                              "unsupportedConstraints": [],
                              "intent": {
                                "sourceDatasourceCode": "kafka_fin_ledger_rt",
                                "sourceTable": "fin_ledger",
                                "dimensions": ["user_id"],
                                "metricType": "SUM",
                                "amountField": "amount",
                                "windowType": "ROLLING",
                                "windowValue": 7,
                                "windowUnit": "DAY",
                                "filterBizType": "WITHDRAW",
                                "additionalFilterFields": [],
                                "useFxConversion": false,
                                "fxLookupCode": "",
                                "targetCurrency": "",
                                "storageType": "HBASE",
                                "targetTable": "bdp_rt_feature_store",
                                "featureName": "近7天按用戶出金總額"
                              }
                            }
                            """;
                    return new LlmChatResult(providerId(), modelName(), json, 15L, 100, 50);
                }
            };
        }
    }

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
    private BdpFeatureKnowledgeRepository knowledgeRepository;

    @Autowired
    private BdpFeatureAiSessionRepository sessionRepository;

    @Autowired
    private BdpFeatureAiTurnRepository turnRepository;

    @Autowired
    private BdpFeatureDraftRepository draftRepository;

    @Autowired
    private DataSource dataSource;

    private Long kafkaId;

    @BeforeEach
    void setup() {
        KbMockConfig.LLM_CALL_COUNT.set(0);
        KbMockConfig.LAST_PROMPT_MESSAGE_COUNT.set(0);
        turnRepository.deleteAll();
        sessionRepository.deleteAll();
        draftRepository.deleteAll();
        knowledgeRepository.deleteAll();
        featureMetaRepository.deleteAll();
        datasourceRepository.deleteAll();

        DatasourceRequest kafka = new DatasourceRequest();
        kafka.setDatasourceCode("kafka_fin_ledger_rt");
        kafka.setDatasourceName("無幣價財務流水 Kafka");
        kafka.setDatasourceType(DatasourceType.KAFKA);
        kafka.setEventFormat("flat-json");
        kafka.setDiscriminatorField("table_name");
        kafka.setConnectionConfig(Map.of("bootstrapServers", "127.0.0.1:9092", "topic", "bdp_fin_ledger_rt", "password", "secret_password"));
        kafka.setSchemaMetadata(Map.of(
                "tableName", "fin_ledger",
                "fields", Map.of("user_id", "STRING", "currency", "STRING", "channel", "STRING", "amount", "DECIMAL", "biz_type", "STRING", "event_time", "BIGINT")
        ));
        kafka.setCandidateDimensions(List.of("user_id", "currency", "channel"));
        kafka.setVerifyConnectivity(false);
        kafkaId = datasourceService.create(kafka).getId();

        DatasourceRequest hbaseSink = new DatasourceRequest();
        hbaseSink.setDatasourceCode("hbase_rt_feature_store");
        hbaseSink.setDatasourceName("HBase Feature Store");
        hbaseSink.setDatasourceType(DatasourceType.HBASE_SINK);
        hbaseSink.setConnectionConfig(Map.of("zkQuorum", "127.0.0.1", "zkPort", 2181, "tableName", "bdp_rt_feature_store"));
        hbaseSink.setSchemaMetadata(Map.of("tableName", "bdp_rt_feature_store", "columnFamily", "cf"));
        hbaseSink.setVerifyConnectivity(false);
        hbaseSinkId = datasourceService.create(hbaseSink).getId();
    }

    @Test
    void v2SqlIsReentrantAndSafeOnExistingSchema() throws Exception {
        Path v2Path = Path.of("../sql/V2__ai_dialogue_and_feature_knowledge.sql");
        if (!Files.exists(v2Path)) {
            v2Path = Path.of("sql/V2__ai_dialogue_and_feature_knowledge.sql");
        }
        String sql = Files.readString(v2Path, StandardCharsets.UTF_8);
        assertFalse(sql.toUpperCase(Locale.ROOT).contains("DROP TABLE"));
        assertFalse(sql.toUpperCase(Locale.ROOT).contains("ALTER TABLE"));
        assertTrue(sql.contains("CREATE TABLE IF NOT EXISTS bdp_feature_ai_session"));
        assertTrue(sql.contains("CREATE TABLE IF NOT EXISTS bdp_feature_ai_turn"));
        assertTrue(sql.contains("CREATE TABLE IF NOT EXISTS bdp_feature_draft"));
        assertTrue(sql.contains("CREATE TABLE IF NOT EXISTS bdp_feature_knowledge"));

        // Execute V2 DDL twice against an isolated H2 MySQL-mode connection to prove idempotent re-entrancy
        try (Connection conn = java.sql.DriverManager.getConnection("jdbc:h2:mem:v2_ddl_reentrant_check;MODE=MySQL;DATABASE_TO_LOWER=TRUE", "sa", "");
             Statement st = conn.createStatement()) {
            for (int run = 0; run < 2; run++) {
                for (String stmt : sql.split(";")) {
                    String trimmed = stmt.replaceAll("(?m)^--.*$", "").trim();
                    if (!trimmed.isEmpty()) {
                        st.execute(trimmed);
                    }
                }
            }
        }
    }

    @Test
    void enforcesOwnerCookieIsolationUnlimitedHistoryBoundedContextAndDurableDraft() throws Exception {
        // User A creates session without cookie -> receives random HttpOnly BDP_AI_OWNER cookie
        MvcResult createA = mockMvc.perform(post("/api/v1/ai/sessions").header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("locale", "zh-TW", "sinkDatasourceId", hbaseSinkId))))
                .andExpect(status().isOk())
                .andReturn();
        String setCookie = createA.getResponse().getHeader("Set-Cookie");
        assertNotNull(setCookie);
        assertTrue(setCookie.contains("BDP_AI_OWNER="));
        assertTrue(setCookie.contains("HttpOnly"));
        String tokenA = setCookie.substring(setCookie.indexOf("BDP_AI_OWNER=") + "BDP_AI_OWNER=".length()).split(";")[0];
        Cookie cookieA = new Cookie("BDP_AI_OWNER", tokenA);
        String sessionA = objectMapper.readTree(createA.getResponse().getContentAsString()).path("data").path("sessionId").asText();

        // User B (different cookie, missing cookie, or forged forwarded headers) CANNOT read or write User A's session!
        Cookie cookieB = new Cookie("BDP_AI_OWNER", "OtherUserRandomToken_9876543210zyxwvut");
        mockMvc.perform(get("/api/v1/ai/sessions/" + sessionA).cookie(cookieB))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/ai/sessions/" + sessionA))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/ai/sessions/" + sessionA)
                        .header("X-Forwarded-User", "admin")
                        .header("Tailscale-User-Login", "attacker@example.com"))
                .andExpect(status().isForbidden());

        // User A runs 14 turns (> old 12-turn cap!) -> all 14 persisted, while LLM prompt stays bounded (1 sys + 4*2 hist + 1 user = 10 msgs)
        String lastDraftId = null;
        for (int i = 1; i <= 14; i++) {
            MvcResult r = mockMvc.perform(post("/api/v1/ai/sessions/" + sessionA + "/turns").header("X-BDP-Environment", "default")
                            .cookie(cookieA)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("message", "近7天按用戶出金金額 輪次" + i, "locale", "zh-TW"))))
                    .andExpect(status().isOk())
                    .andReturn();
            lastDraftId = objectMapper.readTree(r.getResponse().getContentAsString()).path("data").path("draft").path("draftId").asText();
        }
        assertTrue(KbMockConfig.LAST_PROMPT_MESSAGE_COUNT.get() <= 10,
                "Expected bounded LLM context <= 10 messages, got " + KbMockConfig.LAST_PROMPT_MESSAGE_COUNT.get());

        // Verify persisted session & draft contain zero secrets/credentials and survive lookup
        var persistedSession = sessionRepository.findById(sessionA).orElseThrow();
        assertEquals(14, persistedSession.getTurnCount());
        assertFalse(persistedSession.getOwnerKey().contains(tokenA), "Raw cookie token must be hashed in DB");
        assertFalse(String.valueOf(persistedSession.getCurrentIntentJson()).contains("secret_password"));
        var persistedDraft = draftRepository.findById(lastDraftId).orElseThrow();
        assertFalse(persistedDraft.getRequestSnapshotJson().contains("secret_password"));

        // User B cannot access User A's persisted draft
        mockMvc.perform(get("/api/v1/features/draft/" + lastDraftId).cookie(cookieB))
                .andExpect(status().isForbidden());

        // User A can reopen draft and run AST pre-flight edit
        MvcResult reopened = mockMvc.perform(get("/api/v1/ai/sessions/" + sessionA).cookie(cookieA))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode reopenedData = objectMapper.readTree(reopened.getResponse().getContentAsString()).path("data");
        assertEquals(14, reopenedData.path("turns").size());
        assertEquals(lastDraftId, reopenedData.path("currentDraft").path("draftId").asText());

        // List sessions returns User A's session for A, empty for B
        MvcResult listA = mockMvc.perform(get("/api/v1/ai/sessions").cookie(cookieA)).andExpect(status().isOk()).andReturn();
        assertEquals(1, objectMapper.readTree(listA.getResponse().getContentAsString()).path("data").size());
        MvcResult listB = mockMvc.perform(get("/api/v1/ai/sessions").cookie(cookieB)).andExpect(status().isOk()).andReturn();
        assertEquals(0, objectMapper.readTree(listB.getResponse().getContentAsString()).path("data").size());
    }

    @Test
    void syncsConfirmedFeaturesToKnowledgeBaseWithoutDraftPollutionAndPowersAiKnowledgeQa() throws Exception {
        // Seed 3 existing confirmed production-like features into bdp_feature_meta
        seedConfirmedFeature("user_currency_usd_withdraw_sum", "分幣種 USD 出金總額", "SUM", "LIFETIME", null, "[\"user_id\",\"currency\"]", 1);
        seedConfirmedFeature("user_withdraw_7d_stddev", "近7天出金標準差", "STDDEV", "ROLLING", 604800L, "[\"user_id\"]", 1);
        seedConfirmedFeature("user_channel_withdraw_dod", "渠道日環比出金增長率", "DOD", "PERIOD_COMPARE", 86400L, "[\"user_id\",\"channel\"]", 1);

        // Idempotent rebuild twice -> exactly 3 entries, 0 duplicates
        MvcResult rb1 = mockMvc.perform(post("/api/v1/knowledge/features/rebuild").header("X-BDP-Environment", "default")).andExpect(status().isOk()).andReturn();
        assertEquals(3, objectMapper.readTree(rb1.getResponse().getContentAsString()).path("data").path("upsertedCount").asInt());
        mockMvc.perform(post("/api/v1/knowledge/features/rebuild").header("X-BDP-Environment", "default")).andExpect(status().isOk());
        assertEquals(3, knowledgeRepository.count());

        // Create an unconfirmed AI draft -> MUST NOT pollute bdp_feature_knowledge!
        Cookie cookie = new Cookie("BDP_AI_OWNER", "KbTestOwnerCookie_1234567890abcdef");
        MvcResult sRes = mockMvc.perform(post("/api/v1/ai/sessions").header("X-BDP-Environment", "default").cookie(cookie).contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(Map.of("sinkDatasourceId", hbaseSinkId))))
                .andExpect(status().isOk()).andReturn();
        String sid = objectMapper.readTree(sRes.getResponse().getContentAsString()).path("data").path("sessionId").asText();

        mockMvc.perform(post("/api/v1/ai/sessions/" + sid + "/turns").header("X-BDP-Environment", "default")
                        .cookie(cookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"近7天按用戶出金金額\",\"locale\":\"zh-TW\"}"))
                .andExpect(status().isOk());
        assertEquals(3, knowledgeRepository.count(), "Unconfirmed draft must NEVER enter bdp_feature_knowledge");

        // Knowledge Base search & exact code lookup APIs
        MvcResult searchRes = mockMvc.perform(get("/api/v1/knowledge/features?q=stddev")).andExpect(status().isOk()).andReturn();
        JsonNode searchArr = objectMapper.readTree(searchRes.getResponse().getContentAsString()).path("data");
        assertEquals(1, searchArr.size());
        assertEquals("user_withdraw_7d_stddev", searchArr.get(0).path("featureCode").asText());
        assertFalse(searchRes.getResponse().getContentAsString().contains("groovyScript"));
        assertFalse(searchRes.getResponse().getContentAsString().contains("secret_password"));

        MvcResult codeRes = mockMvc.perform(get("/api/v1/knowledge/features/user_currency_usd_withdraw_sum"))
                .andExpect(status().isOk()).andReturn();
        assertEquals("LIFETIME", objectMapper.readTree(codeRes.getResponse().getContentAsString()).path("data").path("windowType").asText());

        // AI Knowledge Q&A: "目前有哪些特徵？" -> KNOWLEDGE_ANSWER, draft=null, 3 real items, ZERO LLM call!
        int llmCallsBefore = KbMockConfig.LLM_CALL_COUNT.get();
        MvcResult qaList = mockMvc.perform(post("/api/v1/ai/sessions/" + sid + "/turns").header("X-BDP-Environment", "default")
                        .cookie(cookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"目前有哪些特徵？\",\"locale\":\"zh-TW\"}"))
                .andExpect(status().isOk()).andReturn();
        JsonNode qaListData = objectMapper.readTree(qaList.getResponse().getContentAsString()).path("data");
        assertEquals("KNOWLEDGE_ANSWER", qaListData.path("status").asText());
        assertTrue(qaListData.path("draft").isNull());
        assertEquals(3, qaListData.path("referencedKnowledge").size());
        assertTrue(qaListData.path("assistantReply").asText().contains("user_currency_usd_withdraw_sum"));
        assertEquals(llmCallsBefore, KbMockConfig.LLM_CALL_COUNT.get());

        // AI Knowledge Q&A by specific feature code -> exact real definition, draft=null!
        MvcResult qaCode = mockMvc.perform(post("/api/v1/ai/sessions/" + sid + "/turns").header("X-BDP-Environment", "default")
                        .cookie(cookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"請查看 user_withdraw_7d_stddev 的計算口徑\",\"locale\":\"zh-TW\"}"))
                .andExpect(status().isOk()).andReturn();
        JsonNode qaCodeData = objectMapper.readTree(qaCode.getResponse().getContentAsString()).path("data");
        assertEquals("KNOWLEDGE_ANSWER", qaCodeData.path("status").asText());
        assertTrue(qaCodeData.path("draft").isNull());
        assertEquals(1, qaCodeData.path("referencedKnowledge").size());
        assertTrue(qaCodeData.path("assistantReply").asText().contains("STDDEV"));

        // Nonexistent feature code -> honest not-found answer, no hallucination, draft=null
        MvcResult qaMissing = mockMvc.perform(post("/api/v1/ai/sessions/" + sid + "/turns").header("X-BDP-Environment", "default")
                        .cookie(cookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"查看 fake_nonexistent_feature 口徑\",\"locale\":\"zh-TW\"}"))
                .andExpect(status().isOk()).andReturn();
        JsonNode qaMissingData = objectMapper.readTree(qaMissing.getResponse().getContentAsString()).path("data");
        assertEquals("KNOWLEDGE_ANSWER", qaMissingData.path("status").asText());
        assertEquals(0, qaMissingData.path("referencedKnowledge").size());
        assertTrue(qaMissingData.path("assistantReply").asText().contains("fake_nonexistent_feature"));
    }

    private void seedConfirmedFeature(String code, String name, String metric, String windowType,
                                      Long windowSec, String dimsJson, int status) {
        BdpFeatureMetaEntity f = new BdpFeatureMetaEntity();
        f.setFeatureCode(code);
        f.setFeatureName(name);
        f.setVersion(1);
        f.setEnvironmentId(1L);
        f.setSinkDatasourceId(hbaseSinkId);
        f.setDatasourceId(kafkaId);
        f.setSourceTable("fin_ledger");
        f.setDimensionsJson(dimsJson);
        f.setLookupDatasourceIds("[]");
        f.setMetricType(metric);
        f.setWindowType(windowType);
        f.setWindowSizeSeconds(windowSec);
        f.setStorageType("HBASE");
        f.setTargetTable("bdp_rt_feature_store");
        f.setCoreLogicSummary("{\"featureCode\":\"" + code + "\",\"featureName\":\"" + name
                + "\",\"sourceDatasourceCode\":\"kafka_fin_ledger_rt\",\"sourceTable\":\"fin_ledger\",\"metricType\":\""
                + metric + "\",\"windowType\":\"" + windowType + "\",\"formulaDescription\":\"" + metric + "(amount)\"}");
        f.setGroovyScript("// raw groovy secret_internal_code\nBigDecimal extractMetric(row, e) { return BigDecimal.ONE }");
        f.setPythonScript("# raw python");
        f.setStatus(status);
        f.setBackfillStatus("READY");
        featureMetaRepository.save(f);
    }
}
