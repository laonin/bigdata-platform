# 離線調度與授權設計

## Context

基準 5414a657975f1f1fc0968699ab3276f7e44ec1e5。既有 Flyway V4、Hibernate validate、MySQL 8 與 H2 MySQL 模式需共存。沿用 EnvironmentContextResolver、ApiResponse、叢集實體識別、AuditFilter、SessionEpochValidationFilter 和現有 Python 服務。原樹調研文件唯讀，排除 Flink、特徵輸出與累計器 SPI 及並行變更。

## Goals / Non-Goals

調度以持久狀態恢復，執行僅在 Worker。引用資料源識別碼，禁止快照攜帶憑證。外部資料庫寫入不承諾跨系統恰好一次，禁止在結果不明時盲目重放。

## Decisions

### 分層與呼叫

```mermaid
flowchart LR
 UI[四語工作台] --> API[Session 與環境鑑權]
 API --> Master[任務與調度]
 Master --> DB[(MySQL)]
 Master -->|mTLS 與 HMAC| Worker[既有 Python 服務]
 Worker --> SQL[資料庫]
 Worker --> Process[隔離作業]
```

```mermaid
graph TD
 server[platform-server] --> scheduler[platform-offline-scheduler]
 scheduler --> cluster[platform-cluster]
 cluster --> common[platform-common]
 server --> datasource[platform-datasource]
 datasource --> cluster
 server --> feature[platform-feature-center]
 feature --> datasource
```

以 JDBC 短交易處理條件更新與鎖，避免共享 JPA 實體生命週期。複用 JSQLParser 4.9 限制依賴，Hive 僅在 Worker 使用 PyHive。執行器按類型註冊，驗證、準備、執行、取消、清理必須成對管理，未註冊類型拒絕。

```mermaid
sequenceDiagram
 participant M as Master
 participant D as 元數據
 participant W as Worker
 M->>D: 鎖租約並檢查世代，提交實例與嘗試
 M->>W: 帶唯一派發碼提交
 W-->>M: 受理或回傳既有狀態
 loop 直到終態
 M->>W: 狀態與序號之後的日誌
 W-->>M: 心跳、摘要、脫敏片段
 M->>D: 核對世代及嘗試，條件更新
 end
```

```mermaid
stateDiagram-v2
 [*] --> WAITING_DEPENDENCY
 WAITING_DEPENDENCY --> QUEUED
 WAITING_DEPENDENCY --> SKIPPED
 QUEUED --> DISPATCHED
 DISPATCHED --> RUNNING
 RUNNING --> SUCCESS
 RUNNING --> FAILED
 RUNNING --> TIMEOUT
 RUNNING --> LOST
 RUNNING --> RETRY_WAIT
 RETRY_WAIT --> QUEUED
 RUNNING --> CANCEL_REQUESTED
 CANCEL_REQUESTED --> KILLED
```

### 資料與交易

```mermaid
erDiagram
 ENVIRONMENT ||--o{ TASK : 隔離
 TASK ||--o{ VERSION : 快照
 VERSION ||--o{ LINEAGE : 讀寫
 VERSION ||--o{ DEPENDENCY : 上游
 TASK ||--o{ INSTANCE : 週期
 BATCH o|--o{ INSTANCE : 補算
 INSTANCE ||--o{ ATTEMPT : 派發
 ATTEMPT ||--o{ LOG : 序號
 USER ||--o{ USER_ROLE : 環境
 ROLE ||--o{ USER_ROLE : 授權
 ROLE ||--o{ ROLE_PERMISSION : 選取
 PERMISSION ||--o{ ROLE_PERMISSION : 權限
```

bdp_offline_task 以環境及編碼唯一、修訂號防覆寫。version 只新增，任務及版本號唯一，含排程、腳本、參數、依賴與摘要。刪除採停用留存。instance 以任務、來源批次及 UTC 週期唯一，試跑獨立。attempt 派發碼與 log 的嘗試加序號分別唯一。以狀態與到期時間索引分批掃描，限制每輪物化量，補算保留正式容量。分頁歸檔已終結批次，先日誌後嘗試，保留仍被引用版本。

以資料庫時間更新 bdp_scheduler_leader_lock，過期接管遞增世代，續租保持世代。每次寫入交易鎖同列核對持有人、期限及世代。網路呼叫在交易外，接管查原 Worker，逾期未知標 LOST。固定或有上限指數退避僅用於明確可重試且冪等的失敗。時間以排定時刻轉任務時區計算，停機錯過週期逐輪追補。批次鎖內重算名額，閉包去重。

### 血緣與依賴

```mermaid
flowchart LR
 Script[腳本] --> Lex[引號註解及模板分詞]
 Lex --> AST[方言正規化與語法樹]
 AST --> Scope[CTE 作用域及有序產消]
 AST -->|不支援| Warn[詞法降級及人工確認]
 Scope --> FQN[環境與實體座標雜湊]
 FQN --> Candidates[現行版本生產者]
 Candidates --> Merge[人工優先及差異預覽]
 Merge --> Lock[鎖環境後重讀依賴]
 Lock --> DFS[同週期環路檢查]
 DFS -->|合法| Save[提交快照]
 DFS -->|閉環| Reject[回滾及路徑]
```

