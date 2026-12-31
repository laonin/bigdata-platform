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
    private static final Pattern NATIVE = Pattern.compile("原[幣币值]|不(?:得|需|要|用|做)?(?:折|[換换])|未[換换]算"
            + "|換算しない|換算なし|(?:no|without)(?:fx|conversion)|donotconvert|unconverted|nativecurrency|originalcurrency");
    private static final Pattern CONVERT = Pattern.compile(
            "(?:折(?:合|算)?|[換换]算)(?:[為为成]|到)?(?:usd|u|美[金元])|(?:convert(?:ed)?to|in)usd|米ドル換算");
    private static final Pattern DURATION = Pattern.compile(
            "(?<![0-9.])([0-9]{1,8})(天|日|days?|小[時时]|時間|hours?|hrs?|分[鐘钟]|分間|minutes?|mins?)");
    private static final Pattern USER = Pattern.compile("用[戶户]|使用者|每[個个]?人|ユーザ|user(?:_?id)?");
    private static final Pattern EDIT = Pattern.compile("改[為为成用看]|修改|增加|新增|加上|改到|其他不[變变]|其餘|其余|保留|instead|keep|change|変更|追加");
    private static final Map<String,Pattern> METRICS = Map.of(
            "MAX", Pattern.compile("最大|最高|max(?:imum)?"),
            "MIN", Pattern.compile("最小|最低|min(?:imum)?(?:amount|value|withdraw|deposit|\\b)"),
            "SUM", Pattern.compile("[總总][額额]|加[總总]|合[計计]|[總总]和|累[計计]金[額额]|sum|totalamount"),
            "COUNT", Pattern.compile("次[數数]|[筆笔][數数]|件数|count|numberof(?:transactions|deposits|withdrawals)"));

    static Set<String> differences(String message, StructuredFeatureIntent previous, StructuredFeatureIntent raw,
                                   List<String> dimensions, String metric, String direction, String window,
                                   long seconds, String amount) {
        var errors = new LinkedHashSet<String>();
        String text = UsdWithdrawalRule.compact(message);
        var scope = TradeScope.read(text);
        boolean fx = raw.isUseFxConversion();
        boolean nativeAmount = NATIVE.matcher(text).find();
        boolean convert = CONVERT.matcher(text.replaceAll("不(?:得|需|要|用|做)?(?:折|[換换]算)(?:合|算|[為为成])?(?:usd|u|美[金元])", "")).find();
        boolean combined = COMBINED.matcher(text).find();
        boolean separate = SEPARATE.matcher(COMBINED.matcher(text).replaceAll(" ")).find();
        boolean groupsCurrency = dimensions.contains("currency");
        if (separate && !groupsCurrency || combined && groupsCurrency || combined && separate)
            errors.add("currency");
        if (nativeAmount && fx || convert && (!fx || nativeAmount || "COUNT".equals(metric))
                || scope.unsupportedTarget()) errors.add("currency / FX");
        if (scope.direction()==TradeScope.Direction.AMBIGUOUS
                || scope.direction()!=TradeScope.Direction.UNSPECIFIED && !scope.direction().name().equals(direction))
            errors.add("biz_type");
        if (scope.channel() && !dimensions.contains("channel")) errors.add("channel");
        boolean user = USER.matcher(text).find();
        if (user && !dimensions.contains("user_id")) errors.add("user_id");
        boolean explicitMetric = false;
        for (var entry : METRICS.entrySet()) {
            if (!entry.getValue().matcher(text).find()) continue;
            explicitMetric = true;
            if (!entry.getKey().equals(metric)) errors.add(entry.getKey());
        }
        if (text.matches(".*(?:金[額额]|amount).*") && !"amount".equals(amount)) errors.add("amount");
        var period = DURATION.matcher(text);
        boolean specified = false;
        while (period.find()) {
            specified = true;
            String unit = period.group(2);
            int factor = unit.matches("天|日|days?") ? 86400 : unit.matches("小[時时]|時間|hours?|hrs?") ? 3600 : 60;
            if (!"ROLLING".equals(window) || seconds != Long.parseLong(period.group(1))*factor) errors.add("window");
        }
        if (scope.cutoff() || UsdWithdrawalRule.splitNumber(message)) errors.add("window");

        // A new full specification stands on its own. In an edit, every axis
        // not changed by the user must agree with the preceding approved intent.
        boolean complete = specified && explicitMetric && user && scope.direction()!=TradeScope.Direction.UNSPECIFIED;
        if (previous!=null && !complete && (EDIT.matcher(text).find() || specified || separate || combined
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
            if (!expected.equals(new HashSet<>(dimensions))) errors.add("dimensions " + expected);
        }
        return errors;
    }
}
