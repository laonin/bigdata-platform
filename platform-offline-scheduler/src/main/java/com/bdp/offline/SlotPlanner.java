package com.bdp.offline;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.List;

import static com.bdp.offline.Tasks.*;

import com.bdp.offline.engine.*;
import static com.bdp.offline.engine.InstanceState.*;
import static com.bdp.offline.RunStore.*;

/** 由持有有效租約列鎖的 Master 呼叫。以小批量補齊錯過的時刻，避免單次掃描長期佔鎖。 */
@Service
public class SlotPlanner {
    private static final int PAGE=100;
    private final RunStore runs;
    private final JdbcTemplate db;
    private long cursor;

    private final BatchService batches;
    private final List<BaseTableProbe> probes;

    public SlotPlanner(RunStore runs, BatchService batches) {
        this(runs, batches, List.of());
    }

    @Autowired
    public SlotPlanner(RunStore runs, BatchService batches, List<BaseTableProbe> probes) {
        this.runs = runs;
        this.db = runs.store().db;
        this.batches = batches;
        this.probes = List.copyOf(probes);
    }

    void materialize(long now) {
        var due=db.queryForList("""
            select t.id from bdp_offline_task t join bdp_environment e on e.id=t.environment_id
            where t.state='ACTIVE' and t.next_fire<=? and e.status='ACTIVE'
            order by t.next_fire,t.id limit 100
            """,Long.class,now);
        for (long task:due) {
            db.query("""
                select published_no,next_fire from bdp_offline_task where id=? and state='ACTIVE'
                and next_fire<=? for update
                """,r->{
                int version=r.getInt(1);
                long time=r.getLong(2);
                Draft draft=runs.store().snapshot(task,version);
                long next=Schedule.preview(draft.cron(),draft.zone(),time).get(0);
                // 游標、版本與唯一槽位在同一交易提交。失敗時一起回滾，避免漏掉週期。
                changed(db.update("update bdp_offline_task set next_fire=? where id=? and next_fire=?",next,task,time));
                db.update("""
                    insert into bdp_offline_task_instance(task_id,version_no,slot,biz_time,priority,state,
                    attempt_no,ready_at,created_at,updated_at) values(?,?,'CRON',?,?,'WAITING_DEPENDENCY',0,?,?,?)
                    """,task,version,time,draft.priority(),now,now,now);
            },task,now);
        }
    }

    void release(long now) {
        var waiting=db.query(SELECT+"""
            where i.state in ('WAITING_DEPENDENCY','RETRY_WAIT') and i.ready_at<=? and i.id>?
            order by i.id limit 100
            """,runs::map,now,cursor);
        // 循環游標避免首批永久等待的上游餓死後續任務。
        cursor=waiting.size()==PAGE?waiting.get(PAGE-1).id():0;
        for (Run run:waiting) {
            var state=run.state()==RETRY_WAIT ? QUEUED : dependencies(run,runs.draft(run));
            if (state!=WAITING_DEPENDENCY)
                runs.move(run,state,state==SKIPPED?"UPSTREAM_FAILED":null,now,now);
        }
    }

    private InstanceState dependencies(Run run,Draft draft) {
        boolean waiting=false;
        for (var edge:draft.edges()) {
            if (!edge.active()) continue;
            long business=run.bizTime();
            if (edge.cycleOffset()<0) {
                // T-1 依據上游時區與 Cron，不以固定天數推算夏令時間或月末。
                Draft upstream=draft;
                if (edge.upstreamId()!=run.taskId()) {
                    var task=runs.store().task(run.environmentId(),edge.upstreamId());
                    upstream=runs.store().snapshot(task.id(),task.publishedNo());
                }
                business=Schedule.previous(upstream.cron(),upstream.zone(),business,edge.cycleOffset());
            }
            // 只接受本計畫指定的槽位。尚未分頁物化的上游不能被同時刻其他執行冒充。
            String slot = run.batchId() == null ? "CRON" :
                    batches.resolveSlot(run.environmentId(), run.batchId(), edge.upstreamId(), business);
            var states=db.queryForList("""
                select state from bdp_offline_task_instance where task_id=? and biz_time=?
                and slot=? and version_no>0
                """,String.class,edge.upstreamId(),business,slot);
            // 先記錄未齊的槽位，避免遮蔽後續上游已知的失敗。
            if (states.isEmpty()) {
                waiting=true;
                continue;
            }
            switch (valueOf(states.get(0))) {
                case SUCCESS -> { /* 所有上游都成功才可釋放 */ }
                case FAILED,KILLED,TIMEOUT,LOST,SKIPPED -> { return SKIPPED; }
                default -> waiting=true;
            }
        }
        if (waiting) return WAITING_DEPENDENCY;
        for (BaseTableProbe probe : probes) {
            if (!probe.ready(run.environmentId(), run.taskId(), run.versionNo(), run.bizTime())) {
                return WAITING_DEPENDENCY;
            }
        }
        return QUEUED;
    }
}
