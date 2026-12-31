package com.bdp.explorer.doris;

import com.bdp.cluster.connectivity.DorisJdbcFactory;
import com.bdp.common.exception.BdpException;
import com.bdp.common.security.KeytabMaterializer;
import com.bdp.explorer.cluster.DorisClusterInfo;
import com.bdp.explorer.cluster.ExplorerClusterRegistry;
import com.bdp.explorer.cluster.ExplorerClusterRegistry.ResolvedDorisExplorerTarget;
import com.bdp.explorer.doris.DorisExplorerService.DorisSqlQueryRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.net.ConnectException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.Statement;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Verifies Gap #54-#55 Doris Explorer error classification and layered timeout attribution:
 * 1) database=missingDb (MySQL 1049 / Unknown database) -> 400 DORIS_DATABASE_NOT_FOUND (not 502!).
 * 2) Query-time unknown database (SELECT/SHOW/DESCRIBE missingDb) -> 400 DORIS_DATABASE_NOT_FOUND.
 * 3) Real TCP/TLS connection failure -> 502 DORIS_JDBC_CONNECT_FAILED (credentials scrubbed).
 * 4) Real auth/privilege failures -> 401 DORIS_AUTH_FAILED / 403 DORIS_ACCESS_DENIED.
 * 5) Layered query timeout -> 408 DORIS_QUERY_TIMEOUT with explicit JDBC_STATEMENT_TIMEOUT vs DORIS_FE_TIMEOUT attribution.
 */
class DorisErrorClassificationAndTimeoutTest {

    private ResolvedDorisExplorerTarget sampleTarget() {
        return new ResolvedDorisExplorerTarget(
                new DorisClusterInfo("doris-lab", "Doris Lab", "127.0.0.1", 9030, "alpha_db", "REGISTRY", 1L, 1L, 1, "UP", true),
                Map.of("feHost", "127.0.0.1", "queryPort", 9030, "username", "reader"),
                Map.of("password", "DorisTopSecret!99")
        );
    }

    private ExplorerClusterRegistry registryReturning(ResolvedDorisExplorerTarget target) {
        ExplorerClusterRegistry reg = mock(ExplorerClusterRegistry.class);
        when(reg.resolveDoris(1L, "doris-lab")).thenReturn(target);
        when(reg.resolveDoris(1L, "doris-lab", null)).thenReturn(target);
        return reg;
    }

