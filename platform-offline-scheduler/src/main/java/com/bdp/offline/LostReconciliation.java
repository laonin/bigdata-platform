package com.bdp.offline;

import com.bdp.common.exception.BdpException;
import com.bdp.offline.engine.InstanceState;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Map;
import java.util.Set;

/**
 * One explicit, bounded status lookup on the original Worker. A remote observation
 * is evidence, not a scheduling decision. Never call accept(), finish() or submit.
 */
@Service
public class LostReconciliation {
    private static final Set<String> STATES=Set.of("RUNNING","CANCEL_REQUESTED","SUCCESS","FAILED","KILLED","TIMEOUT","LOST");
    private final OfflineAccess access;
    private final RunStore runs;
    private final DispatchLedger ledger;
    private final WorkerGateway worker;
    private final TransactionTemplate tx;
    private final JdbcTemplate db;

    public LostReconciliation(OfflineAccess access,RunStore runs,DispatchLedger ledger,
                              WorkerGateway worker,TransactionTemplate tx) {
        this.access=access;
        this.runs=runs;
        this.ledger=ledger;
        this.worker=worker;
        this.tx=tx;
        this.db=runs.store().db;
    }

    public record Observation(String status,long checkedAt,int added,boolean hasMore) {}
    private record Dispatch(String id,String worker,long after) {}

    private static BdpException changed(){
        return new BdpException("RECONCILE_STALE","無法核對原嘗試或日誌已更新，請重新讀取",409);
    }

    private Dispatch lookup(long env,long id,int attempt,boolean lock) {
        var run=runs.get(env,id,lock);
        if(run.state()!=InstanceState.LOST || attempt<=0 || run.attemptNo()!=attempt) throw changed();
        var original=db.query("""
                select dispatch_id,worker_id from bdp_offline_task_attempt
                where instance_id=? and attempt_no=? and finished_at is not null
                """+(lock?" for update":""),(r,n)->new Dispatch(r.getString(1),r.getString(2),0),id,attempt)
                .stream().findFirst().orElseThrow(LostReconciliation::changed);
        if(original.id().isBlank() || original.worker().isBlank())throw changed();
        return db.queryForObject("""
                select count(*),coalesce(min(seq),1),coalesce(max(seq),0)
                from bdp_offline_task_log where dispatch_id=?
                """,(r,n)->{
            long last=r.getLong(3);
            if(r.getLong(2)!=1 || r.getLong(1)!=last || last>4096)throw changed();
            return new Dispatch(original.id(),original.worker(),last);
        },original.id());
    }

    private void authorize(){
        access.require("scheduler:instance:view");
        access.require("scheduler:instance:log");
    }

    /** Resolve identifiers server-side. No network calls inside the append transaction. */
    public Observation check(long id,int attempt){
        authorize();
        long env=access.environment();
        Dispatch original=lookup(env,id,attempt,false);
        JsonNode reply=worker.call(Map.of("action","status","workerId",original.worker(),
                "dispatchId",original.id(),"after",original.after()));
        long checkedAt=System.currentTimeMillis();
        validate(reply,original);
        authorize();
        if(access.environment()!=env)throw changed();
        return tx.execute(s->{
            // Serialize with another operator's append and reject late/out-of-generation replies.
            if(!original.equals(lookup(env,id,attempt,true)))throw changed();
            for(var entry:reply.path("logs"))
                ledger.appendLog(original.id(),entry.get("seq").longValue(),entry.get("message").textValue());
            return new Observation(reply.get("status").textValue(),checkedAt,reply.get("logs").size(),
                    reply.get("hasMore").booleanValue());
        });
    }

    private static void validate(JsonNode reply,Dispatch expected){
        if(reply==null || !expected.id().equals(reply.path("dispatchId").textValue()) ||
                !expected.worker().equals(reply.path("workerId").textValue()) ||
                !STATES.contains(reply.path("status").asText("")) || !reply.path("hasMore").isBoolean() ||
                !reply.path("logs").isArray() || reply.get("logs").size()>32) throw invalid();
        long after=expected.after();
        for(var log:reply.get("logs")){
            var seq=log.path("seq");
            if(!seq.isIntegralNumber() || !seq.canConvertToLong() || seq.longValue()!=++after || after>4096 ||
                    !log.path("message").isTextual())throw invalid();
        }
        if(reply.get("hasMore").booleanValue() && (after==expected.after() || after>=4096))throw invalid();
    }

    private static BdpException invalid(){
        return new BdpException("WORKER_PROTOCOL","無法核對派發或日誌序號",502);
    }
}
