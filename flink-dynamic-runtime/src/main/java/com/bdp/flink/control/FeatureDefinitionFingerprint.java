package com.bdp.flink.control;

import com.bdp.common.domain.FeatureMetadataDto;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;

/** Stable identity of an executable route. Lifecycle and readiness flags are deliberately excluded. */
public final class FeatureDefinitionFingerprint {
    private static final ObjectMapper JSON = new ObjectMapper();

    private FeatureDefinitionFingerprint() {}

    public static Map<Long, String> index(Iterable<FeatureMetadataDto> features) {
        Map<Long, String> digests = new HashMap<>();
        for (var meta : features) {
            if (meta != null && meta.getId() != null) digests.put(meta.getId(), of(meta));
        }
        return digests;
    }

    public static String of(FeatureMetadataDto meta) {
        // Fixed positions preserve nulls, list boundaries, dimension order and exact script text.
        Object[] fields = {meta.getVersion(), meta.getCutoffTs(), meta.getDatasourceId(), meta.getSourceTable(),
                meta.getSinkDatasourceId(), meta.getWindowType(), meta.getMetricType(), meta.getWindowSizeSeconds(),
                meta.getDimensions(), meta.getLookupDatasourceIds(), meta.getGroovyScript()};
        try {
            byte[] bytes = JSON.writeValueAsBytes(fields);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (JsonProcessingException | NoSuchAlgorithmException e) {
            throw new IllegalStateException("FEATURE_FINGERPRINT_FAILED", e);
        }
    }
}
