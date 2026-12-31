package com.bdp.feature.ai.service;

import java.util.List;
import java.util.regex.Pattern;

/** Explicit, per-transaction USD amounts only. No extraction from a partially matched request. */
record DailyFxPhrase(List<String> dimensions, int days, String direction, String metric) {
    private static final String USER = "(?:用[戶户](?:id)?|使用者|user_id)";
    private static final String CHANNEL = "(?:渠道|channel)";
    private static final String STAT = "(?:[統统][計计]|[計计]算)";
    private static final String AMOUNT = "金[額额]";
    // Words with more than one role belong to a phrase, not a global stop-word list.
    // In particular, 取 can introduce a period or an aggregate, and 後 must not reverse FX order.
    private static final String EACH = "(?:逐|每一?)[筆笔]";
    private static final String OBJECT = "[將将把]";
    private static final String VIEW = "(?:[來来]?看|" + STAT + "(?:一下)?)";
    private static final String TRADE = "(?:入金|存入|存款|充值|出金|提款|提[現现]|取款)";
    private static final String ADD = "(?:加[總总]|合[計计]|求和|[總总]和)";
    private static final String ABOUT = "(?:[針针][對对]|[對对][於于]|[圍围][繞绕])";
    private static final String RANGE = "(?:[時时][間间](?:[範范][圍围])?|(?:[統统][計计])?期[間间]|[範范][圍围])";
    private static final String BASIS = "(?:(?:[計计]算|[統统][計计])?口[徑径]|[計计]算方式)";
    private static final String IS = "(?:[為为]|是|:)";
    private static final String REVOKED_HISTORY = "(?:(?:之前|先前|原[來来])(?:要求|指定)?按?(?:全部|所有|全量)[歷历]史,"
            + "(?:[現现]在|本次)(?:作[廢废]|取消)[。,])?";
    private static final Pattern INTRO = Pattern.compile(REVOKED_HISTORY +
            "(?:[請请]|麻[煩烦]|能不能|能否|能|可否|可不可以|可以|我想要?|我需要)?(?:[幫帮替給给]我)?"
            + "(?:(?:(?:[產产]出|新增|新建|做|[創创]建|建立|建|配(?:置)?|生成|[設设][計计])(?:(?:一|[單单])?[個个項项])?新?"
            + "(?:(?<header>" + TRADE + ")(?:交易)?的?)?特[徵征]|"
            + STAT + "一下|算一下|想查一下)(?:行?[嗎吗])?[,?:。]?)?");
    private static final String GROUPING =
            "(?:[先再]|最[後后](?:記得|记得)?)?(?:按(?:照)?|依(?:照)?|以|分[組组]用|粒度" + IS + ")(?<key>" + USER + "(?:[與与和及×、]" + CHANNEL + ")?|" + CHANNEL + ")"
            + "(?:分[組组]|[為为][單单]位|[為为]粒度)?[後后]?(?:" + VIEW + ")?";
    private static final String PERIOD =
            "(?:" + ABOUT + "|" + RANGE + IS + "?|[與与]|在)?(?:覆[蓋盖]|抓|取|[選选]取|" + VIEW + ")?"
            + "(?:近|最近|[過过]去)(?<days>[1-9][0-9]{0,2})[天日](?:的?(?:[資资]料|[數数][據据]|表[現现]))?的?";
    private static final String FILTER =
            "(?:(?:[先再]?" + ABOUT + "|我要看|(?:只|就|[僅仅])(?:看|算|保留)|[範范][圍围][鎖锁]定|交易[僅仅]?限|(?:只|[僅仅])?" + STAT + ")?"
            + "(?<type>" + TRADE + ")(?:交易)?的?(?:[來来]?" + STAT + "|就好|即可)?|就(?<topic>" + TRADE + ")而言|聚焦在(?<focus>" + TRADE + ")上)";
    private static final String CONVERSION =
            "(?:" + BASIS + IS + "|[執执]行|再?(?<frame>以|用|按|[採采]用))?"
            + "先?(?:" + EACH + "(?:" + OBJECT + "?" + AMOUNT + ")?|" + OBJECT + EACH + AMOUNT + ")都?"
            + "(?:折(?:合|算)?|[換换]算)(?:[為为成]|到)?(?:美元|usd|u)";
    private static final Pattern AS_BASIS = Pattern.compile("(?:作[為为]|[為为])" + BASIS);
    private static final Pattern AS_CALCULATION = Pattern.compile("[來来]算");
    private static final Pattern OF_BASIS = Pattern.compile("的" + BASIS);
    private static final String EXTREME =
            "(?:其中的?)?(?:[單单][筆笔])?(?:" + AMOUNT + "的?)?最[大小高低](?:一[筆笔])?(?:值|" + AMOUNT + ")?";
    private static final String TOTAL =
            "[總总]金?[額额]|(?:加[總总]|累[計计]|合[計计])" + AMOUNT
            + "|(?:" + OBJECT + "?" + AMOUNT + ")?" + ADD + "|" + AMOUNT + "的?[總总]和";
    private static final String AGGREGATE =
            "(?:[後后]再?|再)?(?:取|求|算|只需要|" + STAT + ")?(?:" + EXTREME + "|" + TOTAL + ")";
    // A metric label is declarative. An explicit conversion-before-aggregation
    // must follow it immediately. Never reinterpret "take MAX then convert".
    private static final String LABELLED = BASIS + IS + "(?<declared>" + EXTREME + "|" + TOTAL + "),?"
            + "(?:折(?:合|算)?|[換换]算)(?:[為为成]|到)?(?:美元|usd|u)[後后]再?" + STAT;
    private static final Pattern PART = Pattern.compile(GROUPING + "|" + PERIOD + "|" + FILTER + "|" + LABELLED
            + "|(?<convert>" + CONVERSION + ")|(?<operation>" + AGGREGATE + ")");
    private static final Pattern JOIN = Pattern.compile("[,;。]?(?:[並并]且?|且|以及|然[後后])?[請请]?");

