package com.bdp.feature.ai.service;

import com.bdp.feature.ai.dto.LlmDialogueOutput;
import com.bdp.feature.ai.dto.StructuredFeatureIntent;
import com.bdp.feature.dto.CrossSourceMetadataContext;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import static com.bdp.feature.ai.service.AiLocalizedTextBuilder.msg;

/** Only complete day-based requests qualify. Never discard unconsumed qualifiers. */
final class DailyTradeRule {
    private DailyTradeRule() {}
    private static final String PERIOD = "(?:近|最近|[過过]去|往前[滾滚][動动])[1-9][0-9]{0,2}[天日]";
    private static final String CHANNEL = "(?:渠道|channel)(?:代[碼码])?";
    private static final String USER = "(?:用[戶户](?:id)?|使用者|user_id)";
    private static final String CURRENCY_KEY = "(?:原?[幣币][別别種种]|原[幣币]|currency)";
    private static final String GROUP = "(?:(?:按|依|每[個个])" + CHANNEL + "(?:[與与和及]" + CURRENCY_KEY + ")?"
            + "|(?:按|依|每位|每[個个])" + USER + "(?:[與与和及](?:渠道|channel|" + CURRENCY_KEY + "))?"
            + "|以(?:" + CHANNEL + "|" + USER + ")[為为][單单]位)(?:分[組组])?";
    private static final String ACTION = "(?:[統统][計计]|[計计]算|算)?";
    private static final String DIRECTION = "(?:入金|存入|存款|充值|提款|出金|提[現现])";
    private static final String FX = "(?:折(?:合|算)?|[換换]算)(?:[為为成])?(?:美元|usd|u)";
    private static final String METRIC = "(?:次[數数]|[筆笔][數数]|[總总]金?[額额]|金[額额]合[計计]|累[計计]金[額额]"
            + "|(?:[單单][筆笔])?最[大小高低](?:一[筆笔])?金[額额]|金[額额]的?最[大小高低]值)";
    // A display request can name the metric before the grouping. The trailing clause
    // must still specify per-event FX or explicitly put conversion before aggregation.
    private static final String DISPLAY = "(?<displayPeriod>" + PERIOD + ")的?(?<displayDirection>" + DIRECTION + ")"
            + ",?(?:[幫帮]我)?[把將将](?<displayMetric>" + METRIC + ")(?<displayGroup>" + GROUP + ")列出[來来]?";
    private static final Pattern REQUEST = Pattern.compile(
            "(?:不用[統统][計计](?<omitted>" + DIRECTION + ")[。,][這这]次)?(?:" + DISPLAY + "|"
            + "(?:(?<group>" + GROUP + "),?" + ACTION + "(?<period>" + PERIOD + ")"
            + "|(?<periodFirst>" + PERIOD + "),?(?<groupLast>" + GROUP + ")" + ACTION + ")的?"
            + "(?:(?<direction>" + DIRECTION + ")的?(?<fx>" + FX + ")?(?<metric>" + METRIC + ")"
            + "|(?<metricFirst>" + METRIC + ")(?:是多少)?[,?]交易[僅仅]?限(?<directionLast>" + DIRECTION + ")))"
            + "(?:,?(?:先(?<convert>" + FX + ")再(?:[統统][計计]|加[總总])|(?<beforeAggregation>" + FX + ")[後后][統统][計计]|逐[筆笔](?<perEvent>" + FX + ")"
            + "|(?<native>(?<groupCurrency>原[幣币]分[組组],?)?(?:按原[幣币][計计]算,?)?(?:保留原[幣币]|不[換换][匯汇]|不折算?))))?");

    private static List<String> dimensions(String group) {
        group = group.replaceFirst("分[組组]$", "");
        boolean user = group.matches(".*" + USER + ".*");
        if (group.matches(".*[與与和及]" + CURRENCY_KEY)) return List.of(user?"user_id":"channel","currency");
        if (!user) return List.of("channel");
        if (group.endsWith("渠道") || group.endsWith("channel")) return List.of("user_id", "channel");
        return List.of("user_id");
    }

