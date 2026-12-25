# OpenSpec v2.6 第六輪實作複審報告

## **`NEEDS FIX`**

**Wave 1～3 最終簽核暫不通過。**

第五輪的三項議題中，R5-03 已完全閉合。R5-01、R5-02 的原始反例雖已修正，本輪仍透過既有編譯類別及記憶體故障注入，確認兩條可能造成資料錯誤的執行路徑。

| 優先級 | 殘留數量 | 議題 |
|---|---:|---|
| 🔴 P0 | **2** | 閒置維度聚合值不完整、失去所有權的舊批次覆寫新基線 |
| 🟠 P1 | **0** | R5-02 因確認資料完整性風險升級為 P0 |
| 🟡 P2 | **0** | 前端回補重試入口已修正 |
| **合計** | **2** | **均阻擋簽核** |

| 審查指標 | 結果 |
|---|---:|
| 第五輪議題完全閉合 | 1／3 |
| Java Surefire 通過 | 252／253 |
| Java 失敗／錯誤／跳過 | 0／0／1 |
| 前端契約測試實際重跑 | 12／12 |
| TypeScript 唯讀型別檢查 | 通過 |
| Python 原始單元測試唯讀重跑 | 5／5 |
| Python 版本契約記憶體驗證 | 2／2 |
| 本輪新增阻斷反例 | 2 |
| 專案檔案修改 | **0** |

本輪已依要求排除 Wave 4、Wave 5 及 Target Environment Follow-up。

---

# 一、R5-01～R5-03 逐項結案核對表

| 編號 | 原優先級 | 結案判定 | 實作與測試證據 |
|---|---|---|---|
| R5-01 | P0 | 🟡 部分閉合 | `DynamicFeatureComputeFunction.java:343-362,460-475,1068-1084,1118-1127` 已實作共同覆蓋與 checkpoint 證明。`V2CutoverSecurityAndRoutingMiniClusterTest.java:565-653` 已通過。但閒置維度仍可能保留不完整聚合值。 |
| R5-02 | P1 | 🔴 部分閉合，升級 P0 | `FeatureOnboardingService.java:474-489,510-565,585-628,656-660` 已建立所有權、心跳、故障恢復。`FeatureIsolationIntegrationTest.java:857-984` 已通過。但寫入前驗證完成後失去 MySQL 鎖，仍存在外部儲存覆寫競態。 |
| R5-03 | P2 | 🟢 完全閉合 | `featureConfirmation.ts:32-43`、`FeatureBackfillNotice.tsx:15-29,81-89`、`review-contracts.test.mjs:107-144` 均符合要求。Node.js 實際渲染契約測試通過。 |

---

# 二、R5-01 — 跨分區共同歷史覆蓋與聚合完整性

## 2.1 原始缺陷修正核對

[DynamicFeatureComputeFunction.java](flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java)

| 核對項目 | 實際行號 | 結果 |
|---|---|---|
| 首筆激活後事件不可被遲到事件改寫 | 338–340 | ✅ |
| 任一必要分區缺少證據時回傳零 | 343–350 | ✅ |
| 激活前最大事件所在時間桶排除 | 352–356 | ✅ |
| 各分區安全水位扣除 `L_skew` | 358 | ✅ |
| 全分區最大安全起點 | 359 | ✅ |
| 全分區最小安全水位 | 360 | ✅ |
| 共同歷史區間交集 | 362 | ✅ |
| 舊版 checkpoint 覆蓋證明失效處理 | 460–475 | ✅ |
| 訂閱來源與新增分區辨識 | 952–971 | ✅ |
| checkpoint 凍結符合條件的特徵版本 | 1058–1084 | ✅ |
| checkpoint 完成後發布 ONLINE ACK | 1109–1128 | ✅ |
| 所有維度的已輸出聚合值均完整 | 836–904、999–1010 | ❌ |

共同覆蓋公式已正確實作。

\[
\mathrm{coveredMs}=
\max\left(0,\min_p(W_p)-\max_p(F_p)\right)
\]

```java
jointFloor = Math.max(jointFloor, floor);
jointWatermark = Math.min(jointWatermark, watermark);
return jointWatermark > jointFloor
        ? jointWatermark - jointFloor : 0L;
```

