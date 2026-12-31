package com.bdp.feature.ai.service;

import com.bdp.feature.ai.dto.LlmDialogueOutput;
import com.bdp.feature.ai.dto.StructuredFeatureIntent;
import com.bdp.feature.dto.CrossSourceMetadataContext;
import java.util.List;
import java.util.regex.Pattern;
import static com.bdp.feature.ai.service.AiLocalizedTextBuilder.msg;

/** Only complete day-based requests qualify. Never discard unconsumed qualifiers. */
final class DailyTradeRule {
    private DailyTradeRule() {}
    private static final String PERIOD = "(?:近|最近|[過过]去)([1-9][0-9]{0,2})[天日]";
    private static final String GROUP = "(?:按|每位|每[個个])(?:用[戶户]|使用者)(?:[與与和及](渠道|[幣币][別别種种]))?";
    private static final String ACTION = "(?:統計|统计|計算|计算|算)?";
    private static final String FX = "(?:折(?:合|算)?|[換换]算)(?:[為为成])?(?:美元|usd|u)";
    private static final Pattern REQUEST = Pattern.compile(
            "(?:"+GROUP+ACTION+PERIOD+"|"+PERIOD+GROUP+ACTION+")的?"
            + "(?<direction>入金|存入|存款|充值|提款|出金|提[現现])的?(?<fx>"+FX+")?"
            + "(?<metric>次[數数]|[筆笔][數数]|最[大小高低]金[額额]|[總总]金?[額额]|金[額额]合[計计]|累[計计]金[額额])"
            + "(?:,?(?:先(?<convert>"+FX+")再(?:統計|统计|加[總总])|(?<native>保留原[幣币]|不[換换][匯汇])))?");

    static LlmDialogueOutput parse(String text, String locale, CrossSourceMetadataContext ctx, Long preferred) {
        var m = REQUEST.matcher(text);
        if (!m.matches()) return null;
        String group = m.group(1) == null ? m.group(4) : m.group(1);
        int days = Integer.parseInt(m.group(2) == null ? m.group(3) : m.group(2));
        String metric = switch (m.group("metric").substring(0,2)) {
            case "次數", "次数", "筆數", "笔数" -> "COUNT";
            case "最大", "最高" -> "MAX";
            case "最小", "最低" -> "MIN";
            default -> "SUM";
        };
        boolean fx = m.group("fx")!=null || m.group("convert")!=null;
        boolean byCurrency = group!=null && !"渠道".equals(group);
        if (days<2 || days>365 || fx && (m.group("native")!=null || byCurrency || metric.equals("COUNT"))
                || !fx && !byCurrency && !metric.equals("COUNT")
                || text.matches(".*再加[總总]") && !metric.equals("SUM")) return null;
        var sources = ctx.getKafkaSources().stream()
                .filter(k -> preferred==null || preferred.equals(k.getDatasourceId())).toList();
        if (sources.size()!=1) return UsdWithdrawalRule.clarify(msg(locale,"請選擇一個來源。","请选择一个来源。",
                "ソースを一つ選択してください。","Select one source."));
        var source = sources.get(0);
        var intent = new StructuredFeatureIntent();
        intent.setSourceDatasourceCode(source.getDatasourceCode());
        intent.setSourceTable(StructuredIntentValidator.resolveTableName(source));
        intent.setDimensions(group==null ? List.of("user_id") : List.of("user_id",byCurrency?"currency":"channel"));
        intent.setWindowType("ROLLING");
        intent.setWindowUnit("DAY");
        intent.setWindowValue(days);
        intent.setFilterBizType(TradeScope.read(m.group("direction")).direction().name());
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
