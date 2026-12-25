# 第九輪實作複審 — OpenSpec v2.6

## 🔴 `NEEDS FIX`

**Wave 1～3 最終簽核暫不通過。**

第八輪指定的 6 項新增回歸測試全部通過，兩項原始反例均已修正。但本輪使用現行編譯類別補充驗證，仍重現兩個恢復相容性問題，其中一項會使漏算結果取得 `ONLINE` 資格。

| 優先級 | 殘留數量 | 議題 |
|---|---:|---|
| 🔴 P0 | **1** | 改變平行度恢復後，舊版缺損標記遺失，U1＝5 仍取得 ONLINE |
| 🟠 P1 | **1** | 恢復期間算子讀取不同快照，激活世代永久錯位 |
| 🟡 P2 | 0 | — |
| **合計** | **2** | **阻擋簽核** |

| 審查指標 | 結果 |
|---|---:|
| R8 指定新增回歸測試 | ✅ 6／6 |
| R8 原始反例修正 | ✅ 2／2 |
| R8 議題徹底閉合 | 0／2 |
| Java Surefire | 282／283 |
| Java 失敗／錯誤／跳過 | 0／0／1 |
| 前端契約測試實際重跑 | ✅ 12／12 |
| TypeScript 唯讀型別檢查 | ✅ 通過 |
| Python 原始單元測試實際重跑 | ✅ 5／5 |
| Python 版本契約記憶體驗證 | ✅ 2／2 |
| 專案檔案修改 | **0** |

本輪已排除指定的 Wave 4、Wave 5 及 Target Environment Follow-up。

---

# 一、R8-01、R8-02 結案核對表

| 編號 | 原優先級 | 原始反例 | 最終判定 |
|---|---|---|---|
| R8-01 | P0 | ✅ 固定平行度恢復時，缺損 U1＝5 無法 ONLINE | 🔴 部分閉合，改變平行度後仍可繞過完整性判定 |
| R8-02 | P0 | ✅ 雙向交錯均取得 105，未重現 205 或 5 | 🟠 部分閉合，恢復快照不一致時世代錯位 |

## 審查檔案

以下統一使用簡稱標示實際行號。

| 簡稱 | 實際檔案 |
|---|---|
| Compute | [DynamicFeatureComputeFunction.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java) |
| Fanout | [DynamicDimensionFanoutFunction.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicDimensionFanoutFunction.java) |
| Routed | [RoutedFeatureEvent.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/routing/RoutedFeatureEvent.java) |
| Test | [V2CutoverSecurityAndRoutingMiniClusterTest.java](./flink-dynamic-runtime/src/test/java/com/bdp/flink/V2CutoverSecurityAndRoutingMiniClusterTest.java) |
| XML | [目標 Surefire 測試報告](./flink-dynamic-runtime/target/surefire-reports/TEST-com.bdp.flink.V2CutoverSecurityAndRoutingMiniClusterTest.xml) |

---

# 二、R8-01 — 舊版缺損 checkpoint 完整性證明

## 2.1 實作核對

| 核對項目 | Compute 行號 | 結果 |
|---|---|---|
| 新增 `hotCutoffProof` 能力標記 | 358–359 | ✅ |
| `Coverage` 持久化 `legacyGap` | 360–375 | ✅ |
| 完整性判斷拒絕 `legacyGap` | 410–418 | ✅ |
| 三項覆蓋證明共同驗證 | 568–573 | ✅ |
| 缺少切點能力時標記不可證明 | 574–580 | ✅ |
| 撤銷舊版待送 ACK | 583–585 | ✅ |
| 排除舊版已完成 checkpoint 證明 | 586–594 | ✅ |
| 舊版激活狀態遷移 | 595–602、787–794 | ✅ |
| 正常舊桶遷移與新世代清理 | 1080–1093 | ✅ |
| Checkpoint 建立完整性證明 | 1303–1325 | ✅ |
| 新版覆蓋格式持久化 | 1341–1349 | ✅ |
| Checkpoint 完成時再次核對 | 1364–1375 | ✅ |
| 改變平行度後保留缺損標記 | 538–545、616–625 | ❌ |

核心修正已正確實作。

```java
jointCoverage = progress.jointCoverage()
        && progress.dimensionProof()
        && progress.hotCutoffProof();
```

