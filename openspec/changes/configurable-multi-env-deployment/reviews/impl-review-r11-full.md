# 第十一輪實作複審 — OpenSpec v2.6

# 🔴 `NEEDS FIX`

**Wave 1～3 最終簽核暫不通過。**

`R10-01` 已完成結案，正式模組 JAR 打包時效性亦已通過。但 `R10-02` 仍存在恢復初期的競態條件，已透過現行編譯類別實際補充重現。

| 優先級 | 殘留數量 | 議題 |
|---|---:|---|
| 🔴 P0 | **0** | — |
| 🟠 P1 | **1** | 恢復後首次全量協調抵達前，已移除特徵仍可路由、輸出及重送 ONLINE ACK |
| 🟡 P2 | **0** | — |
| **合計** | **1** | **阻擋簽核** |

| 審查指標 | 結果 |
|---|---:|
| R10-01 指定雙向交錯回歸 | ✅ 4／4 |
| R10-02 指定舊版恢復回歸 | ✅ 1／1 |
| 本輪新增 Flink 測試 | ✅ 9／9 |
| 目標 MiniCluster 測試類別 | ✅ 55／55 |
| Java Surefire | 303／304 |
| Java 失敗／錯誤／跳過 | 0／0／1 |
| 正式模組 JAR class 一致性 | ✅ 504／504 |
| Server 內嵌模組 JAR 一致性 | ✅ 6／6 |
| 前端契約測試實際重跑 | ✅ 12／12 |
| TypeScript 唯讀型別檢查 | ✅ 通過 |
| Python 原始單元測試實際重跑 | ✅ 5／5 |
| Python 記憶體版本契約 | ✅ 2／2 |
| 專案檔案修改 | **0** |

