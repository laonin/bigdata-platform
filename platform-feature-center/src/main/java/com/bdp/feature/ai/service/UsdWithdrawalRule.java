package com.bdp.feature.ai.service;

import com.bdp.feature.ai.dto.LlmDialogueOutput;
import com.bdp.feature.ai.dto.StructuredFeatureIntent;
import com.bdp.feature.dto.CrossSourceMetadataContext;
import com.bdp.feature.dto.CrossSourceMetadataContext.HBaseLookupSchema;
import com.bdp.feature.service.FeatureBindings;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** A closed grammar for per-user maximum withdrawals after per-event USD conversion. */
final class UsdWithdrawalRule {
    static final String PROVIDER = "platform-rule";
    private static final String PERIOD = "(?:最近|近|過去|过去)([1-9][0-9]{0,2})[天日]";
    private static final String USER = "(?:按|每位|每個|每个|各)?(?:用[戶户]|user_?id)";
    private static final String ACTION = "(?:統計|统计|計算|计算|求|查詢|查询)?";
    private static final String FX = "(?:折(?:合|算|算成|算[為为])?|[換换]算(?:成|[為为])?)(?:u|usd|美元|美金)";
    private static final String SINGLE = "(?:單筆|单笔)?";
    private static final String AMOUNT = "金[額额]";
    private static final String MAX = "最大(?:值)?";
    private static final String CONVERTED = "(?:"+FX+"(?:後|后)?的?)";
    private static final String ORDER = "(?:出金的?(?:"+MAX+SINGLE+CONVERTED+AMOUNT
            + "|"+CONVERTED+MAX+"(?:"+AMOUNT+"|是多少)"
            + "|"+AMOUNT+CONVERTED+MAX
            + "|"+CONVERTED+AMOUNT+"的?"+MAX
            + "|"+MAX+AMOUNT+"(?:\\("+FX+"\\)|"+FX+"|,?先"+FX+",?再取"+MAX+"))"
            + "|最大"+SINGLE+"出金"+AMOUNT+"(?:\\("+FX+"\\)|"+FX+"))";
    private static final Pattern COMPLETE = Pattern.compile(
            "(?:我需要|我想要|我想|請|请|幫我|帮我)?"+ACTION+"(?:"+PERIOD+",?的?"+USER+"的?"+ACTION
                    + "|"+USER+ACTION+PERIOD+"的?)的?"+SINGLE+ORDER
                    + "|maximumwithdrawalamountinusdperuseroverthelast([1-9][0-9]{0,2})days"
                    + "|直近([1-9][0-9]{0,2})日間のユーザー別の?米ドル換算後の最大出金額");
    private static final Pattern PERIOD_EDIT = Pattern.compile("(?:修改[為为]|改成|改[為为]|改到|改用|改)(?:最近|近|過去|过去)?([1-9][0-9]{0,2})[天日]");
    private static final Pattern OTHER_PERIOD_EDIT = Pattern.compile(
            "(?:(?:changeto)?(?:the)?last|直近)([1-9][0-9]{0,2})(?:days|日間(?:に変更)?)");
    private static final Pattern CONVERT = Pattern.compile("(?:已[經经])?(?:明[確确])?(?:需要|改成|改[為为]|改用)?"+FX+"(?:"+AMOUNT+")?了?");
    private static final Pattern MONEY = Pattern.compile("折|[換换]算|[换換]成|美元|美金|匯率|汇率|欧元|歐元|人民币|人民幣|米ドル|(?:in|to)usd");
    private static final Pattern SINGLE_CURRENCY = Pattern.compile("(?:只|僅|仅|限定|限於|限于|只算|仅算|僅算|only)(?:統計|统计|計算|计算)?(?:[a-z]{3,6}|单币|單幣)");

    static boolean isConversionEdit(String message) {
        return CONVERT.matcher(compact(message)).matches();
    }

