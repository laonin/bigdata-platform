package com.bdp.feature.service;

import java.util.regex.Pattern;

/** Input policy for newly compiled features. Never rewrite a nonempty key or its Unicode padding. */
final class DimensionKeys {
    private DimensionKeys() {}

    // Unicode White_Space = general category Separator plus TAB..CR and NEXT LINE.
    // Java, Groovy and RE2 differ on \s. Keep the character class identical on all paths.
    private static final String WHITESPACE = "[\\pZ\\x09-\\x0D\\x85]+";
    private static final Pattern BLANK = Pattern.compile(WHITESPACE);

    static boolean isEmpty(String trimmed) {
        return trimmed.isEmpty() || BLANK.matcher(trimmed).matches();
    }

    static String groovyPredicate() {
        return """
                boolean missingDimension(String raw) {
                    String key = (raw ?: '').trim()
                    if (key.isEmpty()) return true
                    // After trim(), a nonempty ASCII prefix proves there is a value.
                    return key.codePointAt(0) >= 0x85 && key.matches('%s')
                }

                """.formatted(WHITESPACE.replace("\\", "\\\\"));
    }

    static String excludeWhitespace(String trimmedSql) {
        // Anchor the whole value. Build escapes inside SQL, away from Python and driver quoting.
        String pattern = "CONCAT('^" + WHITESPACE.replace("\\", "', CHAR(92), '") + "$')";
        return "REGEXP_REPLACE(" + trimmedSql + ", " + pattern + ", '')";
    }
}
