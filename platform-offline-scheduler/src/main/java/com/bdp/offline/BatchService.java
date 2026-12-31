package com.bdp.offline;

import com.bdp.common.exception.BdpException;
import com.bdp.offline.lineage.Dag;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

import static com.bdp.offline.Tasks.*;

/**
 * 環境內的補算與級聯重跑。建批時即固定所有版本與日期上界，
 * 後續分頁物化只讀批次計畫，禁止因新發佈或草稿變動而改寫既定範圍。
 */
@Service
public class BatchService {
    private static final int MAX_SLOTS = 100_000;
    private static final int MAX_TASKS = 256;
    private static final int MAX_PARALLEL = 64;
    private static final int PAGE_SIZE = 128;
    private static final int BATCHES_PER_TICK = 8;
    private final TaskStore store;
    private final DependencyVersions dependencies;
    private final JdbcTemplate db;
    private final OfflineAccess access;
    private final boolean shellEnabled;
    // 此游標只控制各批次獲得掃描的公平性。重啟遺失不影響持久化進度與冪等鍵。
    private final AtomicLong scanAfter = new AtomicLong();

    public BatchService(TaskStore store, OfflineAccess access,
                        @org.springframework.beans.factory.annotation.Value("${bdp.scheduler.shell.enabled:false}") boolean shellEnabled) {
        this.shellEnabled = shellEnabled;
        this.store = store;
        this.dependencies = new DependencyVersions(store);
        this.db = store.db;
        this.access = access;
    }

    /** from、to 為任務時區的業務日期，含首尾。rerunId 存在時一律採原實例的時刻。 */
    public record Request(long taskId, LocalDate from, LocalDate to, boolean cascade, List<Long> selected,
                          int parallel, boolean serial, Long rerunId, String fingerprint) {}
    /** fingerprint 綁定環境、操作者、策略、版本與時間範圍，異動後必須重新預覽。 */
    public record Preview(List<Long> taskIds, int count, String fingerprint, Long id, Map<Long,Integer> versions) {}
    /** waiting 包含尚未物化、等待、排隊及執行中，取消後不再計入未物化數量。 */
    public record Summary(long id, String state, long createdAt, int total, int success, int failed, int waiting,
                          int retryable, int partial, int unconfirmed, Long firstBiz, Long lastBiz, int retryTasks, int hiveInterruptions) {}

    // 正常批次只需保存各任務的下一個觸發點，儲存量不隨日期區間線性成長。
    private record Lane(long taskId, int version, int priority, String cron, String zone,
                        long next, long end, List<Long> retryTimes, History history) {}
    // 單筆重跑的 T-n 早於本次重跑的唯一時刻，須從原批次而非新批次尋找。
    record History(Map<Long,Integer> versions, Long originalBatch) {}
    private record Plan(List<Lane> lanes, int total, boolean serial, Long openDay,
                        int reviewedFailures, Long retryBatch, Long sourceBatch) {}
    private record Batch(long id, long env, Plan plan, String state, int cursor, int parallel) {}
    private record SourceRun(int version, long bizTime, Long batchId) {}

    Set<Long> downstream(long env, long root) {
        store.task(env, root);
        Map<Long, List<Long>> graph = new LinkedHashMap<>();
        // 只取同環境、現行已發佈、有效當期邊。草稿、排除記錄、歷史週期不可擴張本次重跑。
        db.query("""
                SELECT d.task_id,d.upstream_id
                FROM bdp_offline_task_dependency d
                JOIN bdp_offline_task t ON t.id=d.task_id AND t.published_no=d.version_no
                JOIN bdp_offline_task p ON p.id=d.upstream_id AND p.environment_id=t.environment_id
                WHERE t.environment_id=? AND t.state<>'DELETED' AND p.state<>'DELETED'
                  AND d.version_no>0 AND d.cycle_offset=0 AND d.decision IN ('AUTO_CONFIRMED','MANUAL_PINNED')
                ORDER BY d.task_id,d.upstream_id
                """, (org.springframework.jdbc.core.RowCallbackHandler) r ->
                        graph.computeIfAbsent(r.getLong(1), key -> new ArrayList<>()).add(r.getLong(2)), env);
        return Dag.downstream(root, graph);
    }

