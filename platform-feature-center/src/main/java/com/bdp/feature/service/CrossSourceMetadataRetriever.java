package com.bdp.feature.service;

import com.bdp.common.domain.DatasourceType;
import com.bdp.datasource.dto.DatasourceResponse;
import com.bdp.datasource.service.DatasourceService;
import com.bdp.feature.dto.CrossSourceMetadataContext;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * Task 2.1: Cross-source metadata retriever aggregating Kafka schemas, candidate dimension whitelists,
 * Doris offline tables, and registered HBASE_LOOKUP RowKey/ColumnFamily schemas from bdp_datasource.
 */
@Service
public class CrossSourceMetadataRetriever {

    private final DatasourceService datasourceService;

    private final com.bdp.feature.service.FeatureEnvironmentSupport environment;

    public CrossSourceMetadataRetriever(DatasourceService datasourceService,
            com.bdp.feature.service.FeatureEnvironmentSupport environment) {
        this.environment = environment;
        this.datasourceService = datasourceService;
    }

    public CrossSourceMetadataContext retrieve(String prompt, Long preferredDatasourceId, List<Long> explicitLookupIds) {
        if (preferredDatasourceId != null) FeatureBindings.require(datasourceService, environment.id(), preferredDatasourceId, "KAFKA");
        if (explicitLookupIds != null) explicitLookupIds.forEach(id -> FeatureBindings.require(datasourceService, environment.id(), id, "HBASE_LOOKUP"));
        // Discovery may ignore a diagnosed, unrelated asset. Explicit bindings above and
        // execution-time reads stay strict. Never present a degraded entry to a model.
        List<DatasourceResponse> allActive = datasourceService.listCatalog(environment.id(), null).stream()
                .filter(ds -> ds.getCatalogIssue() == null)
                .filter(ds -> "ACTIVE".equalsIgnoreCase(ds.getStatus()) && ds.isPhysicalVerified())
                .toList();

        String normalizedPrompt = prompt == null ? "" : prompt.toLowerCase(Locale.ROOT);
        CrossSourceMetadataContext ctx = new CrossSourceMetadataContext();

        List<DatasourceResponse> kafkaList = new ArrayList<>();
        List<DatasourceResponse> dorisList = new ArrayList<>();
        List<DatasourceResponse> hbaseList = new ArrayList<>();
        Set<String> hbaseSinkTables = new LinkedHashSet<>();
        Set<String> dorisSinkTables = new LinkedHashSet<>();

        for (DatasourceResponse ds : allActive) {
            if (ds.getDatasourceType() == DatasourceType.KAFKA) {
                kafkaList.add(ds);
            } else if (ds.getDatasourceType() == DatasourceType.DORIS || ds.getDatasourceType() == DatasourceType.DORIS_SINK) {
                if (ds.getDatasourceType() == DatasourceType.DORIS) dorisList.add(ds);
                if (ds.getDatasourceType() == DatasourceType.DORIS_SINK && ds.isPhysicalVerified()) {
                    String tbl = ds.getTableName();
                    if (tbl != null) dorisSinkTables.add(tbl);
                }
            } else if (ds.getDatasourceType() == DatasourceType.HBASE_LOOKUP) {
                hbaseList.add(ds);
            } else if (ds.getDatasourceType() == DatasourceType.HBASE_SINK && ds.isPhysicalVerified()) {
                String tbl = ds.getTableName();
                if (tbl != null) hbaseSinkTables.add(tbl);
            }
        }
        ctx.getApprovedTargetTables().put("HBASE", new ArrayList<>(hbaseSinkTables));
        ctx.getApprovedTargetTables().put("DORIS", new ArrayList<>(dorisSinkTables));

        // Prioritize preferred Kafka datasource first, then prompt relevance
        kafkaList.sort(Comparator.comparingInt((DatasourceResponse ds) -> scoreKafka(ds, preferredDatasourceId, normalizedPrompt)).reversed());
        for (DatasourceResponse ds : kafkaList) {
            CrossSourceMetadataContext.KafkaSourceSchema ks = new CrossSourceMetadataContext.KafkaSourceSchema();
            ks.setDatasourceId(ds.getId());
            ks.setDatasourceCode(ds.getDatasourceCode());
            ks.setDatasourceName(ds.getDatasourceName());
            ks.setEventFormat(ds.getEventFormat());
            ks.setDiscriminatorField(ds.getDiscriminatorField());
            ks.setCandidateDimensions(new ArrayList<>(ds.getCandidateDimensions()));
            ks.setTableSchemas(publicSchema(ds.getSchemaMetadata()));
            ks.setVersion(ds.getVersion());
            Object offlineId = ds.getStorageBinding().get("offlineDatasourceId");
            if (offlineId != null && offlineId.toString().matches("[1-9][0-9]{0,17}"))
                ks.setStorageBinding(Map.of("offlineDatasourceId", Long.valueOf(offlineId.toString())));
            ctx.getKafkaSources().add(ks);
        }

        for (DatasourceResponse ds : dorisList) {
            CrossSourceMetadataContext.DorisTableSchema dt = new CrossSourceMetadataContext.DorisTableSchema();
            dt.setDatasourceId(ds.getId());
            dt.setDatasourceCode(ds.getDatasourceCode());
            dt.setDatabase(str(ds.getConnectionConfig().get("database")));
            dt.setTableName(ds.getTableName());
            if (dt.getTableName() == null) {
                dt.setTableName(str(ds.getSchemaMetadata().get("tableName")));
            }
            dt.setColumns(publicSchema(ds.getSchemaMetadata()));
            ctx.getDorisSources().add(dt);
        }

        Set<Long> explicitSet = explicitLookupIds == null ? Set.of() : new HashSet<>(explicitLookupIds);
        hbaseList.sort(Comparator.comparingInt((DatasourceResponse ds) -> scoreHBaseLookup(ds, explicitSet, normalizedPrompt)).reversed());
        for (DatasourceResponse ds : hbaseList) {
            CrossSourceMetadataContext.HBaseLookupSchema hs = new CrossSourceMetadataContext.HBaseLookupSchema();
            hs.setDatasourceId(ds.getId());
            hs.setDatasourceCode(ds.getDatasourceCode());
            var spec = FeatureBindings.require(datasourceService, environment.id(), ds.getId(), "HBASE_LOOKUP");
            hs.setTableName(spec.getTableName());
            hs.setOfflineTable(firstNonBlank(ds.getStorageBinding().get("offlineTable"),
                    ds.getSchemaMetadata().get("offlineDorisTable")));
            hs.setRowKeyRule(firstNonBlank(ds.getSchemaMetadata().get("rowKeyRule"), spec.getConnectionConfig().get("rowKeyRule")));
            hs.setColumnFamily(str(spec.getConnectionConfig().get("columnFamily")));
            hs.setQualifiers(extractQualifiers(ds.getSchemaMetadata(), spec.getConnectionConfig()));
            hs.setCacheTtlSeconds(intVal(ds.getConnectionConfig().get("cacheTtlSeconds"), 60));
            hs.setVersion(ds.getVersion());
            ctx.getHbaseLookups().add(hs);
        }

        // Record semantic recall hints for auditability and UI display
        if (!ctx.getKafkaSources().isEmpty()) {
            CrossSourceMetadataContext.KafkaSourceSchema primary = ctx.getKafkaSources().get(0);
            ctx.getMatchedHints().add("Primary Kafka Source: " + primary.getDatasourceCode()
                    + " (format=" + primary.getEventFormat() + ", candidateDimensions=" + primary.getCandidateDimensions() + ")");
        }
        if (!ctx.getDorisSources().isEmpty()) {
            ctx.getMatchedHints().add("Doris Offline Sources recalled: " + ctx.getDorisSources().size());
        }
        if (!ctx.getHbaseLookups().isEmpty()) {
            for (CrossSourceMetadataContext.HBaseLookupSchema h : ctx.getHbaseLookups()) {
                if (explicitSet.contains(h.getDatasourceId()) || isFxOrPriceLookupMatch(h, normalizedPrompt)) {
                    ctx.getMatchedHints().add("Matched HBase Lookup: " + h.getDatasourceCode()
                            + " (table=" + h.getTableName() + ", rowKey=" + h.getRowKeyRule()
                            + ", cf=" + h.getColumnFamily() + ", qualifiers=" + h.getQualifiers() + ")");
                }
            }
        }
        return ctx;
    }

