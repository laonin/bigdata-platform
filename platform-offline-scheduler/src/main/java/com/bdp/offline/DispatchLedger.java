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
    private QualityAlertDispatcher qualityAlerts;

    public DispatchLedger(RunStore runs,BatchService batches) {
        this.runs=runs;
        this.batches=batches;
        this.db=runs.store().db;
    }

    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void attachQualityAlerts(QualityAlertDispatcher qualityAlerts) {
        this.qualityAlerts = qualityAlerts;
    }

    private static final int PAGE = 256;
    // Within a lane, priority may advance a run by at most 10 seconds of
    // eligible time. The key is stable across pages, ticks and leader changes.
    // Clamp before multiplying, but keep the original priority to break ties.
    private static final String FAIR_TIME =
            "(i.ready_at - case when i.priority<=0 then 0 when i.priority>=10 then 10000 else i.priority*1000 end)";
    private static final String QUEUE = """
            select i.id, i.task_id, i.version_no, i.slot, i.batch_id, i.biz_time,
                   i.state, i.attempt_no, i.created_at, i.updated_at, i.reason, i.priority,
                   t.environment_id, case when i.batch_id is null then 0 else 1 end as lane, %s as fair_time
            from bdp_offline_task_instance i
            join bdp_offline_task t on t.id=i.task_id
            join bdp_environment e on t.environment_id=e.id
            where i.state='QUEUED' and e.status='ACTIVE' and i.ready_at<=?
              and t.state<>'DELETED' and (i.slot<>'CRON' or t.state='ACTIVE')
            """.formatted(FAIR_TIME);
    private static final String AFTER = """
              and (case when i.batch_id is null then 0 else 1 end > ?
                 or (case when i.batch_id is null then 0 else 1 end = ?
                     and (%1$s > ? or (%1$s = ? and (i.priority < ? or (i.priority = ? and i.id > ?))))))
            """.formatted(FAIR_TIME);
    private static final String ORDER = " order by lane,fair_time,i.priority desc,i.id limit " + PAGE;
    private record Position(int lane, long fairTime, int priority, long id) {
        boolean after(Position other) {
            if (lane != other.lane) return lane > other.lane;
            if (fairTime != other.fairTime) return fairTime > other.fairTime;
            if (priority != other.priority) return priority < other.priority;
            return id > other.id;
        }
    }
    private record Candidate(Run run, Position position) {}
    private record Version(long task, int version) {}

    // 只是一個續查位置，不能代表派發狀態。接管後從頭開始，仍由資料庫狀態及租約防止重複。
    private Position continuation;

    private List<Candidate> candidates(long now, Position after, Version saturated) {
        var args = new ArrayList<Object>();
        args.add(now);
        String sql = QUEUE;
        if (after!=null) {
            sql += AFTER;
            Collections.addAll(args,after.lane(),after.lane(),after.fairTime(),after.fairTime(),
                    after.priority(),after.priority(),after.id());
        }
        // 限定同任務的同一發佈快照，避免將試跑或其他版本的上限混為一談。
        if (saturated!=null) {
            sql += " and not (i.task_id=? and i.version_no=?)";
            Collections.addAll(args,saturated.task(),saturated.version());
        }
        return db.query(sql + ORDER, (row,index) -> {
            var run = runs.map(row,index);
            return new Candidate(run,new Position(row.getInt("lane"),row.getLong("fair_time"),row.getInt("priority"),run.id()));
        },args.toArray());
    }

    void claim(String worker,int capacity,long now) {
        if (db.update("update bdp_scheduler_worker set heartbeat=?,capacity=? where worker_id=?",now,capacity,worker)==0 &&
                db.queryForObject("select count(*) from bdp_scheduler_worker where worker_id=?",Integer.class,worker)==0)
            db.update("insert into bdp_scheduler_worker(worker_id,heartbeat,capacity) values(?,?,?)",worker,now,capacity);
        int used=db.queryForObject("select count(*) from bdp_offline_task_instance where state in "+ACTIVE,Integer.class);
        if (used>=capacity) return;

        // 每輪先檢查計入等待時間的隊首，再找一頁深層候選。兩頁共用本交易內已核對的上限。
        var active = new HashMap<Long,Integer>();
        var limits = new HashMap<Version,Integer>();
        var blockedBatches = new HashSet<Long>();
        Version saturated = null;
        Position after = null;
        for (int page=0; page<2; page++) {
            var pending = candidates(now,after,saturated);
            for (var candidate : pending) {
                if (used>=capacity) return;
                var run = candidate.run();
                if (run.batchId()!=null) {
                    if (used>=Math.max(1,capacity-1)) {
                        continuation=null;
                        return;
                    }
                    if (blockedBatches.contains(run.batchId())) continue;
                    if (!batches.available(run.batchId())) {
                        blockedBatches.add(run.batchId());
                        continue;
                    }
                }
                int parallel=active.computeIfAbsent(run.taskId(),id -> db.queryForObject(
                        "select count(*) from bdp_offline_task_instance where task_id=? and state in "+ACTIVE,
                        Integer.class,id));
                // 試跑沒有版本號，各自使用獨立快照。
                int limit=run.versionNo()==0 ? runs.draft(run).maxParallel()
                        : limits.computeIfAbsent(new Version(run.taskId(),run.versionNo()),key -> runs.draft(run).maxParallel());
                if (parallel>=limit) {
                    if (run.versionNo()>0) saturated = new Version(run.taskId(),run.versionNo());
                    continue;
                }
                if (!runs.move(run,DISPATCHED,null,now,now)) continue;
                String dispatch=UUID.randomUUID().toString();
                db.update("""
                    insert into bdp_offline_task_attempt(dispatch_id,instance_id,attempt_no,worker_id,started_at,heartbeat)
                    values(?,?,?,?,?,?)
                    """,dispatch,run.id(),run.attemptNo()+1,worker,now,now);
                RunTelemetry.attempt(run,run.attemptNo()+1,dispatch,worker,DISPATCHED,0);
                active.put(run.taskId(),parallel+1);
                used++;
            }
            if (pending.size()<PAGE) {
                continuation=null;
                return;
            }
            if (used>=capacity) return;
            var tail=pending.get(PAGE-1).position();
            if (page==0) after=continuation!=null && continuation.after(tail) ? continuation : tail;
            else continuation=tail;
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
            appendLog(attempt.dispatchId(),seq,entry.path("message").asText());
            last=seq;
        }
        db.update("update bdp_offline_task_attempt set heartbeat=? where dispatch_id=?",now,attempt.dispatchId());
        // 終態前先讀盡所有片段，重啟後從已提交序號續傳。
        if (response.path("hasMore").asBoolean()) return;
        InstanceState target=valueOf(response.path("status").asText());
        String reason=response.path("errorCode").asText("");
        if (!reason.matches("[A-Z0-9_]{0,100}")) reason="WORKER_ERROR";
        if (target==SUCCESS) {
            // Only a published snapshot can affect dependencies. Ignore mutable draft changes.
            var rule=current.versionNo()>0 ? runs.draft(current).qualityRule() : null;
            reason=OutputStats.receipt(response,rule);
        }
        finish(attempt,target,reason,now);
    }

    // Both live delivery and manual recovery use the same masking and storage limit.
    void appendLog(String dispatchId,long seq,String line) {
        if (line.matches("(?is).*(password|secret|token|api.key|private key).*")) line="[REDACTED]";
        db.update("insert into bdp_offline_task_log(dispatch_id,seq,message) values(?,?,?)",
                dispatchId,seq,line.substring(0,Math.min(4096,line.length())));
    }

    // 舊版 QUERY_CANCELLED 可能只代表本機程序停止。只採用同一派發、按序且無矛盾的完整證據。
    private String replayBlock(Attempt a,InstanceState target,String reason,boolean hive) {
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
                || (hive && (target==KILLED || "SQL_CANCEL_CONFIRMED".equals(reason)))
                || signals.contains("QUERY_CANCELLED") || signals.contains("SQL_CANCEL_CONFIRMED");
        boolean uncertain="SQL_CANCEL_UNCONFIRMED".equals(reason) || signals.contains("SQL_CANCEL_UNCONFIRMED")
                || (interrupted && (!signals.equals(List.of("QUERY_CANCELLED","SQL_CANCEL_CONFIRMED"))
                    || !(reason.isEmpty() || reason.equals("TIMEOUT") || reason.equals("QUERY_CANCELLED")
                         || (hive && (reason.equals("KILLED") || reason.equals("SQL_CANCEL_CONFIRMED"))))));
        String cause=uncertain?"SQL_CANCEL_UNCONFIRMED":reason;
        // HS2 acknowledges the operation, not the lifetime of the underlying compute job.
        boolean hold=uncertain || (hive && interrupted);
        if (hold && cause.isEmpty()) cause="SQL_CANCEL_CONFIRMED";
        if (completed) return "SQL_PARTIAL_EXECUTION:"+cause;
        return hold?cause:null;
    }

    void finish(Attempt a,InstanceState target,String reason,long now) {
        var run=a.run();
        long ready=now;
        // 只有已聲明冪等且收到明確失敗的正式版本才重試。失聯時外部提交狀態未知。
        if (target==FAILED || target==TIMEOUT || target==KILLED) {
            var d=runs.draft(run);
            boolean hive="HIVE_SQL".equals(d.type());
            String block=d.type().endsWith("_SQL") && (target!=KILLED || hive)
                    ?replayBlock(a,target,reason,hive):null;
            if (block!=null) {
                reason=block;
            } else if (target!=KILLED && run.versionNo()>0 && run.state()!=CANCEL_REQUESTED && d.idempotent()
                    && run.attemptNo()<=d.maxRetries()
                    && !Set.of("WORKER_FORBIDDEN","INVALID_SOURCE","SHELL_DISABLED","CONTROL_PLANE_DB_FORBIDDEN").contains(reason)) {
                ready+=InstanceState.retryDelay(d.retrySeconds(),d.exponential(),run.attemptNo());
                target=RETRY_WAIT;
            }
        }
        if (runs.move(run,target,reason,ready,now) && target!=RUNNING && target!=CANCEL_REQUESTED) {
            db.update("update bdp_offline_task_attempt set finished_at=?,summary=? where dispatch_id=? and finished_at is null",
                    now,reason,a.dispatchId());
            if (target==SUCCESS) RunTelemetry.quality(run,OutputStats.read(reason),qualityAlerts);
            RunTelemetry.attempt(run,run.attemptNo(),a.dispatchId(),a.worker(),target,now-a.started());
        }
    }
}
