package com.bdp.feature.service;

import com.bdp.feature.dto.AggregationReview;
import com.bdp.feature.dto.CoreLogicSummary;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Recognise the compiler's postCompute and base_val shapes, without executing edited code.
 * This is a contradiction check, not a proof of equivalence of arbitrary programs. */
final class DraftAggregation {
    private static final Set<String> AMOUNTS = Set.of("MAX", "MIN", "SUM");
    private static final Pattern POST = Pattern.compile("\\bpostCompute\\s*\\(\\s*WindowView\\s+window\\s*\\)\\s*\\{");
    private static final Pattern VALUE = Pattern.compile("\\bwindow\\s*\\.\\s*get(CurrentMax|CurrentMin|CurrentSum|StitchedSum|CurrentCount|StdDev|Variance)\\s*\\(");
    private static final Pattern NULL_BRANCH = Pattern.compile(
            "window\\s*\\.\\s*getCurrent(?:Max|Min)\\s*\\(\\s*\\)\\s*==\\s*null\\s*\\?\\s*BigDecimal\\.ZERO\\s*:\\s*");
    private static final Pattern QUERY = Pattern.compile("(?m)^\\h*sql\\h*=\\h*[fF]?(\"{3}|'{3})");
    private static final Pattern BASE = Pattern.compile("(?i)\\bAS\\s+[\u0060]?base_val\\b");
    // The MAX over the conflict flag is not the amount aggregate.
    private static final Pattern METRIC = Pattern.compile("(?i)\\s*(?:CAST\\s*\\(\\s*)?"
            + "(?:CASE\\s+WHEN\\s+MAX\\s*\\(\\s*fx\\s*\\.\\s*rate_conflict\\s*\\)\\s*=\\s*1\\s+THEN\\s+NULL\\s+ELSE\\s+)?"
            + "(MAX|MIN|COUNT|SUM|STDDEV_POP|VAR_POP)\\s*\\(");
    private DraftAggregation() {}

    static AggregationReview inspect(CoreLogicSummary summary, String groovy, String python) {
        if (summary == null || summary.getMetricType() == null) return null;
        String declared = summary.getMetricType();
        // Period comparisons deliberately use a different baseline operator.
        if (!AMOUNTS.contains(declared) && !Set.of("COUNT","STDDEV","VARIANCE").contains(declared)) return null;
        String realtime = realtime(groovy);
        String offline = offline(python);
        boolean conflict = realtime != null && !declared.equals(realtime)
                || offline != null && !declared.equals(offline);
        boolean align = conflict && realtime != null && realtime.equals(offline) && AMOUNTS.contains(realtime)
                && AMOUNTS.contains(declared) && "ROLLING".equals(summary.getWindowType())
                && !summary.isRequiresOfflineBackfill() && summary.getFormulaDescription()!=null
                && summary.getFormulaDescription().startsWith(declared+"(");
        return new AggregationReview(declared, realtime, offline, conflict, align,
                align ? FeatureScriptGeneratorService.alignedName(summary, realtime) : null,
                align ? FeatureScriptGeneratorService.alignedCode(summary, realtime) : null);
    }

    private static String realtime(String script) {
        if (script == null) return null;
        String code = mask(script,false);
        var method = POST.matcher(code);
        if (!method.find()) return null;
        int start=method.end(), end=start, depth=1;
        while (end<code.length() && depth>0) {
            char c=code.charAt(end++);
            if (c=='{') depth++;
            if (c=='}') depth--;
        }
        // In the generated null check only the value after the colon is returned.
        var calls=VALUE.matcher(NULL_BRANCH.matcher(code.substring(start,end)).replaceAll(""));
        String found=null;
        while (calls.find()) {
            String op=switch(calls.group(1)) {
                case "CurrentMax" -> "MAX";
                case "CurrentMin" -> "MIN";
                case "CurrentCount" -> "COUNT";
                case "StdDev" -> "STDDEV";
                case "Variance" -> "VARIANCE";
                default -> "SUM";
            };
            if (found!=null && !found.equals(op)) return null;
            found=op;
        }
        return found;
    }

    private static String offline(String script) {
        if (script==null) return null;
        var query=QUERY.matcher(script);
        if (!query.find()) return null;
        int end=script.indexOf(query.group(1),query.end());
        if (end<0) return null;
        String sql=mask(script.substring(query.end(),end),true);
        var alias=BASE.matcher(sql);
        if (!alias.find()) return null;
        // Walk back past nested decimal casts and commas to the start of this projection.
        int pos=alias.start(), depth=0;
        while(pos>0) {
            char c=sql.charAt(pos-1);
            if (c==')') depth++;
            if (c=='(') depth--;
            if (c==',' && depth==0) break;
            pos--;
        }
        var op=METRIC.matcher(sql).region(pos,alias.start());
        if (!op.lookingAt()) return null;
        return switch(op.group(1).toUpperCase(Locale.ROOT)) {
            case "VAR_POP" -> "VARIANCE";
            case "STDDEV_POP" -> "STDDEV";
            default -> op.group(1).toUpperCase(Locale.ROOT);
        };
    }

    // The script headers and comments are never evidence of an executable operation.
    private static String mask(String code, boolean sql) {
        var out=new StringBuilder(code.length());
        for (int i=0; i<code.length();) {
            char c=code.charAt(i);
            if (code.startsWith("/*",i)) {
                int close=code.indexOf("*/",i+2);
                i=close<0 ? code.length() : close+2;
            } else if (code.startsWith(sql?"--":"//",i) || sql && c=='#') {
                int next=code.indexOf('\n',i);
                i=next<0 ? code.length() : next+1;
            } else if (c=='\'' || c=='"') {
                i++;
                while(i<code.length()) {
                    char next=code.charAt(i++);
                    if (next==c) break;
                    if (next=='\\') i++;
                }
            } else {
                out.append(c);
                i++;
                continue;
            }
            out.append(' ');
        }
        return out.toString();
    }
}
