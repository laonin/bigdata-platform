# Code Review — configurable-multi-env-deployment v2.6

**審查結論：`NEEDS FIX`**

Wave 1～3 已具備主要架構，但仍存在會影響跨環境資料隔離、實體座標鎖、Flink 重播正確性、憑證生命週期及作業提交的問題。建議先修復 P0，再進入 Wave 4 整合。

| 嚴重度 | 殘留數量 | 判定 |
|---|---:|---|
| P0 | **16** | 阻擋進入下一階段 |
| P1 | **16** | 功能錯誤或規格行為缺漏 |
| P2 | **5** | 測試與可維護性改善 |
| 合計 | **37** | **NEEDS FIX** |

### 審查邊界

- 以指定 OpenSpec v2.6 的 `design.md`、`tasks.md` 及七份 delta spec 為依據。
- 全程唯讀，未修改專案檔案，未執行會產生建置產物的 Maven、npm 或整合測試。
- 未讀取、審查 `platform-feature-center/**`，亦未將 Wave 4、Wave 5 尚未實作的內容計入缺陷。
- 以下以靜態程式碼審查為主。Python 摘要函式另以記憶體內測例驗證。沒有將尚未實際發生的資料遺失或憑證外洩描述為已發生事件。
- 檔案位置使用模組內可唯一辨識的檔名及行號。

---

# 一、P0 — 阻擋性問題

## P0-01　Data Explorer 寫入路徑未完整套用實體驗證閘門

**位置**

- `ExplorerClusterRegistry.java:289-337,434-478`
- `KafkaExplorerService.java:194-210,501-529`
- `DatasourceService.java:463-491`

Explorer 的集群篩選及可用性判斷僅排除 `DISABLED`、`FENCED_COLLISION`，仍可能取得 `PENDING_VERIFICATION` 集群。數據源相容路徑使用 `resolveDecryptedDatasource()`，且自行將結果標為 `ACTIVE`。

Kafka 建立 Topic、發送訊息只檢查維護閘門，未統一要求實體驗證及目標 Topic 的環境座標歸屬。

**影響**　未驗證資源仍可能執行寫入，無法滿足環境隔離規格。

**建議**　建立共用的寫入目標解析方法，強制使用 `requireActiveVerifiedCluster()`、`requireActiveVerifiedDatasource()`，並核對 Topic 座標。唯讀探索與寫入須分開判斷。

## P0-02　修改端點後可能沿用舊的實體驗證結果

**位置**

- `ClusterService.java:303-335,378-397`
- `LiveClusterPhysicalProber.java:286-297`

已驗證但停用、且沒有綁定數據源的集群，修改連線設定時不一定觸發 `mustProbeAndRekey`，舊 `physicalClusterId` 也未清除。後續啟用可能沿用舊驗證結果。

另外，Application mode 缺少 REST URL 時，探測器直接產生 synthetic ID 並回傳 `reachable=true`。

**建議**　端點身份失效時必須清除原實體 ID，重新進入 `PENDING_VERIFICATION`。Application mode 應區分設定驗證成功與遠端實體驗證成功。

## P0-03　集群換鎖交易未涵蓋並行數據源異動

**位置**

- `ClusterService.java:252,310,719-743,769-785`
- `DatasourceService.java:226-267,313-356,825-860`

集群更新雖取得 `SELECT ... FOR UPDATE`，數據源建立、修改卻未取得同一筆集群寫鎖。換鎖使用的綁定清單只是一般查詢。

更嚴重的是，`queryBoundDatasources()` 遇到 SQL 例外直接回傳空清單，換鎖方法仍會先釋放既有鎖。

**影響**　端點與座標鎖可能不一致，或更新成功後遺漏部分數據源。

**建議**　所有資源綁定異動採用一致的集群鎖順序。查詢、換鎖或驗證標記失敗時拋出例外，整筆交易回滾。

## P0-04　同環境共用座標只有一個 owner，換鎖可能破壞其他引用

**位置**

