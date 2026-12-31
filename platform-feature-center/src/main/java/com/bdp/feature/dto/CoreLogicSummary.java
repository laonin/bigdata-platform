package com.bdp.feature.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.ArrayList;
import java.util.List;

/**
 * Structured human-readable Core Logic Review Sheet presented to users before confirming status = 0 persistence.
 */
public class CoreLogicSummary {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String versionOperation;
    public String getVersionOperation() { return versionOperation; }
    public void setVersionOperation(String value) { versionOperation = value; }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Integer restoredFromVersion;
    public Integer getRestoredFromVersion() { return restoredFromVersion; }
    public void setRestoredFromVersion(Integer value) { restoredFromVersion = value; }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String rollbackReason;
    public String getRollbackReason() { return rollbackReason; }
    public void setRollbackReason(String value) { rollbackReason = value; }

    private String offlineFxTable;
    public String getOfflineFxTable() { return offlineFxTable; }
    public void setOfflineFxTable(String value) { offlineFxTable = value; }

    private String amountField;
    public String getAmountField() { return amountField; }
    public void setAmountField(String value) { amountField = value; }
    private String filterBizType;
    public String getFilterBizType() { return filterBizType; }
    public void setFilterBizType(String value) { filterBizType = value; }
    private Long offlineDatasourceId;
    public Long getOfflineDatasourceId() { return offlineDatasourceId; }
    public void setOfflineDatasourceId(Long value) { offlineDatasourceId = value; }
    private String offlineDatabase;
    public String getOfflineDatabase() { return offlineDatabase; }
    public void setOfflineDatabase(String value) { offlineDatabase = value; }
    private String offlineTable;
    public String getOfflineTable() { return offlineTable; }
    public void setOfflineTable(String value) { offlineTable = value; }
    private String fxTable;
    public String getFxTable() { return fxTable; }
    public void setFxTable(String value) { fxTable = value; }
    private String fxQualifier;
    public String getFxQualifier() { return fxQualifier; }
    public void setFxQualifier(String value) { fxQualifier = value; }
    private Long verifiedCutoverTs;
    public Long getVerifiedCutoverTs() { return verifiedCutoverTs; }
    public void setVerifiedCutoverTs(Long value) { verifiedCutoverTs = value; }
    // Compiler-owned provenance in the draft snapshot. An absent marker (legacy draft)
    // never gives permission to rename, even when the current text resembles a template.
    public record Naming(String nameTemplate, boolean automaticCode, String alignedFrom) {}
    private Naming naming;
    public Naming getNaming() { return naming; }
    public void setNaming(Naming naming) { this.naming = naming; }

    private String featureCode;
    private String featureName;
    private String sourceDatasourceCode;
    private String sourceTable;
    private List<String> dimensions = new ArrayList<>();
    private List<String> filterConditions = new ArrayList<>();
    private List<String> hbaseLookups = new ArrayList<>();
    private String metricType;
    private String accumulatorType;
    private String windowType;
    private Long windowSizeSeconds;
    private String windowDescription;
    private String formulaDescription;
    private String cutoffStrategy;
    private boolean requiresOfflineBackfill;
    private String targetStorage;
    private String targetTable;
    private String generationMode;
    private String generationModeNotice;
    private String providerId;
    private String modelName;
    private String skillVersion;
    private String dialogueSessionId;
    private Integer dialogueTurnIndex;

    public String getFeatureCode() { return featureCode; }
    public void setFeatureCode(String featureCode) { this.featureCode = featureCode; }
    public String getFeatureName() { return featureName; }
    public void setFeatureName(String featureName) { this.featureName = featureName; }
    public String getSourceDatasourceCode() { return sourceDatasourceCode; }
    public void setSourceDatasourceCode(String sourceDatasourceCode) { this.sourceDatasourceCode = sourceDatasourceCode; }
    public String getSourceTable() { return sourceTable; }
    public void setSourceTable(String sourceTable) { this.sourceTable = sourceTable; }
    public List<String> getDimensions() { return dimensions; }
    public void setDimensions(List<String> dimensions) { this.dimensions = dimensions; }
    public List<String> getFilterConditions() { return filterConditions; }
    public void setFilterConditions(List<String> filterConditions) { this.filterConditions = filterConditions; }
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
    public String getCutoffStrategy() { return cutoffStrategy; }
    public void setCutoffStrategy(String cutoffStrategy) { this.cutoffStrategy = cutoffStrategy; }
    public boolean isRequiresOfflineBackfill() { return requiresOfflineBackfill; }
    public void setRequiresOfflineBackfill(boolean requiresOfflineBackfill) { this.requiresOfflineBackfill = requiresOfflineBackfill; }
    public String getTargetStorage() { return targetStorage; }
    public void setTargetStorage(String targetStorage) { this.targetStorage = targetStorage; }
    public String getTargetTable() { return targetTable; }
    public void setTargetTable(String targetTable) { this.targetTable = targetTable; }
    public String getGenerationMode() { return generationMode; }
    public void setGenerationMode(String generationMode) { this.generationMode = generationMode; }
    public String getGenerationModeNotice() { return generationModeNotice; }
    public void setGenerationModeNotice(String generationModeNotice) { this.generationModeNotice = generationModeNotice; }
    public String getProviderId() { return providerId; }
    public void setProviderId(String providerId) { this.providerId = providerId; }
    public String getModelName() { return modelName; }
    public void setModelName(String modelName) { this.modelName = modelName; }
    public String getSkillVersion() { return skillVersion; }
    public void setSkillVersion(String skillVersion) { this.skillVersion = skillVersion; }
    public String getDialogueSessionId() { return dialogueSessionId; }
    public void setDialogueSessionId(String dialogueSessionId) { this.dialogueSessionId = dialogueSessionId; }
    public Integer getDialogueTurnIndex() { return dialogueTurnIndex; }
    public void setDialogueTurnIndex(Integer dialogueTurnIndex) { this.dialogueTurnIndex = dialogueTurnIndex; }
}
