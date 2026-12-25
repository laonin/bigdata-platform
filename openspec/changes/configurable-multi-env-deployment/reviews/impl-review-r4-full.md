# 第四輪實作複審報告 — Wave 1～3 最終簽核

## **`NEEDS FIX`**

本輪確認七項修復均已落實程式碼及回歸測試，其中 **5 項已修正、2 項部分修正**。仍有兩條可能造成歷史資料漏算的路徑，以及一項自訂腳本重新回補的阻斷問題。

| 簽核指標 | 結果 |
|---|---:|
| 已修正 | 5／7 |
| 部分修正 | 2／7 |
| 未修正 | 0／7 |
| **殘留 P0** | **2** |
| **殘留 P1** | **1** |
| 殘留 P2 | 0 |
| Wave 4／5 排除項目計入缺陷 | 0 |
| 專案檔案修改 | 0 |

### 審查方式

- 依據 `impl-review-r3-full.md`、`design.md`、v2.6 delta specs 及相關實作進行跨模組唯讀審查。
- 核對既有 **44 份 Surefire XML 報告，共 236 項 Java 測試，235 通過、0 失敗、0 錯誤、1 跳過**。
- 使用禁止寫檔的 Node.js 權限模式重新執行前端契約測試，**11／11 通過**。
- 未重新執行 Maven、Flyway 或其他會產生檔案的建置作業。Java 測試結果來自既有報告，以下新增反例來自靜態程式碼推演。
- 已排除指定的 Wave 4、Wave 5 與 Follow-up 工作。

---

## 一、R3-01～R3-07 逐項結案核對表

以下行號均依目前工作目錄中的實際檔案。

| 編號 | 原優先級 | 狀態 | 程式碼與測試證據 |
|---|---|---|---|
| **R3-01** 基線版本隔離 | P0 | 🟡 部分修正 | `BaselineRow.java:24-38` 已核對版本與切點。`ClusterAwareBaselineLoader.java:111-115,142-152` 已套用雙儲存驗證。`DynamicFeatureComputeFunction.java:812-821` 已清除舊世代狀態。`LiveFeatureStorageAccessor.java:124-190` 已處理零筆回補及舊 key 清理，但外部儲存替換仍有交易回滾缺口，見 R4-01。測試 `V2CutoverSecurityAndRoutingMiniClusterTest.java:555-588`、`StorageAndDispatcherTest.java:50-53,104-121`。 |
| **R3-02** 重新提交略過重播計畫 | P0 | 🟢 已修正 | `ComputeJobService.java:117-132,156-166,176-185` 已自動推導重播計畫、計算起讀時間並檢查 retention。`FeatureOnboardingService.java:866-875,886-943` 已驗證共同切點與最大視窗。`AttemptPersistenceService.java:105-129` 在提交交易內重新驗證。測試 `JobOpsIntegrationTest.java:585-620`、`FeatureIsolationIntegrationTest.java:593-620`、`FeatureInspectionAndReconciliationTest.java:219-275`。 |
| **R3-03** 熱新增特徵歷史完整性 | P0 | 🟡 部分修正 | `FeatureOnboardingService.java:830-849,966-975` 已隔離熱新增 LIFETIME 並要求重新部署。`DynamicFeatureComputeFunction.java:330-334,893-896,985-989` 已加入視窗覆蓋判定，但首末事件時間差仍不能證明歷史完整，見 R4-02。測試 `V2CutoverSecurityAndRoutingMiniClusterTest.java:461-505`、`FeatureIsolationIntegrationTest.java:299-310,531-565`。 |
| **R3-04** Application 探測與 CLI 目標一致性 | P1 | 🟢 已修正 | `KubernetesApplicationFlinkJobSubmitter.java:83-100,109-147` 已核對 Namespace UID、kubeconfig server、context 並綁定提交參數。`YarnApplicationFlinkJobSubmitter.java:97-149,171-174` 已核對 RM、RPC、設定目錄與平台身分。`FlinkRestOperations.java:34-46` 已重新確認實體 ID。測試 `FlinkSubmittersTest.java:151-175,178-218,221-261`。 |
| **R3-05** 正式對數版本與零誤差 | P1 | 🟢 已修正 | `FeatureInspectionService.java:125-137,157-162,251-267` 已核對當前 Attempt、Feature Version、LIFETIME 切點，正式驗收強制零誤差。`LiveFeatureStorageAccessor.java:193-195,212-219` 已讀取實際版本及切點。`FeatureInspectDrawer.tsx:139-146` 已傳入零容差。測試 `FeatureIsolationIntegrationTest.java:568-591`、`FeatureInspectionAndReconciliationTest.java:278-296`。 |
| **R3-06** 基線失效後缺少重新回補入口 | P1 | 🟢 已修正 | `FeatureMetaResponse.java:37-42`、`FeatureOnboardingService.java:1100-1107` 已提供 `baselineValid` 與失效原因。`featureConfirmation.ts:32-42`、`FeatureBackfillNotice.tsx:15-47`、`FeatureStudioPage.tsx:736-765,1351` 已接通重試入口。測試 `FeatureIsolationIntegrationTest.java:648-662`、`review-contracts.test.mjs:84-99,116-144`。 |
| **R3-07** 可用集群缺少預設集群 | P2 | 🟢 已修正 | `ClusterService.java:230-238,415-436,458-462,548-554,657-658` 已涵蓋首筆建立、取消預設、停用、刪除及探測後遞補。`V3__environments_clusters_security_rbac.sql:49,59` 保證唯一性。測試 `ClusterRegistryIntegrationTest.java:742-763,766-823`。 |