- `V3__environments_clusters_security_rbac.sql:62-71`
- `StorageCoordinateLockService.java:171-195,231-237`
- `DatasourceService.java:793-813`
- `UpgradeBackfillRunner.java:737-744`

相同環境重複取得座標時，現有紀錄會被改寫成最後一次取得的 `clusterId`、`datasourceId`。

數據源更新雖額外重建 sibling locks，集群換鎖和升級檢查仍依單一 owner 判斷，無法可靠表示多個有效引用。

**建議**　將座標的環境所有權與數據源引用拆成兩層資料結構，最後一個有效引用解除後才釋放座標。

## P0-05　HBase namespace 在鎖定與實際讀寫時不一致

**位置**

- `DatasourceService.java:914-943`
- `StorageCoordinateLockService.java:127-133`
- `ClusterAwareBaselineLoader.java:103-110`
- `HBaseFeatureSink.java:78-80,117`
- `HBaseLookupProvider.java:161-170,267`

當 `namespace` 獨立存在時，數據源可能只保存 qualifier 作為 `tableName`。座標鎖會包含 namespace，但 Flink baseline、sink、lookup 直接使用 `TableName.valueOf(tableName)`。

**影響**　實際讀寫可能落入 default namespace，與已取得的鎖不同，存在錯表及跨環境資料混用風險。

**建議**　由共用 canonicalizer 產生完整的 HBase `namespace:qualifier`，鎖、DTO、baseline、lookup 和 sink 全部使用相同結果。

## P0-06　HBase 探測快取不受資料庫回滾保護

**位置**

- `ClusterService.java:314-326,348-371`
- `LiveClusterPhysicalProber.java:141-152`
- `HBaseConfigurationFactory.java:202-231,345-357`
- `KeytabMaterializer.java:75-87`

端點更新探測在交易提交前就建立新版本快取，且立即將舊版本標為 draining。若後續座標碰撞導致交易回滾，候選設定建立的 JVM 快取並未同步回滾。

下一次更新可能再次使用相同 `configVersion`，取得先前未提交的連線。

**建議**　候選探測使用獨立、短生命週期的 context。正式快取僅在交易提交後發布，回滾時銷毀候選連線及檔案租約。

## P0-07　UpgradeBackfillRunner 可能在仍有未決項時解除維護閘門

**位置**

- `UpgradeBackfillRunner.java:170-198,279-315,320-340,466-515,788-809`
- `MaintenanceGateService.java:38-53`

這裡有三個相互關聯的問題。

- 啟動初期沒有 gate 紀錄時，`isLocked()` 回傳 `false`。
- 集群探測失敗、未完成的關聯回填記入 `diagnostics`，解鎖條件卻只看 `unresolvedDatasources.isEmpty()`。
- 部分查詢與作業關聯回填捕捉例外後直接跳過。

**建議**　V3 或啟動前置階段先建立 `LOCKED` 狀態。統一計算所有必要未決項，只有完整驗證成功才允許 `READY`，資料庫例外不得視為零未決。

## P0-08　公開連線設定與機密設定的儲存邊界不完整

**位置**

- `BuiltInComponentPlugins.java:307-317`
- `PluginJsonSchemaValidator.java:103-110`
- `ClusterService.java:171-176,204-205,317-318,894-896`
- `KafkaClientPropertiesFactory.java:134-146,202-232`

內建 connection schema 沒有設定 `additionalProperties=false`，驗證器只有在 schema 明確禁止時才拒絕未知欄位。

`ClusterService` 原樣保存並公開 `connectionConfig`，部分連線工廠又允許從此區域取得憑證。

**影響**　無法保證所有機密都經過 `SecretCipher` 及公開 API 遮蔽。

**建議**　對非機密設定採明確欄位白名單，機密只能透過 `secretConfig` 進入。舊資料需提供明確遷移與重新驗證流程。

## P0-09　數據源解密失敗後繼續更新，可能覆蓋原有憑證

**位置**

- `DatasourceService.java:299-311,343,1124,1246-1255`

