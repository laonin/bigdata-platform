# platform-feature-center 唯讀審查報告

**審查結論：NEEDS FIX**

依照 OpenSpec `configurable-multi-env-deployment` v2.6、V3 migration、Python worker 協議及相依模組的公開 API 進行靜態審查，發現 **1 項 P0、10 項 P1、4 項 P2**。

| 等級 | 數量 | 判定 |
|---|---:|---|
| P0 | 1 | 可能直接造成正式特徵資料錯誤 |
| P1 | 10 | 違反核心規格或影響上線正確性 |
| P2 | 4 | 相容性、可靠性及維護性問題 |

全程未修改檔案。現有 Surefire 報告共 19 項測試通過，但為遵守唯讀要求，未重新執行 Maven 測試。

已排除指定的 Wave 4 待辦，包括 Spring Security/RBAC 過濾器及 `/api/v1/internal/flink/**` 控制器。

以下 Java 檔案若未另註模組，均位於 `platform-feature-center/src/main/java/com/bdp/feature/`。

---

## P0 — 必須優先修復

### P0-01　試跑結果被視為正式回補完成，可能造成歷史基線遺失

**位置**

- `service/FeatureOnboardingService.java:365-368,395-417,535-539`
- `service/OfflineBackfillDispatcher.java:31-32,43-62`
- `service/FeatureScriptGeneratorService.java:490-498`
- `platform-ui/src/pages/FeatureStudioPage.tsx:190,573`

**問題**

當 `dryRunBackfill=true` 時，執行流程會跳過離線水位驗證及實際基線寫入，但仍回傳 `READY`。確認流程隨後將草稿設為 `CONFIRMED`，並允許該特徵進入 Flink metadata snapshot。

此外，AI 特徵建立頁面的試跑選項預設為 `true`。

對 `LIFETIME` 特徵而言，Flink 會忽略 `event_time <= cutoffTs` 的事件。缺少正式回補基線時，歷史資料將無法由即時重播補足。

**違反規格**　`design.md:34-38`、`cluster-aware-modules/spec.md:17-29`。

**修正建議**

- 試跑結果使用獨立狀態，例如 `DRY_RUN_COMPLETED`。
- 試跑不得使正式特徵取得 `READY`，也不得進入 runtime snapshot。
- 正式回補必須完成水位驗證及實際基線寫入後才能上線。
- 增加 AI 預設試跑、正式確認與 metadata snapshot 的整合測試。

---

## P1 — Wave 4 前應修復

### P1-01　仍允許以表名反查普通 Doris 資料源作為 Sink

**位置**

- `service/FeatureSinkResolver.java:15-35,38-48`
- `service/FeatureOnboardingService.java:685-699`
- `service/LiveFeatureStorageAccessor.java:117-142`
- `ai/service/StructuredIntentValidator.java:629-636`
- `ai/service/AiFeatureDialogueService.java:355-360`
- `src/test/java/com/bdp/feature/FeatureIsolationIntegrationTest.java:189-196,210-219`

**問題**

未發現全域 `findAll()` 或無條件選取第一筆離線 Doris 的實作，但目前仍存在兩條不符合權威 Sink 契約的相容路徑。

1. 未指定 `sinkDatasourceId` 時，依表名搜尋同環境唯一匹配資料源，且接受普通 `DORIS`。
2. AI 未指定目標表時，直接使用 `allowedTables.get(0)`。

現有測試甚至明確要求普通 Doris 離線資料源可以成為已確認特徵的 Sink。這與 `DatasourceService.java:1403-1405` 對 `DORIS_OFFLINE` 和 `DORIS_SINK` 的能力區分不一致。

**修正建議**

新建、更新與確認流程強制使用已驗證的 `HBASE_SINK` 或 `DORIS_SINK` ID。歷史資料相容處理集中於 migration 或升級程序，移除一般業務 API 的表名反查及 AI 首筆選擇。

---

### P1-02　來源與 Lookup 的驗證閘門不完整，部分 400／409 會被吞掉

**位置**

- `service/FeatureOnboardingService.java:535-542,694-699`
- `service/CrossSourceMetadataRetriever.java:28-33`
- `service/FeatureScriptGeneratorService.java:535-544,603-607`
- `service/OfflineBackfillDispatcher.java:23-27,63-66`
- `service/FeatureInspectionService.java:302-314`
- `platform-datasource/.../DatasourceService.java:472-491`
- `platform-cluster/.../ClusterService.java:661-684`

