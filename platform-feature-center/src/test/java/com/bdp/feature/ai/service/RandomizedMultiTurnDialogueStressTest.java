package com.bdp.feature.ai.service;

import com.bdp.feature.ai.config.AiProperties;
import com.bdp.feature.ai.dto.AiDialogueTurnResponse;
import com.bdp.feature.ai.dto.UnsupportedConstraint;
import com.bdp.feature.ai.skill.FeatureDevSkillRegistry;
import com.bdp.feature.dto.CrossSourceMetadataContext;
import com.bdp.feature.service.FeatureScriptGeneratorService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Seed-reproducible randomized stress suite for multi-turn follow-up edits,
 * adversarial negative guards, and unsupported-condition diagnostics.
 */
class RandomizedMultiTurnDialogueStressTest {

    private static final long SEED = 20261231L;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final FeatureDevSkillRegistry.SkillDefinition SKILL = new FeatureDevSkillRegistry(
            new AiProperties(), new DefaultResourceLoader(), JSON).getActiveSkill();

    private final CrossSourceMetadataContext ctx = new CrossSourceMetadataContext();
    private final StructuredIntentValidator validator = new StructuredIntentValidator(JSON);
    private final FeatureScriptGeneratorService compiler = new FeatureScriptGeneratorService();
    private final WindowReview.Binding binding;

    RandomizedMultiTurnDialogueStressTest() {
        var source = new CrossSourceMetadataContext.KafkaSourceSchema();
        source.setDatasourceId(86L);
        source.setDatasourceCode("kafka_fin_ledger_rt");
        source.setCandidateDimensions(List.of("user_id", "currency", "channel"));
        source.setTableSchemas(Map.of("tableName", "fin_ledger", "fields", Map.of(
                "user_id", "STRING",
                "currency", "STRING",
                "channel", "STRING",
                "amount", "DECIMAL",
                "biz_type", "STRING",
                "event_time", "BIGINT")));
        var rates = new CrossSourceMetadataContext.HBaseLookupSchema();
        rates.setDatasourceId(87L);
        rates.setDatasourceCode("dim_fx_rate");
        rates.setTableName("dim_fx_rate");
        rates.setColumnFamily("cf");
        rates.setQualifiers(List.of("usd_rate"));
        rates.setRowKeyRule("${currency}");
        ctx.setKafkaSources(List.of(source));
        ctx.setHbaseLookups(List.of(rates));
        ctx.setApprovedTargetTables(Map.of("HBASE", List.of("bdp_rt_feature_store")));
        this.binding = WindowReview.Binding.of(1L, "stress-session", 1, SKILL.qualifiedVersion(),
                86L, 5L, null, new AiDialogueTurnResponse.ReviewVersions(1, 1), ctx);
    }

    private WindowReview.Terms applyFollowUp(WindowReview.Terms base, String message, boolean verifiedDraft) {
        String compact = UsdWithdrawalRule.compact(message);
        var edited = base.edit(compact, verifiedDraft);
        int revisedDays = CjkDayEdit.days(compact);
        if (edited == null && revisedDays > 0 && verifiedDraft && base.window().days()) {
            edited = new WindowReview.Terms(base.direction(), base.metric(), base.dims(), base.fx(),
                    TradeWindow.read(revisedDays + "天"));
        }
        return edited;
    }

