package com.bdp.server;

import com.bdp.common.domain.DatasourceType;
import com.bdp.datasource.dto.DatasourceRequest;
import com.bdp.datasource.repository.BdpDatasourceRepository;
import com.bdp.datasource.service.DatasourceService;
import com.bdp.feature.ai.config.AiProperties;
import com.bdp.feature.ai.provider.FeatureLlmProvider;
import com.bdp.feature.ai.provider.LlmInvocationException;
import com.bdp.feature.ai.provider.OllamaFeatureLlmProvider;
import com.bdp.feature.repository.BdpFeatureAiSessionRepository;
import com.bdp.feature.repository.BdpFeatureAiTurnRepository;
import com.bdp.feature.repository.BdpFeatureDraftRepository;
import com.bdp.feature.repository.BdpFeatureKnowledgeRepository;
import com.bdp.feature.repository.BdpFeatureMetaRepository;
import com.bdp.feature.service.FeatureOnboardingService;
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

import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Isolated H2 + Mock LLM verification suite for ai-feature-dialogue (Skill v1.1.0):
 * - Multi-turn revision preserving context (7d user withdraw -> USD FX + channel -> 30d keep dims)
 * - Universal multi-language guardrails: channel filter, EUR/JPY non-USD FX, "成功的出金总笔数",
 *   amount > 5000 threshold, BTC-only filter, COUNT+FX, non-numeric field, targetTable whitelist, PERIOD_COMPARE
 * - Plain-text multilingual summaries (no Markdown asterisks) across zh-TW/zh-CN/ja/en
 * - Exact Flink TimeBucketWindowView rolling bucket parity, unified FX (USD/USDT=1, missing=0), null-dim exclusion
 * - Stale draft invalidation on CLARIFY/REJECT and unconfirmed draft cleanup on session reset & capacity eviction
 */
@SpringBootTest(properties = {
        "bdp.ai.provider=mock-llm",
        "bdp.ai.session.max-turns=6",
        "bdp.ai.session.max-sessions=3"
})
@AutoConfigureMockMvc
@ActiveProfiles("h2")
class AiFeatureDialogueTest extends FeatureTestAssets {

    @TestConfiguration
    static class MockProviderConfig {
        static final AtomicReference<java.util.function.Function<List<FeatureLlmProvider.LlmMessage>, FeatureLlmProvider.LlmChatResult>> HANDLER =
                new AtomicReference<>();