**問題**

明確指定 Sink 時有正確呼叫 `requireActiveVerifiedDatasource()`，但 Kafka 來源及部分 Lookup 僅呼叫 `getById()`，未完整核對實體驗證狀態及所屬集群是否遭封鎖。

另外：

- 未啟用的 Lookup 可能在 metadata 過濾時被直接移除。
- 查核 FX Lookup 時捕捉所有例外後繼續使用預設值。
- Dispatcher 捕捉所有例外並轉成一般 `FAILED`，使原本的跨環境 400 或驗證 409 無法可靠傳回呼叫端。

**修正建議**

對實際採用的來源、Lookup、Sink 及離線資料源統一執行環境與啟用驗證。保留 `BdpException` 的 HTTP 狀態及錯誤碼，只有實際執行失敗才轉為回補失敗結果。

---

### P1-03　寫入 API 未核對 Header 與 Body 的環境一致性

**位置**

- `controller/FeatureOnboardingController.java:63-70,88-98,103-114,191-201`
- `ai/controller/AiFeatureDialogueController.java:61-72,91-102`
- `dto/FeatureDraftRequest.java:10-26`
- `dto/FeatureConfirmRequest.java:7-17`
- `platform-cluster/.../EnvironmentContextResolver.java:60-77`

**問題**

變更請求均以 `resolveForMutation(header, null)` 解析環境，相關 DTO 未提供 body 環境欄位進行比較。

因此，模組本身無法落實 Header 與 Body 環境不一致必須回 400 的契約。確認 DTO 也沒有處理額外傳入的 `targetTable`，無法保證不一致覆寫一律回 `INVALID_TARGET_TABLE_OVERRIDE`。

**修正建議**

統一變更請求的環境欄位處理，將 body 的 `environmentCode` 傳入 resolver，並核對 `environmentId`。確認請求如接受目標資訊，必須驗證與已儲存 Sink 一致，否則明確拒絕不支援的欄位。

---

### P1-04　確認與執行階段未重新驗證 Python 模板雜湊

**位置**

- `service/FeatureOnboardingService.java:306-314,345-356,372-374`
- `service/OfflineBackfillDispatcher.java:34-37,69-74`
- `service/LocalDevSubprocessBackfillExecutor.java:38-47`
- `service/IsolatedWorkerBackfillExecutor.java:82-84`
- `offline-backfill-runner/worker_server.py:533-557`
- `V3__environments_clusters_security_rbac.sql:225-235`

**問題**

一般 `reviseDraft()` 對手改 Python 的判斷正確，非 ADMIN 遇到 digest 不一致會回 403。

但完整流程仍有缺口：

- `confirmDraft()` 僅檢查 `scriptOrigin == ADMIN_CUSTOM`，未重新計算實際 Python 的 digest。
- V3 舊草稿的 `template_digest` 可以為 NULL，`script_origin` 預設為 `COMPILER_TEMPLATE`。
- 本機執行器未自行核對 digest。
- Worker 回傳的 403 被 Java 執行器轉成一般 `FAILED`，遺失 `CUSTOM_SCRIPT_REQUIRES_ADMIN`。

因此，目前無法保證所有非模板腳本都在確認或執行前得到一致的 403。

**修正建議**

建立共用腳本授權檢查，在儲存、確認及派發前重新核對實際腳本與可信模板 digest。舊資料缺少 digest 時要求重新編譯或由 ADMIN 審核，並保留 Worker 回傳的業務錯誤碼。

---

### P1-05　REPLAYING 與 WARMING_UP 的上線閘門存在錯誤

**位置**

- `service/FeatureOnboardingService.java:456-497`
- `V3__environments_clusters_security_rbac.sql:121-126`
- `flink-dynamic-runtime/.../DynamicFeatureComputeFunction.java:545-553,750-770,863-868`

**問題**

目前有三個狀態判斷缺口。

| 情況 | 現行行為 | 預期行為 |
|---|---|---|
| Attempt 為 `REPLAYING`，但 `end_offsets_json` 為 NULL | 可能直接聚合成功 | 保持未就緒或拒絕無效快照 |
| `end_offsets_json` 為 `{}` | Java 判斷需要 checkpoint，Flink 判斷不需要 | 兩端使用一致的有效快照判定 |
| Kafka 保留不足且所有 subtask 已 ACK | `status=ONLINE`，但 `lifecycleStage=WARMING_UP` | 不得對外宣告 ONLINE |

