package com.bdp.cluster.dto;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Public management DTO for {@code bdp_cluster}.
 * <p>
 * {@code secretConfig} ALWAYS contains masked {@code "******"} placeholders only — never plaintext
 * or raw AES-GCM ciphertext.
 */
public class ClusterResponse {
    private Long id;
    private Long environmentId;
    private String environmentCode;
    private String clusterCode;
    private String clusterName;
    private String clusterType;
    private String version;
    private String deploymentMode;
    private Map<String, Object> connectionConfig = new LinkedHashMap<>();
    private Map<String, Object> secretConfig = new LinkedHashMap<>();
    private Set<String> secretKeys = new LinkedHashSet<>();
    private String physicalClusterId;
    private boolean defaultCluster;
    private String status;
    private Integer configVersion;
    private Long optVersion;
    private String healthStatus;
    private Map<String, Object> lastHealth;
    private Instant lastCheckedAt;
    private Instant createdAt;
    private Instant updatedAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getEnvironmentId() {
        return environmentId;
    }

    public void setEnvironmentId(Long environmentId) {
        this.environmentId = environmentId;
    }

    public String getEnvironmentCode() {
        return environmentCode;
    }

    public void setEnvironmentCode(String environmentCode) {
        this.environmentCode = environmentCode;
    }

    public String getClusterCode() {
        return clusterCode;
    }

    public void setClusterCode(String clusterCode) {
        this.clusterCode = clusterCode;
    }

    public String getClusterName() {
        return clusterName;
    }

    public void setClusterName(String clusterName) {
        this.clusterName = clusterName;
    }

    public String getClusterType() {
        return clusterType;
    }

    public void setClusterType(String clusterType) {
        this.clusterType = clusterType;
    }

    public String getVersion() {
        return version;
    }

    public void setVersion(String version) {
        this.version = version;
    }

    public String getDeploymentMode() {
        return deploymentMode;
    }

    public void setDeploymentMode(String deploymentMode) {
        this.deploymentMode = deploymentMode;
    }

    public Map<String, Object> getConnectionConfig() {
        return connectionConfig;
    }

    public void setConnectionConfig(Map<String, Object> connectionConfig) {
        this.connectionConfig = connectionConfig == null ? new LinkedHashMap<>() : new LinkedHashMap<>(connectionConfig);
    }

    public Map<String, Object> getSecretConfig() {
        return secretConfig;
    }

    public void setSecretConfig(Map<String, Object> secretConfig) {
        this.secretConfig = secretConfig == null ? new LinkedHashMap<>() : new LinkedHashMap<>(secretConfig);
    }

    public Set<String> getSecretKeys() {
        return secretKeys;
    }

    public void setSecretKeys(Set<String> secretKeys) {
        this.secretKeys = secretKeys == null ? new LinkedHashSet<>() : new LinkedHashSet<>(secretKeys);
    }

    public String getPhysicalClusterId() {
        return physicalClusterId;
    }

    public void setPhysicalClusterId(String physicalClusterId) {
        this.physicalClusterId = physicalClusterId;
    }

    public boolean isDefaultCluster() {
        return defaultCluster;
    }

    public void setDefaultCluster(boolean defaultCluster) {
        this.defaultCluster = defaultCluster;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public Integer getConfigVersion() {
        return configVersion;
    }

    public void setConfigVersion(Integer configVersion) {
        this.configVersion = configVersion;
    }

    public Long getOptVersion() {
        return optVersion;
    }

    public void setOptVersion(Long optVersion) {
        this.optVersion = optVersion;
    }

    public String getHealthStatus() {
        return healthStatus;
    }

    public void setHealthStatus(String healthStatus) {
        this.healthStatus = healthStatus;
    }

    public Map<String, Object> getLastHealth() {
        return lastHealth;
    }

    public void setLastHealth(Map<String, Object> lastHealth) {
        this.lastHealth = lastHealth;
    }

    public Instant getLastCheckedAt() {
        return lastCheckedAt;
    }

    public void setLastCheckedAt(Instant lastCheckedAt) {
        this.lastCheckedAt = lastCheckedAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }
}
