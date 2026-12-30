package com.bdp.offline;

import com.bdp.offline.engine.InstanceState;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.bdp.offline.Tasks.*;

/**
 * Standalone acceptance test for a disposable copy of the scheduler module.
 * Real V6/H2 ledger and version snapshots. Only the Worker reply is synthetic.
 */
class ReplayBoundaryTest {
    @ParameterizedTest
    @CsvSource({
        "DORIS_SQL,1,TIMEOUT,confirmed",
        "DORIS_SQL,1,FAILED,ordinary",
        "HIVE_SQL,0,TIMEOUT,confirmed",
        "HIVE_SQL,0,FAILED,ordinary",
        "DORIS_SQL,1,TIMEOUT,unknown",
        "HIVE_SQL,0,TIMEOUT,legacy",
        "HIVE_SQL,-1,TIMEOUT,confirmed",
        "DORIS_SQL,-1,FAILED,ordinary"
    })
    void check(String type,int affected,String state,String evidence) {
        var fixture=new SchedulerTest();
        fixture.setup();
        var f=fixture.f;
        f.sources.setSources(Map.of(1L,List.of(new Source(3,"qa",type,"dw","test"))));
        boolean partial=affected>=0;
        var script=partial?"insert into output_table select * from raw_table; select 2":"select 1";
        var draft=new Draft("replay",0,"tester",type,3L,script,"0 0 * * * *","UTC",
                5,60,1,5,true,1,true,Map.of(),"","",List.of(),true);
        var task=f.publish(f.tx.execute(s->f.service.save(0,new Edit("qa_replay",0,draft))));
        f.db.update("update bdp_offline_task set next_fire=? where id=?",3600000L,task.id());
        var ledger=fixture.ledger;
        var planner=fixture.planner;
        f.tx.executeWithoutResult(s->{
            planner.materialize(3600000);
            planner.release(3600000);
            ledger.claim("qa",1,3600000);
        });
        var attempt=ledger.outstanding().get(0);
        var reply=new ObjectMapper().createObjectNode();
        reply.put("workerId",attempt.worker()).put("dispatchId",attempt.dispatchId())
             .put("status",state).put("errorCode",switch(evidence) {
                 case "unknown" -> "SQL_CANCEL_UNCONFIRMED";
                 case "ordinary" -> "SQL_EXECUTION_FAILED";
                 default -> state;
             });
        if (partial) {
            reply.put("hasMore",true).putArray("logs").addObject()
                 .put("seq",1).put("message","statement 1 affected "+affected);
            f.tx.executeWithoutResult(s->ledger.accept(attempt,reply,3600001));
            assertEquals(InstanceState.DISPATCHED,fixture.runs.get(1,attempt.run().id()).state());
        }
        var logs=reply.put("hasMore",false).putArray("logs");
        var messages=switch(evidence) {
            case "unknown" -> List.of("SQL_CANCEL_UNCONFIRMED");
            case "confirmed" -> List.of("QUERY_CANCELLED","SQL_CANCEL_CONFIRMED");
            case "ordinary" -> List.of("SQL_EXECUTION_FAILED");
            default -> List.<String>of();
        };
        for (var m:messages) logs.addObject().put("seq",logs.size()+(partial?1:0)).put("message",m);
        f.tx.executeWithoutResult(s->ledger.accept(attempt,reply,3600002));
        var r=fixture.runs.get(1,attempt.run().id());
        f.tx.executeWithoutResult(s->{
            planner.release(3610000);
            ledger.claim("qa",1,3610000);
        });
        var after=fixture.runs.get(1,attempt.run().id());
        System.out.printf("REPLAY %s affected=%d %s %s -> %s %s attempt=%d%n",
                type,affected,state,evidence,r.state(),r.reason(),after.attemptNo());
        assertEquals(partial?InstanceState.valueOf(state):InstanceState.RETRY_WAIT,r.state());
        assertEquals(partial?1:2,after.attemptNo());
        assertEquals(partial?0:1,ledger.outstanding().size());
    }
}
