package com.bdp.feature.ai.service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** A closed edit grammar. A dimension mentioned as context is an assertion about
 * the bound revision, never a request to drop unmentioned dimensions. */
record BoundAmountEdit(String metric, String previous, boolean nativeAmounts, Set<String> dimensions, boolean exploratory) {
    private static final String USER="(?:每[個个]?人|每[個个]?用[戶户]|用[戶户](?:[維维]度|id)?|使用者|user_id)";
    private static final String CHANNEL="(?:每[個个]?)?(?:渠道(?:代[碼码]|[維维]度)?|channel)";
    private static final String CURRENCY="(?:原(?:本|始)?[幣币][種种別别]|原[幣币]|[幣币][種种別别]|currency)";
    private static final String KEY="(?:"+USER+"|"+CHANNEL+"|"+CURRENCY+")";
    private static final String NON_CCY_KEY="(?:"+USER+"|"+CHANNEL+")";
    private static final String JOIN="(?:[和與与及、+×]|加上)";
    private static final String KEYS="(?<keys>"+KEY+"(?:"+JOIN+KEY+"){0,2})";
    private static final String NON_CCY_KEYS="(?<baseKeys>"+NON_CCY_KEY+"(?:"+JOIN+NON_CCY_KEY+")?)";
    private static final String OP=WindowReview.AMOUNT_METRIC
            +"|(?:加[總总]|合[計计]|[匯汇][總总]|累[計计][總总]?)金[額额]|[總总][額额]|[總总]和|[總总][計计]|加[總总]|合[計计]|[匯汇][總总]|求和";
    private static final String FX_OBJ="(?:[匯汇]率)?(?:折(?:算|合)?|[換换](?:算|[匯汇]))(?:[匯汇]率|美元|usd|u)?";
    private static final String CHANGE_VERB="(?:改算|改看|改用|改求|改取|改[統统][計计]|(?:改|[換换]|替[換换]|[調调]整?|修改|[變变])(?:[成為为])|改[為为]取)";
    private static final String VERB="(?:[統统][計计]|[計计]算|求|取|看|算|找)";
    private static final String TAIL_VERB="(?:[來来](?:算|[計计]算|[統统][計计]|看))?";
    private static final String METRIC_SLOT="(?:原[來来]|原先|之前|[剛刚]才|[當当]前)?的?(?:[計计]算|[統统][計计])?(?:指[標标]|口[徑径]|聚合(?:方式)?)?";
    private static final String OLD_PREFIX="(?:原[來来]|原先|之前|[剛刚]才|上一[輪轮]|上[輪轮])?的?(?:那[個个筆笔]|[這这][個个筆笔])?";
    private static final Pattern OLD=Pattern.compile(
            "(?:(?:不用|不要|不再|[別别]再?|取消|去掉|[刪删]掉|移除|放[棄弃]|[無无]需|不需要)"+VERB+"?|不"+VERB+")"
            +OLD_PREFIX+"(?<old>"+OP+")了?"
            +"|"+OLD_PREFIX+"(?<oldSuffix>"+OP+")(?:不要|[別别]要|不用|不需要|去掉|[刪删]掉|移除|取消|不算|不看|不取)了?");
    private static final Pattern NEW=Pattern.compile(
            "(?<cond>如果|要是|假如|若是)?"
            +"(?:(?:把|[將将])?"+METRIC_SLOT+"(?:[從从]?(?<from>"+OP+")(?:指[標标]|口[徑径])?)?(?<change>"+CHANGE_VERB+")"
            +"|(?<changeSimple>"+CHANGE_VERB+")?)"
            +VERB+"?(?:(?:按|依)?"+KEYS+"的?)?(?<op>"+OP+")"+TAIL_VERB
            +"(?:(?:而?不是|而非)"+VERB+"?(?<instead>"+OP+"))?");
    private static final Pattern RESULT_QUERY=Pattern.compile(
            "(?:[結结]果)(?:是多少|怎[麼么][樣样]|如何|[會会]怎[麼么][樣样]|[會会]怎[樣样])");
    private static final Pattern GROUP=Pattern.compile(
            "(?:同[時时])?(?:(?:改[成為为]|[換换][成為为]|改)?(?:按|依|以))"+KEYS+"(?:共同|一起|[聯联]合|分[別别])?(?:分[組组開开]|拆分)");
    private static final Pattern ADD_CURRENCY=Pattern.compile(
            "(?:分[組组][時时]?[請请]?)?(?:在"+NON_CCY_KEYS+"旁[邊边]?)(?:加上|加入|增加|新增)"+CURRENCY+"(?:分[組组])?"
            +"|(?:分[組组][時时]?)(?:增加|新增|加上|加入)"+CURRENCY+"(?:分[組组])?");
    private static final Pattern NO_FX=Pattern.compile(
            "(?:取消|去掉|移除|不再|不用|不要|[別别]|不)(?:做|[進进]行|逐[筆笔])?"+FX_OBJ+"了?");
    private static final String ORIG_NOUN="(?:原(?:本|始)?[幣币](?:[別别種种])?(?:金[額额]|原值)?)";
    private static final Pattern ORIGINAL=Pattern.compile(
            "(?:直接)?(?:(?:保留|改用|改[以按用]|用|按|以|[維维]持)"+ORIG_NOUN+"(?:[計计]算|[統统][計计]|算)?"
            +"|(?:[計计]算|[統统][計计]|算)"+ORIG_NOUN+")");
    private static final Pattern INTRO=Pattern.compile(
            "(?:把|[將将])?(?:[計计]算)?(?:指[標标]|口[徑径]|聚合(?:方式)?)(?:改|[換换]|修改|[調调]整)(?:一下|下)?");
    private static final Pattern KEEP=Pattern.compile(
            "(?:(?:保留|[維维]持)(?:先前|原[來来])?(?:其他|其[餘余]|[別别]的)(?:[設设]定|[條条]件|口[徑径])?"
            +"|(?:其他|其[餘余]|[別别]的)(?:[條条]件|口[徑径]|[設设]定|[維维]度|指[標标])?(?:都|全部|一律)?(?:保留|照[舊旧]|不改|不[動动]|不用[動动]|[別别][動动]|不要[動动]|[別别][變变]|不用[變变]|不要[變变]|(?:保持|[維维]持)?(?:不[變变]|原[樣样]))"
            +"|(?:同[樣样]|相同)(?:的)?(?:[條条]件|口[徑径]|[設设]定)下)");
    private static final Pattern PREFIX=Pattern.compile(
            "^(?:[請请]|麻[煩烦])?(?:[幫帮]我|替我)?(?:[並并]且?|然[後后]|再|只要|只需|只)?");
    private static final Pattern SUFFIX=Pattern.compile("(?:就好|即可|就行|就可以了|[謝谢][謝谢])$");
    private static final Pattern POLITE_CAN=Pattern.compile("^(?:能(?:否)?|可以)(.+)[嗎吗]$");
    private static final Pattern SPLIT_CONJ=Pattern.compile("^(?<left>.+?)(?:[、]|[並并]且?|且)(?<right>.+)$");
    private static final Pattern GROUP_THEN_ORIG=Pattern.compile("^(?<left>"+GROUP.pattern()+")(?<right>"+ORIGINAL.pattern()+")$");

