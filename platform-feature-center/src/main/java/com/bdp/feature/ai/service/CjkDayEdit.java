package com.bdp.feature.ai.service;

import java.util.regex.Pattern;

/** A single bounded duration correction on an existing day draft.
 * Input is normalized by UsdWithdrawalRule.compact, including split-digit rejection. */
final class CjkDayEdit {
    private CjkDayEdit() {}

    private static final String PRE = "(?:[請请]|麻[煩烦]|能否|可以)?(?:[幫帮]我|替我)?(?:只要|只|就|直接|再)?";
    private static final String FIELD = "(?:[統统][計计]|查[詢询])?(?:[時时][間间](?:[範范][圍围]|窗口|[區区][間间]|段)?"
            + "|窗口|[週周]期|期[間间]|天[數数]|[範范][圍围]|[區区][間间])";
    private static final String CHANGE = "(?:改(?:用|看|查)|(?:修改|更改|[變变]更|改|[調调]整?|切[換换]?|[換换]"
            + "|更新|[設设]定?)(?:一下)?(?:成|[為为]|到|至))";
    private static final String PERIOD = "(?:最近|[過过]去|近)([1-9][0-9]{0,2})[天日](?:[內内])?"
            + "(?:的?(?:[資资]料|[數数][據据]|[結结]果|[範范][圍围]))?(?:看看|一下)?(?:就好|即可|就行|吧|[嗎吗])?";
    // “拉” requires a named time field and an explicit endpoint.
    private static final Pattern EDIT = Pattern.compile(PRE + "(?:(?:把|[將将])?" + FIELD + ",?" + PRE
            + "(?:" + CHANGE + "|拉(?:到|至|成))|" + CHANGE + "|(?:修改|更改|改|更新|[調调]整?)" + FIELD + "(?:成|[為为]|到|至))" + PERIOD);
    private static final Pattern VIEW = Pattern.compile(PRE + "(?:[單单]看|看|查|要)?" + PERIOD);
    private static final String REST = "(?:其他|其[餘余]|[別别]的)(?:[條条]件|口[徑径]|[設设]定|[維维]度|指[標标]|[設设]置|部分)?";
    private static final String KEEP = "(?:" + REST + "(?:都|全部|一律)?(?:保留|照[舊旧]|不改|不[動动]|不用[動动]|[別别][動动]|不要[動动]"
            + "|[別别][變变]|不用[變变]|不要[變变]|(?:保持|[維维]持)?(?:不[變变]|原[樣样]))"
            + "|(?:保留|[維维]持)(?:先前|原[來来])?" + REST
            + "|(?:同[樣样]|相同)(?:的)?(?:[條条]件|口[徑径]|[設设]定)下)";
    private static final Pattern HEAD = Pattern.compile("^" + KEEP + "[,;。]?");
    private static final Pattern TAIL = Pattern.compile("[,;。]?" + KEEP + "$");
    private static final Pattern RECALC_TAIL = Pattern.compile(
            "[,;。](?:[請请]|麻[煩烦]|可以|能否|能|可否|可不可以)?(?:[幫帮]我|替我)?(?:重(?:新)?(?:[計计]算|算|[統统][計计]))(?:一下|下)?(?:吧|[嗎吗])?$");

    static int days(String compact) {
        if (compact.isEmpty() || compact.length()>96) return 0;
        String base = RECALC_TAIL.matcher(compact).replaceFirst("");
        String clause = HEAD.matcher(base).replaceFirst("");
        boolean hasKeep = !clause.equals(base);
        if (!hasKeep) {
            clause = TAIL.matcher(base).replaceFirst("");
            hasKeep = !clause.equals(base);
        }
        var match = EDIT.matcher(clause);
        if (!match.matches()) {
            if (!hasKeep) return 0;
            match = VIEW.matcher(clause);
            if (!match.matches()) return 0;
        }
        int days = Integer.parseInt(match.group(1));
        return days >= 2 && days <= 365 ? days : 0;
    }
}
