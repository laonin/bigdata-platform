package com.bdp.offline;

import com.bdp.common.exception.BdpException;
import com.bdp.offline.lineage.Dag;
import java.util.*;

import static com.bdp.offline.Tasks.Draft;

/** 只鎖定跨任務歷史邊。自身由實例版本決定，當期邊只看相同業務時刻。 */
final class DependencyVersions {
    static final String UNVERIFIED = "UPSTREAM_PLAN_UNVERIFIED";
    private final TaskStore store;

    DependencyVersions(TaskStore store) {
        this.store = store;
    }

    static BdpException unverified() {
        return new BdpException(UNVERIFIED, "無法核對原計畫的上游排程版本，請確認依賴後重新預覽補算", 409);
    }

    static Set<Long> parents(long task, Draft draft) {
        var parents = new TreeSet<Long>();
        for (Dag.Edge edge : draft.edges()) {
            if (edge.active() && edge.cycleOffset() < 0 && edge.upstreamId() != task)
                parents.add(edge.upstreamId());
        }
        return parents;
    }

    /** 只在新建計畫時使用現行版本。同一批的上游必須採用該批選定的版本。 */
    Map<Long,Integer> capture(long env, Set<Long> parents, Map<Long,Integer> selected) {
        var versions = new TreeMap<Long,Integer>();
        for (long parent : parents) {
            Integer version = selected.get(parent);
            if (version == null) {
                version = store.db.queryForList("""
                        SELECT t.published_no FROM bdp_offline_task t
                        JOIN bdp_offline_task_version v ON v.task_id=t.id AND v.version_no=t.published_no
                        WHERE t.environment_id=? AND t.id=? AND t.state<>'DELETED' AND t.published_no>0
                        """, Integer.class, env, parent).stream().findFirst().orElseThrow(DependencyVersions::unverified);
            }
            versions.put(parent, version);
        }
        return versions;
    }

    void pinCron(long instance, long env, long task, Draft draft) {
        var versions = capture(env, parents(task,draft), Map.of());
        for (var entry : versions.entrySet()) {
            store.db.update("""
                    INSERT INTO bdp_offline_dependency_version(instance_id,upstream_id,version_no) VALUES(?,?,?)
                    """, instance, entry.getKey(), entry.getValue());
        }
    }

    Map<Long,Integer> cron(long instance) {
        var versions = new TreeMap<Long,Integer>();
        store.db.query("""
                SELECT upstream_id,version_no FROM bdp_offline_dependency_version WHERE instance_id=?
                """, r -> { versions.put(r.getLong(1),r.getInt(2)); }, instance);
        return versions;
    }

    Draft calendar(long env, long parent, Integer version) {
        if (version == null || version <= 0) throw unverified();
        String snapshot = store.db.queryForList("""
                SELECT v.snapshot FROM bdp_offline_task_version v
                JOIN bdp_offline_task t ON t.id=v.task_id
                WHERE t.environment_id=? AND v.task_id=? AND v.version_no=?
                """, String.class, env, parent, version).stream().findFirst().orElseThrow(DependencyVersions::unverified);
        Draft calendar = store.decode(snapshot, Draft.class);
        if (calendar == null) throw unverified();
        return calendar;
    }
}