    private static final class NativeState {
        boolean original, noFx, addedCurrency;
        String keys;
        String baseKeys;

        boolean hasGroup() {
            return keys != null || addedCurrency;
        }

        boolean consumeSingle(String part) {
            if (!original && ORIGINAL.matcher(part).matches()) { original=true; return true; }
            if (!noFx && NO_FX.matcher(part).matches()) { noFx=true; return true; }
            var group=GROUP.matcher(part);
            if (!hasGroup() && group.matches()) { keys=group.group("keys"); return true; }
            var add=ADD_CURRENCY.matcher(part);
            if (!hasGroup() && add.matches()) { addedCurrency=true; baseKeys=add.group("baseKeys"); return true; }
            return false;
        }

        boolean consumeCompound(String raw) {
            String inner = raw;
            var polite = POLITE_CAN.matcher(raw);
            if (polite.matches()) {
                inner = polite.group(1);
                if (consumeSingle(inner)) return true;
            }
            var gto = GROUP_THEN_ORIG.matcher(inner);
            if (gto.matches()) {
                return consumePair(gto.group("left"), gto.group("right"));
            }
            var conj = SPLIT_CONJ.matcher(inner);
            if (conj.matches()) {
                return consumePair(conj.group("left"), conj.group("right"));
            }
            return false;
        }

