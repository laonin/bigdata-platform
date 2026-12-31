package com.bdp.feature.ai.service;

import com.bdp.feature.ai.dto.LlmDialogueOutput;
import com.bdp.feature.ai.dto.StructuredFeatureIntent;
import com.bdp.feature.ai.dto.UnsupportedConstraint;
import com.bdp.feature.ai.provider.LlmInvocationException;
import com.bdp.feature.ai.skill.FeatureDevSkillRegistry;
import com.bdp.feature.dto.CrossSourceMetadataContext;
import com.bdp.feature.service.FeatureBindings;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.text.Normalizer;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic server-side whitelist & universal multi-language guardrail validator for structured LLM intents.
 *
 * Guarantees:
 * - Never relies solely on LLM self-reporting (additionalFilterFields / unsupportedConstraints).
 * - Blocks unsupported row-level filters (specific channel value, specific coin/currency value, numeric threshold,
 *   missing order success/failure status) across zh-TW, zh-CN, ja, and en.
 * - Enforces USD-only FX conversion whitelist, numeric metric field type checks, approved targetTable whitelist,
 *   COUNT+FX rejection, and semantic-parity window restrictions (ROLLING & additive LIFETIME only).
 * - Produces concise, Markdown-free localized plain-text replies grounded strictly in validated state.
 */
@Component
public class StructuredIntentValidator {

    private static final long MIN_WINDOW_SECONDS = 60L;
    private static final long MAX_WINDOW_SECONDS = 365L * 86400L;

    // 1. Order success/failure status filter across zh-TW / zh-CN / ja / en (including "成功的出金总笔数")
    private static final Pattern ORDER_STATUS_FILTER_PATTERN = Pattern.compile(
            "(排除失敗|排除失败|過濾失敗|过滤失败|剔除失敗|剔除失败|去掉失敗|去掉失败|去除失敗|去除失败|"
                    + "失敗訂單|失败订单|失敗的|失败的|成功訂單|成功订单|成功的|成功出金|成功入金|成功交易|成功筆數|成功笔数|成功金額|成功金额|"
                    + "(?:只|僅|仅)(?:看|要|算|計|计|統計|统计|保留)?成功|成功狀態|成功状态|訂單狀態|订单状态|"
                    + "成功した|失敗を除外|失敗除外|成功のみ|ステータス|"
                    + "failed\\s+order|exclude\\s+failed|without\\s+failed|only\\s+success|successful\\s+(withdraw|deposit|order|tx|transaction|count|amount)|"
                    + "succeeded\\s+(withdraw|deposit|order)|order_status|tx_status|is_success|"
                    + "(?:status|state|result_code|success|[狀状][態态])\\s*(?:[=:<>!]|為|为|等[於于]|\\bin\\b))",
            Pattern.CASE_INSENSITIVE
    );

    // Require a transaction noun or an explicit filter. "Please complete the report" is not a filter.
    private static final Pattern COMPLETION_FILTER = Pattern.compile(
            "(?:[已未]完成的?|完成的)(?:交易|[訂订][單单]|充值|入金|出金|提[現现])"
                    + "|(?:只|[僅仅])(?:保留|看|算|[統统][計计])(?:[已未]完成|完成(?:交易|[訂订][單单]))"
                    + "|(?:交易|[訂订][單单])(?:已|未)完成"
                    + "|完了(?:した|済みの?)(?:取引|注文|入金|出金)|(?:取引|注文)完了のみ"
                    + "|\\bcompleted\\s+(?:transactions?|orders?|deposits?|withdrawals?|payments?)\\b",
            Pattern.CASE_INSENSITIVE);

    // 2. Specific channel value filter (NOT grouping!) across zh-TW / zh-CN / ja / en
    private static final Pattern CHANNEL_VALUE_FILTER_PATTERN = Pattern.compile(
            "((只算|僅算|仅算|只統計|只统计|僅統計|仅统计|只要|僅限|仅限|限定|只看|僅看|仅看|過濾|过滤|篩選|筛选)\\s*[A-Za-z0-9_\\-]{1,16}\\s*(渠道|通道|端|channel))|"
                    + "((APP|WEB|H5|IOS|ANDROID|API|PC|MOBILE)\\s*(渠道|通道|端|channel))|"
                    + "(channel\\s*(=|==|in|is)\\s*['\"]?[A-Za-z0-9_\\-]+)|"
                    + "(\\bonly\\s+(for\\s+)?(app|web|h5|ios|android|api|pc)\\b(\\s+channel)?)|"
                    + "((APP|WEB|H5|IOS|ANDROID|API)\\s*(チャネル|チャンネル)?\\s*(のみ|限定))",
            Pattern.CASE_INSENSITIVE
    );

    // 3. Specific single-currency/coin row filter (distinct from FX conversion!) across zh-TW / zh-CN / ja / en
    private static final Pattern CURRENCY_VALUE_FILTER_PATTERN = Pattern.compile(
            "((只算|僅算|仅算|只統計|只统计|僅統計|仅统计|只要|僅限|仅限|限定|只看|僅看|仅看)\\s*(BTC|ETH|USDT|USDC|USD|SOL|BNB|XRP|DOGE|TRX))|"
                    + "(currency\\s*(=|==|in|is)\\s*['\"]?[A-Za-z]{3,6})|"
                    + "(\\bonly\\s+(btc|eth|usdt|usdc|usd|sol|bnb)\\b)|"
                    + "((BTC|ETH|USDT|USDC|USD|SOL|BNB)\\s*(のみ|限定))",
            Pattern.CASE_INSENSITIVE
    );

    // 4. Numeric threshold filter (e.g. "單筆金額大於5000", "amount > 5000", "5000以上")
    private static final Pattern NUMERIC_THRESHOLD_PATTERN = Pattern.compile(
            "((單筆|单笔|金額|金额|出金金額|出金金额|入金金額|入金金额|amount|value|single\\s+tx)?\\s*"
                    + "(大於|大于|超過|超过|高於|高于|不小於|不小于|至少|小於|小于|低於|低于|不超過|不超过|>=|<=|>|<|"
                    + "greater\\s+than|more\\s+than|above|over|at\\s+least|less\\s+than|below|under)\\s*"
                    + "(?!0(?:\\b|\\.0+\\b))\\d+(?:\\.\\d+)?)|"
                    + "((?<!近)(?<!過去)(?<!过去)(?<!改)\\b\\d{2,}(?:\\.\\d+)?\\s*(以上|以下|超|未満|元以上|美金以上|美元以上))",
            Pattern.CASE_INSENSITIVE
    );

    // 5. Non-USD target FX currencies across zh-TW / zh-CN / ja / en
    private static final Pattern NON_USD_CURRENCY_PATTERN = Pattern.compile(
            "(\\b(EUR|JPY|GBP|CNY|RMB|HKD|SGD|KRW|TWD|AUD|CAD|CHF)\\b|歐元|欧元|ユーロ|日元|日圓|英鎊|英镑|人民幣|人民币|港幣|港币|新台幣|台幣|韓元|韩元)",
            Pattern.CASE_INSENSITIVE
    );

    // 6. Code / SQL injection guard
    private static final Pattern CODE_INJECTION_PATTERN = Pattern.compile(
            "(import\\s+java\\.|System\\.exit|Runtime\\.getRuntime|SELECT\\s+\\*|DROP\\s+TABLE|DELETE\\s+FROM|<script)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Set<String> STATUS_COLUMN_NAMES = Set.of(
            "status", "order_status", "tx_status", "state", "is_success", "success", "result_code", "order_state"
    );

    private static final Set<String> NUMERIC_COLUMN_TYPES = Set.of(
            "DECIMAL", "DOUBLE", "FLOAT", "BIGINT", "INT", "INTEGER", "LONG", "NUMBER", "NUMERIC", "SHORT"
    );

    private final ObjectMapper objectMapper;

