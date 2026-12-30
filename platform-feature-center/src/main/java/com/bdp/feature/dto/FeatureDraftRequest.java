package com.bdp.feature.dto;

import java.util.ArrayList;
import java.util.List;

/**
 * Natural-language AI authoring request to generate a DRAFT_REVIEW feature specification and dual scripts.
 */
public class FeatureDraftRequest extends EnvironmentRequest {
    private Long sinkDatasourceId;

    private String prompt;
    private String featureCode;
    private String featureName;
    private Long datasourceId;
    private Long jobId;
    private String sourceTable;
    private List<String> dimensions = new ArrayList<>();
    private List<Long> lookupDatasourceIds = new ArrayList<>();
    // Case-sensitive column on the selected lookup. Optional for a single registered column.
    private String fxQualifier;
    private String metricType;      // Optional override: SUM | COUNT | MIN | MAX | VARIANCE | STDDEV | YOY | MOM | DOD
    private String windowType;      // Optional override: LIFETIME | ROLLING | TUMBLING | PERIOD_COMPARE
    private Long windowSizeSeconds;
    private String storageType;
    private String targetTable;
    private String amountField;
    private String filterTypeValue;

    public String getPrompt() { return prompt; }
    public void setPrompt(String prompt) { this.prompt = prompt; }
    public String getFeatureCode() { return featureCode; }
    public void setFeatureCode(String featureCode) { this.featureCode = featureCode; }
    public String getFeatureName() { return featureName; }
    public void setFeatureName(String featureName) { this.featureName = featureName; }
    public Long getDatasourceId() { return datasourceId; }
    public void setDatasourceId(Long datasourceId) { this.datasourceId = datasourceId; }
    public Long getJobId() { return jobId; }
    public void setJobId(Long jobId) { this.jobId = jobId; }
    public String getSourceTable() { return sourceTable; }
    public void setSourceTable(String sourceTable) { this.sourceTable = sourceTable; }
    public List<String> getDimensions() { return dimensions; }
    public void setDimensions(List<String> dimensions) { this.dimensions = dimensions == null ? new ArrayList<>() : dimensions; }
    public List<Long> getLookupDatasourceIds() { return lookupDatasourceIds; }
    public void setLookupDatasourceIds(List<Long> lookupDatasourceIds) { this.lookupDatasourceIds = lookupDatasourceIds == null ? new ArrayList<>() : lookupDatasourceIds; }
    public String getFxQualifier() { return fxQualifier; }
    public void setFxQualifier(String fxQualifier) { this.fxQualifier = fxQualifier; }
    public String getMetricType() { return metricType; }
    public void setMetricType(String metricType) { this.metricType = metricType; }
    public String getWindowType() { return windowType; }
    public void setWindowType(String windowType) { this.windowType = windowType; }
    public Long getWindowSizeSeconds() { return windowSizeSeconds; }
    public void setWindowSizeSeconds(Long windowSizeSeconds) { this.windowSizeSeconds = windowSizeSeconds; }
    public String getStorageType() { return storageType; }
    public void setStorageType(String storageType) { this.storageType = storageType; }
    public String getTargetTable() { return targetTable; }
    public void setTargetTable(String targetTable) { this.targetTable = targetTable; }
    public String getAmountField() { return amountField; }
    public void setAmountField(String amountField) { this.amountField = amountField; }
    public String getFilterTypeValue() { return filterTypeValue; }
    public void setFilterTypeValue(String filterTypeValue) { this.filterTypeValue = filterTypeValue; }

    public Long getSinkDatasourceId() { return sinkDatasourceId; }
    public void setSinkDatasourceId(Long value) { this.sinkDatasourceId = value; }
}