    private void verifyCompiles(WindowReview.Terms terms, String label) {
        assertNotNull(terms, "Expected edit to match: " + label);
        assertTrue(terms.supported(), "Expected supported terms for: " + label);
        var proposal = terms.proposal(ctx, binding);
        assertNotNull(proposal, "Expected non-null proposal for: " + label);
        var outcome = validator.validate(terms.specification(), "zh-TW", proposal, ctx, SKILL,
                86L, "HBASE", "bdp_rt_feature_store", 5L, true, null, true);
        assertEquals("READY_FOR_DRAFT", outcome.status(), label + " -> " + outcome.assistantReply());
        assertNotNull(outcome.validatedIntent(), label);
        assertTrue(terms.matches(outcome.validatedIntent()), "Validated intent mismatch for: " + label);
        var intent = outcome.validatedIntent();
        intent.setSinkDatasourceId(5L);
        var bundle = compiler.compileFromStructuredIntent(intent, ctx, outcome.resolvedKafka(), outcome.resolvedLookup(),
                new FeatureScriptGeneratorService.AiTraceabilityMeta("platform-rule", "usd-withdrawal-v1",
                        SKILL.qualifiedVersion(), "stress", 2));
        assertNotNull(bundle.groovyScript());
        assertNotNull(bundle.pythonScript());
        assertEquals(terms.metric(), bundle.summary().getMetricType());
        assertEquals(terms.direction(), bundle.summary().getFilterBizType());
        assertEquals(terms.dims(), bundle.summary().getDimensions());
        assertEquals(terms.window().seconds(), bundle.summary().getWindowSizeSeconds());
        assertEquals(terms.fx(), !bundle.lookupDatasourceIds().isEmpty());
    }