    /** 計算實際 Cron 觸發數，不以天數猜測實例數，不建立實例或修改批次。 */
    @Transactional(readOnly = true)
    public Preview preview(Request request) {
        long env = access.environment();
        return preview(env, request, plan(env, request));
    }

    /** 鎖環境後重算並比對預覽，任何版本、選取範圍或並發策略變更皆拒絕整筆提交。 */
    // Environment resolution can read before FOR UPDATE. Re-read after waiting for the preceding submit.
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Preview submit(Request request) {
        long env = access.environment();
        store.lock(env);
        Plan plan = plan(env, request);
        Preview result = preview(env, request, plan);
        if (!result.fingerprint().equals(request.fingerprint())) {
            throw new BdpException("BATCH_PREVIEW_CHANGED", "影響範圍或執行策略已變更，請重新預覽", 409);
        }
        long id = insertPlan(env, plan, request.parallel());
        return new Preview(result.taskIds, result.count, result.fingerprint, id, result.versions);
    }

    private Preview preview(long env, Request request, Plan plan) {
        checkOverlap(env,plan);
        String canonical = store.json(List.of(env, access.username(), request.parallel(), request.cascade(),
                request.taskId(), Objects.toString(request.rerunId(), ""), plan));
        try {
            byte[] fingerprint = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            Map<Long,Integer> versions=new LinkedHashMap<>();
            for (Lane lane:plan.lanes) versions.put(lane.taskId,lane.version);
            return new Preview(plan.lanes.stream().map(Lane::taskId).toList(), plan.total,
                    HexFormat.of().formatHex(fingerprint), null, versions);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("無法計算補算計畫摘要", e);
        }
    }

    // Only backfill work competes here. Completed periods may be deliberately rerun.
    // Read plans first: materialization atomically advances a lane and creates its instance.
    private void checkOverlap(long env,Plan incoming) {
        Map<Long,Lane> wanted = new HashMap<>();
        long from=Long.MAX_VALUE, end=Long.MIN_VALUE;
        for (Lane lane:incoming.lanes) {
            wanted.put(lane.taskId,lane);
            from=Math.min(from,lane.next);
            end=Math.max(end,lane.end);
        }
        int[] budget={MAX_SLOTS};
        db.query("""
                SELECT id,plan FROM bdp_offline_backfill_batch
                WHERE environment_id=? AND state IN ('ACTIVE','PAUSED') ORDER BY id DESC LIMIT 101
                """, (org.springframework.jdbc.core.RowCallbackHandler) r -> {
            if (r.getRow()>100) throw cannotCheck();
            for (Lane active:store.decode(r.getString(2),Plan.class).lanes) {
                Lane candidate=wanted.get(active.taskId);
                if (candidate==null || active.next>=active.end || active.next>=candidate.end || candidate.next>=active.end) continue;
                // Start at the later first instant. Equal dates alone do not imply equal slots.
                long at=Math.max(active.next,candidate.next);
                long until=Math.min(active.end,candidate.end);
                CronExpression cron=expression(candidate.cron);
                ZoneId zone=ZoneId.of(candidate.zone);
                if (candidate.retryTimes.isEmpty()) {
                    if(at!=candidate.next) at=following(cron,zone,at-1);
                    for (; at<until; at=following(cron,zone,at)) {
                        if (--budget[0]<0) throw cannotCheck();
                        if (contains(active,at)) throw overlap(r.getLong(1),active.taskId,at);
                    }
                } else {
                    for (long retry:candidate.retryTimes) {
                        if (--budget[0]<0) throw cannotCheck();
                        if (retry>=at && retry<until && contains(active,retry)) throw overlap(r.getLong(1),active.taskId,retry);
                    }
                }
            }
        },env);
        var args=new ArrayList<Object>(wanted.keySet());
        args.add(env);args.add(from);args.add(end);
        db.query("""
                SELECT i.batch_id,i.task_id,i.biz_time FROM bdp_offline_task_instance i
                JOIN bdp_offline_task t ON t.id=i.task_id
                WHERE i.batch_id IS NOT NULL AND i.task_id IN (%s) AND t.environment_id=?
                AND i.biz_time>=? AND i.biz_time<?
                AND i.state IN ('WAITING_DEPENDENCY','QUEUED','DISPATCHED','RUNNING','RETRY_WAIT','CANCEL_REQUESTED')
                LIMIT 4097
                """.formatted(String.join(",",Collections.nCopies(wanted.size(),"?"))),
                (org.springframework.jdbc.core.RowCallbackHandler) r -> {
            if (r.getRow()>4096) throw cannotCheck();
            long id=r.getLong(2), at=r.getLong(3);
            if (contains(wanted.get(id),at)) throw overlap(r.getLong(1),id,at);
        },args.toArray());
    }