第五輪所指出的兩個分區各自覆蓋 60 分鐘、實際交集只有 20 分鐘的反例，已能正確維持 `WARMING_UP`。

## 2.2 新增回歸測試核對

[V2CutoverSecurityAndRoutingMiniClusterTest.java](flink-dynamic-runtime/src/test/java/com/bdp/flink/V2CutoverSecurityAndRoutingMiniClusterTest.java)

| 測試位置 | 驗證內容 | 結果 |
|---|---|---|
| 483–554 | 5／15 分鐘亂序、激活前時間桶、雙平行子任務及恢復 | ✅ |
| 565–590 | 分區錯位、共同歷史不足 | ✅ |
| 592–610 | Checkpoint 6、7 維持 WARMING_UP，驗證部分聚合值 5 | ✅ |
| 612–629 | 兩個子任務恢復，Checkpoint 8 仍未就緒 | ✅ |
| 630–639 | Checkpoint 9 完成後兩個子任務 ONLINE，覆蓋 3,600,000 ms | ✅ |
| 644–653 | 實際呼叫 `FeatureOutputRecord.getFinalVal()` | ✅ |
| 656–683 | 訂閱分區缺口及首筆事件不可改寫 | ✅ |
| 687–723 | TUMBLING、PERIOD_COMPARE、新發現分區 | ✅ |
| 726–769 | 熱新增與升版須取得自己的 checkpoint | ✅ |

Surefire XML 第 2629 行確認新增的 `misalignedPartitionWindowsNeedJointCoverageAcrossRestore` 通過，耗時 0.555 秒。

## 🔴 R6-01（P0）共同覆蓋達標後，閒置維度仍保留缺少激活前事件的聚合值

**關聯 R5-01，阻擋簽核。**

現有測試在第 589 行安排 U1 於 11:40 再收到一筆金額 7 的事件，因此 U1 的視窗往前推進，10:05 缺少的金額 100 正好自然過期。

但實際環境並不保證每個維度在共同覆蓋達標時，都會再收到一筆事件。

### 本輪實際重現

使用既有編譯類別執行以下正式邏輯。

- `DynamicDimensionFanoutFunction`
- `DynamicFeatureComputeFunction`
- 正式 Groovy SUM 腳本
- Flink KeyGroup 路由
- 雙平行子任務
- `snapshotState()`、`initializeState()`、`notifyCheckpointComplete()`
- `FeatureOutputRecord.getFinalVal()`

Flink RuntimeContext、Keyed State 與 Operator State 使用記憶體替身，未啟動活體叢集。

僅修改原回歸測試的最後一筆事件所屬維度。

| 分區 | 事件時間 | 維度 | 金額 | 說明 |
|---|---|---|---:|---|
| orders:0 | 10:05 | U1 | 100 | 激活前已消費 |
| orders:0 | 10:10 | U2 | 1 | 激活後 |
| orders:0 | 11:40 | U2 | 1 | 推進分區水位 |
| orders:1 | 09:30 | U3 | 1 | 激活後 |
| orders:1 | 11:00 | U3 | 1 | 共同覆蓋仍不足 |
| orders:1 | 11:01 | U1 | 5 | U1 最後一次更新 |
| orders:1 | 11:40 | **U3** | 7 | 共同覆蓋達標 |

各分區內事件時間均依序遞增，不需要超出允許的亂序上限。

### 實測 ACK 與聚合結果

| Checkpoint | Subtask 0 | Subtask 1 | U1 最後輸出 |
|---:|---|---|---:|
| 6 | WARMING_UP | WARMING_UP | 尚無 |
| 7 | WARMING_UP | WARMING_UP | 5 |
| 8（恢復後） | WARMING_UP | WARMING_UP | 5 |
| 9 | **ONLINE** | **ONLINE** | **5** |

兩個子任務的 `coveredEventTimeMs` 均為 **3,600,000 ms**。

另外執行包含完整歷史的對照組，保留 U1 在 10:05 的金額 100。

| 驗證情境 | U1 最後事件時間 | 實際 `getFinalVal()` |
|---|---|---:|
| 原新增回歸測試 | 11:40 | 12 |
| 本輪閒置維度反例 | 11:01 | **5** |
| 完整歷史對照組 | 11:01 | **105** |
| **漏算** | | **100** |

