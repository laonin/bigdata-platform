# 第三輪實作複審報告 — Wave 1～3 收斂簽核

**最終結論：`NEEDS FIX`**

本輪確認三條收斂軌已修復大部分第二輪缺陷，尤其是基線證明持久化、Kafka 訂閱綁定、Attempt 就緒重設、稀疏 offset 追平及長期累計狀態保存。

但仍存在可能造成歷史資料漏算、錯誤累計，以及資料未完整重建即宣告 `ONLINE` 的跨模組問題，暫不建議簽核進入 Wave 4。

## 一、審查摘要

| 指標 | 結果 |
|---|---:|
| 第二輪待複審項目 | 19 |
| 已修正 | **13** |
| 部分修正 | **6** |
| 未修正 | 0 |
| 完全結案率 | 68.4% |
| **殘留 P0** | **3** |
| **殘留 P1** | **3** |
| 殘留 P2 | 1 |
| Wave 4 進入判定 | **NEEDS FIX** |

缺陷數量按根因合併計算，包含本輪發現的跨模組契約問題，因此與部分修正項目數量不必相等。

### 審查方式與限制

- 依據指定變更的 `design.md`、v2.6 delta specs、`tasks.md` 及 `impl-review-r2-full.md`。
- 唯讀檢查 Java、TypeScript、Flyway SQL、Flink Runtime、回歸測試及既有 Surefire XML 報告。
- 現有 **44 份 Surefire 報告，共 227 項測試，226 通過、0 失敗、0 錯誤、1 跳過**。
- 跳過項目為 Session REST 活體提交測試 `launchesMultiSourceFlinkJobAgainstLiveFlinkRestApi`。
- 未重新執行 Maven、npm、Flyway 或其他可能產生檔案的測試。前端測試採原始碼契約核對，建置結果沿用你提供的背景資訊。
- 未修改任何專案檔案，未讀取 `.env` 或實際憑證。
- 已明確排除你指定的 Wave 4、Wave 5 與 Follow-up 工作。以下缺陷均限於現有 Wave 1～3 實作。

---

## 二、R2-01～R2-19 逐項結案核對表

以下行號均以目前工作目錄中的實際檔案為準。

### 2.1 第二輪 P0

| 編號 | 審查項目 | 狀態 | 程式碼與測試證據 |
|---|---|---|---|
| R2-01 | LIFETIME 基線證據綁定實際儲存座標 | 🟡 部分修正 | `BaselineEvidence.java:17-20,35-67` 已綁定特徵版本、來源、Sink、實體集群、欄族、切點及批次。`FeatureOnboardingService.java:447-480,910-914` 已重新驗證。但 Runtime 讀取基線仍未核對資料列版本及切點，見 R3-01。測試 `FeatureIsolationIntegrationTest.java:556-598`。 |
| R2-02 | 切版來源與 Kafka 訂閱集合一致 | 🟢 已修正 | `JobCutoverProvider.java:8-13`、`ResolvedDatasourceSpec.java:59-72`、`ComputeJobService.java:117-126,483-490`、`FeatureOnboardingService.java:784-803,831-853`、`WorkloadKafkaSource.java:78-94`、`BdpDynamicFeatureJob.java:126-136`。測試 `FeatureIsolationIntegrationTest.java:503-515`、`RuntimeContractTest.java:209-237`、`V2CutoverSecurityAndRoutingMiniClusterTest.java:518-536`。 |
| R2-03 | 跨 Attempt、Feature Version 就緒證據 | 🟡 部分修正 | `AttemptPersistenceService.java:120-129`、`FeatureOnboardingService.java:592-689,805-826,843-853` 已重設狀態並同步追平證據。`DynamicFeatureComputeFunction.java:919-944,966-985` 已按版本記錄 checkpoint 參與者。但熱新增特徵尚未證明自身歷史已重建，見 R3-03。測試 `FeatureIsolationIntegrationTest.java:503-554`、`V2CutoverSecurityAndRoutingMiniClusterTest.java:461-515,577-614`。 |

### 2.2 第二輪 P1

