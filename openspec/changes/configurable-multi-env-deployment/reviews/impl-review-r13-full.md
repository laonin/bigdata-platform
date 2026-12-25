# 🔴 `NEEDS FIX`

**OpenSpec v2.6 第十三輪實作複審 — Wave 1～3 最終簽核暫不通過。**

第十二輪指定的 `A1～A4`、`B1～B4` 均已通過，正式 JAR 也已同步。但本輪使用正式 Flink JAR 補充交錯驗證時，重現兩項隔離邏輯缺陷，其中一項會造成合法事件漏算後仍取得 `ONLINE`。

| 優先級 | 殘留數量 | 議題 |
|---|---:|---|
| 🔴 P0 | **1** | 隔離期間腳本熔斷，漏算結果仍取得 ONLINE |
| 🟠 P1 | **1** | 資料世代領先廣播時再次恢復，錯誤退休新世代 |
| 🟡 P2 | **0** | — |
| **合計** | **2** | **阻擋簽核** |

| 審查指標 | 結果 |
|---|---:|
| R12-01 指定回歸 | ✅ 4／4 |
| R12-02 指定回歸 | ✅ 4／4 |
| 本輪新增 Flink 測試 | ✅ 8／8 |
| 目標 MiniCluster 測試類別 | ✅ 72／72 |
| Java Surefire | 320／321 |
| Java 失敗／錯誤／跳過 | 0／0／1 |
| 全模組正式 JAR class 一致性 | ✅ 504／504 |
| Server 內嵌模組 JAR | ✅ 6／6 |
| 前端契約測試 | ✅ 12／12 |
| TypeScript 唯讀型別檢查 | ✅ 通過 |
| Python 原始單元測試 | ✅ 5／5 |
| Python 記憶體版本契約 | ✅ 2／2 |
| 正式 JAR 補充交錯驗證 | ❌ 兩項反例 |
| 專案檔案修改 | **0** |