    public StructuredIntentValidator(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public record ValidationOutcome(
            String status, // READY_FOR_DRAFT | NEEDS_CLARIFICATION | REJECTED
            String assistantReply,
            List<String> clarificationQuestions,
            List<UnsupportedConstraint> unsupportedConstraints,
            List<String> validationIssues,
            StructuredFeatureIntent validatedIntent,
            CrossSourceMetadataContext.KafkaSourceSchema resolvedKafka,
            CrossSourceMetadataContext.HBaseLookupSchema resolvedLookup
    ) {
    }

    public LlmDialogueOutput parseStrictJson(String rawJson, String providerId, String modelName) {
        try {
            LlmDialogueOutput parsed = objectMapper.readValue(rawJson, LlmDialogueOutput.class);
            if (parsed == null || parsed.getAction() == null || parsed.getAction().isBlank()) {
                throw new IllegalArgumentException("Missing required field 'action'");
            }
            String action = parsed.getAction().trim().toUpperCase(Locale.ROOT);
            if (!Set.of("PRODUCE_INTENT", "CLARIFY", "REJECT").contains(action)) {
                throw new IllegalArgumentException("Invalid action: " + action);
            }
            parsed.setAction(action);
            return parsed;
        } catch (Exception ex) {
            throw new LlmInvocationException(
                    "LLM_INVALID_OUTPUT",
                    "Model output did not conform to the structured intent contract",
                    502,
                    Map.of("providerId", providerId, "modelName", modelName)
            );
        }
    }

    public ValidationOutcome validate(String userMessage,
                                      String requestedLocale,
                                      LlmDialogueOutput output,
                                      CrossSourceMetadataContext metadata,
                                      FeatureDevSkillRegistry.SkillDefinition skill,
                                      Long preferredDatasourceId,
                                      String preferredStorageType,
                                      String preferredTargetTable) {
        return validate(userMessage, requestedLocale, output, metadata, skill, preferredDatasourceId,
                preferredStorageType, preferredTargetTable, null, false, null);
    }

    ValidationOutcome validate(String userMessage, String requestedLocale, LlmDialogueOutput output,
                               CrossSourceMetadataContext metadata, FeatureDevSkillRegistry.SkillDefinition skill,
                               Long preferredDatasourceId, String preferredStorageType, String preferredTargetTable,
                               Long verifiedSinkId, boolean explicitSink, StructuredFeatureIntent previous) {
        return validate(userMessage, requestedLocale, output, metadata, skill, preferredDatasourceId,
                preferredStorageType, preferredTargetTable, verifiedSinkId, explicitSink, previous, false);
    }

    ValidationOutcome validate(String userMessage, String requestedLocale, LlmDialogueOutput output,
                               CrossSourceMetadataContext metadata, FeatureDevSkillRegistry.SkillDefinition skill,
                               Long preferredDatasourceId, String preferredStorageType, String preferredTargetTable,
                               Long verifiedSinkId, boolean explicitSink, StructuredFeatureIntent previous, boolean platformRule) {
        String loc = AiLocalizedTextBuilder.resolveLocale(requestedLocale, userMessage);
        List<String> questions = sanitizeList(output.getClarificationQuestions());
        List<UnsupportedConstraint> unsupported = sanitizeConstraints(output.getUnsupportedConstraints());
        List<String> issues = new ArrayList<>();

        // Guard 0: Reject raw script/SQL smuggling
        if (containsInjectedCode(output)) {
            unsupported.add(new UnsupportedConstraint(
                    "executable_code_output",
                    "structured_intent_only",
                    AiLocalizedTextBuilder.msg(loc,
                            "模型輸出包含疑似可執行腳本或 SQL 語句，已依安全契約攔截。",
                            "模型输出包含疑似可执行脚本或 SQL 语句，已按安全契约拦截。",
                            "モデル出力に実行コードまたは SQL 断片が含まれたためブロックしました。",
                            "Blocked model output containing raw script or SQL statements.")
            ));
            return new ValidationOutcome(
                    "REJECTED",
                    AiLocalizedTextBuilder.buildRejectedSummary(loc, unsupported),
                    questions,
                    unsupported,
                    List.of("Raw script/SQL content is forbidden in model structured output"),
                    null, null, null
            );
        }

        // Guard 1: Active Kafka datasource required
        if (metadata == null || metadata.getKafkaSources().isEmpty()) {
            issues.add("No ACTIVE Kafka datasource found in approved metadata");
            unsupported.add(new UnsupportedConstraint(
                    "kafka_source",
                    "ACTIVE KAFKA datasource",
                    AiLocalizedTextBuilder.msg(loc,
                            "目前平臺沒有已啟用的 Kafka 數據源，請先於數據源管理註冊 Kafka 資產。",
                            "当前平台没有已启用的 Kafka 数据源，请先在数据源管理注册 Kafka 资产。",
                            "有効な Kafka データソースが未登録です。先にデータソース管理で登録してください。",
                            "No ACTIVE Kafka datasource is registered. Register a Kafka datasource first.")
            ));
            return new ValidationOutcome(
                    "REJECTED",
                    AiLocalizedTextBuilder.buildRejectedSummary(loc, unsupported),
                    questions,
                    unsupported,
                    issues,
                    null, null, null
            );
        }

        CrossSourceMetadataContext.KafkaSourceSchema resolvedKafka = resolveKafka(
                output.getIntent(), metadata, preferredDatasourceId);
        if ((preferredDatasourceId != null && !preferredDatasourceId.equals(resolvedKafka.getDatasourceId()))
                || (preferredDatasourceId == null && metadata.getKafkaSources().size() > 1)) {
            String question = AiLocalizedTextBuilder.msg(loc, "請選擇本次使用的 Kafka 來源。", "请选择本次使用的 Kafka 来源。",
                    "使用する Kafka ソースを選択してください。", "Select the Kafka source for this request.");
            return new ValidationOutcome("NEEDS_CLARIFICATION", question, List.of(question), List.of(),
                    List.of("Kafka source selection required"), null, null, null);
        }
        Map<String, String> approvedFieldTypes = extractApprovedFieldTypes(resolvedKafka);
        Set<String> approvedFields = approvedFieldTypes.keySet();
        String resolvedTable = resolveTableName(resolvedKafka);
        Set<String> candidateSet = new LinkedHashSet<>(resolvedKafka.getCandidateDimensions());

        // ==================== Universal Multi-Language Programmatic Guardrails ====================
        // Runs BEFORE honoring PRODUCE_INTENT so even if the LLM ignores/misclassifies a constraint, server blocks it.
        String msgText = userMessage == null ? "" : userMessage.trim();

        // A provider can omit additionalFilterFields. Verify the request even when a candidate column exists.
        String normalized = Normalizer.normalize(msgText, Normalizer.Form.NFKC);
        boolean completion = COMPLETION_FILTER.matcher(normalized).find();
        if (completion || ORDER_STATUS_FILTER_PATTERN.matcher(normalized).find()) {
            boolean candidate = hasStatusColumn(approvedFields);
            unsupported.clear();
            String label = completion
                    ? AiLocalizedTextBuilder.msg(loc, "交易完成狀態", "交易完成状态", "取引の完了状態", "Transaction completion status")
                    : AiLocalizedTextBuilder.msg(loc, "依訂單成功／失敗狀態過濾", "按订单成功／失败状态过滤", "注文成功／失敗ステータスでの絞り込み", "Order success/failure status filter");
            String reason = (completion ? label + " · " : "") + statusReason(loc, candidate);
            unsupported.add(new UnsupportedConstraint(label, candidate ? "status_filter" : "order_status / status", reason));
            String request = UsdWithdrawalRule.compact(msgText);
            var period = TradeWindow.read(request);
            String advice = statusRecovery(loc);
            if (period != null && !period.days() && !period.accepted(request)) {
                String terms = TradeIntentCheck.confirmedTerms(request, TradeScope.read(request), loc);
                String boundary = period.explain(loc);
                questions = List.of(advice, boundary);
                advice += " " + terms + " " + boundary;
            } else {
                questions = List.of(advice);
            }
            issues.add(candidate ? "Unverified status mapping and unsupported status filter" : "Missing order status column in approved schema");
            return new ValidationOutcome(
                    "NEEDS_CLARIFICATION",
                    reason + " " + advice,
                    questions, unsupported, issues, null, resolvedKafka, null
            );
        }

        // Distinguish filter operands from the FX target before scanning for currency names.
        var filters = TradeFilterReview.read(UsdWithdrawalRule.compact(msgText), loc);
        if (filters != null && !"REJECT".equals(output.getAction())) {
            return new ValidationOutcome("NEEDS_CLARIFICATION", filters.message(), List.of(filters.message()),
                    filters.constraints(), List.of("Unsupported trade filters"), null, resolvedKafka, null);
        }

        // Guard 2b: Specific channel value filter (must NOT silently turn into grouping by channel!)
        Matcher chanMatcher = CHANNEL_VALUE_FILTER_PATTERN.matcher(msgText);
        if (!msgText.isBlank() && chanMatcher.find()) {
            String matchedExpr = chanMatcher.group().trim();
            unsupported.clear();
            unsupported.add(new UnsupportedConstraint(
                    matchedExpr,
                    "row_value_filter(channel)",
                    AiLocalizedTextBuilder.msg(loc,
                            "目前確定性編譯器僅支援 biz_type 與 amount > 0 過濾，尚不支援指定單一渠道值（" + matchedExpr + "）的精確篩選，亦不會自動改成按渠道分組。",
                            "当前确定性编译器仅支持 biz_type 与 amount > 0 过滤，暂不支持指定单一渠道值（" + matchedExpr + "）的精确筛选，也不会自动改成按渠道分组。",
                            "現在のコンパイラは biz_type と amount > 0 のみ対応しており、特定チャネル値（" + matchedExpr + "）での絞り込みには未対応です（チャネル別グループ化へ勝手に変換しません）。",
                            "The deterministic compiler currently supports only biz_type and amount > 0 filters; exact channel value filtering (" + matchedExpr + ") is not yet supported and will not be silently converted into channel grouping.")
            ));
            questions = List.of(AiLocalizedTextBuilder.msg(loc,
                    "請問您要改為「按 channel 維度分組統計全渠道」，還是待系統支援精確渠道值過濾後再建立？",
                    "请问您要改为「按 channel 维度分组统计全渠道」，还是待系统支持精确渠道值过滤后再创建？",
                    "全チャネルを channel ディメンションでグループ化集計しますか、それとも値フィルタ対応後に作成しますか？",
                    "Would you like to group by the channel dimension across all channels instead, or wait until exact value filtering is supported?"));
            issues.add("Unsupported channel value filter: " + matchedExpr);
            return new ValidationOutcome(
                    "NEEDS_CLARIFICATION",
                    AiLocalizedTextBuilder.buildClarifySummary(loc, unsupported, questions),
                    questions, unsupported, issues, null, resolvedKafka, null
            );
        }

        // Guard 2c: Specific single-currency value filter (e.g. "只算 BTC")
        Matcher coinMatcher = CURRENCY_VALUE_FILTER_PATTERN.matcher(
                msgText.replaceAll("([仅僅])(?=\\s*[A-Za-z]{3,6}\\b)", "$1算"));
        if (!msgText.isBlank() && coinMatcher.find()) {
            String matchedExpr = coinMatcher.group().trim();
            unsupported.clear();
            unsupported.add(new UnsupportedConstraint(
                    matchedExpr,
                    "row_value_filter(currency)",
                    AiLocalizedTextBuilder.msg(loc,
                            "目前確定性編譯器尚不支援指定單一幣種值（" + matchedExpr + "）的列級篩選，僅支援按 currency 維度分組或透過 dim_fx_rate 統一折算為 USD。",
                            "当前确定性编译器暂不支持指定单一币种值（" + matchedExpr + "）的行级筛选，仅支持按 currency 维度分组或通过 dim_fx_rate 统一折算为 USD。",
                            "現在のコンパイラは特定通貨（" + matchedExpr + "）での行フィルタに未対応です。currency 別グループ化または dim_fx_rate による USD 換算のみ対応しています。",
                            "Single-currency row filtering (" + matchedExpr + ") is not yet supported by the compiler; only grouping by currency or converting all currencies to USD via dim_fx_rate is supported.")
            ));
            questions = List.of(AiLocalizedTextBuilder.msg(loc,
                    "幣別分組無法替代指定幣種篩選。保留這項限制時不會產稿。",
                    "币种分组无法替代指定币种过滤。保留这项限制时不会生成草稿。",
                    "通貨別の集計は通貨フィルターの代わりにはなりません。この条件のままでは未作成です。",
                    "Grouping by currency cannot replace a single-currency filter. No draft while this filter is required."));
            issues.add("Unsupported currency value filter: " + matchedExpr);
            return new ValidationOutcome(
                    "NEEDS_CLARIFICATION",
                    AiLocalizedTextBuilder.buildClarifySummary(loc, unsupported, questions),
                    questions, unsupported, issues, null, resolvedKafka, null
            );
        }

        // Guard 2d: Numeric threshold filter (e.g. "單筆金額大於 5000")
        // "over 3 hours" is a duration. Keep other thresholds in the sentence.
        String withoutPeriod = msgText.replaceAll("(?i)\\bover\\s+(?=\\d+\\s*(?:hours?|minutes?|days?)\\b)", "");
        Matcher threshMatcher = NUMERIC_THRESHOLD_PATTERN.matcher(withoutPeriod);
        if (!msgText.isBlank() && threshMatcher.find()) {
            String matchedExpr = threshMatcher.group().trim();
            unsupported.clear();
            unsupported.add(new UnsupportedConstraint(
                    matchedExpr,
                    "numeric_threshold_filter(amount)",
                    AiLocalizedTextBuilder.msg(loc,
                            "目前確定性編譯器僅內建 amount > 0 過濾，尚不支援自訂數值門檻條件（" + matchedExpr + "），為避免口徑偏差已攔截草稿生成。",
                            "当前确定性编译器仅内置 amount > 0 过滤，暂不支持自定义数值门槛条件（" + matchedExpr + "），为避免口径偏差已拦截草稿生成。",
                            "現在のコンパイラは amount > 0 のみ対応しており、数値しきい値条件（" + matchedExpr + "）には未対応のためドラフト生成を停止しました。",
                            "The deterministic compiler only supports amount > 0 and does not yet support custom numeric threshold filters (" + matchedExpr + ").")
            ));
            questions = List.of(AiLocalizedTextBuilder.msg(loc,
                    "是否先移除金額門檻（保留 amount > 0 全量口徑）生成草稿，或等待編譯器支援門檻過濾？",
                    "是否先移除金额门槛（保留 amount > 0 全量口径）生成草稿，或等待编译器支持门槛过滤？",
                    "金額しきい値を外して amount > 0 の全件でドラフトを作成しますか？",
                    "Would you like to proceed without the numeric threshold (using amount > 0), or wait until threshold filters are supported?"));
            issues.add("Unsupported numeric threshold filter: " + matchedExpr);
            return new ValidationOutcome(
                    "NEEDS_CLARIFICATION",
                    AiLocalizedTextBuilder.buildClarifySummary(loc, unsupported, questions),
                    questions, unsupported, issues, null, resolvedKafka, null
            );
        }

        // Guard 2e: Non-USD target currency request (e.g. EUR / JPY) — NEVER silently compile as USD!
        StructuredFeatureIntent raw = output.getIntent();
        String requestedNonUsd = detectNonUsdCurrency(msgText, raw);
        if (requestedNonUsd != null) {
            unsupported.clear();
            unsupported.add(new UnsupportedConstraint(
                    requestedNonUsd,
                    "fx_target_currency(USD_only)",
                    AiLocalizedTextBuilder.msg(loc,
                            "目前既有 HBase 匯率維表 dim_fx_rate 僅提供美元匯率（usd_rate），不支援換算為 " + requestedNonUsd + "，平臺不會默默以 USD 出稿。",
                            "当前既有 HBase 汇率维表 dim_fx_rate 仅提供美元汇率（usd_rate），不支持换算为 " + requestedNonUsd + "，平台不会默默以 USD 出稿。",
                            "既存の HBase 為替表 dim_fx_rate は米ドル（usd_rate）のみ対応しており、" + requestedNonUsd + " 換算には非対応です（USD で代替生成しません）。",
                            "The existing HBase FX table dim_fx_rate only provides usd_rate (USD conversion) and cannot convert to " + requestedNonUsd + "; the platform will not silently emit a USD draft.")
            ));
            questions = List.of(AiLocalizedTextBuilder.msg(loc,
                    "請問要改為換算為 USD（關聯 dim_fx_rate.usd_rate），還是保持原幣種並按 currency 分組？",
                    "请问要改为换算为 USD（关联 dim_fx_rate.usd_rate），还是保持原币种并按 currency 分组？",
                    "USD 換算（dim_fx_rate.usd_rate）に変更するか、原通貨のまま currency 別グループ化にしますか？",
                    "Would you like to convert to USD via dim_fx_rate.usd_rate instead, or keep native currency grouped by currency?"));
            issues.add("Unsupported FX target currency: " + requestedNonUsd + " (only USD is supported)");
            return new ValidationOutcome(
                    "NEEDS_CLARIFICATION",
                    AiLocalizedTextBuilder.buildClarifySummary(loc, unsupported, questions),
                    questions, unsupported, issues, null, resolvedKafka, null
            );
        }

        String compact = UsdWithdrawalRule.compact(msgText);
        String gap = TradeRequestGaps.review(msgText, loc, resolvedKafka, raw);
        if (gap != null && !"REJECT".equals(output.getAction())) {
            return new ValidationOutcome("NEEDS_CLARIFICATION", gap, List.of(gap), List.of(),
                    List.of("Unresolved grouping or period"), null, resolvedKafka, null);
        }
        boolean grouped = TradeIntentCheck.byCurrency(compact);
        String missingCurrency = grouped ? CurrencyReview.unavailable(loc, approvedFields, candidateSet) : null;
        boolean rejected = "REJECT".equals(output.getAction());
        boolean diagnostic = rejected || "CLARIFY".equals(output.getAction()) || !unsupported.isEmpty() || !questions.isEmpty();
        var requestedWindow = TradeWindow.read(compact);
        boolean pendingTime = grouped && requestedWindow!=null && !requestedWindow.days()
                && !requestedWindow.accepted(compact) && !rejected;
        if (missingCurrency!=null || diagnostic && (pendingTime || !platformRule && CurrencyReview.related(unsupported,questions))) {
            String reason=missingCurrency!=null ? missingCurrency : CurrencyReview.guidance(loc, compact, approvedFields, metadata);
            return new ValidationOutcome(rejected ? "REJECTED" : "NEEDS_CLARIFICATION",
                    reason, List.of(reason), List.of(), List.of("Currency scope requires review"),
                    null, resolvedKafka, null);
        }

        // Guard 3: Honor model's explicit REJECT / CLARIFY or non-empty unsupportedConstraints
        if ("REJECT".equals(output.getAction())) {
            return new ValidationOutcome(
                    "REJECTED",
                    AiLocalizedTextBuilder.buildRejectedSummary(loc, unsupported),
                    questions, unsupported, issues, null, resolvedKafka, null
            );
        }
        if ("CLARIFY".equals(output.getAction()) || !unsupported.isEmpty()) {
            return new ValidationOutcome(
                    "NEEDS_CLARIFICATION",
                    AiLocalizedTextBuilder.buildClarifySummary(loc, unsupported, questions),
                    questions, unsupported, issues, null, resolvedKafka, null
            );
        }

        // Guard 4: Strict server-side validation of PRODUCE_INTENT fields
        if (raw == null) {
            issues.add("Missing structured intent object");
            questions = List.of(AiLocalizedTextBuilder.msg(loc,
                    "請指定分組維度（" + candidateSet + "）、統計指標與時間視窗。",
                    "请指定分组维度（" + candidateSet + "）、统计指标与时间窗口。",
                    "ディメンション（" + candidateSet + "）、集計指標、ウィンドウを指定してください。",
                    "Please specify dimensions (" + candidateSet + "), metric type, and time window."));
            return new ValidationOutcome(
                    "NEEDS_CLARIFICATION",
                    AiLocalizedTextBuilder.buildClarifySummary(loc, unsupported, questions),
                    questions, unsupported, issues, null, resolvedKafka, null
            );
        }

        // 4a. Reject ANY additionalFilterFields because the deterministic compiler only compiles biz_type + amount > 0
        List<String> extraFilters = raw.getAdditionalFilterFields().stream()
                .filter(f -> f != null && !f.isBlank())
                .map(String::trim)
                .filter(f -> !f.equalsIgnoreCase("biz_type") && !f.equalsIgnoreCase("amount"))
                .toList();
        if (!extraFilters.isEmpty()) {
            issues.add("Additional row-level filter fields are not supported by compiler: " + extraFilters);
            unsupported.add(new UnsupportedConstraint(
                    String.join(", ", extraFilters),
                    "additional_row_filters",
                    AiLocalizedTextBuilder.msg(loc,
                            "目前編譯器僅支援 biz_type 與 amount > 0 過濾，尚不支援對欄位 " + extraFilters + " 施加額外條件過濾，不可忽略條件直接出稿。",
                            "当前编译器仅支持 biz_type 与 amount > 0 过滤，暂不支持对字段 " + extraFilters + " 施加额外条件过滤，不可忽略条件直接出稿。",
                            "現在のコンパイラは biz_type と amount > 0 のみ対応しており、追加フィルタ項目 " + extraFilters + " は未対応です。",
                            "The compiler currently supports only biz_type and amount > 0 filters; additional filter fields " + extraFilters + " cannot be compiled or silently ignored.")
            ));
        }

        // 4b. Validate source datasource & table
        if (raw.getSourceDatasourceCode() != null && !raw.getSourceDatasourceCode().isBlank()) {
            boolean matchedKafka = resolvedKafka.getDatasourceCode().equalsIgnoreCase(raw.getSourceDatasourceCode().trim());
            if (!matchedKafka) {
                issues.add("Unapproved Kafka datasource: " + raw.getSourceDatasourceCode());
                unsupported.add(new UnsupportedConstraint(
                        raw.getSourceDatasourceCode(),
                        "sourceDatasourceCode",
                        AiLocalizedTextBuilder.msg(loc,
                                "指定的數據源不在核准的 ACTIVE Kafka 資產清單中。",
                                "指定的数据源不在核准的 ACTIVE Kafka 资产清单中。",
                                "指定されたデータソースは承認済み Kafka 一覧に存在しません。",
                                "Specified datasource is not in the approved ACTIVE Kafka registry.")
                ));
            }
        }

        if (raw.getSourceTable() != null && !raw.getSourceTable().isBlank()
                && !resolvedTable.equalsIgnoreCase(raw.getSourceTable().trim())) {
            issues.add("Unapproved source table '" + raw.getSourceTable() + "'; approved table is '" + resolvedTable + "'");
            unsupported.add(new UnsupportedConstraint(
                    raw.getSourceTable(),
                    "sourceTable",
                    AiLocalizedTextBuilder.msg(loc,
                            "核准數據源 " + resolvedKafka.getDatasourceCode() + " 僅支援表 " + resolvedTable + "。",
                            "核准数据源 " + resolvedKafka.getDatasourceCode() + " 仅支持表 " + resolvedTable + "。",
                            "承認済みソース " + resolvedKafka.getDatasourceCode() + " の対象テーブルは " + resolvedTable + " のみです。",
                            "Approved datasource " + resolvedKafka.getDatasourceCode() + " only exposes table " + resolvedTable + ".")
            ));
        }

        // Only an explicit field-only correction may inherit business conditions.
        // Source, job and sink equality is checked by the caller. Revalidate all fields below.
        String text = msgText.toLowerCase(Locale.ROOT).replaceAll("[\\s，。、,：:]", "");
        boolean fieldCorrection = maximumFieldCorrection(text);
        boolean sameFx = previous != null && previous.isUseFxConversion() == raw.isUseFxConversion()
                && (!previous.isUseFxConversion() || (UsdWithdrawalRule.sameMetric(previous)
                    && Objects.equals(previous.getFxLookupCode(), raw.getFxLookupCode())
                    && "USD".equals(previous.getTargetCurrency()) && "USD".equals(raw.getTargetCurrency())));
        boolean retainingWindow = fieldCorrection && sameFx
                && "ROLLING".equals(previous.getWindowType())
                && Objects.equals(previous.getSourceDatasourceCode(), resolvedKafka.getDatasourceCode())
                && Objects.equals(previous.getSourceTable(), resolvedTable);
        if (retainingWindow) {
            raw.setWindowType(previous.getWindowType());
            raw.setWindowUnit(previous.getWindowUnit());
            raw.setWindowValue(previous.getWindowValue());
            raw.setFilterBizType(previous.getFilterBizType());
        }

        // 4c. Validate dimensions against candidateDimensions whitelist
        List<String> validatedDims = new ArrayList<>();
        for (String d : raw.getDimensions()) {
            if (d == null || d.isBlank()) continue;
            String trimmed = d.trim();
            if ("userid".equalsIgnoreCase(trimmed) && candidateSet.contains("user_id")
                    && candidateSet.stream().noneMatch("userid"::equalsIgnoreCase)
                    && approvedFields.stream().noneMatch("userid"::equalsIgnoreCase)) {
                trimmed = "user_id";
            }
            if (!candidateSet.contains(trimmed)) {
                issues.add("Dimension '" + trimmed + "' is not in candidateDimensions whitelist " + candidateSet);
                unsupported.add(new UnsupportedConstraint(
                        trimmed,
                        "candidateDimensions",
                        AiLocalizedTextBuilder.msg(loc,
                                "欄位 " + trimmed + " 不在核准候選維度白名單 " + candidateSet + " 內。",
                                "字段 " + trimmed + " 不在核准候选维度白名单 " + candidateSet + " 内。",
                                "カラム " + trimmed + " は承認済みディメンション候補 " + candidateSet + " に含まれません。",
                                "Dimension '" + trimmed + "' is not in approved candidateDimensions " + candidateSet + ".")
                ));
            } else if (!validatedDims.contains(trimmed)) {
                validatedDims.add(trimmed);
            }
        }
        if (validatedDims.isEmpty()) {
            issues.add("At least one approved dimension is required");
            questions.add(AiLocalizedTextBuilder.msg(loc,
                    "請指定至少一個核准分組維度：" + candidateSet,
                    "请指定至少一个核准分组维度：" + candidateSet,
                    "承認済みディメンションを 1 つ以上指定してください：" + candidateSet,
                    "Please specify at least one approved dimension: " + candidateSet));
        }

        // 4d. Validate metricType & numeric metric field type
        String metricType = normalizeUpper(raw.getMetricType());
        if (!skill.supportedMetrics().contains(metricType)) {
            issues.add("Unsupported metricType in AI compiler: " + metricType);
            unsupported.add(new UnsupportedConstraint(
                    metricType,
                    "metricType",
                    AiLocalizedTextBuilder.msg(loc,
                            "目前 AI 對話確定性編譯器僅支援語義完全對齊的指標 " + skill.supportedMetrics() + "，不支援 " + metricType + "。",
                            "当前 AI 对话确定性编译器仅支持语义完全对齐的指标 " + skill.supportedMetrics() + "，不支持 " + metricType + "。",
                            "AI 対話コンパイラが対応する指標は " + skill.supportedMetrics() + " のみで、" + metricType + " は未対応です。",
                            "AI dialogue compiler supports only semantically aligned metrics " + skill.supportedMetrics() + "; " + metricType + " is not supported.")
            ));
        }

        String amountField = (raw.getAmountField() == null || raw.getAmountField().isBlank())
                ? "amount" : raw.getAmountField().trim();
        // COUNT uses the same positive amount predicate as monetary metrics.
        if (!approvedFields.contains(amountField)) {
            issues.add("Metric field '" + amountField + "' does not exist in approved fields " + approvedFields);
            unsupported.add(new UnsupportedConstraint(
                    amountField,
                    "approvedFields",
                    AiLocalizedTextBuilder.msg(loc,
                            "表 " + resolvedTable + " 不存在欄位 " + amountField + "（現有欄位：" + approvedFields + "）。",
                            "表 " + resolvedTable + " 不存在字段 " + amountField + "（现有字段：" + approvedFields + "）。",
                            "テーブル " + resolvedTable + " にカラム " + amountField + " は存在しません（利用可能：" + approvedFields + "）。",
                            "Field '" + amountField + "' does not exist in table " + resolvedTable + " (available: " + approvedFields + ").")
            ));
        } else {
            String colType = approvedFieldTypes.getOrDefault(amountField, "").toUpperCase(Locale.ROOT);
            if (!isNumericType(colType)) {
                issues.add("Metric field '" + amountField + "' has non-numeric type '" + colType + "'");
                unsupported.add(new UnsupportedConstraint(
                        amountField,
                        "numeric_field_required",
                        AiLocalizedTextBuilder.msg(loc,
                                "欄位 " + amountField + " 型別為 " + colType + "，無法執行數值聚合 " + metricType + "。",
                                "字段 " + amountField + " 类型为 " + colType + "，无法执行数值聚合 " + metricType + "。",
                                "カラム " + amountField + " は " + colType + " 型のため数値集計 " + metricType + " に使用できません。",
                                "Field '" + amountField + "' is of non-numeric type " + colType + " and cannot be used for " + metricType + ".")
                ));
            }
        }

        // 4e. Validate windowType, windowSizeSeconds, and metric+window semantic parity
        String windowType = normalizeUpper(raw.getWindowType());
        if (!skill.supportedWindowTypes().contains(windowType)) {
            issues.add("Unsupported windowType in AI compiler: " + windowType);
            unsupported.add(new UnsupportedConstraint(
                    windowType,
                    "windowType",
                    AiLocalizedTextBuilder.msg(loc,
                            "目前 AI 對話確定性編譯器僅支援即時與離線語義完全對齊的視窗類型 " + skill.supportedWindowTypes() + "，暫不支援 " + windowType + "。",
                            "当前 AI 对话确定性编译器仅支持实时与离线语义完全对齐的窗口类型 " + skill.supportedWindowTypes() + "，暂不支持 " + windowType + "。",
                            "AI 対話コンパイラはリアルタイム／オフライン整合が保証された " + skill.supportedWindowTypes() + " のみ対応しており、" + windowType + " は未対応です。",
                            "AI dialogue compiler currently supports only " + skill.supportedWindowTypes() + " with guaranteed real-time/offline parity; " + windowType + " is blocked.")
            ));
        }

        if ("LIFETIME".equals(windowType) && !Set.of("SUM", "COUNT").contains(metricType)) {
            issues.add("LIFETIME T0 baseline stitching only supports additive SUM/COUNT, not " + metricType);
            unsupported.add(new UnsupportedConstraint(
                    "LIFETIME + " + metricType,
                    "lifetime_additive_metric_only",
                    AiLocalizedTextBuilder.msg(loc,
                            "歷史至今（LIFETIME）T0 離線拼接僅支援可加性指標 SUM／COUNT，不支援 " + metricType + "；若需 " + metricType + " 請改用滾動視窗（ROLLING）。",
                            "历史至今（LIFETIME）T0 离线拼接仅支持可加性指标 SUM／COUNT，不支持 " + metricType + "；如需 " + metricType + " 请改用滚动窗口（ROLLING）。",
                            "LIFETIME の T0 結合は加法指標 SUM／COUNT のみ対応しています。" + metricType + " は ROLLING ウィンドウで指定してください。",
                            "LIFETIME T0 stitching supports only additive metrics (SUM/COUNT), not " + metricType + ". Use a ROLLING window for " + metricType + ".")
            ));
        }

        long windowSizeSeconds = resolveWindowSizeSeconds(windowType, raw.getWindowValue(), raw.getWindowUnit());
        if ("ROLLING".equals(windowType)) {
            if (windowSizeSeconds < MIN_WINDOW_SECONDS || windowSizeSeconds > MAX_WINDOW_SECONDS) {
                issues.add("Invalid rolling window size seconds: " + windowSizeSeconds);
                unsupported.add(new UnsupportedConstraint(
                        String.valueOf(windowSizeSeconds) + "s",
                        "windowSizeSeconds(60..31536000)",
                        AiLocalizedTextBuilder.msg(loc,
                                "滾動視窗長度必須介於 1 分鐘至 365 天之間（例如 7 天或 30 天）。",
                                "滚动窗口长度必须介于 1 分钟至 365 天之间（例如 7 天或 30 天）。",
                                "ローリングウィンドウは 1 分〜365 日の範囲で指定してください。",
                                "Rolling window duration must be between 1 minute and 365 days (e.g., 7d or 30d).")
                ));
            } else if (windowSizeSeconds > 86400L && windowSizeSeconds % 86400L != 0L) {
                issues.add("Multi-day rolling window must be a whole number of days to align with daily buckets");
                unsupported.add(new UnsupportedConstraint(
                        windowSizeSeconds + "s",
                        "daily_bucket_multiple",
                        AiLocalizedTextBuilder.msg(loc,
                                "超過 24 小時的滾動視窗採按日分桶（86400s），長度必須為整數天數。",
                                "超过 24 小时的滚动窗口采用按日分桶（86400s），长度必须为整数天数。",
                                "24 時間を超えるローリングウィンドウは日次バケット（86400秒）基準のため整数日で指定してください。",
                                "Rolling windows longer than 24h use daily buckets (86400s) and must be a whole number of days.")
                ));
            } else if (windowSizeSeconds > 3600L && windowSizeSeconds <= 86400L && windowSizeSeconds % 3600L != 0L) {
                issues.add("Sub-day rolling window (> 1h) must be a whole number of hours to align with hourly buckets");
                unsupported.add(new UnsupportedConstraint(
                        windowSizeSeconds + "s",
                        "hourly_bucket_multiple",
                        AiLocalizedTextBuilder.msg(loc,
                                "1 至 24 小時的滾動視窗採按小時分桶（3600s），長度必須為整數小時。",
                                "1 至 24 小时的滚动窗口采用按小时分桶（3600s），长度必须为整数小时。",
                                "1〜24 時間のローリングウィンドウは時間バケット（3600秒）基準のため整数時間で指定してください。",
                                "Rolling windows between 1h and 24h use hourly buckets (3600s) and must be a whole number of hours.")
                ));
            }
        }

        // 4f. Validate biz_type
        String filterBizType = normalizeUpper(raw.getFilterBizType());
        if (!filterBizType.isEmpty() && !approvedFields.contains("biz_type")) {
            issues.add("Missing approved biz_type field");
            questions.add(AiLocalizedTextBuilder.msg(loc, "請改選有 biz_type 欄位的來源，才能篩選業務類型。",
                    "请改选有 biz_type 字段的来源，才能筛选业务类型。", "biz_type 列のあるソースを選択してください。",
                    "Select a source with a biz_type field for this filter."));
        }
        if (!filterBizType.isBlank() && !skill.supportedBizTypes().contains(filterBizType)) {
            issues.add("Unsupported filterBizType: " + filterBizType);
            unsupported.add(new UnsupportedConstraint(
                    filterBizType,
                    "biz_type",
                    AiLocalizedTextBuilder.msg(loc,
                            "支援的業務類型過濾僅限 " + skill.supportedBizTypes() + "。",
                            "支持的业务类型过滤仅限 " + skill.supportedBizTypes() + "。",
                            "対応する biz_type は " + skill.supportedBizTypes() + " のみです。",
                            "Supported biz_type filters are only " + skill.supportedBizTypes() + ".")
            ));
        }

        Matcher days = Pattern.compile("(?:最近|近|過去|过去)([0-9]{1,5})天").matcher(text);
        boolean scopeMismatch = days.find() && (!"ROLLING".equals(windowType)
                || windowSizeSeconds != Long.parseLong(days.group(1)) * 86400L);
        boolean explicitMax = text.contains("最大金額") || text.contains("最大金额") || fieldCorrection;
        if (scopeMismatch || (explicitMax && (!"MAX".equals(metricType) || !"amount".equals(amountField)))
                || (text.matches(".*交易(?:次數|次数|筆數|笔数).*") && !"COUNT".equals(metricType))
                || (TradeScope.read(UsdWithdrawalRule.compact(msgText)).direction() == TradeScope.Direction.WITHDRAW
                    && !"WITHDRAW".equals(filterBizType))
                || (fieldCorrection && (!validatedDims.equals(List.of("user_id")) || !retainingWindow))) {
            issues.add("Business scope differs from request");
            questions.add(AiLocalizedTextBuilder.msg(loc,
                    "時間、篩選或指標與需求不一致。請一起指定期間、分組、交易類別及計算方式。",
                    "时间、筛选或指标与需求不一致。请一起指定期间、分组、交易类别和计算方式。",
                    "期間、絞り込み、指標が一致しません。期間、グループ、取引種別、集計方法を指定してください。",
                    "The window, filter or metric does not match. Specify the period, grouping, transaction type and aggregation together."));
        }

        var missing = new LinkedHashSet<>(validatedDims);
        if ("ROLLING".equals(windowType)) missing.add("event_time");
        missing.removeAll(approvedFields);
        if (!missing.isEmpty()) {
            issues.add("Missing mapped fields: " + missing);
            questions.add(AiLocalizedTextBuilder.msg(loc, "請核對來源欄位映射", "请核对来源字段映射",
                    "ソースの列マッピングを確認してください", "Check the source field mappings") + " · " + String.join(", ", missing));
        }
        var differences = TradeIntentCheck.differences(msgText, previous, raw, validatedDims,
                metricType, filterBizType, windowType, windowSizeSeconds, amountField);
        if (!differences.isEmpty()) {
            issues.add("Request differs from proposed aggregation");
            if (differences.contains("currency")) {
                questions.add(0, CurrencyReview.guidance(loc, compact, approvedFields, metadata));
            } else questions.add(0, AiLocalizedTextBuilder.msg(loc, "未產稿。請核對需求與計算條件的差異",
                    "未生成草稿。请核对需求与计算条件的差异", "未作成です。依頼と集計条件の違いを確認してください",
                    "No draft. Check where the proposed calculation differs from your request") + " · " + String.join(", ", differences));
        }

        String windowIssue = null;
        if (requestedWindow != null) {
            windowIssue = requestedWindow.check(loc, compact, windowType, raw.getWindowUnit(), windowSizeSeconds);
        } else if ("ROLLING".equals(windowType) && !"DAY".equalsIgnoreCase(raw.getWindowUnit())
                && (previous == null || windowSizeSeconds > 86400 || !Objects.equals(previous.getWindowValue(), raw.getWindowValue())
                    || !Objects.equals(previous.getWindowUnit(), raw.getWindowUnit()))) {
            windowIssue = AiLocalizedTextBuilder.msg(loc,
                    "未確認時長與 UTC 分桶。請在完整需求明寫長度與單位。",
                    "未确认时长与 UTC 分桶。请在完整需求写明长度和单位。",
                    "期間と UTC バケットが未確認です。依頼全文に長さと単位を指定してください。",
                    "Duration and UTC buckets are unconfirmed. Include a duration and unit in the full request.");
        }
        if (windowIssue != null) {
            issues.add("Unconfirmed or incompatible event bucket boundary");
            if (differences.contains("currency")) {
                String currencyIssue=questions.remove(0);
                windowIssue=currencyIssue.contains(windowIssue) ? currencyIssue : currencyIssue+" "+windowIssue;
            }
            questions.add(0, windowIssue);
        }

        // 4g. Validate FX conversion + COUNT combination + USD-only targetCurrency
        CrossSourceMetadataContext.HBaseLookupSchema resolvedLookup = null;
        String fxQual = null;
        if (raw.isUseFxConversion()) {
            if ("COUNT".equals(metricType)) {
                issues.add("COUNT cannot be combined with FX currency conversion");
                unsupported.add(new UnsupportedConstraint(
                        "COUNT + FX",
                        "fx_not_applicable_to_count",
                        AiLocalizedTextBuilder.msg(loc,
                                "筆數統計（COUNT）不適用匯率換算，請取消匯率關聯或改為統計金額（SUM）。",
                                "笔数统计（COUNT）不适用汇率换算，请取消汇率关联或改为统计金额（SUM）。",
                                "件数集計（COUNT）に為替換算は適用できません。為替換算を外すか SUM に変更してください。",
                                "FX conversion does not apply to COUNT. Remove FX conversion or switch metric to SUM.")
                ));
            } else {
                String targetCcy = normalizeUpper(raw.getTargetCurrency());
                if (!targetCcy.isBlank() && !skill.supportedTargetCurrencies().contains(targetCcy)) {
                    issues.add("Unsupported targetCurrency: " + targetCcy);
                    unsupported.add(new UnsupportedConstraint(
                            targetCcy,
                            "fx_target_currency(USD_only)",
                            AiLocalizedTextBuilder.msg(loc,
                                    "目前僅支援折算為 USD，不支援目標幣種 " + targetCcy + "。",
                                    "当前仅支持折算为 USD，不支持目标币种 " + targetCcy + "。",
                                    "USD 換算のみ対応しており、" + targetCcy + " は未対応です。",
                                    "Only USD FX conversion is supported; target currency " + targetCcy + " is unsupported.")
                    ));
                } else {
                    resolvedLookup = resolveHBaseLookup(raw.getFxLookupCode(), metadata);
                    if (resolvedLookup == null) {
                        issues.add("FX conversion requested but no matching ACTIVE HBASE_LOOKUP table found");
                        unsupported.add(new UnsupportedConstraint(
                                "FX lookup (" + raw.getFxLookupCode() + ")",
                                "HBASE_LOOKUP",
                                AiLocalizedTextBuilder.msg(loc,
                                        "目前找不到核准的 ACTIVE HBase 匯率維表，請先註冊 HBASE_LOOKUP 資產。",
                                        "当前找不到核准的 ACTIVE HBase 汇率维表，请先注册 HBASE_LOOKUP 资产。",
                                        "承認済みの ACTIVE HBase 為替テーブルが見つかりません。",
                                        "No approved ACTIVE HBase FX lookup table was found.")
                        ));
                    } else {
                        // The structured intent selects an asset, never an individual column.
                        var choices = FeatureBindings.fxQualifiers(resolvedLookup);
                        if (UsdWithdrawalRule.singleRate(resolvedLookup)) {
                            if (!approvedFields.contains("currency")) {
                                issues.add("FX_SOURCE_CURRENCY_REQUIRED");
                                questions.add(AiLocalizedTextBuilder.msg(loc, "請選擇含 currency 欄位的來源。",
                                        "请选择包含 currency 字段的来源。","currency 列を含むソースを選択してください。",
                                        "Select a source with a currency field."));
                            }
                            fxQual = choices.get(0);
                        } else {
                            issues.add(choices.isEmpty() ? "INVALID_FX_LOOKUP" : "FX_QUALIFIER_REQUIRED");
                            questions.add(0, AiLocalizedTextBuilder.msg(loc,
                                    "請選擇只有一個有效匯率欄位的維表，或改用手動模式指定匯率欄位。",
                                    "请选择只有一个有效汇率字段的维表，或改用手动模式指定汇率字段。",
                                    "有効な為替列が一つのテーブルを選ぶか、手動モードで為替列を指定してください。",
                                    "Select a lookup with one valid rate column or choose the rate column in manual mode."));
                        }
                    }
                }
            }
        }

        // 4h. Validate storageType & targetTable against approved sink whitelist
        String storageType = (preferredStorageType != null && !preferredStorageType.isBlank())
                ? preferredStorageType.trim().toUpperCase(Locale.ROOT)
                : (raw.getStorageType() == null || raw.getStorageType().isBlank()
                ? "HBASE" : raw.getStorageType().trim().toUpperCase(Locale.ROOT));
        if (!Set.of("HBASE", "DORIS").contains(storageType)) {
            issues.add("Unsupported storageType: " + storageType);
            unsupported.add(new UnsupportedConstraint(
                    storageType, "storageType",
                    AiLocalizedTextBuilder.msg(loc, "存儲引擎僅支援 HBASE 或 DORIS。", "存储引擎仅支持 HBASE 或 DORIS。", "ストレージは HBASE または DORIS のみ対応です。", "Storage type must be HBASE or DORIS.")
            ));
        }

        List<String> allowedTables = metadata.getApprovedTargetTables()
                .getOrDefault(storageType, List.of());
        String requestedTargetTable = preferredTargetTable == null ? "" : preferredTargetTable.trim();
        // Never copy model routing. Only a verified, explicit turn binding supersedes a legacy table hint.
        boolean ambiguousBinding = verifiedSinkId != null && raw.getSinkDatasourceId() != null
                && !raw.getSinkDatasourceId().equals(verifiedSinkId);
        if (ambiguousBinding || (!explicitSink && raw.getTargetTable() != null
                && !raw.getTargetTable().isBlank() && !requestedTargetTable.equals(raw.getTargetTable().trim()))) {
            issues.add("Model targetTable or sink conflicts with the selection");
            questions.add(AiLocalizedTextBuilder.msg(loc, "請在來源設定中重新選擇結果庫後送出。",
                    "请在来源设置中重新选择结果库后发送。", "出力先を選び直して再送信してください。",
                    "Select the intended output in source settings and resend."));
        }
        boolean tableApproved = !requestedTargetTable.isEmpty() && allowedTables.contains(requestedTargetTable);
        if (!tableApproved) {
            questions.add(AiLocalizedTextBuilder.msg(loc, "請選擇已驗證的結果庫。", "请选择已验证的结果库。",
                    "検証済みの出力先を選択してください。", "Choose a verified output."));
            issues.add("Unapproved targetTable '" + requestedTargetTable + "' for " + storageType + "; allowed: " + allowedTables);
            unsupported.add(new UnsupportedConstraint(
                    requestedTargetTable,
                    "targetTable",
                    AiLocalizedTextBuilder.msg(loc,
                            "目標結果表 " + requestedTargetTable + " 不在核准白名單 " + allowedTables + " 內。",
                            "目标结果表 " + requestedTargetTable + " 不在核准白名单 " + allowedTables + " 内。",
                            "出力テーブル " + requestedTargetTable + " は承認済み一覧 " + allowedTables + " に含まれません。",
                            "Target table '" + requestedTargetTable + "' is not in approved whitelist " + allowedTables + ".")
            ));
        }

        if (!issues.isEmpty() || !unsupported.isEmpty()) {
            if (questions.isEmpty() && unsupported.isEmpty()) {
                questions.add(AiLocalizedTextBuilder.msg(loc,
                        "請確認是否依現有核准欄位 " + approvedFields + " 與維度 " + candidateSet + " 調整需求？",
                        "请确认是否按现有核准字段 " + approvedFields + " 与维度 " + candidateSet + " 调整需求？",
                        "承認済みカラム " + approvedFields + " とディメンション " + candidateSet + " の範囲で条件を調整しますか？",
                        "Would you like to adjust the request within approved fields " + approvedFields + " and dimensions " + candidateSet + "?"));
            }
            return new ValidationOutcome(
                    "NEEDS_CLARIFICATION",
                    AiLocalizedTextBuilder.buildClarifySummary(loc, unsupported, questions),
                    questions, unsupported, issues, null, resolvedKafka, null
            );
        }

        // Build clean normalized StructuredFeatureIntent
        StructuredFeatureIntent validated = new StructuredFeatureIntent();
        validated.setSourceDatasourceCode(resolvedKafka.getDatasourceCode());
        validated.setSourceTable(resolvedTable);
        validated.setDimensions(validatedDims);
        validated.setMetricType(metricType);
        validated.setAmountField(amountField);
        validated.setWindowType(windowType);
        validated.setWindowValue(raw.getWindowValue() == null ? 0 : raw.getWindowValue());
        validated.setWindowUnit(normalizeUpper(raw.getWindowUnit()).isBlank() ? "NONE" : normalizeUpper(raw.getWindowUnit()));
        validated.setWindowSizeSeconds(windowSizeSeconds);
        validated.setFilterBizType(filterBizType);
        validated.setAdditionalFilterFields(List.of());
        validated.setUseFxConversion(raw.isUseFxConversion());
        validated.setFxLookupCode(resolvedLookup != null ? resolvedLookup.getDatasourceCode() : "");
        validated.setTargetCurrency(raw.isUseFxConversion() ? "USD" : "");
        validated.setStorageType(storageType);
        validated.setTargetTable(requestedTargetTable);
        validated.setFeatureName(AiLocalizedTextBuilder.sanitizePlainText(raw.getFeatureName()));

        String cleanLocalizedReply = AiLocalizedTextBuilder.buildReadySummary(loc, validated, fxQual);

        return new ValidationOutcome(
                "READY_FOR_DRAFT",
                cleanLocalizedReply,
                List.of(),
                List.of(),
                List.of(),
                validated,
                resolvedKafka,
                resolvedLookup
        );
    }

    static boolean maximumFieldCorrection(String message) {
        if (message == null) return false;
        String text = message.toLowerCase(Locale.ROOT).replaceAll("[\\s，。、,：:]", "");
        return text.matches("(?:按(?:照)?(?:現有|现有)?(?:字段|欄位))?(?:維度|维度|纬度|緯度|分組|分组)"
                + "(?:為|为|是|=)?user_?id(?:求|计算|計算|統計|统计)?amount的?最大值");
    }

    private String detectNonUsdCurrency(String userMessage, StructuredFeatureIntent intent) {
        if (intent != null && intent.isUseFxConversion() && intent.getTargetCurrency() != null && !intent.getTargetCurrency().isBlank()) {
            String ccy = intent.getTargetCurrency().trim().toUpperCase(Locale.ROOT);
            if (!"USD".equals(ccy)) {
                return ccy;
            }
        }
        if (userMessage != null && !userMessage.isBlank()) {
            Matcher m = NON_USD_CURRENCY_PATTERN.matcher(userMessage);
            if (m.find()) {
                return m.group().trim();
            }
        }
        return null;
    }

    private CrossSourceMetadataContext.KafkaSourceSchema resolveKafka(StructuredFeatureIntent intent,
                                                                      CrossSourceMetadataContext metadata,
                                                                      Long preferredDatasourceId) {
        if (preferredDatasourceId != null) {
            Optional<CrossSourceMetadataContext.KafkaSourceSchema> pref = metadata.getKafkaSources().stream()
                    .filter(k -> preferredDatasourceId.equals(k.getDatasourceId()))
                    .findFirst();
            if (pref.isPresent()) return pref.get();
        }
        if (intent != null && intent.getSourceDatasourceCode() != null && !intent.getSourceDatasourceCode().isBlank()) {
            String code = intent.getSourceDatasourceCode().trim();
            Optional<CrossSourceMetadataContext.KafkaSourceSchema> byCode = metadata.getKafkaSources().stream()
                    .filter(k -> code.equalsIgnoreCase(k.getDatasourceCode()))
                    .findFirst();
            if (byCode.isPresent()) return byCode.get();
        }
        return metadata.getKafkaSources().get(0);
    }

    private CrossSourceMetadataContext.HBaseLookupSchema resolveHBaseLookup(String fxLookupCode,
                                                                            CrossSourceMetadataContext metadata) {
        var rates = UsdWithdrawalRule.rates(metadata);
        if (rates.size() != 1) return null;
        var rate = rates.get(0);
        if (fxLookupCode != null && !fxLookupCode.isBlank()
                && !fxLookupCode.trim().equalsIgnoreCase(rate.getDatasourceCode())
                && !fxLookupCode.trim().equalsIgnoreCase(rate.getTableName())) return null;
        return rate;
    }

    private long resolveWindowSizeSeconds(String windowType, Integer value, String unit) {
        if ("LIFETIME".equals(windowType)) return 0L;
        int v = value == null ? 0 : value;
        String u = normalizeUpper(unit);
        if (v <= 0) return 0L;
        return switch (u) {
            case "MINUTE" -> v * 60L;
            case "HOUR" -> v * 3600L;
            case "DAY" -> v * 86400L;
            default -> 0L;
        };
    }

    public static Set<String> extractApprovedFieldNames(CrossSourceMetadataContext.KafkaSourceSchema kafka) {
        return extractApprovedFieldTypes(kafka).keySet();
    }

    public static Map<String, String> extractApprovedFieldTypes(CrossSourceMetadataContext.KafkaSourceSchema kafka) {
        Map<String, String> fields = new LinkedHashMap<>();
        if (kafka == null || kafka.getTableSchemas() == null) return fields;
        Object rawFields = kafka.getTableSchemas().get("fields");
        if (rawFields instanceof Map<?, ?> m) {
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (e.getKey() != null && !String.valueOf(e.getKey()).isBlank()) {
                    String key = String.valueOf(e.getKey()).trim();
                    String val = e.getValue() == null ? "" : String.valueOf(e.getValue()).trim();
                    fields.put(key, val);
                }
            }
        }
        // Candidate dimensions are an allow-list, not evidence that a field exists.
        fields.values().removeIf(String::isBlank);
        return fields;
    }

