# 離線調度架構

離線調度是 BDP 公共模組。瀏覽器編輯草稿，控制面管理發佈、依賴及執行狀態，資料處理只在指定 Worker 執行。實時特徵回補與離線任務共用服務身份及連線設定，兩者各有獨立 API 和狀態。

```mermaid
flowchart LR
  UI[platform-ui] -->|Session、CSRF、環境| Server[platform-server]
  Server --> Tasks[platform-offline-scheduler]
  Tasks --> Catalog[來源座標與環境]
  Tasks --> DB[(MySQL 中繼資料)]
  Tasks -->|WorkerGateway| Bridge[OfflineWorkerConfiguration]
  Bridge -->|mTLS + HMAC| Worker[offline-backfill-runner]
  Worker --> Local[(本機 SQLite 派發記錄)]
  Worker --> SQL[隔離 SQL 進程]
  Worker --> Script[受限 Podman 作業]
  SQL --> Engines[Doris / StarRocks / Hive / MySQL]
```

## 模組與呼叫鏈

| 入口 | 責任與邊界 |
| --- | --- |
| `platform-ui/src/pages/offline` | `OfflinePage` 按權限載入工作台與運維，`useOffline` 協調重新整理，`api/offline.ts` 透過既有 API 客戶端送出請求 |
| `TaskController → TaskService → TaskStore` | 檢查環境、資料源、修訂號與腳本，處理目錄、草稿、發佈及試跑。來源密碼不寫入版本 |
| `TaskGraph → SqlLineage → Dag` | 在控制面靜態解析，先查實體表雜湊再比對完整座標，保護人工決策，在保存與發佈時分別核對草稿圖與正式圖 |
| `LineageController → TableReadiness / FeatureLineage` | 按版本保存基表就緒條件，透過既有資料源、特徵及作業表建立唯讀關聯。無需改動 Flink 執行程式 |
| `SchedulerMaster → LeaderLease → SlotPlanner / BatchService` | 競爭資料庫租約、補齊排程、分頁建立補算實例，核對當期及歷史依賴 |
| `DispatchLedger → RunStore` | 核對容量、狀態與嘗試世代，建立派發意圖，保存片段與終態，避免舊回應覆寫新嘗試 |
| `WorkerGateway → OfflineWorkerConfiguration` | 由 server 注入通道，使用既有回補客戶端的 TLS 與簽章能力。沒有可用的身分設定時拒絕呼叫 |
| `worker_server.py → offline_dispatch.py → offline_executor.py` | 驗證請求、防重播、持久化派發、建立執行器。SQL 及腳本隔離分別由 `offline_sql.py`、`offline_process.py` 處理 |

調度模組依賴 `platform-cluster` 與其公共底座。它宣告 `OfflineAccess` 和 `WorkerGateway` 介面，由 server 整合登入身份與實際傳輸。Hive 用戶端與作業系統資源控制均留在 Python 端。資料源座標目前使用兩端明確登記的設定，與平台資料源管理頁的紀錄分開管理。

## 一次執行如何完成

```mermaid
sequenceDiagram
  participant U as 開發者
  participant M as 控制面
  participant D as MySQL
  participant W as 固定 Worker
  U->>M: 發佈指定 revision
  M->>W: SQL 來源預檢
  M->>D: 鎖環境、核對版本與圖、提交快照
  M->>D: 競爭或續租並取得 epoch
  M->>D: 建立週期、檢查依賴與水位
  M->>W: heartbeat
  M->>D: 配額與 CAS，提交 DISPATCHED 和 dispatchId
  M->>W: submit 同一派發碼
  W->>W: 去重、驗證來源、建立隔離作業
  loop 尚未終結
    M->>W: status 或 cancel，附已提交序號
    W-->>M: 狀態、日誌片段、hasMore
    M->>D: 重新鎖租約，核對嘗試與派發碼，更新片段
  end
  M->>D: 提交終態或可重試失敗
```

