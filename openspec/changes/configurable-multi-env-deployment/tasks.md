# Tasks (v2.6 — 分階段可驗收閉環)

> **交付分期說明**：**Phase A（本機完整閉環驗收）涵蓋階段 1～7、階段 8.1 與階段 9**；階段 8.2～8.4 之 Docker 三網路分離出口拓撲＋主機 `DOCKER-USER`（`FORWARD`）與 `INPUT` 雙鏈防火牆腳本、Helm `NetworkPolicy`、systemd `IPAddressDeny=any` 清單在本機完成靜態與語法檢核，目標環境上的四向連通／阻斷實測、YARN／Kubernetes Native 實跑與外部 KDC／SASL 實測列為目標環境上線門檻（完成前標記 **Experimental**）。

## 1. Flyway 前置檢查、V3 無碰撞 Schema（遠端 `flink_job_id` Legacy 映射）與備份

- [x] 1.1 撰寫 MySQL 結構前置檢查腳本、v1→v2 `T_cutover` 離線水位核對與切版／回滾 SOP；執行 `mysqldump` 完整備份並於臨時庫完成還原演練。
- [x] 1.2 於 `platform-server/pom.xml` 新增 `flyway-core`、`flyway-mysql`，遷移 `sql/V1__*.sql`、`V2__*.sql` 至 `platform-server/src/main/resources/db/migration/`，更新 `V2SchemaHibernateValidateTest.java` 改讀 classpath。
- [x] 1.3 新增 MySQL 8/9 與 H2 `MODE=MySQL` 雙相容之 `V3__environments_clusters_security_rbac.sql`：建立 `bdp_environment`（含 `default`）、`bdp_cluster`（含 `physical_cluster_id`、預設 `PENDING_VERIFICATION`、分離 `config_version`）、`bdp_storage_coordinate_lock`（僅存已驗證 `physical_cluster_id` 座標鍵）、`bdp_user`、`bdp_audit_log`、`bdp_job_submission_attempt`、`bdp_service_identity`；六張業務表補齊 `environment_id NOT NULL` 與 `(environment_id, *_code)` 唯一鍵；**依 `bdp_feature_load_ack.job_id` 與 `bdp_compute_job.flink_job_id`（遠端 Flink JobID，非平臺主鍵）之相異值建立 `1:1` `LEGACY_MIGRATED` attempt 並回填 `bdp_feature_load_ack.attempt_id`，再切換唯一鍵為 `(feature_id, feature_version, attempt_id, subtask_index)`**；保留 `bdp_component_instance` 唯讀。
- [x] 1.4 檢查點：新增 `V3SchemaFlywayValidateTest`（含同 `(feature_id, feature_version, subtask_index)` 多組舊遠端 JobID 樣本，驗證遷移後 ACK 筆數不減、無未映射列、映射可追溯）並於 MySQL 備份副本驗證通過。

## 2. 貫穿全鏈路之插件 SPI、`PENDING_VERIFICATION` 閘門與 `platform-cluster`

