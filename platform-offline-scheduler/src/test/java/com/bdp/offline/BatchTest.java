package com.bdp.offline;

import com.bdp.common.exception.BdpException;
import com.bdp.offline.BatchService.Request;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/** 使用 V6 真實索引與兩個獨立連線，驗證凍結版本、日期、控制動作與並發。 */
class BatchTest {
    private static final LocalDate LEAP = LocalDate.of(2024, 2, 29);
    JdbcTemplate db;
    TransactionTemplate tx;
    TaskStore store;
    BatchService service;
    private long env = 1;
    private final Set<String> denied = new HashSet<>();

    DriverManagerDataSource testSource() throws Exception {
        return new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
    }

    @BeforeEach
    void init() throws Exception {
        var source = testSource();
        Path root = Files.isDirectory(Path.of("platform-server")) ? Path.of(".") : Path.of("..");
        var migration = new FileSystemResource(root.resolve(
                "platform-server/src/main/resources/db/migration/V6__offline_scheduler.sql"));
        new ResourceDatabasePopulator(false, false, "UTF-8", migration).execute(source);
        db = new JdbcTemplate(source);
        tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        store = new TaskStore(db, new ObjectMapper());
        db.execute("CREATE TABLE bdp_environment(id BIGINT PRIMARY KEY, status VARCHAR(16))");
        db.update("INSERT INTO bdp_environment VALUES (1,'ACTIVE'),(2,'ACTIVE')");
        service = new BatchService(store, new OfflineAccess() {
            public long environment() { return env; }
            public String username() { return "synthetic"; }
            public void require(String code) {
                if (denied.contains(code)) throw new BdpException("FORBIDDEN", "拒絕", 403);
            }
        }, false);
        for (int id = 1; id <= 5; id++) {
            long environment = id == 5 ? 2 : 1;
            String json = snapshot("0 0 0 * * *", "Asia/Taipei", "PYTHON");
            db.update("INSERT INTO bdp_offline_task VALUES (?,?,?,1,?,1,'ACTIVE',NULL)",
                    id, environment, "task_" + id, json);
            db.update("INSERT INTO bdp_offline_task_version VALUES (?,1,?,'digest','synthetic',0)", id, json);
        }
        db.update("""
                INSERT INTO bdp_offline_task_dependency VALUES
                (2,1,1,0,'AUTO_CONFIRMED'),(3,1,1,0,'MANUAL_PINNED'),
                (4,1,2,0,'MANUAL_PINNED'),(4,1,3,0,'AUTO_CONFIRMED'),
                (5,1,1,0,'AUTO_CONFIRMED'),(1,1,1,-1,'MANUAL_PINNED')
                """);
    }

    private String snapshot(String cron, String zone, String type) {
        return store.json(new Tasks.Draft("sample", 0, "owner", type, null, "print(1)",
                cron, zone, 2, 30, 0, 0, false, 1, true, Map.of(), "", "", List.of(), true));
    }

    Request request(boolean cascade, boolean serial, int days) {
        return new Request(1, LEAP, LEAP.plusDays(days - 1), cascade, List.of(), 2, serial, null, null);
    }

    Request confirm(Request request) {
        return new Request(request.taskId(), request.from(), request.to(), request.cascade(), request.selected(),
                request.parallel(), request.serial(), request.rerunId(), service.preview(request).fingerprint());
    }

    private long submit(Request request) {
        var confirmed = confirm(request);
        return tx.execute(status -> service.submit(confirmed).id());
    }

    private void tick() {
        tx.executeWithoutResult(status -> service.materialize());
    }

    @Test
    void simultaneousPreviewMayNotEnqueueAnOverlappingDownstreamTwice() {
        var second=confirm(new Request(2,LEAP.plusDays(1),LEAP.plusDays(2),false,List.of(),1,false,null,null));
        long batch=submit(request(true,false,2));
        // No instances yet. A paused plan still reserves its unmaterialized dates.
        tx.executeWithoutResult(s->service.pause(batch));
        var conflict=assertThrows(BdpException.class,()->tx.execute(s->service.submit(second)));
        assertEquals("BATCH_OVERLAP",conflict.getErrorCode());
        assertEquals(1,service.list().size());
        assertNotEquals(batch,submit(new Request(2,LEAP.plusDays(2),LEAP.plusDays(2),false,List.of(),1,false,null,null)));
    }