---

## 二、新增及殘留阻斷項

### 🔴 R4-01（P0）重新回補覆寫外部儲存後，控制庫回滾可能使有效基線消失

**關聯 R3-01**

**規格依據**

- `design.md:34-38,67`
- `specs/cluster-aware-modules/spec.md:17-22`

#### 程式碼證據

| 處理階段 | 位置 |
|---|---|
| 重新回補交易與版本遞增 | `FeatureOnboardingService.java:483-497,530-556` |
| 正式派發及證明保存 | `FeatureOnboardingService.java:447-480` |
| HBase 刪除既有資料後重新寫入 | `LiveFeatureStorageAccessor.java:130-162` |
| Doris 刪除既有資料後重新寫入 | `LiveFeatureStorageAccessor.java:170-190` |
| 外部寫入完成後的控制庫操作 | `FeatureOnboardingService.java:558-560` |
| 基線證明驗證 | `BaselineEvidence.java:54-68` |
| 缺失或版本不符時回傳零 | `BaselineRow.java:24-38` |

#### 問題

本次修復已正確解決第三輪提出的「舊版本資料被新版本誤讀」案例。然而，新增的整批先刪後寫機制仍存在跨儲存交易一致性問題。

`rebackfill()` 的 Spring 交易涵蓋控制庫操作，HBase 與 Doris 的外部寫入則獨立執行。外部資料完成替換後，仍有 Feature 保存、知識庫同步及交易提交等可能失敗的步驟。

可由現有程式碼推導以下情境。

1. V1 已有合法基線證明，U1 的 `base_val = 100`。
2. 停止作業後啟動 V2 回補，刪除 V1 資料並寫入 V2。
3. 外部寫入成功，但後續控制庫交易因資料庫錯誤而回滾。
4. 控制庫恢復 V1 及原有合法證明，外部儲存卻已沒有 V1 基線。
5. 重新提交作業時，原證明仍可通過 `BaselineEvidence.valid()`。
6. Runtime 讀取缺失或版本不符的基線，回傳零。

此時若收到增量 5，可能得到 **5，正確結果應為 105**。

這條路徑可能在基線實際遺失的情況下繼續重播並取得 `ONLINE`。

#### 測試缺口

現有測試已涵蓋正常完成的版本隔離與零筆回補。

- `V2CutoverSecurityAndRoutingMiniClusterTest.java:555-588`
- `StorageAndDispatcherTest.java:50-53,104-121`

尚未覆蓋外部替換成功後控制庫回滾的情境。

#### 結案條件

- 以版本或批次隔離新舊基線，待控制庫成功提交後再回收舊資料，或引入可持久化的回補中狀態，阻擋不一致版本重新提交。
- HBase、Doris 均須補上外部寫入成功後控制庫回滾的回歸測試。
- 回滾後必須能讀取原正確基線，或明確拒絕啟動。