`decryptSecretsSafely()` 遇到解密錯誤就回傳空 Map。後續一般更新仍可能將空白或不完整的機密設定重新加密寫入。

**影響**　主金鑰部署錯誤、既有密文損壞時，普通資料更新可能進一步造成原憑證遺失。

**建議**　解密失敗必須終止更新並保留原密文。公開查詢、一般更新及明確的憑證重設應分開處理。

## P0-10　Flink 冷啟動尚未完成特徵載入就可能消費事件

**位置**

- `BdpDynamicFeatureJob.java:218-253`
- `DynamicDimensionFanoutFunction.java:38-75`
- `DynamicFeatureComputeFunction.java:439-493,581-587`

Compute 的 `open()` 雖同步取得 metadata snapshot，`hydrateFromSnapshot()` 主要載入 lookup、offset 與切點，沒有完成特徵路由及腳本初始化。

Fanout 本身沒有同步載入首輪特徵。Kafka Source 與 metadata Source 獨立執行，事件先抵達時可能沒有任何可匹配的特徵。這些事件的 offset 卻已經被記錄。

**影響**　啟動期間可能永久漏算事件，甚至仍通過追平閘門。

**建議**　Fanout 和 Compute 都應具備同步初始化及就緒屏障，首輪完整特徵與腳本就緒前不得確認事件進度。

## P0-11　`endOffsetsAtLaunch` 追平判斷依賴 JVM 靜態變數

**位置**

- `RunProgressRegistry.java:20-54`
- `DynamicDimensionFanoutFunction.java:44-46`
- `DynamicFeatureComputeFunction.java:716-744,784-802`
- `BdpKafkaRecordDeserializationSchema.java:92-94,108-124`

追平判斷依靠 JVM 內的 `ConcurrentHashMap` 和各 subtask 的局部最大 offset。

多 TaskManager 場景中，這些 JVM 不共用記憶體。另一方面，Fanout 在實際計算完成前就會推進共享 offset；空訊息或解析失敗的紀錄則不會產生進度事件。

**影響**　可能永久卡在 `REPLAYING`，也可能在計算結果尚未納入 checkpoint 前提早宣告追平。

**建議**　從 Kafka Source 的實際分區消費位置取得進度，透過 Flink coordinator 或受 checkpoint 一致性保護的分散式狀態聚合，再以對應 checkpoint 完成結果決定就緒。

## P0-12　恢復舊 checkpoint 時，追平狀態未按 attempt 隔離

**位置**

- `DynamicFeatureComputeFunction.java:243-269,334-375,545-553,750-775`

`CatchupGateSnapshot` 未記錄 `attemptId` 或啟動 offset 快照身份。恢復時直接合併舊 `onlineAckDelivered`、`postCatchupCheckpointCompleted` 與 checkpoint ID。

其中任何一個 union state 已標示完成，就可能令恢復後的 subtask 繼承完成狀態。

**影響**　新 attempt 使用舊 savepoint 時，可能沿用不屬於本次啟動的就緒判斷，並以新 attempt 身份發送過早的成功 ACK。

**建議**　持久化 attempt、啟動快照版本及各 subtask 的進度身份。跨 attempt 恢復時保留必要業務狀態，重新執行本次追平及 ACK 協議。

> 此項確認的是 runtime 側舊狀態污染風險。服務端 ACK 聚合交易屬本輪排除範圍。

## P0-13　401／403 撤銷與 metadata 更新只在局部 JVM 生效

**位置**

- `BdpDynamicFeatureJob.java:225-230`
- `HttpMetadataPoller.java:50-56`
- `TransientRuntimeCredentialManager.java:41-48,74-91,138-175,220-233`
- `RoutingFeatureFlinkSink.java:109-138,234-251`
- `FeatureAckReporter.java:59-67`

Metadata polling source 的 parallelism 固定為 1，憑證快取及撤銷 hook 則是 JVM singleton。

其他 TaskManager 的 sink 可以持續讀取自己的快取，缺少相同的週期更新及過期檢查。ACK 取得 401／403 時也只有重新拋出例外，沒有統一觸發撤銷處理。

