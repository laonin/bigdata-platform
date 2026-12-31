package com.bdp.feature.ai.service;

import com.bdp.feature.ai.dto.UnsupportedConstraint;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static com.bdp.feature.ai.service.AiLocalizedTextBuilder.msg;

/**
 * Unsupported row operations in Chinese trade requests. These are diagnostic only:
 * never remove a predicate to obtain a compilable request or use a label as a field.
 */
record TradeFilterReview(String message, List<UnsupportedConstraint> constraints) {
    private static final String SETTLEMENT = "[結结]算";
    private static final String CURRENCY = "(?:[a-z]{3,6}|[歐欧美日加澳韓韩]元|美金|日[圓圆]|人民[幣币]|港[幣币元]|新?[台臺][幣币]|英[鎊镑])";
    private static final String INPUT = "(?:原(?:始)?(?:" + SETTLEMENT + "|交易)?|" + SETTLEMENT
            + "原?|[來来]源|交易|支付|入[賬账])(?:[貨货]?[幣币])(?:[別别種种])?";
    private static final String RESTRICT = "(?:只|[僅仅])(?:算|看|要|限|[計计]入?|保留|包含|[納纳]入|[篩筛][選选]|[統统][計计])";
    private static final String COMPARISON = "(?:[大小高低多少等][於于]|超[過过]|至少|最多|不[足滿满]|"
            + "介[於于]|[達达滿满]|[門门][檻槛]|[=<>≤≥]|[0-9一二三四五六七八九十百千萬万兩两]+(?:元)?以[上下])";
    // 轉帳 and 轉入 alone are not a conversion. Require a direction and a currency.
    private static final String TO = "[為为成至到]";
    private static final String USD = "(?:美[金元]|usd(?![a-z])|u(?![a-z]))";
    private static final String CHANGE_TO = "[轉转](?:[換换])?" + TO;
    private static final Pattern CHANGE_TO_USD = Pattern.compile(CHANGE_TO + USD);
    private static final String CONVERSION = "(?:(?:折(?:合|算)?|[換换](?:算|[匯汇]))(?:" + TO + "?" + USD
            + ")?|" + CHANGE_TO + USD + ")[之以]?";
    private static final String RAW_AMOUNT = "(?:[換换]算|折算)(?:的|[單单][筆笔])?金[額额]";
    private static final String BEFORE = "(?:" + INPUT + "(?:[單单][筆笔])?金[額额]|原[額额]|未" + RAW_AMOUNT + "|原始(?:交易|[單单][筆笔])?金[額额]|" + CONVERSION + "前)";
    private static final String AFTER = CONVERSION + "[後后]";
    // A comparison belongs to a specific amount. Do not cross another conversion,
    // currency predicate or conjunct just because the two expressions are close.
    private static final String THRESHOLD = "(?:的|[單单每一][筆笔]|每一[筆笔]|交易|原始|原[幣币]|美元|usd|金[額额]|面[額额]|"
            + "[數数]值|,|[須须需必得要不未在]|才|只能|[應应]|[嚴严]格){0,10}" + COMPARISON;
    private static final String HOUR = "(?:[0-9]{1,2}:[0-9]{2}|[0-9一二三四五六七八九十兩两]{1,3}(?:[點点]|[時时](?![間间])))";
    private static final String REGION = "(?:地[區区]|[區区]域|地域|所在地|[國国]家|[境海][內内外]|[臺台][灣湾]|香港|澳[門门]|"
            + "[歐欧]洲|[亞亚]洲|美[國国]|[東东]南[亞亚]|大[陸陆]|[註注][冊册]地|[華华][東东南北西中]|[國国][內内外])";
    private static final String NEAR = "[^,;。!?]{0,10}";

    // Keep a conservative acknowledgement separate from parsing the executable proposal.
    // A cancelled conversion and ticker prefixes like USDT do not establish a USD target.
    // 未換算金額 + comparison qualifies the input amount, not the conversion verb.
    // Only scope the exception to that one occurrence, never to the whole request.
    private static final Pattern UNCERTAIN_USD = Pattern.compile(
            "(?:取消|別|别|勿|未(?!" + RAW_AMOUNT + THRESHOLD + ")|[無无]需|不(?:要|需要?|再|得|用|做)?)(?:折|[換换](?:算|[匯汇])|" + CHANGE_TO + ")"
            + "|(?:(?:折(?:合|算)?|[換换]算)" + TO + "?|" + CHANGE_TO + ")(?!" + USD + ")(?:u[a-z]|" + CURRENCY + ")");

