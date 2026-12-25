# 第八輪實作複審 — OpenSpec v2.6

## 🔴 `NEEDS FIX`

**Wave 1～3 最終簽核暫不通過。**

第七輪指定的新增回歸測試全部通過，但本輪補充驗證仍發現兩條可能讓錯誤聚合值取得 `ONLINE` 資格的路徑。其中一條已使用現行編譯類別直接重現，另一條涉及舊版 checkpoint 相容性。

| 優先級 | 殘留數量 | 議題 |
|---|---:|---|
| 🔴 P0 | **2** | 跨激活世代重播重複累加、舊版缺損 checkpoint 繼承完整性證明 |
| 🟠 P1 | 0 | — |
| 🟡 P2 | 0 | — |
| **合計** | **2** | **均阻擋簽核** |

| 審查指標 | 結果 |
|---|---:|
| R7 原始指定回歸測試 | ✅ 全部通過 |
| R7 議題徹底閉合 | 0／2 |
| Java Surefire | 276／277 |
| Java 失敗／錯誤／跳過 | 0／0／1 |
| 前端契約測試實際重跑 | 12／12 |
| TypeScript 唯讀型別檢查 | ✅ 通過 |
| Python 原始單元測試唯讀重跑 | 5／5 |
| Python 版本契約記憶體驗證 | 2／2 |
| 專案檔案修改 | **0** |

本輪已排除指定的 Wave 4、Wave 5 及 Target Environment Follow-up。

---

# 一、R7-01、R7-02 結案核對表

| 編號 | 原優先級 | 原始反例 | 最終判定 |
|---|---|---|---|
| R7-01 | P0 | ✅ 11:20、11:21 均取得 105 | 🟡 部分閉合，舊版缺損 checkpoint 仍可繼承錯誤證明 |
| R7-02 | P0 | ✅ 正常順序重新激活取得 105 | 🔴 未閉合，控制事件超越舊世代重播時仍取得 205 |

---

# 二、R7-01 — 激活前事件遭切點下界誤丟棄

## 2.1 現行實作核對

[DynamicFeatureComputeFunction.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java)

| 核對項目 | 實際行號 | 結果 |
|---|---|---|
| 過濾事件缺口記錄 `recordFilteredGap()` | 371–373 | ✅ |
| 缺口上界及閒置維度完整性重新計算 | 375–411 | ✅ |
| 雙分區共同覆蓋公式 | 422–442 | ✅ |
| 接收 Fanout 完整性標記 | 960–970 | ✅ |
| 熱新增視窗跳過作業切點下界 | 971–976 | ✅ |
| 切點過濾後同步記錄缺口 | 977 | ✅ |
| 重播事件不推進激活後覆蓋 | 978–982 | ✅ |
| 啟動期視窗重播下界 | 1130–1137 | ✅ |
| `LIFETIME <= cutoffTs` 守衛 | 1133 | ✅ |
| 已過期維度時間桶拒絕入桶 | 1147–1161 | ✅ |
| Checkpoint 就緒證明凍結 | 1210–1237 | ✅ |
| Checkpoint 完成後重新核對完整性 | 1264–1284 | ✅ |
| 舊版已漏算狀態的完整性證明失效 | 546–577 | ❌ |

核心修正位於第 975–977 行。

```java
boolean hotWindow = !isLifetime &&
        (meta.isActivatedAfterBootstrap() || coverage != null);

boolean expired = !hotWindow &&
        outsideReplayBoundary(meta, event.getEventTimeMs(),
                effectiveCutoffTs, isLifetime);

if (expired && coverage != null)
    coverage.recordFilteredGap(partitionKey(event),
            event.getEventTimeMs());
```

現行熱新增視窗已不再使用啟動期切點下界裁切有效歷史。啟動期視窗與累計型特徵的原有守衛亦有保留。

**第七輪原始切點漏算反例已修正。**

## 2.2 指定回歸測試核對

