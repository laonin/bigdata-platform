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

/** 派發意圖先於網路請求提交。接管時沿用派發碼，不產生第二個嘗試。 */
@Service
public class DispatchLedger {
    record Attempt(Run run,String dispatchId,String worker,long started,long heartbeat,long after) {}
    private final RunStore runs;
    private final BatchService batches;
    private final JdbcTemplate db;

    public DispatchLedger(RunStore runs,BatchService batches) {
        this.runs=runs;
        this.batches=batches;
        this.db=runs.store().db;
    }

    void claim(String worker,int capacity,long now) {
        if (db.update("update bdp_scheduler_worker set heartbeat=?,capacity=? where worker_id=?",now,capacity,worker)==0 &&
                db.queryForObject("select count(*) from bdp_scheduler_worker where worker_id=?",Integer.class,worker)==0)
            db.update("insert into bdp_scheduler_worker(worker_id,heartbeat,capacity) values(?,?,?)",worker,now,capacity);
        int used=db.queryForObject("select count(*) from bdp_offline_task_instance where state in "+ACTIVE,Integer.class);
        if (used>=capacity) return;
        var pending=db.query(SELECT+"""
                join bdp_environment e on t.environment_id=e.id
                where i.state='QUEUED' and e.status='ACTIVE' and i.ready_at<=?
                and t.state<>'DELETED' and (i.slot<>'CRON' or t.state='ACTIVE')
                order by case when i.batch_id is null then 0 else 1 end,i.priority desc,i.id limit 256
                """,runs::map,now);
        for (Run run:pending) {
            if (used>=capacity) break;
            // 容量允許時保留一個正式週期名額，同一批次另以批次列鎖計算。
            if (run.batchId()!=null && (used>=Math.max(1,capacity-1) || !batches.available(run.batchId()))) continue;
            int parallel=db.queryForObject("select count(*) from bdp_offline_task_instance where task_id=? and state in "+
                    ACTIVE,Integer.class,run.taskId());
            if (parallel>=runs.draft(run).maxParallel() || !runs.move(run,DISPATCHED,null,now,now)) continue;
            String dispatch=UUID.randomUUID().toString();
            db.update("""
                insert into bdp_offline_task_attempt(dispatch_id,instance_id,attempt_no,worker_id,started_at,heartbeat)
                values(?,?,?,?,?,?)
                """,dispatch,run.id(),run.attemptNo()+1,worker,now,now);
            RunTelemetry.attempt(run,run.attemptNo()+1,dispatch,worker,DISPATCHED,0);
            used++;
        }
    }

    List<Attempt> outstanding() {
        return db.query("""
            select i.*,t.environment_id,a.dispatch_id,a.worker_id,a.started_at,a.heartbeat,
            coalesce((select max(l.seq) from bdp_offline_task_log l where l.dispatch_id=a.dispatch_id),0) last_seq
            from bdp_offline_task_instance i join bdp_offline_task t on t.id=i.task_id
            join bdp_offline_task_attempt a on a.instance_id=i.id and a.attempt_no=i.attempt_no
            where i.state in ('DISPATCHED','RUNNING','CANCEL_REQUESTED')
            order by a.heartbeat,i.id limit 128
            """,(r,i)->new Attempt(runs.map(r,i),r.getString("dispatch_id"),r.getString("worker_id"),
                    r.getLong("started_at"),r.getLong("heartbeat"),r.getLong("last_seq")));
    }

