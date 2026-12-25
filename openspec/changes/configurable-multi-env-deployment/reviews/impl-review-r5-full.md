# OpenSpec v2.6 第五輪實作複審報告

## **`NEEDS FIX`**

Wave 1～3 最終簽核暫不通過。

第四輪的 3 項殘留議題中，**2 項原始缺陷已閉合、1 項部分閉合**。本輪另確認 2 項與回補狀態相關的回歸缺陷。

| 優先級 | 殘留數量 | 議題 |
|---|---:|---|
| 🔴 P0 | **1** | R5-01 跨分區視窗共同歷史覆蓋不足 |
| 🟠 P1 | **1** | R5-02 持久化 RUNNING 柵欄缺少故障恢復途徑 |
| 🟡 P2 | **1** | R5-03 回補執行中仍顯示重試入口 |
| **合計** | **3** | |

| 審查指標 | 結果 |
|---|---:|
| 第四輪原始缺陷閉合 | 2／3 |
| Java Surefire 通過 | 244／245 |
| Java 失敗／錯誤／跳過 | 0／0／1 |
| 前端契約測試實際重跑 | 11／11 |
| Python 原始測試唯讀重跑 | 5／5 |
| Python 版本契約記憶體驗證 | 2／2 |
| 新增反例實際重現 | 2 |
| 專案檔案修改 | **0** |

本輪已排除指定的 Wave 4、Wave 5 及 Target Environment Follow-up 項目。

---

## 一、R4-01～R4-03 逐項結案核對表

| 編號 | 原優先級 | 結案判定 | 實作與測試證據 |
|---|---|---|---|
| R4-01 | P0 | 🟢 原缺陷已閉合 | `FeatureOnboardingService.java:89-91,463-539,548-586` 已建立獨立交易柵欄、撤銷證明、重新驗證與失敗補償。`OfflineBackfillDispatcher.java:44-50,95-115` 已限制正式回補條件。`FeatureIsolationIntegrationTest.java:634-817` 已涵蓋雙儲存回滾及恢復。另發現 R5-02、R5-03。 |
| R4-02 | P0 | 🟡 部分閉合 | `DynamicDimensionFanoutFunction.java:65-78,88-105,122-127` 已廣播分區進度。`DynamicFeatureComputeFunction.java:334-363,456-468,946-974,1060-1098` 已建立分區覆蓋證據及 checkpoint 恢復。但各分區覆蓋區間可能錯位，仍能提前 ONLINE，見 R5-01。 |
| R4-03 | P1 | 🟢 已閉合 | `OfflineBackfillDispatcher.java:63-68,95-120`、兩種 Executor、Worker、Runner 已傳遞權威版本並保留顯式不符檢查。`FeatureIsolationIntegrationTest.java:819-873`、`StorageAndDispatcherTest.java:90-124`、`test_worker_server.py:557-590` 均有對應證據。 |

---

## 二、R4-01 複審 — 外部儲存替換與控制庫交易一致性

**結論：原 P0 已閉合。新增故障恢復問題另列 P1。**

### 2.1 交易生命週期核對

| 核對項目 | 實際位置 | 結果 |
|---|---|---|
| 獨立交易 `REQUIRES_NEW`、`READ_COMMITTED` | `FeatureOnboardingService.java:89-91` | ✅ |
| 外層暫停既有交易 | `339-346,567-569` | ✅ |
| 清除舊 `baselineProofJson`、已驗證切點 | `463-469` | ✅ |
| 保存 `RUNNING` 並 `saveAndFlush` | `474-480` | ✅ |
| 第一階段提交後才執行外部替換 | `496-503` | ✅ |
| 第二階段重新鎖定 Job、Feature、版本及切點 | `503-510` | ✅ |
| 重新鎖定儲存座標與實體集群 | `483-494,515-520` | ✅ |
| 成功後生成新證明並設定 READY | `521-527` | ✅ |
| 捕獲同步、flush、commit 失敗 | `529-539` | ✅ |
| 獨立補償交易 `markBackfillFailed` | `548-565` | ✅ |
| 拒絕並行重新回補與活躍作業 | `583-586` | ✅ |
| 啟動及重播重新驗證基線 | `790-800,933-955,965-972,996-1028` | ✅ |

`BaselineEvidence.java:54-68` 同時要求有效的批次證明、實體儲存座標及 `READY` 狀態。

因此，第四輪所指出的外部 V2 已覆寫、控制庫卻恢復有效 V1 證明的路徑，已受到持久化柵欄阻擋。

