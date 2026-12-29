package com.bdp.offline;

import com.bdp.common.exception.BdpException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LineageIntegrationTest {
    private final TaskServiceTest f = new TaskServiceTest();
    private JdbcTemplate db;
    private TableReadiness probe;

    @BeforeEach
    void setup() {
        f.setup();
        db = f.db;
        db.execute("""
                CREATE TABLE bdp_system_state(state_key VARCHAR(64) PRIMARY KEY,state_value VARCHAR(256),
                detail_json TEXT,updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)
                """);
        probe = new TableReadiness(f.store);
    }

    private Tasks.Task publish(String code, String script) {
        var draft = f.draft(script, 0, List.of());
        return f.publish(f.tx.execute(s -> f.service.save(0, new Tasks.Edit(code, 0, draft))));
    }

    @Test
    void externalWatermarksGateOnlyTheConfiguredVersion() {
        long task = publish("reader", "SELECT * FROM dw.src").id();
        var planner = new SlotPlanner(new RunStore(f.store), new BatchService(f.store, f.actor, false), List.of(probe));
        String hash = probe.inputs(1, task, 1).get(0).fqnHash();
        assertTrue(probe.ready(1, task, 1, 1000));
        f.tx.executeWithoutResult(s -> probe.signal(1, task, new TableReadiness.Signal(1, hash, true, null)));
        assertFalse(probe.ready(1, task, 1, 1000));
        assertTrue(probe.ready(1, task, 2, 1000));
        db.update("UPDATE bdp_offline_task SET next_fire=1000 WHERE id=?", task);
        f.tx.executeWithoutResult(s -> {
            planner.materialize(1000);
            planner.release(1000);
        });
        assertEquals("WAITING_DEPENDENCY", db.queryForObject("select state from bdp_offline_task_instance", String.class));
        f.tx.executeWithoutResult(s -> probe.signal(1, task, new TableReadiness.Signal(1, hash, true, 1000L)));
        assertTrue(probe.ready(1, task, 1, 1000));
        assertFalse(probe.ready(1, task, 1, 1001));
        f.tx.executeWithoutResult(s -> planner.release(2000));
        assertEquals("QUEUED", db.queryForObject("select state from bdp_offline_task_instance", String.class));
        assertEquals(409, assertThrows(BdpException.class, () -> f.tx.executeWithoutResult(s ->
                probe.signal(1, task, new TableReadiness.Signal(1, hash, true, 0L)))).getHttpStatus());
        assertThrows(BdpException.class, () -> f.tx.executeWithoutResult(s ->
                probe.signal(1, task, new TableReadiness.Signal(1, "unknown", true, 1001L))));
        assertThrows(BdpException.class, () -> f.tx.executeWithoutResult(s ->
                probe.signal(2, task, new TableReadiness.Signal(1, hash, true, 1001L))));
        f.tx.executeWithoutResult(s -> probe.signal(1, task, new TableReadiness.Signal(1, hash, false, null)));
        assertTrue(probe.ready(1, task, 1, 1001));
    }

    @Test
    void verifiedBindingsMatchExactCoordinatesWithoutExposingCrossEnvironmentJobs() {
        db.execute("create table bdp_cluster(id bigint, environment_id bigint, physical_cluster_id varchar, cluster_type varchar, status varchar)");
        db.execute("""
                create table bdp_datasource(id bigint, environment_id bigint, cluster_id bigint, table_name varchar,
                connection_config varchar, physical_verified int, status varchar)
                """);
        db.execute("create table bdp_compute_job(id bigint, environment_id bigint)");
        db.execute("""
                create table bdp_feature_meta(id bigint, environment_id bigint, feature_code varchar,
                sink_datasource_id bigint, lookup_datasource_ids varchar, job_id bigint)
                """);
        db.update("""
                insert into bdp_cluster values(1,1,'test','HBASE','ACTIVE'),(2,1,'test','DORIS','ACTIVE'),
                (3,1,'other','DORIS','ACTIVE')
                """);
        db.update("""
                insert into bdp_datasource values(1,1,1,'dw:dim','{}',1,'ACTIVE'),
                (2,1,2,'agg','{"database":"dw"}',1,'ACTIVE'),(3,1,3,'agg','{"database":"dw"}',1,'ACTIVE'),
                (4,1,2,'agg','{"database":"dw"}',0,'ACTIVE'),(5,2,2,'agg','{"database":"dw"}',1,'ACTIVE')
                """);
        db.update("insert into bdp_compute_job values(8,1),(9,2)");
        db.update("""
                insert into bdp_feature_meta values(1,1,'first',2,'[]',8),(2,1,'second',null,'[1]',9),
                (3,1,'other',3,'[]',8),(4,1,'unverified',4,'[]',8),(5,2,'private',2,'[]',8)
                """);
        long task = publish("writer", "INSERT INTO dw.agg SELECT 1; INSERT INTO dw.dim SELECT 2").id();
        long reader = publish("reader", "SELECT * FROM dw.agg").id();
        var features = new FeatureLineage(f.store);
        var links = features.links(1, task);
        assertEquals(2, links.size());
        assertEquals("BASELINE_TARGET", links.get(0).relation());
        assertEquals(8L, links.get(0).jobId());
        assertEquals(List.of(reader), links.get(0).consumers());
        assertEquals("HBASE_DIMENSION", links.get(1).relation());
        assertNull(links.get(1).jobId());
        assertThrows(BdpException.class, () -> features.links(2, task));
        var controller = new LineageController(f.actor, features, probe);
        controller.features(task);
        verify(f.actor).require("features:feature:view");
        verify(f.actor).require("jobs:job:view");
    }
}
