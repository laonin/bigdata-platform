# Design

## Context

背景參閱 `proposal.md - Why`。本系統頂層定位為**統一大數據平臺（Big Data Platform, BDP）**，運行於本機 MySQL 元數據庫與 WSL2 已部署的 **Kafka `4.4.0` KRaft + HBase `3.0.1` Standalone + Flink `2.3.1` + Doris `4.2.0`** 環境之上。架構必須將「平臺公共底座（數據源資產、作業管理、組件運維擴展）」與「業務子系統（首期落地：實時特徵中心）」清晰解耦，方便後續平滑擴展四大組件運維管控、Flink SQL 開發或數倉治理模組。

## Goals / Non-Goals

**Goals:**
- 採用模組化大數據平臺分層與 6 大 SPI 插件化擴展點（`ComponentOpsProvider`、`EventFormatParser`、`DimensionLookupProvider`、`ScriptEngineAdapter`、`AccumulatorRegistry`、`FeatureStorageSink`），遵循開閉原則。
- 平臺共享資產統一使用 `bdp_*` 表與 `/api/v1/{datasources,jobs,ops}` 路由；實時特徵子系統使用 `bdp_feature_*` 表與 `/api/v1/features` 路由。
- 建立「AI 生成高規範化/高可讀性雙腳本 → 用戶確認核心邏輯與 Code Review → 寫入 `status = 0` → 自動 Doris Python 基準回溯 → Flink 免重啟雙熱加載（HBase 表 + Groovy 特徵）→ 回調 `status = 1`」完整閉環。
- 支援 `canal-json` / 平鋪 `table_name` JSON、同源 N 種維度自由組合、帶緩存 HBase 熱查拼接、Welford 方差/標準差、時間桶同比/環比與 `T0` 離線實時拼接。

**Non-Goals:**
- 本期組件運維中心僅落地 `ComponentOpsProvider` 擴展框架與四大組件實時健康巡檢探針，完整集群擴縮容、滾動升級與告警規則引擎留待後續運維子系統迭代。
- 本期不依賴 MySQL Binlog（統一採用 5~10 秒 JDBC 增量輪詢）。

## Decisions

### Decision 1: 大數據平臺模組化解耦與 `ComponentOpsProvider` 運維擴展底座
- **選擇**：
  1. 專案根目錄命名為 `bigdata-platform`，內部按領域拆分為獨立子模組/包邊界：
     - `platform-common`：統一回應模型、安全沙箱、6 大 SPI 註冊表（Registry）；
     - `platform-datasource`：全域共享數據源與表 Schema 資產中心（`bdp_datasource`）；
     - `platform-job-ops`：計算作業管理（`bdp_compute_job`）與組件運維中心（`bdp_component_instance` + `ComponentOpsProvider` SPI，一期內置 Kafka/HBase/Flink/Doris 健康探針實現，後續新增啟停、配置下發、Topic/Tablet 運維只需擴展 Provider）；
     - `platform-feature-center`：AI 實時特徵中心（`bdp_feature_meta`、`bdp_feature_load_ack`、`bdp_feature_verify_log`）；
     - `flink-dynamic-runtime`：部署至 Flink `2.3.1` 的獨立動態計算引擎；
     - `offline-backfill-runner`：標準化 Python 離線回溯執行器；
     - `platform-ui`：大數據平臺統一前端控制台（頂層導航含：數據源資產、計算作業、實時特徵中心、組件運維中心）。
- **原因**：確保數據源、作業與組件實例成為全平臺一等公民，後續增加運維或其他大數據功能時直接複用底座，零重構成本。

### Decision 2: 兩階段 Review 確認門檻與高規範化代碼模板契約
- **選擇**：
  1. **對話審閱態與入庫態分離**：AI 生成並通過 AST/規範預檢後，先向用戶輸出結構化**《核心邏輯確認單》**與格式化後的 **Python + Groovy 完整源碼**供 Review；未經用戶確認絕不寫入 `status = 0`。確認後才寫入 `bdp_feature_meta (status = 0)`，隨即自動觸發 Doris 離線回溯與 Flink 熱加載。
  2. **Groovy 四段式強制模板（`StandardGroovyFeature`）**：標準頭註解 Docblock + `filter(row)` + `lookup(row, ctx)` + `extractMetric(row, enriched)`（強制 `BigDecimal` 與 `RoundingMode`）+ `postCompute(window)`。
  3. **Python 三段式離線模板**：`CONFIG_HEADER` + `BUILD_BASELINE_SQL`（禁 `SELECT *`，顯式參數化 `cutoff_ts = T0` 與組合維度列）+ `EXECUTE_AND_WRITE_TARGET`。

