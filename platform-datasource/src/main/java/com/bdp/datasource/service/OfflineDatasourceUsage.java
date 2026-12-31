package com.bdp.datasource.service;

import com.bdp.common.exception.BdpException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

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
        boolean draft = false;
        while (true) {
            List<Task> page = db.query("""
                    SELECT t.id,t.draft,t.published_no,v.snapshot
                    FROM bdp_offline_task t LEFT JOIN bdp_offline_task_version v
                      ON v.task_id=t.id AND v.version_no=t.published_no
                    WHERE t.environment_id=? AND t.state<>'DELETED' AND t.id>?
                    ORDER BY t.id LIMIT ?
                    """, (r,n) -> new Task(r.getLong(1),r.getString(2),r.getInt(3),r.getString(4)),
                    environment,cursor,PAGE);
            for (Task task : page) {
                if (task.version > 0 && references(task.snapshot, source)) {
                    throw new BdpException("DATASOURCE_OFFLINE_PUBLISHED",
                            "Rebind and republish the current offline task or retire it first", 409);
                }
                draft |= references(task.draft, source);
                cursor = task.id;
            }
            if (page.size() < PAGE) break;
        }
        if (draft) throw new BdpException("DATASOURCE_OFFLINE_DRAFT",
                "Change the offline draft binding or remove the draft first", 409);
        checkInstances(environment, source);
        checkBatches(environment, source);
    }

    private record Task(long id, String draft, int version, String snapshot) {}
    private record Row(long id, String json) {}

    // A live attempt may still use a superseded snapshot, even after its task has been retired.
    private void checkInstances(long environment, long source) {
        long cursor = 0;
        while (true) {
            var page = db.query("""
                    SELECT i.id,CASE WHEN i.version_no=0 THEN i.trial ELSE v.snapshot END
                    FROM bdp_offline_task_instance i JOIN bdp_offline_task t ON t.id=i.task_id
                    LEFT JOIN bdp_offline_task_version v ON v.task_id=i.task_id AND v.version_no=i.version_no
                    WHERE t.environment_id=? AND i.id>?
                      AND i.state IN ('WAITING_DEPENDENCY','QUEUED','DISPATCHED','RUNNING','RETRY_WAIT','CANCEL_REQUESTED')
                    ORDER BY i.id LIMIT ?
                    """, (r,n) -> new Row(r.getLong(1),r.getString(2)),environment,cursor,PAGE);
            for (Row row : page) {
                if (references(row.json, source)) throw pending();
                cursor = row.id;
            }
            if (page.size() < PAGE) return;
        }
    }

    // A batch can still have unmaterialized work at an older version.
    private void checkBatches(long environment, long source) {
        long cursor = 0;
        while (true) {
            var page = db.query("""
                    SELECT id,plan FROM bdp_offline_backfill_batch
                    WHERE environment_id=? AND id>? AND state IN ('ACTIVE','PAUSED')
                    ORDER BY id LIMIT ?
                    """, (r,n) -> new Row(r.getLong(1),r.getString(2)),environment,cursor,PAGE);
            for (Row row : page) {
                JsonNode lanes = object(row.json).path("lanes");
                if (!lanes.isArray()) throw unknown();
                for (JsonNode lane : lanes) {
                    long task = lane.path("taskId").asLong();
                    int version = lane.path("version").asInt();
                    if (task <= 0 || version <= 0) throw unknown();
                    var snapshots = db.queryForList("""
                            SELECT v.snapshot FROM bdp_offline_task_version v
                            JOIN bdp_offline_task t ON t.id=v.task_id
                            WHERE t.environment_id=? AND v.task_id=? AND v.version_no=?
                            """,String.class,environment,task,version);
                    if (snapshots.size() != 1) throw unknown();
                    if (references(snapshots.get(0), source)) throw pending();
                }
                cursor = row.id;
            }
            if (page.size() < PAGE) return;
        }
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

    private static BdpException pending() {
        return new BdpException("DATASOURCE_OFFLINE_PENDING", "Review unfinished instances or batches first", 409);
    }
}
