package com.bdp.cluster.upgrade;

import com.bdp.cluster.ClusterTestApplication;
import com.bdp.cluster.connectivity.ClusterPhysicalProber;
import com.bdp.cluster.dto.ResolvedClusterConfig;
import com.bdp.cluster.entity.BdpClusterEntity;
import com.bdp.cluster.repository.BdpClusterRepository;
import com.bdp.cluster.repository.BdpStorageCoordinateLockRepository;
import com.bdp.cluster.service.ClusterService;
import com.bdp.cluster.service.MaintenanceGateService;
import com.bdp.common.exception.BdpException;
import com.bdp.common.security.SecretCipher;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(
        classes = {ClusterTestApplication.class, UpgradeBackfillRunnerIntegrationTest.UpgradeProberConfig.class},
        properties = {
                "spring.jpa.hibernate.ddl-auto=validate",
                "bdp.security.dev-mode=false",
                "bdp.security.master-key=fedcba9876543210fedcba9876543210",
                "bdp.upgrade.runner.enabled=false"
        }
)
class UpgradeBackfillRunnerIntegrationTest {

    @TestConfiguration
    static class UpgradeProberConfig {
        @Bean
        com.bdp.common.spi.VerifiedDatasourceResolver testResolver(JdbcTemplate jdbc, ToggleableLegacyProber probe) {
            return (env, id) -> {
                if (probe.rejectSink.get()) throw new IllegalStateException("Workload resolution failed");
                return jdbc.queryForObject("""
                        SELECT datasource_type, table_name FROM bdp_datasource
                        WHERE environment_id=? AND id=? AND status='ACTIVE' AND physical_verified=1
                        """, (rs, row) -> {
                    var spec = new com.bdp.common.dto.flink.ResolvedStorageSpecDto();
                    spec.setDatasourceId(id);
                    spec.setDatasourceType(rs.getString(1));
                    spec.setTableName(rs.getString(2));
                    return spec;
                }, env, id);
            };
        }

        @Bean
        @Primary
        ToggleableLegacyProber toggleableLegacyProber() {
            return new ToggleableLegacyProber();
        }
    }

    static class ToggleableLegacyProber implements ClusterPhysicalProber {
        final AtomicBoolean rejectSink = new AtomicBoolean();
        final AtomicBoolean dorisReachable = new AtomicBoolean(false);

        @Override
        public ProbeOutcome probe(String clusterCode,
                                  String clusterType,
                                  int configVersion,
                                  Map<String, Object> connectionConfig,
                                  Map<String, Object> secretConfig) {
            if ("DORIS".equalsIgnoreCase(clusterType) && !dorisReachable.get()) {
                return new ProbeOutcome(false, "DOWN", null, null, "Doris FE offline during cutover window", 10L, Map.of());
            }
            return switch (clusterType) {
                case "KAFKA" -> new ProbeOutcome(true, "UP", "kafka-legacy-id-01", "4.4.0", "OK", 5L, Map.of());
                case "HBASE" -> new ProbeOutcome(true, "UP", "hbase-legacy-uuid-01", "3.0.1", "OK", 5L, Map.of());
                case "FLINK" -> new ProbeOutcome(true, "UP", "flink-legacy-rest-01", "2.3.1", "OK", 5L, Map.of());
                case "DORIS" -> new ProbeOutcome(true, "UP", "doris-legacy-fe-01", "4.2.0", "OK", 5L, Map.of());
                default -> new ProbeOutcome(false, "UNKNOWN", null, null, "Unknown", 1L, Map.of());
            };
        }
    }

    @Autowired
    private UpgradeBackfillRunner upgradeBackfillRunner;

    @Autowired
    private MaintenanceGateService maintenanceGateService;

    @Autowired
    private ClusterService clusterService;

    @Autowired
    private BdpClusterRepository clusterRepository;

    @Autowired
    private BdpStorageCoordinateLockRepository lockRepository;

    @Autowired
    private SecretCipher secretCipher;

