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

/** 實例快照與狀態轉移。所有狀態變更同時比對舊狀態與嘗試世代。 */
@Service
public class RunStore {
    static final String ACTIVE="('DISPATCHED','RUNNING','CANCEL_REQUESTED')";
    static final String SELECT="""
        select i.*,t.environment_id from bdp_offline_task_instance i
        join bdp_offline_task t on t.id=i.task_id
        """;
    record Run(long id,long taskId,int versionNo,String slot,Long batchId,long bizTime,InstanceState state,
               int attemptNo,long createdAt,long updatedAt,String reason,long environmentId,
               Long firstDispatchAt,Long attemptStartedAt,Long attemptFinishedAt,boolean hiveInterrupted) {
        @com.fasterxml.jackson.annotation.JsonProperty("rowStats")
        public OutputStats rowStats() { return state==SUCCESS ? OutputStats.read(reason) : null; }
    }
    // Only the last attempt can determine the current outcome. No warning for undispatched cancellations.
    static final String INTERRUPTED="""
        (i.state='TIMEOUT' OR (i.state='KILLED' AND i.attempt_no>0)
         OR (i.state IN ('FAILED','LOST') AND i.reason IN
            ('TIMEOUT','QUERY_CANCELLED','SQL_CANCEL_CONFIRMED','SQL_CANCEL_UNCONFIRMED',
             'SQL_PARTIAL_EXECUTION:TIMEOUT','SQL_PARTIAL_EXECUTION:QUERY_CANCELLED',
             'SQL_PARTIAL_EXECUTION:SQL_CANCEL_CONFIRMED','SQL_PARTIAL_EXECUTION:SQL_CANCEL_UNCONFIRMED')))
        """;
    record Log(long seq,String message) {}
    record Worker(String workerId,long heartbeat,int capacity) {}
    private final TaskStore tasks;

    // 交易代理只轉發方法，直接取用代理欄位可能得到 null。
    TaskStore store() { return tasks; }
    private final JdbcTemplate db;

    public RunStore(TaskStore tasks) {
        this.tasks=tasks;
        db=tasks.db;
    }

    Run map(java.sql.ResultSet r,int i) throws java.sql.SQLException {
        return mapWithTimes(r,null,null,null,false);
    }

    private Run mapWithTimes(java.sql.ResultSet r,Long first,Long started,Long finished,boolean hiveInterrupted) throws java.sql.SQLException {
        return new Run(r.getLong("id"),r.getLong("task_id"),r.getInt("version_no"),r.getString("slot"),
                r.getObject("batch_id",Long.class),r.getLong("biz_time"),valueOf(r.getString("state")),
                r.getInt("attempt_no"),r.getLong("created_at"),r.getLong("updated_at"),
                r.getString("reason"),r.getLong("environment_id"),first,started,finished,hiveInterrupted);
    }

    List<Run> list(long env,long before) {
        // Unique (instance_id, attempt_no) lookups. Do not join attempt data to
        // the scheduler's locking queries or expose any worker identifiers here.
        return db.query("""
                select i.*,t.environment_id,a1.started_at as first_dispatch,
                       a.started_at as attempt_start,a.finished_at as attempt_finish,
                       case when %s then case when i.version_no=0 then i.trial else v.snapshot end end as interrupted_snapshot
                from bdp_offline_task_instance i join bdp_offline_task t on t.id=i.task_id
                left join bdp_offline_task_version v on v.task_id=i.task_id and v.version_no=i.version_no
                left join bdp_offline_task_attempt a1 on a1.instance_id=i.id and a1.attempt_no=1 and i.attempt_no>0
                left join bdp_offline_task_attempt a on a.instance_id=i.id and a.attempt_no=i.attempt_no
                where t.environment_id=? and i.id<? order by i.id desc limit 500
                """.formatted(INTERRUPTED),(r,n)->mapWithTimes(r,r.getObject("first_dispatch",Long.class),
                        r.getObject("attempt_start",Long.class),r.getObject("attempt_finish",Long.class),
                        tasks.hiveSnapshot(r.getString("interrupted_snapshot"))),env,before);
    }

    Run get(long env,long id) {
        return get(env,id,false);
    }

    Run get(long env,long id,boolean lock) {
        return db.query(SELECT+" where t.environment_id=? and i.id=?"+(lock?" for update":""),this::map,env,id)
                .stream().findFirst()
                .orElseThrow(()->new BdpException("FORBIDDEN","不可存取此實例",403));
    }

    Draft draft(Run run) {
        if (run.versionNo()>0) return tasks.snapshot(run.taskId(),run.versionNo());
        return tasks.decode(db.queryForObject("select trial from bdp_offline_task_instance where id=?",
                String.class,run.id()),Draft.class);
    }

    private static final String SLOT_MISMATCH="UPSTREAM_SLOT_MISMATCH";

    /** A diagnostic change must not restart the wait clock or race a manual stop. */
    void diagnoseWait(Run run,boolean mismatch) {
        String reason=mismatch ? SLOT_MISMATCH : null;
        if (Objects.equals(run.reason(),reason) || (run.reason()!=null && !SLOT_MISMATCH.equals(run.reason()))) return;
        db.update("""
            update bdp_offline_task_instance set reason=?
            where id=? and state='WAITING_DEPENDENCY' and attempt_no=? and (reason is null or reason=?)
            """,reason,run.id(),run.attemptNo(),SLOT_MISMATCH);
    }

    boolean move(Run run,InstanceState target,String reason,long ready,long now) {
        if (!run.state().allows(target)) return false;
        boolean moved=db.update("""
            update bdp_offline_task_instance set state=?,reason=?,updated_at=?,ready_at=?,attempt_no=?
            where id=? and state=? and attempt_no=?
            """,target.name(),reason,now,ready,run.attemptNo()+(target==DISPATCHED?1:0),
                run.id(),run.state().name(),run.attemptNo())==1;
        if (moved) RunTelemetry.waiting(run,target,now);
        return moved;
    }

    /** 已下發任務必須等 Worker 確認，尚未下發則可直接終止。 */
    @Transactional
    public void kill(long env,long id) {
        // Serialize concurrent stops with the Worker receipt. Repeated requests
        // must never take the terminal transition reserved for reconciliation.
        var run=get(env,id,true);
        if (run.state()==CANCEL_REQUESTED) return;
        var target=switch (run.state()) {
            case DISPATCHED,RUNNING -> CANCEL_REQUESTED;
            default -> KILLED;
        };
        changed(move(run,target,"USER_CANCEL",0,System.currentTimeMillis())?1:0);
    }

    List<Log> logs(long env,long id,int attempt,long after) {
        Run run=get(env,id);
        return db.query("""
            select l.seq,l.message from bdp_offline_task_attempt a join bdp_offline_task_log l
            on l.dispatch_id=a.dispatch_id where a.instance_id=? and a.attempt_no=? and l.seq>?
            order by l.seq limit 100
            """,(r,i)->new Log(r.getLong(1),r.getString(2)),id,attempt==0?run.attemptNo():attempt,after);
    }

    List<Worker> workers() {
        return db.query("select worker_id,heartbeat,capacity from bdp_scheduler_worker order by heartbeat desc limit 100",
                (r,i)->new Worker(r.getString(1),r.getLong(2),r.getInt(3)));
    }
}