        static boolean local = true;
        @Bean
        FeatureLlmProvider mockLlmProvider() {
            return new FeatureLlmProvider() {
                @Override
                public String providerId() { return "mock-llm"; }

                @Override
                public String modelName() { return "qwen3.5:4b-mock"; }

                @Override
                public boolean isLocalOnly() { return local; }

                @Override
                public LlmProviderStatus checkStatus() {
                    return new LlmProviderStatus(true, true, true, true,
                            providerId(), modelName(), "http://127.0.0.1:11434", "Mock local LLM ready");
                }

                @Override
                public LlmChatResult chatStructured(List<LlmMessage> messages, Map<String, Object> jsonSchema) {
                    var fn = HANDLER.get();
                    if (fn == null) {
                        throw new LlmInvocationException("LLM_UNREACHABLE", "Mock LLM offline", 503);
                    }
                    return fn.apply(messages);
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
    private BdpFeatureAiSessionRepository aiSessionRepository;

    @Autowired
    private BdpFeatureAiTurnRepository aiTurnRepository;

    @Autowired
    private BdpFeatureDraftRepository draftRepository;

    @Autowired
    private BdpFeatureKnowledgeRepository knowledgeRepository;

    @Autowired
    private FeatureOnboardingService onboardingService;

    @Autowired
    private AiProperties aiProperties;

    private Cookie ownerCookie;

    @BeforeEach
    void setupFixtures() {
        aiProperties.setProvider("mock-llm");
        ownerCookie = new Cookie("BDP_AI_OWNER", "TestOwnerCookieToken_1234567890abcdef");
        aiTurnRepository.deleteAll();
        aiSessionRepository.deleteAll();
        draftRepository.deleteAll();
        knowledgeRepository.deleteAll();
        featureMetaRepository.deleteAll();
        datasourceRepository.deleteAll();

        DatasourceRequest kafka = new DatasourceRequest();
        kafka.setDatasourceCode("kafka_fin_ledger_rt");
        kafka.setDatasourceName("無幣價財務流水 Kafka 實時源");
        kafka.setDatasourceType(DatasourceType.KAFKA);
        kafka.setEventFormat("flat-json");
        kafka.setDiscriminatorField("table_name");
        kafka.setConnectionConfig(Map.of("bootstrapServers", "127.0.0.1:9092", "topic", "bdp_fin_ledger_rt"));
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("user_id", "STRING");
        fields.put("currency", "STRING");
        fields.put("channel", "STRING");
        fields.put("amount", "DECIMAL");
        fields.put("biz_type", "STRING");
        fields.put("event_time", "BIGINT");
        kafka.setSchemaMetadata(Map.of("tableName", "fin_ledger", "fields", fields));
        kafka.setCandidateDimensions(List.of("user_id", "currency", "channel"));
        kafka.setVerifyConnectivity(false);
        kafkaId = datasourceService.create(kafka).getId();

        DatasourceRequest doris = new DatasourceRequest();
        doris.setDatasourceCode("doris_demo_fin_ledger");
        doris.setDatasourceName("Doris 離線財務流水倉");
        doris.setDatasourceType(DatasourceType.DORIS);
        doris.setConnectionConfig(Map.of("host", "127.0.0.1", "queryPort", 9030, "database", "bdp_demo", "table", "fin_ledger"));
        doris.setSchemaMetadata(Map.of("tableName", "fin_ledger"));
        doris.setVerifyConnectivity(true);
        offlineId = datasourceService.create(doris).getId();

        DatasourceRequest hbaseSink = new DatasourceRequest();
        hbaseSink.setDatasourceCode("hbase_rt_feature_store");
        hbaseSink.setDatasourceName("HBase 實時特徵存儲庫");
        hbaseSink.setDatasourceType(DatasourceType.HBASE_SINK);
        hbaseSink.setConnectionConfig(Map.of("zkQuorum", "127.0.0.1", "zkPort", 2181, "tableName", "bdp_rt_feature_store"));
        hbaseSink.setSchemaMetadata(Map.of("tableName", "bdp_rt_feature_store", "columnFamily", "cf"));
        hbaseSink.setVerifyConnectivity(false);
        hbaseSinkId = datasourceService.create(hbaseSink).getId();

        DatasourceRequest fx = new DatasourceRequest();
        fx.setDatasourceCode("dim_fx_rate");
        fx.setDatasourceName("HBase 實時幣種匯率維表");
        fx.setDatasourceType(DatasourceType.HBASE_LOOKUP);
        fx.setConnectionConfig(Map.of("zkQuorum", "127.0.0.1", "zkPort", 2181, "tableName", "dim_fx_rate", "cacheTtlSeconds", 60));
        fx.setSchemaMetadata(Map.of("tableName", "dim_fx_rate", "rowKeyRule", "${currency}", "columnFamily", "cf", "qualifiers", List.of("usd_rate")));
        fx.setVerifyConnectivity(false);
        datasourceService.create(fx);
    }

    @Test
    void dailyRulesOnlyDoesNotCallProviderOrLoseDepositGrouping() throws Exception {
        var session = createSession("zh-TW");
        MockProviderConfig.HANDLER.set(messages -> { throw new AssertionError("Unexpected model invocation"); });
        var response = mockMvc.perform(post("/api/v1/ai/sessions/" + session + "/turns")
                        .header("X-BDP-Environment","default").cookie(ownerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("rulesOnly",true,
                                "message","近5天按用戶與渠道統計入金筆數","locale","zh-TW"))))
                .andExpect(status().isOk()).andReturn();
        var turn = objectMapper.readTree(response.getResponse().getContentAsByteArray()).path("data");
        assertEquals("READY_FOR_DRAFT",turn.path("status").asText());
        assertEquals("platform-rule",turn.path("providerId").asText());
        assertFalse(turn.path("assistantReply").asText().contains("出金"));
        var compiled = turn.path("compiledDraftRequest");
        assertEquals("COUNT",compiled.path("metricType").asText());
        assertEquals("DEPOSIT",compiled.path("filterTypeValue").asText());
        assertEquals(List.of("user_id","channel"),objectMapper.convertValue(compiled.path("dimensions"),List.class));
        assertEquals(432000,compiled.path("windowSizeSeconds").asInt());
        assertEquals(86400000,turn.at("/draft/reviewedUtcBucketMs").asLong());
    }

    @Test
    void nativeDepositsRequireCurrencyInChannelMinimum() throws Exception {
        String session = createSession("zh-TW");
        for (var dims : List.of(List.of("channel"), List.of("channel", "currency"))) {
            MockProviderConfig.HANDLER.set(msgs -> okResult(intentJson("PRODUCE_INTENT", "draft",
                    dims, "MIN", "amount", "ROLLING", 30, "DAY", "DEPOSIT",
                    false, "", "", "HBASE", "bdp_rt_feature_store", "Synthetic deposit")));
            var turn = sendTurn(session, "入金、原幣分組不換匯、粒度渠道、30天最小金額", "zh-TW");
            if (!dims.contains("currency")) {
                assertEquals("NEEDS_CLARIFICATION", turn.path("status").asText());
                assertTrue(turn.path("assistantReply").asText().contains("currency"));
                assertFalse(turn.path("assistantReply").asText().contains("是否要按"));
                assertFalse(turn.hasNonNull("draft"));
                assertFalse(turn.hasNonNull("compiledDraftRequest"));
            } else {
                assertEquals("READY_FOR_DRAFT", turn.path("status").asText());
                for (String key : List.of("structuredIntent", "compiledDraftRequest")) {
                    var scope = turn.path(key);
                    assertEquals(2592000L, scope.path("windowSizeSeconds").asLong());
                    assertEquals("MIN", scope.path("metricType").asText());
                    assertEquals(dims, objectMapper.convertValue(scope.path("dimensions"),List.class));
                }
                assertFalse(turn.at("/structuredIntent/useFxConversion").asBoolean(true));
                assertEquals("DEPOSIT", turn.at("/compiledDraftRequest/filterTypeValue").asText());
                assertTrue(turn.at("/compiledDraftRequest/lookupDatasourceIds").isEmpty());
            }
        }
    }

    @Test
    void elapsedTimeDoesNotReplaceApprovedDayDraftWithWrongBuckets() throws Exception {
        String session=createSession("zh-TW");
        MockProviderConfig.HANDLER.set(msgs->{throw new AssertionError("No model needed");});
        var ready=selectedTurn(session,"最近3天用戶出金的最大折U金額");
        assertEquals("READY_FOR_DRAFT",ready.path("status").asText());
        assertEquals(259200,ready.at("/compiledDraftRequest/windowSizeSeconds").asInt());
        for (String change:List.of("改成近48個小時","可以","其他不變","近48個小時 入金，幫我把總金額按每個人的各個渠道列出來，金額都折算成美元")) {
            var turn=selectedTurn(session,change);
            assertEquals("NEEDS_CLARIFICATION",turn.path("status").asText());
            assertTrue(turn.path("assistantReply").asText().contains("UTC"));
            for (String k:List.of("structuredIntent","compiledDraftRequest","draft"))
                assertFalse(turn.hasNonNull(k));
        }
        mockMvc.perform(get("/api/v1/features/draft/"+ready.at("/draft/draftId").asText())
                .cookie(ownerCookie)).andExpect(status().isNotFound());
    }

    @Test
    void nativeMinimumKeepsCurrencyAndNeverOffersToMerge() throws Exception {
        String request="麻煩做個特徵。我要看提幣，口徑是最小一筆金額，原幣分組，不換匯，粒度是user_id，時間取近1分鐘。";
        var session=createSession("zh-TW");
        MockProviderConfig.HANDLER.set(msgs->{throw new AssertionError("No model needed");});
        var time=sendTurn(session,request,"zh-TW");
        for(String word:List.of("WITHDRAW","MIN","currency","user_id","UTC 分鐘","不折算"))
            assertTrue(time.path("assistantReply").asText().contains(word),time.path("assistantReply").asText());
        assertFalse(time.hasNonNull("draft"));
        String confirmed=request+"，接受 UTC 分鐘分桶";
        MockProviderConfig.HANDLER.set(msgs->okResult("""
                {"action":"CLARIFY","assistantReply":"假說",
                 "unsupportedConstraints":[{"requestedConcept":"按原幣分組","missingFieldOrCapability":"無法分組",
                   "reason":"假說：未提供 currency"}],"clarificationQuestions":["請合併所有幣種？"]}
                """));
        var refusal=sendTurn(session,confirmed,"zh-TW");
        assertEquals("NEEDS_CLARIFICATION",refusal.path("status").asText());
        assertTrue(refusal.path("unsupportedConstraints").isEmpty());
        assertFalse(refusal.hasNonNull("draft"));
        assertTrue(refusal.path("assistantReply").asText().contains("來源支援"));
        assertFalse(refusal.toString().contains("假說"));
        assertFalse(refusal.toString().contains("合併所有幣種"));
        MockProviderConfig.HANDLER.set(msgs->okResult(intentJson("PRODUCE_INTENT","draft",
                List.of("user_id","currency"),"MIN","amount","ROLLING",1,"MINUTE","WITHDRAW",
                false,"","","HBASE","bdp_rt_feature_store","Synthetic")));
        var ready=sendTurn(session,confirmed,"zh-TW");
        assertEquals("READY_FOR_DRAFT",ready.path("status").asText(), ready.path("assistantReply").asText());
        var compiled=ready.path("compiledDraftRequest");
        assertEquals(List.of("user_id","currency"),objectMapper.convertValue(compiled.get("dimensions"),List.class));
        assertEquals("MIN",compiled.path("metricType").asText());
        assertEquals("WITHDRAW",compiled.path("filterTypeValue").asText());
        assertEquals(60,compiled.path("windowSizeSeconds").asInt());
        assertFalse(ready.at("/structuredIntent/useFxConversion").asBoolean(true));
        assertTrue(compiled.get("lookupDatasourceIds").isEmpty());
    }

    @Test
    void correctedWithdrawalNeedsOnlyBucketConsentAndKeepsAllKeys() throws Exception {
        var session=createSession("zh-TW");
        String full="不用统计入金。这次麻煩做个特征。我要看提現，口徑是最大一笔金额，金额都折算成美元，粒度是每个人的各个渠道，时间取过去120分鍾。";
        MockProviderConfig.HANDLER.set(msgs->{throw new AssertionError("No model needed");});
        var turn=sendTurn(session,full,"zh-TW");
        assertEquals("NEEDS_CLARIFICATION",turn.path("status").asText());
        assertFalse(turn.hasNonNull("draft"));
        for (var key:List.of("MAX","WITHDRAW","user_id","channel","USD","UTC 小時","120分鐘"))
            assertTrue(turn.path("assistantReply").asText().contains(key),turn.path("assistantReply").asText());
        MockProviderConfig.HANDLER.set(msgs->okResult(intentJson("PRODUCE_INTENT","draft",
                List.of("user_id","channel"),"MAX","amount","ROLLING",120,"MINUTE","WITHDRAW",
                true,"dim_fx_rate","USD","HBASE","bdp_rt_feature_store","Synthetic")));
        var ready=sendTurn(session,full+"，接受 UTC 小時分桶","zh-TW");
        assertEquals("READY_FOR_DRAFT",ready.path("status").asText(),ready.path("assistantReply").asText());
        var compiled=ready.path("compiledDraftRequest");
        assertEquals(7200,compiled.path("windowSizeSeconds").asInt());
        assertEquals("WITHDRAW",compiled.path("filterTypeValue").asText());
        assertEquals("MAX",compiled.path("metricType").asText());
        assertEquals(List.of("user_id","channel"),objectMapper.convertValue(compiled.get("dimensions"),List.class));
        assertEquals("usd_rate",compiled.path("fxQualifier").asText());
        assertTrue(ready.at("/draft/pythonScript").asText().contains("MAX(CASE WHEN UPPER(t.currency)"));
    }

    @Test
    void acknowledgedBucketsMatchCompiledPythonAcrossUtcBoundary() throws Exception {
        long midnight=java.time.Instant.parse("2026-12-31T00:00:00Z").toEpochMilli();
        for (int minutes:List.of(60,120,1440)) {
            var session=createSession("zh-TW");
            MockProviderConfig.HANDLER.set(msgs->okResult(intentJson("PRODUCE_INTENT","draft",
                    List.of("user_id"),"COUNT","amount","ROLLING",minutes,"MINUTE","DEPOSIT",
                    false,"","","HBASE","bdp_rt_feature_store","Synthetic")));
            long size=minutes==60 ? 60000 : 3600000;
            String unit=minutes==60 ? "分鐘":"小時";
            var turn=sendTurn(session,"近"+minutes+"分鐘按用戶統計入金筆數，接受 UTC "+unit+"分桶","zh-TW");
            assertEquals("READY_FOR_DRAFT",turn.path("status").asText(),turn.path("assistantReply").asText());
            assertTrue(turn.path("assistantReply").asText().contains("UTC "+unit));
            assertEquals(minutes*60,turn.at("/compiledDraftRequest/windowSizeSeconds").asInt());
            String py=turn.at("/draft/pythonScript").asText();
            assertTrue(py.contains("\"bucket_duration_ms\": "+size));
            for (long end:List.of(midnight-1, midnight, midnight+12345678)) {
                long lower=Math.floorDiv(end,size)*size-(minutes*60000L-size);
                String sql=evaluatePythonBaselineSql(py,end);
                assertTrue(sql.contains("t.event_time >= "+lower));
                assertTrue(sql.contains("t.event_time <= "+end));
            }
        }
    }

    @Test
    void nativeCurrencyCannotDisappearBetweenRequestIntentAndCompiledDraft() throws Exception {
        String text = "我要看提現，口徑是金額最大值，原幣分組，不換匯，粒度是每個人的各個渠道，時間取近3小時。";
        String session = createSession("zh-TW");
        for (var dims : List.of(List.of("user_id", "channel"), List.of("user_id", "channel", "currency"))) {
            MockProviderConfig.HANDLER.set(msgs -> okResult(intentJson("PRODUCE_INTENT", "draft",
                    dims, "MAX", "amount", "ROLLING", 3, "HOUR", "WITHDRAW",
                    false, "", "", "HBASE", "bdp_rt_feature_store", "Synthetic withdrawal")));
            var turn = sendTurn(session, text+"，接受 UTC 小時分桶", "zh-TW");
            if (!dims.contains("currency")) {
                assertEquals("NEEDS_CLARIFICATION", turn.path("status").asText());
                assertTrue(turn.path("assistantReply").asText().contains("currency"));
                assertFalse(turn.path("assistantReply").asText().contains("是否要按"));
                for (String key : List.of("draft", "structuredIntent", "compiledDraftRequest"))
                    assertFalse(turn.hasNonNull(key));
            } else {
                assertEquals("READY_FOR_DRAFT", turn.path("status").asText());
                for (String key : List.of("structuredIntent", "compiledDraftRequest")) {
                    var scope = turn.path(key);
                    assertEquals(10800, scope.path("windowSizeSeconds").asLong());
                    assertEquals("MAX", scope.path("metricType").asText());
                    assertEquals(dims, objectMapper.convertValue(scope.path("dimensions"),List.class));
                }
                assertFalse(turn.at("/structuredIntent/useFxConversion").asBoolean(true));
                assertEquals("WITHDRAW",turn.at("/compiledDraftRequest/filterTypeValue").asText());
                assertTrue(turn.at("/compiledDraftRequest/lookupDatasourceIds").isArray());
                assertTrue(turn.at("/compiledDraftRequest/lookupDatasourceIds").isEmpty());
            }
        }
    }

    @Test
    void multiTurnRevisionCompilesAlignedBucketAndFxSemanticsAndInvalidatesStaleDraftOnClarify() throws Exception {
        String sessionId = createSession("zh-TW");

        // Turn 1: 近7天按用戶出金金額 (even if model outputs markdown asterisks, backend emits clean plain text!)
        MockProviderConfig.HANDLER.set(msgs -> okResult(intentJson("PRODUCE_INTENT", "**已解析**",
                List.of("user_id"), "SUM", "amount", "ROLLING", 7, "DAY", "WITHDRAW",
                false, "", "", "HBASE", "bdp_rt_feature_store", "近7天按用戶出金金額")));

        JsonNode t1 = sendTurn(sessionId, "近7天按用戶出金金額", "zh-TW");
        assertEquals("READY_FOR_DRAFT", t1.path("status").asText());
        assertFalse(t1.path("assistantReply").asText().contains("**"));
        assertEquals("bdp-feature-dev@1.2.0", t1.path("draft").path("coreLogicSummary").path("skillVersion").asText());
        assertEquals(604800L, t1.path("draft").path("coreLogicSummary").path("windowSizeSeconds").asLong());
        String py1 = t1.path("draft").path("pythonScript").asText();
        assertTrue(py1.contains("\"bucket_duration_ms\": 86400000"));
        assertTrue(py1.contains("event_time >= {min_bucket}"));
        assertTrue(py1.contains("IS NOT NULL AND CAST(t.{d} AS STRING) <> ''"));

        // Verify exact Python rolling bucket lower bound matches Flink TimeBucketWindowView.build:
        // cutoff_ts = 1766500000000 (mid-day) -> floorDiv(cutoff_ts, 86400000)*86400000 - 6*86400000
        long cutoffTs = 1766500000000L;
        long expectedMinBucket7d = Math.floorDiv(cutoffTs, 86_400_000L) * 86_400_000L - 6L * 86_400_000L;
        String generatedSql = evaluatePythonBaselineSql(py1, cutoffTs);
        assertTrue(generatedSql.contains("t.event_time >= " + expectedMinBucket7d),
                "Expected exact Flink bucket lower bound " + expectedMinBucket7d + " in SQL:\n" + generatedSql);
        assertTrue(generatedSql.contains("t.event_time <= " + cutoffTs));
        assertTrue(generatedSql.contains("t.user_id IS NOT NULL"));

        // Turn 2: 換算USD關聯既有匯率表、增加渠道分組
        MockProviderConfig.HANDLER.set(msgs -> okResult(intentJson("PRODUCE_INTENT", "ok",
                List.of("user_id", "channel"), "SUM", "amount", "ROLLING", 7, "DAY", "WITHDRAW",
                true, "dim_fx_rate", "USD", "HBASE", "bdp_rt_feature_store", "近7天按用戶與渠道USD出金總額")));

        JsonNode t2 = sendTurn(sessionId, "換算USD關聯既有匯率表、增加渠道分組", "zh-TW");
        assertEquals("READY_FOR_DRAFT", t2.path("status").asText());
        String py2 = t2.path("draft").path("pythonScript").asText();
        // Unified FX rule: USD/USDT = 1.0, non-USD missing FX rate = 0.0 (never 1.0!)
        assertTrue(py2.contains("UPPER(t.currency) IN ('USD', 'USDT') THEN CAST(t.amount AS DECIMAL(38, 8))"));
        assertTrue(py2.contains("WHEN fx.rate_usd IS NULL THEN CAST(0 AS DECIMAL(38, 8))"));
        assertTrue(py2.contains("ELSE CAST(t.amount * fx.rate_usd AS DECIMAL(38, 8)) END"));
        assertFalse(py2.contains("CAST(fx.usd_rate AS DECIMAL(38, 8))"));
        assertTrue(t2.path("draft").path("coreLogicSummary").path("formulaDescription").asText().contains("missing non-USD FX rate=0"));

        // Turn 3: 改30天保留維度
        MockProviderConfig.HANDLER.set(msgs -> okResult(intentJson("PRODUCE_INTENT", "ok",
                List.of("user_id", "channel"), "SUM", "amount", "ROLLING", 30, "DAY", "WITHDRAW",
                true, "dim_fx_rate", "USD", "HBASE", "bdp_rt_feature_store", "近30天按用戶與渠道USD出金總額")));

        JsonNode t3 = sendTurn(sessionId, "改30天保留維度", "zh-TW");
        assertEquals("READY_FOR_DRAFT", t3.path("status").asText());
        assertEquals(2592000L, t3.path("draft").path("coreLogicSummary").path("windowSizeSeconds").asLong());
        String draftId3 = t3.path("draft").path("draftId").asText();

        // Turn 4: Missing status column -> MUST invalidate & discard stale draftId3 so it cannot be mistakenly confirmed!
        MockProviderConfig.HANDLER.set(msgs -> okResult(intentJson("PRODUCE_INTENT", "ignored",
                List.of("user_id", "channel"), "SUM", "amount", "ROLLING", 30, "DAY", "WITHDRAW",
                true, "dim_fx_rate", "USD", "HBASE", "bdp_rt_feature_store", "bad")));
        JsonNode t4 = sendTurn(sessionId, "去掉所有失敗訂單，只要成功的出金", "zh-TW");
        assertEquals("NEEDS_CLARIFICATION", t4.path("status").asText());
        assertTrue(t4.path("draft").isNull());
        // Verify stale draft was discarded from bdp_feature_draft!
        mockMvc.perform(get("/api/v1/features/draft/" + draftId3).cookie(ownerCookie))
                .andExpect(status().isNotFound());
        MvcResult sessState = mockMvc.perform(get("/api/v1/ai/sessions/" + sessionId).cookie(ownerCookie))
                .andExpect(status().isOk())
                .andReturn();
        assertTrue(objectMapper.readTree(sessState.getResponse().getContentAsString()).path("data").path("currentDraft").isNull());

        // Turn 5: Confirm fresh draft works and persists windowSizeSeconds = 2592000
        MockProviderConfig.HANDLER.set(msgs -> okResult(intentJson("PRODUCE_INTENT", "ok",
                List.of("user_id", "channel"), "SUM", "amount", "ROLLING", 30, "DAY", "WITHDRAW",
                true, "dim_fx_rate", "USD", "HBASE", "bdp_rt_feature_store", "近30天按用戶與渠道USD出金總額")));
        JsonNode t5 = sendTurn(sessionId, "那先不區分狀態，維持剛才30天按用戶和渠道USD出金", "zh-TW");
        String freshDraftId = t5.path("draft").path("draftId").asText();
        jdbc.update("INSERT INTO bdp_compute_job(environment_id,job_code,job_name,datasource_ids_json) VALUES(1,'ai-window','AI window','[]')");
        long jobId = jdbc.queryForObject("SELECT id FROM bdp_compute_job WHERE job_code='ai-window'", Long.class);
        MvcResult confirmRes = mockMvc.perform(post("/api/v1/features/draft/" + freshDraftId + "/confirm").header("X-BDP-Environment", "default")
                        .cookie(ownerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("expectedRevision",t5.path("draft").path("revision").asInt(),"confirmedBy","qa-reviewer","dryRunBackfill",false,"jobId",jobId))))
                .andExpect(status().isOk())
                .andReturn();
        assertEquals(2592000L, objectMapper.readTree(confirmRes.getResponse().getContentAsString()).path("data").path("windowSizeSeconds").asLong());
    }

    @Test
    void blocksAllCodexReviewEdgeCasesAcrossLanguages() throws Exception {
        // Every mock below deliberately returns PRODUCE_INTENT to prove server-side universal guardrails block them!
        MockProviderConfig.HANDLER.set(msgs -> okResult(intentJson("PRODUCE_INTENT", "ok",
                List.of("user_id", "channel"), "SUM", "amount", "ROLLING", 7, "DAY", "WITHDRAW",
                false, "", "", "HBASE", "bdp_rt_feature_store", "test")));

        // 1. Channel value filter ("只算 APP 渠道") must NOT turn into channel grouping!
        String s1 = createSession("zh-TW");
        JsonNode rChan = sendTurn(s1, "最近7天每個用戶的出金總額，只算 APP 渠道", "zh-TW");
        assertEquals("NEEDS_CLARIFICATION", rChan.path("status").asText());
        assertTrue(rChan.path("draft").isNull());
        assertTrue(rChan.path("unsupportedConstraints").get(0).path("missingFieldOrCapability").asText().contains("channel"));

        // 2. Non-USD currency ("換成歐元 EUR") must NOT compile as USD!
        MockProviderConfig.HANDLER.set(msgs -> okResult(intentJson("PRODUCE_INTENT", "ok",
                List.of("user_id"), "SUM", "amount", "ROLLING", 7, "DAY", "WITHDRAW",
                true, "dim_fx_rate", "EUR", "HBASE", "bdp_rt_feature_store", "EUR出金")));
        JsonNode rEur = sendTurn(s1, "過去一週按用戶加總出金金額，換成歐元 EUR", "zh-TW");
        assertEquals("NEEDS_CLARIFICATION", rEur.path("status").asText());
        assertTrue(rEur.path("draft").isNull());
        assertTrue(rEur.path("unsupportedConstraints").toString().contains("USD"));

        // 3. Simplified Chinese "近一周按用户统计成功的出金总笔数" without status column must NOT compile COUNT!
        MockProviderConfig.HANDLER.set(msgs -> okResult(intentJson("PRODUCE_INTENT", "ok",
                List.of("user_id"), "COUNT", "amount", "ROLLING", 7, "DAY", "WITHDRAW",
                false, "", "", "HBASE", "bdp_rt_feature_store", "成功出金笔数")));
        JsonNode rSuccessCount = sendTurn(s1, "近一周按用户统计成功的出金总笔数", "zh-CN");
        assertEquals("NEEDS_CLARIFICATION", rSuccessCount.path("status").asText());
        assertTrue(rSuccessCount.path("draft").isNull());
        assertTrue(rSuccessCount.path("unsupportedConstraints").toString().contains("status"));

        // 4. Numeric threshold "近三天只算單筆金額大於5000的出金，按用戶加總" -> Chinese clarification
        MockProviderConfig.HANDLER.set(msgs -> okResult(intentJson("PRODUCE_INTENT", "ok",
                List.of("user_id"), "SUM", "amount", "ROLLING", 3, "DAY", "WITHDRAW",
                false, "", "", "HBASE", "bdp_rt_feature_store", "大額出金")));
        JsonNode rThresh = sendTurn(s1, "近三天只算單筆金額大於5000的出金，按用戶加總", "zh-TW");
        assertEquals("NEEDS_CLARIFICATION", rThresh.path("status").asText());
        assertTrue(rThresh.path("draft").isNull());
        assertTrue(rThresh.path("assistantReply").asText().contains("5000"));
        assertFalse(rThresh.path("assistantReply").asText().contains("**"));

        // 5. Single-coin filter ("只算 BTC")
        JsonNode rBtc = sendTurn(s1, "近7天按用戶統計只算 BTC 的出金總額", "zh-TW");
        assertEquals("NEEDS_CLARIFICATION", rBtc.path("status").asText());
        assertTrue(rBtc.path("draft").isNull());

        // 6. COUNT + FX conversion -> blocked
        String s2 = createSession("en");
        MockProviderConfig.HANDLER.set(msgs -> okResult(intentJson("PRODUCE_INTENT", "ok",
                List.of("user_id"), "COUNT", "amount", "ROLLING", 7, "DAY", "WITHDRAW",
                true, "dim_fx_rate", "USD", "HBASE", "bdp_rt_feature_store", "count fx")));
        JsonNode rCountFx = sendTurn(s2, "7 day withdrawal count by user in USD", "en");
        assertEquals("NEEDS_CLARIFICATION", rCountFx.path("status").asText());
        assertTrue(rCountFx.path("assistantReply").asText().contains("COUNT"));

        // 7. Non-numeric metric field ("user_id" is STRING) -> blocked
        MockProviderConfig.HANDLER.set(msgs -> okResult(intentJson("PRODUCE_INTENT", "ok",
                List.of("user_id"), "SUM", "user_id", "ROLLING", 7, "DAY", "WITHDRAW",
                false, "", "", "HBASE", "bdp_rt_feature_store", "bad field")));
        JsonNode rNonNum = sendTurn(s2, "7 day sum of user_id by user", "en");
        assertEquals("NEEDS_CLARIFICATION", rNonNum.path("status").asText());
        assertTrue(rNonNum.path("validationIssues").toString().contains("non-numeric"));

        // 8. Unapproved targetTable -> blocked
        MockProviderConfig.HANDLER.set(msgs -> okResult(intentJson("PRODUCE_INTENT", "ok",
                List.of("user_id"), "SUM", "amount", "ROLLING", 7, "DAY", "WITHDRAW",
                false, "", "", "HBASE", "unauthorized_table", "bad table")));
        JsonNode rBadTable = sendTurn(s2, "7 day withdrawal sum by user", "en");
        assertEquals("NEEDS_CLARIFICATION", rBadTable.path("status").asText());
        assertTrue(rBadTable.path("validationIssues").toString().contains("targetTable"));

        // 9. PERIOD_COMPARE (DoD) blocked in AI compiler until offline parity exists
        MockProviderConfig.HANDLER.set(msgs -> okResult(intentJson("PRODUCE_INTENT", "ok",
                List.of("user_id"), "DOD", "amount", "PERIOD_COMPARE", 1, "DAY", "WITHDRAW",
                false, "", "", "HBASE", "bdp_rt_feature_store", "dod")));
        JsonNode rDod = sendTurn(s2, "day over day withdrawal growth by user", "en");
        assertEquals("NEEDS_CLARIFICATION", rDod.path("status").asText());

        // 10. Clean English prompt returns concise plain English (no Chinese fallback, no Markdown!)
        MockProviderConfig.HANDLER.set(msgs -> okResult(intentJson("PRODUCE_INTENT", "**中文廢話**",
                List.of("user_id"), "SUM", "amount", "ROLLING", 7, "DAY", "WITHDRAW",
                false, "", "", "HBASE", "bdp_rt_feature_store", "7d user withdrawal")));
        JsonNode rEn = sendTurn(s2, "7 day withdrawal sum by user", "en");
        assertEquals("READY_FOR_DRAFT", rEn.path("status").asText());
        assertTrue(rEn.path("assistantReply").asText().startsWith("Draft compiled"));
        assertFalse(rEn.path("assistantReply").asText().contains("**"));
    }

    @Test
    void cleansUpUnconfirmedDraftsOnNonDestructiveResetAndHandlesProviderErrors() throws Exception {
        MockProviderConfig.HANDLER.set(msgs -> okResult(intentJson("PRODUCE_INTENT", "ok",
                List.of("user_id"), "SUM", "amount", "ROLLING", 7, "DAY", "WITHDRAW",
                false, "", "", "HBASE", "bdp_rt_feature_store", "7d withdraw")));

        // Reset archives old session (preserving turns in DB), discards unconfirmed draft, returns fresh session
        String sA = createSession("zh-TW");
        JsonNode turnA = sendTurn(sA, "近7天按用戶出金金額", "zh-TW");
        String draftA = turnA.path("draft").path("draftId").asText();
        mockMvc.perform(get("/api/v1/features/draft/" + draftA).cookie(ownerCookie)).andExpect(status().isOk());

        MvcResult resetRes = mockMvc.perform(post("/api/v1/ai/sessions/" + sA + "/reset").header("X-BDP-Environment", "default").cookie(ownerCookie))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode freshSession = objectMapper.readTree(resetRes.getResponse().getContentAsString()).path("data");
        assertEquals(0, freshSession.path("turnCount").asInt());
        assertNotEquals(sA, freshSession.path("sessionId").asText());
        mockMvc.perform(get("/api/v1/features/draft/" + draftA).cookie(ownerCookie)).andExpect(status().isNotFound());
        // Old session history MUST still exist and be readable!
        MvcResult oldHistory = mockMvc.perform(get("/api/v1/ai/sessions/" + sA).cookie(ownerCookie))
                .andExpect(status().isOk())
                .andReturn();
        assertEquals(1, objectMapper.readTree(oldHistory.getResponse().getContentAsString()).path("data").path("turns").size());

        // Provider errors: invalid JSON (502), offline (503), disabled (503), non-loopback check
        String sErr = createSession("zh-TW");
        MockProviderConfig.HANDLER.set(msgs -> okResult("not-json"));
        mockMvc.perform(post("/api/v1/ai/sessions/" + sErr + "/turns").header("X-BDP-Environment", "default")
                        .cookie(ownerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"近7天出金\"}"))
                .andExpect(status().isBadGateway());

        MockProviderConfig.HANDLER.set(null);
        mockMvc.perform(post("/api/v1/ai/sessions/" + sErr + "/turns").header("X-BDP-Environment", "default")
                        .cookie(ownerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"近7天出金\"}"))
                .andExpect(status().isServiceUnavailable());

        aiProperties.setProvider("disabled");
        mockMvc.perform(post("/api/v1/ai/sessions/" + sErr + "/turns").header("X-BDP-Environment", "default")
                        .cookie(ownerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"近7天出金\"}"))
                .andExpect(status().isServiceUnavailable());

        assertTrue(OllamaFeatureLlmProvider.isLoopbackUrl("http://127.0.0.1:11434"));
        assertFalse(OllamaFeatureLlmProvider.isLoopbackUrl("https://api.openai.com/v1"));
    }

    private String evaluatePythonBaselineSql(String pythonScript, long cutoffTs) throws Exception {
        String exe = new java.io.File("D:\\service\\python\\python-3.10.10-amd64\\python.exe").exists()
                ? "D:\\service\\python\\python-3.10.10-amd64\\python.exe" : "python";
        String runner = pythonScript + "\nprint(build_baseline_sql(" + cutoffTs + "))\n";
        Process proc = new ProcessBuilder(exe, "-").redirectErrorStream(true).start();
        try (var os = proc.getOutputStream()) {
            os.write(runner.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            os.flush();
        }
        String out = new String(proc.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(0, proc.waitFor(), "Python script execution failed: " + out);
        return out;
    }

    private Long kafkaId;

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "最近3天按用戶計算出金最大金額,true",
        "我需要统计最近3天用户出金的最大金额,true",
        "我需要統計最近3天用戶出金的最大金額,true",
        "請統計近三天每位用戶出金的最大金額,true",
        "我需要统计最近3天用户成功出金的最大金额,false",
        "我需要統計最近3天用戶出金的最大金額僅USD,false"
    })
    void legacyTableOnlyFailuresRetainTheLastUnambiguousRequest(String initial, boolean recover) throws Exception {
        var created = mockMvc.perform(post("/api/v1/ai/sessions").header("X-BDP-Environment", "default")
                .cookie(ownerCookie).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("datasourceId", kafkaId, "sinkDatasourceId", hbaseSinkId))))
                .andExpect(status().isOk()).andReturn();
        String session = objectMapper.readTree(created.getResponse().getContentAsString()).path("data").path("sessionId").asText();
        String correction = "按照现有字段，纬度为userid，求amount的最大值";
        MockProviderConfig.HANDLER.set(msgs -> okResult(intentJson("CLARIFY", "ok",
                List.of("user_id"), "MAX", "amount", "ROLLING", 1, "DAY", "",
                false, "", "", "HBASE", "wrong", "max")));
        selectedTurn(session, initial);
        selectedTurn(session, correction);
        var old = aiTurnRepository.findBySessionIdOrderByTurnIndexAsc(session);
        assertEquals(2, old.size());
        for (var turn : old) {
            assertNull(turn.getStructuredIntentJson());
            turn.setValidationIssuesJson("[\"Model targetTable does not match the selected sink\"]");
        }
        aiTurnRepository.saveAllAndFlush(old);
        MockProviderConfig.HANDLER.set(msgs -> {
            String prompt = msgs.get(0).content();
            assertEquals(recover, prompt.contains("最近3天出金最大金額 MAX(amount)"));
            assertEquals(recover, prompt.contains("\"filterBizType\":\"WITHDRAW\""));
            return okResult(intentJson("PRODUCE_INTENT", "ok",
                    List.of("userid"), "MAX", "amount", "ROLLING", 1, "DAY", "",
                    false, "", "", "HBASE", "", "max"));
        });
        var response = selectedTurn(session, correction);
        if (!recover) {
            assertEquals("NEEDS_CLARIFICATION", response.path("status").asText());
            assertFalse(response.hasNonNull("draft"));
            return;
        }
        var recovered = response.path("compiledDraftRequest");
        assertEquals(259200, recovered.path("windowSizeSeconds").asInt());
        assertEquals("WITHDRAW", recovered.path("filterTypeValue").asText());
        assertEquals("MAX", recovered.path("metricType").asText());
    }