    private enum Condition {
        INPUT_CURRENCY(INPUT + "(?:必[須须]|[須须需應应]|限定|只允[許许]|只能|只可|[僅仅]限)?"
                + "(?:[為为是]|等[於于]|[=限]|不[為为是]|不等[於于]|屬於|属于|在|[篩筛][選选])"
                + "|" + INPUT + "[並并]?非" + CURRENCY
                + "|原(?:始|本|先|[來来])?是?(?:以|(?:使|[採采])?用)" + CURRENCY + "(?:[進进]行)?" + SETTLEMENT
                + "|" + RESTRICT + "(?:交易)?(?:以|[將将])" + CURRENCY + "(?:作[為为]|[為为])" + INPUT
                + "|" + RESTRICT + "(?:交易)?(?:以)?" + INPUT + "(?:[a-z]{3,6}|[歐欧美日]元)",
                "來源幣別篩選", "来源币种筛选", "元通貨の絞り込み", "source currency filtering"),
        BEFORE_FX(BEFORE + THRESHOLD,
                "折算前的原幣金額門檻", "折算前的原币金额门槛", "換算前の原通貨金額のしきい値", "pre-conversion amount threshold"),
        AFTER_FX(AFTER + THRESHOLD,
                "折算後的金額門檻", "折算后的金额门槛", "換算後の金額のしきい値", "post-conversion amount threshold"),
        DEDUP("去重|(?:[刪删]除|[過过][濾滤]|[排剔]除|去掉|去除|移除)重[複复]|(?:不(?:要|得|再)?|避免|勿)重[複复]|"
                + "(?:同一|相同|重[複复]|[訂订][單单]|流水)" + NEAR + "(?:只|[僅仅])(?:算|[計计](?:入|算)?|留|保留)(?:[一1]次|[一1][筆笔]|首|最新|最早|第一)",
                "交易去重", "交易去重", "取引の重複排除", "transaction deduplication"),
        EXCLUDE("(?:排除|剔除|去掉|去除|不含|不包含|不[計计]入?|不要算|不算|忽略|[過过][濾滤]掉)"
                + "(?!入金|出金|提款|提[現现]|存款|充值|重[複复]|失[敗败]|成功)"
                + NEAR + "(?:退款|退回|退[單单]|[沖冲]正|手[續续][費费]|[內内]部|[測测][試试]|[異异]常|"
                + "取消|[機机]器人|名[單单]|[賬账帳][戶户]|[關关][聯联]|[轉转][帳賬账]|[贈赠]金|[紅红]包|交易|[訂订][單单]|渠道(?![維维]度|分[組组]))"
                + "|(?:退款|[沖冲]正|[內内]部|[測测][試试])" + NEAR + "(?:不要算|不算|排除(?:在外)?|剔除(?:在外)?)"
                + "|(?:把|[將将])?[^,;。!?按依以]{1,12}(?:渠道|通道)(?![維维]度|分[組组])(?:的(?:交易|[訂订][單单]|[紀纪記][錄录])?|(?:交易|[訂订][單单]|[紀纪記][錄录]))"
                + "(?:都|全)?(?:要|[須须需])?(?:不要算|不算|不[計计]入?|排除(?:在外)?|剔除(?:在外)?|去掉|去除|[過过][濾滤]掉)"
                + "(?!入金|出金|提款|提[現现]|存款|充值|重[複复]|失[敗败]|成功)",
                "按條件排除交易", "按条件排除交易", "条件による取引除外", "conditional transaction exclusions"),
        INTRADAY(HOUR + "(?:至|到|[-~–—])|(?:每天|每日|[僅仅]限|只看|只算|[時时]段)" + NEAR + HOUR
                + "|(?:早上|凌晨|上午|中午|下午|晚上|夜[間间]|白天|[營营][業业][時时][間间])",
                "日內時段篩選", "日内时段筛选", "日中の時間帯の絞り込み", "time-of-day filtering"),
        GEOGRAPHY("(?:" + RESTRICT + "|限於|限于|限定|來自|来自|排除)" + NEAR + REGION
                + "|" + REGION + "(?:[為为是]|[=限]|[篩筛][選选]|[過过][濾滤]|[碼码][為为])",
                "地域篩選", "地域筛选", "地域の絞り込み", "geographic filtering");

        private final Pattern pattern;
        private final String tw, cn, ja, en;

        Condition(String expression, String tw, String cn, String ja, String en) {
            this.pattern = Pattern.compile(expression);
            this.tw = tw;
            this.cn = cn;
            this.ja = ja;
            this.en = en;
        }
    }

    static TradeFilterReview read(String text, String locale) {
        var unsupported = new ArrayList<UnsupportedConstraint>();
        var labels = new ArrayList<String>();
        for (var condition : Condition.values()) {
            if (!condition.pattern.matcher(text).find()) continue;
            String label = msg(locale, condition.tw, condition.cn, condition.ja, condition.en);
            labels.add(label);
            unsupported.add(new UnsupportedConstraint(label, condition.name(), msg(locale,
                    "目前無法套用此條件。", "当前无法应用此条件。", "この条件には未対応です。", "This condition is not supported.")));
        }
        if (labels.isEmpty()) return null;
        boolean usd = (TradeIntentCheck.conversionRequested(text) || CHANGE_TO_USD.matcher(text).find())
                && !UNCERTAIN_USD.matcher(text).find();
        String fx = usd ? msg(locale,
                "已識別折算為 USD。", "已识别折算为 USD。", "USD 換算の指定を認識しました。", "USD conversion was requested. ") : "";
        String reason = msg(locale, "目前無法套用", "当前无法应用", "未対応の条件は ", "Unsupported conditions include ")
                + String.join("en".equals(locale) ? ", " : "、", labels) + msg(locale,
                "。未省略條件，未產稿。", "。未省略条件，未生成草稿。",
                " です。条件は省略せず、下書きは作成していません。", ". No conditions were dropped. No draft was created.");
        return new TradeFilterReview(fx + reason, List.copyOf(unsupported));
    }
}