**影響**　無法保證所有 sink 在撤銷後立即停寫，也無法保證動態新增或移除的授權在所有 TM 一致生效。

**建議**　每個 TM 維持可更新且有明確過期時間的 workload context。統一處理撤銷、停止寫入、清除機密與作業失敗傳播。

## P0-14　相同 `configVersion` 下可能沿用舊 sink 或 lookup

**位置**

- `DatasourceService.java:526-546`
- `ResolvedDatasourceSpec.java:59-69`
- `RoutingFeatureFlinkSink.java:152-181`
- `HBaseLookupProvider.java:159-176`
- `HttpMetadataPoller.java:89-97`

已綁定集群的 DTO 主要傳遞集群 `configVersion`，沒有將數據源本身的版本完整帶入 client 身份。

Sink 重用條件只比較 `configVersion`。切換到另一個版本號相同的集群、調整數據源憑證或資料庫時，可能繼續使用舊 client。

**建議**　client 身份至少包含 `datasourceId + datasourceVersion + clusterCode + configVersion`，任何影響目標位置或認證的異動都應觸發排空與重建。

## P0-15　亂序事件可能令最新視窗結果倒退

**位置**

- `DynamicFeatureComputeFunction.java:615-623,685-712`
- `TimeBucketWindowView.java:87-111`
- `HBaseFeatureSink.java:78-95`

視窗計算以當前收到事件的 `eventTimeMs` 為視窗終點。較晚抵達的舊事件會重新計算較早視窗，隨後使用目前系統時間輸出至相同儲存鍵。

**影響**　即使重播事件均已入桶，最後保存的值仍可能是較早時間點的結果。

**建議**　為每個特徵與維度鍵維護單調前進的有效視窗終點。遲到事件可以修正有效時間桶，但不得讓最新輸出時間倒退。

## P0-16　切版起讀參數缺少權威水位與視窗長度驗證

**位置**

- `ComputeJobService.java:59-69,156-160,176-184`
- `BdpDynamicFeatureJob.java:267-274`
- `DynamicFeatureComputeFunction.java:856-861`

提交端直接接受 `cutoverTs`、`maxWindowLookbackMs`、`maxOutOfOrdernessMs`，其中 lookback 預設為 0。目前已完成模組側未見必要的離線水位證明或視窗最大回溯需求驗證。

當重播起點不大於 0 時，又會退回一般 Kafka offset 策略。

**影響**　視窗可能少讀應重建的歷史桶，累計型也可能出現離線基準與即時重播間的缺口。

**建議**　切版提交應要求已驗證的切版計畫，核對離線水位、特徵回溯需求、重播起點和分區快照。缺少必要證據時拒絕切版。

---

# 二、P1 — 功能錯誤與規格行為缺漏