    private static boolean contains(Lane lane,long at) {
        if (at<lane.next || at>=lane.end) return false;
        if (at==lane.next) return true;
        return lane.retryTimes.isEmpty()
                ? following(expression(lane.cron),ZoneId.of(lane.zone),at-1)==at
                : Collections.binarySearch(lane.retryTimes,at)>=0;
    }

    private static BdpException overlap(long batch,long task,long at) {
        return new BdpException("BATCH_OVERLAP","相同任務及業務時刻已有未結束的補算",409,
                Map.of("batchId",batch,"taskId",task,"bizTime",at));
    }

    private static BdpException cannotCheck() {
        return new BdpException("BATCH_OVERLAP_UNVERIFIED","尚無法核對全部未結束批次，請縮小範圍或稍後重試",409);
    }

    private long insertPlan(long env, Plan plan, int parallel) {
        return store.insert("""
                INSERT INTO bdp_offline_backfill_batch(environment_id,plan,max_parallel,cursor_no,state,created_at)
                VALUES(?,?,?,0,'ACTIVE',?)
                """, env, store.json(plan), parallel, System.currentTimeMillis());
    }

    private Plan plan(long env, Request request) {
        check(request.parallel > 0 && request.parallel <= MAX_PARALLEL, "INVALID_PARALLEL");
        SourceRun run = request.rerunId == null ? null : original(env, request);
        if (run == null) {
            check(request.from != null && request.to != null && !request.to.isBefore(request.from)
                    && request.to.toEpochDay() - request.from.toEpochDay() <= 3659, "INVALID_DATE_RANGE");
        }
        List<Long> selected = request.selected == null ? List.of() : request.selected;
        check(selected.size() <= MAX_TASKS, "BATCH_TOO_LARGE");
        Set<Long> ids = new TreeSet<>();
        ids.add(request.taskId);
        if (request.cascade) {
            access.require("scheduler:instance:cascade");
            Set<Long> allowed = downstream(env, request.taskId);
            if (!allowed.containsAll(selected)) throw forbidden();
            ids.addAll(selected.isEmpty() ? allowed : selected);
        } else {
            check(selected.isEmpty(), "CASCADE_REQUIRED");
        }
        check(ids.size() <= MAX_TASKS, "BATCH_TOO_LARGE");
        int count = 0;
        List<Lane> lanes = new ArrayList<>();
        Map<Long,Integer> selectedVersions = new TreeMap<>();
        for (long id : ids) {
            // 即使來源是控制面計算出的閉包，仍逐項解析環境與已發佈版本。
            Task task = store.task(env, id);
            int version = run != null && id == request.taskId ? run.version : task.publishedNo();
            check(version > 0, "PUBLISHED_VERSION_REQUIRED");
            selectedVersions.put(id, version);
        }
        for (long id : ids) {
            int version = selectedVersions.get(id);
            Draft draft = dependencies.calendar(env, id, version);
            checkShell(draft);
            ZoneId zone = ZoneId.of(draft.zone());
            CronExpression cron = expression(draft.cron());
            long first = run != null ? run.bizTime : following(cron, zone,
                    request.from.atStartOfDay(zone).toInstant().toEpochMilli() - 1);
            long end = run != null ? Math.addExact(first, 1) : request.to.plusDays(1)
                    .atStartOfDay(zone).toInstant().toEpochMilli();
            check(first < end, "NO_TRIGGER_IN_RANGE");
            for (long at = first; at < end; at = following(cron, zone, at)) {
                check(++count <= MAX_SLOTS, "BATCH_TOO_LARGE");
            }
            History history;
            if (run != null && id == request.taskId) {
                history = history(env, run.batchId, request.rerunId, id, version, draft);
                if (run.batchId != null && history.originalBatch == null)
                    history = new History(history.versions, run.batchId);
            } else {
                var parents = DependencyVersions.parents(id, draft);
                history = new History(dependencies.capture(env, parents, selectedVersions), null);
            }
            lanes.add(new Lane(id, version, draft.priority(), draft.cron(), draft.zone(), first, end, List.of(), history));
        }
        return new Plan(lanes, count, request.serial, null, 0, null, null);
    }

