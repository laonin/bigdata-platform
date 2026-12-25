# 第十輪實作複審 — OpenSpec v2.6

## 🔴 `NEEDS FIX`

**Wave 1～3 最終簽核暫不通過。**

第九輪指定的回歸案例均已通過。`R9-01` 可結案，`R9-02` 的原始快照錯位問題已修正，但補充交錯與舊版相容性驗證仍重現兩項缺陷，其中一項會使錯誤聚合結果取得 `ONLINE`。

| 優先級 | 殘留數量 | 議題 |
|---|---:|---|
| 🔴 P0 | **1** | 同版本腳本替換時，新世代重播先到，U1＝205 仍取得 ONLINE |
| 🟠 P1 | **1** | 舊版 Poller split 恢復後無法辨認停機期間的特徵移除 |
| 🟡 P2 | 0 | — |
| **合計** | **2** | **阻擋簽核** |

| 審查指標 | 結果 |
|---|---:|
| R9 指定核心回歸案例 | ✅ 8／8 |
| Flink 新增測試 | ✅ 12／12 |
| 目標 MiniCluster 測試類別 | ✅ 46／46 |
| Java Surefire | 294／295 |
| Java 失敗／錯誤／跳過 | 0／0／1 |
| 前端契約測試實際重跑 | ✅ 12／12 |
| TypeScript 唯讀型別檢查 | ✅ 通過 |
| Python 原始單元測試實際重跑 | ✅ 5／5 |
| Python 版本契約記憶體驗證 | ✅ 2／2 |
| 專案檔案修改 | **0** |

本輪已排除指定的 Wave 4、Wave 5 及 Target Environment Follow-up。

---

# 一、R9-01、R9-02 結案核對表

| 編號 | 原優先級 | 原始反例 | 最終判定 |
|---|---|---|---|
| R9-01 | P0 | ✅ 改變平行度後，缺損 U1＝5 不得 ONLINE | **結案** |
| R9-02 | P1 | ✅ 指定四種恢復快照情境均通過 | **部分閉合，仍有跨世代與舊版相容性缺陷** |

## 審查檔案索引

以下行號均取自本輪工作區現行檔案。

| 簡稱 | 實際檔案 |
|---|---|
| Compute | [DynamicFeatureComputeFunction.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java) |
| Fanout | [DynamicDimensionFanoutFunction.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicDimensionFanoutFunction.java) |
| Control | [ControlBroadcastEvent.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/control/ControlBroadcastEvent.java) |
| Poller | [HttpMetadataPoller.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/control/HttpMetadataPoller.java) |
| Source | [HttpMetadataPollingSource.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/source/HttpMetadataPollingSource.java) |
| Test | [V2CutoverSecurityAndRoutingMiniClusterTest.java](./flink-dynamic-runtime/src/test/java/com/bdp/flink/V2CutoverSecurityAndRoutingMiniClusterTest.java) |
| XML | [目標 Surefire XML](./flink-dynamic-runtime/target/surefire-reports/TEST-com.bdp.flink.V2CutoverSecurityAndRoutingMiniClusterTest.xml) |

