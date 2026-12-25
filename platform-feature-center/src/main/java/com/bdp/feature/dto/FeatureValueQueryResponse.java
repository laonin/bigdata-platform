package com.bdp.feature.dto;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Live multi-dimension feature value response returned from HBase 3.0.1 or Doris 4.2.0.
 */
public class FeatureValueQueryResponse {
    private Long featureId;
    private String featureCode;
    private String featureName;
    private int status;
    private String storageType;
    private String targetTable;
    private String compositeKey;
    private Map<String, String> dimensions = new LinkedHashMap<>();
    private boolean found;
    private BigDecimal baseVal;
    private BigDecimal rtDelta;
    private BigDecimal totalVal;
    private Integer version;
    private Long cutoffTs;
    private Long updatedAt;
    private String message;

    public Long getFeatureId() { return featureId; }
    public void setFeatureId(Long featureId) { this.featureId = featureId; }
    public String getFeatureCode() { return featureCode; }
    public void setFeatureCode(String featureCode) { this.featureCode = featureCode; }
    public String getFeatureName() { return featureName; }
    public void setFeatureName(String featureName) { this.featureName = featureName; }
    public int getStatus() { return status; }
    public void setStatus(int status) { this.status = status; }
    public String getStorageType() { return storageType; }
    public void setStorageType(String storageType) { this.storageType = storageType; }
    public String getTargetTable() { return targetTable; }
    public void setTargetTable(String targetTable) { this.targetTable = targetTable; }
    public String getCompositeKey() { return compositeKey; }
    public void setCompositeKey(String compositeKey) { this.compositeKey = compositeKey; }
    public Map<String, String> getDimensions() { return dimensions; }
    public void setDimensions(Map<String, String> dimensions) { this.dimensions = dimensions; }
    public boolean isFound() { return found; }
    public void setFound(boolean found) { this.found = found; }
    public BigDecimal getBaseVal() { return baseVal; }
    public void setBaseVal(BigDecimal baseVal) { this.baseVal = baseVal; }
    public BigDecimal getRtDelta() { return rtDelta; }
    public void setRtDelta(BigDecimal rtDelta) { this.rtDelta = rtDelta; }
    public BigDecimal getTotalVal() { return totalVal; }
    public void setTotalVal(BigDecimal totalVal) { this.totalVal = totalVal; }
    public Integer getVersion() { return version; }
    public void setVersion(Integer version) { this.version = version; }
    public Long getCutoffTs() { return cutoffTs; }
    public void setCutoffTs(Long cutoffTs) { this.cutoffTs = cutoffTs; }
    public Long getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Long updatedAt) { this.updatedAt = updatedAt; }
    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }
}
