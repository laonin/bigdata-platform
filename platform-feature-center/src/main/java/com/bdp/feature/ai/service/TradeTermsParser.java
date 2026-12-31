package com.bdp.feature.ai.service;

import java.util.*;
import java.util.regex.Pattern;

/** Closed vocabulary. Each part must be consumed exactly once. Never strip unknown conditions. */
final class TradeTermsParser {
    private TradeTermsParser() {}

    private static final Pattern TOKEN = Pattern.compile(
            "(?<period>[1-9][0-9]{0,3}(?:[個个])?(?:小[時时]|時間|hours?|分[鍾钟鐘]|分間?|minutes?|[天日]|days?))"
            + "|(?<direction>入金|存款|存入|充值|出金|提款|提[現现幣币]|取款|deposit(?:s)?|withdraw(?:als?|s)?)"
            + "|(?<user>用[戶户](?:id)?|使用者|每[個个]?人|user_?id|users?|ユーザー?)"
            + "|(?<channel>渠道(?:代[碼码])?|channel(?:s)?|チャネル)"
            + "|(?<count>次[數数]|[筆笔][數数]|件数|count)"
            + "|(?<max>最大(?:值)?|最高|maximum|max)"
            + "|(?<min>最小(?:值)?|最低|minimum|min)"
            + "|(?<sum>累[計计]|[總总]和|[總总]|合[計计]|加[總总]|sum|total)"
            + "|(?<amount>金[額额]|amount)"
            + "|(?<fx>(?:折(?:合|算)?|[換换]算)(?:[為为成])?(?:美元|usd|u)|米ドル換算|convert(?:ed)?tousd)"
            + "|(?<currency>原[幣币][別别]?|[幣币][別别種种]|currency|通貨別)"
            + "|(?<native>保留原[幣币]|不(?:[換换][匯汇]|折(?:算)?(?:usd|u)?)|換算なし|noconversion)"
            + "|(?:請|请|我需要|我想|[幫帮]我|我要看|想查一下|[統统][計计]|[計计]算|[單单]筆|[單单]笔|一[筆笔]|交易|"
            + "最近|[過过]去|往前|[滾滚][動动]|直近|近|每[個个]|各[個个]?|分[組组開开]|[維维]度|粒度|"
            + "口[徑径]|[時时][間间]|[週周]期|保留|先|逐[筆笔]|再|[後后]|[將将把是按以依的和與与及且×,、。:;]|"
            + "the|by|per|each|last|past|for|over|and|rolling|transactions?|を|の|ごとに|別に|と|で|集計)");

    static WindowReview.Terms subDay(String text) {
        var t = parse(text);
        return t!=null && !t.window().days() ? t : null;
    }

    static WindowReview.Terms parse(String text) {
        var w=TradeWindow.read(text);
        if (w==null || w.multiple() || w.seconds()<60) return null;
        var tokens=TOKEN.matcher(text);
        Set<String> flags=new HashSet<>();
        List<String> dims=new ArrayList<>();
        String direction=null, metric=null;
        for (int i=0; i<text.length(); i=tokens.end()) {
            if (!tokens.region(i,text.length()).lookingAt()) return null;
            if (tokens.group("direction")!=null) {
                if (direction!=null) return null;
                direction=TradeScope.read(tokens.group()).direction().name();
            }
            for (String key:List.of("sum","max","min","count")) {
                if (tokens.group(key)==null) continue;
                if (metric!=null) return null;
                metric=key.toUpperCase(Locale.ROOT);
            }
            for (String key:List.of("period","amount","currency","user","channel","native","fx")) {
                if (tokens.group(key)==null) continue;
                if (!flags.add(key)) return null;
                if (key.equals("user")) dims.add("user_id");
                if (key.equals("channel")) dims.add("channel");
                if (key.equals("currency")) dims.add("currency");
            }
        }
        if (metric==null || direction==null || dims.isEmpty() || !flags.contains("period")) return null;
        boolean fx=flags.contains("fx");
        if (fx && text.matches(".*(?:再|[後后])(?:折|[換换]算).*")) return null;
        if (dims.contains("currency") && !TradeIntentCheck.byCurrency(text)) return null;
        if (metric.equals("COUNT") ? fx || flags.contains("amount") : !flags.contains("amount") ||
                fx == dims.contains("currency") || fx && flags.contains("native")) return null;
        return new WindowReview.Terms(direction,metric,List.copyOf(dims),fx,w);
    }
}
