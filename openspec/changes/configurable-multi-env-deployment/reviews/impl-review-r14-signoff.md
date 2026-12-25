# 🟢 READY FOR WAVE 4

**OpenSpec v2.6 第十四輪實作複審 — Wave 1～3 最終簽核通過。**

第十三輪兩項阻擋性缺陷均已閉合。指定的 `C1～C5`、`D1～D5` 全部通過，正式 JAR 補充交錯驗證亦通過。本輪審查範圍內未發現新增回歸缺陷。

| 優先級 | 第十三輪殘留 | 本輪結案 | 本輪殘留 |
|---|---:|---:|---:|
| 🔴 P0 | 1 | 1 | **0** |
| 🟠 P1 | 1 | 1 | **0** |
| 🟡 P2 | 0 | 0 | **0** |
| **合計** | **2** | **2** | **0** |

| 審查指標 | 結果 |
|---|---:|
| R13-01 指定回歸 | ✅ 5／5 |
| R13-02 指定回歸 | ✅ 5／5 |
| 本輪新增 Flink 測試 | ✅ 10／10 |
| 目標 MiniCluster 測試類別 | ✅ 82／82 |
| Flink 模組測試 | ✅ 108／108 |
| 全模組 Surefire | ✅ 330／331 |
| Java 失敗／錯誤／跳過 | 0／0／1 |
| 全模組正式 JAR class 一致性 | ✅ 504／504 |
| Server 內嵌模組 JAR | ✅ 6／6 |
| 正式 JAR 補充交錯驗證 | ✅ 6／6 |
| Aligned checkpoint barrier 排序驗證 | ✅ 6／6 |
| 前端契約測試 | ✅ 12／12 |
| TypeScript 唯讀型別檢查 | ✅ 通過 |
| Python 原始單元測試 | ✅ 5／5 |
| Python 記憶體版本契約 | ✅ 2／2 |
| 專案檔案修改 | **0** |

