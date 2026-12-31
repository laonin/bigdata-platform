# R150 · D49 重複停止

基線 0686ff9，使用獨立 D 組 Acceptance79TrafficTest 的 repeatSingleKillStillNeedsWorkerReceipt 重現。合成 H2 真交易和派發帳，無真 Worker 或引擎。輸出見 [停止對照](stop.txt)。

- 未收回執前，第二次停止原先將請求變為 KILLED，放行同批同時刻申請，未完成嘗試由 1 變 2，對帳只剩後一派發。
- 修改後在既有交易內依環境與實例加行鎖。取消中重按不寫狀態、不改時間、保留同一 dispatchId 和 Worker。再次申請仍為 BATCH_OVERLAP。已終態重按仍由原狀態機拒絕。
- 新增 CancellationReceiptTest 覆蓋派發後與執行中重按、重建帳本、跨環境拒絕、四種終態回執、晚到的矛盾回覆。完成時間只有第一次有效回執寫入。等待確認不承諾外部資源已釋放。
- 首輪 51/51，含原始 QA 1、新增 5、SchedulerTest 28、BatchTest 17。倉庫內可用 `mvn -o -pl platform-offline-scheduler -am "-Dtest=CancellationReceiptTest,SchedulerTest,BatchTest" -Dsurefire.failIfNoSpecifiedTests=false test` 重跑 50 項。未接 MySQL、真 Worker、網路，未測實體多主並發。