package com.bdp.common.dto.flink;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.io.Serializable;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Authoritative cluster + table storage specification delivered over authenticated internal workload API
 * to Flink runtime lookup/sink operators.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class ResolvedStorageSpecDto implements Serializable {
    private static final long serialVersionUID = 1L;

    private long datasourceId;
    private String datasourceCode;
    private String datasourceType;
    private String clusterCode;
    private String clusterType;
    private int configVersion;
    private int datasourceVersion;
    private String tableName;
    private Map<String, Object> connectionConfig = new LinkedHashMap<>();
    private Map<String, Object> secretConfig = new LinkedHashMap<>();

    public ResolvedStorageSpecDto() {
    }

    public ResolvedStorageSpecDto(long datasourceId,
                                  String datasourceCode,
                                  String datasourceType,
                                  String clusterCode,
                                  String clusterType,
                                  int configVersion,
                                  String tableName,
                                  Map<String, Object> connectionConfig,
                                  Map<String, Object> secretConfig) {
        this.datasourceId = datasourceId;
        this.datasourceCode = datasourceCode;
        this.datasourceType = datasourceType;
        this.clusterCode = clusterCode;
        this.clusterType = clusterType;
        this.configVersion = configVersion;
        this.tableName = tableName;
        setConnectionConfig(connectionConfig);
        setSecretConfig(secretConfig);
    }

    public long getDatasourceId() {
        return datasourceId;
    }

    public void setDatasourceId(long datasourceId) {
        this.datasourceId = datasourceId;
    }

    public String getDatasourceCode() {
        return datasourceCode;
    }

    public void setDatasourceCode(String datasourceCode) {
        this.datasourceCode = datasourceCode;
    }

    public String getDatasourceType() {
        return datasourceType;
    }

    public void setDatasourceType(String datasourceType) {
        this.datasourceType = datasourceType;
    }

    public String getClusterCode() {
        return clusterCode;
    }

    public void setClusterCode(String clusterCode) {
        this.clusterCode = clusterCode;
    }

    public String getClusterType() {
        return clusterType;
    }

    public void setClusterType(String clusterType) {
        this.clusterType = clusterType;
    }

    public int getDatasourceVersion() {
        return datasourceVersion;
    }

    public void setDatasourceVersion(int datasourceVersion) {
        this.datasourceVersion = datasourceVersion;
    }

    public int getConfigVersion() {
        return configVersion;
    }

    public void setConfigVersion(int configVersion) {
        this.configVersion = configVersion;
    }

    public String getTableName() {
        if (tableName != null && ("HBASE_SINK".equals(datasourceType) || "HBASE_LOOKUP".equals(datasourceType))) {
            Object namespace = connectionConfig == null ? null : connectionConfig.get("namespace");
            return com.bdp.common.domain.HBaseTableName.parse(
                    namespace == null ? null : namespace.toString(), tableName).canonical();
        }
        return tableName;
    }

    public void setTableName(String tableName) {
        this.tableName = tableName;
    }

    public Map<String, Object> getConnectionConfig() {
        return connectionConfig;
    }

    public void setConnectionConfig(Map<String, Object> connectionConfig) {
        this.connectionConfig = connectionConfig == null
                ? new LinkedHashMap<>()
                : new LinkedHashMap<>(connectionConfig);
    }

    public Map<String, Object> getSecretConfig() {
        return secretConfig;
    }

    public void setSecretConfig(Map<String, Object> secretConfig) {
        this.secretConfig = secretConfig == null
                ? new LinkedHashMap<>()
                : new LinkedHashMap<>(secretConfig);
    }

    @Override
    public String toString() {
        return "ResolvedStorageSpecDto{" +
                "datasourceId=" + datasourceId +
                ", datasourceCode='" + datasourceCode + '\'' +
                ", datasourceType='" + datasourceType + '\'' +
                ", clusterCode='" + clusterCode + '\'' +
                ", clusterType='" + clusterType + '\'' +
                ", configVersion=" + configVersion +
                ", tableName='" + tableName + '\'' +
                ", connectionKeys=" + (connectionConfig == null ? "[]" : connectionConfig.keySet()) +
                ", secretConfig=[REDACTED keys=" + (secretConfig == null ? "[]" : secretConfig.keySet()) + "]" +
                '}';
    }
}