[V2CutoverSecurityAndRoutingMiniClusterTest.java](./flink-dynamic-runtime/src/test/java/com/bdp/flink/V2CutoverSecurityAndRoutingMiniClusterTest.java)

[Surefire XML 測試報告](./flink-dynamic-runtime/target/surefire-reports/TEST-com.bdp.flink.V2CutoverSecurityAndRoutingMiniClusterTest.xml)

| 測試 | Java 行號 | XML 行號 | 結果 |
|---|---|---:|---|
| 11:20 切點邊界 | 595–599 | 3516 | ✅ |
| 11:21 切點邊界 | 595–599 | 3678 | ✅ |
| 追平後動態辨識熱新增視窗 | 607–619 | 370 | ✅ |
| LIFETIME 重播及即時事件過濾缺口 | 621–643 | 2696 | ✅ |
| 啟動期混合 LIFETIME／ROLLING | 172–289 | 89 | ✅ |
| 激活前缺口阻擋 ONLINE | 580–583 | 3258 | ✅ |
| 緩衝淘汰後恢復 | 585–588 | 3441 | ✅ |
| 僅有進度而無緩衝收據 | 590–593 | 3032 | ✅ |
| 閒置維度完整性 | 575–578 | 3797 | ✅ |

### 關鍵測試條件

| 核對內容 | Java 行號 | 結果 |
|---|---|---|
| 非空作業切點 680／681 分鐘 | 595–598、693–698 | ✅ |
| 作業最大回溯 2 小時 | 699 | ✅ |
| 亂序上限 15 分鐘 | 700 | ✅ |
| 作業重播起點為切點前 135 分鐘 | 701 | ✅ |
| 啟動特徵 2 小時、熱新增特徵 1 小時 | 704–706 | ✅ |
| 正式 `CutoverPlan` 驗證 | 715–716 | ✅ |
| U1 10:05 金額 100 | 722 | ✅ |
| Checkpoint 1 恢復 | 723 | ✅ |
| U1 11:01 金額 5 | 738 | ✅ |
| Checkpoint 7 恢復 | 741 | ✅ |
| Checkpoint 8 暖機、9 雙子任務 ONLINE | 746–750、791–805 | ✅ |
| 恢復後以零值事件重新讀取 U1 時間桶 | 751–753 | ✅ |
| 實際 `getFinalVal()` 精確比較 | 975–980 | ✅ |

第 979 行確實使用實際聚合結果進行斷言。

```java
assertEquals(0,
    BigDecimal.valueOf(amount)
        .compareTo(matches.get(0).getFinalVal()));
```

本輪亦以現有編譯類別補充執行記憶體恢復驗證。

| 作業切點 | U1 首次重播 | 加入 5 | 恢復後重讀 | CP9 |
|---|---:|---:|---:|---|
| 11:20 | 100 | 105 | 105 | 雙子任務 ONLINE |
| 11:21 | 100 | 105 | 105 | 雙子任務 ONLINE |

---

## 🔴 R8-01（P0）舊版缺損 checkpoint 仍可繼承完整性證明

**關聯 R7-01，屬舊版狀態相容性殘留風險。**

### 根本原因

[DynamicFeatureComputeFunction.java:546–577](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java)

恢復邏輯目前依靠下列兩個標記決定是否信任既有覆蓋證明。

```java
jointCoverage = progress.jointCoverage()
        && progress.dimensionProof();
```

第七輪有缺陷的實作已具備這兩個標記。因此，即使當時曾錯誤丟棄 10:05 的金額 100，原有狀態仍可能同時符合以下條件。

- `jointCoverage = true`
- `dimensionProof = true`
- `unbufferedMaxTs` 表示沒有缺口
- U1 時間桶實際僅剩 5

現行相容處理還會延續舊版聚合。

| 檔案 | 行號 | 行為 |
|---|---|---|
| `DynamicDimensionFanoutFunction.java` | 79–89、119–123 | 接受舊版 `id/version` 路由並視為已重播 |
| `DynamicFeatureComputeFunction.java` | 570–577、759–762 | 採納舊版激活狀態 |
| 同上 | 1009–1018 | 遷移舊版 keyed signature，保留既有時間桶 |
| 同上 | 1223–1231 | 依既有覆蓋資料建立就緒證明 |

