# 第十二輪實作複審 — OpenSpec v2.6

# 🔴 `NEEDS FIX`

**Wave 1～3 最終簽核暫不通過。**

`R11-01` 指定的六項回歸情境均已通過，正式 JAR 亦已同步。但本輪使用現行編譯類別及正式 Flink JAR 進行補充交錯驗證，實際重現兩項阻擋簽核的缺陷，其中一項會讓漏算結果取得 `ONLINE`。

| 優先級 | 殘留數量 | 議題 |
|---|---:|---|
| 🔴 P0 | **1** | Fanout 與 Compute 恢復快照不一致時，漏算事件仍取得 ONLINE |
| 🟠 P1 | **1** | 空集合協調抵達 Compute 前，同定義重加可重新發布舊 CP9 ONLINE |
| 🟡 P2 | **0** | — |
| **合計** | **2** | **阻擋簽核** |

| 審查指標 | 結果 |
|---|---:|
| R11-01 指定六項情境 | ✅ 6／6 |
| 本輪新增 Flink 測試 | ✅ 9／9 |
| 目標 MiniCluster 測試類別 | ✅ 64／64 |
| Java Surefire | 312／313 |
| Java 失敗／錯誤／跳過 | 0／0／1 |
| 正式模組 JAR class 一致性 | ✅ 504／504 |
| Server 內嵌模組 JAR | ✅ 6／6 |
| 前端契約測試實際重跑 | ✅ 12／12 |
| TypeScript 唯讀型別檢查 | ✅ 通過 |
| Python 原始單元測試 | ✅ 5／5 |
| Python 記憶體版本契約 | ✅ 2／2 |
| 補充交錯驗證 | ❌ 兩項反例 |
| 專案檔案修改 | **0** |