    private void checkShell(Draft draft) {
        if ("SHELL".equals(draft.type())) {
            access.require("scheduler:task:shell");
            if (!shellEnabled) throw new BdpException("SHELL_DISABLED", "Shell 未開啟", 403);
        }
    }

    private SourceRun original(long env, Request request) {
        access.require("scheduler:instance:rerun");
        return db.query("""
                SELECT i.version_no,i.biz_time,i.batch_id FROM bdp_offline_task_instance i
                JOIN bdp_offline_task t ON i.task_id=t.id AND t.environment_id=?
                WHERE i.id=? AND i.task_id=? AND i.version_no>0 AND i.trial IS NULL
                  AND i.state IN ('SUCCESS','FAILED','TIMEOUT','SKIPPED','KILLED','LOST')
                """, (r, i) -> new SourceRun(r.getInt(1), r.getLong(2), r.getObject(3,Long.class)), env, request.rerunId, request.taskId)
                .stream().findFirst().orElseThrow(BatchService::forbidden);
    }

    private static CronExpression expression(String cron) {
        String[] fields = cron.strip().split("\\s+");
        return CronExpression.parse((fields.length == 5 ? "0 " : "") + String.join(" ", fields));
    }

    private static long following(CronExpression cron, ZoneId zone, long instant) {
        ZonedDateTime next = cron.next(Instant.ofEpochMilli(instant).atZone(zone));
        if (next == null) throw new BdpException("INVALID_CRON", "無可用的觸發時刻");
        return next.toInstant().toEpochMilli();
    }

    private static BdpException forbidden() {
        return new BdpException("FORBIDDEN", "資源不存在或不在允許的範圍內", 403);
    }

    private Batch lock(long env, long id) {
        return db.query("""
                SELECT id,environment_id,plan,state,cursor_no,max_parallel
                FROM bdp_offline_backfill_batch WHERE environment_id=? AND id=? FOR UPDATE
                """, (r, i) -> new Batch(r.getLong(1), r.getLong(2), store.decode(r.getString(3), Plan.class),
                        r.getString(4), r.getInt(5), r.getInt(6)), env, id)
                .stream().findFirst().orElseThrow(BatchService::forbidden);
    }