缺少能力標記時，亦會建立不可證明的覆蓋狀態。

```java
if (!progress.hotCutoffProof()
        || (!progress.dimensionProof()
        && !coverage.firstPostTsByPartition().isEmpty()))
    coverage = coverage.unprovable();
```

`dimensionsComplete()` 最終要求：

```java
return !legacyGap && incompleteDimensions.isEmpty();
```

在相同狀態擁有者的恢復路徑下，這組修正有效。

## 2.2 指定回歸測試核對

| 測試 | Test 行號 | XML 行號 | 結果 |
|---|---|---:|---|
| `legacyHotWindowWithMissingBucketCannotRecoverOnlineProof` | 699–770 | 406 | ✅ |
| `preEpochCheckpointKeepsActiveBucketsOnlyUntilRemoval` | 645–690 | 548 | ✅ |
| `hotWindowUsesKeyHistoryAcrossJobReplayFloor`，11:20 | 595–599 | 3936 | ✅ |
| 同上，11:21 | 595–599 | 4123 | ✅ |
| `liveWindowDetectedAfterCatchupAlsoIgnoresLaunchFloor` | 607–619 | 515 | ✅ |
| `hotLifetimeCutoffPersistsFilteredGapsForReplayAndLiveRows` | 621–643 | 2732 | ✅ |

新增缺損狀態測試已具備以下實質斷言。

| 驗證條件 | Test 行號 | 結果 |
|---|---|---|
| 使用 11:21 作業切點 | 701 | ✅ |
| 保留 `jointCoverage` 與 `dimensionProof` | 720–722 | ✅ |
| 確認原始缺口紀錄為空 | 723 | ✅ |
| 主動移除 `hotCutoffProof` | 724–726 | ✅ |
| 模擬歷史 100 遺失，僅保留 5 | 741–749 | ✅ |
| CP7、CP8 保持 WARMING_UP | 744–756 | ✅ |
| 新格式再次恢復仍不得就緒 | 757–767 | ✅ |
| 所有 ACK 均不得 ONLINE | 769 | ✅ |

**第八輪 R8-01 的原始測試情境已修正。**

## 🔴 R9-01（P0）改變平行度恢復後，缺損標記遺失

**關聯 R8-01，本輪使用現行編譯類別實際重現。**

### 根本原因

