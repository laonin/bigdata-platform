package com.bdp.offline;

/**
 * 外部來源就緒探針。Spring 單例必須可並行呼叫，限查本地中繼資料，
 * 不能在持有 Leader 鎖時等待外部網路；外部狀態應先由授權通道同步。
 */
@FunctionalInterface
public interface BaseTableProbe {
    /**
     * @param env 已驗證的環境識別
     * @param taskId 消費任務識別
     * @param version 已發佈版本
     * @param bizTime 目標週期 UTC 毫秒
     * @return 未設條件或所有已設條件滿足時為真，狀態未明不得放行
     */
    boolean ready(long env, long taskId, int version, long bizTime);
}
