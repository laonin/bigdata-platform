package com.bdp.offline;

import com.bdp.common.exception.BdpException;
import com.bdp.offline.engine.Schedule;
import com.bdp.offline.lineage.Dag;

import java.util.*;

import static com.bdp.offline.Tasks.*;

/** Verify exact-slot dependencies against the same five instants as the schedule preview.
 * Called while TaskService holds the environment lock, before it writes the new version.
 * Only published peers count. Never infer latest-success or a negative offset on the user's behalf. */
final class SlotAlignment {
    private SlotAlignment() {}

    static void verify(TaskStore store, long env, Task task, long now) {
        Draft candidate = task.draft();
        List<Long> upstream = Dag.sameCycle(candidate.edges());
        if (!upstream.isEmpty()) {
            List<Long> dates = Schedule.preview(candidate.cron(), candidate.zone(), now);
            String ids = String.join(",",Collections.nCopies(upstream.size(),"?"));
            var args = new ArrayList<Object>();
            args.add(env);
            args.addAll(upstream);
            store.db.query("""
                    select t.id, v.snapshot from bdp_offline_task t
                    join bdp_offline_task_version v on v.task_id=t.id and v.version_no=t.published_no
                    where t.environment_id=? and t.state<>'DELETED' and t.id in (""" + ids + ") order by t.id",
                    row -> {
                        Draft source = store.decode(row.getString("snapshot"),Draft.class);
                        compare(row.getLong("id"),source,task.id(),candidate,dates);
                    },args.toArray());
        }
        if (task.publishedNo()==0) return;
        Draft prior = store.snapshot(task.id(),task.publishedNo());
        if (prior.cron().equals(candidate.cron()) && prior.zone().equals(candidate.zone())) return;
        // Changing a producer can break an already-published consumer, including one currently paused.
        store.db.query("""
                select t.id, v.snapshot from bdp_offline_task_dependency d
                join bdp_offline_task t on t.id=d.task_id and t.published_no=d.version_no
                join bdp_offline_task_version v on v.task_id=t.id and v.version_no=t.published_no
                where t.environment_id=? and t.state<>'DELETED' and d.upstream_id=?
                and d.cycle_offset=0 and d.decision in ('AUTO_CONFIRMED','MANUAL_PINNED')
                order by t.id
                """,row -> {
                    Draft consumer = store.decode(row.getString("snapshot"),Draft.class);
                    compare(task.id(),candidate,row.getLong("id"),consumer,
                            Schedule.preview(consumer.cron(),consumer.zone(),now));
                },env,task.id());
    }

    static void compare(long up,Draft source,long down,Draft consumer,List<Long> dates) {
        if (source.cron().equals(consumer.cron()) && source.zone().equals(consumer.zone())) return;
        for (long time:dates) {
            if (!Schedule.matches(source.cron(),source.zone(),time))
                throw new BdpException("DEPENDENCY_SLOT_MISMATCH","同週期依賴缺少對應的上游排程時刻",409,
                        Map.of("upstreamId",up,"downstreamId",down,"bizTime",time,"zone",consumer.zone()));
        }
    }
}