    /**
     * 由持有有效 Leader 圍欄的短交易呼叫。鎖內重新檢查狀態，提交實例與游標必須一起成功。
     * 每輪至多處理固定批次及頁數，避免長日期區間獨佔控制面。
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void materialize() {
        var ids = db.query("""
                SELECT environment_id,id FROM bdp_offline_backfill_batch
                WHERE state='ACTIVE' AND id>? ORDER BY id LIMIT ?
                """, (rs, i) -> new long[]{rs.getLong(1), rs.getLong(2)}, scanAfter.get(), BATCHES_PER_TICK);
        for (long[] row : ids) {
            Batch batch = lock(row[0], row[1]);
            if ("ACTIVE".equals(batch.state)) fill(batch);
        }
        scanAfter.set(ids.size() < BATCHES_PER_TICK ? 0 : ids.get(ids.size() - 1)[1]);
    }

    /** 批次鎖必須持有至派發狀態寫入，否則其他交易會重複取得最後一個名額。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean available(long batchId) {
        List<Integer> limits = db.queryForList("""
                SELECT max_parallel FROM bdp_offline_backfill_batch WHERE id=? AND state='ACTIVE' FOR UPDATE
                """, Integer.class, batchId);
        if (limits.isEmpty()) return false;
        int active = db.queryForList("""
                SELECT id FROM bdp_offline_task_instance WHERE batch_id=?
                  AND state IN ('DISPATCHED','RUNNING','CANCEL_REQUESTED') FOR UPDATE
                """, Long.class, batchId).size();
        return active < limits.get(0);
    }

    private Plan readPlan(long env, long id) {
        String json = db.queryForList("""
                SELECT plan FROM bdp_offline_backfill_batch WHERE id=? AND environment_id=?
                """, String.class, id, env).stream().findFirst().orElseThrow(DependencyVersions::unverified);
        Plan plan = store.decode(json, Plan.class);
        if (plan == null || plan.lanes == null) throw DependencyVersions.unverified();
        return plan;
    }

    History history(long env, Long batch, long instance, long task, int version, Draft draft) {
        Set<Long> parents = DependencyVersions.parents(task, draft);
        if (batch == null) {
            Map<Long,Integer> pins = parents.isEmpty() ? Map.of() : dependencies.cron(instance);
            if (!pins.keySet().equals(parents)) throw DependencyVersions.unverified();
            return new History(pins, null);
        }
        Plan plan = readPlan(env, batch);
        Lane lane = plan.lanes.stream().filter(l -> l.taskId == task && l.version == version)
                .findFirst().orElseThrow(DependencyVersions::unverified);
        History history = history(plan, lane, parents);
        if (history.originalBatch != null && history.originalBatch >= batch) throw DependencyVersions.unverified();
        return history;
    }

    private History history(Plan plan, Lane lane, Set<Long> parents) {
        // 舊批次只有同批 lane 可以證明上游版本。絕不以當前版本填補缺失欄位。
        Map<Long,Integer> versions = new TreeMap<>();
        if (lane.history != null) {
            if (lane.history.versions == null) throw DependencyVersions.unverified();
            versions.putAll(lane.history.versions);
        }
        for (Lane other : plan.lanes) {
            if (!parents.contains(other.taskId)) continue;
            Integer stored = versions.putIfAbsent(other.taskId, other.version);
            if (stored != null && stored != other.version) throw DependencyVersions.unverified();
        }
        if (!versions.keySet().equals(parents)) throw DependencyVersions.unverified();
        return new History(versions, lane.history == null ? null : lane.history.originalBatch);
    }

    /**
     * 選擇唯一依賴槽位。批次計畫有該週期但尚未物化時，必須等待，不能以正式排程的成功代替。
     * 失敗重試只重建失敗列，因此其餘已成功的上游由來源批次繼承。
     */
    String resolveSlot(long env, long batchId, long upstream, long bizTime) {
        long candidate = batchId;
        while (true) {
            Plan plan = readPlan(env, candidate);
            String key = "B" + candidate;
            if (!db.queryForList("""
                    SELECT id FROM bdp_offline_task_instance WHERE task_id=? AND slot=? AND biz_time=?
                    """, Long.class, upstream, key, bizTime).isEmpty()) return key;
            for (Lane lane : plan.lanes) {
                if (lane.taskId == upstream && contains(lane,bizTime)) return key;
            }
            if (plan.sourceBatch == null) return "CRON";
            // 來源必須為更早建立的批次，防止異常資料造成無限遞迴。
            if (plan.sourceBatch >= candidate) throw DependencyVersions.unverified();
            candidate = plan.sourceBatch;
        }
    }

    private record Progress(int success, int failed, int pending) {}

    private Progress progress(long id) {
        return db.queryForObject("""
                SELECT SUM(CASE WHEN state='SUCCESS' THEN 1 ELSE 0 END),
                       SUM(CASE WHEN state IN ('FAILED','TIMEOUT','KILLED','LOST','SKIPPED') THEN 1 ELSE 0 END),
                       SUM(CASE WHEN state NOT IN ('SUCCESS','FAILED','TIMEOUT','KILLED','LOST','SKIPPED') THEN 1 ELSE 0 END)
                FROM bdp_offline_task_instance WHERE batch_id=?
                """, (r, i) -> new Progress(r.getInt(1), r.getInt(2), r.getInt(3)), id);
    }