| 編號 | 審查項目 | 狀態 | 程式碼與測試證據 |
|---|---|---|---|
| R2-04 | 歷史 LIFETIME 重新建立切版證據 | 🟡 部分修正 | `FeatureOnboardingController.java:119-130`、`FeatureOnboardingService.java:484-559` 已提供原 ID 重編譯、升版和正式回補。`FeatureBackfillNotice.tsx:15-78` 已提供入口，但失效證明仍可能被 UI 隱藏，且舊基線資料未完全隔離。測試 `FeatureIsolationIntegrationTest.java:556-598`、`review-contracts.test.mjs:84-93,109-134`。 |
| R2-05 | Upgrade 自建 HBase Sink 欄族 | 🟢 已修正 | `UpgradeBackfillRunner.java:354-360,659-680,773-787` 已要求明確欄族及正式 resolver 驗證。`DatasourceService.java:479-535` 提供實際解析。測試 `UpgradeBackfillRunnerIntegrationTest.java:178-194,233-242`、`DatasourceMultiEnvIntegrationTest.java:707-730`。 |
| R2-06 | DORIS_SINK 遷移同步 Job 引用 | 🟢 已修正 | `UpgradeBackfillRunner.java:625-657,875-907` 已建立 ID 映射、驗證類型及重寫 `sink_ids_json`。測試 `UpgradeBackfillRunnerIntegrationTest.java:330-385`，尤其第 358～365 行驗證 Job、Feature、Draft 及重入。 |
| R2-07 | 停用集群永久阻擋升級 | 🟢 已修正 | `UpgradeBackfillRunner.java:375-412,448-455` 已依有效引用決定探測需求，保留 DISABLED。測試 `UpgradeBackfillRunnerIntegrationTest.java:247-273` 覆蓋無引用、有效引用及完整重試。 |
| R2-08 | Application mode 平台驗證及遠端探索 | 🟡 部分修正 | `FlinkEndpointResolver.java:133-151`、`LiveClusterPhysicalProber.java:291-319` 已獨立探測平台。`ApplicationFlinkJobSubmitter.java:141-155`、`FlinkRestOperations.java:21-26` 已分離 Application REST。但探測平台與 CLI 實際提交目標未建立一致性保證，見 R3-04。測試 `ClusterRegistryIntegrationTest.java:703-736`、`FlinkSubmittersTest.java:216-224,493-546`。 |
| R2-09 | 已截斷空分區 retention 判定 | 🟢 已修正 | `KafkaLaunchSnapshotService.java:94-108` 已區分三種 retention 結果，`earliest=end>0` 為 `UNPROVABLE`。`FeatureOnboardingService.java:634-635,661-673` 保留 WARMING_UP 閘門。測試 `KafkaLaunchSnapshotServiceTest.java:11-21`、`FeatureIsolationIntegrationTest.java:367-391`。 |
| R2-10 | 稀疏尾端 offset 永久卡住 | 🟢 已修正 | `WorkloadKafkaSource.java:169-238` 改用有界重播分片及實際位置完成證據，完成後接續 live split。`DynamicDimensionFanoutFunction.java:62-89`、`DynamicFeatureComputeFunction.java:993-1009` 負責分發及聚合。測試 `WorkloadKafkaSourceTest.java:43-111` 覆蓋稀疏、空 poll、跨越 launch end。 |
| R2-11 | 正式回補失敗被 UI 視為成功 | 🟢 已修正 | `FeatureOnboardingService.java:464-480`、`featureConfirmation.ts:5-28`、`FeatureStudioPage.tsx:602-631,736-763` 已識別持久化失敗結果並保留原 ID 重試。測試 `FeatureIsolationIntegrationTest.java:556-574`、`review-contracts.test.mjs:49-82,109-134`。 |
| R2-12 | HBase namespace Lookup 編譯與對數 | 🟢 已修正 | `CrossSourceMetadataRetriever.java:100-102`、`FeatureBindings.java:18-25`、`FeatureScriptGeneratorService.java:846-848`、`OfflineDatasourceResolver.java:57-67`、`FeatureInspectionService.java:356-358,384-386` 已分離實體表名及 Doris 映射。測試 `FeatureIsolationIntegrationTest.java:601-620`。 |
| R2-13 | HBase 完整表名容量 | 🟢 已修正 | `V3__environments_clusters_security_rbac.sql:193,221-223` 同步擴充至 257 字元，`BdpFeatureMetaEntity.java:95`、`HBaseTableName.java:22-30` 一致。測試 `FeatureIsolationIntegrationTest.java:601-615` 驗證最長名稱及知識庫保存。 |
| R2-14 | 正式對數驗收缺少 Attempt 就緒條件 | 🟡 部分修正 | `FeatureInspectionService.java:124-158,272-284` 已加入正式驗收閘門及持久化證據。`V3__environments_clusters_security_rbac.sql:230-234` 已補欄位。但實際比較未核對線上資料列版本，正式驗收仍允許非零誤差，見 R3-05。測試 `FeatureIsolationIntegrationTest.java:525-554`。 |
| R2-15 | UI 自動套用作業語意錯誤 | 🟢 已修正 | `jobContracts.ts:3-13`、`FeatureStudioPage.tsx:414-425,579-607`、`FeatureOnboardingService.java:427-434` 已要求正式發布綁定具體 Job。測試 `FeatureIsolationIntegrationTest.java:623-631`、`review-contracts.test.mjs:95-106`。 |
| R2-16 | State TTL 與長期累計、同比回溯不一致 | 🟢 已修正 | `JobCutoverProvider.java:15-17`、`ComputeJobService.java:123-129`、`RuntimeArguments.java:32` 已驗證並傳遞 TTL。`DynamicFeatureComputeFunction.java:377,457-486,880-896` 將 LIFETIME 基線與 delta 移出 TTL。測試 `JobOpsIntegrationTest.java:907-921`、`V2CutoverSecurityAndRoutingMiniClusterTest.java:540-573`。 |