審查基準為[第十一輪複審報告 §4.5](./openspec/changes/configurable-multi-env-deployment/reviews/impl-review-r11-full.md#L354)及[切版重建規格第 25–29 行](./openspec/changes/configurable-multi-env-deployment/specs/cluster-aware-modules/spec.md#L25)。

已排除指定的 Wave 4、Wave 5 及 Target Environment Follow-up。

---

# 一、R11-01 六項情境逐項結案核對

## 1.1 檔案索引

以下行號均取自目前工作區實際檔案。

| 簡稱 | 檔案 |
|---|---|
| Fanout | [DynamicDimensionFanoutFunction.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicDimensionFanoutFunction.java) |
| Compute | [DynamicFeatureComputeFunction.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java) |
| Poller | [HttpMetadataPoller.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/control/HttpMetadataPoller.java) |
| Source | [HttpMetadataPollingSource.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/source/HttpMetadataPollingSource.java) |
| Job | [BdpDynamicFeatureJob.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/BdpDynamicFeatureJob.java) |
| Test | [V2CutoverSecurityAndRoutingMiniClusterTest.java](./flink-dynamic-runtime/src/test/java/com/bdp/flink/V2CutoverSecurityAndRoutingMiniClusterTest.java) |
| XML | [目標 Surefire XML](./flink-dynamic-runtime/target/surefire-reports/TEST-com.bdp.flink.V2CutoverSecurityAndRoutingMiniClusterTest.xml) |

## 1.2 六項指定回歸

| # | 回歸情境 | 實作行號 | 測試證據 | 判定 |
|---|---|---|---|---|
| 1 | 首輪 Polling 前資料先到 | Fanout 241–247、307–323、453–468 | Test 1446–1468、1744–1754；XML 3528 | ✅ |
| 2 | Polling 完成但協調廣播未達 | Fanout 341–365、453–468 | Test 1462–1472、1744–1754；XML 3735 | ✅ |
| 3 | Fanout 已協調、Compute 未協調 | Compute 1145–1168、1223–1234 | Test 1472–1476、1756–1773；XML 3528、3735 | ✅ 指定案例 |
| 4 | CP9 已 ONLINE，恢復時特徵不存在 | Compute 858–869、1062、1547–1557、1634–1641 | Test 1495–1536；XML 634 | ✅ 指定案例 |
| 5 | 協調後重加 epoch 2、單次重播、U1＝105 | Fanout 169–185、434–451、530–537；Compute 908–910 | Test 1478–1484、1839–1854、1882–1886；XML 3528、3735 | ✅ |
| 6 | CP9 完成及再次恢復 ONLINE、U1＝105 | Compute 1570–1578、1619–1629 | Test 1484–1489、1804–1825、1850–1865；XML 3528、3735 | ✅ |

**指定回歸通過率為 6／6。**

其中第 3、4 項在控制面持續維持缺席的條件下通過。當恢復期間 HTTP 快照再次變化時，仍有本報告第三節所述的反例。

## 1.3 隔離機制實作核對

### Fanout

| 行號 | 實作內容 | 判定 |
|---|---|---|
| 80–85、101–115 | 初始化並恢復待確認集合、激活世代及摘要 | ✅ |
| 140–159 | 保存世代、待確認標記及分區歷史 | ✅ |
| 233–252 | HTTP 恢復時辨認未確認路由 | ✅ |
| 296–304 | 暫存未確認特徵的歷史缺口標記 | ✅ |
| 307–323 | 保留分區歷史，另行保存待確認事件 | ✅ |
| 341–365 | 以定義摘要比較 HTTP 與 checkpoint | ✅ |
| 368–382 | 使用獨立 ListState 保存待確認事件，超限停止 | ✅ |
| 393–411 | 同一激活世代確認後排空暫存事件 | ✅ |
| 453–468 | 跳過未確認特徵的即時路由 | ✅ |
| 530–569 | 區分新世代歷史重播、原世代排空及缺席清除 | ✅ |

### Compute

| 行號 | 實作內容 | 判定 |
|---|---|---|
| 302–304、617–619 | 保存及恢復未確認特徵 ID | ✅ |
| 858–869 | 恢復時隔離缺席或摘要不同的定義 | ✅ |
| 877–883、951–960 | 核對簽章並維持既有有效世代 | ✅ |
| 1062–1069 | 未確認時限制就緒通知 | ✅ |
| 1145–1168 | 全量協調及退休世代處理 | ✅ |
| 1223–1234 | 未確認資料抵達時重新查詢 HTTP | ❌ 存在兩項競態 |
| 1547–1557 | 凍結舊證明，禁止參加新的 checkpoint 證明 | ✅ |
| 1594–1604 | 保存激活簽章、廣播世代與未確認集合 | ✅ |
| 1621–1641、1741 | 阻止未確認期間 checkpoint ACK 與重試 | ✅ |

### Poller 與 Source

[Poller 第 78–84、194–198 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/control/HttpMetadataPoller.java#L78) 已將首次全量確認擴充至 continuous 模式。

[Source 第 298–303 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/source/HttpMetadataPollingSource.java#L298) 亦正確傳入 continuous 恢復條件。

因此，v2 游標恢復後即使特徵定義未變、沒有產生 UPSERT，仍能取得首次全量確認。

---

# 二、🔴 R12-01（P0）恢復快照不一致造成漏算，錯誤結果仍取得 ONLINE

**關聯 R9-02、R11-01，已使用正式 JAR 實際重現。**

## 2.1 發生條件

1. CP1 已保存特徵 12、epoch 1，以及 U1 金額 100。
2. 恢復時 Fanout 的 HTTP 快照仍包含特徵 12。
3. Compute 的 HTTP 快照缺少特徵 12，但 Sink 授權仍然有效。
4. Kafka 的 U1 金額 5 先於首次協調抵達。
5. Compute 再次查詢 HTTP 時，特徵仍然缺席。
6. 隨後控制面恢復原特徵定義，continuous Poller 首次輪詢回傳活動集合 `{12}`。
7. 特徵定義及激活世代均未改變。

## 2.2 實作原因

[Fanout 第 341–365 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicDimensionFanoutFunction.java#L341) 只會隔離本地 HTTP 快照無法確認的特徵。

因此，Fanout 看見有效定義時，正常送出 epoch 1 資料，沒有為此特徵建立待確認佇列。

[Compute 第 1223–1228 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java#L1223) 則會執行以下邏輯。

```java
if (unconfirmedRestoredFeatures.contains(featureId)) {
    var snapshot = workload.refresh();
    refreshLookups(snapshot);
    var confirmed = findDefinition(snapshot, routed);
    if (confirmed == null) return;
```

這個 `return` 直接捨棄已抵達 Compute 的資料，沒有保存待處理事件。

後續全量協調確認原特徵仍然有效時：

- Fanout 沒有待排空事件。
- Fanout 的激活世代沒有改變，不會觸發歷史重播。
- Compute 解除隔離，未補回先前捨棄的金額 5。
- Checkpoint 仍可依正常覆蓋資訊核發 `ONLINE`。

## 2.3 實際補充驗證

使用相同測試特徵、相同輸入金額及相同 checkpoint 順序，比較兩種恢復快照。

| 驗證階段 | Fanout、Compute 均缺席 | Fanout 有、Compute 缺席 |
|---|---:|---:|
| CP1 U1 | 100 | 100 |
| 恢復期間輸入 | 5 | 5 |
| Fanout 特徵路由 | 無 | epoch 1 |
| Compute 隔離期間輸出 | 無 | 無 |
| 首次協調活動集合 | `{12}` | `{12}` |
| 首次確認後 U1 | 105 | **未補回** |
| CP8 | WARMING_UP | WARMING_UP |
| CP9 | ONLINE | **ONLINE** |
| 覆蓋時間 | 3,600,000 ms | 3,600,000 ms |
| 再次恢復 ACK | ONLINE／9 | ONLINE／9 |
| 再次恢復 U1 | 105 | **100** |

正式 JAR 補測實際結果如下。

```text
initial = U1 100
asymmetric routing = epoch 1
while missing = []  acks = []

first controls =
  DATASOURCE_UPSERT
  FEATURE_RECONCILE [12]

on active confirmation = []
CP8 = WARMING_UP
CP9 = ONLINE, catchupCompleted=true, covered=3600000
restored U1 = 100
restored ACK = ONLINE / 9
```

**預期 U1＝105，實際 U1＝100，且已取得 ONLINE。**

依第九輪及第十輪對錯誤聚合結果取得 `ONLINE` 的定級原則，本項判定為 **P0**。

## 2.4 現有測試覆蓋缺口

[Test 第 1561–1569 行](./flink-dynamic-runtime/src/test/java/com/bdp/flink/V2CutoverSecurityAndRoutingMiniClusterTest.java#L1561) 已涵蓋 `DATA_FIRST`，但在送入金額 5 前執行：

```java
response.set(active);
job.event("U1", "5", 606, 0, 1);
```

因此 Compute 處理資料時可以立即重新取得有效定義。

既有 `R9-02` 測試第 1657–1691 行同樣在送入後續資料前完成控制協調。

兩者都沒有覆蓋「資料已抵達 Compute，但重新查詢仍缺席，稍後才確認原世代有效」的順序。

## 2.5 結案要求

- Compute 必須保存尚未確認且仍可能屬於有效世代的資料，或提供等價的可靠補送機制。
- 待確認事件及其處理進度必須可跨 checkpoint 恢復。
- 同世代確認後只能補算一次。
- 缺席退休及新世代重建時，必須避免待確認事件與完整歷史重播重複計算。
- 尚有未處理事件時，不得取得完整性證明並發布 `ONLINE`。

---

# 三、🟠 R12-02（P1）首次協調完成前仍可能重送舊 CP9 ONLINE

**原 R11-01 尚未完全閉合，已使用正式 JAR 實際重現。**

## 3.1 發生條件

1. 原 CP9 已取得 epoch 1 的 `ONLINE`。
2. 恢復時 Fanout 看見原定義，Compute 看見缺席快照。
3. v1 Poller 首次輪詢取得空白活動集合。
4. Fanout 在處理空集合前已送出一筆 epoch 1 資料。
5. Fanout 完成空集合協調，Compute 尚未收到該協調事件。
6. 控制面合法重加相同 ID、版本及腳本的特徵。
7. 延遲的 epoch 1 資料先於 Compute 的空集合協調抵達。

這個交錯符合[正式 Job 第 203–243 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/BdpDynamicFeatureJob.java#L203) 的雙輸入拓撲。

## 3.2 實作原因

[Compute 第 1229–1234 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java#L1229) 允許同世代資料經由 HTTP 定義確認解除隔離。

```java
long effective = effectiveEpochByFeature.getOrDefault(featureId, 0L);
if (epoch <= effective) {
    if (!matchesSignature(
            activeSignatureByFeature.get(featureId),
            confirmed, effective)) return;
    confirmRestored(featureId);
}
```

隨後 [Compute 第 1066–1078 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java#L1066) 立即依保存的完成證明呼叫 `reportReadiness()`。

問題在於，相同定義摘要只能證明定義內容相同，無法證明期間未曾移除及重新激活。

## 3.3 實際補充驗證

本輪使用正式 v1 split 解碼、continuous Poller、Fanout、Compute 及 CP9 恢復狀態，取得以下結果。

| 階段 | 實際結果 | 判定 |
|---|---|---|
| 原 CP9 | ONLINE／9 | ✅ |
| Compute 恢復時缺席 | ACK 空集合 | ✅ |
| 首輪 Poller | `FEATURE_RECONCILE []` | ✅ |
| 延遲資料 | epoch 1 | — |
| Fanout 已完成空集合協調 | ACK 空集合 | ✅ |
| 下一輪 Poller | 同定義 `FEATURE_UPSERT` | — |
| Compute 尚未完成空集合協調 | **重新發布 ONLINE／9** | ❌ |
| 舊世代資料輸出 | **U1＝5** | ❌ |
| 後續正式重加 | WARMING_UP | ✅ |

實際觀察結果如下。

```text
after open = []

first controls =
  DATASOURCE_UPSERT
  FEATURE_RECONCILE []

fanout removed, compute pending, acks = []

next controls still in transit =
  FEATURE_UPSERT, epoch 1

delayed epoch 1 output = U1 5
acks = [ONLINE, 9, true, 3600000]

after removal ack = [ONLINE, 9, true, 3600000]
```

此處金額 5 的事件時間為第 701 分鐘，原第 605 分鐘的金額 100 已超出一小時視窗。本項缺陷為舊世代仍產生輸出並發布舊證明。

## 3.4 現有測試覆蓋缺口

[Test 第 1521–1536 行](./flink-dynamic-runtime/src/test/java/com/bdp/flink/V2CutoverSecurityAndRoutingMiniClusterTest.java#L1521) 及 [第 1756–1773 行](./flink-dynamic-runtime/src/test/java/com/bdp/flink/V2CutoverSecurityAndRoutingMiniClusterTest.java#L1756) 已驗證延遲舊世代資料。

但這些測試在送入舊資料時，HTTP 快照仍然缺席，沒有模擬相同定義在兩次控制事件之間重新出現。

## 3.5 結案要求

- 待確認特徵不得單憑同世代資料及相同 HTTP 摘要重新核發舊 checkpoint 證明。
- 首次控制協調與後續重新激活必須具有可判別的先後關係。
- 空集合協調確認退休後，舊世代資料及證明必須失效。
- 同定義重新加入須依退休高水位推進有效世代，重新建立完整性證明。

---

# 四、既有 R9-02／R10-01／R10-02 回歸核對

| 議題 | 測試方法 | Test 行號 | XML 行號 | 結果 |
|---|---|---|---|---|
| R9-02 | `recoveryHttpSnapshotsCannotChangeCheckpointedEpoch` | 1622–1698 | 6474、6619、6784、6925 | ✅ 4／4 |
| R10-01 | `sameVersionScriptReplacement` | 1277–1315 | 5858、6019、6176、6313 | ✅ 4／4 |
| R10-01 | `aheadDefinitionMustBeConfirmedAndAuthorizedByHttp` | 1319–1345 | 839 | ✅ |
| R10-01 | `definitionChangeAtIdenticalEpochCannotReuseBuckets` | 1348–1373 | 2950 | ✅ |
| R10-01 | `checkpointWhileDataIsAheadKeepsBothEpochsAndRevokesInFlightProof` | 1012–1062 | 63、93 | ✅ 2／2 |
| R10-02 | `legacySplitReconcilesRemovalWhileDown` | 1376–1438 | 3391 | ✅ |

本輪新增九項如下。

| 新增測試 | 數量 | XML 行號 | 結果 |
|---|---:|---|---|
| `legacyQuarantineUntilBothOperatorsReconcile` | 2 | 3528、3735 | ✅ |
| `onlineCheckpointCannotAcknowledgeRemovedFeatureBeforeReconcile` | 1 | 634 | ✅ |
| `quarantinePreservesPendingRowsAndActivation` | 6 | 4789、4920、5076、5207、5286、5447 | ✅ |
| **合計** | **9** | | **9／9** |

既有測試報告未發現退化，但 R9-02 相關的非對稱恢復快照仍有新增反例。

## 4.1 本輪獨立正向驗證

另使用正式 Flink JAR 重現指定的 v1 恢復、首次 Polling 前資料先到、再次 checkpoint、協調移除及重新加入。

| 驗證項目 | 實際結果 |
|---|---|
| 原 U1 | 100 |
| 缺席期間輸入 | 5 |
| 協調前特徵輸出 | 0 |
| 協調前 ACK | 0 |
| 空集合協調 | 成功 |
| 重加實際路由世代 | 2 |
| 重播事件數 | 2 |
| 重播輸出 | 100、105 |
| 重複控制輸出 | 0 |
| CP8 | WARMING_UP |
| CP9 | ONLINE |
| 再次恢復 ACK | ONLINE／9 |
| 再次恢復 U1 | 105 |

**第十一輪原始反例在兩個算子均取得缺席快照時，已完成修正。**

---

# 五、全模組 Surefire 測試報告

已逐份解析八個模組的 `target/surefire-reports/TEST-*.xml`，交叉核對 XML 宣告與實際 `testcase`、`failure`、`error`、`skipped` 節點。

## 5.1 Java 測試統計

| Maven 模組 | 報告 | 測試 | 通過 | 失敗 | 錯誤 | 跳過 |
|---|---:|---:|---:|---:|---:|---:|
| platform-common | 6 | 21 | 21 | 0 | 0 | 0 |
| platform-cluster | 4 | 25 | 25 | 0 | 0 | 0 |
| platform-datasource | 1 | 9 | 9 | 0 | 0 | 0 |
| platform-job-ops | 5 | 52 | 52 | 0 | 0 | 0 |
| platform-feature-center | 8 | 70 | 70 | 0 | 0 | 0 |
| platform-data-explorer | 4 | 23 | 23 | 0 | 0 | 0 |
| platform-server | 10 | 23 | 22 | 0 | 0 | 1 |
| flink-dynamic-runtime | 9 | 90 | 90 | 0 | 0 | 0 |
| **合計** | **47** | **313** | **312** | **0** | **0** | **1** |

全部 XML 宣告數量與實際節點一致。

唯一跳過項目位於 [ComputeJobAndComponentOpsLiveTest XML 第 406 行](./platform-server/target/surefire-reports/TEST-com.bdp.server.ComputeJobAndComponentOpsLiveTest.xml#L406)。

```text
launchesMultiSourceFlinkJobAgainstLiveFlinkRestApi

Assumption failed:
Live service unavailable on 127.0.0.1:8080
```

屬 Wave 5 活體驗收範圍，不計入本輪缺陷。

## 5.2 與第十一輪比較

| 指標 | 第十一輪 | 第十二輪 | 差異 |
|---|---:|---:|---:|
| Surefire XML | 47 | 47 | 0 |
| Java 測試 | 304 | 313 | +9 |
| Java 通過 | 303 | 312 | +9 |
| Java 失敗 | 0 | 0 | 0 |
| Java 錯誤 | 0 | 0 | 0 |
| Java 跳過 | 1 | 1 | 0 |
| Flink 測試 | 81 | 90 | +9 |
| 目標 MiniCluster 測試 | 55 | 64 | +9 |

## 5.3 報告時效性

以下為 2026-12-25 工作區時間。

| 項目 | 最後修改時間 |
|---|---|
| Fanout Java | 04:13:28 |
| Compute Java | 04:13:49 |
| Flink 最新正式 class | 04:14:09 |
| 目標測試 Java | 04:15:29 |
| 目標測試 class | 04:15:45 |
| 目標測試 XML | 04:16:49 |
| Flink 正式 JAR | 04:16:58 |

八個模組現存測試報告均晚於各自最新 Java 原始碼。

本輪 Java 全模組統計來自現存 Surefire 報告，未重新執行 Maven。

---

# 六、全模組 JAR 打包一致性

## ✅ 正式交付產物核對通過

依據[根目錄 pom.xml 第 15–22 行](./pom.xml#L15) 的八個 Maven 模組，直接讀取 JAR 壓縮檔內的 class，與 `target/classes` 逐位元組比對。

## 6.1 八模組正式 JAR

| Maven 模組 | JAR 時間 | class 一致數 | 結果 |
|---|---|---:|---|
| platform-common | 02:35:57 | 61／61 | ✅ |
| platform-cluster | 03:53:25 | 63／63 | ✅ |
| platform-datasource | 03:53:33 | 16／16 | ✅ |
| platform-job-ops | 03:53:40 | 52／52 | ✅ |
| platform-feature-center | 03:54:06 | 121／121 | ✅ |
| platform-data-explorer | 03:54:10 | 72／72 | ✅ |
| platform-server | 03:54:16 | 6／6 | ✅ |
| flink-dynamic-runtime | 04:16:58 | 113／113 | ✅ |
| **合計** | | **504／504** | **100%** |

額外核對結果：

- 缺少對應 class 的正式 Java 原始檔為 0。
- class 早於對應 Java 原始碼的數量為 0。
- 未發現多餘的專案 class。
- Feature Center 全部 123 個編譯輸出檔案一致。
- Server 全部 27 個編譯輸出檔案一致。
- 12 個正式來源資源檔案與編譯資源一致。

## 6.2 Server 內嵌模組

已直接讀取 Spring Boot 正式 JAR 的 `BOOT-INF/lib`，比對內嵌依賴與相應模組正式 JAR 的完整位元組。

| 內嵌模組 | 完整 JAR 一致性 |
|---|---|
| platform-common | ✅ |
| platform-cluster | ✅ |
| platform-datasource | ✅ |
| platform-job-ops | ✅ |
| platform-feature-center | ✅ |
| platform-data-explorer | ✅ |
| **合計** | **6／6** |

## 6.3 Flink 正式產物

依據 [Flink pom.xml 第 121–133 行](./flink-dynamic-runtime/pom.xml#L121) 的 Maven Shade 配置。

| JAR | Flink class | Common class | 結果 |
|---|---:|---:|---|
| `flink-dynamic-runtime-1.0.0-SNAPSHOT.jar` | 113／113 | 61／61 | ✅ |
| `flink-dynamic-runtime-1.0.0-SNAPSHOT-shaded.jar` | 113／113 | 61／61 | ✅ |
| `original-flink-dynamic-runtime-1.0.0-SNAPSHOT.jar` | 113／113 | 未內嵌 | ✅ 原始薄 JAR |

另已確認：

- 正式 JAR 與 shaded JAR 的完整位元組完全一致。
- 兩者檔案大小均為 73,690,179 bytes。
- `original` 為 297,295 bytes 的未合併依賴產物，其 113 個 Flink class 全部一致。
- 本機 Maven repository 的 Common JAR 與工作區正式 Common JAR 完全一致。

本輪兩項反例也在正式 Flink JAR 上重現，已排除舊 class 或打包不同步造成誤判的可能。

---

# 七、前端及 Python 唯讀回歸

## 7.1 前端

使用 Node.js v24.21.0 唯讀檔案權限模式，實際重跑 [review-contracts.test.mjs](./platform-ui/tests/review-contracts.test.mjs)。

| 項目 | 結果 |
|---|---|
| 前端契約測試 | ✅ 12／12 |
| 作業提交參數及叢集選擇 | ✅ |
| Application 模式設定 | ✅ |
| 環境失效及舊請求取消 | ✅ |
| 回補確認及重試狀態 | ✅ |
| RUNNING 狀態渲染 | ✅ |
| 失敗重試及錯誤傳遞 | ✅ |
| TypeScript `--noEmit --incremental false` | ✅ 退出碼 0 |

未執行會改寫 `dist` 的 Vite 建置。

## 7.2 Python

使用 `python -B` 實際重跑五項可純唯讀執行的原始單元測試。

| 測試 | 結果 |
|---|---|
| 禁止硬編碼 Windows MySQL 路徑 | ✅ |
| Digest Golden Vectors | ✅ |
| POSIX 程序群組清理模擬 | ✅ |
| 程序群組仍存活時正確回報逾時 | ✅ |
| Dev Mode 缺少明文允許旗標時拒絕啟動 | ✅ |

另外使用記憶體替身執行兩項版本契約的原始斷言。

| 版本契約 | 實作證據 | 結果 |
|---|---|---|
| 權威版本覆蓋、缺省補值及保留明確差異 | [Runner 第 284–287、338–345 行](./offline-backfill-runner/backfill_runner.py#L284) | ✅ |
| 拒絕零、負數、布林、字串、浮點及 null | [Worker 第 559–580 行](./offline-backfill-runner/worker_server.py#L559) | ✅ |

對應測試為 [test_worker_server.py 第 557–590 行](./offline-backfill-runner/test_worker_server.py#L557)。

共計 **5 項原始單元測試通過、2 項記憶體版本契約通過**。未執行需要建立暫存檔的完整 mTLS 傳輸測試。

---

# 八、第十三輪複審必要回歸清單

建議保留目前 64 項目標測試，至少新增以下交錯案例。

| 編號 | 補充回歸情境 | 必須取得的結果 |
|---|---|---|
| A1 | Fanout 有定義、Compute 缺席，資料先到且 HTTP 再查仍缺席 | 暫停輸出並可靠保存事件 |
| A2 | A1 後 continuous Poller 僅確認原活動集合 | epoch 1、單次補算、U1＝105 |
| A3 | A1 暫存期間再次 checkpoint 及恢復 | 不遺失、不重複，U1＝105 |
| A4 | A2 後完成 CP8、CP9 及再次恢復 | WARMING_UP → ONLINE，U1＝105 |
| B1 | 原 CP9 ONLINE，恢復時 Compute 缺席，Fanout 尚有舊資料在途 | 不發布舊 ONLINE |
| B2 | Fanout 已完成空集合協調，Compute 未完成，HTTP 同定義重加 | 舊 epoch 零輸出、零 ONLINE |
| B3 | B2 後 Compute 完成退休及正式重加 | epoch 2、歷史單次重播 |
| B4 | B3 完成新世代完整 checkpoint | 僅發布新世代有效證明 |

---

# 九、最終簽核

| 簽核項目 | 最終結果 | 阻擋 Wave 4 |
|---|---|---|
| R11-01 指定六項回歸 | ✅ 6／6 | 否 |
| 恢復期間激活世代及簽章保存 | ✅ | 否 |
| 雙方均缺席時的待確認事件保存 | ✅ | 否 |
| 協調移除後 epoch 2 單次重播 | ✅ U1＝105 | 否 |
| R10-01 同版本腳本替換 | ✅ | 否 |
| R10-02 舊版 split 聯合恢復 | ✅ | 否 |
| **非對稱恢復快照下的事件完整性** | **❌ U1＝100 仍 ONLINE** | **是** |
| **延遲舊世代與同定義重加交錯** | **❌ 重送舊 CP9 ONLINE** | **是** |
| 八模組正式 JAR 同步 | ✅ 504／504 | 否 |
| Server 內嵌依賴 | ✅ 6／6 | 否 |
| 前端及 Python 唯讀回歸 | ✅ | 否 |

# 🔴 `NEEDS FIX`

**殘留 P0＝1、P1＝1、P2＝0。**

本輪修正已解決第十一輪原始缺席情境，並完整通過指定回歸與正式產物一致性核對。但 Compute 仍存在未確認資料直接捨棄，以及同定義 HTTP 回應提前解除隔離的問題。

建議完成 `R12-01`、`R12-02` 後，再進行第十三輪最終簽核複審。目前不核發 `READY FOR WAVE 4`。

**驗證限制：** Java 全模組統計取自既有 Surefire XML。補充驗證使用現行正式編譯類別及正式 JAR、單子任務記憶體 Flink 狀態替身、控制面回應替身及 ACK 收集器。未使用真實歷史 checkpoint 二進位檔，未啟動活體叢集，亦未向外部服務提交 ACK。雙子任務回歸證據來自既有 Surefire 報告。

**本輪全程純唯讀，未修改任何專案檔案、未建立審查報告檔案、未變更 OpenSpec 任務狀態。**