    @Test
    void sameTimeIsBlockedWhileCancellationIsPendingButNotAfterTerminal() {
        var second=confirm(request(false,false,1));
        long first=submit(request(false,false,1));tick();
        db.update("UPDATE bdp_offline_task_instance SET state='RUNNING' WHERE batch_id=?",first);
        tx.executeWithoutResult(s->service.cancel(first));
        assertEquals("BATCH_OVERLAP",assertThrows(BdpException.class,()->tx.execute(s->service.submit(second))).getErrorCode());
        db.update("UPDATE bdp_offline_task_instance SET state='KILLED' WHERE batch_id=?",first);
        assertNotEquals(first,submit(request(false,false,1)));
    }

    @Test
    void concurrentSubmitsFromTwoPriorReadsOnlyCreateOneBatch() throws Exception {
        var plan=confirm(request(false,false,1));
        var gate=new CyclicBarrier(2);
        var pool=Executors.newFixedThreadPool(2);
        var isolation=BatchService.class.getMethod("submit",Request.class)
                .getAnnotation(org.springframework.transaction.annotation.Transactional.class).isolation();
        tx.setIsolationLevel(isolation.value());
        Callable<String> attempt=()->{
            try {
                return tx.execute(status->{
                    assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM bdp_offline_backfill_batch",Integer.class));
                    try { gate.await(5,TimeUnit.SECONDS); }
                    catch(Exception e) { throw new AssertionError(e); }
                    service.submit(plan);
                    return "CREATED";
                });
            } catch(BdpException e) {
                return e.getErrorCode();
            }
        };
        try {
            var a=pool.submit(attempt);
            var b=pool.submit(attempt);
            assertEquals(Set.of("CREATED","BATCH_OVERLAP"),
                    Set.of(a.get(10,TimeUnit.SECONDS),b.get(10,TimeUnit.SECONDS)));
            assertEquals(1,service.list().size());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void sameDateAndDifferentVersionOnlyCompeteAtTheSameInstant() {
        long first=submit(request(false,false,1));
        db.update("INSERT INTO bdp_offline_task_version VALUES (1,2,?,'v2','synthetic',0)",
                snapshot("0 0 0 * * *","Asia/Taipei","PYTHON"));
        db.update("UPDATE bdp_offline_task SET published_no=2 WHERE id=1");
        assertEquals("BATCH_OVERLAP",assertThrows(BdpException.class,
                ()->service.preview(request(false,false,1))).getErrorCode());
        db.update("INSERT INTO bdp_offline_task_version VALUES (1,3,?,'v3','synthetic',0)",
                snapshot("0 30 0 * * *","Asia/Taipei","PYTHON"));
        db.update("UPDATE bdp_offline_task SET published_no=3 WHERE id=1");
        assertNotEquals(first,submit(request(false,false,1)));
    }

    @Test
    void retryMustRespectAnIndependentPlanForAFailedSlot() {
        long first=submit(request(false,false,1));
        tick();
        db.update("UPDATE bdp_offline_task_instance SET state='FAILED' WHERE batch_id=?",first);
        tick();
        long second=submit(request(false,false,1));
        assertEquals("BATCH_OVERLAP",assertThrows(BdpException.class,
                ()->tx.execute(s->service.retry(first))).getErrorCode());
        tx.executeWithoutResult(s->service.cancel(second));
        long retry=tx.execute(s->service.retry(first));
        assertEquals(retry,tx.execute(s->service.retry(first)).longValue());
    }

    @Test
    void tooManyPendingPlansNeverProduceAnUncheckedPreviewOrAffectOtherEnvironments() {
        long first=submit(request(false,false,1));
        for(int i=0;i<100;i++) db.update("""
                INSERT INTO bdp_offline_backfill_batch(environment_id,plan,max_parallel,cursor_no,state,created_at)
                SELECT environment_id,plan,max_parallel,cursor_no,state,created_at FROM bdp_offline_backfill_batch WHERE id=?
                """,first);
        var next=new Request(1,LEAP.plusDays(1),LEAP.plusDays(1),false,List.of(),1,false,null,null);
        assertEquals("BATCH_OVERLAP_UNVERIFIED",assertThrows(BdpException.class,
                ()->service.preview(next)).getErrorCode());
        env=2;
        assertEquals(1,service.preview(new Request(5,LEAP,LEAP,false,List.of(),1,false,null,null)).count());
    }

    @Test
    void cascadeDeduplicatesAndHonorsInclusiveDateBounds() {
        var preview = service.preview(request(true, false, 3));
        assertEquals(List.of(1L, 2L, 3L, 4L), preview.taskIds());
        assertEquals(12, preview.count());
        assertTrue(service.list().isEmpty());
        var subset = new Request(1, LEAP, LEAP, true, List.of(2L, 2L, 4L), 1, false, null, null);
        assertEquals(3, service.preview(subset).count());
        submit(request(true, false, 3));
        tick();
        tick();
        assertEquals(12, db.queryForObject("select count(*) from bdp_offline_task_instance", Integer.class));
        assertEquals(Instant.parse("2024-02-28T16:00:00Z").toEpochMilli(),
                db.queryForObject("select min(biz_time) from bdp_offline_task_instance", Long.class));
        assertEquals(Instant.parse("2024-03-01T16:00:00Z").toEpochMilli(),
                db.queryForObject("select max(biz_time) from bdp_offline_task_instance", Long.class));
    }

    @Test
    void changesBetweenPreviewAndSubmitMustBeReconfirmed() {
        var confirmed = confirm(request(true, false, 1));
        db.update("delete from bdp_offline_task_dependency where task_id=3");
        assertEquals(409, assertThrows(BdpException.class, () ->
                tx.executeWithoutResult(status -> service.submit(confirmed))).getHttpStatus());
        assertEquals(409, assertThrows(BdpException.class, () ->
                tx.executeWithoutResult(status -> service.submit(request(false, false, 1)))).getHttpStatus());
        assertTrue(service.list().isEmpty());
    }

    @Test
    void invalidSelectionsAndCrossEnvironmentAreRejected() {
        assertThrows(BdpException.class, () -> service.preview(request(false, false, 0)));
        assertThrows(BdpException.class, () -> service.preview(new Request(1, LEAP, LEAP, true,
                List.of(5L), 1, false, null, null)));
        long id = submit(request(false, false, 1));
        env = 2;
        assertTrue(service.list().isEmpty());
        assertEquals(403, assertThrows(BdpException.class, () -> service.pause(id)).getHttpStatus());
        assertEquals(403, assertThrows(BdpException.class, () -> service.preview(request(false, false, 1))).getHttpStatus());
    }

    @Test
    void rerunUsesOriginalVersionAndBusinessTimeEvenAfterRepublish() {
        long batch = submit(request(false, false, 1));
        tick();
        long original = db.queryForObject("select id from bdp_offline_task_instance where batch_id=?", Long.class, batch);
        db.update("update bdp_offline_task_instance set state='SUCCESS' where id=?", original);
        db.update("update bdp_offline_task set published_no=2 where id=1");
        var request = new Request(1, null, null, true, List.of(), 2, false, original, null);
        denied.add("scheduler:instance:rerun");
        assertThrows(BdpException.class, () -> service.preview(request));
        denied.clear();
        denied.add("scheduler:instance:cascade");
        assertThrows(BdpException.class, () -> service.preview(request));
        denied.clear();
        long rerun = submit(request);
        tick();
        assertEquals(4, db.queryForObject("""
                select count(*) from bdp_offline_task_instance where batch_id=? and version_no=1
                and biz_time=(select biz_time from bdp_offline_task_instance where id=?)
                """, Integer.class, rerun, original));
    }

    @Test
    void snapshotAndCursorSurviveVersionChangesAndTransactionRollback() {
        db.update("update bdp_offline_task_version set snapshot=? where task_id=1",
                snapshot("* * * * *", "America/New_York", "PYTHON"));
        long id = submit(new Request(1, LocalDate.parse("2024-03-10"), LocalDate.parse("2024-03-10"),
                false, List.of(), 2, false, null, null));
        db.update("update bdp_offline_task set published_no=2 where id=1");
        assertEquals(23 * 60, service.list().get(0).total());
        assertThrows(IllegalStateException.class, () -> tx.executeWithoutResult(status -> {
            service.materialize();
            throw new IllegalStateException("測試整筆回滾");
        }));
        assertEquals(0, db.queryForObject("select count(*) from bdp_offline_task_instance", Integer.class));
        tick();
        assertEquals(128, db.queryForObject("select cursor_no from bdp_offline_backfill_batch where id=?", Integer.class, id));
        for (int i = 0; i < 11; i++) tick();
        assertEquals(23 * 60, db.queryForObject("""
                select count(*) from bdp_offline_task_instance
                where version_no=1 and batch_id=? and slot=? and state='WAITING_DEPENDENCY'
                """, Integer.class, id, "B" + id));
    }

    @Test
    void concurrentDispatchersCannotTakeTheSameLastSlot() throws Exception {
        long id = submit(new Request(1, LEAP, LEAP, true, List.of(), 1, false, null, null));
        tick();
        var barrier = new CyclicBarrier(2);
        var pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Boolean>> futures = new ArrayList<>();
            for (int task = 1; task <= 2; task++) {
                int current = task;
                futures.add(pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    return tx.execute(status -> {
                        if (!service.available(id)) return false;
                        return db.update("update bdp_offline_task_instance set state='DISPATCHED' where task_id=?",
                                current) == 1;
                    });
                }));
            }
            assertNotEquals(futures.get(0).get(8, TimeUnit.SECONDS), futures.get(1).get(8, TimeUnit.SECONDS));
            assertEquals(1, db.queryForObject("select count(*) from bdp_offline_task_instance where state='DISPATCHED'",
                    Integer.class));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void cancellationDoesNotFabricateWorkerCompletion() {
        long id = submit(request(true, false, 1));
        tx.executeWithoutResult(status -> service.pause(id));
        tick();
        assertEquals(0, db.queryForObject("select count(*) from bdp_offline_task_instance", Integer.class));
        tx.executeWithoutResult(status -> service.resume(id));
        tick();
        db.update("update bdp_offline_task_instance set state='RUNNING' where task_id=1");
        db.update("update bdp_offline_task_instance set state='SUCCESS' where task_id=2");
        tx.executeWithoutResult(status -> service.cancel(id));
        assertEquals(Boolean.FALSE, tx.execute(status -> service.available(id)));
        assertEquals(List.of("CANCEL_REQUESTED", "SUCCESS", "KILLED", "KILLED"),
                db.queryForList("select state from bdp_offline_task_instance order by task_id", String.class));
        assertThrows(BdpException.class, () -> service.resume(id));
    }

    @Test
    void serialDayFailurePausesAndFailedOnlyRetryIsIdempotent() {
        long id = submit(request(true, true, 2));
        tick();
        tick();
        assertEquals(4, db.queryForObject("select count(*) from bdp_offline_task_instance", Integer.class));
        db.update("update bdp_offline_task_instance set state=case when task_id=3 then 'FAILED' else 'SUCCESS' end");
        tick();
        var paused = service.list().get(0);
        assertEquals("PAUSED", paused.state());
        assertEquals(3, paused.success());
        assertEquals(1, paused.failed());
        assertEquals(4, paused.waiting());
        long retry = tx.execute(status -> service.retry(id));
        assertEquals(retry, tx.execute(status -> service.retry(id)).longValue());
        tick();
        assertEquals(List.of(3L), db.queryForList("select task_id from bdp_offline_task_instance where batch_id=?",
                Long.class, retry));
        db.update("update bdp_offline_task_instance set state='SUCCESS' where batch_id=?", retry);
        tx.executeWithoutResult(status -> service.resume(id));
        tick();
        assertEquals(8, db.queryForObject("select count(*) from bdp_offline_task_instance where batch_id=?",
                Integer.class, id));
        db.update("update bdp_offline_task_instance set state='SUCCESS' where state='WAITING_DEPENDENCY'");
        tick();
        assertTrue(service.list().stream().allMatch(row -> "DONE".equals(row.state())));
    }

    @Test
    void hiveRiskUsesOriginalVersionAndOnlyCountsInterruptedRetryTargets() {
        String hive=snapshot("0 0 0 * * *","Asia/Taipei","HIVE_SQL");
        db.update("UPDATE bdp_offline_task_version SET snapshot=? WHERE task_id in (1,2,3)",hive);
        db.update("UPDATE bdp_offline_task SET draft=? WHERE id=4",hive);
        submit(request(true,false,1));tick();
        db.update("""
            UPDATE bdp_offline_task_instance SET attempt_no=1,
             state=CASE task_id WHEN 1 THEN 'FAILED' WHEN 2 THEN 'TIMEOUT' WHEN 3 THEN 'KILLED' ELSE 'TIMEOUT' END,
             reason=CASE task_id WHEN 1 THEN 'SQL_PARTIAL_EXECUTION:SQL_CANCEL_UNCONFIRMED' ELSE 'TIMEOUT' END
            """);
        denied.add("scheduler:instance:log");
        assertEquals(2,service.list().get(0).hiveInterruptions());
        var runs=new RunStore(store);
        for(var run:runs.list(1,Long.MAX_VALUE))assertEquals(run.taskId()!=4,run.hiveInterrupted());
        db.update("UPDATE bdp_offline_task_instance SET state='SUCCESS' WHERE task_id=1");
        db.update("UPDATE bdp_offline_task_instance SET attempt_no=0 WHERE task_id=3");
        db.update("UPDATE bdp_offline_task_instance SET trial=?,version_no=0 WHERE task_id=4",hive);
        for(var run:runs.list(1,Long.MAX_VALUE))assertEquals(run.taskId()==2||run.taskId()==4,run.hiveInterrupted());
        assertEquals(1,service.list().get(0).hiveInterruptions());
        env=2;
        assertTrue(service.list().isEmpty());
        assertTrue(runs.list(2,Long.MAX_VALUE).isEmpty());
    }

    @Test
    void retryScopeExcludesOtherTerminalStatesAndOtherEnvironments() {
        var request=request(true,false,1);
        assertEquals(Map.of(1L,1,2L,1,3L,1,4L,1),service.preview(request).versions());
        long id=submit(request);
        tick();
        db.update("""
            update bdp_offline_task_instance set
            state=case task_id when 1 then 'FAILED' when 2 then 'TIMEOUT' when 3 then 'LOST' else 'KILLED' end,
            reason=case task_id when 1 then 'SQL_PARTIAL_EXECUTION:SQL_EXECUTION_FAILED'
                when 2 then 'SQL_PARTIAL_EXECUTION:SQL_CANCEL_UNCONFIRMED' else 'SQL_CANCEL_UNCONFIRMED' end
            """);
        tick();
        denied.add("scheduler:instance:log");
        var summary=service.list().get(0);
        assertEquals(4,summary.failed());
        assertEquals(2,summary.retryable());
        assertEquals(2,summary.retryTasks());
        assertEquals(2,summary.partial());
        assertEquals(1,summary.unconfirmed());
        assertNotNull(summary.firstBiz());
        assertEquals(summary.firstBiz(),summary.lastBiz());
        assertThrows(BdpException.class,()->tx.execute(s->service.retry(id,1)));
        assertEquals(1,service.list().size());
        assertNotNull(tx.execute(s->service.retry(id,2)));
        env=2;
        assertTrue(service.list().isEmpty());
    }

    @Test
    void plannedSlotMustWaitWhenOnlyTheCronSuccessExists() {
        long id = submit(request(true, false, 1));
        long biz = Instant.parse("2024-02-28T16:00:00Z").toEpochMilli();
        db.update("""
                INSERT INTO bdp_offline_task_instance(task_id,version_no,slot,biz_time,priority,state,
                attempt_no,ready_at,created_at,updated_at) VALUES(1,1,'CRON',?,1,'SUCCESS',1,0,0,0)
                """, biz);
        assertEquals("B" + id, service.resolveSlot(1, id, 1, biz));
        assertEquals("CRON", service.resolveSlot(1, id, 1, biz - 86_400_000));
        tick();
        db.update("UPDATE bdp_offline_task_instance SET state=CASE WHEN task_id=2 THEN 'FAILED' ELSE 'SUCCESS' END");
        tick();
        long retry = tx.execute(s -> service.retry(id));
        assertEquals("B" + retry, service.resolveSlot(1, retry, 2, biz));
        assertEquals("B" + id, service.resolveSlot(1, retry, 1, biz));
        assertEquals("CRON", service.resolveSlot(1, retry, 1, biz - 86_400_000));
    }
}
