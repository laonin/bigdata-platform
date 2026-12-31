package com.bdp.feature.ai.service;

import com.bdp.feature.ai.dto.LlmDialogueOutput;
import com.bdp.feature.ai.dto.StructuredFeatureIntent;
import com.bdp.feature.dto.CrossSourceMetadataContext;

import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Deterministic post-LLM reconciliation for multi-dimension joint grouping.
 *
 * <p>Prevents small local models (e.g., 9B) from dropping an explicitly requested,
 * schema-approved grouping dimension such as {@code channel} or {@code user_id} when
 * 2 or 3 dimensions are requested together (for example {@code user_id + channel + currency}).
 *
 * <p>Strict safety guardrails:
 * <ul>
 *   <li>Only runs on clean {@code PRODUCE_INTENT} outputs with no clarification questions or unsupported constraints.</li>
 *   <li>Never auto-adds {@code currency} when omitted by the model (currency-mixing protection stays enforced by validator).</li>
 *   <li>Never auto-adds any dimension that is negated/removed/excluded by the user.</li>
 *   <li>Never converts a channel value filter (e.g., "APP 渠道", "only APP") into channel grouping.</li>
 *   <li>Never bypasses schema approval ({@code candidateDimensions} and {@code approvedFields}) or unsupported dimension checks.</li>
 *   <li>Preserves the model's exact dimension list order whenever nothing was dropped.</li>
 * </ul>
 */
final class JointDimensionReconciler {

    private JointDimensionReconciler() {
    }

    private static final String USER_NOUN = "(?:用[戶户](?:_?id)?|客[戶户](?:_?id)?|使用者|每[個个]?人|[帳账賬][號号戶户]|user(?:_?id)?|users|customers?|accounts?|ユーザー)";
    private static final String CHANNEL_NOUN = "(?:渠道|通道|channel(?:s)?|チャネル)";