### 本輪補充驗證

我依第七輪已記錄的漏算結果，在記憶體中構造舊版 checkpoint 狀態，保留原有覆蓋格式、舊版路由及 keyed signature，再交由現行編譯類別執行恢復。

| 驗證項目 | 正常新版狀態 | 模擬舊版缺損狀態 |
|---|---:|---:|
| 切點 | 11:21 | 11:21 |
| Checkpoint 7 | WARMING_UP | WARMING_UP |
| Checkpoint 8 | WARMING_UP | WARMING_UP |
| Checkpoint 9 Subtask 0 | ONLINE | **ONLINE** |
| Checkpoint 9 Subtask 1 | ONLINE | **ONLINE** |
| 共同覆蓋時間 | 3,600,000 ms | 3,600,000 ms |
| 恢復後 U1 | 105 | **5** |

**證據限制：** 此項使用模擬舊版 checkpoint 內容驗證現行恢復邏輯，未取得第七輪實際序列化 checkpoint 檔案。問題成立的前提是允許從該缺陷版本產生的狀態恢復。

現有 `preEpochCheckpointKeepsActiveBucketsOnlyUntilRemoval()` 第 645–690 行驗證了正常舊桶的保留與移除，尚未涵蓋已漏算的舊桶。

### 結案要求

1. 為覆蓋證明增加可區分本次切點修正的格式版本或能力標記。
2. 對無法證實完整性的舊版熱視窗狀態，撤銷既有就緒證明並安全重建，或明確拒絕從該類 checkpoint 恢復。
3. 增加舊版 U1 僅剩 5，但覆蓋標記完整的恢復測試，確認不得直接取得 `ONLINE`。

---

# 三、R7-02 — 同版本重新激活重複累加

## 3.1 激活世代實作核對

### Fanout 算子

[DynamicDimensionFanoutFunction.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicDimensionFanoutFunction.java)

| 核對項目 | 行號 | 結果 |
|---|---|---|
| 激活世代與已重播版本容器 | 46–50 | ✅ |
| Union State 恢復世代與移除狀態 | 73–90 | ✅ |
| Checkpoint 持久化激活世代 | 100–107 | ✅ |
| 同版本同切點避免重複重播 | 119–123 | ✅ |
| 新世代遞增 | 125–131 | ✅ |
| REMOVE 保留世代高水位 | 133–137 | ✅ |
| 恢復期間新增特徵延遲重播 | 183–191、262–268 | ✅ |
| 重複 UPSERT 抑制 | 377–389 | ✅ |
| REMOVE 取消待重播 | 393–401 | ✅ |
| 重播資料攜帶激活世代 | 333–340 | ❌ |
| 分區完整性收據攜帶激活世代 | 275–287 | ❌ |

### Compute 算子

[DynamicFeatureComputeFunction.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java)

| 核對項目 | 行號 | 結果 |
|---|---|---|
| Checkpoint 世代及激活簽章欄位 | 296–301 | ✅ |
| 恢復世代與簽章 | 533–538 | ✅ |
| 判斷相同激活條件 | 752–757 | ✅ |
| 正常恢復沿用原簽章 | 764–772 | ✅ |
| REMOVE 清除激活簽章及證明 | 774–789 | ✅ |
| 重複 UPSERT 不重建激活世代 | 816–840 | ✅ |
| 新世代清空舊時間桶與累加狀態 | 1006–1019 | ✅ |
| Checkpoint 持久化世代及簽章 | 1253–1254 | ✅ |
| 驗證輸入事件所屬激活世代 | 1061–1094 | ❌ |

兩個算子都已具備各自持久化的激活世代，但尚未建立跨算子的事件世代核對機制。

## 3.2 指定回歸測試核對

