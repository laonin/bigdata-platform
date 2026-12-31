package com.bdp.feature.ai.service;

import com.bdp.feature.ai.dto.StructuredFeatureIntent;
import com.bdp.feature.dto.CrossSourceMetadataContext.KafkaSourceSchema;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import static com.bdp.feature.ai.service.AiLocalizedTextBuilder.msg;

/** Explicit omissions cannot be filled by an earlier turn or by a guessed model proposal. */
final class TradeRequestGaps {
    private TradeRequestGaps() {}

    private static final Pattern UNDECIDED_PERIOD = Pattern.compile(
            "(?:[週周]期|[時时][間间]|[視视]窗|窗口|期[間间]|[時时]段)(?:[還还]|尚)?(?:要|需|待)?"
            + "(?:再定|再[確确][認认]|再決定|再决定|未定|待定|未[確确]定|[沒没]定|未決|未决)"
            + "|(?:window|period|duration)(?:is)?(?:tbd|undecided|notset|tobedecided)|期間(?:は|が)?未定");
    private static final String TIER = "(?:[會会][員员]|用[戶户]|vip)(?:等[級级]|[級级][別别]|[層层][級级])"
            + "|(?:member(?:ship)?|user|vip)_?(?:level|tier|rank)|会員ランク";
    private static final Pattern TIER_GROUP = Pattern.compile(
            "(?:按|依|每[個个]?|增加|新增|加入|加上|[維维]度[用為为]?|分[組组][用為为]?|by|add|per)(?:" + TIER + ")"
            + "|(?:" + TIER + ")(?:[維维]度|分[組组]|別|dimension|grouping)");
    private static final Pattern TIER_FIELD = Pattern.compile(TIER);

    static String review(String text, String loc, KafkaSourceSchema source, StructuredFeatureIntent proposal) {
        boolean pending = UNDECIDED_PERIOD.matcher(text).find();
        boolean tier = TIER_GROUP.matcher(text).find();
        if (!tier && !pending) return null;
        String issue = "";
        if (tier) {
            Set<String> fields = StructuredIntentValidator.extractApprovedFieldNames(source);
            var keys = source.getCandidateDimensions().stream().filter(fields::contains)
                    .filter(key -> TIER_FIELD.matcher(key.toLowerCase(Locale.ROOT)).matches()).distinct().toList();
            if (keys.isEmpty()) {
                issue = msg(loc,
                        "來源沒有可核對的會員等級維度。請補齊欄位映射並核准分組，或選用已有此維度的來源。未產稿。",
                        "来源没有可核对的会员等级维度。请补齐字段映射并核准分组，或选用已有此维度的来源。未生成草稿。",
                        "会員ランクの集計キーが未確認です。列と集計の設定を確認するか、対応するソースを選択してください。下書きはありません。",
                        "No verified membership tier dimension. Map and approve a grouping field or select a source that has one. No draft.");
            } else if (keys.size() > 1 || proposal != null && !proposal.getDimensions().contains(keys.get(0))) {
                issue = msg(loc,
                        "尚未核實會員等級分組。請指定要使用的等級欄位，未產稿。",
                        "尚未核实会员等级分组。请指定要使用的等级字段，未生成草稿。",
                        "会員ランク別の集計を確認できません。ランク列を指定してください。下書きはありません。",
                        "Membership tier grouping is unverified. Specify the tier field. No draft.");
            }
        }
        if (pending) issue += msg(loc,
                "統計期間尚未決定。請指定要統計多長的時間（數字及單位）。",
                "统计时间尚未决定。请指定要统计多长时间（数字和单位）。",
                "集計期間が未定です。長さと単位を指定してください。",
                "The period is undecided. What duration and unit should be used?");
        if (issue.isEmpty()) return null;
        var period = TradeWindow.read(text);
        if (!pending && period != null && !period.days() && !period.accepted(text)) issue += " " + period.explain(loc);
        String duration = !pending && period != null && period.days() && !period.multiple()
                ? period.literal() + " · " : "";
        return duration + TradeIntentCheck.confirmedTerms(text, TradeScope.read(text), loc) + " " + issue;
    }
}
