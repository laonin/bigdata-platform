package com.bdp.offline;

import com.bdp.common.exception.BdpException;
import com.bdp.offline.engine.Schedule;
import com.bdp.offline.lineage.*;
import com.fasterxml.jackson.databind.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import static com.bdp.offline.Tasks.*;

import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;

/** 以環境列串行化拓撲變更，以 revision 防止過期編輯覆寫。所有檢查失敗都回滾整筆變更。 */
@Service
public class TaskService {
    private static final Pattern SECRET = Pattern.compile(
            "(?i)(?:password|passwd|secret|access[_-]?key|api[_-]?key|token)[\\s'\"\\x60]*[:=]|BEGIN .*PRIVATE KEY|://[^/\\s]+:[^/\\s]+@");
    private static final Pattern REQUEST_KEY = Pattern.compile("[A-Za-z0-9._:-]{1,128}");
    private static final int MAX_PUBLISH_RECEIPTS = 4096;

    private record PublishKey(long envId, long taskId, String requestId) {}
    private record PublishReceipt(long expectedRevision, int versionNo, String digest, String publisher) {}
    public record PublishReconcileResult(String status, Task task, Integer publishedVersion, String requestId) {}
    public record TrialReconcileResult(String status, long taskId, String requestId, Long instanceId, String instanceState) {}

    private final ConcurrentMap<PublishKey, PublishReceipt> publishReceipts = new ConcurrentHashMap<>();
    private final TaskStore store;
    private final TaskGraph graph;
    private final SourceCatalog sources;
    private final OfflineAccess access;
    private final boolean shell;

    public TaskService(TaskStore store,TaskGraph graph,SourceCatalog sources,OfflineAccess access,
                       @Value("${bdp.scheduler.shell.enabled:false}") boolean shell) {
        this.store=store;
        this.graph=graph;
        this.sources=sources;
        this.access=access;
        this.shell=shell;
    }

