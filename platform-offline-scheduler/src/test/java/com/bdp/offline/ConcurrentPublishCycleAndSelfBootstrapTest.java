package com.bdp.offline;

import com.bdp.common.exception.BdpException;
import com.bdp.offline.Tasks.*;
import com.bdp.offline.lineage.Dag;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Acceptance #38 verification:
 * 1) Verifies READ_COMMITTED isolation annotations on TaskService.save and both TaskService.publish overloads
 *    to prevent MySQL REPEATABLE_READ stale MVCC reads after acquiring store.lock(env).
 * 2) Same-cycle self-loop A(T) -> A(T) rejected with 409 DAG_CYCLE_DETECTED containing structured path and names
 *    even on first-time publish (published_no == 0).
 * 3) True 2-thread CyclicBarrier concurrent publish(A -> B) vs publish(B -> A): exactly 1x OK + 1x 409 DAG_CYCLE_DETECTED
 *    with structured cycle path [X, Y, X] and names [codeX, codeY, codeX].
 * 4) Historical self-dependency A(T) -> A(T-1): T0 waits in WAITING_DEPENDENCY until T-1 formal seed completes SUCCESS,
 *    never satisfied by version_no = 0 trial runs, then deterministically releases T0 and chains T1 -> T0.
 */
class ConcurrentPublishCycleAndSelfBootstrapTest {
    private JdbcTemplate db;
    private TransactionTemplate tx;
    private TaskStore store;
    private SourceCatalog sources;
    private TaskGraph graph;
    private OfflineAccess actor;
    private TaskService service;

    @BeforeEach
    void setup() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        db = new JdbcTemplate(ds);
        tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        db.execute("create table bdp_environment(id bigint primary key,status varchar(12))");
        db.update("insert into bdp_environment values(1,'ACTIVE')");
        new ResourceDatabasePopulator(
                new FileSystemResource("../platform-server/src/main/resources/db/migration/V6__offline_scheduler.sql"),
                new FileSystemResource("../platform-server/src/main/resources/db/migration/V7__offline_dependency_versions.sql")
        ).execute(ds);

        actor = mock(OfflineAccess.class);
        when(actor.environment()).thenReturn(1L);
        when(actor.username()).thenReturn("author");

