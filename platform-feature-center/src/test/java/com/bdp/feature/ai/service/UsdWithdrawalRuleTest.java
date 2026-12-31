package com.bdp.feature.ai.service;

import com.bdp.feature.ai.dto.StructuredFeatureIntent;
import com.bdp.feature.dto.CrossSourceMetadataContext;
import com.bdp.feature.dto.CrossSourceMetadataContext.HBaseLookupSchema;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class UsdWithdrawalRuleTest {
    private HBaseLookupSchema lookup(long id, String code, String key, String... columns) {
        var rate = new HBaseLookupSchema();
        rate.setDatasourceId(id);
        rate.setDatasourceCode(code);
        rate.setTableName(code);
        rate.setRowKeyRule(key);
        rate.setQualifiers(List.of(columns));
        return rate;
    }

    private final HBaseLookupSchema rates = lookup(87L, "dim_fx_rate", "currency", "usd_rate");
    private final HBaseLookupSchema profile = lookup(90L, "dim_onchain_token_profile", "token", "liq_weight");
    private static final String FULL = "我需要统计最近3天用户出金的最大折U金额";

    private CrossSourceMetadataContext context(HBaseLookupSchema... lookups) {
        var ctx = new CrossSourceMetadataContext();
        var source = new CrossSourceMetadataContext.KafkaSourceSchema();
        source.setDatasourceCode("ledger");
        source.setDatasourceId(86L);
        source.setTableSchemas(Map.of("tableName","events", "fields",Map.of("user_id","STRING","biz_type","STRING",
                "amount","DECIMAL","currency","STRING","event_time","BIGINT")));
        source.setCandidateDimensions(List.of("user_id","currency"));
        ctx.setKafkaSources(List.of(source));
        ctx.setHbaseLookups(List.of(lookups));
        return ctx;
    }

    @ParameterizedTest @ValueSource(strings={
            FULL, "我需要統計最近3天用戶出金的最大折u金額","近3天按用户统计出金最大金额，先折算为美元，再取最大值",
            "最近三天每個用戶單筆出金折 U 後最大是多少？","最近3天按用户统计最大出金金额（折U）",
            "过去3天每位用户出金的最大折合美元金额","按用戶統計近3日出金折合美元後的最大金額",
            "Maximum withdrawal amount in USD per user over the last 3 days","直近3日間のユーザー別の米ドル換算後の最大出金額"})
    void recognizesEquivalentPhrasingAndIgnoresUnrelatedHistory(String text) {
        var stale = new StructuredFeatureIntent();
        stale.setDimensions(List.of("wallet_address"));
        stale.setWindowType("SLIDING");
        var intent = UsdWithdrawalRule.parse(text, "zh-CN", context(profile,rates),86L,stale,false).getIntent();
        assertNotNull(intent);
        assertEquals("dim_fx_rate",intent.getFxLookupCode());
        assertEquals("USD",intent.getTargetCurrency());
        assertEquals("WITHDRAW",intent.getFilterBizType());
        assertEquals("amount",intent.getAmountField());
        assertEquals("MAX",intent.getMetricType());
        assertEquals(List.of("user_id"),intent.getDimensions());
        assertEquals(3,intent.getWindowValue());
        assertEquals("DAY",intent.getWindowUnit());
    }

    @ParameterizedTest @ValueSource(strings={"僅 USD","仅限BTC","只算成功订单","，排除失败订单","，单笔大于500",
            "，精確滑窗 72 小時","，不要換匯","，改用歐元","，分渠道","，缺匯率當 1","，先取最大再換匯"})
    void neverDropsConstraints(String extra) {
        var out = UsdWithdrawalRule.parse(FULL+extra,"zh-CN",context(rates),86L,null,false);
        assertEquals("CLARIFY",out.getAction());
        assertNull(out.getIntent());
    }

    @ParameterizedTest @ValueSource(strings={"zh-TW", "zh-CN", "en", "ja"})
    void identifiesTheMissingMappingWithoutAskingForKnownTerms(String locale) {
        var ctx = context();
        String request = "最近七天，按 user_id 統計出金折U金額的最大值";
        var rate = UsdWithdrawalRule.parse(request,locale,ctx,86L,null,true);
        assertNull(rate.getIntent());
        String reply = rate.getClarificationQuestions().get(0);
        for (String term : List.of("7","UTC","user_id","WITHDRAW","MAX","currency","usd_rate","HBASE_LOOKUP"))
            assertTrue(reply.contains(term),reply);
        ctx.getKafkaSources().get(0).setTableSchemas(Map.of("fields", Map.of("user_id","STRING","amount","STRING",
                "event_time","BIGINT","biz_type","STRING")));
        var mapping = UsdWithdrawalRule.parse(request,locale,ctx,86L,null,true);
        assertNull(mapping.getIntent());
        String problem = mapping.getClarificationQuestions().get(0);
        assertTrue(problem.contains("currency"));
        assertTrue(problem.contains("amount"));
        assertFalse(problem.contains("event_time"));
    }

    @Test void safeRevisionsAndContradictionsAreDistinct() {
        var ctx = context(rates);
        var first = UsdWithdrawalRule.parse(FULL,"en",ctx,86L,null,true).getIntent();
        for (String edit : List.of("last 12 days", "直近12日間に変更", "改為近12天")) {
            var next=UsdWithdrawalRule.parse(edit,"en",ctx,86L,first,true).getIntent();
            assertEquals(12,next.getWindowValue());
            assertTrue(UsdWithdrawalRule.sameMetric(next));
            assertTrue(next.isUseFxConversion());
        }
        for (String change : List.of("改成入金", "改為總額", "改成折USDT", "改成近3 0天", "只計成功訂單"))
            assertNull(UsdWithdrawalRule.parse(change,"en",ctx,86L,first,true).getIntent());
        ctx.getKafkaSources().get(0).setDatasourceCode("other");
        assertNull(UsdWithdrawalRule.parse("改為近12天","en",ctx,86L,first,true).getIntent());
    }

    @ParameterizedTest @ValueSource(strings={"截至當下", "要含今天", "改为截至当前", "精確72小時",
            "as of now", "last 72 hours", "including today", "今日の現時点まで", "直近72時間"})
    void unsupportedCutoffIsNotAValidWindowEdit(String change) {
        var ctx=context(rates);
        var prior=UsdWithdrawalRule.parse(FULL,"en",ctx,86L,null,false).getIntent();
        for(String request:List.of(change,FULL+"，"+change)){
            var out=UsdWithdrawalRule.parse(request,"en",ctx,86L,request.equals(change)?prior:null,false);
            assertEquals("CLARIFY",out.getAction());
            assertTrue(out.getClarificationQuestions().get(0).contains("latest eligible withdrawal day"));
            assertNull(out.getIntent());
        }
    }

    @ParameterizedTest @ValueSource(strings={"status","order_status","tx_status","state","is_success","success","result_code","order_state"})
    void successSuffixCannotUseAnUnverifiedCodeOnAnOtherwiseCompleteSource(String column) {
        var ctx=context(rates);
        var fields=new java.util.HashMap<String,Object>();
        var source=ctx.getKafkaSources().get(0);
        ((Map<?,?>)source.getTableSchemas().get("fields")).forEach((k,v)->fields.put(k.toString(),v));
        fields.put(column,"INT");
        source.setTableSchemas(Map.of("tableName","events","fields",fields));
        var result=UsdWithdrawalRule.statusReview(FULL+"，只看成功","en",ctx,86L,null,List.of());
        assertEquals("NEEDS_CLARIFICATION",result.status());
        assertNull(result.validatedIntent());
        assertTrue(result.assistantReply().contains("unverified"));
        assertEquals(List.of("USD_WITHDRAWAL_SUCCESS_PENDING:3"),result.validationIssues());
    }

    @Test void successWithoutScopeAndExcludingFailuresNeverOfferARecoveryShortcut(){
        var ctx=context(rates);
        var only=UsdWithdrawalRule.statusReview("只看成功","en",ctx,86L,null,List.of());
        assertEquals(List.of("STATUS_SCOPE_REQUIRED"),only.validationIssues());
        var prior=UsdWithdrawalRule.parse(FULL,"en",ctx,86L,null,true).getIntent();
        for(String text:List.of("排除失敗","status=1","只看成功且大於500","exclude failed")){
            var result=UsdWithdrawalRule.statusReview(text,"en",ctx,86L,prior,List.of());
            assertNull(result.validatedIntent());
            assertFalse(UsdWithdrawalRule.canRefill(FULL,text,prior,result));
        }
    }

    @Test void aColumnNameDoesNotProveItsSuccessCode() {
        var ctx=context(rates);
        var prior=UsdWithdrawalRule.parse(FULL,"en",ctx,86L,null,false).getIntent();
        ctx.getKafkaSources().get(0).setTableSchemas(Map.of("tableName","events",
                "fields",Map.of("status","INT", "order_status","STRING")));
        for(String edit:List.of("只看成功","仅统计成功订单","成功した出金のみ","only successful withdrawals","status=1")){
            var result=UsdWithdrawalRule.statusReview(edit,"en",ctx,86L,prior,List.of());
            assertNull(result.validatedIntent());
            assertTrue(result.assistantReply().contains("unverified"),result.assistantReply());
            assertFalse(result.assistantReply().contains("=1"));
        }
        var missing=UsdWithdrawalRule.statusReview("只看成功","en",context(),86L,prior,List.of());
        assertTrue(missing.assistantReply().contains("usd_rate"));
        var changed=UsdWithdrawalRule.statusReview("只看成功","en",ctx,91L,null,List.of());
        assertFalse(changed.assistantReply().contains("UTC"));
        assertNull(changed.validatedIntent());
        assertNull(UsdWithdrawalRule.statusReview("last 7 days","en",ctx,86L,prior,List.of()));
    }

    @Test void rebindingOnlyRetainsTheBlockAndRechecksNewMappings() {
        var ctx = context(rates);
        var prior = UsdWithdrawalRule.parse(FULL,"en",ctx,86L,null,true).getIntent();
        var pending = UsdWithdrawalRule.statusReview("只看成功","en",ctx,86L,prior,List.of());
        assertTrue(pending.assistantReply().contains("No verifiable status"));
        var changed = context();
        changed.getKafkaSources().get(0).setDatasourceId(91L);
        var issues = UsdWithdrawalRule.withoutStatusScope(pending.validationIssues());
        for (String edit : List.of("last 7 days","state=1","只看成功")) {
            var review = UsdWithdrawalRule.statusReview(edit,"en",changed,91L,null,issues);
            assertEquals(List.of("STATUS_SCOPE_REQUIRED"),review.validationIssues());
            assertFalse(review.assistantReply().contains("UTC"));
            assertNull(review.validatedIntent());
            issues = review.validationIssues();
        }
        var combined = UsdWithdrawalRule.statusReview(FULL+"，只看成功","en",changed,91L,null,issues);
        assertTrue(combined.assistantReply().contains("usd_rate"));
        assertNull(combined.validatedIntent());
        assertNull(UsdWithdrawalRule.statusReview(FULL,"en",changed,91L,null,issues));
        assertEquals("CLARIFY",UsdWithdrawalRule.parse(FULL,"en",changed,91L,null,true).getAction());
    }

    @Test void disallowsAmbiguousOrIneligibleLookups() {
        for(var ctx : List.of(context(), context(profile),context(lookup(90,"token","currency","liq_weight")),
                context(lookup(87,"rates","token","usd_rate")), context(lookup(87,"rates","currency","points","usd_rate")),
                context(rates,lookup(88,"rates","currency","usd_rate")))){
            assertEquals("CLARIFY",UsdWithdrawalRule.parse(FULL,"en",ctx,86L,null,false).getAction());
        }
    }

    @Test void nonConversionRequestsRemainInDialogue() {
        for(String message:List.of("我要最近3天每个用户出金的最大金额，同一用户按币种分别统计",
                "按user_id统计最近30天入金的最大金额，按amount原值比较","近3天按用戶統計出金最大金額")){
            assertNull(UsdWithdrawalRule.parse(message,"zh-CN",context(rates),86L,null,false));
        }
    }

    @Test void dayDigitsAreNeverJoinedAcrossWhitespace() {
        for (String bad : List.of("3 0","3\n0","３　０","3\t0","三 0")) {
            String text = FULL.replace("3", bad);
            assertEquals("CLARIFY", UsdWithdrawalRule.parse(text,"zh-CN",context(rates),86L,null,false).getAction());
            assertNull(UsdWithdrawalRule.completeDays(UsdWithdrawalRule.compact(text)));
        }
        assertEquals(3, UsdWithdrawalRule.parse(FULL.replace("3天"," 3 天"),"zh-CN",context(rates),86L,null,false)
                .getIntent().getWindowValue());
    }

    @Test void explicitEditsRetainTheConfirmedPeriodAndRate() {
        var ctx = context(rates);
        var first=UsdWithdrawalRule.parse(FULL,"zh-TW",ctx,86L,null,false).getIntent();
        var updated=UsdWithdrawalRule.parse("改成近30日","zh-TW",ctx,86L,first,false).getIntent();
        assertEquals(30,updated.getWindowValue());
        assertEquals("dim_fx_rate",updated.getFxLookupCode());
        assertEquals(30,UsdWithdrawalRule.parse("已經明確需要折U了","zh-TW",ctx,86L,updated,false).getIntent().getWindowValue());
        assertEquals("CLARIFY",UsdWithdrawalRule.parse("已經明確需要折U了","zh-TW",ctx,86L,null,false).getAction());
    }
}
