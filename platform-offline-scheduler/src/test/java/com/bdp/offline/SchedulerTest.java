package com.bdp.offline;

import com.bdp.common.exception.BdpException;
import com.bdp.offline.engine.Schedule;
import com.bdp.offline.lineage.*;
import com.fasterxml.jackson.databind.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

import static com.bdp.offline.Tasks.*;

import com.bdp.offline.engine.*;
import static com.bdp.offline.engine.InstanceState.*;
import static com.bdp.offline.RunStore.*;

import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import java.util.concurrent.atomic.AtomicReference;

/** 透過真實租約、任務快照與派發記錄驗證控制面，傳輸端的真實雙向 TLS 另由 BridgeTest 驗收。 */
class SchedulerTest {
    TaskServiceTest f;
    DispatchLedger ledger;
    SlotPlanner planner;
    RunStore runs;
    BatchService batches;
    JdbcTemplate db;

    @BeforeEach
    void setup() {
        f=new TaskServiceTest();
        f.setup();
        db=f.db;
        runs=new RunStore(f.store);
        batches=new BatchService(f.store,f.actor,false);
        planner=new SlotPlanner(runs,batches);
        ledger=new DispatchLedger(runs,batches);
    }

    @Test
    @org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
    void timingOnlyFollowsCommittedTransitions(org.springframework.boot.test.system.CapturedOutput out) {
        due(f.publish(f.create("latency")).id(),3600000);
        f.tx.executeWithoutResult(s -> {
            planner.materialize(3600010);
            planner.release(3600050);
            ledger.claim("rolledback",1,3600070);
            s.setRollbackOnly();
        });
        assertFalse(out.toString().contains("offline.attempt"));
        f.tx.executeWithoutResult(s -> {
            planner.materialize(3600010);
            planner.release(3600050);
            ledger.claim("node_1",1,3600070);
        });
        var attempt=ledger.outstanding().get(0);
        f.tx.executeWithoutResult(s -> ledger.accept(attempt,result(attempt,"SUCCESS"),3600100));
        var log=out.toString();
        assertTrue(log.contains("from=WAITING_DEPENDENCY to=QUEUED waitMs=40 scheduleLagMs=10"));
        assertTrue(log.contains("from=QUEUED to=DISPATCHED waitMs=20"));
        assertTrue(log.contains("traceId=run-"+attempt.run().id()+" "));
        assertTrue(log.contains("dispatch="+attempt.dispatchId()+" worker=node_1 state=SUCCESS elapsedMs=30"));
        assertFalse(log.contains("rolledback"));
    }

    private void due(long id,long time) {
        db.update("update bdp_offline_task set next_fire=? where id=?",time,id);
    }

    private JsonNode result(DispatchLedger.Attempt a,String state) {
        return new ObjectMapper().valueToTree(Map.of("dispatchId",a.dispatchId(),"workerId",a.worker(),
                "status",state,"logs",List.of(Map.of("seq",1,"message","event")),"affectedRows",1));
    }

    @Test
    void uniqueSlotsPriorityAndBoundedFanIn() {
        var a=f.publish(f.create("source"));
        var b=f.publish(f.create("target"));
        var c=f.publish(f.create("priority"));
        var d=f.draft("select 2",0,List.of(new Dag.Edge(a.id(),0,"MANUAL_PINNED")));
        f.publish(f.tx.execute(s->f.service.save(b.id(),new Edit(b.code(),b.revision(),d))));
        for (var t:List.of(a,b,c)) due(t.id(),3600000);
        f.tx.executeWithoutResult(s->{
            planner.materialize(3600000);
            planner.materialize(3600000);
            planner.release(3600000);
            db.update("update bdp_offline_task_instance set priority=10 where task_id=?",c.id());
            ledger.claim("one",1,3600000);
        });
        assertEquals(3,runs.list(1,Long.MAX_VALUE).size());
        var first=ledger.outstanding().get(0);
        assertEquals(c.id(),first.run().taskId());
        f.tx.executeWithoutResult(s->{
            ledger.accept(first,result(first,"SUCCESS"),3600001);
            ledger.claim("one",1,3600001);
        });
        var second=ledger.outstanding().get(0);
        assertEquals(a.id(),second.run().taskId());
        assertEquals(WAITING_DEPENDENCY,runs.list(1,Long.MAX_VALUE).stream()
                .filter(r->r.taskId()==b.id()).findFirst().orElseThrow().state());
        f.tx.executeWithoutResult(s->{
            ledger.accept(second,result(second,"SUCCESS"),3600002);
            planner.release(3600002);
            ledger.claim("one",1,3600002);
        });
        assertEquals(b.id(),ledger.outstanding().get(0).run().taskId());
    }