    private void fill(Batch batch) {
        Plan plan = batch.plan;
        if (batch.cursor == plan.total) {
            if (progress(batch.id).pending == 0) state(batch.id, "DONE");
            return;
        }
        // 以每條時間序列的下一筆做多路合併，保證同日的所有上游及下游先於下一日。
        var queue = new PriorityQueue<Lane>(Comparator.comparingLong(BatchService::day)
                .thenComparingLong(Lane::next).thenComparingLong(Lane::taskId));
        Map<Long, Lane> lanes = new LinkedHashMap<>();
        for (Lane lane : plan.lanes) {
            lanes.put(lane.taskId, lane);
            if (lane.next < lane.end) queue.add(lane);
        }
        List<Object[]> rows = new ArrayList<>();
        Long openDay = plan.openDay;
        long now = System.currentTimeMillis();
        while (!queue.isEmpty() && rows.size() < PAGE_SIZE) {
            Lane current = queue.remove();
            long date = day(current);
            if (plan.serial && openDay != null && openDay != date) {
                if (!rows.isEmpty()) break;
                Progress previous = progress(batch.id);
                if (previous.pending > 0) return;
                if (previous.failed > plan.reviewedFailures) {
                    state(batch.id, "PAUSED");
                    return;
                }
            }
            openDay = date;
            rows.add(new Object[]{current.taskId, current.version, "B" + batch.id, batch.id,
                    current.next, current.priority, now, now, now});
            Lane next = advance(current);
            lanes.put(next.taskId, next);
            if (next.next < next.end) queue.add(next);
        }
        db.batchUpdate("""
                INSERT INTO bdp_offline_task_instance(task_id,version_no,slot,batch_id,biz_time,priority,
                    state,attempt_no,ready_at,created_at,updated_at) VALUES(?,?,?,?,?,?,'WAITING_DEPENDENCY',0,?,?,?)
                """, rows);
        var progressed = new Plan(List.copyOf(lanes.values()), plan.total, plan.serial, openDay,
                plan.reviewedFailures, plan.retryBatch, plan.sourceBatch);
        changed(db.update("UPDATE bdp_offline_backfill_batch SET cursor_no=?,plan=? WHERE id=? AND cursor_no=?",
                batch.cursor + rows.size(), store.json(progressed), batch.id, batch.cursor));
    }

    private static long day(Lane lane) {
        return Instant.ofEpochMilli(lane.next).atZone(ZoneId.of(lane.zone)).toLocalDate().toEpochDay();
    }

    private static Lane advance(Lane lane) {
        long next;
        if (lane.retryTimes.isEmpty()) {
            next = following(expression(lane.cron), ZoneId.of(lane.zone), lane.next);
        } else {
            int index = Collections.binarySearch(lane.retryTimes, lane.next);
            check(index >= 0, "INVALID_RETRY_CURSOR");
            next = index + 1 == lane.retryTimes.size() ? lane.end : lane.retryTimes.get(index + 1);
        }
        return new Lane(lane.taskId, lane.version, lane.priority, lane.cron, lane.zone, next, lane.end, lane.retryTimes, lane.history);
    }

    private void state(long id, String state) {
        changed(db.update("UPDATE bdp_offline_backfill_batch SET state=? WHERE id=?", state, id));
    }

