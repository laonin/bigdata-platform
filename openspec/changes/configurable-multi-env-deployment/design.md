# Design (v2.6 — 完整閉合 R1～R4 與 Netfilter 雙鏈出口隔離)

## Context

詳見 `proposal.md`。經 Codex（`gpt-6-astra`）第四輪複審，前兩輪 P0/P1 與三輪 `R1` 皆已結案（**0 P0**），僅餘 `R2`、`R3`、`R4` 三項 P1 的最後邊界契約需封閉：
- **`R2` 時間邊界與追平條件**：① 現有程式碼 `FeatureScriptGeneratorService:485`（`WHERE t.event_time <= cutoff_ts`）與 `DynamicFeatureComputeFunction:235`（`eventTimeMs <= cutoffTs` 略過）已採用 **`<=` 歸離線、`>` 歸即時**，設計須與既有實作統一而非改為 `<`；② Kafka `OffsetsInitializer.timestamp` 依賴 **record timestamp**，與 payload `event_time` 存在亂序偏差 `L_skew`，且離線表須先證明已涵蓋切點；③ 首次 checkpoint 不等於重播已追平停機位點。
- **`R3` Docker 預設外連問題**：Docker Compose 一般 bridge 網路預設仍具對外 NAT 連通性，僅將 MySQL 分網不足以證明阻斷未授權外連與 `169.254.169.254`。
- **`R4` 離線端點轉實體 ID 之原子換鎖與狀態碼統一**：未探測取得 `physical_cluster_id` 前若先允許以端點字串入鎖啟用，後續換鍵無法靠 DB 唯一約束防撞；另須統一「特徵表名不一致回 400」與「跨環境實體座標碰撞回 409」。

## Goals / Non-Goals

**Goals:**
- 封閉 `R2`（統一 `<=`/`>` 等號歸屬、離線水位完整性證據、`L_skew` 亂序緩衝、追平 `endOffsetsAtLaunch`＋追平後 checkpoint 就緒閘門）。
- 封閉 `R3`（Docker 三網路分離控制面與 worker 出口，並僅針對 worker 固定來源 IP 於主機 `DOCKER-USER`［`FORWARD`］與 `INPUT`［主機本地埠］雙鏈執行白名單放行／預設 `DROP`，與 K8s `NetworkPolicy` 及 systemd `IPAddressDeny=any` 對齊）。
- 封閉 `R4`（`PENDING_VERIFICATION` 禁止啟用寫入閘門、`SELECT ... FOR UPDATE` 單一交易探測與原子換鎖、碰撞回滾／`FENCED_COLLISION` 停寫、統一 400 vs 409）。

**Non-Goals:**
- 本次不實作外部 JAR 註冊包動態類載入，不支援單作業跨多 Kafka cluster，不沿用含明文 `connection_config` 之舊版 v1 savepoint，不刪除唯讀 `bdp_component_instance`，不實作外部 SSO。

## Decisions

