package com.bdp.offline;

import com.bdp.offline.engine.Schedule;
import com.bdp.offline.lineage.Dag;
import com.bdp.common.exception.BdpException;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import java.time.Instant;
import java.util.*;
import java.util.stream.Stream;
import static com.bdp.offline.Tasks.*;
import static org.junit.jupiter.api.Assertions.*;

/** Synthetic scheduler integration only. No real execution source, clock or Worker. */
class CrossCycle137Test {
    TaskServiceTest f;
    SlotPlanner planner;
    DispatchLedger ledger;
    static final String H="0 0 * * * *", D="0 0 0 * * *", F="0 */5 * * * *", U="UTC";
    static long time(String s){ return Instant.parse(s+"Z").toEpochMilli(); }
    @BeforeEach void setup() throws Exception {
        f=new TaskServiceTest();
        if(System.getenv("R89_DIR")==null)f.setup();
        else f.setup(new IsolatedBatchMysqlIT().testSource());
        restart();
    }
    void restart(){
        var runs=new RunStore(f.store);
        var batches=new BatchService(f.store,f.actor,false);
        planner=new SlotPlanner(runs,batches);
        ledger=new DispatchLedger(runs,batches);
    }
    Dag.Edge edge(Task a,int offset){return new Dag.Edge(a.id(),offset,"MANUAL_PINNED");}
    Draft draft(String cron,String zone,List<Dag.Edge> edges){
        return new Draft("qa",0,"tester","DORIS_SQL",3L,"select 1",cron,zone,5,60,1,5,true,1,true,Map.of(),"","",edges,true);
    }
    Task publish(String code,String cron,String zone,Dag.Edge... edges){
        return f.publish(f.tx.execute(s->f.service.save(0,new Edit(code,0,draft(cron,zone,List.of(edges))))));
    }
    Task update(Task a,String cron,List<Dag.Edge> edges){
        return f.publish(f.tx.execute(s->f.service.save(a.id(),new Edit(a.code(),a.revision(),draft(cron,U,edges)))));
    }
    void seed(Task up,long t,String state){
        f.db.update("insert into bdp_offline_task_instance(task_id,version_no,slot,biz_time,priority,state,attempt_no,ready_at,created_at,updated_at) values(?,?,'CRON',?,5,?,1,0,0,0)",up.id(),up.publishedNo(),t,state);
    }
    void make(Task t,long at){
        assertEquals(at,Schedule.preview(t.draft().cron(),t.draft().zone(),at-1000).get(0));
        f.db.update("update bdp_offline_task set next_fire=? where id=?",at,t.id());
        f.tx.executeWithoutResult(s->planner.materialize(at));
    }
    String state(Task a,long at){
        return f.db.queryForObject("select state from bdp_offline_task_instance where task_id=? and biz_time=? and slot='CRON'",String.class,a.id(),at);
    }
    void release(long at){f.tx.executeWithoutResult(s->planner.release(at));}
    void claimOnce(Task a,long at){
        for(int i=0;i<2;i++)f.tx.executeWithoutResult(s->{planner.release(at);ledger.claim("synthetic",2,at);});
        assertEquals("DISPATCHED",state(a,at));
        assertEquals(1,f.db.queryForObject("select count(*) from bdp_offline_task_attempt",Integer.class));
    }
    record Mapping(String name,String upstream,String zone,int offset,String downstream,String at,String required){}
    static Stream<Mapping> mappings(){return Stream.of(
        new Mapping("5min_hour_aligned",F,U,0,H,"2024-03-01T01:00:00","2024-03-01T01:00:00"),
        new Mapping("5min_hour_previous",F,U,-1,H,"2024-03-01T01:00:00","2024-03-01T00:55:00"),
        new Mapping("5min_hour_12",F,U,-12,H,"2024-03-01T01:00:00","2024-03-01T00:00:00"),
        new Mapping("hour_day_last",H,U,-1,D,"2024-03-01T00:00:00","2024-02-29T23:00:00"),
        new Mapping("day_hour_last",D,U,-1,H,"2024-03-01T01:00:00","2024-03-01T00:00:00"),
        new Mapping("day_week_last",D,U,-1,"0 0 0 * * MON","2024-01-01T00:00:00","2023-12-31T00:00:00"),
        new Mapping("week_month_last","0 0 0 * * MON",U,-1,"0 0 0 1 * *","2024-03-01T00:00:00","2024-02-26T00:00:00"),
        new Mapping("month_end_leap","0 0 0 L * *",U,-1,D,"2024-03-01T00:00:00","2024-02-29T00:00:00"),
        new Mapping("taipei_utc",D,"Asia/Taipei",-1,D,"2024-03-01T00:00:00","2024-02-29T16:00:00"),
        new Mapping("ny_spring","0 30 2 * * *","America/New_York",-1,H,"2024-03-10T08:00:00","2024-03-09T07:30:00"),
        new Mapping("ny_fall_first","0 30 1 * * *","America/New_York",-2,H,"2024-11-03T07:00:00","2024-11-03T05:30:00"),
        new Mapping("ny_fall_second","0 30 1 * * *","America/New_York",-1,H,"2024-11-03T07:00:00","2024-11-03T06:30:00"),
        new Mapping("offset_366",D,U,-366,D,"2025-01-01T00:00:00","2024-01-01T00:00:00")
    );}
    @ParameterizedTest @MethodSource("mappings")
    void slotMustMatch(Mapping m){
        var up=publish("up",m.upstream,m.zone);
        var down=publish("down",m.downstream,U,edge(up,m.offset));
        long at=time(m.at), required=time(m.required);
        assertEquals(required,Schedule.preview(m.upstream,m.zone,required-1000).get(0));
        if(m.offset<0)assertEquals(required,Schedule.previous(m.upstream,m.zone,at,m.offset));
        make(down,at);
        seed(up,Schedule.previous(m.upstream,m.zone,required,-1),"SUCCESS");
        release(at);
        assertEquals("WAITING_DEPENDENCY",state(down,at));
        seed(up,required,"SUCCESS");
        restart();claimOnce(down,at);
        System.out.printf("R137 %s at=%sZ expected=%sZ wrong=WAITING exact=DISPATCHED attempts=1%n",m.name,m.at,m.required);
    }

