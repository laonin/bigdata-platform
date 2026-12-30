package com.bdp.server.config;

import com.bdp.cluster.connectivity.DorisJdbcFactory;
import com.bdp.common.exception.BdpException;
import com.bdp.explorer.cluster.DorisClusterInfo;
import com.bdp.explorer.cluster.ExplorerClusterRegistry;
import com.bdp.explorer.doris.DorisExplorerService;
import com.bdp.offline.EditorRunService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.sql.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class EditorQueryControllerTest {
    @Test
    void guardedReadUsesOneStatementAndNeverQueuesOrFallsBack() throws Exception {
        var runs=mock(EditorRunService.class);
        var registry=mock(ExplorerClusterRegistry.class);
        var factory=mock(DorisJdbcFactory.class);
        var target=new ExplorerClusterRegistry.ResolvedDorisExplorerTarget(
                new DorisClusterInfo("qa","fixture","127.0.0.1",9030,"other","cluster",2L,1L,2,"ACTIVE",true),
                Map.of(),Map.of());
        var api=new EditorQueryController(runs,new DorisExplorerService(registry,factory));
        String template="SELECT user_id,UPPER(TRIM(currency)),MAX(amount) FROM bdp_demo.fin_ledger WHERE event_time >= CAST(DATEDIFF('${yyyy-MM-dd}', '1970-01-01') AS BIGINT)*86400000-28800000-259200000 AND event_time < CAST(DATEDIFF('${yyyy-MM-dd}', '1970-01-01') AS BIGINT)*86400000-28800000 GROUP BY user_id,UPPER(TRIM(currency))";
        String sql=template.replace("${yyyy-MM-dd}","2026-12-26");
        var json=new ObjectMapper().createObjectNode().put("engine","DORIS_SQL").put("revision",1)
                .put("datasourceId",85).put("script",sql);
        json.putObject("context").put("template",template).put("zone","Asia/Taipei")
                .put("bizTime",1798243200000L).put("database","bdp_demo").put("physicalClusterId","physical");
        when(runs.queryTarget(eq(8L),any(),eq(sql))).thenReturn(new EditorRunService.ReadTarget(1,"qa","bdp_demo","physical"));
        when(registry.resolveDoris(1L,"qa","physical")).thenReturn(target);
        var conn=mock(Connection.class);
        var stmt=mock(Statement.class);
        var rs=mock(ResultSet.class);
        var meta=mock(ResultSetMetaData.class);
        when(factory.openConnection(eq("qa"),eq(2),argThat(cfg->"bdp_demo".equals(cfg.get("database"))),anyMap())).thenReturn(conn);
        when(conn.createStatement()).thenReturn(stmt);
        when(stmt.execute(sql)).thenReturn(true);
        when(stmt.getResultSet()).thenReturn(rs);
        when(rs.getMetaData()).thenReturn(meta);
        when(meta.getColumnCount()).thenReturn(2);
        when(meta.getColumnLabel(1)).thenReturn("user_id");
        when(meta.getColumnLabel(2)).thenReturn("amount");
        when(rs.next()).thenReturn(true,true,false);
        when(rs.getObject(1)).thenReturn("A","B");
        when(rs.getObject(2)).thenReturn(new java.math.BigDecimal("47.125"),null);
        var res=api.query(8,json);
        assertEquals("no-store",res.getHeaders().getCacheControl());
        var rows=res.getBody().getData();
        assertEquals(2,rows.rowCount());
        assertEquals("47.125",rows.rows().get(0).get("amount"));
        assertNull(rows.rows().get(1).get("amount"));
        verify(stmt).setMaxRows(201);
        verify(stmt).execute(sql);
        verify(runs,never()).submit(anyLong(),any());
        when(registry.resolveDoris(1L,"qa","physical")).thenThrow(new BdpException("EDITOR_PREVIEW_CHANGED","changed",409));
        assertThrows(BdpException.class,()->api.query(8,json));
        verify(stmt,times(1)).execute(anyString());
        verify(registry,never()).resolveDoris(anyLong(),anyString());
    }
}
