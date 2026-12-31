package com.bdp.offline;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import com.bdp.common.exception.BdpException;
import org.springframework.dao.EmptyResultDataAccessException;
import java.util.HashMap;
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
    private final DependencyVersions versions;
    private final List<BaseTableProbe> probes;

    public SlotPlanner(RunStore runs, BatchService batches) {
        this(runs, batches, List.of());
    }

    @Autowired
    public SlotPlanner(RunStore runs, BatchService batches, List<BaseTableProbe> probes) {
        this.runs = runs;
        this.db = runs.store().db;
        this.batches = batches;
        this.versions = new DependencyVersions(runs.store());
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
                select published_no,next_fire,environment_id from bdp_offline_task where id=? and state='ACTIVE'
                and next_fire<=? for update
                """,r->{
                int version=r.getInt(1);
                long time=r.getLong(2);
                Draft draft=runs.store().snapshot(task,version);
                long next=Schedule.preview(draft.cron(),draft.zone(),time).get(0);
                // 游標、版本與唯一槽位在同一交易提交。失敗時一起回滾，避免漏掉週期。
                changed(db.update("update bdp_offline_task set next_fire=? where id=? and next_fire=?",next,task,time));
                long instance=runs.store().insert("""
                    insert into bdp_offline_task_instance(task_id,version_no,slot,biz_time,priority,state,
                    attempt_no,ready_at,created_at,updated_at) values(?,?,'CRON',?,?,'WAITING_DEPENDENCY',0,?,?,?)
                    """,task,version,time,draft.priority(),now,now,now);
                try {
                    versions.pinCron(instance,r.getLong(3),task,draft);
                } catch (BdpException ex) {
                    if (!DependencyVersions.UNVERIFIED.equals(ex.getErrorCode())) throw ex;
                    runs.move(runs.get(r.getLong(3),instance),SKIPPED,ex.getErrorCode(),now,now);
                }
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
        var diagnostics=new SlotAlignment.Diagnostics(runs.store());
        for (Run run:waiting) {
            // 同一實例重試已通過依賴檢查，不再解析另一組依賴。
            if (run.state()==RETRY_WAIT) {
                runs.move(run,QUEUED,null,now,now);
                continue;
            }
            Decision decision;
            try {
                Draft draft=runs.draft(run);
                if (draft==null) throw DependencyVersions.unverified();
                decision=dependencies(run,draft,diagnostics);
            } catch (BdpException ex) {
                if (!DependencyVersions.UNVERIFIED.equals(ex.getErrorCode())
                        && !"SNAPSHOT_CORRUPT".equals(ex.getErrorCode())) throw ex;
                runs.move(run,SKIPPED,DependencyVersions.UNVERIFIED,now,now);
                continue;
            } catch (EmptyResultDataAccessException ex) {
                runs.move(run,SKIPPED,DependencyVersions.UNVERIFIED,now,now);
                continue;
            }
            if (decision.state()==WAITING_DEPENDENCY || (decision.state()==QUEUED && probes.stream().anyMatch(probe ->
                    !probe.ready(run.environmentId(),run.taskId(),run.versionNo(),run.bizTime())))) {
                runs.diagnoseWait(run,decision.mismatch());
                continue;
            }
            runs.move(run,decision.state(),decision.reason(),now,now);
        }
    }

    private record Decision(InstanceState state,boolean mismatch,String reason) {}

    private Decision dependencies(Run run,Draft draft,SlotAlignment.Diagnostics diagnostics) {
        boolean mismatch=false;
        boolean waiting=false;
        BatchService.History history=null;
        var calendars=new HashMap<Long,Draft>();
        for (var edge:draft.edges()) {
            if (!edge.active()) continue;
            long business=run.bizTime();
            Long batch=run.batchId();
            Integer expected=null;
            if (edge.cycleOffset()<0) {
                if (history==null)
                    history=batches.history(run.environmentId(),batch,run.id(),run.taskId(),run.versionNo(),draft);
                if (history.originalBatch()!=null) batch=history.originalBatch();
                Draft upstream=draft;
                if (edge.upstreamId()!=run.taskId()) {
                    Integer version=history.versions().get(edge.upstreamId());
                    expected=version;
                    upstream=calendars.computeIfAbsent(edge.upstreamId(),
                            id->versions.calendar(run.environmentId(),id,version));
                }
                try {
                    business=Schedule.previous(upstream.cron(),upstream.zone(),business,edge.cycleOffset());
                } catch (IllegalArgumentException ex) {
                    throw DependencyVersions.unverified();
                }
            }
            // 只接受本計畫指定的槽位。尚未分頁物化的上游不能被同時刻其他執行冒充。
            String slot = batch == null ? "CRON" :
                    batches.resolveSlot(run.environmentId(), batch, edge.upstreamId(), business);
            record Result(String state, int version, String reason) {}
            var states=db.query("""
                select state,version_no,reason from bdp_offline_task_instance where task_id=? and biz_time=?
                and slot=? and version_no>0
                """,(rs,n)->new Result(rs.getString(1),rs.getInt(2),rs.getString(3)),edge.upstreamId(),business,slot);
            // 先記錄未齊的槽位，避免遮蔽後續上游已知的失敗。
            if (states.isEmpty()) {
                // Absent batch slots may simply be on the next page. Historical
                // offsets use their pinned V7 calendars, never the live schedule.
                if (!mismatch && edge.cycleOffset()==0 && "CRON".equals(slot))
                    mismatch=diagnostics.mismatch(run.environmentId(),edge.upstreamId(),business);
                waiting=true;
                continue;
            }
            Result result=states.get(0);
            if (expected!=null && expected!=result.version()) throw DependencyVersions.unverified();
            switch (valueOf(result.state())) {
                case SUCCESS -> {
                    var stats=OutputStats.read(result.reason());
                    if (stats!=null && stats.blocks()) return new Decision(SKIPPED,false,"UPSTREAM_QUALITY");
                }
                case FAILED,KILLED,TIMEOUT,LOST,SKIPPED -> { return new Decision(SKIPPED,false,"UPSTREAM_QUALITY".equals(result.reason())?"UPSTREAM_QUALITY":"UPSTREAM_FAILED"); }
                default -> waiting=true;
            }
        }
        return new Decision(waiting ? WAITING_DEPENDENCY : QUEUED,mismatch,null);
    }
}