    @Test void lastIsNotAllTwelve(){
        var up=publish("up",F,U);
        var one=publish("last_only",H,U,edge(up,-1));
        var twelve=publish("all_twelve",H,U,java.util.stream.IntStream.rangeClosed(1,12).mapToObj(i->edge(up,-i)).toArray(Dag.Edge[]::new));
        long t=time("2024-02-29T01:00:00");
        make(one,t);make(twelve,t);
        seed(up,t-300000,"SUCCESS");release(t);
        assertEquals("QUEUED",state(one,t));
        assertEquals("WAITING_DEPENDENCY",state(twelve,t));
        for(int i=2;i<=12;i++)seed(up,t-i*300000L,i==7?"FAILED":"SUCCESS");
        release(t);
        assertEquals("QUEUED",state(one,t));assertEquals("SKIPPED",state(twelve,t));
        System.out.println("R137 lastVsAll lastOnly=QUEUED all12=WAITING then middleFailure=SKIPPED");
    }
    @Test void mixedUpstreamPeriods(){
        var a=publish("hour",H,U);var b=publish("day",D,"Asia/Taipei");
        var c=publish("weekly","0 0 0 * * MON",U,edge(a,-1),edge(b,-1));
        long t=time("2024-03-04T00:00:00");
        make(c,t);
        seed(a,t-3600000,"SUCCESS");release(t);
        assertEquals("WAITING_DEPENDENCY",state(c,t));
        seed(b,t-8*3600000,"SUCCESS");claimOnce(c,t);
        System.out.println("R137 mixed upstream UTC hour + Asia/Taipei day to week=DISPATCHED once");
    }
    @Test void historicalSelfDependencyFirstSlot(){
        var saved=f.create("prior_day");
        var daily=update(saved,D,List.of(edge(saved,-1)));
        long t=time("2024-03-01T00:00:00");
        make(daily,t);release(t);release(t+86400000);
        assertEquals("WAITING_DEPENDENCY",state(daily,t));
        seed(daily,t-86400000,"SUCCESS");claimOnce(daily,t);
        System.out.println("R137 self prior missing WAITING; seeded prior CRON success DISPATCHED once");
    }
    @Test void unreachableSameSlotRejectedBeforeAnyInstances() {
        var up=publish("minute05","0 5 * * * *",U);
        var ex=assertThrows(BdpException.class,()->publish("minute10","0 10 * * * *",U,edge(up,0)));
        assertEquals("DEPENDENCY_SLOT_MISMATCH",ex.getErrorCode());
        assertEquals(1,f.db.queryForObject("select count(*) from bdp_offline_task_version",Integer.class));
        assertEquals(0,f.db.queryForObject("select count(*) from bdp_offline_task_instance",Integer.class));
        System.out.println("R144 minute05 -> minute10 zero offset blocked before instances");
    }
    @Test void pendingDownstreamMustNotChangeTargetAfterUpstreamRepublish(){
        var a=publish("hourly",H,U);
        var b=publish("down","0 15 * * * *",U,edge(a,-1));
        long t=time("2024-03-01T10:15:00");
        long midnight=time("2024-03-01T00:00:00"),ten=time("2024-03-01T10:00:00");
        seed(a,midnight,"SUCCESS");seed(a,ten,"RUNNING");
        make(b,t);release(t);assertEquals("WAITING_DEPENDENCY",state(b,t));
        var newer=update(a,D,List.of());
        assertEquals(2,newer.publishedNo());
        restart();release(t+3000);
        String after=state(b,t);
        if(after.equals("QUEUED"))f.tx.executeWithoutResult(s->ledger.claim("synthetic",3,t+3000));
        System.out.printf("R137 changedSchedule upstreamV1=hourly v2=daily required10=%s older00=%s before=WAITING after=%s claim=%s%n",
          state(a,ten),state(a,midnight),after,state(b,t));
        assertEquals("WAITING_DEPENDENCY",after,"Unfinished 10:00 must not be replaced with a 00:00 result after republish");
    }
    @Test void rejectOutOfRange(){
        var a=publish("up",D,U);
        var ex=assertThrows(BdpException.class,()->publish("bad",D,U,edge(a,-367)));
        assertEquals("INVALID_UPSTREAM",ex.getErrorCode());
        assertThrows(IllegalArgumentException.class,()->edge(a,1));
        System.out.println("R137 reject offsets -367 and +1");
    }
}