審查基準為[第十二輪報告 §8](./openspec/changes/configurable-multi-env-deployment/reviews/impl-review-r12-full.md#L519)及[切版重建規格第 25–29 行](./openspec/changes/configurable-multi-env-deployment/specs/cluster-aware-modules/spec.md#L25)。

已排除指定的 Wave 4、Wave 5 及 Target Environment Follow-up。

---

# 一、R12-01、R12-02 逐項結案核對

## 1.1 檔案索引

以下行號均取自本輪實際工作區。

| 簡稱 | 檔案 |
|---|---|
| Compute | [DynamicFeatureComputeFunction.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java) |
| Fanout | [DynamicDimensionFanoutFunction.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicDimensionFanoutFunction.java) |
| Poller | [HttpMetadataPoller.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/control/HttpMetadataPoller.java) |
| Script | [FeatureScriptManager.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/script/FeatureScriptManager.java) |
| Test | [V2CutoverSecurityAndRoutingMiniClusterTest.java](./flink-dynamic-runtime/src/test/java/com/bdp/flink/V2CutoverSecurityAndRoutingMiniClusterTest.java) |
| XML | [目標 Surefire XML](./flink-dynamic-runtime/target/surefire-reports/TEST-com.bdp.flink.V2CutoverSecurityAndRoutingMiniClusterTest.xml) |

## 1.2 R12-01（原 P0）非對稱恢復快照的事件完整性

### ✅ 原始反例已修正，指定回歸 4／4 通過

| 編號 | 必要回歸 | 實作行號 | 測試證據 | 判定 |
|---|---|---|---|---|
| A1 | Fanout 有定義、Compute 缺席，資料先到 | Compute 885–895、1257、1390–1396、1371–1373 | Test 1637–1645；XML 3236、3371 | ✅ |
| A2 | 原活動集合確認，同世代單次補發 | Compute 1092–1099、1177–1185；Poller 78–84、194–198 | Test 1652–1671；XML 3236、3371 | ✅ U1＝105 |
| A3 | 隔離期間再次 checkpoint 及恢復 | Compute 303–308、628–647、703–707、1628–1630 | Test 1646–1651、1852–1930；XML 3371、4446 | ✅ |
| A4 | CP8、CP9 及再次恢復 | Compute 1575–1608、1642–1673 | Test 1672–1680、2123–2144、2177–2188；XML 3236、3371 | ✅ U1＝105 |

### 實作機制核對

本輪 Compute 已改為使用 checkpoint 恢復的定義進行聚合，將計算完成的輸出隔離保存。

[Compute 第 1390–1396 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java#L1390)：

```java
if (!ahead && heldQuarantinedOutputs.containsKey(featureId)) {
    if (!matches || !authorized(meta))
        throw new IllegalStateException("ROUTED_FEATURE_DEFINITION_NOT_READY");
    return scriptManager.isCircuitBroken(featureId) ? null : meta;
}
```

[Compute 第 1371–1373 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java#L1371)：

```java
var held = heldQuarantinedOutputs.get(featureId);
if (held != null) held.add(output);
else out.collect(output);
```

| 核對項目 | 行號 | 判定 |
|---|---|---|
| 移除原本 HTTP 缺席即捨棄同世代事件的路徑 | 1257、1390–1396 | ✅ |
| 使用既有 keyed state 更新時間桶 | 1320–1335、1513–1542 | ✅ |
| 隔離尚未確認的聚合輸出 | 1371–1373 | ✅ |
| 持久化待確認 ID 與輸出陣列 | 303–308、1628–1630 | ✅ |
| UnionListState 恢復及舊 owner 去重 | 547–551、628–647 | ✅ |
| 依 KeyGroup 重新分配輸出 | 703–707 | ✅ |
| 二次恢復時禁止 HTTP 直接排空佇列 | 885–895 | ✅ |
| 排除待確認特徵的新 checkpoint 證明 | 1575–1588 | ✅ |
| 禁止待確認期間的 ACK 與重試 | 1653–1669、1773–1775 | ✅ |
| 控制流確認後單次排空 | 1092–1099 | ✅ 正常腳本 |
| 隔離期間計算失敗的完整性保護 | 1267–1270、1395、1773 | ❌ R13-01 |

### 平行度變更驗證

[Test 第 1852–1930 行](./flink-dynamic-runtime/src/test/java/com/bdp/flink/V2CutoverSecurityAndRoutingMiniClusterTest.java#L1852) 使用 Flink 測試框架的 operator state 重新分配功能，確實涵蓋平行度調整。

| 驗證階段 | 結果 |
|---|---|
| 原平行度 1，兩個不同 KeyGroup | 保存 6 筆隔離結果 |
| CP2 已具完整覆蓋 | 證明陣列仍為空 |
| 擴容至 2 | 每個 subtask 各持有 3 筆 |
| CP3 完成 | 零輸出、零 ACK |
| 縮容至 1 | 重新合併 6 筆 |
| 連續兩次確認 | 合計只輸出 6 筆 |
| 各維度結果序列 | `[5, 5, 7]` |
| CP4 完成 | ONLINE／4 |

[XML 第 4446 行](./flink-dynamic-runtime/target/surefire-reports/TEST-com.bdp.flink.V2CutoverSecurityAndRoutingMiniClusterTest.xml#L4446) 記錄測試通過。

此測試亦證明相同金額的連續聚合結果沒有被錯誤去重。

---

## 1.3 R12-02（原 P1）相同定義重加與舊 CP9 證明

### ✅ 原始反例已修正，指定回歸 4／4 通過

| 編號 | 必要回歸 | 實作行號 | 測試證據 | 判定 |
|---|---|---|---|---|
| B1 | CP9 ONLINE 恢復時 Compute 缺席 | Compute 885–895、1101–1104、1773–1775 | Test 1695–1719；XML 581、680 | ✅ |
| B2 | 空集合未達 Compute，HTTP 已同定義重加 | Compute 1257、1371–1373、1390–1396 | Test 1720–1740；XML 581、680 | ✅ 零輸出、零 ACK |
| B3 | 舊世代退休並重加，epoch 2 單次重播 | Compute 1002–1018、1189–1232、1320–1332；Fanout 169–185、530–537 | Test 1742–1762；XML 581、680 | ✅ 指定時序 |
| B4 | 新世代完成完整 checkpoint | Compute 1583–1608、1642–1673 | Test 1764–1774、2123–2144；XML 581、680 | ✅ ONLINE／11 |

### 世代退休與證明撤銷

[Compute 第 1002–1011 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java#L1002) 已集中清除：

- 待確認輸出。
- 激活定義簽章。
- 已完成的 checkpoint 證明。
- 舊視窗覆蓋資訊。
- 尚在途中的 checkpoint 參與資格。
- 待重試 ACK。

[Compute 第 1320–1332 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java#L1320) 則依 keyed state 的世代簽章，在新世代首次處理相應維度時清除舊時間桶與累計狀態。

### 實際指定回歸結果

| 階段 | 結果 |
|---|---|
| 原世代 | ONLINE／9 |
| 恢復時 Compute 缺席 | 零 ACK |
| 首次 Poller 控制 | `FEATURE_RECONCILE []` |
| HTTP 同定義重新出現 | 仍維持隔離 |
| 延遲 epoch 1 資料 | 零輸出、零 ACK |
| 正式重加 | epoch 2 |
| U1 歷史重播 | 1 筆 |
| 第 701 分鐘 U1 | 5 |
| 重複 UPSERT | 零重播 |
| CP10 | WARMING_UP |
| CP11 | ONLINE／11 |

金額 5 符合本案例的事件時間設定，原第 605 分鐘的金額 100 已超出一小時視窗。

---

## 1.4 本輪新增八項測試

| 測試方法 | 案例數 | Test 行號 | XML 行號 | 結果 |
|---|---:|---|---|---|
| `asymmetricRecoveryPreservesSameEpochUntilReconcile` | 2 | 1624–1684 | 3236、3371 | ✅ |
| `identicalReAddCannotReleaseRetiredOutputOrProof` | 2 | 1686–1778 | 581、680 | ✅ |
| `orderedControlResolvesHeldResultsBeforeReconcile` | 3 | 1780–1848 | 4868、4947、5028 | ✅ |
| `heldResultsFollowKeyGroupsThroughScaleOutAndScaleIn` | 1 | 1851–1934 | 4446 | ✅ |
| **合計** | **8** | | | **8／8** |

既有 64 項目標測試亦全部通過。

---

# 二、🔴 R13-01（P0）隔離期間腳本熔斷，漏算結果仍取得 ONLINE

**正式 Flink JAR 已實際重現。**

這是 R12-01 事件完整性要求的延伸反例，也是本輪最主要的阻擋簽核原因。

## 2.1 發生條件

1. CP1 已保存 epoch 1、U1＝100。
2. 恢復時 Compute 的 HTTP 快照缺少特徵，進入隔離。
3. 連續三筆事件造成同一特徵的 Groovy `filter` 計算異常，觸發既有熔斷器。
4. 隨後抵達一筆可正常計算的 U1 金額 5。
5. 隔離期間完成 CP2，再次恢復。
6. continuous Poller 確認原活動集合 `{12}`。
7. 其餘分區正常推進事件時間，完成 CP8、CP9。

## 2.2 正式 JAR 補測結果

使用相同特徵、相同合法金額及 checkpoint 順序，以是否觸發熔斷作為對照條件。

| 驗證階段 | 正常對照組 | 隔離期間熔斷組 |
|---|---:|---:|
| CP1 U1 | 100 | 100 |
| 隔離期間合法輸入 | 5 | 5 |
| 熔斷狀態 | false | true |
| CP2 保存結果數 | 1 | **0** |
| CP2 前 FAILED ACK | 無 | **無** |
| 控制流確認後補發 | 105 | **無** |
| CP8 | WARMING_UP | WARMING_UP |
| CP9 | ONLINE | **ONLINE** |
| 覆蓋時間 | 3,600,000 ms | 3,600,000 ms |
| CP9 再次恢復 ACK | ONLINE／9 | **ONLINE／9** |
| U1 金額 0 探測 | 105 | **100** |

實際補測輸出摘要：

```text
circuit broken=true
CP2                 outputs=[]  acks=[]  held=0
after CP2 restore   outputs=[]  acks=[]  held=0

DATASOURCE_UPSERT
FEATURE_RECONCILE

reconciled          outputs=[]  WARMING_UP
CP8                 WARMING_UP / 8
CP9                 ONLINE / 9 / 3600000
CP9 restore         ONLINE / 9 / 3600000
U1 zero probe       100.00000000
```

**預期合法金額 5 不得無聲遺失，實際結果為 U1＝100 且取得 ONLINE。**

## 2.3 根本原因

### ① 隔離期間的 FAILED ACK 遭一併攔截

[Script 第 200–214 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/script/FeatureScriptManager.java#L200) 在達到熔斷門檻時正確呼叫失敗監聽器。

[Compute 第 828–839 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java#L828) 將失敗轉為 `FAILED` ACK。

然而 [Compute 第 1773–1775 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java#L1773) 對待確認特徵全面攔截 ACK。

```java
if (meta == null || meta.getId() == null
        || heldQuarantinedOutputs.containsKey(meta.getId())) {
    return;
}
```

因此，熔斷狀態沒有透過既有失敗通道傳遞。

### ② 後續合法事件直接消失

[Compute 第 1395 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java#L1395)：

```java
return scriptManager.isCircuitBroken(featureId) ? null : meta;
```

返回 `null` 後，[第 1267–1270 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java#L1267) 直接結束事件處理。

此時尚未進入聚合桶更新及隔離輸出保存程序，合法金額 5 沒有任何可恢復副本。

### ③ Checkpoint 未保存此計算完整性缺口

[Compute 第 1619–1638 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java#L1619) 保存世代、隔離結果、覆蓋資訊與 checkpoint 證明，但沒有保存本次熔斷造成的未處理事件或不可證明狀態。

再次恢復後，Script Manager 重新初始化，後續正常的分區覆蓋仍能滿足完整性證明條件。

### ④ 不經再次恢復也能重送舊證明

另一次正式 JAR 補測，從已取得 CP9 ONLINE 的狀態恢復，隔離期間觸發熔斷，再直接確認原活動集合。

實際結果：

```text
before reconcile: circuitBroken=true
after reconcile:  ONLINE / 9 / 3600000
after reconcile:  circuitBroken=true
```

[Compute 第 1092–1117 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java#L1092) 在解除隔離時沒有重新確認腳本是否仍處於熔斷狀態。

## 2.4 定級與結案要求

依第十二輪對漏算結果取得 `ONLINE` 的定級原則，判定為 **P0**。

必要修正：

- 隔離期間發生熔斷時，必須保留可恢復的計算失敗或完整性缺口。
- 確保失敗資訊不會因隔離 ACK 守衛而永久消失。
- 同世代存在未處理事件時，不得恢復舊 ONLINE 證明或建立新證明。
- 恢復後須可靠補算合法事件，或持續維持不可 ONLINE 狀態，直到完成可信的重建。
- 納入有、無再次 checkpoint 的兩條回歸路徑。

---

# 三、🟠 R13-02（P1）資料世代領先廣播時再次恢復，錯誤退休新世代

**正式 Flink JAR 已於算子層重現。**

本項涉及既有 R10 的資料先行恢復契約，與本輪 B3 的隔離退休邏輯交叉。

## 3.1 發生條件

1. 原 CP9 已取得 epoch 1 ONLINE。
2. Compute 恢復時 HTTP 缺席，開始隔離。
3. Poller 首次送出空集合協調，下一輪送出相同定義 UPSERT。
4. epoch 2 歷史重播先於 Compute 的空集合協調抵達。
5. Compute 已採用 epoch 2，廣播游標仍停在 epoch 1。
6. 此時完成 CP10 並再次恢復，Compute HTTP 快照再次缺席。
7. 延遲的空集合協調及相同定義 UPSERT 依 FIFO 順序抵達。

## 3.2 正式 JAR 對照驗證

兩組唯一差異為 CP10 恢復時的 HTTP 快照。

| 驗證階段 | HTTP 有定義 | HTTP 缺席 |
|---|---|---|
| 原 CP9 | ONLINE／9 | ONLINE／9 |
| epoch 1 延遲資料 | 零輸出、零 ACK | 零輸出、零 ACK |
| epoch 2 先行重播 | 5 | 5 |
| CP10 有效世代／廣播世代 | 2／1 | 2／1 |
| 空集合協調後 | 2／1 | **2／2** |
| 同定義 UPSERT 後 | 2／2 | **3／3** |
| 後續 epoch 2 金額 1 | 6 | **零輸出** |
| CP11 | ONLINE／11 | **WARMING_UP／11** |

HTTP 缺席組的實際輸出摘要：

```text
new replay     output=5    effective=2  broadcast=1
CP10                       effective=2  broadcast=1
recovery                   effective=2  broadcast=1
empty                      effective=2  broadcast=2
upsert                     effective=3  broadcast=3
next epoch2    output=[]
CP11           WARMING_UP / 11
```

## 3.3 根本原因

[Compute 第 1189–1199 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java#L1189)：

```java
if (heldQuarantinedOutputs.containsKey(id))
    controlEpoch = Math.max(controlEpoch,
            effectiveEpochByFeature.getOrDefault(id, 0L));

long retired = broadcastEpochByFeature.merge(
        id, controlEpoch, Math::max);
```

當有效世代已領先廣播世代，且再次恢復造成隔離時，這段邏輯將原本的退休高水位從 1 提升至 2。

後續影響如下：

1. `dataAhead(id)` 變為 false。
2. `deactivate(id)` 清除已採用的 epoch 2 狀態及證據。
3. [第 934–937 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java#L934) 的 `activationEpoch()` 將後續 UPSERT 推進至 epoch 3。
4. [第 1246–1255 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java#L1246) 將 Fanout 繼續送出的 epoch 2 資料判定為過期。

### 既有測試覆蓋缺口

[Test 第 1012–1062 行](./flink-dynamic-runtime/src/test/java/com/bdp/flink/V2CutoverSecurityAndRoutingMiniClusterTest.java#L1012) 的 `checkpointWhileDataIsAheadKeepsBothEpochsAndRevokesInFlightProof` 已驗證資料領先時 checkpoint 的恢復契約。

本輪 [Test 第 1686–1778 行](./flink-dynamic-runtime/src/test/java/com/bdp/flink/V2CutoverSecurityAndRoutingMiniClusterTest.java#L1686) 已驗證隔離期間 epoch 2 資料先行。

目前缺少兩者疊加、且再次恢復時 HTTP 缺席的案例。

**證據限制：** 本項已重現算子狀態機的不一致，但尚未透過正式拓撲的 checkpoint barrier 排程證明此交錯在預設 `EXACTLY_ONCE` 設定下一定可達。因此列為 P1 算子契約缺陷，未升級為已確認的正式叢集漏算事故。

## 3.4 結案要求

- 退休邏輯須區分舊廣播世代與已先行採用的新資料世代。
- 再次恢復時 HTTP 缺席，不得自行改變已保存的世代先後關係。
- 延遲的舊退休控制不得錯誤撤銷已採用的新世代。
- 同定義正式重加後，Fanout 與 Compute 必須收斂至相同 epoch 2。
- 新增空集合協調及顯式 `FEATURE_REMOVE` 的交錯測試。

---

# 四、全模組 Surefire 測試報告

已逐份解析八個 Maven 模組的 `TEST-*.xml`，交叉核對 XML 宣告與實際 `testcase`、`failure`、`error`、`skipped` 節點。

## 4.1 Java 測試統計

| Maven 模組 | 報告 | 測試 | 通過 | 失敗 | 錯誤 | 跳過 |
|---|---:|---:|---:|---:|---:|---:|
| platform-common | 6 | 21 | 21 | 0 | 0 | 0 |
| platform-cluster | 4 | 25 | 25 | 0 | 0 | 0 |
| platform-datasource | 1 | 9 | 9 | 0 | 0 | 0 |
| platform-job-ops | 5 | 52 | 52 | 0 | 0 | 0 |
| platform-feature-center | 8 | 70 | 70 | 0 | 0 | 0 |
| platform-data-explorer | 4 | 23 | 23 | 0 | 0 | 0 |
| platform-server | 10 | 23 | 22 | 0 | 0 | 1 |
| flink-dynamic-runtime | 9 | 98 | 98 | 0 | 0 | 0 |
| **合計** | **47** | **321** | **320** | **0** | **0** | **1** |

所有 XML 宣告數量與實際節點一致。

唯一跳過項目位於 [ComputeJobAndComponentOpsLiveTest XML 第 406 行](./platform-server/target/surefire-reports/TEST-com.bdp.server.ComputeJobAndComponentOpsLiveTest.xml#L406)。

```text
Assumption failed:
Live service unavailable on 127.0.0.1:8080
```

屬指定排除的 Wave 5 活體驗收範圍，不計入本輪缺陷。

## 4.2 與第十二輪比較

| 指標 | 第十二輪 | 第十三輪 | 差異 |
|---|---:|---:|---:|
| Surefire XML | 47 | 47 | 0 |
| Java 測試 | 313 | 321 | +8 |
| Java 通過 | 312 | 320 | +8 |
| Java 失敗 | 0 | 0 | 0 |
| Java 錯誤 | 0 | 0 | 0 |
| Java 跳過 | 1 | 1 | 0 |
| Flink 測試 | 90 | 98 | +8 |
| 目標 MiniCluster 測試 | 64 | 72 | +8 |

## 4.3 報告時效性

以下為 2026-12-25 工作區時間。

| 項目 | 最後修改時間 |
|---|---|
| Fanout Java | 04:13:28 |
| Compute Java | 04:30:26 |
| Compute class | 04:30:45 |
| 目標測試 Java | 04:33:31 |
| 目標測試 class | 04:33:45 |
| Flink 最早 Surefire XML | 04:34:01 |
| 目標測試 XML | 04:34:54 |
| Flink 正式 JAR | 04:35:03 |

八個模組現存 Surefire 報告均晚於各自最新 Java 原始碼，亦未發現對應正式或測試 class 缺失及早於來源的情形。

全模組統計取自現存報告，未重新執行 Maven。

---

# 五、JAR 打包產物一致性

## ✅ 正式交付產物核對通過

依據[根目錄 pom.xml 第 15–22 行](./pom.xml#L15) 的八個正式 Maven 模組，直接讀取 JAR 壓縮檔內容，與 `target/classes` 逐位元組比對。

## 5.1 八模組正式 JAR

| Maven 模組 | JAR 時間 | class 一致數 | 結果 |
|---|---|---:|---|
| platform-common | 02:35:57 | 61／61 | ✅ |
| platform-cluster | 03:53:25 | 63／63 | ✅ |
| platform-datasource | 03:53:33 | 16／16 | ✅ |
| platform-job-ops | 03:53:40 | 52／52 | ✅ |
| platform-feature-center | 03:54:06 | 121／121 | ✅ |
| platform-data-explorer | 03:54:10 | 72／72 | ✅ |
| platform-server | 03:54:16 | 6／6 | ✅ |
| flink-dynamic-runtime | 04:35:03 | 113／113 | ✅ |
| **合計** | | **504／504** | **100%** |

另確認：

- 正式 JAR 缺少專案 class 數量為 0。
- 位元組不一致數量為 0。
- 多餘的專案 class 數量為 0。
- 重複的專案 class 數量為 0。
- 正式 Java 來源共 280 個，均具有對應編譯類別。

## 5.2 Server 內嵌模組

直接比對 Spring Boot JAR 的 `BOOT-INF/lib` 內嵌檔案與工作區正式 JAR 的完整位元組。

| 內嵌模組 | 完整 JAR 一致性 |
|---|---|
| platform-common | ✅ |
| platform-cluster | ✅ |
| platform-datasource | ✅ |
| platform-job-ops | ✅ |
| platform-feature-center | ✅ |
| platform-data-explorer | ✅ |
| **合計** | **6／6** |

## 5.3 Flink 正式、shaded 與 original JAR

依據 [Flink pom.xml 第 121–140 行](./flink-dynamic-runtime/pom.xml#L121) 的 Maven Shade 配置。

| 產物 | 檔案大小（bytes） | Flink class | Common class |
|---|---:|---:|---:|
| `flink-dynamic-runtime-1.0.0-SNAPSHOT.jar` | 73,691,041 | 113／113 | 61／61 |
| `flink-dynamic-runtime-1.0.0-SNAPSHOT-shaded.jar` | 73,691,041 | 113／113 | 61／61 |
| `original-flink-dynamic-runtime-1.0.0-SNAPSHOT.jar` | 298,157 | 113／113 | 未內嵌 |

**正式 JAR 與 shaded JAR 的完整位元組完全一致。**

本輪兩項補充反例亦直接載入正式 Flink JAR 執行，已排除舊版 Compute class 或打包不同步造成誤判的可能。

---

# 六、前端及 Python 唯讀回歸

## 6.1 前端

使用 Node.js v24.21.0 檔案唯讀權限模式，實際重跑 [review-contracts.test.mjs](./platform-ui/tests/review-contracts.test.mjs)。

| 項目 | 結果 |
|---|---|
| 前端契約測試 | ✅ 12／12 |
| 作業提交參數、叢集選擇 | ✅ |
| Application 模式設定 | ✅ |
| 環境失效及舊請求取消 | ✅ |
| 回補確認、失敗重試及狀態渲染 | ✅ |
| 版本證明及儲存識別漂移 | ✅ |
| TypeScript `--noEmit --incremental false` | ✅ 退出碼 0 |

未執行會改寫 `dist` 的 Vite 建置。

## 6.2 Python

使用 `python -B` 實際執行五項原始單元測試。

| 測試 | 原始碼行號 | 結果 |
|---|---:|---|
| 禁止硬編碼 Windows MySQL 路徑 | 238–241 | ✅ |
| Digest Golden Vectors | 337–341 | ✅ |
| POSIX 程序群組清理模擬 | 343–351 | ✅ |
| 程序群組仍存活時回報逾時 | 353–359 | ✅ |
| Dev Mode 缺少明文允許旗標時拒絕啟動 | 422–430 | ✅ |

來源為 [test_worker_server.py](./offline-backfill-runner/test_worker_server.py)。

另以記憶體替身執行兩項原始版本契約斷言。

| 版本契約 | 實作行號 | 結果 |
|---|---|---|
| 權威版本覆蓋、缺省補值及保留明確差異 | [Runner 284–287、338–345](./offline-backfill-runner/backfill_runner.py#L284) | ✅ |
| 拒絕零、負數、布林、字串、浮點及 null | [Worker 559–580](./offline-backfill-runner/worker_server.py#L559) | ✅ |

對應原始測試為 [test_worker_server.py 第 557–590 行](./offline-backfill-runner/test_worker_server.py#L557)。

共計 **5 項原始單元測試通過、2 項記憶體版本契約通過**。記憶體版本契約沒有驗證實際 HTTP 簽章、mTLS 傳輸及子程序隔離。

---

# 七、第十四輪必要回歸清單

建議保留目前全部 72 項目標測試，新增以下案例。

| 編號 | 補充回歸情境 | 必須取得的結果 |
|---|---|---|
| C1 | 隔離期間連續腳本錯誤觸發熔斷 | 失敗狀態可靠保存，不得無聲消失 |
| C2 | 熔斷後合法 U1 金額 5 抵達 | 可靠保留事件或明確阻止完整性證明 |
| C3 | C2 後 CP2 及再次恢復 | 對數成功前不得 ONLINE |
| C4 | C3 後原活動集合確認及 CP8、CP9 | 成功重建至 105，或持續不可 ONLINE |
| C5 | 原 CP9 ONLINE，隔離期間熔斷後直接確認 | 不得在熔斷狀態重送 ONLINE／9 |
| D1 | epoch 2 先行，廣播 epoch 1，完成 CP10 | 保存兩個獨立世代游標 |
| D2 | D1 恢復時 HTTP 缺席，收到舊空集合協調 | 不得誤退休已採用的 epoch 2 |
| D3 | D2 後相同定義 UPSERT | Fanout、Compute 均為 epoch 2 |
| D4 | D3 後合法 epoch 2 事件及完整 checkpoint | 正常輸出並建立新世代證明 |
| D5 | 將 D2 改為顯式 FEATURE_REMOVE | 同樣維持正確世代關係 |

D 組亦應以正式雙輸入拓撲驗證 checkpoint barrier 的可達時序，釐清實際執行環境的影響範圍。

---

# 八、最終簽核

| 簽核項目 | 最終結果 | 阻擋 Wave 4 |
|---|---|---|
| R12-01 原始 A1～A4 | ✅ 4／4 | 否 |
| R12-02 原始 B1～B4 | ✅ 4／4 | 否 |
| 隔離結果 checkpoint 持久化 | ✅ | 否 |
| KeyGroup 平行度 1→2→1 | ✅ | 否 |
| 同世代正常補發 U1＝105 | ✅ | 否 |
| 同定義重加正常推進 epoch 2 | ✅ | 否 |
| 正常時序舊 CP9 證明撤銷 | ✅ | 否 |
| **R13-01 隔離期間熔斷與事件完整性** | **❌ U1＝100 仍 ONLINE** | **是** |
| **R13-02 資料先行後再次隔離恢復** | **❌ Compute 誤推進 epoch 3** | **是** |
| 八模組正式 JAR 同步 | ✅ 504／504 | 否 |
| Server 內嵌依賴 | ✅ 6／6 | 否 |
| 前端及 Python 唯讀回歸 | ✅ | 否 |

# 🔴 `NEEDS FIX`

**殘留 P0＝1、P1＝1、P2＝0。**

第十二輪兩項原始反例已完成修正，八項指定回歸全部通過。本輪補測仍發現計算完整性與世代退休問題，未達「100% 徹底閉合且零新回歸缺陷」的簽核要求。

**目前不核發 `READY FOR WAVE 4`。**

**驗證限制：** Java 全模組統計來自現存 Surefire XML。補充驗證直接載入正式 Flink JAR，使用單子任務記憶體 Flink 狀態替身、本機 HTTP 測試服務、正式 Poller、Compute 廣播處理入口及 ACK 收集器。未使用真實歷史 checkpoint 二進位檔，未啟動活體叢集，未向外部服務提交 ACK。雙子任務及平行度變更證據來自現存 Surefire 報告。

**本輪全程純唯讀，未修改任何專案檔案、未建立審查報告檔案、未變更 OpenSpec 任務狀態。**