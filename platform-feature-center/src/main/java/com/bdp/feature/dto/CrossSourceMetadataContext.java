package com.bdp.feature.dto;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Aggregated cross-source metadata recalled for AI feature authoring (Task 2.1):
 * Kafka stream schemas + candidate dimensions + Doris offline tables + registered HBASE_LOOKUP tables.
 */
public class CrossSourceMetadataContext {
    private List<KafkaSourceSchema> kafkaSources = new ArrayList<>();
    private List<DorisTableSchema> dorisSources = new ArrayList<>();
    private List<HBaseLookupSchema> hbaseLookups = new ArrayList<>();
    private Map<String, List<String>> approvedTargetTables = new LinkedHashMap<>();
    private List<String> matchedHints = new ArrayList<>();

    public static class KafkaSourceSchema {
        private Long datasourceId;
        private String datasourceCode;
        private String datasourceName;
        private String eventFormat;
        private String discriminatorField;
        private List<String> candidateDimensions = new ArrayList<>();
        private Map<String, Object> tableSchemas = new LinkedHashMap<>();
        private Map<String, Object> storageBinding = new LinkedHashMap<>();
        private int version;

        public Long getDatasourceId() { return datasourceId; }
        public void setDatasourceId(Long datasourceId) { this.datasourceId = datasourceId; }
        public String getDatasourceCode() { return datasourceCode; }
        public void setDatasourceCode(String datasourceCode) { this.datasourceCode = datasourceCode; }
        public String getDatasourceName() { return datasourceName; }
        public void setDatasourceName(String datasourceName) { this.datasourceName = datasourceName; }
        public String getEventFormat() { return eventFormat; }
        public void setEventFormat(String eventFormat) { this.eventFormat = eventFormat; }
        public String getDiscriminatorField() { return discriminatorField; }
        public void setDiscriminatorField(String discriminatorField) { this.discriminatorField = discriminatorField; }
        public List<String> getCandidateDimensions() { return candidateDimensions; }
        public void setCandidateDimensions(List<String> candidateDimensions) { this.candidateDimensions = candidateDimensions; }
        public Map<String, Object> getTableSchemas() { return tableSchemas; }
        public void setTableSchemas(Map<String, Object> tableSchemas) { this.tableSchemas = tableSchemas; }
        public Map<String, Object> getStorageBinding() { return storageBinding; }
        public void setStorageBinding(Map<String, Object> storageBinding) { this.storageBinding = storageBinding; }
        public int getVersion() { return version; }
        public void setVersion(int version) { this.version = version; }
    }

    public static class DorisTableSchema {
        private Long datasourceId;
        private String datasourceCode;
        private String database;
        private String tableName;
        private Map<String, Object> columns = new LinkedHashMap<>();

        public Long getDatasourceId() { return datasourceId; }
        public void setDatasourceId(Long datasourceId) { this.datasourceId = datasourceId; }
        public String getDatasourceCode() { return datasourceCode; }
        public void setDatasourceCode(String datasourceCode) { this.datasourceCode = datasourceCode; }
        public String getDatabase() { return database; }
        public void setDatabase(String database) { this.database = database; }
        public String getTableName() { return tableName; }
        public void setTableName(String tableName) { this.tableName = tableName; }
        public Map<String, Object> getColumns() { return columns; }
        public void setColumns(Map<String, Object> columns) { this.columns = columns; }
    }

    public static class HBaseLookupSchema {
        private String offlineTable;
        public String getOfflineTable() { return offlineTable; }
        public void setOfflineTable(String value) { offlineTable = value; }
        private Long datasourceId;
        private String datasourceCode;
        private String tableName;
        private String rowKeyRule;
        private String columnFamily;
        private List<String> qualifiers = new ArrayList<>();
        private int cacheTtlSeconds;
        private int version;

        public Long getDatasourceId() { return datasourceId; }
        public void setDatasourceId(Long datasourceId) { this.datasourceId = datasourceId; }
        public String getDatasourceCode() { return datasourceCode; }
        public void setDatasourceCode(String datasourceCode) { this.datasourceCode = datasourceCode; }
        public String getTableName() { return tableName; }
        public void setTableName(String tableName) { this.tableName = tableName; }
        public String getRowKeyRule() { return rowKeyRule; }
        public void setRowKeyRule(String rowKeyRule) { this.rowKeyRule = rowKeyRule; }
        public String getColumnFamily() { return columnFamily; }
        public void setColumnFamily(String columnFamily) { this.columnFamily = columnFamily; }
        public List<String> getQualifiers() { return qualifiers; }
        public void setQualifiers(List<String> qualifiers) { this.qualifiers = qualifiers; }
        public int getCacheTtlSeconds() { return cacheTtlSeconds; }
        public void setCacheTtlSeconds(int cacheTtlSeconds) { this.cacheTtlSeconds = cacheTtlSeconds; }
        public int getVersion() { return version; }
        public void setVersion(int version) { this.version = version; }
    }

    public List<KafkaSourceSchema> getKafkaSources() { return kafkaSources; }
    public void setKafkaSources(List<KafkaSourceSchema> kafkaSources) { this.kafkaSources = kafkaSources; }
    public List<DorisTableSchema> getDorisSources() { return dorisSources; }
    public void setDorisSources(List<DorisTableSchema> dorisSources) { this.dorisSources = dorisSources; }
    public List<HBaseLookupSchema> getHbaseLookups() { return hbaseLookups; }
    public void setHbaseLookups(List<HBaseLookupSchema> hbaseLookups) { this.hbaseLookups = hbaseLookups; }
    public Map<String, List<String>> getApprovedTargetTables() { return approvedTargetTables; }
    public void setApprovedTargetTables(Map<String, List<String>> approvedTargetTables) { this.approvedTargetTables = approvedTargetTables; }
    public List<String> getMatchedHints() { return matchedHints; }
    public void setMatchedHints(List<String> matchedHints) { this.matchedHints = matchedHints; }
}