### 2.3 第二輪 P2

| 編號 | 審查項目 | 狀態 | 程式碼與測試證據 |
|---|---|---|---|
| R2-17 | datasourceVersion 重複表示 | 🟢 已修正 | `ResolvedDatasourceSpec.java:75-88`、`ControlPlaneWorkloadClient.java:101-105`、`ControlBroadcastEvent.java:59-61,117-138` 已分離 datasourceVersion 與 configVersion，保留舊 DTO 相容回退。測試 `RuntimeContractTest.java:190-205`。 |
| R2-18 | Session REST 活體測試預期錯誤 | 🟢 已修正 | `SessionRestFlinkJobSubmitter.java:128-131` 回傳 SUBMITTING。`ComputeJobAndComponentOpsLiveTest.java:139-150` 已接受初始提交狀態並輪詢同步至 RUNNING。活體測試目前跳過，依本輪排除範圍不扣分。 |
| R2-19 | 預設集群只保證最多一個 | 🟡 部分修正 | `ClusterService.java:416-431,453-457` 已支援停用與刪除遞補，但 `ClusterService.java:230-238,300-309` 仍允許首筆明確非預設及取消唯一預設。測試 `ClusterRegistryIntegrationTest.java:742-795` 未覆蓋這兩個情境。 |

---

## 三、新增及殘留阻斷問題

### 🔴 P0 — 3 項

### R3-01　重新回補後仍可能讀取上一版本的基線

**關聯：R2-01、R2-04**

**規格依據**

- `design.md:34-38`
- `specs/cluster-aware-modules/spec.md:17-22`

**程式碼證據**

| 路徑 | 位置 |
|---|---|
| 重編譯、升版及重新回補 | `FeatureOnboardingService.java:548-557` |
| 正式基線證明 | `BaselineEvidence.java:17-20,54-67` |
| 回補結果寫入 | `OfflineBackfillDispatcher.java:94-112` |
| HBase／Doris 寫入 | `LiveFeatureStorageAccessor.java:117-154` |
| Runtime 基線讀取 | `ClusterAwareBaselineLoader.java:115-129,155-167` |
| LIFETIME 累加 | `DynamicFeatureComputeFunction.java:780-789,908-915` |

**問題**

目前 `baseline_proof_json` 已能證明本次回補使用的來源及目標座標，但實際儲存資料仍以 `featureCode + compositeKey` 定位。

重新回補只寫入本次返回的資料列。舊版本存在、本次回補結果中消失的 key，不會被清除或隔離。

