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

    private JsonNode report(DispatchLedger.Attempt a,String state,String reason,int first,boolean more,String... lines) {
        var result=(com.fasterxml.jackson.databind.node.ObjectNode)result(a,state);
        result.put("errorCode",reason).put("hasMore",more);
        var logs=result.putArray("logs");
        for (String line:lines) logs.addObject().put("seq",first++).put("message",line);
        return result;
    }

    private DispatchLedger.Attempt dispatch(String type,boolean idempotent,int retries) {
        return dispatch(type,idempotent,retries,type.endsWith("_SQL")?"select 1":"print(1)");
    }

    private DispatchLedger.Attempt dispatch(String type,boolean idempotent,int retries,String script) {
        var draft=new Draft("測試",0,"tester",type,type.endsWith("_SQL")?3L:null,
                script,"0 0 * * * *","UTC",
                5,60,retries,5,true,1,idempotent,Map.of(),"","",List.of(),true);
        due(f.publish(f.tx.execute(s->f.service.save(0,new Edit("retry",0,draft)))).id(),3600000);
        f.tx.executeWithoutResult(s->{
            planner.materialize(3600000);
            planner.release(3600000);
            ledger.claim("one",1,3600000);
        });
        return ledger.outstanding().get(0);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "TIMEOUT,'',''",
        "TIMEOUT,TIMEOUT,QUERY_CANCELLED",
        "TIMEOUT,TIMEOUT,SQL_CANCEL_CONFIRMED",
        "TIMEOUT,TIMEOUT,SQL_CANCEL_CONFIRMED QUERY_CANCELLED",
        "TIMEOUT,TIMEOUT,QUERY_CANCELLED SQL_CANCEL_UNCONFIRMED SQL_CANCEL_CONFIRMED",
        "TIMEOUT,TIMEOUT,SQL_EXECUTION_FAILED QUERY_CANCELLED SQL_CANCEL_CONFIRMED",
        "TIMEOUT,SQL_CANCEL_UNCONFIRMED,QUERY_CANCELLED SQL_CANCEL_CONFIRMED",
        "FAILED,SQL_CANCEL_UNCONFIRMED,''",
        "FAILED,FAILED,SQL_CANCEL_UNCONFIRMED"
    })
    void noReplayWithoutEngineEvidence(String state,String reason,String lines) {
        var a=dispatch("DORIS_SQL",true,1);
        var reply=report(a,state,reason,1,false,lines.isEmpty()?new String[0]:lines.split(" "));
        f.tx.executeWithoutResult(s->{
            ledger.accept(a,reply,3600001);
            planner.release(3610000);
            ledger.claim("one",1,3610000);
        });
        var run=runs.get(1,a.run().id());
        assertEquals(InstanceState.valueOf(state),run.state());
        assertEquals("SQL_CANCEL_UNCONFIRMED",run.reason());
        assertEquals(1,run.attemptNo());
        assertTrue(ledger.outstanding().isEmpty());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "PYTHON,true,1,TIMEOUT,RETRY_WAIT",
        "DORIS_SQL,true,1,FAILED,RETRY_WAIT",
        "DORIS_SQL,false,0,TIMEOUT,TIMEOUT",
        "DORIS_SQL,true,0,TIMEOUT,TIMEOUT"
    })
    void retryPolicyStillApplies(String type,boolean idempotent,int retries,String status,String expected) {
        var a=dispatch(type,idempotent,retries);
        String[] lines=type.equals("PYTHON") ? new String[0] : status.equals("FAILED")
                ? new String[]{"SQL_EXECUTION_FAILED"} : new String[]{"QUERY_CANCELLED","SQL_CANCEL_CONFIRMED"};
        f.tx.executeWithoutResult(s->ledger.accept(a,report(a,status,status,1,false,lines),3600001));
        assertEquals(InstanceState.valueOf(expected),runs.get(1,a.run().id()).state());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "DORIS_SQL,1,TIMEOUT,TIMEOUT",
        "DORIS_SQL,1,FAILED,SQL_EXECUTION_FAILED",
        "HIVE_SQL,0,TIMEOUT,TIMEOUT",
        "HIVE_SQL,0,FAILED,SQL_EXECUTION_FAILED",
        "HIVE_SQL,0,TIMEOUT,SQL_CANCEL_UNCONFIRMED"
    })
    void completedStatementStopsReplayEvenAtZero(String type,int affected,String state,String cause) {
        f.sources.setSources(Map.of(1L,List.of(new Source(3,"engine",type,"dw","test"))));
        var a=dispatch(type,true,1,"insert into sink_table select * from src_table; select 2");
        String first="statement 1 affected "+affected;
        f.tx.executeWithoutResult(s->ledger.accept(a,report(a,state,cause,1,true,first),3600001));
        String[] events=cause.equals("TIMEOUT")?new String[]{"QUERY_CANCELLED","SQL_CANCEL_CONFIRMED"}:new String[]{cause};
        f.tx.executeWithoutResult(s->{
            ledger.accept(a,report(a,state,cause,2,false,events),3600002);
            planner.release(3620000);
            ledger.claim("one",1,3620000);
        });
        var run=runs.get(1,a.run().id());
        assertEquals(InstanceState.valueOf(state),run.state());
        assertEquals("SQL_PARTIAL_EXECUTION:"+cause,run.reason());
        assertEquals(1,run.attemptNo());
        assertEquals(first,runs.logs(1,run.id(),1,0).get(0).message());
        assertTrue(ledger.outstanding().isEmpty());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "TIMEOUT,TIMEOUT", "FAILED,QUERY_CANCELLED", "KILLED,KILLED"
    })
    void hiveInterruptedDoesNotResend(String state,String reason) {
        f.sources.setSources(Map.of(1L,List.of(new Source(3,"engine","HIVE_SQL","dw","test"))));
        var a=dispatch("HIVE_SQL",true,1);
        f.tx.executeWithoutResult(s->{
            ledger.accept(a,report(a,state,reason,1,false,"QUERY_CANCELLED","SQL_CANCEL_CONFIRMED"),3600001);
            planner.release(3620000);
            ledger.claim("one",1,3620000);
        });
        var row=runs.list(1,Long.MAX_VALUE).get(0);
        assertEquals(InstanceState.valueOf(state),row.state());
        assertTrue(row.hiveInterrupted());
        assertEquals(1,row.attemptNo());
        assertTrue(ledger.outstanding().isEmpty());
    }

    @Test
    void unrelatedHiveFailureRetainsRetryPolicy() {
        f.sources.setSources(Map.of(1L,List.of(new Source(3,"engine","HIVE_SQL","dw","test"))));
        var a=dispatch("HIVE_SQL",true,1);
        f.tx.executeWithoutResult(s->ledger.accept(a,report(a,"FAILED","SQL_EXECUTION_FAILED",1,false,"SQL_EXECUTION_FAILED"),3600001));
        var row=runs.list(1,Long.MAX_VALUE).get(0);
        assertEquals(RETRY_WAIT,row.state());assertFalse(row.hiveInterrupted());
    }

    @Test
    void scriptOutputCannotTriggerSqlPolicy() {
        var a=dispatch("PYTHON",true,1);
        f.tx.executeWithoutResult(s->ledger.accept(a,report(a,"FAILED","FAILED",1,false,"statement 1 affected 1"),3600001));
        assertEquals(RETRY_WAIT,runs.get(1,a.run().id()).state());
    }

    @Test
    void priorAttemptCannotConfirmNextTimeout() {
        var a=dispatch("DORIS_SQL",true,2);
        f.tx.executeWithoutResult(s->ledger.accept(a,report(a,"TIMEOUT","TIMEOUT",1,true,"QUERY_CANCELLED"),3600001));
        assertEquals(DISPATCHED,runs.get(1,a.run().id()).state());
        f.tx.executeWithoutResult(s->{
            ledger.accept(a,report(a,"TIMEOUT","TIMEOUT",2,false,"SQL_CANCEL_CONFIRMED"),3600002);
            planner.release(3605003);
            ledger.claim("one",1,3605003);
        });
        var b=ledger.outstanding().get(0);
        assertEquals(2,b.run().attemptNo());
        f.tx.executeWithoutResult(s->ledger.accept(b,result(b,"TIMEOUT"),3605004));
        assertEquals(TIMEOUT,runs.get(1,b.run().id()).state());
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
            ledger.accept(a,report(a,"TIMEOUT","TIMEOUT",1,false,"QUERY_CANCELLED","SQL_CANCEL_CONFIRMED"),3600001);
            ledger.accept(a,result(a,"SUCCESS"),3600002);
            planner.release(3605000);
        });
        assertEquals(RETRY_WAIT,runs.get(1,id).state());
        assertEquals(2,runs.logs(1,id,1,0).size());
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