    @Autowired
    private ToggleableLegacyProber prober;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    @org.springframework.test.annotation.DirtiesContext
    void migratesLegacyV1V2RowsEncryptsAndScrubsPlaintextPasswordsLocksCoordinatesAndUnlocksMaintenanceGateOnRetry() {
        assertTrue(maintenanceGateService.isLocked());
        jdbcTemplate.update("DELETE FROM bdp_system_state WHERE state_key=?", MaintenanceGateService.STATE_KEY);
        assertTrue(maintenanceGateService.isLocked());
        assertEquals(503, assertThrows(BdpException.class, maintenanceGateService::assertReadyForMutation).getHttpStatus());
        Long defaultEnvId = jdbcTemplate.queryForObject(
                "SELECT id FROM bdp_environment WHERE env_code = 'default'", Long.class);
        assertNotNull(defaultEnvId);

        // 1. Seed legacy V1/V2 rows (simulating post-V3 SQL state before Java UpgradeBackfillRunner runs)
        jdbcTemplate.update(
                "INSERT INTO bdp_component_instance (instance_code, component_type, display_name, version, endpoint_config, status) "
                        + "VALUES ('kafka-wsl-local', 'KAFKA', 'Legacy Kafka', '4.4.0', '{\"bootstrapServers\":\"127.0.0.1:9092\"}', 'UP')"
        );
        jdbcTemplate.update(
                "INSERT INTO bdp_component_instance (instance_code, component_type, display_name, version, endpoint_config, status) "
                        + "VALUES ('hbase-wsl-local', 'HBASE', 'Legacy HBase', '3.0.1', '{\"zkQuorum\":\"127.0.0.1\",\"zkPort\":2181}', 'UP')"
        );
        jdbcTemplate.update(
                "INSERT INTO bdp_component_instance (instance_code, component_type, display_name, version, endpoint_config, status) "
                        + "VALUES ('flink-wsl-local', 'FLINK', 'Legacy Flink', '2.3.1', '{\"restUrl\":\"http://127.0.0.1:8081\"}', 'UP')"
        );
        jdbcTemplate.update(
                "INSERT INTO bdp_component_instance (instance_code, component_type, display_name, version, endpoint_config, status) "
                        + "VALUES ('doris-wsl-local', 'DORIS', 'Legacy Doris', '4.2.0', '{\"feHost\":\"127.0.0.1\",\"queryPort\":9030,\"password\":\"LegacyComponentPass!\"}', 'UP')"
        );

        // Legacy datasources with NULL cluster_id, physical_verified = 0, and plaintext dorisPassword!
        jdbcTemplate.update(
                "INSERT INTO bdp_datasource (environment_id, datasource_code, datasource_name, datasource_type, event_format, connection_config, physical_verified, version, status) "
                        + "VALUES (?, 'kafka_fin_ledger_rt', 'Legacy Kafka DS', 'KAFKA', 'flat-json', "
                        + "'{\"bootstrapServers\":\"127.0.0.1:9092\",\"topic\":\"bdp_fin_ledger_rt\",\"saslPassword\":\"LegacyKafkaPw!\"}', 0, 1, 'ACTIVE')",
                defaultEnvId
        );
        jdbcTemplate.update(
                "INSERT INTO bdp_datasource (environment_id, datasource_code, datasource_name, datasource_type, connection_config, physical_verified, version, status) "
                        + "VALUES (?, 'doris_offline_ledger', 'Legacy Doris DS', 'DORIS', "
                        + "'{\"host\":\"127.0.0.1\",\"queryPort\":9030,\"database\":\"bdp_demo\",\"table\":\"fin_ledger\",\"username\":\"fin_user\",\"dorisPassword\":\"LegacyDorisPlainPw!\"}', 0, 1, 'ACTIVE')",
                defaultEnvId
        );

        // Legacy compute job without flink_cluster_id
        jdbcTemplate.update(
                "INSERT INTO bdp_compute_job (environment_id, job_code, job_name, flink_rest_url, datasource_ids_json, parallelism, status) "
                        + "VALUES (?, 'job_legacy_rt', 'Legacy RT Job', 'http://127.0.0.1:8081', '[1]', 2, 'CREATED')",
                defaultEnvId
        );

        jdbcTemplate.update("UPDATE bdp_compute_job SET updated_at=? WHERE job_code='job_legacy_rt'",
                java.sql.Timestamp.from(java.time.Instant.parse("2000-01-01T00:00:00Z")));
        java.time.Instant beforeLink = java.time.Instant.now().minusSeconds(1);
        // Legacy confirmed feature without sink_datasource_id pointing to HBASE target_table
        Long kafkaDsId = jdbcTemplate.queryForObject(
                "SELECT id FROM bdp_datasource WHERE datasource_code = 'kafka_fin_ledger_rt'", Long.class);
        jdbcTemplate.update(
                "INSERT INTO bdp_feature_meta (environment_id, feature_code, feature_name, version, datasource_id, source_table, dimensions_json, metric_type, window_type, storage_type, target_table, core_logic_summary, groovy_script, status) "
                        + "VALUES (?, 'user_usd_sum', 'User USD Sum', 1, ?, 'fin_ledger', '[\"user_id\"]', 'SUM', 'LIFETIME', 'HBASE', 'bdp_rt_feature_store', '{}', 'return 1', 1)",
                defaultEnvId, kafkaDsId
        );

        // 2. Run #1 while Doris is offline -> gate MUST stay LOCKED (HTTP 503 on assertReadyForMutation)
        prober.dorisReachable.set(false);
        UpgradeBackfillRunner.UpgradeBackfillReport firstReport = upgradeBackfillRunner.runUpgradeBackfill();
        assertFalse(firstReport.gateUnlocked(), "Gate must stay LOCKED while an active legacy datasource cluster is unreachable");
        assertTrue(maintenanceGateService.isLocked());
        BdpException lockedEx = assertThrows(BdpException.class, () -> maintenanceGateService.assertReadyForMutation());
        assertEquals("UPGRADE_MAINTENANCE_LOCKED", lockedEx.getErrorCode());
        assertEquals(503, lockedEx.getHttpStatus());

        // 3. Doris comes online -> Re-entrant Run #2 completes verification, locks coordinates, and unlocks gate!
        prober.dorisReachable.set(true);
        var missingFamily = upgradeBackfillRunner.runUpgradeBackfill();
        assertFalse(missingFamily.gateUnlocked());
        assertTrue(missingFamily.unresolvedDiagnostics().stream().anyMatch(d -> d.contains("columnFamily")));
        jdbcTemplate.update("""
                UPDATE bdp_cluster SET connection_config='{"zkQuorum":"127.0.0.1","zkPort":2181,"columnFamily":"history"}'
                WHERE cluster_type='HBASE'
                """);
        prober.rejectSink.set(true);
        var unresolved = upgradeBackfillRunner.runUpgradeBackfill();
        assertFalse(unresolved.gateUnlocked());
        assertTrue(unresolved.unresolvedDiagnostics().stream().anyMatch(d -> d.contains("Cannot resolve HBASE_SINK")));
        prober.rejectSink.set(false);
        UpgradeBackfillRunner.UpgradeBackfillReport secondReport = upgradeBackfillRunner.runUpgradeBackfill();
        assertTrue(secondReport.gateUnlocked(), "Re-entrant retry must unlock UPGRADE_MAINTENANCE_GATE once all clusters verify");
        assertFalse(maintenanceGateService.isLocked());
        assertDoesNotThrow(() -> maintenanceGateService.assertReadyForMutation());

        // 4. Verify plaintext passwords were completely scrubbed from connection_config and encrypted in secret_config
        Map<String, Object> dorisDsRow = jdbcTemplate.queryForMap(
                "SELECT cluster_id, connection_config, secret_config, table_name, physical_verified FROM bdp_datasource WHERE datasource_code = 'doris_offline_ledger'"
        );
        assertNotNull(dorisDsRow.get("cluster_id"));
        assertEquals("fin_ledger", dorisDsRow.get("table_name"));
        assertEquals(1, ((Number) dorisDsRow.get("physical_verified")).intValue());

        String scrubbedDorisConn = String.valueOf(dorisDsRow.get("connection_config"));
        assertFalse(scrubbedDorisConn.contains("LegacyDorisPlainPw!"), "Plaintext dorisPassword must be scrubbed");
        assertFalse(scrubbedDorisConn.contains("dorisPassword"), "dorisPassword key must be removed from connection_config");

        String encryptedDorisSec = String.valueOf(dorisDsRow.get("secret_config"));
        assertTrue(encryptedDorisSec.startsWith("v1:"), "Datasource secret_config must use AES-256-GCM v1: envelope");
        assertEquals("LegacyDorisPlainPw!", secretCipher.decryptJsonMap(encryptedDorisSec).get("password"));

        // Verify cluster secret_config also scrubbed & encrypted
        BdpClusterEntity dorisCluster = clusterRepository.findByClusterCode("doris-wsl-local").orElseThrow();
        assertEquals(BdpClusterEntity.STATUS_ACTIVE, dorisCluster.getStatus());
        assertEquals("doris-legacy-fe-01", dorisCluster.getPhysicalClusterId());
        assertFalse(dorisCluster.getConnectionConfig().contains("LegacyComponentPass!"));
        ResolvedClusterConfig resolvedDoris = clusterService.resolveDecryptedCluster(dorisCluster.getId());
        assertEquals("LegacyComponentPass!", resolvedDoris.secretConfig().get("password"));

        // Verify bdp_component_instance remained 100% untouched (read-only)
        Integer legacyCompCount = jdbcTemplate.queryForObject("SELECT COUNT(1) FROM bdp_component_instance", Integer.class);
        assertEquals(4, legacyCompCount);
        assertFalse(jdbcTemplate.queryForObject(
                "SELECT endpoint_config FROM bdp_component_instance WHERE instance_code='doris-wsl-local'",
                String.class).contains("LegacyComponentPass!"));

        // Verify bdp_compute_job.flink_cluster_id and bdp_feature_meta.sink_datasource_id were backfilled
        Long linkedFlinkClusterId = jdbcTemplate.queryForObject(
                "SELECT flink_cluster_id FROM bdp_compute_job WHERE job_code = 'job_legacy_rt'", Long.class);
        assertNotNull(linkedFlinkClusterId);
        java.time.Instant linkedAt = jdbcTemplate.queryForObject(
                "SELECT updated_at FROM bdp_compute_job WHERE job_code='job_legacy_rt'", java.sql.Timestamp.class).toInstant();
        assertTrue(!linkedAt.isBefore(beforeLink) && !linkedAt.isAfter(java.time.Instant.now().plusSeconds(1)));

        Long linkedSinkDsId = jdbcTemplate.queryForObject(
                "SELECT sink_datasource_id FROM bdp_feature_meta WHERE feature_code = 'user_usd_sum'", Long.class);
        assertNotNull(linkedSinkDsId);
        assertTrue(jdbcTemplate.queryForObject("SELECT connection_config FROM bdp_datasource WHERE id=?",
                String.class, linkedSinkDsId).contains("history"));

        // Verify canonical storage coordinate locks exist for Kafka, Doris, and auto-created HBase sink
        assertTrue(lockRepository.existsById("KAFKA::kafka-legacy-id-01::-::bdp_fin_ledger_rt"));
        assertTrue(lockRepository.existsById("DORIS::doris-legacy-fe-01::bdp_demo::fin_ledger"));
        assertTrue(lockRepository.existsById("HBASE::hbase-legacy-uuid-01::default::bdp_rt_feature_store"));
    }