[Compute 第 538–545 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java#L538) 在讀取 Union State 時，先以 `owner` 篩選整份恢復資料。

```java
for (CatchupGateSnapshot gate : unionCatchupGateState.get()) {
    if (!owner.equals(gate.getOwner())) continue;
```

而第 616–625 行的 `stateOwner()` 將以下兩個值納入識別。

```java
task.getIndexOfThisSubtask()
task.getNumberOfParallelSubtasks()
```

這代表平行度由 1 改成 2 時，原本的 Gate Snapshot 不會被任何新子任務採納。

被一併丟失的資料包含：

- `legacyGap` 缺損標記。
- 原有熱視窗覆蓋資訊。
- 激活世代及簽章。
- 原有完整性收據與缺口資訊。

另一方面，Keyed State 可以依 Key Group 重新分配並保留既有時間桶。

若重新建立的激活簽章與舊桶相同，Compute 第 1083 行不會清除該桶，而第 1207–1216 行會建立 `legacyGap=false` 的全新覆蓋狀態。

### 本輪補充驗證

使用正式 Compute 編譯類別、正式 Groovy SUM 腳本、KeyGroup 分配、記憶體 Keyed State 與 Union State，執行以下恢復流程。

| 步驟 | 實際結果 |
|---|---|
| CP7 模擬舊版缺損熱視窗 | U1＝5 |
| 移除 `hotCutoffProof` | 成功 |
| 維持平行度 1 恢復 | `legacyGap=true` |
| CP8 重新寫入新版格式 | `hotCutoffProof=true`、`legacyGap=true` |
| CP8 改為平行度 2 恢復 | 兩個子任務均重新建立覆蓋 |
| 其他維度推進雙分區共同覆蓋 | 3,600,000 ms |
| CP9 完成 | **雙子任務 ONLINE** |
| U1 零值事件重新讀桶 | **5.00000000** |

### 對照組

| 情境 | CP9 缺損標記 | CP9 狀態 | U1 |
|---|---|---|---:|
| 平行度 1 → 1 | `true` | WARMING_UP | 5 |
| 平行度 1 → 2，Subtask 0 | `false` | **ONLINE** | **5** |
| 平行度 1 → 2，Subtask 1 | `false` | **ONLINE** | — |

實際記憶體測試取得的 ACK 如下。

```text
[0, ONLINE, 9, 3600000]
[1, ONLINE, 9, 3600000]
```

另以更早期的 `version/cutoff` keyed signature 模擬恢復，同樣取得雙子任務 `ONLINE`，且重新讀桶時因遷移識別遺失而得到 0。

**正確值應為 105，目前仍存在錯誤聚合通過完整性閘門的路徑。**

正式作業 [BdpDynamicFeatureJob.java 第 84、154 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/BdpDynamicFeatureJob.java#L84) 允許設定平行度，現行恢復邏輯亦未拒絕這類狀態，因此計入本輪缺陷。

### 結案要求

1. 將不可證明的歷史缺損標記與子任務專屬 ACK、offset 證明分開恢復。
2. 改變平行度時，可撤銷原有就緒證明，但必須保留仍可能影響既有時間桶的缺損資訊。
3. 若無法安全遷移，應拒絕該類恢復，或完成可驗證的完整重建。
4. 新增舊版缺損狀態經新版 CP8 再改變平行度恢復的測試，確認 U1＝5 時不得取得 `ONLINE`。

---

# 三、R8-02 — 跨激活世代雙輸入交錯

## 3.1 路由世代實作核對

### RoutedFeatureEvent

| 核對項目 | Routed 行號 | 結果 |
|---|---|---|
| 新增 `activationEpoch` | 18–19 | ✅ |
| 保留 0 作為舊版相容值 | 18 | ✅ |
| Getter／Setter | 58–59 | ✅ |
| 保留重播及完整性收據欄位 | 24–31 | ✅ |

### DynamicDimensionFanoutFunction

| 核對項目 | Fanout 行號 | 結果 |
|---|---|---|
| 激活世代及重播紀錄 | 46–50 | ✅ |
| Union State 恢復及舊版 epoch 映射 | 68–95 | ✅ |
| Checkpoint 持久化世代高水位 | 106–111 | ✅ |
| 重複激活判斷 | 125–129 | ✅ |
| 新世代遞增 | 131–137 | ✅ |
| REMOVE 保留世代高水位 | 139–143 | ✅ |
| `collectFeature()` 統一附加世代 | 145–150 | ✅ |
| 完整性收據附加世代 | 288–300 | ✅ |
| 歷史重播附加世代 | 303–319、346–353 | ✅ |
| 即時特徵及閒置子任務進度附加世代 | 335–353 | ✅ |
| 恢復期間延遲重播 | 196–204、275–281 | ✅ |
| 重複 UPSERT 與 REMOVE | 379–412 | ✅ |

第 232、261 行的 `-1`、`-2` 為作業／分區通用進度事件，不屬於個別特徵激活資料，未附加特徵世代符合現行設計。

### DynamicFeatureComputeFunction

| 核對項目 | Compute 行號 | 結果 |
|---|---|---|
| Gate 新增廣播世代與有效世代狀態 | 296–307 | ✅ |
| 分離廣播游標與有效世代 | 464–470 | ✅ |
| 恢復兩組世代 | 546–560 | ✅ |
| 恢復時避免錯誤推進落後廣播游標 | 796–805 | ✅ |
| `dataAhead()` 與 `stale()` | 812–819 | ✅ |
| 撤銷舊世代待完成證明及 ACK | 821–836 | ✅ |
| 新世代重建激活狀態 | 874–900 | ✅ |
| 延遲 REMOVE 不撤銷已預推進世代 | 972–978 | ✅ |
| 同世代 UPSERT 收斂 | 983–1004 | ✅ |
| 更新收據與聚合前拒絕過期事件 | 1013–1016 | ✅ |
| 收據及分區完整性更新 | 1032–1044 | ✅ |
| 新世代清理舊桶及累加狀態 | 1080–1093 | ✅ |
| 新世代資料及收據預推進 | 1135–1168 | ✅ |
| 兩組世代持久化 | 1342–1345 | ✅ |
| 算子恢復快照不一致時世代收斂 | 708–725、796–805、983–1004 | ❌ |

關鍵的過期事件過濾現在位於資料處理入口。

```java
long epoch = routed.getActivationEpoch();
if (epoch > 0 && stale(featureId, epoch)) return;
```

此判斷早於特徵覆蓋、收據及時間桶更新，已能阻止第八輪原始反例中的舊重播污染新世代。

## 3.2 雙向交錯回歸測試

| 測試 | Test 行號 | XML 行號 | 結果 |
|---|---|---:|---|
| `broadcastOvertakesFirstEpochReplay`，11:20 | 848–852 | 3195 | ✅ |
| 同上，11:21 | 848–852 | 3342 | ✅ |
| `secondEpochReplayAndLiveRowsOvertakeBroadcast`，11:20 | 901–905 | 4343 | ✅ |
| 同上，11:21 | 901–905 | 4490 | ✅ |
| `checkpointWhileDataIsAheadKeepsBothEpochsAndRevokesInFlightProof` | 854–899 | 63 | ✅ |
| 同版本重新激活，直接恢復 | 601–605 | 2761 | ✅ |
| 同版本重新激活，REMOVE 期間恢復 | 601–605 | 2906 | ✅ |

共用測試 `runInterleaving()` 的實質斷言亦已逐項核對。

| 驗證內容 | Test 行號 | 結果 |
|---|---|---|
| 正式 Poller 產生 UPSERT／REMOVE／UPSERT | 907–914 | ✅ |
| U1 10:05 金額 100、CP1 恢復 | 915–918 | ✅ |
| 第一代重播與兩筆收據均為 epoch 1 | 919–922 | ✅ |
| 控制廣播先行 | 926–929 | ✅ |
| 第二代重播與兩筆收據均為 epoch 2 | 930–933 | ✅ |
| 延遲第一代資料完全無輸出 | 934–937 | ✅ |
| 第二代重播結果精確等於 100 | 938–939 | ✅ |
| 加入 5 後精確等於 105 | 940–941 | ✅ |
| 延遲 REMOVE、UPSERT | 942–945 | ✅ |
| CP7 恢復及 Poller 重送 | 946–949 | ✅ |
| CP8 暖機、CP9 雙子任務 ONLINE | 950–954、996–1011 | ✅ |
| CP9 後重新讀取 U1 仍為 105 | 953–954 | ✅ |
| 實際 `getFinalVal()` 精確比較 | 1201–1206 | ✅ |

**第八輪 R8-02 的兩個指定交錯方向均已修正。**

## 🟠 R9-02（P1）恢復快照不一致造成激活世代永久錯位

**關聯 R8-02，本輪使用現行 Fanout、Compute 及 Poller 編譯類別實際重現。**

### 根本原因

目前 `activationEpoch` 由 Fanout 與 Compute 各自遞增，再透過路由事件核對。

恢復期間，兩個算子會分別讀取控制面快照。

| 檔案 | 行號 | 行為 |
|---|---|---|
| Fanout | 179–203 | 取得快照，判定已重播路由與待重播特徵 |
| Compute | 708–725 | 取得快照，移除當下不存在的激活簽章及廣播活動狀態 |
| Compute | 796–805 | 找不到有效簽章時遞增世代 |
| Compute | 983–1004 | 廣播活動狀態不存在時再次激活 |
| Compute | 1013–1016 | 拒絕低於有效世代的路由事件 |

正式 [WorkloadSession.java 第 26–43 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/control/WorkloadSession.java#L26) 允許每個 Task 本地刷新快照。Fanout 與 Compute 並沒有共同凍結的恢復快照。

因此，同一次恢復過程中可能取得不同的特徵集合。

### 本輪實際重現

使用正式 `HttpMetadataPoller.diffSnapshot()`、Fanout、Compute、Groovy SUM 與記憶體控制面及狀態替身，保持相同 feature ID、version、cutoff 及平行度。

| 步驟 | Fanout 世代 | Compute 世代 | U1 |
|---|---:|---:|---:|
| 第一次激活 | 1 | 1 | 100 |
| CP1 持久化 | 1 | 1 | 100 |
| Compute 恢復時快照暫時缺少該特徵 | — | 保留高水位 1 | — |
| Fanout 恢復時快照已重新包含該特徵 | 1 | — | — |
| Poller 重送相同版本 UPSERT | **1** | **2** | — |
| 新增金額 5 | 1 | 2 | **無新輸出** |
| 雙分區後續事件推進 | 1 | 2 | 無新輸出 |
| CP9 完成 | 1 | 2 | WARMING_UP |
| CP9 再次恢復 | **1** | **2** | **仍無新輸出** |

實際 Fanout 路由資料已正確附帶世代。

```text
[1, null,       39660000]
[1, user_id=U1, 39660000]
```

但 Compute 已將有效世代推進至 2，因此第 1015 行會直接丟棄這兩筆合法資料。

### 對照組

| 驗證項目 | 恢復快照一致 | 恢復快照不一致 |
|---|---|---|
| Fanout 世代 | 1 | 1 |
| Compute 世代 | 1 | 2 |
| U1 聚合輸出 | 100 → 105 | **僅有 100** |
| CP9 | ONLINE | **WARMING_UP** |
| CP9 恢復後 U1 重讀 | 105 | **無輸出** |
| 世代自行收斂 | ✅ | ❌ |

本項定級為 **P1**。已確認合法事件持續被丟棄、特徵無法正常恢復，本次反例未觀察到錯誤結果取得 `ONLINE`。

### 現有回歸測試未涵蓋的原因

Test 第 969–980 行的 `HotWindowJob.open()` 使用同一份快照初始化兩個 Fanout 和兩個 Compute 子任務。

```java
TransientRuntimeCredentialManager.getInstance()
    .seedSnapshotForTesting(options.getAttemptId(), snapshot);
```

這能驗證一致快照下的雙輸入交錯，但無法覆蓋正式控制面在恢復期間發生特徵集合變化的情況。

### 結案要求

1. 為 Fanout 與 Compute 建立共同且可持久化的激活世代來源，或提供可驗證的恢復協調機制。
2. 避免單一算子僅根據本地瞬間缺席的快照自行遞增世代。
3. 世代失配時必須能安全重新協調或明確中止恢復，避免持續靜默丟棄合法事件。
4. 新增恢復快照不一致的雙向測試，核對後續 checkpoint、重播與 U1＝105 的最終結果。

---

# 四、全模組測試報告核對摘要

## 4.1 Java Surefire

已逐份解析 Maven 八個模組的 `target/surefire-reports/TEST-*.xml`，並交叉比對 XML 宣告統計與實際 `testcase`、`failure`、`error`、`skipped` 節點。

| Maven 模組 | 報告 | 測試數 | 通過 | 失敗 | 錯誤 | 跳過 |
|---|---:|---:|---:|---:|---:|---:|
| platform-common | 6 | 21 | 21 | 0 | 0 | 0 |
| platform-cluster | 4 | 25 | 25 | 0 | 0 | 0 |
| platform-datasource | 1 | 9 | 9 | 0 | 0 | 0 |
| platform-job-ops | 5 | 52 | 52 | 0 | 0 | 0 |
| platform-feature-center | 8 | 70 | 70 | 0 | 0 | 0 |
| platform-data-explorer | 4 | 23 | 23 | 0 | 0 | 0 |
| platform-server | 10 | 23 | 22 | 0 | 0 | 1 |
| flink-dynamic-runtime | 9 | 60 | 60 | 0 | 0 | 0 |
| **合計** | **47** | **283** | **282** | **0** | **0** | **1** |

報告時間範圍為 **2026-12-25 01:39:08～03:03:27**。

所有模組現有報告均晚於各自最新 Java 原始碼修改時間。

唯一跳過的測試為：

`ComputeJobAndComponentOpsLiveTest.launchesMultiSourceFlinkJobAgainstLiveFlinkRestApi`

屬 Wave 5 活體驗收範圍，不計入本輪缺陷。

## 4.2 與第八輪比較

| 指標 | 第八輪 | 第九輪 | 差異 |
|---|---:|---:|---:|
| Surefire XML | 47 | 47 | 0 |
| Java 測試數 | 277 | 283 | +6 |
| Java 通過 | 276 | 282 | +6 |
| Java 失敗 | 0 | 0 | 0 |
| Java 錯誤 | 0 | 0 | 0 |
| Java 跳過 | 1 | 1 | 0 |
| Flink 測試數 | 54 | 60 | +6 |
| 目標 MiniCluster 測試數 | 28 | 34 | +6 |

新增六項測試全部通過。

## 4.3 Flink 編譯及打包時效性

| 類別 | Java 修改時間 | class 修改時間 |
|---|---|---|
| RoutedFeatureEvent | 02:57:36 | 03:02:24 |
| DynamicDimensionFanoutFunction | 02:58:28 | 03:02:24 |
| DynamicFeatureComputeFunction | 03:01:45 | 03:02:25 |
| V2CutoverSecurityAndRoutingMiniClusterTest | 03:02:10 | 03:03:29 |

目標 XML 產生於 03:03:27，34 項全部通過。現存測試 class 的修改時間較 XML 晚約兩秒，原始碼則早於 XML。

另已直接比對 JAR 內的編譯內容。

| 打包產物 | 時間 | 核對結果 |
|---|---|---|
| `flink-dynamic-runtime-1.0.0-SNAPSHOT-shaded.jar` | 03:03:38 | ✅ 14／14 個相關 class 一致 |
| `flink-dynamic-runtime-1.0.0-SNAPSHOT.jar` | 03:03:39 | ✅ 14／14 個相關 class 一致 |

第八輪記錄的 JAR 過舊問題已排除。

## 4.4 前端及 Python

| 驗證項目 | 執行方式 | 結果 |
|---|---|---|
| 前端契約測試 | Node.js v24.21.0 唯讀權限模式 | ✅ 12／12 |
| React 實際渲染契約 | RUNNING 狀態、重試入口 | ✅ |
| TypeScript 型別檢查 | `--noEmit --incremental false` | ✅ 退出碼 0 |
| Python 原始單元測試 | `python -B` | ✅ 5／5 |
| 權威版本覆蓋及省略版本補值 | Worker／Runner 記憶體契約 | ✅ |
| 非法版本拒絕 | Worker／Runner 記憶體契約 | ✅ |
| 固定平行度缺損 checkpoint 恢復 | 現行 Compute 編譯類別 | ✅ |
| 改變平行度缺損 checkpoint 恢復 | 現行 Compute 編譯類別 | ❌ |
| Fanout／Compute 一致快照恢復 | 現行編譯類別 | ✅ |
| Fanout／Compute 不一致快照恢復 | 現行編譯類別 | ❌ |

### 驗證限制

- Java 全模組統計取自既有 Surefire XML，未重新執行 Maven。
- Python 專案共 23 個測試方法，直接重跑 5 項，另以記憶體替身驗證 2 項版本契約，未涵蓋完整 mTLS 傳輸。
- Flink 補充驗證使用現行正式編譯類別，以及記憶體 RuntimeContext、Keyed State、Operator State 和控制面替身。
- 舊版缺損狀態採模擬 checkpoint 內容，未取得歷史版本實際序列化 checkpoint。
- 平行度切換採記憶體狀態重新分配驗證，尚未執行真實 Flink 叢集 rescale。
- 未啟動活體叢集、執行 Flyway、Vite 建置或修改 OpenSpec 任務狀態。

---

# 五、最終簽核

| 議題 | 最終判定 | 阻擋 Wave 4 |
|---|---|---|
| R8-01 固定平行度舊版缺損證明撤銷 | ✅ 通過 | 否 |
| R8-01 正常舊桶與新版狀態恢復 | ✅ 通過 | 否 |
| R8-02 控制廣播超越舊重播 | ✅ 105 | 否 |
| R8-02 新世代資料超越控制廣播 | ✅ 105 | 否 |
| R8-02 預推進期間 checkpoint 恢復 | ✅ 通過 | 否 |
| R9-01 改變平行度後缺損證明遺失 | 🔴 P0，U1＝5 仍 ONLINE | **是** |
| R9-02 恢復快照不一致造成世代錯位 | 🟠 P1，合法資料持續遭丟棄 | **是** |

## 🔴 `NEEDS FIX`

現行修正已解決第八輪指定的主要交錯問題，但尚未滿足跨恢復情境的完整性及世代一致性要求。

**R9-01 單獨一項已足以阻擋 `READY FOR WAVE 4`。**

建議完成 R9-01、R9-02 修正及相應回歸測試後，再進行第十輪最終簽核複審。

**本輪全程純唯讀，未修改任何專案檔案，亦未建立審查報告檔案。**