    @Test
    void randomizedMultiTurnDialogueChainsOver600Cases() {
        Random rng = new Random(SEED);

        String[] directions = {"WITHDRAW", "DEPOSIT"};
        String[] baseDims = {"user_id", "channel"};
        String[] startMetrics = {"MAX", "MIN", "SUM"};

        String[] dayPrefixes = {"", "請", "请", "幫我", "帮我", "只", "只要"};
        String[] dayFields = {"時間範圍", "时间范围", "窗口", "天數", "天数", "區間", "区间", "週期", "周期", "時間", "时间"};
        String[] dayVerbs = {"改成", "改為", "改为", "換成", "换成", "調成", "调成", "調整為", "调整为", "拉成", "拉到", "拉至"};
        String[] daySpans = {"近", "最近", "過去", "过去"};
        String[] dayUnits = {"天", "日"};
        String[] dayTails = {"", "看看", "就行", "就好", "即可", "的資料", "的数据"};
        String[] dayKeeps = {"其餘照舊", "其余照旧", "別的不用動", "别的不用动", "別的照舊", "别的照旧",
                "其他別變", "其他别变", "其餘條件不動", "其余条件不动", "其他條件不變", "其他条件不变", "其他保持不变"};
        String[] dayRecalcTails = {"可以重算一下嗎？", "可以重算一下吗？", "麻煩重算一下", "请重新计算一下"};

        String[] sumTermsTw = {"總金額", "總額", "加總金額", "合計金額", "累計總金額", "總和", "合計", "加總", "求和"};
        String[] sumTermsCn = {"总金额", "总额", "加总金额", "合计金额", "累计总金额", "总和", "合计", "加总", "求和"};
        String[] maxTerms = {"單筆最大", "单笔最大", "單筆最高", "单笔最高", "最大值", "最高金額", "最高金额"};
        String[] minTerms = {"單筆最小", "单笔最小", "單筆最低", "单笔最低", "最小值", "最低金額", "最低金额"};
        String[] keepPrefixes = {"同樣條件下", "相同条件下", "其餘照舊", "其他條件不變", "別的不用動"};
        String[] cancelPrefixes = {"不看", "別看", "别看", "不用找", "不要", "不再取", "取消"};
        String[] replaceVerbs = {"換成", "换成", "改成", "改為", "改为", "替換成", "替换成"};

        String[] noFxPhrases = {"不要做匯率換算", "取消匯率換算", "取消汇率换算", "別換算了", "别换算了",
                "別折算匯率了", "别折算汇率了", "不做換算", "不做换算", "去掉匯率換算", "去掉汇率换算", "不換算匯率", "不用换算"};
        String[] origCalcPhrases = {"算原幣金額", "直接算原幣金額", "直接算原币", "計算原幣金額", "计算原币金额",
                "保留原幣別金額", "保留原币金额", "改以原幣計算", "直接按原币金额统计"};
        String[] ccyWords = {"原幣別", "原币别", "原本幣別", "原幣種", "原币种", "幣種", "币种"};
        String[] joiners = {"和", "與", "与", "及", "加上"};

        int totalDialogues = 0;
        int totalStepAssertions = 0;

        // 720 multi-turn randomized dialogues (each chain executes 2..5 turns!)
        for (int i = 0; i < 720; i++) {
            String dir = directions[rng.nextInt(directions.length)];
            String dim = baseDims[rng.nextInt(baseDims.length)];
            String metric = startMetrics[rng.nextInt(startMetrics.length)];
            int startDays = 2 + rng.nextInt(364); // 2..365
            boolean startFx = rng.nextInt(5) != 0; // 80% USD, 20% native
            List<String> dims = startFx ? List.of(dim) : List.of(dim, "currency");

            // Turn 1: Build and verify initial complete request
            String turn1Text = buildTurn1(dir, dim, metric, startDays, startFx, rng.nextBoolean());
            var ruleOut = UsdWithdrawalRule.parse(turn1Text, "zh-TW", ctx, 86L, null, true);
            assertNotNull(ruleOut, "Turn 1 parse failed: " + turn1Text);
            assertEquals("PRODUCE_INTENT", ruleOut.getAction(), "Turn 1 action failed: " + turn1Text + " -> " + ruleOut.getClarificationQuestions());
            var t1Checked = validator.validate(turn1Text, "zh-TW", ruleOut, ctx, SKILL,
                    86L, "HBASE", "bdp_rt_feature_store", 5L, true, null, true);
            assertEquals("READY_FOR_DRAFT", t1Checked.status(), "Turn 1 validate failed: " + turn1Text);
            var current = WindowReview.Terms.from(t1Checked.validatedIntent());
            assertNotNull(current);
            assertEquals(dir, current.direction());
            assertEquals(metric, current.metric());
            assertEquals(dims, current.dims());
            assertEquals(startFx, current.fx());
            assertEquals(startDays * 86400L, current.window().seconds());

            // Step A: Day edit
            int newDays = 2 + rng.nextInt(364);
            String dayEdit;
            int dayPattern = i % 5;
            String span = daySpans[rng.nextInt(daySpans.length)] + newDays + dayUnits[rng.nextInt(dayUnits.length)];
            if (dayPattern == 0) {
                dayEdit = dayPrefixes[rng.nextInt(dayPrefixes.length)] + "把" + dayFields[rng.nextInt(dayFields.length)]
                        + dayVerbs[rng.nextInt(dayVerbs.length)] + span + dayTails[rng.nextInt(dayTails.length)]
                        + "，" + dayKeeps[rng.nextInt(dayKeeps.length)] + "。";
            } else if (dayPattern == 1) {
                dayEdit = (rng.nextBoolean() ? "改查" : "改看") + span + "，" + dayKeeps[rng.nextInt(dayKeeps.length)] + "。";
            } else if (dayPattern == 2) {
                dayEdit = dayKeeps[rng.nextInt(dayKeeps.length)] + "，單看" + span + (rng.nextBoolean() ? "的資料。" : "的数据。");
            } else if (dayPattern == 3) {
                dayEdit = "只把" + dayFields[rng.nextInt(dayFields.length)] + "改成" + span + "，"
                        + dayRecalcTails[rng.nextInt(dayRecalcTails.length)];
            } else {
                dayEdit = "可以只把" + dayFields[rng.nextInt(dayFields.length)] + "調整為" + span + "嗎？";
            }
            var afterDay = applyFollowUp(current, dayEdit, true);
            assertNotNull(afterDay, "Day edit failed: " + dayEdit);
            assertEquals(newDays * 86400L, afterDay.window().seconds(), dayEdit);
            assertEquals(current.direction(), afterDay.direction());
            assertEquals(current.metric(), afterDay.metric());
            assertEquals(current.dims(), afterDay.dims());
            assertEquals(current.fx(), afterDay.fx());
            if (i % 6 == 0) verifyCompiles(afterDay, dayEdit);
            current = afterDay;
            totalStepAssertions++;

            // Step B: Metric edit (switch to a different metric)
            String targetMetric = current.metric().equals("SUM")
                    ? (rng.nextBoolean() ? "MAX" : "MIN")
                    : "SUM";
            String metricEdit = buildMetricEdit(current.metric(), targetMetric, current.dims(), i, rng,
                    sumTermsTw, sumTermsCn, maxTerms, minTerms, keepPrefixes, cancelPrefixes, replaceVerbs);
            var afterMetric = applyFollowUp(current, metricEdit, true);
            assertNotNull(afterMetric, "Metric edit failed: " + metricEdit + " on " + current);
            assertEquals(targetMetric, afterMetric.metric(), metricEdit);
            assertEquals(current.direction(), afterMetric.direction());
            assertEquals(current.dims(), afterMetric.dims());
            assertEquals(current.fx(), afterMetric.fx());
            assertEquals(current.window().seconds(), afterMetric.window().seconds());
            if (i % 6 == 1) verifyCompiles(afterMetric, metricEdit);
            current = afterMetric;
            totalStepAssertions++;

            // Step C: Toggle FX <-> Native Currency
            if (current.fx()) {
                String nativeEdit = buildNativeEdit(dim, i, rng, noFxPhrases, origCalcPhrases, ccyWords, joiners);
                var afterNative = applyFollowUp(current, nativeEdit, true);
                assertNotNull(afterNative, "Native edit failed: " + nativeEdit + " on " + current);
                assertFalse(afterNative.fx(), nativeEdit);
                assertEquals(List.of(dim, "currency"), afterNative.dims(), nativeEdit);
                assertEquals(current.direction(), afterNative.direction());
                assertEquals(current.metric(), afterNative.metric());
                assertEquals(current.window().seconds(), afterNative.window().seconds());
                if (i % 6 == 2) verifyCompiles(afterNative, nativeEdit);
                current = afterNative;
                totalStepAssertions++;

                // Step D: Switch back to USD
                String backToUsd = rng.nextBoolean() ? "取消原幣分組，改成逐筆折U" : "取消原币分组，改为逐笔换算美元";
                var afterUsd = applyFollowUp(current, backToUsd, true);
                assertNotNull(afterUsd, "Back-to-USD edit failed: " + backToUsd);
                assertTrue(afterUsd.fx());
                assertEquals(List.of(dim), afterUsd.dims());
                if (i % 6 == 3) verifyCompiles(afterUsd, backToUsd);
                current = afterUsd;
                totalStepAssertions++;
            } else {
                // Already native -> switch to USD -> then back to native
                var afterUsd = applyFollowUp(current, "取消原幣分組，改成逐筆折U", true);
                assertNotNull(afterUsd);
                assertTrue(afterUsd.fx());
                assertEquals(List.of(dim), afterUsd.dims());
                totalStepAssertions++;

                String nativeEdit = buildNativeEdit(dim, i, rng, noFxPhrases, origCalcPhrases, ccyWords, joiners);
                var afterNative = applyFollowUp(afterUsd, nativeEdit, true);
                assertNotNull(afterNative, "Native edit after USD failed: " + nativeEdit);
                assertFalse(afterNative.fx());
                assertEquals(List.of(dim, "currency"), afterNative.dims());
                if (i % 6 == 4) verifyCompiles(afterNative, nativeEdit);
                totalStepAssertions++;
            }

            totalDialogues++;
        }

        // Also test COUNT drafts: allow day edits, reject amount/native edits
        var countDraft = new WindowReview.Terms("DEPOSIT", "COUNT", List.of("user_id", "channel"), false, TradeWindow.read("14天"));
        var countDay = applyFollowUp(countDraft, "把天數拉成近30天看看，其餘照舊。", true);
        assertNotNull(countDay);
        assertEquals(30 * 86400L, countDay.window().seconds());
        assertEquals("COUNT", countDay.metric());
        assertNull(applyFollowUp(countDraft, "指標換成加總金額，別看單筆最大了。", true));
        assertNull(applyFollowUp(countDraft, "取消匯率換算，分組增加原幣種。", true));

        assertTrue(totalDialogues >= 600, "Expected >= 600 randomized dialogues, got " + totalDialogues);
        assertTrue(totalStepAssertions >= 2000, "Expected >= 2000 step assertions, got " + totalStepAssertions);
    }

