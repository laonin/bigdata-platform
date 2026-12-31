package com.bdp.datasource.service;

import com.bdp.common.exception.BdpException;
import com.bdp.datasource.dto.DatasourceImpactedConsumer;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Called under the same environment lock as draft saves and publication. Never return task text. */
record OfflineDatasourceUsage(JdbcTemplate db, ObjectMapper mapper) {
    private static final int PAGE = 16;

    void requireUnused(long environment, long source) {
        // Standalone catalogue installations before V6 have no scheduler relations.
        var tables = db.queryForObject("""
                SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=SCHEMA()
                AND table_name IN ('bdp_offline_task','bdp_offline_task_version',
                                   'bdp_offline_task_instance','bdp_offline_backfill_batch')
                """, Integer.class);
        if (Integer.valueOf(0).equals(tables)) return;
        if (!Integer.valueOf(4).equals(tables)) throw unknown();
        // The current immutable version can refer to a different asset than its editable draft.
        // PAUSED is resumable. Deleted tasks and superseded versions by themselves are historical.
        long cursor = 0;
        List<DatasourceImpactedConsumer> publishedConsumers = new ArrayList<>();
        List<DatasourceImpactedConsumer> draftConsumers = new ArrayList<>();
        while (true) {
            List<Task> page = db.query("""
                    SELECT t.id,t.code,t.state,t.draft,t.published_no,v.snapshot
                    FROM bdp_offline_task t LEFT JOIN bdp_offline_task_version v
                      ON v.task_id=t.id AND v.version_no=t.published_no
                    WHERE t.environment_id=? AND t.state<>'DELETED' AND t.id>?
                    ORDER BY t.id LIMIT ?
                    """, (r,n) -> new Task(r.getLong(1),r.getString(2),r.getString(3),r.getString(4),r.getInt(5),r.getString(6)),
                    environment,cursor,PAGE);
            for (Task task : page) {
                if (task.version > 0 && references(task.snapshot, source)) {
                    publishedConsumers.add(new DatasourceImpactedConsumer(
                            "OFFLINE_TASK", task.id, task.code, task.code, task.state));
                }
                if (references(task.draft, source)) {
                    draftConsumers.add(new DatasourceImpactedConsumer(
                            "OFFLINE_TASK", task.id, task.code, task.code, "DRAFT"));
                }
                cursor = task.id;
            }
            if (page.size() < PAGE) break;
        }
        if (!publishedConsumers.isEmpty()) {
            throw new BdpException("DATASOURCE_OFFLINE_PUBLISHED",
                    "Rebind and republish the current offline task or retire it first",
                    409,
                    Map.of("consumers", publishedConsumers));
        }
        if (!draftConsumers.isEmpty()) {
            throw new BdpException("DATASOURCE_OFFLINE_DRAFT",
                    "Change the offline draft binding or remove the draft first",
                    409,
                    Map.of("consumers", draftConsumers));
        }
        checkInstances(environment, source);
        checkBatches(environment, source);
    }

    private record Task(long id, String code, String state, String draft, int version, String snapshot) {}
    private record InstanceRow(long id, long taskId, String taskCode, String state, String json) {}
    private record BatchRow(long id, String state, String json) {}
    private record VersionSnapshot(String snapshot, String taskCode) {}

