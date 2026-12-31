package com.bdp.offline;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.regex.Pattern;

/** Counts are decimal strings on the UI wire, including longs above Number.MAX_SAFE_INTEGER.
 * Persist only this bounded grammar in the existing terminal receipt. No rows or SQL. */
record OutputStats(String resultSet, String returnedRows, String affectedRows, Tasks.QualityRule rule, String outcome) {
    private static final Pattern RECEIPT = Pattern.compile(
            "ROWS1:(PRESENT|NONE|UNKNOWN):(-|0|[1-9][0-9]{0,18}):(-|(?:RETURNED|AFFECTED)_(?:WARN|BLOCK))");

    static String receipt(JsonNode response, Tasks.QualityRule rule) {
        var stats=response.path("stats");
        if (stats.isMissingNode() && rule==null) {
            // An old worker's zero might be its default. Never promote it to a measured zero.
            String legacy=count(response.path("affectedRows"));
            return legacy==null ? null : "affectedRows="+legacy;
        }
        var version=stats.path("version");
        String kind="UNKNOWN", value="-";
        if (version.isIntegralNumber() && version.canConvertToInt() && version.intValue()==1) {
            var field=stats.path("resultSet").asText();
            if ("PRESENT".equals(field) && !stats.hasNonNull("affectedRows")) {
                kind=field;
                value=count(stats.path("returnedRows"));
            } else if ("NONE".equals(field) && !stats.hasNonNull("returnedRows")) {
                kind=field;
                value=count(stats.path("affectedRows"));
            }
        }
        return "ROWS1:"+kind+":"+(value==null?"-":value)+":"+(rule==null?"-":rule.name());
    }

    private static String count(JsonNode number) {
        return number.isIntegralNumber() && number.canConvertToLong() && number.longValue()>=0
                ? Long.toString(number.longValue()) : null;
    }

    static OutputStats read(String reason) {
        if (reason==null || !reason.startsWith("ROWS1:")) return null;
        var match=RECEIPT.matcher(reason);
        if (!match.matches()) return null;
        String kind=match.group(1);
        String n=match.group(2);
        if ("-".equals(n) || n.length()==19 && n.compareTo("9223372036854775807")>0) n=null;
        String returned="PRESENT".equals(kind)?n:null;
        String affected="NONE".equals(kind)?n:null;
        var rule="-".equals(match.group(3))?null:Tasks.QualityRule.valueOf(match.group(3));
        String status=null;
        if (rule!=null) {
            String observed=rule.returned()?returned:affected;
            status=observed==null?"UNKNOWN":"0".equals(observed)?"ZERO":"PASS";
        }
        return new OutputStats(kind,returned,affected,rule,status);
    }

    boolean blocks() {
        return rule!=null && rule.block() && !"PASS".equals(outcome);
    }
}
