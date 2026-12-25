# Proposal

## Why

企業大數據研發與維運往往散落在多個孤立工具中，其中實時特徵開發更需工程師手工編寫多維度 Flink 作業、維表清洗流與離線回刷腳本並反覆重啟任務，交付週期長且離線與實時口徑易失真。建設統一、可擴展的**大數據平臺（Big Data Platform）**——以公共數據源資產、計算作業與組件運維為底座，首期落地「AI 對話生成高規範化雙腳本 → 用戶確認核心邏輯與 Code Review → 自動離線回溯 → Flink 免重啟熱加載」的實時特徵中心，同時為後續 Kafka / Flink / Doris / HBase 組件運維能力預留標準擴展插槽。

## What Changes

- 建立大數據平臺分層底座與組件運維擴展框架：以統一平臺模型（`bdp_*`）管理全域數據源資產、計算作業與組件實例，抽象 `ComponentOpsProvider` 運維插件介面（一期提供 WSL 已部署的 Kafka `4.4.0`、HBase `3.0.1`、Flink `2.3.1`、Doris `4.2.0` 健康狀態巡檢，並支援後續平滑擴展組件啟停、配置與監控運維能力）。
- 新增平臺級多格式數據源、候選維度與動態 HBase 關聯表管理：支援配置 Kafka 實時源（相容 `canal-json` 與帶 `table_name` 路由欄位的平鋪 JSON，並定義可自由組合的候選維度集合）、Doris 離線源，以及可在運行中 Flink Job **免重啟熱加載**的 HBase 關聯表（`HBASE_LOOKUP`）與 HBase / Doris 結果存儲；支援綁定單個或多個數據源啟動常駐 Flink Job。
- 新增實時特徵中心（AI 高規範化雙腳本生成 + 用戶 Code Review 確認門檻）：AI Agent 檢索平臺數據源、候選維度與已註冊 HBase 關聯表元數據，按高可讀性標準模板生成離線 Python 與實時 Groovy 雙腳本（支援 HBase 熱查拼接、N 種維度自由組合、同比/環比、方差/標準差等統計函數）；通過 AST 預檢後向用戶輸出**核心邏輯確認單與完整源碼**供 Review，確認後寫入 `bdp_feature_meta (status = 0)` 並自動觸發 Doris 離線基準回溯。
- 新增 Flink 免重啟雙熱加載與線上檢視對數校驗：常駐 Flink Job 定時輪詢（5~10 秒）MySQL，免重啟熱加載新 HBase 關聯表與就緒特徵，執行多維扇出、有狀態統計累加與 `T0` 離線實時拼接，寫入 HBase / Doris 後回調更新為已上線（`status = 1`），並支援平臺內查看規範化代碼、多維查值與 Doris 離線重算對數校驗。

## Capabilities

### New Capabilities
- `platform-foundation-and-datasource`: 提供大數據平臺公共數據源資產註冊（多格式 Kafka、候選維度、動態 HBase 關聯表、Doris/HBase 存儲）、多源 Flink 作業管理，以及面向後續運維擴展的組件實例與健康探針插件底座（`ComponentOpsProvider`）。
- `ai-feature-onboarding`: 在平臺實時特徵中心內解析自然語言與多表元數據，產出高規範化、高可讀性的 Python 與 Groovy 雙腳本及核心口徑摘要，經用戶 Review 確認後寫入 `status = 0` 並自動拉起離線基準回溯。
- `dynamic-feature-runtime`: Flink Job 定時輪詢平臺元數據，免重啟熱加載新 HBase 關聯表與 Groovy 特徵腳本，執行多格式解析、HBase 帶緩存熱查拼接、自由維度組合扇出、全類統計函數（同比/環比、方差/標準差）及 `T0` 離線拼接實時計算，寫入 HBase / Doris 並回調標記已上線。
- `feature-inspection-validation`: 提供已上線特徵的運行狀態與規範化源碼檢視、按單維或複合維度鍵查詢 HBase / Doris 特徵值，以及與 Doris 離線重算結果的容差對數校驗。

### Modified Capabilities

## Impact

- **大數據平臺控制面（模組化解耦）**：拆分為 `platform-common`（公共核心與 6 大 SPI）、`platform-datasource`（全域數據源與元數據中心，`/api/v1/datasources`）、`platform-job-ops`（計算作業與組件運維底座，`/api/v1/jobs`、`/api/v1/ops`）與 `platform-feature-center`（實時特徵中心，`/api/v1/features`）。
- **MySQL 平臺元數據庫**：平臺共享表 `bdp_datasource`、`bdp_compute_job`、`bdp_component_instance` 與特徵子域表 `bdp_feature_meta`、`bdp_feature_load_ack`、`bdp_feature_verify_log`。
- **Flink 2.3.1 動態引擎與 Python 離線回溯器**：對接 WSL2 中運行的 Kafka `4.4.0`、HBase `3.0.1`、Flink `2.3.1`、Doris `4.2.0`。
- **統一前端控制台外殼**：頂層導航支援「數據源資產」、「計算作業」、「實時特徵中心」與「組件運維中心（健康探針與擴展槽）」。
