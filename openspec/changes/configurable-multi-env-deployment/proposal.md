# Proposal (v2.6)

## Why

目前平臺雖可透過 `application.yml` 環境變數覆寫單一組件端點，但架構仍假設「本機單一環境、每類組件僅一個集群且無認證」：存在寫死的 `127.0.0.1`、`*-wsl-local` 種子實例、`/home/qilin/...` 與 `D:\service\python\...` 本機路徑，缺乏加密憑證管理、Kafka SASL/SSL 與 HBase Kerberos 支援、平臺登錄與 RBAC 權限控管，且 Flink 僅支援 Session REST 提交與 Windows `start_platform.ps1` 啟動。此外，現有 `ComponentType`／`ComponentOpsProvider`／`ComponentHealthReport` 綁定封閉 Enum，且 `V1`/`V2` 業務代碼採用全域唯一索引，不利於多環境隔離與未來透過「註冊包／插件」擴展更多組件。

經對照官方組件文件以及 Codex（`gpt-6-astra`）五輪架構與安全審查後，**v2.6** 已完整收斂全部項目（含最後的 Docker 控制面／Worker 出口分離與 Netfilter `DOCKER-USER`＋`INPUT` 雙鏈防護）：
- **`R1`（已結案）**：歷史相異遠端 `job_id`（對齊 `bdp_feature_load_ack.job_id` 與 `bdp_compute_job.flink_job_id`）建立 `1:1` `LEGACY_MIGRATED` attempt 映射，無碰撞升級唯一鍵。
- **`R2` 完整閉合**：明確區分兩類特徵重建規則（與 `DynamicFeatureComputeFunction:234` 一致）——**僅 `LIFETIME` 累計型特徵**套用「離線回補 `event_time <= T_cutover` 更新 `base_val`、即時守衛忽略 `<= T_cutover` 僅累加 `> T_cutover`」；**視窗／同環比特徵（`ROLLING`/`TUMBLING`/`PERIOD_COMPARE`）不套用 `<= T_cutover` 丟棄守衛**，而是由 `T_cutover - maxWindowLookbackMs - L_skew` 回溯重播完整重建切點前後之有效時間桶；並以驗證離線水位、全分區追平 `endOffsetsAtLaunch`＋追平後 checkpoint 作為 `ONLINE` 就緒閘門。
- **`R3` 完整閉合**：Docker Compose 採三網路分離（`bdp-control-net` `internal: true` 僅連 `bdp-server`＋`mysql`；`bdp-server-egress-net` 供 `bdp-server` 自由連向 Kafka/Flink/HBase/Doris；`bdp-worker-egress-net` 固定 IP 分配給 `bdp-backfill-worker` `172.28.240.10`），搭配主機 `enforce-worker-egress.sh` **僅針對 worker 固定來源 IP 同時在 `DOCKER-USER`（`FORWARD` 轉發路徑）與主機 `INPUT`（主機本地埠輸入路徑）雙鏈強制白名單放行／預設 `DROP`**（不誤限 `bdp-server` 對外新建連線，且封鎖主機本地埠與 `169.254.169.254`），與 K8s `NetworkPolicy` 及 systemd `IPAddressDeny=any` 一致通過正反向連通驗收，派發通道強制 HTTPS/mTLS。
- **`R4` 完整閉合**：未完成探針取得 `physical_cluster_id` 前集群／數據源處於 `PENDING_VERIFICATION` **禁止啟用寫入**；`bdp_storage_coordinate_lock` 僅接受已驗證之 `physical_cluster_id` 鍵，變更端點引發實體 ID 改變時於單一交易內原子換鎖（衝突即整筆回滾並封鎖 `FENCED_COLLISION`）；特徵傳入不一致 `targetTable` 統一回 HTTP 400，跨環境實體座標衝突統一回 HTTP 409。

## What Changes

- **端到端多環境邊界、`PENDING_VERIFICATION` 啟用閘門與原子實體座標鎖（新增 `platform-cluster`）**：建立 `bdp_environment`、`bdp_cluster` 與 `bdp_storage_coordinate_lock`；六張業務表補齊 `environment_id NOT NULL` 與 `(environment_id, *_code)` 唯一鍵，統一 `X-BDP-Environment`。強制 `HBASE_SINK`/`DORIS_SINK` 必填表名並作為 `targetTable` 唯一權威來源（不一致覆寫回 **HTTP 400**）；未探測取得 `physical_cluster_id` 前維持 `PENDING_VERIFICATION` 禁止啟用寫入，端點變更於單一交易原子換鎖（跨環境碰撞回 **HTTP 409** 並回滾）。
- **資料庫無碰撞遷移與嚴格對齊之 v1→v2 切版協議**：
  - *歷史 ACK 無碰撞遷移*：按相異遠端 Flink `job_id` 建立 `1:1` `LEGACY_MIGRATED` attempt 並回填 `bdp_feature_load_ack.attempt_id`（確保筆數不減、無未映射列）。
  - *v1→v2 切版協議*：**僅 `LIFETIME` 特徵**走 `event_time <= T_cutover` 離線回補與 `> T_cutover` 即時守衛；**視窗特徵不套用 `<= T_cutover` 忽略守衛**，直接由 `T_cutover - maxWindowLookbackMs - L_skew` 重播重建切點前後時間桶；以追平 `endOffsetsAtLaunch`＋追平後 checkpoint 作為 `ONLINE` 閘門並對數驗收。
