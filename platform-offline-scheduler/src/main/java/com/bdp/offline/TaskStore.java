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

/** 保存可變草稿及唯讀快照。所有外部識別均須先以環境限定，再讀取子資源。 */
@Service
public class TaskStore {
    final JdbcTemplate db;
    private final ObjectMapper mapper;

    public TaskStore(JdbcTemplate db,ObjectMapper mapper) {
        this.db=db;
        this.mapper=mapper;
    }

    String json(Object value) {
        try { return mapper.writeValueAsString(value); }
        catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new BdpException("SNAPSHOT_INVALID","無法建立快照",500);
        }
    }

    <T> T decode(String content,Class<T> type) {
        try { return mapper.readValue(content,type); }
        catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new BdpException("SNAPSHOT_CORRUPT","快照無法讀取",500);
        }
    }

    /** Only the immutable top-level engine is used. Never return the snapshot to an instance viewer. */
    boolean hiveSnapshot(String json) {
        if (json==null) return false;
        try (var parser=mapper.createParser(json)) {
            if (parser.nextToken()!=com.fasterxml.jackson.core.JsonToken.START_OBJECT) return false;
            while (parser.nextToken()==com.fasterxml.jackson.core.JsonToken.FIELD_NAME) {
                String key=parser.currentName();
                parser.nextToken();
                if ("type".equals(key)) return "HIVE_SQL".equals(parser.getValueAsString());
                parser.skipChildren();
            }
        } catch (java.io.IOException ignored) {
            // A malformed historical record must not be attributed to the current draft's engine.
        }
        return false;
    }

    void lock(long env) {
        check(db.queryForList("select id from bdp_environment where id=? and status='ACTIVE' for update",
                Long.class,env).size()==1,"INVALID_ENVIRONMENT");
    }

    private Task map(java.sql.ResultSet r,int index) throws java.sql.SQLException {
        return new Task(r.getLong("id"),r.getString("code"),r.getLong("revision"),r.getInt("published_no"),
                r.getString("state"),r.getObject("next_fire",Long.class),decode(r.getString("draft"),Draft.class),List.of());
    }

    List<Task> list(long env) {
        // 一次讀取全部現行邊，避免以草稿渲染線上拓撲，亦避免逐任務查詢。
        Map<Long,List<Dag.Edge>> live=new HashMap<>();
        db.query("""
                select d.* from bdp_offline_task_dependency d join bdp_offline_task t on t.id=d.task_id
                where t.environment_id=? and t.published_no=d.version_no and d.version_no>0 and t.state<>'DELETED'
                """,r->{
            live.computeIfAbsent(r.getLong("task_id"),key->new ArrayList<>()).add(
                    new Dag.Edge(r.getLong("upstream_id"),r.getInt("cycle_offset"),r.getString("decision")));
        },env);
        return db.query("select * from bdp_offline_task where environment_id=? and state<>'DELETED' order by id",
                this::map,env).stream().map(t->new Task(t.id(),t.code(),t.revision(),t.publishedNo(),t.state(),
                        t.nextFire(),t.draft(),live.getOrDefault(t.id(),List.of()))).toList();
    }

    Task task(long env,long id) {
        return db.query("select * from bdp_offline_task where environment_id=? and id=? and state<>'DELETED'",
                this::map,env,id).stream().findFirst().orElseThrow(() ->
                new BdpException("FORBIDDEN","任務不存在或不屬於此環境",403));
    }

    Task current(long env,long id,long revision) {
        var task=task(env,id);
        changed(task.revision()==revision ? 1 : 0);
        return task;
    }

    List<Version> versions(long env,long id) {
        task(env,id);
        return db.query("select * from bdp_offline_task_version where task_id=? order by version_no desc",
                (r,i)->new Version(r.getInt("version_no"),decode(r.getString("snapshot"),Draft.class),
                        r.getString("digest"),r.getString("publisher"),r.getLong("published_at")),id);
    }

    Draft snapshot(long id,int version) {
        return decode(db.queryForObject("""
                select snapshot from bdp_offline_task_version where task_id=? and version_no=?
                """,String.class,id,version),Draft.class);
    }

    long insert(String sql,Object... args) {
        var key = new org.springframework.jdbc.support.GeneratedKeyHolder();
        db.update(c -> {
            var ps=c.prepareStatement(sql, new String[]{"id"});
            for(int i=0;i<args.length;i++) ps.setObject(i+1,args[i]);
            return ps;
        },key);
        return Objects.requireNonNull(key.getKey()).longValue();
    }

    List<Folder> folders(long env) {
        return db.query("select id,parent_id,name from bdp_offline_task_folder where environment_id=? order by id",
                (r,i)->new Folder(r.getLong(1),r.getLong(2),r.getString(3)),env);
    }

    void requireFolder(long env,long folder) {
        check(folder==0 || db.queryForObject("select count(*) from bdp_offline_task_folder where environment_id=? and id=?",
                Integer.class,env,folder)==1,"INVALID_FOLDER");
    }

    Folder folder(long env,Folder f) {
        requireFolder(env,f.parentId());
        check(f.name()!=null && !f.name().isBlank() && f.name().length()<=128,"INVALID_FOLDER");
        long id=insert("insert into bdp_offline_task_folder(environment_id,parent_id,name) values(?,?,?)",
                env,f.parentId(),f.name());
        return new Folder(id,f.parentId(),f.name());
    }
}
