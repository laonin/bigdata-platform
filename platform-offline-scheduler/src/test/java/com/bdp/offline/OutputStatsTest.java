package com.bdp.offline;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.bdp.offline.lineage.Dag;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static com.bdp.offline.Tasks.*;
import static com.bdp.offline.engine.InstanceState.*;
import static org.junit.jupiter.api.Assertions.*;

class OutputStatsTest {
    private final ObjectMapper mapper=new ObjectMapper();

    @Test void oldZeroMissingMalformedOrConflictingReportsNeverProveAnEmptyResult() throws Exception {
        assertNull(OutputStats.receipt(mapper.createObjectNode(),null));
        var old=mapper.createObjectNode().put("affectedRows",0);
        assertEquals("affectedRows=0",OutputStats.receipt(old,null));
        assertNull(OutputStats.read("affectedRows=0"));
        for(String invalid:List.of("-1","null","0.0","true","\"0\"","9223372036854775808")) {
            var response=old.deepCopy();
            response.putObject("stats").put("version",1).put("resultSet","PRESENT").set("returnedRows",mapper.readTree(invalid));
            var stats=OutputStats.read(OutputStats.receipt(response,null));
            assertNull(stats.returnedRows());
            assertNull(stats.outcome());
        }
        var wrong=old.deepCopy();
        wrong.putObject("stats").put("version",1).put("resultSet","PRESENT").put("returnedRows",0).put("affectedRows",0);
        assertEquals("UNKNOWN",OutputStats.read(OutputStats.receipt(wrong,null)).resultSet());
        wrong.putObject("stats").put("version",2).put("resultSet","NONE").put("affectedRows",0);
        assertNull(OutputStats.read(OutputStats.receipt(wrong,null)).affectedRows());
        assertNull(OutputStats.read("ROWS1:UNKNOWN:-:AFFECTED_WARN:extra"));
    }

    @Test void ruleMustBeNamedAndAnUnsetRuleRemainsAbsent() throws Exception {
        assertThrows(com.fasterxml.jackson.core.JsonProcessingException.class,()->mapper.readValue("0",QualityRule.class));
        assertThrows(com.fasterxml.jackson.core.JsonProcessingException.class,()->mapper.readValue("\"BLOCK\"",QualityRule.class));
        var legacy=mapper.readValue("{\"name\":\"older\"}",Draft.class);
        assertNull(legacy.qualityRule());
        assertFalse(mapper.valueToTree(legacy).has("qualityRule"));
    }

    @ParameterizedTest
    @CsvSource({
            ",PRESENT,0,,false",
            ",NONE,0,,false",
            ",UNKNOWN,-1,,false",
            ",NONE,-1,,false",
            ",PRESENT,2,,false",
            ",LEGACY,-1,,false",
            "RETURNED_WARN,PRESENT,0,ZERO,false",
            "RETURNED_BLOCK,PRESENT,0,ZERO,true",
            "RETURNED_BLOCK,PRESENT,2,PASS,false",
            "RETURNED_BLOCK,NONE,9,UNKNOWN,true",
            "RETURNED_BLOCK,LEGACY,-1,UNKNOWN,true",
            "AFFECTED_BLOCK,NONE,0,ZERO,true",
            "AFFECTED_BLOCK,NONE,9223372036854775807,PASS,false",
            "AFFECTED_WARN,NONE,-1,UNKNOWN,false",
            "AFFECTED_WARN,NONE,0,ZERO,false",
            "AFFECTED_BLOCK,UNKNOWN,-1,UNKNOWN,true",
            "AFFECTED_BLOCK,PRESENT,0,UNKNOWN,true"
    })
    @org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
    void onlyTheFrozenOptInRuleCanGateTheSixDependents(QualityRule rule,String kind,long count,
                                                        String expected,boolean blocked,
                                                        org.springframework.boot.test.system.CapturedOutput logs) throws Exception {
        var fixture=new SchedulerTest();
        fixture.setup();
        try {
            var f=fixture.f;
            long now=3600000;
            var draft=new Draft("source",0,"tester","DORIS_SQL",3L,"select 1","0 0 * * * *","UTC",
                    5,60,1,5,true,1,true,Map.of(),"","",List.of(),true,rule);
            assertEquals(rule!=null,f.store.json(draft).contains("qualityRule"));
            var source=f.publish(f.tx.execute(tx->f.service.save(0,new Edit("source",0,draft))));
            for(int i=0;i<6;i++) {
                String name="dep"+i;
                var down=f.draft("select 2",0,List.of(new Dag.Edge(source.id(),0,"MANUAL_PINNED")));
                f.publish(f.tx.execute(tx->f.service.save(0,new Edit(name,0,down))));
            }
            fixture.db.update("update bdp_offline_task set next_fire=?",now);
            f.tx.executeWithoutResult(tx->{
                fixture.planner.materialize(now);
                fixture.planner.release(now);
                fixture.ledger.claim("test",1,now);
            });
            var a=fixture.ledger.outstanding().get(0);
            assertEquals(source.id(),a.run().taskId());
            // Changing the draft must not turn off the rule on the current immutable run.
            f.tx.execute(tx->f.service.save(source.id(),new Edit("source",source.revision(),f.draft("select 2",0,List.of()))));
            var reply=mapper.createObjectNode().put("status","SUCCESS").put("workerId",a.worker())
                    .put("dispatchId",a.dispatchId()).put("affectedRows",0);
            if (!"LEGACY".equals(kind)) {
                ObjectNode stats=reply.putObject("stats").put("version",1).put("resultSet",kind);
                if (count>=0) stats.put("PRESENT".equals(kind)?"returnedRows":"affectedRows",count);
            }
            f.tx.executeWithoutResult(tx->{
                fixture.ledger.accept(a,reply,now+1);
                fixture.ledger.accept(a,reply,now+2);
                new SlotPlanner(fixture.runs,fixture.batches).release(now+3);
            });
            long alerts=logs.getAll().lines().filter(line->line.contains("offline.quality traceId=run-")).count();
            assertEquals(rule!=null && !"PASS".equals(expected)?1:0,alerts);
            var list=fixture.runs.list(1,Long.MAX_VALUE);
            assertEquals(7,list.size());
            var up=list.stream().filter(r->r.taskId()==source.id()).findFirst().orElseThrow();
            assertEquals(SUCCESS,up.state());
            assertEquals(1,up.attemptNo());
            assertEquals(up.reason(),fixture.db.queryForObject("select summary from bdp_offline_task_attempt where dispatch_id=?",String.class,a.dispatchId()));
            var result=up.rowStats();
            if ("LEGACY".equals(kind) && rule==null) assertNull(result);
            else {
                assertEquals(expected,result.outcome());
                assertEquals(blocked,result.blocks());
                assertEquals(rule,result.rule());
                var dto=mapper.valueToTree(up).path("rowStats");
                assertEquals("LEGACY".equals(kind)?"UNKNOWN":kind,dto.path("resultSet").asText());
                assertEquals("PRESENT".equals(kind)&&count>=0?String.valueOf(count):null,dto.path("returnedRows").asText(null));
                assertEquals("NONE".equals(kind)&&count>=0?String.valueOf(count):null,dto.path("affectedRows").asText(null));
            }
            for(var down:list) if (down.taskId()!=source.id()) {
                assertEquals(blocked?SKIPPED:QUEUED,down.state());
                assertEquals(blocked?"UPSTREAM_QUALITY":null,down.reason());
            }
        } finally {fixture.db.execute("SHUTDOWN");}
    }
}
