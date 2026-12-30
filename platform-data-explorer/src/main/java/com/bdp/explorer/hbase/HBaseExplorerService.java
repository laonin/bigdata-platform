package com.bdp.explorer.hbase;

import com.bdp.common.exception.BdpException;
import com.bdp.explorer.cluster.ExplorerClientCache;
import com.bdp.explorer.cluster.ExplorerClusterRegistry;
import com.bdp.explorer.cluster.ExplorerClusterRegistry.ResolvedHBaseExplorerTarget;
import com.bdp.explorer.hbase.HBaseExplorerDtos.*;
import org.apache.hadoop.hbase.NamespaceDescriptor;
import org.apache.hadoop.hbase.TableName;
import org.apache.hadoop.hbase.TableNotFoundException;
import org.apache.hadoop.hbase.client.*;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Environment-scoped HBase namespace, table metadata, region inspection, and paginated row browsing service.
 * <p>
 * Delegates all RPC connections through {@link ExplorerClientCache#executeHBase} (backed by
 * {@code HBaseConfigurationFactory.executeWithLease}) for isolated Kerberos UGI and version draining.
 */
@Service
public class HBaseExplorerService {

    private static final long BROWSE_BUDGET_MS = 8000;

    private final ExplorerClusterRegistry clusterRegistry;
    private final ExplorerClientCache clientCache;

    public HBaseExplorerService(ExplorerClusterRegistry clusterRegistry, ExplorerClientCache clientCache) {
        this.clusterRegistry = clusterRegistry;
        this.clientCache = clientCache;
    }

    public List<NamespaceInfo> listNamespaces(String clusterId) {
        return listNamespaces(clusterRegistry.currentOrDefaultEnvironmentId(), clusterId);
    }

    public List<NamespaceInfo> listNamespaces(Long environmentId, String clusterId) {
        ResolvedHBaseExplorerTarget target = clusterRegistry.resolveHBase(environmentId, clusterId);
        return clientCache.executeHBase(target, (conn, conf) -> {
            try (Admin admin = conn.getAdmin()) {
                NamespaceDescriptor[] descs = admin.listNamespaceDescriptors();
                return Arrays.stream(descs)
                        .map(NamespaceDescriptor::getName)
                        .sorted()
                        .map(name -> new NamespaceInfo(name, "hbase".equals(name)))
                        .toList();
            } catch (IOException ex) {
                throw handleError(target, "listNamespaces", ex);
            }
        });
    }

    public List<TableSummary> listTables(String clusterId, String namespaceFilter) {
        return listTables(clusterRegistry.currentOrDefaultEnvironmentId(), clusterId, namespaceFilter);
    }

    public List<TableSummary> listTables(Long environmentId, String clusterId, String namespaceFilter) {
        ResolvedHBaseExplorerTarget target = clusterRegistry.resolveHBase(environmentId, clusterId);
        String ns = namespaceFilter == null ? "" : namespaceFilter.trim();
        return clientCache.executeHBase(target, (conn, conf) -> {
            try (Admin admin = conn.getAdmin()) {
                List<TableDescriptor> descs;
                if (!ns.isEmpty()) {
                    descs = admin.listTableDescriptorsByNamespace(ns.getBytes(StandardCharsets.UTF_8));
                } else {
                    descs = admin.listTableDescriptors();
                }
                List<TableSummary> result = new ArrayList<>();
                for (TableDescriptor td : descs) {
                    TableName tn = td.getTableName();
                    boolean isSystem = tn.isSystemTable() || "hbase".equals(tn.getNamespaceAsString());
                    if (ns.isEmpty() && isSystem) {
                        continue;
                    }
                    List<String> cfs = Arrays.stream(td.getColumnFamilies())
                            .map(ColumnFamilyDescriptor::getNameAsString)
                            .sorted()
                            .toList();
                    int regionCount = 0;
                    try {
                        regionCount = admin.getRegions(tn).size();
                    } catch (IOException ignored) {
                        // Keep table visible even if region lookup is temporarily unavailable.
                    }
                    boolean enabled = false;
                    try {
                        enabled = admin.isTableEnabled(tn);
                    } catch (IOException ignored) {
                        // ignore
                    }
                    result.add(new TableSummary(
                            HBaseCellCodec.displayTableName(tn),
                            tn.getNamespaceAsString(),
                            tn.getQualifierAsString(),
                            cfs,
                            enabled,
                            regionCount,
                            isSystem
                    ));
                }
                result.sort(Comparator.comparing(TableSummary::name));
                return result;
            } catch (IOException ex) {
                throw handleError(target, "listTables", ex);
            }
        });
    }

    public TableDetail getTableDetail(String clusterId, String rawTableName) {
        return getTableDetail(clusterRegistry.currentOrDefaultEnvironmentId(), clusterId, rawTableName);
    }