    static boolean splitNumber(String message) {
        return Pattern.compile("[0-9三七][\\s\\p{Z}]+[0-9三七]")
                .matcher(Normalizer.normalize(message, Normalizer.Form.NFKC)).find();
    }

    static String compact(String message) {
        if (splitNumber(message)) return "";
        return Normalizer.normalize(message, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replaceAll("[\\s\\p{Z}]+", "").replaceFirst("[。!！.?]$", "")
                .replaceAll("三(?=[天日])", "3").replaceAll("七(?=[天日])", "7");
    }

    static Integer completeDays(String text) {
        var match = COMPLETE.matcher(text);
        if (!match.matches()) return null;
        for (int i=1; i<=match.groupCount(); i++) {
            if (match.group(i)!=null) return Integer.valueOf(match.group(i));
        }
        return null;
    }

    static boolean currencyKey(HBaseLookupSchema table) {
        String key = table.getRowKeyRule();
        return "currency".equals(key) || "${currency}".equals(key);
    }

    static List<HBaseLookupSchema> rates(CrossSourceMetadataContext metadata) {
        return metadata.getHbaseLookups().stream().filter(UsdWithdrawalRule::currencyKey)
                .filter(h -> FeatureBindings.fxQualifiers(h).contains("usd_rate")).toList();
    }

    static boolean singleRate(HBaseLookupSchema table) {
        return currencyKey(table) && List.of("usd_rate").equals(table.getQualifiers());
    }

    static boolean sameMetric(StructuredFeatureIntent prior) {
        return prior!=null && "MAX".equals(prior.getMetricType()) && "amount".equals(prior.getAmountField())
                && "WITHDRAW".equals(prior.getFilterBizType()) && List.of("user_id").equals(prior.getDimensions())
                && prior.getAdditionalFilterFields().isEmpty()
                && "ROLLING".equals(prior.getWindowType()) && "DAY".equals(prior.getWindowUnit());
    }

    private static final Pattern STATUS = Pattern.compile(
            "成功|[狀状][態态]|失[敗败]|ステータス|success|succeed|status|result_code|failed|order_state|state[=:<>!]");
    private static final Pattern ONLY_SUCCESS = Pattern.compile(
            "(?:只|僅|仅)(?:看|要|算|計|计|統計|统计|保留)?成功的?(?:出金|交易|訂單|订单)?"
            + "|成功(?:した)?(?:出金|取引|注文)?のみ"
            + "|only(?:success(?:ful)?|succeeded)(?:withdrawals?|orders?|transactions?)?"
            + "|successful(?:withdrawals?|orders?|transactions?)only");
    private static final Pattern SUCCESS_SUFFIX = Pattern.compile("(?:" + ONLY_SUCCESS.pattern() + ")$");
    private static final Pattern PENDING_STATUS = Pattern.compile("USD_WITHDRAWAL_(SUCCESS|STATUS)_PENDING:([1-9][0-9]{0,2})");
    private static final List<String> SCOPE_REQUIRED = List.of("STATUS_SCOPE_REQUIRED");

    // A new binding invalidates the previous scope, never the fact that a filter was unresolved.
    static List<String> withoutStatusScope(List<String> issues) {
        return issues.equals(SCOPE_REQUIRED) || (issues.size() == 1 && PENDING_STATUS.matcher(issues.get(0)).matches())
                ? SCOPE_REQUIRED : List.of();
    }

    // The general knowledge router also accepts substrings and feature codes. Only a
    // whole list question can sit between a reviewed instruction and its correction.
    private static final Pattern LIST_ONLY = Pattern.compile(
            "(?:(?:目前|當前|当前|現在|现在)?(?:有哪些|列出)(?:已上線|已上线|現有|现有)?(?:特徵|特征)"
            + "|(?:特徵清單|特征清单|特徵列表|特征列表)"
            + "|(?:現在稼働中の|既存の)?特徴量一覧(?:を教えてください)?"
            + "|what +features +(?:exist|are +online|do +we +have)"
            + "|(?:list|show) +(?:all +)?(?:existing +|online +)?features)[?？。]?", Pattern.CASE_INSENSITIVE);

    static boolean listQuestion(String text) {
        return text != null && LIST_ONLY.matcher(text.strip()).matches();
    }

    static boolean isDayOnlyEdit(String message, int days) {
        var text = compact(message);
        var edit = PERIOD_EDIT.matcher(text);
        if (!edit.matches()) edit = OTHER_PERIOD_EDIT.matcher(text);
        return edit.matches() && Integer.parseInt(edit.group(1)) == days;
    }

    static boolean canRefill(String original, String correction, StructuredFeatureIntent prior,
                             StructuredIntentValidator.ValidationOutcome outcome) {
        Integer days = completeDays(compact(original));
        return days != null && days.equals(prior.getWindowValue()) && ONLY_SUCCESS.matcher(compact(correction)).matches()
                && outcome.validationIssues().equals(List.of("USD_WITHDRAWAL_SUCCESS_PENDING:" + days));
    }

    /** A blocked correction carries a display-only scope. It can never seed a compiler or a model. */
    static StructuredIntentValidator.ValidationOutcome statusReview(
            String message, String locale, CrossSourceMetadataContext metadata, Long preferred,
            StructuredFeatureIntent prior, List<String> previousIssues) {
        String text = compact(message);
        if (completeDays(text) != null) return null; // a new, self-contained request
        // Match the whole base and one suffix. Never compile a request with a discarded constraint.
        var suffix = SUCCESS_SUFFIX.matcher(text);
        String base = suffix.find() ? text.substring(0,suffix.start()).replaceFirst("[,、;。]$", "") : "";
        Integer combinedDays = completeDays(base);
        boolean combined = combinedDays != null && combinedDays >= 2 && combinedDays <= 365;
        var pending = PENDING_STATUS.matcher(previousIssues.size()==1 ? previousIssues.get(0) : "");
        boolean blocked = pending.matches();
        boolean known = !combined && sameMetric(prior) && prior.isUseFxConversion() && "USD".equals(prior.getTargetCurrency());
        boolean success = combined || ONLY_SUCCESS.matcher(text).matches();
        boolean scopeRequired = previousIssues.equals(SCOPE_REQUIRED);
        if (!blocked && !scopeRequired && !success && !(known && STATUS.matcher(text).find())) return null;
        if (!combined && prior != null && !known && !blocked) return null; // keep other metrics on their original path

        // A correction that changes the business scope cannot inherit the old withdrawal description or refill.
        if (!combined && TradeScope.read(text).conflictsWithWithdrawal()) {
            var sources = metadata.getKafkaSources();
            var source = sources.stream().filter(s -> preferred == null ? sources.size()==1 : preferred.equals(s.getDatasourceId()))
                    .findFirst().orElse(null);
            boolean field = StructuredIntentValidator.hasStatusColumn(StructuredIntentValidator.extractApprovedFieldNames(source));
            String next = StructuredIntentValidator.statusRecovery(locale);
            String detail = StructuredIntentValidator.statusReason(locale, field) + " " + next;
            return new StructuredIntentValidator.ValidationOutcome("NEEDS_CLARIFICATION", detail,
                    List.of(next), List.of(), SCOPE_REQUIRED, null, null, null);
        }
        if (!combined && !known && !blocked) {
            String missing = AiLocalizedTextBuilder.msg(locale,
                    "狀態限制尚未套用，未產稿。無法確認目前來源的原需求。請重新指定期間、分組、交易類型和折算方式。若仍需只看成功，請先核實來源已篩選成功交易。",
                    "状态限制尚未应用，未生成草稿。无法确认当前来源的原需求。请重新指定期间、分组、交易类型和折算方式。如仍需只看成功，请先核实来源已筛选成功交易。",
                    "状態条件は未適用で、下書きはありません。期間、集計キー、取引種別、換算方法を再指定してください。成功のみが必要なら、ソースが成功取引に限定されているか確認してください。",
                    "Status filter not applied. No draft. Restate the period, grouping, transaction type and conversion for this source. If success is required, first verify that the source contains only successful transactions.");
            return new StructuredIntentValidator.ValidationOutcome("NEEDS_CLARIFICATION", missing, List.of(missing),
                    List.of(), SCOPE_REQUIRED, null, null, null);
        }

        int days = combined ? combinedDays : blocked ? Integer.parseInt(pending.group(2)) : prior.getWindowValue();
        boolean requestedSuccess = success || (blocked && "SUCCESS".equals(pending.group(1)));
        var sources = metadata.getKafkaSources();
        var source = sources.stream().filter(s -> preferred == null ? sources.size()==1 : preferred.equals(s.getDatasourceId()))
                .findFirst().orElse(null);
        boolean statusField = source != null && source.getTableSchemas() != null
                && source.getTableSchemas().get("fields") instanceof Map<?,?> fields
                && StructuredIntentValidator.hasStatusColumn(fields.keySet().stream().map(Object::toString)
                        .collect(java.util.stream.Collectors.toSet()));
        String scope = description(locale, days);
        String label = requestedSuccess ? AiLocalizedTextBuilder.msg(locale,
                "「只看成功」尚未套用。", "“只看成功”尚未应用。", "「成功のみ」は未適用です。", "Success only is not applied.")
                : AiLocalizedTextBuilder.msg(locale, "狀態限制尚未套用。", "状态限制尚未应用。",
                        "状態条件は未適用です。", "The status condition is not applied.");
        String reason = StructuredIntentValidator.statusReason(locale, statusField);
        String next = StructuredIntentValidator.statusRecovery(locale);
        var rates = rates(metadata);
        boolean rateOk = rates.size()==1 && singleRate(rates.get(0))
                && (!known || rates.get(0).getDatasourceCode().equals(prior.getFxLookupCode()));
        String fx = rateOk ? "" : "\n" + AiLocalizedTextBuilder.msg(locale,
                "請重新核對單一匯率映射與缺率計 0 的低估風險。", "请重新核对唯一汇率映射与缺率计 0 的低估风险。",
                "レート対応を一つにし、欠損時 0 による過小評価を確認してください。",
                "Verify one rate mapping. Missing rates count as 0 and may understate results.") + " currency → usd_rate";
        if (combined) {
            // Reuse mapping checks for diagnostics only. Do not expose the unchecked base as an intent.
            var mapping = parse(base, locale, metadata, preferred, null, true);
            if (!mapping.getClarificationQuestions().isEmpty()) {
                var detail = mapping.getClarificationQuestions().get(0);
                detail = detail.replace(scope(locale, days), "").strip();
                if (rateOk || source == null) reason += " " + detail;
            }
        }
        String answer = scope + "\n" + label + " " + reason + "\n" + next + fx;
        String issue = "USD_WITHDRAWAL_" + (requestedSuccess ? "SUCCESS" : "STATUS") + "_PENDING:" + days;
        return new StructuredIntentValidator.ValidationOutcome("NEEDS_CLARIFICATION", answer, List.of(next),
                List.of(), List.of(issue), null, null, null);
    }

    static LlmDialogueOutput clarify(String question) {
        var out = new LlmDialogueOutput();
        out.setAction("CLARIFY");
        out.setClarificationQuestions(List.of(question));
        return out;
    }

    private static String description(String locale, int days) {
        return AiLocalizedTextBuilder.msg(locale,
                "從每位用戶最近合格出金日往前共 " + days + " 個 UTC 日，正額出金逐筆折 USD 後取最大值。",
                "从每位用户最近合格出金日往前共 " + days + " 个 UTC 日，正额出金逐笔折 USD 后取最大值。",
                "各ユーザーの最終対象出金日までの " + days + " 日間（UTC）。正の出金を個別に USD 換算し、最大値を集計。",
                "For each user, take " + days + " UTC days ending on their latest eligible withdrawal day. Convert each positive withdrawal to USD before taking the maximum.");
    }

    static String scope(String locale, int days) {
        return description(locale,days) + " · user_id / WITHDRAW / MAX";
    }

    static String review(String locale, StructuredFeatureIntent intent) {
        if (!sameMetric(intent) || !intent.isUseFxConversion()) {
            return AiLocalizedTextBuilder.buildReadySummary(locale, intent, intent.isUseFxConversion() ? "usd_rate" : null)
                    + " " + AiLocalizedTextBuilder.msg(locale,
                    "只計正金額，不篩狀態。按各組最近合格事件的 UTC 日分桶。",
                    "只计正金额，不筛状态。按各组最近合格事件的 UTC 日分桶。",
                    "正の金額のみ、状態不問。各グループの最終対象イベントを基準に UTC 日単位で集計します。",
                    "Positive amounts only, all statuses. UTC day buckets end on the latest qualifying event per group.");
        }
        String rate = intent.getFxLookupCode()+".usd_rate";
        return description(locale,intent.getWindowValue()) + " " + AiLocalizedTextBuilder.msg(locale,
                "不篩交易狀態。USD、USDT 按 1，其他幣別查 "+rate+"，缺率計 0，可能低估。未核實幣價，草稿尚未發佈。",
                "不筛交易状态。USD、USDT 按 1，其他币种查 "+rate+"，缺率计 0，可能低估。未核实币价，草稿尚未发布。",
                "ステータス不問。USD と USDT は 1、他は "+rate+"、欠損時は 0 で過小評価の恐れがあります。価格未確認、下書きは未公開です。",
                "No status filter. USD and USDT use 1. Others use "+rate+" or 0 if missing. Prices are unverified and may understate the maximum. Draft unpublished.");
    }

    // null delegates an unrelated request to the existing dialogue route.
    static LlmDialogueOutput parse(String message, String locale, CrossSourceMetadataContext metadata,
                                   Long preferred, StructuredFeatureIntent prior, boolean rulesOnly) {
        if (splitNumber(message)) return clarify(AiLocalizedTextBuilder.msg(locale,
                "請確認期間。天數的數字之間不可有空格或換行。",
                "请确认期间。天数的数字之间不能有空格或换行。",
                "期間を確認し、日数の数字の間に空白や改行を入れないでください。",
                "Check the period. Do not separate the digits of the day count with spaces or line breaks."));
        String text = compact(message);
        var filters = TradeFilterReview.read(text, locale);
        if (filters != null) return clarify(filters.message());
        // Preserve the existing per-user withdrawal rule's detailed field and rate recovery.
        Integer days = completeDays(text);
        if (days == null) {
            var daily = DailyTradeRule.parse(text, locale, metadata, preferred, rulesOnly);
            if (daily != null) return daily;
        }
        var sources = metadata.getKafkaSources();
        var source = preferred==null ? (sources.size()==1?sources.get(0):null)
                : sources.stream().filter(s -> preferred.equals(s.getDatasourceId())).findFirst().orElse(null);
        if (source != null) {
            String gap = TradeRequestGaps.review(message, locale, source, null);
            if (gap != null) return clarify(gap);
        }
        var scope = TradeScope.read(text);
        var window = TradeWindow.read(text);
        if (window != null && !window.days() && !scope.unsupportedTarget()
                && scope.direction()!=TradeScope.Direction.AMBIGUOUS) {
            if (window.accepted(text)) {
                if (!rulesOnly) return null;
                return clarify(AiLocalizedTextBuilder.msg(locale,
                        "已核對分桶。內建日規則無法產生此期間的草稿，請用手動規則核對設定。",
                        "已核对分桶。内置日规则无法生成此时段的草稿，请用手动规则核对设置。",
                        "バケットを確認しました。日単位の組み込み規則では未対応です。手動で設定を確認してください。",
                        "Buckets acknowledged. Built-in daily rules cannot create this draft. Review the period in manual rules."));
            }
            String context = TradeIntentCheck.confirmedTerms(text,scope,locale);
            if (sameMetric(prior) && scope.direction()==TradeScope.Direction.UNSPECIFIED
                    && window.seconds()>86400 && window.seconds()%86400==0)
                return clarify(AiLocalizedTextBuilder.msg(locale,
                        "前稿以最近合格出金日為準。","前稿以最近合格出金日为准。",
                        "前案の基準は最終対象出金日です。","The prior draft uses the latest eligible withdrawal day. ") + window.explain(locale));
            return clarify(context + window.explain(locale));
        }
        String limitation = scope.limitation(locale, prior, rulesOnly);
        if (limitation != null) return clarify(limitation);
        boolean revision = false;
        if (days == null && sameMetric(prior)) {
            var edit = PERIOD_EDIT.matcher(text);
            if (!edit.matches()) edit = OTHER_PERIOD_EDIT.matcher(text);
            if (edit.matches() && prior.isUseFxConversion()) {
                days = Integer.valueOf(edit.group(1));
                revision = true;
            } else if (CONVERT.matcher(text).matches()
                    || (prior.isUseFxConversion() && StructuredIntentValidator.maximumFieldCorrection(message))) {
                days = prior.getWindowValue();
                revision = true;
            }
        }
        if (days==null) {
            if (text.matches(".*(?:折(?:算|合)?|[換换]算(?:成|[為为])?|in|to)usdt.*"))
                return clarify(AiLocalizedTextBuilder.msg(locale,
                        "無法以 USDT 為目標幣別。只支援美元，未替換幣別或生成草稿。",
                        "无法以 USDT 为目标币种。仅支持美元，未替换币种或生成草稿。",
                        "USDT 建ては未対応です。USD への置き換えや下書き作成は行っていません。",
                        "USDT as a target is unsupported. No USD substitution or draft was made."));
            boolean maximum = text.contains("最大") || text.contains("maximum") || text.contains("max(");
            boolean currency = MONEY.matcher(text).find() || SINGLE_CURRENCY.matcher(text).find();
            boolean newConstraint = sameMetric(prior) && prior.isUseFxConversion()
                    && !text.contains("入金") && !text.contains("分組") && !text.contains("分组")
                    && (text.matches(".*(?:成功|失[敗败]|[狀状][態态]|[門门][檻槛]|大[於于]|至少|精[確确]|滑[窗動动]|小[時时]|[><=≥≤]).*")
                    || text.matches("(?:改|加|只|排除|不要|去掉|保留|追加|僅|仅).*"));
            if (!rulesOnly && !newConstraint && !isConversionEdit(text) && !(maximum && currency)
                    && !(sameMetric(prior) && currency && !text.contains("入金") && !text.contains("总额") && !text.contains("總額"))) return null;
            return clarify(AiLocalizedTextBuilder.msg(locale,
                    "目前規則無法完整套用這次修改。其他幣別、狀態、門檻或精確小時限制不可省略，未產稿。請編輯原需求或使用手動規則。",
                    "当前规则无法完整应用本次修改。其他币种、状态、门槛或精确小时限制不可省略，未生成草稿。请编辑原需求或使用手动规则。",
                    "通貨、状態、しきい値、厳密な時間指定などの条件は省略できません。下書きは未作成です。元の依頼を編集するか手動ルールを使用してください。",
                    "No draft. Currency, status, threshold and exact-hour constraints cannot be dropped. Edit the original request or use manual rules."));
        }
        if (days<2 || days>365) return clarify(AiLocalizedTextBuilder.msg(locale,
                "請指定 2 至 365 個 UTC 日。","请指定 2 至 365 个 UTC 日。","UTC で 2～365 日を指定してください。","Specify 2–365 UTC days."));
        String summary = scope(locale, days) + "\n";
        if (source == null || (revision && (!source.getDatasourceCode().equals(prior.getSourceDatasourceCode())
                || !StructuredIntentValidator.resolveTableName(source).equals(prior.getSourceTable()))))
            return clarify(summary + AiLocalizedTextBuilder.msg(locale,
                    "來源已變更或未指定。請選擇來源後重新核對完整需求。", "来源已变更或未指定。请选择来源后重新核对完整需求。",
                    "ソースを選び直し、依頼全体を再確認してください。", "Select the source and recheck the full request."));
        Map<?,?> fields = source.getTableSchemas().get("fields") instanceof Map<?,?> f ? f : Map.of();
        var missing = new java.util.ArrayList<String>();
        for (var key : List.of("user_id","currency","amount","biz_type","event_time")) {
            if (fields.get(key) == null || fields.get(key).toString().isBlank()
                    || ("amount".equals(key) && !StructuredIntentValidator.isNumericType(fields.get(key).toString())))
                missing.add(key);
        }
        if (!source.getCandidateDimensions().contains("user_id")) missing.add("user_id (" +
                AiLocalizedTextBuilder.msg(locale,"候選維度","候选维度","集計キー","grouping key") + ")");
        if (!missing.isEmpty()) return clarify(summary + AiLocalizedTextBuilder.msg(locale,
                "請在 Kafka 來源補齊或修正映射，或切換來源再核對", "请在 Kafka 来源补齐或修正映射，或切换来源再核对",
                "Kafka のマッピングを修正するかソースを変更して再確認してください", "Fix these Kafka mappings or switch source and recheck")
                + " · " + String.join(", ", missing));
        var rates = rates(metadata);
        if (rates.isEmpty()) return clarify(summary + AiLocalizedTextBuilder.msg(locale,
                "請先註冊並啟用匯率維表，再重新核對。", "请先注册并启用汇率维表，再重新核对。",
                "レート表を登録、有効化して再確認してください。", "Register and activate a rate lookup, then recheck.")
                + " HBASE_LOOKUP · currency → usd_rate");
        if (rates.size()!=1 || !singleRate(rates.get(0)) || (revision && prior.isUseFxConversion()
                && !rates.get(0).getDatasourceCode().equals(prior.getFxLookupCode())))
            return clarify(summary + AiLocalizedTextBuilder.msg(locale,
                    "匯率映射不唯一或已變更。請核對後只保留一個有效映射。", "汇率映射不唯一或已变更。请核对后只保留一个有效映射。",
                    "レートの候補が複数または変更されました。有効な対応を一つにしてください。", "Lookup changed or ambiguous. Verify a single mapping.")
                    + " currency → usd_rate · " + rates.stream().map(r -> "#" + r.getDatasourceId() + " " + r.getTableName()).toList());
        var intent = new StructuredFeatureIntent();
        intent.setSourceDatasourceCode(source.getDatasourceCode());
        intent.setSourceTable(StructuredIntentValidator.resolveTableName(source));
        intent.setDimensions(List.of("user_id"));
        intent.setAmountField("amount");
        intent.setWindowType("ROLLING");
        intent.setWindowValue(days);
        intent.setWindowUnit("DAY");
        intent.setFilterBizType("WITHDRAW");
        intent.setMetricType("MAX");
        intent.setUseFxConversion(true);
        intent.setTargetCurrency("USD");
        intent.setFxLookupCode(rates.get(0).getDatasourceCode());
        intent.setFeatureName(AiLocalizedTextBuilder.msg(locale,
                "近"+days+"日每位用戶最大出金金額（逐筆折算 USD）","近"+days+"日每位用户最大出金金额（逐笔折算 USD）",
                "過去"+days+"日間のユーザー別最大出金額（米ドル換算後）","Maximum USD withdrawal per user over "+days+" days"));
        var output = new LlmDialogueOutput();
        output.setAction("PRODUCE_INTENT");
        output.setIntent(intent);
        return output;
    }
}
