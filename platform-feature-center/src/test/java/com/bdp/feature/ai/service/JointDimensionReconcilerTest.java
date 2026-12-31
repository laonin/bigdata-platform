package com.bdp.feature.ai.service;

import com.bdp.feature.ai.config.AiProperties;
import com.bdp.feature.ai.dto.LlmDialogueOutput;
import com.bdp.feature.ai.dto.StructuredFeatureIntent;
import com.bdp.feature.ai.skill.FeatureDevSkillRegistry;
import com.bdp.feature.dto.CrossSourceMetadataContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.DefaultResourceLoader;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class JointDimensionReconcilerTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final FeatureDevSkillRegistry.SkillDefinition SKILL = new FeatureDevSkillRegistry(
            new AiProperties(), new DefaultResourceLoader(), JSON).getActiveSkill();

    private CrossSourceMetadataContext ctx;
    private StructuredIntentValidator validator;

    private static final String POS_7_PROMPT =
            "業務分析需求 #7：麻煩幫我在風控特徵庫建立一個實時指標，針對過去滾動 14 天內的充值入金流水，"
                    + "按照每位客戶與各個渠道聯合維度計算金額方差，不做匯率折算、請額外加上按幣種(currency)分組保留原幣。";

    @BeforeEach
    void setup() {
        validator = new StructuredIntentValidator(JSON);
        ctx = new CrossSourceMetadataContext();

        var kafka = new CrossSourceMetadataContext.KafkaSourceSchema();
        kafka.setDatasourceId(10L);
        kafka.setDatasourceCode("kafka_fin_ledger_rt");
        kafka.setCandidateDimensions(List.of("user_id", "channel", "currency"));
        kafka.setVersion(1);
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("user_id", "STRING");
        fields.put("channel", "STRING");
        fields.put("currency", "STRING");
        fields.put("amount", "DECIMAL");
        fields.put("biz_type", "STRING");
        fields.put("event_time", "BIGINT");
        kafka.setTableSchemas(Map.of("tableName", "fin_ledger", "fields", fields));

        var fx = new CrossSourceMetadataContext.HBaseLookupSchema();
        fx.setDatasourceId(20L);
        fx.setDatasourceCode("dim_fx_rate");
        fx.setTableName("dim_fx_rate");
        fx.setColumnFamily("cf");
        fx.setRowKeyRule("${currency}");
        fx.setQualifiers(List.of("usd_rate"));
        fx.setVersion(1);

        ctx.setKafkaSources(List.of(kafka));
        ctx.setHbaseLookups(List.of(fx));
        ctx.setApprovedTargetTables(Map.of("HBASE", List.of("bdp_rt_feature_store")));
    }

    private LlmDialogueOutput produceIntent(List<String> dims, String metric, boolean fx) {
        var intent = new StructuredFeatureIntent();
        intent.setSourceDatasourceCode("kafka_fin_ledger_rt");
        intent.setSourceTable("fin_ledger");
        intent.setDimensions(dims);
        intent.setMetricType(metric);
        intent.setAmountField("amount");
        intent.setWindowType("ROLLING");
        intent.setWindowValue(14);
        intent.setWindowUnit("DAY");
        intent.setFilterBizType("DEPOSIT");
        intent.setUseFxConversion(fx);
        intent.setFxLookupCode(fx ? "dim_fx_rate" : "");
        intent.setTargetCurrency(fx ? "USD" : "");
        intent.setFeatureName("pos7_variance_feature");

        var out = new LlmDialogueOutput();
        out.setAction("PRODUCE_INTENT");
        out.setAssistantReply("已解析意圖");
        out.setIntent(intent);
        return out;
    }

    @Test
    void skillVersionRemains120AndIncludes3DimGuidance() {
        assertEquals("1.2.0", SKILL.skillVersion());
        assertEquals("bdp-feature-dev@1.2.0", SKILL.qualifiedVersion());
        assertTrue(SKILL.systemPrompt().contains("\"user_id\", \"channel\", \"currency\""));
        assertTrue(SKILL.systemPrompt().contains("VARIANCE"));
    }

    @Test
    void pos7RecoversDroppedChannelIn3DimJointGrouping() {
        // Simulate qwen3.5:9b dropping the middle dimension "channel"
        var llmOut = produceIntent(List.of("user_id", "currency"), "VARIANCE", false);
        JointDimensionReconciler.reconcile(POS_7_PROMPT, llmOut, ctx, 10L);

        assertEquals(List.of("user_id", "channel", "currency"), llmOut.getIntent().getDimensions());

        var outcome = validator.validate(POS_7_PROMPT, "zh-TW", llmOut, ctx, SKILL,
                10L, "HBASE", "bdp_rt_feature_store", 30L, true, null, false);
        assertEquals("READY_FOR_DRAFT", outcome.status(), outcome.assistantReply());
        assertNotNull(outcome.validatedIntent());
        assertEquals(List.of("user_id", "channel", "currency"), outcome.validatedIntent().getDimensions());
        assertEquals("VARIANCE", outcome.validatedIntent().getMetricType());
        assertEquals("DEPOSIT", outcome.validatedIntent().getFilterBizType());
        assertEquals(14 * 86400L, outcome.validatedIntent().getWindowSizeSeconds());
        assertFalse(outcome.validatedIntent().isUseFxConversion());
    }

    @Test
    void pos7RecoversDroppedUserIdWhenCustomerNounUsed() {
        // Simulate qwen3.5:9b dropping "user_id" when prompt uses "每位客戶"
        var llmOut = produceIntent(List.of("channel", "currency"), "VARIANCE", false);
        JointDimensionReconciler.reconcile(POS_7_PROMPT, llmOut, ctx, 10L);

        assertEquals(List.of("user_id", "channel", "currency"), llmOut.getIntent().getDimensions());

        var outcome = validator.validate(POS_7_PROMPT, "zh-TW", llmOut, ctx, SKILL,
                10L, "HBASE", "bdp_rt_feature_store", 30L, true, null, false);
        assertEquals("READY_FOR_DRAFT", outcome.status(), outcome.assistantReply());
        assertEquals(List.of("user_id", "channel", "currency"), outcome.validatedIntent().getDimensions());
    }

    @Test
    void recoversDroppedChannelIn2DimFxRequest() {
        String prompt = "針對過去滾動 14 天內的充值入金流水，按照每位帳號與通道聯合維度計算金額標準差，逐筆折算 USD";
        var llmOut = produceIntent(List.of("user_id"), "STDDEV", true);
        JointDimensionReconciler.reconcile(prompt, llmOut, ctx, 10L);

        assertEquals(List.of("user_id", "channel"), llmOut.getIntent().getDimensions());

        var outcome = validator.validate(prompt, "zh-TW", llmOut, ctx, SKILL,
                10L, "HBASE", "bdp_rt_feature_store", 30L, true, null, false);
        assertEquals("READY_FOR_DRAFT", outcome.status(), outcome.assistantReply());
        assertEquals(List.of("user_id", "channel"), outcome.validatedIntent().getDimensions());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "過去 14 天充值入金流水，按用戶與幣種計算金額方差，不按渠道分組，保留原幣",
            "過去 14 天充值入金流水，按用戶與幣種計算金額方差，不要按渠道，保留原幣",
            "過去 14 天充值入金流水，按用戶與幣種計算金額方差，不分渠道，保留原幣",
            "過去 14 天充值入金流水，按用戶與幣種計算金額方差，取消渠道維度，保留原幣",
            "14 days deposit variance by user and currency without channel, native currency"
    })
    void neverAutoAddsNegatedChannelDimension(String prompt) {
        var llmOut = produceIntent(List.of("user_id", "currency"), "VARIANCE", false);
        JointDimensionReconciler.reconcile(prompt, llmOut, ctx, 10L);

        assertEquals(List.of("user_id", "currency"), llmOut.getIntent().getDimensions(),
                "Negated channel must never be auto-filled for: " + prompt);
    }

    @Test
    void neverAutoAddsNegatedUserDimension() {
        String prompt = "過去 14 天充值入金流水，按渠道與幣種計算金額方差，不按用戶，保留原幣";
        var llmOut = produceIntent(List.of("channel", "currency"), "VARIANCE", false);
        JointDimensionReconciler.reconcile(prompt, llmOut, ctx, 10L);

        assertEquals(List.of("channel", "currency"), llmOut.getIntent().getDimensions());
    }

    @Test
    void neverAutoAddsCurrencyWhenModelDroppedCurrency() {
        // Guardrail: currency omission on native-currency requests MUST remain blocked by validator
        var llmOut = produceIntent(List.of("user_id", "channel"), "VARIANCE", false);
        JointDimensionReconciler.reconcile(POS_7_PROMPT, llmOut, ctx, 10L);

        assertEquals(List.of("user_id", "channel"), llmOut.getIntent().getDimensions());
        var outcome = validator.validate(POS_7_PROMPT, "zh-TW", llmOut, ctx, SKILL,
                10L, "HBASE", "bdp_rt_feature_store", 30L, true, null, false);
        assertEquals("NEEDS_CLARIFICATION", outcome.status());
        assertNull(outcome.validatedIntent());
    }

    @Test
    void neverBypassesUnsupportedDimensionsLikeCityOrChannelValueFilter() {
        String geoPrompt = "過去 14 天充值入金流水，按城市與渠道統計金額方差，折算 USD";
        var geoOut = produceIntent(List.of("channel"), "VARIANCE", true);
        JointDimensionReconciler.reconcile(geoPrompt, geoOut, ctx, 10L);
        var geoChecked = validator.validate(geoPrompt, "zh-TW", geoOut, ctx, SKILL,
                10L, "HBASE", "bdp_rt_feature_store", 30L, true, null, false);
        assertEquals("NEEDS_CLARIFICATION", geoChecked.status());
        assertNull(geoChecked.validatedIntent());

        String filterPrompt = "過去 14 天充值入金流水，按用戶計算只算 APP 渠道的金額方差，折算 USD";
        var filterOut = produceIntent(List.of("user_id"), "VARIANCE", true);
        JointDimensionReconciler.reconcile(filterPrompt, filterOut, ctx, 10L);
        assertEquals(List.of("user_id"), filterOut.getIntent().getDimensions());
        var filterChecked = validator.validate(filterPrompt, "zh-TW", filterOut, ctx, SKILL,
                10L, "HBASE", "bdp_rt_feature_store", 30L, true, null, false);
        assertEquals("NEEDS_CLARIFICATION", filterChecked.status());
        assertNull(filterChecked.validatedIntent());
    }

    @Test
    void neverAutoAddsChannelWhenUnapprovedInSchema() {
        ctx.getKafkaSources().get(0).setCandidateDimensions(List.of("user_id", "currency"));
        var llmOut = produceIntent(List.of("user_id", "currency"), "VARIANCE", false);
        JointDimensionReconciler.reconcile(POS_7_PROMPT, llmOut, ctx, 10L);
        assertEquals(List.of("user_id", "currency"), llmOut.getIntent().getDimensions());
    }
}