Runtime 的 HBase 和 Doris BaselineLoader 也只讀取 `base_val`，未驗證該資料列的 `feature_version`、`cutoff_ts` 或批次。

例如：

1. Version 1 的使用者 U1 基線為 100。
2. 重新選擇較早切點，Version 2 回補結果沒有 U1。
3. 新批次成功，Version 2 取得合法的基線證明。
4. U1 出現一筆即時增量 5。
5. Runtime 仍可能讀出舊基線 100，算出 105，正確結果應為 5。

**現有測試缺口**

`FeatureIsolationIntegrationTest.java:562-579` 已允許零筆基線回補成功，但沒有預先建立舊版本資料，再驗證實際 BaselineLoader 的讀取結果。

**結案條件**

- 基線資料具備可驗證的版本、切點或批次隔離。
- Runtime 僅接受本次有效基線。
- 補上 HBase 與 Doris 的舊 key 消失、零筆回補及切點前移回歸測試。

---

### R3-02　既有作業重新提交可以略過切版重播計畫

**關聯：R2-02、R2-04、R2-16；本輪新增跨模組發現**

**規格依據**

- `design.md:34-38,63-67`
- `specs/cluster-aware-modules/spec.md:17-29`

**程式碼證據**

- `ComputeJobsPage.tsx:200-212`
- `jobContracts.ts:15-19`
- `ComputeJobService.java:117-150,167-178`
- `AttemptPersistenceService.java:105-123`
- `FeatureOnboardingService.java:796-803,843-850`
- `BdpDynamicFeatureJob.java:92,255-261,411-417`
- `WorkloadKafkaSource.java:149-165,188-203`

**問題**

`ComputeJobService` 目前只有在 request 的 `jobConfig` 含有 `cutoverTs` 時才呼叫 `verifiedReplay()`。

前端 `launchRequest()` 則固定建立：

```ts
jobConfig: { pollIntervalMs: 5000 }
```

因此，已完成回補且已有待上線特徵的既有作業，仍可在沒有切版計畫的情況下建立新 Attempt。

此時：

- 不計算共同切點與重播起讀時間。
- 不執行所需歷史區間的 retention 驗證。
- Runtime 預設採用 `committed-or-latest`。
- 如起始位置已達 launch end，Source 可立即發出追平標記。
- 新算子即使沒有重建歷史視窗及 LIFETIME 即時增量，仍可能在 checkpoint 後完成就緒。

`lifetimeDeltaState` 已正確移除 TTL，但新提交的空狀態仍需要可靠的歷史重建來源。

**現有測試缺口**

`JobOpsIntegrationTest.java:561-608` 驗證了明確提供 `cutoverTs` 的提交，`review-contracts.test.mjs:9-14` 驗證了前端精簡請求。兩者沒有共同覆蓋既有特徵重新部署的情境。

**結案條件**

對需要重建的既有作業，控制面應自動推導切版計畫，或拒絕缺少必要重播證據的提交。一般空白新作業仍可保留現有啟動模式。

---

### R3-03　熱新增特徵取得新的 checkpoint，但未重建其必要歷史

**關聯：R2-03、R2-04**

**規格依據**

- `design.md:34-38`
- `specs/cluster-aware-modules/spec.md:11,18-29`

**程式碼證據**

- `FeatureOnboardingService.java:408-415,495-497,816-826`
- `DynamicDimensionFanoutFunction.java:97-120,147-160`
- `DynamicFeatureComputeFunction.java:588-599,658-669,919-944,966-985`
- `WorkloadKafkaSource.java:188-205`

**問題**

本次修復已引入 Feature Version 專屬 checkpoint 參與者，成功避免新增特徵直接沿用舊 checkpoint ID。

但新特徵的歷史資料仍可能沒有進入算子。

例如，作業已完成追平後新增一項 24 小時 ROLLING 特徵。新增前的 Kafka 資料已被現有 Source 消費，當時 Fanout 尚未註冊該特徵，因此不會產生對應時間桶。

新增後只需完成一次新的 checkpoint，就可能被標記為 `ONLINE`，即使視窗中實際只有新增後的事件。