審查基準為[第九輪複審報告](./openspec/changes/configurable-multi-env-deployment/reviews/impl-review-r9-full.md)及[切版重建規格第 25–29 行](./openspec/changes/configurable-multi-env-deployment/specs/cluster-aware-modules/spec.md#L25)。

---

# 二、R9-01 — 改變平行度恢復後缺損標記遺失

## ✅ 結案通過

### 2.1 實作核對

| 核對項目 | Compute 行號 | 結果 |
|---|---|---|
| `WindowProgress`、`Coverage` 持久化完整性狀態 | 359–377 | ✅ |
| `dimensionsComplete()` 拒絕 `legacyGap` | 412–419 | ✅ |
| 從 Broadcast State 恢復特徵定義 | 542–547 | ✅ |
| Offset 僅恢復相同 owner | 549–557 | ✅ |
| 收集完整 Union Gate 並重建舊版 owner | 559–568 | ✅ |
| 分離本地 Gate 與跨子任務世代合併 | 570–575 | ✅ |
| 合併歷史覆蓋、缺損及退休世代 | 577–600 | ✅ |
| 只對本地 Gate 恢復就緒證明與 ACK | 601–603 | ✅ |
| 合併有效世代與廣播世代 | 605–635 | ✅ |
| 依 Key Group 重新分配維度缺口 | 637–662 | ✅ |
| 過濾不完整證明及舊版待送 ACK | 664–689 | ✅ |
| 分離 launch 身分及子任務座標 | 691–715 | ✅ |
| 舊版 `version/cutoff` 激活遷移 | 891–899 | ✅ |
| 保留合法舊桶、清理不同世代狀態 | 1203–1216 | ✅ |
| Checkpoint 建立完整性證明 | 1413–1451 | ✅ |
| 持久化完整 Gate 狀態 | 1453–1475 | ✅ |
| Checkpoint 完成前再次核對完整性 | 1480–1500 | ✅ |

第九輪的根本問題已獲修正。

現行 Compute 會先收集符合相同作業來源的完整 Union State，再區分可恢復的本地證明與需要跨子任務保存的資訊。

```java
for (var gate : gates) {
    if (owner.equals(gate.getOwner())
            || oldOwner.equals(gate.getOwner())) local = gate;
    mergeEpochs(gate);
}
```

最後才恢復本地投遞狀態。

```java
if (local != null)
    restoreDelivery(local, localProof,
        context.getRestoredCheckpointId().orElse(-1));
```

因此平行度改變後，原有子任務就緒證明被撤銷，缺損資訊仍能保存。

### 2.2 完整性不變量核對

| 狀態 | 改變平行度後的處理 | 判定 |
|---|---|---|
| `pendingAcks` | 不繼承舊子任務待送 ACK | ✅ |
| `completedFeatures` | 撤銷原有就緒證明 | ✅ |
| `localConsumedOffsets` | 重新取得分區進度 | ✅ |
| `legacyGap` | 跨 Gate 保守合併 | ✅ |
| `unbufferedMaxTs` | 保留最大缺口上界 | ✅ |
| `emittedFloors` | 按新 Key Group 所有權分配 | ✅ |
| `incompleteDimensions` | 按新 Key Group 所有權分配 | ✅ |
| 激活簽章與世代 | 合併原有高水位 | ✅ |
| 舊版 keyed signature | 保留 `/0` 遷移識別 | ✅ |
| `retiredEpochs` | 合併退休世代高水位 | ✅ |

### 2.3 指定回歸測試

`hotWindowSurvivesScaleOutAndScaleIn()` 位於 Test 第 **774–904 行**。

| 參數案例 | XML 行號 | 1 → 2 恢復 | 2 → 1 恢復 | 結果 |
|---|---:|---|---|---|
| `LEGACY_VIA_CP8` | 3070 | 雙子任務 WARMING_UP，U1＝5 | WARMING_UP，U1＝5 | ✅ |
| `PRE_EPOCH` | 3141 | 雙子任務 WARMING_UP，U1＝5 | WARMING_UP，U1＝5 | ✅ |
| `HEALTHY` | 3198 | 雙子任務 ONLINE，U1＝105 | ONLINE，U1＝105 | ✅ |
| `DIMENSION_GAP` | 3255 | 缺口持有者 WARMING_UP | 缺口修復後 ONLINE | ✅ |

逐項核對測試內容如下。

| 驗證條件 | Test 行號 | 結果 |
|---|---|---|
| 移除舊版 `hotCutoffProof` | 793–798 | ✅ |
| 模擬舊版 owner 格式 | 799–800 | ✅ |
| 模擬尚無激活世代的舊版 Gate | 801–807 | ✅ |
| 建立缺少歷史 100、僅保留 5 的狀態 | 810–835 | ✅ |
| 還原舊版 `version/cutoff` keyed signature | 836–840 | ✅ |
| CP8 新格式仍保存 `legacyGap=true` | 845–853 | ✅ |
| 使用 Flink Harness 重新分配 1 → 2 狀態 | 856–859 | ✅ |
| 重新取得雙分區進度 | 860–867 | ✅ |
| 核對缺損標記與維度所有權 | 868–871 | ✅ |
| CP9 核對 WARMING_UP／ONLINE | 872–878 | ✅ |
| 缺損案例所有 ACK 均不得 ONLINE | 881–882 | ✅ |
| 合併並重新分配 2 → 1 | 884–887 | ✅ |
| CP10 再次核對狀態及 U1 | 888–896 | ✅ |
| 真實維度缺口修復後 CP11 ONLINE | 897–902 | ✅ |

另有 Fanout 分區歷史重新分配測試，位於 Test 第 1109–1146 行、XML 第 3881 行，已通過。

**R9-01 原始反例及指定延伸情境均已閉合。**

---

# 三、R9-02 — 恢復快照不一致造成激活世代永久錯位

## 🟠 指定反例通過，尚未全面結案

### 3.1 共享激活世代實作核對

| 檔案 | 行號 | 核對項目 | 結果 |
|---|---|---|---|
| Control | 144–152、199–200 | 新增 `activationEpoch`，保留舊版零值 | ✅ |
| Poller | 33–38 | 特徵指紋、世代及定義高水位 | ✅ |
| Poller | 52–78 | 持久化及恢復 Poller Snapshot | ✅ |
| Poller | 151–168 | UPSERT 攜帶共享世代 | ✅ |
| Poller | 172–181 | REMOVE 保留世代高水位 | ✅ |
| Source | 101–121 | Split 攜帶 Poller Snapshot | ✅ |
| Source | 133–153 | v2 序列化及 v1 解碼 | ⚠️ |
| Source | 273–279 | 同一 mailbox 回合送出完整控制批次 | ✅ |
| Source | 286–302 | Checkpoint 保存及恢復 Poller 游標 | ✅ |
| Fanout | 83–112 | 恢復廣播定義、路由及分區歷史 | ✅ |
| Fanout | 123–141 | 持久化路由世代及歷史 | ✅ |
| Fanout | 196–229 | 正式恢復模式採用 checkpoint 定義 | ✅ |
| Fanout | 415–435 | 共享世代控制激活與移除 | ✅ |
| Compute | 542–547、828–855 | 正式恢復模式採用 checkpoint 定義 | ✅ |
| Compute | 879–924 | 世代計算、舊版遷移及過期判定 | ✅ |
| Compute | 1080–1117 | 控制世代及退休世代處理 | ✅ |
| Compute | 1127–1138 | 無法解釋的世代錯位明確中止 | ✅ |
| Compute | 1258–1308 | 新世代資料先到時辨識正確腳本 | ❌ |

正式拓撲 [BdpDynamicFeatureJob.java 第 210–243 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/BdpDynamicFeatureJob.java#L210) 已確認使用平行度 1 的共享 HTTP Poller，並將同一控制流廣播給 Fanout 與 Compute。

### 3.2 恢復期間 HTTP 快照核對

正式控制面設定存在時，兩個算子均已避免使用恢復瞬間的 HTTP 特徵集合覆蓋 checkpoint 定義。

Fanout 第 213–218 行：

```java
if (!restored || config == null) {
    for (FeatureMetadataDto feature : snapshot.getFeatures()) {
        if (options.acceptsSource(feature))
            routes.put(feature.getId(), feature);
    }
}
if (restored) routes.putAll(restoredBroadcastFeatures);
```

Compute 第 836–840 行：

```java
if (!restored || workload == null) {
    for (var meta : snapshot.getFeatures())
        definitions.put(meta.getId(), meta);
}
if (restored) definitions.putAll(restoredBroadcastFeatures);
```

第九輪因單一算子暫時讀不到特徵，導致自行撤銷簽章及遞增世代的原始問題已修正。

### 3.3 指定四種恢復快照案例

`recoveryHttpSnapshotsCannotChangeCheckpointedEpoch()` 位於 Test 第 **1235–1329 行**。

| 情境 | XML 行號 | 最終世代 | CP8 | CP9 | U1 |
|---|---:|---:|---|---|---:|
| `COMPUTE_MISSING` | 4233 | 1 | WARMING_UP | ONLINE | 105 |
| `FANOUT_MISSING` | 4378 | 1 | WARMING_UP | ONLINE | 105 |
| `NEW_WHILE_DOWN` | 4523 | 1 | WARMING_UP | ONLINE | 105 |
| `REMOVED_WHILE_DOWN` | 4706 | 2 | WARMING_UP | ONLINE | 105 |

**四項全部通過。**

| 實質斷言 | Test 行號 | 核對 |
|---|---|---|
| 使用本機 HTTP Server 模擬不同恢復快照 | 1253–1266 | ✅ |
| 使用正式 PollingSource 與 Split Serializer | 1273–1279 | ✅ |
| CP1 恢復期間逐次切換 Fanout／Compute 快照 | 1284–1292 | ✅ |
| 移除事件確實為 epoch 1 | 1294–1304 | ✅ |
| 再加入事件推進至 epoch 2 | 1306–1314 | ✅ |
| U1 重播取得 100，新增 5 後取得 105 | 1315–1318 | ✅ |
| CP9 恢復後重新讀取 U1＝105 | 1323–1325 | ✅ |
| 核對有效世代及廣播世代一致 | 1400–1403 | ✅ |
| CP8 暖機、CP9 雙子任務 ONLINE | 1405–1409 | ✅ |
| 每筆路由事件均核對預期世代 | 1454–1458 | ✅ |
| `BigDecimal.compareTo()` 精確核對結果 | 1606–1611 | ✅ |

其他新增測試亦已通過。

| 測試 | Test 行號 | XML 行號 |
|---|---|---:|
| Poller 恢復與定義替換 | 1160–1174 | 3714 |
| Compute 接受較高控制世代 | 1177–1197 | 3866 |
| 無法解釋的世代漂移明確中止 | 1200–1233 | 1750 |

---

# 四、本輪新增殘留缺陷

## 🔴 R10-01（P0）同版本腳本替換時，新世代重播仍使用舊腳本，錯誤結果取得 ONLINE

**關聯 R9-02，已使用現行正式編譯類別補充重現。**

### 4.1 根本原因

Poller 第 159–166 行已將 Groovy 腳本變更視為新激活世代。

Test 第 1168–1173 行也明確涵蓋同版本腳本替換後世代遞增的行為。

然而，Compute 第 1261–1276 行判斷是否重新取得特徵定義時，僅核對 metadata 是否存在及版本號是否一致。

```java
if (workload != null &&
        (meta == null ||
         meta.getVersion() != routed.getFeatureVersion())) {
    ...
}
```

當新世代資料先於控制廣播到達，而且版本號保持相同，Compute 仍可能從 `loadedFeatures` 取得舊腳本。

接著第 1285–1289 行直接採用新世代。

```java
if (ahead || refreshed) {
    if (!activate(meta, epoch == 0 ? localEpoch(meta) : epoch))
        throw new IllegalStateException(
            "FEATURE_INITIALIZATION_FAILED");
}
```

此時新世代 keyed state 已經寫入使用舊腳本計算的聚合值。

真正的新腳本廣播抵達後，Compute 雖會更新腳本及重置完整性證明，但第 913–915、1203–1216 行使用的 keyed generation 僅包含版本、切點與世代，無法識別同一世代內曾經使用錯誤腳本建立的時間桶。

### 4.2 本輪實際補充驗證

使用現行 Poller、Split Serializer、Fanout、Compute、正式 Groovy 執行引擎，以及記憶體 Flink 狀態替身，建立以下對照。

- Feature ID 12，版本 1。
- 相同 cutoff、相同維度及資料來源。
- 舊腳本對大於 50 的金額加倍。
- 新腳本使用一般 SUM。
- U1 歷史事件分別為 100、5。
- CP1 恢復後，Poller 正確產生 epoch 2。
- 比較新控制廣播先到及新世代重播先到兩種順序。
- U1 保持閒置，由其他維度推進雙分區完整覆蓋。
- CP9 完成後再次恢復並讀取 U1。

| 驗證項目 | 控制廣播先到 | 新世代重播先到 |
|---|---:|---:|
| CP1 舊腳本結果 | 205 | 205 |
| 新控制世代 | 2 | 2 |
| 新世代重播事件 | 2 筆 | 2 筆 |
| 新腳本正確結果 | 105 | 105 |
| 實際重播結果 | **105** | **205** |
| CP8 | WARMING_UP | WARMING_UP |
| CP9 共同覆蓋 | 3,600,000 ms | 3,600,000 ms |
| CP9 ACK | ONLINE | **ONLINE** |
| CP9 再恢復後 U1 | **105** | **205** |

實際取得的錯誤路徑結果：

```text
U1 = 200.00000000
U1 = 205.00000000

WARMING_UP, 8
ONLINE, 9, 3600000

Restore CP9
U1 = 205.00000000
```

這證明即使激活世代數字一致，仍不能保證時間桶由正確的特徵定義建立。

### 4.3 為何現有測試未捕捉

目前測試分別驗證了以下兩項行為。

- Test 第 1160–1174 行驗證同版本腳本替換會遞增 Poller 世代。
- Test 第 1053–1107 行驗證第二代資料先於控制廣播抵達。

兩者尚未組合為同一個端到端算子交錯案例。

另需說明，現行 `FeatureOnboardingService` 正常重新編譯流程會遞增版本。上述反例的觸發前提是控制面提供同版本腳本替換，此行為已由現行 Poller 及其測試明確支援。本輪確認的是 Flink 執行期在該輸入契約下的正確性缺陷。

### 4.4 結案要求

1. 新世代資料先到時，必須確認該世代對應的特徵定義。
2. 不得僅憑相同 `featureVersion` 沿用舊腳本。
3. 無法確認定義時，暫緩處理或明確中止，避免污染新世代時間桶。
4. 新增同版本腳本替換的雙向交錯測試。
5. 兩種順序均須在 CP9 及再次恢復後精確取得 `105`。

**本項單獨即足以阻擋 Wave 4 簽核。**

---

## 🟠 R10-02（P1）舊版 Poller split 恢復後，真實移除無法被辨認

**關聯 R9-02，已使用新舊 Split Serializer 與正式算子補充重現。**

### 4.5 根本原因

Source 第 148–152 行已支援舊版 split 解碼。

```java
if (version == 1)
    return new SinglePollerSplit(
        new String(serialized, StandardCharsets.UTF_8));
```

但舊版 split 不含 Poller Snapshot。

Poller 第 65–71 行清空本地游標後直接返回。

```java
activeFeatureFingerprints.clear();
lastActivationEpochByFeature.clear();
activeEpochDefinitionByFeature.clear();
activeDatasourceFingerprints.clear();

if (snapshot == null) return;
```

恢復後形成以下狀態：

- Fanout 從 checkpoint 保留舊路由。
- Compute 從 checkpoint 保留舊特徵及激活簽章。
- 舊版 Poller 沒有先前活動特徵集合。
- 第一輪 HTTP 快照已不存在該特徵。
- Poller 第 172–181 行沒有可供比較的舊指紋，無法產生 `FEATURE_REMOVE`。

兩個算子會繼續保留已移除的特徵。

### 4.6 本輪實際補充驗證

相同 CP1 特徵狀態、相同 U1 歷史金額 100，比較 v1 與 v2 Poller split。

| 驗證項目 | 舊版 v1 split | 新版 v2 split |
|---|---|---|
| 恢復時特徵已移除 | 是 | 是 |
| Poller 發出 REMOVE | ❌ 無 | ✅ epoch 1 |
| Compute 活動特徵 | **仍有 12** | 已清除 |
| Fanout 活動路由 | **仍有 12** | 已清除 |
| 移除期間輸入 5 | **仍輸出 U1＝105** | 無輸出 |
| 重新加入時激活世代 | **1** | 2 |
| 重新加入時歷史重播 | **0 筆** | 2 筆 |

實際取得的差異：

```text
v1
removal = []
compute = [12]
fanout = [12]
whileAbsent = 105.00000000
epoch = 1
replay = 0

v2
removal = [FEATURE_REMOVE]
compute = []
fanout = []
whileAbsent = []
epoch = 2
replay = 2
```

補充驗證採用來源與儲存授權仍可用的記憶體情境，確認的是算子路由與世代行為，未對外部儲存執行寫入。

### 4.7 現有測試覆蓋缺口

Test 第 1275–1279 行雖然建立 v1 split，但隨即執行第一次 Polling 及新版 checkpoint 序列化。

真正執行 `REMOVED_WHILE_DOWN` 時，第 1295–1303 行使用的是已具備 Poller Snapshot 的新版 split。

因此現有測試已證明：

- ✅ v1 split 可以解碼。
- ✅ v2 split 可以保存特徵活動集合。
- ✅ v2 split 可辨認停機期間的移除。
- ❌ 未證明舊版 split 與已存在的算子 checkpoint 聯合恢復時，仍可辨認移除。

### 4.8 結案要求

1. 補齊舊版 Poller split 的活動集合與世代協調遷移。
2. 無法安全取得原有活動集合時，應明確拒絕不相容恢復，或完成可驗證的全量協調。
3. 新增「舊版 split＋既有活動路由＋停機期間移除」測試。
4. 驗證缺席期間零路由、零特徵輸出，重新加入後世代正確前進並只重播一次。

---

# 五、全模組 Surefire 測試報告核對

## 5.1 Java 測試統計

已逐份讀取 Maven 八個模組的 `target/surefire-reports/TEST-*.xml`，交叉核對 XML 宣告統計及實際 `testcase`、`failure`、`error`、`skipped` 節點。

| Maven 模組 | 報告 | 測試數 | 通過 | 失敗 | 錯誤 | 跳過 |
|---|---:|---:|---:|---:|---:|---:|
| platform-common | 6 | 21 | 21 | 0 | 0 | 0 |
| platform-cluster | 4 | 25 | 25 | 0 | 0 | 0 |
| platform-datasource | 1 | 9 | 9 | 0 | 0 | 0 |
| platform-job-ops | 5 | 52 | 52 | 0 | 0 | 0 |
| platform-feature-center | 8 | 70 | 70 | 0 | 0 | 0 |
| platform-data-explorer | 4 | 23 | 23 | 0 | 0 | 0 |
| platform-server | 10 | 23 | 22 | 0 | 0 | 1 |
| flink-dynamic-runtime | 9 | 72 | 72 | 0 | 0 | 0 |
| **合計** | **47** | **295** | **294** | **0** | **0** | **1** |

報告時間範圍為 **2026-12-25 01:39:08～03:31:01**。

八個模組現有報告均晚於各自最新 Java 原始碼修改時間。

唯一跳過的測試為：

`ComputeJobAndComponentOpsLiveTest.launchesMultiSourceFlinkJobAgainstLiveFlinkRestApi`

屬 Wave 5 活體驗收範圍，不計入本輪缺陷。

## 5.2 與第九輪比較

| 指標 | 第九輪 | 第十輪 | 差異 |
|---|---:|---:|---:|
| Surefire XML | 47 | 47 | 0 |
| Java 測試數 | 283 | 295 | +12 |
| Java 通過 | 282 | 294 | +12 |
| Java 失敗 | 0 | 0 | 0 |
| Java 錯誤 | 0 | 0 | 0 |
| Java 跳過 | 1 | 1 | 0 |
| Flink 測試數 | 60 | 72 | +12 |
| 目標 MiniCluster 測試數 | 34 | 46 | +12 |

新增 12 項測試全部通過。本輪補充發現的兩個反例尚未納入現有 Surefire 測試集合。

---

# 六、編譯及 JAR 打包時效性

## 6.1 Flink 編譯產物

| 類別 | Java 修改時間 | class 修改時間 | 判定 |
|---|---|---|---|
| ControlBroadcastEvent | 03:21:10 | 03:29:56 | ✅ |
| HttpMetadataPoller | 03:21:10 | 03:29:56 | ✅ |
| HttpMetadataPollingSource | 03:26:51 | 03:29:58 | ✅ |
| DynamicDimensionFanoutFunction | 03:21:54 | 03:29:57 | ✅ |
| DynamicFeatureComputeFunction | 03:29:36 | 03:29:58 | ✅ |
| V2CutoverSecurityAndRoutingMiniClusterTest | 03:29:36 | 03:31:04 | ⚠️ |

目標 XML 產生於 03:31:01，46 項全部通過。現存測試 class 較 XML 晚約三秒，測試原始碼早於 XML。

## 6.2 Flink JAR 實際內容比對

已直接讀取 JAR，逐一比對其 class 位元組與現存 `target/classes`。

| 打包產物 | 時間 | Flink class 一致 | Common class 一致 |
|---|---|---:|---:|
| `flink-dynamic-runtime-1.0.0-SNAPSHOT-shaded.jar` | 03:31:12 | ✅ 112／112 | ✅ 61／61 |
| `flink-dynamic-runtime-1.0.0-SNAPSHOT.jar` | 03:31:12 | ✅ 112／112 | ✅ 61／61 |

**Flink 本輪打包產物時效性通過。**

## 6.3 其他模組打包狀態

| 模組 | JAR 與現存 class 一致數 | 結果 |
|---|---:|---|
| platform-common | 61／61 | ✅ |
| platform-cluster | 63／63 | ✅ |
| platform-datasource | 16／16 | ✅ |
| platform-job-ops | 52／52 | ✅ |
| platform-feature-center | 100／121 | ⚠️ 過舊 |
| platform-data-explorer | 72／72 | ✅ |
| platform-server 自身類別 | 6／6 | ✅ |

另發現現存 `platform-server-1.0.0-SNAPSHOT.jar` 內嵌依賴未完全更新。

- `platform-feature-center` 有 21 個 class 缺失或內容不同。
- `platform-common` 缺少 `BaselineNamespace.class`。
- Feature Center JAR 打包時間為 01:09:41，最新正式原始碼修改時間為 02:14:28。

此項列為**打包時效性提醒**，未計入本輪兩項 Flink 功能缺陷。後續整合驗收應使用重新完整打包的 Server 產物。

---

# 七、前端與 Python 測試核對

## 7.1 前端

使用 Node.js v24.21.0 唯讀權限模式實際重新執行。

| 驗證項目 | 結果 |
|---|---|
| `review-contracts.test.mjs` | ✅ 12／12 |
| 作業提交參數契約 | ✅ |
| Application connector 設定 | ✅ |
| 環境失效及舊請求取消 | ✅ |
| 回補結果、重試及錯誤傳遞 | ✅ |
| React RUNNING 狀態實際渲染 | ✅ |
| TypeScript `--noEmit --incremental false` | ✅ 退出碼 0 |

未執行會寫入 `dist` 的 Vite 建置。

## 7.2 Python

使用 `python -B` 實際重跑五項不需要建立檔案的原始單元測試。

| 測試 | 結果 |
|---|---|
| 禁止硬編碼 Windows MySQL 路徑 | ✅ |
| Digest Golden Vectors | ✅ |
| POSIX 程序群組清理模擬 | ✅ |
| 程序群組持續存活時逾時處理 | ✅ |
| Dev Mode 未明確允許明文時拒絕啟動 | ✅ |

另使用記憶體替身執行兩項 Worker／Runner 版本契約。

| 契約 | 結果 |
|---|---|
| 權威版本覆蓋、缺省版本補值、保留明確版本差異 | ✅ |
| 拒絕 `0`、負數、布林值、字串、浮點及 null 版本 | ✅ |

共計 **5 項原始測試通過，2 項記憶體契約通過**。未執行完整 mTLS 傳輸及需要建立暫存檔的測試。

---

# 八、最終簽核

| 議題 | 最終判定 | 阻擋 Wave 4 |
|---|---|---|
| R9-01 缺損 CP8 改平行度恢復 | ✅ 通過 | 否 |
| R9-01 舊版 keyed signature 直接改平行度 | ✅ 通過 | 否 |
| R9-01 健康熱視窗重新分配 | ✅ U1＝105 | 否 |
| R9-01 維度缺口重新分配 | ✅ 通過 | 否 |
| R9-02 Compute 缺席／Fanout 存在 | ✅ U1＝105 | 否 |
| R9-02 Fanout 缺席／Compute 存在 | ✅ U1＝105 | 否 |
| R9-02 CP1 未含特徵時單邊先見 | ✅ U1＝105 | 否 |
| R9-02 新版 Poller 停機移除再加入 | ✅ U1＝105 | 否 |
| R10-01 同版本腳本替換及資料先到 | 🔴 P0，U1＝205 仍 ONLINE | **是** |
| R10-02 舊版 Poller 恢復遺失 REMOVE | 🟠 P1，已移除特徵仍持續輸出 | **是** |

## 🔴 `NEEDS FIX`

本輪確認 R9-01 已完成結案，R9-02 的四項指定恢復情境亦全部通過。但共享世代機制仍有特徵定義一致性及舊版游標遷移問題，尚未達到零殘留缺陷的簽核條件。

建議優先修正 R10-01，再完成 R10-02 舊版恢復協調，補齊對應回歸測試後執行第十一輪簽核複審。

**驗證限制：** Java 全模組統計取自既有 Surefire XML，未重新執行 Maven。兩項新增反例使用現行正式編譯類別與記憶體 RuntimeContext、Keyed State、Operator State 及廣播狀態替身，未使用真實歷史 checkpoint 二進位檔或活體叢集。

**本輪全程純唯讀，未修改任何專案檔案、未建立審查報告檔案、未變更 OpenSpec 任務狀態。**