        store = new TaskStore(db, new ObjectMapper());
        sources = new SourceCatalog(db, null);
        sources.setSources(Map.of(1L, List.of(new Source(3, "doris", "DORIS_SQL", "dw", "cluster_a"))));
        graph = new TaskGraph(db, sources);
        service = new TaskService(store, graph, sources, actor, false);
    }

    @AfterEach
    void tearDown() {
        if (db != null) db.execute("SHUTDOWN");
    }

    private Draft draft(String cron, List<Dag.Edge> edges) {
        return new Draft("task", 0, "author", "DORIS_SQL", 3L, "SELECT 1", cron, "UTC",
                5, 60, 0, 5, false, 1, true, Map.of(), "", "", edges, true);
    }

    private Task createAndPublish(String code, String cron, List<Dag.Edge> edges) {
        Task created = tx.execute(s -> service.save(0, new Edit(code, 0, draft(cron, edges))));
        return tx.execute(s -> service.publish(created.id(), created.revision()));
    }

    @Test
    void saveAndPublishDeclareReadCommittedIsolationForRealMysqlMvccSafety() throws Exception {
        var saveTx = TaskService.class.getMethod("save", long.class, Edit.class).getAnnotation(Transactional.class);
        var publish2Tx = TaskService.class.getMethod("publish", long.class, long.class).getAnnotation(Transactional.class);
        var publish3Tx = TaskService.class.getMethod("publish", long.class, long.class, String.class).getAnnotation(Transactional.class);

        assertNotNull(saveTx);
        assertNotNull(publish2Tx);
        assertNotNull(publish3Tx);
        assertEquals(Isolation.READ_COMMITTED, saveTx.isolation());
        assertEquals(Isolation.READ_COMMITTED, publish2Tx.isolation());
        assertEquals(Isolation.READ_COMMITTED, publish3Tx.isolation());
    }

    @Test
    void sameCycleSelfLoopRejectedWithStructuredPathAndNamesEvenBeforeFirstPublish() {
        Task a = tx.execute(s -> service.save(0, new Edit("task_self_zero", 0, draft("0 0 0 * * *", List.of()))));
        var selfEdge = List.of(new Dag.Edge(a.id(), 0, "MANUAL_PINNED"));

        // 1. Draft save rejects same-cycle self-loop with exact path [id, id] and names [code, code]
        BdpException saveErr = assertThrows(BdpException.class, () -> tx.execute(s ->
                service.save(a.id(), new Edit(a.code(), a.revision(), draft("0 0 0 * * *", selfEdge)))));
        assertEquals(409, saveErr.getHttpStatus());
        assertEquals("DAG_CYCLE_DETECTED", saveErr.getErrorCode());
        @SuppressWarnings("unchecked")
        Map<String, Object> saveDetails = (Map<String, Object>) saveErr.getDetails();
        assertEquals(List.of(a.id(), a.id()), saveDetails.get("path"));
        assertEquals(List.of("task_self_zero", "task_self_zero"), saveDetails.get("names"));

        // 2. Direct publish validation on an unpublished task (published_no = 0) also resolves real task code (not #id)
        BdpException pubErr = assertThrows(BdpException.class, () -> graph.validate(1L, a.id(), selfEdge, true));
        assertEquals(409, pubErr.getHttpStatus());
        assertEquals("DAG_CYCLE_DETECTED", pubErr.getErrorCode());
        @SuppressWarnings("unchecked")
        Map<String, Object> pubDetails = (Map<String, Object>) pubErr.getDetails();
        assertEquals(List.of(a.id(), a.id()), pubDetails.get("path"));
        assertEquals(List.of("task_self_zero", "task_self_zero"), pubDetails.get("names"));
    }

    @Test
    void concurrentInterleavedPublishOppositeEdgesRejectsOneWithCycleNames() throws Exception {
        Task a = createAndPublish("task_a", "0 0 0 * * *", List.of());
        Task b = createAndPublish("task_b", "0 0 0 * * *", List.of());

        // Stage two valid drafts pointing opposite directions as if two authors prepared releases concurrently
        // (e.g., via race or alternating draft exclusions) so both threads enter publish(...) simultaneously.
        String draftAJson = store.json(draft("0 0 0 * * *", List.of(new Dag.Edge(b.id(), 0, "MANUAL_PINNED"))));
        String draftBJson = store.json(draft("0 0 0 * * *", List.of(new Dag.Edge(a.id(), 0, "MANUAL_PINNED"))));
        db.update("update bdp_offline_task set draft=? where id=?", draftAJson, a.id());
        db.update("update bdp_offline_task set draft=? where id=?", draftBJson, b.id());

        record Outcome(boolean ok, int status, String code, List<?> path, List<?> names) {}

        var barrier = new CyclicBarrier(2);
        var pool = Executors.newFixedThreadPool(2);
        try {
            Callable<Outcome> publishA = () -> {
                barrier.await(5, TimeUnit.SECONDS);
                try {
                    tx.execute(s -> service.publish(a.id(), a.revision(), UUID.randomUUID().toString()));
                    return new Outcome(true, 200, "OK", List.of(), List.of());
                } catch (BdpException ex) {
                    @SuppressWarnings("unchecked")
                    var details = (Map<String, Object>) ex.getDetails();
                    return new Outcome(false, ex.getHttpStatus(), ex.getErrorCode(),
                            (List<?>) details.get("path"), (List<?>) details.get("names"));
                }
            };
            Callable<Outcome> publishB = () -> {
                barrier.await(5, TimeUnit.SECONDS);
                try {
                    tx.execute(s -> service.publish(b.id(), b.revision(), UUID.randomUUID().toString()));
                    return new Outcome(true, 200, "OK", List.of(), List.of());
                } catch (BdpException ex) {
                    @SuppressWarnings("unchecked")
                    var details = (Map<String, Object>) ex.getDetails();
                    return new Outcome(false, ex.getHttpStatus(), ex.getErrorCode(),
                            (List<?>) details.get("path"), (List<?>) details.get("names"));
                }
            };

            var futures = pool.invokeAll(List.of(publishA, publishB), 10, TimeUnit.SECONDS);
            var outcomes = List.of(futures.get(0).get(), futures.get(1).get());

            long okCount = outcomes.stream().filter(Outcome::ok).count();
            var rejected = outcomes.stream().filter(o -> !o.ok()).toList();
            assertEquals(1, okCount, "Exactly one concurrent publisher must succeed: " + outcomes);
            assertEquals(1, rejected.size(), "Exactly one concurrent publisher must be rejected: " + outcomes);

            Outcome cycleErr = rejected.get(0);
            assertEquals(409, cycleErr.status());
            assertEquals("DAG_CYCLE_DETECTED", cycleErr.code());
            assertEquals(3, cycleErr.path().size(), "Cycle path must be closed [X, Y, X]: " + cycleErr.path());
            assertEquals(cycleErr.path().get(0), cycleErr.path().get(2));
            assertEquals(3, cycleErr.names().size(), "Cycle names must include closing node: " + cycleErr.names());
            assertEquals(cycleErr.names().get(0), cycleErr.names().get(2));
            assertTrue(Set.of(
                    List.of("task_a", "task_b", "task_a"),
                    List.of("task_b", "task_a", "task_b")
            ).contains(cycleErr.names()), "Unexpected cycle names: " + cycleErr.names());

            // Verify committed published dependencies contain NO cycle (only 1 edge at version_no = 2)
            assertEquals(1, db.queryForObject(
                    "select count(*) from bdp_offline_task_dependency where version_no=2", Integer.class));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void historicalSelfDependencyWaitsUntilSeedCompletesAndIgnoresTrialSuccess() {
        // Step 1: Publish v1 (bootstrap seed version WITHOUT self-edge) so operator can run baseline T-1
        Task v1 = createAndPublish("daily_rollup", "0 0 0 * * *", List.of());
        assertEquals(1, v1.publishedNo());

        // Step 2: Publish v2 adding historical self-dependency A(T) -> A(T-1)
        Task v2Draft = tx.execute(s -> service.save(v1.id(), new Edit(v1.code(), v1.revision(),
                draft("0 0 0 * * *", List.of(new Dag.Edge(v1.id(), -1, "MANUAL_PINNED"))))));
        Task v2 = tx.execute(s -> service.publish(v2Draft.id(), v2Draft.revision()));
        assertEquals(2, v2.publishedNo());

        RunStore runs = new RunStore(store);
        BatchService batches = new BatchService(store, actor, false);
        SlotPlanner planner = new SlotPlanner(runs, batches);

        long tMinus1 = Instant.parse("2026-06-01T00:00:00Z").toEpochMilli();
        long t0 = Instant.parse("2026-06-02T00:00:00Z").toEpochMilli();
        long t1 = Instant.parse("2026-06-03T00:00:00Z").toEpochMilli();

        // Materialize first period T0 under v2 -> no T-1 formal instance yet -> WAITING_DEPENDENCY
        db.update("update bdp_offline_task set next_fire=? where id=?", t0, v2.id());
        tx.executeWithoutResult(s -> {
            planner.materialize(t0);
            planner.release(t0);
        });
        assertEquals("WAITING_DEPENDENCY", db.queryForObject(
                "select state from bdp_offline_task_instance where task_id=? and biz_time=? and slot='CRON'",
                String.class, v2.id(), t0));

        // A version_no = 0 trial SUCCESS at T-1 must NOT satisfy historical self-dependency!
        long trialId = tx.execute(s -> service.trial(v2.id(), v2.revision(), UUID.randomUUID()));
        db.update("update bdp_offline_task_instance set biz_time=?, state='SUCCESS' where id=?", tMinus1, trialId);
        tx.executeWithoutResult(s -> planner.release(t0));
        assertEquals("WAITING_DEPENDENCY", db.queryForObject(
                "select state from bdp_offline_task_instance where task_id=? and biz_time=? and slot='CRON'",
                String.class, v2.id(), t0),
                "version_no=0 trial SUCCESS at T-1 must NEVER satisfy historical self-dependency");

        // Operator provides formal bootstrap seed at T-1 (e.g., from initial v1 CRON run completing SUCCESS)
        db.update("""
                insert into bdp_offline_task_instance(task_id,version_no,slot,biz_time,priority,state,
                attempt_no,ready_at,created_at,updated_at) values(?,1,'CRON',?,5,'SUCCESS',1,0,0,0)
                """, v2.id(), tMinus1);
        tx.executeWithoutResult(s -> planner.release(t0));

        // T0 deterministically releases to QUEUED!
        assertEquals("QUEUED", db.queryForObject(
                "select state from bdp_offline_task_instance where task_id=? and biz_time=? and slot='CRON'",
                String.class, v2.id(), t0));

        // Materialize T1 while T0 is not yet SUCCESS -> T1 waits; once T0 completes SUCCESS -> T1 releases!
        tx.executeWithoutResult(s -> {
            planner.materialize(t1);
            planner.release(t1);
        });
        assertEquals("WAITING_DEPENDENCY", db.queryForObject(
                "select state from bdp_offline_task_instance where task_id=? and biz_time=? and slot='CRON'",
                String.class, v2.id(), t1));

        db.update("update bdp_offline_task_instance set state='SUCCESS' where task_id=? and biz_time=? and slot='CRON'",
                v2.id(), t0);
        tx.executeWithoutResult(s -> planner.release(t1));
        assertEquals("QUEUED", db.queryForObject(
                "select state from bdp_offline_task_instance where task_id=? and biz_time=? and slot='CRON'",
                String.class, v2.id(), t1));
    }
}