LIFETIME 在離線水位落後時也有相同缺口。若 `(T_cutover, 特徵生效時間]` 的事件已被 Source 消費，重新回補後直接掛入執行中作業，這段增量仍可能遺失。

**現有測試直接顯示此缺口**

`V2CutoverSecurityAndRoutingMiniClusterTest.java:461-488` 在既有來源已追平後新增 ROLLING 特徵，沒有重播任何該特徵的歷史事件，仍於 checkpoint 2 取得 ONLINE ACK。

這項測試證明新 checkpoint 的隔離有效，也顯示目前就緒條件未包含特徵自身的歷史覆蓋證據。

**結案條件**

- 需要歷史重建的熱新增特徵應具有獨立重播、離線桶重建或 WARMING_UP 機制。
- 無法證明歷史完整時，要求重新部署。
- 新 checkpoint 須建立在該特徵所需資料已完整處理的前提上。

---

## 四、P1 — 3 項

### R3-04　Application 平台探測目標與實際 CLI 提交目標未綁定

**關聯：R2-08**

**規格依據**

- `design.md:26`
- `specs/environment-cluster-registry/spec.md:10-15`
- `specs/flink-multi-mode-submission/spec.md:3-8,17-22`

**證據**

- `FlinkEndpointResolver.java:133-151`
- `LiveClusterPhysicalProber.java:291-319`
- `KubernetesApplicationFlinkJobSubmitter.java:71-87,105-124`
- `YarnApplicationFlinkJobSubmitter.java:31-41,97-124`
- `ApplicationFlinkJobSubmitter.java:209-213`
- `DefaultCliProcessRunner.java:9-10`

目前已正確分離 YARN ResourceManager、Kubernetes API 與 Application REST URL。

仍有一項契約落差：

| 模式 | 已驗證的目標 | 實際提交依據 |
|---|---|---|
| Kubernetes | `k8sApiUrl` 查詢所得 Namespace UID | `kubectl` 預設環境及 Flink CLI 執行環境 |
| YARN | `yarnResourceManagerUrl` 回傳的 Cluster ID | `HADOOP_CONF_DIR` 或 CLI 既有配置 |

程式沒有確認這兩組身份確實指向同一個平台。因此可能探測 A 集群成功，實際命令卻提交至 B 集群。

此項屬已實作的集群選擇與提交契約問題，與 Wave 5 是否具備真實 K8s／YARN 測試環境無關。

**結案條件**

提交前核對 CLI 實際使用的平台身份與已驗證身份，並以 mock 或命令建構測試覆蓋目標不一致的拒絕行為。

---

### R3-05　正式對數仍可能以舊版本資料或非零誤差取得 PASSED

**關聯：R2-14**

**規格依據**

- `design.md:38,67`
- `specs/cluster-aware-modules/spec.md:24-29`

**證據**

- `FeatureInspectionService.java:124-161,217-264,272-284`
- `FeatureStorageAccessor.java:14-22`
- `LiveFeatureStorageAccessor.java:178-184`
- `FeatureVerifyRequest.java:12-20`
- `FeatureInspectDrawer.tsx:68,140-148`

正式驗收前已正確檢查：

- ONLINE 狀態。
- 當前 active attempt。
- Feature Version。
- Catch-up completed。
- Post-catch-up checkpoint。

但是讀取線上值後，`verifyFeature()` 直接比較 `totalVal` 與離線期望值，未核對 `StoredFeatureValue.version()` 與實際特徵版本。

因此，即使某筆資料仍屬舊版本，只要數值碰巧相同，仍能產生綁定新版本的正式 PASSED 紀錄。

另外，正式驗收與診斷對數共用可調整的 tolerance，預設值為 `0.001`。依 v2.6 明訂的「對數零誤差」，正式驗收仍可能接受非零差異。

**測試缺口**

`FeatureIsolationIntegrationTest.java:525-554` 已驗證驗收前置條件與紀錄欄位，尚未驗證舊版本實際資料列及正式驗收非零誤差。

**結案條件**

正式驗收核對實際資料版本及適用切點，並強制零誤差。診斷模式可保留自訂 tolerance。

---

### R3-06　控制面判定基線失效後，前端可能沒有重新回補入口