- [x] 2.1 於 `platform-common` 新增 `BdpComponentPlugin`、`ComponentPluginDescriptor`、`ComponentPluginRegistry`，貫穿改造 `ComponentOpsProvider`、`ComponentHealthReport`、`ComponentInstanceSpec`、`ComponentOpsRegistry`（拒絕重複 `typeCode`、保留 `ComponentType` 多載相容）；為 `FeatureMetadataDto`、`FeatureOutputRecord` 補齊 `sinkDatasourceId`；定義 `META-INF/bdp-plugin.json`＋`ServiceLoader` 約定（延後外部 JAR 動態載入）。
- [x] 2.2 建立 `platform-cluster`（內部僅依賴 `platform-common`），註冊內建四組件插件描述、後端 JSON Schema 校驗與 `GET /api/v1/cluster-plugins`。
- [x] 2.3 實作 `SecretCipher`（AES-256-GCM、`v1:<base64>`、`bdp.security.dev-mode=false` 涵蓋 `prod-ai` 缺金鑰 fail-fast）與公私 API 分離遮蔽／保留規則。
- [x] 2.4 實作 `EnvironmentService`、`ClusterService`、`/api/v1/environments`、`/api/v1/clusters`（未完成探測取得 `physical_cluster_id` 前維持 `PENDING_VERIFICATION` 禁止啟用；端點修改以 `SELECT ... FOR UPDATE` 在同一交易內完成探測與名下數據源 `bdp_storage_coordinate_lock` 原子換鎖，衝突回 409 並整筆回滾；背景巡檢偵測漂移碰撞立即封鎖為 `FENCED_COLLISION` 並撤銷作業憑證）。
- [x] 2.5 實作全新空庫 bootstrap 與可重入 `UpgradeBackfillRunner`（完成探測取得 `physical_cluster_id` 後原子寫入 `bdp_storage_coordinate_lock`、回填關聯與加密清除舊密碼，未決項清零前維護閘門同時阻擋寫入、知識庫同步與背景排程）。
- [x] 2.6 檢查點：`mvn.cmd -pl platform-common,platform-cluster,platform-job-ops -am test` 通過（含未探測 `PENDING_VERIFICATION` 禁寫入、端點變更原子換鎖衝突回滾、`STARROCKS` 插件 Ops API JSON 全鏈路與未知 sink 拒絕測試）。

## 3. 安全連線工廠（Kafka inline PEM/JAAS、HBase 獨立 UGI＋排空、Doris 防降級轉址）

- [x] 3.1 實作 `KeytabMaterializer` 與受保護暫存檔生命週期管理（POSIX `0600`／Windows ACL、引用計數保護在途請求與續期不提早刪除）。
- [x] 3.2 實作 `KafkaClientPropertiesFactory`（inline `sasl.jaas.config`＋inline PEM `ssl.truststore.type=PEM`/`ssl.truststore.certificates`/`ssl.keystore.certificate.chain`/`ssl.keystore.key` 及 JKS/PKCS12 轉 PEM）。
- [x] 3.3 實作 `HBaseConfigurationFactory`（`loginUserFromKeytabAndReturnUGI`＋`doAs`＋`checkTGTAndReloginFromKeytab`；快取鍵 `clusterCode + principal + configVersion`＋換版排空；拒絕同 JVM 衝突之 `krb5.conf`／ZK SASL）。
- [x] 3.4 實作 `DorisJdbcFactory`（TLS）、`DorisFeatureSink` Stream Load 安全更新（`Expect: 100-continue`、HTTPS、轉址同時校驗 **scheme 禁降級 + host + port** 白名單）與 `FlinkEndpointResolver`（Basic Auth / TLS）。
- [x] 3.5 檢查點：雙 principal 並行與換版排空、Kafka inline PEM/JAAS、Doris HTTPS→HTTP 降級轉址攔截測試全部通過。

## 4. 模組集群化、權威 `sinkDatasourceId`、累計／視窗分流切版與加密回補

