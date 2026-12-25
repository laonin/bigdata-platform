# 第七輪實作複審報告 — OpenSpec v2.6

## 🔴 **`NEEDS FIX`**

**Wave 1～3 最終簽核暫不通過。**

第六輪指定的回歸測試均已通過，R6-02 的基線版本隔離與失鎖保護也已取得充分的驗證證據。但本輪使用現有編譯類別執行額外的記憶體故障情境測試，實際重現兩個會使錯誤聚合值取得 `ONLINE` 資格的 P0 缺陷。

| 優先級 | 殘留數量 | 議題 |
|---|---:|---|
| 🔴 P0 | **2** | 切點過濾造成歷史漏算、同版本重新激活造成重複累加 |
| 🟠 P1 | **0** | — |
| 🟡 P2 | **0** | — |
| **合計** | **2** | **均阻擋簽核** |

| 審查指標 | 結果 |
|---|---:|
| 第六輪議題完全閉合 | 1／2 |
| Java Surefire 通過 | 269／270 |
| Java 失敗／錯誤／跳過 | 0／0／1 |
| 前端契約測試實際重跑 | 12／12 |
| TypeScript 唯讀型別檢查 | 通過 |
| Python 原始單元測試唯讀重跑 | 5／5 |
| Python 版本契約記憶體驗證 | 2／2 |
| 本輪實際重現阻斷反例 | 2 |
| 專案檔案修改 | **0** |

本輪已排除指定的 Wave 4、Wave 5 及 Target Environment Follow-up。

---

# 一、R6-01、R6-02 逐項結案核對表

| 編號 | 原優先級 | 結案判定 | 審查結果 |
|---|---|---|---|
| R6-01 | P0 | 🟡 部分閉合 | 原始 U3 推進水位、U1 保持 105 的反例已修正。另發現切點過濾漏算與重新激活重複累加兩條錯誤路徑。 |
| R6-02 | P0 | 🟢 閉合 | Doris 與 HBase 版本柵欄、版本隔離基線、非空及零筆回補失鎖交錯測試均通過。正式 Runtime Loader 補充驗證通過。 |

---

# 二、R6-01 — 激活前歷史重播與閒置維度完整性

## 2.1 實作核對

### DynamicDimensionFanoutFunction.java

[檢視原始碼](flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicDimensionFanoutFunction.java)

| 核對項目 | 實際行號 | 結果 |
|---|---|---|
| 分區歷史事件及缺口上界資料結構 | 46–65 | ✅ |
| Checkpoint 恢復分區歷史及已激活版本 | 67–84 | ✅ |
| Checkpoint 持久化事件及完整性證明 | 86–103 | ✅ |
| 依視窗與亂序上限計算緩衝期限 | 109–118 | ✅ |
| 恢復期間新增版本排入待重播集合 | 149–155 | ✅ |
| 非零起始 offset 缺口辨識 | 192–199 | ✅ |
| 事件數量及時間雙重有界淘汰 | 200–207 | ✅ |
| 分區完整性標記傳送至所有子任務 | 237–250 | ✅ |
| 激活前事件重播 | 252–269 | ✅ |
| 相同版本連續 UPSERT 避免重播 | 340–348 | ✅ |
| REMOVE 後相同版本重新加入的冪等性 | 343–357 | ❌ |

### DynamicFeatureComputeFunction.java

[檢視原始碼](flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java)

| 核對項目 | 實際行號 | 結果 |
|---|---|---|
| 分區覆蓋與維度完整性資料結構 | 346–363 | ✅ |
| 未緩衝歷史缺口上界 | 365–386 | ✅ |
| 閒置維度完整性重新檢查 | 388–402 | ✅ |
| 首筆激活後事件不可改寫 | 404–407 | ✅ |
| 共同覆蓋公式 | 409–428 | ✅ |
| 舊版 Checkpoint 證明失效處理 | 526–548 | ✅ |
| 接收 Fanout 完整性標記 | 907–918 | ✅ |
| 重播事件不推進激活後覆蓋 | 921–925 | ✅ |
| 重播事件遭切點過濾後的缺口追蹤 | 919–926、1080–1088 | ❌ |
| 同版本重新激活時清理既有聚合 | 949–958 | ❌ |
| 已輸出維度視窗下界追蹤 | 992–1000 | ✅ |
| Checkpoint 就緒證明凍結 | 1160–1188 | ✅ |
| Checkpoint 完成後再次檢查完整性 | 1211–1232 | ✅ |