| 測試 | Java 行號 | XML 行號 | 結果 |
|---|---|---:|---|
| 同版本 REMOVE 後直接重新激活 | 601–605 | 2725 | ✅ |
| REMOVE 期間 checkpoint 恢復後重新激活 | 601–605 | 2844 | ✅ |
| 舊版激活狀態遷移與移除 | 645–690 | 438 | ✅ |
| 恢復後不得繼承已移除特徵的證明 | 相關恢復測試 | 524 | ✅ |

共用測試 `runHotWindowCutover()` 亦完整核對以下條件。

| 驗證內容 | 行號 | 結果 |
|---|---|---|
| 正式 `HttpMetadataPoller.diffSnapshot()` | 718–724 | ✅ |
| 明確斷言 `FEATURE_REMOVE` | 727–729 | ✅ |
| 移除期間 Checkpoint 3 恢復 | 730 | ✅ |
| 重新激活只重播一次，U1 回到 100 | 731–732 | ✅ |
| 加入 5 後精確等於 105 | 738–740 | ✅ |
| Checkpoint 7 故障恢復 | 741 | ✅ |
| 重啟 Poller 重送快照，重播數為 0 | 743–745 | ✅ |
| Checkpoint 9 後重新讀取 U1 仍為 105 | 749–753 | ✅ |

**第七輪原始同步順序反例已修正。**

---

## 🔴 R8-02（P0）控制事件超越舊世代重播，U1 再次累加至 205

**本輪使用現行編譯類別直接重現，阻擋簽核。**

### 3.3 正式拓撲具有兩條獨立輸入

[BdpDynamicFeatureJob.java:213–243](./flink-dynamic-runtime/src/main/java/com/bdp/flink/BdpDynamicFeatureJob.java)

正式拓撲將同一個控制廣播分別接入 Fanout 與 Compute。

```text
Metadata Poller
    ├── Control Broadcast ────────────────┐
    │                                   ▼
    └── Control Broadcast → Fanout → keyBy → Compute
                             ▲
                          Kafka
```

Fanout 輸出的重播事件與 Compute 直接接收的控制廣播，透過不同輸入通道到達。

現行測試在第 809–818 行固定採用以下執行順序。

```java
for (var control : controls) {
    for (var h : subtasks)
        h.processBroadcastElement(control, 0);

    fanout.processBroadcastElement(control, 0);
}
route();
```

每次呼叫 `broadcast()` 都會立即排空此次產生的路由資料，因此未涵蓋第一代重播仍在傳輸中，第二代控制事件已經抵達的情境。

### 3.4 根本原因

[RoutedFeatureEvent.java:15–24](./flink-dynamic-runtime/src/main/java/com/bdp/flink/routing/RoutedFeatureEvent.java)

目前路由封裝包含：

```java
private long featureId;
private int featureVersion;
private boolean replayedFromFanoutBuffer;
private Long unbufferedMaxTs;
```

缺少可供 Compute 辨識事件原始激活世代的欄位。

第 1061–1094 行的 `resolveRoutedFeature()` 主要核對 `featureId` 和 `featureVersion`。同版本重新激活時，舊世代與新世代的事件均可通過。

第 1007 行進一步直接取得 Compute **當前**的激活簽章。

```java
String generation = activeSignatureByFeature.get(featureId);
```

因此，延遲到達的舊世代事件也會被歸入新世代。

### 3.5 本輪實際重現

使用現有編譯類別，執行正式 Poller、Fanout、Compute、Groovy SUM、KeyGroup 路由及 checkpoint 恢復邏輯。

補充測試涵蓋：

- 兩個 Kafka 分區。
- 兩個 Fanout 子任務及兩個 Compute 子任務。
- 作業回溯 2 小時，特徵回溯 1 小時。
- 亂序上限 15 分鐘。
- 移除前後使用相同 feature ID、version 及 cutoff。
- Checkpoint 1、3、7 恢復情境，以及 Checkpoint 8、9 就緒驗證。

僅調整控制輸入與路由資料的相對到達順序，保留路由通道內的 FIFO 順序。

