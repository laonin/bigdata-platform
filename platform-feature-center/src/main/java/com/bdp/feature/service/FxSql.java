package com.bdp.feature.service;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.TreeSet;

/** SQL shared by baseline generation and independent verification. Identifiers are validated upstream. */
final class FxSql {
    private FxSql() {}

    // CompositeKeyEncoder always includes '='. This key cannot represent a transaction group.
    static final String CONFLICT = "FX_RATE_CONFLICT";

    // A pair of DECIMAL(p <= 38) columns can require 76 digits before per-event rounding.
    // Doris may otherwise reduce the product to scale 6. Scope both settings to this SELECT.
    static String select(boolean fx, String metric) {
        return fx && !"COUNT".equals(metric)
                ? "SELECT /*+ SET_VAR(enable_decimal256=true, enable_strict_cast=true) */ "
                : "SELECT ";
    }

    // Match Java String.trim() on every dimension. Build the regex escape in SQL so that
    // Python, the client and the database do not each have to re-escape a backslash.
    static String dimensionKey(String column) {
        // Some engines replace only the first match. Strip each boundary independently.
        String left = "REGEXP_REPLACE(CAST(" + column + " AS STRING), "
                + "CONCAT('^[', CHAR(92), 'x00- ]+'), '')";
        // Absolute end also preserves a space immediately before a non-ASCII line separator.
        String trimmed = "REGEXP_REPLACE(" + left + ", CONCAT('[', CHAR(92), 'x00- ]+', CHAR(92), 'z'), '')";
        return DimensionKeys.excludeWhitespace(trimmed);
    }

    record Source(String sql, Map<String, String> keys) {}

    // Route, filter empty keys, group and return the same string values as CompositeKeyEncoder.
    // Keep original types and values for time, aggregation and direction even if used as keys too.
    static Source source(String database, String table, List<String> dimensions,
                         String amount, boolean filter, boolean fx) {
        var raw = new LinkedHashSet<>(List.of("event_time", amount));
        if (filter) raw.add("biz_type");
        var reserved = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        reserved.addAll(raw);
        reserved.addAll(dimensions);
        var projection = new StringJoiner(", ");
        raw.forEach(d -> projection.add("src." + d));
        var keys = new LinkedHashMap<String, String>();
        for (String d : dimensions) {
            String alias = d;
            if (raw.stream().anyMatch(d::equalsIgnoreCase)) {
                int index = keys.size();
                do {
                    alias = "bdp_key_" + index++;
                } while (!reserved.add(alias));
            }
            keys.put(d, alias);
            projection.add(dimensionKey("src." + d) + " AS " + alias);
        }
        if (fx && !keys.containsKey("currency"))
            projection.add(dimensionKey("src.currency") + " AS currency");
        return new Source("(SELECT " + projection + " FROM " + database + "." + table + " AS src)", keys);
    }

    static String join(String database, String table, String qualifier) {
        // Reduce only the dimension. A mixed null/non-null rate is ambiguous, all-null is missing.
        // Group keys preserve case. Currency lookup folds case after applying the same trim.
        return "LEFT JOIN (SELECT fx_ccy, MIN(fx_rate) AS rate_usd, "
                + "CASE WHEN MIN(fx_rate) <> MAX(fx_rate) OR "
                + "(COUNT(fx_rate) > 0 AND COUNT(fx_rate) < COUNT(1)) THEN 1 ELSE 0 END AS rate_conflict "
                + "FROM (SELECT UPPER(" + dimensionKey("fx.currency") + ") AS fx_ccy, "
                + "fx." + qualifier + " AS fx_rate "
                + "FROM " + database + "." + table + " AS fx WHERE " + dimensionKey("fx.currency") + " <> '') AS rates "
                + "GROUP BY fx_ccy) AS fx ON UPPER(t.currency) = fx.fx_ccy ";
    }

    static String amount(String field) {
        // Keep the native decimal scales through multiplication. Match Groovy's per-event
        // HALF_UP before SUM/MAX, without widening the rate via CASE or COALESCE first.
        return "CASE WHEN UPPER(t.currency) IN ('USD', 'USDT') THEN CAST(t." + field + " AS DECIMAL(38, 8)) "
                + "WHEN fx.rate_usd IS NULL THEN CAST(0 AS DECIMAL(38, 8)) "
                + "ELSE CAST(t." + field + " * fx.rate_usd AS DECIMAL(38, 8)) END";
    }

    // Keep the existing result shape. Never expose a usable amount on an ambiguous group.
    static String checkedKey(String key, String conflict) {
        return conflict == null ? key : "CASE WHEN " + conflict + " THEN '" + CONFLICT + "' ELSE " + key + " END";
    }

    static String checkedValue(String value, String conflict) {
        return conflict == null ? value : "CASE WHEN " + conflict + " THEN NULL ELSE " + value + " END";
    }
}