共同覆蓋公式已完整保留。

\[
\mathrm{coveredMs}=
\max\left(0,\min_p(W_p)-\max_p(F_p)\right)
\]

本輪發現的問題均發生於事件重播與聚合狀態管理，公式本身正確。

## 2.2 指定回歸測試核對

[V2CutoverSecurityAndRoutingMiniClusterTest.java](flink-dynamic-runtime/src/test/java/com/bdp/flink/V2CutoverSecurityAndRoutingMiniClusterTest.java)

| 測試 | 原始碼行號 | Surefire XML 行號 | 結果 |
|---|---|---:|---|
| 原有分區錯位共同覆蓋 | 565–567 | 2958 | ✅ |
| U3 推進水位、U1 閒置 | 570–572 | 3141 | ✅ |
| 非零起始 offset 缺口 | 575–577 | 2883 | ✅ |
| 緩衝淘汰後恢復 | 580–582 | 3066 | ✅ |
| 僅有進度、缺少緩衝收據 | 585–587 | 2657 | ✅ |

[Surefire XML 測試報告](flink-dynamic-runtime/target/surefire-reports/TEST-com.bdp.flink.V2CutoverSecurityAndRoutingMiniClusterTest.xml)

共用測試邏輯 `runJointCoverage()` 的關鍵斷言如下。

| 核對內容 | 行號 | 結果 |
|---|---|---|
| 緩衝容量限制為每分區 1 筆 | 593–594 | ✅ |
| 激活前 10:05 的 U1 金額 100 | 604–608 | ✅ |
| Fanout Checkpoint 快照與恢復 | 611–617 | ✅ |
| 重複 UPSERT 僅重播一次 | 618–621 | ✅ |
| 11:01 的 U1 金額 5 | 630 | ✅ |
| 最後 11:40 事件屬於 U3 | 633 | ✅ |
| 雙平行 Compute 子任務 | 638–652 | ✅ |
| Checkpoint 7 恢復、8 維持暖機 | 658–666 | ✅ |
| Checkpoint 9 完成前禁止 ONLINE | 671–672 | ✅ |
| 雙子任務 ONLINE，覆蓋 3,600,000 ms | 673–685 | ✅ |
| U1 實際 `getFinalVal()` 精確等於 105 | 690–693 | ✅ |
| 存在缺口時阻擋持有 U1 的子任務 | 675–677 | ✅ |
| 缺口自然過期後 Checkpoint 10 ONLINE | 694–706 | ✅ |

控制面 `FeatureOnboardingService.java:810–843` 也要求全部子任務具備有效證明，且沒有暖機中的子任務，才能將整體特徵轉為 `ONLINE`。

**第六輪原始反例已確認修正。**

---

## 🔴 R7-01（P0）激活前事件已成功重播，卻被切點下界再次丟棄

**關聯 R6-01，阻擋簽核。**

### 根本原因

`DynamicFeatureComputeFunction.java:919–926` 對緩衝重播事件仍執行 `outsideReplayBoundary()`。

```java
boolean expired = outsideReplayBoundary(
        meta, event.getEventTimeMs(), effectiveCutoffTs, isLifetime);

if (!routed.isReplayedFromFanoutBuffer()) {
    if (!expired) observeCoverage(meta, event);
    trackEventTime(event);
}
if (expired) return;
```

第 1080–1088 行計算視窗事件的重播下界。

```java
long replayFloor = cutoff
        - resolveFeatureWindowLookbackMs(feature)
        - getMaxOutOfOrdernessMs();

if (timestamp >= replayFloor) return false;
recordLateDroppedEvent(feature.getId());
return true;
```

Fanout 已經對該分區發出完整歷史證明，但 Compute 丟棄重播事件後，沒有將這個缺口寫回 `Coverage.unbufferedMaxTs` 或其他完整性狀態。

因此 `dimensionsComplete()` 仍可能回傳 `true`。

