package com.bdp.server;

import com.bdp.common.domain.DatasourceType;
import com.bdp.datasource.dto.DatasourceRequest;
import com.bdp.datasource.repository.BdpDatasourceRepository;
import com.bdp.datasource.service.DatasourceService;
import com.bdp.feature.ai.config.AiProperties;
import com.bdp.feature.ai.provider.FeatureLlmProvider;
import com.bdp.feature.repository.BdpFeatureAiSessionRepository;
import com.bdp.feature.repository.BdpFeatureAiTurnRepository;
import com.bdp.feature.repository.BdpFeatureDraftRepository;
import com.bdp.feature.repository.BdpFeatureKnowledgeRepository;
import com.bdp.feature.repository.BdpFeatureMetaRepository;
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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * R231 verification suite for:
 * 1. 3-dimension joint grouping reconciliation (pos-7: user_id + channel + currency) + negative guards.
 * 2. Acceptance #14: Ambiguous multi-FX qualifiers, removed/invalidated dimensions after datasource update,
 *    and datasource/sink/lookup schema drift invalidating prior model consent (HTTP 412).
 */
@SpringBootTest(properties = {
        "bdp.ai.provider=r231-mock-llm",
        "bdp.ai.session.max-turns=10"
})
@AutoConfigureMockMvc
@ActiveProfiles("h2")
class SchemaDriftAndLookupConsentTest extends FeatureTestAssets {

    @TestConfiguration
    static class R231MockProviderConfig {
        static final AtomicReference<java.util.function.Function<List<FeatureLlmProvider.LlmMessage>, FeatureLlmProvider.LlmChatResult>> HANDLER =
                new AtomicReference<>();
        static volatile boolean local = true;

        @Bean
        FeatureLlmProvider r231MockLlmProvider() {
            return new FeatureLlmProvider() {
                @Override
                public String providerId() { return "r231-mock-llm"; }

                @Override
                public String modelName() { return "qwen3.5:9b-mock"; }

                @Override
                public boolean isLocalOnly() { return local; }

                @Override
                public LlmProviderStatus checkStatus() {
                    return new LlmProviderStatus(true, true, true, local,
                            providerId(), modelName(), "http://127.0.0.1:11434", "R231 mock ready");
                }

                @Override
                public LlmChatResult chatStructured(List<LlmMessage> messages, Map<String, Object> jsonSchema) {
                    var fn = HANDLER.get();
                    if (fn == null) {
                        throw new AssertionError("Mock LLM handler was not configured");
                    }
                    return fn.apply(messages);
                }
            };
        }
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private DatasourceService datasourceService;
    @Autowired private BdpDatasourceRepository datasourceRepository;
    @Autowired private BdpFeatureMetaRepository featureMetaRepository;
    @Autowired private BdpFeatureAiSessionRepository aiSessionRepository;
    @Autowired private BdpFeatureAiTurnRepository aiTurnRepository;
    @Autowired private BdpFeatureDraftRepository draftRepository;
    @Autowired private BdpFeatureKnowledgeRepository knowledgeRepository;
    @Autowired private AiProperties aiProperties;

    private Cookie ownerCookie;
    private Long kafkaId;
    private Long fxLookupId;
    private Long secondKafkaId;