    private JsonNode selectedTurn(String session, String message) throws Exception {
        var response = mockMvc.perform(post("/api/v1/ai/sessions/" + session + "/turns")
                        .header("X-BDP-Environment", "default").cookie(ownerCookie).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("message", message, "locale", "zh-CN",
                                "sinkDatasourceId", hbaseSinkId, "storageType", "HBASE", "targetTable", "bdp_rt_feature_store"))))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(response.getResponse().getContentAsByteArray()).path("data");
    }

    @Test
    void explicitSinkIsAuthoritativeAcrossWithdrawalMaximumFollowUp() throws Exception {
        String session = createSession("zh-CN");
        MockProviderConfig.HANDLER.set(msgs -> okResult(intentJson("PRODUCE_INTENT", "ok",
                List.of("user_id"), "MAX", "amount", "ROLLING", 3, "DAY", "WITHDRAW",
                false, "", "", "DORIS", "model_guessed_table", "出金最大值")));
        var first = selectedTurn(session, "最近3天按用戶計算出金最大金額");
        assertEquals("READY_FOR_DRAFT", first.path("status").asText(), first.path("validationIssues").toString());
        MockProviderConfig.HANDLER.set(msgs -> okResult(intentJson("PRODUCE_INTENT", "ok",
                List.of("userid"), "MAX", "amount", "ROLLING", 1, "DAY", "",
                false, "", "", "DORIS", "another_guess", "出金最大值")));
        var next = selectedTurn(session, "按照现有字段，纬度为userid，求amount的最大值");
        for (var turn : List.of(first, next)) {
            assertEquals("READY_FOR_DRAFT", turn.path("status").asText());
            var compiled = turn.path("compiledDraftRequest");
            assertEquals(hbaseSinkId.longValue(), compiled.path("sinkDatasourceId").asLong());
            assertEquals("bdp_rt_feature_store", compiled.path("targetTable").asText());
            assertEquals("HBASE", compiled.path("storageType").asText());
            assertEquals("MAX", compiled.path("metricType").asText());
            assertEquals("WITHDRAW", compiled.path("filterTypeValue").asText());
            assertEquals(259200, compiled.path("windowSizeSeconds").asInt());
            assertEquals("user_id", compiled.path("dimensions").get(0).asText());
            var script = turn.path("draft").path("groovyScript").asText();
            assertTrue(script.contains("getCurrentMax()"));
            assertTrue(script.contains("WITHDRAW"));
            assertFalse(turn.toString().contains("model_guessed_table"));
            assertFalse(turn.toString().contains("another_guess"));
        }
    }

    @Test
    void explicitBindingDoesNotAuthorizeRawSqlOrConflictingRoutes() throws Exception {
        String session = createSession("en");
        String proposed = intentJson("PRODUCE_INTENT", "ok", List.of("user_id"), "COUNT", "amount",
                "ROLLING", 7, "DAY", "", false, "", "", "HBASE", "suggested", "Seven day count");
        MockProviderConfig.HANDLER.set(msgs -> okResult(proposed.replace("suggested", "SELECT 1 FROM ledger")));
        assertEquals("REJECTED", selectedTurn(session, "按用戶統計最近 7 天的交易次數").path("status").asText());
        var invalid = objectMapper.readTree(proposed);
        ((com.fasterxml.jackson.databind.node.ObjectNode) invalid.path("intent")).put("sinkDatasourceId", hbaseSinkId + 1);
        MockProviderConfig.HANDLER.set(msgs -> okResult(invalid.toString()));
        assertEquals("NEEDS_CLARIFICATION", selectedTurn(session, "按用戶統計最近 7 天的交易次數").path("status").asText());
        MockProviderConfig.HANDLER.set(msgs -> okResult(proposed.replace("kafka_fin_ledger_rt", "wrong_source")));
        assertEquals("NEEDS_CLARIFICATION", selectedTurn(session, "按用戶統計最近 7 天的交易次數").path("status").asText());
        MockProviderConfig.HANDLER.set(msgs -> okResult(proposed.replace("COUNT", "SUM")));
        assertEquals("NEEDS_CLARIFICATION", selectedTurn(session, "按用戶統計最近 7 天的交易次數").path("status").asText());
        MockProviderConfig.HANDLER.set(msgs -> okResult(proposed));
        var ok = selectedTurn(session, "按用戶統計最近 7 天的交易次數");
        assertEquals("READY_FOR_DRAFT", ok.path("status").asText());
        assertEquals(604800, ok.path("compiledDraftRequest").path("windowSizeSeconds").asInt());
        assertTrue(ok.path("draft").path("groovyScript").asText().contains("getCurrentCount()"));
        mockMvc.perform(post("/api/v1/ai/sessions/" + session + "/turns").header("X-BDP-Environment", "default")
                .cookie(ownerCookie).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("message","count", "sinkDatasourceId",hbaseSinkId,
                        "targetTable","suggested")))).andExpect(status().isBadRequest());
    }

    @Test
    void retryWithStalePrefixCannotAppendAnotherTurn() throws Exception {
        MockProviderConfig.HANDLER.set(messages -> { throw new AssertionError("Unexpected model call"); });
        String session = createSession("zh-TW");
        String path = "/api/v1/ai/sessions/" + session;
        String body = objectMapper.writeValueAsString(Map.of("message", "最近3天用戶出金的最大折U金額",
                "datasourceId", kafkaId, "sinkDatasourceId", hbaseSinkId, "expectedTurnCount", 0));
        for (int expected : List.of(200, 409)) {
            mockMvc.perform(post(path + "/turns").header("X-BDP-Environment", "default")
                    .cookie(ownerCookie).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().is(expected));
        }
        var response = mockMvc.perform(get(path).header("X-BDP-Environment", "default").cookie(ownerCookie))
                .andExpect(status().isOk()).andReturn().getResponse();
        assertEquals(1, objectMapper.readTree(response.getContentAsString()).path("data").path("turns").size());
    }

    @Test
    void completeUsdMaximumDoesNotAskTheModelOrInheritHistory() throws Exception {
        String session = createSession("zh-CN");
        MockProviderConfig.HANDLER.set(msgs -> okResult(intentJson("CLARIFY", "需要换汇吗？",
                List.of("wallet_address"), "SUM", "amount", "SLIDING", 24, "HOUR", "",
                false, "", "", "HBASE", "wrong", "unrelated")));
        selectedTurn(session, "DEX wallet_address 24小时");
        var response = selectedTurn(session, "我需要统计最近3天用户出金的最大折U金额");
        assertEquals("READY_FOR_DRAFT", response.path("status").asText());
        assertEquals("platform-rule", response.path("providerId").asText());
        var draft = response.path("draft");
        var summary = draft.path("coreLogicSummary");
        assertEquals("usd_rate", summary.path("fxQualifier").asText());
        assertEquals("MAX", summary.path("metricType").asText());
        assertEquals("WITHDRAW", summary.path("filterBizType").asText());
        assertEquals(259200, summary.path("windowSizeSeconds").asInt());
        assertEquals("[\"user_id\"]", summary.path("dimensions").toString());
        assertTrue(draft.path("pythonScript").asText().contains("MAX(CASE WHEN UPPER(t.currency)"));
        assertTrue(draft.path("groovyScript").asText().contains("usd_rate"));
        assertEquals("usd_rate", response.path("compiledDraftRequest").path("fxQualifier").asText());
    }

    @Test
    void oldClarificationAndVerifiedEditsPreserveCurrencyAndPeriod() throws Exception {
        String session = createSession("zh-CN");
        MockProviderConfig.HANDLER.set(msgs -> okResult(intentJson("CLARIFY", "需要换汇吗？",
                List.of("wallet_address"), "SUM", "amount", "SLIDING", 24, "HOUR", "",
                false, "", "", "HBASE", "wrong", "unrelated")));
        selectedTurn(session, "DEX wallet_address 24小时");
        selectedTurn(session, "請確認幣種");
        var old = aiTurnRepository.findBySessionIdOrderByTurnIndexAsc(session).get(1);
        old.setUserMessage("我需要统计最近3天用户出金的最大折U金额");
        assertNull(old.getStructuredIntentJson());
        aiTurnRepository.saveAndFlush(old);
        MockProviderConfig.HANDLER.set(msgs -> { throw new AssertionError("Unexpected model call"); });
        int days = 3;
        for (String text : List.of("已經明確需要折U了", "按照现有字段，纬度为userid，求amount的最大值","改成7天")) {
            var response = selectedTurn(session,text);
            if (text.contains("7")) days=7;
            assertEquals("READY_FOR_DRAFT", response.path("status").asText(),text);
            var summary = response.path("draft").path("coreLogicSummary");
            assertEquals("usd_rate", summary.path("fxQualifier").asText());
            assertEquals("MAX", summary.path("metricType").asText());
            assertEquals("WITHDRAW", summary.path("filterBizType").asText());
            assertEquals(86400*days,summary.path("windowSizeSeconds").asInt());
        }
        assertEquals("NEEDS_CLARIFICATION",selectedTurn(session,"只算成功訂單").path("status").asText());
    }

    @Test
    void unverifiedProviderNeedsExplicitConsentBoundToThisTurnAndRoute() throws Exception {
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        MockProviderConfig.HANDLER.set(messages -> {
            calls.incrementAndGet();
            assertTrue(messages.get(0).content().contains("approvedFields"));
            assertTrue(messages.get(0).content().contains("kafka_fin_ledger_rt"));
            assertTrue(messages.get(messages.size()-1).content().contains("synthetic_field"));
            return okResult("not-json");
        });
        MockProviderConfig.local = false;
        try {
            var ready = selectedTurn(createSession("zh-TW"), "我需要统计最近3天用户出金的最大折U金额");
            assertEquals("READY_FOR_DRAFT", ready.path("status").asText());
            var sid = createSession("zh-TW");
            var consent = new LinkedHashMap<String,Object>();
            consent.put("confirmed",true);
            consent.put("environmentId",ready.path("draft").path("environmentId").asLong());
            consent.put("providerId","mock-llm");
            consent.put("modelName","qwen3.5:4b-mock");
            consent.put("optVersion",0);
            consent.put("destination","UNKNOWN");
            consent.put("sessionId",sid);
            consent.put("turnCount",0);
            consent.put("datasourceId",kafkaId);
            consent.put("sinkDatasourceId",hbaseSinkId);
            var request = new LinkedHashMap<String,Object>();
            request.put("message","count events by user, SELECT synthetic_field");
            request.put("expectedTurnCount",0);
            request.put("datasourceId",kafkaId);
            request.put("sinkDatasourceId",hbaseSinkId);
            assertDispatchStatus(sid,request,412);
            for (var field : List.of("confirmed","environmentId","providerId","modelName","optVersion",
                    "destination","sessionId","turnCount","datasourceId","sinkDatasourceId")) {
                var incomplete = new LinkedHashMap<>(consent);
                incomplete.remove(field);
                request.put("modelConsent",incomplete);
                assertDispatchStatus(sid,request,412);
            }
            assertEquals(0,calls.get());
            request.put("modelConsent",consent);
            assertDispatchStatus(sid,request,502); // Malformed model response proves dispatch, no valid turn persisted.
            assertEquals(1,calls.get());
            assertEquals(1,aiTurnRepository.count()); // Only the original platform rule.
        } finally {
            MockProviderConfig.local = true;
        }
    }

    private void assertDispatchStatus(String sid, Map<String,Object> request, int statusCode) throws Exception {
        mockMvc.perform(post("/api/v1/ai/sessions/" + sid + "/turns").header("X-BDP-Environment","default")
                .cookie(ownerCookie).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(request))).andExpect(status().is(statusCode));
    }

    @Test
    void sameCodeRejectsEvenDryRunWithoutChangingTheExistingFeature() throws Exception {
        MockProviderConfig.HANDLER.set(messages -> { throw new AssertionError("Unexpected model call"); });
        var ready = selectedTurn(createSession("zh-CN"), "最近3天用户出金的最大折U金额");
        var draft = ready.path("draft");
        var existing = new com.bdp.feature.entity.BdpFeatureMetaEntity();
        existing.setEnvironmentId(draft.path("environmentId").asLong());
        existing.setFeatureCode(draft.path("coreLogicSummary").path("featureCode").asText());
        existing.setFeatureName("Earlier settlement");
        existing.setVersion(8);
        existing.setDatasourceId(kafkaId);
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
        long id = featureMetaRepository.saveAndFlush(existing).getId();
        String path = "/api/v1/features/draft/" + draft.path("draftId").asText();
        var response = mockMvc.perform(post(path + "/confirm").header("X-BDP-Environment","default")
                .cookie(ownerCookie).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("expectedRevision",draft.path("revision").asInt(),"confirmedBy","fixture","dryRunBackfill",true))))
                .andExpect(status().isConflict()).andReturn().getResponse();
            assertEquals("FEATURE_DUPLICATE_CODE",objectMapper.readTree(response.getContentAsByteArray()).path("code").asText());
        var retained = featureMetaRepository.findById(id).orElseThrow();
        assertEquals(1,featureMetaRepository.count());
        assertEquals(8,retained.getVersion());
        assertEquals("synthetic original",retained.getGroovyScript());
        mockMvc.perform(get(path).cookie(ownerCookie)).andExpect(status().isOk());
    }

    @Test
    void originalTextOfferRequiresAnAdjacentCompleteRequestAndNeverRestoresTheDraft() throws Exception {
        MockProviderConfig.HANDLER.set(messages -> { throw new AssertionError("Unexpected model call"); });
        String original = "最近3天用户出金的最大折U金额";
        String session = createSession("zh-CN");
        var first = selectedTurn(session,original);
        var blocked = selectedTurn(session,"只看成功");
        assertEquals(1,blocked.path("restorableTurnIndex").asInt());
        assertFalse(blocked.hasNonNull("draft"));
        assertFalse(blocked.hasNonNull("structuredIntent"));
        var fresh = selectedTurn(session,original);
        assertNotEquals(first.path("draft").path("draftId"),fresh.path("draft").path("draftId"));
        mockMvc.perform(get("/api/v1/features/draft/" + first.path("draft").path("draftId").asText())
                .cookie(ownerCookie)).andExpect(status().isNotFound());
        assertEquals("READY_FOR_DRAFT",selectedTurn(session,"改成7天").path("status").asText());
        var revised = selectedTurn(session,"只看成功");
        assertFalse(revised.hasNonNull("restorableTurnIndex"));
        assertTrue(revised.path("validationIssues").toString().contains("SUCCESS_PENDING:7"));
        var standalone = selectedTurn(createSession("zh-CN"),original+"，只看成功");
        assertEquals("NEEDS_CLARIFICATION",standalone.path("status").asText());
        assertTrue(standalone.path("validationIssues").toString().contains("SUCCESS_PENDING:3"));
        for (String field : List.of("draft","structuredIntent","compiledDraftRequest","restorableTurnIndex"))
            assertFalse(standalone.hasNonNull(field));
    }

    @Test
    void revisedDayReviewCanOnlySuggestNewWordingAndRequiresTheOriginalBinding() throws Exception {
        MockProviderConfig.HANDLER.set(messages->{throw new AssertionError("Unexpected model call");});
        var session=createSession("zh-TW");
        var original="我需要统计最近3天用户出金的最大折U金额";
        scoped(session,0,original,null,true);
        var revised=scoped(session,1,"改成7天",null,true);
        var denied=scoped(session,2,"只看成功",null,true);
        assertEquals(2,denied.path("restateTurnIndex").asInt(),denied.path("assistantReply").asText());
        for (String field:List.of("restorableTurnIndex","draft","structuredIntent","compiledDraftRequest"))
            assertFalse(denied.hasNonNull(field));
        var id=revised.at("/draft/draftId").asText();
        mockMvc.perform(get("/api/v1/features/draft/"+id).cookie(ownerCookie)).andExpect(status().isNotFound());
        var again=scoped(session,3,"只看成功",null,true);
        assertFalse(again.hasNonNull("restateTurnIndex"));
        var other=createSession("zh-TW");
        scoped(other,0,original,null,true);
        scoped(other,1,"改成7天",null,true);
        var extra=scoped(other,2,"只看成功，限美元",null,true);
        assertFalse(extra.hasNonNull("draft"));
        assertFalse(extra.hasNonNull("restateTurnIndex"));
    }

    @Test
    void revisedRequestCannotBeSuggestedAfterCatalogueOrScriptChanges() throws Exception {
        MockProviderConfig.HANDLER.set(messages->{throw new AssertionError("Unexpected model call");});
        for (String change : List.of("edit", "source", "output", "rate")) {
            var session=createSession("zh-TW");
            scoped(session,0,"最近3天用户出金的最大折U金额",null,true);
            var second=scoped(session,1,"改成7天",null,true);
            assertEquals(2,second.at("/draft/revision").asInt());
            if (change.equals("edit")) {
                var edited=draftRepository.findById(second.at("/draft/draftId").asText()).orElseThrow();
                edited.setRevision(3);
                draftRepository.saveAndFlush(edited);
            } else {
                long id = change.equals("source") ? kafkaId : change.equals("output") ? hbaseSinkId
                        : second.at("/draft/lookupDatasourceIds/0").asLong();
                var asset=datasourceRepository.findById(id).orElseThrow();
                asset.setVersion(asset.getVersion()+1);
                datasourceRepository.saveAndFlush(asset);
            }
            var blocked=scoped(session,2,"只看成功",null,true);
            assertFalse(blocked.hasNonNull("restateTurnIndex"),change);
            assertFalse(blocked.hasNonNull("restorableTurnIndex"),change);
            assertFalse(blocked.hasNonNull("draft"),change);
        }
    }

    @Test
    void knowledgeLookupCannotSilentlyDropAnUnresolvedSuccessCondition() throws Exception {
        String session = createSession("zh-CN");
        MockProviderConfig.HANDLER.set(messages -> okResult(intentJson("PRODUCE_INTENT", "ok",
                List.of("user_id"), "MAX", "amount", "ROLLING", 7, "DAY", "WITHDRAW",
                true, "dim_fx_rate", "USD", "HBASE", "bdp_rt_feature_store", "unfiltered")));
        assertEquals("READY_FOR_DRAFT",selectedTurn(session,"近3日每位用戶出金折U金額的最大值").path("status").asText());
        assertEquals("NEEDS_CLARIFICATION",selectedTurn(session,"只看成功").path("status").asText());
        assertEquals("KNOWLEDGE_ANSWER",selectedTurn(session,"目前有哪些已上線特徵？").path("status").asText());
        var edit = selectedTurn(session,"改成7天");
        assertEquals("NEEDS_CLARIFICATION",edit.path("status").asText());
        assertFalse(edit.hasNonNull("draft"));
        assertTrue(edit.path("validationIssues").toString().contains("USD_WITHDRAWAL_SUCCESS_PENDING:3"));
    }

    @Test
    void wallClockRequestCannotBeRewrittenByTheProviderAsEventDays() throws Exception {
        String session = createSession("zh-CN");
        MockProviderConfig.HANDLER.set(messages -> okResult(intentJson("PRODUCE_INTENT", "ok",
                List.of("user_id"), "MAX", "amount", "ROLLING", 3, "DAY", "WITHDRAW",
                true, "dim_fx_rate", "USD", "HBASE", "bdp_rt_feature_store", "wrong anchor")));
        var ready = selectedTurn(session, "最近3天用户出金的最大折U金额");
        assertEquals("READY_FOR_DRAFT",ready.path("status").asText());
        var blocked = selectedTurn(session, "截至當下，包含今天");
        assertEquals("NEEDS_CLARIFICATION", blocked.path("status").asText());
        assertFalse(blocked.hasNonNull("draft"));
        assertTrue(blocked.path("assistantReply").asText().contains("UTC"));
        mockMvc.perform(get("/api/v1/features/draft/" + ready.path("draft").path("draftId").asText())
                .cookie(ownerCookie)).andExpect(status().isNotFound());
    }

    @Test
    void successRevisionPreservesOnlyDisplayContextAndRevokesPriorDraft() throws Exception {
        MockProviderConfig.HANDLER.set(messages -> { throw new AssertionError("Unexpected model call"); });
        String session = createSession("zh-CN");
        var ready = selectedTurn(session,"近3日每位用戶出金折U金額的最大值");
        String id = ready.path("draft").path("draftId").asText();
        assertFalse(id.isBlank());
        for (String correction : List.of("只看成功", "status=1", "改为近7天")) {
            var turn = selectedTurn(session, correction);
            assertEquals("NEEDS_CLARIFICATION", turn.path("status").asText());
            assertTrue(turn.path("draft").isNull());
            assertTrue(turn.path("structuredIntent").isNull());
            assertFalse(turn.hasNonNull("compiledDraftRequest"));
            String reply = turn.path("assistantReply").asText();
            for (String token : List.of("成功", "3", "UTC", "USD", "最大值", "出金", "用户"))
                assertTrue(reply.contains(token),reply);
        }
        mockMvc.perform(get("/api/v1/features/draft/" + id).cookie(ownerCookie)).andExpect(status().isNotFound());
        var response = mockMvc.perform(get("/api/v1/ai/sessions/" + session).cookie(ownerCookie))
                .andExpect(status().isOk()).andReturn().getResponse();
        var current = objectMapper.readTree(response.getContentAsByteArray()).path("data");
        assertTrue(current.path("currentDraft").isNull());
        assertTrue(current.path("currentIntent").isNull());
        assertEquals(4,current.path("turns").size());
    }

    @Test
    void contradictoryRevisionDropsTheOldScopeAndDraft() throws Exception {
        String session = createSession("zh-TW");
        MockProviderConfig.HANDLER.set(messages -> { throw new AssertionError("Unexpected model call"); });
        var ready=selectedTurn(session,"近9日每位用戶出金折U金額的最大值");
        assertEquals("READY_FOR_DRAFT",ready.path("status").asText());
        var rejected=selectedTurn(session,"改成折USDT");
        assertEquals("NEEDS_CLARIFICATION",rejected.path("status").asText());
        assertTrue(rejected.path("draft").isNull());
        assertTrue(rejected.path("structuredIntent").isNull());
        var detail = mockMvc.perform(get("/api/v1/ai/sessions/" + session).cookie(ownerCookie))
                .andExpect(status().isOk()).andReturn();
        var state = objectMapper.readTree(detail.getResponse().getContentAsByteArray()).path("data");
        assertTrue(state.path("currentIntent").isNull());
        assertTrue(state.path("currentDraft").isNull());
    }

    @Test
    void knowledgeBeforeSuccessAllowsOnlyTheOriginalTextAndNeverRevivesTheDraft() throws Exception {
        String session = createSession("zh-CN");
        MockProviderConfig.HANDLER.set(messages -> { throw new AssertionError("Unexpected model call"); });
        var initial = selectedTurn(session, "近3日每位用戶出金折U金額的最大值");
        assertEquals("KNOWLEDGE_ANSWER", selectedTurn(session,"目前有哪些已上線特徵？").path("status").asText());
        for (String edit : List.of("只看成功", "order_state=1", "改成7天")) {
            var turn = selectedTurn(session,edit);
            assertEquals("USD_WITHDRAWAL_SUCCESS_PENDING:3",turn.path("validationIssues").path(0).asText());
            assertTrue(turn.path("assistantReply").asText().contains("UTC"));
            if ("只看成功".equals(edit)) assertEquals(1,turn.path("restorableTurnIndex").asInt());
            else assertFalse(turn.hasNonNull("restorableTurnIndex"));
            for (String key : List.of("draft","compiledDraftRequest","structuredIntent"))
                assertFalse(turn.hasNonNull(key));
        }
        mockMvc.perform(get("/api/v1/features/draft/" + initial.path("draft").path("draftId").asText())
                .cookie(ownerCookie)).andExpect(status().isNotFound());
    }

    @Test
    void mixedKnowledgeQuestionsAndRevisedDraftsCannotOfferText() throws Exception {
        MockProviderConfig.HANDLER.set(messages -> { throw new AssertionError("Unexpected model call"); });
        for (String question : List.of("目前有哪些已上線特徵？改成7天", "目前有哪些已上線特徵？order_state=1", "目前有哪些已上線特徵？")) {
            String session = createSession("zh-CN");
            var first = selectedTurn(session,"我需要统计最近3天用户出金的最大折U金额");
            var answer = selectedTurn(session,question);
            assertEquals("KNOWLEDGE_ANSWER",answer.path("status").asText());
            if (question.endsWith("？")) {
                var edited = draftRepository.findById(first.path("draft").path("draftId").asText()).orElseThrow();
                edited.setRevision(2);
                draftRepository.saveAndFlush(edited);
            }
            var blocked = selectedTurn(session,"只看成功");
            assertEquals("NEEDS_CLARIFICATION",blocked.path("status").asText());
            assertFalse(blocked.hasNonNull("restorableTurnIndex"));
            assertFalse(blocked.hasNonNull("draft"));
        }
    }

    @Test
    void followUpAcrossListQuestionsRequiresACompleteOriginalAndSimpleSuccess() throws Exception {
        MockProviderConfig.HANDLER.set(messages -> { throw new AssertionError("Unexpected model call"); });
        for (String edit : List.of("只看成功","order_state=1","只看成功，改成7天")) {
            String session = createSession("zh-CN");
            selectedTurn(session,"我需要统计最近3天用户出金的最大折U金额");
            for (String question : List.of("List existing features", "現在稼働中の特徴量一覧を教えてください"))
                assertEquals("KNOWLEDGE_ANSWER",selectedTurn(session,question).path("status").asText());
            var blocked = selectedTurn(session,edit);
            assertEquals("NEEDS_CLARIFICATION",blocked.path("status").asText());
            if ("只看成功".equals(edit)) assertEquals(1,blocked.path("restorableTurnIndex").asInt());
            else assertFalse(blocked.hasNonNull("restorableTurnIndex"));
            assertFalse(blocked.hasNonNull("draft"));
        }
    }

    @Test
    void partialRequestCannotTurnAStatusCodeIntoAnUnfilteredDraft() throws Exception {
        addUnverifiedStatusFields();
        String session = createSession("zh-CN");
        MockProviderConfig.HANDLER.set(messages -> { throw new AssertionError("Unexpected model call"); });
        assertEquals("NEEDS_CLARIFICATION",selectedTurn(session,"最近3日最大折U").path("status").asText());
        for (String edit : List.of("只看成功", "is_success=true", "改成7天")) {
            var turn = selectedTurn(session,edit);
            assertEquals("STATUS_SCOPE_REQUIRED",turn.path("validationIssues").path(0).asText());
            assertFalse(turn.hasNonNull("draft"));
            assertFalse(turn.hasNonNull("restorableTurnIndex"));
        }
        assertEquals("READY_FOR_DRAFT",selectedTurn(session,"近3日每位用戶出金折U金額的最大值").path("status").asText());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "最近3天用户成功出金的最大金额", "近3日每位用戶最大出金，只看成功", "order_state = 1", "state=0", "result_code=200"
    })
    void providerCannotOmitAnUnverifiedStatusFilter(String request) throws Exception {
        addUnverifiedStatusFields();
        MockProviderConfig.HANDLER.set(messages -> unfilteredMaximum());
        var blocked = selectedTurn(createSession("zh-CN"),request);
        assertEquals("NEEDS_CLARIFICATION",blocked.path("status").asText());
        assertFalse(blocked.hasNonNull("draft"));
        assertFalse(blocked.hasNonNull("structuredIntent"));
        assertFalse(blocked.hasNonNull("compiledDraftRequest"));
        assertTrue(blocked.path("unsupportedConstraints").toString().contains("status"));
    }

    private void addUnverifiedStatusFields() throws Exception {
        var source = datasourceRepository.findById(kafkaId).orElseThrow();
        var schema = objectMapper.readTree(source.getSchemaMetadata());
        var fields = (com.fasterxml.jackson.databind.node.ObjectNode) schema.path("fields");
        fields.put("order_state", "INT").put("is_success", "BOOLEAN");
        source.setSchemaMetadata(objectMapper.writeValueAsString(schema));
        datasourceRepository.saveAndFlush(source);
    }

    private FeatureLlmProvider.LlmChatResult unfilteredMaximum() {
        return okResult(intentJson("PRODUCE_INTENT", "ok", List.of("user_id"), "MAX", "amount",
                "ROLLING", 3, "DAY", "WITHDRAW", true, "dim_fx_rate", "USD", "HBASE",
                "bdp_rt_feature_store", "unfiltered"));
    }

    // Opt-in isolated browser test. Only the two AI POST routes reach MockMvc and in-memory H2.
    @Test
    @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "r72.browser", matches = "before|after|r85-before|r85-after|r91-before|r91-after|r91-regression|r95-before|r95-after|r102-before|r102-after|r125-before|r125-after|r204-before|r204-after")
    void withdrawalBrowser() throws Exception {
        MockProviderConfig.HANDLER.set(messages -> { throw new AssertionError("Unexpected model call"); });
        String mode = System.getProperty("r72.browser");
        if (mode.equals("r125-before")) MockProviderConfig.HANDLER.set(messages -> unfilteredMaximum());
        var bridge = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        bridge.createContext("/api/v1/ai/sessions", exchange -> {
            try (exchange) {
                String path = exchange.getRequestURI().getPath();
                if (!"POST".equals(exchange.getRequestMethod()) || !path.matches("/api/v1/ai/sessions(/[a-zA-Z0-9_-]+/turns)?")) {
                    exchange.sendResponseHeaders(404, -1);
                    return;
                }
                var response = mockMvc.perform(post(path).header("X-BDP-Environment","default")
                        .cookie(ownerCookie).contentType(MediaType.APPLICATION_JSON)
                        .content(exchange.getRequestBody().readAllBytes())).andReturn().getResponse();
                byte[] body = response.getContentAsByteArray();
                exchange.getResponseHeaders().add("Content-Type","application/json");
                exchange.sendResponseHeaders(response.getStatus(),body.length);
                exchange.getResponseBody().write(body);
            } catch (Exception ex) {
                throw new java.io.IOException(ex);
            }
        });
        bridge.start();
        try {
            boolean regression = mode.equals("r91-regression");
            var phases = mode.equals("r204-after") ? List.of("r204-after","r95-after","r125-after")
                    : mode.equals("r125-after") ? List.of("r95-after","r125-after")
                    : regression ? List.of("after","r85-after","r91-after")
                    : mode.equals("r102-after") ? List.of("r102-after","r95-after") : List.of(mode);
            for (String phase : phases) {
                if (phase.startsWith("r125-")) addUnverifiedStatusFields();
                String script = switch (phase.split("-")[0]) {
                    case "r204" -> "tests/ai-restate-qa204.browser.mjs";
                    case "r125" -> "tests/ai-status-r125.browser.mjs";
                    case "r102" -> "tests/ai-duplicates-r102.browser.mjs";
                    case "r95" -> "tests/ai-undo-r95.browser.mjs";
                    case "r91" -> "tests/ai-window-r91.browser.mjs";
                    case "r85" -> "tests/ai-status-r85.browser.mjs";
                    default -> "tests/ai-withdrawal-r72.browser.mjs";
                };
                var builder = new ProcessBuilder("node", script, phase, String.valueOf(bridge.getAddress().getPort()),
                        String.valueOf(kafkaId), String.valueOf(hbaseSinkId))
                        .directory(new java.io.File("../platform-ui")).inheritIO();
                if (mode.startsWith("r204-")) {
                    builder.environment().put("AI_TEST_EPHEMERAL","1");
                    builder.environment().put("AI_TEST_BUILD","dist");
                }
                if (mode.startsWith("r125-")) {
                    builder.environment().put("AI_TEST_EPHEMERAL","1");
                    builder.environment().put("AI_TEST_BUILD","r125");
                }
                if (mode.equals("r102-after")) builder.environment().putIfAbsent("AI_TEST_BUILD","r102");
                if (regression) {
                    builder.environment().put("AI_TEST_BUILD","r91");
                    builder.environment().put("R76_REVIEW","after");
                }
                var process = builder.start();
                try {
                    assertTrue(process.waitFor(120, java.util.concurrent.TimeUnit.SECONDS));
                    assertEquals(0, process.exitValue());
                    assertEquals(0, featureMetaRepository.count());
                } finally {
                    if (process.isAlive()) process.destroyForcibly();
                }
            }
        } finally {
            bridge.stop(0);
        }
    }

    private JsonNode scoped(String session, int count, String message, String proposal) throws Exception {
        return scoped(session,count,message,proposal,false);
    }

    private JsonNode scoped(String session, int count, String message, String proposal, boolean rulesOnly) throws Exception {
        return scoped(session,count,message,proposal,rulesOnly,"zh-TW");
    }

    private JsonNode scoped(String session, int count, String message, String proposal, boolean rulesOnly, String locale) throws Exception {
        var request = new LinkedHashMap<String, Object>();
        request.put("rulesOnly",rulesOnly);
        request.put("expectedTurnCount", count);
        request.put("datasourceId", kafkaId);
        request.put("sinkDatasourceId", hbaseSinkId);
        request.put("message", message);
        request.put("locale", locale);
        if (proposal != null) request.put("bucketOfferId", proposal);
        var res=mockMvc.perform(post("/api/v1/ai/sessions/"+session+"/turns").header("X-BDP-Environment","default")
                .cookie(ownerCookie).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(request))).andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsByteArray()).path("data");
    }

    @Test
    void proposalKeepsCountAndChangesDirectionOnlyBeforeAcceptance() throws Exception {
        MockProviderConfig.HANDLER.set(msgs->{throw new AssertionError("No model needed");});
        String session=createSession("zh-TW");
        var a=scoped(session,0,"按用戶×渠道統計往前滾動18小時的提款交易筆數",null);
        assertTrue(a.hasNonNull("bucketOfferId"),a.toString());
        var b=scoped(session,1,"交易改為入金，保留先前其他設定。",null);
        assertTrue(b.hasNonNull("bucketOfferId"), b.toString());
        assertFalse(b.hasNonNull("draft"));
        assertNotEquals(a.get("bucketOfferId"),b.get("bucketOfferId"));
        assertTrue(b.path("assistantReply").asText().contains("DEPOSIT"),b.toString());
        var result=scoped(session,2,"接受",b.get("bucketOfferId").asText());
        assertEquals("READY_FOR_DRAFT",result.path("status").asText(),result.path("assistantReply").asText());
        var c=result.get("compiledDraftRequest");
        assertEquals("DEPOSIT",c.path("filterTypeValue").asText());
        assertEquals("COUNT",c.path("metricType").asText());
        assertEquals(List.of("user_id","channel"),objectMapper.convertValue(c.get("dimensions"),List.class));
        assertEquals(64800,c.get("windowSizeSeconds").asLong());
        assertEquals(3600000,result.at("/draft/reviewedUtcBucketMs").asLong());
        assertFalse(result.get("assistantReply").asText().contains("UTC 日"));
    }

    @Test
    void naturalDailyFxUsesTheSameCompilerAndKeepsTheRevisionScope() throws Exception {
        MockProviderConfig.HANDLER.set(messages->{throw new AssertionError("Rules only");});
        var original=scoped(createSession("zh-TW"),0,"按用戶統計最近258日的入金單筆最高金額，逐筆折U",null,true);
        var session=createSession("zh-TW");
        var first=scoped(session,0,"能不能做個特徵，按用戶分組來看最近258日的入金，並且逐筆換算為美元後取單筆最大值？",null,true);
        assertEquals("READY_FOR_DRAFT",first.path("status").asText(),first.path("assistantReply").asText());
        assertTrue(first.hasNonNull("draft"));
        for (var field:List.of("metricType","dimensions","filterTypeValue","windowSizeSeconds","fxQualifier"))
            assertEquals(original.path("compiledDraftRequest").get(field),first.path("compiledDraftRequest").get(field),field);
        var revised=scoped(session,1,"交易改為出金，保留先前其他設定。",null,true);
        var c=revised.path("compiledDraftRequest");
        assertEquals("WITHDRAW",c.path("filterTypeValue").asText(),revised.path("assistantReply").asText());
        assertEquals("MAX",c.path("metricType").asText());
        assertEquals(258*86400L,c.path("windowSizeSeconds").asLong());
        assertEquals("usd_rate",c.path("fxQualifier").asText());
        var another=scoped(createSession("zh-CN"),0,"可以帮我配一个特征吗？抓近266天的资料，按用户分组后逐笔换算为美元后取单笔最小值，只看提款就好。",null,true);
        assertEquals("MIN",another.at("/compiledDraftRequest/metricType").asText());
        assertEquals("WITHDRAW",another.at("/compiledDraftRequest/filterTypeValue").asText());
        var blocked=scoped(session,2,"只要成功的交易",null,true);
        assertFalse(blocked.hasNonNull("draft"));
    }

    @Test
    void settlementRestrictionsAfterCompleteScopeDoNotProduceDrafts() throws Exception {
        MockProviderConfig.HANDLER.set(messages->{throw new AssertionError("Local scope only");});
        for(var row:List.of(
                List.of("zh-TW","請幫我產出一個新特徵，口徑是逐筆換算為美元後取單筆最小值，範圍鎖定入金與最近71日，最後記得按渠道分組。","channel","DEPOSIT","MIN","71"),
                List.of("zh-CN","能做一个特征吗？按逐笔换算为美元后取单笔最大值来算，看过去37日，按用户分组，聚焦在提现上。","user_id","WITHDRAW","MAX","37"),
                List.of("zh-CN","麻烦帮我建个特征行吗？就看入金，用逐笔换算为美元后取单笔最小值作为口径，按用户分组，范围是近38天。","user_id","DEPOSIT","MIN","38"),
                List.of("zh-CN","建立单个特征，口径为逐笔换算为美元后取单笔最小值，按渠道分组，只统计入金在近134日的表现。","channel","DEPOSIT","MIN","134"))){
            var session=createSession(row.get(0));
            var result=scoped(session,0,row.get(1),null,true,row.get(0));
            assertEquals("READY_FOR_DRAFT",result.path("status").asText(),result.path("assistantReply").asText());
            assertTrue(result.hasNonNull("draft"));
            var compiled=result.path("compiledDraftRequest");
            assertEquals(objectMapper.valueToTree(List.of(row.get(2))),compiled.path("dimensions"));
            assertEquals(row.get(3),compiled.path("filterTypeValue").asText());
            assertEquals(row.get(4),compiled.path("metricType").asText());
            assertEquals(Long.parseLong(row.get(5))*86400L,compiled.path("windowSizeSeconds").asLong());
            assertEquals("usd_rate",compiled.path("fxQualifier").asText());
            var reject=scoped(session,1,"僅納入原始結算幣別為歐元的交易，原始金額至少兩百，折算後需大於50美元",null,true,row.get(0));
            assertEquals("NEEDS_CLARIFICATION",reject.path("status").asText());
            assertFalse(reject.hasNonNull("draft"));
            var reason=reject.path("assistantReply").asText();
            boolean tw=row.get(0).equals("zh-TW");
            for(var term:List.of(tw?"來源幣別":"来源币种","折算前",tw?"折算後":"折算后"))
                assertTrue(reason.contains(term),reason);
        }
    }

    @Test
    void dayShortcutCannotBorrowAnUnconfirmedOrSupersededDraft() throws Exception {
        String correction="其他條件照舊，單看最近56天";
        var pending=scoped(nativeConversation(false),1,correction,null);
        assertEquals("NEEDS_CLARIFICATION",pending.path("status").asText());
        assertFalse(pending.hasNonNull("draft"));

        String session=nativeConversation(true);
        var current=aiSessionRepository.findById(session).orElseThrow().getCurrentDraftId();
        var draft=draftRepository.findById(current).orElseThrow();
        draft.setRevision(draft.getRevision()+1);
        var revision=draftRepository.saveAndFlush(draft).getRevision();
        mockMvc.perform(post("/api/v1/ai/sessions/"+session+"/turns").header("X-BDP-Environment","default")
                .cookie(ownerCookie).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("message",correction,"expectedTurnCount",1,
                        "datasourceId",kafkaId,"sinkDatasourceId",hbaseSinkId))))
                .andExpect(status().isConflict());
        assertEquals(revision,draftRepository.findById(current).orElseThrow().getRevision());
        assertEquals(1,aiSessionRepository.findById(session).orElseThrow().getTurnCount());
    }

    @Test
    void dayRewriteUsesVerifiedDraftOnly() throws Exception {
        MockProviderConfig.HANDLER.set(msgs->{throw new AssertionError("No provider");});
        for (boolean only:List.of(true,false)) {
            String session=createSession("zh-TW");
            var initial=scoped(session,0,DAILY_USD,null,only);
            assertDailyMoney(initial,"WITHDRAW",63,"MAX",List.of("user_id"),true);
            var second=scoped(session,1,"其他都維持原樣，只要改看最近55天的資料。",null,only);
            assertDailyMoney(second,"WITHDRAW",55,"MAX",List.of("user_id"),true);
            assertEquals(initial.at("/draft/draftId"),second.at("/draft/draftId"));
            assertEquals(2,second.at("/draft/revision").asInt());
            assertDailyMoney(scoped(session,2,"請把統計窗口拉到近112日，其餘口徑照舊。",null,only),
                    "WITHDRAW",112,"MAX",List.of("user_id"),true);
            assertDailyMoney(scoped(session,3,"不用换算，按用户和原币种共同分组",null,only),
                    "WITHDRAW",112,"MAX",List.of("user_id","currency"),false);
            assertDailyMoney(scoped(session,4,"单看过去17天的数据，其他条件保持不变",null,only),
                    "WITHDRAW",17,"MAX",List.of("user_id","currency"),false);
            var fresh=scoped(createSession("zh-CN"),0,"其他都维持原样，只要改看最近55天的资料。",null,only);
            assertEquals("NEEDS_CLARIFICATION",fresh.path("status").asText());
            assertFalse(fresh.hasNonNull("draft"));
        }
    }

    @Test
    void noImplicitDayOrCompoundRevisions() throws Exception {
        for (String correction:List.of("其他不变，单看最近24小时","其他不变，单看最近1天","窗口拉到近3 0天",
                "請把統計窗口拉到近112日，僅限美元","其他都維持原樣，只要改看最近55天的資料並改成入金",
                "拉最近55天","改看近21日，改算總額","只要改看近17天的資料，只看成功","只要改看近17天的資料，依城市分組")) {
            String session=createSession("zh-TW");
            assertDailyMoney(scoped(session,0,DAILY_USD,null,true),"WITHDRAW",63,"MAX",List.of("user_id"),true);
            var result=scoped(session,1,correction,null,true);
            assertFalse(result.hasNonNull("draft"),correction);
            assertEquals("NEEDS_CLARIFICATION",result.path("status").asText(),correction);
        }
    }

    private static final String DAILY_USD = "按用戶統計最近63天的出金單筆最高金額，逐筆折U";

    private void assertDailyMoney(JsonNode response, String direction, int days, String metric,
                                  List<String> dims, boolean usd) {
        assertEquals("READY_FOR_DRAFT",response.path("status").asText(),response.path("assistantReply").asText());
        var compiled=response.path("compiledDraftRequest");
        assertTrue(response.hasNonNull("draft"));
        assertEquals(direction,compiled.path("filterTypeValue").asText());
        assertEquals(days*86400L,compiled.path("windowSizeSeconds").asLong());
        assertEquals(metric,compiled.path("metricType").asText());
        assertEquals(objectMapper.valueToTree(dims),compiled.path("dimensions"));
        assertEquals(usd,compiled.hasNonNull("fxQualifier") && !compiled.path("fxQualifier").asText().isBlank());
        if (usd) assertEquals("usd_rate",compiled.path("fxQualifier").asText());
    }

    @Test
    void revisedDayDurationStaysBound() throws Exception {
        MockProviderConfig.HANDLER.set(msgs->{throw new AssertionError("No provider");});
        for(boolean only:List.of(true,false)){
            String session=createSession("zh-TW");
            var first=scoped(session,0,DAILY_USD,null,only);
            assertDailyMoney(first,"WITHDRAW",63,"MAX",List.of("user_id"),true);
            var second=scoped(session,1,"時間範圍幫我改成最近11天，其他條件不變。",null,only);
            assertDailyMoney(second,"WITHDRAW",11,"MAX",List.of("user_id"),true);
            assertEquals(first.at("/draft/draftId"),second.at("/draft/draftId"));
            assertEquals(2,second.at("/draft/revision").asInt());
            assertDailyMoney(scoped(session,2,"不用找單筆最高，改算總金額就好。",null,only),
                    "WITHDRAW",11,"SUM",List.of("user_id"),true);
        }
    }

    @Test
    void revisedDayMetricKeepsGroupingAndRate() throws Exception {
        var session=createSession("zh-CN");
        assertDailyMoney(scoped(session,0,"按渠道统计近17天的入金单笔最低金额，逐笔折U",null,true),
                "DEPOSIT",17,"MIN",List.of("channel"),true);
        assertDailyMoney(scoped(session,1,"不用找单笔最低，改算总金额就好。",null,true),
                "DEPOSIT",17,"SUM",List.of("channel"),true);
        assertDailyMoney(scoped(session,2,"指标改为单笔最高金额，其他不变。",null,true),
                "DEPOSIT",17,"MAX",List.of("channel"),true);
    }

    @Test
    void revisedDayRejectsContradictionsAndExtraFilters() throws Exception {
        for(String correction:List.of("不用找單筆最低，改算總金額", "改算總金額且只看成功", "改算總金額，僅限日元",
                "時間範圍幫我改成最近1天，其他不變", "改成最近24小時", "改成近7天，只看指定渠道",
                "時間範圍幫我改成最近1 1天，其他條件不變", "改算總金額後換匯", "改成最高或最低", "改成較短的期間")) {
            var session=createSession("zh-TW");
            assertDailyMoney(scoped(session,0,DAILY_USD,null,true),"WITHDRAW",63,"MAX",List.of("user_id"),true);
            var result=scoped(session,1,correction,null,true);
            assertFalse(result.hasNonNull("draft"),correction);
            assertEquals("NEEDS_CLARIFICATION",result.path("status").asText(),correction);
        }
    }

    @Test
    void groupOriginalCurrencyByRequestAndAfterRevisingUsd() throws Exception {
        MockProviderConfig.HANDLER.set(msgs->{throw new AssertionError("No provider");});
        for(boolean only:List.of(true,false)){
            var keys=List.of("user_id","currency");
            var labelled=scoped(createSession("zh-TW"),0,"入金、原幣分組不換匯、粒度渠道、30天最小金額",null,only);
            assertDailyMoney(labelled,"DEPOSIT",30,"MIN",List.of("channel","currency"),false);
            var direct=scoped(createSession("zh-TW"),0,"按用戶和幣種分組統計最近63天的出金單筆最高金額，按原幣計算，不折算",null,only);
            assertDailyMoney(direct,"WITHDRAW",63,"MAX",keys,false);
            var session=createSession("zh-CN");
            assertDailyMoney(scoped(session,0,DAILY_USD,null,only),"WITHDRAW",63,"MAX",List.of("user_id"),true);
            var revised=scoped(session,1,"取消折U，改按币种分组，其他条件不变。",null,only);
            assertDailyMoney(revised,"WITHDRAW",63,"MAX",keys,false);
            assertDailyMoney(scoped(session,2,"改算總額",null,only),"WITHDRAW",63,"SUM",keys,false);
            assertDailyMoney(scoped(session,3,"取消原幣分組，改成逐筆折U",null,only),"WITHDRAW",63,"SUM",List.of("user_id"),true);
        }
    }

    @Test
    void removalOfConversionAloneCannotMixCurrencies() throws Exception {
        for(String change:List.of("取消折U","改按幣種分組","取消折U，改按幣種分組，只看成功","取消折U，全部合併")){
            var session=createSession("zh-TW");
            assertDailyMoney(scoped(session,0,DAILY_USD,null,true),"WITHDRAW",63,"MAX",List.of("user_id"),true);
            assertFalse(scoped(session,1,change,null,true).hasNonNull("draft"),change);
        }
    }

    @Test
    void explicitHistoryCancellationRequiresCompleteReplacement() throws Exception {
        String body="麻煩做个特征。我要看存入，口徑是最大一笔金额，折Ｕ后统计，粒度是用户和渠道，时间取近14天。";
        for (String prefix:List.of("之前要求按全部歷史，現在作廢。","")){
            assertDailyMoney(scoped(createSession("zh-TW"),0,prefix+body,null,true),"DEPOSIT",14,"MAX",List.of("user_id","channel"),true);
        }
        for(String prefix:List.of("之前要求按全部歷史，現在繼續。","之前要求按全部歷史，現在不作廢。","只看成功。","累計所有交易，")){
            assertFalse(scoped(createSession("zh-TW"),0,prefix+body,null,true).hasNonNull("draft"));
        }
    }

    @Test
    void exactInputFiltersStayDistinctFromTheTarget() throws Exception {
        for(String condition:List.of("只篩選以日元作為原始結算幣別的交易","僅納入未換算金額超過208且原結算幣別是歐元者")){
            var res=scoped(createSession("zh-TW"),0,DAILY_USD+"，"+condition,null,true);
            assertFalse(res.hasNonNull("draft"));
            String reply=res.path("assistantReply").asText();
            assertTrue(reply.contains("來源幣別") && reply.contains("USD"),reply);
            if(condition.contains("208"))assertTrue(reply.contains("折算前"),reply);
        }
    }

    private JsonNode aggregateEdit(JsonNode draft, String groovy, String python) throws Exception {
        var res=mockMvc.perform(put("/api/v1/features/draft/"+draft.path("draftId").asText())
                .header("X-BDP-Environment","default").cookie(ownerCookie).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("expectedRevision",draft.path("revision").asInt(),
                        "editedGroovyScript",groovy,"editedPythonScript",python))))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsByteArray()).path("data");
    }

    private JsonNode aggregateConfirm(JsonNode draft, boolean dryRun, int expected) throws Exception {
        String code = "check-"+draft.path("draftId").asText();
        jdbc.update("INSERT INTO bdp_compute_job(environment_id,job_code,job_name,datasource_ids_json) SELECT 1,?,'QA','[]' WHERE NOT EXISTS (SELECT 1 FROM bdp_compute_job WHERE job_code=?)",code,code);
        long jobId = jdbc.queryForObject("SELECT id FROM bdp_compute_job WHERE job_code=?",Long.class,code);
        var res=mockMvc.perform(post("/api/v1/features/draft/"+draft.path("draftId").asText()+"/confirm")
                .header("X-BDP-Environment","default").cookie(ownerCookie).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("expectedRevision",draft.path("revision").asInt(),
                        "dryRunBackfill",dryRun,"confirmedBy","fixture","jobId",jobId))))
                .andExpect(status().is(expected)).andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsByteArray());
    }

    @Test
    void rejectInconsistentAggregationBeforeRegistration() throws Exception {
        var draft=scoped(createSession("zh-CN"),0,"我需要统计最近7天用户出金的最大折U金额",null,true).path("draft");
        var groovy=draft.path("groovyScript").asText();
        var python=draft.path("pythonScript").asText();
        var wrong=python.replace("MAX(CASE WHEN UPPER(t.currency)", "MIN(CASE WHEN UPPER(t.currency)");
        assertNotEquals(python,wrong);
        assertTrue(wrong.contains("MAX(fx.rate_conflict)"));
        var saved=aggregateEdit(draft,groovy,wrong);
        assertEquals(2,saved.path("revision").asInt());
        assertEquals("MAX",saved.at("/aggregationReview/declared").asText());
        assertEquals("MAX",saved.at("/aggregationReview/realtime").asText());
        assertEquals("MIN",saved.at("/aggregationReview/offline").asText());
        assertTrue(saved.at("/aggregationReview/conflict").asBoolean());
        for(boolean preview:List.of(false,true)) {
            assertEquals("DRAFT_AGGREGATION_CONFLICT",aggregateConfirm(saved,preview,409).path("code").asText());
            assertEquals(0,featureMetaRepository.count());
            assertEquals(0,knowledgeRepository.count());
        }
    }

    private JsonNode alignMetric(JsonNode draft, String metric, int statusCode) throws Exception {
        var res=mockMvc.perform(put("/api/v1/features/draft/"+draft.path("draftId").asText())
                .header("X-BDP-Environment","default").cookie(ownerCookie).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("expectedRevision",draft.path("revision").asInt(),
                        "alignAggregation",metric))))
                .andExpect(status().is(statusCode)).andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsByteArray()).path("data");
    }

    private JsonNode sevenDayMax() throws Exception {
        return scoped(createSession("zh-CN"),0,"我需要统计最近7天用户出金的最大折U金额",null,true).path("draft");
    }

    @Test
    void consistentScriptChangeRequiresExplicitRevisionToUpdateTheAccumulator() throws Exception {
        var draft=sevenDayMax();
        String groovy=draft.path("groovyScript").asText().replace("getCurrentMax","getCurrentMin");
        var first=aggregateEdit(draft,groovy,draft.path("pythonScript").asText());
        assertEquals("MIN",first.at("/aggregationReview/realtime").asText());
        assertFalse(first.at("/aggregationReview/canAlign").asBoolean());
        alignMetric(first,"MIN",409);
        aggregateConfirm(first,false,409);
        String python=draft.path("pythonScript").asText().replace("MAX(CASE WHEN UPPER(t.currency)", "min (CASE WHEN UPPER(t.currency)");
        var second=aggregateEdit(first,groovy,python);
        assertTrue(second.at("/aggregationReview/canAlign").asBoolean());
        aggregateConfirm(second,false,409);
        alignMetric(second,"SUM",409);
        alignMetric(first,"MIN",409);
        assertEquals(0,featureMetaRepository.count());
        var fixed=alignMetric(second,"MIN",200);
        assertEquals(4,fixed.path("revision").asInt());
        assertEquals("user_id_usd_withdraw_min_7d",fixed.at("/coreLogicSummary/featureCode").asText());
        assertEquals(draft.at("/coreLogicSummary/featureName").asText().replace("最大","最小"),fixed.at("/coreLogicSummary/featureName").asText());
        assertTrue(fixed.at("/coreLogicSummary/formulaDescription").asText().startsWith("MIN("));
        assertEquals("MIN",fixed.at("/coreLogicSummary/accumulatorType").asText());
        assertFalse(fixed.at("/aggregationReview/conflict").asBoolean(true));
        assertEquals(python,fixed.path("pythonScript").asText());
        assertEquals(groovy,fixed.path("groovyScript").asText());
        assertEquals(0,knowledgeRepository.count());
        String id = fixed.path("draftId").asText();
        var read = mockMvc.perform(get("/api/v1/features/draft/"+id).cookie(ownerCookie))
                .andExpect(status().isOk()).andReturn();
        var again = objectMapper.readTree(read.getResponse().getContentAsByteArray()).path("data");
        assertEquals(4,again.path("revision").asInt());
        assertEquals(fixed.path("coreLogicSummary"),again.path("coreLogicSummary"));
        var request = objectMapper.readTree(draftRepository.findById(id).orElseThrow().getRequestSnapshotJson());
        for (String key : List.of("featureName","featureCode")) {
            var proposed = second.at("/aggregationReview/" + (key.equals("featureName") ? "suggestedName" : "suggestedCode"));
            assertEquals(proposed, fixed.path("coreLogicSummary").path(key));
            assertEquals(proposed, request.path(key));
        }
        alignMetric(second,"MIN",409);
        aggregateConfirm(fixed,false,200);
        var registered = featureMetaRepository.findAll().get(0);
        assertEquals("MIN",registered.getMetricType());
        assertEquals("NONE",registered.getBackfillStatus());
        assertEquals(fixed.at("/coreLogicSummary/featureName").asText(),registered.getFeatureName());
        assertEquals(fixed.at("/coreLogicSummary/featureCode").asText(),registered.getFeatureCode());
        var other=alignMetric(aggregateEdit(sevenDayMax(), groovy, python),"MIN",200);
        assertEquals("FEATURE_DUPLICATE_CODE",aggregateConfirm(other,false,409).path("code").asText());
        assertEquals(1,featureMetaRepository.count());
        assertEquals(registered.getId(),featureMetaRepository.findAll().get(0).getId());
    }

    @Test
    void alignedGenericTitleAndWindowCodeAreRegisteredTogether() throws Exception {
        var draft=scoped(createSession("zh-CN"),0,
                "能做一个特征吗？按逐笔换算为美元后取单笔最大值来算，看过去11日，按用户分组，聚焦在提现上。",null,true).path("draft");
        assertEquals("按 [user_id] ROLLING USD折算 MAX 特徵",draft.at("/coreLogicSummary/featureName").asText());
        String groovy=draft.path("groovyScript").asText().replace("getCurrentMax","getCurrentMin");
        String python=draft.path("pythonScript").asText().replace("MAX(CASE WHEN UPPER(t.currency)", "MIN(CASE WHEN UPPER(t.currency)");
        var edited=aggregateEdit(draft,groovy,python);
        var fixed=alignMetric(edited,"MIN",200);
        assertEquals("MAX",fixed.at("/coreLogicSummary/naming/alignedFrom").asText());
        aggregateConfirm(fixed,false,200);
        var stored=featureMetaRepository.findAll().get(0);
        assertEquals("按 [user_id] ROLLING USD折算 MIN 特徵",stored.getFeatureName());
        assertEquals("user_id_usd_withdraw_min_11d",stored.getFeatureCode());
        assertEquals("NONE",stored.getBackfillStatus());
        assertEquals("MIN",objectMapper.readTree(stored.getCoreLogicSummary()).path("metricType").asText());
        assertEquals(1,stored.getVersion());
    }

    @Test
    void unchangedAmountsStillConfirm() throws Exception {
        var draft=sevenDayMax();
        assertEquals("MAX",draft.at("/aggregationReview/realtime").asText());
        assertEquals("MAX",draft.at("/aggregationReview/offline").asText());
        aggregateConfirm(draft,false,200);
    }

    @Test
    void commentsDoNotChangeAmounts() throws Exception {
        var draft=sevenDayMax();
        String groovy=draft.path("groovyScript").asText().replace("if (window == null)",
                "// window.getCurrentMin()\n    if (window == null)");
        String python=draft.path("pythonScript").asText().replace("MAX(CASE WHEN UPPER(t.currency)",
                "/* MIN(x) AS base_val */ MAX(CASE WHEN UPPER(t.currency)")+"\n# MIN(x) AS base_val\n";
        var saved=aggregateEdit(draft,groovy,python);
        assertEquals("MAX",saved.at("/aggregationReview/realtime").asText());
        assertEquals("MAX",saved.at("/aggregationReview/offline").asText());
        assertFalse(saved.at("/aggregationReview/conflict").asBoolean(true));
        aggregateConfirm(saved,false,200);
    }

    @Test
    void revisedAggregationOnlyChangesTheRequestedField() throws Exception {
        for (boolean only:List.of(true,false)) {
            for (String direction:List.of("WITHDRAW","DEPOSIT")) {
                var session=createSession("zh-CN");
                String initial=DAILY_USD.replace("出金",direction.equals("DEPOSIT")?"入金":"出金");
                assertDailyMoney(scoped(session,0,initial,null,only),direction,63,"MAX",List.of("user_id"),true);
                assertDailyMoney(scoped(session,1,"口径换一下，算每个人的总额，不要最大值。",null,only),
                        direction,63,"SUM",List.of("user_id"),true);
                assertDailyMoney(scoped(session,2,"不用換算，保留原幣金額，並按用戶和原幣種共同分組。",null,only),
                        direction,63,"SUM",List.of("user_id","currency"),false);
                assertDailyMoney(scoped(session,3,"其他不变，改为取最低金额",null,only),
                        direction,63,"MIN",List.of("user_id","currency"),false);
            }
        }
    }

    @Test
    void revisionsCannotDropRestrictionsOrReplaceAnUnrelatedGrouping() throws Exception {
        for (var correction:List.of("口径换一下，算每个渠道的总额，不要最大值。","算每个人的总额，不要最低值",
                "不用換算，保留原幣金額，並按用戶和原幣種共同分組，只看成功","不用換算，保留原幣金額",
                "取消換匯，按渠道和原幣分組","不用换算，按用户和币种分组，仅限美元","口径换一下，算每个人的总额，仅统计昨天",
                "不用换算，按用户和币种分组，原币金额至少200","不要最大值，改成总额和笔数")) {
            var session=createSession("zh-TW");
            assertDailyMoney(scoped(session,0,DAILY_USD,null,true),"WITHDRAW",63,"MAX",List.of("user_id"),true);
            var response=scoped(session,1,correction,null,true);
            assertEquals("NEEDS_CLARIFICATION",response.path("status").asText(),correction);
            assertFalse(response.hasNonNull("draft"),correction);
        }
    }

    @Test
    void dayTermsAreCheckedBeforeCallingTheProvider() throws Exception {
        MockProviderConfig.HANDLER.set(messages->{throw new AssertionError("Complete requests use platform rules");});
        for (var row:List.of(
                List.of("按channel統計往前滾動5天的存款金額最小值，逐筆折U","5","MIN","channel"),
                List.of("不用統計出金。這次往前滾動3日 充值，幫我把單筆最高金額按渠道代碼列出來，先換算 USD 再統計","3","MAX","channel"),
                List.of("想查一下最近28天的存入，分组用user_id 与 channel，逐笔折U。只需要金额最大值。","28","MAX","user_id,channel"))) {
            for (boolean rulesOnly:List.of(false,true)) {
                var response=scoped(createSession("zh-TW"),0,row.get(0),null,rulesOnly);
                var reply=response.path("assistantReply").asText();
                assertEquals("READY_FOR_DRAFT",response.path("status").asText(),reply);
                assertTrue(response.hasNonNull("draft"));
                var compiled=response.path("compiledDraftRequest");
                assertEquals("DEPOSIT",compiled.path("filterTypeValue").asText());
                assertEquals(Long.parseLong(row.get(1))*86400L,compiled.path("windowSizeSeconds").asLong());
                assertEquals(row.get(2),compiled.path("metricType").asText());
                assertEquals(objectMapper.valueToTree(List.of(row.get(3).split(","))),compiled.path("dimensions"));
                assertEquals("usd_rate",compiled.path("fxQualifier").asText());
                assertTrue(reply.contains("UTC"),reply);
            }
        }
        var day=scoped(createSession("zh-TW"),0,"以channel為單位，最近1日的總金額是多少？交易限存入，原幣分組，不換匯。",null);
        assertEquals("NEEDS_CLARIFICATION",day.path("status").asText());
        assertFalse(day.hasNonNull("draft"));
        assertTrue(day.path("assistantReply").asText().contains("UTC 小時"),day.path("assistantReply").asText());
    }

    @Test
    void tradePredicatesRetainTheirRoleAtTheDialogueBoundary() throws Exception {
        MockProviderConfig.HANDLER.set(messages->{throw new AssertionError("Rules only");});
        for (var row : List.of(
                List.of("zh-TW", "可以幫我配一個特徵嗎？抓近266天的資料，按用戶分組後逐筆換算為美元後取單筆最小值，只看提款就好，只算原幣是歐元的", "來源幣別", "USD"),
                List.of("zh-CN", "按用户统计近38天的入金单笔最低金额，逐笔折U，单笔原币金额至少要满两百", "折算前", "USD"),
                List.of("zh-TW", "按渠道統計近8日的存款總額，逐筆折U，同一訂單只算一次，排除退款", "去重", "排除"),
                List.of("zh-CN", "按渠道统计近8日的提款总额，逐笔折U，仅限香港，每天9点到12点", "地域", "日内"))) {
            String locale = row.get(0);
            var response = scoped(createSession(locale), 0, row.get(1), null, true, locale);
            String reply = response.path("assistantReply").asText();
            assertEquals("NEEDS_CLARIFICATION", response.path("status").asText(), reply);
            assertFalse(response.hasNonNull("draft"));
            assertFalse(response.hasNonNull("compiledDraftRequest"));
            assertTrue(reply.contains(row.get(2)) && reply.contains(row.get(3)), reply);
            assertFalse(reply.matches("(?s).*(原币不折算|原幣不折算|改為換算|改为换算|[？?]).*"), reply);
        }
    }

    @Test
    void naturalScopeLabelsCompileLikeTheirShortForms() throws Exception {
        MockProviderConfig.HANDLER.set(messages->{throw new AssertionError("Rules only");});
        var pairs=List.of(
            List.of("zh-TW","按渠道統計最近128日的提款單筆最高金額，逐筆折U",
                    "幫我建一個特徵，針對近128天的提款，按渠道分組，以逐筆換算為美元後取單筆最大值作為計算口徑。"),
            List.of("zh-TW","按渠道統計最近34日的提現單筆最高金額，逐筆折U",
                    "建一個提現特徵：最近34日，逐筆換算為美元後取單筆最大值，並按渠道分組。"),
            List.of("zh-CN","按用户统计最近224日的提款单笔最低金额，逐笔折U",
                    "帮我新建一个特征，围绕提款来统计，按用户分组，时间范围取近224日，口径为逐笔换算为美元后取单笔最小值。"),
            List.of("zh-CN","按渠道统计最近100日的出金单笔最高金额，逐笔折U",
                    "请创建一个特征，先按渠道分组，再针对出金执行逐笔换算为美元后取单笔最大值，覆盖最近100日。"));
        for(var pair:pairs){
            var locale=pair.get(0);
            var shortForm=scoped(createSession(locale),0,pair.get(1),null,true,locale);
            var session=createSession(locale);
            var natural=scoped(session,0,pair.get(2),null,true,locale);
            for(var response:List.of(shortForm,natural)){
                assertEquals("READY_FOR_DRAFT",response.path("status").asText(),response.path("assistantReply").asText());
                assertTrue(response.hasNonNull("draft"));
                assertEquals("usd_rate",response.at("/compiledDraftRequest/fxQualifier").asText());
            }
            for(var key:List.of("dimensions","filterTypeValue","windowSizeSeconds","metricType","fxQualifier")){
                var path="/compiledDraftRequest/"+key;
                assertFalse(shortForm.at(path).isMissingNode(),path);
                assertEquals(shortForm.at(path),natural.at(path),pair.get(2)+" "+key);
            }
            var restricted=scoped(session,1,"仅保留已成功的订单。",null,true,locale);
            assertFalse(restricted.hasNonNull("draft"));
        }
    }

    @Test
    void dailyFxPhraseOrderingSurvivesBindingCompilationAndEdits() throws Exception {
        MockProviderConfig.HANDLER.set(messages->{throw new AssertionError("Rules only");});
        var cases=List.of(
            List.of("zh-TW","能不能做個特徵，按渠道分組來看過去233天的存款，並且逐筆換算為美元後將金額加總？","DEPOSIT","SUM","233"),
            List.of("zh-TW","新增特徵：按渠道分組，逐筆換算為美元後取單筆最小值，統計過去271日的入金。","DEPOSIT","MIN","271"),
            List.of("zh-CN","做个特征，取最近235天，逐笔换算为美元后取单笔最小值，针对提款且按渠道分组。","WITHDRAW","MIN","235"),
            List.of("zh-CN","请新增一个特征：针对充值，取最近22天，按渠道分组，每笔折算成美元再求单笔最高金额。","DEPOSIT","MAX","22"));
        for(var row:cases){
            var session=createSession(row.get(0));
            var response=scoped(session,0,row.get(1),null,true);
            assertEquals("READY_FOR_DRAFT",response.path("status").asText(),response.path("assistantReply").asText());
            assertTrue(response.hasNonNull("draft"));
            var draft=response.path("compiledDraftRequest");
            assertEquals(List.of("channel"),objectMapper.convertValue(draft.path("dimensions"),List.class));
            assertEquals(row.get(2),draft.path("filterTypeValue").asText());
            assertEquals(row.get(3),draft.path("metricType").asText());
            assertEquals(Long.parseLong(row.get(4))*86400L,draft.path("windowSizeSeconds").asLong());
            assertEquals("usd_rate",draft.path("fxQualifier").asText());
            var revised=scoped(session,1,"改成最近7天，其他不变。",null,true);
            var update=revised.path("compiledDraftRequest");
            assertEquals(7*86400L,update.path("windowSizeSeconds").asLong(),revised.path("assistantReply").asText());
            for(var key:List.of("dimensions","filterTypeValue","metricType","fxQualifier"))
                assertEquals(draft.get(key),update.get(key),key);
            assertFalse(scoped(session,2,"再加條件，只計成功訂單。",null,true).hasNonNull("draft"));
        }
    }

    @Test
    void rulesOnlyKeepsDayTermsWhenChangingToMinutes() throws Exception {
        MockProviderConfig.HANDLER.set(messages->{throw new AssertionError("Rules only");});
        var session=createSession("zh-TW");
        var first=scoped(session,0,"按user_id 与 channel统计过去2天的提款累计金额，折Ｕ后统计",null,true);
        assertEquals("READY_FOR_DRAFT",first.path("status").asText(),first.path("assistantReply").asText());
        assertEquals(172800,first.at("/compiledDraftRequest/windowSizeSeconds").asLong());
        assertEquals(86400000,first.at("/draft/reviewedUtcBucketMs").asLong());
        var pending=scoped(session,1,"改成最近15分鐘，其他不变。",null,true);
        assertTrue(pending.hasNonNull("bucketOfferId"),pending.path("assistantReply").asText());
        assertFalse(pending.hasNonNull("draft"));
        var accepted=scoped(session,2,"接受 UTC 分桶",pending.get("bucketOfferId").asText(),true);
        assertEquals("READY_FOR_DRAFT",accepted.path("status").asText(),accepted.path("assistantReply").asText());
        assertEquals(60000,accepted.at("/draft/reviewedUtcBucketMs").asLong());
        var c=accepted.path("compiledDraftRequest");
        assertEquals(List.of("user_id","channel"),objectMapper.convertValue(c.path("dimensions"),List.class));
        assertEquals(900,c.path("windowSizeSeconds").asLong());
        assertEquals("usd_rate",c.path("fxQualifier").asText());
        assertEquals("WITHDRAW",c.path("filterTypeValue").asText());
        assertEquals("SUM",c.path("metricType").asText());
        for (String extra: List.of("，仅成功","，只要EUR","，超过10元","，不换汇")) {
            var rejected=scoped(createSession("zh-CN"),0,"按用户和channel统计过去3天的入金累计金额，折U后统计"+extra,null,true);
            assertFalse(rejected.hasNonNull("draft"));
            assertFalse(rejected.hasNonNull("bucketOfferId"));
        }
    }

    @Test
    void approvedFxTermsCanBeRevisedEvenIfFirstTurnHasNoDraft() throws Exception {
        var session=createSession("zh-TW");
        MockProviderConfig.HANDLER.set(messages->okResult("{\"action\":\"CLARIFY\",\"assistantReply\":\"確認時間？\"}"));
        var first=scoped(session,0,"按user_id 与 channel统计过去2天的提款累计金额，折Ｕ后统计",null);
        assertEquals("NEEDS_CLARIFICATION",first.path("status").asText());
        assertFalse(first.hasNonNull("draft"));
        MockProviderConfig.HANDLER.set(messages->{throw new AssertionError("Unexpected model request");});
        var changed=scoped(session,1,"改成最近15分鐘，其他不变。",null,true);
        assertTrue(changed.hasNonNull("bucketOfferId"),changed.path("assistantReply").asText());
        assertFalse(changed.hasNonNull("draft"));
        var revised=scoped(session,2,"接受",changed.path("bucketOfferId").asText(),true);
        var c=revised.path("compiledDraftRequest");
        assertEquals(List.of("user_id","channel"),objectMapper.convertValue(c.path("dimensions"),List.class));
        assertEquals(900,c.path("windowSizeSeconds").asLong());
        assertEquals("WITHDRAW",c.path("filterTypeValue").asText());
        assertEquals("SUM",c.path("metricType").asText());
        assertEquals("usd_rate",c.path("fxQualifier").asText());
    }

    @Test
    void proposalReplacesPeriodKeepingReviewedFx() throws Exception {
        var session=createSession("zh-TW");
        MockProviderConfig.HANDLER.set(msgs->okResult(intentJson("PRODUCE_INTENT","draft",
                List.of("user_id","channel"),"SUM","amount","ROLLING",2,"DAY","WITHDRAW",
                true,"dim_fx_rate","USD","HBASE","bdp_rt_feature_store","Synthetic")));
        var first=scoped(session,0,"按user_id 与 channel统计过去2天的提款累计金额，折Ｕ后统计",null);
        assertTrue(first.hasNonNull("draft"),first.toString());
        MockProviderConfig.HANDLER.set(msgs->{throw new AssertionError("No model needed");});
        var pending=scoped(session,1,"改成最近15分鐘，其他不变。",null);
        assertTrue(pending.hasNonNull("bucketOfferId"),pending.toString());
        assertFalse(pending.hasNonNull("draft"));
        var response=scoped(session,2,"接受 UTC 分桶",pending.get("bucketOfferId").asText());
        assertEquals("READY_FOR_DRAFT",response.path("status").asText(),response.path("assistantReply").asText());
        assertNotEquals(first.at("/draft/draftId"),response.at("/draft/draftId"));
        var c=response.get("compiledDraftRequest");
        assertEquals("WITHDRAW",c.path("filterTypeValue").asText());
        assertEquals("SUM",c.path("metricType").asText());
        assertEquals("usd_rate",c.path("fxQualifier").asText());
        assertEquals(List.of("user_id","channel"),objectMapper.convertValue(c.get("dimensions"),List.class));
        assertEquals(900,c.get("windowSizeSeconds").asLong());
    }

    @Test
    void proposalCannotClearFiltersOrUnsupportedTime() throws Exception {
        MockProviderConfig.HANDLER.set(msgs->{throw new AssertionError("No model needed");});
        for (String w:List.of("90分鐘","25小時","48小時","3 0分鐘","2小時且只看成功","2小時且金額超過500")) {
            var response=scoped(createSession("zh-TW"),0,"按用戶統計近"+w+"的入金交易筆數",null);
            assertFalse(response.hasNonNull("bucketOfferId"),response.toString());
            assertFalse(response.hasNonNull("draft"));
        }
    }

    @Test
    void proposalAcceptsOnlyExplicitAndAlignedScopesAcrossLocales() throws Exception {
        MockProviderConfig.HANDLER.set(msgs->{throw new AssertionError("Unexpected model");});
        for (var e:Map.of("過去4小時按用戶和渠道統計充值單筆最高金額，逐筆折U","接受 UTC 分桶",
                "最近20分钟按用户统计出金次数","接受","count deposits by user and channel last 2 hours","I accept UTC buckets",
                "直近15分ユーザーごとに入金件数","UTC バケットに同意").entrySet()) {
            String session=createSession("zh-TW");
            var view=scoped(session,0,e.getKey(),null);
            assertTrue(view.hasNonNull("bucketOfferId"),view.toString());
            var ready=scoped(session,1,e.getValue(),view.get("bucketOfferId").asText());
            assertEquals("READY_FOR_DRAFT",ready.path("status").asText(),ready.toString());
            assertEquals(2,ready.path("turnIndex").asInt());
            assertFalse(ready.hasNonNull("bucketOfferId"));
            assertTrue(ready.hasNonNull("draft"));
        }
    }

    private void expiredOffer(String session,int turn,String offer) throws Exception {
        mockMvc.perform(post("/api/v1/ai/sessions/"+session+"/turns").header("X-BDP-Environment","default")
                .cookie(ownerCookie).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("message","接受","bucketOfferId",offer,
                        "expectedTurnCount",turn,"datasourceId",kafkaId,"sinkDatasourceId",hbaseSinkId))))
                .andExpect(status().isConflict());
    }

    @Test
    void proposalReceiptBindsSessionTurnAndSourceRevision() throws Exception {
        MockProviderConfig.HANDLER.set(msgs->{throw new AssertionError("No model needed");});
        String session=createSession("zh-TW"), text="按用戶統計近2小時的出金交易筆數";
        String first=scoped(session,0,text,null).get("bucketOfferId").asText();
        expiredOffer(createSession("zh-TW"),0,first);
        String latest=scoped(session,1,"改成近15分鐘",null).get("bucketOfferId").asText();
        expiredOffer(session,2,first);
        var source=datasourceRepository.findById(kafkaId).orElseThrow();
        source.setVersion(source.getVersion()+1);
        datasourceRepository.saveAndFlush(source);
        expiredOffer(session,2,latest);
        assertEquals(0,draftRepository.count());
        assertEquals(2,aiSessionRepository.findById(session).orElseThrow().getTurnCount());
    }

    @Test
    void nativeRevisionCannotDropCurrencyAfterClarification() throws Exception {
        for (String initial:List.of("按使用者统计过去30日的提現最小一笔金额，原币分组，不换匯",
                "按用戶統計最近7日的入金金額最小值，各幣種分組保留原幣",
                "按channel統計過去1天的存入單筆最低金額，不折U且按原幣別分開")) {
            String session=createSession("zh-TW");
            boolean out=initial.contains("提現"), channel=initial.startsWith("按channel");
            int days=out?30:channel?1:7;
            var before=List.of(channel?"channel":"user_id");
            String dir=out?"WITHDRAW":"DEPOSIT";
            MockProviderConfig.HANDLER.set(msgs->okResult(intentJson("PRODUCE_INTENT","draft",
                    before,"MIN","amount","ROLLING",days,"DAY",dir,false,"","","HBASE","bdp_rt_feature_store","Synthetic")));
            var first=scoped(session,0,initial,null);
            assertEquals("NEEDS_CLARIFICATION",first.path("status").asText(),first.toString());
            assertTrue(first.path("assistantReply").asText().contains("currency"), first.toString());
            var after=channel?before:List.of("user_id","channel");
            MockProviderConfig.HANDLER.set(msgs->okResult(intentJson("PRODUCE_INTENT","draft",
                    after,"MIN","amount","ROLLING",out?30:7,"DAY",dir,false,"","","HBASE","bdp_rt_feature_store","Synthetic")));
            var revised=scoped(session,1,channel?"改成最近7天，其他不變。":"再加渠道維度，其他口徑保留。",null);
            assertNative(revised,dir,out?30:7,channel?List.of("channel","currency"):List.of("user_id","currency","channel"));
        }
    }

    private void assertNative(JsonNode response,String direction,int days,List<String> dims){
        assertEquals("READY_FOR_DRAFT",response.path("status").asText(),response.toString());
        for (String key:List.of("structuredIntent","compiledDraftRequest")) {
            var scope=response.path(key);
            assertEquals(dims,objectMapper.convertValue(scope.path("dimensions"),List.class),key);
            assertEquals("MIN",scope.path("metricType").asText());
            assertEquals(days*86400L,scope.path("windowSizeSeconds").asLong());
        }
        assertEquals(direction,response.at("/structuredIntent/filterBizType").asText());
        assertEquals(direction,response.at("/compiledDraftRequest/filterTypeValue").asText());
        assertFalse(response.at("/structuredIntent/useFxConversion").asBoolean(true));
        assertTrue(response.at("/compiledDraftRequest/lookupDatasourceIds").isEmpty());
    }

    private static final String NATIVE_MIN = "按使用者统计过去30日的提現最小一笔金额，原币分组，不换匯";

    private String nativeConversation(boolean valid) throws Exception {
        var session=createSession("zh-TW");
        var dims=valid?List.of("user_id","currency"):List.of("user_id");
        MockProviderConfig.HANDLER.set(msgs->okResult(intentJson("PRODUCE_INTENT","draft",
                dims,"MIN","amount","ROLLING",30,"DAY","WITHDRAW",false,"","","HBASE","bdp_rt_feature_store","Synthetic")));
        var answer=scoped(session,0,NATIVE_MIN,null);
        assertEquals(valid?"READY_FOR_DRAFT":"NEEDS_CLARIFICATION",answer.path("status").asText(),answer.toString());
        MockProviderConfig.HANDLER.set(msgs->{throw new AssertionError("No model during scoped edit");});
        return session;
    }

    @Test
    void nativeRevisionRetainsKeysAcrossEditsAndOnlyExplicitConversionCanRemoveCurrency() throws Exception {
        String session=nativeConversation(true);
        assertNative(scoped(session,1,"新增渠道維度",null),"WITHDRAW",30,List.of("user_id","currency","channel"));
        assertNative(scoped(session,2,"移除用戶維度",null),"WITHDRAW",30,List.of("currency","channel"));
        assertNative(scoped(session,3,"方向改為入金",null),"DEPOSIT",30,List.of("currency","channel"));
        assertNative(scoped(session,4,"改成近7天，其他不變",null),"DEPOSIT",7,List.of("currency","channel"));
        var usd=scoped(session,5,"取消原幣分組，改成逐筆折U",null);
        assertEquals("READY_FOR_DRAFT",usd.path("status").asText(),usd.toString());
        assertEquals(List.of("channel"),objectMapper.convertValue(usd.at("/compiledDraftRequest/dimensions"),List.class));
        assertEquals("usd_rate",usd.at("/compiledDraftRequest/fxQualifier").asText());
        assertTrue(usd.at("/structuredIntent/useFxConversion").asBoolean());
    }

    @Test
    void nativeRevisionNeverGuessesWhenGroupingIsDeniedOrSourceChanges() throws Exception {
        for (String edit:List.of("不要加渠道維度，其他不變","新增渠道維度，但不要按幣種分組",
                "再加渠道維度，其他口徑保留，但只看成功","取消原幣分組，其他不變")) {
            var res=scoped(nativeConversation(false),1,edit,null);
            assertFalse(res.hasNonNull("draft"),res.toString());
            assertFalse(res.hasNonNull("bucketOfferId"));
        }
        String session=nativeConversation(false);
        var source=datasourceRepository.findById(kafkaId).orElseThrow();
        source.setVersion(source.getVersion()+1);
        datasourceRepository.saveAndFlush(source);
        var blocked=scoped(session,1,"改成近7天",null);
        assertFalse(blocked.hasNonNull("draft"),blocked.toString());
        assertFalse(scoped(session,2,"增加渠道維度",null).hasNonNull("draft"));
    }

    @Test
    void nativeRevisionMissingFieldStaysBlocked() throws Exception {
        var source=datasourceRepository.findById(kafkaId).orElseThrow();
        var schema = objectMapper.readTree(source.getSchemaMetadata());
        ((com.fasterxml.jackson.databind.node.ObjectNode)schema.path("fields")).remove("currency");
        source.setSchemaMetadata(objectMapper.writeValueAsString(schema));
        datasourceRepository.saveAndFlush(source);
        var blocked=scoped(nativeConversation(false),1,"增加渠道維度",null);
        assertFalse(blocked.hasNonNull("draft"));
        assertTrue(blocked.path("assistantReply").asText().contains("currency"),blocked.toString());
    }

    @Test
    void nativeRevisionDoesNotOverwriteOutsideEdit() throws Exception {
        var session=nativeConversation(true);
        String id=aiSessionRepository.findById(session).orElseThrow().getCurrentDraftId();
        var edited=draftRepository.findById(id).orElseThrow();
        edited.setRevision(2);
        draftRepository.saveAndFlush(edited);
        mockMvc.perform(post("/api/v1/ai/sessions/"+session+"/turns").header("X-BDP-Environment","default")
                .cookie(ownerCookie).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("message","新增渠道維度","expectedTurnCount",1,
                        "datasourceId",kafkaId,"sinkDatasourceId",hbaseSinkId))))
                .andExpect(status().isConflict());
        var kept=draftRepository.findById(id).orElseThrow();
        assertEquals(2,kept.getRevision());
        assertEquals("DRAFT_REVIEW",kept.getStage());
        assertEquals(1,aiSessionRepository.findById(session).orElseThrow().getTurnCount());
    }

    @Test
    void multiTurnFollowUpsCoverNaturalDayMetricNativeAndBlockUnverifiedWhatIfs() throws Exception {
        MockProviderConfig.HANDLER.set(msgs -> { throw new AssertionError("No provider"); });
        for (String direction : List.of("WITHDRAW", "DEPOSIT")) {
            String dirWord = direction.equals("DEPOSIT") ? "入金" : "出金";
            String session = createSession("zh-TW");
            // Turn 0: initial verified draft
            assertDailyMoney(scoped(session, 0, "按用戶統計最近63天的" + dirWord + "單筆最高金額，逐筆折U", null, true),
                    direction, 63, "MAX", List.of("user_id"), true);
            // Turn 1: natural day edit with 拉成/看看/其餘照舊
            assertDailyMoney(scoped(session, 1, "把天數拉成近48天看看，其餘照舊。", null, true),
                    direction, 48, "MAX", List.of("user_id"), true);
            // Turn 2: natural day edit with polite recalc tail
            assertDailyMoney(scoped(session, 2, "只把时间改成最近7天，可以重算一下吗？", null, true),
                    direction, 7, "MAX", List.of("user_id"), true);
            // Turn 3: exploratory what-if metric edit on verified draft
            assertDailyMoney(scoped(session, 3, "如果改成統計每人的總額，結果是多少？", null, true),
                    direction, 7, "SUM", List.of("user_id"), true);
            // Turn 4: native currency switch with incremental grouping & no FX
            assertDailyMoney(scoped(session, 4, "改以原幣計算且不換算匯率，分組時請在用戶旁加上原幣別。", null, true),
                    direction, 7, "SUM", List.of("user_id", "currency"), false);
            // Turn 5: switch back to USD
            assertDailyMoney(scoped(session, 5, "取消原幣分組，改成逐筆折U", null, true),
                    direction, 7, "SUM", List.of("user_id"), true);
        }

        // Exploratory what-if on a fresh session (no verified draft) MUST clarify, never produce a draft
        var freshWhatIf = scoped(createSession("zh-TW"), 0, "如果改成統計每人的總額，結果是多少？", null, true);
        assertEquals("NEEDS_CLARIFICATION", freshWhatIf.path("status").asText());
        assertFalse(freshWhatIf.hasNonNull("draft"));

        // Specific unsupported-condition diagnostics for exclude & dedup phrasings
        for (var row : List.of(
                List.of("按渠道統計最近58天的提款單筆最高金額，逐筆折U，線下櫃檯渠道的要剔除", "按條件排除交易"),
                List.of("按渠道統計最近58天的提款單筆最高金額，逐筆折U，把電子錢包渠道的排除在外", "按條件排除交易"),
                List.of("按用戶統計最近160天的充值單筆最低金額，逐筆折U，同筆訂單若有重複入帳要去掉重複", "交易去重"),
                List.of("按用戶統計最近160天的充值單筆最低金額，逐筆折U，同一筆交易不要重複計算", "交易去重"))) {
            var res = scoped(createSession("zh-TW"), 0, row.get(0), null, true);
            assertEquals("NEEDS_CLARIFICATION", res.path("status").asText());
            assertFalse(res.hasNonNull("draft"));
            String reply = res.path("assistantReply").asText();
            assertTrue(reply.contains("已識別折算為 USD") && reply.contains(row.get(1)), reply);
            assertFalse(reply.contains("內建規則不支援此組合"), reply);
        }
    }

    private String createSession(String locale) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/ai/sessions").header("X-BDP-Environment", "default")
                        .cookie(ownerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("locale", locale, "sinkDatasourceId", hbaseSinkId))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("sessionId").asText();
    }

    private JsonNode sendTurn(String sessionId, String message, String locale) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/ai/sessions/" + sessionId + "/turns").header("X-BDP-Environment", "default")
                        .cookie(ownerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("message", message, "locale", locale))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsByteArray()).path("data");
    }

    private FeatureLlmProvider.LlmChatResult okResult(String json) {
        return new FeatureLlmProvider.LlmChatResult("mock-llm", "qwen3.5:4b-mock", json, 42L, 120, 80);
    }

    private String intentJson(String action, String reply, List<String> dims, String metric,
                              String amountField, String windowType, int winVal, String winUnit,
                              String bizType, boolean useFx, String fxCode, String targetCcy,
                              String storage, String targetTable, String featureName) {
        Map<String, Object> intent = new LinkedHashMap<>();
        intent.put("sourceDatasourceCode", "kafka_fin_ledger_rt");
        intent.put("sourceTable", "fin_ledger");
        intent.put("dimensions", dims);
        intent.put("metricType", metric);
        intent.put("amountField", amountField);
        intent.put("windowType", windowType);
        intent.put("windowValue", winVal);
        intent.put("windowUnit", winUnit);
        intent.put("filterBizType", bizType);
        intent.put("additionalFilterFields", List.of());
        intent.put("useFxConversion", useFx);
        intent.put("fxLookupCode", fxCode);
        intent.put("targetCurrency", targetCcy);
        intent.put("storageType", storage);
        intent.put("targetTable", targetTable);
        intent.put("featureName", featureName);

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("action", action);
        root.put("assistantReply", reply);
        root.put("clarificationQuestions", List.of());
        root.put("unsupportedConstraints", List.of());
        root.put("intent", intent);
        try {
            return objectMapper.writeValueAsString(root);
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        }
    }
}