    @Test
    @org.springframework.test.annotation.DirtiesContext
    void disabledUnreferencedClusterIsPreservedButAnActiveReferenceBlocks() {
        jdbcTemplate.update("""
                INSERT INTO bdp_cluster(environment_id,cluster_code,cluster_name,cluster_type,connection_config,status)
                SELECT id,'paused','Paused','FLINK','{"deploymentMode":"SESSION_REST","restUrl":"http://paused:8081"}','DISABLED'
                FROM bdp_environment WHERE env_code='default'
                """);
        assertTrue(upgradeBackfillRunner.runUpgradeBackfill().gateUnlocked());
        var cluster = clusterRepository.findByClusterCode("paused").orElseThrow();
        assertEquals("DISABLED",cluster.getStatus());
        jdbcTemplate.update("""
                INSERT INTO bdp_compute_job(environment_id,job_code,job_name,flink_cluster_id,datasource_ids_json,status)
                VALUES (?,'running','Running',?,'[]','RUNNING')
                """, cluster.getEnvironmentId(),cluster.getId());
        assertFalse(upgradeBackfillRunner.runUpgradeBackfill().gateUnlocked());
        assertEquals("DISABLED",clusterRepository.findByClusterCode("paused").orElseThrow().getStatus());

        // Force the full retry path with an unreachable, unrelated pending cluster.
        jdbcTemplate.update("UPDATE bdp_compute_job SET status='CANCELED' WHERE job_code='running'");
        jdbcTemplate.update("""
                INSERT INTO bdp_cluster(environment_id,cluster_code,cluster_name,cluster_type,connection_config,status)
                VALUES (?,'unused-doris','Unused','DORIS','{"feHost":"unreachable","username":"user"}','PENDING_VERIFICATION')
                """, cluster.getEnvironmentId());
        prober.dorisReachable.set(false);
        assertTrue(upgradeBackfillRunner.runUpgradeBackfill().gateUnlocked());
        assertEquals("PENDING_VERIFICATION",clusterRepository.findByClusterCode("unused-doris").orElseThrow().getStatus());
        assertEquals("DISABLED",clusterRepository.findByClusterCode("paused").orElseThrow().getStatus());
    }