1. **統一環境上下文、`PENDING_VERIFICATION` 啟用閘門與原子實體座標鎖（結案 `R4`）**
   - **唯一環境來源規則**：`X-BDP-Environment: <envCode>` 為權威標頭；`GET` 另允許 `?environment=`（不一致回 HTTP 400，皆缺取唯一預設環境）；除 `/api/v1/auth/**`、`/api/v1/environments/**`、`/api/v1/cluster-plugins`、`/api/v1/internal/**` 外，變更請求必填 `X-BDP-Environment` 並驗證全關聯 ID 同環境。六張業務表均具 `environment_id NOT NULL` 與 `(environment_id, *_code)` 唯一鍵。
   - **權威 `targetTable` 與統一錯誤碼**：`HBASE_SINK` 與 `DORIS_SINK` 必填單一非空目標表名；特徵確認／更新、回補、baseline、Flink sink、查值與對數一律由 `sinkDatasourceId` 唯一推導表名。若特徵請求夾帶與 `sinkDatasourceId` 不一致之 `targetTable`，統一回傳 **HTTP 400 `INVALID_TARGET_TABLE_OVERRIDE`**；跨環境實體座標碰撞則統一回傳 **HTTP 409 `CROSS_ENV_STORAGE_COLLISION`**。
   - **`PENDING_VERIFICATION` 啟用閘門與單一交易原子換鎖**：
     - 集群或數據源建立時若尚未完成連通探測取得遠端 `physical_cluster_id`（Kafka `clusterId`、HBase `/hbase/hbaseid` UUID、Doris FE 叢集指紋），狀態固定為 `PENDING_VERIFICATION`——**嚴禁轉為 `ACTIVE`、嚴禁綁定作業提交、嚴禁執行回補或寫入**。
     - `bdp_storage_coordinate_lock (coordinate_key VARCHAR(640) PRIMARY KEY, environment_id BIGINT NOT NULL, datasource_id BIGINT NOT NULL)` **僅寫入已驗證之 `physical_cluster_id` 鍵**（不寫入臨時端點別名鍵，徹底消除別名鍵→實體鍵雙鍵窗口）。
     - 首次啟用探測或修改集群 `connection_config` 時，以 `SELECT ... FOR UPDATE` 鎖定該 `bdp_cluster` 記錄，在同一筆 DB 交易內驗證新 `physical_cluster_id` 並對名下所有已綁定數據源執行 `bdp_storage_coordinate_lock` 插入／原子換鎖：任一座標與他環境衝突即拋出 **HTTP 409** 並**整筆回滾端點變更**。若外部叢集在背景巡檢時被發現 `physical_cluster_id` 漂移並碰撞他環境鎖，立即將該集群標為 `FENCED_COLLISION`、撤銷其活躍 `attemptToken` 並阻斷寫入。

2. **Flyway 無碰撞遷移與嚴格對齊之 v1→v2 切版協議（維持已結案 `R1`、結案 `R2`）**
   - **歷史 ACK `1:1` Legacy Attempt 映射（`R1` 已結案）**：`V3` 依 `bdp_feature_load_ack.job_id` 與 **`bdp_compute_job.flink_job_id`**（非平臺整數主鍵）之相異遠端 JobID 建立 `1:1` `LEGACY_MIGRATED` attempt 並精準回填 `attempt_id`（確保筆數不減、零未映射列），再切換唯一鍵為 `(feature_id, feature_version, attempt_id, subtask_index)`。
   - **v1→v2 切版狀態、累計／視窗分流重建與追平就緒協議（`R2`）**：
     1. *累計型與視窗型分流重建規則（嚴格對齊 `DynamicFeatureComputeFunction:234`）*：
        - **`LIFETIME` 累計型特徵**：離線回補計算 `event_time <= T_cutover` 之 `base_val`（`FeatureScriptGeneratorService:485`），即時算子**僅對 `LIFETIME` 特徵**啟用 `if (isLifetime && eventTimeMs <= cutoffTs) return;` 守衛，只將 `event_time > T_cutover` 累加進 `rt_delta`。
        - **`ROLLING` / `TUMBLING` / `PERIOD_COMPARE` 視窗與同環比特徵**：不使用單一純量 `base_val`，且**絕不套用 `event_time <= T_cutover` 丟棄守衛**！在從 `T_cutover - maxWindowLookbackMs - L_skew` 重播期間，`<= T_cutover` 與 `> T_cutover` 的有效視窗範圍內事件皆會進入時間桶 `MapState`（僅早於當前視窗下界之過期事件不入桶），完整重建切點前後的時間桶狀態。
     2. *離線水位完整性證據*：停寫舊版 v1 作業後，切版協調器先驗證離線表（Doris）已同步涵蓋至切點；若離線僅涵蓋至 `T_offline_wm < T_stop`，則定錨 `T_cutover = T_offline_wm`，使 `(T_cutover, T_stop]` 事件由 Kafka 重播補齊。
     3. *Kafka Record Timestamp 亂序緩衝 `L_skew`*：切版起讀時間戳統一扣除最大亂序緩衝 `L_skew`（`maxOutOfOrdernessMs`，預設 15 分鐘；或直接指定精確分區 offsets）：僅含 `LIFETIME` 作業起讀 `T_cutover - L_skew`；含視窗型作業起讀 `T_cutover - maxWindowLookbackMs - L_skew`（同作業內 `LIFETIME` 靠自身 `isLifetime` 守衛自動忽略 `<= T_cutover`，而視窗型完整吸收切點前桶資料！）。超出 `L_skew` 之極端遲到事件計入 `late_dropped_events` 指標。
     4. *重播追平就緒閘門（Catch-up Gate）*：提交前快照 `endOffsetsAtLaunch`；作業啟動後處於 `REPLAYING`（若 Kafka 保留不足以覆蓋 `T_cutover - maxWindowLookbackMs - L_skew` 且無離線桶回補則標為 `WARMING_UP`），**必須同時滿足「全分區已消費位點 `>= endOffsetsAtLaunch[tp]`」且「追平後至少完成一次成功 checkpoint」**，方轉為 `ONLINE` 並執行對數驗收。

