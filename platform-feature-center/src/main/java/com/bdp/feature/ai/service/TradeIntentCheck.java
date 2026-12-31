package com.bdp.feature.ai.service;

import com.bdp.feature.ai.dto.StructuredFeatureIntent;

import java.util.*;
import java.util.regex.Pattern;

/** Compare explicit business constraints with the normalized proposal. Never add a
 * grouping key or narrow a filter based on a guess about an omitted condition. */
final class TradeIntentCheck {
    private TradeIntentCheck() {}

    private static final Pattern SEPARATE = Pattern.compile(
            "(?:按|依|分|每|各|與|与|和|及|、)(?:原)?(?:幣種|币种|幣別|币别|幣|币|currency)"
            + "|(?:原[幣币]|[幣币][種种別别]|currency)(?:分[組组開开別别]|各自|單獨|单独|別)"
            + "|通貨(?:別|ごと|単位)|通貨でグループ|(?:by|per|each|and|groupedby)currency|currency(?:wise|grouping)");
    private static final Pattern COMBINED = Pattern.compile(
            "(?:不(?:要|再)?(?:按|分|區分|区分|依)|忽略|跨)(?:原)?(?:[幣币][種种別别]?|currency)"
            + "|通貨(?:を問わず|別にしない|で分けない)|(?:withoutgroupingby|notgroupby|notgroupedby|notby|regardlessof)currency|acrosscurrencies");
    private static final Pattern NATIVE = Pattern.compile("原[幣币值]|取消(?:折|[換换])|不(?:得|需|要|用|做)?(?:折|[換换])|未[換换]算"
            + "|換算しない|換算なし|(?:no|without)(?:fx|conversion)|donotconvert|unconverted|nativecurrency|originalcurrency");
    private static final Pattern CONVERT = Pattern.compile(
            "(?:折(?:合|算)?|[換换]算)(?:[為为成]|到)?(?:usd|u|美[金元])|(?:convert(?:ed)?to|in)usd|米ドル換算");
    private static final Pattern USER = Pattern.compile("用[戶户]|客[戶户]|使用者|每[個个]?人|ユーザ|user(?:_?id)?");
    private static final Pattern EDIT = Pattern.compile("改[為为成用看]|修改|增加|新增|加上|改到|其他不[變变]|其餘|其余|保留|instead|keep|change|変更|追加");
    private static final Map<String,Pattern> METRICS = Map.of(
            "MAX", Pattern.compile("最大|最高|max(?:imum)?"),
            "MIN", Pattern.compile("最小|最低|min(?:imum)?(?:amount|value|withdraw|deposit|\\b)"),
            "SUM", Pattern.compile("[總总]金?[額额]|加[總总]|合[計计]|[總总]和|累[計计]金[額额]|sum|totalamount"),
            "COUNT", Pattern.compile("次[數数]|[筆笔][數数]|件数|count|numberof(?:transactions|deposits|withdrawals)"));

    static boolean byCurrency(String text) {
        return SEPARATE.matcher(COMBINED.matcher(text).replaceAll(" ")).find();
    }

    static boolean combined(String text) {
        return COMBINED.matcher(text).find();
    }

    static boolean conversionRequested(String text) {
        return CONVERT.matcher(text.replaceAll("(?:取消|不(?:得|需|要|用|做)?)(?:折|[換换]算)(?:合|算|[為为成])?(?:usd|u|美[金元])", "")).find();
    }

    static boolean nativeAmount(String text) {
        return NATIVE.matcher(text).find();
    }

    static String confirmedTerms(String text, TradeScope scope, String locale) {
        var terms = new ArrayList<String>();
        if (scope.direction()==TradeScope.Direction.DEPOSIT)
            terms.add(AiLocalizedTextBuilder.msg(locale,"入金","入金","入金","deposit")+" (DEPOSIT)");
        if (scope.direction()==TradeScope.Direction.WITHDRAW)
            terms.add(AiLocalizedTextBuilder.msg(locale,"出金","出金","出金","withdrawal")+" (WITHDRAW)");
        var metrics = METRICS.entrySet().stream().filter(e->e.getValue().matcher(text).find()).toList();
        if (metrics.size()==1) {
            String metric=metrics.get(0).getKey();
            String label=switch(metric) {
                case "MAX" -> AiLocalizedTextBuilder.msg(locale,"單筆最大值","单笔最大值","最大値","maximum");
                case "MIN" -> AiLocalizedTextBuilder.msg(locale,"單筆最小值","单笔最小值","最小値","minimum");
                case "SUM" -> AiLocalizedTextBuilder.msg(locale,"總額","总额","合計","total");
                default -> AiLocalizedTextBuilder.msg(locale,"筆數","笔数","件数","count");
            };
            terms.add(label+" ("+metric+")");
        }
        if (USER.matcher(text).find()) terms.add(AiLocalizedTextBuilder.msg(locale,"用戶","用户","ユーザー","user")+" (user_id)");
        if (scope.channel()) terms.add(AiLocalizedTextBuilder.msg(locale,"渠道","渠道","チャネル","channel")+" (channel)");
        if (NATIVE.matcher(text).find()) terms.add(AiLocalizedTextBuilder.msg(locale,"原幣不折算","原币不折算","換算なし","no conversion"));
        else if (CONVERT.matcher(text).find() && !scope.unsupportedTarget())
            terms.add(AiLocalizedTextBuilder.msg(locale,"折算 USD","折算 USD","USD 換算","convert to USD"));
        return terms.isEmpty() ? "" : String.join(" · ",terms)+"。";
    }

