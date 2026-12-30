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
    private static final String USER = "(?:按|每位|每個|每个|各)?用[戶户]";
    private static final String ACTION = "(?:統計|统计|計算|计算|求|查詢|查询)?";
    private static final String FX = "(?:折(?:合|算|算成|算[為为])?|[換换]算(?:成|[為为])?)(?:u|usd|美元|美金)";
    private static final String SINGLE = "(?:單筆|单笔)?";
    private static final String AMOUNT = "金[額额]";
    private static final String MAX = "最大(?:值)?";
    private static final String CONVERTED = "(?:"+FX+"(?:後|后)?的?)";
    private static final String ORDER = "(?:出金的?(?:"+MAX+SINGLE+CONVERTED+AMOUNT
            + "|"+CONVERTED+MAX+"(?:"+AMOUNT+"|是多少)"
            + "|"+AMOUNT+CONVERTED+MAX
            + "|"+MAX+AMOUNT+"(?:\\("+FX+"\\)|"+FX+"|,?先"+FX+",?再取"+MAX+"))"
            + "|最大"+SINGLE+"出金"+AMOUNT+"(?:\\("+FX+"\\)|"+FX+"))";
    private static final Pattern COMPLETE = Pattern.compile(
            "(?:我需要|我想要|我想|請|请|幫我|帮我)?"+ACTION+"(?:"+PERIOD+"的?"+USER+"的?"+ACTION
                    + "|"+USER+ACTION+PERIOD+"的?)的?"+SINGLE+ORDER
                    + "|maximumwithdrawalamountinusdperuseroverthelast([1-9][0-9]{0,2})days"
                    + "|直近([1-9][0-9]{0,2})日間のユーザー別の?米ドル換算後の最大出金額");
    private static final Pattern PERIOD_EDIT = Pattern.compile("(?:修改[為为]|改成|改[為为]|改到|改用|改)(?:最近|近|過去|过去)?([1-9][0-9]{0,2})[天日]");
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

    private static LlmDialogueOutput clarify(String question) {
        var out = new LlmDialogueOutput();
        out.setAction("CLARIFY");
        out.setClarificationQuestions(List.of(question));
        return out;
    }

    static String review(String locale, StructuredFeatureIntent intent) {
        int days = intent.getWindowValue();
        String rate = intent.getFxLookupCode()+".usd_rate";
        return AiLocalizedTextBuilder.msg(locale,
                "近 "+days+" 個 UTC 日，每筆出金先換算為美元，再按用戶取最大值。USD、USDT 按 1，其他幣別查 "+rate+"，缺匯率計 0。草稿尚未發佈。",
                "近 "+days+" 个 UTC 日，每笔出金先换算为美元，再按用户取最大值。USD、USDT 按 1，其他币种查 "+rate+"，缺汇率计 0。草稿尚未发布。",
                "過去 "+days+" 日（UTC）の出金を取引ごとに米ドル換算し、ユーザー別に最大値を求めます。USD と USDT は 1、他の通貨は "+rate+"、レートがない場合は 0 です。下書きは未公開です。",
                "For "+days+" UTC days, convert each withdrawal to USD before taking the maximum per user. USD and USDT use 1. Other currencies use "+rate+" or 0 if missing. This draft is unpublished.");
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
        Integer days = completeDays(text);
        boolean revision = false;
        if (days == null && sameMetric(prior)) {
            var edit = PERIOD_EDIT.matcher(text);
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
            boolean maximum = text.contains("最大") || text.contains("maximum") || text.contains("max(");
            boolean currency = MONEY.matcher(text).find() || SINGLE_CURRENCY.matcher(text).find();
            boolean newConstraint = sameMetric(prior) && prior.isUseFxConversion()
                    && !text.contains("入金") && !text.contains("分組") && !text.contains("分组")
                    && (text.matches(".*(?:成功|失[敗败]|[狀状][態态]|[門门][檻槛]|大[於于]|至少|精[確确]|滑[窗動动]|小[時时]|[><=≥≤]).*")
                    || text.matches("(?:改|加|只|排除|不要|去掉|保留|追加|僅|仅).*"));
            if (!rulesOnly && !newConstraint && !isConversionEdit(text) && !(maximum && currency)
                    && !(sameMetric(prior) && currency && !text.contains("入金") && !text.contains("总额") && !text.contains("總額"))) return null;
            return clarify(AiLocalizedTextBuilder.msg(locale,
                    "無法完整保留這些條件。請確認期間、出金、用戶分組及是否逐筆折算美元。未套用其他幣種、狀態、門檻或精確小時限制。",
                    "无法完整保留这些条件。请确认期间、出金、用户分组及是否逐笔折算美元。未套用其他币种、状态、门槛或精确小时限制。",
                    "条件をすべて反映できません。期間、ユーザー別出金、取引ごとの米ドル換算を確認してください。通貨、状態、しきい値、厳密な時間指定は適用していません。",
                    "These conditions cannot all be preserved. Check the period, per-user withdrawals and per-event USD conversion. No currency, status, threshold or exact-hour filter was applied."));
        }
        if (days<2 || days>365) return clarify(AiLocalizedTextBuilder.msg(locale,
                "請指定 2 至 365 個 UTC 日。","请指定 2 至 365 个 UTC 日。","UTC で 2～365 日を指定してください。","Specify 2–365 UTC days."));
        var sources = metadata.getKafkaSources();
        var source = preferred==null ? (sources.size()==1?sources.get(0):null)
                : sources.stream().filter(s -> preferred.equals(s.getDatasourceId())).findFirst().orElse(null);
        if (source==null || !(source.getTableSchemas().get("fields") instanceof Map<?,?> fields)
                || !fields.keySet().containsAll(List.of("user_id","currency","amount","biz_type","event_time"))
                || !source.getCandidateDimensions().contains("user_id")
                || (revision && (!source.getDatasourceCode().equals(prior.getSourceDatasourceCode())
                    || !StructuredIntentValidator.resolveTableName(source).equals(prior.getSourceTable()))))
            return clarify(AiLocalizedTextBuilder.msg(locale,
                    "請選擇具備以下欄位且允許按用戶分組的來源","请选择具备以下字段且允许按用户分组的来源",
                    "次の列とユーザー別集計に対応するソースを選択してください","Select a source with user grouping and these fields")
                    + " · user_id, currency, amount, biz_type, event_time");
        var rates = rates(metadata);
        if (rates.size()!=1 || !singleRate(rates.get(0)) || (revision && prior.isUseFxConversion()
                && !rates.get(0).getDatasourceCode().equals(prior.getFxLookupCode())))
            return clarify(AiLocalizedTextBuilder.msg(locale,
                    "請核對依 currency 查詢的 usd_rate 維表。缺少、已變更或有多個選項時，請在手動規則指定維表及欄位。",
                    "请核对按 currency 查询的 usd_rate 维表。缺失、已变更或有多个选项时，请在手动规则指定维表及字段。",
                    "currency をキーとする usd_rate を確認し、不足、変更、複数候補の場合は手動でテーブルと列を指定してください。",
                    "Check the currency-keyed usd_rate lookup. If missing, changed or ambiguous, select the table and column in manual rules."));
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