3. **外部強制預設拒絕出站網路與 TLS 派發之回補 Worker（結案 `R3`）**
   - **腳本門檻與加密驗證派發通道**：`OPERATOR` 限跑 `template_digest` 匹配模板，手改限 `ADMIN`（403）。`dev-mode=false` 強制 `ISOLATED_WORKER`，控制面→worker 強制 **HTTPS/mTLS（雙向或伺服端憑證驗證＋單次任務簽章 token，禁明文 HTTP）**。
   - **三種部署一致的外部預設拒絕出站網路**：
     - *Kubernetes（Helm）*：`templates/worker-networkpolicy.yaml`（預設拒絕 Egress，僅放行 DNS 53 與顯式離線儲存 CIDR:Port，阻斷控制面 DB、K8s API、`169.254.169.254`）＋`automountServiceAccountToken: false`。
     - *Docker Compose（三網路分離控制面出口＋主機 `DOCKER-USER` 與 `INPUT` 雙鏈精準鎖定 Worker IP）*：為確保① worker 有外部路由可連授權 Doris/HBase、② **不誤限 `bdp-server` 對 Kafka/Flink 等叢集的新建出站連線**、③ **同時封鎖 Netfilter `FORWARD` 外連路徑與 `INPUT` 主機本地埠路徑**，明確定義三網路拓撲與雙鏈規則：
       1. `bdp-control-net`（**`internal: true`**）：僅連接 `bdp-server` 與 `mysql`（`bdp-backfill-worker` 不接入）。
       2. `bdp-server-egress-net`（**`internal: false` 標準預設路由網路**）：僅連接 `bdp-server`，讓控制面對外新建 Kafka、Flink、HBase、Doris 探針與作業提交連線完全不受 worker 防火牆規則影響。
       3. `bdp-worker-egress-net`（**`internal: false` 可路由專用子網 `172.28.240.0/24`**）：固定指派 `bdp-server` 為 `172.28.240.2`（僅用於向 `172.28.240.10:8443` 發起 HTTPS/mTLS 派發連線）、指派 `bdp-backfill-worker` 為唯一固定 IP **`172.28.240.10`**。
       4. 主機防火牆腳本 `deploy/docker/enforce-worker-egress.sh` **僅匹配來源 `-s 172.28.240.10/32`**（絕不匹配整個子網或 `172.28.240.2`），並同時寫入兩條 Netfilter 鏈：
          - **`DOCKER-USER` 鏈（涵蓋 `FORWARD` 跨機／跨網轉發流量）**：對 `-s 172.28.240.10/32` 先 `ACCEPT` `-d 172.28.240.2/32` 之 `ESTABLISHED,RELATED` 回應封包、顯式配置 DNS IP:53 及 `${BDP_OFFLINE_STORAGE_CIDRS}` 指定協定與連接埠，緊接著對 `-s 172.28.240.10/32` 一律 `DROP`（阻斷 `bdp-control-net`、`169.254.169.254/32` 與一切未授權外部位址）。
          - **主機 `INPUT` 鏈（涵蓋目的為主機本身／閘道 IP 之本地埠流量，補齊 `DOCKER-USER` 不經過 `INPUT` 之盲區）**：對 `-s 172.28.240.10/32` 預設一律 `DROP` 所有連往主機本地埠之封包（僅於離線儲存部署於同主機且顯式設定 `${BDP_HOST_OFFLINE_STORAGE_PORTS}` 時例外放行該埠與 `ESTABLISHED,RELATED`）。
     - *Linux systemd*：`bdp-backfill-worker.service`（無特權 `bdp-worker`）設 `IPAddressDeny=any`＋`IPAddressAllow=<offline-storage-cidr>`＋主機 nftables `output` 按 `skuid bdp-worker` 白名單放行／預設拒絕（同樣涵蓋 `127.0.0.1` 主機本地埠與外連）、`ProtectSystem=strict`、`MemoryMax`、`CPUQuota`。
     - 目標部署環境驗收必須**同時包含四項實測**：① `bdp-server` 新建 Kafka/Flink 外連與對 worker 新建 TLS 派發連線正常；② worker 連白名單內離線 Doris/HBase 正常讀寫；③ worker 連控制面 DB、`169.254.169.254` 與未授權外部 IP 被拒（`FORWARD`）；④ worker 連主機未授權本地埠被拒（`INPUT`）。