    @Test
    void adversarialNegativeGuardsOver400CasesZeroFalsePositives() {
        Random rng = new Random(SEED ^ 0x5A5A5A5AL);
        var withdrawMaxUser = new WindowReview.Terms("WITHDRAW", "MAX", List.of("user_id"), true, TradeWindow.read("63天"));
        var depositMinChannel = new WindowReview.Terms("DEPOSIT", "MIN", List.of("channel"), true, TradeWindow.read("30天"));
        var nativeMaxUser = new WindowReview.Terms("WITHDRAW", "MAX", List.of("user_id", "currency"), false, TradeWindow.read("45天"));
        List<WindowReview.Terms> drafts = List.of(withdrawMaxUser, depositMinChannel, nativeMaxUser);

        int negativeChecks = 0;

        // 1. Negated edits & retractions
        List<String> negationsAndRetractions = List.of(
                "不要改成總額", "别改成总额", "不用換成總和", "不要把最大值改成總和", "別把指標換成加總金額",
                "本次不要改算總額", "如果不要改成總額，結果是多少？", "要是別改成求和，結果怎麼樣？",
                "撤回", "撤销", "撤銷上一步", "算了恢復原樣", "算了恢复原样", "恢復上個版本",
                "不用改了", "別改了", "取消修改", "作廢", "改回最大值", "還原成剛才的設定",
                "不要把窗口調成近30天", "別把天數拉成近10天", "不要改查近10天", "改查近10天，不要重算",
                "不要取消匯率換算，按用戶和原幣別分組", "別取消折U，按用戶和原幣別分組");
        for (var draft : drafts) {
            for (var bad : negationsAndRetractions) {
                assertNull(applyFollowUp(draft, bad, true), "False positive on negation/retraction: " + bad);
                negativeChecks++;
            }
        }

        // 2. Contradictions, unsupported metrics, open/multi-option questions
        List<String> contradictionsAndOpen = List.of(
                "改成總額並保留最大值", "換成加總金額且保留單筆最高", "改成總額和筆數", "改算總額，改算最低",
                "改成總額，不要總額", "把最大值換成最大值", "把單筆最高替換成最大值",
                "改成平均金額", "改成均值", "指標換成中位數", "換成標準差", "改成筆數", "改成交易次數",
                "能不能改成總額？", "可以改成總額嗎？", "要不要改成總額？", "是否改成總額？",
                "改成總額還是平均？", "換成總和還是最大值？", "改成最近7天還是30天？",
                "如果改成統計每人的總額", "如果大於100就改成總額", "結果是多少？",
                "不用找單筆最低，改算總金額", "要是改成求和而不是取最小，結果怎麼樣？",
                "把最小值換成總和來算", "如果改成統計每渠道的總額，結果是多少？");
        for (var bad : contradictionsAndOpen) {
            assertNull(applyFollowUp(withdrawMaxUser, bad, true), "False positive on contradiction/open: " + bad);
            negativeChecks++;
        }

        // 3. Exploratory what-if MUST fail when draft is NOT verified (e.g., clarification/pending state)
        List<String> whatIfs = List.of(
                "如果改成統計每人的總額，結果是多少？",
                "要是改成求和而不是取最大，結果怎麼樣？",
                "假如把最大值換成總和，結果如何？",
                "若是改成加總金額，結果會怎樣？");
        for (var w : whatIfs) {
            assertNull(applyFollowUp(withdrawMaxUser, w, false), "What-if must reject unverified draft: " + w);
            negativeChecks++;
        }

        // 4. Unverified currency pooling / incomplete native edits / wrong dims
        List<String> badNative = List.of(
                "取消折U", "不要做匯率換算", "別折算匯率了", "不做換算，直接算原幣金額",
                "保留原幣金額", "保留原幣別金額，不做換算", "別換算了，按用戶分組",
                "取消匯率換算，按用戶分組算原幣金額", "按用戶和原幣別分組算原幣金額",
                "分組增加原幣種，直接算原幣", "在用戶旁加上原幣別，直接算原幣",
                "取消匯率換算，在渠道旁加上原幣別", "取消匯率換算，按渠道和原幣別分組",
                "取消匯率換算，按用戶和渠道和原幣別分組", "不用換匯，按用戶和用戶和原幣分組",
                "取消匯率換算，分組增加原幣種，改成總額", "取消匯率換算，分組增加原幣種，取消匯率換算");
        for (var bad : badNative) {
            assertNull(applyFollowUp(withdrawMaxUser, bad, true), "False positive on bad native edit: " + bad);
            negativeChecks++;
        }
        // Native edit on already-native draft must fail
        for (var nat : List.of(
                "不要做匯率換算，改成依用戶和原幣別分組算原幣金額。",
                "取消匯率換算，分組增加原幣種。",
                "別折算匯率了，在用戶維度旁加上原幣種分組，直接算原幣。")) {
            assertNull(applyFollowUp(nativeMaxUser, nat, true), "Native edit must fail on already-native draft: " + nat);
            negativeChecks++;
        }

        // 5. Day-window adversarial cases (bounds, split digits, cutoffs, bare view, double keep)
        List<String> badDayEdits = List.of(
                "把天數拉成近1天看看，其餘照舊。", "把窗口調成近0天就行", "改查近366天，其他別變",
                "把天數拉成近1000天", "改查近 3 0 天，別的不用動。", "把窗口調成近 4\t8 天，別的照舊。",
                "只把時間改成最近 1\n2 天，可以重算一下嗎？", "把天數拉成近24小時看看，其餘照舊。",
                "把窗口調成近7天，截至現在", "改查近10天，包含今天", "改查近10天，精確48小時",
                "拉近20天，其餘照舊", "窗口拉近14天", "單看最近24天的數據。", "單看最近24天的數據，可以重算一下嗎？",
                "其餘照舊，把窗口調成近30天，其他不變。", "改查近10天，可以改成總金額嗎？",
                "把天數拉成近10天到20天，其餘照舊。");
        for (var bad : badDayEdits) {
            assertNull(applyFollowUp(withdrawMaxUser, bad, true), "False positive on bad day edit: " + bad);
            negativeChecks++;
        }

        // 6. Randomized injection of hidden extra constraints onto EVERY valid edit class
        String[] validBaseEdits = {
                "把天數拉成近48天看看，其餘照舊。",
                "改查近81天，別的不用動。",
                "只把时间改成最近7天，可以重算一下吗？",
                "指標換成加總金額，別看單筆最大了。",
                "如果改成統計每人的總額，結果是多少？",
                "同樣條件下，把最大值換成總和來算。",
                "要是改成求和而不是取最大，结果怎么样？",
                "不要做匯率換算，改成依用戶和原幣別分組算原幣金額。",
                "取消汇率换算，按用户和原币种一起分组，计算原币金额。",
                "直接按原币金额统计并去掉汇率换算，分组增加原币种。"
        };
        String[] hiddenInjections = {
                "只看成功", "排除失敗", "大於100", "單筆原始金額超過500", "只算原幣是歐元的",
                "線下櫃檯渠道的要剔除", "把電子錢包渠道的排除在外", "同一筆交易不要重複計算",
                "同筆訂單若有重複入帳要去掉重複", "只納入海外地區的交易", "每天早上八點到晚上六點",
                "改成入金", "改查近15天", "只限APP渠道", "截至現在", "按城市分組", "換成歐元", "去重"
        };
        for (var baseEdit : validBaseEdits) {
            for (var extra : hiddenInjections) {
                if (baseEdit.contains("天") && extra.contains("天")) {
                    // still a double-day contradiction
                }
                String prefixInj = extra + "，" + baseEdit;
                String suffixInj = baseEdit.replaceFirst("[。？?]$", "") + "，" + extra;
                assertNull(applyFollowUp(withdrawMaxUser, prefixInj, true), "Prefix injection leaked: " + prefixInj);
                assertNull(applyFollowUp(withdrawMaxUser, suffixInj, true), "Suffix injection leaked: " + suffixInj);
                negativeChecks += 2;
            }
        }

        // Extra randomized cross-axis sneak edits (combining 2 valid edits into one turn)
        for (int k = 0; k < 40; k++) {
            String dayPart = "改查近" + (2 + rng.nextInt(300)) + "天";
            String metricPart = rng.nextBoolean() ? "指標換成加總金額" : "改成求和";
            String combo = rng.nextBoolean() ? dayPart + "，" + metricPart : metricPart + "並" + dayPart;
            assertNull(applyFollowUp(withdrawMaxUser, combo, true), "Compound edit leaked: " + combo);
            negativeChecks++;
        }

        assertTrue(negativeChecks >= 400, "Expected >= 400 adversarial negative checks, got " + negativeChecks);
    }

