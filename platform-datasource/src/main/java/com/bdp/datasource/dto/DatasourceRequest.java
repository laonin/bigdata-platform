package com.bdp.datasource.dto;

import com.bdp.common.domain.DatasourceType;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Request payload for registering or updating a multi-environment shared platform data source asset.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class DatasourceRequest {
    private Integer expectedVersion;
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
    private Map<String, Object> secretConfig;
    private Map<String, Object> schemaMetadata = new LinkedHashMap<>();
    private List<String> candidateDimensions = new ArrayList<>();
    private Map<String, Object> storageBinding = new LinkedHashMap<>();
    private String status;
    private boolean verifyConnectivity = true;

    public Integer getExpectedVersion() {
        return expectedVersion;
    }

    public void setExpectedVersion(Integer expectedVersion) {
        this.expectedVersion = expectedVersion;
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
        this.secretConfig = secretConfig == null ? null : new LinkedHashMap<>(secretConfig);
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

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public boolean isVerifyConnectivity() {
        return verifyConnectivity;
    }

    public void setVerifyConnectivity(boolean verifyConnectivity) {
        this.verifyConnectivity = verifyConnectivity;
    }
}