        private boolean consumePair(String left, String right) {
            boolean snapOrig=original, snapNoFx=noFx, snapAdd=addedCurrency;
            String snapKeys=keys, snapBase=baseKeys;
            if (consumeSingle(left) && consumeSingle(right)) return true;
            original=snapOrig; noFx=snapNoFx; addedCurrency=snapAdd;
            keys=snapKeys; baseKeys=snapBase;
            return false;
        }
    }

    static BoundAmountEdit parse(String compact) {
        if (compact.isEmpty() || compact.length()>128) return null;
        boolean keep=false, intro=false, change=false, cond=false, resultQuery=false;
        String old=null, next=null, metricKeys=null;
        var nativeState = new NativeState();
        for (String raw:compact.split("[,;。]",-1)) {
            String part=SUFFIX.matcher(PREFIX.matcher(raw).replaceFirst("")).replaceFirst("");
            if (part.isEmpty()) return null;
            if (!keep && KEEP.matcher(part).matches()) { keep=true; continue; }
            if (!intro && INTRO.matcher(part).matches()) { intro=true; continue; }
            if (!resultQuery && RESULT_QUERY.matcher(part).matches()) { resultQuery=true; continue; }
            if (nativeState.consumeSingle(part)) continue;
            var negated=OLD.matcher(part);
            if (old==null && negated.matches()) {
                String matchedOld = negated.group("old")!=null ? negated.group("old") : negated.group("oldSuffix");
                old=WindowReview.aggregation(matchedOld);
                continue;
            }
            var positive=NEW.matcher(part);
            if (next==null && positive.matches()) {
                boolean hasChange = positive.group("change")!=null || positive.group("changeSimple")!=null;
                boolean hasCond = positive.group("cond")!=null;
                if (hasCond && !hasChange) return null;
                if (positive.group("from")!=null && positive.group("instead")!=null) return null;
                String inlineOld = positive.group("from")!=null ? positive.group("from") : positive.group("instead");
                if (inlineOld!=null) {
                    if (old!=null) return null;
                    old = WindowReview.aggregation(inlineOld);
                }
                if (positive.group("keys")!=null) {
                    if (metricKeys!=null || nativeState.hasGroup()) return null;
                    metricKeys=positive.group("keys");
                }
                change = hasChange;
                cond = hasCond;
                next = WindowReview.aggregation(positive.group("op"));
                continue;
            }
            if (nativeState.consumeCompound(part)) continue;
            return null;
        }
        if (cond != resultQuery) return null;
        var dims=new HashSet<String>();
        String rawKeys = nativeState.keys!=null ? nativeState.keys : nativeState.baseKeys!=null ? nativeState.baseKeys : metricKeys;
        if (rawKeys!=null) for (String key:rawKeys.split(JOIN)) {
            String resolved = key.matches(USER)?"user_id":key.matches(CHANNEL)?"channel":key.matches(CURRENCY)?"currency":null;
            if (resolved==null || !dims.add(resolved)) return null;
        }
        if (nativeState.noFx || nativeState.original || nativeState.addedCurrency) {
            if (!nativeState.noFx || next!=null || old!=null || intro || cond) return null;
            boolean hasCurrency = nativeState.addedCurrency ? !dims.contains("currency") : dims.remove("currency");
            if (!hasCurrency) return null;
            return new BoundAmountEdit(null,null,true,Set.copyOf(dims),false);
        }
        if (next==null || !(intro || change || old!=null) || next.equals(old) || dims.contains("currency")) return null;
        return new BoundAmountEdit(next,old,false,Set.copyOf(dims),cond);
    }

    WindowReview.Terms apply(WindowReview.Terms base, boolean verifiedDraft) {
        if (exploratory && !verifiedDraft) return null;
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