    @Test
    void unsupportedFilterDiagnosticsCoverExcludeAndDedupWithoutFalsePositives() {
        String base = "按渠道統計最近58天的提款單筆最高金額，逐筆折U，";
        for (String excludeClause : List.of(
                "線下櫃檯渠道的要剔除", "线下柜台渠道的要剔除",
                "把電子錢包渠道的排除在外", "把电子钱包渠道的排除在外",
                "不算信用卡渠道的交易", "排除銀行轉帳這個渠道")) {
            var review = TradeFilterReview.read(UsdWithdrawalRule.compact(base + excludeClause), "zh-TW");
            assertNotNull(review, excludeClause);
            assertTrue(review.constraints().stream().map(UnsupportedConstraint::getMissingFieldOrCapability)
                    .anyMatch("EXCLUDE"::equals), excludeClause + " -> " + review.message());
            assertTrue(review.message().contains("已識別折算為 USD"), review.message());
        }
        for (String dedupClause : List.of(
                "同筆訂單若有重複入帳要去掉重複", "同笔订单若有重复入账要去掉重复",
                "同一筆交易不要重複計算", "同一笔交易不要重复计算",
                "重複的交易編號只算一次", "流水號相同的紀錄須先去重")) {
            var review = TradeFilterReview.read(UsdWithdrawalRule.compact(base + dedupClause), "zh-TW");
            assertNotNull(review, dedupClause);
            assertTrue(review.constraints().stream().map(UnsupportedConstraint::getMissingFieldOrCapability)
                    .anyMatch("DEDUP"::equals), dedupClause + " -> " + review.message());
            assertTrue(review.message().contains("已識別折算為 USD"), review.message());
        }
        // Negative checks: dimension removal & direction exclusion must NOT become EXCLUDE/DEDUP
        for (String benign : List.of(
                "去掉渠道維度", "移除渠道分組", "排除入金只算提款", "不計入金，改看提款",
                "按渠道統計最近58天的提款單筆最高金額，逐筆折U", "不重算以前的稿", "按渠道分組，取消按渠道")) {
            assertNull(TradeFilterReview.read(UsdWithdrawalRule.compact(benign), "zh-TW"), benign);
        }
    }