此外，`checkpointReady` 會繼承舊紀錄，且僅要求 checkpoint ID 非 NULL，沒有保存有效 checkpoint ID 供後續核對。

**修正建議**

根據已驗證的 attempt 狀態與解析後的 offsets 判定重播模式。要求所有有效 subtask 都具備追平與追平後 checkpoint 證據，並確保 `WARMING_UP` 時數字狀態維持非 ONLINE。

---

### P1-06　離線水位判定無法證明資料完整，且未實作落後時的切點定錨

**位置**

- `service/LiveFeatureStorageAccessor.java:84-94`
- `service/OfflineBackfillDispatcher.java:31-32`
- `service/FeatureOnboardingService.java:365-368`
- `service/OfflineDatasourceResolver.java:16-36`

**問題**

目前使用 `SELECT MAX(event_time)` 判定水位。單筆最新事件無法證明較早事件已完整同步，尤其在亂序及多分區情境下。

水位落後時直接回補失敗，也沒有按照 v2.6 將 `T_cutover` 定錨至已驗證的離線水位。

另外，顯式綁定 `offlineDatasourceId` 時只核對表名，未確認腳本所使用的 database 與實際驗證水位的 database 一致。

**修正建議**

使用可證明同步完整性的 ETL watermark 或分區完成紀錄，統一離線來源的資料庫、表名、實體集群與切點，將確認後的切點同步至回補及重播設定。

---

### P1-07　LIFETIME COUNT 未將歷史基線加回結果

**位置**

- `service/FeatureScriptGeneratorService.java:334-357,391,400`
- `ai/service/StructuredIntentValidator.java:505-514`
- `flink-dynamic-runtime/.../TimeBucketWindowView.java:93-96,114-126`
- `flink-dynamic-runtime/.../DynamicFeatureComputeFunction.java:670-706`

**問題**

離線 COUNT 使用 `COUNT(1)` 產生 `base_val`，但即時 Groovy 的 COUNT 分支只回傳 `window.getCurrentCount()`。

`TimeBucketWindowView.getCurrentCount()` 僅取得當前 accumulator 的計數，沒有包含 `baseValue`。

例如歷史回補 100 筆，切點後新增 3 筆，預期結果為 103，目前生成的 COUNT 邏輯會得到 3。

**修正建議**

`LIFETIME + COUNT` 使用歷史基線加即時計數，視窗 COUNT 保持獨立計算。手動編譯流程也應與 AI 流程一致，限制無法以單一純量基線正確重建的累計型指標。

---

### P1-08　HBase 欄族設定與 Flink Runtime 不一致

**位置**

- `service/LiveFeatureStorageAccessor.java:101-112,148-155`
- `flink-dynamic-runtime/.../ClusterAwareBaselineLoader.java:103-116`
- `flink-dynamic-runtime/.../HBaseFeatureSink.java:58-61,82-96`

**問題**

Feature Center 的 HBase 基線寫入及查值固定使用 `"cf"`，Flink Runtime 則使用已解析資料源的 `connectionConfig.columnFamily`。

當目標集群使用其他欄族時，可能發生回補寫入失敗、即時讀不到基線或查值錯誤顯示為零。

**修正建議**

由同一個已驗證的 `ResolvedStorageSpecDto` 解析欄族，讓回補、查值、對數、BaselineLoader 與 Flink Sink 共用一致設定。

---

### P1-09　ACK 錯誤訊息及部分回應缺乏脫敏保證

**位置**

- `service/FeatureOnboardingService.java:468-469,488-490,653-655`
- `knowledge/service/FeatureKnowledgeService.java:96-97`
- `ai/provider/OllamaFeatureLlmProvider.java:181-189,232-237,289-300`
- `service/CrossSourceMetadataRetriever.java:73-74,87`
- `platform-server/.../GlobalExceptionHandler.java:16-23,32-35`

**問題**

ACK 的 `message` 直接寫入資料庫，FAILED 分支也將其複製到 `errorMessage`，再透過公開特徵 DTO 回傳。

知識庫啟動同步及部分 AI 錯誤處理直接使用外部例外訊息。Metadata context 亦複製未經欄位白名單限制的 `storageBinding` 與 `schemaMetadata`。