### 2.2 雙儲存失敗注入測試

`FeatureIsolationIntegrationTest.java`

| 測試位置 | 驗證內容 | 結果 |
|---|---|---|
| `634-684` | Doris 使用獨立 H2 JDBC 資料庫，HBase 使用 Table 測試替身，兩者均呼叫正式儲存操作 | ✅ |
| `693-710` | 外部回補時已無控制庫交易，RUNNING 已提交且證明為空 | ✅ |
| `712-725` | FAILED 後拒絕自動重播、顯式驗證及 Attempt 初始化 | ✅ |
| `727-772` | HBase、Doris 分別驗證 V1→V2 回滾→V3 恢復 | ✅ 2 cases |
| `774-799` | 首次發布在 `beforeCommit` 注入失敗並重新恢復 | ✅ |
| `801-817` | 並行替換及實體集群漂移拒絕 | ✅ |

雙儲存測試已驗證以下資料變化。

| 階段 | 外部基線 | 控制庫 | 啟動 |
|---|---|---|---|
| V1 正常 | 100 | READY、有效證明 | 允許 |
| V2 外部替換成功 | 200 | RUNNING、無證明 | 阻擋 |
| V2 控制庫回滾 | 200 | FAILED、無證明 | 阻擋 |
| V3 重新回補 | 300 | READY、新證明 | 允許 |

**第四輪 R4-01 的資料正確性結案條件已達成。**

---

## 三、R4-02 複審 — 熱新增視窗歷史完整性

**結論：第四輪指定的亂序反例已修正，跨分區共同覆蓋仍存在 P0。**

### 3.1 已確認修正

| 核對項目 | 實際位置 | 結果 |
|---|---|---|
| 各平行子任務的進度 routing key | `DynamicDimensionFanoutFunction.java:65-78` | ✅ |
| `-2L` 分區事件時間推進標記 | `96-105` | ✅ |
| 熱新增特徵進度廣播 | `122-127` | ✅ |
| 首筆激活後事件採 `putIfAbsent` | `DynamicFeatureComputeFunction.java:337-340` | ✅ |
| 激活前最大時間桶邊界 | `348-354,957-965` | ✅ |
| `firstPostTs + L_skew` | `349` | ✅ |
| `maxPostTs - L_skew` | `355` | ✅ |
| 依訂閱來源篩選分區 | `946-955` | ✅ |
| checkpoint 序列化與恢復 | `456-477,1089-1098` | ✅ |
| 完成 checkpoint 才發送 ONLINE ACK | `1103-1128,1243-1245` | ✅ |
| 跨分區共同視窗完整性 | `342-358` | ❌ |

### 3.2 既有回歸測試

`V2CutoverSecurityAndRoutingMiniClusterTest.java`

| 測試位置 | 驗證內容 | Surefire |
|---|---|---|
| `483-554` | 5 分鐘、15 分鐘亂序，雙平行子任務及 checkpoint 恢復 | ✅ |
| `565-593` | 訂閱分區缺口、首筆事件不可被後續遲到事件改寫 | ✅ |
| `596-632` | TUMBLING、PERIOD_COMPARE、動態發現分區及不完整時間桶 | ✅ |
| `635-680` | 熱新增與升版須取得自己的 checkpoint | ✅ |
| `682-705` | checkpoint 不得替不存在或重新激活的版本提供證明 | ✅ |

以上測試均已在現存 Surefire XML 中確認通過。

### 🔴 R5-01（P0）各分區覆蓋時間足夠，仍可能缺少共同歷史區間

**關聯 R4-02**

問題位於 `DynamicFeatureComputeFunction.java:342-358`。

```java
long watermark = maxPostTsByPartition.get(tp) - skewMs;
minimum = Math.min(minimum,
        watermark >= floor ? watermark - floor : 0L);
```

目前計算的是各分區獨立覆蓋長度的最小值。

對於可以跨 Kafka 分區聚合至相同維度 key 的特徵，還需要證明各分區具有足夠長的共同覆蓋區間。

#### 實際反例

假設：

- `ROLLING = 60 分鐘`
- `L_skew = 15 分鐘`
- 兩個分區均已追平啟動末端位點
- `orders:0` 在熱新增前已消費 U1 的 10:05、金額 100
- 激活後用其他使用者事件推進各分區時間

| 時間證據 | orders:0 | orders:1 |
|---|---:|---:|
| 激活前最大事件時間 | 10:05 | 無 |
| 首筆激活後事件 | 10:10 | 09:30 |
| 最大激活後事件 | 11:40 | 11:00 |
| 安全起點 `floor` | 10:25 | 09:45 |
| 安全水位 `watermark` | 11:25 | 10:45 |
| 個別覆蓋長度 | 60 分鐘 | 60 分鐘 |

