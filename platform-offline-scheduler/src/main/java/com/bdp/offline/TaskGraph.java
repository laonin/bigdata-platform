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

/** 血緣讀寫及環路完整性。草稿與現行版本不可混用，否則草稿可能遮蔽線上閉環。 */
@Service
public class TaskGraph {
    private final JdbcTemplate db;
    private final SourceCatalog catalog;

    public TaskGraph(JdbcTemplate db,SourceCatalog catalog) {
        this.db=db;
        this.catalog=catalog;
    }

    record Lineage(Set<TableId> inputs,Set<TableId> outputs,Set<TableId> internal,String confidence,
                   List<String> warnings,List<Dag.Edge> edges,Set<Dag.Edge> added,Set<Dag.Edge> removed,
                   Map<String,List<Long>> multiple,List<String> unresolved) {}

    Lineage analyze(long env,long id,Draft draft) {
        Source source=catalog.resolve(env,draft);
        var parsed=SqlLineage.parse(draft.type(),draft.script(),Long.toString(env),
                source.physicalClusterId(),source.database());
        Map<TableId,List<Long>> producers=new HashMap<>();
        // 先走雜湊索引，再用完整座標排除碰撞，歷史版本不得參與候選。
        for (TableId table : parsed.inputs()) {
            producers.put(table,db.queryForList("""
                    select t.id from bdp_offline_task_lineage l join bdp_offline_task t
                    on t.id=l.task_id and t.published_no=l.version_no
                    where l.fqn_hash=? and l.direction='OUTPUT' and l.fqn=? and t.environment_id=?
                    and t.state<>'DELETED' and t.published_no>0
                    """,Long.class,table.hash(),table.fqn(),env));
        }
        var resolved=Dag.resolve(id,parsed,producers,draft.edges());
        Map<String,List<Long>> multiple=new TreeMap<>();
        resolved.multiple().forEach((k,v)->multiple.put(k.fqn(),v));
        return new Lineage(parsed.inputs(),parsed.outputs(),parsed.internal(),parsed.confidence(),
                parsed.warnings(),resolved.edges(),resolved.added(),resolved.removed(),multiple,
                resolved.unresolved().stream().map(TableId::fqn).sorted().toList());
    }

    // 呼叫者已鎖環境列。兩位作者同時保存反向邊時，後取得鎖者必須看到第一筆提交。
    void validate(long env,long id,List<Dag.Edge> edges,boolean publishing) {
        Map<Long,List<Long>> graph=new HashMap<>();
        Map<Long,String> names=new HashMap<>();
        db.query("""
                select t.id,t.code,d.upstream_id from bdp_offline_task t left join bdp_offline_task_dependency d
                on d.task_id=t.id and d.version_no=case when ? then t.published_no else 0 end
                and d.cycle_offset=0 and d.decision in ('AUTO_CONFIRMED','MANUAL_PINNED')
                where t.environment_id=? and t.state<>'DELETED' and (not ? or t.published_no>0)
                """, r->{
            long task=r.getLong(1);
            names.put(task,r.getString(2));
            if (r.getObject(3)!=null) graph.computeIfAbsent(task,k->new ArrayList<>()).add(r.getLong(3));
        },publishing,env,publishing);
        for (var edge:edges) {
            check(edge.cycleOffset()>=-366 && (edge.upstreamId()==id || names.containsKey(edge.upstreamId())),
                    "INVALID_UPSTREAM");
            if (publishing) check(!"AUTO_SUGGESTED".equals(edge.decision()),"UNRESOLVED_UPSTREAM");
        }
        if (!names.containsKey(id)) {
            db.query("select code from bdp_offline_task where environment_id=? and id=?",
                    r->{ names.put(id,r.getString(1)); },env,id);
        }
        graph.put(id,Dag.sameCycle(edges));
        var cycle=Dag.cycle(graph);
        if (!cycle.isEmpty()) throw new BdpException("DAG_CYCLE_DETECTED","同週期依賴形成環路",409,
                Map.of("path",cycle,"names",cycle.stream().map(n->names.getOrDefault(n,"#"+n)).toList()));
    }

    void persist(long task,int version,List<Dag.Edge> edges,Lineage result) {
        if (version==0) db.update("delete from bdp_offline_task_dependency where task_id=? and version_no=0",task);
        for (var e : edges) {
            db.update("""
                insert into bdp_offline_task_dependency(task_id,version_no,upstream_id,cycle_offset,decision)
                values(?,?,?,?,?)
                """,task,version,e.upstreamId(),e.cycleOffset(),e.decision());
        }
        if (result==null) return;
        Map.of("INPUT",result.inputs(),"OUTPUT",result.outputs()).forEach((direction,tables)->{
            for (var table:tables) db.update("""
                insert into bdp_offline_task_lineage(task_id,version_no,direction,fqn_hash,fqn)
                values(?,?,?,?,?)
                """,task,version,direction,table.hash(),table.fqn());
        });
    }
}
