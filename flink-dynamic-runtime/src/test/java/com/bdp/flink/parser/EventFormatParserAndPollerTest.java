package com.bdp.flink.parser;

import com.bdp.common.domain.ChangeKind;
import com.bdp.common.domain.UnifiedEvent;
import com.bdp.common.spi.parser.EventFormatParser;
import com.bdp.common.spi.parser.EventFormatParserRegistry;
import com.bdp.flink.control.ControlBroadcastEvent;
import com.bdp.flink.control.MysqlMetadataPoller;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Task 3.1 verification:
 *   1. FlatJsonFormatParser routes by configurable discriminator field (table_name).
 *   2. CanalJsonFormatParser expands INSERT (+I), DELETE (-D), and UPDATE (-U before-image + +U after-image).
 *   3. MysqlMetadataPoller enforces strict ordering: HBASE_LOOKUP datasources FIRST, ready status=0 features SECOND,
 *      skipping features whose backfill_status is still PENDING/RUNNING, and emitting REMOVE on disable.
 */
class EventFormatParserAndPollerTest {

    @Test
    void flatJsonParserRoutesByConfigurableDiscriminator() {
        EventFormatParserRegistry registry = DefaultEventFormatParsers.createDefaultRegistry();
        EventFormatParser parser = registry.requireParser("flat-json");

        String json = """
                {
                  "table_name": "fin_ledger",
                  "user_id": "U1001",
                  "currency": "BTC",
                  "biz_type": "WITHDRAW",
                  "amount": "1.25",
                  "event_time": 1735000000000
                }
                """;
        List<UnifiedEvent> events = parser.parse(10L, json.getBytes(StandardCharsets.UTF_8),
                Map.of("discriminatorField", "table_name"));

        assertEquals(1, events.size());
        UnifiedEvent ev = events.get(0);
        assertEquals(10L, ev.getDatasourceId());
        assertEquals("fin_ledger", ev.getTableName());
        assertEquals(ChangeKind.INSERT, ev.getChangeKind());
        assertEquals(1735000000000L, ev.getEventTimeMs());
        assertEquals("U1001", ev.getFields().get("user_id"));
        assertEquals("BTC", ev.getFields().get("currency"));

        // Custom discriminator field
        String customJson = "{\"entity_type\":\"risk_order\",\"user_id\":\"U2002\",\"amount\":50}";
        List<UnifiedEvent> customEvents = parser.parse(11L, customJson.getBytes(StandardCharsets.UTF_8),
                Map.of("discriminatorField", "entity_type"));
        assertEquals(1, customEvents.size());
        assertEquals("risk_order", customEvents.get(0).getTableName());
    }