目前未確認已有真實密鑰外洩，但這些路徑無法保證錯誤訊息和回應永遠不含敏感值。

**修正建議**

在持久化、日誌及回應邊界統一使用脫敏處理與結構化錯誤碼。公開 metadata 僅輸出業務需要的欄位，避免轉傳原始例外內容。

本模組未發現直接寫入 `job_config_json` 的程式碼。

---

### P1-10　對數驗證未完整遵循已編譯特徵及權威資料源

**位置**

- `service/FeatureInspectionService.java:152-156,292-317,331-349,387-440`
- `service/LiveFeatureStorageAccessor.java:72-81`
- `service/FeatureScriptGeneratorService.java:171-173,697-705`
- `flink-dynamic-runtime/.../TimeBucketWindowView.java:93-100`

**問題**

- `customOfflineSql` 可直接取代獨立重算 SQL，未約束於已核准的資料表範圍。
- 重算固定使用 `amount`，但編譯器支援其他 `amountField`，包括 `volume`。
- `TUMBLING` 缺少對應的時間桶限制，會落入一般聚合邏輯。
- Lookup 解析失敗後可能使用預設 FX 表及 qualifier。

這會使 v2.6 要求的切版對數驗收產生不可靠結果。

**修正建議**

由受控、結構化的特徵定義產生獨立重算 SQL，限制可使用的來源與資料表，持久化實際 metric 欄位，補齊 TUMBLING 時間桶及 Lookup 驗證。

---

## P2 — 建議一併修正

| 編號 | 檔案與行號 | 問題與修正建議 |
|---|---|---|
| P2-01 | `service/FeatureOnboardingService.java:228-235,569-573` | `getDraft()` 共用的 `requireDraftForOwner()` 呼叫 `environment.mutation()`，導致維護閘門連唯讀草稿查詢也阻擋。將寫入閘門移至變更入口。 |
| P2-02 | `service/FeatureInspectionService.java:80-102`、`service/FeatureOnboardingService.java:645-647` | 實際查值依 Sink ID 取得權威表名，但回應仍使用歷史 `entity.targetTable`。資料源換表後可能顯示錯誤目標。回應應使用此次解析的權威設定。 |
| P2-03 | `service/ScriptPreFlightValidator.java:287-315` | AST 檢查子程序未清理繼承環境，且先同步讀到 EOF 才執行 `waitFor(10s)`，逾時保護可能失效。應採用與本機回補執行器一致的白名單、並行讀取與逾時清理。 |
| P2-04 | `ai/config/AiProperties.java:35-39` | 仍包含 `127.0.0.1` 的 Ollama 預設設定，未完整符合 `deployment-packaging/spec.md:3-8`。將部署端點及允許主機外部化，保留明確的開發環境配置。 |

---

## 已核對且符合的部分

### 1. 六表環境隔離及歷史 ACK 遷移

V3 對六張業務表的 `environment_id` 及環境級唯一鍵已有實作。

| 資料表 | V3 SQL 行號 | 審查結果 |
|---|---:|---|
| `bdp_datasource` | 170-183 | 已隔離 |
| `bdp_compute_job` | 185-198 | 已隔離 |
| `bdp_feature_meta` | 200-223 | 已隔離 |
| `bdp_feature_draft` | 225-236 | 已隔離 |
| `bdp_feature_ai_session` | 238-248 | 已隔離 |
| `bdp_feature_knowledge` | 250-259 | 已隔離 |

`V3__environments_clusters_security_rbac.sql:265-335` 已依相異遠端 Flink JobID 建立歷史 attempt，並切換 ACK 複合唯一鍵。

Feature Center 主程式未發現全域 `findAll()`。知識庫重建、AI session、草稿及特徵清單均有環境查詢條件或資源所屬環境檢查。

### 2. Sink 正常路徑的 HTTP 狀態

`FeatureSinkResolver.java:25-35` 搭配 `DatasourceService.java:472-491` 及 `ClusterService.java:661-684`，明確指定有效 Sink ID 時，主要契約正確。

| 情境 | 結果 |
|---|---|
| 不一致 `targetTable` | 400 `INVALID_TARGET_TABLE_OVERRIDE` |
| 跨環境資料源 | 400 `CROSS_ENV_REFERENCE_DENIED` |
| 未驗證資料源 | 409 `DATASOURCE_VERIFICATION_REQUIRED` |
| 封鎖集群 | 409 `CLUSTER_FENCED_COLLISION` |

