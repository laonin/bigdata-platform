# 第二輪實作複審報告 — v2.6

**審查結論：NEEDS FIX**

F1～F5 已修復大部分首輪問題，包括實體座標引用、HBase 探測隔離、Flink 冷啟動、ACK 補送、試跑隔離及摘要正規化。但仍有影響切版資料正確性與升級可用性的跨模組問題，建議修正後再進入 Wave 4。

## 一、審查摘要

| 項目 | 數量 |
|---|---:|
| 首輪 P0／P1 審查總數 | 43 |
| 已修正 | 34 |
| 部分修正 | 8 |
| 未修正 | 0 |
| 修正引入新問題 | 1 |
| **第二輪殘留 P0** | **3** |
| **第二輪殘留 P1** | **13** |
| 第二輪 P2 | 3 |

第二輪缺陷依根因合併、重新評級，包含首輪未完全解決的問題及新增發現，未重複計數。

### 審查方式與限制

- 依據指定變更的 `design.md` 及七份 delta spec。
- 唯讀檢查 Java、TypeScript、Python、Flyway SQL、部署產物及回歸測試。
- 現有 43 份 Surefire 報告共 206 項測試，205 通過、1 跳過。跳過的是 Session REST 活體提交測試。
- 在記憶體內執行 Python Worker 正規化與摘要函式，**9／9 組 golden vectors 通過**。
- 未修改任何專案檔案，未重新執行 Maven、npm、Flyway 或會建立暫存檔的 Java 測試。
- 工作目錄沒有 Git 儲存庫資訊，因此新增問題的歸因以首輪報告與現行實作對照為準，無法逐 commit 證明引入時間。
- 已排除指定的 Wave 4／5 待辦。安全部分核對既有防護實作與測試證據，未進行漏洞探索或繞過測試。

---

# 二、第一輪問題核對表

以下 `C` 代表 Core Modules，`F` 代表 Feature Center。檔案位置使用可辨識的檔名及實際行號。

## 2.1 Core Modules — P0

| 編號 | 首輪問題 | 狀態 | 實作證據 |
|---|---|---|---|
| C-P0-01 | Explorer 寫入驗證 | 已修正 | `ExplorerClusterRegistry.java:278-319`、`KafkaExplorerService.java:191-213,499-510`、`ClusterService.java:821-828`，統一驗證與 Topic 座標預約。 |
| C-P0-02 | 端點異動沿用舊驗證 | 已修正 | `ClusterService.java:335-385`、`LiveClusterPhysicalProber.java:291-302`，清除舊實體 ID，無 REST URL 不再產生 synthetic ID。 |
| C-P0-03 | 集群換鎖與數據源並行異動 | 已修正 | `ClusterService.java:255-257,789-805`、`DatasourceService.java:203,278,814-871`，使用共同鎖及失敗回滾。 |
| C-P0-04 | 共用座標單一 owner | 已修正 | `V3__environments_clusters_security_rbac.sql:64-85`、`StorageCoordinateLockService.java:174-185,230-249`，獨立引用表及最後引用釋放。 |
| C-P0-05 | HBase namespace 不一致 | 已修正 | `HBaseTableName.java:7-30`、`DatasourceService.java:926-940`、`ResolvedStorageSpecDto.java:107-113`、`StorageCoordinateLockService.java:72-75`。 |
| C-P0-06 | HBase 探測快取回滾 | 已修正 | `LiveClusterPhysicalProber.java:149-151`、`HBaseConfigurationFactory.java:174-181`、`ClusterService.java:326-332`，獨立 probe context 與提交後排空。 |
| C-P0-07 | 升級維護閘門提前解鎖 | **修正引入新問題** | `MaintenanceGateService.java:38-40`、`UpgradeBackfillRunner.java:275-304,349-370` 已統一 diagnostics，但停用集群與缺欄族的遷移仍有問題，見 R2-05、07。 |
| C-P0-08 | 公開設定與機密設定邊界 | 已修正 | `BuiltInComponentPlugins.java:63,141,208,275`、`ClusterService.java:881-885,907-918`、`UpgradeBackfillRunner.java:382-398`，內建 schema 拒絕未知欄位並處理舊資料。 |
| C-P0-09 | 解密失敗覆蓋原憑證 | 已修正 | `DatasourceService.java:303-315,1254-1262`，解密失敗終止更新。`DatasourceMultiEnvIntegrationTest.java:679-706` 有保留密文測例。 |
| C-P0-10 | Flink 冷啟動漏載特徵 | 已修正 | `DynamicDimensionFanoutFunction.java:47-60`、`DynamicFeatureComputeFunction.java:491-527`，同步載入路由及編譯腳本。 |
| C-P0-11 | 分散式追平依賴 JVM 靜態變數 | **部分修正** | `WorkloadKafkaSource.java:162-203`、`BdpKafkaRecordDeserializationSchema.java:121-146`、`DynamicDimensionFanoutFunction.java:62-89`，已改進度標記，但仍有稀疏 offset 問題，見 R2-10。 |
| C-P0-12 | Restore 繼承舊 attempt 就緒狀態 | 已修正 | `DynamicFeatureComputeFunction.java:375-412`，owner 包含 attempt、起讀計畫、offset、subtask 及平行度。測試見 `V2CutoverSecurityAndRoutingMiniClusterTest.java:451-489`。 |
| C-P0-13 | 撤銷只在局部 JVM 生效 | 已修正 | `WorkloadSession.java:16-43`、`RoutingFeatureFlinkSink.java:125-184`、`FeatureAckReporter.java:65-67`，各工作算子有獨立更新及撤銷處理。 |
| C-P0-14 | 相同 configVersion 重用舊 client | 已修正 | `ResolvedDatasourceSpec.java:59-72`、`StorageIdentity.java:20-40`、`RoutingFeatureFlinkSink.java:147-171,213-228`、`HBaseLookupProvider.java:139-184`。另有 R2-17 的版本欄位一致性問題。 |
| C-P0-15 | 亂序事件令視窗倒退 | 已修正 | `DynamicFeatureComputeFunction.java:440-442,760-792`，以單調遞增的 window end 計算。測試見 `V2CutoverSecurityAndRoutingMiniClusterTest.java:492-519`。 |
| C-P0-16 | 切版缺乏權威水位和回溯驗證 | **部分修正** | `ComputeJobService.java:156-182,497-518`、`ControlPlaneWorkloadClient.java:81-96`、`FeatureOnboardingService.java:621-657`，已建立證據傳遞，但證據與實際綁定仍未完整一致，見 R2-01、02、04。 |

