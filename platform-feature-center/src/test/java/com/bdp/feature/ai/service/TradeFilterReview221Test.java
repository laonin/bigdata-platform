package com.bdp.feature.ai.service;

import com.bdp.feature.ai.config.AiProperties;
import com.bdp.feature.ai.dto.UnsupportedConstraint;
import com.bdp.feature.ai.skill.FeatureDevSkillRegistry;
import com.bdp.feature.dto.CrossSourceMetadataContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.core.io.DefaultResourceLoader;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TradeFilterReview221Test {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final FeatureDevSkillRegistry.SkillDefinition SKILL = new FeatureDevSkillRegistry(
            new AiProperties(), new DefaultResourceLoader(), JSON).getActiveSkill();
    private static final String BASE = "按用戶統計最近8天的出金總金額，逐筆折U";
    private final StructuredIntentValidator validator = new StructuredIntentValidator(JSON);
    private final CrossSourceMetadataContext ctx = new CrossSourceMetadataContext();

    TradeFilterReview221Test() {
        var source = new CrossSourceMetadataContext.KafkaSourceSchema();
        source.setDatasourceId(11L);
        source.setDatasourceCode("qa");
        source.setCandidateDimensions(List.of("user_id", "currency"));
        source.setTableSchemas(Map.of("tableName", "events", "fields", Map.of("user_id", "STRING",
                "currency", "STRING", "event_time", "BIGINT", "biz_type", "STRING", "amount", "DECIMAL")));
        var rates = new CrossSourceMetadataContext.HBaseLookupSchema();
        rates.setDatasourceId(12L);
        rates.setDatasourceCode("fx");
        rates.setTableName("fx");
        rates.setColumnFamily("data");
        rates.setQualifiers(List.of("usd_rate"));
        rates.setRowKeyRule("currency");
        ctx.setKafkaSources(List.of(source));
        ctx.setHbaseLookups(List.of(rates));
        ctx.setApprovedTargetTables(Map.of("DORIS", List.of("metrics")));
    }

    @ParameterizedTest
    @CsvSource(delimiter='|', value={
            "排除原始結算幣別非英鎊的所有交易|INPUT_CURRENCY",
            "剔除结算币种并非港币的流水|INPUT_CURRENCY",
            "只保留轉為美元後超過189的交易|AFTER_FX",
            "转换成 USD 之后每笔需超过 25|AFTER_FX",
            "限定原始金额大于561且原以港币结算的交易|INPUT_CURRENCY BEFORE_FX",
            "原本用歐元結算且原額需達三千|INPUT_CURRENCY BEFORE_FX",
            "原先以 GBP 结算，原始金额超过50且转成美元后小于200|INPUT_CURRENCY BEFORE_FX AFTER_FX"})
    void keepsEveryFilterEvenIfProposalOmitsIt(String clause, String expected) {
        var clean = UsdWithdrawalRule.parse(BASE, "zh-TW", ctx, 11L, null, true);
        assertNotNull(validator.validate(BASE, "zh-TW", clean, ctx, SKILL, 11L, "DORIS", "metrics").validatedIntent());
        String text = BASE + "，" + clause;
        var local = UsdWithdrawalRule.parse(text, "zh-TW", ctx, 11L, null, true);
        for (var proposal : List.of(clean, local)) {
            var out = validator.validate(text, "zh-TW", proposal, ctx, SKILL, 11L, "DORIS", "metrics");
            assertEquals("NEEDS_CLARIFICATION", out.status());
            assertNull(out.validatedIntent());
            var reasons = out.unsupportedConstraints().stream()
                    .map(UnsupportedConstraint::getMissingFieldOrCapability).toList();
            var currencyConditions=reasons.stream().filter(key->key.endsWith("_FX")||key.equals("INPUT_CURRENCY")).toList();
            assertEquals(List.of(expected.split(" ")),currencyConditions,out.assistantReply());
            assertTrue(out.assistantReply().contains("已識別折算為 USD"), out.assistantReply());
            assertFalse(out.assistantReply().contains("改為換算"));
        }
    }

    @Test void unconvertedAmountThresholdDoesNotCancelTheExplicitTarget() {
        for (var loc : List.of("zh-TW","zh-CN","en","ja")) {
            for (var predicate : List.of("未換算金額超過208","未折算的金额至少35","未换算单笔金额小于100")) {
                var condition = predicate+"且原結算幣別是歐元者";
                var review = TradeFilterReview.read(UsdWithdrawalRule.compact(BASE+"，僅納入"+condition), loc);
                assertTrue(review.message().contains("USD"), review.message());
                assertTrue(review.constraints().stream().anyMatch(c->"BEFORE_FX".equals(c.getMissingFieldOrCapability())));
                assertTrue(review.constraints().stream().anyMatch(c->"INPUT_CURRENCY".equals(c.getMissingFieldOrCapability())));
                for (var override : List.of("取消換算","未換算成美元","不再折U","改為換算成英鎊","轉為USDT","未換算金額")) {
                    var denied = TradeFilterReview.read(UsdWithdrawalRule.compact(BASE+"，"+condition+"，"+override),loc);
                    assertFalse(denied.message().contains("USD"),override);
                }
                assertFalse(TradeFilterReview.read(UsdWithdrawalRule.compact(condition),loc).message().contains("USD"));
            }
        }
    }

    @Test void recognizesConversionWithoutAssertingANegatedOrDifferentTarget() {
        for (var loc : List.of("zh-TW", "zh-CN", "en", "ja")) {
            var review = TradeFilterReview.read("轉為美元後每筆金額超過300", loc);
            assertNotNull(review);
            assertTrue(review.message().contains("USD"));
            for (var phrase : List.of("不要轉為美元", "無需轉換成美元", "取消轉成美元", "轉為USDT", "不折U",
                    "逐筆折U，改為換算成英鎊", "逐笔折U，取消转成美元")) {
                var denied = TradeFilterReview.read(UsdWithdrawalRule.compact(phrase+"，原以日圓結算"), loc);
                assertNotNull(denied);
                assertFalse(denied.message().contains("USD"), denied.message());
            }
        }
    }

    @Test void trueTargetsAndGroupingDoNotBecomeSourceFilters() {
        for (var clause : List.of("折算成英鎊","轉換為日圓","改以港幣結算","按原幣分組","轉帳後超過100",
                "原始結算幣別分組","轉為美元後按用戶加總","轉成美元後按原始金額排名")) {
            assertNull(TradeFilterReview.read(clause,"zh-TW"), clause);
        }
        var text = "按用戶統計最近8天的出金總金額，換算為英鎊";
        var result = validator.validate(text,"zh-TW", UsdWithdrawalRule.parse(text,"zh-TW",ctx,11L,null,true),
                ctx,SKILL,11L,"DORIS","metrics");
        assertNull(result.validatedIntent());
        assertTrue(result.assistantReply().contains("英鎊"));
        assertFalse(result.assistantReply().contains("來源幣別"));
    }
}
