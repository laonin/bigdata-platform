package com.bdp.offline;

import com.bdp.offline.engine.InstanceState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static com.bdp.offline.RunStore.Run;

/** 只從已提交的狀態轉移產生時序紀錄。以實例串聯重試，派發碼對應 Worker 的唯一請求。 */
final class RunTelemetry {
    private static final Logger LOG = LoggerFactory.getLogger(RunTelemetry.class);
    private RunTelemetry() {}

    /** 等待期從進入當前狀態起算。跨主機時間若略有偏差，不產生負的等待時間。 */
    static void waiting(Run run, InstanceState target, long now) {
        if (run.state()!=InstanceState.WAITING_DEPENDENCY && run.state()!=InstanceState.QUEUED
                && run.state()!=InstanceState.RETRY_WAIT) return;
        long wait = Math.max(0, now-run.updatedAt());
        Long delay = "CRON".equals(run.slot()) ? Math.max(0,run.createdAt()-run.bizTime()) : null;
        committed(() -> LOG.info("offline.wait traceId=run-{} env={} task={} version={} from={} to={} waitMs={} scheduleLagMs={}",
                run.id(),run.environmentId(),run.taskId(),run.versionNo(),run.state(),target,wait,delay));
    }

    /** 派發與結案共用同一組關聯欄位。只記錄受限的節點代碼和狀態，不記錄腳本、參數或原始錯誤。 */
    static void attempt(Run run, int number, String dispatch, String worker, InstanceState state, long elapsed) {
        String node = worker!=null && worker.matches("[a-zA-Z0-9_.-]{1,128}") ? worker : "unknown";
        committed(() -> LOG.info("offline.attempt traceId=run-{} env={} task={} version={} attempt={} dispatch={} worker={} state={} elapsedMs={}",
                run.id(),run.environmentId(),run.taskId(),run.versionNo(),number,dispatch,node,state,Math.max(0,elapsed)));
    }

    static void quality(Run run, OutputStats stats) {
        quality(run, stats, null);
    }

    static void quality(Run run, OutputStats stats, QualityAlertDispatcher dispatcher) {
        if (stats==null || stats.rule()==null || "PASS".equals(stats.outcome())) return;
        committed(() -> {
            LOG.warn("offline.quality traceId=run-{} env={} task={} version={} rule={} outcome={}",
                    run.id(),run.environmentId(),run.taskId(),run.versionNo(),stats.rule(),stats.outcome());
            if (dispatcher != null && dispatcher.isEnabled()) {
                dispatcher.dispatch(run, stats);
            }
        });
    }

    // 接管或樂觀更新失敗時交易會回滾，不能把未提交的派發或完成計入運維統計。
    private static void committed(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { action.run(); }
        });
    }
}