### 根本原因

`DynamicFeatureComputeFunction.java:999-1000` 的視窗終點依各自維度最後事件推進。

```java
Long previousEnd = windowEndState.value();
long windowEnd = previousEnd == null
        ? event.getEventTimeMs()
        : Math.max(previousEnd, event.getEventTimeMs());
```

但 `1068-1078` 的共同覆蓋證明以整個特徵的分區進度決定。

因此其他維度的事件可以使整個特徵取得 ONLINE 資格，卻不會重新計算 U1。

這一點也與正式離線對數邏輯直接衝突。

[FeatureInspectionService.java:420-454](platform-feature-center/src/main/java/com/bdp/feature/service/FeatureInspectionService.java)

```sql
SELECT composite_key, MAX(bucket_epoch) AS curr_bucket
FROM filtered GROUP BY composite_key
```

平台明確採用各維度自己的最新事件作為視窗錨點。U1 在 11:01 的一小時視窗仍包含 10:05，因此正確值應為 105。

此外，`DynamicFeatureComputeFunction.java:889-904` 已將暖機期間的部分結果輸出，而 `RoutingFeatureFlinkSink.java:176-207` 直接寫入儲存。Checkpoint 完成時沒有補算這些閒置維度的機制。

### 結案要求

1. 保留現有共同覆蓋公式。
2. 對暖機期間已輸出、但仍可能缺少激活前歷史的維度建立完整性追蹤。
3. 在取得正式 ONLINE 資格前，透過歷史重播或等價的時間桶重建，消除不完整維度結果。
4. 新增最後一筆 11:40 事件屬於 U3 的回歸測試，驗證雙平行子任務、恢復及 U1 的正確聚合值。

**R5-01 尚不可結案。**

---

# 三、R5-02 — 持久化 RUNNING 柵欄故障恢復

## 3.1 所有權與存活辨識核對

[FeatureOnboardingService.java](platform-feature-center/src/main/java/com/bdp/feature/service/FeatureOnboardingService.java)

| 核對項目 | 實際行號 | 結果 |
|---|---|---|
| Runtime Owner UUID、Active Batch Map | 71–73 | ✅ |
| 獨立交易、READ_COMMITTED | 98–100 | ✅ |
| 清除舊證明並持久化 RUNNING | 474–489 | ✅ |
| finally 移除已停止批次 | 510–518 | ✅ |
| 外部寫入使用 Writer Guard | 527–529 | ✅ |
| 完成交易再次核對所有權 | 530–548 | ✅ |
| 補償交易失敗保留原例外 | 556–564 | ✅ |
| 補償交易限定批次所有權 | 575–589 | ✅ |
| 定時續租 | 592–598 | ✅ |
| 同程序批次存活辨識 | 610 | ✅ |
| 遠端心跳及 MySQL Named Lock | 611–612 | ✅ |
| 啟動及定時孤立批次恢復 | 615–628 | ✅ |
| 活躍批次 HTTP 409 | 656–658 | ✅ |
| 外部儲存寫入期間持續防止舊批次覆寫 | 527–529 | ❌ |

其他重要實作如下。

| 檔案 | 行號 | 驗證內容 |
|---|---|---|
| `RunningLease.java` | 6–28 | 所有權、批次 UUID、10 秒心跳、60 秒有效期 |
| `BackfillWriterGuard.java` | 25–53 | MySQL Named Lock、H2 記憶體鎖、釋放失敗處理 |
| `BackfillWriterGuard.java` | 56–68 | 寫入前更新租約及確認連線所有權 |
| `BaselineEvidence.java` | 62–68 | READY、有效證明及儲存座標 |
| `FeatureOnboardingService.java` | 866–877、1010–1028、1041–1104 | 回補未完成時阻擋啟動與重播 |

## 3.2 指定三組回歸測試

[FeatureIsolationIntegrationTest.java](platform-feature-center/src/test/java/com/bdp/feature/FeatureIsolationIntegrationTest.java)