| 編號 | 檔案與行號 | 問題與修正建議 |
|---|---|---|
| P1-01 | `ComputeJobsPage.tsx:217-230`、`ComputeJobService.java:176-184` | **UI 建立作業會被後端拒絕。** UI 固定送出 `autoUploadJar`、`defaultStorageType`，後端允許清單沒有這兩個欄位。移除失效選項並統一提交契約。 |
| P1-02 | `SessionRestFlinkJobSubmitter.java:39-48`、`ControlPlaneClientConfig.java:80-100`、`bdp-platform.service:20` | **Session REST token 檔案可達性未閉合。** 控制面建立本機絕對路徑，遠端 JM／TM 直接讀取相同路徑，部署產物未建立相應共享機制，systemd 還使用 `PrivateTmp=true`。應提供受保護的分發機制及重啟恢復流程。 |
| P1-03 | `ApplicationFlinkJobSubmitter.java:21-30`、`BuiltInComponentPlugins.java:166-198`、`AdminPage.tsx:1505-1510` | **Application mode 必填設定無法由動態表單完成。** 提交器要求 `providedConnectorsVerified=true`，Flink plugin schema 卻未定義此欄位。補齊 schema、前端表單與驗證契約。 |
| P1-04 | `KubernetesApplicationFlinkJobSubmitter.java:23-38`、`flink-rbac.yaml:23-31`、`Dockerfile:49-78` | **K8s 提交器與部署產物不一致。** 提交器依賴 `kubectl` 建立 Secret，目前 Role 未授予相應操作，server 映像亦未提供所需 CLI。應提供可執行的提交環境及最小必要權限，並處理 Secret 終止清理。 |
| P1-05 | `ApplicationFlinkJobSubmitter.java:37-48,59-62`、`YarnApplicationFlinkJobSubmitter.java:31-35`、`KubernetesApplicationFlinkJobSubmitter.java:34-38` | **Application mode 缺少遠端識別補全。** CLI 未回傳 JobID 且尚無 REST URL 時，查詢及取消可能一直無法確認。應依 external application ID 補查 REST URL、JobID，並提供人工對帳入口。 |
| P1-06 | `KafkaClientPropertiesFactory.java:71-77,149-178`、`ComputeJobService.java:153` | **GSSAPI keytab 租約遺失。** `buildProperties()` 只取 properties，未保留及關閉 `BuiltKafkaConfig`。此外 JAAS 內的控制面本機 keytab 路徑不代表遠端 TM 可用。應明確管理租約及遠端具象化生命週期。 |
| P1-07 | `FeatureAckReporter.java:59-79`、`DynamicFeatureComputeFunction.java:759-771` | **ACK 重試耗盡後仍視為已送達。** `onlineAckDelivered` 在傳送前設為 true，reporter 重試失敗沒有通知呼叫端。應以服務端確認為成功條件，持久化待補送 ACK，並支援冪等重送。 |
| P1-08 | `KafkaLaunchSnapshotService.java:28-34` | **Kafka retention 判斷會誤報。** `requestedOffset <= earliestOffset` 無法單獨證明歷史資料已過期，查不到 timestamp offset 時也可能回傳負值。應區分空分區、首次有效資料、查無結果及實際保留不足。 |
| P1-09 | `V1__init_bdp_schema.sql:49,99`、`V3__environments_clusters_security_rbac.sql:115-117,287-288` | **Legacy migration 欄位容量不足。** 原 JobID 允許 128 字元，加上 `legacy-migrated-` 後最長 144 字元，目標欄位只有 128。擴充識別欄位或採固定長度、可追溯的映射鍵。 |
| P1-10 | `DatasourceService.java:101-103,871-901`、`BdpDatasourceEntity.java:58`、`V3__environments_clusters_security_rbac.sql:173` | **Topic 長度驗證與 DB 不一致。** Kafka 驗證接受 249 字元，保存的 `table_name` 最多 128 字元。統一 API、Entity、DDL 及座標鍵容量。 |
| P1-11 | `ClusterModuleConfig.java:69-75,93-112,124-133`、`ComponentPluginRegistry.java:53-55` | **Spring 自動註冊會靜默忽略重複插件。** Registry 自身會拒絕重複，裝配流程卻先跳過已存在的 `typeCode`。應在啟動時明確拒絕衝突並列出來源。 |
| P1-12 | `App.tsx:316-341,359-365,1094-1096`、`client.ts:191-196` | **環境重新協調未走完整切換流程。** 停用、刪除或重新取得環境清單導致環境改變時，沒有同步遞增 epoch、取消舊請求及清空資料。另需合併呼叫端 signal 與全域環境 signal。 |
| P1-13 | `worker_server.py:80-94,533-546` | **`template_digest` 接受兩套正規化結果。** Worker 同時接受 LF 正規化後原文與 `.strip()` 後摘要。應固定唯一 UTF-8 正規化契約，並令驗證、回傳與稽核使用相同摘要。 |
| P1-14 | `worker_server.py:154-157,176-195,668-683` | **逾時程序組清理存在缺口。** 父程序已結束時直接返回，未確認同程序組的子程序是否仍存活。應獨立保存程序組身份並驗證整組已終止。 |
| P1-15 | `bdp-backfill-worker.service:49-51`、`bdp-worker-egress.nft:23-36` | **Linux 雙層網路允許清單不一致。** nftables 包含 DNS `10.0.0.2` 與 HBase `10.20.40.*`，systemd IP 白名單沒有涵蓋，可能造成授權服務無法使用。由同一份部署設定產生兩層規則。 |
| P1-16 | `ClusterService.java:187-195,296-301,821-829`、`V3__environments_clusters_security_rbac.sql:48-59` | **每環境／類型唯一預設集群缺少並行保證。** 目前先查詢再清除，DB 沒有對應的唯一性約束。應使用固定鎖定對象及資料庫唯一性機制，補並行建立及切換測試。 |

