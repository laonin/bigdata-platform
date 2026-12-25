package com.bdp.cluster.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * Global physical storage coordinate lock persisted in {@code bdp_storage_coordinate_lock}.
 * <p>
 * Prevents two distinct logical environments from claiming the same verified physical
 * {@code (storageCategory, physicalClusterId, namespaceOrDb, tableOrTopic)} coordinate.
 */
@Entity
@Table(name = "bdp_storage_coordinate_lock")
public class BdpStorageCoordinateLockEntity {

    @Id
    @Column(name = "coordinate_key", nullable = false, length = 640)
    private String coordinateKey;

    @Column(name = "environment_id", nullable = false)
    private Long environmentId;

    @Column(name = "cluster_id", nullable = false)
    private Long clusterId;

    @Column(name = "datasource_id", nullable = false)
    private Long datasourceId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    public BdpStorageCoordinateLockEntity() {
    }

    public BdpStorageCoordinateLockEntity(String coordinateKey,
                                          Long environmentId,
                                          Long clusterId,
                                          Long datasourceId) {
        this.coordinateKey = coordinateKey;
        this.environmentId = environmentId;
        this.clusterId = clusterId;
        this.datasourceId = datasourceId;
    }

    @PrePersist
    public void prePersist() {
        Instant now = Instant.now();
        if (this.createdAt == null) {
            this.createdAt = now;
        }
        this.updatedAt = now;
    }

    @PreUpdate
    public void preUpdate() {
        this.updatedAt = Instant.now();
    }

    public String getCoordinateKey() {
        return coordinateKey;
    }

    public void setCoordinateKey(String coordinateKey) {
        this.coordinateKey = coordinateKey;
    }

    public Long getEnvironmentId() {
        return environmentId;
    }

    public void setEnvironmentId(Long environmentId) {
        this.environmentId = environmentId;
    }

    public Long getClusterId() {
        return clusterId;
    }

    public void setClusterId(Long clusterId) {
        this.clusterId = clusterId;
    }

    public Long getDatasourceId() {
        return datasourceId;
    }

    public void setDatasourceId(Long datasourceId) {
        this.datasourceId = datasourceId;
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
