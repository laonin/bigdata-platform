package com.bdp.feature.dto;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Request payload for live multi-dimension feature value lookup (POST /api/v1/features/{featureId}/query-value).
 */
public class FeatureValueQueryRequest {
    private Map<String, String> dimensions = new LinkedHashMap<>();
    private String compositeKey;

    public Map<String, String> getDimensions() {
        return dimensions;
    }

    public void setDimensions(Map<String, String> dimensions) {
        this.dimensions = dimensions == null ? new LinkedHashMap<>() : dimensions;
    }

    public String getCompositeKey() {
        return compositeKey;
    }

    public void setCompositeKey(String compositeKey) {
        this.compositeKey = compositeKey;
    }
}