    private static String buildTurn1(String dir, String dim, String metric, int days, boolean fx, boolean trad) {
        String dirWord = dir.equals("WITHDRAW") ? (trad ? "出金" : "提款") : (trad ? "入金" : "充值");
        String dimWord = dim.equals("user_id") ? (trad ? "用戶" : "用户") : "渠道";
        String metricWord = switch (metric) {
            case "MAX" -> trad ? "單筆最高金額" : "单笔最高金额";
            case "MIN" -> trad ? "單筆最低金額" : "单笔最低金额";
            default -> trad ? "總金額" : "总金额";
        };
        if (fx) {
            return (trad ? "按" + dimWord + "統計最近" + days + "天的" + dirWord + metricWord + "，逐筆折U"
                    : "按" + dimWord + "统计最近" + days + "天的" + dirWord + metricWord + "，逐笔折U");
        }
        return trad
                ? "按" + dimWord + "和幣種分組統計最近" + days + "天的" + dirWord + metricWord + "，按原幣計算，不折算"
                : "按" + dimWord + "和币种分组统计最近" + days + "天的" + dirWord + metricWord + "，按原币计算，不折算";
    }

    private static String buildMetricEdit(String oldMetric, String targetMetric, List<String> dims, int idx, Random rng,
                                          String[] sumTw, String[] sumCn, String[] maxTerms, String[] minTerms,
                                          String[] keepPrefixes, String[] cancelPrefixes, String[] replaceVerbs) {
        String targetWord = switch (targetMetric) {
            case "SUM" -> rng.nextBoolean() ? sumTw[rng.nextInt(sumTw.length)] : sumCn[rng.nextInt(sumCn.length)];
            case "MAX" -> maxTerms[rng.nextInt(maxTerms.length)];
            default -> minTerms[rng.nextInt(minTerms.length)];
        };
        String oldWord = switch (oldMetric) {
            case "MAX" -> maxTerms[rng.nextInt(maxTerms.length)];
            case "MIN" -> minTerms[rng.nextInt(minTerms.length)];
            default -> sumTw[rng.nextInt(sumTw.length)];
        };
        int form = idx % 7;
        if (form == 0) {
            return "指標" + replaceVerbs[rng.nextInt(replaceVerbs.length)] + targetWord + "，"
                    + cancelPrefixes[rng.nextInt(cancelPrefixes.length)] + oldWord + "了。";
        } else if (form == 1) {
            return keepPrefixes[rng.nextInt(keepPrefixes.length)] + "，把" + oldWord
                    + replaceVerbs[rng.nextInt(replaceVerbs.length)] + targetWord + (rng.nextBoolean() ? "來算。" : "。");
        } else if (form == 2) {
            return "幫我從" + oldWord + "改成算" + targetWord + "。";
        } else if (form == 3) {
            return cancelPrefixes[rng.nextInt(cancelPrefixes.length)] + oldWord + "了，改成統計" + targetWord + "。";
        } else if (form == 4) {
            return "把指标从" + oldWord + "改成" + targetWord + "。";
        } else if (form == 5 && dims.size() == 1) {
            String entity = dims.get(0).equals("user_id") ? (rng.nextBoolean() ? "每人" : "每个用户") : "每渠道";
            return "如果改成統計" + entity + "的" + targetWord + "，結果是多少？";
        } else {
            return "要是改成" + targetWord + "而不是取" + oldWord + "，结果怎么样？";
        }
    }