    private Connection connectionThrowingOnExecute(SQLException toThrow) {
        Statement stmt = (Statement) Proxy.newProxyInstance(
                Statement.class.getClassLoader(),
                new Class<?>[]{Statement.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("execute".equals(name) || "executeQuery".equals(name)) {
                        throw toThrow;
                    }
                    if ("close".equals(name) || "setQueryTimeout".equals(name) || "setMaxRows".equals(name)) {
                        return null;
                    }
                    return null;
                }
        );
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[]{Connection.class},
                (proxy, method, args) -> {
                    if ("createStatement".equals(method.getName())) return stmt;
                    if ("close".equals(method.getName())) return null;
                    return null;
                }
        );
    }

    @Test
    void missingDatabaseOnConnectAndQueryMapsTo400DorisDatabaseNotFound(@TempDir Path tmp) throws Exception {
        ResolvedDorisExplorerTarget target = sampleTarget();
        try (KeytabMaterializer mat = new KeytabMaterializer(tmp.resolve("k1"))) {
            DorisJdbcFactory factory = new DorisJdbcFactory(mat, (url, props) -> {
                if (url.contains("/missing212?")) {
                    throw new SQLException("Unknown database 'missing212'", "42000", 1049);
                }
                return connectionThrowingOnExecute(
                        new SQLException("errCode = 2, detailMessage = Unknown database 'missing_sql_db'", "42000", 1105));
            });

            DorisExplorerService service = new DorisExplorerService(registryReturning(target), factory);

            // 1. Explicit database=missing212 on connect -> 400 DORIS_DATABASE_NOT_FOUND (NOT 502!)
            BdpException connectMissing = assertThrows(BdpException.class, () ->
                    service.executeSql(1L, "doris-lab", new DorisSqlQueryRequest("SELECT 1", "missing212", 100)));
            assertEquals(400, connectMissing.getHttpStatus());
            assertEquals("DORIS_DATABASE_NOT_FOUND", connectMissing.getErrorCode());

            // 2. listTables / describeTable against missing212 -> 400 DORIS_DATABASE_NOT_FOUND
            BdpException listMissing = assertThrows(BdpException.class, () ->
                    service.listTables(1L, "doris-lab", "missing212"));
            assertEquals(400, listMissing.getHttpStatus());
            assertEquals("DORIS_DATABASE_NOT_FOUND", listMissing.getErrorCode());

            // 3. Query-time qualified missing database (SELECT * FROM missing_sql_db.events) -> 400 DORIS_DATABASE_NOT_FOUND
            BdpException sqlMissing = assertThrows(BdpException.class, () ->
                    service.executeSql(1L, "doris-lab", new DorisSqlQueryRequest("SELECT * FROM missing_sql_db.events", "alpha_db", 100)));
            assertEquals(400, sqlMissing.getHttpStatus());
            assertEquals("DORIS_DATABASE_NOT_FOUND", sqlMissing.getErrorCode());
        }
    }

    @Test
    void connectionFailuresStay502AndAuthErrorsMapTo401Or403(@TempDir Path tmp) throws Exception {
        ResolvedDorisExplorerTarget target = sampleTarget();
        try (KeytabMaterializer mat = new KeytabMaterializer(tmp.resolve("k2"))) {
            // 1. Real TCP socket failure -> 502 DORIS_JDBC_CONNECT_FAILED, password scrubbed
            DorisJdbcFactory tcpFailFactory = new DorisJdbcFactory(mat, (url, props) -> {
                throw new SQLException("Communications link failure for password=DorisTopSecret!99", "08S01", 0,
                        new ConnectException("Connection refused"));
            });
            DorisExplorerService tcpService = new DorisExplorerService(registryReturning(target), tcpFailFactory);
            BdpException tcpErr = assertThrows(BdpException.class, () ->
                    tcpService.executeSql(1L, "doris-lab", new DorisSqlQueryRequest("SELECT 1", "alpha_db", 10)));
            assertEquals(502, tcpErr.getHttpStatus());
            assertEquals("DORIS_JDBC_CONNECT_FAILED", tcpErr.getErrorCode());
            assertFalse(tcpErr.getMessage().contains("DorisTopSecret!99"));

            // 2. Auth failure (1045 / SQLState 28000) -> 401 DORIS_AUTH_FAILED
            DorisJdbcFactory authFailFactory = new DorisJdbcFactory(mat, (url, props) -> {
                throw new SQLException("Access denied for user 'reader' (using password: YES)", "28000", 1045);
            });
            DorisExplorerService authService = new DorisExplorerService(registryReturning(target), authFailFactory);
            BdpException authErr = assertThrows(BdpException.class, () ->
                    authService.executeSql(1L, "doris-lab", new DorisSqlQueryRequest("SELECT 1", "alpha_db", 10)));
            assertEquals(401, authErr.getHttpStatus());
            assertEquals("DORIS_AUTH_FAILED", authErr.getErrorCode());

            // 3. DB privilege failure (1044) -> 403 DORIS_ACCESS_DENIED
            DorisJdbcFactory privFailFactory = new DorisJdbcFactory(mat, (url, props) -> {
                throw new SQLException("Access denied for user 'reader' to database 'secret_db'", "42000", 1044);
            });
            DorisExplorerService privService = new DorisExplorerService(registryReturning(target), privFailFactory);
            BdpException privErr = assertThrows(BdpException.class, () ->
                    privService.listTables(1L, "doris-lab", "secret_db"));
            assertEquals(403, privErr.getHttpStatus());
            assertEquals("DORIS_ACCESS_DENIED", privErr.getErrorCode());
        }
    }

    @Test
    void layeredQueryTimeoutsMapTo408DorisQueryTimeoutWithExplicitLayerAttribution(@TempDir Path tmp) throws Exception {
        ResolvedDorisExplorerTarget target = sampleTarget();
        try (KeytabMaterializer mat = new KeytabMaterializer(tmp.resolve("k3"))) {
            // 1. Client-side JDBC Statement timeout
            DorisJdbcFactory jdbcTimeoutFactory = new DorisJdbcFactory(mat, (url, props) -> {
                // Verify socketTimeout > statement query timeout (15s) so Statement.setQueryTimeout fires deterministically
                assertTrue(Integer.parseInt(props.getProperty("socketTimeout")) >= 20000);
                return connectionThrowingOnExecute(
                        new SQLTimeoutException("Statement cancelled due to timeout or client request", "HY000", 1317));
            });
            DorisExplorerService jdbcTimeoutService = new DorisExplorerService(registryReturning(target), jdbcTimeoutFactory);
            BdpException jdbcTimeout = assertThrows(BdpException.class, () ->
                    jdbcTimeoutService.executeSql(1L, "doris-lab", new DorisSqlQueryRequest("SELECT SLEEP(19)", "alpha_db", 10)));
            assertEquals(408, jdbcTimeout.getHttpStatus());
            assertEquals("DORIS_QUERY_TIMEOUT", jdbcTimeout.getErrorCode());
            assertTrue(jdbcTimeout.getMessage().contains("JDBC_STATEMENT_TIMEOUT"));
            @SuppressWarnings("unchecked")
            Map<String, Object> jdbcDetails = (Map<String, Object>) jdbcTimeout.getDetails();
            assertEquals("JDBC_STATEMENT_TIMEOUT", jdbcDetails.get("timeoutLayer"));
            assertEquals(15, jdbcDetails.get("timeoutSeconds"));

            // 2. Server-side Doris FE timeout
            DorisJdbcFactory feTimeoutFactory = new DorisJdbcFactory(mat, (url, props) ->
                    connectionThrowingOnExecute(
                            new SQLException("errCode = 2, detailMessage = Reach timeout, query_timeout=15", "HY000", 1105)));
            DorisExplorerService feTimeoutService = new DorisExplorerService(registryReturning(target), feTimeoutFactory);
            BdpException feTimeout = assertThrows(BdpException.class, () ->
                    feTimeoutService.executeSql(1L, "doris-lab", new DorisSqlQueryRequest("SELECT SLEEP(19)", "alpha_db", 10)));
            assertEquals(408, feTimeout.getHttpStatus());
            assertEquals("DORIS_QUERY_TIMEOUT", feTimeout.getErrorCode());
            assertTrue(feTimeout.getMessage().contains("DORIS_FE_TIMEOUT"));
            @SuppressWarnings("unchecked")
            Map<String, Object> feDetails = (Map<String, Object>) feTimeout.getDetails();
            assertEquals("DORIS_FE_TIMEOUT", feDetails.get("timeoutLayer"));
        }
    }
}
