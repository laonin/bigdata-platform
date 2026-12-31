package com.bdp.offline;

import com.bdp.common.exception.BdpException;
import com.bdp.offline.Tasks.Draft;
import com.bdp.offline.engine.Schedule;
import com.bdp.offline.lineage.EditorSql;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import static com.bdp.offline.Tasks.check;

@Service
public class EditorRunService {
    private static final Set<String> ENGINES = Set.of("MYSQL_SQL", "DORIS_SQL", "STARROCKS_SQL", "HIVE_SQL");
    // 與 TaskService 的快照限制一致，編輯器原文也不能繞過敏感資訊檢查。
    private static final Pattern SECRET = Pattern.compile(
            "(?i)(?:password|passwd|secret|access[_-]?key|api[_-]?key|token)[\\s'\"`]*[:=]|BEGIN .*PRIVATE KEY|://[^/\\s]+:[^/\\s]+@");
    private final TaskStore store;
    private final SourceCatalog sources;
    private final OfflineAccess access;
    private final TransactionTemplate tx;

    public EditorRunService(TaskStore store, SourceCatalog sources, OfflineAccess access, TransactionTemplate tx) {
        this.store = store;
        this.sources = sources;
        this.access = access;
        this.tx = tx;
    }

    public record Context(String template,long bizTime,String zone,String database,String physicalClusterId) {
        @Override public String toString(){return "Context[redacted]";}
    }
    public record Input(long revision,String engine,long datasourceId,Context context) {}
    public record Preview(String script,boolean write,String otherDatabase,boolean limited,boolean mysqlCast,String targetDatabase) {
        @Override public String toString(){return "Preview[redacted]";}
        void requireMatch(String submitted){
            check(script.equals(submitted),"EDITOR_PREVIEW_CHANGED");
            check(!limited,"EDITOR_DATABASE_LIMIT");
            check(!mysqlCast,"EDITOR_MYSQL_CAST");
        }
    }
    public record ReadTarget(long environment,String cluster,String database,String physicalClusterId) {}
    public record ReconcileResult(String status,long taskId,String requestId,Long instanceId,String instanceState) {}

    private void requireEditor(){
        access.require("scheduler:task:testrun");
        access.require("scheduler:task:edit");
        access.require("scheduler:instance:view");
    }

    /** 唯讀查回編輯器試跑是否已在斷線前入隊受理，絕不探測 Worker 或重複入隊。 */
    public ReconcileResult reconcile(long id, UUID requestId) {
        requireEditor();
        long env = access.environment();
        store.task(env, id);
        String slot = slot(env, requestId);
        return store.db.query("""
                select id,state from bdp_offline_task_instance
                where task_id=? and version_no=0 and slot=?
                """, (row, index) -> new ReconcileResult("ACCEPTED", id, requestId.toString(),
                        row.getLong("id"), row.getString("state")), id, slot)
                .stream().findFirst()
                .orElseGet(() -> new ReconcileResult("NOT_ACCEPTED", id, requestId.toString(), null, null));
    }

    public Preview preview(long id,Input input) {
        requireEditor();
        access.require("scheduler:task:view");
        long env=access.environment();
        Draft draft=store.current(env,id,input.revision()).draft();
        return render(env,draft,input,sources.resolve(env,draft));
    }

    private Preview render(long env,Draft draft,Input input,Tasks.Source source){
        Context c=input.context();
        check(ENGINES.contains(input.engine()) && input.engine().equals(draft.type()) &&
                Objects.equals(input.datasourceId(),draft.datasourceId()),"INVALID_SOURCE");
        check(c.database().equals(source.database()) && c.physicalClusterId().equals(source.physicalClusterId()) &&
                c.zone().equals(draft.zone()),"EDITOR_PREVIEW_CHANGED");
        check(c.template().length()<=262144 && c.bizTime()>=-62135596800000L &&
                c.bizTime()<=253402300799999L,"INVALID_EDITOR_CONTEXT");
        String rendered;
        try {
            rendered=Schedule.render(c.template(),draft.params(),draft.zone(),c.bizTime());
        } catch(IllegalArgumentException|java.time.DateTimeException invalid){
            throw new BdpException("EDITOR_VARIABLE_INVALID","請核對參數、引號和業務時間",400);
        }
        check(!SECRET.matcher(rendered).find(),"SECRET_IN_SNAPSHOT");
        return diagnose(env,source,rendered);
    }

