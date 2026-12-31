package com.bdp.offline;

import com.bdp.offline.engine.Schedule;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.bdp.offline.lineage.Dag;
import com.bdp.common.exception.BdpException;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.time.Instant;
import java.time.LocalDate;
import com.bdp.offline.BatchService.Request;
import java.util.*;
import static com.bdp.offline.Tasks.*;
import static org.junit.jupiter.api.Assertions.*;

/** Synthetic scheduler integration only. No real execution source, clock or Worker. */
class FrozenDependencyTest {
    TaskServiceTest f;
    SlotPlanner planner;
    DispatchLedger ledger;
    BatchService batches;
    static final LocalDate DAY=LocalDate.parse("2024-03-01");
    static final long NOW=time("2024-03-01T10:15:00"), TEN=time("2024-03-01T10:00:00");
    static final String DOWN="0 15 10 * * *";
    static final String H="0 0 * * * *", D="0 0 0 * * *", U="UTC";
    static long time(String s){ return Instant.parse(s+"Z").toEpochMilli(); }
    @BeforeEach void setup() throws Exception {
        f=new TaskServiceTest();
        initDatabase();
        restart();
    }
    void initDatabase() throws Exception { f.setup(); }
    @AfterEach void close() {
        if (f.db != null) f.db.execute("SHUTDOWN");
    }
    void restart(){
        var runs=new RunStore(f.store);
        batches=new BatchService(f.store,f.actor,false);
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
        long now=at+5000;
        for(int i=0;i<2;i++)f.tx.executeWithoutResult(s->{planner.release(now);ledger.claim("synthetic",2,now);});
        assertEquals("DISPATCHED",state(a,at));
        assertEquals(1,f.db.queryForObject("select count(*) from bdp_offline_task_attempt",Integer.class));
    }
    @ParameterizedTest @ValueSource(strings={"SUCCESS","FAILED"})
    void pendingDownstreamMustNotChangeTargetAfterUpstreamRepublish(String terminal){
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
        System.out.printf("R138 changedSchedule upstreamV1=hourly v2=daily required10=%s older00=%s before=WAITING after=%s claim=%s%n",
          state(a,ten),state(a,midnight),after,state(b,t));
        assertEquals("WAITING_DEPENDENCY",after,"Unfinished 10:00 must not be replaced with a 00:00 result after republish");
        finish(a,ten,"CRON",terminal);
        restart();
        release(t+4000);
        if (terminal.equals("SUCCESS")) claimOnce(b,t);
        else {
            assertEquals("SKIPPED",state(b,t));
            assertEquals("UPSTREAM_FAILED",reason(b));
        }
    }

    String reason(Task b) {
        return f.db.queryForObject("select reason from bdp_offline_task_instance where task_id=?",String.class,b.id());
    }
    void finish(Task a,long t,String slot,String terminal) {
        assertEquals(1,f.db.update("update bdp_offline_task_instance set state=? where task_id=? and biz_time=? and slot=?",
                terminal,a.id(),t,slot));
    }
    long id(Task task,String slot) {
        return f.db.queryForObject("select id from bdp_offline_task_instance where task_id=? and slot=? and biz_time=?",
                Long.class,task.id(),slot,NOW);
    }

    @Test void multipleOffsetsShareCalendarAndNewMaterializationsUseRepublishedCalendar() {
        var a=publish("hourly",H,U);
        var b=publish("daily",DOWN,U,edge(a,-1),edge(a,-2));
        seed(a,TEN,"SUCCESS");
        seed(a,TEN-3600000,"RUNNING");
        make(b,NOW);
        assertEquals(1,f.db.queryForObject("select count(*) from bdp_offline_dependency_version",Integer.class));
        var a2=update(a,D,List.of());
        restart();
        release(NOW);
        assertEquals("WAITING_DEPENDENCY",state(b,NOW));
        finish(a,TEN-3600000,"CRON","SUCCESS");
        release(NOW);
        assertEquals("QUEUED",state(b,NOW));
        seed(a2,time("2024-03-01T00:00:00"),"SUCCESS");
        seed(a2,time("2024-03-02T00:00:00"),"SUCCESS");
        long next=time("2024-03-02T10:15:00");
        make(b,next);
        restart();
        release(next);
        assertEquals("QUEUED",state(b,next));
        assertEquals(2,f.db.queryForObject("select max(version_no) from bdp_offline_dependency_version",Integer.class));
    }

