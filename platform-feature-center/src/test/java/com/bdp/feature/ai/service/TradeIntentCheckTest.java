package com.bdp.feature.ai.service;

import com.bdp.feature.ai.config.AiProperties;
import com.bdp.feature.ai.dto.LlmDialogueOutput;
import com.bdp.feature.ai.dto.StructuredFeatureIntent;
import com.bdp.feature.ai.skill.FeatureDevSkillRegistry;
import com.bdp.feature.dto.CrossSourceMetadataContext;
import com.bdp.feature.service.FeatureScriptGeneratorService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.DefaultResourceLoader;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TradeIntentCheckTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final FeatureDevSkillRegistry.SkillDefinition SKILL = new FeatureDevSkillRegistry(
            new AiProperties(), new DefaultResourceLoader(), JSON).getActiveSkill();
    private final CrossSourceMetadataContext ctx = new CrossSourceMetadataContext();
    private final StructuredIntentValidator validator = new StructuredIntentValidator(JSON);
    private final Map<String,String> fields = new HashMap<>(Map.of("user_id","STRING", "amount","DECIMAL",
            "event_time","BIGINT","biz_type","STRING","currency","STRING","channel","STRING"));

    TradeIntentCheckTest() {
        var src = new CrossSourceMetadataContext.KafkaSourceSchema();
        src.setDatasourceCode("qa_events");
        src.setDatasourceId(22L);
        src.setCandidateDimensions(List.of("user_id","currency","channel"));
        src.setTableSchemas(Map.of("tableName","ledger", "fields",fields));
        var fx = new CrossSourceMetadataContext.HBaseLookupSchema();
        fx.setDatasourceId(33L);
        fx.setDatasourceCode("rates");
        fx.setQualifiers(List.of("usd_rate"));
        fx.setRowKeyRule("currency");
        ctx.setKafkaSources(List.of(src));
        ctx.setHbaseLookups(List.of(fx));
        ctx.setApprovedTargetTables(Map.of("DORIS", List.of("metrics")));
    }

    private StructuredFeatureIntent proposal() {
        var i = new StructuredFeatureIntent();
        i.setSourceDatasourceCode("qa_events");
        i.setSourceTable("ledger");
        i.setDimensions(List.of("user_id"));
        i.setWindowType("ROLLING");
        i.setWindowUnit("DAY");
        i.setWindowValue(8);
        i.setFilterBizType("DEPOSIT");
        i.setMetricType("SUM");
        i.setAmountField("amount");
        i.setUseFxConversion(true);
        i.setTargetCurrency("USD");
        i.setFxLookupCode("rates");
        return i;
    }

    private StructuredIntentValidator.ValidationOutcome validate(String text, StructuredFeatureIntent i, StructuredFeatureIntent prev) {
        var out = new LlmDialogueOutput();
        out.setAction("PRODUCE_INTENT");
        out.setIntent(i);
        return validator.validate(text,"zh-TW",out,ctx,SKILL,22L,"DORIS","metrics",45L,true,prev);
    }

    private StructuredFeatureIntent rule(String text) {
        var out = UsdWithdrawalRule.parse(text,"zh-TW",ctx,22L,null,true);
        assertNotNull(out);
        assertEquals("PRODUCE_INTENT",out.getAction(),out.getClarificationQuestions().toString());
        var validation = validate(text,out.getIntent(),null);
        assertEquals("READY_FOR_DRAFT", validation.status(), validation.assistantReply());
        return validation.validatedIntent();
    }

    @ParameterizedTest @ValueSource(strings={"按用戶統計近8日入金折算美元總額", "最近8天每位用户存入金额合计，先折U再统计",
            "按使用者統計過去8天的充值累計金額，先換算 USD 再加總"})
    void fullySpecifiedConvertedDeposits(String message) {
        var i=rule(message);
        assertEquals("SUM",i.getMetricType());
        assertEquals("DEPOSIT",i.getFilterBizType());
        assertEquals(8*86400L,i.getWindowSizeSeconds());
        assertEquals("rates",i.getFxLookupCode());
        assertEquals("USD",i.getTargetCurrency());
        assertEquals(List.of("user_id"),i.getDimensions());
    }

    @Test void countAndNativeGroupsDoNotConvert() {
        var count=rule("近5天按用戶與渠道統計入金筆數");
        assertEquals("COUNT",count.getMetricType());
        assertEquals(List.of("user_id","channel"),count.getDimensions());
        assertFalse(count.isUseFxConversion());
        var min=rule("按用戶和幣種統計近8天存款最小金額，保留原幣");
        assertEquals("MIN",min.getMetricType());
        assertEquals(List.of("user_id","currency"),min.getDimensions());
        assertFalse(min.isUseFxConversion());
    }

    @ParameterizedTest @ValueSource(strings={"只算成功", "，剔除提款", "，精確回推192小時", "，只看 BTC",
            "，單筆超過200", "，先加總再換算", "，按幣種分組", "，不要換匯", "，只計 APP", "，不含今天"})
    void noUnconsumedConditionCanCompile(String tail) {
        var out=UsdWithdrawalRule.parse("按用戶統計近8日入金折算美元總額"+tail,"zh-TW",ctx,22L,null,true);
        assertEquals("CLARIFY",out.getAction());
        assertNull(out.getIntent());
    }

    @ParameterizedTest @ValueSource(strings={"user_id","amount","event_time","biz_type","currency"})
    void candidatesDoNotProveColumnsExist(String missing) {
        fields.remove(missing);
        if (missing.equals("biz_type")) fields.put("tx_type","STRING");
        var result=validate("近8天按用戶算入金折U總額",proposal(),null);
        assertNull(result.validatedIntent());
        assertTrue(result.assistantReply().contains(missing),result.assistantReply());
    }

    @Test void countAlsoNeedsNumericPositiveAmountAndNoFabricatedDimensions() {
        var count=proposal();
        count.setMetricType("COUNT");
        count.setUseFxConversion(false);
        count.setFxLookupCode("");
        count.setTargetCurrency("");
        String message="近8天按用戶算入金次數";
        assertNotNull(validate(message,count,null).validatedIntent());
        fields.put("amount","STRING");
        assertNull(validate(message,count,null).validatedIntent());
        fields.clear();
        assertNull(validate(message,count,null).validatedIntent());
    }

    @ParameterizedTest @ValueSource(strings={"入金折U最小金額","出金折U合計","入金按原幣總額","入金折算美元，按渠道加總",
            "入金筆數","存入最高金額折算美元","入金總額，僅USD","入金折合港幣","入金累計金額只看成功"})
    void modelCannotSubstituteMetricCurrencyGroupingOrDirection(String scope) {
        assertNull(validate("近8日按用戶統計"+scope,proposal(),null).validatedIntent());
    }

    @ParameterizedTest @ValueSource(strings={"改成7日", "改成近4小時", "最近10分鐘", "近9日按用戶統計入金折U總額"})
    void explicitWindowCannotBeLost(String request) {
        assertNull(validate(request,proposal(),proposal()).validatedIntent());
    }

    @Test void depositOrExclusionCannotSilentlyBecomeWithdrawal() {
        var wrong=proposal();
        wrong.setFilterBizType("WITHDRAW");
        for (String request : List.of("近8天按用戶加總入金","改看存款","排除出金","不計提款","只算充值","改成存入"))
            assertNull(validate(request,wrong,proposal()).validatedIntent(),request);
        assertNotNull(validate("不要計出金，近8天按用戶統計入金折U總額",proposal(),null).validatedIntent());
    }

    @Test void windowOnlyChangeKeepsCurrencyAggregationDimensionsAndDirection() {
        var base=proposal();
        var edit=proposal();
        edit.setWindowValue(10);
        String request="改為10天";
        assertNotNull(validate(request,edit,base).validatedIntent());
        edit.setDimensions(List.of("channel"));
        assertNull(validate(request,edit,base).validatedIntent());
        edit.setDimensions(base.getDimensions());
        edit.setFilterBizType("");
        assertNull(validate(request,edit,base).validatedIntent());
        edit.setFilterBizType("DEPOSIT");
        edit.setMetricType("MIN");
        assertNull(validate(request,edit,base).validatedIntent());
        edit.setMetricType("SUM");
        edit.setUseFxConversion(false);
        assertNull(validate(request,edit,base).validatedIntent());
    }

    @Test void addingChannelMustPreserveUserAndPriorWindow() {
        var edit=proposal();
        String request="增加渠道分組";
        edit.setDimensions(List.of("user_id","channel"));
        assertNotNull(validate(request,edit,proposal()).validatedIntent());
        edit.setWindowValue(31);
        assertNull(validate(request,edit,proposal()).validatedIntent());
        edit.setWindowValue(8);
        edit.setDimensions(List.of("channel"));
        assertNull(validate(request,edit,proposal()).validatedIntent());
    }

    private StructuredFeatureIntent nativeWithdrawal(String metric) {
        var i=proposal();
        i.setMetricType(metric);
        i.setFilterBizType("WITHDRAW");
        i.setWindowUnit("HOUR");
        i.setWindowValue(3);
        i.setUseFxConversion(false);
        i.setTargetCurrency("");
        i.setFxLookupCode("");
        i.setDimensions(List.of("user_id","channel","currency"));
        return i;
    }

    @ParameterizedTest @ValueSource(strings={
            "我要看提現，口徑是金額最大值，原幣分組，不換匯，粒度是每個人的各個渠道，時間取近3小時。",
            "近3小时每个用户按渠道和币种分别统计提现最高金额，不换汇",
            "Maximum withdrawal by user, channel and currency over 3 hours, no conversion",
            "直近3時間、ユーザー別・チャネル別・通貨別の最大出金額。換算しない"})
    void nativeGroupingMustSurviveIntoBothScripts(String message) {
        var i=nativeWithdrawal("MAX");
        i.setDimensions(List.of("user_id","channel"));
        var lost=validate(message,i,null);
        assertNull(lost.validatedIntent());
        assertTrue(lost.assistantReply().contains("currency"),lost.assistantReply());
        assertNull(validate(message,nativeWithdrawal("MAX"),null).validatedIntent());
        var confirmed=validate(message+"，接受 UTC 小時分桶",nativeWithdrawal("MAX"),null);
        assertEquals("READY_FOR_DRAFT",confirmed.status(),confirmed.assistantReply());
        var accepted=confirmed.validatedIntent();
        accepted.setSinkDatasourceId(45L);
        var compiler=new FeatureScriptGeneratorService();
        var bundle=compiler.compileFromStructuredIntent(accepted,ctx,confirmed.resolvedKafka(),
                confirmed.resolvedLookup(),new FeatureScriptGeneratorService.AiTraceabilityMeta("fixture","synthetic","test","a",1));
        assertEquals(List.of("user_id","channel","currency"),bundle.summary().getDimensions());
        assertTrue(bundle.lookupDatasourceIds().isEmpty());
        assertTrue(bundle.groovyScript().contains("missingDimension(row.getString('currency'))"));
        assertTrue(bundle.pythonScript().contains("currency"));
        var converted=nativeWithdrawal("MAX");
        converted.setUseFxConversion(true);
        converted.setTargetCurrency("USD");
        converted.setFxLookupCode("rates");
        assertNull(validate(message,converted,null).validatedIntent());
    }

    @Test void nativeChannelDepositsNeedCurrencyEvenWithoutAUserKey() {
        var candidate=proposal();
        candidate.setMetricType("MIN");
        candidate.setWindowValue(30);
        candidate.setUseFxConversion(false);
        candidate.setTargetCurrency("");
        candidate.setFxLookupCode("");
        String message="入金、原幣分組不換匯、粒度渠道、30天最小金額";
        candidate.setDimensions(List.of("channel"));
        assertNull(validate(message,candidate,null).validatedIntent());
        candidate.setDimensions(List.of("channel","currency"));
        var accepted=validate(message,candidate,null);
        assertEquals("READY_FOR_DRAFT",accepted.status(),accepted.assistantReply());
        accepted.validatedIntent().setSinkDatasourceId(45L);
        var bundle=new FeatureScriptGeneratorService().compileFromStructuredIntent(accepted.validatedIntent(),
                ctx,accepted.resolvedKafka(),accepted.resolvedLookup(),
                new FeatureScriptGeneratorService.AiTraceabilityMeta("fixture","synthetic","test","a",1));
        assertEquals(List.of("channel","currency"),bundle.summary().getDimensions());
        assertTrue(bundle.lookupDatasourceIds().isEmpty());
        assertEquals("MIN",bundle.summary().getMetricType());
    }

    @Test void groupSeparateAndCombinedCountsWithoutFx() {
        var count=nativeWithdrawal("COUNT");
        String byCurrency="近3小時按用戶、渠道、幣別統計出金筆數，接受 UTC 小時分桶";
        String combined="近3小時按用戶、渠道統計出金筆數，不分幣別，接受 UTC 小時分桶";
        assertNotNull(validate(byCurrency,count,null).validatedIntent());
        assertNull(validate(combined,count,null).validatedIntent());
        count.setDimensions(List.of("user_id","channel"));
        assertNotNull(validate(combined,count,null).validatedIntent());
        assertNull(validate(byCurrency,count,null).validatedIntent());
        assertNull(validate(byCurrency+"，但不分幣別",count,null).validatedIntent());
        assertNull(validate("出金筆數，折算USD",count,null).validatedIntent());
    }

    @ParameterizedTest @ValueSource(strings={
            "Count withdrawals by user and channel over 3 hours, do not group by currency",
            "ユーザー別、チャネル別、直近3時間の出金件数。通貨別にしない",
            "近3小时按用户、渠道统计提现次数，不要按币种分组"})
    void explicitlyCombinedCountsMustNotBeSplit(String text) {
        var intent = nativeWithdrawal("COUNT");
        assertNull(validate(text,intent,null).validatedIntent());
        intent.setDimensions(List.of("user_id","channel"));
        var accepted = validate(text+"，接受 UTC 小時分桶",intent,null);
        assertEquals("READY_FOR_DRAFT",accepted.status(),accepted.assistantReply());
    }

    @Test void changeConversionWithoutDroppingCurrencyOrWindow() {
        var previous = proposal();
        var revision = proposal();
        revision.setUseFxConversion(false);
        revision.setTargetCurrency("");
        revision.setFxLookupCode("");
        String request = "改成按原幣分組，不折U，其他不變";
        assertNull(validate(request,revision,previous).validatedIntent());
        revision.setDimensions(List.of("user_id","currency"));
        assertNotNull(validate(request,revision,previous).validatedIntent());
        revision.setWindowValue(9);
        assertNull(validate(request,revision,previous).validatedIntent());
    }

    @Test void englishDurationDoesNotHideAThreshold() {
        assertNull(validate("Maximum withdrawal by user, channel and currency over 3 hours, amount over 75",
                nativeWithdrawal("MAX"),null).validatedIntent());
    }

    @Test void directionChangeWithNativeGroupingAndContradictoryFx() {
        var i=nativeWithdrawal("MAX");
        var edit=nativeWithdrawal("MAX");
        edit.setFilterBizType("DEPOSIT");
        assertNotNull(validate("改成存款，其他不變",edit,i).validatedIntent());
        assertNull(validate("改成存款，其他不變",i,i).validatedIntent());
        assertNull(validate("改為原幣不換匯但先折算 USD",edit,edit).validatedIntent());
        fields.remove("currency");
        assertNull(validate("改成存款，其他不變",edit,i).validatedIntent());
    }
    @ParameterizedTest @ValueSource(strings={"近48個小時","近48小時","過去 48 个小时","48h","過去2880分鐘","48 hours","48時間"})
    void elapsedHoursCannotBecomeDays(String period) {
        var i=proposal();
        i.setDimensions(List.of("user_id","channel"));
        i.setWindowUnit("HOUR");
        i.setWindowValue(48);
        String message=period+" 入金，幫我把總金額按每個人的各個渠道列出來，金額都折算成美元";
        for (var unit:List.of("HOUR","DAY","MINUTE")) {
            i.setWindowUnit(unit);
            i.setWindowValue(unit.equals("HOUR")?48:unit.equals("DAY")?2:2880);
            var result=validate(message,i,null);
            assertNull(result.validatedIntent());
            assertEquals("NEEDS_CLARIFICATION",result.status());
            assertTrue(result.assistantReply().contains("UTC"),result.assistantReply());
        }
    }

    @ParameterizedTest @ValueSource(strings={"1分鐘","24小時","72小時","90分鐘","120分鐘","25個小時","36h","49 hours","1440min","60分鐘"})
    void editsRequireActualBucketReview(String period) {
        var i=proposal();
        i.setWindowUnit(period.contains("分") || period.contains("min") ? "MINUTE" : "HOUR");
        i.setWindowValue(Integer.valueOf(period.replaceAll("[^0-9]","")));
        for (String suffix: List.of("", "，不接受 UTC 小時分桶","，嚴格滑窗，接受 UTC 小時分桶")) {
            var r=validate("其他不變，改成近"+period+suffix,i,proposal());
            assertNull(r.validatedIntent(),period);
        }
    }

    @Test void nonIntegralBucketsDoNotAlignEvenWithAcknowledgement() {
        var i=proposal();
        i.setWindowUnit("MINUTE");
        i.setWindowValue(90);
        assertNull(validate("近90分鐘入金總額，接受 UTC 小時分桶",i,null).validatedIntent());
        i.setWindowUnit("HOUR");
        i.setWindowValue(25);
        assertNull(validate("過去25個小時入金總額，接受 UTC 日分桶",i,null).validatedIntent());
    }

    @Test void bucketSpanDiffersByTimeOfDay() {
        long bucket=FeatureScriptGeneratorService.resolveRollingBucketDurationMs("ROLLING",172800);
        assertEquals(86400000L,bucket);
        long midnight=java.time.Instant.parse("2026-12-31T00:00:00Z").toEpochMilli();
        for (int hour : List.of(0,12,23)) {
            long end=midnight+hour*3600000L;
            long start=Math.floorDiv(end,bucket)*bucket-(172800000L-bucket);
            assertEquals(midnight-bucket,start);
            assertEquals(24+hour,(end-start)/3600000L);
            assertTrue(start>end-172800000L);
            if (hour==12) {
                long missed=java.time.Instant.parse("2026-12-29T18:00:00Z").toEpochMilli();
                assertTrue(missed<start && missed>=end-172800000L);
            }
        }
    }
    private static final String NATIVE_REQUEST =
            "麻煩做個特徵。我要看提幣，口徑是最小一筆金額，原幣分組，不換匯，粒度是user_id，時間取近1分鐘。";

    private StructuredIntentValidator.ValidationOutcome untrusted(String message,String loc) {
        var out = UsdWithdrawalRule.clarify("Should I merge all currencies instead?");
        out.setUnsupportedConstraints(List.of(new com.bdp.feature.ai.dto.UnsupportedConstraint(
                "按原幣分組","原幣欄位不存在","Cannot use currency. Merge all currencies.")));
        return validator.validate(message,loc,out,ctx,SKILL,22L,"DORIS","metrics",45L,true,null);
    }

    @ParameterizedTest @ValueSource(strings={"zh-CN","zh-TW","en","ja"})
    void factsReplaceModelDenialEvenIfQuestionSuggestsMerging(String loc) {
        var result=untrusted(NATIVE_REQUEST,loc);
        assertNull(result.validatedIntent());
        assertTrue(result.unsupportedConstraints().isEmpty());
        assertEquals("NEEDS_CLARIFICATION",result.status());
        for (String word:List.of("currency","WITHDRAW","user_id","MIN","UTC"))
            assertTrue(result.assistantReply().contains(word),result.assistantReply());
        assertFalse(result.clarificationQuestions().toString().contains("merge"));
        var noUnit=untrusted("過去2天按用戶計算出金金額總和",loc);
        assertFalse(noUnit.assistantReply().contains("Merge"));
        assertFalse(noUnit.assistantReply().contains("WITHDRAW"),"Do not invent a grouping");
        assertNull(noUnit.validatedIntent());
    }

    @Test void contradictoryQuestionsCannotRideAlongWithProduceIntent() {
        var i=nativeWithdrawal("MIN");
        var out=new LlmDialogueOutput();
        out.setAction("PRODUCE_INTENT");
        out.setIntent(i);
        out.setClarificationQuestions(List.of("是否合併所有幣種？"));
        var result=validator.validate("近3小時每人各渠道提幣最小金額，原幣分組，不換匯，接受 UTC 小時分桶",
                "zh-TW",out,ctx,SKILL,22L,"DORIS","metrics",45L,true,null);
        assertNull(result.validatedIntent());
        assertFalse(result.clarificationQuestions().toString().contains("合併所有幣種"));
        assertTrue(result.assistantReply().contains("來源支援"));
    }

    @Test void missingColumnAndMissingApprovalAreDifferent() {
        ctx.getKafkaSources().get(0).setCandidateDimensions(List.of("user_id"));
        var noDim=untrusted(NATIVE_REQUEST,"en");
        assertTrue(noDim.assistantReply().contains("not approved"),noDim.assistantReply());
        assertNull(noDim.validatedIntent());
        fields.remove("currency");
        var absent=untrusted(NATIVE_REQUEST,"en");
        assertTrue(absent.assistantReply().contains("not mapped"),absent.assistantReply());
        assertNull(absent.validatedIntent());
    }

    @Test void modelMustNotAskForAlreadySpecifiedGroupingOrReverseWithdrawal() {
        var i = nativeWithdrawal("MIN");
        i.setWindowValue(1);
        i.setWindowUnit("MINUTE");
        i.setDimensions(List.of("user_id"));
        String message=NATIVE_REQUEST+"，接受 UTC 分鐘分桶";
        var merged=validate(message,i,null);
        assertNull(merged.validatedIntent());
        assertFalse(merged.assistantReply().contains("是否要按"),merged.assistantReply());
        i.setDimensions(List.of("user_id","currency"));
        i.setFilterBizType("DEPOSIT");
        assertNull(validate(message,i,null).validatedIntent());
        i.setFilterBizType("WITHDRAW");
        var accepted=validate(message,i,null);
        assertNotNull(accepted.validatedIntent(),accepted.assistantReply());
        assertEquals("MIN",accepted.validatedIntent().getMetricType());
        assertFalse(accepted.validatedIntent().isUseFxConversion());
        assertEquals(60L,accepted.validatedIntent().getWindowSizeSeconds());
    }

    @Test void cancellationIsNotConsentToCombineAndSingleCoinIsNotGrouping() {
        var fx=proposal();
        String text="原幣分組，取消折算，其他不變";
        assertNull(validate(text,fx,proposal()).validatedIntent());
        var one=untrusted("入金最小金額，只算 BTC，按原幣分組","zh-TW");
        assertTrue(one.assistantReply().contains("BTC"));
        assertFalse(one.assistantReply().contains("是否改為"));
        assertNull(one.validatedIntent());
        var combined=untrusted("近2天按用戶合併所有幣種統計出金筆數，不分幣別","zh-TW");
        assertNull(combined.validatedIntent());
        assertFalse(combined.assistantReply().contains("按原幣分組"));
    }
}