    private static Map<String, Object> publicSchema(Map<String, Object> schema) {
        var result = new LinkedHashMap<String, Object>();
        if (schema.get("tableName") instanceof String name && name.matches("[A-Za-z_][A-Za-z0-9_]*"))
            result.put("tableName", name);
        if (schema.get("tables") instanceof Map<?, ?> tables) {
            var names = new LinkedHashMap<String, Object>();
            for (Object key : tables.keySet())
                if (key instanceof String name && name.matches("[A-Za-z_][A-Za-z0-9_]*")) names.put(name, Map.of());
            result.put("tables", names);
        }
        if (schema.get("fields") instanceof Map<?, ?> fields) {
            var types = new LinkedHashMap<String, String>();
            fields.forEach((key, value) -> {
                if (key instanceof String name && name.matches("[A-Za-z_][A-Za-z0-9_]*") && value instanceof String type
                        && type.matches("(?i)(STRING|VARCHAR|CHAR|DATE|DATETIME|TIMESTAMP|BOOLEAN|INT|INTEGER|BIGINT|SMALLINT|TINYINT|DECIMAL|FLOAT|DOUBLE|LONG|NUMBER)(\\([0-9, ]+\\))?"))
                    types.put(name, type);
            });
            result.put("fields", types);
        } else if (schema.get("fields") instanceof Collection<?> fields) {
            result.put("fields", fields.stream().filter(String.class::isInstance).map(String.class::cast)
                    .filter(name -> name.matches("[A-Za-z_][A-Za-z0-9_]*")).toList());
        }
        return result;
    }

