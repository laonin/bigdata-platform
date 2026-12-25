package com.bdp.feature.entity;

import jakarta.persistence.*;
import java.time.Instant;

/**
 * Queryable, rebuildable confirmed Feature Knowledge Base entry stored in bdp_feature_knowledge.
 * Strictly synced from confirmed bdp_feature_meta records only — never polluted by unconfirmed drafts,
 * and never stores credentials, connection strings, raw scripts, or transaction rows.
 */
@Entity
@Table(name = "bdp_feature_knowledge")
public class BdpFeatureKnowledgeEntity {
    @Column(name = "environment_id", nullable = false)
    private Long environmentId;


    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "feature_id", nullable = false, unique = true)
    private Long featureId;

    @Column(name = "feature_code", nullable = false, length = 64)
    private String featureCode;

    @Column(name = "feature_name", nullable = false, length = 128)
    private String featureName;

    @Column(name = "feature_version", nullable = false)
    private Integer featureVersion = 1;

    @Column(name = "feature_status", nullable = false)
    private Integer featureStatus = 0;

    @Column(name = "backfill_status", nullable = false, length = 32)
    private String backfillStatus = "NONE";

    @Column(name = "source_datasource_code", nullable = false, length = 64)
    private String sourceDatasourceCode;

    @Column(name = "source_table", nullable = false, length = 128)
    private String sourceTable;

    @Column(name = "dimensions_json", nullable = false, columnDefinition = "TEXT")
    private String dimensionsJson;

    @Column(name = "hbase_lookups_json", columnDefinition = "TEXT")
    private String hbaseLookupsJson;

    @Column(name = "metric_type", nullable = false, length = 32)
    private String metricType;

    @Column(name = "accumulator_type", length = 32)
    private String accumulatorType;

    @Column(name = "window_type", nullable = false, length = 32)
    private String windowType;

    @Column(name = "window_size_seconds")
    private Long windowSizeSeconds;

    @Column(name = "window_description", length = 255)
    private String windowDescription;

    @Column(name = "formula_description", columnDefinition = "TEXT")
    private String formulaDescription;

    @Column(name = "filter_conditions_json", columnDefinition = "TEXT")
    private String filterConditionsJson;

    @Column(name = "cutoff_strategy", columnDefinition = "TEXT")
    private String cutoffStrategy;

    @Column(name = "storage_type", nullable = false, length = 32)
    private String storageType;

    @Column(name = "target_table", nullable = false, length = 257)
    private String targetTable;

    @Column(name = "summary_text", nullable = false, columnDefinition = "TEXT")
    private String summaryText;

    @Column(name = "search_tokens", nullable = false, columnDefinition = "TEXT")
    private String searchTokens;

    @Column(name = "feature_created_at")
    private Instant featureCreatedAt;

    @Column(name = "feature_updated_at")
    private Instant featureUpdatedAt;

    @Column(name = "synced_at", nullable = false)
    private Instant syncedAt = Instant.now();

    @PrePersist
    @PreUpdate
    public void touchSync() {
        this.syncedAt = Instant.now();
        if (this.featureVersion == null) this.featureVersion = 1;
        if (this.featureStatus == null) this.featureStatus = 0;
        if (this.backfillStatus == null) this.backfillStatus = "NONE";
    }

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
    public String getDimensionsJson() { return dimensionsJson; }
    public void setDimensionsJson(String dimensionsJson) { this.dimensionsJson = dimensionsJson; }
    public String getHbaseLookupsJson() { return hbaseLookupsJson; }
    public void setHbaseLookupsJson(String hbaseLookupsJson) { this.hbaseLookupsJson = hbaseLookupsJson; }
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
    public String getFilterConditionsJson() { return filterConditionsJson; }
    public void setFilterConditionsJson(String filterConditionsJson) { this.filterConditionsJson = filterConditionsJson; }
    public String getCutoffStrategy() { return cutoffStrategy; }
    public void setCutoffStrategy(String cutoffStrategy) { this.cutoffStrategy = cutoffStrategy; }
    public String getStorageType() { return storageType; }
    public void setStorageType(String storageType) { this.storageType = storageType; }
    public String getTargetTable() { return targetTable; }
    public void setTargetTable(String targetTable) { this.targetTable = targetTable; }
    public String getSummaryText() { return summaryText; }
    public void setSummaryText(String summaryText) { this.summaryText = summaryText; }
    public String getSearchTokens() { return searchTokens; }
    public void setSearchTokens(String searchTokens) { this.searchTokens = searchTokens; }
    public Instant getFeatureCreatedAt() { return featureCreatedAt; }
    public void setFeatureCreatedAt(Instant featureCreatedAt) { this.featureCreatedAt = featureCreatedAt; }
    public Instant getFeatureUpdatedAt() { return featureUpdatedAt; }
    public void setFeatureUpdatedAt(Instant featureUpdatedAt) { this.featureUpdatedAt = featureUpdatedAt; }
    public Instant getSyncedAt() { return syncedAt; }
    public void setSyncedAt(Instant syncedAt) { this.syncedAt = syncedAt; }

    public Long getEnvironmentId() { return environmentId; }
    public void setEnvironmentId(Long value) { this.environmentId = value; }
}
