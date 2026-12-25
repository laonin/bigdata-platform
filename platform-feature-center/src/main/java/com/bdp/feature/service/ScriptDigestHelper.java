package com.bdp.feature.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

public final class ScriptDigestHelper {
    private ScriptDigestHelper() {}
    public static String sha256Normalized(String script) {
        String value = (script == null ? "" : script).replace("\r\n", "\n").replace('\r', '\n');
        // Python str.strip uses Unicode whitespace, including NBSP and U+0085.
        int start = 0, end = value.length();
        while (start < end && whitespace(value.charAt(start))) start++;
        while (end > start && whitespace(value.charAt(end - 1))) end--;
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.substring(start, end).getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
    private static boolean whitespace(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c) || c == '\u0085';
    }
}
