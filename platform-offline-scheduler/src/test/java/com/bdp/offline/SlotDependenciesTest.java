package com.bdp.offline;

import com.bdp.offline.lineage.Dag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SlotDependenciesTest {
    @ParameterizedTest
    @CsvSource({
            "ABSENT,FAILED,true,SKIPPED",
            "RUNNING,TIMEOUT,true,SKIPPED",
            "RETRY_WAIT,LOST,true,SKIPPED",
            "ABSENT,KILLED,true,SKIPPED",
            "ABSENT,SKIPPED,true,SKIPPED",
            "ABSENT,SUCCESS,true,WAITING_DEPENDENCY",
            "RUNNING,SUCCESS,true,WAITING_DEPENDENCY",
            "SUCCESS,SUCCESS,false,WAITING_DEPENDENCY",
            "SUCCESS,SUCCESS,true,QUEUED"
    })
    void failuresAreIndependentOfEdgeOrder(String a, String b, boolean ready, String expected) {
        var f=new TaskServiceTest();
        f.setup();
        var first=f.publish(f.create("first"));
        var second=f.publish(f.create("second"));
        var excluded=f.publish(f.create("excluded"));
        var probes=new AtomicInteger();
        var planner=new SlotPlanner(new RunStore(f.store),new BatchService(f.store,f.actor,false),
                List.of((env,id,version,time)->{probes.incrementAndGet();return ready;}));
        var x=new Dag.Edge(first.id(),0,"MANUAL_PINNED");
        var y=new Dag.Edge(second.id(),0,"MANUAL_PINNED");
        var ignored=new Dag.Edge(excluded.id(),0,"MANUAL_EXCLUDED");
        insert(f,first.id(),a);
        insert(f,second.id(),b);
        insert(f,excluded.id(),"FAILED");
        for (var edges : List.of(List.of(x,y,ignored),List.of(ignored,y,x))) {
            var d=f.draft("select 2",0,edges);
            var task=f.publish(f.create(edges.get(0)==x?"direct":"reverse"));
            f.publish(f.tx.execute(tx->f.service.save(task.id(),new Tasks.Edit(task.code(),task.revision(),d))));
            f.db.update("""
                    insert into bdp_offline_task_instance(task_id,version_no,slot,biz_time,priority,state,
                    attempt_no,ready_at,created_at,updated_at) values(?,2,'CRON',3600000,5,'WAITING_DEPENDENCY',0,0,0,0)
                    """,task.id());
        }
        f.tx.executeWithoutResult(tx->planner.release(3600000));
        var states=f.db.queryForList("select state from bdp_offline_task_instance where version_no=2",String.class);
        assertEquals(List.of(expected,expected),states);
        assertEquals(expected.equals("SKIPPED")?2:0,f.db.queryForObject(
                "select count(*) from bdp_offline_task_instance where reason='UPSTREAM_FAILED'",Integer.class));
        assertEquals(a.equals("SUCCESS")&&b.equals("SUCCESS")?2:0,probes.get());
    }

    private void insert(TaskServiceTest f,long task,String state) {
        if ("ABSENT".equals(state)) return;
        f.db.update("""
                insert into bdp_offline_task_instance(task_id,version_no,slot,biz_time,priority,state,
                attempt_no,ready_at,created_at,updated_at) values(?,1,'CRON',3600000,5,?,1,7200000,0,0)
                """,task,state);
    }
}