    @BeforeEach
    void setupFixtures() {
        R231MockProviderConfig.local = true;
        R231MockProviderConfig.HANDLER.set(null);
        aiProperties.setProvider("r231-mock-llm");
        ownerCookie = new Cookie("BDP_AI_OWNER", "R231ConsentOwnerCookie_1234567890abcdef");
        aiTurnRepository.deleteAll();
        aiSessionRepository.deleteAll();
        draftRepository.deleteAll();
        knowledgeRepository.deleteAll();
        featureMetaRepository.deleteAll();
        datasourceRepository.deleteAll();

        DatasourceRequest kafka = new DatasourceRequest();
        kafka.setDatasourceCode("kafka_fin_ledger_rt");
        kafka.setDatasourceName("Real-Time Financial Ledger Kafka");
        kafka.setDatasourceType(DatasourceType.KAFKA);
        kafka.setEventFormat("flat-json");
        kafka.setDiscriminatorField("table_name");
        kafka.setConnectionConfig(Map.of("bootstrapServers", "127.0.0.1:9092", "topic", "bdp_fin_ledger_rt"));
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("user_id", "STRING");
        fields.put("channel", "STRING");
        fields.put("currency", "STRING");
        fields.put("amount", "DECIMAL");
        fields.put("biz_type", "STRING");
        fields.put("event_time", "BIGINT");
        kafka.setSchemaMetadata(Map.of("tableName", "fin_ledger", "fields", fields));
        kafka.setCandidateDimensions(List.of("user_id", "channel", "currency"));
        kafka.setVerifyConnectivity(false);
        kafkaId = datasourceService.create(kafka).getId();

        DatasourceRequest kafka2 = new DatasourceRequest();
        kafka2.setDatasourceCode("kafka_fin_ledger_alt");
        kafka2.setDatasourceName("Alternate Financial Ledger Kafka");
        kafka2.setDatasourceType(DatasourceType.KAFKA);
        kafka2.setEventFormat("flat-json");
        kafka2.setDiscriminatorField("table_name");
        kafka2.setConnectionConfig(Map.of("bootstrapServers", "127.0.0.1:9092", "topic", "bdp_fin_ledger_alt"));
        kafka2.setSchemaMetadata(Map.of("tableName", "fin_ledger", "fields", fields));
        kafka2.setCandidateDimensions(List.of("user_id", "currency"));
        kafka2.setVerifyConnectivity(false);
        secondKafkaId = datasourceService.create(kafka2).getId();

        DatasourceRequest doris = new DatasourceRequest();
        doris.setDatasourceCode("doris_demo_fin_ledger");
        doris.setDatasourceName("Doris Offline Ledger");
        doris.setDatasourceType(DatasourceType.DORIS);
        doris.setConnectionConfig(Map.of("host", "127.0.0.1", "queryPort", 9030, "database", "bdp_demo", "table", "fin_ledger"));
        doris.setSchemaMetadata(Map.of("tableName", "fin_ledger"));
        doris.setVerifyConnectivity(true);
        offlineId = datasourceService.create(doris).getId();

        DatasourceRequest hbaseSink = new DatasourceRequest();
        hbaseSink.setDatasourceCode("hbase_rt_feature_store");
        hbaseSink.setDatasourceName("HBase Feature Store");
        hbaseSink.setDatasourceType(DatasourceType.HBASE_SINK);
        hbaseSink.setConnectionConfig(Map.of("zkQuorum", "127.0.0.1", "zkPort", 2181, "tableName", "bdp_rt_feature_store"));
        hbaseSink.setSchemaMetadata(Map.of("tableName", "bdp_rt_feature_store", "columnFamily", "cf"));
        hbaseSink.setVerifyConnectivity(false);
        hbaseSinkId = datasourceService.create(hbaseSink).getId();

        DatasourceRequest fx = new DatasourceRequest();
        fx.setDatasourceCode("dim_fx_rate");
        fx.setDatasourceName("HBase FX Lookup");
        fx.setDatasourceType(DatasourceType.HBASE_LOOKUP);
        fx.setConnectionConfig(Map.of("zkQuorum", "127.0.0.1", "zkPort", 2181, "tableName", "dim_fx_rate", "cacheTtlSeconds", 60));
        fx.setSchemaMetadata(Map.of("tableName", "dim_fx_rate", "rowKeyRule", "${currency}",
                "columnFamily", "cf", "qualifiers", List.of("usd_rate")));
        fx.setVerifyConnectivity(false);
        fxLookupId = datasourceService.create(fx).getId();
    }

