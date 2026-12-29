package com.bdp.offline;

import com.bdp.common.exception.BdpException;
import com.bdp.offline.engine.Schedule;
import com.bdp.offline.lineage.*;
import com.fasterxml.jackson.databind.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

import static com.bdp.offline.Tasks.*;

import com.bdp.offline.engine.*;
import static com.bdp.offline.engine.InstanceState.*;
import static com.bdp.offline.RunStore.*;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import com.bdp.offline.DispatchLedger.Attempt;

/** 受租約保護的控制面。預設不主動派發，只有配置完整並啟用的節點參與競選。 */
@Service
@EnableScheduling
@ConditionalOnProperty(name="bdp.scheduler.enabled",havingValue="true")
public class SchedulerMaster {
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(SchedulerMaster.class);
    private final SlotPlanner slots;
    private final DispatchLedger ledger;
    private final RunStore runs;
    private final SourceCatalog sources;
    private final WorkerGateway worker;
    private final LeaderLease lease;
    private final BatchService batches;
    private final TransactionTemplate tx;
    private final int limit;
    private final boolean shell;

    public SchedulerMaster(SlotPlanner slots,DispatchLedger ledger,RunStore runs,SourceCatalog sources,
                           WorkerGateway worker,LeaderLease lease,BatchService batches,TransactionTemplate tx,
                           @Value("${bdp.scheduler.capacity:8}") int limit,
                           @Value("${bdp.scheduler.shell.enabled:false}") boolean shell) {
        this.slots=slots;
        this.ledger=ledger;
        this.runs=runs;
        this.sources=sources;
        this.worker=worker;
        this.lease=lease;
        this.batches=batches;
        this.tx=tx;
        this.limit=limit;
        this.shell=shell;
    }

    private void fenced(long epoch,Runnable action) {
        tx.executeWithoutResult(s->{
            lease.require(epoch);
            action.run();
            lease.require(epoch);
        });
    }

    /** 每輪先處理持久化週期及批次，再向固定 Worker 對帳。網路逾時不保持資料庫鎖。 */
    @Scheduled(fixedDelayString="${bdp.scheduler.tick-ms:3000}")
    public void tick() {
        var leader=lease.tryAcquire();
        if (leader.isEmpty()) return;
        long epoch=leader.getAsLong();
        long now=System.currentTimeMillis();
        fenced(epoch,()->slots.materialize(now));
        fenced(epoch,batches::materialize);
        fenced(epoch,()->slots.release(now));
        try {
            JsonNode heartbeat=worker.call(Map.of("action","heartbeat"));
            int capacity=Math.min(limit,heartbeat.path("capacity").asInt());
            fenced(epoch,()->ledger.claim(heartbeat.path("workerId").asText(),capacity,now));
        } catch (BdpException ex) {
            if ("STALE_LEADER".equals(ex.getErrorCode())) return;
            LOG.warn("Worker heartbeat unavailable code={}",ex.getErrorCode());
        }
        for (var a:ledger.outstanding()) {
            fenced(epoch,()->{}); // 長輪詢可能已過期，發送前再核對世代。
            reconcile(epoch,a);
        }
    }

    private void reconcile(long epoch,Attempt a) {
        long now=System.currentTimeMillis();
        try {
            JsonNode result=worker.call(request(a,now));
            if (!a.worker().equals(result.path("workerId").asText()))
                throw new BdpException("WORKER_CHANGED","原節點不可用",503);
            fenced(epoch,()->ledger.accept(a,result,System.currentTimeMillis()));
        } catch (BdpException ex) {
            if ("STALE_LEADER".equals(ex.getErrorCode())) throw ex;
            // 沒有收到受理確認時只重用原派發碼，已運行的任務絕不重新提交。
            boolean rejected=ex.getHttpStatus()==403 && a.run().state()==DISPATCHED;
            if (rejected || now-a.heartbeat()>60_000)
                fenced(epoch,()->ledger.finish(a,rejected?FAILED:LOST,ex.getErrorCode(),now));
            else LOG.warn("Worker retry dispatch={} code={}",a.dispatchId(),ex.getErrorCode());
        }
    }

    private Map<String,Object> request(Attempt a,long now) {
        var run=a.run();
        var draft=runs.draft(run);
        Map<String,Object> body=new HashMap<>();
        body.put("dispatchId",a.dispatchId());
        body.put("workerId",a.worker());
        body.put("after",a.after());
        if (run.state()==CANCEL_REQUESTED || now-a.started()>draft.timeoutSeconds()*1000L+5000)
            body.put("action","cancel");
        else if (run.state()==RUNNING || a.after()>0) body.put("action","status");
        else {
            var source=sources.execution(run.environmentId(),draft);
            if (source.id()>0) body.put("datasource",source.reference(run.environmentId()));
            if ("SHELL".equals(draft.type())) {
                if (!shell) throw new BdpException("SHELL_DISABLED","Shell 已停用",403);
                body.put("shellAuthorized",true);
            }
            body.put("action","submit");
            body.put("type",draft.type());
            body.put("script",Schedule.render(draft.script(),draft.params(),draft.zone(),run.bizTime()));
            body.put("timeoutSeconds",draft.timeoutSeconds());
        }
        return body;
    }
}
