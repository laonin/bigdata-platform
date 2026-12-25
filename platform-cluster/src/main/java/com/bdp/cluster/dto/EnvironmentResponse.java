package com.bdp.cluster.dto;

import java.time.Instant;

public class EnvironmentResponse {
    private Long id;
    private String envCode;
    private String envName;
    private String description;
    private boolean defaultEnv;
    private String status;
    private Long optVersion;
    private Instant createdAt;
    private Instant updatedAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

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

    public boolean isDefaultEnv() {
        return defaultEnv;
    }

    public void setDefaultEnv(boolean defaultEnv) {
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
