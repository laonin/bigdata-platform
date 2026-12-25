package com.bdp.feature.ai.dto;

import java.util.ArrayList;
import java.util.List;

/**
 * Validated structured feature specification emitted by the local LLM under the versioned skill contract
 * and compiled deterministically into Groovy + Python scripts.
 */
public class StructuredFeatureIntent {
    private Long sinkDatasourceId;

    private String sourceDatasourceCode;
    private String sourceTable;
    private List<String> dimensions = new ArrayList<>();
    private String metricType;      // SUM | COUNT | MIN | MAX | VARIANCE | STDDEV | DOD | MOM | YOY
    private String amountField;
    private String windowType;      // LIFETIME | ROLLING | TUMBLING | PERIOD_COMPARE
    private Integer windowValue;
    private String windowUnit;      // NONE | MINUTE | HOUR | DAY
    private Long windowSizeSeconds; // Resolved deterministically by server validator
    private String filterBizType;   // "" | WITHDRAW | DEPOSIT
    private List<String> additionalFilterFields = new ArrayList<>();
    private boolean useFxConversion;
    private String fxLookupCode;
    private String targetCurrency;
    private String storageType;     // HBASE | DORIS
    private String targetTable;
    private String featureName;

    public String getSourceDatasourceCode() { return sourceDatasourceCode; }
    public void setSourceDatasourceCode(String sourceDatasourceCode) { this.sourceDatasourceCode = sourceDatasourceCode; }
    public String getSourceTable() { return sourceTable; }
    public void setSourceTable(String sourceTable) { this.sourceTable = sourceTable; }
    public List<String> getDimensions() { return dimensions; }
    public void setDimensions(List<String> dimensions) { this.dimensions = dimensions == null ? new ArrayList<>() : dimensions; }
    public String getMetricType() { return metricType; }
    public void setMetricType(String metricType) { this.metricType = metricType; }
    public String getAmountField() { return amountField; }
    public void setAmountField(String amountField) { this.amountField = amountField; }
    public String getWindowType() { return windowType; }
    public void setWindowType(String windowType) { this.windowType = windowType; }
    public Integer getWindowValue() { return windowValue; }
    public void setWindowValue(Integer windowValue) { this.windowValue = windowValue; }
    public String getWindowUnit() { return windowUnit; }
    public void setWindowUnit(String windowUnit) { this.windowUnit = windowUnit; }
    public Long getWindowSizeSeconds() { return windowSizeSeconds; }
    public void setWindowSizeSeconds(Long windowSizeSeconds) { this.windowSizeSeconds = windowSizeSeconds; }
    public String getFilterBizType() { return filterBizType; }
    public void setFilterBizType(String filterBizType) { this.filterBizType = filterBizType; }
    public List<String> getAdditionalFilterFields() { return additionalFilterFields; }
    public void setAdditionalFilterFields(List<String> additionalFilterFields) {
        this.additionalFilterFields = additionalFilterFields == null ? new ArrayList<>() : additionalFilterFields;
    }
    public boolean isUseFxConversion() { return useFxConversion; }
    public void setUseFxConversion(boolean useFxConversion) { this.useFxConversion = useFxConversion; }
    public String getFxLookupCode() { return fxLookupCode; }
    public void setFxLookupCode(String fxLookupCode) { this.fxLookupCode = fxLookupCode; }
    public String getTargetCurrency() { return targetCurrency; }
    public void setTargetCurrency(String targetCurrency) { this.targetCurrency = targetCurrency; }
    public String getStorageType() { return storageType; }
    public void setStorageType(String storageType) { this.storageType = storageType; }
    public String getTargetTable() { return targetTable; }
    public void setTargetTable(String targetTable) { this.targetTable = targetTable; }
    public String getFeatureName() { return featureName; }
    public void setFeatureName(String featureName) { this.featureName = featureName; }

    public Long getSinkDatasourceId() { return sinkDatasourceId; }
    public void setSinkDatasourceId(Long value) { this.sinkDatasourceId = value; }
}
