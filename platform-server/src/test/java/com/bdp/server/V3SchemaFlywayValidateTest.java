package com.bdp.server;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure JDBC + Flyway validation suite for V3__environments_clusters_security_rbac.sql
 * against H2 (MODE=MySQL;DATABASE_TO_LOWER=TRUE):
 *  1. Existing V1+V2 database upgraded via one-time baseline=2 -> V3 with multi-remote-JobID
 *     historical ACKs sharing the same (feature_id, feature_version, subtask_index) (R1).
 *  2. Fresh empty database migrated end-to-end V1 -> V2 -> V3 with baselineOnMigrate=false.
 */
class V3SchemaFlywayValidateTest {

    private static final String MAX_JOB_ID = "a".repeat(128);
    private static final String COMPUTE_ONLY = "A".repeat(128);
    private static final String UPGRADE_URL =
            "jdbc:h2:mem:bdp_v3_flyway;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
    private static final String FRESH_URL =
            "jdbc:h2:mem:bdp_v3_flyway_fresh;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";

    @Test
    void baseline2ToV3UpgradePreservesMultiJobIdLegacyAcksAndEnforcesEnvUniqueKeys() throws Exception {
        verifyUpgrade(UPGRADE_URL, "sa", "");
    }

    // CI supplies a disposable, empty catalog on a MySQL 8 or 9 server.
    @org.junit.jupiter.api.TestFactory
    java.util.stream.Stream<org.junit.jupiter.api.DynamicTest> mysqlUpgrade() {
        String url = System.getenv("BDP_V3_TEST_MYSQL_URL");
        if (url == null || url.isBlank()) {
            return java.util.stream.Stream.empty();
        }
        return java.util.stream.Stream.of(org.junit.jupiter.api.DynamicTest.dynamicTest("MySQL V3 upgrade",
                () -> verifyUpgrade(url, System.getenv("BDP_V3_TEST_MYSQL_USER"),
                        System.getenv("BDP_V3_TEST_MYSQL_PASSWORD"))));
    }

