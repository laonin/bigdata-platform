package com.bdp.feature.entity;

import jakarta.persistence.*;
import java.time.Instant;

/**
 * Persistent feature draft snapshot stored in bdp_feature_draft so drafts survive service restarts
 * and can be reopened, edited, pre-flight validated, and confirmed after human review.
 * Never persists raw datasource metadata or credentials.
 */
@Entity
@Table(name = "bdp_feature_draft")
public class BdpFeatureDraftEntity {
    @Column(name = "environment_id", nullable = false)
    private Long environmentId;
    @Column(name = "sink_datasource_id")
    private Long sinkDatasourceId;
    @Column(name = "template_digest", length = 128)
    private String templateDigest;
    @Column(name = "script_origin", nullable = false, length = 32)
    private String scriptOrigin = "COMPILER_TEMPLATE";


    @Id
    @Column(name = "draft_id", nullable = false, length = 64)
    private String draftId;

    @Column(name = "owner_key", length = 128)
    private String ownerKey;

    @Column(name = "session_id", length = 64)
    private String sessionId;

    @Column(name = "stage", nullable = false, length = 32)
    private String stage = "DRAFT_REVIEW";

    @Column(name = "revision", nullable = false)
    private Integer revision = 1;

    @Column(name = "datasource_id", nullable = false)
    private Long datasourceId;

    @Column(name = "job_id")
    private Long jobId;

    @Column(name = "lookup_datasource_ids_json", columnDefinition = "TEXT")
    private String lookupDatasourceIdsJson;

    @Column(name = "request_snapshot_json", nullable = false, columnDefinition = "TEXT")
    private String requestSnapshotJson;

    @Column(name = "core_logic_summary_json", nullable = false, columnDefinition = "TEXT")
    private String coreLogicSummaryJson;

    @Column(name = "groovy_script", nullable = false, columnDefinition = "TEXT")
    private String groovyScript;

    @Column(name = "python_script", columnDefinition = "TEXT")
    private String pythonScript;

    @Column(name = "validation_result_json", nullable = false, columnDefinition = "TEXT")
    private String validationResultJson;

    @Version
    @Column(name = "opt_version", nullable = false)
    private Long optVersion = 0L;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    @PrePersist
    public void prePersist() {
        Instant now = Instant.now();
        if (this.createdAt == null) this.createdAt = now;
        this.updatedAt = now;
        if (this.stage == null) this.stage = "DRAFT_REVIEW";
        if (this.revision == null) this.revision = 1;
        if (this.optVersion == null) this.optVersion = 0L;
    }

    @PreUpdate
    public void preUpdate() {
        this.updatedAt = Instant.now();
    }

    public String getDraftId() { return draftId; }
    public void setDraftId(String draftId) { this.draftId = draftId; }
    public String getOwnerKey() { return ownerKey; }
    public void setOwnerKey(String ownerKey) { this.ownerKey = ownerKey; }
    public String getSessionId() { return sessionId; }
    public void setSessionId(String sessionId) { this.sessionId = sessionId; }
    public String getStage() { return stage; }
    public void setStage(String stage) { this.stage = stage; }
    public Integer getRevision() { return revision; }
    public void setRevision(Integer revision) { this.revision = revision; }
    public Long getDatasourceId() { return datasourceId; }
    public void setDatasourceId(Long datasourceId) { this.datasourceId = datasourceId; }
    public Long getJobId() { return jobId; }
    public void setJobId(Long jobId) { this.jobId = jobId; }
    public String getLookupDatasourceIdsJson() { return lookupDatasourceIdsJson; }
    public void setLookupDatasourceIdsJson(String lookupDatasourceIdsJson) { this.lookupDatasourceIdsJson = lookupDatasourceIdsJson; }
    public String getRequestSnapshotJson() { return requestSnapshotJson; }
    public void setRequestSnapshotJson(String requestSnapshotJson) { this.requestSnapshotJson = requestSnapshotJson; }
    public String getCoreLogicSummaryJson() { return coreLogicSummaryJson; }
    public void setCoreLogicSummaryJson(String coreLogicSummaryJson) { this.coreLogicSummaryJson = coreLogicSummaryJson; }
    public String getGroovyScript() { return groovyScript; }
    public void setGroovyScript(String groovyScript) { this.groovyScript = groovyScript; }
    public String getPythonScript() { return pythonScript; }
    public void setPythonScript(String pythonScript) { this.pythonScript = pythonScript; }
    public String getValidationResultJson() { return validationResultJson; }
    public void setValidationResultJson(String validationResultJson) { this.validationResultJson = validationResultJson; }
    public Long getOptVersion() { return optVersion; }
    public void setOptVersion(Long optVersion) { this.optVersion = optVersion; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }

    public Long getEnvironmentId() { return environmentId; }
    public void setEnvironmentId(Long value) { this.environmentId = value; }
    public Long getSinkDatasourceId() { return sinkDatasourceId; }
    public void setSinkDatasourceId(Long value) { this.sinkDatasourceId = value; }
    public String getTemplateDigest() { return templateDigest; }
    public void setTemplateDigest(String value) { this.templateDigest = value; }
    public String getScriptOrigin() { return scriptOrigin; }
    public void setScriptOrigin(String value) { this.scriptOrigin = value; }
}