| 測試 | 行號 | 驗證結果 |
|---|---|---|
| `pausedV2SurvivesRecoveryAndRejectsConcurrentRetryEvenWithStaleHeartbeat` | 857–896 | ✅ 暫停中的 V2 即使心跳過期，原服務與另一服務均拒絕重新回補並回傳 409 |
| `compensationDatabaseFailureAllowsImmediateSameOwnerV3Retry` | 898–921 | ✅ 補償交易失敗後，原程序可重新回補 V3，外部值由 200 更新為 300 |
| `restartRecoversInterruptedPhaseOneWithoutReopeningLaunch` | 923–955 | ✅ 第一階段提交後中斷，新服務保護有效租約，過期後恢復 FAILED 並重新回補 |

三組測試均已在現存 Surefire XML 中確認通過。

額外測試亦已核對。

| 測試位置 | 驗證內容 | 結果 |
|---|---|---|
| `FeatureIsolationIntegrationTest.java:845-855` | RUNNING 期間阻擋 automaticReplay、verify、initializeAttempt | ✅ |
| `957-971` | 寫入前所有權被替換時拒絕寫入 | ✅ |
| `973-984` | 舊版無所有權 RUNNING 恢復 | ✅ |
| `BackfillWriterGuardTest.java:42-50` | 過期心跳不可越過仍存在的 Named Lock | ✅ |
| `BackfillWriterGuardTest.java:52-70` | 寫入前發現 MySQL Session 遺失時拒絕寫入 | ✅ |

第五輪提出的永久 RUNNING 問題，在指定的三種情境中均已得到修正。

## 🔴 R6-02（P0）寫入前驗證完成後失去 MySQL Session，舊批次仍可覆寫新基線

**關聯 R5-02，因資料完整性風險升級為 P0。**

問題集中於以下三個檔案。

- [BackfillWriterGuard.java:31-68](platform-feature-center/src/main/java/com/bdp/feature/service/BackfillWriterGuard.java)
- [OfflineBackfillDispatcher.java:117-122](platform-feature-center/src/main/java/com/bdp/feature/service/OfflineBackfillDispatcher.java)
- [LiveFeatureStorageAccessor.java:124-190](platform-feature-center/src/main/java/com/bdp/feature/service/LiveFeatureStorageAccessor.java)

Dispatcher 僅在呼叫外部儲存之前執行一次所有權檢查。

```java
if (checkOwnership != null) checkOwnership.run();

int rows = "HBASE_SINK".equals(type)
        ? storage.writeHBaseBaselines(...)
        : storage.writeDorisBaselines(...);
```

Doris 現有替換則直接依據 `feature_code` 刪除資料。

```sql
DELETE FROM <target_table> WHERE feature_code = ?
```

HBase 同樣依特徵前綴掃描並刪除既有資料。

兩者均未在儲存端拒絕已失效的舊批次。

### 本輪故障注入實測

使用以下正式編譯類別進行記憶體測試。

- `BackfillWriterGuard`
- `FeatureOnboardingService.recoverOrphanedRunningBackfills()`
- `OfflineBackfillDispatcher.writeBaselines()`
- `LiveFeatureStorageAccessor.writeDorisBaselines()`
- `BaselineRow.fromDoris()`

MySQL Session、Named Lock、控制庫 Repository 與交易環境使用測試替身，Doris 使用獨立記憶體 H2 JDBC 資料庫執行正式刪除及寫入 SQL。

故障注入點設置於 V2 已通過所有權驗證、開始取得 Doris 連線之後。

| 階段 | 控制面狀態 | 外部儲存 |
|---|---|---|
| V2 通過寫入前驗證 | RUNNING V2 | 尚未替換 |
| 心跳過期，Named Lock 仍存在 | RUNNING V2 | 仍受保護 |
| 模擬 MySQL Session 遺失 | FAILED V2 | 舊寫入執行緒仍存活 |
| 模擬新批次 V3 完成發布 | READY V3 | V3，金額 300 |
| 舊批次 V2 恢復外部寫入 | READY V3 | **V2，金額 200** |
| 舊批次釋放鎖 | 回報 lock lost | **已遭覆寫** |

實際執行輸出如下。

```text
expired plus held lock: RUNNING
expired plus lost lock: FAILED
replacement storage version: 3
Backfill writer lock lost
simulated control state: 3 READY
storage version after old writer resumed: 2
V3 baseline loaded: 0
```

