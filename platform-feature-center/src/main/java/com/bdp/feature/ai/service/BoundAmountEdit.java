package com.bdp.feature.ai.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** A closed edit grammar. A dimension mentioned as context is an assertion about
 * the bound revision, never a request to drop unmentioned dimensions. */
record BoundAmountEdit(String metric, String previous, boolean nativeAmounts, Set<String> dimensions) {
    private static final String USER="(?:每[個个]人|每[個个]用[戶户]|用[戶户](?:id)?|使用者|user_id)";
    private static final String CHANNEL="(?:每[個个])?(?:渠道(?:代[碼码])?|channel)";
    private static final String KEY="(?:"+USER+"|"+CHANNEL+"|原?[幣币][種种別别]|原[幣币]|currency)";
    private static final String JOIN="[和與与及、+×]";
    private static final String KEYS="(?<keys>"+KEY+"(?:"+JOIN+KEY+"){0,2})";
    private static final String OP=WindowReview.AMOUNT_METRIC+"|加[總总]|[總总]和";
    private static final String UNIT="(?:折(?:算|合)?(?:美元|usd|u)?|[換换](?:算|[匯汇])(?:美元|usd|u)?)";
    private static final String CHANGE="(?:(?:把|[將将])?(?:指[標标]|口[徑径]))?(?:改算|改看|改用|改求|改[成為为]|[換换][成為为]|[調调]整[成為为]|改[為为]取)";
    private static final String VERB="(?:[統统][計计]|[計计]算|求|取|看|算|找)";
    private static final Pattern OLD=Pattern.compile("(?:不用|不要|不再|取消)"+VERB+"?(?<old>"+OP+")");
    private static final Pattern NEW=Pattern.compile("(?<change>"+CHANGE+")?"+VERB+"?(?:(?:按|依)?"+KEYS+"的?)?(?<op>"+OP+")");
    private static final Pattern GROUP=Pattern.compile("(?:"+CHANGE+"|改)?(?:按|依|以)"+KEYS+"(?:共同|一起|[聯联]合|分[別别])?(?:分[組组開开]|拆分)");
    private static final Pattern NO_FX=Pattern.compile("(?:取消|不再|不用|不要|不)(?:逐[筆笔])?"+UNIT);
    private static final Pattern ORIGINAL=Pattern.compile("(?:(?:保留|改用|用|按|[維维]持)原[幣币](?:金[額额]|原值)?(?:[計计]算)?)");
    private static final Pattern INTRO=Pattern.compile("(?:把|[將将])?(?:[計计]算)?(?:指[標标]|口[徑径]|聚合(?:方式)?)"
            +"(?:改|[換换]|修改|[調调]整)(?:一下|下)?");
    private static final Pattern KEEP=Pattern.compile("(?:(?:保留|[維维]持)(?:先前|原[來来])?(?:其他|其[餘余])(?:[設设]定|[條条]件|口[徑径])?"
            +"|(?:其他|其[餘余])(?:[條条]件|口[徑径]|[設设]定|[維维]度)?(?:都|全部)?(?:保留|(?:保持|[維维]持)?(?:不[變变]|原[樣样])))");
    private static final Pattern PREFIX=Pattern.compile("^(?:[請请]|麻[煩烦])?(?:[幫帮]我)?(?:[並并]且?|然[後后]|再|只要|只需)?");
    private static final Pattern SUFFIX=Pattern.compile("(?:就好|即可|就行|就可以了|[謝谢][謝谢])$");

    static BoundAmountEdit parse(String compact) {
        if (compact.isEmpty() || compact.length()>128) return null;
        boolean keep=false, intro=false, change=false, original=false, noFx=false;
        String old=null, next=null, keys=null;
        for (String raw:compact.split("[,;。]",-1)) {
            String part=SUFFIX.matcher(PREFIX.matcher(raw).replaceFirst("")).replaceFirst("");
            if (!keep && KEEP.matcher(part).matches()) { keep=true; continue; }
            if (!intro && INTRO.matcher(part).matches()) { intro=true; continue; }
            if (!original && ORIGINAL.matcher(part).matches()) { original=true; continue; }
            if (!noFx && NO_FX.matcher(part).matches()) { noFx=true; continue; }
            var group=GROUP.matcher(part);
            if (keys==null && group.matches()) { keys=group.group("keys"); continue; }
            var negated=OLD.matcher(part);
            if (old==null && negated.matches()) { old=WindowReview.aggregation(negated.group("old")); continue; }
            var positive=NEW.matcher(part);
            if (next!=null || !positive.matches()) return null;
            if (positive.group("keys")!=null) {
                if (keys!=null) return null;
                keys=positive.group("keys");
            }
            change=positive.group("change")!=null;
            next=WindowReview.aggregation(positive.group("op"));
        }
        var dims=new java.util.HashSet<String>();
        if (keys!=null) for (String key:keys.split(JOIN)) {
            if (!dims.add(key.matches(USER)?"user_id":key.matches(CHANNEL)?"channel":"currency")) return null;
        }
        if (noFx || original) {
            if (!noFx || next!=null || old!=null || intro || !dims.remove("currency")) return null;
            return new BoundAmountEdit(null,null,true,dims);
        }
        if (next==null || !(intro || change || old!=null) || next.equals(old)) return null;
        return new BoundAmountEdit(next,old,false,dims);
    }

    WindowReview.Terms apply(WindowReview.Terms base) {
        if (!base.window().days() || base.metric().equals("COUNT")) return null;
        if (!dimensions.isEmpty() && !dimensions.equals(Set.copyOf(base.dims()))) return null;
        if (nativeAmounts) {
            if (!base.fx() || base.dims().contains("currency")) return null;
            var dims=new ArrayList<>(base.dims());
            dims.add("currency");
            return new WindowReview.Terms(base.direction(),base.metric(),List.copyOf(dims),false,base.window());
        }
        if (previous!=null && !previous.equals(base.metric()) || metric.equals(base.metric())) return null;
        return new WindowReview.Terms(base.direction(),metric,base.dims(),base.fx(),base.window());
    }
}
