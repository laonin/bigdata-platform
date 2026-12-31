package com.bdp.feature.dto;

import java.util.List;

/**
 * Request to revise a DRAFT_REVIEW feature via prompt adjustment or direct code editing before confirmation.
 */
public class FeatureDraftUpdateRequest extends EnvironmentRequest {
    // Explicit opt-in for a saved, reviewed pair. Never supplied on confirmation.
    private String alignAggregation;
    public String getAlignAggregation() { return alignAggregation; }
    public void setAlignAggregation(String value) { alignAggregation = value; }

    @com.fasterxml.jackson.databind.annotation.JsonDeserialize(using = ReviewedVersionDeserializer.class)
    private Integer expectedRevision;
    public Integer getExpectedRevision() { return expectedRevision; }
    public void setExpectedRevision(Integer value) { this.expectedRevision = value; }

    private String targetTable;
    private String storageType;

    private Long sinkDatasourceId;

    private String promptAdjustment;
    private String editedGroovyScript;
    private String editedPythonScript;
    private List<String> dimensions;
    private String metricType;
    private String windowType;
    private Long windowSizeSeconds;

    public String getPromptAdjustment() { return promptAdjustment; }
    public void setPromptAdjustment(String promptAdjustment) { this.promptAdjustment = promptAdjustment; }
    public String getEditedGroovyScript() { return editedGroovyScript; }
    public void setEditedGroovyScript(String editedGroovyScript) { this.editedGroovyScript = editedGroovyScript; }
    public String getEditedPythonScript() { return editedPythonScript; }
    public void setEditedPythonScript(String editedPythonScript) { this.editedPythonScript = editedPythonScript; }
    public List<String> getDimensions() { return dimensions; }
    public void setDimensions(List<String> dimensions) { this.dimensions = dimensions; }
    public String getMetricType() { return metricType; }
    public void setMetricType(String metricType) { this.metricType = metricType; }
    public String getWindowType() { return windowType; }
    public void setWindowType(String windowType) { this.windowType = windowType; }
    public Long getWindowSizeSeconds() { return windowSizeSeconds; }
    public void setWindowSizeSeconds(Long windowSizeSeconds) { this.windowSizeSeconds = windowSizeSeconds; }

    public Long getSinkDatasourceId() { return sinkDatasourceId; }
    public void setSinkDatasourceId(Long value) { this.sinkDatasourceId = value; }

    public String getTargetTable() { return targetTable; }
    public void setTargetTable(String value) { this.targetTable = value; }
    public String getStorageType() { return storageType; }
    public void setStorageType(String value) { this.storageType = value; }
}
