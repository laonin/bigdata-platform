package com.bdp.flink.lookup;

import com.bdp.common.dto.flink.ResolvedStorageSpecDto;
import com.bdp.flink.control.StorageIdentity;
import com.bdp.common.spi.lookup.DimensionLookupProvider;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import org.apache.hadoop.hbase.Cell;
import org.apache.hadoop.hbase.CellUtil;
import org.apache.hadoop.hbase.TableName;
import org.apache.hadoop.hbase.client.Get;
import org.apache.hadoop.hbase.client.Result;
import org.apache.hadoop.hbase.client.Table;
import org.apache.hadoop.hbase.util.Bytes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Zero-restart hot-loadable HBase {@link DimensionLookupProvider} supporting both {@code SIMPLE}
 * and isolated {@code KERBEROS} UGI contexts with reference-counted version draining via
 * {@link HBaseConnectionPool}.
 */
public class HBaseLookupProvider implements DimensionLookupProvider {
    private static final Logger LOG = LoggerFactory.getLogger(HBaseLookupProvider.class);

    public record TableCacheStats(
            long cacheHits,
            long negativeHits,
            long remoteFetches,
            long timeoutFallbacks,
            int version
    ) {
    }

    private record CacheEntry(boolean found, Map<String, Object> values) {
        static final CacheEntry MISSING = new CacheEntry(false, Collections.emptyMap());
    }

    private static class TableHandle {
        final long datasourceId;
        final String datasourceCode;
        final String tableName;
        final String columnFamily;
        final HBaseConnectionPool.HBaseClientSpec clientSpec;
        final int version;
        final long lookupTimeoutMs;
        StorageIdentity identity;
        final Cache<String, CacheEntry> cache;

        final AtomicLong cacheHits = new AtomicLong();
        final AtomicLong negativeHits = new AtomicLong();
        final AtomicLong remoteFetches = new AtomicLong();
        final AtomicLong timeoutFallbacks = new AtomicLong();

        TableHandle(long datasourceId,
                    String datasourceCode,
                    String tableName,
                    String columnFamily,
                    HBaseConnectionPool.HBaseClientSpec clientSpec,
                    int version,
                    long cacheTtlSeconds,
                    long negativeTtlSeconds,
                    long cacheMaxSize,
                    long lookupTimeoutMs) {
            this.datasourceId = datasourceId;
            this.datasourceCode = datasourceCode;
            this.tableName = tableName;
            this.columnFamily = columnFamily;
            this.clientSpec = clientSpec;
            this.version = version;
            this.lookupTimeoutMs = Math.max(100L, lookupTimeoutMs);

            long posNanos = TimeUnit.SECONDS.toNanos(Math.max(1L, cacheTtlSeconds));
            long negNanos = TimeUnit.SECONDS.toNanos(Math.max(1L, negativeTtlSeconds));
            this.cache = Caffeine.newBuilder()
                    .maximumSize(Math.max(100L, cacheMaxSize))
                    .expireAfter(new Expiry<String, CacheEntry>() {
                        @Override
                        public long expireAfterCreate(String key, CacheEntry value, long currentTime) {
                            return value.found() ? posNanos : negNanos;
                        }

                        @Override
                        public long expireAfterUpdate(String key, CacheEntry value, long currentTime, long currentDuration) {
                            return value.found() ? posNanos : negNanos;
                        }

                        @Override
                        public long expireAfterRead(String key, CacheEntry value, long currentTime, long currentDuration) {
                            return currentDuration;
                        }
                    })
                    .build();
        }
    }

    private final HBaseConnectionPool connectionPool;
    private final boolean ownsPool;
    private final ExecutorService lookupExecutor;

    private final Map<String, TableHandle> handlesByName = new ConcurrentHashMap<>();
    private final Map<Long, TableHandle> handlesById = new ConcurrentHashMap<>();

    public HBaseLookupProvider() {
        this(new HBaseConnectionPool(), true);
    }

