package com.bdp.common.domain;

/** Reserved storage coordinates shared by backfill publishers and runtime readers. */
public final class BaselineNamespace {
    private BaselineNamespace() {}

    public static final String SENTINEL_KEY = "__bdp_version_fence__";

    public static boolean reservedCode(String code) {
        return code != null && (code.contains("|") || code.matches("(?i).*@v[0-9]+$"));
    }

    public static String versionedCode(String code, int version) {
        return code + "@v" + version;
    }
}
