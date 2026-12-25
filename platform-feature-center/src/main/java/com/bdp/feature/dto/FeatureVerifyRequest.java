package com.bdp.feature.dto;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Request payload for Doris offline recalculation vs online live storage reconciliation.
 */
public class FeatureVerifyRequest extends EnvironmentRequest {
    private Boolean diagnosticOnly;
    public Boolean getDiagnosticOnly() { return diagnosticOnly; }
    public void setDiagnosticOnly(Boolean value) { diagnosticOnly = value; }

    private BigDecimal tolerance = new BigDecimal("0.001");
    private List<Map<String, String>> sampleKeys = new ArrayList<>();
    private List<String> compositeKeys = new ArrayList<>();
    private Integer sampleLimit = 20;
    private Long asOfTs;
    private String customOfflineSql;

    public BigDecimal getTolerance() { return tolerance; }
    public void setTolerance(BigDecimal tolerance) { this.tolerance = tolerance; }
    public List<Map<String, String>> getSampleKeys() { return sampleKeys; }
    public void setSampleKeys(List<Map<String, String>> sampleKeys) {
        this.sampleKeys = sampleKeys == null ? new ArrayList<>() : sampleKeys;
    }
    public List<String> getCompositeKeys() { return compositeKeys; }
    public void setCompositeKeys(List<String> compositeKeys) {
        this.compositeKeys = compositeKeys == null ? new ArrayList<>() : compositeKeys;
    }
    public Integer getSampleLimit() { return sampleLimit; }
    public void setSampleLimit(Integer sampleLimit) { this.sampleLimit = sampleLimit; }
    public Long getAsOfTs() { return asOfTs; }
    public void setAsOfTs(Long asOfTs) { this.asOfTs = asOfTs; }
    public String getCustomOfflineSql() { return customOfflineSql; }
    public void setCustomOfflineSql(String customOfflineSql) { this.customOfflineSql = customOfflineSql; }
}