    static Set<String> differences(String message, StructuredFeatureIntent previous, StructuredFeatureIntent raw,
                                   List<String> dimensions, String metric, String direction, String window,
                                   long seconds, String amount) {
        var errors = new LinkedHashSet<String>();
        String text = UsdWithdrawalRule.compact(message);
        var scope = TradeScope.read(text);
        boolean fx = raw.isUseFxConversion();
        boolean nativeAmount = NATIVE.matcher(text).find();
        boolean convert = conversionRequested(text);
        boolean combined = combined(text);
        boolean separate = byCurrency(text);
        boolean groupsCurrency = dimensions.contains("currency");
        if (separate && !groupsCurrency || combined && groupsCurrency || combined && separate)
            errors.add("currency");
        if (nativeAmount && !"COUNT".equals(metric) && !groupsCurrency
                && (previous != null && previous.isUseFxConversion() || text.contains("取消折") || text.contains("取消換") || text.contains("取消换")))
            errors.add("currency");
        if (nativeAmount && fx || convert && (!fx || nativeAmount || "COUNT".equals(metric))
                || scope.unsupportedTarget()) errors.add("currency / FX");
        if (scope.direction()==TradeScope.Direction.AMBIGUOUS
                || scope.direction()!=TradeScope.Direction.UNSPECIFIED && !scope.direction().name().equals(direction))
            errors.add("biz_type");
        if (scope.channel() && !dimensions.contains("channel")) errors.add("channel");
        var explicitKeys = DailyTradeRule.explicitDimensions(text);
        if (!explicitKeys.isEmpty() && !explicitKeys.equals(dimensions)) errors.add("dimensions " + explicitKeys);
        boolean user = USER.matcher(text).find();
        if (user && !dimensions.contains("user_id")) errors.add("user_id");
        boolean explicitMetric = false;
        for (var entry : METRICS.entrySet()) {
            if (!entry.getValue().matcher(text).find()) continue;
            explicitMetric = true;
            if (!entry.getKey().equals(metric)) errors.add(entry.getKey());
        }
        if (text.matches(".*(?:金[額额]|amount).*") && !"amount".equals(amount)) errors.add("amount");
        var period = TradeWindow.read(text);
        boolean specified = period!=null;
        if (specified && (!"ROLLING".equals(window) || period.multiple() || seconds!=period.seconds()))
            errors.add("window");
        if (scope.cutoff() || UsdWithdrawalRule.splitNumber(message)) errors.add("window");

        // A new full specification stands on its own. In an edit, every axis
        // not changed by the user must agree with the preceding approved intent.
        var geography = GeographicGrouping.read(message);
        boolean complete = specified && explicitMetric && (user || !explicitKeys.isEmpty()
                || geography.containsValue(GeographicGrouping.Action.ADD)) && scope.direction()!=TradeScope.Direction.UNSPECIFIED;
        if (previous!=null && !complete && (!geography.isEmpty() || EDIT.matcher(text).find() || specified || separate || combined
                || nativeAmount || convert || scope.direction()!=TradeScope.Direction.UNSPECIFIED)) {
            if (!specified && (!window.equals(previous.getWindowType())
                    || !Objects.equals(raw.getWindowUnit(),previous.getWindowUnit())
                    || !Objects.equals(raw.getWindowValue(),previous.getWindowValue()))) errors.add("window");
            if (scope.direction()==TradeScope.Direction.UNSPECIFIED
                    && !direction.equals(Objects.toString(previous.getFilterBizType(),""))) errors.add("biz_type");
            if (!explicitMetric && !metric.equals(previous.getMetricType())) errors.add("metric");
            if (previous.getAmountField()!=null && !amount.equals(previous.getAmountField())) errors.add("amount");
            if (!nativeAmount && !convert && fx!=previous.isUseFxConversion()
                    || fx && previous.isUseFxConversion() && !Objects.equals(raw.getFxLookupCode(),previous.getFxLookupCode()))
                errors.add("FX");
            Set<String> expected = new LinkedHashSet<>(previous.getDimensions());
            if (separate) expected.add("currency");
            if (combined) expected.remove("currency");
            if (scope.channel()) expected.add("channel");
            if (user) expected.add("user_id");
            // Only compare the proposal. Authority and mapped columns are checked separately.
            geography.forEach((key, action) -> {
                if (action == GeographicGrouping.Action.REMOVE) expected.removeIf(key::matchesField);
                if (action == GeographicGrouping.Action.ADD) dimensions.stream().filter(key::matchesField).forEach(expected::add);
            });
            if (!expected.equals(new HashSet<>(dimensions))) errors.add("dimensions " + expected);
        }
        return errors;
    }
}