    /** 以單一分頁聚合最近批次，等待數包含游標尚未物化的週期。 */
    @Transactional(readOnly = true)
    public List<Summary> list() {
        long env=access.environment();
        // Match the same 100-batch window, grouping before reading a version. A retry may span many dates.
        Map<Long,Integer> hive=new HashMap<>();
        db.query("""
                SELECT risk.batch_id,risk.n,v.snapshot FROM (
                  SELECT i.batch_id,i.task_id,i.version_no,COUNT(*) AS n
                  FROM (SELECT id FROM bdp_offline_backfill_batch WHERE environment_id=? ORDER BY id DESC LIMIT 100) recent
                  JOIN bdp_offline_task_instance i ON i.batch_id=recent.id
                  JOIN bdp_offline_task t ON t.id=i.task_id AND t.environment_id=?
                  WHERE i.state IN ('FAILED','TIMEOUT') AND %s
                  GROUP BY i.batch_id,i.task_id,i.version_no
                ) risk JOIN bdp_offline_task_version v ON v.task_id=risk.task_id AND v.version_no=risk.version_no
                """.formatted(RunStore.INTERRUPTED),r->{
            if(store.hiveSnapshot(r.getString(3)))hive.merge(r.getLong(1),r.getInt(2),Integer::sum);
        },env,env);
        return db.query("""
                SELECT b.id,b.state,b.created_at,b.plan,
                       COALESCE(p.success_count,0), COALESCE(p.failed_count,0), b.cursor_no,
                       p.retryable,p.partial_count,p.unconfirmed,p.first_biz,p.last_biz,p.retry_tasks
                FROM bdp_offline_backfill_batch b LEFT JOIN (
                    SELECT i.batch_id,
                           SUM(CASE WHEN i.state='SUCCESS' THEN 1 ELSE 0 END) success_count,
                           SUM(CASE WHEN i.state IN ('FAILED','TIMEOUT','KILLED','LOST','SKIPPED') THEN 1 ELSE 0 END) failed_count,
                           SUM(CASE WHEN i.state IN ('FAILED','TIMEOUT') THEN 1 ELSE 0 END) retryable,
                           SUM(CASE WHEN i.state IN ('FAILED','TIMEOUT') AND LEFT(i.reason,22)='SQL_PARTIAL_EXECUTION:' THEN 1 ELSE 0 END) partial_count,
                           SUM(CASE WHEN i.state IN ('FAILED','TIMEOUT') AND i.reason IN
                               ('SQL_CANCEL_UNCONFIRMED','SQL_PARTIAL_EXECUTION:SQL_CANCEL_UNCONFIRMED') THEN 1 ELSE 0 END) unconfirmed,
                           MIN(CASE WHEN i.state IN ('FAILED','TIMEOUT') THEN i.biz_time END) first_biz,
                           MAX(CASE WHEN i.state IN ('FAILED','TIMEOUT') THEN i.biz_time END) last_biz,
                           COUNT(DISTINCT CASE WHEN i.state IN ('FAILED','TIMEOUT') THEN i.task_id END) retry_tasks
                    FROM bdp_offline_task_instance i JOIN bdp_offline_task t ON t.id=i.task_id
                    WHERE i.batch_id IS NOT NULL AND t.environment_id=? GROUP BY i.batch_id
                ) p ON p.batch_id=b.id
                WHERE b.environment_id=? ORDER BY b.id DESC LIMIT 100
                """, (r, i) -> {
            int total = store.decode(r.getString(4), Plan.class).total;
            int success = r.getInt(5);
            int failed = r.getInt(6);
            int remaining = "CANCELLED".equals(r.getString(2)) ? r.getInt(7) : total;
            return new Summary(r.getLong(1), r.getString(2), r.getLong(3), total, success,
                    failed, remaining - success - failed,r.getInt(8),r.getInt(9),r.getInt(10),
                    r.getObject(11,Long.class),r.getObject(12,Long.class),r.getInt(13),hive.getOrDefault(r.getLong(1),0));
        },env,env);
    }

    /** 暫停只停止新增及派發，已執行的嘗試保留真實結果。 */
    @Transactional
    public void pause(long id) {
        Batch batch = lock(access.environment(), id);
        check("ACTIVE".equals(batch.state), "BATCH_NOT_ACTIVE");
        state(id, "PAUSED");
    }

    /** 人工恢復即確認已知歷史失敗，後續日期若再有新失敗仍會再次自動暫停。 */
    @Transactional
    public void resume(long id) {
        Batch batch = lock(access.environment(), id);
        check("PAUSED".equals(batch.state), "BATCH_NOT_PAUSED");
        Plan plan = batch.plan;
        var updated = new Plan(plan.lanes, plan.total, plan.serial, plan.openDay, progress(id).failed, plan.retryBatch, plan.sourceBatch);
        changed(db.update("UPDATE bdp_offline_backfill_batch SET plan=?,state='ACTIVE' WHERE id=?", store.json(updated), id));
    }