    @Test
    @org.springframework.test.annotation.DirtiesContext
    void unreachableClusterWithoutDatasourcesAndBrokenJobLinkKeepGateLocked() {
        prober.dorisReachable.set(false);
        jdbcTemplate.update("""
                INSERT INTO bdp_component_instance (instance_code, component_type, display_name, endpoint_config, status)
                VALUES ('orphan-doris', 'DORIS', 'Orphan Doris', '{"feHost":"host","username":"user"}', 'DOWN')
                """);
        assertFalse(upgradeBackfillRunner.runUpgradeBackfill().gateUnlocked());
        assertTrue(maintenanceGateService.isLocked());
        prober.dorisReachable.set(true);
        jdbcTemplate.update("""
                INSERT INTO bdp_compute_job (environment_id, job_code, job_name, datasource_ids_json)
                SELECT id, 'unlinked', 'Unlinked', '[]' FROM bdp_environment WHERE env_code='default'
                """);
        assertFalse(upgradeBackfillRunner.runUpgradeBackfill().gateUnlocked());
        assertTrue(maintenanceGateService.isLocked());
        jdbcTemplate.update("DELETE FROM bdp_compute_job WHERE job_code='unlinked'");
        assertTrue(upgradeBackfillRunner.runUpgradeBackfill().gateUnlocked());
        jdbcTemplate.execute("ALTER TABLE bdp_feature_meta RENAME TO missing_features");
        assertThrows(org.springframework.dao.DataAccessException.class, upgradeBackfillRunner::runUpgradeBackfill);
        assertTrue(maintenanceGateService.isLocked());
    }

