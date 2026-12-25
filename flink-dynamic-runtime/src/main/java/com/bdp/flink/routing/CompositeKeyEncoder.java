package com.bdp.flink.routing;

import java.util.*;

/**
 * Deterministic composite dimension key encoder matching the Doris Python offline backfill SQL:
 *   CONCAT_WS('#', CONCAT('dim1=', val1), CONCAT('dim2=', val2))
 * and Flink partition routing key:
 *   featureId@dim1=val1#dim2=val2
 */
public final class CompositeKeyEncoder {

    private CompositeKeyEncoder() {
    }

    public record EncodedKey(String routingKey, String compositeKey, Map<String, String> dimensions) {
    }

    public static EncodedKey encode(long featureId, List<String> dimensionKeys, Map<String, Object> fields) {
        if (dimensionKeys == null || dimensionKeys.isEmpty() || fields == null) {
            return null;
        }
        Map<String, String> extracted = new LinkedHashMap<>();
        StringBuilder composite = new StringBuilder();
        for (int i = 0; i < dimensionKeys.size(); i++) {
            String dim = dimensionKeys.get(i);
            Object raw = fields.get(dim);
            if (raw == null) {
                return null;
            }
            String val = String.valueOf(raw).trim();
            if (val.isEmpty()) {
                return null;
            }
            extracted.put(dim, val);
            if (i > 0) {
                composite.append('#');
            }
            composite.append(dim).append('=').append(val);
        }
        String compKey = composite.toString();
        String routingKey = featureId + "@" + compKey;
        return new EncodedKey(routingKey, compKey, extracted);
    }
}