    private int scoreKafka(DatasourceResponse ds, Long preferredId, String prompt) {
        int score = 0;
        if (preferredId != null && preferredId.equals(ds.getId())) {
            score += 100;
        }
        if (containsAny(prompt, ds.getDatasourceCode(), ds.getDatasourceName())) {
            score += 30;
        }
        String schemaStr = String.valueOf(ds.getSchemaMetadata()).toLowerCase(Locale.ROOT);
        if ((prompt.contains("流水") || prompt.contains("出金") || prompt.contains("withdraw") || prompt.contains("ledger"))
                && (schemaStr.contains("ledger") || schemaStr.contains("withdraw") || schemaStr.contains("amount") || schemaStr.contains("currency"))) {
            score += 25;
        }
        for (String dim : ds.getCandidateDimensions()) {
            if (prompt.contains(dim.toLowerCase(Locale.ROOT))) {
                score += 10;
            }
        }
        return score;
    }

    private int scoreHBaseLookup(DatasourceResponse ds, Set<Long> explicitSet, String prompt) {
        int score = 0;
        if (explicitSet.contains(ds.getId())) {
            score += 100;
        }
        String combined = (ds.getDatasourceCode() + " " + ds.getDatasourceName() + " " + ds.getConnectionConfig() + " " + ds.getSchemaMetadata())
                .toLowerCase(Locale.ROOT);
        if ((prompt.contains("匯率") || prompt.contains("汇率") || prompt.contains("幣價") || prompt.contains("币价")
                || prompt.contains("usd") || prompt.contains("fx") || prompt.contains("rate") || prompt.contains("price"))
                && (combined.contains("fx") || combined.contains("rate") || combined.contains("price") || combined.contains("usd"))) {
            score += 50;
        }
        return score;
    }

    private boolean isFxOrPriceLookupMatch(CrossSourceMetadataContext.HBaseLookupSchema h, String prompt) {
        String text = (h.getDatasourceCode() + " " + h.getTableName() + " " + h.getQualifiers()).toLowerCase(Locale.ROOT);
        if (prompt.contains(h.getDatasourceCode().toLowerCase(Locale.ROOT))
                || (h.getTableName() != null && prompt.contains(h.getTableName().toLowerCase(Locale.ROOT)))) {
            return true;
        }
        return (prompt.contains("匯率") || prompt.contains("汇率") || prompt.contains("幣價") || prompt.contains("币价")
                || prompt.contains("usd") || prompt.contains("fx") || prompt.contains("rate") || prompt.contains("hbase"))
                && (text.contains("fx") || text.contains("rate") || text.contains("price") || text.contains("usd"));
    }

    @SuppressWarnings("unchecked")
    static List<String> extractQualifiers(Map<String, Object> schema, Map<String, Object> conn) {
        Object q = schema != null ? schema.get("qualifiers") : null;
        if (q == null && conn != null) {
            q = conn.get("qualifiers");
        }
        if (q instanceof Collection<?> col) {
            return col.stream().filter(String.class::isInstance).map(String.class::cast)
                    .filter(v -> v.matches("[a-zA-Z_][a-zA-Z0-9_]*")).toList();
        }
        if (q instanceof String s && !s.isBlank()) {
            return Arrays.stream(s.split(",")).map(String::trim).filter(v -> v.matches("[a-zA-Z_][a-zA-Z0-9_]*")).toList();
        }
        return List.of();
    }

    private boolean containsAny(String prompt, String... tokens) {
        for (String t : tokens) {
            if (t != null && !t.isBlank() && prompt.contains(t.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    private String firstNonBlank(Object a, Object b) {
        String value = a instanceof String ? str(a) : b instanceof String ? str(b) : null;
        return value != null && value.matches("[A-Za-z0-9_.$#{}:| -]{1,128}") ? value : null;
    }

    private String str(Object obj) {
        if (!(obj instanceof String text)) return null;
        String s = text.trim();
        return s.isEmpty() ? null : s;
    }

    private int intVal(Object obj, int defaultVal) {
        if (obj instanceof Number n) {
            return n.intValue();
        }
        if (obj != null) {
            try {
                return Integer.parseInt(String.valueOf(obj).trim());
            } catch (NumberFormatException ignored) {
                return defaultVal;
            }
        }
        return defaultVal;
    }
    public CrossSourceMetadataContext retrieve(Long environmentId, String prompt, Long preferredDatasourceId, List<Long> lookupIds) {
        return environment.inEnvironment(environmentId, () -> retrieve(prompt, preferredDatasourceId, lookupIds));
    }
}