    private static List<String> keys(Matcher m) {
        var dims = dimensions(m.group("displayGroup") != null ? m.group("displayGroup")
                : m.group("group") == null ? m.group("groupLast") : m.group("group"));
        if (m.group("groupCurrency") == null) return dims;
        if (dims.contains("currency")) return List.of(); // duplicate grouping
        var grouped = new ArrayList<>(dims);
        grouped.add("currency");
        return List.copyOf(grouped);
    }

    static List<String> explicitDimensions(String text) {
        var m = REQUEST.matcher(text);
        if (!m.matches()) {
            var phrase = DailyFxPhrase.parse(text);
            return phrase == null ? List.of() : phrase.dimensions();
        }
        return keys(m);
    }

    static LlmDialogueOutput parse(String text, String locale, CrossSourceMetadataContext ctx, Long preferred, boolean rulesOnly) {
        var m = REQUEST.matcher(text);
        if (!m.matches()) {
            // A labelled grain can precede or follow the currency instruction. Only
            // accept fully consumed, native daily amounts with a bound source.
            if (preferred!=null && text.contains("粒度") && TradeIntentCheck.byCurrency(text)) {
                var spec=TradeTermsParser.parse(text);
                if (spec!=null && spec.supported() && spec.window().days() && !spec.fx()
                        && !spec.metric().equals("COUNT") && spec.dims().contains("currency") && spec.dims().size()>1
                        && !text.contains("代碼") && !text.contains("代码")) {
                    var dims=new ArrayList<>(spec.dims());
                    dims.remove("currency");
                    dims.add("currency");
                    return build(text,locale,ctx,preferred,List.copyOf(dims),
                            Math.toIntExact(spec.window().seconds()/86400),TradeScope.Direction.valueOf(spec.direction()),spec.metric(),false);
                }
            }
            var phrase = DailyFxPhrase.parse(text);
            if (phrase == null) return null;
            return build(text, locale, ctx, preferred, phrase.dimensions(), phrase.days(),
                    TradeScope.read(phrase.direction()).direction(), phrase.metric(), true);
        }
        var dims = keys(m);
        if (dims.isEmpty()) return null;
        boolean display = m.group("displayGroup") != null;
        if (display && m.group("perEvent") == null && m.group("convert") == null) return null;
        // Inline currency keys plus an explicit native basis are unambiguous.
        // Keep the previous assisted path for less explicit user-level requests.
        boolean explicitNative = dims.contains("currency") && m.group("native")!=null && m.group("groupCurrency")==null;
        if (!rulesOnly && !display && dims.contains("user_id") && m.group("perEvent") == null && !explicitNative) return null;
        String period = display ? m.group("displayPeriod")
                : m.group("period") == null ? m.group("periodFirst") : m.group("period");
        int days = Integer.parseInt(period.replaceAll("[^0-9]", ""));
        String direction = display ? m.group("displayDirection") : m.group("direction") == null ? m.group("directionLast") : m.group("direction");
        // A cancelled direction never supplies the new filter. Require its explicit opposite.
        if (m.group("omitted") != null && TradeScope.read(m.group("omitted")).direction()
                == TradeScope.read(direction).direction()) return null;
        String metricText = display ? m.group("displayMetric") : m.group("metric") == null ? m.group("metricFirst") : m.group("metric");
        String metric = metricText.matches(".*最[大高].*") ? "MAX" : metricText.matches(".*最[小低].*") ? "MIN"
                : metricText.matches("[次筆笔][數数]") ? "COUNT" : "SUM";
        boolean fx = m.group("fx")!=null || m.group("convert")!=null
                || m.group("beforeAggregation")!=null || m.group("perEvent")!=null;
        boolean byCurrency = dims.contains("currency");
        if (fx && (m.group("native")!=null || byCurrency || metric.equals("COUNT"))
                || !fx && !byCurrency && !metric.equals("COUNT")
                || text.matches(".*再加[總总]") && !metric.equals("SUM")) return null;
        return build(text, locale, ctx, preferred, dims, days, TradeScope.read(direction).direction(), metric, fx);
    }

