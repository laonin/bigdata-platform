package com.bdp.datasource.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * Multi-environment shared platform data source asset persisted in {@code bdp_datasource}.
 * <p>
 * Uniqueness is enforced at the database level via {@code uk_bdp_env_datasource_code (environment_id, datasource_code)}.
 */
@Entity
@Table(name = "bdp_datasource")
public class BdpDatasourceEntity {

    public static final String STATUS_PENDING_VERIFICATION = "PENDING_VERIFICATION";
    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STATUS_DISABLED = "DISABLED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "environment_id", nullable = false)
    private Long environmentId;

    @Column(name = "cluster_id")
    private Long clusterId;

    @Column(name = "datasource_code", nullable = false, length = 64)
    private String datasourceCode;

    @Column(name = "datasource_name", nullable = false, length = 128)
    private String datasourceName;

    @Column(name = "datasource_type", nullable = false, length = 32)
    private String datasourceType;

    @Column(name = "event_format", length = 32)
    private String eventFormat;

    @Column(name = "discriminator_field", length = 64)
    private String discriminatorField;

    @Column(name = "connection_config", nullable = false, columnDefinition = "TEXT")
    private String connectionConfig;

    @Column(name = "secret_config", columnDefinition = "TEXT")
    private String secretConfig;

    @Column(name = "table_name", length = 257)
    private String tableName;

    @Column(name = "schema_metadata", columnDefinition = "TEXT")
    private String schemaMetadata;

    @Column(name = "candidate_dimensions", columnDefinition = "TEXT")
    private String candidateDimensions;

    @Column(name = "storage_binding_json", columnDefinition = "TEXT")
    private String storageBindingJson;

    @Column(name = "physical_verified", nullable = false, columnDefinition = "TINYINT(1)")
    private boolean physicalVerified = false;

    @Column(name = "version", nullable = false)
    private Integer version = 1;

    @Column(name = "status", nullable = false, length = 32)
    private String status = STATUS_PENDING_VERIFICATION;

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
        if (this.version == null) {
            this.version = 1;
        }
        if (this.status == null || this.status.isBlank()) {
            this.status = STATUS_PENDING_VERIFICATION;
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

    public Long getClusterId() {
        return clusterId;
    }

    public void setClusterId(Long clusterId) {
        this.clusterId = clusterId;
    }

    public String getDatasourceCode() {
        return datasourceCode;
    }

    public void setDatasourceCode(String datasourceCode) {
        this.datasourceCode = datasourceCode;
    }

    public String getDatasourceName() {
        return datasourceName;
    }

    public void setDatasourceName(String datasourceName) {
        this.datasourceName = datasourceName;
    }

    public String getDatasourceType() {
        return datasourceType;
    }

    public void setDatasourceType(String datasourceType) {
        this.datasourceType = datasourceType;
    }

    public String getEventFormat() {
        return eventFormat;
    }

    public void setEventFormat(String eventFormat) {
        this.eventFormat = eventFormat;
    }

    public String getDiscriminatorField() {
        return discriminatorField;
    }

    public void setDiscriminatorField(String discriminatorField) {
        this.discriminatorField = discriminatorField;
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

    public String getTableName() {
        return tableName;
    }

    public void setTableName(String tableName) {
        this.tableName = tableName;
    }

    public String getSchemaMetadata() {
        return schemaMetadata;
    }

    public void setSchemaMetadata(String schemaMetadata) {
        this.schemaMetadata = schemaMetadata;
    }

    public String getCandidateDimensions() {
        return candidateDimensions;
    }

    public void setCandidateDimensions(String candidateDimensions) {
        this.candidateDimensions = candidateDimensions;
    }

    public String getStorageBindingJson() {
        return storageBindingJson;
    }

    public void setStorageBindingJson(String storageBindingJson) {
        this.storageBindingJson = storageBindingJson;
    }

    public boolean isPhysicalVerified() {
        return physicalVerified;
    }

    public void setPhysicalVerified(boolean physicalVerified) {
        this.physicalVerified = physicalVerified;
    }

    public Integer getVersion() {
        return version;
    }

    public void setVersion(Integer version) {
        this.version = version;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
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