---

# 三、P2 — 測試缺口與可維護性

| 編號 | 檔案與行號 | 問題與修正建議 |
|---|---|---|
| P2-01 | `V3SchemaFlywayValidateTest.java:36-38,80-87,124-159` | 歷史 ACK 測例已涵蓋三個遠端 JobID，但缺少最大長度、只有 compute job 而沒有 ACK 的遠端 ID，以及 MySQL 實際引擎自動化案例。 |
| P2-02 | `V2CutoverSecurityAndRoutingMiniClusterTest.java:209,321,1030,1484` | 核心重播測試主要使用單平行度，且用 `Thread.sleep(220L)` 等待廣播。應增加多 TM、多分區、空分區及刻意延遲 metadata 的測試。 |
| P2-03 | `V2CutoverSecurityAndRoutingMiniClusterTest.java:728-755,1035-1056` | 機密掃描已有良好基礎，但 checkpoint 測試使用替代事件 Source。應增加帶測試用 JAAS／PEM 的真實 Kafka Source 序列化、JobGraph 及 checkpoint 驗證。 |
| P2-04 | `FlinkSubmittersTest.java:78-94` | Session REST 測試由提交端本機直接讀回 token 檔案，不能證明遠端 JM／TM 或獨立檔案系統可取得憑證。增加跨程序及不同檔案掛載條件的契約測試。 |
| P2-05 | `ComputeJobService.java:25-35,145-189`、`AttemptPersistenceService.java:24-68` | 多個狀態判斷及資料異動壓縮在單行，狀態轉移規則分散。建議拆分方法、集中狀態轉移表與錯誤碼，讓交易邊界更容易審查。 |

---

# 四、指定重點核對結果

## 4.1　密鑰是否可能進入日誌、checkpoint、資料庫或 CLI

| 檢查點 | 結果 | 審查判斷 |
|---|---|---|
| AES-256-GCM、缺少主金鑰 fail-fast | ✅ 符合 | `SecretCipher.java:88-94,225-248`，安全模式缺金鑰會拒絕初始化。 |
| 公開 API 機密遮蔽 | ⚠️ 部分符合 | `secretConfig` 有遮蔽，`connectionConfig` 的機密邊界仍有 P0-08。 |
| `attemptToken` 直接寫入 CLI | ✅ 已完成路徑符合 | `RuntimeArguments.java:23-34`、`ControlPlaneClientConfig.java:73-77`，新提交路徑沒有直接傳入原始 token。 |
| `attemptToken` 寫入服務身份表 | ✅ 符合 | `ServiceIdentityService.java:36-43` 保存 token hash，回傳物件也有覆寫 `toString()`。 |
| 新提交 `job_config_json` | ✅ 有明確限制 | `ComputeJobService.java:176-185` 採允許清單，`RuntimeArguments.java:14-21` 另驗證回調 URL。 |
| 歷史 `job_config_json` 清理 | ⚠️ 未完整證實 | `UpgradeBackfillRunner.java:466-515` 處理 Flink 集群關聯，未見相應歷史作業設定清理。 |
| BroadcastState | ⚠️ 部分符合 | `ControlBroadcastEvent.java:51-100` 已移除獨立 secret map，仍依敏感鍵名稱過濾其他設定。 |
| Kafka JAAS／PEM | ⚠️ 待補證據 | `BdpDynamicFeatureJob.java:191-216` 將完整 Kafka properties 傳入 Source builder。應分別驗證 JobGraph 與 checkpoint，不能將兩者視為同一種持久化內容。 |
| Doris 錯誤訊息 | ⚠️ 待改善 | `DorisFeatureSink.java:180,187,222` 直接拼入遠端 response body，建議改用允許欄位組合的錯誤訊息。 |
| Worker 子程序 | ✅ 主要路徑符合 | `worker_server.py:616-650,685-692` 密碼透過受限制的環境變數傳遞，輸出有遮蔽處理。 |