### Decision 3: 外部維表（HBase）免重啟熱加載與 `DimensionLookupProvider` SPI
- **選擇**：
  1. `MysqlMetadataPollingSource` 每 5~10 秒按序增量輪詢：**先掃描 `bdp_datasource`（如 `HBASE_LOOKUP` 新增/變更），再掃描就緒的 `bdp_feature_meta (status = 0)`**。
  2. TaskManager 內透過 `DimensionLookupRegistry` 管理可插拔 Provider（一期實作 `HBaseLookupProvider`：同集群複用單一 HBase `Connection`，每張表獨立維護本地 Caffeine LRU + TTL 緩存與空值短緩存；後續可無縫擴展 `RedisLookupProvider` / `JdbcLookupProvider`）。

### Decision 4: 多格式反序列化（`EventFormatParser` SPI）與動態複合維度扇出
- **選擇**：
  1. 透過 `EventFormatParser` SPI 內置 `FlatJsonFormatParser`（按 `table_name` 路由表名）與 `CanalJsonFormatParser`（將 `INSERT/UPDATE/DELETE` 解析為 `+I/-U/+U/-D` `UnifiedEvent`）。
  2. `BroadcastProcessFunction` 匹配特徵後，按每個特徵勾選的候選維度子集動態編碼複合鍵（如 `user_id=U1#currency=USDT`），以 `featureId@compositeKey` 扇出至下游 `keyBy`，不重啟 Job 即可新增任意維度組合。

### Decision 5: 可插拔有狀態統計累加器（`AccumulatorRegistry` SPI）與 `T0` 離線實時拼接
- **選擇**：
  1. 在時間分桶 `MapState<bucketEpoch, CompositeAccumulator>`（配 `StateTtlConfig`）上提供 `AccumulatorRegistry` 插件庫：內置 `SUM`、`COUNT`、`MIN`、`MAX`、`LAST_VALUE`、**Welford 在線方差/標準差 `(count, mean, m2)`** 與**跨時間桶同比/環比查詢器**；後續新增分位數或 Bitmap 去重僅需註冊新插件。
  2. 歷史至今特徵採用統一 `cutoff_ts (T0)`，在 HBase `3.0.1` 或 Doris `4.2.0` Unique Key 表中解耦存儲 `base_val (<= T0)` 與 `rt_delta (> T0)`，Flink 嚴格只累加 `event_time > T0`。

## Risks / Trade-offs

- **[Risk] 同一數據源掛載大量不同維度組合特徵時網絡 Shuffle 增加** → **Mitigation**: 支援對相同維度組合的特徵共享路由分組，降低重複序列化開銷。
- **[Risk] 新熱加載 HBase 表首次查詢超時影響流吞吐** → **Mitigation**: 設置單次查詢超時保護、空結果短緩存與腳本顯式兜底值，不阻塞主數據流。
- **[Risk] 單個特徵腳本運行異常波及整個常駐 Job** → **Mitigation**: 特徵級 `try-catch` 與連續失敗熔斷隔離，自動回報平臺標記 `status = 2 (failed)`。

## Migration Plan

1. 在本機 MySQL 初始化大數據平臺元數據表（`bdp_*`），對接 WSL2 中運行就緒的 Kafka `4.4.0`、HBase `3.0.1`、Flink `2.3.1`、Doris `4.2.0`。
2. 落地大數據平臺控制面（數據源資產、作業管理、組件運維健康探針、實時特徵中心與前端外殼）。
3. 構建並部署 `flink-dynamic-runtime` 與 `offline-backfill-runner`。
4. 執行實境全鏈路驗收（組件健康巡檢 → 註冊多格式流水源與常駐 Job → 免重啟新增 HBase 幣價表 → AI 生成多維度統計特徵並通過用戶 Code Review → 自動回溯與熱上線 → 對數校驗）。