    private static LlmDialogueOutput build(String text, String locale, CrossSourceMetadataContext ctx, Long preferred,
                                           List<String> dims, int days, TradeScope.Direction direction, String metric, boolean fx) {
        boolean channelOnly = dims.contains("channel") && !dims.contains("user_id");
        if (days == 1) return UsdWithdrawalRule.clarify(
                String.join(" × ", dims) + " · " + direction + " · " + metric
                + (fx ? " · USD" : "") + " · " + TradeWindow.oneDayBoundary(locale));
        if (days<2 || days>365) return UsdWithdrawalRule.clarify(msg(locale,
                "請指定 2 至 365 個 UTC 日。", "请指定 2 至 365 个 UTC 日。",
                "UTC で 2～365 日を指定してください。", "Specify 2–365 UTC days."));
        var sources = ctx.getKafkaSources().stream()
                .filter(k -> preferred==null || preferred.equals(k.getDatasourceId())).toList();
        if (sources.size()!=1) return UsdWithdrawalRule.clarify(msg(locale,"請選擇一個來源。","请选择一个来源。",
                "ソースを一つ選択してください。","Select one source."));
        var source = sources.get(0);
        var fields = StructuredIntentValidator.extractApprovedFieldNames(source);
        if (channelOnly && text.matches(".*代[碼码].*") && fields.stream()
                .anyMatch(f -> "channelcode".equalsIgnoreCase(f.replace("_","")))) {
            return UsdWithdrawalRule.clarify(msg(locale,
                    "來源含渠道代碼欄。請明確指定要分組的欄位，不會自動替換為 channel。",
                    "来源含渠道代码字段。请明确指定分组字段，不会自动换成 channel。",
                    "チャネルコード列があります。集計キーを指定してください。channel に置き換えません。",
                    "A channel code column exists. Specify the grouping field. It will not be replaced by channel."));
        }
        if (channelOnly && (!fields.contains("channel") || !source.getCandidateDimensions().contains("channel"))) {
            return UsdWithdrawalRule.clarify(msg(locale,
                    "請選擇有 channel 欄位、且已核准以此欄分組的來源。",
                    "请选择有 channel 字段且已核准按该字段分组的来源。",
                    "channel 列があり、この列での集計が承認されたソースを選択してください。",
                    "Select a source with a channel field approved for grouping."));
        }
        var intent = new StructuredFeatureIntent();
        intent.setSourceDatasourceCode(source.getDatasourceCode());
        intent.setSourceTable(StructuredIntentValidator.resolveTableName(source));
        intent.setDimensions(dims);
        intent.setWindowType("ROLLING");
        intent.setWindowUnit("DAY");
        intent.setWindowValue(days);
        intent.setFilterBizType(direction.name());
        intent.setMetricType(metric);
        intent.setAmountField("amount");
        intent.setUseFxConversion(fx);
        if (fx) {
            var rates = UsdWithdrawalRule.rates(ctx);
            if (rates.size()!=1 || !UsdWithdrawalRule.singleRate(rates.get(0)))
                return UsdWithdrawalRule.clarify(msg(locale,"請核對唯一匯率映射","请核对唯一汇率映射",
                        "一意のレート設定を確認してください","Verify one rate mapping")+" · currency → usd_rate");
            intent.setFxLookupCode(rates.get(0).getDatasourceCode());
            intent.setTargetCurrency("USD");
        }
        var out = new LlmDialogueOutput();
        out.setAction("PRODUCE_INTENT");
        out.setIntent(intent);
        return out;
    }
}
