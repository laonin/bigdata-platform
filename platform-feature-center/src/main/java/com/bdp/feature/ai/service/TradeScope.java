package com.bdp.feature.ai.service;

import com.bdp.feature.ai.dto.StructuredFeatureIntent;

import java.util.regex.Pattern;

import static com.bdp.feature.ai.service.AiLocalizedTextBuilder.msg;

/** Extracts explicit constraints for diagnostics only. Never treats an exclusion as a positive filter. */
record TradeScope(Direction direction, boolean originalCurrency, boolean unsupportedTarget,
                  boolean cutoff, String subDay, String days, boolean channel) {

    enum Direction { DEPOSIT, WITHDRAW, UNSPECIFIED, AMBIGUOUS }

    private static final String DEPOSIT = "入金|存入|存款|儲值|储值|充值|deposit(?:s)?";
    private static final String WITHDRAW = "出金|提[現现幣币]|提款|取款|withdraw(?:als?|s)?";
    private static final Pattern TYPE = Pattern.compile(
            "(排除|去除|剔除|去掉|不(?:要|用|是|含|包括)?|(?<![分組组種种幣币貨])(?:別|别)|非|without|exclude|except|not|no)?"
            + "(?:算|看|[統统][計计]|[計计]算|[計计]入|[計计]|保留)?(?:(" + DEPOSIT + ")|(" + WITHDRAW + "))(を除く|以外)?");
    private static final Pattern NATIVE = Pattern.compile(
            "原[幣币值]|原始金[額额]|取消(?:折|[換换])|不(?:要|用|做|需)?(?:折|[換换])|未[換换]算|nativecurrency|originalcurrency|withoutconversion");
    private static final Pattern OTHER_TARGET = Pattern.compile(
            "(?:折(?:合|算)?|[換换](?:算)?)(?:成|[為为])?(?!usd(?![a-z]))[a-z]{3,6}|"
            + "歐元|欧元|日元|日[圓圆]|人民[幣币]|[臺台]幣|美金以外|ユーロ|(?:in|to)(?:eur|jpy|gbp|cny|usdt)");
    private static final Pattern CUTOFF = Pattern.compile(
            "截至|截止|迄今|當下|当下|目前[為为]止|[現现]在(?!作[廢废]|取消|改|換|换|想|要)|今日|今天|本日|現時点|今まで|今から"
            + "|(?<![歷历]史)至今|(?:asof|through|until|upto|ending|from|right|till|to)now|today|currenttime|querytime"
            + "|(?:精[確确]|[嚴严]格|exact)(?:[滾滚滑][動动窗])?[0-9]*(?:小[時时]|分[鐘钟]|時間|[秒分]|hours?|minutes?)"
            + "|(?:2[5-9]|[3-9][0-9]|[1-9][0-9]{2,})(?:小[時时]|時間|h(?:ours?|rs?)?)");
    private static final Pattern SUB_DAY = Pattern.compile("[0-9]{1,6}(?:分[鐘钟]|小[時时]|時間|分間|秒|hours?|hrs?|minutes?|mins?)");
    private static final Pattern DAY = Pattern.compile("([1-9][0-9]{0,2})(?:天|日|days?)");
    private static final Pattern CHANNEL = Pattern.compile("渠道|通道|channel|チャネル");
    private static final Pattern NEGATED_CHANNEL = Pattern.compile(
            "(?:不(?:要|用|再|需|得)?(?:按|依|分|區分|区分|加|含|包括)?|取消|移除|去掉|去除|排除|剔除|刪[除掉]|删[除掉]|忽略|無需|无需|"
                    + "without|not(?:by|groupedby)|nogroupingby|exclude|remove|drop)"
                    + "(?:按(?:照)?|依(?:據|据)?|每[個个]?|各[個个]?)?(?:渠道|通道|channel|チャネル)(?:分[組组]|[維维]度)?");

    static TradeScope read(String compact) {
        boolean deposit = false, withdrawal = false, noDeposit = false, noWithdrawal = false;
        var tokens = TYPE.matcher(compact);
        while (tokens.find()) {
            boolean excluded = tokens.group(1) != null || tokens.group(4) != null;
            if (tokens.group(2) != null) {
                if (excluded) noDeposit = true;
                else deposit = true;
            } else {
                if (excluded) noWithdrawal = true;
                else withdrawal = true;
            }
        }
        Direction type = deposit && !noDeposit && !withdrawal ? Direction.DEPOSIT
                : withdrawal && !noWithdrawal && !deposit ? Direction.WITHDRAW
                : deposit || withdrawal || noWithdrawal || noDeposit ? Direction.AMBIGUOUS : Direction.UNSPECIFIED;
        var day = DAY.matcher(compact);
        var subDay = SUB_DAY.matcher(compact);
        boolean hasChannel = CHANNEL.matcher(NEGATED_CHANNEL.matcher(compact).replaceAll(" ")).find();
        return new TradeScope(type, NATIVE.matcher(compact).find(), OTHER_TARGET.matcher(compact).find(),
                CUTOFF.matcher(WithdrawalCutoffText.forDetection(compact)).find(), subDay.find() ? subDay.group() : "",
                day.find() ? day.group(1) : "", hasChannel);
    }

    boolean conflictsWithWithdrawal() {
        return direction == Direction.DEPOSIT || direction == Direction.AMBIGUOUS || originalCurrency || unsupportedTarget;
    }

    String limitation(String loc, StructuredFeatureIntent prior, boolean rulesOnly) {
        if (unsupportedTarget) return msg(loc,
                "僅支援折算為 USD。未替換目標幣別或產稿。", "仅支持折算为 USD。未替换目标币种或生成草稿。",
                "換算先は USD のみです。通貨を置き換えず、下書きも作成していません。",
                "Conversion is only available to USD. No currency was substituted and no draft was created.");
        if (direction == Direction.AMBIGUOUS) return msg(loc,
                "請指定要計入的交易類型。排除一類不代表只計另一類，未產稿。",
                "请指定要计入的交易类型。排除一类不代表只计另一类，未生成草稿。",
                "集計する取引種別を指定してください。除外だけでは対象を決められません。下書きはありません。",
                "Specify which transaction type to include. Excluding a type does not select its opposite. No draft.");
        boolean incoming = direction == Direction.DEPOSIT || (direction == Direction.UNSPECIFIED
                && prior != null && "DEPOSIT".equals(prior.getFilterBizType()));
        boolean outgoing = direction == Direction.WITHDRAW || (direction == Direction.UNSPECIFIED && UsdWithdrawalRule.sameMetric(prior));
        if (cutoff && outgoing && !originalCurrency) return msg(loc,
                "無法以查詢時間截止或精確回推小時。此規則從各用戶最近合格出金日往前按 UTC 劃日。未產稿，若接受此時間基準，請重新描述完整需求。",
                "无法以查询时间截止或精确回推小时。此规则从各用户最近合格出金日往前按 UTC 划日。未生成草稿，如接受此时间基准，请重新描述完整需求。",
                "照会時点や厳密な時間幅は指定できません。各ユーザーの最終対象出金日を基準に UTC 日単位で集計します。下書きはありません。この基準でよければ依頼全体を再入力してください。",
                "Query-time cutoffs and exact elapsed hours are unsupported. UTC days end on each user’s latest eligible withdrawal day. No draft. Restate the full request if this works for you.");
        if (!cutoff && !(rulesOnly && (incoming || originalCurrency || !subDay.isEmpty() || channel))) return null;
        String summary = incoming ? msg(loc,"入金","入金","入金","deposit") : "";
        if (!days.isEmpty()) summary += " " + days + msg(loc," 日"," 日"," 日間"," days");
        if (!subDay.isEmpty()) summary += " " + subDay;
        if (channel) summary += msg(loc," 渠道"," 渠道"," チャネル"," channel");
        if (originalCurrency) summary += msg(loc," 原幣不折算"," 原币不折算"," 原通貨・換算なし"," original currency without conversion");
        String reason = cutoff || !subDay.isEmpty() ? msg(loc,
                "此規則無法按查詢時間截止或精確回推小時、分鐘。未產稿，請核對事件分桶範圍後再設計。",
                "此规则无法按查询时间截止或精确回推小时、分钟。未生成草稿，请核对事件分桶范围后再设计。",
                "照会時刻を締めとする指定や厳密な時間・分単位の指定はできません。時間バケットを確認してください。下書きはありません。",
                "This rule cannot use query-time cutoffs or exact hours or minutes. Check event buckets before redesigning. No draft.")
                : msg(loc, "內建規則不支援此組合。未產稿，請至手動規則核對交易類型、分組與折算方式。",
                "内置规则不支持此组合。未生成草稿，请在手动规则核对交易类型、分组和折算方式。",
                "この組み合わせは未対応です。手動ルールで取引種別、グループ、換算方法を確認してください。下書きはありません。",
                "No built-in rule for this combination. Check transaction type, grouping and conversion in manual rules. No draft.");
        return summary.isBlank() ? reason : summary.strip() + " · " + reason;
    }
}