| 步驟 | 操作 | U1 實際結果 |
|---|---|---:|
| 1 | Fanout 緩衝 10:05 金額 100 | — |
| 2 | 第一代 UPSERT，暫緩交付重播資料 | — |
| 3 | Compute 收到 REMOVE | — |
| 4 | Compute 收到同版本第二代 UPSERT | — |
| 5 | Fanout 再次重播同一筆歷史 | — |
| 6 | 交付第一代延遲重播 | 100 |
| 7 | 交付第二代重播 | **200** |
| 8 | 11:01 收到金額 5 | **205** |
| 9 | Checkpoint 7 恢復 | **205** |
| 10 | Checkpoint 9 雙子任務 ONLINE | **205** |

實際重播佇列中的兩筆資料具有完全相同的來源身分。

```text
[featureId, partition, offset, eventTimeMs]

[12, 0, 0, 36300000]
[12, 0, 0, 36300000]
```

實際聚合輸出：

```text
U1=[
  100.00000000,
  200.00000000,
  205.00000000,
  205.00000000
]
```

實際 ACK：

```text
[0, WARMING_UP, 7, null]
[1, WARMING_UP, 7, null]
[0, WARMING_UP, 8, null]
[1, WARMING_UP, 8, null]
[0, ONLINE, 9, 3600000]
[1, ONLINE, 9, 3600000]
```

### 3.6 對照組結果

| 情境 | 恢復後 U1 | CP9 雙子任務 | 判定 |
|---|---:|---|---|
| 正常恢復、無 REMOVE | 105 | ONLINE | ✅ |
| REMOVE 後立即重新激活 | 105 | ONLINE | ✅ |
| REMOVE 期間 CP3 恢復再激活 | 105 | ONLINE | ✅ |
| 重啟 Poller 重送相同快照 | 105 | ONLINE | ✅ |
| **舊世代重播延遲抵達新世代** | **205** | **ONLINE** | ❌ |

11:20 與 11:21 切點均已重現延遲重播造成的重複累加。

**正確值 105，實際值 205，多算 100，且錯誤結果通過完整性閘門。**

### 3.7 結案要求

1. 讓 Fanout 與 Compute 共享可核對、跨 checkpoint 穩定的激活世代識別。
2. 所有特徵資料、重播事件及完整性標記均須攜帶對應世代。
3. Compute 在更新覆蓋證明與聚合狀態前核對世代，避免舊世代事件污染新世代。
4. 對先於控制廣播到達的新世代事件，提供安全的等待、重建或等價處理，避免反向漏算。
5. 增加控制事件超越舊重播的雙輸入交錯測試，確認 checkpoint 恢復後 U1 精確等於 105。

---

# 四、全模組測試報告核對摘要

## 4.1 Java Surefire

已逐份解析 Maven 全部八個模組的 `target/surefire-reports/TEST-*.xml`，交叉比對 XML 宣告統計與實際測試節點。

| Maven 模組 | 報告 | 測試數 | 通過 | 失敗 | 錯誤 | 跳過 |
|---|---:|---:|---:|---:|---:|---:|
| platform-common | 6 | 21 | 21 | 0 | 0 | 0 |
| platform-cluster | 4 | 25 | 25 | 0 | 0 | 0 |
| platform-datasource | 1 | 9 | 9 | 0 | 0 | 0 |
| platform-job-ops | 5 | 52 | 52 | 0 | 0 | 0 |
| platform-feature-center | 8 | 70 | 70 | 0 | 0 | 0 |
| platform-data-explorer | 4 | 23 | 23 | 0 | 0 | 0 |
| platform-server | 10 | 23 | 22 | 0 | 0 | 1 |
| flink-dynamic-runtime | 9 | 54 | 54 | 0 | 0 | 0 |
| **合計** | **47** | **277** | **276** | **0** | **0** | **1** |

報告時間範圍為 **2026-12-25 01:39:08～02:42:07**。

所有模組現有報告均晚於其各自最新 Java 原始碼修改時間。

