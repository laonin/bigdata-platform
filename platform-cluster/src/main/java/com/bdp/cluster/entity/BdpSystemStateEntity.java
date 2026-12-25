package com.bdp.cluster.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * Platform-wide key/value system state record persisted in {@code bdp_system_state}
 * (e.g. {@code UPGRADE_MAINTENANCE_GATE}).
 */
@Entity
@Table(name = "bdp_system_state")
public class BdpSystemStateEntity {

    @Id
    @Column(name = "state_key", nullable = false, length = 64)
    private String stateKey;

    @Column(name = "state_value", nullable = false, length = 256)
    private String stateValue;

    @Column(name = "detail_json", columnDefinition = "TEXT")
    private String detailJson;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    public BdpSystemStateEntity() {
    }

    public BdpSystemStateEntity(String stateKey, String stateValue, String detailJson) {
        this.stateKey = stateKey;
        this.stateValue = stateValue;
        this.detailJson = detailJson;
    }

    @PrePersist
    public void prePersist() {
        this.updatedAt = Instant.now();
    }

    @PreUpdate
    public void preUpdate() {
        this.updatedAt = Instant.now();
    }

    public String getStateKey() {
        return stateKey;
    }

    public void setStateKey(String stateKey) {
        this.stateKey = stateKey;
    }

    public String getStateValue() {
        return stateValue;
    }

    public void setStateValue(String stateValue) {
        this.stateValue = stateValue;
    }

    public String getDetailJson() {
        return detailJson;
    }

    public void setDetailJson(String detailJson) {
        this.detailJson = detailJson;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }
}