    @Test void materializationRollbackLeavesNoOrphanBindingOrCursorDrift() {
        var a=publish("hourly",H,U);
        var b=publish("consumer",DOWN,U,edge(a,-1));
        f.db.update("update bdp_offline_task set next_fire=? where id=?",NOW,b.id());
        f.tx.executeWithoutResult(status->{
            planner.materialize(NOW);
            assertEquals(1,f.db.queryForObject("select count(*) from bdp_offline_dependency_version",Integer.class));
            status.setRollbackOnly();
        });
        assertEquals(0,f.db.queryForObject("select count(*) from bdp_offline_dependency_version",Integer.class));
        assertEquals(0,f.db.queryForObject("select count(*) from bdp_offline_task_instance",Integer.class));
        assertEquals(NOW,f.db.queryForObject("select next_fire from bdp_offline_task where id=?",Long.class,b.id()));
        restart();
        make(b,NOW);
        assertEquals("WAITING_DEPENDENCY",state(b,NOW));
    }

    @Test void changedZoneAloneCannotMoveToPreviousUtcDate() {
        var a=publish("daily",D,U);
        var b=publish("consumer",DOWN,U,edge(a,-1));
        seed(a,time("2024-03-01T00:00:00"),"SUCCESS");
        make(b,NOW);
        f.publish(f.tx.execute(s->f.service.save(a.id(),new Edit(a.code(),a.revision(),draft(D,"Asia/Taipei",List.of())))));
        restart();
        claimOnce(b,NOW);
    }

    @ParameterizedTest @ValueSource(strings={"legacy","missing","wrongVersion","missingChild","wrongEnv"})
    void cannotProveCalendarNeverReleases(String fault) {
        var a=publish("hourly",H,U);
        var b=publish("consumer",DOWN,U,edge(a,-1));
        seed(a,TEN,"SUCCESS");
        make(b,NOW);
        var newer=update(a,H,List.of());
        switch (fault) {
            case "legacy" -> f.db.update("delete from bdp_offline_dependency_version");
            case "missing" -> f.db.update("delete from bdp_offline_task_version where task_id=? and version_no=1",a.id());
            case "missingChild" -> f.db.update("delete from bdp_offline_task_version where task_id=?",b.id());
            case "wrongVersion" -> f.db.update("update bdp_offline_task_instance set version_no=? where task_id=?",newer.publishedNo(),a.id());
            case "wrongEnv" -> f.db.update("update bdp_offline_task set environment_id=2 where id=?",a.id());
        }
        restart();
        release(NOW);
        assertEquals("SKIPPED",state(b,NOW));
        assertEquals("UPSTREAM_PLAN_UNVERIFIED",reason(b));
        assertEquals(0,f.db.queryForObject("select count(*) from bdp_offline_task_attempt",Integer.class));
    }

    Request request(Task root,boolean cascade,Long rerun,String hash) {
        return new Request(root.id(),DAY,DAY,cascade,List.of(),2,false,rerun,hash);
    }
    long submit(Task root,boolean cascade,Long rerun) {
        String hash=batches.preview(request(root,cascade,rerun,null)).fingerprint();
        return f.tx.execute(s->batches.submit(request(root,cascade,rerun,hash)).id());
    }
    void fill() {
        f.tx.executeWithoutResult(s->batches.materialize());
    }
    String batchState(Task b,long batch) {
        return f.db.queryForObject("select state from bdp_offline_task_instance where task_id=? and batch_id=? and biz_time=?",
                String.class,b.id(),batch,NOW);
    }
    @Test void externalScheduleChangeInvalidatesPreviewButNotSubmittedPlanOrFailedOnlyRetry() {
        var a=publish("hourly",H,U);
        var b=publish("consumer",DOWN,U,edge(a,-1));
        String hash=batches.preview(request(b,false,null,null)).fingerprint();
        var a2=update(a,H,List.of());
        assertEquals("BATCH_PREVIEW_CHANGED",assertThrows(BdpException.class,
                ()->f.tx.execute(s->batches.submit(request(b,false,null,hash)))).getErrorCode());
        long batch=submit(b,false,null);
        seed(a2,TEN,"SUCCESS");
        update(a2,D,List.of());
        restart();
        fill();
        release(time("2100-01-01T00:00:00"));
        assertEquals("QUEUED",batchState(b,batch));
        finish(b,NOW,"B"+batch,"FAILED");
        f.tx.executeWithoutResult(s->batches.pause(batch));
        long retry=f.tx.execute(s->batches.retry(batch));
        restart();
        fill();
        release(time("2100-01-01T00:00:00"));
        assertEquals("QUEUED",batchState(b,retry));
        assertEquals("FAILED",batchState(b,batch));
    }

