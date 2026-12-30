# 從第一句完成到第二次派發

[驗收程式](ReplayBoundaryTest.java) 在獨立副本使用 V6 建表腳本與 H2。每案建立一個可重試一次、已宣告冪等的發佈快照，使用實際 SlotPlanner、DispatchLedger、RunStore。Worker 回應為合成資料，格式依據 [Spark 實測](../lab-hs36/R39.md)。另見 [Doris 實測](../lab-olap36/R40.md)。

第一個日誌片段交代第一句完成，`hasMore=true` 時斷言派發未進終態。最後一頁才給失敗或取消證據。記錄實例狀態後，推進至重試窗外再執行 release 和 claim。比對實際嘗試次數與未完成的派發筆數。此測試刻意不連外部資料庫，不實際執行 INSERT。

## 重現

在乾淨的臨時專案副本把此檔複製至 `platform-offline-scheduler/src/test/java/com/bdp/offline/`。以 Java 17 在根目錄執行，使用已有專案依賴的 Maven 倉庫。清除父環境的 BDP、Spring 測試設定，使用本地 H2。第 40 輪基準為 `1f591c1`。

```sh
mvn -o -pl platform-offline-scheduler -am test -Dtest=ReplayBoundaryTest -Dsurefire.failIfNoSpecifiedTests=false
```

## 結果

第 40 輪原有 122 項測試全部通過。新增的 8 案有 4 案失敗，均觀察到 RETRY_WAIT 並產生不同嘗試編號。這是「有機會重寫」的調度證據，實際重複提交由 Spark 的隔離讀回驗證。

第 41 輪 `300f71c` 的調度模組 128 項與此處相同 8 案均通過，零失敗、零跳過。以下為兩輪通過重試時間後的嘗試編號。單句對照沒有第一個完成片段。確認表示同次派發依序記錄 QUERY_CANCELLED、SQL_CANCEL_CONFIRMED，不能藉此推斷已回滾。

| 來源 | 第一句完成紀錄 | 最終回報 | 第 40 輪 | 第 41 輪 |
|---|---|---|---|---|
| Doris | 1 | 逾時且確認中斷 | 2 | 1 |
| Doris | 1 | 一般失敗 | 2 | 1 |
| Hive | 0 | 逾時且確認中斷 | 2 | 1 |
| Hive | 0 | 一般失敗 | 2 | 1 |
| Doris | 1 | 逾時未確認 | 1 | 1 |
| Hive | 0 | 舊 Worker 只回逾時 | 1 | 1 |
| Hive | 無 | 逾時且確認中斷 | 2 | 2 |
| Doris | 無 | 一般失敗 | 2 | 2 |

前六項最新原因均以 `SQL_PARTIAL_EXECUTION` 起始。末兩項保留原來的冪等重試設定。保護依賴同次嘗試中已持久化的完成事件。若引擎已提交而未能傳回記錄，仍需依賴目標表的冪等寫入和業務核帳。這些案例沒有證明所有作業都只寫入一次。