**總評**　目前不能簽核「全鏈路零密鑰洩漏」。本輪沒有讀取實際 `.env`、機密值或執行期日誌，因此也不宣稱已發生外洩。

## 4.2　跨環境引用是否全部被拒

**未能全部通過。**

已確認的正面實作包括：

- `EnvironmentContextResolver.java:60-77,146-159` 有 mutation header 及環境一致性檢查。
- `ComputeJobService.java:88-115` 有來源、sink、集群及狀態驗證。
- `DatasourceService.java:497-509` 有數據源與集群的雙重環境檢查。
- `ExplorerClusterRegistry.java:289-295` 有直接集群引用的環境驗證。

但 P0-01、P0-03、P0-04、P0-05 仍會使實際寫入位置與環境資源所有權不一定一致。

## 4.3　`PENDING_VERIFICATION` 是否可被繞過

**是，尚未形成完整閉環。**

主要問題為：

- Explorer 寫入未要求完整實體驗證。
- 停用集群修改端點後可能沿用舊實體 ID。
- Application mode 以設定驗證結果產生 synthetic ID。
- 維護閘門可能過早解除。

正常 `ComputeJobService.validateBindings()` 路徑的 `ACTIVE + physicalVerified` 判斷本身是正確的。

## 4.4　ACK 是否可能被舊 attempt 污染

| 層次 | 判斷 |
|---|---|
| V3 歷史 ACK 遷移 | ✅ 採相異遠端 JobID 映射，未統一填入常數 attempt |
| ACK 唯一鍵 | ✅ `V3__environments_clusters_security_rbac.sql:331-335` 已包含 attempt |
| 服務身份驗證 | ✅ `ServiceIdentityService.java:50-64` 有 active attempt 一致性檢查 |
| Runtime ACK DTO | ✅ `DynamicFeatureComputeFunction.java:901-915` 有 attempt、版本、subtask 欄位 |
| Runtime checkpoint 恢復 | ❌ P0-12，舊追平狀態可能影響新 attempt |
| ACK 送達保證 | ❌ P1-07，重試失敗可能被視為已送達 |
| 服務端 SUCCESS／FAILED 聚合 | ⏸ 依指定範圍排除，未審查 |

因此，**歷史唯一鍵的設計方向正確，但執行期 attempt 隔離尚不能整體簽核。**

## 4.5　`LIFETIME` 守衛是否誤套用於視窗特徵

**此項核心分支符合規格。**

`DynamicFeatureComputeFunction.java:601-623,670-682` 已將忽略及 baseline 載入限制於 `LIFETIME`。

| 特徵類型 | `eventTime <= cutoffTs` 一律忽略 | 載入 scalar baseline |
|---|---|---|
| `LIFETIME` | 是 | 是 |
| `ROLLING` | 否 | 否 |
| `TUMBLING` | 否 | 否 |
| `PERIOD_COMPARE` | 否 | 否 |

但整體切版仍受 P0-10～P0-16 影響。特別是起讀水位、亂序輸出、分散式追平及恢復後的閘門身份。

## 4.6　Java 與 Python `template_digest` 是否逐位元組一致

**無法判定兩端一致，Python 端已確認存在雙重接受規則。**

`worker_server.py:80-94,533-546` 的 canonical 計算順序為：

1. CRLF 及 CR 轉換為 LF。
2. 執行 Python `.strip()`。
3. UTF-8 編碼。
4. SHA-256 小寫十六進位摘要。

