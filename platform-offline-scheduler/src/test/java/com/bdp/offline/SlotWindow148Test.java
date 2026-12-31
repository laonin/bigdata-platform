package com.bdp.offline;

import com.bdp.common.exception.BdpException;
import com.bdp.offline.engine.Schedule;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static com.bdp.offline.Tasks.*;
import static org.junit.jupiter.api.Assertions.*;

class SlotWindow148Test {
    private final FrozenDependencyTest h = new FrozenDependencyTest();
    private final String utc = "UTC";
    @BeforeEach void setup() throws Exception { h.setup(); }
    @AfterEach void close() { h.close(); }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void sixthDayMissing(boolean changeProducer) {
        // Keep well clear of the next fire while exercising the real publication clock.
        var now=Instant.now().atZone(ZoneOffset.UTC);
        String base="0 0 "+now.plusHours(12).getHour()+" * * ";
        var five=Schedule.preview(base+"*",utc,now.toInstant().toEpochMilli());
        assertEquals(5,five.size());
        String weekdays=base+five.stream().map(t->Instant.ofEpochMilli(t).atZone(ZoneOffset.UTC)
                .getDayOfWeek().name().substring(0,3)).collect(Collectors.joining(","));
        long sixth=five.get(4)+Duration.ofDays(1).toMillis();
        assertTrue(five.stream().allMatch(t->Schedule.matches(weekdays,utc,t)));
        assertFalse(Schedule.matches(weekdays,utc,sixth));
        var up=h.publish("producer",changeProducer?base+"*":weekdays,utc);
        var down=h.f.tx.execute(s->h.f.service.save(0,new Edit("consumer",0,
                h.draft(base+"*",utc,List.of(h.edge(up,0))))));
        if(changeProducer) h.f.publish(down);
        System.out.printf("R148 reverse=%s producer=%s UTC first=%s missing=%s%n",
                changeProducer,weekdays,Instant.ofEpochMilli(five.get(0)),Instant.ofEpochMilli(sixth));
        var e=assertThrows(BdpException.class,()->{
            if(changeProducer) h.update(up,weekdays,List.of());
            else h.f.publish(down);
        });
        assertEquals("DEPENDENCY_SLOT_MISMATCH",e.getErrorCode());
        var details=(Map<?,?>)e.getDetails();
        assertEquals(up.id(),details.get("upstreamId"));
        assertEquals(down.id(),details.get("downstreamId"));
        assertEquals(sixth,details.get("bizTime"));
        assertEquals(1,h.f.store.task(1,up.id()).publishedNo());
        assertEquals(changeProducer?1:0,h.f.store.task(1,down.id()).publishedNo());
    }

    private RunStore.Run instance(Task down) {
        return new RunStore(h.f.store).list(1,Long.MAX_VALUE).stream()
                .filter(r->r.taskId()==down.id()).findFirst().orElseThrow();
    }

    @Test void gapInLegacyCalendarWaitsWithActionableReasonAcrossRestart() {
        long at=Instant.parse("2024-03-10T07:30:00Z").toEpochMilli();
        var up=h.publish("local","0 30 2 * * *","America/New_York");
        assertFalse(Schedule.matches(up.draft().cron(),up.draft().zone(),at));
        // Install an existing release without running today's publication guard.
        var down=h.f.tx.execute(s->h.f.service.save(0,new Edit("legacy",0,
                h.draft("0 30 7 * * *",utc,List.of(h.edge(up,0))))));
        h.f.db.update("""
            insert into bdp_offline_task_version(task_id,version_no,snapshot,digest,publisher,published_at)
            values(?,1,?,'fixture','fixture',0)
            """,down.id(),h.f.store.json(down.draft()));
        h.f.db.update("update bdp_offline_task set published_no=1,state='ACTIVE' where id=?",down.id());
        h.seed(up,at-Duration.ofDays(1).toMillis(),"SUCCESS");
        h.make(down,at);
        h.release(at);
        h.restart();
        h.release(at+Duration.ofDays(30).toMillis());
        var run=instance(down);
        System.out.printf("R148 +30d state=%s reason=%s attempts=%s%n",run.state(),run.reason(),run.attemptNo());
        assertEquals("WAITING_DEPENDENCY",run.state().name());
        assertEquals(0,run.attemptNo());
        assertEquals("UPSTREAM_SLOT_MISMATCH",run.reason());
        assertEquals(at,run.bizTime());
        // A real late arrival (e.g. from the previous calendar) takes precedence.
        h.seed(up,at,"RUNNING");
        h.release(at+Duration.ofDays(31).toMillis());
        assertNull(instance(down).reason());
        assertEquals("WAITING_DEPENDENCY",h.state(down,at));
        h.f.db.update("update bdp_offline_task_instance set state='SUCCESS' where task_id=? and biz_time=?",up.id(),at);
        h.release(at+Duration.ofDays(32).toMillis());
        assertEquals("QUEUED",h.state(down,at));
    }

    @Test void delayedOrHistoricalUpstreamIsNotCalendarEvidence() {
        long at=Instant.parse("2024-01-13T00:00:00Z").toEpochMilli();
        var up=h.publish("weekday","0 0 0 * * MON-FRI",utc);
        var previous=h.publish("negative","0 0 0 * * *",utc,h.edge(up,-1));
        var local=h.publish("local","0 0 8 * * MON-FRI","Asia/Taipei",h.edge(up,0));
        h.make(local,at+Duration.ofDays(2).toMillis());
        h.make(previous,at);
        h.release(at+Duration.ofDays(2).toMillis());
        for(var task:List.of(previous,local)){
            assertEquals("WAITING_DEPENDENCY",instance(task).state().name());
            assertNull(instance(task).reason());
        }
        h.seed(up,at-Duration.ofDays(1).toMillis(),"SUCCESS");
        h.release(at+Duration.ofDays(2).toMillis());
        assertEquals("QUEUED",instance(previous).state().name());
        assertEquals("WAITING_DEPENDENCY",instance(local).state().name());
    }

    @Test void denseAndSparseCalendarsHaveBoundedRealSamples() {
        long now=Instant.parse("2024-01-07T23:59:59Z").toEpochMilli();
        var hourly=h.draft("0 0 * * * *",utc,List.of());
        var weekdays=h.draft("0 0 * * * MON-FRI",utc,List.of());
        var dense=Schedule.alignmentWindow(hourly.cron(),utc,now);
        assertTrue(dense.size()<=39);
        var error=assertThrows(BdpException.class,()->SlotAlignment.compare(1,weekdays,2,hourly,dense));
        assertEquals(Instant.parse("2024-01-13T00:00:00Z").toEpochMilli(),
                ((Map<?,?>)error.getDetails()).get("bizTime"));
        for (String schedule:List.of("0 */15 * * * *","0 5 0 * * *","0 0 0 * * *")) {
            var source=schedule.equals("0 0 0 * * *")?h.draft("0 0 0 * * MON",utc,List.of()):hourly;
            var consumer=h.draft(schedule,utc,List.of());
            assertThrows(BdpException.class,()->SlotAlignment.compare(1,source,2,consumer,
                    Schedule.alignmentWindow(schedule,utc,now)));
        }
        var weekly=Schedule.alignmentWindow("0 0 0 * * MON",utc,now);
        assertEquals(32,weekly.size());
        assertTrue(weekly.stream().allMatch(Schedule.matcher("0 0 8 * * *","Asia/Taipei")::test));
    }
}