### 影響分析

`BaselineRow.java:34-37` 對版本或切點不一致的 Doris 基線回傳零。

```java
if (meta.getCutoffTs() == null
        || row.getInt("feature_version") != meta.getVersion()
        || row.wasNull()
        || row.getLong("cutoff_ts") != meta.getCutoffTs()
        || row.wasNull()) return BigDecimal.ZERO;
```

因此控制面可能保存有效的 V3 READY 證明，實際外部儲存卻重新變成 V2。V3 Runtime 載入後得到的基線為零。

這已超出回補可恢復性的問題，直接影響累計值正確性。

現有 `BackfillWriterGuardTest.java:52-70` 涵蓋的是**驗證當下鎖已失效**，未涵蓋**驗證成功後、外部寫入完成前鎖失效**的時間差。

### 結案要求

1. 為外部儲存建立可強制執行的批次版本柵欄，或採用批次隔離寫入與受控發布機制。
2. 舊批次失去所有權後，不得刪除或覆寫新批次已發布的資料。
3. 確認舊寫入者無法再修改正式儲存後，才允許恢復與重新發布。
4. 補上 Doris、HBase 兩種儲存的寫入中失鎖交錯測試。
5. 驗證 V3 最終外部值仍為 300，且正式 Runtime 載入結果也為 300。

單純增加心跳頻率、縮短檢查間隔或增加一次寫入前檢查，仍無法消除此競態。

**R5-02 尚不可結案。**

---

# 四、R5-03 — RUNNING 期間前端重試入口

## 🟢 完全閉合

### 4.1 正式判斷函式

[featureConfirmation.ts:32-43](platform-ui/src/utils/featureConfirmation.ts)

```typescript
export function needsBackfillRetry(feature: FeatureMeta): boolean {
  if (feature.backfillStatus === 'RUNNING') return false;
```

RUNNING 已具有最高排除優先順序，後續 `baselineValid === false` 和失敗狀態均無法覆蓋此判斷。

### 4.2 正式 React 元件

[FeatureBackfillNotice.tsx:15-29](platform-ui/src/components/FeatureBackfillNotice.tsx)

RUNNING 分支直接回傳：

- `role="status"` 進度提示。
- `LoaderCircle` 載入圖示。
- `feat.retryingBackfill` 多語系文字。

第 46–91 行的表單及重試按鈕在此狀態下不會進入渲染。

### 4.3 Node.js 唯讀實際執行

[review-contracts.test.mjs:107-144](platform-ui/tests/review-contracts.test.mjs)

使用 Node.js **v24.21.0**，啟用檔案系統權限限制，未授予寫入權限。

```powershell
node --permission --allow-fs-read=* --test --test-isolation=none platform-ui/tests/review-contracts.test.mjs
```

| 驗證條件 | 預期 | 實際 |
|---|---|---|
| RUNNING + baselineValid=false | false | ✅ false |
| RUNNING + status=2 + FAILED lifecycle | false | ✅ false |
| FAILED + baselineValid=false | true | ✅ true |
| RUNNING 元件具有 `role="status"` | 是 | ✅ |
| 顯示「正在回補」 | 是 | ✅ |
| RUNNING 渲染 `<button>` | 否 | ✅ |
| RUNNING 渲染 `<form>` | 否 | ✅ |
| FAILED 恢復重試按鈕 | 是 | ✅ |

實際測試執行結果：

```text
tests 12
pass 12
fail 0
cancelled 0
skipped 0
todo 0
```

另執行 TypeScript `--noEmit --incremental false` 唯讀型別檢查，退出碼為 0。

**R5-03 正式結案。**

---

# 五、全模組測試報告核對摘要

## 5.1 Java Surefire

逐份解析目前 `target/surefire-reports/TEST-*.xml`，核對 XML 宣告與實際 testcase、failure、error、skipped 節點數量。

