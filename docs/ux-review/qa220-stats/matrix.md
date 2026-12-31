# QA220 #52 排程單句統計及明選品質規則

基於 b60d9a3，與同父提交的 Worker bcac433 配套。全程 H2 模擬回執及回環攔截，沒有執行實際業務 SQL 或接入 Worker。

| 範圍 | 結果 |
| --- | --- |
| 舊回覆、缺欄、整數範圍 | 歷史 affectedRows=0 仍標示可能為預設，沒有值不再轉成零。排除負數、小數、布林、字串、溢位、版本不符及互相矛盾的查詢與異動數。API 以十進位字串表示 64 位計數。 |
| H2 排程 | 17 組各 6 個依賴。未設定時，查詢 0 / 2、DML 0、無結果集、未知及舊 Worker 全部 6 個下游照常入列。明選告警時 6 個照常入列。明選阻擋時僅指定計數為零或無法核對才 SKIPPED，原因 UPSTREAM_QUALITY，正數仍放行。所有上游均 SUCCESS 一次，重收終態不重複告警。使用已發版本，試跑不套用，驗證修改草稿、重建 SlotPlanner 與日誌提交後時點。 |
| 介面 | 重啟靜態回環站 60041，繁簡英日 × 375/1366 × 有/無日誌權限共 16 組。每組 8 個摘要、3 個明細，包含真零、兩筆、未提供計數、無結果集、跳過與長整數。另於繁中兩尺寸逐項切換 4 規則再關閉。無寫入、無頁面錯誤，站點已關。 |
| 測試 | Maven 131 項通過，前端建置與 238 項單測通過。 |

## 重跑

`mvn.cmd -o -pl platform-offline-scheduler -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=OutputStatsTest,SchedulerTest,CancellationReceiptTest,LostReconciliationTest,TaskServiceTest,SlotDependenciesTest,BatchTest,DispatchBoundaryTest,EditorRunTest test`。在 platform-ui 執行 `npm run build`、`node --test --test-concurrency=1 tests/*.test.mjs` 和 `node tests/output-stats-qa220.browser.mjs after --ephemeral`，Playwright 使用本機安裝。

## 上下游與回退

- 新 Worker 成功時可選 stats v1。PRESENT 表示結果集，NONE 表示無結果集，UNKNOWN 表示無法證實。只有收到可信整數才可判定數值。控制面以有界 ROWS1 字串保存於既有實例 reason 和嘗試 summary，並由 API 暴露 rowStats。沒有主庫遷移，不保存行內容，不回填歷史。
- 任務快照的 qualityRule 預設省略。只對發佈後的明選任務檢查指定計數至少為一。查詢及異動分別核對，不以另一計數替代。缺證據包含多句、舊 Worker 及不相符的結果種類，會依明選規則告警或阻擋。告警為實例標示和提交後的 offline.quality 日誌，沒有外部通知。已發生的上游寫入不會回滾。補算及歷史重試仍受原版本與人工確認約束。
- 須先升級全部控制面讀者及調度節點，確認 Worker 能提供計數，再開放設定。異版節點不能保證理解新規則。回退先凍結受影響的排程、補算與待放行依賴，保留快照及統計，經處理或排空後才回退不識別該欄位的節點。Worker SQLite 的可空欄位保留，見 qa220-stats-worker。未驗混合節點、正式資料庫、真引擎及外部通知。