---

### 🔴 R4-02（P0）熱新增視窗以事件時間跨度代替完整歷史覆蓋，仍可能提前 ONLINE

**關聯 R3-03**

**規格依據**

- `design.md:35-38`
- `specs/cluster-aware-modules/spec.md:17-29`

#### 程式碼證據

| 處理階段 | 位置 |
|---|---|
| 熱新增視窗進入 WARMING_UP | `FeatureOnboardingService.java:843-849` |
| 將事件時間分發至各平行子任務 | `DynamicDimensionFanoutFunction.java:104-112` |
| 覆蓋時間計算 | `DynamicFeatureComputeFunction.java:329-334` |
| 收集時間證據 | `DynamicFeatureComputeFunction.java:782-790,893-896` |
| Checkpoint 就緒判定 | `DynamicFeatureComputeFunction.java:966-994` |
| 控制面接受覆蓋證據 | `FeatureOnboardingService.java:631-641,674-685` |
| Kafka 事件流未建立 watermark | `BdpDynamicFeatureJob.java:203-207` |

#### 問題

目前 Runtime 的歷史覆蓋計算核心為：

```java
long span() {
    return first == null ? 0 : latest - first;
}
```

Checkpoint 判定則使用：

```java
boolean covered = coverage == null
    || coverage.span() >= resolveFeatureWindowLookbackMs(meta);
```

這項條件能阻止新增特徵直接依靠下一次 checkpoint 上線，但仍無法處理規格明確允許的事件時間亂序。

以 **1 小時 ROLLING、15 分鐘 `L_skew`** 為例。

| 順序 | 事件時間 | 行為 |
|---|---|---|
| 1 | 10:05 | 作業已消費 U1 金額 100，熱新增特徵尚未註冊 |
| 2 | — | 新增 ROLLING 特徵，進入 WARMING_UP |
| 3 | 10:00 | 收到延遲事件，記錄 `first = 10:00` |
| 4 | 11:00 | 收到新事件，記錄 `latest = 11:00` |
| 5 | — | 時間跨度達 1 小時，checkpoint 完成後取得 ONLINE |

依 `TimeBucketWindowView.java:70-73,106-115`，11:00 時的有效一小時視窗仍包含 10:05 的時間桶。

該筆 100 已在熱新增之前被消費，沒有進入新特徵的時間桶。即使事件亂序只有 5 分鐘，仍可能在漏算時取得合法 ONLINE ACK。

此外，覆蓋證據目前按 Feature Version 聚合，沒有分區級的熱新增歷史起點。

#### 已確認修正的部分

熱新增 **LIFETIME** 已正確處理。

- `FeatureOnboardingService.java:835-841` 設定 `REDEPLOY_REQUIRED`。
- `FeatureOnboardingService.java:969` 將尚未重新部署的 LIFETIME 排除於 Runtime snapshot。
- `FeatureIsolationIntegrationTest.java:299-310` 已驗證不得沿用舊 Attempt 的 ACK。

因此，本項僅針對熱新增視窗與同環比特徵。

#### 測試缺口

`V2CutoverSecurityAndRoutingMiniClusterTest.java:483-499` 已驗證時間跨度不足及跨 checkpoint 邊界，但測試事件按遞增時間輸入，沒有覆蓋新增前已消費、仍屬有效視窗的亂序事件。

#### 結案條件

- 以可證明的分區重播起點、事件時間水位或等價機制建立歷史覆蓋證據，納入 `L_skew`。
- 無法證明完整覆蓋時，維持 `WARMING_UP` 或要求重新部署。
- 補上上述亂序反例及跨分區歷史缺口測試。

---

### 🟠 R4-03（P1）ADMIN_CUSTOM 腳本重新回補時，內嵌版本與新 Feature Version 不一致

**本輪新增，關聯 R3-01、R3-06**

**規格依據**

- `design.md:34,41,67`
- `specs/cluster-aware-modules/spec.md:17-22`
- `tasks.md:33-35`

#### 程式碼證據

