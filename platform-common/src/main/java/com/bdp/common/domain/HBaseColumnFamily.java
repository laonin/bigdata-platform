package com.bdp.common.domain;

import com.bdp.common.exception.BdpException;
import java.util.Map;

public final class HBaseColumnFamily {
    private HBaseColumnFamily() {}

    public static String resolve(Map<String, Object> connection, Map<String, Object> schema) {
        Object value = connection.get("columnFamily");
        if (value == null || value instanceof String s && s.isBlank()) {
            value = schema == null ? null : schema.get("columnFamily");
        }
        if (!(value instanceof String family) || family.isBlank() || family.startsWith(".")
                || family.chars().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c)
                        || c == ':' || c == '/' || c == 92)) {
            throw new BdpException("DATASOURCE_VALIDATION_FAILED",
                    "Valid columnFamily required in connectionConfig or schemaMetadata", 400);
        }
        return family;
    }

}