    @Test
    @org.springframework.test.annotation.DirtiesContext
    void migratesLegacyPublicClusterCredentialsAndRequiresFreshVerification() {
        prober.dorisReachable.set(false);
        jdbcTemplate.update("""
                INSERT INTO bdp_cluster (environment_id,cluster_code,cluster_name,cluster_type,connection_config,
                    physical_cluster_id,status)
                SELECT id,'old-credentials','Old credentials','DORIS',
                    '{"feHost":"host","username":"user","password":"legacy-value"}','old-id','ACTIVE'
                FROM bdp_environment WHERE env_code='default'
                """);
        var old = clusterRepository.findByClusterCode("old-credentials").orElseThrow();
        jdbcTemplate.update("""
                INSERT INTO bdp_datasource(environment_id,cluster_id,datasource_code,datasource_name,datasource_type,
                    connection_config,table_name,physical_verified,version,status)
                VALUES (?,?,'legacy-facts','Legacy facts','DORIS','{"database":"dwh","tableName":"facts"}','facts',0,1,'ACTIVE')
                """, old.getEnvironmentId(), old.getId());
        assertThrows(BdpException.class, () -> clusterService.toPublicResponse(old, "default"));
        assertFalse(upgradeBackfillRunner.runUpgradeBackfill().gateUnlocked());
        var pending = clusterRepository.findById(old.getId()).orElseThrow();
        assertNull(pending.getPhysicalClusterId());
        assertEquals("PENDING_VERIFICATION", pending.getStatus());
        assertFalse(pending.getConnectionConfig().contains("legacy-value"));
        assertEquals("legacy-value", secretCipher.decryptJsonMap(pending.getSecretConfig()).get("password"));
        prober.dorisReachable.set(true);
        assertTrue(upgradeBackfillRunner.runUpgradeBackfill().gateUnlocked());
        assertEquals("doris-legacy-fe-01", clusterRepository.findById(old.getId()).orElseThrow().getPhysicalClusterId());
    }

