package com.bdp.feature.ai.service;

import com.bdp.feature.ai.dto.StructuredFeatureIntent;
import com.bdp.feature.dto.CrossSourceMetadataContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TradeClarificationTest {
    private final CrossSourceMetadataContext ctx = new CrossSourceMetadataContext();

    TradeClarificationTest() {
        var source = new CrossSourceMetadataContext.KafkaSourceSchema();
        source.setDatasourceId(11L);
        source.setDatasourceCode("events");
        source.setTableSchemas(Map.of("tableName","ledger","fields",Map.of("user_id","STRING","currency","STRING",
                "amount","DECIMAL","biz_type","STRING","event_time","BIGINT")));
        source.setCandidateDimensions(List.of("user_id","currency"));
        ctx.setKafkaSources(List.of(source));
        var rates = new CrossSourceMetadataContext.HBaseLookupSchema();
        rates.setDatasourceCode("rates");
        rates.setRowKeyRule("currency");
        rates.setQualifiers(List.of("usd_rate"));
        ctx.setHbaseLookups(List.of(rates));
    }

    private StructuredFeatureIntent prior() {
        return UsdWithdrawalRule.parse("近5天按用戶統計出金最大折U金額","zh-TW",ctx,11L,null,true).getIntent();
    }

    private String clarification(String message, String locale, StructuredFeatureIntent previous) {
        var out = UsdWithdrawalRule.parse(message,locale,ctx,11L,previous,true);
        assertNotNull(out);
        assertEquals("CLARIFY",out.getAction());
        assertNull(out.getIntent());
        return out.getClarificationQuestions().get(0);
    }

    @ParameterizedTest @ValueSource(strings={"近37小時入金金額合計，先換算USD", "排除出金，只看存款，精確滾動48小時，原幣不折算",
            "最近72小时存入金额折Ｕ后取最大值", "只算充值，截止現在", "近45分鐘入金按人計數", "别算提现，按用户查存入近32小时"})
    void depositTimeLimitDoesNotSuggestWithdrawalEvenAfterAWithdrawal(String message) {
        for (var old : new StructuredFeatureIntent[]{null, prior()}) {
            String reply = clarification(message,"zh-TW",old);
            assertFalse(reply.contains("出金"),reply);
            assertTrue(reply.contains("入金"),reply);
            assertTrue(reply.contains("小時") || reply.contains("截止") || reply.contains("分鐘"),reply);
        }
    }

    @ParameterizedTest @ValueSource(strings={"zh-CN","zh-TW","en","ja"})
    void localizedDirectionAndNoReverseAdvice(String locale) {
        String reply = clarification("deposit amount in USD over the last 53 hours",locale,null);
        assertTrue(reply.contains("入金") || reply.contains("deposit"),reply);
        assertFalse(reply.contains("withdraw") || reply.contains("出金"),reply);
    }

    @Test void discardedHistoryIsNotACutoffAndChannelIsNotDropped() {
        for (String prefix : List.of("", "原先想看全部歷史，現在作廢。")) {
            String reply = clarification(prefix+"近14天看存入最大金額，按使用者和渠道統計，折算美元","zh-TW",prior());
            assertFalse(reply.contains("截止") || reply.contains("出金"),reply);
            assertTrue(reply.contains("14") && reply.contains("入金") && reply.contains("渠道"),reply);
        }
    }

    @Test void negativeDirectionDoesNotImplyItsOpposite() {
        String reply = clarification("不要統計出金，截止現在", "zh-TW",prior());
        assertFalse(reply.contains("入金") || reply.contains("合格出金日"),reply);
        assertTrue(reply.contains("交易類型"),reply);
        assertTrue(clarification("改成入金，保留原幣不折算","zh-TW",prior()).contains("原幣"));
        assertTrue(clarification("近四天入金折EUR","zh-TW",null).contains("USD"));
    }

    @Test void newDirectionDoesNotReuseAWithdrawalStatusExplanation() {
        var old = prior();
        for (var issues : List.of(List.<String>of(), List.of("USD_WITHDRAWAL_SUCCESS_PENDING:5"))) {
            var result = UsdWithdrawalRule.statusReview("改看成功入金","en",ctx,11L,old,issues);
            assertNotNull(result);
            assertFalse(result.assistantReply().contains("withdrawal"),result.assistantReply());
            assertTrue(result.assistantReply().contains("status"));
            assertNull(result.validatedIntent());
            assertEquals(List.of("STATUS_SCOPE_REQUIRED"),result.validationIssues());
        }
    }

    @Test void cutoffRemainsBlockedForAnExplicitWithdrawalAndModelRoute() {
        assertTrue(clarification("截至目前的提款金額","en",null).contains("latest eligible withdrawal day"));
        assertEquals("CLARIFY",UsdWithdrawalRule.parse("截止現在的充值金額","en",ctx,11L,null,false).getAction());
        assertNull(UsdWithdrawalRule.parse("按用户核对近5日入金原币金额","zh-CN",ctx,11L,null,false));
    }
    @ParameterizedTest @ValueSource(strings={
            "不用统计入金。这次麻煩做个特征。我要看提現，口徑是最大一笔金额，金额都折算成美元，粒度是每个人的各个渠道，时间取过去120分鍾。",
            "排除存款，按每個人的各個渠道算最近120分鐘提款最高金額，折算USD",
            "近120分钟按用户、渠道统计出金最大金额，折成美元，不用算入金"})
    void correctionKeepsPositiveDirectionAndOnlyQueriesTime(String text) {
        for (var loc:List.of("zh-TW","zh-CN","ja","en")) {
            for (boolean local:List.of(true,false)) {
                var result=UsdWithdrawalRule.parse(text,loc,ctx,11L,null,local);
                assertEquals("CLARIFY",result.getAction());
                assertNull(result.getIntent());
                String reply=result.getClarificationQuestions().get(0);
                for(String token:List.of("WITHDRAW","MAX","USD","user_id","channel","UTC","120"))
                    assertTrue(reply.contains(token),reply);
                assertFalse(reply.contains("DEPOSIT")||reply.contains("入金"),reply);
            }
        }
    }

    @Test void contrastDoesNotInventDirectionOrReverseNegation() {
        assertEquals(TradeScope.Direction.DEPOSIT,TradeScope.read("不用計算提款,改成入金").direction());
        assertEquals(TradeScope.Direction.AMBIGUOUS,TradeScope.read("不要計算入金").direction());
        assertEquals(TradeScope.Direction.AMBIGUOUS,TradeScope.read("提款和充值").direction());
        var reply=clarification("不要統計入金，近120分鐘按用戶提現最大金額，不折美元","zh-TW",null);
        assertTrue(reply.contains("原幣"),reply);
        assertFalse(reply.contains("USD"),reply);
    }

}