- [x] 4.1 實作統一 `X-BDP-Environment` 解析器；將 `ComponentOpsController` `GET /ops/components` 與 `GET .../health` 改為純唯讀快取查詢（主動探測拆為 `POST .../probe`＋背景排程）。
- [x] 4.2 重構 `platform-datasource`（強制 `HBASE_SINK`/`DORIS_SINK` 必填單一表名、僅已驗證 `physical_cluster_id` 可入 `bdp_storage_coordinate_lock` 並啟用 `ACTIVE`，跨環境碰撞回 **HTTP 409 `CROSS_ENV_STORAGE_COLLISION`**）與 `platform-data-explorer`（改讀集群中心並支援換版排空）。
- [x] 4.3 重構 `platform-feature-center`（六表 `environment_id` 隔離、特徵 `targetTable` 唯一由已驗證 `sinkDatasourceId` 推導且**不一致覆寫統一回 HTTP 400 `INVALID_TARGET_TABLE_OVERRIDE`**、移除全域 `findAll()` 與第一筆 Doris 回退、知識庫帶 `environment_id`、記錄 `template_digest` 與 `script_origin`）。
- [x] 4.4 實作雙模式 `BackfillExecutor` 與 `offline-backfill-runner/worker_server.py`：`dev-mode=false` 強制走 `ISOLATED_WORKER` 並**強制 HTTPS/mTLS 派發通道與對端憑證校驗**（明文 HTTP 拒絕啟動）；`dev-mode=true` 允許 `LOCAL_DEV_SUBPROCESS`（白名單環境變數、PATH `python3`、並發讀輸出＋逾時強殺）；禁止連線失敗假成功 dry-run。
- [x] 4.5 重構 `flink-dynamic-runtime`：新算子 UID（`*-v2`）、單作業單 Kafka cluster（禁重複 topic）、`KafkaRecordDeserializationSchema` Topic 映射、`ClusterAwareBaselineLoader`＋`RoutingFeatureFlinkSink`（取 `sinkDatasourceId` 權威表名）；持久可撤銷 `attemptToken`＋`open()` 冷啟動同步就緒閘門＋`5xx` 寬限 vs `401/403` 即停；**實作累計型／視窗型分流切版重建協議（僅 `LIFETIME` 套用 `event_time <= T_cutover` 離線回補與即時忽略守衛；`ROLLING`/`TUMBLING`/`PERIOD_COMPARE` 不套用 `<= T_cutover` 丟棄守衛，由 `T_cutover - maxWindowLookbackMs - L_skew` 重播直接重建切點前後時間桶；驗證離線水位涵蓋 `T_cutover`；以「全分區追平 `endOffsetsAtLaunch`＋追平後完成 checkpoint」為轉 `ONLINE` 就緒閘門，保留不足標記 `WARMING_UP`，記錄 `late_dropped_events`）**。
- [x] 4.6 檢查點：測試通過（含未驗證 `PENDING_VERIFICATION` 禁綁定、端點換鍵碰撞原子回滾 409、`targetTable` 覆寫 400、**同作業混合 `LIFETIME`＋`ROLLING` 切版重播時 `LIFETIME` 忽略 `<= T_cutover` 而 `ROLLING` 正常吸收 `[T_cutover - windowSize, T_cutover]` 切點前事件入桶**、追平 `endOffsetsAtLaunch` 後 checkpoint 轉 `ONLINE`、TM 重啟取證、`401` 撤銷即停、v2 savepoint 恢復與 TLS worker 拒絕明文測試）。

## 5. Flink 多模式提交 SPI 與獨立交易 Attempt 狀態機

- [x] 5.1 實作 `FlinkJobSubmitter` SPI，以 **`REQUIRES_NEW` 獨立交易先 commit** `bdp_job_submission_attempt`（`SUBMITTING`、冪等鍵、遠端關聯識別）；同作業存在未結案舊 attempt 時回 409 防雙寫；`UNKNOWN` 禁盲目重送，移除假 `RUNNING`／假 `CANCELED`。
- [x] 5.2 重構 `SessionRestFlinkJobSubmitter`（正式閉環，支援 `--attempt-token-file` 或受保護 REST 授權，安全模式強制 HTTPS 回調）。
- [x] 5.3 實作 `YarnApplicationFlinkJobSubmitter` 與 `KubernetesApplicationFlinkJobSubmitter`（標記實驗性；Flink 2.3 `-Dkubernetes.container.image.ref`、Secret／容器環境變數注入 `BDP_ATTEMPT_TOKEN`、CLI 零密鑰、REST 查詢與 CLI cancel 回退）。
- [x] 5.4 檢查點：交易先落庫、防舊 attempt 雙寫、提交逾時 `UNKNOWN`、取消逾時 `CANCEL_REQUESTED`、CLI 零密鑰測試全部通過。