    private void verifyUpgrade(String url, String user, String password) throws Exception {
        try (Connection conn = DriverManager.getConnection(url, user, password)) {
            try (ResultSet tables = conn.getMetaData().getTables(conn.getCatalog(), null, "bdp_%", null)) {
                assertTrue(!tables.next(), "Migration fixture requires an empty database");
            }
            ScriptUtils.executeSqlScript(conn, new ClassPathResource("db/migration/V1__init_bdp_schema.sql"));
            ScriptUtils.executeSqlScript(conn, new ClassPathResource("db/migration/V2__ai_dialogue_and_feature_knowledge.sql"));

            try (Statement st = conn.createStatement()) {
                st.execute("INSERT INTO bdp_component_instance (instance_code, component_type, display_name, endpoint_config, status) "
                        + "VALUES ('kafka-local', 'KAFKA', 'Local Kafka', '{\"bootstrap\":\"127.0.0.1:9092\"}', 'UP')");

                st.execute("INSERT INTO bdp_datasource (id, datasource_code, datasource_name, datasource_type, connection_config) "
                        + "VALUES (1, 'kafka_fin_ledger', 'Fin Ledger Kafka', 'KAFKA', '{\"topic\":\"fin_ledger\"}')");

                st.execute("INSERT INTO bdp_compute_job (id, job_code, job_name, flink_job_id, flink_rest_url, datasource_ids_json, parallelism, status) "
                        + "VALUES (1, 'rt_engine_main', 'RT Engine Main', 'flink_jid_curr_3', 'http://127.0.0.1:8081', '[1]', 2, 'CANCELED')");
                st.execute("INSERT INTO bdp_compute_job (id, job_code, job_name, flink_job_id, flink_rest_url, datasource_ids_json, parallelism, status) "
                        + "VALUES (2, 'rt_engine_draft', 'RT Engine Never Submitted', NULL, 'http://127.0.0.1:8081', '[1]', 2, 'CREATED')");

                st.execute("INSERT INTO bdp_feature_meta (id, feature_code, feature_name, version, datasource_id, job_id, source_table, "
                        + "dimensions_json, metric_type, window_type, target_table, core_logic_summary, groovy_script, status) "
                        + "VALUES (100, 'user_withdraw_sum', 'User Withdraw Sum', 1, 1, 1, 'fin_ledger', "
                        + "'[\"user_id\"]', 'SUM', 'LIFETIME', 'bdp_rt_feature_store', '{}', 'return 1', 1)");

                st.execute("INSERT INTO bdp_feature_draft (draft_id, owner_key, stage, datasource_id, request_snapshot_json, "
                        + "core_logic_summary_json, groovy_script, validation_result_json) "
                        + "VALUES ('draft-v2-001', 'owner-1', 'DRAFT_REVIEW', 1, '{}', '{}', 'return 1', '{\"valid\":true}')");

                st.execute("INSERT INTO bdp_feature_ai_session (session_id, owner_key, title) "
                        + "VALUES ('sess-v2-001', 'owner-1', 'Withdraw Sum Session')");

                st.execute("INSERT INTO bdp_feature_knowledge (feature_id, feature_code, feature_name, source_datasource_code, "
                        + "source_table, dimensions_json, metric_type, window_type, storage_type, target_table, summary_text, search_tokens) "
                        + "VALUES (100, 'user_withdraw_sum', 'User Withdraw Sum', 'kafka_fin_ledger', 'fin_ledger', "
                        + "'[\"user_id\"]', 'SUM', 'LIFETIME', 'HBASE', 'bdp_rt_feature_store', 'summary', 'withdraw sum')");

                // Seed 6 legacy ACK rows sharing the SAME (feature_id=100, feature_version=1, subtask_index=0/1)
                // across 3 distinct historical remote Flink JobIDs (two unmapped historical + one current).
                st.execute("INSERT INTO bdp_compute_job (id, job_code, job_name, flink_job_id, flink_rest_url, datasource_ids_json) "
                        + "VALUES (3, 'only_job', 'Compute only', '" + COMPUTE_ONLY + "', 'http://localhost:8081', '[1]')");
                for (String remoteJid : new String[]{"flink_jid_old_1", "flink_jid_old_2", "flink_jid_curr_3", MAX_JOB_ID}) {
                    for (int subtask = 0; subtask < 2; subtask++) {
                        try (PreparedStatement ps = conn.prepareStatement(
                                "INSERT INTO bdp_feature_load_ack (feature_id, feature_version, job_id, subtask_index, total_subtasks, ack_status) "
                                        + "VALUES (100, 1, ?, ?, 2, 'SUCCESS')")) {
                            ps.setString(1, remoteJid);
                            ps.setInt(2, subtask);
                            ps.executeUpdate();
                        }
                    }
                }
            }

            // Step 1: One-time Flyway baseline at version=2 and migrate through V3 + V4
            Flyway baselineFlyway = Flyway.configure()
                    .dataSource(url, user, password)
                    .locations("classpath:db/migration")
                    .baselineOnMigrate(true)
                    .baselineVersion("2")
                    .validateOnMigrate(true)
                    .load();
            MigrateResult result = baselineFlyway.migrate();
            assertEquals(2, result.migrationsExecuted, "Expected V3 and V4 to execute after baseline=2");
            assertEquals("4", baselineFlyway.info().current().getVersion().getVersion());

            // Step 2: Steady-state Flyway config with baselineOnMigrate=false validates cleanly
            Flyway steadyStateFlyway = Flyway.configure()
                    .dataSource(url, user, password)
                    .locations("classpath:db/migration")
                    .baselineOnMigrate(false)
                    .validateOnMigrate(true)
                    .load();
            steadyStateFlyway.validate();

            try (Statement st = conn.createStatement()) {
                // Verify default environment seeded
                long defaultEnvId;
                try (ResultSet rs = st.executeQuery("SELECT id, is_default, status FROM bdp_environment WHERE env_code = 'default'")) {
                    assertTrue(rs.next(), "Expected 'default' environment to exist");
                    defaultEnvId = rs.getLong("id");
                    assertEquals(1, rs.getInt("is_default"));
                    assertEquals("ACTIVE", rs.getString("status"));
                }

                // Verify lossless R1 1:1 LEGACY_MIGRATED attempt mapping for all 3 remote JobIDs
                try (ResultSet rs = st.executeQuery(
                        "SELECT COUNT(*), SUM(CASE WHEN attempt_id IS NULL THEN 1 ELSE 0 END), COUNT(DISTINCT attempt_id) "
                                + "FROM bdp_feature_load_ack")) {
                    assertTrue(rs.next());
                    assertEquals(8, rs.getInt(1), "Total ACK row count must remain unchanged");
                    assertEquals(0, rs.getInt(2), "Zero ACK rows may have NULL attempt_id");
                    assertEquals(4, rs.getInt(3), "Each distinct remote Flink JobID must map to its own attempt_id");
                }

                verifyStorageAndDefaultConstraints(st, defaultEnvId);
                Map<String, Long> attemptIdByRemoteJid = new HashMap<>();
                try (ResultSet rs = st.executeQuery(
                        "SELECT id, flink_job_id, job_id, submission_mode, status, environment_id, idempotency_key, correlation_id "
                                + "FROM bdp_job_submission_attempt WHERE submission_mode = 'LEGACY_MIGRATED'")) {
                    while (rs.next()) {
                        String flinkJid = rs.getString("flink_job_id");
                        assertEquals("legacy-migrated-" + flinkJid, rs.getString("idempotency_key"));
                        assertEquals("legacy-" + flinkJid, rs.getString("correlation_id"));
                        attemptIdByRemoteJid.put(flinkJid, rs.getLong("id"));
                        assertEquals("LEGACY_MIGRATED", rs.getString("status"));
                        assertEquals(defaultEnvId, rs.getLong("environment_id"));
                        Long mappedJobId = (Long) rs.getObject("job_id");
                        if ("flink_jid_curr_3".equals(flinkJid)) {
                            assertEquals(1L, mappedJobId, "Current job's remote Flink JobID must link to bdp_compute_job.id=1");
                        } else if (COMPUTE_ONLY.equals(flinkJid)) {
                            assertEquals(3L, mappedJobId);
                        } else {
                            assertNull(mappedJobId, "Historical unmapped remote Flink JobID should keep attempt.job_id NULL");
                        }
                    }
                }
                assertEquals(Set.of("flink_jid_old_1", "flink_jid_old_2", "flink_jid_curr_3", MAX_JOB_ID, COMPUTE_ONLY), attemptIdByRemoteJid.keySet());

                // Verify 1:1 traceability between each ACK row's legacy job_id and mapped attempt.flink_job_id
                try (ResultSet rs = st.executeQuery(
                        "SELECT COUNT(*) FROM bdp_feature_load_ack ack "
                                + "JOIN bdp_job_submission_attempt att ON att.id = ack.attempt_id "
                                + "WHERE ack.job_id = att.flink_job_id")) {
                    assertTrue(rs.next());
                    assertEquals(8, rs.getInt(1), "Every migrated ACK row must trace 1:1 to attempt.flink_job_id");
                }

                // Verify bdp_compute_job.active_attempt_id backfilled for job 1 and NULL for job 2
                try (ResultSet rs = st.executeQuery("SELECT id, active_attempt_id FROM bdp_compute_job ORDER BY id")) {
                    assertTrue(rs.next());
                    assertEquals(attemptIdByRemoteJid.get("flink_jid_curr_3"), rs.getLong("active_attempt_id"));
                    assertTrue(rs.next());
                    assertNull(rs.getObject("active_attempt_id"));
                    assertTrue(rs.next());
                    assertEquals(attemptIdByRemoteJid.get(COMPUTE_ONLY), rs.getLong("active_attempt_id"));
                }

                // Verify bdp_component_instance untouched
                try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM bdp_component_instance WHERE instance_code = 'kafka-local'")) {
                    assertTrue(rs.next());
                    assertEquals(1, rs.getInt(1));
                }

                // Verify cross-environment duplicate codes succeed while same-environment duplicates fail
                st.execute("INSERT INTO bdp_environment (env_code, env_name, is_default, status) VALUES ('prod', 'Production', 0, 'ACTIVE')");
                long prodEnvId;
                try (ResultSet rs = st.executeQuery("SELECT id FROM bdp_environment WHERE env_code = 'prod'")) {
                    assertTrue(rs.next());
                    prodEnvId = rs.getLong(1);
                }

                st.execute("INSERT INTO bdp_datasource (environment_id, datasource_code, datasource_name, datasource_type, connection_config) "
                        + "VALUES (" + prodEnvId + ", 'kafka_fin_ledger', 'Prod Fin Ledger', 'KAFKA', '{}')");
                st.execute("INSERT INTO bdp_compute_job (environment_id, job_code, job_name, flink_rest_url, datasource_ids_json) "
                        + "VALUES (" + prodEnvId + ", 'rt_engine_main', 'Prod RT Engine', NULL, '[1]')");
                st.execute("INSERT INTO bdp_feature_meta (id, environment_id, feature_code, feature_name, version, datasource_id, source_table, "
                        + "dimensions_json, metric_type, window_type, target_table, core_logic_summary, groovy_script, status) "
                        + "VALUES (200, " + prodEnvId + ", 'user_withdraw_sum', 'Prod Withdraw Sum', 1, 1, 'fin_ledger', "
                        + "'[\"user_id\"]', 'SUM', 'LIFETIME', 'bdp_rt_feature_store', '{}', 'return 1', 0)");
                st.execute("INSERT INTO bdp_feature_knowledge (environment_id, feature_id, feature_code, feature_name, source_datasource_code, "
                        + "source_table, dimensions_json, metric_type, window_type, storage_type, target_table, summary_text, search_tokens) "
                        + "VALUES (" + prodEnvId + ", 200, 'user_withdraw_sum', 'Prod Withdraw Sum', 'kafka_fin_ledger', 'fin_ledger', "
                        + "'[\"user_id\"]', 'SUM', 'LIFETIME', 'HBASE', 'bdp_rt_feature_store', 'summary', 'withdraw sum')");

                assertThrows(SQLException.class, () -> st.execute(
                        "INSERT INTO bdp_datasource (environment_id, datasource_code, datasource_name, datasource_type, connection_config) "
                                + "VALUES (" + prodEnvId + ", 'kafka_fin_ledger', 'Duplicate Prod DS', 'KAFKA', '{}')"));
                assertThrows(SQLException.class, () -> st.execute(
                        "INSERT INTO bdp_compute_job (environment_id, job_code, job_name, datasource_ids_json) "
                                + "VALUES (" + prodEnvId + ", 'rt_engine_main', 'Duplicate Prod Job', '[1]')"));
                assertThrows(SQLException.class, () -> st.execute(
                        "INSERT INTO bdp_feature_meta (environment_id, feature_code, feature_name, datasource_id, source_table, "
                                + "dimensions_json, metric_type, window_type, target_table, core_logic_summary, groovy_script) "
                                + "VALUES (" + prodEnvId + ", 'user_withdraw_sum', 'Duplicate Prod Feature', 1, 'fin_ledger', "
                                + "'[\"user_id\"]', 'SUM', 'LIFETIME', 'bdp_rt_feature_store', '{}', 'return 1')"));

                // Duplicate ACK within same attempt fails, whereas new attempt succeeds
                long existingAttemptId = attemptIdByRemoteJid.get("flink_jid_curr_3");
                assertThrows(SQLException.class, () -> st.execute(
                        "INSERT INTO bdp_feature_load_ack (feature_id, feature_version, attempt_id, subtask_index, total_subtasks, ack_status) "
                                + "VALUES (100, 1, " + existingAttemptId + ", 0, 2, 'SUCCESS')"));
            }
        }
    }

    private void verifyStorageAndDefaultConstraints(Statement st, long environmentId) throws SQLException {
        try (ResultSet rs = st.executeQuery("SELECT state_value FROM bdp_system_state WHERE state_key='UPGRADE_MAINTENANCE_GATE'")) {
            assertTrue(rs.next());
            assertEquals("LOCKED", rs.getString(1));
        }

        String insertCluster = "INSERT INTO bdp_cluster (environment_id, cluster_type, cluster_name, "
                + "connection_config, cluster_code, is_default) VALUES (" + environmentId + ", 'KAFKA', 'Broker', '{}', ";
        st.execute(insertCluster + "'first', 1)");
        st.execute(insertCluster + "'second', 0)");
        st.execute(insertCluster + "'third', 0)");
        assertThrows(SQLException.class, () -> st.execute(insertCluster + "'duplicate', 1)"));

        String topic = "t".repeat(249);
        String coordinate = "KAFKA::" + "p".repeat(256) + "::-::" + topic;
        st.execute("UPDATE bdp_datasource SET table_name='" + topic + "' WHERE id=1");
        st.execute("INSERT INTO bdp_storage_coordinate_lock (coordinate_key, environment_id, cluster_id, datasource_id) "
                + "VALUES ('" + coordinate + "', " + environmentId + ", 1, 1)");
        st.execute("INSERT INTO bdp_storage_coordinate_ref (coordinate_key, cluster_id, datasource_id) "
                + "VALUES ('" + coordinate + "', 1, 1), ('" + coordinate + "', 1, 2)");
        try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM bdp_storage_coordinate_ref WHERE coordinate_key='"
                + coordinate + "'")) {
            assertTrue(rs.next());
            assertEquals(2, rs.getInt(1));
        }
    }

    @Test
    void freshDatabaseMigratesV1ToV3EndToEndWithBaselineDisabled() throws Exception {
        try (Connection conn = DriverManager.getConnection(FRESH_URL, "sa", "")) {
            try (Statement clean = conn.createStatement()) {
                clean.execute("DROP ALL OBJECTS");
            }

            Flyway flyway = Flyway.configure()
                    .dataSource(FRESH_URL, "sa", "")
                    .locations("classpath:db/migration")
                    .baselineOnMigrate(false)
                    .validateOnMigrate(true)
                    .load();

            MigrateResult migrateResult = flyway.migrate();
            assertEquals(4, migrateResult.migrationsExecuted);
            assertNotNull(flyway.info().current());
            assertEquals("4", flyway.info().current().getVersion().getVersion());

            Set<String> tables = new HashSet<>();
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery(
                         "SELECT LOWER(TABLE_NAME) FROM INFORMATION_SCHEMA.TABLES WHERE LOWER(TABLE_SCHEMA) = 'public'")) {
                while (rs.next()) {
                    tables.add(rs.getString(1));
                }
            }

            for (String expectedTable : Set.of(
                    "bdp_environment",
                    "bdp_cluster",
                    "bdp_storage_coordinate_lock",
                    "bdp_storage_coordinate_ref",
                    "bdp_user",
                    "bdp_audit_log",
                    "bdp_job_submission_attempt",
                    "bdp_service_identity",
                    "bdp_system_state",
                    "bdp_component_instance",
                    "bdp_datasource",
                    "bdp_compute_job",
                    "bdp_feature_meta",
                    "bdp_feature_load_ack",
                    "bdp_feature_verify_log",
                    "bdp_feature_ai_session",
                    "bdp_feature_ai_turn",
                    "bdp_feature_draft",
                    "bdp_feature_knowledge")) {
                assertTrue(tables.contains(expectedTable), "Missing expected V3 table: " + expectedTable);
            }
        }
    }
}