審查基準為[第十三輪報告 §7 第 547–564 行](./openspec/changes/configurable-multi-env-deployment/reviews/impl-review-r13-full.md#L547)及[切版重建規格第 25–29 行](./openspec/changes/configurable-multi-env-deployment/specs/cluster-aware-modules/spec.md#L25)。

已依指定範圍排除 Wave 4、Wave 5 與 Target Environment Follow-up。

---

# 一、逐項結案核對

## 1.1 實際檔案索引

以下行號均來自本輪工作區。

| 簡稱 | 檔案 |
|---|---|
| Compute | [DynamicFeatureComputeFunction.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java) |
| Fanout | [DynamicDimensionFanoutFunction.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicDimensionFanoutFunction.java) |
| Script | [FeatureScriptManager.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/script/FeatureScriptManager.java) |
| Poller | [HttpMetadataPoller.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/control/HttpMetadataPoller.java) |
| Source | [HttpMetadataPollingSource.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/source/HttpMetadataPollingSource.java) |
| Job | [BdpDynamicFeatureJob.java](./flink-dynamic-runtime/src/main/java/com/bdp/flink/BdpDynamicFeatureJob.java) |
| Test | [V2CutoverSecurityAndRoutingMiniClusterTest.java](./flink-dynamic-runtime/src/test/java/com/bdp/flink/V2CutoverSecurityAndRoutingMiniClusterTest.java) |
| XML | [目標 Surefire XML](./flink-dynamic-runtime/target/surefire-reports/TEST-com.bdp.flink.V2CutoverSecurityAndRoutingMiniClusterTest.xml) |

## 1.2 R13-01（原 P0）隔離期間腳本熔斷

### ✅ 已閉合，C1～C5 全部通過

| 編號 | 必要回歸 | 實作行號 | 測試證據 | 判定 |
|---|---|---|---|---|
| C1 | 隔離期間連續腳本錯誤觸發熔斷 | Script 200–214；Compute 842–846、947–954、1667 | Test 1834–1850；XML 3131 | ✅ 失敗簽章持久化 |
| C2 | 熔斷後合法 U1 金額 5 抵達 | Compute 936–945、1037–1045、1431–1436、1621–1629 | Test 1835–1850；XML 3131 | ✅ 禁止缺損世代取得證明 |
| C3 | CP2 及再次恢復 | Compute 585–599、634–639、892–916、1092–1117 | Test 1852–1863；XML 3131 | ✅ 恢復後維持失敗 |
| C4 | 原活動集合確認及 CP8、CP9 | Compute 1128–1142、1624–1649、1693–1705 | Test 1860–1900；XML 3131 | ✅ 舊世代不可 ONLINE，修復後重建至 105 |
| C5 | 原 CP9 ONLINE，隔離熔斷後直接確認 | Compute 947–957、1037–1045、1096–1099、1137–1142 | Test 1964–2002；XML 3926、3954、3982、4010 | ✅ 未重送 ONLINE／9 |

### ① 熔斷已納入可恢復的世代狀態

[Compute 第 947–954 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java#L947)：

```java
private void onScriptFailure(FeatureMetadataDto meta) {
    long id = meta.getId();
    String signature = activeSignatureByFeature.get(id);
    if (signature != null)
        circuitBrokenSignatureByFeature.put(id, signature);
    revokeReadiness(id);

    if (!heldQuarantinedOutputs.containsKey(id))
        reportScriptFailure(meta);
}
```

失敗監聽器先保存目前世代的完整簽章，再撤銷就緒資格。隔離期間暫緩對外 ACK，失敗資訊仍會保留。

| 核對項目 | Compute 行號 | 結果 |
|---|---|---|
| Checkpoint DTO 新增熔斷簽章 | 301、318–319 | ✅ |
| 執行期熔斷簽章容器 | 490、1908 | ✅ |
| Script 失敗監聽器接線 | 842–846 | ✅ |
| 熔斷簽章綁定目前世代 | 947–954 | ✅ |
| Checkpoint 寫入失敗資訊 | 1665–1669 | ✅ |
| 恢復後重新判定失敗 | 941–945 | ✅ |
| 同定義 UPSERT 不得解除熔斷 | 1096–1099 | ✅ |
| 真正替換或退休才清除失敗簽章 | 1028–1035、1099–1103 | ✅ |

### ② 舊 CP9 證明及在途證明均已撤銷

[Compute 第 1037–1045 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java#L1037) 的 `revokeReadiness()` 已完整處理下列狀態。

| 狀態 | 處理方式 | 結果 |
|---|---|---|
| `onlineAckDelivered` | 重設為 false | ✅ |
| `completedFeatures` | 移除該特徵已完成證明 | ✅ |
| `hotFeatures` | 移除舊覆蓋資訊 | ✅ |
| `checkpointParticipants` | 撤銷所有在途 checkpoint 參與資格 | ✅ |
| `pendingAcks` | 清除非 FAILED 的待重試 ACK | ✅ |
| 隔離輸出 | 清空缺損世代待發布結果 | ✅ |
| 隔離標記 | 保留至控制流確認 | ✅ |

另外，[Compute 第 936–945 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java#L936) 已將持久化熔斷狀態納入 `isActive()`。

因此，即使恢復時建立新的 Script Manager，舊世代仍無法重新參與完整性證明。

### ③ UnionListState 與平行度變更

[Compute 第 585–599 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java#L585) 採兩階段合併。

1. 先合併各舊 subtask 的世代游標，決定有效世代。
2. 再合併與有效世代簽章一致的熔斷資訊。
3. 完成本地證明恢復後，重新撤銷失敗世代的就緒資格。

這能避免單一舊 owner 的失敗在重新分配後消失，也避免已退休世代的失敗污染新世代。

實際測試為 [Test 第 1908–1959 行](./flink-dynamic-runtime/src/test/java/com/bdp/flink/V2CutoverSecurityAndRoutingMiniClusterTest.java#L1908)，[XML 第 6679 行](./flink-dynamic-runtime/target/surefire-reports/TEST-com.bdp.flink.V2CutoverSecurityAndRoutingMiniClusterTest.xml#L6679)。

| 驗證階段 | 結果 |
|---|---|
| 初始平行度 2 | 僅持有異常資料的 owner 熔斷 |
| 已建立證明後、完成通知前熔斷 | 在途證明成功撤銷 |
| 縮容 2 → 1 | 保留失敗簽章 |
| HTTP 缺席下再次 checkpoint | 無 ACK |
| 擴容 1 → 2 | 兩個新 subtask 均保留失敗 |
| 控制流確認特徵存在 | 兩個 subtask 分別補送 FAILED |
| 錯誤 ONLINE | **0** |

**平行度變更契約通過。**

### ④ 合法事件漏算與可信重建

本輪修正採用第十三輪允許的「維持不可 ONLINE，直到可信重建」策略。

熔斷後抵達的合法金額 5，在缺損世代不會直接補算進舊桶。該世代會持續被阻止取得完整性證明，待修復腳本並重新播放 Fanout 歷史資料後恢復。

[Test 第 1881–1900 行](./flink-dynamic-runtime/src/test/java/com/bdp/flink/V2CutoverSecurityAndRoutingMiniClusterTest.java#L1881) 已驗證完整修復流程。

| 階段 | 實際結果 |
|---|---|
| CP1 原始 U1 | 100 |
| 隔離期間三次 filter 異常 | 熔斷 |
| 熔斷後合法金額 5 | 缺損世代禁止發布 |
| CP2 | 保存熔斷簽章 |
| CP2 恢復及控制確認 | FAILED |
| CP8、CP9 | 無 ONLINE 證明 |
| CP9 再次恢復 | FAILED |
| 修復 filter、啟用 epoch 2 | 清理失敗世代 |
| 重播實際 Fanout 歷史 | **U1＝105** |
| CP10 完成 | **ONLINE／10** |

**已排除第十三輪「U1＝100 仍取得 ONLINE」的原始反例。**

---

## 1.3 R13-02（原 P1）資料世代領先廣播時再次恢復

### ✅ 已閉合，D1～D5 全部通過

| 編號 | 必要回歸 | 實作行號 | 測試證據 | 判定 |
|---|---|---|---|---|
| D1 | epoch 2 先行、廣播 epoch 1，完成 CP10 | Compute 664–675、1003–1012、1665–1677 | Test 2057–2072；XML 6918、7102、7253、7404 | ✅ 保存 2／1 |
| D2 | HTTP 缺席恢復後收到空集合協調 | Compute 1217–1225、1229–1241 | Test 2073–2081；XML 7102 | ✅ 僅退休 epoch 1 |
| D3 | 同定義 UPSERT | Compute 960–963、1256–1273；Fanout 169–176 | Test 2083–2091、2469–2472、2544–2548；XML 7102 | ✅ 收斂至 2／2 |
| D4 | 後續 epoch 2 合法資料及 CP11 | Compute 1285–1298、1624–1649、1693–1705 | Test 2093–2101、2474–2479、919–925；XML 7102、7404 | ✅ 輸出 6、ONLINE／11 |
| D5 | 顯式 FEATURE_REMOVE | Compute 1213–1215、1229–1241 | Test 2046–2055、2079–2112；XML 7253、7404 | ✅ 世代關係正確 |

### ① 退休游標已正確分離

[Compute 第 1229–1241 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java#L1229)：

```java
long target = controlEpoch > 0
        ? controlEpoch
        : broadcastEpochByFeature.getOrDefault(id, 0L);

long retired = broadcastEpochByFeature.merge(
        id, target, Math::max);

retiredEpochs.merge(id, retired, Math::max);
effectiveEpochByFeature.merge(id, retired, Math::max);

if (!dataAhead(id)) deactivate(id);
```

原本因隔離標記而將退休水位提升至 `effectiveEpoch` 的邏輯已移除。

| 狀態轉移 | Effective | Broadcast | 結果 |
|---|---:|---:|---|
| CP9 原世代 | 1 | 1 | ONLINE／9 |
| epoch 2 資料先行 | 2 | 1 | 採用新世代 |
| CP10 保存 | 2 | 1 | 游標獨立 |
| HTTP 缺席恢復 | 2 | 1 | 維持隔離 |
| 延遲空集合協調或 REMOVE／1 | 2 | 1 | 保留 epoch 2 |
| 同定義 UPSERT | 2 | 2 | 正確收斂 |
| 重複 UPSERT | 2 | 2 | 不重複釋放 |
| U1 新增 1 | 2 | 2 | 輸出 6 |
| CP11 完成 | 2 | 2 | ONLINE／11 |
| 真正退休 epoch 2 | 2 | 2 | 清除活動簽章及證明 |

### ② 四組參數化回歸

[Test 第 2031–2117 行](./flink-dynamic-runtime/src/test/java/com/bdp/flink/V2CutoverSecurityAndRoutingMiniClusterTest.java#L2031) 實際涵蓋兩種退休控制與兩種 HTTP 恢復狀態。

| 退休控制 | CP10 恢復 HTTP | XML 行號 | U1 | CP11 | 結果 |
|---|---|---:|---:|---|---|
| FEATURE_RECONCILE [] | 有定義 | 6918 | 6 | ONLINE | ✅ |
| FEATURE_RECONCILE [] | 缺席 | 7102 | 6 | ONLINE | ✅ |
| FEATURE_REMOVE／1 | 有定義 | 7253 | 6 | ONLINE | ✅ |
| FEATURE_REMOVE／1 | 缺席 | 7404 | 6 | ONLINE | ✅ |

測試同時驗證真正退休 epoch 2 時，仍能正常撤銷該世代，避免修正造成無法退休的反向回歸。

**未再出現 Compute 誤跳 epoch 3。**

---

# 二、正式 Flink JAR 獨立補充驗證

本輪額外直接載入正式交付產物：

`flink-dynamic-runtime/target/flink-dynamic-runtime-1.0.0-SNAPSHOT.jar`

已由 JVM 的 `CodeSource` 確認 Compute 類別實際來自此正式 JAR。

使用記憶體 Flink 狀態替身、控制面快照替身、正式 Groovy 腳本管理器及 ACK 收集器，補測下列六組交錯。

| 編號 | 補充驗證 | 結果 |
|---|---|---|
| E1 | CP9 ONLINE → 隔離熔斷 → CP10 → 恢復 → FAILED 首送 503 | ✅ 補送成功 |
| E2 | CP9 ONLINE → 隔離熔斷 → 直接確認 → FAILED 首送 503 | ✅ 補送成功 |
| E3 | CP10 2／1 → HTTP 缺席 → 空集合退休 → 重複 UPSERT | ✅ 6、ONLINE／11 |
| E4 | CP10 2／1 → HTTP 缺席 → REMOVE／1 → 重複 UPSERT | ✅ 6、ONLINE／11 |
| E5 | epoch 2 領先期間熔斷 → 再次恢復 → 空集合退休 | ✅ 保留 epoch 2 FAILED |
| E6 | epoch 2 領先期間熔斷 → 再次恢復 → REMOVE／1 | ✅ 保留 epoch 2 FAILED |

## 2.1 FAILED ACK 首送失敗重試

[Compute 第 1852–1860 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java#L1852) 與[第 1708–1713 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/operator/DynamicFeatureComputeFunction.java#L1708) 已支援暫時性失敗後保留 ACK 並於 checkpoint 完成時重試。

正式 JAR 補測摘要：

```text
CP9     ONLINE / 9 / 3600000
Trip    circuitBroken = true
CP10    broken = [12], proofs = []
Confirm FAILED / null / false → 503
CP11    FAILED / null / false → 成功
CP12    無重複重試，proofs = []
Restore FAILED / null / false
CP13    proofs = [], outputs = []
```

無中間 checkpoint 的分支亦取得相同保護結果。

未觀察到舊 `ONLINE／9` 重送、失敗世代重新取得證明，或失敗 ACK 成功後持續無限重試。

## 2.2 熔斷與資料世代領先交叉驗證

這兩組額外案例同時疊加 R13-01 與 R13-02。

```text
CP9     effective=1 broadcast=1 ONLINE/9
CP10    effective=2 broadcast=1 output=5
Trip    epoch=2
CP11    effective=2 broadcast=1 broken=[12]
Restore
Retire  epoch=1
Upsert  epoch=2
CP12    effective=2 broadcast=2 broken=[12]
        proofs=[]
        FAILED / null / false
        outputs=[]
```

兩種退休控制均通過。

**證實舊世代退休不會連帶清除已先行採用之新世代熔斷狀態。**

---

# 三、正式雙輸入拓撲與 checkpoint barrier 可達性

第十三輪報告[第 564 行](./openspec/changes/configurable-multi-env-deployment/reviews/impl-review-r13-full.md#L564)要求進一步釐清 D 組時序可達性。

本輪已使用正式 JAR 的 `BdpDynamicFeatureJob.buildV2Topology()` 建立記憶體 StreamGraph，並呼叫正式 checkpoint 設定方法。

## 3.1 正式拓撲核對

依據 [Job 第 213–243 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/BdpDynamicFeatureJob.java#L213)，實際建立的圖如下。

```text
Kafka Source (2)
       │
       ▼
    Fanout (2) ◄──── Broadcast ──── Poller (1)
       │                                │
       │ HASH / keyBy                   │ Broadcast
       ▼                                │
    Compute (2) ◄───────────────────────┘
       │
       ▼
      Sink (2)
```

| 設定 | 實際讀取結果 |
|---|---|
| Checkpoint mode | EXACTLY_ONCE |
| Unaligned checkpoints | false |
| Poller 平行度 | 1 |
| Fanout 平行度 | 2 |
| Compute 平行度 | 2 |
| 每個 Compute 的資料輸入通道 | 2 |
| 每個 Compute 的控制輸入通道 | 1 |

預設設定見 [Job 第 91 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/BdpDynamicFeatureJob.java#L91)及[第 381–401 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/BdpDynamicFeatureJob.java#L381)。

## 3.2 Barrier 排序補測

直接使用目前依賴的 Flink 2.3.1 `SingleCheckpointBarrierHandler.aligned()`，對兩條資料通道與一條控制通道的全部六種 barrier 到達排列進行驗證。

| 排序檢查 | 結果 |
|---|---:|
| Barrier 到達排列 | 6／6 |
| 第一條通道抵達即觸發 checkpoint | 0 |
| 第二條通道抵達即觸發 checkpoint | 0 |
| 三條通道全部抵達後觸發 checkpoint | 6／6 |
| 重複觸發 checkpoint | 0 |

另確認 [Source 第 274–290 行](./flink-dynamic-runtime/src/main/java/com/bdp/flink/source/HttpMetadataPollingSource.java#L274) 在同一 mailbox turn 內送出完整控制批次，並保存 Poller 游標。

**架構判定：** 在本輪建立的預設 aligned `EXACTLY_ONCE` 拓撲、同一 Poller FIFO 廣播及正常 barrier 傳遞條件下，資料先於控制抵達可以發生。但由同一批次控制所引發的 epoch 2 資料已被 checkpoint 納入、其直接廣播控制仍停留於 epoch 1 的完整截面，受到 barrier 對齊約束。

D 組算子仍具備處理此防禦性恢復狀態的能力。

本項證據涵蓋正式 StreamGraph、真實 Flink barrier 處理器及算子測試。未啟動完整分散式叢集進行網路排程與故障注入，該部分保留於後續活體驗收。

---

# 四、全模組 Surefire 測試核對

已逐份解析八個 Maven 模組的 `TEST-*.xml`，交叉核對 XML 宣告與實際 `testcase`、`failure`、`error`、`skipped` 節點。

## 4.1 全模組統計

| Maven 模組 | 報告 | 測試 | 通過 | 失敗 | 錯誤 | 跳過 |
|---|---:|---:|---:|---:|---:|---:|
| platform-common | 6 | 21 | 21 | 0 | 0 | 0 |
| platform-cluster | 4 | 25 | 25 | 0 | 0 | 0 |
| platform-datasource | 1 | 9 | 9 | 0 | 0 | 0 |
| platform-job-ops | 5 | 52 | 52 | 0 | 0 | 0 |
| platform-feature-center | 8 | 70 | 70 | 0 | 0 | 0 |
| platform-data-explorer | 4 | 23 | 23 | 0 | 0 | 0 |
| platform-server | 10 | 23 | 22 | 0 | 0 | 1 |
| flink-dynamic-runtime | 9 | 108 | 108 | 0 | 0 | 0 |
| **合計** | **47** | **331** | **330** | **0** | **0** | **1** |

全部 XML 宣告與實際節點數量一致。

唯一跳過項目位於 [ComputeJobAndComponentOpsLiveTest XML 第 406 行](./platform-server/target/surefire-reports/TEST-com.bdp.server.ComputeJobAndComponentOpsLiveTest.xml#L406)。

```text
Assumption failed:
Live service unavailable on 127.0.0.1:8080
```

屬指定排除的 Wave 5 活體驗收範圍，不列入本輪缺陷。

## 4.2 第十三輪至第十四輪增量

| 指標 | 第十三輪 | 第十四輪 | 增量 |
|---|---:|---:|---:|
| Surefire XML | 47 | 47 | 0 |
| Java 測試 | 321 | 331 | +10 |
| Java 通過 | 320 | 330 | +10 |
| Java 失敗 | 0 | 0 | 0 |
| Java 錯誤 | 0 | 0 | 0 |
| Java 跳過 | 1 | 1 | 0 |
| Flink 測試 | 98 | 108 | +10 |
| 目標 MiniCluster 測試類別 | 72 | 82 | +10 |

## 4.3 本輪新增十項測試

| 測試方法 | 案例數 | Test 行號 | XML 行號 |
|---|---:|---|---|
| `quarantinedCircuitFailureSurvivesRestoreUntilRepairedReplay` | 1 | 1807–1905 | 3131 |
| `oneOwnersCircuitTripRevokesInFlightProofAndSurvivesRescaling` | 1 | 1908–1960 | 6679 |
| `circuitTripRevokesOnlineNineBeforeConfirmation` | 4 | 1964–2007 | 3926、3954、3982、4010 |
| `laggingRetirementPreservesDataAheadAcrossRestore` | 4 | 2031–2117 | 6918、7102、7253、7404 |
| **合計** | **10** | | **全部通過** |

目標 XML [第 2 行](./flink-dynamic-runtime/target/surefire-reports/TEST-com.bdp.flink.V2CutoverSecurityAndRoutingMiniClusterTest.xml#L2) 明確記錄 `tests="82"`、`errors="0"`、`failures="0"`、`skipped="0"`。

## 4.4 前輪重要回歸保留情形

| 既有回歸 | XML 行號 | 判定 |
|---|---|---|
| R12 A1～A4 非對稱恢復 | 3220、3369 | ✅ |
| R12 B1～B4 同定義重加 | 575、674 | ✅ |
| 隔離控制順序 | 4959、5038、5154 | ✅ |
| 隔離輸出 KeyGroup 擴縮容 | 4535 | ✅ |
| 資料領先時保留雙游標 | 63、93 | ✅ |
| ACK 執行失敗後恢復 | 1007 | ✅ |
| 累計型與視窗型差異重建 | 155 | ✅ |

## 4.5 報告時效性

以下為工作區 2026-12-25 本機時間。

| 項目 | 最後修改時間 |
|---|---|
| Compute Java | 04:50:06 |
| Compute class | 04:51:36 |
| 目標測試 Java | 04:53:40 |
| 目標測試 class | 04:53:55 |
| Flink 最早 Surefire XML | 04:54:09 |
| 目標測試 XML | 04:55:05 |
| Flink 正式 JAR | 04:55:14 |

另外核對了 280 個正式 Java 來源與 57 個測試 Java 來源，未發現對應編譯類別缺失或早於來源的情形。

八模組現存測試報告均晚於各自最新 Java 來源。部分非 Flink 模組曾在報告產生後重新編譯，因此全模組統計代表現存 Surefire 證據，未將其視為本輪重新執行 Maven 的結果。

---

# 五、正式 JAR 打包產物一致性

## ✅ 全部通過，504／504

依據 [根目錄 pom.xml 第 15–22 行](./pom.xml#L15) 所列八個正式 Maven 模組，直接讀取 JAR 壓縮內容，與各模組 `target/classes` 逐位元組比較。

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
| flink-dynamic-runtime | 04:55:14 | 113／113 | ✅ |
| **合計** | | **504／504** | **100%** |

| 額外完整性檢查 | 數量 |
|---|---:|
| 缺少專案 class | 0 |
| 位元組不一致 | 0 |
| 多餘專案 class | 0 |
| 重複專案 class | 0 |
| 缺少對應正式編譯類別的 Java 來源 | 0 |

## 5.2 Flink 正式、shaded 與 original JAR

依據 [Flink pom.xml 第 121–140 行](./flink-dynamic-runtime/pom.xml#L121) 的 Maven Shade 配置。

| 產物 | 大小（bytes） | Flink class | Common class |
|---|---:|---:|---:|
| `flink-dynamic-runtime-1.0.0-SNAPSHOT.jar` | 73,691,855 | 113／113 | 61／61 |
| `flink-dynamic-runtime-1.0.0-SNAPSHOT-shaded.jar` | 73,691,855 | 113／113 | 61／61 |
| `original-flink-dynamic-runtime-1.0.0-SNAPSHOT.jar` | 298,971 | 113／113 | 未內嵌 |

**正式 JAR 與 shaded JAR 的完整檔案位元組完全一致。**

Compute 主類別、`CatchupGateSnapshot` 及相關內部類別均包含在上述比對範圍。

## 5.3 Server 內嵌模組 JAR

直接讀取 `platform-server` 正式 JAR 的 `BOOT-INF/lib`，與工作區各模組正式 JAR 比較完整位元組。

| 內嵌模組 | 結果 |
|---|---|
| platform-common | ✅ 一致 |
| platform-cluster | ✅ 一致 |
| platform-datasource | ✅ 一致 |
| platform-job-ops | ✅ 一致 |
| platform-feature-center | ✅ 一致 |
| platform-data-explorer | ✅ 一致 |
| **合計** | **6／6** |

**不存在本輪 Compute 修正已編譯、正式交付產物仍使用舊版 class 的問題。**

---

# 六、前端及 Python 唯讀回歸

## 6.1 前端

使用 Node.js v24.21.0 的檔案唯讀權限模式，實際重新執行 [review-contracts.test.mjs](./platform-ui/tests/review-contracts.test.mjs)。

| 核對項目 | 結果 |
|---|---|
| 作業提交參數及叢集選擇 | ✅ |
| YARN／Kubernetes Application 模式 | ✅ |
| 環境失效及舊請求取消 | ✅ |
| 回補確認與重試資格 | ✅ |
| 儲存識別漂移及版本證明 | ✅ |
| 作業綁定與 Kafka 訂閱 | ✅ |
| 回補失敗訊息及 API 契約 | ✅ |
| **全部契約測試** | **12／12** |
| TypeScript `--noEmit --incremental false` | **退出碼 0** |

未執行會改寫 `dist` 的 Vite 建置。

## 6.2 Python

使用 `python -B` 實際執行五項原始單元測試。

來源為 [test_worker_server.py](./offline-backfill-runner/test_worker_server.py)。

| 測試 | 原始碼行號 | 結果 |
|---|---|---|
| 禁止硬編碼 Windows MySQL 路徑 | 238–241 | ✅ |
| Digest Golden Vectors | 337–341 | ✅ |
| POSIX 程序群組清理模擬 | 343–351 | ✅ |
| 程序群組存活時回報逾時 | 353–359 | ✅ |
| Dev Mode 缺少明文允許旗標時拒絕啟動 | 422–430 | ✅ |

另透過記憶體替身執行原始版本契約斷言。

| 版本契約 | 實作行號 | 結果 |
|---|---|---|
| 權威版本覆蓋、缺省補值、保留明確差異 | [Runner 284–287、338–345](./offline-backfill-runner/backfill_runner.py#L284) | ✅ |
| 拒絕零、負數、布林、字串、浮點及 null | [Worker 559–580](./offline-backfill-runner/worker_server.py#L559) | ✅ |

對應原始測試為 [test_worker_server.py 第 557–590 行](./offline-backfill-runner/test_worker_server.py#L557)。

合計 **5 項原始單元測試通過、2 項記憶體版本契約通過**。

記憶體版本契約未涵蓋實際 HTTP 簽章、mTLS 傳輸與子程序隔離。

---

# 七、最終簽核

| 簽核項目 | 最終判定 | 阻擋 Wave 4 |
|---|---|---|
| R13-01 C1～C5 | ✅ 5／5 | 否 |
| R13-02 D1～D5 | ✅ 5／5 | 否 |
| 熔斷世代持久化 | ✅ | 否 |
| UnionListState 失敗合併與擴縮容 | ✅ | 否 |
| 舊 CP9 ONLINE 證明撤銷 | ✅ | 否 |
| 在途 checkpoint 證明撤銷 | ✅ | 否 |
| FAILED ACK 補送及暫時性失敗重試 | ✅ | 否 |
| 缺損世代禁止 ONLINE | ✅ | 否 |
| 修復後可信重建 U1＝105 | ✅ | 否 |
| HTTP 缺席恢復保持 2／1 | ✅ | 否 |
| 空集合及顯式 REMOVE 正確退休 | ✅ | 否 |
| 同定義 UPSERT 收斂至 2／2 | ✅ | 否 |
| U1＝6、ONLINE／11 | ✅ | 否 |
| 熔斷與資料先行交叉驗證 | ✅ | 否 |
| 正式拓撲及 aligned barrier 核對 | ✅ | 否 |
| 正式 JAR 與最新 class 一致性 | ✅ 504／504 | 否 |
| Server 內嵌 JAR | ✅ 6／6 | 否 |
| 前端及 Python 唯讀回歸 | ✅ | 否 |

## 最終裁決

# 🟢 READY FOR WAVE 4

**殘留 P0＝0、P1＝0、P2＝0。**

第十三輪兩項 Compute 算子缺陷正式結案，十項必要回歸全部通過。現有測試報告、正式 JAR 位元組比對及本輪獨立補測結果相互吻合。

**核准 Wave 1～3 最終簽核，准予進入 Wave 4。**

後續可依原定順序實施 Tasks `6.1～6.4`、`8.1`，涵蓋 Spring Security、CSRF、RBAC、內部 Flink Controller、稽核日誌及設定外部化。

**驗證邊界：** 本結論限定於指定審查範圍與已驗證情境。Java 全模組統計來自現存 Surefire XML，正式 JAR 補測採記憶體狀態與控制面替身，barrier 驗證採正式 StreamGraph 與 Flink barrier 處理器。尚未執行 Wave 5 活體叢集及目標環境驗收。

**本輪全程純唯讀，未修改任何專案檔案、未建立審查報告檔案、未變更 OpenSpec 任務狀態，亦未開始實施 Wave 4。**