    @Test
    void pos7ThreeDimJointGroupingReconcilesDroppedMiddleDimensionAndBlocksNegatedCounterexample() throws Exception {
        String pos7 = "業務分析需求 #7：麻煩幫我在風控特徵庫建立一個實時指標，針對過去滾動 14 天內的充值入金流水，"
                + "按照每位客戶與各個渠道聯合維度計算金額方差，不做匯率折算、請額外加上按幣種(currency)分組保留原幣。";

        // 1. Model omits middle dimension "channel" -> reconciled to ["user_id", "channel", "currency"]
        String sid = createSession();
        R231MockProviderConfig.HANDLER.set(msgs -> okResult(intentJson(
                List.of("user_id", "currency"), "VARIANCE", "ROLLING", 14, "DAY", "DEPOSIT", false, "", "")));

        JsonNode turn = sendTurn(sid, pos7, 0, null);
        assertEquals("READY_FOR_DRAFT", turn.path("status").asText(), turn.toString());
        assertEquals(List.of("user_id", "channel", "currency"),
                objectMapper.convertValue(turn.at("/structuredIntent/dimensions"), List.class));
        assertEquals("VARIANCE", turn.at("/compiledDraftRequest/metricType").asText());
        assertEquals("DEPOSIT", turn.at("/compiledDraftRequest/filterTypeValue").asText());
        assertEquals(14 * 86400L, turn.at("/compiledDraftRequest/windowSizeSeconds").asLong());
        assertTrue(turn.at("/compiledDraftRequest/lookupDatasourceIds").isEmpty());
        String groovy = turn.at("/draft/groovyScript").asText();
        assertTrue(groovy.contains("user_id") && groovy.contains("channel") && groovy.contains("currency"));

        // 2. Model omits "user_id" when prompt says "每位客戶" -> also reconciled to all 3 dims
        String sid2 = createSession();
        R231MockProviderConfig.HANDLER.set(msgs -> okResult(intentJson(
                List.of("channel", "currency"), "VARIANCE", "ROLLING", 14, "DAY", "DEPOSIT", false, "", "")));
        JsonNode turn2 = sendTurn(sid2, pos7, 0, null);
        assertEquals("READY_FOR_DRAFT", turn2.path("status").asText(), turn2.toString());
        assertEquals(List.of("user_id", "channel", "currency"),
                objectMapper.convertValue(turn2.at("/structuredIntent/dimensions"), List.class));

        // 3. Negative counterexample: "不按渠道" must NOT add channel
        String sid3 = createSession();
        R231MockProviderConfig.HANDLER.set(msgs -> okResult(intentJson(
                List.of("user_id", "currency"), "VARIANCE", "ROLLING", 14, "DAY", "DEPOSIT", false, "", "")));
        String negated = "針對過去滾動 14 天內的充值入金流水，按每位客戶與幣種計算金額方差，不按渠道分組，保留原幣。";
        JsonNode turn3 = sendTurn(sid3, negated, 0, null);
        assertEquals("READY_FOR_DRAFT", turn3.path("status").asText(), turn3.toString());
        assertEquals(List.of("user_id", "currency"),
                objectMapper.convertValue(turn3.at("/structuredIntent/dimensions"), List.class));

        // 4. Unsupported dimension counterexample: "按城市與渠道" stays blocked
        String sid4 = createSession();
        R231MockProviderConfig.HANDLER.set(msgs -> okResult(intentJson(
                List.of("channel"), "VARIANCE", "ROLLING", 14, "DAY", "DEPOSIT", true, "dim_fx_rate", "USD")));
        JsonNode turn4 = sendTurn(sid4, "過去 14 天充值入金流水按城市與渠道折算 USD 計算金額方差", 0, null);
        assertEquals("NEEDS_CLARIFICATION", turn4.path("status").asText());
        assertFalse(turn4.hasNonNull("draft"));
    }