目前演算法得到：

```text
min(60, 60) = 60 分鐘
```

實際共同覆蓋區間只有：

```text
[10:25, 10:45] = 20 分鐘
```

兩個分區內的事件均可依時間遞增抵達。此反例無須超出允許的亂序上限。

#### 本輪實際重現結果

我直接載入既有編譯完成的 Runtime 類別，使用記憶體內測試資料及模擬 Flink context，呼叫實際的 `startCoverage()`、`observeCoverage()`、`snapshotState()`、`notifyCheckpointComplete()`。

兩個子任務均得到以下結果。

| Subtask | Checkpoint | ACK | catchupCompleted | coveredEventTimeMs |
|---:|---:|---|---|---:|
| 0 | 7 | **ONLINE** | true | 3,600,000 |
| 1 | 7 | **ONLINE** | true | 3,600,000 |

實際共同覆蓋僅為 **1,200,000 ms**。

隨後，如果 `orders:1` 收到 U1 在 11:01 的金額 5，10:05 的 100 仍屬有效視窗。

`CompositeKeyEncoder.java:19-43` 以 Feature ID 和維度組合建立 routing key，未將 Kafka 分區納入維度。因此相同 U1 可以跨分區聚合。

使用現有 `TimeBucketWindowView` 和 `BuiltInAccumulators` 類別實際核算：

| 項目 | 結果 |
|---|---:|
| Routing key | `12@user_id=U1` |
| 缺少激活前基線事件的聚合值 | **5** |
| 完整歷史聚合值 | **105** |
| 漏算 | **100** |

以上為直接呼叫編譯類別的算子層重現，未啟動 Flink 活體叢集。

#### 影響鏈路

- `DynamicFeatureComputeFunction.java:1065-1073` 接受不足的共同覆蓋證據。
- `DynamicFeatureComputeFunction.java:1116-1119` 完成 checkpoint 後發布 ONLINE。
- `FeatureOnboardingService.java:710-720` 接受 Runtime 提供的覆蓋毫秒數。
- `FeatureOnboardingService.java:753-761` 全平行子任務就緒後設定 ONLINE。

#### 結案條件

1. 對允許跨分區聚合的特徵，至少應驗證共同覆蓋區間。

   \[
   \text{coveredMs} =
   \max(0,\min_p(W_p)-\max_p(F_p))
   \]

   其中 \(W_p\) 為各分區安全水位，\(F_p\) 為各分區安全起點。

2. 共同覆蓋不足時維持 `WARMING_UP`。
3. 補上分區時間錯位、相同維度跨分區、雙平行子任務及 checkpoint 恢復測試。
4. 回歸測試同時驗證 ONLINE ACK 與實際聚合值，避免只驗證生命週期狀態。

**本項仍為簽核阻斷缺陷。**

---

## 四、R4-03 複審 — ADMIN_CUSTOM 權威版本傳遞

**結論：已閉合。**

### 4.1 端到端版本傳遞

| 元件 | 實際位置 | 驗證結果 |
|---|---|---|
| `FeatureOnboardingService.java` | `618-639` | ✅ 升版並保留 ADMIN_CUSTOM 原始腳本 |
| `OfflineBackfillDispatcher.java` | `63-68` | ✅ 控制面傳入 `featureVersion` |
| `BackfillExecutor.java` | `6-13` | ✅ 正整數與 Java Integer 範圍驗證 |
| `LocalDevSubprocessBackfillExecutor.java` | `45-58` | ✅ 傳入 `--feature-version` |
| `IsolatedWorkerBackfillExecutor.java` | `79-91` | ✅ 權威版本納入簽署的請求 body |
| `worker_server.py` | `559-563,622-627,686-687` | ✅ 驗證版本並轉交 Runner |
| `backfill_runner.py` | `247,269-270,283-287` | ✅ 設定權威版本及更新記憶體中的 CONFIG_HEADER |
| `backfill_runner.py` | `338-345` | ✅ 僅填補省略版本的批次及資料列 |
| `OfflineBackfillDispatcher.java` | `95-120` | ✅ 明確版本不符仍拒絕寫入 |

Runner 使用 `setdefault()` 保留腳本顯式回傳的版本，確保錯誤版本仍會進入 Dispatcher 的拒絕檢查。

### 4.2 回歸測試核對