## 6. Spring Security 6.3 RBAC、`ADMIN` 自訂腳本門檻與 `attempt_id` ACK

- [x] 6.1 配置 Spring Security 6.3：`/api/v1/auth/login|logout|me`、`HttpOnly`/`SameSite=Lax`（HTTPS 加 `Secure`）、`CookieCsrfTokenRepository.withHttpOnlyFalse()`＋`SpaCsrfTokenRequestHandler`＋`CsrfCookieFilter`（登入／登出刷新 CSRF）；帳號停用／角色異動即時撤銷 session。
- [x] 6.2 實作逐操作授權矩陣：`VIEWER` 可讀快取 Ops GET 與唯讀 `POST .../sql`／`POST .../query-value`，禁 `POST .../probe`／`verify`／寫入；`OPERATOR` 手改 Python（`template_digest` 不符）回 403 `CUSTOM_SCRIPT_REQUIRES_ADMIN`；`ADMIN` 獨享自訂腳本、任意 `jarUri`/image、環境／集群寫入及用戶／審計讀寫；安全部署缺 `BDP_ADMIN_PASSWORD` 拒絕啟動；AI 舊資料認領／封存。
- [x] 6.3 實作 `bdp_service_identity` 動態授權與終止自動撤銷；更新 `handleLoadAck` 按 `(feature_id, feature_version, attempt_id, subtask_index)` 在同一 `SELECT ... FOR UPDATE` 交易內驗證並聚合（`SUCCESS`/`FAILED` 一致核對活躍 `attempt_id`、`featureVersion` 與 `attempt.parallelism`）；寫入脫敏 `bdp_audit_log`。
- [x] 6.4 檢查點：授權矩陣測試通過（`VIEWER` 讀 Ops 零 DB 寫入、`OPERATOR` 改 Python 403、CSRF 刷新、舊 `attempt_id`/舊版 `FAILED` ACK 隔離、審計零密鑰）。

## 7. 前端改造（登入、Header 安全合併、多集群 Ops、`/admin`、四語）

- [x] 7.1 實作 `/login`、用戶選單、`api/client.ts`（先展開 `...options` 再集中合併 `headers`、登入／登出刷新 CSRF、401 導回登入），於 `SpaWebConfig` 補 `/login`、`/admin`。
- [x] 7.2 實作頂部全局環境切換器（`bdp-env`），以 `AbortController`＋request epoch 丟棄舊回應並重置失效表單選擇。
- [x] 7.3 新增 `/admin`「平臺管理」（環境／集群／用戶／審計四分頁，依 `/api/v1/cluster-plugins` JSON Schema 動態渲染，顯示 `PENDING_VERIFICATION`／`FENCED_COLLISION` 狀態，非 `ADMIN` 隱藏並阻擋用戶／審計與自訂 Python）；手機端維持 5 項底部導航並由抽屜進入 `/admin`。
- [x] 7.4 重構 `ClusterOpsPage.tsx`（按 `instanceCode`/`clusterCode` 展示同類多集群，巡檢按鈕呼叫 `POST .../probe`）、特徵表單目標儲存改選已驗證 `HBASE_SINK`/`DORIS_SINK` 數據源（唯讀帶出權威 `targetTable`）、移除寫死 `127.0.0.1`、標示實驗性與 `REPLAYING`/`WARMING_UP` 狀態、補齊四語鍵值。
- [x] 7.5 檢查點：`platform-ui` 執行 `npm run build` 0 錯誤。

## 8. 執行期屬性外部化（Phase A）與含受控出口拓撲之部署產物（`deploy/`）