**小計：13 已修正、2 部分修正、1 修正引入新問題。**

## 2.2 Core Modules — P1

| 編號 | 首輪問題 | 狀態 | 實作證據 |
|---|---|---|---|
| C-P1-01 | UI 作業建立契約 | 已修正 | `ComputeJobsPage.tsx:209-212`、`jobContracts.ts:3-8`、`JobOpsIntegrationTest.java:685-699`。 |
| C-P1-02 | Session REST token 檔案分發 | 已修正 | `AttemptFiles.java:25-46,76-95`、`SessionRestFlinkJobSubmitter.java:108-114`、`DEPENDENCY_MATRIX.md:46-49`，已有持久共享掛載及路徑映射。 |
| C-P1-03 | Application mode 必填設定 | 已修正 | `BuiltInComponentPlugins.java:181-213,321-325`、`jobContracts.ts:10-38`、`AdminPage.tsx:1515-1525`。 |
| C-P1-04 | K8s 提交與部署產物 | 已修正 | `Dockerfile:54-57`、`flink-rbac.yaml:23-35`、`KubernetesApplicationFlinkJobSubmitter.java:91-120`、`AttemptCleanup.java:89-136`。 |
| C-P1-05 | Application 遠端識別補全 | **部分修正** | `ApplicationFlinkJobSubmitter.java:138-159`、`ComputeJobService.java:385-447` 已有補查及人工入口，但無 REST URL 的集群仍無法完成正常提交，見 R2-08。 |
| C-P1-06 | GSSAPI keytab 租約 | 已修正 | `KafkaClientPropertiesFactory.java:76-87`、`ComputeJobService.java:526-543`、`AttemptFiles.java:49-73`，明確持有、發布、關閉及清理。 |
| C-P1-07 | ACK 失敗仍視為送達 | 已修正 | `FeatureAckReporter.java:60-82`、`ControlPlaneWorkloadClient.java:143-156`、`DynamicFeatureComputeFunction.java:833-855,991-999`。 |
| C-P1-08 | Kafka retention 誤判 | **部分修正** | `KafkaLaunchSnapshotService.java:94-104`、`KafkaLaunchSnapshotServiceTest.java:10-18`，消除部分誤報，但空且已截斷的分區仍有證據不足問題，見 R2-09。 |
| C-P1-09 | Legacy JobID 欄位容量 | 已修正 | `V3__environments_clusters_security_rbac.sql:128-130,285-332`、`BdpJobSubmissionAttemptEntity.java:35-42`，擴充至 144；`V3SchemaFlywayValidateTest.java:35-36,169-176`。 |
| C-P1-10 | Kafka Topic 長度 | 已修正 | `DatasourceService.java:100,912-924`、`BdpDatasourceEntity.java:58`、`V3__environments_clusters_security_rbac.sql:65,191`，249 字元測試見 `V3SchemaFlywayValidateTest.java:258-269`。 |
| C-P1-11 | Spring 忽略重複插件 | 已修正 | `ClusterModuleConfig.java:69-72,91-104,118-124`、`ComponentPluginRegistry.java:53-55,72-74`、`ClusterRegistryIntegrationTest.java:738-749`。 |
| C-P1-12 | 環境切換競態 | 已修正 | `App.tsx:303-361,1004`、`client.ts:115-121,173-176,205-220`，統一 epoch、取消請求及清空狀態。 |
| C-P1-13 | template_digest 雙重正規化 | 已修正 | `worker_server.py:80-85,584-601,763`、`ScriptDigestHelper.java:9-21`、`digest_golden_vectors.json:1-47`。 |
| C-P1-14 | 逾時程序組清理 | 已修正 | `worker_server.py:206-247,709-725`，保存 PGID、驗證程序組清理結果。 |
| C-P1-15 | Linux 雙層允許清單 | 已修正 | `bdp-backfill-worker.service:49-55`、`bdp-worker-egress.nft:27-38`，DNS、Doris、HBase 位址已對齊。 |
| C-P1-16 | 預設集群並行唯一性 | 已修正 | `V3__environments_clusters_security_rbac.sql:48-59`、`ClusterService.java:163,255,832-844`、`ClusterRegistryIntegrationTest.java:703-734`。 |