### 正式流程可達性

| 檔案 | 行號 | 證據 |
|---|---|---|
| `FeatureOnboardingService.java` | 398–400、422 | 正式特徵具有切點 |
| `FeatureOnboardingService.java` | 985–1004 | 動態新增視窗特徵會進入暖機 |
| `FeatureOnboardingService.java` | 1072–1098 | 作業重播採所有特徵的最大回溯時間 |
| `FeatureOnboardingService.java` | 1113–1132 | 正式快照傳遞作業切點及動態激活狀態 |
| `CutoverPlan.java` | 23–49、62–76 | 接受符合條件的作業切點與動態新增視窗 |
| `DynamicFeatureComputeFunction.java` | 1300–1305 | 優先採用作業切點 |

既有 `windowOptions()` 測試輔助方法位於第 471–480 行，沒有設定作業切點。`runJointCoverage()` 第 595 行建立的特徵切點也是 `null`，因此未涵蓋此路徑。

### 本輪實際重現

使用現有 Java 編譯類別，執行正式 Fanout、Compute、Groovy SUM、KeyGroup 路由、Checkpoint 快照與恢復、ACK 發布邏輯。

測試條件如下。

- 雙分區、雙平行 Compute 子任務。
- 作業最大回溯時間為 2 小時。
- 動態新增特徵為 1 小時 ROLLING。
- `L_skew` 為 15 分鐘。
- 通過正式 `CutoverPlan` 驗證。
- Fanout Checkpoint 1 恢復。
- Compute Checkpoint 7 恢復，Checkpoint 8、9 再次驗證。

| 分區 | 事件時間 | 維度 | 金額 |
|---|---|---|---:|
| orders:0 | 10:05 | U1 | 100 |
| orders:0 | 10:10 | U2 | 1 |
| orders:0 | 11:40 | U2 | 1 |
| orders:1 | 10:10 | U3 | 1 |
| orders:1 | 11:00 | U3 | 1 |
| orders:1 | 11:01 | U1 | 5 |
| orders:1 | 11:40 | U3 | 7 |

僅將切點從 11:20 調整為 11:21。

| 驗證項目 | 對照組 | 缺陷組 |
|---|---:|---:|
| 作業切點 | 11:20 | 11:21 |
| 特徵重播下界 | 10:05 | 10:06 |
| Fanout 重播 U1 金額 100 | 成功 | 成功 |
| Compute 接受該筆事件 | 是 | **否** |
| Checkpoint 7 | WARMING_UP | WARMING_UP |
| Checkpoint 8 | WARMING_UP | WARMING_UP |
| Checkpoint 9 Subtask 0 | ONLINE | **ONLINE** |
| Checkpoint 9 Subtask 1 | ONLINE | **ONLINE** |
| 共同覆蓋時間 | 3,600,000 ms | 3,600,000 ms |
| U1 `getFinalVal()` | **105.00000000** | **5.00000000** |

實際輸出節錄如下。

```text
control cut=40800000
outputs=[[36300000, 100.00000000], [39660000, 105.00000000]]

cut cut=40860000
outputs=[[39660000, 5.00000000]]

[0, ONLINE, 9, 3600000, 0]
[1, ONLINE, 9, 3600000, 0]
```

### 資料完整性判定

[FeatureInspectionService.java:423–456](platform-feature-center/src/main/java/com/bdp/feature/service/FeatureInspectionService.java) 的正式對數 SQL 仍以各維度自己的最新事件決定視窗。

U1 最後事件為 11:01，其一小時分鐘桶視窗涵蓋 10:02～11:01，10:05 的金額 100 必須納入。

**實際值 5，正確值 105，漏算 100。**

### 結案要求

1. 確保被 Fanout 宣告完整且屬於有效維度視窗的歷史事件能正確入桶。
2. 若 Compute 必須過濾這些事件，須同步撤銷相應的歷史完整性證明。
3. 新增非空作業切點、不同作業與特徵回溯長度的雙分區恢復測試。
4. 以實際 `getFinalVal()` 驗證切點邊界前後的聚合結果。

---

## 🔴 R7-02（P0）相同版本移除後重新激活，重播事件重複累加

**本輪新增回歸缺陷，阻擋簽核。**