    static DailyFxPhrase parse(String text) {
        var intro = INTRO.matcher(text);
        if (!intro.lookingAt()) return null;
        var part = PART.matcher(text);
        var join = JOIN.matcher(text);
        int at = intro.end(), days = 0;
        String direction = intro.group("header"), metric = null;
        Pattern closing = null;
        List<String> dimensions = null;
        boolean converted = false;
        // Direction in a feature title occupies the same slot as a standalone trade filter.
        int partCount = direction == null ? 5 : 4;
        for (int n = 0; n < partCount; n++) {
            if (n > 0 && join.region(at, text.length()).lookingAt()) at = join.end();
            if (!part.region(at, text.length()).lookingAt()) return null;
            if (part.group("key") != null && dimensions == null) {
                String key = part.group("key");
                dimensions = key.matches(USER) ? List.of("user_id")
                        : key.matches(CHANNEL) ? List.of("channel") : List.of("user_id", "channel");
            } else if (part.group("days") != null && days == 0) {
                days = Integer.parseInt(part.group("days"));
            } else if ((part.group("type") != null || part.group("topic") != null || part.group("focus") != null) && direction == null) {
                direction = part.group("type") != null ? part.group("type")
                        : part.group("topic") != null ? part.group("topic") : part.group("focus");
            } else if (part.group("convert") != null && !converted) {
                converted = true;
                // A wrapper must close immediately after its aggregate. Never strip labels globally.
                String frame = part.group("frame");
                if (frame != null) closing = switch (frame) {
                    case "以", "用" -> AS_BASIS;
                    case "按" -> AS_CALCULATION;
                    default -> OF_BASIS;
                };
            } else if (metric==null && (part.group("operation")!=null && converted
                    || part.group("declared")!=null && !converted)) {
                String operation = part.group("operation");
                if (operation==null) {
                    operation=part.group("declared");
                    converted=true;
                    n++; // the label and conversion together fill two slots
                }
                metric = operation.matches(".*最[大高].*") ? "MAX" : operation.matches(".*最[小低].*") ? "MIN" : "SUM";
            } else return null;
            at = part.end();
            if (closing != null && metric != null) {
                var end = closing.matcher(text).region(at, text.length());
                if (!end.lookingAt()) return null;
                at = end.end();
                closing = null;
            }
        }
        if (!converted || dimensions==null || direction==null || days==0 || metric==null) return null;
        String ending = text.substring(at);
        return ending.isEmpty() || ending.matches("就好|即可|[嗎吗]")
                ? new DailyFxPhrase(dimensions, days, direction, metric) : null;
    }
}