    // A live attempt may still use a superseded snapshot, even after its task has been retired.
    private void checkInstances(long environment, long source) {
        long cursor = 0;
        Map<String, DatasourceImpactedConsumer> consumers = new LinkedHashMap<>();
        while (true) {
            var page = db.query("""
                    SELECT i.id,t.id,t.code,i.state,CASE WHEN i.version_no=0 THEN i.trial ELSE v.snapshot END
                    FROM bdp_offline_task_instance i JOIN bdp_offline_task t ON t.id=i.task_id
                    LEFT JOIN bdp_offline_task_version v ON v.task_id=i.task_id AND v.version_no=i.version_no
                    WHERE t.environment_id=? AND i.id>?
                      AND i.state IN ('WAITING_DEPENDENCY','QUEUED','DISPATCHED','RUNNING','RETRY_WAIT','CANCEL_REQUESTED')
                    ORDER BY i.id LIMIT ?
                    """, (r,n) -> new InstanceRow(r.getLong(1),r.getLong(2),r.getString(3),r.getString(4),r.getString(5)),
                    environment,cursor,PAGE);
            for (InstanceRow row : page) {
                if (references(row.json, source)) {
                    consumers.putIfAbsent(row.taskId + ":" + row.state,
                            new DatasourceImpactedConsumer("OFFLINE_TASK", row.taskId, row.taskCode, row.taskCode, row.state));
                }
                cursor = row.id;
            }
            if (page.size() < PAGE) break;
        }
        if (!consumers.isEmpty()) throw pending(new ArrayList<>(consumers.values()));
    }

    // A batch can still have unmaterialized work at an older version.
    private void checkBatches(long environment, long source) {
        long cursor = 0;
        Map<String, DatasourceImpactedConsumer> consumers = new LinkedHashMap<>();
        while (true) {
            var page = db.query("""
                    SELECT id,state,plan FROM bdp_offline_backfill_batch
                    WHERE environment_id=? AND id>? AND state IN ('ACTIVE','PAUSED')
                    ORDER BY id LIMIT ?
                    """, (r,n) -> new BatchRow(r.getLong(1),r.getString(2),r.getString(3)),environment,cursor,PAGE);
            for (BatchRow row : page) {
                JsonNode lanes = object(row.json).path("lanes");
                if (!lanes.isArray()) throw unknown();
                for (JsonNode lane : lanes) {
                    long task = lane.path("taskId").asLong();
                    int version = lane.path("version").asInt();
                    if (task <= 0 || version <= 0) throw unknown();
                    var snapshots = db.query("""
                            SELECT v.snapshot,t.code FROM bdp_offline_task_version v
                            JOIN bdp_offline_task t ON t.id=v.task_id
                            WHERE t.environment_id=? AND v.task_id=? AND v.version_no=?
                            """, (r,n) -> new VersionSnapshot(r.getString(1), r.getString(2)), environment,task,version);
                    if (snapshots.size() != 1) throw unknown();
                    VersionSnapshot vs = snapshots.get(0);
                    if (references(vs.snapshot, source)) {
                        String batchState = "BACKFILL_" + row.state;
                        consumers.putIfAbsent(task + ":" + batchState,
                                new DatasourceImpactedConsumer("OFFLINE_TASK", task, vs.taskCode, vs.taskCode, batchState));
                    }
                }
                cursor = row.id;
            }
            if (page.size() < PAGE) break;
        }
        if (!consumers.isEmpty()) throw pending(new ArrayList<>(consumers.values()));
    }

    private boolean references(String json, long source) {
        JsonNode snapshot = object(json);
        JsonNode id = snapshot.path("datasourceId");
        if (id.isMissingNode() || id.isNull()) return false;
        if (id.asLong(-1) < 0) throw unknown();
        return source == id.asLong() && "DORIS_SQL".equals(snapshot.path("type").asText("DORIS_SQL"));
    }

    private JsonNode object(String json) {
        if (json == null) throw unknown();
        try {
            var node = mapper.readTree(json);
            if (node == null || !node.isObject()) throw unknown();
            return node;
        } catch (JsonProcessingException invalid) {
            throw unknown();
        }
    }

    private static BdpException unknown() {
        return new BdpException("DATASOURCE_REFERENCE_UNKNOWN", "Offline dependencies could not be verified", 409);
    }

    private static BdpException pending(List<DatasourceImpactedConsumer> consumers) {
        return new BdpException("DATASOURCE_OFFLINE_PENDING",
                "Review unfinished instances or batches first",
                409,
                Map.of("consumers", consumers));
    }
}