4. **Flink 每 Attempt 憑證生命週期、插件 SPI 全鏈路、純唯讀 Ops GET 與安全排空（維持已結案項目）**
   - 維持 v2.3 已結案之持久可撤銷 `attemptToken`、Kafka 3.8 inline PEM/JAAS、`open()` 冷啟動就緒閘門、`5xx` 寬限 vs `401/403` 即停、`REQUIRES_NEW` 先 commit 防雙寫、貫穿全鏈路之開放 `typeCode`、純唯讀 Ops GET、HBase 獨立 UGI＋排空、Doris 防降級轉址與前端 `client.ts` header 安全合併。

## Risks / Trade-offs

- **[本機無 Docker / K8s / YARN / KDC]** → 本機於 Phase A 完整驗收 V3 多 JobID 遷移、原子座標鎖與換鍵回滾、`<= T_cutover`＋`L_skew`＋追平閘門與對數、TLS worker 協議及 `SESSION_REST`；目標環境實測容器／主機防火牆出站阻斷、YARN/K8s 與外部 KDC/SASL 作為正式上線門檻。

## Migration Plan

1. **停寫與離線水位定錨**：停止所有舊版 v1 Flink 作業與回補（棄用 v1 savepoint），核對離線表已同步之完整水位定錨 `T_cutover`，執行 `mysqldump` 並於臨時庫完成還原演練。
2. **注入安全與外部配置**：配置 `BDP_MASTER_KEY`、`BDP_ADMIN_USERNAME`、`BDP_ADMIN_PASSWORD`、`BDP_PLATFORM_PUBLIC_URL`、`BDP_SECURITY_DEV_MODE`、`BDP_BACKFILL_MODE`、worker TLS 與主機出站白名單。
3. **一次性 Baseline + V3 SQL**：執行 baseline (`version=2`) 與 `V3`（`default` 環境、六表 `environment_id NOT NULL`、`bdp_storage_coordinate_lock`、遠端 `flink_job_id` → `1:1` `LEGACY_MIGRATED` attempt 映射與 ACK 唯一鍵升級），鎖回 `baseline-on-migrate=false`。
4. **探測驗證入鎖與解除維護閘門**：`UpgradeBackfillRunner` 探測集群取得 `physical_cluster_id`、原子寫入 `bdp_storage_coordinate_lock` 並加密清除舊密碼，未決項清零後解除維護閘門。
5. **切版回補、扣除 `L_skew` 追平重播與對數驗收**：以 `event_time <= T_cutover` 完成回補，記錄 `endOffsetsAtLaunch` 後以 `T_cutover - L_skew`（或含 `maxWindowLookbackMs`）啟動 v2 作業，待追平 `endOffsetsAtLaunch` 並完成 checkpoint 轉 `ONLINE` 後執行 `verifyFeature` 對數驗收。
6. **回滾 SOP**：停寫 → 停止所有 v2 作業與 worker → 界定外部資料邊界 → 還原 `mysqldump` → 切回舊版 JAR。