環境、集群、庫、表去引號後以明確邊界序列化並計算 SHA-256，未知座標不猜測。依雜湊索引查候選再比全文。跨週期邊只接受負偏移，等待對應歷史成功。外部基表就緒由探針提供，特徵關聯透過資料源與目標表讀取，避免依賴 Flink。

### 跨週期排程版本（R138）

週期實例、下一次觸發游標及 V7 的上游版本綁定同交易寫入。每個跨任務負偏移上游只記一筆，由不可變的上下游版本、實例業務時間和邊偏移決定 T-n。歷史自依賴沿用本任務版本，偏移零仍取相同業務時間。既有排隊及同一實例的自動重試不重新選依賴。

補算在計畫中逐任務保存排序後的上游版本，和日期、策略一同計算指紋。確認後不因分頁推進而改寫版本。失敗重試沿來源批次尋找未重建的成功列。單筆重跑保留原實例版本，歷史時刻早於該單筆的範圍，沿原批次查找，不改當期邊規則。

V7 只新增表，不依發佈時間或系統時鐘推測舊綁定。缺綁定、缺快照或同槽版本不符時，等待中的實例以 SKIPPED 和 UPSTREAM_PLAN_UNVERIFIED 結束，人工核對後另做補算預覽。未升級的排程節點不能與新版混用，否則舊節點仍可能照最新排程放行。

### 授權與契約

```mermaid
flowchart LR
 Session --> Epoch[帳戶狀態及會話世代]
 Epoch --> Env[解析有效環境與資源]
 Env --> Union[啟用角色 ALL 聯集指定環境]
 Union --> Policy{明確授權}
 Policy -->|是| Handler[業務及審計]
 Policy -->|否| Deny[拒絕並審計]
```

權限每次查主庫，避免跨節點快取失效延遲。政策修改先鎖共用版本列，更新後重算最後全局超管及操作者治理能力，不符合整筆回滾。角色繫結與會話失效獨立。拒絕及失敗由請求審計，差異只留非敏感識別碼。管理權只採 ALL。前端切環境清空敏感狀態，忽略舊請求並重讀權限。

API 以 /api/v1 為根，沿用 X-BDP-Environment、CSRF 及 ApiResponse。GET auth/me 返回當前環境權限。rbac 提供矩陣、預覽、角色及繫結變更，寫入帶政策版本。offline-tasks 提供清單、草稿、分析、發佈、版本、實例、日誌、批次預覽與控制。未登入 401、無權 403、版本或環路衝突 409。高風險操作需預覽後確認並重新驗證範圍。

## Risks / Trade-offs

環境鎖會串行化發佈，將解析移到鎖外並以修訂號複核。禁用任意腳本預設通路，需作業系統或容器隔離、最小出網、資源上限與獨立身份。MySQL 配置、預檢、執行三階段核對實體身份、帳戶與限定庫，無法證明隔離立即拒絕。

## Migration Plan

備份 V4 並記錄角色人數，停寫後增量升級，核對 ADMIN、OPERATOR、VIEWER 映射和有效超管。先測試環境灰度，先部署 Worker 再啟調度，避免新舊授權節點混用。回滾先停止派發、對帳及排空，凍結授權修改，確認舊角色不會恢復已撤權能力後切回舊版，保留新增表。必要時離線還原一致備份並核對外部寫入。

## R230–R233 交錯發佈 `READ_COMMITTED` 驗環、mTLS Worker 併發韌性、品質簽章告警與 4 小時長測簽核

- **`READ_COMMITTED` 交錯發佈驗環與 `T-1` 歷史自依賴（`#38`）**：`TaskService` 寫入與發佈強制採用 `Isolation.READ_COMMITTED` 搭配環境鎖重讀最新已發佈依賴邊，消除 MySQL 預設 `REPEATABLE_READ` 快照下雙帳號交錯發佈 `A -> B` 與 `B -> A` 漏檢風險，精確攔截為 `409 DAG_CYCLE_DETECTED` 並回傳完整閉環任務鏈；`T-1` 自依賴提供首期基線補算起點驗證。
- **Worker 多執行緒 mTLS、存發解耦對帳與外部品質告警（`#52`）**：`worker_server.py` 升級為 `ThreadingHTTPServer` 消除單執行緒慢 TLS 握手導致的併發發佈 `503`；控制面補齊 `publish-reconcile` 冪等對帳端點；`QualityAlertDispatcher` 於 `RETURNED_BLOCK` 阻擋下游時執行 SSRF 位址檢核並附帶 `HMAC-SHA256` 簽章投遞外部 Webhook。
- **連續 4 小時隔離穩定性長測簽核（`soak-233`）**：同一候選產物在獨立回環埠、雙臨時 TLS MySQL 9.7.1 與 mTLS Worker 環境連續執行 240 分鐘（48 個 5 分鐘週期 × 3 條 DAG 任務），達成 `241/241` 分鐘健康 `UP`、`1,441` 次 10 秒級觀測無抖動超標、`144/144` 次派發一次 `SUCCESS`、`240` 列結果全吻合、`maxFinishMs = 16,967ms`、`privateMiB` 穩定於 `724.2–760.4 MiB`、`issues = []`。外部真實分散式叢集項 `9.4` 維持誠實開放。
