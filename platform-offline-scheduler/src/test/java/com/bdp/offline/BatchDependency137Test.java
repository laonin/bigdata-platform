package com.bdp.offline;

import com.bdp.offline.BatchService.Request;
import com.bdp.common.exception.BdpException;
import com.bdp.offline.Tasks.Draft;
import com.bdp.offline.Tasks.Edit;
import com.bdp.offline.Tasks.Task;
import com.bdp.offline.engine.Schedule;
import com.bdp.offline.lineage.Dag;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** R137-B: a published change must not retarget T-1 in an already confirmed cascade. */
class BatchDependency137Test {
    private static final String HOURLY = "0 0 * * * *";
    private static final String NOON = "0 0 12 * * *";
    private static final LocalDate DAY = LocalDate.of(2024, 2, 29);
    private static final long TARGET = millis("2024-02-29T12:00:00Z");
    private static final long ELEVEN = millis("2024-02-29T11:00:00Z");
    private final TaskServiceTest f = new TaskServiceTest();
    private BatchService batches;
    private SlotPlanner planner;
    private Task up, down;
    private long batch;

    @BeforeEach
    void setup() throws Exception {
        if (System.getenv("R89_DIR")==null) f.setup();
        else f.setup(new IsolatedBatchMysqlIT().testSource());
        batches = new BatchService(f.store, f.actor, false);
        planner = new SlotPlanner(new RunStore(f.store), batches);
    }

    @AfterEach
    void shutdown() {
        if (System.getenv("R89_DIR")==null) f.db.execute("SHUTDOWN");
    }

    private static long millis(String iso) {
        return Instant.parse(iso).toEpochMilli();
    }

    private Task publish(Task previous, String code, String cron, List<Dag.Edge> edges) {
        var draft = new Draft(code, 0, "tester", "DORIS_SQL", 3L, "select 1", cron, "UTC",
                5, 60, 0, 0, false, 1, true, Map.of(), "", "", edges, true);
        var saved = f.tx.execute(s -> f.service.save(previous == null ? 0 : previous.id(),
                new Edit(code, previous == null ? 0 : previous.revision(), draft)));
        return f.publish(saved);
    }

    private void plan(String source, String consumer, LocalDate from, int expectedCount) {
        up = publish(null, "producer", source, List.of());
        // The current edge includes the consumer in the cascade. Satisfy it in both arms.
        down = publish(null, "consumer", consumer, List.of(
                new Dag.Edge(up.id(), 0, "MANUAL_PINNED"),
                new Dag.Edge(up.id(), -1, "MANUAL_PINNED")));
        var preview = batches.preview(new Request(up.id(), from, DAY, true, List.of(), 2, false, null, null));
        assertEquals(Map.of(up.id(), 1, down.id(), 1), preview.versions());
        assertEquals(expectedCount, preview.count());
        var request = new Request(up.id(), from, DAY, true, List.of(), 2, false, null, preview.fingerprint());
        batch = f.tx.execute(s -> batches.submit(request).id());
        f.tx.executeWithoutResult(s -> batches.materialize());
        assertEquals(expectedCount, f.db.queryForObject("""
                SELECT COUNT(*) FROM bdp_offline_task_instance
                WHERE batch_id=? AND slot=? AND version_no=1
                """, Integer.class, batch, slot()));
        success(slot(), TARGET);
    }

    private String slot() {
        return "B" + batch;
    }

    // Only synthetic upstream results are supplied. Never set the consumer state.
    private void success(String slot, long at) {
        assertEquals(1, f.db.update("""
                UPDATE bdp_offline_task_instance SET state='SUCCESS',attempt_no=1
                WHERE task_id=? AND slot=? AND biz_time=? AND version_no=1 AND state='WAITING_DEPENDENCY'
                """, up.id(), slot, at));
    }

    private void cronSuccess(long at) {
        assertEquals(1, f.db.update("UPDATE bdp_offline_task SET next_fire=? WHERE id=?", at, up.id()));
        f.tx.executeWithoutResult(s -> planner.materialize(at));
        success("CRON", at);
    }

    private String state(Task task, String slot, long at) {
        var rows = f.db.queryForList("""
                SELECT state FROM bdp_offline_task_instance
                WHERE task_id=? AND slot=? AND biz_time=? AND version_no=1
                """, String.class, task.id(), slot, at);
        return rows.isEmpty() ? "ABSENT" : rows.get(0);
    }

    private String dependency(long at) {
        String key = batches.resolveSlot(1, batch, up.id(), at);
        return Instant.ofEpochMilli(at) + "/" + key + "/" + state(up, key, at);
    }

    private long previous(int version) {
        var snapshot = f.store.snapshot(up.id(), version);
        return Schedule.previous(snapshot.cron(), snapshot.zone(), TARGET, -1);
    }

