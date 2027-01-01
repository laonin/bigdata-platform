# cluster-aware-modules Specification

## Purpose

定義多叢集感知的 Flink 串流執行與離線回補架構，涵蓋權威目標表路由、每嘗試可撤銷憑證、累計與視窗型分流切版重建及受控 TLS 隔離回補 Worker。

## Requirements

### Requirement: 單作業單 Kafka 集群、Topic 映射與權威 SinkRouter
第一版系統 SHALL 限制每作業綁定單一已驗證（`ACTIVE`）Kafka cluster（禁重複 topic），以 `KafkaRecordDeserializationSchema` 依 `ConsumerRecord.topic()` 映射 `(datasourceId, eventFormat, discriminatorField)`，禁止 `datasource-id=0`。特徵、公共 DTO／SPI、`ClusterAwareBaselineLoader` 與 `RoutingFeatureFlinkSink` MUST 一律由已驗證 `sinkDatasourceId` 推導權威目標叢集與表名。

#### Scenario: 同作業雙 Topic 精準標記來源並嚴格寫入權威目標表
- **WHEN** 作業同時消費同 Kafka 集群兩個 topic 且兩項特徵分別綁定不同 `sinkDatasourceId`
- **THEN** 事件依來源 topic 匹配特徵，且輸出嚴格寫入各 `sinkDatasourceId` 登記之叢集與表名

### Requirement: 每 Attempt 持久可撤銷憑證、冷啟動閘門與撤銷即停
系統 SHALL 為每個 `submission_attempt` 配發綁定 `(attemptId, jobId, environmentId)` 生命週期之可撤銷 `attemptToken`（絕不寫入 `BroadcastState`、checkpoint 或 `job_config_json`）。`main()` 與各平行算子於 `open()` MUST 同步拉取 `bootstrap-spec`／首輪 `metadata-snapshot` 就緒後才處理事件（支援 TM 重啟重新取證與同作業新增特徵動態授權）。控制面 `5xx`/逾時允許於 `maxMetadataStaleSeconds` 內保留快取；收到 `401/403` MUST 立即關閉外部 sink 並中止作業。

#### Scenario: TaskManager 重啟可重新取證且憑證撤銷後立即停寫
- **WHEN** 運行數天後某 TaskManager 重啟，隨後管理員取消作業撤銷該 `attemptToken`
- **THEN** TM 重啟時於 `open()` 重新拉取快照無掉事件；撤銷後下一輪輪詢收到 `401/403` 立即關閉外部 sink 並終止

### Requirement: 配置變更分級與累計型／視窗型分流切版重建
系統 SHALL 將變更分為 L1 熱更新、L2 排空重建 client、L3 停止／savepoint／重部署。v1→v2 切版停舊作業並棄用 v1 savepoint 後，MUST 區分兩類重建規則：**`LIFETIME` 累計型特徵**先驗證離線表水位已完整涵蓋 `T_cutover`（落後時定錨於已驗證離線水位）後回補 `event_time <= T_cutover` 之 `base_val`，並僅對 `LIFETIME` 套用 `event_time <= T_cutover` 即時忽略守衛；**視窗／同環比特徵（`ROLLING`/`TUMBLING`/`PERIOD_COMPARE`）MUST NOT 套用 `<= T_cutover` 忽略守衛**，而是藉由重播事件直接重建切點前後之有效時間桶。

#### Scenario: 同作業切版重播時累計型忽略切點前事件而視窗型完整重建切點前時間桶
- **WHEN** 同一作業同時包含 `LIFETIME` 與 `ROLLING` 特徵，於 `T_cutover` 完成回補並從切點前視窗起點重播事件（含 `event_time <= T_cutover` 之視窗內事件）
- **THEN** `LIFETIME` 特徵忽略 `<= T_cutover` 事件不重複累加，而 `ROLLING` 特徵正常吸收 `[T_cutover - windowSize, T_cutover]` 事件重建視窗桶

### Requirement: 亂序緩衝起讀與追平末端位點就緒閘門
切版重播起讀時間戳 SHALL 扣除 payload `event_time` 與 Kafka record timestamp 最大亂序緩衝 `L_skew`（累計型 `T_cutover - L_skew`、含視窗型 `T_cutover - maxWindowLookbackMs - L_skew`，超出 `L_skew` 遲到事件計入 `late_dropped_events`）。特徵 MUST 待全分區追平啟動瞬間 `endOffsetsAtLaunch` 且追平後完成至少一次 checkpoint 方可轉為 `ONLINE`（Kafka 保留不足則維持 `WARMING_UP`），並執行對數驗收。

#### Scenario: 全分區追平啟動末端位點並完成 Checkpoint 後轉為 ONLINE
- **WHEN** v2 作業扣除 `L_skew` 啟動重播，在尚未追平 `endOffsetsAtLaunch` 前先完成一次早期 checkpoint，隨後追平並完成下一次 checkpoint
- **THEN** 早期 checkpoint 時特徵仍維持 `REPLAYING`；待全分區追平且完成追平後 checkpoint 方轉為 `ONLINE` 且對數零誤差

### Requirement: 外部強制預設拒絕出站網路與 TLS 派發之回補 Worker
系統 SHALL 實作 `BackfillExecutor` 雙模式：`bdp.security.dev-mode=false` MUST 強制走 `ISOLATED_WORKER`，控制面→worker 派發強制 **HTTPS/mTLS 加密與對端憑證驗證**，且在 K8s、Docker 與 Linux 主機三種部署下皆由**外部網路／防火牆層強制執行預設拒絕出站政策**（僅放行受控離線儲存 IP:Port，硬性阻斷控制面 DB、K8s API 與 `169.254.169.254`），搭配無主金鑰掛載、唯讀 rootfs、資源限制與程序組逾時清理；僅 `dev-mode=true` 允許 `LOCAL_DEV_SUBPROCESS`（白名單環境變數、PATH `python3`、並發讀輸出與逾時強殺）。兩模式皆禁止連線失敗降級為成功 dry-run。主程式與前端移除硬編碼路徑，前端防環境切換競態，`ClusterOpsPage` 按 `clusterCode` 索引。

#### Scenario: 安全部署強制 TLS 派發且不誤限控制面、Worker 授權可達與主機本地埠被拒
- **WHEN** `dev-mode=false` 下 `bdp-server` 新建連向 Kafka/Flink 與 worker TLS 派發，且 worker 分別存取白名單離線儲存、主機未授權本地埠、控制面 DB 與 `169.254.169.254`
- **THEN** `bdp-server` 對外與派發連線皆正常建立，worker 可讀寫授權離線儲存，而連向主機本地埠、控制面 DB 與 `169.254.169.254` 皆遭外部網路／防火牆層阻斷
