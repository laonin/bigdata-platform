# 離線開發、血緣與環境授權

## Why

同步特徵回補無法管理跨任務依賴與歷史版本，既有單一角色無法表達開發可寫而正式環境唯讀。擴展腳本執行前須建立環境邊界。

## What Changes

- 建立公共調度、版本化開發及補數據運維，透過 SQL 血緣預覽減少人工掛載錯誤。
- 擴充隔離 Worker 支援 Doris、StarRocks、Hive、MySQL、Python，Shell 預設關閉。Spark、Flink Batch 僅保留擴展點。
- 讓管理員按環境指派角色，統一管理菜單、頁籤、按鈕與 API。不變更 Flink 核心，不操作生產資料。

## Capabilities

### New Capabilities

- `offline-task-scheduler` — 任務快照、依賴圖、租約及隔離執行
- `fine-grained-rbac` — 多角色授權、即時撤權、防自鎖及審計

### Modified Capabilities

主規格庫尚無已歸檔能力。

## Impact

涉及 platform-server、環境與資料源介面、platform-offline-scheduler、offline-backfill-runner 及 platform-ui。保留舊登入、工作負載身份與回補協定。驗收以 V4 升級、跨環境拒絕、管理員保護、併發接管與防雙寫、三十組以上血緣、隔離執行和四語雙主題四尺寸瀏覽器測試為準。真實集群另列驗證。
