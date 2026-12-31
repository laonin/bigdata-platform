package com.bdp.offline;

import com.bdp.offline.engine.InstanceState;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;
import static com.bdp.offline.Tasks.*;

/** Local H2 transactions. Worker IDs and terminal receipts are synthetic. */
class DispatchAgingTest {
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

    @ParameterizedTest @ValueSource(booleans={false,true})
    void boundedPriorityAdvantageUnderContinuousAdmission(boolean restart) {
        Task low=task("low",1,"0 0 0 * * *");
        Task hi=task("fast",9,"* * * * * *");
        Task other=task("also_fast",9,"* * * * * *");
        due(low); due(hi); due(other);
        int first=-1, lowCount=0, served=0;
        int rounds=restart?64:256;
        for(int i=0;i<rounds;i++) {
            long now=start+1000L*i;
            if(restart) {
                ledger=new DispatchLedger(runs,batches);
                planner=new SlotPlanner(runs,batches);
            }
            tx(()->{planner.materialize(now);planner.release(now);});
            claim(i,now);
            var attempts=ledger.outstanding();
            assertEquals(2,attempts.size());
            assertEquals(2,attempts.stream().map(a->a.run().taskId()).distinct().count());
            for(var a:attempts) {
                if(a.run().taskId()==low.id()){
                    if(first<0) first=i+1;
                    lowCount++;
                }
                served++;
                tx(()->ledger.finish(a,InstanceState.SUCCESS,"ok",now+900));
            }
        }
        System.out.printf("R150 rounds=%d rebuild=%s capacity=2 perTask=1 served=%d firstLow=%d lowCount=%d%n",
                rounds,restart,served,first,lowCount);
        assertEquals(10,first); // 8 seconds of advantage, then tie on priority, then the old run wins.
        assertEquals(1,lowCount);
        assertEquals(2,f.db.queryForObject("select count(distinct worker_id) from bdp_offline_task_attempt",Integer.class));
    }

    @Test void capAppliesEvenToExtremePrioritiesButRawPriorityStillBreaksTies() {
        Task low=task("first",0,"0 0 0 * * *");
        Task high=task("second",10,"0 0 0 * * *");
        Task top=task("third",Integer.MAX_VALUE,"0 0 0 * * *");
        due(low);due(high);due(top);
        tx(()->{planner.materialize(start);planner.release(start);});
        f.db.update("update bdp_offline_task_instance set ready_at=? where task_id<>?",start+10001,low.id());
        tx(()->ledger.claim("w",1,start+10001));
        var first=ledger.outstanding().get(0);
        assertEquals(low.id(),first.run().taskId());
        tx(()->ledger.finish(first,InstanceState.SUCCESS,"ok",start+10002));
        tx(()->ledger.claim("w",1,start+10003));
        assertEquals(top.id(),ledger.outstanding().get(0).run().taskId());
    }

    @Test void oldBatchCannotTakeReservedCapacityOrPassLiveLane() {
        Task batch=task("backfill",10,"0 0 0 * * *");
        Task cron=task("ordinary",0,"0 0 0 * * *");
        var day=LocalDate.of(2024,2,29);
        var req=new BatchService.Request(batch.id(),day,day,false,List.of(),1,false,null,null);
        var confirmed=new BatchService.Request(batch.id(),day,day,false,List.of(),1,false,null,batches.preview(req).fingerprint());
        tx(()->batches.submit(confirmed));
        long now=System.currentTimeMillis()+60000;
        tx(()->{batches.materialize();planner.release(now);});
        due(cron);
        tx(()->{planner.materialize(start);planner.release(now+30000);ledger.claim("w",2,now+30000);});
        assertEquals(1,ledger.outstanding().size());
        var live=ledger.outstanding().get(0);
        assertEquals(cron.id(),live.run().taskId());
        tx(()->ledger.finish(live,InstanceState.SUCCESS,"ok",now+30001));
        tx(()->ledger.claim("w",2,now+30002));
        assertEquals(batch.id(),ledger.outstanding().get(0).run().taskId());
    }
}