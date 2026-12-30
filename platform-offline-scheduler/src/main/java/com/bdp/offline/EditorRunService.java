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

    public record Request(long revision, String engine, long datasourceId, String script,
                          UUID requestId, boolean confirmWrite) {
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
        access.require("scheduler:task:testrun");
        access.require("scheduler:task:edit");
        access.require("scheduler:instance:view");
        long env = access.environment();
        String slot = slot(env, request.requestId());
        Submission first = tx.execute(status -> locked(env, id, slot, request));
        if (first.prior() != null) return first.prior();
        Draft saved = first.saved();

        check(ENGINES.contains(request.engine()) && request.engine().equals(saved.type())
                && Objects.equals(saved.datasourceId(), request.datasourceId()), "INVALID_SOURCE");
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
        sources.probe(env, trial);
        return tx.execute(status -> {
            Long prior = locked(env, id, slot, request).prior();
            if (prior != null) return prior;
            check(source.equals(sources.resolve(env, trial)) && source.equals(sources.execution(env, trial)),
                    "SOURCE_CONFLICT");
            long now = System.currentTimeMillis();
            // 環境鎖序列化同槽查重及入隊，業務時間仍顯示實際入隊時刻。
            return store.insert("""
                    insert into bdp_offline_task_instance(task_id,version_no,trial,slot,biz_time,priority,
                        state,attempt_no,ready_at,created_at,updated_at)
                    values(?,0,?,?,?,?,'QUEUED',0,?,?,?)
                    """, id, snapshot, slot, now, trial.priority(), now, now, now);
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
