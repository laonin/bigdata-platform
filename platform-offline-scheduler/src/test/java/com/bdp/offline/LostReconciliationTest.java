package com.bdp.offline;

import com.bdp.common.exception.BdpException;
import com.bdp.common.security.RequirePermission;
import com.bdp.offline.engine.InstanceState;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LostReconciliationTest {
    final CancellationReceiptTest f=new CancellationReceiptTest();
    final ObjectMapper mapper=new ObjectMapper();
    final AtomicInteger requests=new AtomicInteger();
    private DispatchLedger.Attempt original;
    private long id;

    @BeforeEach void setup(){
        // Always H2, independent of the optional isolated MySQL test profile.
        f.f.setup();
        f.runs=new RunStore(f.f.store);
        f.batches=new BatchService(f.f.store,f.f.actor,false);
        f.ledger=new DispatchLedger(f.runs,f.batches);
        f.planner=new SlotPlanner(f.runs,f.batches);
        f.due(f.task("lost",5,"0 0 0 * * *"));
        f.tx(()->{f.planner.materialize(f.start);f.planner.release(f.start);});
        f.claim(0,f.start);
        original=f.ledger.outstanding().get(0);
        id=original.run().id();
        var first=reply("RUNNING",1,4);
        f.tx(()->f.ledger.accept(original,first,f.start+20));
        original=f.ledger.outstanding().get(0);
        f.tx(()->f.ledger.finish(original,InstanceState.LOST,"WORKER_UNAVAILABLE",f.start+61000));
        assertEquals(4,logs().size());
        assertTrue(f.ledger.outstanding().isEmpty());
    }

    @AfterEach void close(){f.f.db.execute("SHUTDOWN");}
    private List<RunStore.Log> logs(){return f.runs.logs(1,id,1,0);}
    private ObjectNode reply(String status,int start,int count){
        var value=mapper.createObjectNode().put("dispatchId",original.dispatchId()).put("workerId",original.worker())
                .put("status",status).put("hasMore",false).put("affectedRows",1).put("errorCode","PRIVATE");
        var logs=value.putArray("logs");
        for(int i=start;i<start+count;i++)
            logs.addObject().put("seq",i).put("message",i==5?"statement 1 affected 1":"log "+i);
        return value;
    }
    private LostReconciliation service(WorkerGateway gateway){
        return new LostReconciliation(f.f.actor,f.runs,f.ledger,request->{
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            requests.incrementAndGet();
            assertEquals(Map.of("action","status","dispatchId",original.dispatchId(),"workerId",original.worker(),
                    "after",request.get("after")),request);
            return gateway.call(request);
        },f.f.tx);
    }
    private void fails(String code,Runnable work){
        assertEquals(code,assertThrows(BdpException.class,work::run).getErrorCode());
    }

    @Test void repairsOnlyTheMissingLineAndNeverChangesTheOutcome() throws Exception {
        var before=f.runs.get(1,id);
        var attempt=f.f.db.queryForMap("select * from bdp_offline_task_attempt");
        var recover=service(request->{
            assertEquals(4L,request.get("after"));
            return reply("SUCCESS",5,1);
        });
        var observation=recover.check(id,1);
        assertEquals("SUCCESS",observation.status());assertEquals(1,observation.added());
        assertFalse(mapper.writeValueAsString(observation).contains("PRIVATE"));
        assertFalse(mapper.writeValueAsString(observation).contains(original.dispatchId()));
        assertEquals(List.of(new RunStore.Log(5,"statement 1 affected 1")),f.runs.logs(1,id,1,4));
        var again=service(request->{
            assertEquals(5L,request.get("after"));
            return reply("SUCCESS",6,0);
        }).check(id,1);
        assertEquals(0,again.added());assertEquals(5,logs().size());
        assertEquals(before,f.runs.get(1,id));assertEquals(InstanceState.LOST,before.state());
        assertEquals(attempt,f.f.db.queryForMap("select * from bdp_offline_task_attempt"));
        assertTrue(f.ledger.outstanding().isEmpty());
        assertEquals(2,requests.get());
    }

    @Test void pagesStayBoundedAndSensitiveTextIsMasked(){
        var reply=reply("RUNNING",5,32).put("hasMore",true);
        ((ObjectNode)reply.get("logs").get(1)).put("message","token=not-real");
        assertTrue(service(r->reply).check(id,1).hasMore());
        assertEquals(1,requests.get());
        assertEquals("[REDACTED]",logs().get(5).message());
        assertEquals("FAILED",service(r->{
            assertEquals(36L,r.get("after"));return reply("FAILED",37,1);
        }).check(id,1).status());
        assertEquals(37,logs().size());
        assertEquals(InstanceState.LOST,f.runs.get(1,id).state());
    }

    @ParameterizedTest @ValueSource(strings={"worker","dispatch","gap","repeat","sequenceType","message",
            "oversize","noProgress","missingFlag","status"})
    void rejectEntireInvalidPage(String kind){
        var reply=reply("SUCCESS",5,2);
        var last=(ObjectNode)reply.get("logs").get(1);
        switch(kind){
            case "worker" -> reply.put("workerId","another");
            case "dispatch" -> reply.put("dispatchId","another");
            case "gap" -> last.put("seq",7);
            case "repeat" -> last.put("seq",5);
            case "sequenceType" -> last.put("seq","6");
            case "message" -> last.remove("message");
            case "oversize" -> reply.set("logs",reply("SUCCESS",5,33).get("logs"));
            case "noProgress" -> {reply.put("hasMore",true);reply.putArray("logs");}
            case "missingFlag" -> reply.remove("hasMore");
            case "status" -> reply.put("status","INVENTED");
            default -> fail();
        }
        fails("WORKER_PROTOCOL",()->service(r->reply).check(id,1));
        assertEquals(4,logs().size());assertEquals(1,requests.get());
    }

    @Test void unknownDispatchAndDelayedResponseRemainUnconfirmed(){
        fails("DISPATCH_NOT_FOUND",()->service(r->{throw new BdpException("DISPATCH_NOT_FOUND","missing",404);}).check(id,1));
        fails("RECONCILE_STALE",()->service(r->{
            f.f.db.update("update bdp_offline_task_instance set attempt_no=2 where id=?",id);
            return reply("SUCCESS",5,1);
        }).check(id,1));
        assertEquals(4,logs().size());assertEquals(2,requests.get());
    }

    @Test void scopeAndAttemptAreNotClientSelectable() throws Exception {
        assertEquals("scheduler:instance:log",RunController.class.getDeclaredMethod("reconcile",long.class,int.class)
                .getAnnotation(RequirePermission.class).value());
        var service=service(r->{throw new AssertionError("unexpected Worker request");});
        when(f.f.actor.environment()).thenReturn(2L);
        fails("FORBIDDEN",()->service.check(id,1));
        when(f.f.actor.environment()).thenReturn(1L);
        fails("RECONCILE_STALE",()->service.check(id,0));
        fails("RECONCILE_STALE",()->service.check(id,2));
        f.f.db.update("update bdp_offline_task_instance set state='SUCCESS'");
        fails("RECONCILE_STALE",()->service.check(id,1));
        f.f.db.update("update bdp_offline_task_instance set state='LOST'");
        f.f.db.update("delete from bdp_offline_task_log where seq=2");
        fails("RECONCILE_STALE",()->service.check(id,1));
        assertEquals(0,requests.get());
    }

    @ParameterizedTest @ValueSource(strings={"scheduler:instance:view","scheduler:instance:log"})
    void checkBothGrantsBeforeAndAfterLookup(String grant){
        doThrow(new BdpException("FORBIDDEN","denied",403)).when(f.f.actor).require(grant);
        fails("FORBIDDEN",()->service(r->reply("SUCCESS",5,1)).check(id,1));
        assertEquals(0,requests.get());
        doNothing().doThrow(new BdpException("FORBIDDEN","denied",403)).when(f.f.actor).require(grant);
        fails("FORBIDDEN",()->service(r->reply("SUCCESS",5,1)).check(id,1));
        assertEquals(1,requests.get());assertEquals(4,logs().size());
    }

    @Test void concurrentLookupsNeverDuplicateOrOverwrite() throws Exception {
        var pool=Executors.newFixedThreadPool(2);
        try{
            var both=new CyclicBarrier(2);
            var service=service(r->{
                try{both.await(5,TimeUnit.SECONDS);}catch(Exception e){throw new AssertionError(e);}
                return reply("SUCCESS",5,1);
            });
            Callable<Integer> op=()->{
                try{return service.check(id,1).added();}
                catch(BdpException e){assertEquals("RECONCILE_STALE",e.getErrorCode());return 0;}
            };
            var a=pool.submit(op);var b=pool.submit(op);
            assertEquals(1,a.get(10,TimeUnit.SECONDS)+b.get(10,TimeUnit.SECONDS));
            assertEquals(5,logs().size());assertTrue(f.ledger.outstanding().isEmpty());
        }finally{pool.shutdownNow();}
    }
}