    public static String resolveTableName(CrossSourceMetadataContext.KafkaSourceSchema kafka) {
        if (kafka == null) return "";
        if (kafka.getTableSchemas() != null && kafka.getTableSchemas().get("tableName") != null) {
            String tn = String.valueOf(kafka.getTableSchemas().get("tableName")).trim();
            if (!tn.isBlank()) return tn;
        }
        return kafka.getDatasourceCode();
    }

    static boolean isNumericType(String colType) {
        String upper = colType.toUpperCase(Locale.ROOT);
        for (String num : NUMERIC_COLUMN_TYPES) {
            if (upper.equals(num) || upper.startsWith(num + "(")) {
                return true;
            }
        }
        return false;
    }

    static String statusReason(String locale, boolean statusField) {
        return statusField ? AiLocalizedTextBuilder.msg(locale,
                "欄名疑似狀態欄，未核實代碼含義。", "字段名疑似状态字段，未核实代码含义。",
                "状態列の候補はありますが、コードの意味は未確認です。", "Possible status field found. Its codes are unverified.")
                : AiLocalizedTextBuilder.msg(locale,
                "來源缺少可核對的狀態欄。", "来源缺少可核对的状态字段。",
                "確認可能な状態列がありません。", "No verifiable status column was found.");
    }