    private void checkRelease(boolean republish, String replacement, long frozen, long changed, String expected) {
        if (republish) publish(up, "producer", replacement, List.of());
        int current = f.store.task(1, up.id()).publishedNo();
        assertEquals(republish ? 2 : 1, current);
        var plan = f.store.decode(f.db.queryForObject(
                "SELECT plan FROM bdp_offline_backfill_batch WHERE id=?", String.class, batch), JsonNode.class);
        JsonNode lane = null;
        for (var candidate : plan.path("lanes")) {
            if (candidate.path("taskId").asLong() == up.id()) lane = candidate;
        }
        assertNotNull(lane);
        assertEquals(1, lane.path("version").asInt());
        assertEquals(up.draft().cron(), lane.path("cron").asText());
        assertEquals("UTC", lane.path("zone").asText());
        assertEquals(frozen, previous(1));
        assertEquals(republish ? changed : frozen, previous(current));
        assertEquals("SUCCESS", state(up, slot(), TARGET));
        String before = state(down, slot(), TARGET);
        assertEquals("WAITING_DEPENDENCY", before);
        String detail = "QA137 batch=" + batch + " count=" + plan.path("total") +
                " up=" + up.id() + " frozen=v1/" + lane.path("cron").asText() +
                " current=v" + current + "/" + f.store.snapshot(up.id(), current).cron() +
                " down=" + down.id() + "/v1/" + slot() + "/" + Instant.ofEpochMilli(TARGET) +
                " CRON@11=" + state(up, "CRON", ELEVEN) +
                " T=" + dependency(TARGET) + " planT-1=" + dependency(frozen) +
                " liveT-1=" + dependency(previous(current)) + " before=" + before;
        f.tx.executeWithoutResult(s -> planner.release(System.currentTimeMillis()));
        String after = state(down, slot(), TARGET);
        assertEquals(0, f.db.queryForObject("SELECT COUNT(*) FROM bdp_offline_task_attempt", Integer.class));
        System.out.println(detail + " after=" + after + " expected=" + expected);
        assertEquals(expected, after, "T-1 must use the upstream schedule frozen in the cascade");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void hourlyToDailyMustNotBorrowSuccessFromAnEarlierCron(boolean republish) {
        plan(HOURLY, NOON, DAY, 25);
        long yesterday = millis("2024-02-28T12:00:00Z");
        cronSuccess(yesterday);
        cronSuccess(ELEVEN);
        // Establish the blocked state with v1. Even a same-time CRON success is insufficient.
        f.tx.executeWithoutResult(s -> planner.release(System.currentTimeMillis()));
        assertEquals("QUEUED", state(up, slot(), ELEVEN));
        assertEquals("SUCCESS", state(up, "CRON", ELEVEN));
        assertEquals("SUCCESS", state(up, "CRON", yesterday));
        assertEquals(slot(), batches.resolveSlot(1, batch, up.id(), ELEVEN));
        assertEquals("CRON", batches.resolveSlot(1, batch, up.id(), yesterday));
        checkRelease(republish, NOON, ELEVEN, yesterday, "WAITING_DEPENDENCY");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void dailyUpstreamChangedToHourlyMustNotWaitForAnUnplannedCron(boolean republish) {
        plan(NOON, NOON, DAY.minusDays(1), 4);
        long yesterday = millis("2024-02-28T12:00:00Z");
        success(slot(), yesterday);
        assertEquals(slot(), batches.resolveSlot(1, batch, up.id(), yesterday));
        assertEquals("SUCCESS", state(up, slot(), yesterday));
        assertEquals("CRON", batches.resolveSlot(1, batch, up.id(), ELEVEN));
        assertEquals(0, f.db.queryForObject("""
                SELECT COUNT(*) FROM bdp_offline_task_instance WHERE task_id=? AND slot='CRON' AND biz_time=?
                """, Integer.class, up.id(), ELEVEN));
        checkRelease(republish, HOURLY, yesterday, ELEVEN, "QUEUED");
    }

    // The two R137-B calendars are rejected under R139. Exercise the original combination
    // explicitly in addition to the four valid same-slot scenarios above.
    @org.junit.jupiter.api.Test void hourlyBecomingEveningCannotOrphanDailyNoon() {
        plan(HOURLY, NOON, DAY, 25);
        var ex=assertThrows(BdpException.class,()->publish(up,"producer","0 0 18 * * *",List.of()));
        assertEquals("DEPENDENCY_SLOT_MISMATCH",ex.getErrorCode());
        assertEquals(1,f.store.task(1,up.id()).publishedNo());
        assertEquals("WAITING_DEPENDENCY",state(down,slot(),TARGET));
        assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM bdp_offline_task_attempt",Integer.class));
    }

    @org.junit.jupiter.api.Test void dailyNoonCannotCoverAllHoursAtOffsetZero() {
        var ex=assertThrows(BdpException.class,()->plan(NOON,HOURLY,DAY.minusDays(1),50));
        assertEquals("DEPENDENCY_SLOT_MISMATCH",ex.getErrorCode());
        assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM bdp_offline_backfill_batch",Integer.class));
        assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM bdp_offline_task_attempt",Integer.class));
    }
}