### 根本原因

`DynamicDimensionFanoutFunction.java:343–348` 在沒有既有路由時重播歷史。

```java
if (previous == null
        || previous.getVersion() != meta.getVersion()) {
    updateHorizon();
    replay(meta, out);
}
```

第 353–357 行收到 `FEATURE_REMOVE` 時移除路由。

```java
featureState.remove(control.getRemovedId());
if (routes != null) routes.remove(control.getRemovedId());
```

同版本再次加入時，`previous == null` 成立，歷史事件會再次重播。

另一方面，`DynamicFeatureComputeFunction.java:723–736` 的 `deactivate()` 會清除就緒證明及腳本，但原有 Keyed State 仍保留。

第 949–958 行僅依版本和切點判定是否清除聚合狀態。

```java
String generation = meta.getVersion() + "/" + meta.getCutoffTs();

if (!generation.equals(stateGeneration.value())) {
    baselineLoadedState.clear();
    baselineValueState.clear();
    lifetimeDeltaState.clear();
    windowEndState.clear();
    bucketState.clear();
    stateGeneration.update(generation);
}
```

相同版本、相同切點重新激活時，既有時間桶不會清空，重播事件再次累加。

### 本輪實際重現

使用正式 `HttpMetadataPoller.diffSnapshot()` 產生控制事件，驗證同版本快照消失後重新出現的處理。

正式控制事件序列如下。

```text
FEATURE_UPSERT
FEATURE_REMOVE
FEATURE_UPSERT
```

事件及視窗條件沿用 R7-01 的正常對照組，切點為 11:20。

| 執行階段 | U1 實際聚合值 |
|---|---:|
| 首次激活，重播 10:05 金額 100 | 100 |
| 相同版本移除 | 既有時間桶保留 |
| 相同版本重新加入，再次重播 | **200** |
| 11:01 收到金額 5 | **205** |
| Checkpoint 7 恢復 | 205 |
| Checkpoint 9，雙子任務 ONLINE | **205** |
| 正確值 | **105** |

實際輸出如下。

```text
reactivate cut=40800000
outputs=[
  [36300000, 100.00000000],
  [36300000, 200.00000000],
  [39660000, 205.00000000]
]

[0, ONLINE, 9, 3600000, 0]
[1, ONLINE, 9, 3600000, 0]
```

### 現有測試缺口

| 測試位置 | 已覆蓋內容 | 未覆蓋內容 |
|---|---|---|
| `V2CutoverSecurityAndRoutingMiniClusterTest.java:618–621` | 連續兩次相同 UPSERT | 中間出現 REMOVE 的重新激活 |
| `V2CutoverSecurityAndRoutingMiniClusterTest.java:841–863` | 重新激活後禁止繼承舊 Checkpoint 證明 | 已存在的時間桶與重播事件是否重複累加 |
| `HttpMetadataPoller.java:109–141` | 快照差異產生 UPSERT／REMOVE | 重播對既有 Keyed State 的冪等性 |

本輪已在正式算子與 Poller 層重現，未透過活體控制面觸發完整生命週期。

### 結案要求

1. 為重新激活建立可持久化且可辨識的聚合狀態世代，或實作等價的事件冪等重播機制。
2. 確保相同歷史事件不會再次計入既有時間桶。
3. 補上 `UPSERT → REMOVE → 同版本 UPSERT → checkpoint 恢復` 回歸測試。
4. 驗證雙子任務取得 `ONLINE` 時，U1 精確等於 105。

---

# 三、R6-02 — MySQL Session 遺失與外部儲存版本柵欄

## 🟢 結案判定：閉合

本輪在指定的失鎖與新版本發布情境中，未發現舊批次刪除或覆寫已發布新版本基線的反例。

## 3.1 控制面及 Dispatcher