    public HBaseLookupProvider(HBaseConnectionPool connectionPool, boolean ownsPool) {
        this.connectionPool = Objects.requireNonNull(connectionPool, "connectionPool is required");
        this.ownsPool = ownsPool;
        this.lookupExecutor = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "bdp-hbase-lookup-worker");
            t.setDaemon(true);
            return t;
        });
    }

    @Override
    public String providerType() {
        return "HBASE_LOOKUP";
    }

    public void registerOrUpdateSpec(ResolvedStorageSpecDto spec) {
        if (spec == null) {
            return;
        }
        Map<String, Object> merged = new LinkedHashMap<>();
        if (spec.getConnectionConfig() != null) {
            merged.putAll(spec.getConnectionConfig());
        }
        if (spec.getSecretConfig() != null) {
            merged.putAll(spec.getSecretConfig());
        }
        if (spec.getTableName() != null && !spec.getTableName().isBlank()) {
            merged.put("tableName", spec.getTableName().trim());
        }
        if (spec.getClusterCode() != null && !spec.getClusterCode().isBlank()) {
            merged.put("clusterCode", spec.getClusterCode().trim());
        }
        merged.put("configVersion", spec.getConfigVersion());
        merged.put("columnFamily", StorageIdentity.columnFamily(spec));
        register(spec.getDatasourceId(), spec.getDatasourceCode(), spec.getConfigVersion(), merged,
                new StorageIdentity(spec));
    }

    @Override
    public void registerOrUpdate(long datasourceId, String datasourceCode, int version, Map<String, Object> config) {
        register(datasourceId, datasourceCode, version, config, new StorageIdentity(
                java.util.Arrays.asList(datasourceId, datasourceCode, version, config)));
    }

    private synchronized void register(long datasourceId, String datasourceCode, int version,
                                       Map<String, Object> config, StorageIdentity identity) {
        Map<String, Object> cfg = config == null ? Collections.emptyMap() : config;
        String tableName = str(cfg.get("tableName"), datasourceCode);
        String columnFamily = str(cfg.get("columnFamily"), "cf");
        long cacheTtlSec = longVal(cfg.get("cacheTtlSeconds"), 60L);
        long negativeTtlSec = longVal(cfg.get("negativeCacheTtlSeconds"), 10L);
        long cacheMaxSize = longVal(cfg.get("cacheMaxSize"), 50_000L);
        long timeoutMs = longVal(cfg.get("lookupTimeoutMs"), 2000L);

        int configVersion = intVal(cfg.get("configVersion"), version);
        TableHandle existing = handlesById.get(datasourceId);
        if (existing != null && identity.equals(existing.identity)) {
            return;
        }

        HBaseConnectionPool.HBaseClientSpec clientSpec = HBaseConnectionPool.HBaseClientSpec.fromMaps(
                str(cfg.get("clusterCode"), null),
                configVersion,
                cfg,
                cfg,
                (int) timeoutMs
        );

        TableHandle handle = new TableHandle(
                datasourceId,
                datasourceCode,
                tableName,
                columnFamily,
                clientSpec,
                configVersion,
                cacheTtlSec,
                negativeTtlSec,
                cacheMaxSize,
                timeoutMs
        );

        if (existing != null) removeDatasource(datasourceId);
        handle.identity = identity;
        handlesById.put(datasourceId, handle);
        if (datasourceCode != null && !datasourceCode.isBlank()) {
            handlesByName.put(normalize(datasourceCode), handle);
        }
        if (tableName != null && !tableName.isBlank()) {
            handlesByName.put(normalize(tableName), handle);
        }

        LOG.info("Hot-registered HBASE_LOOKUP table: id={}, code={}, table={}, cf={}, poolKey={}, ttl={}s",
                datasourceId, datasourceCode, tableName, columnFamily, clientSpec.poolKey(), cacheTtlSec);
    }

    public void reconcile(Map<Long, ResolvedStorageSpecDto> authorized) {
        for (Long id : handlesById.keySet()) {
            if (!authorized.containsKey(id)) removeDatasource(id);
        }
        authorized.values().forEach(this::registerOrUpdateSpec);
    }

    public synchronized void removeDatasource(long datasourceId) {
        TableHandle removed = handlesById.remove(datasourceId);
        if (removed != null) {
            if (removed.datasourceCode != null) {
                handlesByName.remove(normalize(removed.datasourceCode), removed);
            }
            if (removed.tableName != null) {
                handlesByName.remove(normalize(removed.tableName), removed);
            }
            removed.cache.invalidateAll();
            connectionPool.retireClusterVersion(removed.clientSpec.clusterCode(), removed.version);
            LOG.info("Removed HBASE_LOOKUP table: id={}, code={}", datasourceId, removed.datasourceCode);
        }
    }

    @Override
    public Optional<Map<String, Object>> lookup(String tableOrCode, String lookupKey) {
        if (tableOrCode == null || lookupKey == null || lookupKey.isEmpty()) {
            return Optional.empty();
        }
        TableHandle handle = handlesByName.get(normalize(tableOrCode));
        if (handle == null) {
            return Optional.empty();
        }

        CacheEntry cached = handle.cache.getIfPresent(lookupKey);
        if (cached != null) {
            handle.cacheHits.incrementAndGet();
            if (!cached.found()) {
                handle.negativeHits.incrementAndGet();
                return Optional.empty();
            }
            return Optional.of(cached.values());
        }

        handle.remoteFetches.incrementAndGet();
        Future<Optional<Map<String, Object>>> future = lookupExecutor.submit(() -> fetchFromHBase(handle, lookupKey));
        try {
            Optional<Map<String, Object>> fetched = future.get(handle.lookupTimeoutMs, TimeUnit.MILLISECONDS);
            if (fetched.isPresent() && !fetched.get().isEmpty()) {
                Map<String, Object> immutable = Collections.unmodifiableMap(new LinkedHashMap<>(fetched.get()));
                handle.cache.put(lookupKey, new CacheEntry(true, immutable));
                return Optional.of(immutable);
            } else {
                handle.cache.put(lookupKey, CacheEntry.MISSING);
                return Optional.empty();
            }
        } catch (TimeoutException te) {
            future.cancel(true);
            handle.timeoutFallbacks.incrementAndGet();
            LOG.warn("HBase lookup timed out after {}ms for datasourceId={}", handle.lookupTimeoutMs, handle.datasourceId);
            return Optional.empty();
        } catch (Exception ex) {
            handle.timeoutFallbacks.incrementAndGet();
            LOG.warn("HBase lookup failed for datasourceId={}", handle.datasourceId);
            return Optional.empty();
        }
    }

    private Optional<Map<String, Object>> fetchFromHBase(TableHandle handle, String rowKey) throws Exception {
        return connectionPool.execute(handle.clientSpec, conn -> {
            try (Table table = conn.getTable(TableName.valueOf(handle.tableName))) {
                Get get = new Get(Bytes.toBytes(rowKey));
                if (handle.columnFamily != null && !handle.columnFamily.isBlank()) {
                    get.addFamily(Bytes.toBytes(handle.columnFamily));
                }
                Result result = table.get(get);
                if (result == null || result.isEmpty()) {
                    return Optional.empty();
                }
                Map<String, Object> rowMap = new LinkedHashMap<>();
                for (Cell cell : result.rawCells()) {
                    String qualifier = new String(CellUtil.cloneQualifier(cell), StandardCharsets.UTF_8);
                    String value = new String(CellUtil.cloneValue(cell), StandardCharsets.UTF_8);
                    rowMap.put(qualifier, value);
                }
                return Optional.of(rowMap);
            }
        });
    }

    @Override
    public boolean supportsTable(String tableOrCode) {
        return tableOrCode != null && handlesByName.containsKey(normalize(tableOrCode));
    }

    public Optional<TableCacheStats> getStats(String tableOrCode) {
        if (tableOrCode == null) {
            return Optional.empty();
        }
        TableHandle h = handlesByName.get(normalize(tableOrCode));
        if (h == null) {
            return Optional.empty();
        }
        return Optional.of(new TableCacheStats(
                h.cacheHits.get(),
                h.negativeHits.get(),
                h.remoteFetches.get(),
                h.timeoutFallbacks.get(),
                h.version
        ));
    }

    public HBaseConnectionPool getConnectionPool() {
        return connectionPool;
    }

    @Override
    public void close() {
        handlesByName.clear();
        handlesById.clear();
        lookupExecutor.shutdownNow();
        if (ownsPool) {
            connectionPool.close();
        }
    }

    private static String normalize(String s) {
        return s.trim().toLowerCase(Locale.ROOT);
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

    private static long longVal(Object o, long def) {
        if (o instanceof Number n) return n.longValue();
        if (o != null) {
            try { return Long.parseLong(String.valueOf(o).trim()); } catch (NumberFormatException ignored) {}
        }
        return def;
    }
}
