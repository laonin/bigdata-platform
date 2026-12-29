package com.bdp.offline.engine;

import java.time.Duration;

/**
 * 一個實例的狀態。SUCCESS、FAILED、KILLED、SKIPPED、TIMEOUT、LOST 為不可改寫終態。
 * 重跑須建立新實例；自動重試在進入終態前轉 RETRY_WAIT，保留舊嘗試與失敗原因。
 */
public enum InstanceState {
    WAITING_DEPENDENCY, QUEUED, DISPATCHED, RUNNING, RETRY_WAIT, CANCEL_REQUESTED,
    SUCCESS, FAILED, KILLED, SKIPPED, TIMEOUT, LOST;

    private static final long MAX_BACKOFF_MS = Duration.ofDays(1).toMillis();

    /**
     * 判斷單一步驟是否可提交。儲存層仍須以實例主鍵、舊狀態及嘗試編號做條件更新。
     * @param target 期望狀態，重複回報不算新轉移
     * @return 允許轉移時為真。結果不明或有非冪等副作用時，呼叫端不得選擇自動重試
     */
    public boolean allows(InstanceState target) {
        if (target == null || this == target) return false;
        return switch (this) {
            case WAITING_DEPENDENCY -> target == QUEUED || target == SKIPPED || target == KILLED || target == FAILED;
            case QUEUED -> target == DISPATCHED || target == KILLED || target == FAILED || target == SKIPPED;
            case RETRY_WAIT -> target == QUEUED || target == KILLED;
            // 快速作業可能在第一次狀態輪詢前完成，不能強制先觀測到 RUNNING。
            case DISPATCHED, RUNNING -> target == RUNNING || target == CANCEL_REQUESTED || target == SUCCESS
                    || target == FAILED || target == TIMEOUT || target == LOST || target == RETRY_WAIT || target == KILLED;
            // 取消與完成可能交錯。保留 Worker 已確認的真實結果，禁止重新排隊。
            case CANCEL_REQUESTED -> target == KILLED || target == SUCCESS || target == FAILED
                    || target == TIMEOUT || target == LOST;
            case SUCCESS, FAILED, KILLED, SKIPPED, TIMEOUT, LOST -> false;
        };
    }

    /**
     * 計算可重試失敗後的等待時間。先限制倍增次數，避免大嘗試編號造成位移回捲或乘積溢位。
     * @param seconds 基礎間隔秒數，零代表可立即再排隊
     * @param exponential 指數退避為真，固定間隔為假
     * @param attemptNo 剛失敗的嘗試編號，從一開始
     * @return 延遲毫秒數，上限一天
     * @throws IllegalArgumentException 間隔為負或編號非正
     */
    public static long retryDelay(int seconds, boolean exponential, int attemptNo) {
        if (seconds < 0 || attemptNo < 1) throw new IllegalArgumentException("重試間隔或嘗試編號無效");
        long delay = Math.min(MAX_BACKOFF_MS, Duration.ofSeconds(seconds).toMillis());
        if (exponential && delay > 0) {
            for (int i = 1; i < attemptNo && delay < MAX_BACKOFF_MS; i++) {
                delay = Math.min(MAX_BACKOFF_MS, delay * 2);
            }
        }
        return delay;
    }
}