    @Test
    void duplicateStaleTimeoutRetryAndCancel() {
        due(f.publish(f.create("retry")).id(),3600000);
        f.tx.executeWithoutResult(s->{
            planner.materialize(3600000);
            planner.release(3600000);
            ledger.claim("one",1,3600000);
        });
        var a=ledger.outstanding().get(0);
        long id=a.run().id();
        f.tx.executeWithoutResult(s->{
            ledger.accept(a,result(a,"TIMEOUT"),3600001);
            ledger.accept(a,result(a,"SUCCESS"),3600002);
            planner.release(3605000);
        });
        assertEquals(RETRY_WAIT,runs.get(1,id).state());
        assertEquals(1,runs.logs(1,id,1,0).size());
        f.tx.executeWithoutResult(s->{
            planner.release(3605001);
            ledger.claim("one",1,3605001);
            ledger.accept(a,result(a,"FAILED"),3605002);
        });
        var retry=ledger.outstanding().get(0);
        assertEquals(2,retry.run().attemptNo());
        assertNotEquals(a.dispatchId(),retry.dispatchId());
        assertThrows(BdpException.class,()->runs.kill(2,id));
        runs.kill(1,id);
        var cancel=ledger.outstanding().get(0);
        f.tx.executeWithoutResult(s->ledger.accept(cancel,result(cancel,"KILLED"),3605003));
        assertEquals(KILLED,runs.get(1,id).state());
        assertThrows(BdpException.class,()->runs.kill(1,id));
    }

    // 測試不載入 Spring 代理，因此明確提供與 REQUIRES_NEW 相同的獨立交易邊界。
    private LeaderLease leaseNode() {
        return new LeaderLease(db,30) {
            @Override public OptionalLong tryAcquire() {
                return f.tx.execute(status -> super.tryAcquire());
            }
        };
    }

    @Test
    void restartReattachesAndDisconnectIsNotBlindlyReplayed() {
        due(f.publish(f.create("restart")).id(),System.currentTimeMillis()-1000);
        var lease=leaseNode();
        var op=new AtomicReference<String>();
        var mapper=new ObjectMapper();
        WorkerGateway gateway=body->{
            if ("heartbeat".equals(body.get("action"))) return mapper.valueToTree(Map.of("workerId","one","capacity",1));
            op.set(body.get("action").toString());
            if ("status".equals(op.get())) throw new BdpException("WORKER_UNAVAILABLE","失聯",503);
            return mapper.valueToTree(Map.of("workerId","one","dispatchId",body.get("dispatchId"),"status","RUNNING"));
        };
        new SchedulerMaster(planner,ledger,runs,f.sources,gateway,lease,batches,f.tx,1,false).tick();
        assertEquals("submit",op.get());
        var first=ledger.outstanding().get(0);
        db.update("update bdp_offline_task_attempt set heartbeat=1");
        db.update("update bdp_scheduler_leader_lock set expires_at='2000-01-01 00:00:00'");
        new SchedulerMaster(planner,ledger,runs,f.sources,gateway,leaseNode(),batches,f.tx,1,false).tick();
        assertEquals("status",op.get());
        assertEquals(LOST,runs.get(1,first.run().id()).state());
        assertEquals(1,db.queryForObject("select count(*) from bdp_offline_task_attempt",Integer.class));
    }
}