    private static final Pattern USER_NEGATED = Pattern.compile(
            "(?:不(?:要|用|再|需|得)?(?:按|依|分|區分|区分|加|含|包括)?|取消|移除|去掉|去除|排除|剔除|刪[除掉]|删[除掉]|忽略|無需|无需|"
                    + "\\b(?:without|not\\s+(?:by|grouped\\s+by)|no\\s+grouping\\s+by|exclude|remove|drop)\\b)"
                    + "\\s*(?:按(?:照)?|依(?:據|据)?|每位|每[個个]?|各[個个]?)?\\s*" + USER_NOUN
                    + "|" + USER_NOUN + "\\s*(?:不[分按]|不要|不再|不分[組组]|不[參参]與|移除|取消|去掉)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern CHANNEL_NEGATED = Pattern.compile(
            "(?:不(?:要|用|再|需|得)?(?:按|依|分|區分|区分|加|含|包括)?|取消|移除|去掉|去除|排除|剔除|刪[除掉]|删[除掉]|忽略|無需|无需|"
                    + "\\b(?:without|not\\s+(?:by|grouped\\s+by)|no\\s+grouping\\s+by|exclude|remove|drop)\\b)"
                    + "\\s*(?:按(?:照)?|依(?:據|据)?|每[個个]?|各[個个]?)?\\s*" + CHANNEL_NOUN
                    + "|" + CHANNEL_NOUN + "\\s*(?:不[分按]|不要|不再|不分[組组]|不[參参]與|移除|取消|去掉|排除|剔除)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern CHANNEL_VALUE_FILTER = Pattern.compile(
            "(?:只算|僅算|仅算|只統計|只统计|僅統計|仅统计|只要|僅限|仅限|限定|只看|僅看|仅看|過濾|过滤|篩選|筛选)\\s*[a-z0-9_\\-]{1,16}\\s*(?:渠道|通道|端|channel)"
                    + "|(?:\\b(?:app|web|h5|ios|android|api|pc|mobile)\\s*(?:渠道|通道|端|channel))"
                    + "|channel\\s*(?:=|==|\\bin\\b|\\bis\\b)"
                    + "|\\bonly\\s+(?:for\\s+)?(?:app|web|h5|ios|android|api|pc)\\b",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern USER_POSITIVE = Pattern.compile(
            "(?:按(?:照)?|依(?:據|据)?|以|每位|每[個个]|各[個个]?|分[組组](?:用|[為为])?|[維维]度(?:[為为是:]|含|包括)?|粒度(?:[為为是:])?|"
                    + "增加|新增|加上|加入|[與与和及、]|\\b(?:by|per|each|grouped\\s+by|and)\\b)\\s*(?:每位|每[個个]?|各[個个]?)?\\s*" + USER_NOUN
                    + "|" + USER_NOUN + "\\s*(?:[與与和及、]|聯合[維维]度|联合维度|分[組组]|[維维]度|粒度|別|ごと)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern CHANNEL_POSITIVE = Pattern.compile(
            "(?:按(?:照)?|依(?:據|据)?|以|每[個个]|各[個个]?|分[組组](?:用|[為为])?|[維维]度(?:[為为是:]|含|包括)?|粒度(?:[為为是:])?|"
                    + "增加|新增|加上|加入|[與与和及、]|\\b(?:by|per|each|grouped\\s+by|and)\\b)\\s*(?:每[個个]?|各[個个]?)?\\s*" + CHANNEL_NOUN
                    + "|" + CHANNEL_NOUN + "\\s*(?:[與与和及、]|聯合[維维]度|联合维度|分[組组]|[維维]度|粒度|別|ごと)",
            Pattern.CASE_INSENSITIVE
    );

    static void reconcile(String userMessage,
                          LlmDialogueOutput output,
                          CrossSourceMetadataContext metadata,
                          Long preferredDatasourceId) {
        if (userMessage == null || userMessage.isBlank() || output == null || metadata == null) {
            return;
        }
        if (!"PRODUCE_INTENT".equals(output.getAction()) || output.getIntent() == null) {
            return;
        }
        if (!output.getUnsupportedConstraints().isEmpty() || !output.getClarificationQuestions().isEmpty()) {
            return;
        }
        CrossSourceMetadataContext.KafkaSourceSchema kafka = resolveKafka(output.getIntent(), metadata, preferredDatasourceId);
        if (kafka == null) {
            return;
        }

        List<String> candidateOrder = kafka.getCandidateDimensions() == null
                ? List.of() : kafka.getCandidateDimensions();
        Set<String> candidateSet = new LinkedHashSet<>(candidateOrder);
        Set<String> approvedFields = StructuredIntentValidator.extractApprovedFieldNames(kafka);

        StructuredFeatureIntent intent = output.getIntent();
        List<String> rawDims = intent.getDimensions();
        if (rawDims == null || rawDims.isEmpty()) {
            return;
        }

        // Normalize existing model dimensions; abort reconciliation if model emitted any unapproved dimension
        Set<String> currentDims = new LinkedHashSet<>();
        for (String d : rawDims) {
            if (d == null || d.isBlank()) continue;
            String trimmed = d.trim();
            if ("userid".equalsIgnoreCase(trimmed) && candidateSet.contains("user_id")
                    && candidateSet.stream().noneMatch("userid"::equalsIgnoreCase)
                    && approvedFields.stream().noneMatch("userid"::equalsIgnoreCase)) {
                trimmed = "user_id";
            }
            if (!candidateSet.contains(trimmed) || !approvedFields.contains(trimmed)) {
                return;
            }
            currentDims.add(trimmed);
        }
        if (currentDims.isEmpty()) {
            return;
        }

        String normalized = Normalizer.normalize(userMessage, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        Set<String> missingPositive = new LinkedHashSet<>();

        if (!currentDims.contains("user_id")
                && candidateSet.contains("user_id")
                && approvedFields.contains("user_id")
                && !USER_NEGATED.matcher(normalized).find()
                && USER_POSITIVE.matcher(normalized).find()) {
            missingPositive.add("user_id");
        }

        boolean ambiguousChannelCode = (normalized.contains("渠道代碼") || normalized.contains("渠道代码"))
                && approvedFields.stream().anyMatch(f -> "channelcode".equalsIgnoreCase(f.replace("_", "")));
        if (!currentDims.contains("channel")
                && candidateSet.contains("channel")
                && approvedFields.contains("channel")
                && !ambiguousChannelCode
                && !CHANNEL_NEGATED.matcher(normalized).find()
                && !CHANNEL_VALUE_FILTER.matcher(normalized).find()
                && CHANNEL_POSITIVE.matcher(normalized).find()) {
            missingPositive.add("channel");
        }

        if (missingPositive.isEmpty()) {
            return;
        }

        Set<String> merged = new LinkedHashSet<>(currentDims);
        merged.addAll(missingPositive);

        // If DailyTradeRule has an explicit dimension order for the exact same set, align with it;
        // otherwise order by canonical candidateDimensions schema order.
        String compact = UsdWithdrawalRule.compact(userMessage);
        List<String> explicitKeys = DailyTradeRule.explicitDimensions(compact);
        List<String> ordered;
        if (!explicitKeys.isEmpty() && explicitKeys.size() == merged.size() && merged.containsAll(explicitKeys)) {
            ordered = new ArrayList<>(explicitKeys);
        } else {
            ordered = new ArrayList<>(merged.size());
            for (String candidate : candidateOrder) {
                if (merged.contains(candidate) && !ordered.contains(candidate)) {
                    ordered.add(candidate);
                }
            }
            for (String dim : merged) {
                if (!ordered.contains(dim)) {
                    ordered.add(dim);
                }
            }
        }
        intent.setDimensions(ordered);
    }

    private static CrossSourceMetadataContext.KafkaSourceSchema resolveKafka(StructuredFeatureIntent intent,
                                                                             CrossSourceMetadataContext metadata,
                                                                             Long preferredDatasourceId) {
        List<CrossSourceMetadataContext.KafkaSourceSchema> sources = metadata.getKafkaSources();
        if (sources == null || sources.isEmpty()) {
            return null;
        }
        if (preferredDatasourceId != null) {
            return sources.stream()
                    .filter(k -> preferredDatasourceId.equals(k.getDatasourceId()))
                    .findFirst()
                    .orElse(null);
        }
        if (sources.size() == 1) {
            return sources.get(0);
        }
        if (intent != null && intent.getSourceDatasourceCode() != null && !intent.getSourceDatasourceCode().isBlank()) {
            String code = intent.getSourceDatasourceCode().trim();
            return sources.stream()
                    .filter(k -> code.equalsIgnoreCase(k.getDatasourceCode()))
                    .findFirst()
                    .orElse(null);
        }
        return null;
    }
}
