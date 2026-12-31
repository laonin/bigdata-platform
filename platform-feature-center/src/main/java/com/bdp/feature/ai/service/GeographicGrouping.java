package com.bdp.feature.ai.service;

import java.text.Normalizer;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import static com.bdp.feature.ai.service.AiLocalizedTextBuilder.msg;

/** Read only explicitly requested operations. Never supply a dimension to the compiler. */
enum GeographicGrouping {
    CITY, NATIONALITY;
    enum Action { ADD, REMOVE, FILTER }

    private static final String KEY = "城市|都市|[國国]籍|(?<![a-z0-9_])(?:city|nationality)(?![a-z0-9_])";
    private static final Pattern TARGET = Pattern.compile("("+KEY+")(?:\\s*(?:和|及|與|与|、|and|と)\\s*("+KEY+"))?");
    private static final Pattern GROUP = Pattern.compile(
            "(?:按照?|依據?|依据|以|新增|另加|加上|增加|拆分|細分|细分|[需要再另]分|每[個个]?|groupby|splitby|by|per)$");
    private static final Pattern REMOVE = Pattern.compile(
            "(?:取消|移除|去掉|不要|不再|不用|不需|不|[別别]|忽略|remove|without|donot|don't|not)(?:再|需要)?$");
    private static final Pattern FILTER = Pattern.compile("(?:[篩筛][選选]|[過过][濾滤]|限定|filter(?:ed)?|where|only)$");

    static Map<GeographicGrouping,Action> read(String raw) {
        var result = new EnumMap<GeographicGrouping,Action>(GeographicGrouping.class);
        if (raw == null) return result;
        String text = Normalizer.normalize(raw, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        var target = TARGET.matcher(text);
        while (target.find()) {
            String before = text.substring(Math.max(0,target.start()-40),target.start()).replaceAll("\\s+", "");
            String after = text.substring(target.end(),Math.min(text.length(),target.end()+16)).replaceAll("\\s+", "");
            var prefix = GROUP.matcher(before);
            boolean grouped = prefix.find();
            String verb = grouped ? before.substring(0,prefix.start()) : before;
            // A city code, a sort order and an equality filter are not a city grouping.
            if (after.matches("(?:id|code|代[碼码]|[編编][號号]|排序|升序|降序|說明|说明).*")
                    || verb.endsWith("sort") || verb.endsWith("order")) continue;
            boolean remove = REMOVE.matcher(verb).find() || after.matches("(?:不再|不要|不)(?:分[組组]|拆分).*");
            boolean filter = FILTER.matcher(verb).find()
                    || after.matches("(?:[篩筛][選选]|[過过][濾滤]|等[於于]|[=:]|filter).*");
            if (remove && filter) continue;
            Action action;
            if (filter) action = Action.FILTER;
            else if (remove) action = Action.REMOVE;
            else if (grouped || after.matches("[為为的]?(?:分[組组]|拆分|[維维]度|粒度|別|ごと|dimension|grouping).*")) action = Action.ADD;
            else continue;
            // Repeating a grouping cannot make an unsupported filter disappear.
            for (int i=1; i<=target.groupCount(); i++) {
                if (target.group(i)!=null) result.merge(key(target.group(i)), action,
                        (old, current) -> old == Action.FILTER ? old : current);
            }
        }
        return result;
    }

    private static GeographicGrouping key(String word) {
        return word.matches("城市|都市|city") ? CITY : NATIONALITY;
    }

    boolean matchesField(String field) {
        String name = field.toLowerCase(Locale.ROOT);
        return name.matches(KEY) && key(name) == this;
    }

    String label(String loc) {
        return this==CITY ? msg(loc,"城市","城市","都市","city") : msg(loc,"國籍","国籍","国籍","nationality");
    }
}