**關聯：R2-01、R2-04**

**證據**

- `BaselineEvidence.java:62-70`
- `FeatureOnboardingService.java:910-914,1050-1066`
- `featureConfirmation.ts:32-49`
- `FeatureBackfillNotice.tsx:15-21`
- `FeatureStudioPage.tsx:736-750,1351`
- `review-contracts.test.mjs:84-93`

控制面已能因 datasourceVersion、實體集群、表名或欄族異動而判定基線證明失效。

但公開 DTO 的處理存在落差。當原 ONLINE 特徵的證明失效時，回應會改為：

```text
status = 0
lifecycleStage = PENDING_LOAD
errorMessage = OFFLINE_CUTOVER_MISMATCH
```

同時仍可能保留：

```text
backfillStatus = READY
coreLogicSummary.verifiedCutoverTs = cutoffTs
```

前端 `needsBackfillRetry()` 僅根據失敗狀態、READY 及切點是否一致判斷，沒有識別完整儲存證明失效。

結果是控制面拒絕重新提交，UI 卻隱藏重新回補按鈕。

現有 `review-contracts.test.mjs:88` 正好將切點相同的 READY 特徵判定為不需要重試，沒有涵蓋儲存身份失效情境。

**結案條件**

控制面提供明確的 `baselineValid` 或等價狀態，前端依此顯示重新回補入口，並覆蓋「切點相同、儲存身份不同」的測例。

---

## 五、P2 — 1 項

### R3-07　存在可用集群時仍可能沒有預設集群

**關聯：R2-19**

**規格依據**

`specs/environment-cluster-registry/spec.md:25-29` 要求每環境／類型具有唯一預設集群。本輪按存在可用集群時應維持一個預設集群解讀。

**證據**

- `ClusterService.java:230-238`
- `ClusterService.java:300-309,416-431`
- `ClusterService.java:683-690`
- `AdminPage.tsx:107,323,415,1569-1570`
- `V3__environments_clusters_security_rbac.sql:48-59`

現有實作已完成 DB 唯一性、並行切換、停用及刪除時的遞補。

尚有兩個合法操作可留下零個預設集群：

1. 首筆 ACTIVE 集群明確指定 `defaultCluster=false`。
2. 唯一 ACTIVE 集群取消預設，而 `promoteReplacement()` 排除了原集群自身。

`ClusterRegistryIntegrationTest.java:742-795` 沒有覆蓋上述情境。

若產品正式定義允許零個預設集群，則此項可以透過明確規格澄清結案。它不影響本輪 P0／P1 簽核結果。

---

## 六、指定跨模組契約核對

### 6.1 控制面與 Feature Studio

| 契約 | 結果 | 說明 |
|---|---|---|
| AI／手動正式發布共用確認流程 | ✅ 通過 | `FeatureStudioPage.tsx:579-631` |
| DRY_RUN 不建立正式 Feature | ✅ 通過 | `FeatureOnboardingService.java:406,562-569` |
| 正式 FAILED 不顯示發布成功 | ✅ 通過 | `featureConfirmation.ts:19-27` |
| 已持久化失敗使用原 Feature ID 重試 | ✅ 通過 | `FeatureStudioPage.tsx:736-763` |
| 舊特徵補綁 jobId | ✅ 通過 | `FeatureOnboardingService.java:427-434,494` |
| 重試提供正值 cutoffTs | ✅ 通過 | `featureConfirmation.ts:44-49` |
| 儲存身份異動後顯示回補入口 | ❌ 未通過 | R3-06 |
| 作業重新提交攜帶必要切版證據 | ❌ 未通過 | R3-02 |

### 6.2 JobCutoverProvider 與 Flink Runtime

