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
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.core.io.DefaultResourceLoader;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TradeReview188Test {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final FeatureDevSkillRegistry.SkillDefinition SKILL = new FeatureDevSkillRegistry(
            new AiProperties(), new DefaultResourceLoader(), JSON).getActiveSkill();
    private final CrossSourceMetadataContext ctx = new CrossSourceMetadataContext();
    private final StructuredIntentValidator validator = new StructuredIntentValidator(JSON);
    private final Map<String,String> fields = new HashMap<>(Map.of("user_id","STRING", "amount","DECIMAL",
            "event_time","BIGINT","biz_type","STRING","currency","STRING","channel","STRING"));

    TradeReview188Test() {
        var src = new CrossSourceMetadataContext.KafkaSourceSchema();
        src.setDatasourceCode("qa_events");
        src.setDatasourceId(22L);
        src.setCandidateDimensions(List.of("user_id","currency","channel"));
        src.setTableSchemas(Map.of("tableName","ledger", "fields",fields));
        var fx = new CrossSourceMetadataContext.HBaseLookupSchema();
        fx.setDatasourceId(33L);
        fx.setDatasourceCode("rates");
        fx.setTableName("rates");
        fx.setColumnFamily("data");
        fx.setQualifiers(List.of("usd_rate"));
        fx.setRowKeyRule("currency");
        ctx.setKafkaSources(List.of(src));
        ctx.setHbaseLookups(List.of(fx));
        ctx.setApprovedTargetTables(Map.of("DORIS", List.of("metrics")));
    }

    private static final String STATUS = "往前滾動4小时 充值，帮我把单笔最高金额按用户列出來，先换算 USD 再统计，僅保留已完成交易";
    private static final String CHANNEL = "按渠道代碼统计近5日的提現最大一笔金额，逐笔折U";

    private StructuredIntentValidator.ValidationOutcome review(String text, String loc, LlmDialogueOutput out, StructuredFeatureIntent previous) {
        return validator.validate(text,loc,out,ctx,SKILL,22L,"DORIS","metrics",45L,true,previous,true);
    }

    @Test void explicitCurrencyKeysPreserveAmountUnitsAndRequireApproval() {
        for (String group:List.of("用戶和幣種","用户与原币","channel和币别","使用者及currency")) {
            for (int days:List.of(2,7,15,63,365)) {
                String text="按"+group+"分組統計最近"+days+"天的出金單筆最高金額，按原幣計算，不折算";
                var out=UsdWithdrawalRule.parse(text,"zh-TW",ctx,22L,null,true);
                var result=review(text,"zh-TW",out,null);
                assertEquals("READY_FOR_DRAFT",result.status(),text+" "+result.assistantReply());
                var intent=result.validatedIntent();
                assertEquals(List.of(group.startsWith("channel")?"channel":"user_id","currency"),intent.getDimensions());
                assertEquals("WITHDRAW",intent.getFilterBizType());
                assertEquals("MAX",intent.getMetricType());
                assertEquals(days,intent.getWindowValue());
                assertFalse(intent.isUseFxConversion());
            }
        }
        String daily="按用戶和幣種分組統計近8天的出金總額，按原幣計算，不折算";
        var out=UsdWithdrawalRule.parse(daily,"zh-TW",ctx,22L,null,true);
        for (String extra:List.of("只算美元","只看成功","合併所有幣別","取消幣種分組","逐筆折U","只限渠道7")) {
            assertNull(DailyTradeRule.parse(UsdWithdrawalRule.compact(daily+"，"+extra),"zh-TW",ctx,22L,true));
        }
        ctx.getKafkaSources().get(0).setCandidateDimensions(List.of("user_id","channel"));
        assertNotEquals("READY_FOR_DRAFT",review(daily,"zh-TW",out,null).status());
        fields.remove("currency");
        assertNotEquals("READY_FOR_DRAFT",review(daily,"zh-TW",out,null).status());
    }

    @Test void completionAndTimeMustBothBeExplained() {
        var response=UsdWithdrawalRule.parse(STATUS,"zh-TW",ctx,22L,null,false);
        assertNotNull(response);
        var checked=review(STATUS,"zh-TW",response,null);
        assertEquals("NEEDS_CLARIFICATION",checked.status());
        assertNull(checked.validatedIntent());
        for (String required : List.of("完成","來源缺少","狀態","UTC 小時","MAX","DEPOSIT","USD","user_id"))
            assertTrue(checked.assistantReply().contains(required),checked.assistantReply());
    }

    @ParameterizedTest
    @CsvSource(delimiter='|', value={
            CHANNEL + "|channel|5|WITHDRAW|MAX",
            "按渠道统计最近21日的提款金额最大值，逐笔折U|channel|21|WITHDRAW|MAX",
            "以用户ID为单位，近365天的金额最大值是多少？交易限提款，逐笔折U。|user_id|365|WITHDRAW|MAX",
            "以渠道為單位，最近2天的金額最低值，交易僅限充值，逐筆換算美元|channel|2|DEPOSIT|MIN",
            "近12日按channel統計入金單筆最高金額，先折算USD再統計|channel|12|DEPOSIT|MAX",
            "依渠道代碼計算過去3日出金折U總額|channel|3|WITHDRAW|SUM"})
    void actualCompiledDimensions(String text, String dim, int days, String direction, String metric) {
        if (dim.equals("channel")) {
            fields.remove("user_id");
            ctx.getKafkaSources().get(0).setCandidateDimensions(List.of("channel"));
        }
        for (boolean rulesOnly : List.of(false,true)) {
            var out=UsdWithdrawalRule.parse(text,"zh-TW",ctx,22L,null,rulesOnly);
            assertNotNull(out);
            assertEquals("PRODUCE_INTENT",out.getAction(),out.getClarificationQuestions().toString());
            var result=review(text,"zh-TW",out,null);
            assertEquals("READY_FOR_DRAFT",result.status(),result.assistantReply());
            var i=result.validatedIntent();
            assertEquals(metric,i.getMetricType());
            assertEquals(direction,i.getFilterBizType());
            assertEquals("DAY",i.getWindowUnit());
            assertEquals(days,i.getWindowValue());
            assertEquals(days*86400L,i.getWindowSizeSeconds());
            assertEquals(List.of(dim),i.getDimensions());
            assertTrue(i.isUseFxConversion());
            assertEquals("USD",i.getTargetCurrency());
            i.setSinkDatasourceId(45L);
            var bundle=new FeatureScriptGeneratorService().compileFromStructuredIntent(i,ctx,result.resolvedKafka(),
                    result.resolvedLookup(),new FeatureScriptGeneratorService.AiTraceabilityMeta("fixture","synthetic","test","a",1));
            assertEquals(List.of(dim),bundle.summary().getDimensions());
            assertEquals(List.of(33L),bundle.lookupDatasourceIds());
            assertTrue(bundle.groovyScript().contains("getString('"+dim+"')"));
            if (dim.equals("channel")) assertFalse(bundle.groovyScript().contains("getString('user_id')"));
            assertTrue(bundle.pythonScript().contains(metric+"(CASE WHEN UPPER(t.currency)"));
            var summary=UsdWithdrawalRule.review("zh-TW",i);
            assertTrue(summary.contains(dim.equals("channel") ? "[channel]" : "每位用戶"),summary);
            assertTrue(summary.contains("rates.usd_rate"),summary);
        }
    }

    @ParameterizedTest @CsvSource(delimiter='|', value={
            "zh-TW|僅保留已完成的交易|完成|來源缺少",
            "zh-CN|只看已完成订单|完成|来源缺少",
            "en|completed transactions only|completion|No verifiable",
            "ja|完了した取引のみ|完了|確認可能な状態列がありません"})
    void completionCannotBeIgnoredEvenWithAcknowledgedTime(String loc,String filter,String status,String missing) {
        String request = "近4小時按用戶統計出金最大金額，先折U再統計，"+filter+"，接受 UTC 小時分桶";
        var proposal=UsdWithdrawalRule.parse(CHANNEL,loc,ctx,22L,null,true);
        var i=proposal.getIntent();
        i.setDimensions(List.of("user_id"));
        i.setWindowValue(4);
        i.setWindowUnit("HOUR");
        var result=validator.validate(request,loc,proposal,ctx,SKILL,22L,"DORIS","metrics",45L,true,null,false);
        assertEquals("NEEDS_CLARIFICATION",result.status());
        assertNull(result.validatedIntent());
        assertTrue(result.assistantReply().contains(status),result.assistantReply());
        assertTrue(result.assistantReply().contains(missing),result.assistantReply());
        fields.put("order_status","STRING");
        var candidate=review(request,loc,proposal,null);
        assertNull(candidate.validatedIntent());
        assertFalse(candidate.assistantReply().contains(missing),candidate.assistantReply());
        assertTrue(candidate.assistantReply().contains(status),candidate.assistantReply());
    }

    @Test void aPriorUserKeyOrAChangedProposalCannotAddAGroupingKey() {
        var previous=UsdWithdrawalRule.parse("近3天按用戶計算出金折U最大金額","zh-TW",ctx,22L,null,true).getIntent();
        assertEquals(List.of("user_id"),previous.getDimensions());
        var response=UsdWithdrawalRule.parse(CHANNEL,"zh-TW",ctx,22L,previous,false);
        var result=review(CHANNEL,"zh-TW",response,previous);
        assertEquals("READY_FOR_DRAFT",result.status(),result.assistantReply());
        response.getIntent().setDimensions(List.of("user_id","channel"));
        assertNull(review(CHANNEL,"zh-TW",response,previous).validatedIntent());
    }

    @Test void missingAndAmbiguousKeysOrRatesCannotBeGuessed() {
        var source=ctx.getKafkaSources().get(0);
        var out=UsdWithdrawalRule.parse(CHANNEL,"en",ctx,22L,null,false);
        fields.remove("channel");
        assertEquals("CLARIFY",UsdWithdrawalRule.parse(CHANNEL,"en",ctx,22L,null,false).getAction());
        var rejected=review(CHANNEL,"en",out,null);
        assertNull(rejected.validatedIntent());
        assertTrue(rejected.assistantReply().contains("channel"));
        fields.put("channel","STRING");
        source.setCandidateDimensions(List.of("user_id"));
        assertEquals("CLARIFY",UsdWithdrawalRule.parse(CHANNEL,"en",ctx,22L,null,false).getAction());
        assertNull(review(CHANNEL,"en",out,null).validatedIntent());
        source.setCandidateDimensions(List.of("user_id","channel"));
        fields.put("channel_code","STRING");
        assertEquals("CLARIFY",UsdWithdrawalRule.parse(CHANNEL,"en",ctx,22L,null,false).getAction());
        fields.remove("channel_code");
        ctx.setHbaseLookups(List.of());
        assertEquals("CLARIFY",UsdWithdrawalRule.parse(CHANNEL,"en",ctx,22L,null,false).getAction());
    }

    @Test void completingTheReportIsNotATransactionStatus() {
        var candidate=UsdWithdrawalRule.parse(CHANNEL,"zh-TW",ctx,22L,null,true);
        var valid=review("請完成統計，"+CHANNEL,"zh-TW",candidate,null);
        assertEquals("READY_FOR_DRAFT",valid.status(),valid.assistantReply());
    }

    @ParameterizedTest @ValueSource(strings={
            CHANNEL+"，僅保留已完成交易",CHANNEL+"，只看 APP 渠道",CHANNEL+"，單筆超過 100",
            CHANNEL+"，另依原幣分組",CHANNEL+"，先取最大再折算",
            "按渠道統計近5日的提現次數，逐筆折U", "按渠道统计最近21日的提款金额最大值，逐笔折欧元",
            "以用户ID为单位，近366天的金额最大值是多少？交易限提款，逐笔折U。",
            "以用户ID为单位，近365天的金额最大值是多少？交易不限提款，逐笔折U。"})
    void extraConditionsAreNeverDropped(String text) {
        var out=UsdWithdrawalRule.parse(text,"zh-TW",ctx,22L,null,true);
        assertNotNull(out);
        assertNull(out.getIntent(),text);
    }

    private static final String MEMBER = "想查一下最近28日的提币，分组用每个人的各个渠道。只需要交易次数。，增加會員等级維度";
    private static final String PERIOD = "出金金额逐笔折U后按使用者加总，週期还要再定";

    @Test void unsupportedMembershipKeyNeedsMappingNotConversion() {
        for (boolean rulesOnly:List.of(true,false)) {
            var response=UsdWithdrawalRule.parse(MEMBER,"zh-TW",ctx,22L,null,rulesOnly);
            assertNotNull(response);
            var result=review(MEMBER,"zh-TW",response,null);
            assertNull(result.validatedIntent());
            String reply=result.assistantReply();
            for (String term : List.of("會員等級","維度","28","COUNT","WITHDRAW","channel","user_id"))
                assertTrue(reply.contains(term),reply);
            assertFalse(reply.contains("折算"),reply);
        }
    }

    @Test void unspecifiedPeriodShouldNotBecomeAnAssumedDuration() {
        for (boolean rulesOnly:List.of(true,false)) {
            var response=UsdWithdrawalRule.parse(PERIOD,"zh-CN",ctx,22L,null,rulesOnly);
            assertNotNull(response);
            var result=review(PERIOD,"zh-CN",response,null);
            assertNull(result.validatedIntent());
            String reply=result.assistantReply();
            for (String term : List.of("时间","SUM","WITHDRAW","USD","user_id")) assertTrue(reply.contains(term),reply);
            assertEquals(1,result.clarificationQuestions().size());
            assertFalse(reply.contains("其他币别"),reply);
        }
    }

    @Test void aModelCannotGuessTheMissingPeriodOrSilentlyOmitTier() {
        var arbitrary=UsdWithdrawalRule.parse("按用戶統計近5天出金折U總額","zh-TW",ctx,22L,null,true);
        assertNull(validator.validate(PERIOD,"zh-TW",arbitrary,ctx,SKILL,22L,"DORIS","metrics",45L,true,
                arbitrary.getIntent(),false).validatedIntent());
        var count=UsdWithdrawalRule.parse("按用戶和渠道統計近28天的提款筆數","zh-TW",ctx,22L,null,true);
        assertNotNull(count.getIntent());
        assertNull(review(MEMBER,"zh-TW",count,null).validatedIntent());
        fields.put("member_level","STRING");
        assertNull(review(MEMBER,"zh-TW",count,null).validatedIntent());
        ctx.getKafkaSources().get(0).setCandidateDimensions(List.of("user_id","channel","member_level"));
        assertNull(review(MEMBER,"zh-TW",count,null).validatedIntent());
        count.getIntent().setDimensions(List.of("user_id","channel","member_level"));
        var approved=review(MEMBER,"zh-TW",count,null);
        assertEquals("READY_FOR_DRAFT",approved.status(),approved.assistantReply());
        fields.put("member_tier","STRING");
        ctx.getKafkaSources().get(0).setCandidateDimensions(List.of("user_id","channel","member_level","member_tier"));
        assertNull(review(MEMBER,"zh-TW",count,null).validatedIntent());
    }

    @ParameterizedTest @CsvSource(delimiter='|', value={
            "zh-CN|按会员等级分组统计近30天入金笔数|会员等级",
            "en|Count withdrawals by membership tier for the last 7 days|membership tier",
            "ja|直近5日、会員ランク別の出金件数|会員ランク",
            "zh-TW|提現加總，期間未定|統計期間",
            "en|Withdrawal sum, duration undecided|duration",
            "ja|出金合計、期間は未定|集計期間"})
    void reviewOnlyTheUnresolvedAxis(String loc,String message,String phrase) {
        var response=UsdWithdrawalRule.parse(message,loc,ctx,22L,null,false);
        assertNotNull(response);
        var checked=review(message,loc,response,null);
        assertEquals("NEEDS_CLARIFICATION",checked.status());
        assertTrue(checked.assistantReply().contains(phrase),checked.assistantReply());
        assertNull(checked.validatedIntent());
    }

    @ParameterizedTest
    @CsvSource(delimiter='|',value={
            "能不能做個特徵，按用戶分組來看最近258日的入金，並且逐筆換算為美元後取單筆最大值？|user_id|258|DEPOSIT|MAX",
            "可以幫我配一個特徵嗎？抓近266天的資料，按用戶分組後逐筆換算為美元後取單筆最小值，只看提款就好。|user_id|266|WITHDRAW|MIN",
            "麻烦帮我做一个特征。按渠道分组，抓近14天的数据，只看充值，逐笔折U后加总|channel|14|DEPOSIT|SUM",
            "近9日的提现，按用户与渠道分组，每笔换算为美元后取最高金额|user_id,channel|9|WITHDRAW|MAX",
            "請按渠道分組看過去11日存款，逐筆折算成USD再取最低金額|channel|11|DEPOSIT|MIN",
            "可以幫我算一下嗎？只看出金，近31日按用戶分組，先逐筆折U再統計總額|user_id|31|WITHDRAW|SUM"})
    void compositionalDailyFx(String text,String dims,int days,String direction,String metric) {
        var out=UsdWithdrawalRule.parse(text,"zh-TW",ctx,22L,null,true);
        assertNotNull(out);
        var result=review(text,"zh-TW",out,null);
        assertEquals("READY_FOR_DRAFT",result.status(),result.assistantReply());
        var i=result.validatedIntent();
        assertEquals(List.of(dims.split(",")),i.getDimensions());
        assertEquals(direction,i.getFilterBizType());
        assertEquals(metric,i.getMetricType());
        assertEquals("DAY",i.getWindowUnit());
        assertEquals(days*86400L,i.getWindowSizeSeconds());
        assertTrue(i.isUseFxConversion());
        i.setSinkDatasourceId(45L);
        var bundle=new FeatureScriptGeneratorService().compileFromStructuredIntent(i,ctx,result.resolvedKafka(),
                result.resolvedLookup(),new FeatureScriptGeneratorService.AiTraceabilityMeta("test","synthetic","test","a",1));
        assertTrue(bundle.pythonScript().contains(metric+"(CASE WHEN UPPER(t.currency)"));
        assertTrue(bundle.groovyScript().contains("rawAmount.multiply(fxRate)"));
    }

    @ParameterizedTest
    @ValueSource(strings={"僅成功","只看提款","排除入金","改為提現","每筆大於零","只限台灣","不要算","近2日","精確456小時",
            "不換匯","只換歐元","不按用戶","另按城市","排除失敗","總額再折U","幣別分開","每人前五筆","只計週末",
            "只保留USD","最小值","另看渠道","合併交易","不含今天","含退款"})
    void conversationalExtraConditionsCannotDisappear(String extra) {
        String text="按用戶分組來看最近19天的入金，逐筆折U後取最大金額，"+extra;
        var out=UsdWithdrawalRule.parse(text,"zh-TW",ctx,22L,null,true);
        if(out!=null) assertNull(review(text,"zh-TW",out,null).validatedIntent());
    }

    @Test void dayPhrasesAreIndependentOfThePlacementOfTheFilterAndGrouping() {
        for (var filter:List.of("入金","提款"))
            for (var group:List.of("用戶","渠道","用户与渠道"))
                for (var op:List.of("取單筆最大值","取最低金额","加總金額")) {
                    var convert="每一笔金额换算成美元再"+op;
                    var by="按"+group+"分組";
                    for (var text:List.of(by+"來看最近37日的"+filter+"，"+convert,
                            "只看"+filter+"，"+by+"，近37天，"+convert,
                            "抓近37天的数据，"+by+"後"+convert+"，只看"+filter+"就好")) {
                        var result=review(text,"zh-CN",UsdWithdrawalRule.parse(text,"zh-CN",ctx,22L,null,true),null);
                        assertEquals("READY_FOR_DRAFT",result.status(),text+" "+result.assistantReply());
                        var intent=result.validatedIntent();
                        assertEquals(filter.equals("入金")?"DEPOSIT":"WITHDRAW",intent.getFilterBizType());
                        assertEquals(group.equals("用戶")?List.of("user_id"):group.equals("渠道")?List.of("channel"):
                                List.of("user_id","channel"),intent.getDimensions());
                        assertEquals(op.contains("最大")?"MAX":op.contains("最低")?"MIN":"SUM",intent.getMetricType());
                        assertEquals(37,intent.getWindowValue());
                        assertEquals("USD",intent.getTargetCurrency());
                    }
                }
    }

    @ParameterizedTest
    @ValueSource(strings={"先取單筆最高金額再逐筆折U","加總金額，然後逐筆折U","逐筆折U後取最高及最低金額",
            "不要逐筆折U後取最高金額","逐筆折U後只對大額取最高金額","逐筆折USD後取最高金額，精確往前456小時",
            "逐筆折U後再折日元取最低金額","逐筆折U後取最大金額，保留未指定條件"})
    void orderAndScopeMustBeUnambiguous(String operation) {
        String text="可以幫我做個特徵嗎？按用戶分組，近19日只看入金，"+operation;
        assertNull(DailyFxPhrase.parse(UsdWithdrawalRule.compact(text)));
        var out=UsdWithdrawalRule.parse(text,"zh-TW",ctx,22L,null,true);
        if(out!=null) assertNull(review(text,"zh-TW",out,null).validatedIntent());
    }

    @ParameterizedTest
    @CsvSource(delimiter='|',value={
            "能不能做個特徵，按渠道分組來看過去233天的存款，並且逐筆換算為美元後將金額加總？|channel|233|DEPOSIT|SUM",
            "新增特徵：按渠道分組，逐筆換算為美元後取單筆最小值，統計過去271日的入金。|channel|271|DEPOSIT|MIN",
            "做个特征，取最近235天，逐笔换算为美元后取单笔最小值，针对提款且按渠道分组。|channel|235|WITHDRAW|MIN",
            "请帮我新增一个特征：针对存款，统计近12天的数据，依用户与渠道分组，逐笔折算成美元后把金额合计。|user_id,channel|12|DEPOSIT|SUM",
            "我想建立一個特徵。就提款而言，請按用戶分組，取最近68天，每一筆都換算成美元，再取其中的最大值。|user_id|68|WITHDRAW|MAX",
            "帮我配置特征：统计最近8日的充值交易，按用户分组后，将每笔金额换算成USD，再求金额最小值。|user_id|8|DEPOSIT|MIN"})
    void reorderedRequestsCompile(String text,String keys,int days,String direction,String metric) {
        compositionalDailyFx(text,keys,days,direction,metric);
    }

    @ParameterizedTest
    @CsvSource(delimiter='|',value={
            "幫我建一個特徵，針對近128天的提款，按渠道分組，以逐筆換算為美元後取單筆最大值作為計算口徑。|channel|128|WITHDRAW|MAX",
            "建一個提現特徵：最近34日，逐筆換算為美元後取單筆最大值，並按渠道分組。|channel|34|WITHDRAW|MAX",
            "帮我新建一个特征，围绕提款来统计，按用户分组，时间范围取近224日，口径为逐笔换算为美元后取单笔最小值。|user_id|224|WITHDRAW|MIN",
            "请创建一个特征，先按渠道分组，再针对出金执行逐笔换算为美元后取单笔最大值，覆盖最近100日。|channel|100|WITHDRAW|MAX",
            "新增一個存款交易特徵：時間範圍為過去8天，先按用戶與渠道分組，再以每筆折U後將金額加總作為計算方式。|user_id,channel|8|DEPOSIT|SUM",
            "围绕充值统计，计算方式是逐笔折算成美元后求最小值，覆盖近7日，按渠道分组。|channel|7|DEPOSIT|MIN",
            "請建立提現特徵，按使用者分組，採用逐筆換算成美元再求最大值的口徑，統計期間為最近30日。|user_id|30|WITHDRAW|MAX",
            "请帮我做一个特征，针对最近29天的入金交易，逐笔折U后将金额加总，再按用户分组。|user_id|29|DEPOSIT|SUM"})
    void labeledClausesCompile(String text,String keys,int days,String direction,String metric) {
        compositionalDailyFx(text,keys,days,direction,metric);
    }

    @ParameterizedTest
    @ValueSource(strings={"大額","已完成的","非失敗的","APP 的","非美元","人民幣","不足10元的","第一筆","扣除退款的",
            "境外","夜間","最新一筆","含手續費的","只看 VIP 的","非","沒有取消的","疑似","昨天的","週末","排名前十的"})
    void neverTreatRestrictedTradeAsAnUnqualifiedHeader(String qualifier) {
        for (String text:List.of(
            "做一個"+qualifier+"提款特徵，覆蓋最近8天，按用戶分組，口徑為逐筆折U再取最大值",
            "新增特徵：圍繞"+qualifier+"提款來統計，按用戶分組，時間範圍取近8天，以逐筆折U再取最大值作為口徑")) {
            assertNull(DailyFxPhrase.parse(UsdWithdrawalRule.compact(text)),text);
            var out=UsdWithdrawalRule.parse(text,"zh-TW",ctx,22L,null,true);
            if(out!=null)assertNull(review(text,"zh-TW",out,null).validatedIntent(),text);
        }
    }

    @ParameterizedTest
    @ValueSource(strings={"不含今天","有效日","整整8天","期间待定","精确到秒","仅限web渠道","不算失败","先求总额再换算",
            "再折欧元","按渠道分组","只取前10名","仅按部分用户","无手续费","且满50元","汇率以昨天为准","近8天","同时看充值","只看提款"})
    void fullHeaderDoesNotPermitExtraRestrictions(String suffix) {
        String text="新增提款特征：覆盖近8天，按用户分组，口径是逐笔折U后求最低金额，"+suffix;
        assertNull(DailyFxPhrase.parse(UsdWithdrawalRule.compact(text)),text);
        var out=UsdWithdrawalRule.parse(text,"zh-CN",ctx,22L,null,true);
        if(out!=null)assertNull(review(text,"zh-CN",out,null).validatedIntent(),text);
    }

    @Test void headerBindsDirectionAcrossClausePermutations(){
        for (String direction:List.of("入金","提現")) {
            var group="按用戶分組";
            var period="時間範圍取近9日";
            var basis="以每筆折U後算最大值作為口徑";
            for(var parts:List.of(List.of(group,period,basis),List.of(period,group,basis),
                    List.of(period,basis,group),List.of(basis,period,group),
                    List.of(group,basis,period),List.of(basis,group,period))){
                String text="請建立"+direction+"特徵："+String.join("，",parts);
                var out=UsdWithdrawalRule.parse(text,"zh-TW",ctx,22L,null,true);
                var result=review(text,"zh-TW",out,null);
                assertNotNull(result.validatedIntent(),text);
                assertEquals(direction.equals("入金")?"DEPOSIT":"WITHDRAW",result.validatedIntent().getFilterBizType());
                assertEquals(List.of("user_id"),result.validatedIntent().getDimensions());
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings={"以逐筆折U後取最大值","以逐筆折U後取最大值作為門檻","以逐筆折U後取最大值作為口徑只算已結算",
            "逐筆折U後取最大值作為口徑","以加總後折U作為口徑","口徑為逐筆折U後扣除手續費再取最大值",
            "執行逐筆折U後取最大值但略過低額","先取最大值再逐筆折U","口徑為逐筆折U後取最小值再取最大值"})
    void requireAnUnambiguousCalculation(String basis){
        String text="建立入金特徵：覆蓋近8日，按渠道分組，"+basis;
        assertNull(DailyFxPhrase.parse(UsdWithdrawalRule.compact(text)));
        var out=UsdWithdrawalRule.parse(text,"zh-TW",ctx,22L,null,true);
        if(out!=null)assertNull(review(text,"zh-TW",out,null).validatedIntent());
    }

    @ParameterizedTest
    @CsvSource(delimiter='|',value={
        "可以幫我配一個特徵嗎？抓近266天的資料，按用戶分組後逐筆換算為美元後取單筆最小值，只看提款就好，只算原幣是歐元的|zh-TW|來源幣別",
        "按用户统计近38天的入金单笔最低金额，逐笔折U，单笔原币金额至少要满两百|zh-CN|折算前",
        "近10日按渠道分组，只看存款，逐笔折U后取最大值，只保留原始币种为日元的记录|zh-CN|来源币种",
        "按用戶統計最近5日的出金總額，逐筆折U，換算前單筆金額需大於500|zh-TW|折算前"})
    void explicitUsdWithInputRestrictions(String request,String locale,String reason){
        var out=UsdWithdrawalRule.parse(request,locale,ctx,22L,null,true);
        var result=review(request,locale,out,null);
        assertEquals("NEEDS_CLARIFICATION",result.status());
        assertNull(result.validatedIntent());
        assertTrue(result.assistantReply().contains(reason),result.assistantReply());
        assertTrue(result.assistantReply().contains("USD"));
        assertFalse(result.assistantReply().matches("(?s).*(原币不折算|原幣不折算|改為換算|改为换算|[？?]).*"));
    }

    @ParameterizedTest
    @CsvSource(delimiter='|',value={
        "交易流水號相同只計一次|去重","同一筆訂單只留最新一筆|去重","按订单号去重|去重","重复交易只算一次|去重",
        "排除內部轉帳|排除","退款的不要算|排除","不計入測試帳戶|排除","剔除沖正交易|排除",
        "每天只算上午九點至下午五點|日內","只留每日09:30到11:00|日內","只要夜間交易|日內","只统计每日8点到18点|日內",
        "僅限台灣地區|地域","只看香港用戶|地域","只要境外交易|地域","地域限上海|地域",
        "同一订单号只计算一笔|去重","按交易流水去重|去重","排除机器人下单|排除","不要算內部轉賬|排除",
        "只计注册地为华东的用户|地域","仅统计北京时间10:00至17:00|日內"})
    void ignoredRestrictionStillBlocksACompleteProposal(String clause,String reason){
        String base="按渠道統計最近12日的出金總額，逐筆折U";
        var proposal=UsdWithdrawalRule.parse(base,"zh-TW",ctx,22L,null,true);
        assertNotNull(review(base,"zh-TW",proposal,null).validatedIntent());
        String request=base+"，"+clause;
        var rule=UsdWithdrawalRule.parse(request,"zh-TW",ctx,22L,null,true);
        for(var result:List.of(review(request,"zh-TW",rule,null),
                validator.validate(request,"zh-TW",proposal,ctx,SKILL,22L,"DORIS","metrics"))){
            assertEquals("NEEDS_CLARIFICATION",result.status());
            assertNull(result.validatedIntent());
            assertTrue(result.assistantReply().contains(reason),result.assistantReply());
        }
    }

    @Test void actualTargetAndNativeGroupingAreNotInputFilters(){
        String request="按渠道統計最近12日的出金總額，逐筆折算成歐元";
        var target=review(request,"zh-TW",UsdWithdrawalRule.parse(request,"zh-TW",ctx,22L,null,true),null);
        assertEquals("NEEDS_CLARIFICATION",target.status());
        assertNull(target.validatedIntent());
        assertTrue(target.assistantReply().contains("歐元"),target.assistantReply());
        assertFalse(target.assistantReply().contains("來源幣別"));
        for(String ordinary:List.of("按原幣分組，不折算","排除入金只算提款","去掉渠道維度","忽略上輪","不含今天",
                "不計入金，改看提款","不重算以前的稿","按地區分組","每天統計近3小時")) {
            assertNull(TradeFilterReview.read(ordinary,"zh-TW"),ordinary);
        }
        for(String locale:List.of("zh-TW","zh-CN","ja","en")){
            for (String prefix:List.of("不要折U","不折算成美元","折算為USDT","不需要換算為美元")) {
                var exclusion=TradeFilterReview.read(UsdWithdrawalRule.compact(prefix+"，只算原幣是歐元的"),locale);
                assertNotNull(exclusion);
                assertFalse(exclusion.message().contains("USD"),exclusion.message());
            }
        }
    }

    @ParameterizedTest
    @CsvSource(delimiter='|',value={
        "按channel統計往前滾動5天的存款金額最小值，逐筆折U|channel|5|DEPOSIT|MIN",
        "不用統計出金。這次往前滾動3日 充值，幫我把單筆最高金額按渠道代碼列出來，先換算 USD 再統計|channel|3|DEPOSIT|MAX",
        "想查一下最近28天的存入，分组用user_id 与 channel，逐笔折U。只需要金额最大值。|user_id,channel|28|DEPOSIT|MAX",
        "不用统计充值。这次过去31天提款，帮我把总金额按用户列出来，先换算美元再统计|user_id|31|WITHDRAW|SUM",
        "近6日存款，把單筆最低金額按用戶和渠道列出，逐筆換算為美元|user_id,channel|6|DEPOSIT|MIN",
        "想查一下近4日的出金，分組用渠道，逐筆折U。只需要金額最小值。|channel|4|WITHDRAW|MIN"})
    void dailyDisplayRequests(String text,String dims,int days,String direction,String metric) {
        for(boolean pureRules:List.of(false,true)) {
            var out=UsdWithdrawalRule.parse(text,"zh-TW",ctx,22L,null,pureRules);
            assertNotNull(out,text);
            var result=review(text,"zh-TW",out,null);
            assertEquals("READY_FOR_DRAFT",result.status(),result.assistantReply());
            var i=result.validatedIntent();
            assertEquals(List.of(dims.split(",")),i.getDimensions());
            assertEquals(direction,i.getFilterBizType());
            assertEquals(metric,i.getMetricType());
            assertEquals("DAY",i.getWindowUnit());
            assertEquals(days*86400L,i.getWindowSizeSeconds());
            assertTrue(i.isUseFxConversion());
            assertEquals("rates",i.getFxLookupCode());
            assertEquals("USD",i.getTargetCurrency());
            assertTrue(UsdWithdrawalRule.review("zh-TW",i).contains("UTC"));
        }
    }

    @Test void oneDayCannotBeReportedAsAnAlignedDay(){
        String text="以channel為單位，最近1日的總金額是多少？交易限存入，原幣分組，不換匯。";
        for(boolean pureRules:List.of(false,true)) {
            var out=UsdWithdrawalRule.parse(text,"zh-TW",ctx,22L,null,pureRules);
            assertNotNull(out);
            var result=review(text,"zh-TW",out,null);
            assertNull(result.validatedIntent());
            for(String part:List.of("channel","currency","DEPOSIT","SUM","UTC 小時","2","365"))
                assertTrue(result.assistantReply().contains(part),result.assistantReply());
        }
    }

    @Test void doNotBlameAvailableCurrencyOrRatesForAnIncompleteProposal(){
        String text="按channel統計往前滾動5天的存款金額最小值，逐筆折U";
        var clarify=UsdWithdrawalRule.clarify("currency missing?");
        var response=validator.validate(text,"zh-TW",clarify,ctx,SKILL,22L,"DORIS","metrics");
        assertNull(response.validatedIntent());
        assertTrue(response.assistantReply().contains("usd_rate"),response.assistantReply());
        assertFalse(response.assistantReply().contains("請核對來源"),response.assistantReply());
        fields.remove("currency");
        var missing=validator.validate(text,"zh-TW",clarify,ctx,SKILL,22L,"DORIS","metrics");
        assertNull(missing.validatedIntent());
        assertTrue(missing.assistantReply().contains("未映射 currency"),missing.assistantReply());
    }

    @ParameterizedTest
    @ValueSource(strings={
        "不用統計入金。這次往前滾動3日充值，幫我把單筆最高金額按渠道代碼列出來，先換算USD再統計",
        "不用統計出金。這次往前滾動3日，幫我把單筆最高金額按渠道代碼列出來，先換算USD再統計",
        "不用統計出金。這次近3日充值，把最高金額按渠道列出，先求最大值再折U",
        "按channel統計往前滾動120小時的存款金額最小值，逐筆折U",
        "按channel統計精確往前滾動5天的存款金額最小值，逐筆折U",
        "按channel統計往前滾動5天的存款金額最小值，逐筆折U，只算成功",
        "想查一下最近28天的存入，分组用user_id与channel，逐笔折U。只需要金额最大值，按渠道仅看APP",
        "想查一下最近28天的存入，分组用user_id与channel，逐笔折U。只需要金额最大值，不换汇",
        "以channel為單位，最近5日的總金額是多少？交易限存入，原幣分組，不換匯，另按城市分組"})
    void displaySyntaxMustNotEraseQualifiers(String text) {
        var rule=UsdWithdrawalRule.parse(text,"zh-TW",ctx,22L,null,true);
        if (rule!=null) assertNull(review(text,"zh-TW",rule,null).validatedIntent(),text);
    }

    @Test void candidateMappingAndBucketBoundariesAreStillRequired() {
        String text="按channel統計往前滾動5天的存款金額最小值，逐筆折U";
        var proposal=UsdWithdrawalRule.parse(text,"zh-TW",ctx,22L,null,false);
        proposal.getIntent().setWindowValue(1);
        var one=review(text.replace("5天","1天"),"zh-TW",proposal,null);
        assertNull(one.validatedIntent());
        assertTrue(one.assistantReply().contains("UTC 小時"),one.assistantReply());
        ctx.setHbaseLookups(List.of());
        var noRate=validator.validate(text,"en",UsdWithdrawalRule.clarify("missing currency"),ctx,SKILL,22L,"DORIS","metrics");
        assertNull(noRate.validatedIntent());
        assertTrue(noRate.assistantReply().contains("missing currency to usd_rate"),noRate.assistantReply());
        assertNull(review(text,"zh-TW",UsdWithdrawalRule.parse(text,"zh-TW",ctx,22L,null,true),null).validatedIntent());
        fields.put("channel_code","STRING");
        String ambiguous="近8日存款，把單筆最低金額按渠道代碼列出，逐筆換算為美元";
        var checked=review(ambiguous,"zh-TW",UsdWithdrawalRule.parse(ambiguous,"zh-TW",ctx,22L,null,true),null);
        assertNull(checked.validatedIntent());
        assertTrue(checked.assistantReply().contains("渠道代碼"),checked.assistantReply());
    }

    @ParameterizedTest
    @CsvSource(delimiter='|',value={
        "僅納入原始結算幣別為歐元的交易|來源幣別",
        "原始結算幣別=EUR|來源幣別",
        "僅納入換算至美元之後每一筆金額在200以上的交易|折算後",
        "原始单笔金额未满200不算|折算前",
        "原始結算幣別須為港幣才計入|來源幣別",
        "剔除原始结算币种不是日元的全部交易|來源幣別",
        "只看原始结算货币等于人民币的交易|來源幣別",
        "結算原幣必須是日圓|來源幣別",
        "原始金额不少于人民币五百|折算前",
        "逐筆折算之前的面額需超過五百|折算前",
        "單筆交易原始金額要滿兩百才算|折算前",
        "换汇以前的金额不得低于 30|折算前",
        "美元換算後的金額至少 50|折算後",
        "只统计折U后高于100美元的交易|折算後",
        "折算成美元后的单笔金额超过三百|折算後",
        "每筆換匯後須達一百|折算後",
        "折後金額需介於10與50之間|折算後",
        "先看折算后的金额，必须大于 300|折算後"})
    void settlementRole(String clause,String expected){
        String base="按用戶統計最近80天的出金總金額，逐筆折U";
        String text=base+"，"+clause;
        var complete=UsdWithdrawalRule.parse(base,"zh-TW",ctx,22L,null,true);
        assertNotNull(review(base,"zh-TW",complete,null).validatedIntent());
        for(var proposal:List.of(complete,UsdWithdrawalRule.parse(text,"zh-TW",ctx,22L,null,true))){
            var outcome=review(text,"zh-TW",proposal,null);
            assertNull(outcome.validatedIntent());
            String answer=outcome.assistantReply();
            assertTrue(answer.contains(expected) && answer.contains("USD"),answer);
            assertFalse(answer.contains("改為換算")||answer.contains("原幣不折算"),answer);
            if(!expected.equals("折算前"))assertFalse(answer.contains("折算前"),answer);
            if(!expected.equals("折算後"))assertFalse(answer.contains("折算後"),answer);
        }
    }

    @Test void independentSettlementConditionsInBothOrders(){
        String base="按渠道统计近8天的提款总额，逐笔折U，";
        for(String currency:List.of("原始结算币种必须为日元","只纳入原币为欧元的记录"))
            for(String threshold:List.of("原始金额必须大于两百","折算前每笔至少100","原币金额要达到三百"))
                for(String clauses:List.of(currency+"且"+threshold,threshold+"，"+currency)){
                    String text=base+clauses;
                    var result=review(text,"zh-CN",UsdWithdrawalRule.parse(text,"zh-CN",ctx,22L,null,true),null);
                    String answer=result.assistantReply();
                    assertNull(result.validatedIntent());
                    assertTrue(answer.contains("来源币种") && answer.contains("折算前") && answer.contains("USD"),answer);
                    assertFalse(answer.contains("折算后"),answer);
                }
    }

    @ParameterizedTest
    @CsvSource(delimiter='|',value={
        "請幫我產出一個新特徵，口徑是逐筆換算為美元後取單筆最小值，範圍鎖定入金與最近71日，最後記得按渠道分組。|channel|71|DEPOSIT|MIN",
        "能做一个特征吗？按逐笔换算为美元后取单笔最大值来算，看过去37日，按用户分组，聚焦在提现上。|user_id|37|WITHDRAW|MAX",
        "麻烦帮我建个特征行吗？就看入金，用逐笔换算为美元后取单笔最小值作为口径，按用户分组，范围是近38天。|user_id|38|DEPOSIT|MIN",
        "建立单个特征，口径为逐笔换算为美元后取单笔最小值，按渠道分组，只统计入金在近134日的表现。|channel|134|DEPOSIT|MIN"})
    void labelledScopePhrases(String text,String dims,int days,String direction,String metric) {
        compositionalDailyFx(text,dims,days,direction,metric);
    }

    @Test void bothThresholdsCanCoexistWithoutChangingTheTarget(){
        String base="按用戶統計最近80天的出金總金額，逐筆折U，";
        String text=base+"原額大於10，換匯後達30，原始結算幣別為日元";
        var result=review(text,"zh-TW",UsdWithdrawalRule.parse(text,"zh-TW",ctx,22L,null,true),null);
        assertNull(result.validatedIntent());
        for(String part:List.of("來源幣別","折算前","折算後","USD"))
            assertTrue(result.assistantReply().contains(part),result.assistantReply());
        for(String change:List.of("改為折算成歐元","請改成換算為日元")){
            var rejected=review(base+change,"zh-TW",UsdWithdrawalRule.parse(base+change,"zh-TW",ctx,22L,null,true),null);
            assertNull(rejected.validatedIntent());
            assertTrue(rejected.assistantReply().contains(change.substring(change.length()-2)),rejected.assistantReply());
            assertFalse(rejected.assistantReply().contains("來源幣別"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings={"不計入充值","折成歐元","限香港","不換匯","只算成功的","聚焦在VIP提款上",
            "按第二渠道分組","原始結算幣別為港幣","換匯後每筆需達50","只看最近71小時","取消按渠道","範圍鎖定入金"})
    void framedCalculationMayNotDropAnExtraCondition(String condition){
        String text="請幫我產出一個新特徵，按逐筆換算為美元後取單筆最小值來算，範圍鎖定入金與最近71日，最後記得按渠道分組，"+condition;
        assertNull(DailyFxPhrase.parse(UsdWithdrawalRule.compact(text)));
        var out=UsdWithdrawalRule.parse(text,"zh-TW",ctx,22L,null,true);
        if(out!=null)assertNull(review(text,"zh-TW",out,null).validatedIntent());
    }

    @Test void scopeLabelsDoNotRequireAParticularOrder(){
        for(String scope:List.of("聚焦在存款上","就看充值","只統計入金"))
            for(String measure:List.of("按逐筆換算為美元後加總金額來算","用逐筆折U後算總額作為口徑","口徑為逐筆折U後求總額"))
                for(String clause:List.of("範圍是近39日，按用戶分組，"+scope+"，"+measure,
                        measure+"，"+scope+"，最近39天，最後按用戶分組")){
                    var out=UsdWithdrawalRule.parse(clause,"zh-TW",ctx,22L,null,false);
                    assertNotNull(out,clause);
                    var result=review(clause,"zh-TW",out,null);
                    assertNotNull(result.validatedIntent(),clause+" "+result.assistantReply());
                    assertEquals("SUM",result.validatedIntent().getMetricType());
                    assertEquals(39*86400L,result.validatedIntent().getWindowSizeSeconds());
                }
    }

    @Test void conversationalWordingCannotSupplyMissingMetadata(){
        String text="新增特征：按渠道分组，针对取款，取最近15日，每笔折算为美元后把金额加总";
        var proposal=UsdWithdrawalRule.parse(text,"zh-CN",ctx,22L,null,true);
        assertNotNull(review(text,"zh-CN",proposal,null).validatedIntent());
        assertEquals("CLARIFY",UsdWithdrawalRule.parse(text,"zh-CN",ctx,999L,null,true).getAction());
        ctx.getKafkaSources().get(0).setCandidateDimensions(List.of("user_id"));
        assertEquals("CLARIFY",UsdWithdrawalRule.parse(text,"zh-CN",ctx,22L,null,true).getAction());
        assertNull(review(text,"zh-CN",proposal,null).validatedIntent());
        ctx.getKafkaSources().get(0).setCandidateDimensions(List.of("channel"));
        ctx.setHbaseLookups(List.of());
        assertEquals("CLARIFY",UsdWithdrawalRule.parse(text,"zh-CN",ctx,22L,null,true).getAction());
    }

    @Test void distinctPhrasesCanMoveWithoutChangingBusinessTerms(){
        for(var simple:List.of(false,true))for(var metric:List.of("SUM","MAX","MIN")){
            var aggregate=switch(metric){
                case "SUM" -> simple ? "把金额加总" : "將金額合計";
                case "MAX" -> simple ? "求单笔最高金额" : "取最大值";
                default -> simple ? "求最小值" : "取單筆最低金額";
            };
            var parts= simple
                ? List.of("针对提现","取过去17天的数据","按用户分组","逐笔换算成美元",aggregate)
                : List.of("只看存款","統計最近17日","按渠道分組","每筆折算為美元",aggregate);
            for(int i=0;i<5;i++)for(int j=i+1;j<5;j++)for(int k=0;k<3;k++)for(int l=0;l<3;l++){
                if(k==l) continue;
                var order=new java.util.ArrayList<>(List.of(parts.get(k),parts.get(l),parts.get(3-k-l)));
                order.add(i,parts.get(3));order.add(j,parts.get(4));
                String text=(simple?"帮我做个特征：":"請新增特徵：")+String.join("，",order);
                var out=UsdWithdrawalRule.parse(text,"zh-TW",ctx,22L,null,true);
                assertNotNull(out,text);
                var result=review(text,"zh-TW",out,null);
                var intent=result.validatedIntent();
                assertNotNull(intent,text+" "+result.assistantReply());
                assertEquals(metric,intent.getMetricType());
                assertEquals(simple?"WITHDRAW":"DEPOSIT",intent.getFilterBizType());
                assertEquals(List.of(simple?"user_id":"channel"),intent.getDimensions());
                assertEquals(17*86400L,intent.getWindowSizeSeconds());
                assertTrue(intent.isUseFxConversion());
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings={"只收成功的","排除存款","不按用户","但不换汇","只统计大额","金额大于20","另按国籍分组",
            "且按用户分组","近3天","不含今天","或者入金","且只看提现","精确过去72小时","且按渠道分组",
            "逐笔折算成美元","先加总金额","另求最高值","并且排除部分渠道","再换算为港币","每小时一次"})
    void neverStripExtraScope(String clause) {
        String text="新增特征：针对提现，"+clause+"，按渠道分组，取最近3天，逐笔折算成美元后将金额加总。";
        assertNull(DailyFxPhrase.parse(UsdWithdrawalRule.compact(text)));
        var out=UsdWithdrawalRule.parse(text,"zh-CN",ctx,22L,null,true);
        if(out!=null)assertNull(review(text,"zh-CN",out,null).validatedIntent());
    }
}
