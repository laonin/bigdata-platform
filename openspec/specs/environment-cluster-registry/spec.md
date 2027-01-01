# environment-cluster-registry Specification

## Purpose

建立多環境上下文強制隔離、多叢集註冊中心、實體叢集識別啟用閘門、跨環境儲存座標原子換鎖與無碰撞歷史資料庫升級維護閘門。

## Requirements

### Requirement: 統一環境上下文契約與環境級複合唯一索引
系統 SHALL 以 `X-BDP-Environment: <envCode>` 作為權威環境標頭：`GET` 另接受 `?environment=`（不一致回 HTTP 400，皆缺取唯一預設環境）；除 `/api/v1/auth/**`、`/api/v1/environments/**`、`/api/v1/cluster-plugins`、`/api/v1/internal/**` 外，所有變更請求 MUST 攜帶 `X-BDP-Environment`（缺失或與 body 不一致回 HTTP 400），並驗證所有關聯資產同屬該環境（含運維、數據源、作業、特徵、草稿、AI session、知識庫、回補、查值、對數、瀏覽器）。`datasource_code`、`job_code`、`feature_code` 為環境內唯一 `(environment_id, *_code)`。

#### Scenario: 允許跨環境同名資產但拒絕標頭缺失或跨環境引用
- **WHEN** 使用者在 `dev` 與 `prod` 建立同名數據源，隨後發送缺 `X-BDP-Environment` 的寫入請求或在 `dev` 引用 `prod` 數據源 ID
- **THEN** 兩環境同名資產皆建立成功，而缺標頭或跨環境引用請求皆遭 HTTP 400 拒絕

### Requirement: 權威目標表名與實體叢集識別啟用閘門
系統 SHALL 強制 `HBASE_SINK`/`DORIS_SINK` 必填單一目標表名並作為 `targetTable` 唯一權威來源（特徵傳入不一致 `targetTable` 一律回 HTTP 400 `INVALID_TARGET_TABLE_OVERRIDE`）。集群與數據源完成探測取得遠端 `physical_cluster_id` 前 MUST 維持 `PENDING_VERIFICATION` 且禁止啟用寫入或綁定作業；`bdp_storage_coordinate_lock` 僅接受已驗證之 `(physical_cluster_id, namespaceOrDatabase, tableOrTopic)` 鍵。

#### Scenario: 未驗證集群禁止啟用寫入且特徵覆寫表名回傳 400
- **WHEN** 離線建立尚未探測之數據源嘗試啟用寫入，或特徵請求傳入與 `sinkDatasourceId` 不符之 `targetTable`
- **THEN** 未驗證資產拒絕啟用寫入，而不一致表名請求回傳 HTTP 400 `INVALID_TARGET_TABLE_OVERRIDE`

### Requirement: 單一交易原子換鎖與漂移碰撞封鎖
修改集群端點導致 `physical_cluster_id` 變更時，探測、名下數據源 `bdp_storage_coordinate_lock` 換鎖與設定更新 MUST 於同一筆 `SELECT ... FOR UPDATE` 交易內原子完成；跨環境碰撞一律整筆回滾並回 HTTP 409 `CROSS_ENV_STORAGE_COLLISION`。背景巡檢若偵測外部 `physical_cluster_id` 漂移碰撞，MUST 立即封鎖為 `FENCED_COLLISION`、撤銷作業憑證並停寫。

#### Scenario: 端點修改引發跨環境實體表碰撞時整筆原子回滾
- **WHEN** 管理員修改某已啟用集群端點，而新端點指向另一環境已鎖定同一實體表之叢集
- **THEN** 系統回傳 HTTP 409 `CROSS_ENV_STORAGE_COLLISION` 並原子回滾原集群端點與座標鎖

### Requirement: 多集群註冊中心與健康／配置版本分離
系統 SHALL 提供 `/api/v1/clusters` 管理全域唯一 `cluster_code` 的多環境多集群記錄，支援開放式大寫字串 `cluster_type`、每環境／類型唯一預設集群、更新樂觀鎖與引用刪除保護。健康巡檢更新 `last_health_json` MUST NOT 遞增 `config_version`。

#### Scenario: 同環境建立多筆同類集群且巡檢不變動配置版本
- **WHEN** 管理員於 `prod` 建立兩筆 `KAFKA` 集群並執行健康巡檢
- **THEN** 兩筆集群皆獨立呈現且預設唯一，巡檢後 `config_version` 維持不變

### Requirement: Flyway 兩階段無碰撞遷移、維護閘門與雙相容驗證
系統 SHALL 維持常態 `baseline-on-migrate=false`、`validate-on-migrate=true`，SQL 相容 MySQL 8/9 與 H2 `MODE=MySQL`。既有庫須先完成切版停機、結構檢查與 `mysqldump` 還原演練後執行一次性 baseline（`version=2`）。`V3` SQL 建立 `default` 環境、回填六表 `environment_id NOT NULL`，並依 `bdp_feature_load_ack.job_id` 與 `bdp_compute_job.flink_job_id` 之相異遠端 JobID 建立 `1:1` `LEGACY_MIGRATED` attempt 後無損遷移 ACK 唯一鍵；Java `UpgradeBackfillRunner` 完成探測入鎖與舊密碼加密前，維護閘門同時阻擋業務寫入、知識庫同步與背景排程。

#### Scenario: 含多次歷史部署不同遠端 JobID 之 ACK 資料無損完成 V3 遷移
- **WHEN** 既有庫中同一 `(feature_id, feature_version, subtask_index)` 存在多筆不同遠端 `job_id` 之 ACK 紀錄並執行 `V3` 遷移
- **THEN** 遷移後 ACK 總筆數不減、無未映射列且新唯一鍵零衝突通過

### Requirement: 環境預設值衝突和刪除保護
系統 SHALL 在管理員同時變更預設值而遇到樂觀鎖衝突時回傳可復原的 HTTP 409。系統 MUST 保護仍由離線資產或特定環境角色分派引用的環境，禁止留下孤立關聯。

#### Scenario: 兩名管理員競爭修改預設環境
- **WHEN** 雙方更新不同環境，但在撤銷同一原預設值時發生樂觀鎖衝突
- **THEN** 失敗端收到 OPTIMISTIC_LOCK_CONFLICT，保留輸入並重讀清單，不自動重送，已提交的啟用預設仍只有一筆

#### Scenario: 離線資產或角色仍指向環境
- **WHEN** 管理員刪除非預設環境且有離線任務、目錄、補算批次或該環境 ID 的角色分派
- **THEN** 回應 ENVIRONMENT_IN_USE 並保留原關聯，解除全部引用後才可刪除，ALL 指派不單獨阻擋

### Requirement: 作業引用中的資料源狀態保護
系統 SHALL 依環境與資產 ID 核對計算作業的來源及輸出。修改已被引用的資產狀態時，狀態更新與完整表單 MUST 提供最新版本。若作業仍在執行、取消中或無法確認已停止，系統 MUST NOT 將資產改為停用或待驗證，也不得代替使用者停止作業。

#### Scenario: 作業仍使用來源
- **WHEN** 有編輯權的人員以最新版本要求停用，或完整更新會使驗證結果轉為待驗證
- **THEN** 回應 HTTP 409 DATASOURCE_JOB_IN_USE，保留資產版本及作業狀態，不提供作業識別資訊

#### Scenario: 作業已結束
- **WHEN** 同環境內引用該資產的執行均已結束，且其他驗證通過
- **THEN** 可用最新版本停用並以更新後版本恢復，遺漏或過期版本仍回應 HTTP 409，其他環境的同名資產不受影響