    static String statusRecovery(String locale) {
        return AiLocalizedTextBuilder.msg(locale,
                "引擎不支援狀態篩選，未產稿。請核實並選用已篩選的來源。若接受所有狀態，請移除狀態條件再重送完整需求。",
                "引擎不支持状态筛选，未生成草稿。请核实并选用已筛选的来源。如接受所有状态，请移除状态条件再重新提交完整需求。",
                "状態の絞り込みは未対応です。下書きはありません。絞り込み済みのソースを確認して選ぶか、全状態を含めてよい場合のみ状態条件を外して依頼全体を再送してください。",
                "The engine cannot filter by status. No active draft. Verify and select a prefiltered source. If all statuses are acceptable, remove the filter and resubmit the full request.");
    }

    static boolean hasStatusColumn(Set<String> approvedFields) {
        for (String f : approvedFields) {
            if (STATUS_COLUMN_NAMES.contains(f.toLowerCase(Locale.ROOT))) return true;
        }
        return false;
    }

    private boolean containsInjectedCode(LlmDialogueOutput output) {
        if (output.getAssistantReply() != null && CODE_INJECTION_PATTERN.matcher(output.getAssistantReply()).find()) {
            return true;
        }
        if (output.getIntent() != null) {
            StructuredFeatureIntent i = output.getIntent();
            if (i.getTargetTable() != null && !i.getTargetTable().isBlank()
                    && !i.getTargetTable().matches("[\\p{L}\\p{N}_.:-]{1,256}")) return true;
            for (String s : Arrays.asList(i.getFeatureName(), i.getSourceTable(), i.getAmountField(), i.getTargetTable())) {
                if (s != null && CODE_INJECTION_PATTERN.matcher(s).find()) return true;
            }
        }
        return false;
    }

    private List<String> sanitizeList(List<String> list) {
        List<String> out = new ArrayList<>();
        if (list == null) return out;
        for (String s : list) {
            String clean = AiLocalizedTextBuilder.sanitizePlainText(s);
            if (!clean.isBlank()) out.add(clean);
        }
        return out;
    }

    private List<UnsupportedConstraint> sanitizeConstraints(List<UnsupportedConstraint> list) {
        List<UnsupportedConstraint> out = new ArrayList<>();
        if (list == null) return out;
        for (UnsupportedConstraint u : list) {
            if (u == null) continue;
            out.add(new UnsupportedConstraint(
                    AiLocalizedTextBuilder.sanitizePlainText(u.getRequestedConcept()),
                    AiLocalizedTextBuilder.sanitizePlainText(u.getMissingFieldOrCapability()),
                    AiLocalizedTextBuilder.sanitizePlainText(u.getReason())
            ));
        }
        return out;
    }

    private String normalizeUpper(String s) {
        return s == null ? "" : s.trim().toUpperCase(Locale.ROOT);
    }
}