| 契約 | 結果 | 說明 |
|---|---|---|
| Kafka source ID、實體身份、topic、parser | ✅ 通過 | `ResolvedDatasourceSpec.java:59-72` |
| 提交及 bootstrap 重驗訂閱 | ✅ 通過 | `ComputeJobService.java:117-126,483-490` |
| Runtime 初始 metadata 來源核對 | ✅ 通過 | `BdpDynamicFeatureJob.java:126-136` |
| 不可變切點與起讀公式 | ✅ 通過 | 明確提供切版計畫時，`CutoverPlan.java:23-50` |
| 截斷空分區維持 WARMING_UP | ✅ 通過 | `KafkaLaunchSnapshotService.java:100-108` |
| 稀疏 offset 及無可見紀錄追平 | ✅ 通過 | `WorkloadKafkaSource.java:169-238` |
| 每 Feature Version 獨立 checkpoint | ✅ 通過 | `DynamicFeatureComputeFunction.java:930-944,966-985` |
| 新 Attempt 重設舊 ONLINE | ✅ 通過 | `FeatureOnboardingService.java:843-853` |
| 未提供切版計畫的既有作業重建 | ❌ 未通過 | R3-02 |
| 熱新增特徵的歷史覆蓋 | ❌ 未通過 | R3-03 |
| Runtime 基線實際資料版本一致性 | ❌ 未通過 | R3-01 |

### 6.3 State TTL 與 LIFETIME

這部分可確認已實質改善。

| 項目 | 實際行為 | 判定 |
|---|---|---|
| 一般視窗 | 控制面按最大 lookback 計算 TTL | 通過 |
| MOM | 60 天回溯，按公式要求至少 75 天 | 通過 |
| YOY | 390 天回溯，要求至少 405 天 | 通過 |
| 明確指定過短 TTL | 提交前拒絕 | 通過 |
| Runtime 視窗最低 TTL | 400 天，仍接受控制面要求的更高值 | 通過 |
| LIFETIME 基線 | 無 TTL 的 ValueState | 通過 |
| `lifetimeDeltaState` | 獨立、無 TTL 的 ValueState | 通過 |
| 長期閒置後 restore | 既有測試驗證 1,000 天後仍保存基線及增量 | 通過 |

核心證據為：

- `FeatureWindowLookback.java:11-16`
- `JobCutoverProvider.java:15-17`
- `ComputeJobService.java:123-129`
- `DynamicFeatureComputeFunction.java:457-486,880-896`
- `V2CutoverSecurityAndRoutingMiniClusterTest.java:540-573`

**R2-16 可以結案。** R3-02 涉及全新 Attempt 的歷史重建，與既有 checkpoint 內的 TTL 保存是兩個獨立問題。

---

## 七、建議最小收斂範圍

| 優先序 | 修復項目 | 最低回歸驗收 |
|---|---|---|
| 1 | R3-01 基線版本隔離 | 舊 key 消失、零筆回補、切點前移後不得讀到舊基線 |
| 2 | R3-02 重新提交重播計畫 | 既有混合特徵作業省略 cutoverTs 時，仍須正確重建或明確拒絕 |
| 3 | R3-03 熱新增歷史重建 | 已追平作業新增 ROLLING／落後水位 LIFETIME，不得僅靠下一次 checkpoint ONLINE |
| 4 | R3-04 Application 目標一致性 | 探測平台與 CLI 目標不一致時拒絕提交 |
| 5 | R3-05 正式對數 | 舊版本相同數值及非零誤差不得正式 PASSED |
| 6 | R3-06 基線失效 UI | 切點相同但身份漂移時仍能重新回補 |
| 7 | R3-07 預設集群 | 首筆非預設與取消唯一預設的明確行為 |

上述項目均可透過現有 Integration Test、Flink Harness、Mock CLI 及前端契約測試完成驗證，不需要提前啟動 Wave 5 活體環境。

---

## 八、最終簽核

| 簽核指標 | 結果 |
|---|---:|
| R2 完全結案 | 13／19 |
| R2 部分結案 | 6／19 |
| **殘留 P0** | **3** |
| **殘留 P1** | **3** |
| 殘留 P2 | 1 |
| Wave 4／5 排除項目計入缺陷 | 0 |
| 專案檔案修改 | 0 |

# **`NEEDS FIX`**

本輪最重要的阻斷點為**基線資料版本隔離、重新部署的完整歷史重播，以及熱新增特徵的歷史覆蓋證據**。

現有測試已證明相當多的局部契約成立，但上述三條路徑仍可能在資料不完整時取得合法的 `ONLINE` 狀態。建議完成這批最小收斂修復後，再進行 Wave 4 進入簽核。