    private Preview diagnose(long env,Tasks.Source source,String script) {
        var info=EditorSql.review(script,source.type(),source.database());
        return new Preview(script,info.write(),info.otherDatabase(),
                info.otherDatabase()!=null && sources.editorDatabaseOnly(env,source),info.mysqlCast(),info.targetDatabase());
    }

    private long requireQueryAccess() {
        requireEditor();
        for(String permission:List.of("scheduler:task:view","datasources:datasource:view","menu:explorer","tab:explorer:doris",
                "explorer:doris:view","button:explorer:doris:sql","explorer:doris:sql"))access.require(permission);
        return access.environment();
    }

    /** A scratch buffer has no revision or scheduler settings. Only literal, read-only Doris SQL is allowed. */
    public ReadTarget scratchTarget(long datasourceId,String database,String physical,String sql) {
        long env=requireQueryAccess();
        var asset=sources.visible(env).stream().filter(o->o.id()==datasourceId && "DORIS_SQL".equals(o.type())
                && "MAPPED".equals(o.availability()) && o.cluster()!=null && !o.cluster().isBlank()
                && o.database().equals(database) && o.physicalClusterId().equals(physical)).findFirst()
                .orElseThrow(()->new BdpException("EDITOR_QUERY_SOURCE","請核對 Doris 離線資產及執行映射",409));
        check(sql!=null && !sql.isBlank() && sql.length()<=262144,"INVALID_EDITOR_SQL");
        check(!sql.contains("${"),"EDITOR_PREVIEW_REQUIRED");
        check(!SECRET.matcher(sql).find(),"SECRET_IN_SNAPSHOT");
        Preview result=diagnose(env,asset.source(),sql);
        check(!result.write(),"EDITOR_READ_ONLY");
        check(result.otherDatabase()==null,"EDITOR_DATABASE_LIMIT");
        return new ReadTarget(env,asset.cluster(),asset.database(),asset.physicalClusterId());
    }

    /** A read is never queued. Recheck the approved, mapped asset and resolve the cluster server-side. */
    public ReadTarget queryTarget(long id,Input input,String submitted) {
        long env=requireQueryAccess();
        check("DORIS_SQL".equals(input.engine()),"INVALID_SOURCE");
        Draft draft=store.current(env,id,input.revision()).draft();
        var source=sources.resolve(env,draft);
        Preview result=render(env,draft,input,source);
        result.requireMatch(submitted);
        check(!result.write(),"EDITOR_READ_ONLY");
        var asset=sources.visible(env).stream().filter(o->o.id()==source.id() && "MAPPED".equals(o.availability())
                && source.equals(o.source()) && o.cluster()!=null && !o.cluster().isBlank()).findFirst()
                .orElseThrow(()->new BdpException("EDITOR_QUERY_SOURCE","請核對 Doris 離線資產及執行映射",409));
        return new ReadTarget(env,asset.cluster(),source.database(),source.physicalClusterId());
    }

    public record Request(long revision, String engine, long datasourceId, String script,
                          UUID requestId, boolean confirmWrite, Context context) {
        @Override public String toString() { return "EditorRun[redacted]"; }

        // 靜態 SQL 不帶入草稿參數，沿用 Draft 契約保存重放時必須比對的兩項輸入。
        Map<String,String> metadata() {
            return Map.of("editorRevision", Long.toString(revision), "editorConfirmWrite", Boolean.toString(confirmWrite));
        }
    }

    private record Submission(Draft saved, Long prior) {}