**小計：14 已修正、2 部分修正。**

## 2.3 Feature Center — P0／P1

| 編號 | 首輪問題 | 狀態 | 實作證據 |
|---|---|---|---|
| F-P0-01 | 試跑被視為正式回補 | 已修正 | `FeatureOnboardingService.java:403-435,530-540`、`OfflineBackfillDispatcher.java:73-84`、`featureConfirmation.ts:3-12`。試跑不保存正式特徵，草稿維持可審查。 |
| F-P1-01 | 普通 Doris 被當成 Sink | 已修正 | `FeatureSinkResolver.java:14-38`、`FeatureOnboardingService.java:839-844`、`CrossSourceMetadataRetriever.java:47-57`，業務流程要求明確 Sink ID 與類型。 |
| F-P1-02 | 來源與 Lookup 驗證 | 已修正 | `FeatureBindings.java:10-15`、`FeatureOnboardingService.java:678-684,846-868`、`OfflineDatasourceResolver.java:23-42,46-64`、`OfflineBackfillDispatcher.java:85-89`。 |
| F-P1-03 | Header／Body 環境一致性 | 已修正 | Feature Center `EnvironmentRequest.java:16-31`、`FeatureOnboardingController.java:64-67,90-109`、`AiFeatureDialogueController.java:64-99`。 |
| F-P1-04 | 確認與派發未重驗摘要 | 已修正 | `ScriptAuthorization.java:13-25`、`FeatureOnboardingService.java:338-339`、`LocalDevSubprocessBackfillExecutor.java:44`、`IsolatedWorkerBackfillExecutor.java:80-98`。 |
| F-P1-05 | REPLAYING／WARMING_UP 閘門 | **部分修正** | `FeatureOnboardingService.java:475-527,543-574` 已驗證 offset 與 checkpoint，且 WARMING_UP 不設 ONLINE；跨 attempt 的對外狀態仍有落差，見 R2-03。 |
| F-P1-06 | 離線水位及落後切點 | **部分修正** | `LiveFeatureStorageAccessor.java:88-113`、`OfflineBackfillDispatcher.java:55-65`、`FeatureOnboardingService.java:414-416,608-657` 已改用 ETL 完整水位；證據身份與歷史重建仍不完整。 |
| F-P1-07 | LIFETIME COUNT 少加基線 | 已修正 | `FeatureScriptGeneratorService.java:338-345`、`TimeBucketWindowView.java:119-143`、`DynamicFeatureComputeFunction.java:709-712`。實際 runtime harness 驗證 100＋3＝103。 |
| F-P1-08 | HBase 欄族不一致 | **部分修正** | `DatasourceService.java:533-537,1025-1036`、`LiveFeatureStorageAccessor.java:170-175`、`StorageIdentity.java:43-48` 已統一正常路徑，升級自建 Sink 仍缺設定，見 R2-05。 |
| F-P1-09 | ACK 及回應脫敏 | 已修正 | `FeatureOnboardingService.java:484-489,807-809`、`FeatureKnowledgeService.java:96-98`、`CrossSourceMetadataRetriever.java:73-76,89`、`FeatureIsolationIntegrationTest.java:387-403`。 |
| F-P1-10 | 對數與已編譯特徵不一致 | **部分修正** | `FeatureInspectionService.java:133-158,306-347,380-413` 已限制 SQL、使用實際欄位及 TUMBLING 時間桶；對數時機和 FX 契約仍待補足，見 R2-12、14。 |

