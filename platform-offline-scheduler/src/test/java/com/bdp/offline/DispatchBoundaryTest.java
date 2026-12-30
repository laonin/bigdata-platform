package com.bdp.offline;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 真實 V6 結構及交易，只建立隔離派發意圖，沒有接通 Worker。 */
class DispatchBoundaryTest {
    private final TaskServiceTest fixture = new TaskServiceTest();
    private JdbcTemplate db;
    private DispatchLedger ledger;
    private long saturated;
    private long available;

    @BeforeEach void setup() {
        fixture.setup();
        db = fixture.db;
        ledger = new DispatchLedger(new RunStore(fixture.store),new BatchService(fixture.store,fixture.actor,false));
        saturated = fixture.publish(fixture.create("saturated")).id();
        available = fixture.publish(fixture.create("available")).id();
        enqueue(saturated,1,5);
        claim(1);
    }

    private void enqueue(long task, int count, int priority) {
        var start = db.queryForObject("select coalesce(max(id),0) from bdp_offline_task_instance",Long.class);
        db.batchUpdate("""
                insert into bdp_offline_task_instance
                (task_id,version_no,slot,biz_time,priority,state,attempt_no,ready_at,created_at,updated_at)
                values(?,1,'CRON',?,?,'QUEUED',0,0,0,0)
                """,IntStream.range(1,count+1).mapToObj(i -> new Object[]{task,start+i,priority}).toList());
    }

    private void claim(int capacity) {
        fixture.tx.executeWithoutResult(status -> ledger.claim("test",capacity,10000));
    }

    private int attempts(long task) {
        return db.queryForObject("""
            select count(*) from bdp_offline_task_attempt a
            join bdp_offline_task_instance i on i.id=a.instance_id where i.task_id=?
            """,Integer.class,task);
    }

    @ParameterizedTest @ValueSource(ints={255,256,257,511,512,800})
    void nextEligibleTaskRunsOnceWithOneFreeSlot(int backlog) {
        enqueue(saturated,backlog,5);
        enqueue(available,2,5);
        claim(1);
        assertEquals(0,attempts(available));
        claim(2);
        assertEquals(1,attempts(available));
        claim(2);
        claim(3);
        assertEquals(1,attempts(available));
        assertEquals(1,attempts(saturated));
    }

    private void queueTrials(int count) {
        enqueue(saturated,count,5);
        // 不同試跑不能以任一發佈版本的上限略過，必須用排序游標向後找。
        db.update("""
            update bdp_offline_task_instance set version_no=0,slot=concat('T',id),trial=?
            where task_id=? and state='QUEUED'
            """,fixture.store.json(fixture.store.snapshot(saturated,1)),saturated);
    }

    @Test void boundedTicksAdvancePastMoreThanTwoPagesWithoutAssumingIdOrder() {
        enqueue(available,1,1);
        queueTrials(800);
        claim(2);
        assertEquals(0,attempts(available));
        claim(2);
        assertEquals(0,attempts(available));
        claim(2);
        assertEquals(1,attempts(available));
    }

    @Test void newHighPriorityHeadWinsEvenWhenTheTailHasACursor() {
        queueTrials(512);
        enqueue(available,1,4);
        claim(2);
        var high=fixture.publish(fixture.create("high")).id();
        enqueue(high,1,10);
        claim(2);
        assertEquals(1,attempts(high));
        assertEquals(0,attempts(available));
        db.update("update bdp_offline_task set state='PAUSED' where id=?",available);
        claim(3);
        assertEquals(0,attempts(available));
        db.update("update bdp_offline_task set state='ACTIVE' where id=?",available);
        claim(3);
        assertEquals(0,attempts(available));
        claim(3);
        assertEquals(1,attempts(available));
    }
}
