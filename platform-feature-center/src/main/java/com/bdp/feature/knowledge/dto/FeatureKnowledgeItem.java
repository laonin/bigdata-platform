package com.bdp.feature.knowledge.dto;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Confirmed feature knowledge entry exposed to the UI Knowledge Base and AI retrieval.
 * Never exposes credentials, connection strings, raw scripts, or raw transaction rows.
 */
public class FeatureKnowledgeItem {
    private Long id;
    private Long featureId;
    private String featureCode;
    private String featureName;
    private Integer featureVersion;
    private Integer featureStatus;
    private String backfillStatus;
    private String sourceDatasourceCode;
    private String sourceTable;
    private List<String> dimensions = new ArrayList<>();
    private List<String> hbaseLookups = new ArrayList<>();
    private String metricType;
    private String accumulatorType;
    private String windowType;
    private Long windowSizeSeconds;
    private String windowDescription;
    private String formulaDescription;
    private List<String> filterConditions = new ArrayList<>();
    private String cutoffStrategy;
    private String storageType;
    private String targetTable;
    private String summaryText;
    private Instant featureCreatedAt;
    private Instant featureUpdatedAt;
    private Instant syncedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getFeatureId() { return featureId; }
    public void setFeatureId(Long featureId) { this.featureId = featureId; }
    public String getFeatureCode() { return featureCode; }
    public void setFeatureCode(String featureCode) { this.featureCode = featureCode; }
    public String getFeatureName() { return featureName; }
    public void setFeatureName(String featureName) { this.featureName = featureName; }
    public Integer getFeatureVersion() { return featureVersion; }
    public void setFeatureVersion(Integer featureVersion) { this.featureVersion = featureVersion; }
    public Integer getFeatureStatus() { return featureStatus; }
    public void setFeatureStatus(Integer featureStatus) { this.featureStatus = featureStatus; }
    public String getBackfillStatus() { return backfillStatus; }
    public void setBackfillStatus(String backfillStatus) { this.backfillStatus = backfillStatus; }
    public String getSourceDatasourceCode() { return sourceDatasourceCode; }
    public void setSourceDatasourceCode(String sourceDatasourceCode) { this.sourceDatasourceCode = sourceDatasourceCode; }
    public String getSourceTable() { return sourceTable; }
    public void setSourceTable(String sourceTable) { this.sourceTable = sourceTable; }
    public List<String> getDimensions() { return dimensions; }
    public void setDimensions(List<String> dimensions) { this.dimensions = dimensions; }
    public List<String> getHbaseLookups() { return hbaseLookups; }
    public void setHbaseLookups(List<String> hbaseLookups) { this.hbaseLookups = hbaseLookups; }
    public String getMetricType() { return metricType; }
    public void setMetricType(String metricType) { this.metricType = metricType; }
    public String getAccumulatorType() { return accumulatorType; }
    public void setAccumulatorType(String accumulatorType) { this.accumulatorType = accumulatorType; }
    public String getWindowType() { return windowType; }
    public void setWindowType(String windowType) { this.windowType = windowType; }
    public Long getWindowSizeSeconds() { return windowSizeSeconds; }
    public void setWindowSizeSeconds(Long windowSizeSeconds) { this.windowSizeSeconds = windowSizeSeconds; }
    public String getWindowDescription() { return windowDescription; }
    public void setWindowDescription(String windowDescription) { this.windowDescription = windowDescription; }
    public String getFormulaDescription() { return formulaDescription; }
    public void setFormulaDescription(String formulaDescription) { this.formulaDescription = formulaDescription; }
    public List<String> getFilterConditions() { return filterConditions; }
    public void setFilterConditions(List<String> filterConditions) { this.filterConditions = filterConditions; }
    public String getCutoffStrategy() { return cutoffStrategy; }
    public void setCutoffStrategy(String cutoffStrategy) { this.cutoffStrategy = cutoffStrategy; }
    public String getStorageType() { return storageType; }
    public void setStorageType(String storageType) { this.storageType = storageType; }
    public String getTargetTable() { return targetTable; }
    public void setTargetTable(String targetTable) { this.targetTable = targetTable; }
    public String getSummaryText() { return summaryText; }
    public void setSummaryText(String summaryText) { this.summaryText = summaryText; }
    public Instant getFeatureCreatedAt() { return featureCreatedAt; }
    public void setFeatureCreatedAt(Instant featureCreatedAt) { this.featureCreatedAt = featureCreatedAt; }
    public Instant getFeatureUpdatedAt() { return featureUpdatedAt; }
    public void setFeatureUpdatedAt(Instant featureUpdatedAt) { this.featureUpdatedAt = featureUpdatedAt; }
    public Instant getSyncedAt() { return syncedAt; }
    public void setSyncedAt(Instant syncedAt) { this.syncedAt = syncedAt; }
}
