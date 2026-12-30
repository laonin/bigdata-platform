package com.bdp.datasource.dto;

import com.bdp.common.domain.DatasourceType;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Public response DTO representing a registered shared data source asset in {@code bdp_datasource}.
 * <p>
 * {@code secretConfig} ALWAYS contains masked {@code "******"} placeholders only — never plaintext
 * or raw AES-GCM ciphertext, and {@code connectionConfig} is scrubbed of any legacy secret keys.
 */
public class DatasourceResponse {
    public enum CatalogIssue { DORIS_USERNAME_REQUIRED }

    private CatalogIssue catalogIssue;
    private Long id;
    private Long environmentId;
    private String environmentCode;
    private Long clusterId;
    private String clusterCode;
    private String datasourceCode;
    private String datasourceName;
    private DatasourceType datasourceType;
    private String eventFormat;
    private String discriminatorField;
    private String tableName;
    private Map<String, Object> connectionConfig = new LinkedHashMap<>();
    private Map<String, Object> secretConfig = new LinkedHashMap<>();
    private Set<String> secretKeys = new LinkedHashSet<>();
    private Map<String, Object> schemaMetadata = new LinkedHashMap<>();
    private List<String> candidateDimensions = new ArrayList<>();
    private Map<String, Object> storageBinding = new LinkedHashMap<>();
    private boolean physicalVerified;
    private int version;
    private String status;
    private Instant createdAt;
    private Instant updatedAt;

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public CatalogIssue getCatalogIssue() {
        return catalogIssue;
    }

    public void setCatalogIssue(CatalogIssue catalogIssue) {
        this.catalogIssue = catalogIssue;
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

    public String getEnvironmentCode() {
        return environmentCode;
    }

    public void setEnvironmentCode(String environmentCode) {
        this.environmentCode = environmentCode;
    }

    public Long getClusterId() {
        return clusterId;
    }

    public void setClusterId(Long clusterId) {
        this.clusterId = clusterId;
    }

    public String getClusterCode() {
        return clusterCode;
    }

    public void setClusterCode(String clusterCode) {
        this.clusterCode = clusterCode;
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

    public DatasourceType getDatasourceType() {
        return datasourceType;
    }

    public void setDatasourceType(DatasourceType datasourceType) {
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

    public String getTableName() {
        return tableName;
    }

    public void setTableName(String tableName) {
        this.tableName = tableName;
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

    public Map<String, Object> getSchemaMetadata() {
        return schemaMetadata;
    }

    public void setSchemaMetadata(Map<String, Object> schemaMetadata) {
        this.schemaMetadata = schemaMetadata == null ? new LinkedHashMap<>() : new LinkedHashMap<>(schemaMetadata);
    }

    public List<String> getCandidateDimensions() {
        return candidateDimensions;
    }

    public void setCandidateDimensions(List<String> candidateDimensions) {
        this.candidateDimensions = candidateDimensions == null ? new ArrayList<>() : new ArrayList<>(candidateDimensions);
    }

    public Map<String, Object> getStorageBinding() {
        return storageBinding;
    }

    public void setStorageBinding(Map<String, Object> storageBinding) {
        this.storageBinding = storageBinding == null ? new LinkedHashMap<>() : new LinkedHashMap<>(storageBinding);
    }

    public boolean isPhysicalVerified() {
        return physicalVerified;
    }

    public void setPhysicalVerified(boolean physicalVerified) {
        this.physicalVerified = physicalVerified;
    }

    public int getVersion() {
        return version;
    }

    public void setVersion(int version) {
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
