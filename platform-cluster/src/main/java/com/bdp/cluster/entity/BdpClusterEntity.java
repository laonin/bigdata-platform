package com.bdp.cluster.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;

/**
 * Multi-environment managed cluster record persisted in {@code bdp_cluster}.
 */
@Entity
@Table(name = "bdp_cluster")
public class BdpClusterEntity {

    public static final String STATUS_PENDING_VERIFICATION = "PENDING_VERIFICATION";
    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STATUS_DISABLED = "DISABLED";
    public static final String STATUS_FENCED_COLLISION = "FENCED_COLLISION";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "environment_id", nullable = false)
    private Long environmentId;

    @Column(name = "cluster_code", nullable = false, unique = true, length = 64)
    private String clusterCode;

    @Column(name = "cluster_name", nullable = false, length = 128)
    private String clusterName;

    @Column(name = "cluster_type", nullable = false, length = 32)
    private String clusterType;

    @Column(name = "version", length = 32)
    private String version;

    @Column(name = "deployment_mode", length = 64)
    private String deploymentMode;

    @Column(name = "connection_config", nullable = false, columnDefinition = "TEXT")
    private String connectionConfig;

    @Column(name = "secret_config", columnDefinition = "TEXT")
    private String secretConfig;

    @Column(name = "physical_cluster_id", length = 256)
    private String physicalClusterId;

    @Column(name = "is_default", nullable = false, columnDefinition = "TINYINT(1)")
    private boolean defaultCluster;

    @Column(name = "status", nullable = false, length = 32)
    private String status = STATUS_PENDING_VERIFICATION;

    @Column(name = "config_version", nullable = false)
    private Integer configVersion = 1;

    @Version
    @Column(name = "opt_version", nullable = false)
    private Long optVersion = 0L;

    @Column(name = "health_status", nullable = false, length = 32)
    private String healthStatus = "UNKNOWN";

    @Column(name = "last_health_json", columnDefinition = "TEXT")
    private String lastHealthJson;

    @Column(name = "last_checked_at")
    private Instant lastCheckedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    @PrePersist
    public void prePersist() {
        Instant now = Instant.now();
        if (this.createdAt == null) {
            this.createdAt = now;
        }
        this.updatedAt = now;
        if (this.status == null || this.status.isBlank()) {
            this.status = STATUS_PENDING_VERIFICATION;
        }
        if (this.configVersion == null) {
            this.configVersion = 1;
        }
        if (this.optVersion == null) {
            this.optVersion = 0L;
        }
        if (this.healthStatus == null || this.healthStatus.isBlank()) {
            this.healthStatus = "UNKNOWN";
        }
    }

    @PreUpdate
    public void preUpdate() {
        this.updatedAt = Instant.now();
    }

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

    public String getConnectionConfig() {
        return connectionConfig;
    }

    public void setConnectionConfig(String connectionConfig) {
        this.connectionConfig = connectionConfig;
    }

    public String getSecretConfig() {
        return secretConfig;
    }

    public void setSecretConfig(String secretConfig) {
        this.secretConfig = secretConfig;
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

    public String getLastHealthJson() {
        return lastHealthJson;
    }

    public void setLastHealthJson(String lastHealthJson) {
        this.lastHealthJson = lastHealthJson;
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
