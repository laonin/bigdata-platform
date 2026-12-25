package com.bdp.flink.sink;

import com.bdp.common.spi.storage.FeatureOutputRecord;
import com.bdp.common.spi.storage.FeatureStorageSink;
import com.bdp.flink.lookup.HBaseConnectionPool;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.hadoop.hbase.TableName;
import org.apache.hadoop.hbase.client.Put;
import org.apache.hadoop.hbase.client.Table;
import org.apache.hadoop.hbase.util.Bytes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * HBase {@link FeatureStorageSink} plugin writing composite-keyed real-time features into HBase
 * using reference-counted {@link HBaseConnectionPool} leases ({@code SIMPLE} and {@code KERBEROS} UGI).
 */
public class HBaseFeatureSink implements FeatureStorageSink {
    private static final Logger LOG = LoggerFactory.getLogger(HBaseFeatureSink.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final HBaseConnectionPool connectionPool;
    private final boolean ownsPool;

    private HBaseConnectionPool.HBaseClientSpec clientSpec;
    private String columnFamily = "cf";
    private String defaultTable = "bdp_rt_feature_store";
    private int batchSize = 50;
    private int timeoutMs = 4000;

    private final Map<String, List<Put>> pendingPuts = new LinkedHashMap<>();
    private int bufferedCount = 0;

    public HBaseFeatureSink() {
        this(new HBaseConnectionPool(), true);
    }

    public HBaseFeatureSink(HBaseConnectionPool connectionPool, boolean ownsPool) {
        this.connectionPool = Objects.requireNonNull(connectionPool, "connectionPool is required");
        this.ownsPool = ownsPool;
    }

    @Override
    public String storageType() {
        return "HBASE";
    }

    @Override
    public void open(Map<String, Object> sinkConfig) {
        Map<String, Object> cfg = sinkConfig == null ? Collections.emptyMap() : sinkConfig;
        this.columnFamily = str(cfg.get("columnFamily"), this.columnFamily);
        this.defaultTable = str(cfg.get("defaultTable"), str(cfg.get("tableName"), this.defaultTable));
        this.batchSize = Math.max(1, intVal(cfg.get("batchSize"), this.batchSize));
        this.timeoutMs = Math.max(500, intVal(cfg.get("timeoutMs"), this.timeoutMs));
        this.clientSpec = HBaseConnectionPool.HBaseClientSpec.fromMaps(
                str(cfg.get("clusterCode"), null),
                intVal(cfg.get("configVersion"), 1),
                cfg,
                cfg,
                this.timeoutMs
        );
        if (clientSpec.zkQuorum().isBlank()) throw new IllegalArgumentException("HBase zkQuorum required");
    }

    @Override
    public void writeFeature(FeatureOutputRecord record) {
        if (record == null || record.getFeatureCode() == null || record.getCompositeKey() == null) {
            return;
        }
        String targetTable = (record.getTargetTable() == null || record.getTargetTable().isBlank())
                ? defaultTable : record.getTargetTable().trim();
        String rowKey = buildRowKey(record.getFeatureCode(), record.getCompositeKey());

        byte[] cfBytes = Bytes.toBytes(columnFamily);
        Put put = new Put(Bytes.toBytes(rowKey));
        BigDecimal baseVal = record.getBaseVal() == null ? BigDecimal.ZERO : record.getBaseVal();
        BigDecimal rtDelta = record.getRtDelta() == null ? BigDecimal.ZERO : record.getRtDelta();
        BigDecimal totalVal = record.getFinalVal() == null ? BigDecimal.ZERO : record.getFinalVal();

        put.addColumn(cfBytes, Bytes.toBytes("base_val"), Bytes.toBytes(baseVal.toPlainString()));
        put.addColumn(cfBytes, Bytes.toBytes("rt_delta"), Bytes.toBytes(rtDelta.toPlainString()));
        put.addColumn(cfBytes, Bytes.toBytes("total_val"), Bytes.toBytes(totalVal.toPlainString()));
        put.addColumn(cfBytes, Bytes.toBytes("updated_at"), Bytes.toBytes(String.valueOf(
                record.getUpdateTimeMs() > 0 ? record.getUpdateTimeMs() : System.currentTimeMillis())));
        put.addColumn(cfBytes, Bytes.toBytes("feature_version"), Bytes.toBytes(String.valueOf(record.getFeatureVersion())));
        if (record.getCutoffTs() != null)
            put.addColumn(cfBytes, Bytes.toBytes("cutoff_ts"), Bytes.toBytes(record.getCutoffTs().toString()));
        put.addColumn(cfBytes, Bytes.toBytes("version"), Bytes.toBytes(String.valueOf(record.getFeatureVersion())));
        put.addColumn(cfBytes, Bytes.toBytes("feature_code"), Bytes.toBytes(record.getFeatureCode()));
        put.addColumn(cfBytes, Bytes.toBytes("composite_key"), Bytes.toBytes(record.getCompositeKey()));
        put.addColumn(cfBytes, Bytes.toBytes("dimensions_json"), Bytes.toBytes(toJson(record.getDimensions())));

        pendingPuts.computeIfAbsent(targetTable, k -> new ArrayList<>()).add(put);
        bufferedCount++;
        if (bufferedCount >= batchSize) {
            flush();
        }
    }

    @Override
    public void flush() {
        if (pendingPuts.isEmpty()) {
            return;
        }
        try {
            connectionPool.execute(clientSpec, conn -> {
                for (Map.Entry<String, List<Put>> entry : pendingPuts.entrySet()) {
                    List<Put> puts = entry.getValue();
                    if (puts.isEmpty()) {
                        continue;
                    }
                    try (Table table = conn.getTable(TableName.valueOf(entry.getKey()))) {
                        table.put(puts);
                    }
                }
                return null;
            });
            pendingPuts.clear();
            bufferedCount = 0;
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to flush features to HBase");
        }
    }

    @Override
    public void close() {
        try {
            flush();
        } catch (Exception ex) {
            LOG.warn("Error flushing HBaseFeatureSink on close");
        }
        if (ownsPool) {
            connectionPool.close();
        }
    }

    /**
     * Immediately discards buffered Puts without performing network I/O (used on emergency {@code 401/403} revocation).
     */
    public void abortImmediately() {
        pendingPuts.clear();
        bufferedCount = 0;
        clientSpec = null;
        if (ownsPool) {
            connectionPool.close();
        }
    }

    public static String buildRowKey(String featureCode, String compositeKey) {
        return featureCode + "|" + compositeKey;
    }

    private static String toJson(Object obj) {
        try {
            return MAPPER.writeValueAsString(obj == null ? Collections.emptyMap() : obj);
        } catch (Exception ex) {
            return "{}";
        }
    }

    private static String str(Object o, String def) {
        if (o == null) return def;
        String s = String.valueOf(o).trim();
        return s.isEmpty() ? def : s;
    }

    private static int intVal(Object o, int def) {
        if (o instanceof Number n) return n.intValue();
        if (o != null) {
            try { return Integer.parseInt(String.valueOf(o).trim()); } catch (NumberFormatException ignored) {}
        }
        return def;
    }
}
