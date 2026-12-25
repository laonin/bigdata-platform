package com.bdp.explorer.doris;

import com.bdp.cluster.connectivity.DorisJdbcFactory;
import com.bdp.common.exception.BdpException;
import com.bdp.explorer.cluster.DorisClusterInfo;
import com.bdp.explorer.cluster.ExplorerClusterRegistry;
import com.bdp.explorer.cluster.ExplorerClusterRegistry.ResolvedDorisExplorerTarget;
import com.bdp.explorer.doris.DorisExplorerService.DorisDatabaseInfo;
import com.bdp.explorer.doris.DorisExplorerService.DorisSqlQueryRequest;
import com.bdp.explorer.doris.DorisExplorerService.DorisSqlQueryResponse;
import com.bdp.explorer.doris.DorisExplorerService.DorisTableSchemaResponse;
import com.bdp.explorer.doris.DorisExplorerService.DorisTableSummary;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DorisReadOnlySqlGuardTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT 1",
            "SELECT @@version_comment, DATABASE() ;  ",
            "SELECT id, `update`, 'DROP TABLE x; DELETE FROM y' AS literal_txt FROM `bdp`.`user_features` LIMIT 50;",
            "-- leading comment\nSELECT REPLACE(name, 'a', 'b'), TRUNCATE(score, 2) FROM tbl # inline comment",
            "/* block comment ; DROP TABLE t */ WITH cte AS (SELECT 1 AS x), cte2 (y) AS (SELECT x + 1 FROM cte) SELECT * FROM cte2",
            "SHOW DATABASES",
            "SHOW FULL TABLES FROM `demo_db`",
            "SHOW CREATE TABLE `demo_db`.`orders`",
            "SHOW PARTITIONS FROM `orders`",
            "SHOW FRONTENDS",
            "SHOW BACKENDS",
            "SHOW PROC '/dbs'",
            "SHOW ALTER TABLE COLUMN",
            "SHOW ROUTINE LOAD",
            "DESCRIBE `demo_db`.`orders`",
            "DESC orders ALL",
            "EXPLAIN SELECT * FROM orders WHERE user_id = 42",
            "EXPLAIN TREE WITH c AS (SELECT 1) SELECT * FROM c"
    })
    void allowsSafeReadOnlyDorisQueries(String sql) {
        DorisReadOnlySqlGuard.ValidatedDorisSql res = DorisReadOnlySqlGuard.validate(sql);
        assertNotNull(res);
        assertFalse(res.executableSql().endsWith(";"));
        assertTrue(List.of("SELECT", "WITH", "SHOW", "DESCRIBE", "EXPLAIN").contains(res.statementType()));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "   ; ; ",
            "-- only comment",
            "SELECT 1; SELECT 2",
            "SELECT 1; DROP TABLE users",
            "INSERT INTO orders VALUES (1, 2)",
            "UPDATE orders SET amount = 0",
            "DELETE FROM orders WHERE id = 1",
            "REPLACE INTO orders VALUES (1, 2)",
            "DROP TABLE orders",
            "ALTER TABLE orders ADD COLUMN c INT",
            "CREATE TABLE evil (id INT)",
            "TRUNCATE TABLE orders",
            "SET query_timeout = 99999",
            "USE mysql",
            "ADMIN SET FRONTEND CONFIG ('key' = 'val')",
            "KILL 1024",
            "EXPORT TABLE orders TO 's3://bucket/path'",
            "SELECT * FROM orders INTO OUTFILE 'file:///tmp/leak'",
            "SELECT * FROM orders INTO DUMPFILE '/tmp/leak'",
            "SELECT * FROM orders FOR UPDATE",
            "SELECT * FROM orders LOCK IN SHARE MODE",
            "SELECT /*!50000 DROP TABLE orders */ 1",
            "SELECT /*+ SET_VAR(query_timeout=999999) */ * FROM orders",
            "WITH cte AS (SELECT 1) INSERT INTO orders SELECT * FROM cte",
            "WITH cte AS (SELECT 1) DELETE FROM orders",
            "WITH cte AS (SELECT 1)",
            "EXPLAIN INSERT INTO orders VALUES (1)",
            "EXPLAIN ANALYZE SELECT * FROM orders",
            "SHOW GRANTS",
            "SHOW ALL GRANTS",
            "SHOW CREATE USER 'root'",
            "SHOW CREATE CATALOG hive_prod",
            "SHOW REPOSITORIES",
            "SHOW STORAGE VAULTS",
            "SELECT 'unclosed literal",
            "SELECT /* unclosed comment 1",
            "SELECT (1 + 2"
    })
    void blocksMutatingMultiStatementAndSensitiveQueries(String sql) {
        BdpException ex = assertThrows(BdpException.class, () -> DorisReadOnlySqlGuard.validate(sql));
        assertEquals("UNSUPPORTED_SQL", ex.getErrorCode());
        assertEquals(400, ex.getHttpStatus());
    }

    @Test
    void requireSafeIdentifierRejectsInjectionCharacters() {
        assertEquals("demo_db-1", DorisReadOnlySqlGuard.requireSafeIdentifier(" demo_db-1 ", "database"));
        assertThrows(BdpException.class, () -> DorisReadOnlySqlGuard.requireSafeIdentifier("db`; DROP TABLE x", "database"));
        assertThrows(BdpException.class, () -> DorisReadOnlySqlGuard.requireSafeIdentifier("", "table"));
    }

    @Test
    void serviceFiltersSystemDatabasesTruncatesRowsDisambiguatesColumnsAndRedactsPasswords() throws Exception {
        ExplorerClusterRegistry registry = mock(ExplorerClusterRegistry.class);
        DorisJdbcFactory jdbcFactory = mock(DorisJdbcFactory.class);
        Connection conn = mock(Connection.class);
        Statement stmt = mock(Statement.class);

        DorisClusterInfo info = new DorisClusterInfo(
                "doris-5", "Doris 5.0", "127.0.0.1", 29030, "feature_db",
                "cluster", 9L, 1L, 3, "ACTIVE", true
        );
        ResolvedDorisExplorerTarget target = new ResolvedDorisExplorerTarget(
                info,
                Map.of("feHost", "127.0.0.1", "queryPort", 29030, "username", "root"),
                Map.of("password", "TopSecretDoris5Pwd!")
        );
        when(registry.resolveDoris(1L, "doris-5")).thenReturn(target);
        when(jdbcFactory.openConnection(eq("doris-5"), eq(3), anyMap(), anyMap())).thenReturn(conn);
        when(conn.createStatement()).thenReturn(stmt);

        DorisExplorerService service = new DorisExplorerService(registry, jdbcFactory);

        // 1. listDatabases filters system schemas when includeSystem=false
        ResultSet dbRs = mock(ResultSet.class);
        when(stmt.executeQuery("SHOW DATABASES")).thenReturn(dbRs);
        when(dbRs.next()).thenReturn(true, true, true, false);
        when(dbRs.getString(1)).thenReturn("information_schema", "__internal_schema", "feature_db");

        List<DorisDatabaseInfo> userDbs = service.listDatabases(1L, "doris-5", false);
        assertEquals(1, userDbs.size());
        assertEquals("feature_db", userDbs.get(0).name());
        assertFalse(userDbs.get(0).system());

        // 2. listTables & describeTable quote identifiers safely
        ResultSet tblRs = mock(ResultSet.class);
        ResultSetMetaData tblMeta = mock(ResultSetMetaData.class);
        when(stmt.executeQuery("SHOW FULL TABLES FROM `feature_db`")).thenReturn(tblRs);
        when(tblRs.getMetaData()).thenReturn(tblMeta);
        when(tblMeta.getColumnCount()).thenReturn(2);
        when(tblRs.next()).thenReturn(true, false);
        when(tblRs.getString(1)).thenReturn("user_withdraw_stats");
        when(tblRs.getString(2)).thenReturn("BASE TABLE");

        List<DorisTableSummary> tables = service.listTables(1L, "doris-5", "feature_db");
        assertEquals(1, tables.size());
        assertEquals("user_withdraw_stats", tables.get(0).name());

        ResultSet descRs = mock(ResultSet.class);
        ResultSetMetaData descMeta = mock(ResultSetMetaData.class);
        when(stmt.executeQuery("DESCRIBE `feature_db`.`user_withdraw_stats`")).thenReturn(descRs);
        when(descRs.getMetaData()).thenReturn(descMeta);
        when(descMeta.getColumnCount()).thenReturn(6);
        when(descRs.next()).thenReturn(true, false);
        when(descRs.getString(1)).thenReturn("user_id");
        when(descRs.getString(2)).thenReturn("BIGINT");
        when(descRs.getString(3)).thenReturn("NO");
        when(descRs.getString(4)).thenReturn("true");
        when(descRs.getString(5)).thenReturn(null);
        when(descRs.getString(6)).thenReturn("");

        DorisTableSchemaResponse schema = service.describeTable(1L, "doris-5", "feature_db", "user_withdraw_stats");
        assertEquals(1, schema.columns().size());
        assertEquals("user_id", schema.columns().get(0).field());

        // 3. executeSql enforces limit+1 maxRows, marks truncated=true, and disambiguates colliding column labels (id, id, id_2 -> id, id_2, id_2_2)
        ResultSet sqlRs = mock(ResultSet.class);
        ResultSetMetaData sqlMeta = mock(ResultSetMetaData.class);
        when(stmt.execute("SELECT 1 AS id, 2 AS id, 3 AS id_2")).thenReturn(true);
        when(stmt.getResultSet()).thenReturn(sqlRs);
        when(sqlRs.getMetaData()).thenReturn(sqlMeta);
        when(sqlMeta.getColumnCount()).thenReturn(3);
        when(sqlMeta.getColumnLabel(1)).thenReturn("id");
        when(sqlMeta.getColumnLabel(2)).thenReturn("id");
        when(sqlMeta.getColumnLabel(3)).thenReturn("id_2");
        when(sqlRs.next()).thenReturn(true, true, true, false);
        when(sqlRs.getObject(1)).thenReturn(10, 20, 30);
        when(sqlRs.getObject(2)).thenReturn("a", "b", "c");
        when(sqlRs.getObject(3)).thenReturn("x", "y", "z");

        DorisSqlQueryResponse resp = service.executeSql(1L, "doris-5",
                new DorisSqlQueryRequest("SELECT 1 AS id, 2 AS id, 3 AS id_2;", null, 2));
        verify(stmt).setMaxRows(3);
        assertEquals("SELECT", resp.statementType());
        assertEquals("feature_db", resp.database());
        assertEquals(List.of("id", "id_2", "id_2_2"), resp.columns());
        assertEquals(2, resp.rowCount());
        assertTrue(resp.truncated());
        assertEquals("10", resp.rows().get(0).get("id"));
        assertEquals("a", resp.rows().get(0).get("id_2"));
        assertEquals("x", resp.rows().get(0).get("id_2_2"));

        // 3b. Explicit empty database ("") clears defaultDatabase instead of falling back to "feature_db"
        when(stmt.execute("SHOW DATABASES")).thenReturn(false);
        DorisSqlQueryResponse noDbResp = service.executeSql(1L, "doris-5",
                new DorisSqlQueryRequest("SHOW DATABASES", "", 50));
        assertEquals("", noDbResp.database());

        // 4. SQLException scrubs Doris secret password before propagating
        when(stmt.execute("SELECT broken FROM missing")).thenThrow(
                new SQLException("Connect denied using password=TopSecretDoris5Pwd! on host 127.0.0.1"));
        BdpException sqlErr = assertThrows(BdpException.class,
                () -> service.executeSql(1L, "doris-5", new DorisSqlQueryRequest("SELECT broken FROM missing", "feature_db", 50)));
        assertEquals("DORIS_SQL_EXECUTION_FAILED", sqlErr.getErrorCode());
        assertFalse(sqlErr.getMessage().contains("TopSecretDoris5Pwd!"));
    }
}