### Flink 本輪編譯時效性

| 類別 | Java 修改時間 | class 編譯時間 |
|---|---|---|
| DynamicFeatureComputeFunction | 02:40:15 | 02:41:11 |
| DynamicDimensionFanoutFunction | 02:40:26 | 02:41:11 |
| V2CutoverSecurityAndRoutingMiniClusterTest | 02:40:58 | 02:41:16 |
| RoutedFeatureEvent | 01:59:05 | 02:41:11 |

目標測試 XML 產生於 **02:42:07**，共 **28 項全部通過**。

唯一跳過項目為：

`ComputeJobAndComponentOpsLiveTest.launchesMultiSourceFlinkJobAgainstLiveFlinkRestApi`

屬 Wave 5 活體驗收範圍，不計入本輪缺陷。

另核對到現有 Flink 打包 JAR 時間為 01:12:45，早於本次修正。補充驗證使用最新 `target/classes` 與 `target/test-classes`，本輪未重新打包。

## 4.2 與第七輪比較

| 指標 | 第七輪 | 第八輪 | 差異 |
|---|---:|---:|---:|
| Surefire XML | 47 | 47 | 0 |
| Java 測試數 | 270 | 277 | +7 |
| Java 通過 | 269 | 276 | +7 |
| Java 失敗 | 0 | 0 | 0 |
| Java 錯誤 | 0 | 0 | 0 |
| Java 跳過 | 1 | 1 | 0 |
| Flink 測試數 | 47 | 54 | +7 |

新增的七項 Flink 測試均已通過。

## 4.3 前端與 Python

| 驗證項目 | 執行方式 | 結果 |
|---|---|---|
| 前端契約測試 | Node.js v24.21.0 唯讀權限模式 | ✅ 12／12 |
| React 實際渲染契約 | RUNNING 與重試入口 | ✅ |
| TypeScript 型別檢查 | `--noEmit --incremental false` | ✅ 退出碼 0 |
| Python 原始單元測試 | `python -B` | ✅ 5／5 |
| 權威版本覆蓋與省略版本補值 | Worker／Runner 記憶體契約 | ✅ |
| 非法版本拒絕 | Worker／Runner 記憶體契約 | ✅ |
| 正常雙分區雙平行恢復 | 現行編譯類別、記憶體狀態 | ✅ |
| 同版本跨世代延遲重播 | 現行編譯類別、記憶體狀態 | ❌ 205 |
| 舊版缺損狀態恢復 | 模擬舊版 checkpoint 內容 | ❌ 5 |

### 驗證限制

- Java 全模組統計採既有 Surefire XML，未重新執行 Maven 建置。
- Python 專案共有 23 個測試方法，本輪直接重跑 5 項，另以記憶體替身執行 2 項版本契約斷言。
- Flink 補充驗證使用正式算子與既有編譯類別，RuntimeContext、Keyed State、Operator State 採記憶體替身。
- 未啟動活體叢集、執行 Flyway、Vite 建置或建立暫存測試專案。

---

# 五、最終簽核

| 議題 | 最終判定 | 阻擋 Wave 4 |
|---|---|---|
| R7-01 現行切點下界漏算 | ✅ 兩個切點均取得 105 | 否 |
| R7-02 正常順序重新激活 | ✅ 直接及移除期間恢復均取得 105 | 否 |
| R8-01 舊版缺損 checkpoint 相容性 | 🔴 模擬恢復後取得 5，仍可 ONLINE | **是** |
| R8-02 跨世代延遲重播 | 🔴 現行算子實際取得 205，仍可 ONLINE | **是** |

## 🔴 `NEEDS FIX`

即使暫不計入需要舊版 checkpoint 才會觸發的 R8-01，**R8-02 單獨一項已足以阻擋最終簽核**。

建議完成上述兩項修正及回歸測試後，再進行第九輪最終簽核複審。

**本輪全程純唯讀，未修改任何專案檔案，亦未建立審查報告檔案。**