package com.bdp.feature;

import com.bdp.cluster.connectivity.*;
import com.bdp.common.dto.flink.ResolvedStorageSpecDto;
import com.bdp.common.exception.BdpException;
import org.apache.hadoop.hbase.client.*;
import org.apache.hadoop.hbase.util.Bytes;
import com.bdp.datasource.service.DatasourceService;
import com.bdp.feature.entity.BdpFeatureMetaEntity;
import com.bdp.feature.service.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.sql.DriverManager;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StorageAndDispatcherTest {
    private ResolvedStorageSpecDto spec(long id, String type, String cluster, String table) {
        return new ResolvedStorageSpecDto(id,"ds"+id,type,cluster,"DORIS",3,table,
                Map.of("feHost",cluster,"database","warehouse","queryPort",9130,"username","scoped-user","tlsEnabled",true),
                Map.of("password","scoped-secret"));
    }
    @Test void watermarkAndWritesUseScopedSinkConnection() throws Exception {
        String url="jdbc:h2:mem:storage_"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        try(var conn=DriverManager.getConnection(url);var stmt=conn.createStatement()) {
            stmt.execute("CREATE SCHEMA warehouse");
            stmt.execute("CREATE TABLE warehouse.bdp_etl_watermark(source_table VARCHAR, complete_through_ms BIGINT)");
            stmt.execute("INSERT INTO warehouse.bdp_etl_watermark VALUES('events',1000),('unrelated',3000)");
            stmt.execute("CREATE TABLE events(event_time BIGINT)");
            stmt.execute("INSERT INTO events VALUES(900),(5000)");
            stmt.execute("CREATE TABLE sink(feature_code VARCHAR,composite_key VARCHAR,dimensions_json VARCHAR,base_val DECIMAL(20,8),rt_delta DECIMAL(20,8),final_val DECIMAL(20,8),cutoff_ts BIGINT,feature_version INT,updated_at BIGINT)");
        }
        var datasources=mock(DatasourceService.class);var factory=mock(DorisJdbcFactory.class);
        var source=spec(1,"DORIS","source-cluster","events");var sink=spec(2,"DORIS_SINK","sink-cluster","sink");
        when(datasources.requireActiveVerifiedDatasource(7L,1L)).thenReturn(source);
        when(datasources.requireActiveVerifiedDatasource(7L,2L)).thenReturn(sink);
        when(factory.openConnection(anyString(),eq(3),anyMap(),anyMap())).thenAnswer(i->DriverManager.getConnection(url));
        var accessor=new LiveFeatureStorageAccessor(datasources,mock(HBaseConfigurationFactory.class),factory,new ObjectMapper());
        assertTrue(accessor.verifyOfflineWatermark(7L,1L,1000));assertFalse(accessor.verifyOfflineWatermark(7L,1L,1001));
        assertEquals(1000L,accessor.resolveCutover(7L,source,4000L));
        assertEquals(800L,accessor.resolveCutover(7L,source,800L));
        try(var conn=DriverManager.getConnection(url);var stmt=conn.createStatement()) {
            stmt.execute("DELETE FROM warehouse.bdp_etl_watermark WHERE source_table='events'");
        }
        assertEquals("OFFLINE_WATERMARK_REQUIRED",assertThrows(BdpException.class,
                () -> accessor.resolveCutover(7L,source,4000L)).getErrorCode());
        var row=new FeatureStorageAccessor.BaselineWriteRow("feature","user_id=o'reilly",Map.of("user_id","o'reilly"),new BigDecimal("12.5"),1000L,2);
        assertEquals(1,accessor.writeDorisBaselines(7L,2L,"feature",List.of(row)));
        assertEquals(0,accessor.readOnlineValue(7L,2L,"feature","user_id=o'reilly").orElseThrow().totalVal().compareTo(new BigDecimal("12.5")));
        assertEquals(0,accessor.writeDorisBaselines(7L,2L,"feature",3,List.of()));
        assertTrue(accessor.readOnlineValue(7L,2L,"feature","user_id=o'reilly").isEmpty());
        verify(factory,atLeastOnce()).openConnection("sink-cluster",3,sink.getConnectionConfig(),sink.getSecretConfig());
        verify(datasources,atLeastOnce()).requireActiveVerifiedDatasource(7L,2L);
    }
    @Test void dispatcherResolvesSourceSecretsAndRoutesRowsToDifferentAuthoritativeSink() throws Exception {
        var executor=mock(BackfillExecutor.class);var datasources=mock(DatasourceService.class);var offline=mock(OfflineDatasourceResolver.class);
        var storage=mock(FeatureStorageAccessor.class);var environment=mock(FeatureEnvironmentSupport.class);
        var dispatcher=new OfflineBackfillDispatcher(executor,datasources,offline,storage,environment,mock(com.bdp.feature.repository.BdpFeatureMetaRepository.class));
        BdpFeatureMetaEntity feature=new BdpFeatureMetaEntity();feature.setEnvironmentId(7L);feature.setSinkDatasourceId(2L);
        feature.setFeatureCode("feature");feature.setCutoffTs(1000L);feature.setPythonScript("template");feature.setTemplateDigest(ScriptDigestHelper.sha256Normalized("template"));
        var source=spec(1,"DORIS","source-cluster","events");var sink=spec(2,"DORIS_SINK","sink-cluster","sink");
        when(datasources.requireActiveVerifiedDatasource(7L,2L)).thenReturn(sink);when(offline.resolve(feature)).thenReturn(source);
        when(storage.resolveCutover(7L,source,1000L)).thenReturn(1000L);
        when(executor.execute(anyMap())).thenAnswer(i->{
            Map<String,Object> body=i.getArgument(0);
            assertEquals("source-cluster",body.get("dorisHost"));assertEquals(9130,body.get("dorisPort"));
            assertEquals("scoped-secret",body.get("dorisPassword"));assertEquals(true,body.get("dorisTls"));assertEquals(false,body.get("allowCustomScript"));
            return Map.of("status","READY","dry_run",false,"rows_written",1,"cutoff_ts",1000L,"feature_version",1,"baseline_rows",List.of(Map.of("feature_version",1,"feature_code","feature","cutoff_ts",1000L,"composite_key","user_id=x","base_val","4","dimensions",Map.of("user_id","x"))));
        });
        when(storage.writeDorisBaselines(eq(7L),eq(2L),org.mockito.ArgumentMatchers.anyString(), anyInt(), anyList(), any(Runnable.class))).thenReturn(1);
        var result=dispatcher.execute(feature,false);assertTrue(result.success());assertEquals(1,result.rowsWritten());
        verify(storage).writeDorisBaselines(eq(7L),eq(2L),org.mockito.ArgumentMatchers.anyString(), anyInt(), anyList(), any(Runnable.class));
        doReturn(Map.of("status","READY","dry_run",true)).when(executor).execute(anyMap());
        assertEquals("FAILED",dispatcher.execute(feature,false).status());
        doThrow(new java.net.ConnectException("unreachable")).when(executor).execute(anyMap());
        assertEquals("FAILED",dispatcher.execute(feature,false).status());
        when(storage.resolveCutover(7L,source,1000L)).thenReturn(0L);
        clearInvocations(executor);
        assertEquals("OFFLINE_WATERMARK_REQUIRED",assertThrows(BdpException.class,()->dispatcher.execute(feature,false)).getErrorCode());
        verifyNoInteractions(executor);
        when(offline.resolve(feature)).thenThrow(new BdpException("CROSS_ENV_REFERENCE_DENIED","Denied",400));
        assertEquals(400,assertThrows(BdpException.class,()->dispatcher.execute(feature,false)).getHttpStatus());
        feature.setPythonScript("edited");
        assertEquals(403,assertThrows(BdpException.class,()->dispatcher.execute(feature,false)).getHttpStatus());
        verifyNoInteractions(executor);
    }

    @Test void dispatcherRejectsMissingOrWrongBatchAndRowVersionsBeforeReplacement() throws Exception {
        var executor = mock(BackfillExecutor.class);
        var registry = mock(DatasourceService.class);
        var offline = mock(OfflineDatasourceResolver.class);
        var storage = mock(FeatureStorageAccessor.class);
        var dispatcher = new OfflineBackfillDispatcher(executor, registry, offline, storage,
                mock(FeatureEnvironmentSupport.class), mock(com.bdp.feature.repository.BdpFeatureMetaRepository.class));
        var feature = new BdpFeatureMetaEntity();
        feature.setEnvironmentId(7L);
        feature.setSinkDatasourceId(2L);
        feature.setFeatureCode("feature");
        feature.setVersion(2);
        feature.setCutoffTs(1000L);
        feature.setPythonScript("template");
        feature.setTemplateDigest(ScriptDigestHelper.sha256Normalized("template"));
        var source = spec(1, "DORIS", "source", "events");
        when(registry.requireActiveVerifiedDatasource(7L, 2L)).thenReturn(spec(2, "DORIS_SINK", "sink", "sink"));
        when(offline.resolve(feature)).thenReturn(source);
        when(storage.resolveCutover(7L, source, 1000L)).thenReturn(1000L);
        Map<String,Object> batch = new HashMap<>(Map.of("status", "READY", "dry_run", false,
                "rows_written", 0, "cutoff_ts", 1000L, "baseline_rows", List.of()));
        when(executor.execute(anyMap())).thenReturn(batch);
        assertFalse(dispatcher.execute(feature, false).success());
        batch.put("feature_version", 1);
        assertFalse(dispatcher.execute(feature, false).success());
        batch.put("feature_version", 2);
        Map<String,Object> row = new HashMap<>(Map.of("feature_code", "feature", "cutoff_ts", 1000L,
                "composite_key", "user_id=x", "base_val", "4"));
        batch.put("baseline_rows", List.of(row));
        batch.put("rows_written", 1);
        assertFalse(dispatcher.execute(feature, false).success());
        row.put("feature_version", 1);
        assertFalse(dispatcher.execute(feature, false).success());
        verify(storage, never()).writeDorisBaselines(anyLong(), anyLong(), anyString(), anyInt(), anyList(), any(Runnable.class));
    }

    @Test void hbaseWritesReadsAndScansUseResolvedColumnFamily() throws Exception {
        var registry = mock(DatasourceService.class);
        var sink = spec(6,"HBASE_SINK","hbase","features");
        sink.getConnectionConfig().put("columnFamily","metrics");
        when(registry.requireActiveVerifiedDatasource(7L,6L)).thenReturn(sink);
        var hbase = mock(HBaseConfigurationFactory.class);
        var connection = mock(Connection.class);
        var memory = new MemoryHBaseTable();
        var table = memory.table;
        when(connection.getTable(any())).thenReturn(table);
        doAnswer(call -> ((HBaseConfigurationFactory.HBaseAction<?>)call.getArgument(1)).execute(connection,null))
                .when(hbase).executeWithLease(any(),any());
        var accessor = new LiveFeatureStorageAccessor(registry,hbase,mock(DorisJdbcFactory.class),new ObjectMapper());
        byte[] family = Bytes.toBytes("metrics");
        byte[] qualifier = Bytes.toBytes("base_val");
        var baseline = new FeatureStorageAccessor.BaselineWriteRow("f","k",Map.of(),BigDecimal.TEN,30L,1);
        assertEquals(1,accessor.writeHBaseBaselines(7L,6L,"f",List.of(baseline)));
        var result = memory.rows.get("f|k");
        assertArrayEquals(Bytes.toBytes("10"),result.getValue(family,qualifier));
        assertArrayEquals(Bytes.toBytes("1"),result.getValue(family,Bytes.toBytes("feature_version")));
        assertArrayEquals(Bytes.toBytes("30"),result.getValue(family,Bytes.toBytes("cutoff_ts")));
        assertEquals(BigDecimal.TEN,accessor.readOnlineValue(7L,6L,"f","k").orElseThrow().baseVal());
        assertEquals(BigDecimal.TEN,accessor.listOnlineValues(7L,6L,"f",10).get(0).baseVal());
        assertEquals(1,accessor.listOnlineValues(7L,6L,"f",10).size());
        assertEquals(0,accessor.writeHBaseBaselines(7L,6L,"f",2,List.of()));
        assertEquals(List.of("f|k"),memory.deleted);
        assertTrue(accessor.readOnlineValue(7L,6L,"f","k").isEmpty());
        assertTrue(accessor.listOnlineValues(7L,6L,"f",10).isEmpty());
        assertTrue(memory.rows.containsKey("f@v1|k"));
        assertEquals("STALE_BASELINE_WRITER_FENCED", assertThrows(BdpException.class,
                () -> accessor.writeHBaseBaselines(7L,6L,"f",1,List.of(baseline))).getErrorCode());
    }

    @Test void invalidVersionsAndReservedKeysFailBeforeStorageAccess() {
        var registry = mock(DatasourceService.class);
        var live = new LiveFeatureStorageAccessor(registry, null, null, new ObjectMapper());
        for (String key : List.of("k", "__bdp_version_fence__")) {
            var row = new FeatureStorageAccessor.BaselineWriteRow("f",key,Map.of(),BigDecimal.TEN,30L,1);
            int target = key.equals("k") ? 2 : 1;
            assertThrows(BdpException.class, () -> live.writeHBaseBaselines(1L,2L,"f",target,List.of(row)));
            assertThrows(BdpException.class, () -> live.writeDorisBaselines(1L,2L,"f",target,List.of(row)));
        }
        assertThrows(BdpException.class, () -> live.writeHBaseBaselines(1L,2L,"f",0,List.of()));
        assertThrows(BdpException.class, () -> live.writeDorisBaselines(1L,2L,"f",List.of()));
        verifyNoInteractions(registry);
    }

    @Test void isolatedWorkerDispatchRequiresMatchingTaskIdAndPropagatesCorrelationMetadata() throws Exception {
        var executor = mock(BackfillExecutor.class);
        when(executor.mode()).thenReturn("ISOLATED_WORKER");
        var registry = mock(DatasourceService.class);
        var offline = mock(OfflineDatasourceResolver.class);
        var storage = mock(FeatureStorageAccessor.class);
        var dispatcher = new OfflineBackfillDispatcher(executor, registry, offline, storage,
                mock(FeatureEnvironmentSupport.class), mock(com.bdp.feature.repository.BdpFeatureMetaRepository.class));
        var feature = new BdpFeatureMetaEntity();
        feature.setEnvironmentId(7L);
        feature.setSinkDatasourceId(2L);
        feature.setFeatureCode("feature");
        feature.setVersion(1);
        feature.setCutoffTs(1000L);
        feature.setPythonScript("template");
        feature.setTemplateDigest(ScriptDigestHelper.sha256Normalized("template"));
        var source = spec(1, "DORIS", "source", "events");
        when(registry.requireActiveVerifiedDatasource(7L, 2L)).thenReturn(spec(2, "DORIS_SINK", "sink", "sink"));
        when(offline.resolve(feature)).thenReturn(source);
        when(storage.resolveCutover(7L, source, 1000L)).thenReturn(1000L);
        when(storage.writeDorisBaselines(eq(7L), eq(2L), eq("feature"), eq(1), anyList(), any(Runnable.class))).thenReturn(1);

        // Missing or mismatched taskId from isolated worker must fail
        when(executor.execute(anyMap())).thenReturn(Map.of(
                "status", "READY", "dry_run", false, "taskId", "different-request",
                "rows_written", 1, "cutoff_ts", 1000L, "feature_version", 1,
                "baseline_rows", List.of(Map.of("feature_version", 1, "feature_code", "feature",
                        "cutoff_ts", 1000L, "composite_key", "user_id=x", "base_val", "4", "dimensions", Map.of("user_id", "x")))
        ));
        var mismatched = dispatcher.execute(feature, false);
        assertFalse(mismatched.success());
        assertEquals("FAILED", mismatched.status());

        // Matching echoed taskId succeeds and preserves taskId + executorMode
        when(executor.execute(anyMap())).thenAnswer(inv -> {
            Map<String, Object> sent = inv.getArgument(0);
            String tid = String.valueOf(sent.get("taskId"));
            assertTrue(tid.startsWith("bf-"));
            return Map.of(
                    "status", "READY", "dry_run", false, "taskId", tid,
                    "rows_written", 1, "cutoff_ts", 1000L, "feature_version", 1,
                    "baseline_rows", List.of(Map.of("feature_version", 1, "feature_code", "feature",
                            "cutoff_ts", 1000L, "composite_key", "user_id=x", "base_val", "4", "dimensions", Map.of("user_id", "x")))
            );
        });
        var matched = dispatcher.execute(feature, false);
        assertTrue(matched.success());
        assertEquals("ISOLATED_WORKER", matched.executorMode());
        assertNotNull(matched.taskId());
        assertTrue(matched.taskId().startsWith("bf-"));
    }
}
