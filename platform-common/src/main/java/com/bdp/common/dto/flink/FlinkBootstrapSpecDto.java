package com.bdp.common.dto.flink;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Cold-start bootstrap contract fetched by Flink {@code main()} using a revocable per-attempt token.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class FlinkBootstrapSpecDto implements Serializable {
    private static final long serialVersionUID = 1L;

    private long attemptId;
    private long jobId;
    private String flinkJobName;
    private String environmentCode;
    private String kafkaClusterCode;
    private int kafkaConfigVersion;
    private Map<String, String> kafkaClientProperties = new LinkedHashMap<>();
    private List<TopicSourceBindingDto> topicBindings = new ArrayList<>();
    private Long cutoverTs;
    private Long offlineWatermarkMs;
    private long maxOutOfOrdernessMs;
    private long maxWindowLookbackMs;
    private Long replayStartTimestampMs;
    private Map<String, Long> endOffsetsAtLaunch = new LinkedHashMap<>();
    private boolean retentionInsufficient;
    private int maxMetadataStaleSeconds;
    private long pollIntervalMs;

    public FlinkBootstrapSpecDto() {
    }

    public long getAttemptId() {
        return attemptId;
    }

    public void setAttemptId(long attemptId) {
        this.attemptId = attemptId;
    }

    public long getJobId() {
        return jobId;
    }

    public void setJobId(long jobId) {
        this.jobId = jobId;
    }

    public String getFlinkJobName() {
        return flinkJobName;
    }

    public void setFlinkJobName(String flinkJobName) {
        this.flinkJobName = flinkJobName;
    }

    public String getEnvironmentCode() {
        return environmentCode;
    }

    public void setEnvironmentCode(String environmentCode) {
        this.environmentCode = environmentCode;
    }

    public String getKafkaClusterCode() {
        return kafkaClusterCode;
    }

    public void setKafkaClusterCode(String kafkaClusterCode) {
        this.kafkaClusterCode = kafkaClusterCode;
    }

    public int getKafkaConfigVersion() {
        return kafkaConfigVersion;
    }

    public void setKafkaConfigVersion(int kafkaConfigVersion) {
        this.kafkaConfigVersion = kafkaConfigVersion;
    }

    public Map<String, String> getKafkaClientProperties() {
        return kafkaClientProperties;
    }

    public void setKafkaClientProperties(Map<String, String> kafkaClientProperties) {
        this.kafkaClientProperties = kafkaClientProperties == null
                ? new LinkedHashMap<>()
                : new LinkedHashMap<>(kafkaClientProperties);
    }

    public List<TopicSourceBindingDto> getTopicBindings() {
        return topicBindings;
    }

    public void setTopicBindings(List<TopicSourceBindingDto> topicBindings) {
        this.topicBindings = topicBindings == null
                ? new ArrayList<>()
                : new ArrayList<>(topicBindings);
    }

    public Long getOfflineWatermarkMs() {
        return offlineWatermarkMs;
    }

    public void setOfflineWatermarkMs(Long offlineWatermarkMs) {
        this.offlineWatermarkMs = offlineWatermarkMs;
    }

    public Long getCutoverTs() {
        return cutoverTs;
    }

    public void setCutoverTs(Long cutoverTs) {
        this.cutoverTs = cutoverTs;
    }

    public long getMaxOutOfOrdernessMs() {
        return maxOutOfOrdernessMs;
    }

    public void setMaxOutOfOrdernessMs(long maxOutOfOrdernessMs) {
        this.maxOutOfOrdernessMs = maxOutOfOrdernessMs;
    }

    public long getMaxWindowLookbackMs() {
        return maxWindowLookbackMs;
    }

    public void setMaxWindowLookbackMs(long maxWindowLookbackMs) {
        this.maxWindowLookbackMs = maxWindowLookbackMs;
    }

    public Long getReplayStartTimestampMs() {
        return replayStartTimestampMs;
    }

    public void setReplayStartTimestampMs(Long replayStartTimestampMs) {
        this.replayStartTimestampMs = replayStartTimestampMs;
    }

    public Map<String, Long> getEndOffsetsAtLaunch() {
        return endOffsetsAtLaunch;
    }

    public void setEndOffsetsAtLaunch(Map<String, Long> endOffsetsAtLaunch) {
        this.endOffsetsAtLaunch = endOffsetsAtLaunch == null
                ? new LinkedHashMap<>()
                : new LinkedHashMap<>(endOffsetsAtLaunch);
    }

    public boolean isRetentionInsufficient() {
        return retentionInsufficient;
    }

    public void setRetentionInsufficient(boolean retentionInsufficient) {
        this.retentionInsufficient = retentionInsufficient;
    }

    public int getMaxMetadataStaleSeconds() {
        return maxMetadataStaleSeconds;
    }

    public void setMaxMetadataStaleSeconds(int maxMetadataStaleSeconds) {
        this.maxMetadataStaleSeconds = maxMetadataStaleSeconds;
    }

    public long getPollIntervalMs() {
        return pollIntervalMs;
    }

    public void setPollIntervalMs(long pollIntervalMs) {
        this.pollIntervalMs = pollIntervalMs;
    }

    @Override
    public String toString() {
        return "FlinkBootstrapSpecDto{" +
                "attemptId=" + attemptId +
                ", jobId=" + jobId +
                ", flinkJobName='" + flinkJobName + '\'' +
                ", environmentCode='" + environmentCode + '\'' +
                ", kafkaClusterCode='" + kafkaClusterCode + '\'' +
                ", kafkaConfigVersion=" + kafkaConfigVersion +
                ", kafkaClientProperties=" + redactKafkaProperties(kafkaClientProperties) +
                ", topicBindings=" + topicBindings +
                ", cutoverTs=" + cutoverTs +
                ", maxOutOfOrdernessMs=" + maxOutOfOrdernessMs +
                ", maxWindowLookbackMs=" + maxWindowLookbackMs +
                ", replayStartTimestampMs=" + replayStartTimestampMs +
                ", endOffsetsAtLaunch=" + endOffsetsAtLaunch +
                ", maxMetadataStaleSeconds=" + maxMetadataStaleSeconds +
                ", pollIntervalMs=" + pollIntervalMs +
                '}';
    }

    private static Map<String, String> redactKafkaProperties(Map<String, String> props) {
        if (props == null || props.isEmpty()) {
            return Map.of();
        }
        Map<String, String> safe = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : props.entrySet()) {
            String key = entry.getKey();
            if (isSensitivePropertyKey(key)) {
                safe.put(key, "******");
            } else {
                safe.put(key, entry.getValue());
            }
        }
        return safe;
    }

    private static boolean isSensitivePropertyKey(String key) {
        if (key == null) {
            return false;
        }
        String lower = key.toLowerCase(Locale.ROOT);
        return lower.contains("jaas")
                || lower.contains("password")
                || lower.contains("secret")
                || lower.contains("key")
                || lower.contains("certificate")
                || lower.contains("truststore")
                || lower.contains("keystore")
                || lower.contains("token")
                || lower.contains("credential");
    }
}