    /** Resolving the environment can read the DB before acquiring its lock. Use fresh reads
     * under that lock, even when MySQL's default isolation would retain an earlier snapshot. */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Folder createFolder(Folder folder) {
        long env=access.environment();
        store.lock(env);
        return store.folder(env,folder);
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Folder moveFolder(long id,FolderMove move) {
        long env=access.environment();
        store.lock(env);
        return store.moveFolder(env,id,move);
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public void deleteFolder(long id,long expectedParentId) {
        long env=access.environment();
        store.lock(env);
        store.deleteFolder(env,id,expectedParentId);
    }

    private void validate(long env,Draft d) {
        check(d!=null && d.name()!=null && !d.name().isBlank() && d.name().length()<=128 &&
                d.owner()!=null && !d.owner().isBlank() && d.script()!=null && d.script().length()<=262144 &&
                d.type()!=null && d.timeoutSeconds()>0 && d.timeoutSeconds()<=86400 &&
                d.maxParallel()>0 && d.maxParallel()<=128 && d.maxRetries()>=0 && d.maxRetries()<=20 &&
                d.retrySeconds()>=0 && d.retrySeconds()<=86400 && d.edges().size()<=1024,"INVALID_TASK");
        check(d.qualityRule()==null || Set.of("DORIS_SQL","MYSQL_SQL","STARROCKS_SQL").contains(d.type()),
                "UNSUPPORTED_QUALITY_RULE");
        check(!SECRET.matcher(store.json(d)).find(),"SECRET_IN_SNAPSHOT");
        store.requireFolder(env,d.folderId());
        if ("SHELL".equals(d.type())) {
            access.require("scheduler:task:shell");
            if (!shell) throw new BdpException("SHELL_DISABLED","Shell 未開啟",403);
        }
        sources.resolve(env,d);
        Schedule.preview(d.cron(),d.zone(),System.currentTimeMillis());
    }

    /** 建立或修改草稿。移動目錄與複製走相同驗證，不修改已發佈指標。 */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Task save(long id,Edit edit) {
        long env=access.environment();
        store.lock(env);
        Draft d=edit.draft();
        check(edit.code()!=null && edit.code().matches("[A-Za-z0-9_.-]{1,64}"),"INVALID_CODE");
        validate(env,d);
        if (id==0) {
            if (!d.edges().isEmpty()) access.require("scheduler:lineage:manage");
            id=store.insert("""
                insert into bdp_offline_task(environment_id,code,revision,draft,published_no,state)
                values(?,?,1,?,0,'DRAFT')
                """,env,edit.code(),store.json(d));
        } else {
            var existing=store.current(env,id,edit.revision());
            check(existing.code().equals(edit.code()),"INVALID_CODE");
            if (!existing.draft().edges().equals(d.edges())) access.require("scheduler:lineage:manage");
            changed(store.db.update("""
                update bdp_offline_task set revision=revision+1,code=?,draft=? where id=? and revision=?
                """,edit.code(),store.json(d),id,edit.revision()));
        }
        graph.validate(env,id,d.edges(),false);
        graph.persist(id,0,d.edges(),null);
        return store.task(env,id);
    }

    /** 試跑及發佈之前在交易外探測，正式寫入還要再比對相同修訂號。 */
    void preflight(long id,long revision) {
        long env=access.environment();
        Draft d=store.current(env,id,revision).draft();
        validate(env,d);
        check(!d.script().isBlank(),"EMPTY_SCRIPT");
        Schedule.render(d.script(),d.params(),d.zone(),System.currentTimeMillis());
        sources.probe(env,d);
    }

    /** 發佈快照與依賴在同一交易提交，發佈時再用當下已生效的圖驗環。 */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Task publish(long id,long revision) {
        return publish(id,revision,null);
    }

    /** 驗證發佈冪等鍵；若先前相同修訂已實際提交，直接回傳該次發佈結果避免重複版本。 */
    public Task findPublished(long id,long revision,String requestId) {
        String key=normalizeRequestKey(requestId);
        if (key==null) return null;
        long env=access.environment();
        var receipt=publishReceipts.get(new PublishKey(env,id,key));
        if (receipt!=null) {
            if (receipt.expectedRevision()!=revision)
                throw new BdpException("PUBLISH_REQUEST_CONFLICT","發佈冪等鍵已用於其他修訂",409);
            Task current=store.task(env,id);
            if (current.publishedNo()>=receipt.versionNo()) return current;
        }
        return matchPublishedSnapshot(env,id,revision,key);
    }

    /** 在網路逾時或未知狀態下，依修訂號與快照摘要精確對帳，決定已發佈、待重試或衝突。 */
    public PublishReconcileResult reconcilePublish(long id,long revision,String requestId) {
        String key=normalizeRequestKey(requestId);
        long env=access.environment();
        if (key!=null) {
            var receipt=publishReceipts.get(new PublishKey(env,id,key));
            if (receipt!=null) {
                if (receipt.expectedRevision()!=revision)
                    throw new BdpException("PUBLISH_REQUEST_CONFLICT","發佈冪等鍵已用於其他修訂",409);
                Task current=store.task(env,id);
                return new PublishReconcileResult("PUBLISHED",current,receipt.versionNo(),key);
            }
        }
        Task current=store.task(env,id);
        if (current.revision()==revision) {
            return new PublishReconcileResult("NOT_PUBLISHED",current,null,key);
        }
        Task matched=matchPublishedSnapshot(env,id,revision,key);
        if (matched!=null) {
            return new PublishReconcileResult("PUBLISHED",matched,matched.publishedNo(),key);
        }
        return new PublishReconcileResult("CONFLICT",current,current.publishedNo()>0?current.publishedNo():null,key);
    }

    private Task matchPublishedSnapshot(long env,long id,long expectedRevision,String key) {
        Task current=store.task(env,id);
        if (current.revision()!=expectedRevision+1 || current.publishedNo()<=0) return null;
        Version latest=store.version(id,current.publishedNo());
        if (latest==null) return null;
        String draftDigest=digest(store.json(current.draft()));
        if (!latest.digest().equals(draftDigest) || !Objects.equals(latest.publisher(),access.username())) {
            return null;
        }
        if (key!=null) {
            recordPublishReceipt(env,id,key,new PublishReceipt(expectedRevision,latest.versionNo(),latest.digest(),latest.publisher()));
        }
        return current;
    }

    private void recordPublishReceipt(long env,long id,String key,PublishReceipt receipt) {
        if (publishReceipts.size()>=MAX_PUBLISH_RECEIPTS) {
            publishReceipts.clear();
        }
        publishReceipts.put(new PublishKey(env,id,key),receipt);
    }

    private static String normalizeRequestKey(String requestId) {
        if (requestId==null || requestId.isBlank()) return null;
        String trimmed=requestId.trim();
        check(REQUEST_KEY.matcher(trimmed).matches(),"INVALID_PUBLISH_REQUEST");
        return trimmed;
    }

    /** 帶可選冪等鍵發佈：重複送達同一 (taskId, revision, requestId) 絕不產生重複發佈版本。 */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Task publish(long id,long revision,String requestId) {
        String key=normalizeRequestKey(requestId);
        long env=access.environment();
        store.lock(env);
        if (key!=null) {
            var prior=publishReceipts.get(new PublishKey(env,id,key));
            if (prior!=null) {
                if (prior.expectedRevision()!=revision)
                    throw new BdpException("PUBLISH_REQUEST_CONFLICT","發佈冪等鍵已用於其他修訂",409);
                return store.task(env,id);
            }
            Task reconciled=matchPublishedSnapshot(env,id,revision,key);
            if (reconciled!=null) return reconciled;
        }
        Task task=store.current(env,id,revision);
        Draft draft=task.draft();
        validate(env,draft);
        sources.execution(env,draft);
        var result=graph.analyze(env,id,draft);
        graph.validate(env,id,draft.edges(),true);
        check(draft.confirmed() || ("AST".equals(result.confidence()) && result.warnings().isEmpty() &&
                result.multiple().isEmpty() && result.added().isEmpty() && result.removed().isEmpty()),
                "LINEAGE_CONFIRMATION_REQUIRED");
        int version=task.publishedNo()+1;
        String snapshot=store.json(draft);
        String snapshotDigest=digest(snapshot);
        long now=System.currentTimeMillis();
        SlotAlignment.verify(store,env,task,now);
        store.db.update("""
            insert into bdp_offline_task_version(task_id,version_no,snapshot,digest,publisher,published_at)
            values(?,?,?,?,?,?)
            """,id,version,snapshot,snapshotDigest,access.username(),now);
        graph.persist(id,version,draft.edges(),result);
        changed(store.db.update("""
            update bdp_offline_task set published_no=?,revision=revision+1,state='ACTIVE',next_fire=?
            where id=? and revision=?
            """,version,Schedule.preview(draft.cron(),draft.zone(),now).get(0),id,revision));
        if (key!=null) {
            recordPublishReceipt(env,id,key,new PublishReceipt(revision,version,snapshotDigest,access.username()));
        }
        return store.task(env,id);
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    /** 試跑不使用正式週期槽，保留當時草稿並停用自動重試。 */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public long trial(long id,long revision) {
        return trial(id,revision,UUID.randomUUID());
    }

    private String trialPrefix(long env,UUID key) {
        // 42 characters plus a positive long revision fit in the existing 64-character slot.
        return "T"+digest(store.json(Arrays.asList(env,access.username(),key))).substring(0,40)+":";
    }

    private Long priorTrial(long id,long revision,String prefix) {
        return store.db.query("""
                select id,slot from bdp_offline_task_instance where task_id=? and slot like ? limit 1
                """,(row,n)->{
                    if (!row.getString("slot").equals(prefix+revision))
                        throw new BdpException("TRIAL_REQUEST_CONFLICT","請求編號已用於其他修訂",409);
                    return row.getLong("id");
                },id,prefix+"%").stream().findFirst().orElse(null);
    }

    // A lost acknowledgement must remain recoverable even when the Worker is now offline.
    public Long findTrial(long id,long revision,UUID key) {
        long env=access.environment();
        var draft=store.current(env,id,revision).draft();
        validate(env,draft);
        return priorTrial(id,revision,trialPrefix(env,key));
    }

    /** 唯讀查回整份試跑是否已在斷線前入隊受理，不探測 Worker 亦不建立實例。 */
    public TrialReconcileResult reconcileTrial(long id,UUID key) {
        long env=access.environment();
        store.task(env,id);
        String prefix=trialPrefix(env,key);
        return store.db.query("""
                select id,state from bdp_offline_task_instance
                where task_id=? and version_no=0 and slot like ?
                order by id desc limit 1
                """,(row,n)->new TrialReconcileResult("ACCEPTED",id,key.toString(),
                        row.getLong("id"),row.getString("state")),id,prefix+"%")
                .stream().findFirst()
                .orElseGet(()->new TrialReconcileResult("NOT_ACCEPTED",id,key.toString(),null,null));
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public long trial(long id,long revision,UUID key) {
        long env=access.environment();
        store.lock(env);
        var d=store.current(env,id,revision).draft();
        String prefix=trialPrefix(env,key);
        Long prior=priorTrial(id,revision,prefix);
        if (prior!=null) return prior;
        sources.resolve(env,d);
        sources.execution(env,d);
        long now=System.currentTimeMillis();
        return store.insert("""
            insert into bdp_offline_task_instance(task_id,version_no,trial,slot,biz_time,priority,state,
            attempt_no,ready_at,created_at,updated_at) values(?,0,?,?,?,?, 'QUEUED',0,?,?,?)
            """,id,store.json(d),prefix+revision,now,d.priority(),now,now,now);
    }

    /** 軟刪除保留歷史，阻止刪除仍被有效版本引用的上游。恢復時從下一個未來週期開始。 */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public void change(long id,long revision,String state) {
        long env=access.environment();
        store.lock(env);
        Task task=store.current(env,id,revision);
        if ("DELETED".equals(state)) {
            check(store.db.queryForObject("""
                select count(*) from bdp_offline_task_dependency d join bdp_offline_task t on t.id=d.task_id
                where d.upstream_id=? and d.task_id<>? and t.state<>'DELETED' and d.version_no in (0,t.published_no)
                and d.decision in ('AUTO_CONFIRMED','MANUAL_PINNED')
                """,Integer.class,id,id)==0,"UPSTREAM_IN_USE");
        } else check(task.publishedNo()>0 && Set.of("ACTIVE","PAUSED").contains(state),"NOT_PUBLISHED");
        Long next=null;
        if ("ACTIVE".equals(state)) {
            Draft d=store.snapshot(id,task.publishedNo());
            next=Schedule.preview(d.cron(),d.zone(),System.currentTimeMillis()).get(0);
        }
        changed(store.db.update("""
            update bdp_offline_task set state=?,revision=revision+1,next_fire=? where id=? and revision=?
            """,state,next,id,revision));
    }
}
