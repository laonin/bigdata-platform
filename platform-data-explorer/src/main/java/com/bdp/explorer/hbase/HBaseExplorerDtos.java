package com.bdp.explorer.hbase;

import java.util.List;
import java.util.Map;

/**
 * DTOs for HBase namespace, table schema/region, and row browsing endpoints.
 */
public final class HBaseExplorerDtos {

    private HBaseExplorerDtos() {
    }

    public record NamespaceInfo(String name, boolean system) {
    }

    public record TableSummary(
            String name,
            String namespace,
            String qualifier,
            List<String> columnFamilies,
            boolean enabled,
            int regionCount,
            boolean system
    ) {
    }

    public record ColumnFamilyDetail(
            String name,
            int maxVersions,
            int minVersions,
            int timeToLive,
            String compression,
            String bloomFilter,
            boolean inMemory,
            boolean blockCacheEnabled
    ) {
    }

    public record RegionInfoDto(
            String regionName,
            String encodedName,
            String startKey,
            String endKey,
            boolean startKeyBinary,
            boolean endKeyBinary,
            boolean offline,
            boolean split
    ) {
    }

    public record TableDetail(
            String name,
            String namespace,
            String qualifier,
            boolean enabled,
            List<ColumnFamilyDetail> columnFamilies,
            List<RegionInfoDto> regions
    ) {
    }

    public record CellValue(
            String value,
            long timestamp,
            boolean binary,
            boolean truncated,
            int originalBytes
    ) {
    }

    public record RowItem(
            String rowkey,
            boolean rowkeyBinary,
            Map<String, CellValue> cells
    ) {
    }

    public record RowPageResponse(
            String table,
            List<String> columns,
            List<RowItem> rows,
            String nextStartRow,
            String nextCursor,
            boolean hasMore,
            long elapsedMs
    ) {
    }
}