相容路徑及其他資產驗證仍需處理 P1-01 至 P1-03。

### 3. Template digest 正規化

**Java 與 Python 的 canonical digest 邏輯一致。**

- `service/ScriptDigestHelper.java:9-21`
- `offline-backfill-runner/worker_server.py:80-94`
- `BackfillExecutorTest.java:84-87`

兩端均採用 CRLF／CR 轉 LF、移除首尾 Unicode 空白、UTF-8 編碼、SHA-256 及小寫十六進位輸出。

Java 額外處理 NBSP、U+0085 等空白字元，與 Python `str.strip()` 的正常 Unicode 字串行為一致。

Worker 額外接受未 strip 的 LF digest 作為相容格式。Java 產生的 canonical digest 可正常匹配。

### 4. BackfillExecutor 與 Worker 協議

| 檢查項目 | 結果 | 位置 |
|---|---|---|
| `dev-mode=false` 禁用本機執行 | 通過 | `LocalDevSubprocessBackfillExecutor.java:16-18` |
| 未知模式拒絕啟動 | 通過 | `BackfillExecutorConfiguration.java:12-21` |
| 強制 HTTPS | 通過 | `IsolatedWorkerBackfillExecutor.java:28-35` |
| CA、主機名稱驗證及禁止轉址 | 通過 | `IsolatedWorkerBackfillExecutor.java:37-63` |
| 選配 mTLS | 通過 | `IsolatedWorkerBackfillExecutor.java:41-57` |
| HMAC 格式 | 通過 | `IsolatedWorkerBackfillExecutor.java:65-81` |
| 子程序環境變數白名單 | 通過 | `LocalDevSubprocessBackfillExecutor.java:12-25,54-57` |
| PATH Python、並行讀取及逾時強殺 | 通過 | `LocalDevSubprocessBackfillExecutor.java:27-35,59-80` |
| Doris 連線失敗不降級為成功試跑 | 通過 | `backfill_runner.py:285-323` |

HMAC 兩端使用相同的原始位元組組合。

```text
HMAC-SHA256(
    UTF8(sharedSecret),
    UTF8(timestamp + "." + nonce + ".") || rawBodyBytes
)
```

對照 `worker_server.py:97-99,414-476`，簽章格式、Header、時間戳及 nonce 均相符。

依 `design.md:41`，伺服器端憑證驗證搭配單次任務簽章符合要求，未將 mTLS 選配列為缺陷。

### 5. ACK 同交易驗證及舊版本隔離

**核心交易與舊 ACK 隔離實作正確。**

- `service/FeatureOnboardingService.java:422-455,470-472,512-520`
- `repository/BdpFeatureMetaRepository.java:15-17`
- `repository/BdpFeatureLoadAckRepository.java:9-11`

已確認：

- 兩個入口均具有 `@Transactional(READ_COMMITTED)`。
- 特徵實體使用 `PESSIMISTIC_WRITE`。
- Attempt 與 Job 透過 `SELECT ... FOR UPDATE` 聯合驗證。
- `SUCCESS`、`FAILED` 共用 attempt、版本及 subtask 範圍驗證。
- 聚合查詢限定 `featureId + featureVersion + attemptId`。
- 使用服務端保存的 `attempt.parallelism`，不信任請求所提供的總數。

`FeatureIsolationIntegrationTest.java:138-164` 亦涵蓋過期 FAILED ACK、checkpoint 及並行 ACK。

剩餘問題集中於 P1-05 的就緒狀態判定。

---

## 建議修復順序

1. **阻止試跑結果進入正式上線流程**，修復 P0-01。
2. **收緊 Sink、環境及模板授權契約**，修復 P1-01 至 P1-04。
3. **完成重播、水位及歷史基線正確性**，修復 P1-05 至 P1-08。
4. **補齊脫敏與對數驗收**，修復 P1-09、P1-10。
5. 增加上述缺口的回歸測試，再進行 Wave 4 整合。

## 最終判定

**NEEDS FIX**

| 殘留等級 | 數量 |
|---|---:|
| **P0** | **1** |
| **P1** | **10** |
| P2 | 4 |

目前不建議將 `platform-feature-center` 視為已完成 Wave 4 前置驗收。以上判定未將尚未實作的 Wave 4 安全過濾器及內部 Flink 控制器計入缺陷。