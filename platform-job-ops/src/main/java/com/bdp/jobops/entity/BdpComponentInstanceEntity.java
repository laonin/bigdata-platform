package com.bdp.jobops.entity;

import jakarta.persistence.*;
import java.time.Instant;

/**
 * Managed big data component instance stored in bdp_component_instance.
 */
@Entity
@Table(name = "bdp_component_instance")
public class BdpComponentInstanceEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "instance_code", nullable = false, unique = true, length = 64)
    private String instanceCode;

    @Column(name = "component_type", nullable = false, length = 32)
    private String componentType;

    @Column(name = "display_name", nullable = false, length = 128)
    private String displayName;

    @Column(name = "version", length = 32)
    private String version;

    @Column(name = "endpoint_config", nullable = false, columnDefinition = "TEXT")
    private String endpointConfig;

    @Column(name = "status", nullable = false, length = 32)
    private String status = "UNKNOWN";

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
        if (this.status == null) {
            this.status = "UNKNOWN";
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

    public String getInstanceCode() {
        return instanceCode;
    }

    public void setInstanceCode(String instanceCode) {
        this.instanceCode = instanceCode;
    }

    public String getComponentType() {
        return componentType;
    }

    public void setComponentType(String componentType) {
        this.componentType = componentType;
    }

    public String getDisplayName() {
        return displayName;
    }

    public void setDisplayName(String displayName) {
        this.displayName = displayName;
    }

    public String getVersion() {
        return version;
    }

    public void setVersion(String version) {
        this.version = version;
    }

    public String getEndpointConfig() {
        return endpointConfig;
    }

    public void setEndpointConfig(String endpointConfig) {
        this.endpointConfig = endpointConfig;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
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