`FeatureIsolationIntegrationTest.java:819-873` 使用實際 Local Executor、Python CLI、腳本載入及回傳處理，以測試 Cursor 替代 Doris FE。

| 情境 | 預期 | 結果 |
|---|---|---|
| ADMIN_CUSTOM 初次發布 V1 | 250 | ✅ |
| 非 ADMIN 重新回補 | HTTP 403 | ✅ |
| V1→V2 非空回補 | 250、Version 2 | ✅ |
| V2→V3 零筆回補 | 原資料清除、Version 3 READY | ✅ |
| 保留自訂 Python 原文 | 完全一致 | ✅ |
| 保留原 `templateDigest` | 完全一致 | ✅ |
| 保留 `ADMIN_CUSTOM` | 完全一致 | ✅ |

補充證據：

- `BackfillExecutorTest.java:55-81` 驗證 mTLS 派發內容包含版本 2。
- `StorageAndDispatcherTest.java:90-124` 驗證缺失或錯誤的批次、資料列版本均不得寫入儲存。
- `test_worker_server.py:557-581` 驗證版本覆寫、缺省補值及顯式不符保留。
- `test_worker_server.py:583-590` 驗證非法版本遭拒絕。

**R4-03 可正式結案。**

---

## 五、新增回歸缺陷

### 🟠 R5-02（P1）持久化 RUNNING 柵欄可能永久阻擋重新回補

**關聯 R4-01**

第一階段交易成功後，`RUNNING` 已成為可持久化狀態。

現有補償邏輯只能處理仍有程序執行、且控制庫能完成失敗補償交易的情境。

| 程式碼位置 | 行為 |
|---|---|
| `FeatureOnboardingService.java:474-480` | 保存 RUNNING、清除證明 |
| `496-503` | 第一階段提交後執行外部回補 |
| `529-537` | 嘗試標記 FAILED，補償失敗時記為 suppressed exception |
| `548-556` | 獨立交易標記 FAILED |
| `583-584` | RUNNING 一律拒絕重新回補 |
| `795-800` | RUNNING 不具備啟動資格 |

可推導以下故障路徑。

1. V2 的 RUNNING 柵欄提交成功。
2. 外部儲存完成替換。
3. 控制面程序意外終止，或控制庫故障使 `markBackfillFailed()` 同樣失敗。
4. 控制面重新啟動，控制庫仍保存 RUNNING。
5. 作業啟動遭拒絕。
6. 管理員重新回補也遭 `BACKFILL_IN_PROGRESS` 拒絕。

本輪檢索相關後端實作及部署腳本，未找到能辨識並恢復孤立 RUNNING 回補的處理途徑。

此情境可以保護資料完整性，但會失去應用層恢復能力，因此列為 P1。

**結案條件**

- 建立可辨識回補批次所有權及存活狀態的恢復機制。
- 確認舊批次已停止寫入後，允許安全轉為 FAILED 並重新回補。
- 恢復過程持續拒絕作業啟動。
- 補上第一階段提交後程序中斷、失敗補償交易失敗及重啟恢復測試。

不得僅依逾時直接重置 RUNNING，以免尚存活的舊批次與新批次同時覆寫外部儲存。

### 🟡 R5-03（P2）RUNNING 期間仍會顯示重新回補按鈕

`platform-ui/src/utils/featureConfirmation.ts:32-42`

```typescript
if (feature.windowType === 'LIFETIME'
    && feature.baselineValid === false) return true;

if (hasFeatureFailure(feature)) return true;

if (feature.windowType !== 'LIFETIME'
    || feature.backfillStatus === 'RUNNING') return false;
```

持久化 RUNNING 後，後端 `FeatureOnboardingService.java:1178-1181` 會回傳 `baselineValid=false`。

前端先命中第 37 行的 `return true`，導致第 39 行的 RUNNING 排除條件無法生效。

本輪以禁止寫檔的 Node.js 模式直接呼叫正式前端函式。

| 輸入 | 貼近實際狀態的值 |
|---|---|
| `windowType` | LIFETIME |
| `status` | 0 |
| `lifecycleStage` | PENDING_LOAD |
| `backfillStatus` | RUNNING |
| `baselineValid` | false |
| 預期 `needsBackfillRetry()` | false |
| **實際結果** | **true** |

`FeatureBackfillNotice.tsx:17-24,73-80` 因此可能顯示可操作的重試按鈕，後端再回傳 HTTP 409。

現有 `review-contracts.test.mjs:91-99` 雖然測試了 RUNNING，卻沒有同時傳入 `baselineValid=false`。

