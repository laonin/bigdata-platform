package com.bdp.jobops.entity;
import jakarta.persistence.*;
import java.time.Instant;
@Entity
@Table(name="bdp_job_submission_attempt", uniqueConstraints=@UniqueConstraint(name="uk_bdp_attempt_idemp", columnNames="idempotency_key"))
public class BdpJobSubmissionAttemptEntity {
    @Column(name = "source_bindings_json", columnDefinition = "TEXT", updatable = false)
    private String sourceBindingsJson;
    public String getSourceBindingsJson() { return sourceBindingsJson; }
    public void setSourceBindingsJson(String value) { sourceBindingsJson = value; }

    @Column(name = "highest_checkpoint_id")
    private Long highestCheckpointId;
    public Long getHighestCheckpointId() { return highestCheckpointId; }
    public void setHighestCheckpointId(Long value) { highestCheckpointId = value; }

    @Id @GeneratedValue(strategy=GenerationType.IDENTITY)
    private Long id;
    public Long getId() {return id;}
    public void setId(Long id) {this.id=id;}
    @Column(name="environment_id", nullable=false)
    private Long environmentId;
    public Long getEnvironmentId() {return environmentId;}
    public void setEnvironmentId(Long value) {this.environmentId=value;}
    @Column(name="job_id")
    private Long jobId;
    public Long getJobId() {return jobId;}
    public void setJobId(Long value) {this.jobId=value;}
    @Column(name="cluster_id")
    private Long clusterId;
    public Long getClusterId() {return clusterId;}
    public void setClusterId(Long value) {this.clusterId=value;}
    @Column(name="attempt_no", nullable=false)
    private Integer attemptNo = 1;
    public Integer getAttemptNo() {return attemptNo;}
    public void setAttemptNo(Integer value) {this.attemptNo=value;}
    @Column(name="parallelism", nullable=false)
    private Integer parallelism = 1;
    public Integer getParallelism() {return parallelism;}
    public void setParallelism(Integer value) {this.parallelism=value;}
    @Column(name="submission_mode", length=64, nullable=false)
    private String submissionMode;
    public String getSubmissionMode() {return submissionMode;}
    public void setSubmissionMode(String value) {this.submissionMode=value;}
    @Column(name="idempotency_key", length=144, nullable=false)
    private String idempotencyKey;
    public String getIdempotencyKey() {return idempotencyKey;}
    public void setIdempotencyKey(String value) {this.idempotencyKey=value;}
    @Column(name="correlation_id", length=144, nullable=false)
    private String correlationId;
    public String getCorrelationId() {return correlationId;}
    public void setCorrelationId(String value) {this.correlationId=value;}
    @Column(name="flink_job_id", length=128, nullable=true)
    private String flinkJobId;
    public String getFlinkJobId() {return flinkJobId;}
    public void setFlinkJobId(String value) {this.flinkJobId=value;}
    @Column(name="external_app_id", length=128, nullable=true)
    private String externalAppId;
    public String getExternalAppId() {return externalAppId;}
    public void setExternalAppId(String value) {this.externalAppId=value;}
    @Column(name="resolved_rest_url", length=256, nullable=true)
    private String resolvedRestUrl;
    public String getResolvedRestUrl() {return resolvedRestUrl;}
    public void setResolvedRestUrl(String value) {this.resolvedRestUrl=value;}
    @Column(name="status", length=32, nullable=false)
    private String status;
    public String getStatus() {return status;}
    public void setStatus(String value) {this.status=value;}
    @Column(name="submitted_by", length=64, nullable=true)
    private String submittedBy;
    public String getSubmittedBy() {return submittedBy;}
    public void setSubmittedBy(String value) {this.submittedBy=value;}
    @Column(name="end_offsets_json", columnDefinition="TEXT")
    private String endOffsetsJson;
    public String getEndOffsetsJson() {return endOffsetsJson;}
    public void setEndOffsetsJson(String value) {this.endOffsetsJson=value;}
    @Column(name="error_message", columnDefinition="TEXT")
    private String errorMessage;
    public String getErrorMessage() {return errorMessage;}
    public void setErrorMessage(String value) {this.errorMessage=value;}
    @Column(name="cutover_ts")
    private Long cutoverTs;
    public Long getCutoverTs() {return cutoverTs;}
    public void setCutoverTs(Long value) {this.cutoverTs=value;}
    @Column(name="offline_watermark_ms")
    private Long offlineWatermarkMs;
    public Long getOfflineWatermarkMs() { return offlineWatermarkMs; }
    public void setOfflineWatermarkMs(Long value) { this.offlineWatermarkMs = value; }
    @Column(name="max_window_lookback_ms")
    private Long maxWindowLookbackMs;
    public Long getMaxWindowLookbackMs() { return maxWindowLookbackMs; }
    public void setMaxWindowLookbackMs(Long value) { this.maxWindowLookbackMs = value; }
    @Column(name="replay_start_timestamp_ms")
    private Long replayStartTimestampMs;
    public Long getReplayStartTimestampMs() { return replayStartTimestampMs; }
    public void setReplayStartTimestampMs(Long value) { this.replayStartTimestampMs = value; }
    @Column(name="max_out_of_orderness_ms")
    private Long maxOutOfOrdernessMs;
    public Long getMaxOutOfOrdernessMs() {return maxOutOfOrdernessMs;}
    public void setMaxOutOfOrdernessMs(Long value) {this.maxOutOfOrdernessMs=value;}
    @Column(name="post_catchup_checkpoint_id")
    private Long postCatchupCheckpointId;
    public Long getPostCatchupCheckpointId() {return postCatchupCheckpointId;}
    public void setPostCatchupCheckpointId(Long value) {this.postCatchupCheckpointId=value;}
    @Column(name="catchup_completed", nullable=false, columnDefinition="TINYINT(1)")
    private boolean catchupCompleted = false;
    public boolean isCatchupCompleted() {return catchupCompleted;}
    public boolean getCatchupCompleted() {return catchupCompleted;}
    public void setCatchupCompleted(boolean value) {this.catchupCompleted=value;}
    @Column(name="started_at", nullable=false)
    private Instant startedAt = Instant.now();
    public Instant getStartedAt() {return startedAt;}
    public void setStartedAt(Instant value) {this.startedAt=value;}
    @Column(name="ended_at")
    private Instant endedAt;
    public Instant getEndedAt() {return endedAt;}
    public void setEndedAt(Instant value) {this.endedAt=value;}
    @Column(name="updated_at", nullable=false)
    private Instant updatedAt = Instant.now();
    public Instant getUpdatedAt() {return updatedAt;}
    public void setUpdatedAt(Instant value) {this.updatedAt=value;}
}
