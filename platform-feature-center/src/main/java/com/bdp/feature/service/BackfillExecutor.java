package com.bdp.feature.service;

import java.util.Map;

public interface BackfillExecutor {
    static Integer featureVersion(Map<String, Object> payload) {
        if (!payload.containsKey("featureVersion")) return null;
        Object value = payload.get("featureVersion");
        if (!(value instanceof Integer || value instanceof Long)
                || ((Number) value).longValue() <= 0 || ((Number) value).longValue() > Integer.MAX_VALUE)
            throw new IllegalArgumentException("featureVersion must be a positive integer");
        return ((Number) value).intValue();
    }

    /** Non-sensitive execution mode identifier for causal dispatch verification. */
    default String mode() {
        return "CUSTOM";
    }

    /** Payload contains internal credentials: never log or persist it. */
    Map<String, Object> execute(Map<String, Object> payload) throws Exception;
}