實際在記憶體內執行該檔案的三個摘要函式，結果如下。

| 測例 | Canonical 結果 | Worker 接受的摘要數量 |
|---|---|---:|
| `x = 1` | `x = 1` | 1 |
| `x = 1\r\n` | `x = 1` | 2 |
| `  x = 1\r\n` | `x = 1` | 2 |
| 前置 NBSP、尾端 LF | `x = 1` | 2 |

以上四組 canonical 摘要前 12 位皆為 `8ff436def145`，但後三組還接受未經 `.strip()` 的另一個摘要。

建議建立跨語言共用的 golden vectors，明確定義 BOM、CRLF、尾端換行、空白字元及 Unicode 處理方式。Java 端留待下一輪 `platform-feature-center` 專項審查。

---

# 五、已符合或方向正確的實作

以下項目值得保留，修復時不必全面重寫。

| 模組 | 已確認的實作 |
|---|---|
| Flyway | V3 依遠端 JobID 建立 `LEGACY_MIGRATED`，並以新唯一鍵保留多次歷史部署 ACK。 |
| Plugin SPI | `ComponentPluginRegistry`、`ComponentOpsRegistry` 本身具備重複類型拒絕能力。 |
| SecretCipher | AES-GCM envelope、遮蔽值保留及安全模式缺金鑰拒絕初始化。 |
| HBase | `HBaseConfigurationFactory.java:168-175,657-674` 使用獨立 UGI、`doAs` 和 TGT 續期。 |
| Cluster | 更新與探測已引入悲觀鎖，健康狀態和設定版本分離。 |
| Ops | `ComponentOpsService.java:26-58` GET 使用快取資料，主動探測已拆至 POST。 |
| Attempt | `AttemptPersistenceService.java:24-45` 使用 `REQUIRES_NEW`，遠端提交前完成 attempt 持久化。 |
| 防雙寫 | `ComputeJobService.java:46-48` 及 `AttemptPersistenceService.java:27-30` 具有雙層未結案 attempt 檢查。 |
| 取消狀態 | `FlinkRestOperations.java:27-29` 需要實際確認 `CANCELED`，未單憑 HTTP 接受結果宣告取消。 |
| Flink runtime | 五個 `*-v2` UID、Topic 映射、拒絕重複 Topic 與非正數 datasource ID。 |
| Doris | `DorisRedirectValidator.java:58-104` 已檢查 HTTPS 降級、host、port。 |
| UI | `client.ts:172-203` 正確合併 headers，登入／登出刷新 CSRF，`/admin` 有非管理員阻擋畫面。 |
| Worker | TLS 啟動策略、mTLS 支援、子程序環境白名單、逾時處理與輸出遮蔽已有實作。 |
| Deploy | Docker 三網路、FORWARD／INPUT 雙鏈、Helm Worker NetworkPolicy 及 systemd 隔離產物均已具備。 |

---

# 六、建議修復順序

| 優先批次 | 修復項目 | 完成條件 |
|---|---|---|
| 1 | P0-01～P0-07 | 集群驗證、跨環境座標、交易回滾與升級維護閘門完整閉合 |
| 2 | P0-08～P0-09 | 機密儲存邊界明確，解密失敗不破壞原始資料 |
| 3 | P0-10～P0-16 | 多 TM 冷啟動、撤銷、重播、checkpoint 恢復及亂序計算正確 |
| 4 | P1-01～P1-08 | UI 作業提交、Session REST、Application mode 及 ACK 補送契約一致 |
| 5 | P1-09～P1-16、P2 | 完成 schema 邊界、部署設定、摘要規格及回歸測試 |

## 最終判定

> **`NEEDS FIX`**
>
> - 殘留 P0：**16**
> - 殘留 P1：**16**
> - 殘留 P2：**5**

本次判定未包含 `platform-feature-center/**`、Wave 4 或 Wave 5 的待實作內容。即使排除這些項目，現有 Wave 1～3 仍有足以影響資料正確性及環境隔離的阻擋性問題，尚不符合 `READY FOR WAVE 4`。