- **公私 API 分離與企業級安全連線**：AES-256-GCM、`dev-mode=false`（含 `prod-ai`）缺金鑰／初始密碼 fail-fast；Kafka 3.8 inline JAAS/PEM SSL；HBase 獨立 UGI＋引用計數排空；Doris Stream Load HTTPS 與防降級轉址白名單。
- **Flink 執行期 `attemptToken`、Topic 映射與多目標 SinkRouter**：單作業單 Kafka cluster、Topic 級來源映射、`sinkDatasourceId` 權威路由、持久可撤銷 `attemptToken`、`open()` 冷啟動同步就緒閘門、`5xx` 寬限 vs `401/403` 即時關 sink 停機。
- **外部強制預設拒絕出站網路與 TLS 派發之回補 Worker**：`OPERATOR` 限跑 `template_digest` 匹配模板，手改限 `ADMIN`；`dev-mode=false` 強制 HTTPS/mTLS 派發至獨立 `bdp-backfill-worker`，由 K8s `NetworkPolicy`、Docker 三網路拓撲＋僅鎖定 worker 固定 IP 之主機 `DOCKER-USER`（`FORWARD`）與 `INPUT` 雙鏈防火牆規則、Linux systemd `IPAddressDeny=any`＋`IPAddressAllow` 強制確保控制面連線不受限、worker 授權儲存可達且主機本地埠與未授權外連全被拒。
- **Flink 多模式提交 SPI、Spring Security 6.3 SPA CSRF 與貫穿全鏈路之插件 SPI**：`REQUIRES_NEW` 先 commit attempt 與防雙寫；純唯讀 Ops GET；開放 `typeCode` 貫穿 `Provider`/`Report`/`Spec`/`Registry`/`Service`/UI（外部 JAR 動態載入延後）。

## Capabilities

### New Capabilities
- `environment-cluster-registry`: 端到端環境邊界、`X-BDP-Environment`、`PENDING_VERIFICATION` 啟用閘門、`bdp_storage_coordinate_lock` 原子換鎖與無碰撞 Flyway 遷移。
- `secure-cluster-connectivity`: AES-256-GCM、Kafka inline JAAS/PEM、HBase 獨立 UGI＋排空、Doris 防降級轉址與實驗性邊界。
- `cluster-aware-modules`: 單作業單 Kafka cluster、Topic 映射、`sinkDatasourceId` 權威路由、`attemptToken` 生命週期、含 `L_skew` 與追平閘門之切版協議、外部預設拒絕網路之回補 worker。
- `flink-multi-mode-submission`: `FlinkJobSubmitter` SPI、獨立交易 attempt 狀態機、防雙寫與 `SESSION_REST`/YARN/K8s（實驗性）。
- `platform-auth-rbac`: Spring Security 6.3 SPA Session/CSRF、純唯讀 Ops GET、`ADMIN` 自訂腳本門檻、無碰撞 `attempt_id` ACK 與脫敏審計。
- `deployment-packaging`: 外部化屬性（Phase A）、依賴矩陣、全部落實外部預設拒絕出站網路與 TLS 派發之 Docker Compose／Linux systemd／Helm Chart 與 YARN/CDH 指引。
- `component-plugin-extensibility`: 貫穿全鏈路之開放 `typeCode`、未註冊能力明確拒絕與 `BdpComponentPlugin` 預留契約（外部 JAR 動態載入延後）。

### Modified Capabilities
<!-- 目前 openspec/specs/ 尚無已歸檔主規格。 -->

## Impact

- **新增模組與檔案**：`platform-cluster`、`offline-backfill-runner/worker_server.py`、`deploy/{docker,linux,helm/bdp-platform,yarn-cdh}`（含 `enforce-worker-egress.sh` 與 `worker-networkpolicy.yaml`）、`platform-server/src/main/resources/db/migration/`。
- **修改模組**：根 `pom.xml`、`platform-common`、`platform-datasource`、`platform-job-ops`、`platform-feature-center`、`platform-data-explorer`、`platform-server`、`flink-dynamic-runtime`、`platform-ui`。