    @Test
    void ambiguousMultiFxQualifiersRequireExplicitSelection() throws Exception {
        // Update HBASE_LOOKUP to expose two numeric rate qualifiers (ambiguous FX candidates)
        var lookupEntity = datasourceRepository.findById(fxLookupId).orElseThrow();
        lookupEntity.setSchemaMetadata(objectMapper.writeValueAsString(Map.of(
                "tableName", "dim_fx_rate",
                "rowKeyRule", "${currency}",
                "columnFamily", "cf",
                "qualifiers", List.of("usd_rate", "eur_rate")
        )));
        lookupEntity.setVersion(lookupEntity.getVersion() + 1);
        datasourceRepository.saveAndFlush(lookupEntity);

        // 1. Manual draft without explicit fxQualifier must fail with 400 FX_QUALIFIER_REQUIRED
        Map<String, Object> draftReq = new LinkedHashMap<>();
        draftReq.put("prompt", "按用戶計算近7天出金折算 USD 總金額");
        draftReq.put("datasourceId", kafkaId);
        draftReq.put("sinkDatasourceId", hbaseSinkId);
        draftReq.put("dimensions", List.of("user_id"));
        draftReq.put("lookupDatasourceIds", List.of(fxLookupId));
        draftReq.put("metricType", "SUM");
        draftReq.put("windowType", "ROLLING");
        draftReq.put("windowSizeSeconds", 7 * 86400L);

        MvcResult blocked = mockMvc.perform(post("/api/v1/features/draft")
                        .header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(draftReq)))
                .andExpect(status().isBadRequest())
                .andReturn();
        JsonNode err = objectMapper.readTree(blocked.getResponse().getContentAsByteArray());
        assertEquals("FX_QUALIFIER_REQUIRED", err.path("code").asText());