    @Test void secondPageInheritsExternalCalendarAfterRestart() {
        var a=publish("hourly",H,U);
        var b=publish("consumer","0 15 * * * *",U,edge(a,-1));
        var end=DAY.plusDays(5);
        var preview=batches.preview(new Request(b.id(),DAY,end,false,List.of(),2,false,null,null));
        assertEquals(144,preview.count());
        long batch=f.tx.execute(s->batches.submit(
                new Request(b.id(),DAY,end,false,List.of(),2,false,null,preview.fingerprint())).id());
        fill();
        assertEquals(128,f.db.queryForObject("select count(*) from bdp_offline_task_instance where batch_id=?",Integer.class,batch));
        update(a,D,List.of());
        restart();
        fill();
        assertEquals(144,f.db.queryForObject("select count(*) from bdp_offline_task_instance where batch_id=?",Integer.class,batch));
        long target=time("2024-03-06T10:15:00");
        seed(a,time("2024-03-06T10:00:00"),"SUCCESS");
        // Isolate the second-page slot from the first page without changing its state.
        f.db.update("update bdp_offline_task_instance set ready_at=? where batch_id=? and biz_time<>?",Long.MAX_VALUE,batch,target);
        release(time("2100-01-01T00:00:00"));
        assertEquals("QUEUED",f.db.queryForObject("select state from bdp_offline_task_instance where batch_id=? and biz_time=?",
                String.class,batch,target));
    }

    @Test void individualCronRerunKeepsOriginalCalendar() {
        var a=publish("hourly",H,U);
        var b=publish("consumer",DOWN,U,edge(a,-1));
        seed(a,TEN,"SUCCESS");
        make(b,NOW);
        release(NOW);
        finish(b,NOW,"CRON","FAILED");
        update(a,D,List.of());
        restart();
        long batch=submit(b,false,id(b,"CRON"));
        fill();
        release(time("2100-01-01T00:00:00"));
        assertEquals("QUEUED",batchState(b,batch));
    }

    @ParameterizedTest @ValueSource(strings={"single","failedOnly","legacy"})
    void repeatedBatchStillUsesSuccessfulParentFromOriginalPlan(String mode) throws Exception {
        var a=publish("hourly","0 15 * * * *",U);
        var b=publish("consumer",DOWN,U,edge(a,0),edge(a,-1));
        long original=submit(a,true,null);
        if (mode.equals("legacy")) removeHistory(original);
        var conflict=assertThrows(BdpException.class,()->update(a,D,List.of()));
        assertEquals("DEPENDENCY_SLOT_MISMATCH",conflict.getErrorCode());
        var saved=f.store.task(1,a.id());
        assertEquals(1,saved.publishedNo());
        // Keep zero offset aligned. Previous daily 10:15 still differs from hourly 09:15.
        assertEquals(2,update(saved,DOWN,List.of()).publishedNo());
        restart();
        fill();
        finish(a,NOW,"B"+original,"SUCCESS");
        finish(a,NOW-3600000,"B"+original,"SUCCESS");
        release(time("2100-01-01T00:00:00"));
        assertEquals("QUEUED",batchState(b,original));
        finish(b,NOW,"B"+original,"FAILED");
        f.tx.executeWithoutResult(s->batches.pause(original));
        // The zero-offset dependency of a new individual rerun still resolves to CRON.
        if (mode.equals("single")) seed(a,NOW,"SUCCESS");
        long retry=mode.equals("single") ? submit(b,false,id(b,"B"+original)) :
                f.tx.execute(s->batches.retry(original));
        restart();
        fill();
        release(time("2100-01-01T00:00:00"));
        assertEquals("QUEUED",batchState(b,retry));
        assertEquals("FAILED",batchState(b,original));
        if (mode.equals("single")) {
            finish(b,NOW,"B"+retry,"FAILED");
            long again=submit(b,false,id(b,"B"+retry));
            restart();
            fill();
            release(time("2100-01-01T00:00:00"));
            assertEquals("QUEUED",batchState(b,again));
        }
    }

    void removeHistory(long batch) throws Exception {
        var mapper=new ObjectMapper();
        var plan=mapper.readTree(f.db.queryForObject("select plan from bdp_offline_backfill_batch where id=?",String.class,batch));
        for (var lane : plan.path("lanes")) ((com.fasterxml.jackson.databind.node.ObjectNode)lane).remove("history");
        f.db.update("update bdp_offline_backfill_batch set plan=? where id=?",mapper.writeValueAsString(plan),batch);
    }

    @Test void legacyBatchWithoutAnUpstreamLaneCannotBorrowCronSuccess() throws Exception {
        var a=publish("hourly",H,U);
        var b=publish("consumer",DOWN,U,edge(a,-1));
        seed(a,TEN,"SUCCESS");
        long batch=submit(b,false,null);
        removeHistory(batch);
        restart();
        fill();
        release(time("2100-01-01T00:00:00"));
        assertEquals("SKIPPED",batchState(b,batch));
        assertEquals("UPSTREAM_PLAN_UNVERIFIED",reason(b));
        assertEquals("UPSTREAM_PLAN_UNVERIFIED",assertThrows(BdpException.class,
                ()->batches.preview(request(b,false,id(b,"B"+batch),null))).getErrorCode());
    }
}