**小計：7 已修正、4 部分修正。**

---

# 三、第二輪新問題及殘留缺陷

## P0 — 阻擋進入 Wave 4

### R2-01　已驗證的 LIFETIME 基線證據未綁定實際儲存座標

**位置**

- `FeatureOnboardingService.java:414-416,608-657,676-682`
- `DatasourceService.java:317-358`
- `ClusterAwareBaselineLoader.java:56-67,119-129,155-168`
- `DynamicFeatureComputeFunction.java:750-755,803-810`

目前正式回補完成後，主要持久化證據是 `verifiedCutoverTs`。`hasVerifiedBaseline()` 只比較特徵切點與摘要中的切點。

數據源可以更新集群、目標表或欄族並遞增版本。之後 metadata 會解析新目標，但原有基線的切點證據仍然成立。

若新目標沒有相應基線，BaselineLoader 會將缺失資料當作零，而 LIFETIME 仍然忽略切點以前的事件，形成歷史累計缺口。

**修正建議**

持久化不可變的基線證明，至少包含：

- Feature ID／version。
- 離線來源 ID、版本、實體集群、database、table。
- Sink ID、datasourceVersion、實體集群、table、columnFamily。
- 已完成切點及回補批次識別。

凡影響實際儲存位置的變更，應令原證明失效並要求重新回補，或完成經驗證的基線搬遷。

---

### R2-02　切版計畫未核對特徵來源是否包含在本次 Kafka 訂閱中

**位置**

- `ComputeJobService.java:108-146,156-167,256-271`
- `AttemptPersistenceService.java:79-99,109-115`
- `FeatureOnboardingService.java:621-652,673-684`
- `DynamicDimensionFanoutFunction.java:99-120,163-169`
- `DynamicFeatureComputeFunction.java:571-575,844-855`

`JobCutoverProvider.verify()` 按既有 Job ID 查詢特徵、基線及回溯需求，提交時則使用本次 request 的 `datasourceIds` 產生 Kafka 訂閱及 offset 快照。

兩個集合沒有完整比對。

例如作業原有特徵依賴來源 A，本次重新提交只選來源 B，控制面仍能為該作業取得特徵切版證據。Runtime 對 B 完成追平及 checkpoint 後，可以為已載入的 A 特徵回報就緒，但 A 的事件根本不在本次訂閱內。

**修正建議**

由提交端產生不可變的來源綁定快照，要求所有待上線特徵的 Kafka datasource、topic 及解析規則均包含於該快照。提交前與 Runtime 初始 metadata 載入時均需核對。

---

### R2-03　新 attempt 啟動後，舊 ONLINE 狀態仍可能對外顯示

**位置**

- `AttemptPersistenceService.java:88-105,140-151,154-185`
- `FeatureOnboardingService.java:475-527,688-699,798-825`
- `DynamicFeatureComputeFunction.java:559-575`
- `V3__environments_clusters_security_rbac.sql:134-142`

目前建立新 attempt 時更新 Job 與 Attempt 狀態，但未同步重設既有特徵的 ONLINE 狀態。

