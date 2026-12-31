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

    Version version(long id,int versionNo) {
        return db.query("select * from bdp_offline_task_version where task_id=? and version_no=?",
                (r,i)->new Version(r.getInt("version_no"),decode(r.getString("snapshot"),Draft.class),
                        r.getString("digest"),r.getString("publisher"),r.getLong("published_at")),id,versionNo)
                .stream().findFirst().orElse(null);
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
        // A save might have waited behind a deletion. Check the current row, not a prior read view.
        check(folder==0 || !db.queryForList("select id from bdp_offline_task_folder where environment_id=? and id=? for update",
                Long.class,env,folder).isEmpty(),"INVALID_FOLDER");
    }

    Folder folder(long env,Folder f) {
        check(f!=null && f.name()!=null && !f.name().isBlank() && f.name().length()<=128,"INVALID_FOLDER");
        requireFolder(env,f.parentId());
        var name=f.name().strip();
        try {
            long id=insert("insert into bdp_offline_task_folder(environment_id,parent_id,name) values(?,?,?)",
                    env,f.parentId(),name);
            return new Folder(id,f.parentId(),name);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new BdpException("FOLDER_EXISTS","此層已有同名目錄",409);
        }
    }

    private static void currentFolder(boolean valid) {
        if(!valid) throw new BdpException("FOLDER_CHANGED","目錄已變更，請重新載入後核對",409);
    }

    // Callers hold the environment lock. Validate both ends against the same tree.
    Folder moveFolder(long env,long id,FolderMove move) {
        check(id>0 && move!=null && move.expectedParentId()!=null && move.expectedTargetParentId()!=null &&
                move.parentId()!=null && move.parentId()>=0,"INVALID_FOLDER");
        Map<Long,Folder> byId=new HashMap<>();
        for(var f:folders(env)) byId.put(f.id(),f);
        var source=byId.get(id);
        currentFolder(source!=null && source.parentId()==move.expectedParentId());
        long target=move.parentId();
        check(target!=source.parentId(),"INVALID_FOLDER");
        currentFolder(target==0 ? move.expectedTargetParentId()==0 :
                byId.containsKey(target) && byId.get(target).parentId()==move.expectedTargetParentId());
        // Walking upward avoids recursion, including on malformed legacy cycles.
        var seen=new HashSet<Long>();
        for(long cursor=target;cursor!=0;){
            check(cursor!=id && seen.add(cursor),"FOLDER_CYCLE");
            var parent=byId.get(cursor);
            currentFolder(parent!=null);
            cursor=parent.parentId();
        }
        try {
            currentFolder(db.update("""
                    update bdp_offline_task_folder set parent_id=? where environment_id=? and id=? and parent_id=?
                    """,target,env,id,source.parentId())==1);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new BdpException("FOLDER_EXISTS","目標下已有同名目錄",409);
        }
        return new Folder(id,target,source.name());
    }

    void deleteFolder(long env,long id,long expectedParentId) {
        check(id>0 && expectedParentId>=0,"INVALID_FOLDER");
        currentFolder(db.queryForObject("""
                select count(*) from bdp_offline_task_folder where environment_id=? and id=? and parent_id=?
                """,Integer.class,env,id,expectedParentId)==1);
        if(db.queryForObject("select count(*) from bdp_offline_task_folder where environment_id=? and parent_id=?",
                Integer.class,env,id)>0 || hasDraft(env,id))
            throw new BdpException("FOLDER_NOT_EMPTY","請先移出任務和子目錄",409);
        currentFolder(db.update("delete from bdp_offline_task_folder where environment_id=? and id=? and parent_id=?",
                env,id,expectedParentId)==1);
    }

    /** V6 stores the current folder only in the draft JSON. Bound memory even for long scripts.
     * Never infer emptiness from a partial client list or from immutable historical snapshots. */
    private boolean hasDraft(long env,long folder) {
        record Entry(long id,long folderId) {}
        long after=0;
        while(true) {
            var page=db.query("""
                    select id,draft from bdp_offline_task where environment_id=? and state<>'DELETED' and id>?
                    order by id limit 32
                    """,(r,i)->new Entry(r.getLong(1),decode(r.getString(2), Draft.class).folderId()),env,after);
            for(var entry:page) if(entry.folderId()==folder) return true;
            if(page.size()<32) return false;
            after=page.get(page.size()-1).id();
        }
    }
}
