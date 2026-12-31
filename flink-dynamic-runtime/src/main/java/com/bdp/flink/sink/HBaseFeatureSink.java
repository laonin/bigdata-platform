package com.bdp.flink.sink;

import com.bdp.common.domain.BaselineNamespace;
import com.bdp.common.spi.storage.FeatureOutputRecord;
import com.bdp.common.spi.storage.FeatureStorageSink;
import com.bdp.flink.lookup.HBaseConnectionPool;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.hadoop.hbase.TableName;
import org.apache.hadoop.hbase.client.Delete;
import org.apache.hadoop.hbase.client.Get;
import org.apache.hadoop.hbase.client.Put;
import org.apache.hadoop.hbase.client.Result;
import org.apache.hadoop.hbase.client.Table;
import org.apache.hadoop.hbase.util.Bytes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Deque;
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

    private static final byte[] VERSION = Bytes.toBytes("feature_version");
    private static final int MAX_CAS_ATTEMPTS = 4;
    private record Pending(Put put, byte[] fenceKey, int version) {}
    private final Map<String, Deque<Pending>> pendingPuts = new LinkedHashMap<>();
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
        if (BaselineNamespace.reservedCode(record.getFeatureCode())
                || BaselineNamespace.SENTINEL_KEY.equals(record.getCompositeKey()) || record.getFeatureVersion() <= 0) {
            throw new IllegalArgumentException("Invalid online feature coordinate or version");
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
        put.addColumn(cfBytes, VERSION, Bytes.toBytes(String.valueOf(record.getFeatureVersion())));
        if (record.getCutoffTs() != null)
            put.addColumn(cfBytes, Bytes.toBytes("cutoff_ts"), Bytes.toBytes(record.getCutoffTs().toString()));
        put.addColumn(cfBytes, Bytes.toBytes("version"), Bytes.toBytes(String.valueOf(record.getFeatureVersion())));
        put.addColumn(cfBytes, Bytes.toBytes("feature_code"), Bytes.toBytes(record.getFeatureCode()));
        put.addColumn(cfBytes, Bytes.toBytes("composite_key"), Bytes.toBytes(record.getCompositeKey()));
        put.addColumn(cfBytes, Bytes.toBytes("dimensions_json"), Bytes.toBytes(toJson(record.getDimensions())));

        byte[] fenceKey = Bytes.toBytes(buildRowKey(record.getFeatureCode(), BaselineNamespace.SENTINEL_KEY));
        pendingPuts.computeIfAbsent(targetTable, k -> new ArrayDeque<>())
                .addLast(new Pending(put, fenceKey, record.getFeatureVersion()));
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
                byte[] cf = Bytes.toBytes(columnFamily);
                for (var entry : pendingPuts.entrySet()) {
                    Deque<Pending> puts = entry.getValue();
                    if (puts.isEmpty()) {
                        continue;
                    }
                    try (Table table = conn.getTable(TableName.valueOf(entry.getKey()))) {
                        // Remove only acknowledged writes (including rows superseded by a newer version).
                        // A retry of a partially failed batch must not replay the completed prefix.
                        while (!puts.isEmpty()) {
                            writeGuarded(table, cf, puts.getFirst());
                            puts.removeFirst();
                            bufferedCount--;
                        }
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

    private static int version(byte[] raw) {
        if (raw == null) return 0;
        int parsed = Integer.parseInt(Bytes.toString(raw));
        if (parsed <= 0) throw new IllegalStateException("Invalid stored feature version");
        return parsed;
    }

    private static int fence(Table table, byte[] cf, byte[] key) throws IOException {
        return version(table.get(new Get(key).addColumn(cf, VERSION)).getValue(cf, VERSION));
    }

    // The version is decimal text: compare numerically, then atomically match the exact observed bytes.
    // Same-version updates are legitimate snapshots. Wall-clock time is not a version or event sequence.
    private static void writeGuarded(Table table, byte[] cf, Pending item) throws IOException {
        byte[] row = item.put().getRow();
        for (int attempt = 0; attempt < MAX_CAS_ATTEMPTS; attempt++) {
            byte[] observed = table.get(new Get(row).addColumn(cf, VERSION)).getValue(cf, VERSION);
            if (version(observed) > item.version() || fence(table, cf, item.fenceKey()) > item.version()) return;
            var check = table.checkAndMutate(row, cf).qualifier(VERSION);
            if (!(observed == null ? check.ifNotExists() : check.ifEquals(observed)).thenPut(item.put())) continue;

            // A baseline can advance its separate fence and remove this row between Get and ifNotExists.
            // Clean up only a superseded version, bounded by its observed cell timestamp as in publication.
            if (fence(table, cf, item.fenceKey()) > item.version()) {
                Result landed = table.get(new Get(row).addColumn(cf, VERSION));
                byte[] stored = landed.getValue(cf, VERSION);
                if (version(stored) == item.version()) {
                    long timestamp = landed.getColumnLatestCell(cf, VERSION).getTimestamp();
                    table.checkAndMutate(row, cf).qualifier(VERSION).ifEquals(stored)
                            .thenDelete(new Delete(row).addFamily(cf, timestamp));
                }
            }
            return;
        }
        throw new IOException("Concurrent HBase feature updates exceeded the conditional write limit");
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
