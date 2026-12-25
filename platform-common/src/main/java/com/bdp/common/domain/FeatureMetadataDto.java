package com.bdp.common.domain;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * Lightweight serializable Feature metadata DTO shared between control plane and Flink runtime.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class FeatureMetadataDto implements Serializable {
    private static final long serialVersionUID = 1L;

    private Long id;
    private boolean activatedAfterBootstrap;
    public boolean isActivatedAfterBootstrap() { return activatedAfterBootstrap; }
    public void setActivatedAfterBootstrap(boolean value) { activatedAfterBootstrap = value; }

    private String featureCode;
    private String featureName;
    private int version;
    private Long datasourceId;
    private Long jobId;
    private String sourceTable;
    private List<String> dimensions = new ArrayList<>();
    private List<Long> lookupDatasourceIds = new ArrayList<>();
    private String metricType;
    private String windowType;
    private Long windowSizeSeconds;
    private Long cutoffTs;
    private Long sinkDatasourceId;
    private String storageType;
    private String targetTable;
    private String groovyScript;
    private String pythonScript;
    private int status;
    private String backfillStatus;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getFeatureCode() {
        return featureCode;
    }

    public void setFeatureCode(String featureCode) {
        this.featureCode = featureCode;
    }

    public String getFeatureName() {
        return featureName;
    }

    public void setFeatureName(String featureName) {
        this.featureName = featureName;
    }

    public int getVersion() {
        return version;
    }

    public void setVersion(int version) {
        this.version = version;
    }

    public Long getDatasourceId() {
        return datasourceId;
    }

    public void setDatasourceId(Long datasourceId) {
        this.datasourceId = datasourceId;
    }

    public Long getJobId() {
        return jobId;
    }

    public void setJobId(Long jobId) {
        this.jobId = jobId;
    }

    public String getSourceTable() {
        return sourceTable;
    }

    public void setSourceTable(String sourceTable) {
        this.sourceTable = sourceTable;
    }

    public List<String> getDimensions() {
        return dimensions;
    }

    public void setDimensions(List<String> dimensions) {
        this.dimensions = dimensions == null ? new ArrayList<>() : new ArrayList<>(dimensions);
    }

    public List<Long> getLookupDatasourceIds() {
        return lookupDatasourceIds;
    }

    public void setLookupDatasourceIds(List<Long> lookupDatasourceIds) {
        this.lookupDatasourceIds = lookupDatasourceIds == null ? new ArrayList<>() : new ArrayList<>(lookupDatasourceIds);
    }

    public String getMetricType() {
        return metricType;
    }

    public void setMetricType(String metricType) {
        this.metricType = metricType;
    }

    public String getWindowType() {
        return windowType;
    }

    public void setWindowType(String windowType) {
        this.windowType = windowType;
    }

    public Long getWindowSizeSeconds() {
        return windowSizeSeconds;
    }

    public void setWindowSizeSeconds(Long windowSizeSeconds) {
        this.windowSizeSeconds = windowSizeSeconds;
    }

    public Long getCutoffTs() {
        return cutoffTs;
    }

    public void setCutoffTs(Long cutoffTs) {
        this.cutoffTs = cutoffTs;
    }

    public Long getSinkDatasourceId() {
        return sinkDatasourceId;
    }

    public void setSinkDatasourceId(Long sinkDatasourceId) {
        this.sinkDatasourceId = sinkDatasourceId;
    }

    public String getStorageType() {
        return storageType;
    }

    public void setStorageType(String storageType) {
        this.storageType = storageType;
    }

    public String getTargetTable() {
        return targetTable;
    }

    public void setTargetTable(String targetTable) {
        this.targetTable = targetTable;
    }

    public String getGroovyScript() {
        return groovyScript;
    }

    public void setGroovyScript(String groovyScript) {
        this.groovyScript = groovyScript;
    }

    public String getPythonScript() {
        return pythonScript;
    }

    public void setPythonScript(String pythonScript) {
        this.pythonScript = pythonScript;
    }

    public int getStatus() {
        return status;
    }

    public void setStatus(int status) {
        this.status = status;
    }

    public String getBackfillStatus() {
        return backfillStatus;
    }

    public void setBackfillStatus(String backfillStatus) {
        this.backfillStatus = backfillStatus;
    }
}