審查基準為[第十輪複審報告](./openspec/changes/configurable-multi-env-deployment/reviews/impl-review-r10-full.md)及[切版重建規格第 25–29 行](./openspec/changes/configurable-multi-env-deployment/specs/cluster-aware-modules/spec.md#L25)。

已排除指定的 Wave 4、Wave 5 及 Target Environment Follow-up。

---

# 一、逐項結案核對表

| 編號 | 原優先級 | 指定回歸 | 補充驗證 | 最終判定 |
|---|---|---|---|---|
| R10-01 | P0 | ✅ | ✅ | **結案** |
| R10-02 | P1 | ✅ | ❌ 恢復初期仍可輸出 | **部分閉合** |
| R10 §6.3 | 提醒項 | ✅ | ✅ 正式產物逐位元組一致 | **結案** |

## 審查檔案索引

以下行號均取自目前工作區的實際檔案。

| 簡稱 | 檔案 |
|---|---|
| Routed | [RoutedFeatureEvent.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/routing/RoutedFeatureEvent.java) |
| Digest | [FeatureDefinitionFingerprint.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/control/FeatureDefinitionFingerprint.java) |
| Fanout | [DynamicDimensionFanoutFunction.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicDimensionFanoutFunction.java) |
| Compute | [DynamicFeatureComputeFunction.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java) |
| Script | [FeatureScriptManager.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/script/FeatureScriptManager.java) |
| Poller | [HttpMetadataPoller.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/control/HttpMetadataPoller.java) |
| Source | [HttpMetadataPollingSource.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/source/HttpMetadataPollingSource.java) |
| Control | [ControlBroadcastEvent.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/control/ControlBroadcastEvent.java) |
| Job | [BdpDynamicFeatureJob.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/BdpDynamicFeatureJob.java) |
| Test | [V2CutoverSecurityAndRoutingMiniClusterTest.java](./flink-dynamic-runtime/src/test/java/com/bdp/flink/V2CutoverSecurityAndRoutingMiniClusterTest.java) |
| XML | [目標 Surefire XML](./flink-dynamic-runtime/target/surefire-reports/TEST-com.bdp.flink.V2CutoverSecurityAndRoutingMiniClusterTest.xml) |

---

# 二、R10-01 — 同版本腳本替換造成錯誤聚合 ONLINE

## ✅ 結案通過

第十輪的原始反例已修正。新世代資料先到時，Compute 會確認對應的特徵定義，且新世代時間桶已與舊腳本隔離。

## 2.1 實作核對

| 檔案 | 行號 | 核對內容 | 判定 |
|---|---|---|---|
| Routed | 19–23、62–67 | 攜帶 `activationEpoch`、`definitionDigest` 及獨立模式定義 | ✅ |
| Digest | 17–27 | 固定欄位順序，包含完整 Groovy 腳本文字、維度及計算配置 | ✅ |
| Poller | 154–169 | 以定義摘要辨認同版本替換並推進世代 | ✅ |
| Fanout | 146–160 | 以定義摘要判定是否需要重新激活 | ✅ |
| Fanout | 171–175 | 資料與完整性標記攜帶世代及摘要 | ✅ |
| Fanout | 333–349、420–429 | 新定義激活後重播歷史資料 | ✅ |
| Compute | 893–919 | Keyed State 簽章涵蓋摘要，限制舊格式遷移 | ✅ |
| Compute | 956–970 | 失效舊世代完成證明、待送 ACK 及覆蓋資訊 | ✅ |
| Compute | 1011–1038 | 定義變更重新載入腳本及建立世代 | ✅ |
| Compute | 1250–1263 | 世代不一致時清理舊桶及累計狀態 | ✅ |
| Compute | 1304–1353 | 資料先到時確認精確定義及資料源授權 | ✅ |
| Compute | 1372–1381 | 比對特徵 ID、版本及定義摘要 | ✅ |
| Compute | 1539–1548、584–592 | 保存及恢復資料領先控制的定義 | ✅ |
| Script | 64–89 | 相同版本但腳本不同時重新編譯及卸載舊腳本 | ✅ |

### 定義摘要

[FeatureDefinitionFingerprint.java 第 17–24 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/control/FeatureDefinitionFingerprint.java#L17) 已將以下項目納入摘要。

- 特徵版本、切版時間。
- 來源資料源、來源表、輸出資料源。
- 視窗類型、指標類型、視窗大小。
- 維度順序及 Lookup 資料源。
- 完整 Groovy 腳本文字。

[Compute 第 907–912 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java#L907) 建立的正常世代簽章格式為：

```text
version/cutoffTs/epoch/definitionDigest
```

舊格式遷移資格也已綁定原始定義摘要，避免新腳本繼承不相容的時間桶。

## 2.2 指定雙向交錯測試

`sameVersionScriptReplacement()` 位於 Test 第 **1275–1315 行**。

| 執行模式 | 到達順序 | XML 行號 | 結果 |
|---|---|---:|---|
| HTTP | 新世代資料先到 | 4639 | ✅ |
| HTTP | 控制廣播先到 | 4776 | ✅ |
| Standalone | 新世代資料先到 | 4913 | ✅ |
| Standalone | 控制廣播先到 | 5086 | ✅ |

測試內容已確認：

| 驗證條件 | Test 行號 | 結果 |
|---|---|---|
| 舊腳本對大於 50 的金額加倍 | 1280–1284 | ✅ |
| 舊腳本原始結果為 205 | 1291–1293 | ✅ |
| 同版本替換後世代為 2 | 1297–1302 | ✅ |
| 控制與資料雙向交錯 | 1303–1311 | ✅ |
| HTTP 路由不附帶內嵌定義 | 1306–1309 | ✅ |
| 重播結果精確為 100、105 | 1634–1638 | ✅ |
| CP8 維持 WARMING_UP | 1601–1604、1643 | ✅ |
| CP9 雙子任務 ONLINE | 1591–1608、1646 | ✅ |
| 再次恢復後 U1 精確為 105 | 1647–1648 | ✅ |
| 明確驗證唯一輸出及數值相等 | 1818–1823 | ✅ |

## 2.3 本輪獨立補充驗證

除既有 Surefire 報告外，本輪亦直接使用現有正式編譯類別，搭配記憶體 RuntimeContext、Operator State、Keyed State、廣播狀態及控制面回應替身執行補測。

| 驗證階段 | 控制先到 | 新世代資料先到 |
|---|---:|---:|
| 舊腳本 U1 | 205 | 205 |
| 新腳本重播第一筆 | 100 | 100 |
| 新腳本重播第二筆 | 105 | 105 |
| CP8 | WARMING_UP | WARMING_UP |
| CP9 | ONLINE | ONLINE |
| CP9 世代 | 2 | 2 |
| CP9 後讀取 U1 | 105 | 105 |
| 再次恢復 ACK | ONLINE／CP9 | ONLINE／CP9 |
| 再次恢復 U1 | 105 | 105 |

兩種順序均實際觀察到：

```text
Unloaded previous script version for featureId=12 (sum v1 -> v1)
```

未再出現第十輪的 `205 ONLINE` 原始反例。

## 2.4 定義不符及授權不足

| 測試 | Test 行號 | XML 行號 | 結果 |
|---|---|---:|---|
| `aheadDefinitionMustBeConfirmedAndAuthorizedByHttp` | 1318–1345 | 682 | ✅ |
| `definitionChangeAtIdenticalEpochCannotReuseBuckets` | 1347–1373 | 2876 | ✅ |
| `checkpointWhileDataIsAheadKeepsBothEpochsAndRevokesInFlightProof` | 1010–1062 | 63、93 | ✅ |

本輪另行實測兩項拒絕情境。

| 情境 | 實際結果 |
|---|---|
| 控制面仍為舊定義 | `ROUTED_FEATURE_DEFINITION_NOT_READY` |
| 新定義存在但缺少 Sink 授權 | `ROUTED_FEATURE_DEFINITION_NOT_READY` |
| 拒絕後特徵輸出 | 0 |
| 拒絕後有效世代 | 1 |

**R10-01 原 P0 正式結案。**

---

# 三、R10-02 — 舊版 Poller split 恢復後辨認真實移除

## 🟠 指定回歸通過，仍有一項 P1

## 3.1 已完成的修正

| 檔案 | 行號 | 核對內容 | 結果 |
|---|---|---|---|
| Source | 107–115 | 新建 split 使用空白 Snapshot | ✅ |
| Source | 149–153 | v1 split 解碼保留 `null` 恢復標記 | ✅ |
| Source | 287–303 | 保存及恢復 Poller 狀態 | ✅ |
| Poller | 65–85 | 首次成功協調前保留遷移義務 | ✅ |
| Poller | 186–189 | 首輪送出 `FEATURE_RECONCILE` | ✅ |
| Control | 156、201–212 | 全量活動特徵集合及事件建構 | ✅ |
| Fanout | 163–167、432–441 | 移除缺席路由及待重播項目 | ✅ |
| Compute | 1119–1138 | 清除活動定義並保留退休世代 | ✅ |
| Compute | 888–890 | 依本地高水位推進實際世代 | ✅ |
| Fanout／Compute | 恢復至首次協調期間 | 阻止已移除特徵繼續處理 | ❌ |

## 3.2 指定舊版聯合恢復回歸

`legacySplitReconcilesRemovalWhileDown()` 位於 Test 第 **1375–1438 行**，XML 第 **3296 行**，測試已通過。

| 驗證條件 | Test 行號 | 結果 |
|---|---|---|
| CP1 已存在特徵及歷史 100 | 1383–1387 | ✅ |
| 真正使用 v1 split 解碼 | 1388–1392 | ✅ |
| 首輪回應前再次 checkpoint 及恢復 | 1394–1399 | ✅ |
| 首輪送出空集合協調事件 | 1400–1404 | ✅ |
| Fanout／Compute 清除廣播定義 | 1405–1407 | ✅ |
| 清除激活簽章，世代高水位保留 1 | 1408–1411 | ✅ |
| 協調後缺席期間零路由 | 1413–1416 | ✅ |
| 協調後缺席期間零輸出 | 1417–1419 | ✅ |
| 重加時實際路由世代為 2 | 1423–1428、1666–1669 | ✅ |
| 重複控制不再重播 | 1429–1433 | ✅ |
| CP9 ONLINE、恢復後 U1＝105 | 1434、1634–1648 | ✅ |

### 世代核對

此處有一項值得明確區分的實作細節。

| 位置 | 重加世代 |
|---|---:|
| v1 遷移後 Poller 原始 UPSERT | 1 |
| Fanout 實際路由 | 2 |
| Compute 有效世代 | 2 |
| Compute 廣播世代 | 2 |

Test 第 1425 行明確斷言 Poller 原始事件為 `1L`。算子依保存的退休世代高水位計算出 `2L`。

本輪補測亦取得：

```text
firstPoll=[DATASOURCE_UPSERT, FEATURE_RECONCILE]
active=[]
routed=[]
output=[]
poller epoch=[1]
replay=[100.00000000, 105.00000000]
CP8=WARMING_UP
CP9=ONLINE
effectiveEpoch={12=2}
restoredAck=ONLINE/9
restoredU1=105.00000000
```

指定的協調完成後移除、重加及單次重播行為均已正確。

---

# 四、本輪殘留缺陷

## 🟠 R11-01（P1）首次全量協調抵達前，已移除特徵仍可繼續輸出

**關聯 R10-02，已實際重現。**

### 4.1 發生條件

1. Checkpoint 已包含特徵 12 的活動路由及 U1 歷史金額 100。
2. 停機期間控制面已移除此特徵。
3. 原始 Sink 資料源仍然有效。
4. 使用舊版 v1 Poller split 聯合恢復算子。
5. 首輪 Poller 已取得空白活動集合。
6. Kafka 資料在 `FEATURE_RECONCILE` 被兩個算子處理前抵達。

### 4.2 實作原因

**① Fanout 恢復後立即啟用 checkpoint 路由。**

[Fanout 第 216–233 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicDimensionFanoutFunction.java#L216)：

```java
if (!restored || config == null) {
    for (FeatureMetadataDto feature : snapshot.getFeatures()) {
        if (options.acceptsSource(feature))
            routes.put(feature.getId(), feature);
    }
}
if (restored) routes.putAll(restoredBroadcastFeatures);
```

隨後第 253–293 行及 352–373 行即可處理輸入事件，尚無等待首次全量協調完成的條件。

**② Compute 恢復後立即載入舊定義。**

[Compute 第 844–863 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java#L844) 會從 checkpoint 還原原有特徵。

第 874–877 行的 `authorized()` 核對 Sink 與 Lookup 資料源。當上述資料源仍然存在時，已移除的特徵仍可通過這項檢查。

第 1041–1060 行的 `reportReadiness()` 也可能依舊 checkpoint 完成證明重送 `ONLINE`。

**③ Source 同一批次送出控制事件，無法保證下游先處理協調事件。**

[Source 第 274–279 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/source/HttpMetadataPollingSource.java#L274) 已將完整差異批次在同一 mailbox 回合送出。

但[正式拓撲 Job 第 203–243 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/BdpDynamicFeatureJob.java#L203) 的 Kafka 資料流與 HTTP 控制流仍為獨立輸入，Fanout 及 Compute 亦分別接收控制廣播。

因此，Poller 完成首輪輪詢與下游完成首次協調之間仍存在可處理資料的時間區間。

### 4.3 本輪實際補充重現

使用正式編譯的 Fanout、Compute、Poller、v1 Split Serializer、Groovy 腳本及記憶體 Flink 狀態替身。

| 驗證項目 | 協調先到 | 資料先於協調到達 |
|---|---:|---:|
| 控制面活動特徵數 | 0 | 0 |
| 首輪 Poller 已取得空集合 | 是 | 是 |
| 已移除特徵路由 | 0 | **epoch 1** |
| 缺席期間輸入金額 | 5 | 5 |
| 特徵輸出 | 無 | **U1＝105** |
| 協調完成後後續輸出 | 無 | 無 |

另外，使用已經取得 `ONLINE` 的 CP9 恢復，再次重現如下。

```text
CP9 = ONLINE
feature count = 0
restored ack = [[12, ONLINE, 9]]

firstPoll = [DATASOURCE_UPSERT, FEATURE_RECONCILE]
active = []

delayed FEATURE_RECONCILE
routed = [1]
output = [105.00000000]

after reconcile
routed = []
output = []
```

此處 `105` 的數值本身符合舊腳本聚合結果，但該特徵已遭移除，預期結果應為**零路由、零特徵輸出**。

補測亦確認恢復過程可以重送舊的 `ONLINE` ACK。未向外部服務提交 ACK，亦未寫入實際儲存系統。

### 4.4 現有測試覆蓋缺口

Test 第 1404 行：

```java
job.broadcast(controls, 0);
```

直到第 1414 行才送入缺席期間的金額 5。

而 `job.broadcast()` 第 1612–1615 行依序執行：

```java
control(controls);
deliver(fanoutControl(controls, expectedReplays));
```

因此既有測試固定先完成 Compute 與 Fanout 的全部控制處理，尚未覆蓋首次協調完成前的資料交錯。

### 4.5 結案要求

建議下一輪至少補齊以下四項。

1. 對需要首次全量協調的恢復情境建立明確的就緒條件，避免舊路由在確認前繼續對外產生結果。
2. 協調完成前不得發布已移除特徵的舊 `ONLINE` 證明。
3. 保留可供後續合法重加使用的歷史資料，避免因暫緩處理導致重播缺損。
4. 新增以下交錯回歸，並保留本輪已通過的測試。

| 補充回歸情境 | 預期結果 |
|---|---|
| 首輪 Polling 前資料先到 | 已移除特徵零輸出 |
| 首輪 Polling 完成，協調廣播尚未抵達 | 零路由、零輸出 |
| Fanout 已協調、Compute 尚未協調 | 不發布已移除特徵的 ONLINE |
| 原 checkpoint 已 ONLINE，恢復時特徵不存在 | 不重送舊 ONLINE |
| 協調完成後重新加入 | epoch 2、單次重播、U1＝105 |
| CP9 完成及再次恢復 | ONLINE、U1＝105 |

本項沿用第十輪同類問題的 **P1** 定級，合併計為一項缺陷。

---

# 五、全模組 Surefire 測試報告核對

## 5.1 Java 測試統計

已逐份解析八個模組的 `target/surefire-reports/TEST-*.xml`，交叉核對 XML 宣告數量與實際 `testcase`、`failure`、`error`、`skipped` 節點。

| Maven 模組 | 報告 | 測試 | 通過 | 失敗 | 錯誤 | 跳過 |
|---|---:|---:|---:|---:|---:|---:|
| platform-common | 6 | 21 | 21 | 0 | 0 | 0 |
| platform-cluster | 4 | 25 | 25 | 0 | 0 | 0 |
| platform-datasource | 1 | 9 | 9 | 0 | 0 | 0 |
| platform-job-ops | 5 | 52 | 52 | 0 | 0 | 0 |
| platform-feature-center | 8 | 70 | 70 | 0 | 0 | 0 |
| platform-data-explorer | 4 | 23 | 23 | 0 | 0 | 0 |
| platform-server | 10 | 23 | 22 | 0 | 0 | 1 |
| flink-dynamic-runtime | 9 | 81 | 81 | 0 | 0 | 0 |
| **合計** | **47** | **304** | **303** | **0** | **0** | **1** |

XML 統計與實際測試節點一致。

唯一跳過項目為：

[ComputeJobAndComponentOpsLiveTest XML 第 405–406 行](./platform-server/target/surefire-reports/TEST-com.bdp.server.ComputeJobAndComponentOpsLiveTest.xml#L405)

```text
launchesMultiSourceFlinkJobAgainstLiveFlinkRestApi
Assumption failed: Live service unavailable on 127.0.0.1:8080
```

屬 Wave 5 活體驗收範圍，不計入本輪缺陷。

## 5.2 與第十輪比較

| 指標 | 第十輪 | 第十一輪 | 差異 |
|---|---:|---:|---:|
| Surefire XML | 47 | 47 | 0 |
| Java 測試 | 295 | 304 | +9 |
| Java 通過 | 294 | 303 | +9 |
| Java 失敗 | 0 | 0 | 0 |
| Java 錯誤 | 0 | 0 | 0 |
| Java 跳過 | 1 | 1 | 0 |
| Flink 測試 | 72 | 81 | +9 |
| 目標 MiniCluster 測試 | 46 | 55 | +9 |
| 殘留 P0 | 1 | 0 | −1 |
| 殘留 P1 | 1 | 1 | 0 |

## 5.3 報告時效性

- 八模組報告時間為 **2026-12-25 01:39:08～03:52:47**。
- 各模組報告均晚於其最新 Java 原始碼修改時間。
- Flink 最新 Java 原始碼時間為 03:51:27。
- 目標測試 XML 時間為 03:52:47。
- 目標測試 class 時間為 03:52:49。

部分模組在測試報告產生後另有重新編譯及打包。因此本輪 Surefire 統計代表現存測試報告結果，未將其宣稱為全部最終 JAR 的重新執行結果。

---

# 六、全模組 JAR 打包時效性

## ✅ 第十輪 §6.3 正式產物提醒項結案

模組範圍依據[根目錄 pom.xml 第 15–22 行](./pom.xml#L15)。

本輪直接讀取 JAR 壓縮檔內容，逐一比對 `target/classes` 的 class 位元組，並確認原始碼與編譯產物時效性。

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
| flink-dynamic-runtime | 03:53:57 | 113／113 | ✅ |
| **合計** | | **504／504** | **100%** |

另外已確認：

- 正式 Java 原始檔找不到對應 class 的數量為 0。
- class 早於對應原始碼的數量為 0。
- 未發現多餘的專案 class。
- Feature Center 的 123 個編譯輸出檔案全部一致。
- Server 的 27 個編譯輸出檔案全部一致。
- `src/main/resources` 與相應編譯資源內容一致。

## 6.2 Server 內嵌依賴

依照 [platform-server/pom.xml 第 78–92 行](./platform-server/pom.xml#L78) 的 Spring Boot repackage 配置，進一步解讀正式 Server JAR 的 `BOOT-INF/lib`。

| 內嵌依賴 | class 一致數 | 內嵌 JAR 與模組 JAR 完整位元組 |
|---|---:|---|
| platform-common | 61／61 | ✅ |
| platform-cluster | 63／63 | ✅ |
| platform-datasource | 16／16 | ✅ |
| platform-job-ops | 52／52 | ✅ |
| platform-feature-center | 121／121 | ✅ |
| platform-data-explorer | 72／72 | ✅ |

第十輪指出的兩項差異均已消除。

| 第十輪問題 | 第十一輪結果 |
|---|---|
| Feature Center 有 21 個 class 缺失或不同 | ✅ 121／121 |
| Server 內嵌 Common 缺少 `BaselineNamespace.class` | ✅ 已存在且一致 |

## 6.3 Flink 打包產物

依據 [flink-dynamic-runtime/pom.xml 第 121–132 行](./flink-dynamic-runtime/pom.xml#L121) 的 Maven Shade 配置。

| JAR | Flink class | Common class | 結果 |
|---|---:|---:|---|
| `flink-dynamic-runtime-1.0.0-SNAPSHOT.jar` | 113／113 | 61／61 | ✅ |
| `flink-dynamic-runtime-1.0.0-SNAPSHOT-shaded.jar` | 113／113 | 61／61 | ✅ |
| `original-flink-dynamic-runtime-1.0.0-SNAPSHOT.jar` | 113／113 | 61／61 | ✅ |

新增的 `FeatureDefinitionFingerprint.class` 已包含於正式產物。

## 6.4 額外發現的歷史產物

工作區仍保留兩個 12 月 23 日的 AI Profile JAR。

| 歷史產物 | Server class | 內嵌 Common | 內嵌 Feature Center |
|---|---:|---:|---:|
| `platform-server-ai-live.jar` | 5／6 | 25／61 | 35／121 |
| `platform-server-ai-sandbox.jar` | 5／6 | 25／61 | 27／121 |

兩者屬 [platform-server/pom.xml 第 94–107 行](./platform-server/pom.xml#L94) 的獨立建置 Profile。

其中 [start_ai_sandbox.ps1 第 14、40 行](./scripts/start_ai_sandbox.ps1#L14) 仍會使用 Sandbox JAR。

本輪依第十輪 §6.3 的正式 Maven 模組交付範圍判定通過，將這兩個歷史 Profile 產物列為提醒，不計入 P2。若後續驗收使用 AI Profile，須先重新打包相應產物。

---

# 七、前端及 Python 測試核對

## 7.1 前端

使用 Node.js v24.21.0 的唯讀檔案權限模式實際重跑。

測試檔案為 [review-contracts.test.mjs](./platform-ui/tests/review-contracts.test.mjs)。

| 核對項目 | 結果 |
|---|---|
| 前端契約測試 | ✅ 12／12 |
| 作業提交參數契約 | ✅ |
| Application 模式設定 | ✅ |
| 環境失效及舊請求取消 | ✅ |
| 回補結果及重試狀態 | ✅ |
| React RUNNING 狀態渲染 | ✅ |
| 失敗重試及錯誤傳遞 | ✅ |
| TypeScript `--noEmit --incremental false` | ✅ 退出碼 0 |

未執行會重寫 `dist` 的 Vite 建置。

## 7.2 Python

使用 `python -B` 實際重跑五項可純唯讀執行的原始單元測試。

| 測試 | 結果 |
|---|---|
| 禁止硬編碼 Windows MySQL 路徑 | ✅ |
| Digest Golden Vectors | ✅ |
| POSIX 程序群組清理模擬 | ✅ |
| 程序群組仍存活時正確回報逾時 | ✅ |
| Dev Mode 未明確允許明文時拒絕啟動 | ✅ |

另使用記憶體替身執行原始版本契約的斷言。

| 契約 | 原始碼證據 | 結果 |
|---|---|---|
| 權威版本覆蓋、缺省補值及保留明確差異 | [Runner 第 284–287、338–345 行](./offline-backfill-runner/backfill_runner.py#L284) | ✅ |
| 拒絕零、負數、布林、字串、浮點及 null | [Worker 第 559–580 行](./offline-backfill-runner/worker_server.py#L559) | ✅ |

相應契約測試位於 [test_worker_server.py 第 557–590 行](./offline-backfill-runner/test_worker_server.py#L557)。

共計 **5 項原始單元測試通過、2 項記憶體契約通過**。未執行需要建立暫存檔的完整 mTLS 傳輸測試。

---

# 八、最終簽核

| 簽核項目 | 最終結果 | 阻擋 Wave 4 |
|---|---|---|
| 同版本腳本替換、控制先到 | ✅ U1＝105 | 否 |
| 同版本腳本替換、新世代資料先到 | ✅ U1＝105 | 否 |
| CP9 及再次恢復 | ✅ ONLINE、U1＝105 | 否 |
| 定義不符及授權不足 | ✅ 明確拒絕 | 否 |
| Keyed State 定義摘要隔離 | ✅ | 否 |
| v1 split 全量協調 | ✅ | 否 |
| 協調完成後缺席期間零輸出 | ✅ | 否 |
| 重加 epoch 2、單次重播 | ✅ | 否 |
| **首次協調抵達前的缺席資料處理** | **❌ 仍輸出 U1＝105** | **是** |
| **已移除特徵的恢復就緒證明** | **❌ 仍可重送 ONLINE** | **是** |
| 八模組正式 JAR 時效性 | ✅ 504／504 | 否 |
| Server 內嵌模組一致性 | ✅ 6／6 | 否 |
| 前端及 Python 唯讀回歸 | ✅ | 否 |

## 🔴 `NEEDS FIX`

**殘留 P0＝0、P1＝1、P2＝0。**

第十輪最嚴重的腳本替換缺陷已徹底閉合，正式打包產物亦已同步。剩餘阻擋項集中於 `R10-02` 的恢復初期協調時序。

建議完成 `R11-01` 後進行第十二輪針對性複審，再決定是否核發 `READY FOR WAVE 4`。

**驗證限制：** Java 全模組統計源自既有 Surefire XML，未重新執行 Maven。補充驗證使用正式編譯類別、單子任務記憶體狀態替身及控制面回應替身，未使用真實歷史 checkpoint 二進位檔或活體叢集。既有雙子任務測試證據來自上述 Surefire 報告。

**本輪全程純唯讀，未修改任何專案檔案、未建立審查報告檔案、未變更 OpenSpec 任務狀態。**