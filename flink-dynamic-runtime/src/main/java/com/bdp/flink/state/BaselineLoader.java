package com.bdp.flink.state;

import com.bdp.common.domain.FeatureMetadataDto;

import java.io.Serializable;
import java.math.BigDecimal;
import java.util.Collections;
import java.util.Map;

/**
 * Pluggable lazy loader fetching the T0 offline baseline (`base_val`) for a LIFETIME feature key
 * from HBase, Doris, or an in-memory map (for MiniCluster unit tests).
 */
public interface BaselineLoader extends Serializable {

    BigDecimal loadBaseline(FeatureMetadataDto feature, String compositeKey);

    static BaselineLoader empty() {
        return (feature, compositeKey) -> BigDecimal.ZERO;
    }

    static BaselineLoader inMemory(Map<String, BigDecimal> baselinesByFeatureCodeAndCompositeKey) {
        Map<String, BigDecimal> copy = baselinesByFeatureCodeAndCompositeKey == null
                ? Collections.emptyMap()
                : new java.util.LinkedHashMap<>(baselinesByFeatureCodeAndCompositeKey);
        return (feature, compositeKey) -> {
            if (feature == null || compositeKey == null) {
                return BigDecimal.ZERO;
            }
            BigDecimal direct = copy.get(feature.getFeatureCode() + "|" + compositeKey);
            if (direct != null) {
                return direct;
            }
            BigDecimal byKey = copy.get(compositeKey);
            return byKey != null ? byKey : BigDecimal.ZERO;
        };
    }
}