首個新 ACK 尚未抵達前，公開特徵查詢仍直接使用先前持久化的 `status`、`lifecycleStage`。

此外：

- ACK 聚合主要更新特徵表。
- 本輪未找到正式流程更新 attempt 的 `catchup_completed` 和 `post_catchup_checkpoint_id`。
- Runtime 的追平完成旗標屬整個算子，動態新增特徵有機會直接取得先前完成的 checkpoint ID。

因此 Feature、Attempt 與 Job 三者的就緒證據未完整同步。

**修正建議**

新 attempt 建立交易應同步初始化所屬特徵的就緒狀態，並以 `attemptId + featureVersion` 綁定 checkpoint 證據。ACK 聚合成功後，同交易更新對應的追平資訊。新增或升版特徵必須取得生效後的 checkpoint。

---

## P1 — 功能錯誤及跨模組契約缺口

| 編號 | 問題及證據 | 修正建議 |
|---|---|---|
| **R2-04** | **歷史 LIFETIME 缺少重新建立切版證據的流程。** `V3__environments_clusters_security_rbac.sql:218-240`、`FeatureOnboardingService.java:363-365,414-416,608-657`。舊特徵沒有 `verifiedCutoverTs`，正式切版會被拒絕，重新建立同碼特徵又受唯一鍵限制。 | 增加既有特徵重新編譯、正式回補、核對基線並更新證據的可重入流程，支援同作業共同切點。 |
| **R2-05** | **Upgrade 自建 HBase Sink 缺少 columnFamily。** `UpgradeBackfillRunner.java:612-636,652-663` 只填 ZK 及表名，`DatasourceService.java:534-536,1025-1036` 強制要求欄族。現有 `UpgradeBackfillRunnerIntegrationTest.java:198-210` 只驗證關聯及座標。 | 遷移時取得明確欄族，缺失則保留未決狀態。解鎖前使用正式 DTO resolver 驗證新建 Sink。 |
| **R2-06** | **DORIS_SINK 遷移未同步 Job 引用。** `UpgradeBackfillRunner.java:238-269,553-599,724-756` 更新 feature、draft 和 Flink 集群，但未重寫 `bdp_compute_job.sink_ids_json`。`ComputeJobService.java:303-316,467-471` 拒絕普通 DORIS Sink。 | 建立舊 Doris ID 至新 Sink ID 的明確映射，同步遷移 Job 引用，驗證所有保存的 Sink ID。 |
| **R2-07** | **完整升級流程可能被正常停用的集群永久阻擋。** `UpgradeBackfillRunner.java:349-370` 對所有非 ACTIVE 集群要求驗證成功且轉為 ACTIVE，`ClusterService.java:525-527` 明確保留 DISABLED。 | 探測範圍依必要且有效的綁定決定。保留管理員停用意圖，另列仍有有效引用的停用集群。 |
| **R2-08** | **Application mode 的遠端探索流程存在前置條件矛盾。** `LiveClusterPhysicalProber.java:291-302` 無 REST URL 時不予實體驗證，`ComputeJobService.java:205` 要求 ACTIVE，`ApplicationFlinkJobSubmitter.java:141-145` 又只在 URL 空白時探索。 | 為 YARN／K8s 提供可信的平台實體驗證機制，區分提交平台端點與每次 Application 的 REST URL。保留現有驗證閘門。 |
| **R2-09** | **Kafka 已截斷的空分區被直接判定為 retention 充足。** `KafkaLaunchSnapshotService.java:98-103`、`KafkaLaunchSnapshotServiceTest.java:11-17`。`earliest=end>0` 只能證明目前沒有保留紀錄，無法證明所需歷史曾完整保留。 | 將結果區分為充足、不足、無法證明。對切版所需歷史無法證明的分區維持 WARMING_UP，或使用額外證據確認。 |
| **R2-10** | **尾端 offset 不連續時可能永久卡在 REPLAYING。** `BdpKafkaRecordDeserializationSchema.java:131-135`、`WorkloadKafkaSource.java:173-188`、`DynamicFeatureComputeFunction.java:868-877`。除初始位置外，進度標記依賴收到 `offset >= end-1` 的實際紀錄。 | 由 Reader 的實際消費位置提供進度證據，處理尾端不可見紀錄、稀疏 offset 和長期無新事件的分區。 |
| **R2-11** | **正式回補失敗仍被前端視為發布成功。** `FeatureOnboardingService.java:405-425` 在 FAILED 分支仍保存 ID 並確認草稿；`featureConfirmation.ts:8-12` 對有 ID 的非試跑結果一律判為 published；`FeatureStudioPage.tsx:576-591,712-727` 顯示成功並清除草稿。 | 明確處理正式 FAILED 狀態，保留可重試入口，禁止 UI 將 FAILED 顯示為發布成功。 |
| **R2-12** | **合法 HBase namespace Lookup 無法完整通過編譯與對數。** `HBaseTableName.java:28-30` 產生 `namespace:table`，`FeatureScriptGeneratorService.java:842-846` 將完整名稱傳入 `FeatureBindings.java:18-21` 的 SQL identifier 驗證，`FeatureInspectionService.java:319-347` 亦使用同一名稱組 Doris JOIN。 | 分開保存 HBase 實體 Lookup 座標與離線 Doris 維度表映射，禁止混用兩種識別規則。 |
| **R2-13** | **HBase 完整表名容量未同步到特徵表。** `HBaseTableName.java:22-30` 允許最長 257 字元，`V3__environments_clusters_security_rbac.sql:191` 已擴充 datasource，但 `V1__init_bdp_schema.sql:79`、`BdpFeatureMetaEntity.java:70` 仍為 128。 | 同步擴充 `bdp_feature_meta.target_table` 與 Entity，補完整 namespace 最大長度確認測例。 |
| **R2-14** | **對數驗收缺少本次 attempt 就緒條件。** `FeatureInspectionService.java:119-158,231-249` 未核對 ONLINE、活躍 attempt、追平 checkpoint，仍可產生正式 PASSED 紀錄；`BdpFeatureVerifyLogEntity.java:18-42` 未保存 attempt 證據。 | 區分診斷對數與正式切版驗收。正式驗收須綁定 attempt、featureVersion、checkpoint 及對數時間邊界。 |
| **R2-15** | **UI 的自動套用作業語意與 metadata 查詢不符。** `FeatureStudioPage.tsx:2179-2188`、`zhTW.ts:281` 允許自動套用所有作業；`FeatureEnvironmentSupport.java:37-42` 接受 null jobId，但 `BdpFeatureMetaRepository.java:21`、`FeatureOnboardingService.java:673` 只查指定 Job ID。 | 明確要求選擇作業，或實作依來源匹配的自動綁定規則，並保證 ACK 與切版使用相同集合。 |
| **R2-16** | **Flink State TTL 與長期累計、同比回溯需求不一致。** `BdpDynamicFeatureJob.java:85` 預設 35 天，`DynamicFeatureComputeFunction.java:428-456` 對時間桶及基線狀態套用 TTL，`FeatureWindowLookback.java:13-16` 的 MOM／YOY 卻需要 60／390 天。 | 按特徵計算最小保留期限。LIFETIME 須提供不遺失累計量的持久化或重建策略，並在提交前驗證 TTL。 |

