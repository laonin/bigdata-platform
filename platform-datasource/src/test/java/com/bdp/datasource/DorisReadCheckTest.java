package com.bdp.datasource;

import com.bdp.cluster.connectivity.ClusterPhysicalProber;
import com.bdp.cluster.connectivity.DorisJdbcFactory;
import com.bdp.cluster.dto.ClusterRequest;
import com.bdp.cluster.dto.EnvironmentRequest;
import com.bdp.cluster.repository.BdpStorageCoordinateLockRepository;
import com.bdp.cluster.service.ClusterService;
import com.bdp.cluster.service.EnvironmentService;
import com.bdp.cluster.service.MaintenanceGateService;
import com.bdp.common.domain.DatasourceType;
import com.bdp.common.exception.BdpException;
import com.bdp.common.security.KeytabMaterializer;
import com.bdp.datasource.dto.DatasourceRequest;
import com.bdp.datasource.repository.BdpDatasourceRepository;
import com.bdp.datasource.service.DatasourceService;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.sql.DriverManager;
import java.util.Map;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = {DatasourceTestApplication.class, DorisReadCheckTest.Fixture.class}, properties = {
        "spring.jpa.hibernate.ddl-auto=validate", "bdp.security.dev-mode=false",
        "bdp.security.master-key=0123456789abcdef0123456789abcdef", "bdp.upgrade.runner.enabled=false"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DorisReadCheckTest {
    private static final String URL = "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE";
    private static final String PASSWORD = UUID.randomUUID().toString();

    @TestConfiguration
    static class Fixture {
        String identity = "doris-r152";
        @Bean @Primary
        ClusterPhysicalProber stubIdentity() {
            return (code, type, version, config, secrets) ->
                    new ClusterPhysicalProber.ProbeOutcome(true, "UP", identity, "1", "OK", 1, Map.of());
        }
        @Bean @Primary
        DorisJdbcFactory syntheticJdbc(KeytabMaterializer materializer) {
            return new DorisJdbcFactory(materializer, (url, props) -> DriverManager.getConnection(
                    URL, props.getProperty("user"), props.getProperty("password")));
        }
    }

    @Autowired Fixture fixture;
    @Autowired MaintenanceGateService gate;
    @Autowired EnvironmentService environments;
    @Autowired ClusterService clusters;
    @Autowired DatasourceService service;
    @Autowired BdpDatasourceRepository sources;
    @Autowired BdpStorageCoordinateLockRepository locks;
    private Long env;
    private Long cluster;

    @BeforeAll
    void prepare() throws Exception {
        try (var c = DriverManager.getConnection(URL + ";DB_CLOSE_DELAY=-1", "sa", "");
             var s = c.createStatement()) {
            s.execute("CREATE SCHEMA qa152");
            s.execute("CREATE USER reader PASSWORD '" + PASSWORD + "'");
            s.execute("CREATE TABLE qa152.allowed(user_id BIGINT)");
            s.execute("CREATE TABLE qa152.rebind152(user_id BIGINT)");
            s.execute("GRANT SELECT ON qa152.rebind152 TO reader");
            s.execute("CREATE TABLE qa152.badcols(other_id BIGINT)");
            s.execute("CREATE TABLE qa152.denied(user_id BIGINT)");
            s.execute("GRANT SELECT ON qa152.allowed TO reader");
            s.execute("GRANT SELECT ON qa152.badcols TO reader");
        }
        gate.unlockGate(Map.of("test", "ready"));
        EnvironmentRequest environment = new EnvironmentRequest();
        environment.setEnvCode("qa152");
        environment.setEnvName("QA 152");
        env = environments.create(environment).getId();
        ClusterRequest request = new ClusterRequest();
        request.setClusterCode("source152");
        request.setClusterName("QA 152");
        request.setClusterType("DORIS");
        request.setConnectionConfig(Map.of("feHost", "stub.invalid", "database", "qa152", "username", "reader"));
        request.setSecretConfig(Map.of("password", PASSWORD));
        request.setVerifyNow(true);
        request.setStatus("ACTIVE");
        cluster = clusters.createCluster(env, request).getId();
    }

    private DatasourceRequest request(String table) {
        var req = new DatasourceRequest();
        req.setClusterId(cluster);
        req.setDatasourceType(DatasourceType.DORIS);
        req.setDatasourceCode("asset_" + table);
        req.setDatasourceName("QA " + table);
        req.setTableName(table);
        req.setSchemaMetadata(Map.of("fields", Map.of("user_id", "BIGINT")));
        req.setVerifyConnectivity(true);
        return req;
    }

    @ParameterizedTest
    @CsvSource({"missing,DORIS_TABLE_MISSING", "badcols,DORIS_COLUMN_MISSING", "denied,DORIS_READ_DENIED"})
    void refusesInvalidTableWithoutPersistence(String table, String reason) {
        var req = request(table);
        long rows = sources.count(), coordinates = locks.count();
        var probe = service.testConnection(env, req);
        assertAll(
                () -> assertFalse(probe.reachable(), probe.diagnostic()),
                () -> assertEquals(reason, probe.diagnostic()),
                () -> assertEquals(reason, assertThrows(BdpException.class, () -> service.create(env, req)).getErrorCode()),
                () -> assertEquals(rows, sources.count()),
                () -> assertEquals(coordinates, locks.count()));
    }

    @Test
    void rejectsIdentityDriftBeforeActivating() {
        fixture.identity = "another-doris";
        try {
            var req = request("drift");
            req.setTableName("allowed");
            assertEquals("DORIS_IDENTITY_MISMATCH", service.testConnection(env, req).diagnostic());
            assertEquals("DORIS_IDENTITY_MISMATCH", assertThrows(BdpException.class,
                    () -> service.create(env, req)).getErrorCode());
        } finally {
            fixture.identity = "doris-r152";
        }
    }

    @Test
    void acceptsReadableEmptyTable() {
        var req = request("allowed");
        assertTrue(service.testConnection(env, req).reachable());
        var created = service.create(env, req);
        assertEquals("ACTIVE", created.getStatus());
        assertTrue(created.isPhysicalVerified());
    }

    @Test
    void checksCandidateColumnsAndRejectsInvalidIdentifiers() {
        var req = request("allowed");
        req.setSchemaMetadata(Map.of());
        assertEquals("DORIS_TABLE_READABLE", service.testConnection(env, req).diagnostic());
        req.setCandidateDimensions(List.of("user_id", "absent"));
        assertEquals("DORIS_COLUMN_MISSING", service.testConnection(env, req).diagnostic());
        req.setCandidateDimensions(List.of("user_id`"));
        assertEquals("DORIS_MAPPING_INVALID", service.testConnection(env, req).diagnostic());
        req.setCandidateDimensions(List.of("user_id"));
        assertEquals("DORIS_FIELDS_READABLE", service.testConnection(env, req).diagnostic());
        req.setSecretConfig(Map.of("password", "******"));
        assertEquals("DORIS_MASKED_SECRET", service.testConnection(env, req).diagnostic());
    }

    @Test
    void failedRebindKeepsVersionAndLock() {
        var req = request("rebind152");
        var original = service.create(env, req);
        long before = locks.count();
        var patch = new DatasourceRequest();
        patch.setTableName("badcols");
        patch.setConnectionConfig(Map.of("table", "badcols"));
        assertEquals("DORIS_COLUMN_MISSING", assertThrows(BdpException.class,
                () -> service.update(env, original.getId(), patch)).getErrorCode());
        assertEquals(original.getVersion(), service.getById(env, original.getId()).getVersion());
        assertEquals("rebind152", service.getById(env, original.getId()).getTableName());
        assertEquals(before, locks.count());
    }

    @Test
    void skippingReadCannotCreateAnActiveSource() {
        var req = request("skipped");
        req.setVerifyConnectivity(false);
        var stored = service.create(env, req);
        assertFalse(stored.isPhysicalVerified());
        assertEquals("PENDING_VERIFICATION", stored.getStatus());
        req.setStatus("ACTIVE");
        assertEquals("DATASOURCE_VERIFICATION_REQUIRED", assertThrows(BdpException.class,
                () -> service.update(env, stored.getId(), req)).getErrorCode());
    }
}