    private Submission locked(long env, long id, String slot, Request request) {
        store.lock(env);
        Draft saved = store.current(env, id, request.revision()).draft();
        return new Submission(saved, existing(id, slot, request));
    }

    public long submit(long id, Request request) {
        requireEditor();
        long env = access.environment();
        String slot = slot(env, request.requestId());
        Submission first = tx.execute(status -> locked(env, id, slot, request));
        if (first.prior() != null) return first.prior();
        Draft saved = first.saved();

        check(ENGINES.contains(request.engine()) && request.engine().equals(saved.type())
                && Objects.equals(saved.datasourceId(), request.datasourceId()), "INVALID_SOURCE");
        check(!request.script().contains("${"),"EDITOR_PREVIEW_REQUIRED");
        EditorSql.validate(request.script(), request.confirmWrite());
        Draft trial = new Draft(saved.name(), saved.folderId(), saved.owner(), saved.type(), saved.datasourceId(),
                request.script(), saved.cron(), saved.zone(), saved.priority(), saved.timeoutSeconds(),
                0, 0, false, saved.maxParallel(), false, request.metadata(),
                saved.description(), saved.tags(), saved.edges(), saved.confirmed());
        String snapshot = store.json(trial);
        check(!SECRET.matcher(snapshot).find(), "SECRET_IN_SNAPSHOT");
        store.requireFolder(env, trial.folderId());
        try {
            long now = System.currentTimeMillis();
            Schedule.preview(trial.cron(), trial.zone(), now);
            check(request.script().equals(Schedule.render(trial.script(), trial.params(), trial.zone(), now)),
                    "INVALID_EDITOR_SQL");
        } catch (IllegalArgumentException | java.time.DateTimeException invalid) {
            throw new BdpException("INVALID_TASK", "請核對任務設定", 400);
        }

        // 探測不持有環境鎖。提交前重新確認修訂、來源可見性與 Worker 映射。
        var source = sources.resolve(env, trial);
        if(request.context()!=null) {
            var input=new Input(request.revision(),request.engine(),request.datasourceId(),request.context());
            render(env,saved,input,source).requireMatch(request.script());
        } else if ("MYSQL_SQL".equals(source.type()) || sources.editorDatabaseOnly(env,source)) {
            diagnose(env,source,request.script()).requireMatch(request.script());
        }
        sources.probe(env, trial);
        return tx.execute(status -> {
            Long prior = locked(env, id, slot, request).prior();
            if (prior != null) return prior;
            check(source.equals(sources.resolve(env, trial)) && source.equals(sources.execution(env, trial)),
                    "SOURCE_CONFLICT");
            long now = System.currentTimeMillis();
            // 業務時間與排隊時間分離。靜態單句沿用入隊時刻。
            long business=request.context()==null?now:request.context().bizTime();
            return store.insert("""
                    insert into bdp_offline_task_instance(task_id,version_no,trial,slot,biz_time,priority,
                        state,attempt_no,ready_at,created_at,updated_at)
                    values(?,0,?,?,?,?,'QUEUED',0,?,?,?)
                    """, id, snapshot, slot, business, trial.priority(), now, now, now);
        });
    }

    private Long existing(long id, String slot, Request request) {
        return store.db.query("""
                select id,trial from bdp_offline_task_instance where task_id=? and slot=?
                """, (row, index) -> {
            Draft prior = store.decode(row.getString("trial"), Draft.class);
            if (!prior.params().equals(request.metadata()) || !prior.script().equals(request.script())
                    || !prior.type().equals(request.engine()) || !Objects.equals(prior.datasourceId(), request.datasourceId())) {
                throw new BdpException("EDITOR_REQUEST_CONFLICT", "此請求識別已用於不同的試跑內容", 409);
            }
            return row.getLong("id");
        }, id, slot).stream().findFirst().orElse(null);
    }

    private String slot(long env, UUID requestId) {
        String scope = store.json(List.of(env, access.username(), requestId));
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(scope.getBytes(StandardCharsets.UTF_8));
            return "E" + HexFormat.of().formatHex(digest, 0, 31);
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }
}
