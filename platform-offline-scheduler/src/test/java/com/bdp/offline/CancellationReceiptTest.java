package com.bdp.offline;

import com.bdp.common.exception.BdpException;
import com.bdp.offline.engine.InstanceState;
import java.time.LocalDate;
import java.util.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.bdp.offline.Tasks.*;

/** Local H2 transactions. Worker IDs and terminal receipts are synthetic. */
class CancellationReceiptTest {
    final TaskServiceTest f = new TaskServiceTest();
    RunStore runs;
    BatchService batches;
    DispatchLedger ledger;
    SlotPlanner planner;
    final long start = 1709164800000L;

    @BeforeEach void setup() throws Exception {
        if(System.getenv("R89_DIR")==null) f.setup();
        else f.setup(new IsolatedBatchMysqlIT().testSource());
        runs = new RunStore(f.store);
        batches = new BatchService(f.store, f.actor, false);
        ledger = new DispatchLedger(runs, batches);
        planner = new SlotPlanner(runs, batches);
    }

    @AfterEach void close() {
        if(System.getenv("R89_DIR")==null) f.db.execute("SHUTDOWN");
    }
    void tx(Runnable action) { f.tx.executeWithoutResult(s -> action.run()); }
    Task task(String code, int priority, String cron) {
        var draft = new Draft(code,0,"tester","DORIS_SQL",3L,"select 1",cron,"UTC",
                priority,60,0,5,true,1,true,Map.of(),"","",List.of(),true);
        return f.publish(f.tx.execute(s -> f.service.save(0,new Edit(code,0,draft))));
    }
    void due(Task t) {
        f.db.update("update bdp_offline_task set next_fire=? where id=?",start,t.id());
    }
    void claim(int round, long now) {
        tx(() -> ledger.claim("worker-"+(round%2),2,now));
        tx(() -> ledger.claim("worker-"+((round+1)%2),2,now));
    }

    @ParameterizedTest @ValueSource(strings={"KILLED","SUCCESS","FAILED","TIMEOUT"})
    void duplicateStopDoesNotStandInForReceipt(String terminal) {
        Task t=task("daily",5,"0 0 0 * * *");
        var day=LocalDate.of(2024,2,29);
        var req=new BatchService.Request(t.id(),day,day,false,List.of(),1,false,null,null);
        String key=batches.preview(req).fingerprint();
        var confirmed=new BatchService.Request(t.id(),day,day,false,List.of(),1,false,null,key);
        tx(()->batches.submit(confirmed));
        long now=System.currentTimeMillis()+60000;
        tx(()->{batches.materialize();planner.release(now);});
        claim(0,now);
        var active=ledger.outstanding().get(0);
        long id=active.run().id();
        tx(()->runs.kill(1,id));
        assertEquals(InstanceState.CANCEL_REQUESTED,runs.get(1,id).state());
        assertEquals("BATCH_OVERLAP",assertThrows(BdpException.class,()->tx(()->batches.submit(confirmed))).getErrorCode());
        tx(()->runs.kill(1,id));
        ledger=new DispatchLedger(runs,batches);
        assertThrows(BdpException.class,()->tx(()->runs.kill(2,id)));
        assertEquals("BATCH_OVERLAP",assertThrows(BdpException.class,()->tx(()->batches.submit(confirmed))).getErrorCode());
        tx(()->{batches.materialize();planner.release(now+1000);});
        claim(1,now+1000);
        assertEquals(1,batches.list().size());
        assertEquals(1,ledger.outstanding().size());
        assertEquals(1,f.db.queryForObject("select count(*) from bdp_offline_task_attempt where finished_at is null",Integer.class));
        var pending=ledger.outstanding().get(0);
        assertEquals(active.dispatchId(),pending.dispatchId());
        assertEquals(InstanceState.CANCEL_REQUESTED,pending.run().state());
        var receipt=new ObjectMapper().createObjectNode().put("dispatchId",pending.dispatchId())
                .put("workerId",pending.worker()).put("status",terminal);
        tx(()->ledger.accept(pending,receipt,now+2000));
        tx(()->ledger.accept(pending,receipt.put("status","LOST"),now+3000));
        assertEquals(InstanceState.valueOf(terminal),runs.get(1,id).state());
        assertEquals(now+2000,f.db.queryForObject("select finished_at from bdp_offline_task_attempt",Long.class));
        assertTrue(ledger.outstanding().isEmpty());
        assertThrows(BdpException.class,()->tx(()->runs.kill(1,id)));
    }

    @Test void repeatedStopOfRunningAttemptKeepsWorkerAndDispatch() {
        Task work=task("running",4,"0 0 0 * * *");
        due(work);
        tx(()->{planner.materialize(start);planner.release(start);});
        claim(0,start);
        var dispatched=ledger.outstanding().get(0);
        tx(()->ledger.finish(dispatched,InstanceState.RUNNING,"",start+50));
        for(int i=0;i<3;i++) tx(()->runs.kill(1,dispatched.run().id()));
        var pending=ledger.outstanding().get(0);
        assertEquals(InstanceState.CANCEL_REQUESTED,pending.run().state());
        assertEquals(dispatched.dispatchId(),pending.dispatchId());
        assertEquals(dispatched.worker(),pending.worker());
    }
}