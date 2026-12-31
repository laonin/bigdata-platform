package com.bdp.feature.ai.service;

import java.util.OptionalInt;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class DayScopeEvidence {
    private static final String WINDOW_CORE = "(?:最近|過去|过去|近)\\s*([1-9][0-9]{0,2})\\s*[天日]";
    private static final String SUFFIX = "\\s*(?:的\\s*)?(?:表現|表现|情況|情况)";

    private static final Pattern WITHDRAW_TARGET =
            Pattern.compile("(?:提現|提现|提款|出金)\\s*在\\s*" + WINDOW_CORE + SUFFIX);
    private static final Pattern DEPOSIT_TARGET =
            Pattern.compile("(?:入金|充值|存款)\\s*在\\s*" + WINDOW_CORE + SUFFIX);

    private static final Pattern WITHDRAW_TERMS = Pattern.compile("提現|提现|提款|出金");
    private static final Pattern DEPOSIT_TERMS = Pattern.compile("入金|充值|存款");
    private static final Pattern MIXED_TRADE = Pattern.compile(
            "充提|提充|存取|進出|进出|收支|雙向|双向|轉帳|转账|轉賬|转帐|退款|全交易|所有交易|全部交易|各類交易|各类交易");

    private static final Pattern DISQUALIFIER = Pattern.compile(
            "不(?!同)|非|沒|没|未|無|无|(?<![分區区類类幣币級级特個个])[別别]|勿|毋|甭|排除|除去|除了|以外|之外|忽略|無視|无视|略過|略过|跳過|跳过|省去|省略|去掉|去除|剔除|刪掉|删掉|刪除|删除|移除|抹除|丟棄|丢弃|捨棄|舍弃|拋棄|抛弃|過濾掉|过滤掉|免去|免除|免計|免计|免算|\\b(?:ignore|disregard|omit|skip|exclude)\\b"
            + "|全歷史|全历史|全部歷史|全部历史|所有歷史|所有历史|歷史全部|历史全部|歷來|历来|有史以來|有史以来|全量|全週期|全周期|全期間|全期间|不限時間|不限时间|all\\s*time|full\\s*history"
            + "|小時|小时|鐘頭|钟头|分鐘|分钟|秒鐘|秒钟|毫秒|(?<!\\w)\\d+\\s*h\\b|\\b\\d*\\s*(?:hours?|hrs?|mins?|minutes?|secs?|seconds?)\\b|(?<!\\d)\\d{1,2}:\\d{2}(?::\\d{2})?|整點|整点|零點|零点|午夜|凌晨|上午|下午|晚上|中午|\\b(?:UTC|GMT|CST)\\b"
            + "|自然日|自然天|自然週|自然周|自然月|工作日|交易日|日曆日|日历日|calendar\\s*days?"
            + "|上週|上周|上星期|上禮拜|上礼拜|本週|本周|這週|这周|下週|下周|上月|上個月|上个月|本月|這個月|这个月|下月|去年|今年|明年|前年|上季|本季|上季度|本季度|昨天|昨日|今天|今日|前天|明天|明日|當日|当日|當天|当天|年初至今|月初至今|週初至今|周初至今|\\b(?:last\\s+week|this\\s+week|last\\s+month|this\\s+month|yesterday|today|ytd|mtd|wtd|qtd)\\b"
            + "|20\\d{2}\\s*[-/.年]\\s*\\d{1,2}(?:\\s*[-/.月]\\s*\\d{1,2}\\s*日?)?|(?<!\\d)(?:0?[1-9]|1[0-2])\\s*[-/月]\\s*(?:0?[1-9]|[12]\\d|3[01])(?:\\s*日)?(?!\\d)|(?<!\\d)20\\d{6}(?!\\d)|截至|截止|直到|直至|起至|以來|以来|為止|为止|之前|以前|之後|之后|以後|以后|(?:自|從|从|到|至)\\s*\\d|月初|月底|月末|年初|年底|年末|週末|周末|[週周][一二三四五六日天]|星期[一二三四五六日天]|\\bQ[1-4]\\b|[1-4]季度|\\d{1,2}[號号]|\\b(?:as\\s+of|since|until|before|after)\\b"
            + "|如果|若|假如|假設|假设|倘若|要是|除非|否則|否则|萬一|万一|的話|的话|取消|撤銷|撤销|撤回|撤除|收回|作廢|作废|作罷|作罢|廢棄|废弃|廢止|废止|失效|打消|放棄|放弃|算了|暫緩|暂缓|停止|中止|終止|终止|反悔|否決|否决|駁回|驳回|拒絕|拒绝|禁止|\\b(?:retract|revoke|cancel|void)\\b"
            + "|改為|改为|改成|換成|换成|改看|改查|改統計|改统计|調整為|调整为|調整成|调整成|變更為|变更为|重新|再查|再看|改一下|換一下|换一下|幫我改|帮我改|不如改|還是改|还是改|另外|順便|顺便|還想|还想|再加|補充|补充|\\b(?:instead|change\\s+to|switch\\s+to)\\b",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern SECOND_WINDOW = Pattern.compile(
            "(?:最近|過去|过去|近|前|[這这本上下])\\s*(?:\\d+|[一二兩两三四五六七八九十百半幾几]+)\\s*(?:天|日|[週周]|星期|[禮礼]拜|[個个]?月|季度?|年|小時|小时|分鐘|分钟|秒)"
            + "|(?<!\\d)\\d+\\s*(?:天|日|[週周]|星期|[禮礼]拜|[個个]?月|季度?|年|小時|小时|分鐘|分钟|秒)"
            + "|\\b(?:last|past|recent|prev|previous|next)\\s+\\d*\\s*(?:days?|weeks?|months?|years?|hours?|d|w|m|h)\\b"
            + "|\\b\\d+\\s*(?:days?|weeks?|months?|years?|hours?|hrs?|d|w)\\b",
            Pattern.CASE_INSENSITIVE
    );

    private DayScopeEvidence() {}

    static public OptionalInt match(String text, String trade) {
        if (text == null || text.isEmpty() || trade == null) {
            return OptionalInt.empty();
        }
        Pattern target;
        Pattern opposite;
        if ("WITHDRAW".equals(trade)) {
            target = WITHDRAW_TARGET;
            opposite = DEPOSIT_TERMS;
        } else if ("DEPOSIT".equals(trade)) {
            target = DEPOSIT_TARGET;
            opposite = WITHDRAW_TERMS;
        } else {
            return OptionalInt.empty();
        }

        if (opposite.matcher(text).find()
                || MIXED_TRADE.matcher(text).find()
                || DISQUALIFIER.matcher(text).find()) {
            return OptionalInt.empty();
        }

        Matcher m = target.matcher(text);
        if (!m.find()) {
            return OptionalInt.empty();
        }
        int start = m.start();
        int end = m.end();
        String digits = m.group(1);
        if (m.find()) {
            return OptionalInt.empty();
        }

        int days = Integer.parseInt(digits);
        if (days < 1 || days > 365) {
            return OptionalInt.empty();
        }

        String remainder = text.substring(0, start) + " " + text.substring(end);
        if (SECOND_WINDOW.matcher(remainder).find()) {
            return OptionalInt.empty();
        }

        return OptionalInt.of(days);
    }
}
