package com.bdp.feature;

import com.bdp.cluster.connectivity.DorisJdbcFactory;
import com.bdp.cluster.connectivity.HBaseConfigurationFactory;
import com.bdp.common.dto.flink.ResolvedStorageSpecDto;
import com.bdp.common.exception.BdpException;
import com.bdp.datasource.service.DatasourceService;
import com.bdp.feature.service.FeatureStorageAccessor.BaselineWriteRow;
import com.bdp.feature.service.LiveFeatureStorageAccessor;
import com.bdp.flink.lookup.HBaseConnectionPool;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.hadoop.hbase.TableName;
import org.apache.hadoop.hbase.client.ColumnFamilyDescriptorBuilder;
import org.apache.hadoop.hbase.client.TableDescriptorBuilder;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.*;

/** Exercise the storage engines themselves on disposable local integration tables. */
class BaselineFenceLiveTest {
    private final DatasourceService registry = mock(DatasourceService.class);
    private final DorisJdbcFactory doris = mock(DorisJdbcFactory.class);
    private final HBaseConfigurationFactory hbase = mock(HBaseConfigurationFactory.class);
    private final LiveFeatureStorageAccessor live = new LiveFeatureStorageAccessor(registry, hbase, doris, new ObjectMapper());
    private final String name = "bdp_it_fence_" + UUID.randomUUID().toString().replace("-", "");

    @Test void dorisUniqueKeyFence() throws Exception {
        assumeTrue(available(9030));
        String url = "jdbc:mysql://127.0.0.1:9030/?useSSL=false&allowPublicKeyRetrieval=true";
        when(doris.openConnection(anyString(), anyInt(), anyMap(), anyMap()))
                .thenAnswer(call -> DriverManager.getConnection(url, "root", ""));
        String table = "bdp_dw." + name;
        try (var conn = DriverManager.getConnection(url, "root", ""); var stmt = conn.createStatement()) {
            stmt.execute("CREATE DATABASE IF NOT EXISTS bdp_dw");
            stmt.execute("""
                    CREATE TABLE %s (
                      feature_code VARCHAR(128), composite_key VARCHAR(256), dimensions_json STRING,
                      base_val DECIMAL(38,8), rt_delta DECIMAL(38,8), final_val DECIMAL(38,8),
                      cutoff_ts BIGINT, feature_version INT, updated_at BIGINT
                    ) UNIQUE KEY(feature_code, composite_key)
                    DISTRIBUTED BY HASH(composite_key) BUCKETS 2
                    PROPERTIES ("replication_num" = "1", "function_column.sequence_col" = "feature_version")
                    """.formatted(table));
            try {
                verifyPublication("DORIS", table);
            } finally {
                stmt.execute("DROP TABLE " + table);
            }
        }
    }

    @Test void hbaseRowCasFence() throws Exception {
        assumeTrue(available(2181));
        var table = TableName.valueOf(name);
        try (var pool = new HBaseConnectionPool()) {
            var conn = pool.getOrCreate("127.0.0.1", 2181, "/hbase", 5000);
            doAnswer(call -> call.<HBaseConfigurationFactory.HBaseAction<?>>getArgument(1).execute(conn, null))
                    .when(hbase).executeWithLease(any(), any());
            try (var admin = conn.getAdmin()) {
                admin.createTable(TableDescriptorBuilder.newBuilder(table)
                        .setColumnFamily(ColumnFamilyDescriptorBuilder.of("metrics")).build());
                try {
                    verifyPublication("HBASE", name);
                } finally {
                    admin.disableTable(table);
                    admin.deleteTable(table);
                }
            }
        }
    }

    private void verifyPublication(String type, String table) {
        when(registry.requireActiveVerifiedDatasource(1L, 2L)).thenReturn(new ResolvedStorageSpecDto(
                2, "test", type + "_SINK", "local", type, 1, table, Map.of("columnFamily", "metrics"), Map.of()));
        boolean wide = "HBASE".equals(type);
        for (int version : List.of(1, 3, 4)) {
            List<BaselineWriteRow> rows = version == 4 ? List.of() : List.of(row(version));
            assertEquals(rows.size(), wide ? live.writeHBaseBaselines(1L, 2L, "f", version, rows)
                    : live.writeDorisBaselines(1L, 2L, "f", version, rows));
            if (version >= 3) {
                var failure = assertThrows(BdpException.class, () -> {
                    if (wide) live.writeHBaseBaselines(1L, 2L, "f", 2, List.of(row(2)));
                    else live.writeDorisBaselines(1L, 2L, "f", 2, List.of(row(2)));
                });
                assertEquals("STALE_BASELINE_WRITER_FENCED", failure.getErrorCode());
            }
            assertEquals(rows.size(), live.listOnlineValues(1L, 2L, "f", 10).size());
            var serving = live.readOnlineValue(1L, 2L, "f", "user_id=U1");
            if (version == 4) assertTrue(serving.isEmpty());
            else assertEquals(0, row(version).baseVal().compareTo(serving.orElseThrow().totalVal()));
        }
        var copy = live.readOnlineValue(1L, 2L, "f@v3", "user_id=U1").orElseThrow();
        assertEquals(3, copy.version());
        assertEquals(0, row(3).baseVal().compareTo(copy.baseVal()));
    }

    private static BaselineWriteRow row(int version) {
        return new BaselineWriteRow("f", "user_id=U1", Map.of("user_id", "U1"),
                BigDecimal.valueOf(100L * version), 1000L * version, version);
    }

    private static boolean available(int port) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 500);
            return true;
        } catch (IOException offline) {
            return false;
        }
    }
}