其中 R2-16 屬本輪額外發現的既有設計風險，無法確認由 F1～F5 引入。

## P2 — 一致性及驗收品質

| 編號 | 問題 | 證據與建議 |
|---|---|---|
| R2-17 | datasourceVersion 傳遞存在重複表示 | `ControlPlaneWorkloadClient.java:107-119` 將版本額外寫入 connectionConfig，`ControlBroadcastEvent.java:59-60` 又將 version 設為 configVersion。建議統一使用 `ResolvedStorageSpecDto.datasourceVersion`，明確區分集群及數據源版本。 |
| R2-18 | Session REST 活體測試預期與提交狀態不符 | `SessionRestFlinkJobSubmitter.java:128-131` 回傳 SUBMITTING，`ComputeJobAndComponentOpsLiveTest.java:133-140` 卻立即期待 RUNNING。現有 Surefire 報告中此測試被跳過。建議改為先驗證 SUBMITTING，再透過遠端同步確認 RUNNING。 |
| R2-19 | 預設集群只保證最多一個 | `ClusterService.java:190-198,302-306,426-440` 允許首筆指定非預設、取消唯一預設或刪除預設。DB 唯一性已正確實作。如規格要求非空集群集合必須恰有一個預設，需補原子遞補規則。 |

---

# 四、指定跨模組契約核對

## 4.1 離線水位證據