    public TableDetail getTableDetail(Long environmentId, String clusterId, String rawTableName) {
        TableName tn = HBaseCellCodec.parseTableName(rawTableName);
        ResolvedHBaseExplorerTarget target = clusterRegistry.resolveHBase(environmentId, clusterId);
        return clientCache.executeHBase(target, (conn, conf) -> {
            try (Admin admin = conn.getAdmin()) {
                if (!admin.tableExists(tn)) {
                    throw new BdpException("TABLE_NOT_FOUND",
                            "HBase table not found: " + HBaseCellCodec.displayTableName(tn), 404);
                }
                TableDescriptor td = admin.getDescriptor(tn);
                boolean enabled = admin.isTableEnabled(tn);
                List<ColumnFamilyDetail> cfs = Arrays.stream(td.getColumnFamilies())
                        .sorted(Comparator.comparing(ColumnFamilyDescriptor::getNameAsString))
                        .map(cf -> new ColumnFamilyDetail(
                                cf.getNameAsString(),
                                cf.getMaxVersions(),
                                cf.getMinVersions(),
                                cf.getTimeToLive(),
                                cf.getCompressionType() != null ? cf.getCompressionType().name() : "NONE",
                                cf.getBloomFilterType() != null ? cf.getBloomFilterType().name() : "NONE",
                                cf.isInMemory(),
                                cf.isBlockCacheEnabled()
                        ))
                        .toList();

                List<RegionInfoDto> regions = admin.getRegions(tn).stream()
                        .map(r -> {
                            HBaseCellCodec.DecodedBytes start = HBaseCellCodec.decode(r.getStartKey());
                            HBaseCellCodec.DecodedBytes end = HBaseCellCodec.decode(r.getEndKey());
                            return new RegionInfoDto(
                                    r.getRegionNameAsString(),
                                    r.getEncodedName(),
                                    start.text(),
                                    end.text(),
                                    start.binary(),
                                    end.binary(),
                                    r.isOffline(),
                                    r.isSplit()
                            );
                        })
                        .toList();

                return new TableDetail(
                        HBaseCellCodec.displayTableName(tn),
                        tn.getNamespaceAsString(),
                        tn.getQualifierAsString(),
                        enabled,
                        cfs,
                        regions
                );
            } catch (TableNotFoundException ex) {
                throw new BdpException("TABLE_NOT_FOUND",
                        "HBase table not found: " + HBaseCellCodec.displayTableName(tn), 404);
            } catch (BdpException ex) {
                throw ex;
            } catch (IOException ex) {
                throw handleError(target, "getTableDetail", ex);
            }
        });
    }

    public RowPageResponse browseRows(
            String clusterId,
            String rawTableName,
            String startRow,
            String prefix,
            int limitRaw) {
        return browseRows(clusterRegistry.currentOrDefaultEnvironmentId(), clusterId, rawTableName, startRow, prefix, limitRaw);
    }

    public RowPageResponse browseRows(
            Long environmentId,
            String clusterId,
            String rawTableName,
            String startRow,
            String prefix,
            int limitRaw) {
        return browseRows(environmentId, clusterId, rawTableName, startRow, prefix, limitRaw, null);
    }

    public RowPageResponse browseRows(
            Long environmentId,
            String clusterId,
            String rawTableName,
            String startRow,
            String prefix,
            int limitRaw,
            String cursor) {
        long startMs = System.currentTimeMillis();
        HBaseRowRange range = HBaseRowRange.browse(prefix, HBaseRowCursor.start(startRow, cursor));
        long deadline = startMs + BROWSE_BUDGET_MS;
        int limit = Math.max(1, Math.min(limitRaw <= 0 ? 50 : limitRaw, 200));
        TableName tn = HBaseCellCodec.parseTableName(rawTableName);

        ResolvedHBaseExplorerTarget target = clusterRegistry.resolveHBase(environmentId, clusterId);
        return clientCache.executeHBase(target, (conn, conf) -> {
            try (Admin admin = conn.getAdmin()) {
                if (!admin.tableExists(tn)) {
                    throw new BdpException("TABLE_NOT_FOUND",
                            "HBase table not found: " + HBaseCellCodec.displayTableName(tn), 404);
                }
            } catch (BdpException ex) {
                throw ex;
            } catch (IOException ex) {
                throw handleError(target, "browseRows.exists", ex);
            }

            if (range.isEmpty()) {
                return new RowPageResponse(HBaseCellCodec.displayTableName(tn), List.of(), List.of(),
                        null, null, false, System.currentTimeMillis() - startMs);
            }
            Scan scan = new Scan();
            range.applyTo(scan);
            scan.setCaching(Math.min(limit + 1, 100));
            scan.setLimit(limit + 1);
            scan.readVersions(1);

            Set<String> columns = new TreeSet<>();
            List<RowItem> rows = new ArrayList<>();
            String nextCursor = null;
            String nextStartRow = null;

            try (Table table = conn.getTable(tn); ResultScanner scanner = table.getScanner(scan)) {
                for (Result r : scanner) {
                    // Always deliver the first row so a slow first RPC cannot stall the cursor.
                    if (rows.size() >= limit || (!rows.isEmpty() && System.currentTimeMillis() >= deadline)) {
                        byte[] key = r.getRow();
                        nextCursor = HBaseRowCursor.encode(key);
                        var decoded = HBaseCellCodec.decode(key);
                        if (!decoded.binary() && !decoded.truncated()) nextStartRow = decoded.text();
                        break;
                    }
                    rows.add(HBaseCellCodec.toRowItem(r, columns));
                }
            } catch (TableNotFoundException ex) {
                throw new BdpException("TABLE_NOT_FOUND",
                        "HBase table not found: " + HBaseCellCodec.displayTableName(tn), 404);
            } catch (IOException ex) {
                throw handleError(target, "browseRows", ex);
            }

            return new RowPageResponse(
                    HBaseCellCodec.displayTableName(tn),
                    new ArrayList<>(columns),
                    rows,
                    nextStartRow,
                    nextCursor,
                    nextCursor != null,
                    System.currentTimeMillis() - startMs
            );
        });
    }

    private BdpException handleError(ResolvedHBaseExplorerTarget target, String op, IOException ex) {
        String clusterCode = target.info().id();
        String msg = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
        if (msg.contains("Connection") || msg.contains("Session expired") || msg.contains("Closed")) {
            clientCache.evictHBase(clusterCode);
        }
        return new BdpException("HBASE_ERROR",
                "HBase " + op + " failed on cluster " + clusterCode + ": "
                        + ExplorerClientCache.sanitizeSecrets(msg, target.secretConfig()),
                502);
    }
}