    // 先鎖實例核對最新世代。重複回報、已取消的舊回應及先前嘗試一律不得覆寫。
    void accept(Attempt attempt,JsonNode response,long now) {
        Run original=attempt.run();
        var current=db.query(SELECT+" where i.id=? for update",runs::map,original.id()).get(0);
        if (original.attemptNo()!=current.attemptNo() || original.state()!=current.state() ||
                !attempt.dispatchId().equals(response.path("dispatchId").asText()) ||
                !attempt.worker().equals(response.path("workerId").asText())) return;
        long last=db.queryForObject("select coalesce(max(seq),0) from bdp_offline_task_log where dispatch_id=?",
                Long.class,attempt.dispatchId());
        for (var entry:response.path("logs")) {
            long seq=entry.path("seq").asLong();
            if (seq<=last) continue;
            check(seq==last+1 && seq<=4096,"INVALID_LOG_CURSOR");
            String line=entry.path("message").asText();
            if (line.matches("(?is).*(password|secret|token|api.key|private key).*")) line="[REDACTED]";
            db.update("insert into bdp_offline_task_log(dispatch_id,seq,message) values(?,?,?)",
                    attempt.dispatchId(),seq,line.substring(0,Math.min(4096,line.length())));
            last=seq;
        }
        db.update("update bdp_offline_task_attempt set heartbeat=? where dispatch_id=?",now,attempt.dispatchId());
        // 終態前先讀盡所有片段，重啟後從已提交序號續傳。
        if (response.path("hasMore").asBoolean()) return;
        InstanceState target=valueOf(response.path("status").asText());
        String reason=response.path("errorCode").asText("");
        if (!reason.matches("[A-Z0-9_]{0,100}")) reason="WORKER_ERROR";
        if (target==SUCCESS) reason="affectedRows="+response.path("affectedRows").asLong();
        finish(attempt,target,reason,now);
    }

    // 舊版 QUERY_CANCELLED 可能只代表本機程序停止。只採用同一派發、按序且無矛盾的完整證據。
    private String replayBlock(Attempt a,InstanceState target,String reason) {
        var events=db.queryForList("""
            select message from bdp_offline_task_log where dispatch_id=?
            and (message like 'statement % affected %' or
                 message in ('QUERY_CANCELLED','SQL_CANCEL_CONFIRMED','SQL_CANCEL_UNCONFIRMED','SQL_EXECUTION_FAILED'))
            order by seq
            """,String.class,a.dispatchId());
        // 受影響列數是累計值，Hive 的零列也可能已提交。只認同次 SQL Worker 完成事件。
        var signals=events.stream().filter(line->!line.startsWith("statement ")).toList();
        boolean completed=events.stream().anyMatch(line->line.matches("statement [1-9][0-9]* affected [0-9]+"));
        boolean interrupted=target==TIMEOUT || "TIMEOUT".equals(reason) || "QUERY_CANCELLED".equals(reason)
                || signals.contains("QUERY_CANCELLED") || signals.contains("SQL_CANCEL_CONFIRMED");
        boolean uncertain="SQL_CANCEL_UNCONFIRMED".equals(reason) || signals.contains("SQL_CANCEL_UNCONFIRMED")
                || (interrupted && (!signals.equals(List.of("QUERY_CANCELLED","SQL_CANCEL_CONFIRMED"))
                    || !(reason.isEmpty() || reason.equals("TIMEOUT") || reason.equals("QUERY_CANCELLED"))));
        String cause=uncertain?"SQL_CANCEL_UNCONFIRMED":reason;
        if (completed) return "SQL_PARTIAL_EXECUTION:"+cause;
        return uncertain?cause:null;
    }

    void finish(Attempt a,InstanceState target,String reason,long now) {
        var run=a.run();
        long ready=now;
        // 只有已聲明冪等且收到明確失敗的正式版本才重試。失聯時外部提交狀態未知。
        if (target==FAILED || target==TIMEOUT) {
            var d=runs.draft(run);
            String block=d.type().endsWith("_SQL")?replayBlock(a,target,reason):null;
            if (block!=null) {
                reason=block;
            } else if (run.versionNo()>0 && run.state()!=CANCEL_REQUESTED && d.idempotent()
                    && run.attemptNo()<=d.maxRetries()
                    && !Set.of("WORKER_FORBIDDEN","INVALID_SOURCE","SHELL_DISABLED","CONTROL_PLANE_DB_FORBIDDEN").contains(reason)) {
                ready+=InstanceState.retryDelay(d.retrySeconds(),d.exponential(),run.attemptNo());
                target=RETRY_WAIT;
            }
        }
        if (runs.move(run,target,reason,ready,now) && target!=RUNNING && target!=CANCEL_REQUESTED) {
            db.update("update bdp_offline_task_attempt set finished_at=?,summary=? where dispatch_id=? and finished_at is null",
                    now,reason,a.dispatchId());
            RunTelemetry.attempt(run,run.attemptNo(),a.dispatchId(),a.worker(),target,now-a.started());
        }
    }
}
