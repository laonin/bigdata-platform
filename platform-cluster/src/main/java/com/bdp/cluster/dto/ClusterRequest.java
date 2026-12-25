package com.bdp.cluster.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.Map;

@JsonIgnoreProperties(ignoreUnknown = true)
public class ClusterRequest {
    private String environmentCode;
    private String clusterCode;
    private String clusterName;
    private String clusterType;
    private String version;
    private String deploymentMode;
    private Map<String, Object> connectionConfig;
    private Map<String, Object> secretConfig;

    @JsonAlias({"isDefault", "default"})
    private Boolean defaultCluster;

    private String status;
    private boolean verifyNow;
    private Long optVersion;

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
        this.connectionConfig = connectionConfig;
    }

    public Map<String, Object> getSecretConfig() {
        return secretConfig;
    }

    public void setSecretConfig(Map<String, Object> secretConfig) {
        this.secretConfig = secretConfig;
    }

    public Boolean getDefaultCluster() {
        return defaultCluster;
    }

    public void setDefaultCluster(Boolean defaultCluster) {
        this.defaultCluster = defaultCluster;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public boolean isVerifyNow() {
        return verifyNow;
    }

    public void setVerifyNow(boolean verifyNow) {
        this.verifyNow = verifyNow;
    }

    public Long getOptVersion() {
        return optVersion;
    }

    public void setOptVersion(Long optVersion) {
        this.optVersion = optVersion;
    }
}
