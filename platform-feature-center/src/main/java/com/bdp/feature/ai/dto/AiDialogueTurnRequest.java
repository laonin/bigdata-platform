package com.bdp.feature.ai.dto;

public class AiDialogueTurnRequest extends com.bdp.feature.dto.EnvironmentRequest {
    private Long sinkDatasourceId;

    // Optional for older clients. A retry must refer to the same conversation prefix.
    private Integer expectedTurnCount;
    public Integer getExpectedTurnCount() { return expectedTurnCount; }
    public void setExpectedTurnCount(Integer value) { expectedTurnCount = value; }

    // One request only. Never persisted on a session or copied into model messages.
    public record ModelConsent(boolean confirmed, Long environmentId, Long optVersion, String providerId,
                               String modelName, String destination, String sessionId, Integer turnCount,
                               Long datasourceId, Long sinkDatasourceId, Long jobId,
                               Integer datasourceVersion, Integer sinkDatasourceVersion,
                               Long lookupDatasourceId, Integer lookupDatasourceVersion) {
        public ModelConsent(boolean confirmed, Long environmentId, Long optVersion, String providerId,
                            String modelName, String destination, String sessionId, Integer turnCount,
                            Long datasourceId, Long sinkDatasourceId, Long jobId) {
            this(confirmed, environmentId, optVersion, providerId, modelName, destination,
                    sessionId, turnCount, datasourceId, sinkDatasourceId, jobId, null, null, null, null);
        }
    }
    private ModelConsent modelConsent;
    public ModelConsent getModelConsent() { return modelConsent; }
    public void setModelConsent(ModelConsent value) { modelConsent = value; }

    private boolean rulesOnly;
    public boolean isRulesOnly() { return rulesOnly; }
    public void setRulesOnly(boolean rulesOnly) { this.rulesOnly = rulesOnly; }

    private String bucketOfferId;
    public String getBucketOfferId() { return bucketOfferId; }
    public void setBucketOfferId(String id) { bucketOfferId = id; }

    private String message;
    private Long datasourceId;
    private Long jobId;
    private String storageType;
    private String targetTable;
    private String locale;

    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }
    public Long getDatasourceId() { return datasourceId; }
    public void setDatasourceId(Long datasourceId) { this.datasourceId = datasourceId; }
    public Long getJobId() { return jobId; }
    public void setJobId(Long jobId) { this.jobId = jobId; }
    public String getStorageType() { return storageType; }
    public void setStorageType(String storageType) { this.storageType = storageType; }
    public String getTargetTable() { return targetTable; }
    public void setTargetTable(String targetTable) { this.targetTable = targetTable; }
    public String getLocale() { return locale; }
    public void setLocale(String locale) { this.locale = locale; }

    public Long getSinkDatasourceId() { return sinkDatasourceId; }
    public void setSinkDatasourceId(Long value) { this.sinkDatasourceId = value; }
}
