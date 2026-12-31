package com.bdp.feature.ai.service;

import com.bdp.feature.ai.config.AiProperties;
import com.bdp.feature.ai.dto.LlmDialogueOutput;
import com.bdp.feature.ai.skill.FeatureDevSkillRegistry;
import com.bdp.feature.dto.CrossSourceMetadataContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.core.io.DefaultResourceLoader;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TradeHints199Test {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final FeatureDevSkillRegistry.SkillDefinition SKILL = new FeatureDevSkillRegistry(
            new AiProperties(), new DefaultResourceLoader(), JSON).getActiveSkill();
    private final CrossSourceMetadataContext ctx = new CrossSourceMetadataContext();
    private final StructuredIntentValidator validator = new StructuredIntentValidator(JSON);
    private final Map<String,String> fields = new HashMap<>(Map.of("user_id","STRING", "amount","DECIMAL",
            "event_time","BIGINT","biz_type","STRING","currency","STRING","channel","STRING"));

    TradeHints199Test() {
        var src = new CrossSourceMetadataContext.KafkaSourceSchema();
        src.setDatasourceCode("qa_events");
        src.setDatasourceId(22L);
        src.setCandidateDimensions(List.of("user_id","currency","channel"));
        src.setTableSchemas(Map.of("tableName","ledger", "fields",fields));
        ctx.setKafkaSources(List.of(src));
        ctx.setApprovedTargetTables(Map.of("DORIS", List.of("metrics")));
    }

    private static final String BASE = "近5天按用戶統計出金次數";

    private StructuredIntentValidator.ValidationOutcome check(String request, LlmDialogueOutput proposal) {
        return validator.validate(request,"zh-TW",proposal,ctx,SKILL,22L,"DORIS","metrics",45L,true,null,false);
    }

    private LlmDialogueOutput count(String... dimensions) {
        var out = UsdWithdrawalRule.parse(BASE,"zh-TW",ctx,22L,null,true);
        out.getIntent().setDimensions(List.of(dimensions));
        return out;
    }

    @ParameterizedTest @CsvSource(delimiter='|', value={
            "近4小時按用戶統計出金次數，另外按城市拆分|城市",
            BASE+"，還要分國籍|國籍",
            "按用戶統計出金次數，时间範圍待定|統計期間",
            "按用戶統計出金次數，時間還沒有決定|統計期間"})
    void explainTrueGapBeforeTimeOnlyOrGenericFallback(String text, String term) {
        var local=UsdWithdrawalRule.parse(text,"zh-TW",ctx,22L,null,true);
        var outcome=check(text,local);
        assertNull(outcome.validatedIntent());
        String answer=outcome.assistantReply();
        assertTrue(answer.contains(term),answer);
        assertTrue(answer.contains("WITHDRAW") && answer.contains("COUNT") && answer.contains("user_id"),answer);
        if (text.contains("4小時")) assertTrue(answer.contains("UTC 小時"),answer);
        assertNull(check(text,count("user_id")).validatedIntent());
    }

    @Test void omittedGeographyMustNotCompile() {
        assertNull(check(BASE+"，另依國籍",count("user_id")).validatedIntent());
    }
    private void approve(String... columns) {
        for (String key : columns) fields.put(key,"STRING");
        ctx.getKafkaSources().get(0).setCandidateDimensions(List.of(columns));
    }

    @ParameterizedTest @CsvSource(delimiter='|', value={"城市|city","國籍|nationality"})
    void mappingApprovalAndProposedKeyAreSeparate(String name,String field) {
        String message=BASE+"，另外按"+name+"拆分";
        var requested=count("user_id",field);
        fields.put(field,"STRING");
        assertNull(check(message,requested).validatedIntent());
        approve("user_id",field);
        fields.remove(field);
        assertNull(check(message,requested).validatedIntent());
        fields.put(field,"STRING");
        assertNull(check(message,count("user_id")).validatedIntent());
        var accepted=check(message,requested);
        assertEquals("READY_FOR_DRAFT",accepted.status(),accepted.assistantReply());
        assertEquals(List.of("user_id",field),accepted.validatedIntent().getDimensions());
        assertNull(check(BASE+"，不要按"+name+"分組",requested).validatedIntent());
        assertNotNull(check(BASE+"，不要按"+name+"分組",count("user_id")).validatedIntent());
        var filter=check(BASE+"，按"+name+"篩選",requested);
        assertNull(filter.validatedIntent());
        assertTrue(filter.assistantReply().contains("篩選"),filter.assistantReply());
    }

    @Test void requestedGeographyCanBeAddedOrRemovedWithoutDroppingTheOriginalUserKey() {
        approve("user_id","city","nationality");
        var prior=count("user_id").getIntent();
        String edit="另外按城市拆分，還要分國籍";
        var missing=validator.validate(edit,"zh-TW",count("city","nationality"),ctx,SKILL,22L,"DORIS","metrics",45L,true,prior);
        assertNull(missing.validatedIntent());
        var ok=validator.validate(edit,"zh-TW",count("user_id","city","nationality"),ctx,SKILL,22L,"DORIS","metrics",45L,true,prior);
        assertNotNull(ok.validatedIntent(),ok.assistantReply());
        assertEquals(List.of("user_id"),prior.getDimensions());
        var removed=validator.validate("取消按城市拆分","zh-TW",count("user_id","nationality"),ctx,SKILL,22L,"DORIS","metrics",45L,true,ok.validatedIntent());
        assertNotNull(removed.validatedIntent(),removed.assistantReply());
        assertNull(check(BASE+"，按城市及國籍拆分",count("user_id","nationality")).validatedIntent());
    }

    @Test void lookalikeAndAmbiguousGroupKeysDoNotResolveImplicitly() {
        String request=BASE+"，按城市拆分";
        approve("user_id","city_id","cityscape");
        assertNull(check(request,count("user_id","city_id")).validatedIntent());
        approve("user_id","city_id","city");
        assertNotNull(check(request,count("user_id","city")).validatedIntent());
        approve("user_id","city","CITY");
        assertNull(check(request,count("user_id","city")).validatedIntent());
    }

    @ParameterizedTest @ValueSource(strings={"時間窗暫時未確定","周期有待确定","時間跨度未確定","区间待定",
            "時間還未決定","區間之後再選","統計期間還沒定","時段待定","時間還沒有決定","週期还要再定","TIME RANGE is TBD","期間は未定"})
    void deferredPeriodIsNotFilledFromLastTime(String pending) {
        var out=validator.validate("按用戶計算出金次數，"+pending,"zh-TW",count("user_id"),ctx,SKILL,22L,"DORIS","metrics",45L,true,
                count("user_id").getIntent());
        assertNull(out.validatedIntent());
        assertTrue(out.assistantReply().contains("統計期間"),out.assistantReply());
    }

    @ParameterizedTest @ValueSource(strings={"按日統計，渠道還沒有決定","時間範圍已定，結算時間另行通知","費率待定",
            "排除失敗訂單","不用按城市分組","取消按城市拆分","移除國籍維度","不要再分國籍","用戶所在城市由資料源提供",
            "按國家及地區","by citizenship_status","by cityscape","group by city_id","by nationality_ledger","按城市排序","按城市代碼聚合","按國籍ID拆分","取消城市篩選"})
    void noInventedLocationOrPeriodQuestions(String unchanged) {
        assertNull(TradeRequestGaps.review(unchanged,"zh-TW",ctx.getKafkaSources().get(0),null));
    }

    @ParameterizedTest @CsvSource(delimiter='|', value={"還需分國籍，依城市拆分|zh-TW|城市|國籍",
            "按城市和国籍拆分|zh-CN|城市|国籍","GROUP BY CITY and nationality|en|city|nationality",
            "都市と国籍別|ja|都市|国籍"})
    void explainBothUnmappedKeysInOneTurn(String text,String loc,String city,String nationality) {
        var answer=TradeRequestGaps.review(text,loc,ctx.getKafkaSources().get(0),null);
        assertNotNull(answer);
        assertTrue(answer.contains(city) && answer.contains(nationality),answer);
    }

    @ParameterizedTest @ValueSource(strings={"按城市統計","依城市分組","增加城市維度","以城市為粒度","ＧＲＯＵＰ　ＢＹ　ＣＩＴＹ",
            "不再按國籍，按城市分組","按渠道分組，另外按城市拆分","按城市過濾，按城市分組"})
    void noNationalityFromACityOnlyRequest(String text) {
        var answer=TradeRequestGaps.review(text,"zh-TW",ctx.getKafkaSources().get(0),null);
        assertNotNull(answer);
        assertTrue(answer.contains("城市") && !answer.contains("國籍"),answer);
    }

    @Test void addingAGroupDoesNotCancelAnUnsupportedFilter() {
        approve("user_id","city");
        var answer=check(BASE+"，按城市篩選，另外按城市拆分",count("user_id","city"));
        assertNull(answer.validatedIntent());
        assertTrue(answer.assistantReply().contains("篩選"),answer.assistantReply());
        assertNotNull(check(BASE+"，按城市拆分，取消城市篩選",count("user_id","city")).validatedIntent());
    }

    @Test void hugeSyntheticMentionsCannotTruncateTheCancellation() {
        assertTrue(GeographicGrouping.read("按".repeat(30000)).isEmpty());
        String text="按城市"+"按".repeat(30000)+"，移除城市維度";
        assertEquals(GeographicGrouping.Action.REMOVE,GeographicGrouping.read(text).get(GeographicGrouping.CITY));
    }
}