| Maven 模組 | 報告 | 測試數 | 通過 | 失敗 | 錯誤 | 跳過 |
|---|---:|---:|---:|---:|---:|---:|
| platform-common | 6 | 21 | 21 | 0 | 0 | 0 |
| platform-cluster | 4 | 25 | 25 | 0 | 0 | 0 |
| platform-datasource | 1 | 9 | 9 | 0 | 0 | 0 |
| platform-job-ops | 5 | 52 | 52 | 0 | 0 | 0 |
| platform-feature-center | 6 | 57 | 57 | 0 | 0 | 0 |
| platform-data-explorer | 4 | 23 | 23 | 0 | 0 | 0 |
| platform-server | 10 | 23 | 22 | 0 | 0 | 1 |
| flink-dynamic-runtime | 9 | 43 | 43 | 0 | 0 | 0 |
| **合計** | **45** | **253** | **252** | **0** | **0** | **1** |

報告時間為 **2026-12-25 01:35:01～01:41:27**。

所有模組的報告時間均晚於各模組最新 Java 原始碼修改時間。本輪受審主要 `.class` 檔案的時間也晚於對應 `.java`。

唯一跳過的測試：

`ComputeJobAndComponentOpsLiveTest.launchesMultiSourceFlinkJobAgainstLiveFlinkRestApi`

屬指定排除的 Wave 5 活體驗收範圍，不計入缺陷。

## 5.2 與第五輪比較

| 指標 | 第五輪 | 第六輪 | 差異 |
|---|---:|---:|---:|
| Surefire XML | 44 | 45 | +1 |
| Java 測試數 | 245 | 253 | +8 |
| Java 通過 | 244 | 252 | +8 |
| Java 失敗 | 0 | 0 | 0 |
| Java 錯誤 | 0 | 0 | 0 |
| Java 跳過 | 1 | 1 | 0 |
| 前端契約測試 | 11 | 12 | +1 |

新增的 8 項 Java 測試均已通過。

## 5.3 前端與 Python

| 驗證項目 | 執行方式 | 結果 |
|---|---|---|
| 前端契約測試 | Node.js 唯讀權限模式 | ✅ 12／12 |
| RUNNING 元件實際渲染 | React `renderToStaticMarkup` | ✅ |
| TypeScript 型別檢查 | `--noEmit --incremental false` | ✅ |
| Python 原始單元測試 | `python -B` | ✅ 5／5 |
| Python 權威版本及省略版本補值 | 記憶體 Worker／Runner 契約 | ✅ |
| Python 非法版本拒絕 | 記憶體 Worker／Runner 契約 | ✅ |
| Java 閒置維度完整性反例 | 正式算子、雙子任務、記憶體恢復 | ❌ 已重現 |
| Java 回補失鎖交錯反例 | 正式 Guard、Dispatcher、H2 JDBC | ❌ 已重現 |

**驗證限制：**本輪遵守純唯讀要求，未重新執行 Maven、Flyway、Vite 建置或會建立臨時檔案的完整 Python 套件。Python 專案共 23 個測試方法，其中 5 項直接重跑，另 2 項使用記憶體替身執行原始測試斷言。兩項新增 Java 反例均使用現存編譯類別，外部環境及部分框架狀態採測試替身，未進行活體 Flink、MySQL、Doris 或 HBase 叢集驗證。

---

# 六、最終簽核

| 編號 | 優先級 | 最終判定 | 阻擋 Wave 4 |
|---|---|---|---|
| R5-01 → R6-01 | 🔴 P0 | 共同覆蓋公式已修正，閒置維度歷史仍可能漏算 | 是 |
| R5-02 → R6-02 | 🔴 P0 | 孤立批次可恢復，但失鎖舊批次仍可能覆寫新基線 | 是 |
| R5-03 | 🟢 已結案 | RUNNING 隱藏重試入口，實際渲染驗證通過 | 否 |

## **`NEEDS FIX`**

本輪確認兩個具體的資料完整性風險：

- **視窗型特徵**：兩個子任務均取得 ONLINE 後，U1 聚合值仍可能為 **5，正確值為 105**。
- **累計型特徵**：V3 基線已發布後，失去所有權的 V2 仍可能覆寫外部儲存，使 V3 Runtime 實際載入 **0，正確值為 300**。

建議完成上述兩項 P0 修正及對應回歸測試後，再執行第七輪最終簽核複審。

**本輪全程純唯讀，未修改任何專案檔案。**