    @Test
    void canalJsonParserExpandsInsertUpdateDeleteChangelog() {
        EventFormatParserRegistry registry = DefaultEventFormatParsers.createDefaultRegistry();
        EventFormatParser parser = registry.requireParser("canal_json"); // verifies underscore normalization

        // 1. INSERT -> +I
        String insertPayload = """
                {
                  "database": "fin_db",
                  "table": "fin_ledger",
                  "type": "INSERT",
                  "ts": 1735000001000,
                  "isDdl": false,
                  "data": [{"id": 1, "user_id": "U1001", "currency": "ETH", "amount": "2.5"}]
                }
                """;
        List<UnifiedEvent> ins = parser.parse(20L, insertPayload.getBytes(StandardCharsets.UTF_8), Map.of());
        assertEquals(1, ins.size());
        assertEquals(ChangeKind.INSERT, ins.get(0).getChangeKind());
        assertEquals("fin_ledger", ins.get(0).getTableName());
        assertEquals("2.5", ins.get(0).getFields().get("amount"));

        // 2. UPDATE -> -U (reconstructed full before-image) + +U (after-image)
        String updatePayload = """
                {
                  "database": "fin_db",
                  "table": "fin_ledger",
                  "type": "UPDATE",
                  "es": 1735000002000,
                  "isDdl": false,
                  "data": [{"id": 1, "user_id": "U1001", "currency": "ETH", "amount": "4.0"}],
                  "old":  [{"amount": "2.5"}]
                }
                """;
        List<UnifiedEvent> upd = parser.parse(20L, updatePayload.getBytes(StandardCharsets.UTF_8), Map.of());
        assertEquals(2, upd.size());
        UnifiedEvent before = upd.get(0);
        UnifiedEvent after = upd.get(1);
        assertEquals(ChangeKind.UPDATE_BEFORE, before.getChangeKind());
        assertTrue(before.getChangeKind().isRetract());
        assertEquals("U1001", before.getFields().get("user_id")); // preserved from data
        assertEquals("ETH", before.getFields().get("currency"));
        assertEquals("2.5", before.getFields().get("amount"));    // overlaid from old

        assertEquals(ChangeKind.UPDATE_AFTER, after.getChangeKind());
        assertFalse(after.getChangeKind().isRetract());
        assertEquals("4.0", after.getFields().get("amount"));
        assertEquals("2.5", after.getOldFields().get("amount"));

        // 3. DELETE -> -D
        String deletePayload = """
                {
                  "database": "fin_db",
                  "table": "fin_ledger",
                  "type": "DELETE",
                  "es": 1735000003000,
                  "isDdl": false,
                  "data": [{"id": 1, "user_id": "U1001", "currency": "ETH", "amount": "4.0"}]
                }
                """;
        List<UnifiedEvent> del = parser.parse(20L, deletePayload.getBytes(StandardCharsets.UTF_8), Map.of());
        assertEquals(1, del.size());
        assertEquals(ChangeKind.DELETE, del.get(0).getChangeKind());
        assertTrue(del.get(0).getChangeKind().isRetract());
    }