| 檔案 | 行號 | 核對結果 |
|---|---|---|
| [BackfillWriterGuard.java](platform-feature-center/src/main/java/com/bdp/feature/service/BackfillWriterGuard.java) | 31–69 | ✅ Named Lock、寫入前所有權核對、失鎖例外保留 |
| [FeatureOnboardingService.java](platform-feature-center/src/main/java/com/bdp/feature/service/FeatureOnboardingService.java) | 521–565 | ✅ 完成交易重新核對批次所有權及儲存座標 |
| 同上 | 645–715 | ✅ 回補版本單調遞增、限制活躍作業回補 |
| [OfflineBackfillDispatcher.java](platform-feature-center/src/main/java/com/bdp/feature/service/OfflineBackfillDispatcher.java) | 100–132 | ✅ 批次與逐列版本驗證、空批次版本驗證、傳遞所有權檢查 |
| [BaselineNamespace.java](platform-common/src/main/java/com/bdp/common/domain/BaselineNamespace.java) | 7–15 | ✅ 哨兵鍵及版本隔離命名空間 |

## 3.2 Doris 儲存端

[LiveFeatureStorageAccessor.java](platform-feature-center/src/main/java/com/bdp/feature/service/LiveFeatureStorageAccessor.java)

| 核對項目 | 行號 | 結果 |
|---|---|---|
| 批次合法性及保留名稱驗證 | 127–135 | ✅ |
| 拒絕低於既有最大版本的批次 | 257–266 | ✅ |
| 零筆回補仍建立版本哨兵 | 267–271 | ✅ |
| DELETE 限制版本且排除哨兵 | 272–278 | ✅ |
| 版本隔離基線與服務列分別寫入 | 279–282 | ✅ |
| 完成後再次核對最大版本及哨兵 | 283–294 | ✅ |
| Doris UNIQUE KEY 與 Sequence Column 校驗 | 319–337 | ✅ |
| 關聯式儲存條件更新 | 339–352 | ✅ |
| 條件 INSERT SELECT 與不可變副本檢查 | 354–392 | ✅ |
| 查詢排除哨兵及落後版本 | 394–400 | ✅ |

正式 Doris DDL 要求包含：

```sql
UNIQUE KEY(feature_code, composite_key)
```

以及：

```sql
"function_column.sequence_col" = "feature_version"
```

這使版本排序能作用於儲存端的同鍵資料發布。

## 3.3 HBase 儲存端

| 核對項目 | 行號 | 結果 |
|---|---|---|
| 版本讀取與哨兵查詢 | 141–157 | ✅ |
| `checkAndMutate` 條件比較 | 159–162 | ✅ |
| 哨兵版本 CAS 單調推進 | 164–172 | ✅ |
| 限制時間戳的條件刪除 | 174–181 | ✅ |
| 掃描時拒絕較新版本 | 193–207 | ✅ |
| `@vN` 版本隔離基線寫入 | 210–217 | ✅ |
| 服務列寫入前版本檢查與 CAS | 218–223 | ✅ |
| 空版發布後舊寫入落地的補償清理 | 224–230 | ✅ |
| 最終哨兵及所有權核對 | 232–234 | ✅ |
| 查詢過濾落後哨兵版本的資料列 | 39–48、57–72 | ✅ |

HBase 的 CAS 作用範圍是單列。第 224–230 行已針對空版本發布後舊 `ifNotExists` 寫入可能成功的時間差進行補償，正式查詢亦會排除落後哨兵版本的資料。

## 3.4 Runtime 基線讀取一致性

| 檔案 | 行號 | 核對結果 |
|---|---|---|
| [BaselineRow.java](flink-dynamic-runtime/src/main/java/com/bdp/flink/state/BaselineRow.java) | 20–44 | ✅ 優先讀取版本隔離基線，缺少時才查服務鍵 |
| 同上 | 53–67 | ✅ 嚴格核對版本與 cutoff |
| [ClusterAwareBaselineLoader.java](flink-dynamic-runtime/src/main/java/com/bdp/flink/state/ClusterAwareBaselineLoader.java) | 39–65、100–144 | ✅ 權威 sink 路由、拒絕哨兵鍵、使用共用讀取邏輯 |
| [StorageBaselineLoader.java](flink-dynamic-runtime/src/main/java/com/bdp/flink/state/StorageBaselineLoader.java) | 46–88 | ✅ Doris、HBase 均使用共用版本讀取邏輯 |

## 3.5 寫入中失鎖交錯測試

[FeatureIsolationIntegrationTest.java](platform-feature-center/src/test/java/com/bdp/feature/FeatureIsolationIntegrationTest.java)

