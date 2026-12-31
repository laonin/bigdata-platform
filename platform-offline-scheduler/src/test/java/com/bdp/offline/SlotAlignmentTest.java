package com.bdp.offline;

import com.bdp.common.exception.BdpException;
import com.bdp.offline.engine.Schedule;
import com.bdp.offline.lineage.Dag;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import static com.bdp.offline.Tasks.*;
import static org.junit.jupiter.api.Assertions.*;

class SlotAlignmentTest {
    private final TaskServiceTest f = new TaskServiceTest();
    @BeforeEach void setup(){f.setup();}
    private static final String FIVE="0 5 * * * *", TEN="0 10 * * * *", HOURLY="0 0 * * * *";
    private Draft draft(String cron,String zone,List<Dag.Edge> edges) {
        return new Draft("qa",0,"tester","DORIS_SQL",3L,"select 1",cron,zone,5,60,1,5,true,1,true,Map.of(),"","",edges,true);
    }
    private Task save(Task task,String cron,Dag.Edge... edges) {
        return f.tx.execute(s->f.service.save(task.id(),new Edit(task.code(),task.revision(),draft(cron,"UTC",List.of(edges)))));
    }
    private Dag.Edge current(Task up){return new Dag.Edge(up.id(),0,"AUTO_CONFIRMED");}
    private void rejected(Task up,Task down,Task pending) {
        var ex=assertThrows(BdpException.class,()->f.publish(pending));
        assertEquals("DEPENDENCY_SLOT_MISMATCH",ex.getErrorCode());
        assertEquals(409,ex.getHttpStatus());
        var details=(Map<?,?>)ex.getDetails();
        assertEquals(up.id(),details.get("upstreamId"));
        assertEquals(down.id(),details.get("downstreamId"));
        assertTrue(Schedule.matches(TEN,"UTC",(Long)details.get("bizTime")));
        var after=f.store.task(1,pending.id());
        assertEquals(pending.publishedNo(),after.publishedNo());
        assertEquals(pending.revision(),after.revision());
        assertEquals(pending.nextFire(),after.nextFire());
        assertEquals(pending.publishedNo(),f.store.versions(1,pending.id()).size());
    }
    @Test void directAndRecovery(){
        var up=f.publish(save(f.create("source"),FIVE));
        var down=save(f.create("target"),TEN,current(up));
        rejected(up,down,down);
        assertEquals("ACTIVE",f.publish(save(down,TEN,new Dag.Edge(up.id(),-1,"MANUAL_PINNED"))).state());
    }
    @Test void changingUpstreamAlsoChecksPublishedConsumers(){
        var source=f.publish(save(f.create("up"),TEN));
        var target=f.publish(save(f.create("down"),TEN,current(source)));
        save(target,FIVE); // the live consumer still fires at :10
        var pending=save(source,FIVE);
        rejected(pending,target,pending);
        assertEquals(TEN,f.store.snapshot(source.id(),1).cron());
    }
    @Test void ignoresUnpublishedAndExcluded(){
        var up=f.publish(save(f.create("up"),FIVE));
        save(up,TEN);
        var target=save(f.create("down"),TEN,current(up));
        rejected(up,target,target);
        assertEquals(1,f.publish(save(target,TEN,new Dag.Edge(up.id(),0,"MANUAL_EXCLUDED"))).publishedNo());
    }
    @Test void fasterUpstreamIsAllowedWhenAllTimesMatch(){
        var source=f.publish(save(f.create("five"),"*/5 * * * *"));
        assertEquals(1,f.publish(save(f.create("target"),HOURLY,current(source))).publishedNo());
    }
    @Test void calendarAndZones(){
        long t=Instant.parse("2024-03-01T00:00:00Z").toEpochMilli();
        var daily=draft("0 0 0 * * *","UTC",List.of());
        var local=draft("0 0 8 * * *","Asia/Taipei",List.of());
        var dates=Schedule.preview(daily.cron(),daily.zone(),t);
        assertDoesNotThrow(()->SlotAlignment.compare(1,local,2,daily,dates));
        var weekdays=draft("0 0 0 * * MON-FRI","UTC",List.of());
        assertThrows(BdpException.class,()->SlotAlignment.compare(1,weekdays,2,daily,dates));
        for(String instant:List.of("2024-11-03T05:30:00Z","2024-11-03T06:30:00Z"))
            assertTrue(Schedule.matches("0 30 1 * * *","America/New_York",Instant.parse(instant).toEpochMilli()));
    }
}