    @Test
    @org.springframework.test.annotation.DirtiesContext
    void migratesOrdinaryDorisFeatureAndDraftOnceAndFencesAmbiguity() {
        prober.dorisReachable.set(true);
        long env = jdbcTemplate.queryForObject("SELECT id FROM bdp_environment WHERE env_code='default'", Long.class);
        jdbcTemplate.update("""
                INSERT INTO bdp_datasource(environment_id, datasource_code, datasource_name, datasource_type,
                    connection_config, table_name, status) VALUES (?, 'legacy', 'Legacy', 'DORIS',
                    '{"feHost":"localhost","database":"warehouse","tableName":"totals"}','totals','ACTIVE')
                """, env);
        long original = jdbcTemplate.queryForObject("SELECT id FROM bdp_datasource WHERE datasource_code='legacy'", Long.class);
        jdbcTemplate.update("""
                INSERT INTO bdp_feature_meta(environment_id,feature_code,feature_name,datasource_id,source_table,
                    dimensions_json,metric_type,window_type,storage_type,target_table,core_logic_summary,groovy_script,sink_datasource_id)
                VALUES (?, 'total','Total',1,'events','[]','SUM','LIFETIME','DORIS','totals','{}','return 1',?)
                """, env, original);
        String insertDraft = """
                INSERT INTO bdp_feature_draft(environment_id,draft_id,datasource_id,request_snapshot_json,
                    core_logic_summary_json,groovy_script,validation_result_json)
                VALUES (?,?,1,'{"storageType":"DORIS","targetTable":"totals"}','{}','return 1','{}')
                """;
        jdbcTemplate.update(insertDraft, env, "first");
        jdbcTemplate.update("""
                INSERT INTO bdp_compute_job(environment_id,job_code,job_name,flink_rest_url,datasource_ids_json,sink_ids_json,job_config_json)
                VALUES (?,'legacy-job','Legacy Job','http://localhost:8081','[]',?,
                  '{"stateTtlDays":405,"secret":{"token":"old"},"attemptToken":"old","platformCallbackUrl":"https://user:old@test"}')
                """,env,"[" + original + "]");
        assertTrue(upgradeBackfillRunner.runUpgradeBackfill().gateUnlocked());
        Long sink = jdbcTemplate.queryForObject("SELECT id FROM bdp_datasource WHERE datasource_type='DORIS_SINK'", Long.class);
        assertNotEquals(original, sink);
        assertEquals("[" + sink + "]", jdbcTemplate.queryForObject("SELECT sink_ids_json FROM bdp_compute_job",String.class));
        assertEquals("{\"stateTtlDays\":405}", jdbcTemplate.queryForObject("SELECT job_config_json FROM bdp_compute_job",String.class));
        assertEquals(sink, jdbcTemplate.queryForObject("SELECT sink_datasource_id FROM bdp_feature_meta", Long.class));
        assertEquals(sink, jdbcTemplate.queryForObject("SELECT sink_datasource_id FROM bdp_feature_draft", Long.class));
        assertTrue(jdbcTemplate.queryForObject("SELECT request_snapshot_json FROM bdp_feature_draft", String.class)
                .contains("\"sinkDatasourceId\":" + sink));
        assertTrue(upgradeBackfillRunner.runUpgradeBackfill().gateUnlocked());
        assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM bdp_datasource WHERE datasource_type='DORIS_SINK'", Integer.class));
        jdbcTemplate.update("""
                INSERT INTO bdp_datasource(environment_id,cluster_id,datasource_code,datasource_name,datasource_type,
                    connection_config,table_name,status)
                SELECT environment_id,cluster_id,'other','Other','DORIS','{"database":"other","tableName":"totals"}',
                    'totals','ACTIVE' FROM bdp_datasource WHERE id=?
                """, original);
        jdbcTemplate.update(insertDraft, env, "by-id");
        jdbcTemplate.update("""
                UPDATE bdp_feature_draft SET sink_datasource_id=?, request_snapshot_json='{"storageType":"DORIS"}'
                WHERE draft_id='by-id'
                """, original);
        jdbcTemplate.update(insertDraft, env, "ambiguous");
        var report = upgradeBackfillRunner.runUpgradeBackfill();
        assertFalse(report.gateUnlocked());
        assertTrue(maintenanceGateService.isLocked());
        assertTrue(report.unresolvedDiagnostics().stream().anyMatch(d -> d.contains("ambiguous")));
        assertEquals(sink, jdbcTemplate.queryForObject(
                "SELECT sink_datasource_id FROM bdp_feature_draft WHERE draft_id='by-id'", Long.class));
        assertNull(jdbcTemplate.queryForObject("SELECT sink_datasource_id FROM bdp_feature_draft WHERE draft_id='ambiguous'", Long.class));
    }
}