| 儲存 | 暫停注入點 | Surefire XML 行號 | 結果 |
|---|---|---:|---|
| Doris | OPEN | 130 | ✅ |
| Doris | BEFORE_FENCE | 131 | ✅ |
| Doris | AFTER_FENCE | 132 | ✅ |
| Doris | ROW | 133 | ✅ |
| Doris | EMPTY | 134 | ✅ |
| HBase | OPEN | 142 | ✅ |
| HBase | DELETE | 143 | ✅ |
| HBase | PUT | 144 | ✅ |
| HBase | EMPTY | 145 | ✅ |

[Surefire XML 測試報告](platform-feature-center/target/surefire-reports/TEST-com.bdp.feature.FeatureIsolationIntegrationTest.xml)

九組測試均已通過。關鍵斷言也已逐行核對。

| 驗證內容 | 行號 | 結果 |
|---|---|---|
| V2 寫入執行緒暫停 | 904–923 | ✅ |
| 心跳過期但 Named Lock 存在時維持 RUNNING | 924–926 | ✅ |
| Session 遺失後恢復 FAILED | 927–929 | ✅ |
| V3 READY、有效基線證明、外部值 300 | 930–934 | ✅ |
| V4 零筆回補發布 | 935–940 | ✅ |
| V2 恢復後拒絕寫入，回傳 409 | 944–948 | ✅ |
| 新版控制面及外部服務值保持正確 | 949–963 | ✅ |
| HBase `BaselineRow` 讀取 300 | 981–986 | ✅ |
| HBase 兩種正式 Loader 讀取 300 | 987–1011 | ✅ |
| Doris 原始列與 `BaselineRow` 讀取 300 | 1014–1030 | ✅ |
| Doris 兩種正式 Loader 讀取 300 | 1031–1049 | ✅ |

測試使用 H2 JDBC 執行關聯式條件 SQL，以及 [MemoryHBaseTable.java:13–83](platform-feature-center/src/test/java/com/bdp/feature/MemoryHBaseTable.java) 模擬掃描快照和寫入當下 CAS。

另有 [BaselineFenceLiveTest.java:38–105](platform-feature-center/src/test/java/com/bdp/feature/BaselineFenceLiveTest.java) 驗證正式 Doris、HBase 儲存引擎的版本發布、舊版本拒絕及零筆回補。現有 Surefire XML 第 64、150 行均確認通過，沒有跳過。

## 3.6 本輪補充 Runtime 實測

我另外使用現有編譯類別，以記憶體 H2 和 HBase `Result`／Table 替身，驗證已發布 V4 空基線時，即使服務鍵仍存在 V2 舊資料，正式 Loader 的讀取結果仍正確。

| 儲存 | 模擬殘留 V2 | 查詢版本 | StorageBaselineLoader | ClusterAwareBaselineLoader |
|---|---|---|---:|---:|
| Doris | 否 | V3 | 300 | 300 |
| Doris | 否 | V4 空版 | 0 | 0 |
| HBase | 否 | V3 | 300 | 300 |
| HBase | 否 | V4 空版 | 0 | 0 |
| Doris | 是 | V3 | 300 | 300 |
| Doris | 是 | V4 空版 | 0 | 0 |
| HBase | 是 | V3 | 300 | 300 |
| HBase | 是 | V4 空版 | 0 | 0 |

**全部 16 項讀取結果符合預期。**

R6-02 可依本輪範圍結案。上述證據涵蓋指定的失鎖交錯與版本隔離條件，尚不構成所有可能分散式故障時序的形式化證明。

---

# 四、全模組測試報告核對摘要

## 4.1 Java Surefire

已逐份解析各 Maven 模組的 `target/surefire-reports/TEST-*.xml`，交叉核對 XML 宣告統計與實際 `testcase`、`failure`、`error`、`skipped` 節點數量。

