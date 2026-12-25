package com.bdp.common.domain;

import java.util.Locale;

/** Shared replay horizon for the control plane and Flink time buckets. */
public final class FeatureWindowLookback {
    private static final long DAY_MS = 86_400_000L;

    private FeatureWindowLookback() {}

    public static long milliseconds(String metricType, Long seconds) {
        return switch (metricType == null ? "" : metricType.trim().toUpperCase(Locale.ROOT)) {
            case "DOD" -> 2L * DAY_MS;
            case "MOM" -> 60L * DAY_MS;
            case "YOY" -> 390L * DAY_MS;
            default -> seconds == null || seconds <= 0 ? DAY_MS : Math.multiplyExact(seconds, 1000L);
        };
    }
}