    @Test
    void mysqlPollerEmitsHBaseLookupStrictlyBeforeReadyFeatures() throws Exception {
        String jdbcUrl = "jdbc:h2:mem:bdp_poller_test_" + System.nanoTime() + ";MODE=MySQL;DB_CLOSE_DELAY=-1";
        try (Connection conn = DriverManager.getConnection(jdbcUrl, "sa", "");
             Statement st = conn.createStatement()) {
            st.execute("""
                    CREATE TABLE bdp_datasource (
                        id BIGINT AUTO_INCREMENT PRIMARY KEY,
                        datasource_code VARCHAR(64),
                        datasource_name VARCHAR(128),
                        datasource_type VARCHAR(32),
                        event_format VARCHAR(32),
                        discriminator_field VARCHAR(64),
                        connection_config TEXT,
                        schema_metadata TEXT,
                        candidate_dimensions TEXT,
                        version INT DEFAULT 1,
                        status VARCHAR(32) DEFAULT 'ACTIVE'
                    )
                    """);
            st.execute("""
                    CREATE TABLE bdp_feature_meta (
                        id BIGINT AUTO_INCREMENT PRIMARY KEY,
                        feature_code VARCHAR(64),
                        feature_name VARCHAR(128),
                        version INT DEFAULT 1,
                        datasource_id BIGINT,
                        job_id BIGINT,
                        source_table VARCHAR(128),
                        dimensions_json TEXT,
                        lookup_datasource_ids TEXT,
                        metric_type VARCHAR(32),
                        window_type VARCHAR(32),
                        window_size_seconds BIGINT,
                        cutoff_ts BIGINT,
                        storage_type VARCHAR(32),
                        target_table VARCHAR(128),
                        groovy_script TEXT,
                        python_script TEXT,
                        status INT DEFAULT 0,
                        backfill_status VARCHAR(32) DEFAULT 'NONE'
                    )
                    """);

            // Insert Kafka datasource (id=1), HBase lookup datasource (id=2)
            st.execute("""
                    INSERT INTO bdp_datasource (id, datasource_code, datasource_name, datasource_type, event_format,
                        discriminator_field, connection_config, schema_metadata, candidate_dimensions, version, status)
                    VALUES
                      (1, 'kafka_fin_ledger', 'Fin Ledger Kafka', 'KAFKA', 'flat-json', 'table_name',
                       '{"bootstrapServers":"127.0.0.1:9092","topic":"fin_events"}', '{}', '["user_id","currency"]', 1, 'ACTIVE'),
                      (2, 'dim_fx_rate', 'FX Rate HBase', 'HBASE_LOOKUP', NULL, NULL,
                       '{"zkQuorum":"127.0.0.1","zkPort":2181,"tableName":"dim_fx_rate","columnFamily":"cf","cacheTtlSeconds":60}',
                       '{"rowKeyRule":"currency","columnFamily":"cf"}', '[]', 1, 'ACTIVE')
                    """);

            // Insert one READY feature (id=101, status=0, backfill_status=READY)
            // and one STILL-RUNNING backfill feature (id=102, status=0, backfill_status=RUNNING -> must NOT be emitted yet)
            st.execute("""
                    INSERT INTO bdp_feature_meta (id, feature_code, feature_name, version, datasource_id, source_table,
                        dimensions_json, lookup_datasource_ids, metric_type, window_type, window_size_seconds, cutoff_ts,
                        storage_type, target_table, groovy_script, status, backfill_status)
                    VALUES
                      (101, 'feat_ready', 'Ready Feature', 1, 1, 'fin_ledger', '["user_id","currency"]', '[2]',
                       'SUM', 'LIFETIME', 0, 1735000000000, 'DORIS', 'ads_bdp_feature_result', 'boolean filter(row){true}', 0, 'READY'),
                      (102, 'feat_running_bf', 'Backfilling Feature', 1, 1, 'fin_ledger', '["user_id"]', '[]',
                       'SUM', 'LIFETIME', 0, 1735000000000, 'DORIS', 'ads_bdp_feature_result', 'boolean filter(row){true}', 0, 'RUNNING')
                    """);
        }

        MysqlMetadataPoller poller = new MysqlMetadataPoller(jdbcUrl, "sa", "");

        // Poll 1: Must emit HBASE_LOOKUP datasource FIRST, then other datasources, then ONLY feat_ready (id=101)
        List<ControlBroadcastEvent> batch1 = poller.pollOnce();
        assertEquals(3, batch1.size());
        assertEquals(ControlBroadcastEvent.EventType.DATASOURCE_UPSERT, batch1.get(0).getEventType());
        assertEquals("HBASE_LOOKUP", batch1.get(0).getDatasource().getDatasourceType());
        assertEquals("dim_fx_rate", batch1.get(0).getDatasource().getDatasourceCode());

        assertEquals(ControlBroadcastEvent.EventType.DATASOURCE_UPSERT, batch1.get(1).getEventType());
        assertEquals("KAFKA", batch1.get(1).getDatasource().getDatasourceType());

        assertEquals(ControlBroadcastEvent.EventType.FEATURE_UPSERT, batch1.get(2).getEventType());
        assertEquals(101L, batch1.get(2).getFeature().getId());
        assertTrue(batch1.get(0).getSequenceNo() < batch1.get(2).getSequenceNo());

        // Poll 2 (no changes): emits nothing!
        assertTrue(poller.pollOnce().isEmpty());

        // Poll 3: Feature 102 finishes backfill -> READY; dim_fx_rate bumps version -> 2; Feature 101 disabled -> status=3
        try (Connection conn = DriverManager.getConnection(jdbcUrl, "sa", "");
             Statement st = conn.createStatement()) {
            st.execute("UPDATE bdp_datasource SET version = 2 WHERE id = 2");
            st.execute("UPDATE bdp_feature_meta SET backfill_status = 'READY' WHERE id = 102");
            st.execute("UPDATE bdp_feature_meta SET status = 3 WHERE id = 101");
        }

        List<ControlBroadcastEvent> batch3 = poller.pollOnce();
        assertEquals(3, batch3.size());
        // Strict ordering: datasource update v2 FIRST, then feature 102 upsert & feature 101 remove
        assertEquals(ControlBroadcastEvent.EventType.DATASOURCE_UPSERT, batch3.get(0).getEventType());
        assertEquals(2, batch3.get(0).getDatasource().getVersion());

        assertEquals(ControlBroadcastEvent.EventType.FEATURE_UPSERT, batch3.get(1).getEventType());
        assertEquals(102L, batch3.get(1).getFeature().getId());

        assertEquals(ControlBroadcastEvent.EventType.FEATURE_REMOVE, batch3.get(2).getEventType());
        assertEquals(101L, batch3.get(2).getRemovedId());
    }
}
