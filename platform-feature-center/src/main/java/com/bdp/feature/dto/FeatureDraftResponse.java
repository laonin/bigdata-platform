package com.bdp.feature.dto;

import com.bdp.common.spi.script.ScriptValidationResult;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Response returned during the mandatory DRAFT_REVIEW stage (never yet persisted as status = 0).
 */
public class FeatureDraftResponse {
    private Long sinkDatasourceId;
    private String templateDigest;
    private String scriptOrigin = "COMPILER_TEMPLATE";
    private String lifecycleStage = "PENDING_LOAD";
    private Long lateDroppedEvents = 0L;
    private Long environmentId;

    // Derived from the saved scripts at read time. Never accepted as input to confirmation.
    private Long reviewedUtcBucketMs;
    public Long getReviewedUtcBucketMs() { return reviewedUtcBucketMs; }
    public void setReviewedUtcBucketMs(Long value) { reviewedUtcBucketMs = value; }

    private AggregationReview aggregationReview;
    public AggregationReview getAggregationReview() { return aggregationReview; }
    public void setAggregationReview(AggregationReview value) { aggregationReview = value; }

    private String fxReviewPolicy;
    public String getFxReviewPolicy() { return fxReviewPolicy; }
    public void setFxReviewPolicy(String value) { fxReviewPolicy = value; }

    private boolean fxReviewRequired;
    public boolean isFxReviewRequired() { return fxReviewRequired; }
    public void setFxReviewRequired(boolean value) { fxReviewRequired = value; }

    private String draftId;
    private String stage; // DRAFT_REVIEW | CONFIRMED
    private int revision;
    private Long datasourceId;
    private Long jobId;
    private List<Long> lookupDatasourceIds = new ArrayList<>();
    private CoreLogicSummary coreLogicSummary;
    private String groovyScript;
    private String pythonScript;
    private ScriptValidationResult validationResult;
    private CrossSourceMetadataContext metadataContext;
    private Instant createdAt;
    private Instant updatedAt;

    public String getDraftId() { return draftId; }
    public void setDraftId(String draftId) { this.draftId = draftId; }
    public String getStage() { return stage; }
    public void setStage(String stage) { this.stage = stage; }
    public int getRevision() { return revision; }
    public void setRevision(int revision) { this.revision = revision; }
    public Long getDatasourceId() { return datasourceId; }
    public void setDatasourceId(Long datasourceId) { this.datasourceId = datasourceId; }
    public Long getJobId() { return jobId; }
    public void setJobId(Long jobId) { this.jobId = jobId; }
    public List<Long> getLookupDatasourceIds() { return lookupDatasourceIds; }
    public void setLookupDatasourceIds(List<Long> lookupDatasourceIds) { this.lookupDatasourceIds = lookupDatasourceIds; }
    public CoreLogicSummary getCoreLogicSummary() { return coreLogicSummary; }
    public void setCoreLogicSummary(CoreLogicSummary coreLogicSummary) { this.coreLogicSummary = coreLogicSummary; }
    public String getGroovyScript() { return groovyScript; }
    public void setGroovyScript(String groovyScript) { this.groovyScript = groovyScript; }
    public String getPythonScript() { return pythonScript; }
    public void setPythonScript(String pythonScript) { this.pythonScript = pythonScript; }
    public ScriptValidationResult getValidationResult() { return validationResult; }
    public void setValidationResult(ScriptValidationResult validationResult) { this.validationResult = validationResult; }
    public CrossSourceMetadataContext getMetadataContext() { return metadataContext; }
    public void setMetadataContext(CrossSourceMetadataContext metadataContext) { this.metadataContext = metadataContext; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }

    public Long getSinkDatasourceId() { return sinkDatasourceId; }
    public void setSinkDatasourceId(Long value) { this.sinkDatasourceId = value; }
    public String getTemplateDigest() { return templateDigest; }
    public void setTemplateDigest(String value) { this.templateDigest = value; }
    public String getScriptOrigin() { return scriptOrigin; }
    public void setScriptOrigin(String value) { this.scriptOrigin = value; }
    public String getLifecycleStage() { return lifecycleStage; }
    public void setLifecycleStage(String value) { this.lifecycleStage = value; }
    public Long getLateDroppedEvents() { return lateDroppedEvents; }
    public void setLateDroppedEvents(Long value) { this.lateDroppedEvents = value; }
    public Long getEnvironmentId() { return environmentId; }
    public void setEnvironmentId(Long value) { this.environmentId = value; }
}