| 契約 | 結果 | 證據 |
|---|---|---|
| Doris ETL 完整水位 | 通過 | `LiveFeatureStorageAccessor.java:97-113` |
| 水位落後時定錨 | 通過 | `OfflineBackfillDispatcher.java:55-65` |
| JobCutoverProvider 提供證據 | 通過 | `JobCutoverProvider.java:4-7`、`FeatureOnboardingService.java:621-652` |
| Attempt 保存不可變起讀參數 | 通過 | `AttemptPersistenceService.java:90-97` |
| Bootstrap DTO 傳遞水位 | 通過 | `FlinkBootstrapSpecDto.java:27-32,108-113`、`ComputeJobService.java:502-508` |
| Runtime 驗證水位 | 通過 | `ControlPlaneWorkloadClient.java:85-95` |
| 最大回溯及起點驗證 | 通過 | `CutoverPlan.java:16-43,55-69` |
| 基線與當前實體儲存身份一致 | **未通過** | R2-01 |
| 起讀計畫涵蓋所有特徵來源 | **未通過** | R2-02 |
| 舊特徵重新取得證據 | **未通過** | R2-04 |

水位欄位與傳遞鏈已經存在。剩餘阻擋點是證據所對應的來源、目標及特徵版本。

## 4.2 datasourceVersion 與 columnFamily

正常業務路徑已形成以下傳遞鏈：

`DatasourceService` → `ResolvedDatasourceSpec` → `ResolvedStorageSpecDto` → `StorageIdentity` → Sink／Lookup／BaselineLoader。

`DatasourceMultiEnvIntegrationTest.java:707-730` 已涵蓋數據源獨立版本及欄族解析，`StorageAndDispatcherTest.java:88` 起亦測試非預設欄族。

主要缺口集中於 Upgrade 自建 HBase Sink、完整 namespace 及廣播版本欄位，對應 R2-05、12、13、17。

## 4.3 DRY_RUN_COMPLETED 狀態流轉

| 情境 | 現行結果 | 判定 |
|---|---|---|
| AI／手動預設試跑選項 | false | 通過 |
| 試跑成功 | DRY_RUN_COMPLETED，無正式 ID | 通過 |
| 試跑完成後草稿 | 保持 DRAFT_REVIEW | 通過 |
| 試跑進入 Runtime snapshot | 排除 | 通過 |
| 試跑後正式確認 | 重新驗證水位與寫入基線 | 通過 |
| 正式回補失敗的 UI 結果 | 仍可能顯示成功 | **未通過** |

`FeatureIsolationIntegrationTest.java:234-299,301-313` 有實質驗證預覽、正式回補及 snapshot 隔離。首輪 F-P0-01 可結案。

## 4.4 升級、引用計數及預設集群

| 項目 | 判定 |
|---|---|
| 普通 Doris 轉 DORIS_SINK | 已實作 |
| 同名不同資料庫的歧義阻擋 | 已實作 |
| Feature、Draft 的 Sink ID 回填 | 已實作 |
| Job `sink_ids_json` 同步回填 | 缺漏 |
| HBase 自建 Sink 欄族 | 缺漏 |
| bdp_storage_coordinate_ref 多引用 | 通過 |
| 最後引用釋放 | 通過 |
| 並行預設集群唯一性 | 通過 |

引用計數與並行唯一性具備實質回歸測試：

- `DatasourceMultiEnvIntegrationTest.java:731-756`
- `ClusterRegistryIntegrationTest.java:703-734,753-782`
- `V3SchemaFlywayValidateTest.java:245-269`
- `UpgradeBackfillRunnerIntegrationTest.java:263-310`

## 4.5 template_digest 唯一正規化

**判定：已修正。**

Java 與 Python 現在使用一致的正規化規則：

1. CRLF、CR 轉 LF。
2. 移除首尾指定 Unicode 空白。
3. UTF-8 編碼。
4. SHA-256 小寫十六進位摘要。

Worker 已移除額外接受未 strip 摘要的相容分支。

| Golden vector 類型 | Python 記憶體驗證 |
|---|---|
| 空字串、普通 ASCII | 通過 |
| 前後空白、CRLF | 通過 |
| NBSP、U+0085 | 通過 |
| 中文、Emoji、全形空白 | 通過 |
| BOM 保留 | 通過 |
| Unicode 分隔字元 | 通過 |
| Zero-width space 保留 | 通過 |
| 組合字元與預組字元 | 通過 |
| **合計** | **9／9** |

