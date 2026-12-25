package com.bdp.cluster.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public class EnvironmentRequest {
    private String envCode;
    private String envName;
    private String description;

    @JsonAlias({"isDefault", "default"})
    private Boolean defaultEnv;

    private String status;
    private Long optVersion;

    public String getEnvCode() {
        return envCode;
    }

    public void setEnvCode(String envCode) {
        this.envCode = envCode;
    }

    public String getEnvName() {
        return envName;
    }

    public void setEnvName(String envName) {
        this.envName = envName;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public Boolean getDefaultEnv() {
        return defaultEnv;
    }

    public void setDefaultEnv(Boolean defaultEnv) {
        this.defaultEnv = defaultEnv;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public Long getOptVersion() {
        return optVersion;
    }

    public void setOptVersion(Long optVersion) {
        this.optVersion = optVersion;
    }
}