- **發佈一致性**　網路預檢與短交易分離。寫入前核對環境、草稿修訂與同週期拓撲，發佈版號只增不改。跨週期邊不進入當期環檢測。
- **時鐘**　租約以資料庫時間為準。實例的業務時間取自排定觸發點，建立時間、派發時間與最後更新時間另外記錄。時間戳使用 UTC 毫秒，表達式按任務時區推進。停機後保留的過期游標逐輪追補，主動恢復暫停的排程則從未來觸發點開始。
- **圍欄**　`tryAcquire()` 鎖單列，未過期且屬於本節點時續租。到期後即使原節點重新取得也會增加世代。`require(epoch)` 在每筆 Master 寫入交易前後核對，錯誤即回滾。網路請求在交易外，因此必須同時依靠派發碼去重。
- **接管**　未確認受理前以相同 `dispatchId` 重送，已運行時只查狀態。收到的 Worker ID、派發碼、實例狀態和嘗試編號必須一致。簽名 nonce 每次更新，不能重用整個已簽名的 HTTP 請求。
- **外部副作用**　MySQL 中繼資料交易與執行引擎的寫入不共享交易。逾時、斷線或控制面已回滾都不能證明外部未寫入。業務需自行提供分區覆寫、唯一業務鍵或其他冪等措施。

## 資料模型及查詢

V5 建立授權資料，V6 新增下列十一張表。前九張使用 `bdp_offline_` 前綴，後兩張使用 `bdp_scheduler_` 前綴。

| 表 | 讀寫方式 |
| --- | --- |
| `task_folder` | 同一環境與父目錄內名稱唯一，根目錄 ID 為 0 |
| `task` | 環境與任務編碼唯一，保存草稿、修訂、現行版號及下一次觸發。以狀態和時間索引找待觸發任務 |
| `task_version` | 主鍵為任務與版號，保存快照、內容摘要、發佈者與時間 |
| `task_dependency` | 任務、版本、上游與相對週期唯一。版本 0 為草稿，反向索引支援依上游找下游 |
| `task_lineage` | 每個版本的 INPUT、OUTPUT 與完整 FQN。以雜湊加方向查候選 |
| `backfill_batch` | 保存凍結計畫、進度游標、狀態及最大並行數。明細直接使用實例表 |
| `task_instance` | 任務、槽位、業務時刻唯一。正式為 CRON，試跑為 T 加隨機識別，補算為 B 加批次 ID。另有等待佇列及批次狀態索引 |
| `task_attempt` | 派發碼為主鍵，實例及嘗試編號唯一。保留 Worker、派發、心跳、結束及摘要 |
| `task_log` | 派發碼與序號組成主鍵，按序號增量讀取，重複片段不重複入庫 |
| `leader_lock` | 目前單一分區，固定 ID 1。記錄持有人、世代及毫秒精度的到期時間 |
| `worker` | 以節點 ID 記錄最近成功心跳與容量，不保存節點憑證 |

沒有環境欄位的版本、依賴與實例應沿任務主鍵驗證所屬環境。就緒水位使用現有 `bdp_system_state` 的版本專屬鍵，授權與操作記錄沿用 `bdp_audit_log`。

## 狀態、容量及限制

`WAITING_DEPENDENCY → QUEUED → DISPATCHED → RUNNING → SUCCESS` 為一般路徑。短作業可以在首輪查詢已完成。上游終態異常可導致 SKIPPED。可重試失敗先進 RETRY_WAIT，到期後回到 QUEUED，再派發時增加嘗試編號。取消未派發實例直接標記 KILLED，已派發則走 CANCEL_REQUESTED，與完成競爭時以有效回應核對。SUCCESS、FAILED、TIMEOUT、LOST、KILLED、SKIPPED 均為終態，人工重跑另建實例。

每輪目前最多掃描 100 個到期任務、100 個依賴或退避等待實例、256 個待派發候選及 128 個未結案嘗試。補算每輪最多八批、每批 128 筆。可用容量取控制面與 Worker 較小值，再受任務及批次限制。非補算優先；容量大於一時補算為正式工作保留一席。這些為掃描上限，並非吞吐保證。流量高時應觀察排程落後時間、最老等待時間及 Worker 回應時間。

目前控制面以固定 Worker 端點查詢狀態，沒有跨節點自動轉移未完成的腳本。長歷史日誌的控制面歸檔需另行規劃。圖形概覽取已載入資料，不可視為全庫報表。參閱[表級血緣與決策](sql-lineage-design.md)、[Worker 契約](worker-executor-development-guide.md)、[維運排錯](offline-scheduler-troubleshooting.md)。