Java 共用向量測試位於 `test_digest_java.py:13-36`。該測試會建立暫存目錄及 class 檔案，因此本輪僅核對實作與測試內容，未重新執行。

---

# 五、安全紅線的既有防護核對

以下結果限定於既有防護契約、程式碼及回歸測試證據。

| 檢查項目 | 核對結果 | 證據 |
|---|---|---|
| 公開集群 API 遮蔽 | 已具備 | `ClusterService.java:881-885,907-918` |
| 數據源密文更新保護 | 已具備 | `DatasourceService.java:305-315,1254-1262` |
| ACK 與 Feature 錯誤訊息 | 已具備結構化處理 | `FeatureOnboardingService.java:484-489,807-809` |
| Doris 遠端錯誤內容 | 已改為受控訊息 | `DorisFeatureSink.java:180-187,221` |
| Attempt Token 持久化 | 保存 hash | `ServiceIdentityService.java:56-78` |
| CLI 原始 Token 禁止 | 已具備 | `BdpDynamicFeatureJob.java:80-82`、`ControlPlaneClientConfig.java:73-78` |
| Session／K8s／YARN 憑證注入 | 已具備對應機制 | `AttemptFiles.java:45-95`、`KubernetesApplicationFlinkJobSubmitter.java:84-113`、`YarnApplicationFlinkJobSubmitter.java:107-139` |
| BroadcastState | 已移除連線設定傳輸 | `ControlBroadcastEvent.java:51-64` |
| Kafka Source／JobGraph／checkpoint | 已有序列化防護測試 | `V2CutoverSecurityAndRoutingMiniClusterTest.java:639-641,943-987` |
| 新提交 job_config_json | 已具備允許清單 | `ComputeJobService.java:621-664` |
| 歷史 job_config_json | 缺少完整遷移驗收證據 | `UpgradeBackfillRunner.java:553-599` |
| 環境 Header／Body 核對 | 已具備 | `EnvironmentRequest.java:16-31`、`FeatureIsolationIntegrationTest.java:315-334` |
| Explorer 寫入驗證 | 已具備 | `ExplorerClusterRegistry.java:278-319`、`ExplorerMultiClusterIntegrationTest.java:213-242` |
| 未驗證來源及 Lookup 拒絕 | 已具備 | `FeatureIsolationIntegrationTest.java:347-359,458-472` |
| 401／403 撤銷及停止寫入 | 已具備 | `RuntimeContractTest.java:132-185`、`RoutingFeatureFlinkSink.java:125-184` |

相較第一輪，防護實作及測試覆蓋已有明顯改善。

本輪未讀取實際密鑰、`.env`、執行期機密內容或進行繞過測試，因此不對「全鏈路零外洩」「所有跨環境引用均已拒絕」「PENDING_VERIFICATION 絕對不可繞過」作無條件簽核。

---

# 六、建議修正順序

| 優先序 | 修正範圍 | 結案條件 |
|---|---|---|
| 1 | R2-01～03 | 基線身份、來源集合、attempt 就緒證據完全一致 |
| 2 | R2-04～07 | 舊資料可重新回補，所有遷移 Sink 可被正式 resolver 使用，維護閘門正確解除 |
| 3 | R2-08～10 | Application 提交契約及 Kafka 保留、稀疏分區追平正確 |
| 4 | R2-11～16 | 正式失敗狀態、namespace、對數驗收、作業綁定及 State TTL 一致 |
| 5 | R2-17～19 | 清理重複版本表示、修正測試預期、明確預設集群規則 |

# 七、最終結論

| 指標 | 結果 |
|---|---:|
| 首輪問題已修正 | 34／43 |
| 首輪問題完全修正率 | 79.1% |
| **殘留 P0** | **3** |
| **殘留 P1** | **13** |
| 殘留 P2 | 3 |
| **Wave 4 進入判定** | **NEEDS FIX** |

最重要的三個阻擋點為**基線證據與實際儲存身份、切版特徵與 Kafka 訂閱集合、跨 attempt 就緒狀態一致性**。

這三項都可能使系統在資料尚未正確重建時宣告特徵已就緒。建議優先完成修正及跨模組回歸，再進入 Wave 4。