| Maven 模組 | 報告 | 測試數 | 通過 | 失敗 | 錯誤 | 跳過 |
|---|---:|---:|---:|---:|---:|---:|
| platform-common | 6 | 21 | 21 | 0 | 0 | 0 |
| platform-cluster | 4 | 25 | 25 | 0 | 0 | 0 |
| platform-datasource | 1 | 9 | 9 | 0 | 0 | 0 |
| platform-job-ops | 5 | 52 | 52 | 0 | 0 | 0 |
| platform-feature-center | 8 | 70 | 70 | 0 | 0 | 0 |
| platform-data-explorer | 4 | 23 | 23 | 0 | 0 | 0 |
| platform-server | 10 | 23 | 22 | 0 | 0 | 1 |
| flink-dynamic-runtime | 9 | 47 | 47 | 0 | 0 | 0 |
| **合計** | **47** | **270** | **269** | **0** | **0** | **1** |

報告時間範圍為 **2026-12-25 01:39:08～02:19:11**。

各模組現有報告均晚於各自最新 Java 原始碼修改時間。本輪核對的 13 個主要編譯類別，其 `.class` 時間也均晚於對應 `.java`。

唯一跳過項目為 `ComputeJobAndComponentOpsLiveTest.launchesMultiSourceFlinkJobAgainstLiveFlinkRestApi`，屬 Wave 5 活體驗收範圍，不計入缺陷。

## 4.2 與第六輪比較

| 指標 | 第六輪 | 第七輪 | 差異 |
|---|---:|---:|---:|
| Surefire XML | 45 | 47 | +2 |
| Java 測試數 | 253 | 270 | +17 |
| Java 通過 | 252 | 269 | +17 |
| Java 失敗 | 0 | 0 | 0 |
| Java 錯誤 | 0 | 0 | 0 |
| Java 跳過 | 1 | 1 | 0 |
| 前端契約測試 | 12 | 12 | 0 |

新增的 17 項 Java 測試均已通過。

## 4.3 前端及 Python

| 驗證項目 | 執行方式 | 結果 |
|---|---|---|
| 前端契約測試 | Node.js v24.21.0 唯讀權限模式 | ✅ 12／12 |
| RUNNING 狀態及重試入口 | React 實際渲染契約 | ✅ |
| TypeScript 型別檢查 | `--noEmit --incremental false` | ✅ 退出碼 0 |
| Python 原始單元測試 | `python -B` | ✅ 5／5 |
| 權威版本覆蓋及省略版本補值 | Worker／Runner 記憶體契約 | ✅ |
| 非法版本拒絕 | Worker／Runner 記憶體契約 | ✅ |
| Doris／HBase 補充 Runtime 基線驗證 | 現有編譯類別、記憶體儲存 | ✅ 16／16 |
| 非空切點歷史完整性 | 正式算子、記憶體恢復 | ❌ 漏算 |
| 同版本重新激活冪等性 | 正式 Poller、算子、記憶體恢復 | ❌ 重複累加 |

**驗證限制**

本輪遵守純唯讀要求，未重新執行 Maven 建置、Flyway、Vite 建置或需要建立暫存檔案的完整 Python 測試套件。

Python 專案共有 23 個測試方法，其中 5 項直接重跑，另外 2 項使用記憶體替身執行原始版本契約斷言。

兩個新增 Java 反例均使用現有編譯類別，Flink RuntimeContext、Keyed State、Operator State 採記憶體替身。未重新啟動活體 Flink、MySQL、Doris 或 HBase 叢集。

---

# 五、最終簽核

| 編號 | 優先級 | 最終判定 | 阻擋 Wave 4 |
|---|---|---|---|
| R6-01 原始反例 | P0 | 🟢 U1 精確等於 105，指定測試通過 | 否 |
| R6-02 | P0 | 🟢 外部版本柵欄及 Runtime 基線隔離閉合 | 否 |
| **R7-01** | **P0** | 🔴 切點過濾後漏算，實際 5、正確 105 | **是** |
| **R7-02** | **P0** | 🔴 同版本重新激活重複累加，實際 205、正確 105 | **是** |

## **`NEEDS FIX`**

兩項阻斷缺陷均已實際重現，而且都能在 Checkpoint 恢復後讓兩個平行子任務取得 `ONLINE` 資格。

建議優先修正 R7-01、R7-02，補齊對應回歸測試，再執行第八輪最終簽核複審。

**本輪全程純唯讀，未修改任何專案檔案，亦未建立審查報告檔案。**