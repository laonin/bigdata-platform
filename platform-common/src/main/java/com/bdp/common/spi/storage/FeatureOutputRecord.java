package com.bdp.common.spi.storage;

import java.io.Serializable;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Standardized real-time feature output record written by FeatureStorageSink plugins (HBase / Doris).
 */
public class FeatureOutputRecord implements Serializable {
    private static final long serialVersionUID = 1L;

    private long featureId;
    private String featureCode;
    private int featureVersion;
    private String compositeKey;
    private Map<String, String> dimensions = new LinkedHashMap<>();
    private BigDecimal baseVal = BigDecimal.ZERO;
    private BigDecimal rtDelta = BigDecimal.ZERO;
    private BigDecimal finalVal = BigDecimal.ZERO;
    private Long cutoffTs;
    private long eventTimeMs;
    private long updateTimeMs;
    private Long sinkDatasourceId;
    private String targetTable;

    public long getFeatureId() {
        return featureId;
    }

    public void setFeatureId(long featureId) {
        this.featureId = featureId;
    }

    public String getFeatureCode() {
        return featureCode;
    }

    public void setFeatureCode(String featureCode) {
        this.featureCode = featureCode;
    }

    public int getFeatureVersion() {
        return featureVersion;
    }

    public void setFeatureVersion(int featureVersion) {
        this.featureVersion = featureVersion;
    }

    public String getCompositeKey() {
        return compositeKey;
    }

    public void setCompositeKey(String compositeKey) {
        this.compositeKey = compositeKey;
    }

    public Map<String, String> getDimensions() {
        return dimensions;
    }

    public void setDimensions(Map<String, String> dimensions) {
        this.dimensions = dimensions == null ? new LinkedHashMap<>() : new LinkedHashMap<>(dimensions);
    }

    public BigDecimal getBaseVal() {
        return baseVal;
    }

    public void setBaseVal(BigDecimal baseVal) {
        this.baseVal = baseVal == null ? BigDecimal.ZERO : baseVal;
    }

    public BigDecimal getRtDelta() {
        return rtDelta;
    }

    public void setRtDelta(BigDecimal rtDelta) {
        this.rtDelta = rtDelta == null ? BigDecimal.ZERO : rtDelta;
    }

    public BigDecimal getFinalVal() {
        return finalVal;
    }

    public void setFinalVal(BigDecimal finalVal) {
        this.finalVal = finalVal == null ? BigDecimal.ZERO : finalVal;
    }

    public Long getCutoffTs() {
        return cutoffTs;
    }

    public void setCutoffTs(Long cutoffTs) {
        this.cutoffTs = cutoffTs;
    }

    public long getEventTimeMs() {
        return eventTimeMs;
    }

    public void setEventTimeMs(long eventTimeMs) {
        this.eventTimeMs = eventTimeMs;
    }

    public long getUpdateTimeMs() {
        return updateTimeMs;
    }

    public void setUpdateTimeMs(long updateTimeMs) {
        this.updateTimeMs = updateTimeMs;
    }

    public Long getSinkDatasourceId() {
        return sinkDatasourceId;
    }

    public void setSinkDatasourceId(Long sinkDatasourceId) {
        this.sinkDatasourceId = sinkDatasourceId;
    }

    public String getTargetTable() {
        return targetTable;
    }

    public void setTargetTable(String targetTable) {
        this.targetTable = targetTable;
    }
}
