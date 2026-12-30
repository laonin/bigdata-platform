package com.bdp.feature.service;

/** SQL shared by baseline generation and independent verification. Identifiers are validated upstream. */
final class FxSql {
    private FxSql() {}

    // CompositeKeyEncoder always includes '='. This key cannot represent a transaction group.
    static final String CONFLICT = "FX_RATE_CONFLICT";

    // Match Java String.trim() on the currency dimension. Build the regex escape in SQL so that
    // Python, the client and the database do not each have to re-escape a backslash.
    static String currencyKey(String column) {
        // Some engines replace only the first match. Strip each boundary independently.
        String left = "REGEXP_REPLACE(CAST(" + column + " AS STRING), "
                + "CONCAT('^[', CHAR(92), 'x00- ]+'), '')";
        return "REGEXP_REPLACE(" + left + ", CONCAT('[', CHAR(92), 'x00- ]+$'), '')";
    }

    // Project normalized currency once so the selected value, key, join and GROUP BY all see
    // the same column even when differently padded raw values occur in one group.
    static String source(String database, String table, java.util.List<String> dimensions,
                         String amount, boolean filter, boolean fx) {
        String source = database + "." + table;
        if (!fx && !dimensions.contains("currency")) return source;
        var columns = new java.util.LinkedHashSet<>(dimensions);
        columns.add("event_time");
        columns.add(amount);
        columns.add("currency");
        if (filter) columns.add("biz_type");
        return "(SELECT " + columns.stream().map(d -> "currency".equals(d)
                ? currencyKey("src.currency") + " AS currency" : "src." + d)
                .collect(java.util.stream.Collectors.joining(", ")) + " FROM " + source + " AS src)";
    }

    static String join(String database, String table, String qualifier) {
        // Reduce only the dimension. A mixed null/non-null rate is ambiguous, all-null is missing.
        // Group keys preserve case. Currency lookup folds case after applying the same trim.
        return "LEFT JOIN (SELECT fx_ccy, MIN(fx_rate) AS rate_usd, "
                + "CASE WHEN MIN(fx_rate) <> MAX(fx_rate) OR "
                + "(COUNT(raw_rate) > 0 AND COUNT(raw_rate) < COUNT(1)) THEN 1 ELSE 0 END AS rate_conflict "
                + "FROM (SELECT UPPER(" + currencyKey("fx.currency") + ") AS fx_ccy, "
                + "fx." + qualifier + " AS raw_rate, "
                + "COALESCE(CAST(fx." + qualifier + " AS DECIMAL(38, 8)), CAST(0.0 AS DECIMAL(38, 8))) AS fx_rate "
                + "FROM " + database + "." + table + " AS fx WHERE " + currencyKey("fx.currency") + " <> '') AS rates "
                + "GROUP BY fx_ccy) AS fx ON UPPER(t.currency) = fx.fx_ccy ";
    }

    static String amount(String field) {
        return "CAST(t." + field + " AS DECIMAL(38, 8)) * "
                + "(CASE WHEN UPPER(t.currency) IN ('USD', 'USDT') THEN CAST(1.0 AS DECIMAL(38, 8)) "
                + "ELSE COALESCE(fx.rate_usd, CAST(0.0 AS DECIMAL(38, 8))) END)";
    }

    // Keep the existing result shape. Never expose a usable amount on an ambiguous group.
    static String checkedKey(String key, String conflict) {
        return conflict == null ? key : "CASE WHEN " + conflict + " THEN '" + CONFLICT + "' ELSE " + key + " END";
    }

    static String checkedValue(String value, String conflict) {
        return conflict == null ? value : "CASE WHEN " + conflict + " THEN NULL ELSE " + value + " END";
    }
}