    /** 取消時一併阻止未派發列。已派發工作由原 Worker 確認終止，禁止提前偽造 KILLED。 */
    @Transactional
    public void cancel(long id) {
        Batch batch = lock(access.environment(), id);
        check("PAUSED".equals(batch.state) || "ACTIVE".equals(batch.state), "BATCH_FINISHED");
        state(id, "CANCELLED");
        db.update("""
                UPDATE bdp_offline_task_instance SET state=CASE
                    WHEN state IN ('RUNNING','DISPATCHED') THEN 'CANCEL_REQUESTED' ELSE 'KILLED' END,
                    updated_at=? WHERE batch_id=?
                    AND state IN ('WAITING_DEPENDENCY','QUEUED','RETRY_WAIT','RUNNING','DISPATCHED')
                    AND task_id IN (SELECT id FROM bdp_offline_task WHERE environment_id=?)
                """, System.currentTimeMillis(), id, batch.env);
    }

    /**
     * 僅為已失敗或逾時的週期建立新批次，原終態、嘗試與日誌完全保留。
     * 未知結果 LOST 需先人工對帳，不能因批量操作而重複寫入。
     * @return 新批次識別，重複提交時回傳既有重試批次識別
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public long retry(long id) {
        return retry(id,null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public long retry(long id,Integer expected) {
        access.require("scheduler:instance:rerun");
        long env = access.environment();
        store.lock(env);
        Batch batch = lock(env, id);
        Plan plan = batch.plan;
        if (plan.retryBatch != null) return plan.retryBatch;
        check("DONE".equals(batch.state) || "PAUSED".equals(batch.state), "BATCH_NOT_FINISHED");
        if (plan.lanes.size() > 1) access.require("scheduler:instance:cascade");
        Map<Long,List<Long>> failures = new HashMap<>();
        db.query("""
                SELECT i.task_id,i.biz_time FROM bdp_offline_task_instance i
                JOIN bdp_offline_task t ON i.task_id=t.id
                WHERE i.batch_id=? AND t.environment_id=? AND i.state IN ('FAILED','TIMEOUT')
                ORDER BY i.task_id,i.biz_time
                """, (org.springframework.jdbc.core.RowCallbackHandler) r ->
                        failures.computeIfAbsent(r.getLong(1), key -> new ArrayList<>()).add(r.getLong(2)), id, env);
        check(!failures.isEmpty(), "NO_FAILED_INSTANCES");
        List<Lane> lanes = new ArrayList<>();
        int total = 0;
        for (Lane lane : plan.lanes) {
            List<Long> times = failures.get(lane.taskId);
            if (times == null) continue;
            store.task(env, lane.taskId);
            Draft draft = dependencies.calendar(env, lane.taskId, lane.version);
            checkShell(draft);
            History history = history(plan, lane, DependencyVersions.parents(lane.taskId, draft));
            lanes.add(new Lane(lane.taskId, lane.version, lane.priority, lane.cron, lane.zone,
                    times.get(0), lane.end, times, history));
            total += times.size();
        }
        // 終態不可改寫。暫停時仍可能有工作結束，不可悄悄增加確認範圍。
        if (expected!=null && total!=expected)
            throw new BdpException("BATCH_PREVIEW_CHANGED","失敗範圍已變更，請重新核對",409);
        Plan retryPlan = new Plan(lanes, total, plan.serial, null, 0, null, id);
        checkOverlap(env,retryPlan);
        long retry = insertPlan(env,retryPlan,batch.parallel);
        Plan updated = new Plan(plan.lanes, plan.total, plan.serial, plan.openDay, plan.reviewedFailures, retry, plan.sourceBatch);
        changed(db.update("UPDATE bdp_offline_backfill_batch SET plan=? WHERE id=?", store.json(updated), id));
        return retry;
    }
}