| 處理階段 | 位置 |
|---|---|
| 初始模板採用版本 1 | `FeatureScriptGeneratorService.java:135-145` |
| Python 腳本內嵌版本 | `FeatureScriptGeneratorService.java:436-441` |
| 回補結果回傳內嵌版本 | `FeatureScriptGeneratorService.java:527-541` |
| ADMIN_CUSTOM 腳本保留原文 | `FeatureOnboardingService.java:530-546` |
| Feature 強制升版並重新回補 | `FeatureOnboardingService.java:549-556` |
| Worker 回傳版本強制核對 | `OfflineBackfillDispatcher.java:94-104,117-120` |
| Worker 直接輸出腳本結果 | `backfill_runner.py:325-348` |

#### 問題

本次新增的 `feature_version` 驗證與自訂腳本保留策略存在衝突。

`FeatureIsolationIntegrationTest.java:119-129` 已證明，管理員即使僅在生成的 Python 模板尾端增加註解，也會使腳本成為 `ADMIN_CUSTOM`。

這類合法腳本可發生以下情境。

1. 初次發布 V1，Python `CONFIG_HEADER` 內含 `feature_version = 1`。
2. 基線失效或首次回補失敗，管理員透過原 Feature ID 重新回補。
3. `rebackfill()` 將特徵提升至 V2。
4. `ADMIN_CUSTOM` 分支保留原 Python 腳本，內嵌版本仍為 1。
5. Worker 成功執行並回傳 `feature_version = 1`。
6. `matchesVersion()` 因預期版本為 2 而拒絕結果，正式回補失敗。

即使回補結果為零筆，也會在批次層級遭到拒絕。後續重試繼續增加 Feature Version，原腳本仍保留版本 1。

`FeatureConfirmRequest.java:7-30` 也沒有提供重新回補時修訂腳本的欄位。

#### 測試缺口

- `FeatureIsolationIntegrationTest.java:119-129` 驗證自訂腳本的權限與來源。
- `FeatureIsolationIntegrationTest.java:622-643` 驗證一般編譯模板重新回補與版本更新。
- 目前缺少兩者結合的回歸測試。

#### 結案條件

將本次執行的 Feature Version 由控制面作為可信執行參數傳入，或建立保留自訂邏輯且能安全更新版本的重新編譯流程。

須保留現有版本驗證，並補上 `ADMIN_CUSTOM` 的 V1→V2 非空及零筆回補測試。

---

## 三、本輪測試與簽核判定

| 驗證項目 | 結果 |
|---|---|
| Java Surefire 報告 | 44 份 |
| Java 測試總數 | 236 |
| Java 通過／失敗／錯誤／跳過 | 235／0／0／1 |
| 前端契約測試實際重跑 | 11／11 通過 |
| 雙儲存正常回補版本隔離 | 通過 |
| 省略 cutoverTs 的自動重播 | 通過 |
| 熱新增 LIFETIME 重新部署閘門 | 通過 |
| Application CLI 提交前目標核對 | 通過 |
| 正式對數版本、切點及零誤差 | 通過 |
| 基線失效 UI 重試入口 | 通過 |
| 唯一預設集群 | 通過 |
| 外部基線替換後控制庫回滾 | **P0 未閉合** |
| 熱新增視窗亂序歷史完整性 | **P0 未閉合** |
| ADMIN_CUSTOM 升版重新回補 | **P1 未閉合** |

唯一跳過的 Java 測試為 `launchesMultiSourceFlinkJobAgainstLiveFlinkRestApi`，屬指定排除的活體驗收範圍，不計入缺陷。

## 四、最終簽核

| 優先級 | 數量 | 項目 |
|---|---:|---|
| 🔴 P0 | **2** | R4-01、R4-02 |
| 🟠 P1 | **1** | R4-03 |
| P2 | **0** | — |

# **`NEEDS FIX`**

本輪修復已實質解決大部分第三輪缺陷。剩餘三項均可在 Wave 1～3 範圍內，透過交易失敗注入、Flink Harness 與跨模組回補測試完成驗證，無須提前啟動 Wave 4 或 Wave 5。

**建議上述 2 項 P0、1 項 P1 全部閉合後，再簽核進入 Wave 4。**