- [x] 8.1 **［Phase A 必做］** 外部化 `bdp.home`、`bdp.runtime.jar-path`、`bdp.python.executable`（預設 `python3`）、`bdp.platform.public-url`、`bdp.web.allowed-origins`、`bdp.ai.ollama.allowed-hosts`、`bdp.security.dev-mode`、`bdp.backfill.mode` 及 worker TLS 設定；移除主程式與 `application.yml` 中所有 `/home/qilin`、`D:\service`、`127.0.0.1` 硬編碼預設值並移入本機 `.env`。
- [x] 8.2 新增 `deploy/docker/`（多階段 `Dockerfile`、拆分三網路［`bdp-control-net` `internal: true`、`bdp-server-egress-net` 供控制面自由外連、`bdp-worker-egress-net` 固定 worker IP `172.28.240.10` 與 TLS 派發］之 `docker-compose.yml`、**僅鎖定 worker 固定來源 IP `-s 172.28.240.10/32` 並同時防護 `DOCKER-USER`［`FORWARD` 外連白名單放行／預設 `DROP` 含 `169.254.169.254`］與主機 `INPUT`［預設 `DROP` 主機本地埠］雙鏈之 `enforce-worker-egress.sh`**、`.env.example`）與 `deploy/linux/`（`tar.gz` assembly、`bin/{start,stop,status}.sh`、`conf/`、含 `IPAddressDeny=any`＋`IPAddressAllow`＋nftables `skuid`＋TLS 之雙單元 `systemd/{bdp-platform,bdp-backfill-worker}.service`）。
- [x] 8.3 新增 `deploy/helm/bdp-platform/`（分離 `bdp-server` 與 `bdp-backfill-worker` Deployment/Secret、`automountServiceAccountToken: false`、預設拒絕出站之 `templates/worker-networkpolicy.yaml`、Native K8s Role/RoleBinding、`NOTES.txt`）、`deploy/yarn-cdh/README.md` 與產物／依賴矩陣文件。
- [x] 8.4 檢查點：完成 `sh -n` 語法檢核與 Compose（三網路分離控制面出口＋`-s 172.28.240.10/32` 於 `DOCKER-USER` 與 `INPUT` 雙鏈規則）／systemd／Helm（`NetworkPolicy`）靜態正反向規則驗證。

## 9. Phase A 整合回歸與本機驗收

- [x] 9.1 更新 `scripts/e2e_live_acceptance.py` 等腳本支援登入＋CSRF＋`X-BDP-Environment`。
- [x] 9.2 執行全模組 Maven 測試、`platform-ui` 建置、重啟 `platform-server` 並完成本機實測 E2E（含多遠端 JobID 歷史 ACK V3 遷移、分流切版［`LIFETIME` 忽略 `<= T_cutover`、`ROLLING` 吸收切點前事件重建時間桶］＋`L_skew`＋追平 `endOffsetsAtLaunch` 與對數零誤差、未驗證 `PENDING_VERIFICATION` 閘門與端點換鍵碰撞回滾 409、`targetTable` 覆寫 400、RBAC＋`OPERATOR` 改腳本 403、TLS `ISOLATED_WORKER` 協議與拒絕明文測試、`SESSION_REST` 閉環與 Data Explorer）。
- [x] 9.3 執行瀏覽器 QA（`/login`、環境切換競態、同類多集群 `ClusterOpsPage`、`/admin` 動態插件表單、日／夜間模式、手機 `390×844` 無溢出、0 console error）並執行 `openspec validate configurable-multi-env-deployment --strict` 通過。

## Workflow follow-up

- 在具備 Docker／Kubernetes／YARN／CDH／外部 KDC／SASL 的目標環境完成**四項網路隔離實測（① `bdp-server` 新建 Kafka/Flink 外連與對 worker 新建 TLS 派發正常；② worker 讀寫白名單離線儲存正常；③ worker 外連控制面 DB、`169.254.169.254` 與未授權外部 IP 被拒；④ worker 連主機未授權本地埠 `INPUT` 被拒）**、實驗性提交模式與真實外部安全叢集驗收後，再解除實驗性標記。
- 所有驗收完成後，再決定是否 archive 本變更並同步主規格至 `openspec/specs/`。