**結案條件**

- 優先排除 RUNNING，再判定基線失效。
- 增加 `RUNNING + baselineValid=false` 的契約測試。
- 執行中的回補顯示進度狀態，避免提供無法成功的重試操作。

---

## 六、全模組測試報告核對

### 6.1 Java Surefire

逐份解析現存 `target/surefire-reports/TEST-*.xml`，並核對 XML 宣告數量與實際 `<testcase>`、`<failure>`、`<error>`、`<skipped>` 節點。

| Maven 模組 | 報告 | 測試數 | 通過 | 失敗 | 錯誤 | 跳過 |
|---|---:|---:|---:|---:|---:|---:|
| platform-common | 6 | 21 | 21 | 0 | 0 | 0 |
| platform-cluster | 4 | 25 | 25 | 0 | 0 | 0 |
| platform-datasource | 1 | 9 | 9 | 0 | 0 | 0 |
| platform-job-ops | 5 | 52 | 52 | 0 | 0 | 0 |
| platform-feature-center | 5 | 50 | 50 | 0 | 0 | 0 |
| platform-data-explorer | 4 | 23 | 23 | 0 | 0 | 0 |
| platform-server | 10 | 23 | 22 | 0 | 0 | 1 |
| flink-dynamic-runtime | 9 | 42 | 42 | 0 | 0 | 0 |
| **合計** | **44** | **245** | **244** | **0** | **0** | **1** |

報告時間為 **2026-12-25 01:07～01:12**，晚於本輪主要受審 Java 原始碼及測試檔案的修改時間。

唯一跳過：

`ComputeJobAndComponentOpsLiveTest.launchesMultiSourceFlinkJobAgainstLiveFlinkRestApi`

屬指定排除的活體驗收範圍，不計入缺陷。

### 6.2 與第四輪比較

| 指標 | 第四輪 | 第五輪 | 差異 |
|---|---:|---:|---:|
| Surefire XML | 44 | 44 | 0 |
| Java 測試數 | 236 | 245 | +9 |
| 通過 | 235 | 244 | +9 |
| 失敗 | 0 | 0 | 0 |
| 錯誤 | 0 | 0 | 0 |
| 跳過 | 1 | 1 | 0 |
| 前端契約測試 | 11 | 11 | 0 |

### 6.3 前端與 Python

| 驗證項目 | 方法 | 結果 |
|---|---|---|
| 前端 `review-contracts.test.mjs` | Node.js 禁止寫檔模式實際重跑 | ✅ 11／11 |
| 前端 RUNNING 組合反例 | 直接呼叫正式 TypeScript 函式 | ❌ 已重現 |
| Python 可純唯讀執行的原始單元測試 | `python -B` | ✅ 5／5 |
| Python 權威版本與省略版本補值 | 記憶體內 Worker／Runner 契約驗證 | ✅ |
| Python 非法版本拒絕 | 記憶體內 Worker／Runner 契約驗證 | ✅ |
| Java 算子跨分區錯位反例 | 既有編譯類別、記憶體模擬 | ❌ 已重現 |

**驗證限制：**為遵守純唯讀要求，本輪未重新執行 Maven、Flyway、前端建置或完整 Python 測試套件。Python 專案共有 23 個測試方法，其中涉及臨時檔案、憑證生成及子程序的完整測試未重跑。兩項版本契約驗證使用記憶體替身取代檔案、網路傳輸與子程序，保留正式 Worker 請求驗證及 Runner 版本處理邏輯。

---

## 七、最終簽核

| 編號 | 優先級 | 修正要求 | 是否阻擋簽核 |
|---|---|---|---|
| R5-01 | 🔴 P0 | 建立跨分區共同歷史覆蓋證據，驗證實際聚合值 | 是 |
| R5-02 | 🟠 P1 | 建立孤立 RUNNING 柵欄的安全恢復途徑 | 是 |
| R5-03 | 🟡 P2 | 修正回補執行中的前端重試判斷 | 否，建議同步修正 |

# **`NEEDS FIX`**

本輪最重要的發現是，**現有 245 項 Java 測試雖然沒有失敗，實際 Runtime 類別仍能在共同歷史覆蓋只有 20 分鐘時，為一小時視窗發出全平行子任務 ONLINE ACK。**

建議先閉合上述 **1 P0、1 P1**，同步修正 **1 P2**，再進行第六輪最終簽核。三項均可於 Wave 1～3 範圍內完成修正及回歸驗證。

**本輪全程純唯讀，未修改任何專案檔案。**