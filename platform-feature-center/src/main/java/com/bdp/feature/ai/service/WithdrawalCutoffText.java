package com.bdp.feature.ai.service;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class WithdrawalCutoffText {
    private static final Pattern PATTERN = Pattern.compile(
            "(提[现現])(?=在(?:最近|近|過去|过去)(?:36[0-5]|3[0-5]\\d|[12]\\d\\d|[1-9]\\d?)[日天]的?(?:表[现現]|情[况況]))");

    private WithdrawalCutoffText() {}

    public static String forDetection(String text) {
        if (text == null || text.isEmpty() || DayScopeEvidence.match(text, "WITHDRAW").isEmpty()) {
            return text;
        }
        Matcher m = PATTERN.matcher(text);
        return m.find() ? m.replaceAll("$1 ") : text;
    }
}