    private static String buildNativeEdit(String dim, int idx, Random rng, String[] noFxPhrases,
                                          String[] origCalcPhrases, String[] ccyWords, String[] joiners) {
        String dimNoun = dim.equals("user_id") ? (rng.nextBoolean() ? "用戶" : "用户") : "渠道";
        String noFx = noFxPhrases[rng.nextInt(noFxPhrases.length)];
        String orig = origCalcPhrases[rng.nextInt(origCalcPhrases.length)];
        String ccy = ccyWords[rng.nextInt(ccyWords.length)];
        String join = joiners[rng.nextInt(joiners.length)];
        int form = idx % 6;
        if (form == 0) {
            return noFx + "，改成依" + dimNoun + join + ccy + "分組" + orig + "。";
        } else if (form == 1) {
            return noFx + "，按" + dimNoun + join + ccy + "一起分組，" + orig + "。";
        } else if (form == 2) {
            return noFx + "，能同時按" + dimNoun + "與" + ccy + "分組並計算原幣金額嗎？";
        } else if (form == 3) {
            return "改以原幣計算且不換算匯率，分組時請在" + dimNoun + "旁加上" + ccy + "。";
        } else if (form == 4) {
            return "保留原幣別金額、" + noFx + "，並以" + dimNoun + "及" + ccy + "一起分組。";
        } else {
            return "直接按原币金额统计并去掉汇率换算，分组增加" + ccy + "。";
        }
    }
}