        // 2. Providing explicit fxQualifier succeeds
        draftReq.put("fxQualifier", "usd_rate");
        MvcResult ok = mockMvc.perform(post("/api/v1/features/draft")
                        .header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(draftReq)))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode draftJson = objectMapper.readTree(ok.getResponse().getContentAsByteArray()).path("data");
        assertEquals("usd_rate", draftJson.at("/coreLogicSummary/fxQualifier").asText());
    }

    @Test
    void removedDimensionAfterDatasourceUpdateIsRejectedUntilReselected() throws Exception {
        // 1. Create a valid draft with ["user_id", "channel"]
        Map<String, Object> draftReq = new LinkedHashMap<>();
        draftReq.put("prompt", "按用戶與渠道統計近7天出金總額");
        draftReq.put("datasourceId", kafkaId);
        draftReq.put("sinkDatasourceId", hbaseSinkId);
        draftReq.put("dimensions", List.of("user_id", "channel"));
        draftReq.put("metricType", "SUM");
        draftReq.put("windowType", "ROLLING");
        draftReq.put("windowSizeSeconds", 7 * 86400L);

        MvcResult created = mockMvc.perform(post("/api/v1/features/draft")
                        .header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(draftReq)))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode draft = objectMapper.readTree(created.getResponse().getContentAsByteArray()).path("data");
        String draftId = draft.path("draftId").asText();
        int revision = draft.path("revision").asInt();

        // 2. Simulate schema drift: remove "channel" from Kafka candidateDimensions and bump version
        var kafkaEntity = datasourceRepository.findById(kafkaId).orElseThrow();
        kafkaEntity.setCandidateDimensions(objectMapper.writeValueAsString(List.of("user_id", "currency")));
        kafkaEntity.setVersion(kafkaEntity.getVersion() + 1);
        datasourceRepository.saveAndFlush(kafkaEntity);

        // 3. Confirming the existing draft referencing invalidated "channel" must be rejected (409 DIMENSION_INVALIDATED)
        MvcResult confirmBlocked = mockMvc.perform(post("/api/v1/features/draft/" + draftId + "/confirm")
                        .header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "expectedRevision", revision,
                                "confirmedBy", "qa-engineer",
                                "dryRunBackfill", true))))
                .andExpect(status().isConflict())
                .andReturn();
        assertEquals("DIMENSION_INVALIDATED",
                objectMapper.readTree(confirmBlocked.getResponse().getContentAsByteArray()).path("code").asText());

        // 4. Creating a new draft still requesting invalidated "channel" must be rejected (400 INVALID_DIMENSION)
        MvcResult createBlocked = mockMvc.perform(post("/api/v1/features/draft")
                        .header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(draftReq)))
                .andExpect(status().isBadRequest())
                .andReturn();
        assertEquals("INVALID_DIMENSION",
                objectMapper.readTree(createBlocked.getResponse().getContentAsByteArray()).path("code").asText());

        // 5. Re-selecting valid dimensions ["user_id"] succeeds
        draftReq.put("dimensions", List.of("user_id"));
        mockMvc.perform(post("/api/v1/features/draft")
                        .header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(draftReq)))
                .andExpect(status().isOk());
    }

    @Test
    void schemaDriftOrSourceOrLookupSwitchInvalidatesModelConsentWith412() throws Exception {
        R231MockProviderConfig.local = false;
        AtomicInteger llmCalls = new AtomicInteger();
        R231MockProviderConfig.HANDLER.set(msgs -> {
            llmCalls.incrementAndGet();
            return okResult(intentJson(List.of("user_id", "currency"), "VARIANCE",
                    "ROLLING", 14, "DAY", "DEPOSIT", false, "", ""));
        });

        String sid = createSession();
        long envId = datasourceRepository.findById(kafkaId).orElseThrow().getEnvironmentId();
        int kafkaVer = datasourceRepository.findById(kafkaId).orElseThrow().getVersion();
        int sinkVer = datasourceRepository.findById(hbaseSinkId).orElseThrow().getVersion();
        int lookupVer = datasourceRepository.findById(fxLookupId).orElseThrow().getVersion();

        Map<String, Object> consent = new LinkedHashMap<>();
        consent.put("confirmed", true);
        consent.put("environmentId", envId);
        consent.put("optVersion", 0);
        consent.put("providerId", "r231-mock-llm");
        consent.put("modelName", "qwen3.5:9b-mock");
        consent.put("destination", "UNKNOWN");
        consent.put("sessionId", sid);
        consent.put("turnCount", 0);
        consent.put("datasourceId", kafkaId);
        consent.put("sinkDatasourceId", hbaseSinkId);
        consent.put("datasourceVersion", kafkaVer);
        consent.put("sinkDatasourceVersion", sinkVer);
        consent.put("lookupDatasourceId", fxLookupId);
        consent.put("lookupDatasourceVersion", lookupVer);

        String prompt = "針對過去滾動 14 天內的充值入金流水，按照每位客戶與幣種計算金額方差，保留原幣";

        // 1. Advance Kafka datasource version (schema drift) -> stale consent rejected with 412, 0 LLM calls
        var kafkaEntity = datasourceRepository.findById(kafkaId).orElseThrow();
        kafkaEntity.setVersion(kafkaVer + 1);
        datasourceRepository.saveAndFlush(kafkaEntity);
        assertTurnStatus(sid, prompt, 0, kafkaId, consent, 412);
        assertEquals(0, llmCalls.get());

        // Refresh datasourceVersion in consent, then advance sink version -> 412, 0 LLM calls
        consent.put("datasourceVersion", kafkaVer + 1);
        var sinkEntity = datasourceRepository.findById(hbaseSinkId).orElseThrow();
        sinkEntity.setVersion(sinkVer + 1);
        datasourceRepository.saveAndFlush(sinkEntity);
        assertTurnStatus(sid, prompt, 0, kafkaId, consent, 412);
        assertEquals(0, llmCalls.get());

        // Refresh sinkDatasourceVersion in consent, then advance HBase lookup version -> 412, 0 LLM calls
        consent.put("sinkDatasourceVersion", sinkVer + 1);
        var lookupEntity = datasourceRepository.findById(fxLookupId).orElseThrow();
        lookupEntity.setVersion(lookupVer + 1);
        datasourceRepository.saveAndFlush(lookupEntity);
        assertTurnStatus(sid, prompt, 0, kafkaId, consent, 412);
        assertEquals(0, llmCalls.get());

        // Refresh lookupDatasourceVersion, then switch source datasource to secondKafkaId -> 412, 0 LLM calls
        consent.put("lookupDatasourceVersion", lookupVer + 1);
        assertTurnStatus(sid, prompt, 0, secondKafkaId, consent, 412);
        assertEquals(0, llmCalls.get());

        // 2. Re-confirmed consent with current versions and matching datasource succeeds!
        JsonNode ok = sendTurn(sid, prompt, 0, consent);
        assertEquals("READY_FOR_DRAFT", ok.path("status").asText(), ok.toString());
        assertEquals(1, llmCalls.get());
    }

    private String createSession() throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/ai/sessions")
                        .header("X-BDP-Environment", "default")
                        .cookie(ownerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "datasourceId", kafkaId,
                                "sinkDatasourceId", hbaseSinkId,
                                "locale", "zh-TW"))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsByteArray())
                .path("data").path("sessionId").asText();
    }

    private JsonNode sendTurn(String sessionId, String message, int expectedTurnCount, Map<String, Object> consent) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", message);
        body.put("datasourceId", kafkaId);
        body.put("sinkDatasourceId", hbaseSinkId);
        body.put("expectedTurnCount", expectedTurnCount);
        body.put("locale", "zh-TW");
        if (consent != null) {
            body.put("modelConsent", consent);
        }
        MvcResult res = mockMvc.perform(post("/api/v1/ai/sessions/" + sessionId + "/turns")
                        .header("X-BDP-Environment", "default")
                        .cookie(ownerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsByteArray()).path("data");
    }

    private void assertTurnStatus(String sessionId, String message, int expectedTurnCount,
                                  Long dsId, Map<String, Object> consent, int expectedHttpStatus) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", message);
        body.put("datasourceId", dsId);
        body.put("sinkDatasourceId", hbaseSinkId);
        body.put("expectedTurnCount", expectedTurnCount);
        body.put("locale", "zh-TW");
        body.put("modelConsent", consent);
        MvcResult res = mockMvc.perform(post("/api/v1/ai/sessions/" + sessionId + "/turns")
                        .header("X-BDP-Environment", "default")
                        .cookie(ownerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().is(expectedHttpStatus))
                .andReturn();
        assertEquals("AI_MODEL_ROUTE_CHANGED",
                objectMapper.readTree(res.getResponse().getContentAsByteArray()).path("code").asText());
    }

    private FeatureLlmProvider.LlmChatResult okResult(String rawJson) {
        return new FeatureLlmProvider.LlmChatResult("r231-mock-llm", "qwen3.5:9b-mock", rawJson, 12L, 100, 60);
    }

    private String intentJson(List<String> dims, String metric, String windowType, int windowVal, String windowUnit,
                              String bizType, boolean useFx, String fxCode, String targetCcy) {
        try {
            Map<String, Object> intent = new LinkedHashMap<>();
            intent.put("sourceDatasourceCode", "kafka_fin_ledger_rt");
            intent.put("sourceTable", "fin_ledger");
            intent.put("dimensions", dims);
            intent.put("metricType", metric);
            intent.put("amountField", "amount");
            intent.put("windowType", windowType);
            intent.put("windowValue", windowVal);
            intent.put("windowUnit", windowUnit);
            intent.put("filterBizType", bizType);
            intent.put("additionalFilterFields", List.of());
            intent.put("useFxConversion", useFx);
            intent.put("fxLookupCode", fxCode);
            intent.put("targetCurrency", targetCcy);
            intent.put("featureName", "r231_feature");

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("action", "PRODUCE_INTENT");
            payload.put("assistantReply", "已解析特徵需求");
            payload.put("clarificationQuestions", List.of());
            payload.put("unsupportedConstraints", List.of());
            payload.put("intent", intent);
            return objectMapper.writeValueAsString(payload);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
