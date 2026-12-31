# Tasks

## 1. 大數據平臺公共底座：元數據、數據源資產、作業與組件運維 SPI

- [x] 1.1 初始化 `bigdata-platform` 多模組專案骨架與 6 大擴展 SPI 介面（`ComponentOpsProvider`、`EventFormatParser`、`DimensionLookupProvider`、`ScriptEngineAdapter`、`AccumulatorRegistry`、`FeatureStorageSink`），並建立 MySQL `bdp_*` 元數據表 DDL（`bdp_component_instance`、`bdp_datasource`、`bdp_compute_job`、`bdp_feature_meta`、`bdp_feature_load_ack`、`bdp_feature_verify_log`），在資料庫執行建表驗證約束生效
- [x] 1.2 實作平臺數據源資產中心 API（`/api/v1/datasources`：支援 `canal-json` / 帶 `table_name` 平鋪 JSON + 候選維度集合的 Kafka 源、Doris 源，以及可運行期新增版本號的 `HBASE_LOOKUP` 關聯表與結果存儲），撰寫測試驗證連通性校驗與合法/非法參數攔截
- [x] 1.3 實作計算作業管理（`/api/v1/jobs`：綁定單個或多個 `datasource_id` 啟動 Flink 作業）與組件運維中心首期探針（`/api/v1/ops/components`：透過 `ComponentOpsProvider` 巡檢 WSL 中 Kafka `4.4.0`、HBase `3.0.1`、Flink `2.3.1`、Doris `4.2.0` 在線狀態），並驗證介面返回真實組件健康數據

## 2. 實時特徵中心：AI 高規範化雙腳本生成、預檢與用戶 Code Review 門檻

- [x] 2.1 實作跨源元數據檢索服務（聚合 `bdp_datasource` 中 Kafka 表結構、候選維度白名單、Doris 離線表與已註冊 `HBASE_LOOKUP` 表的 RowKey/列族 Schema），並以測試驗證「無幣價財務流水關聯 HBase 匯率表」場景能精準召回全部關聯元數據
- [x] 2.2 實作高規範化、高可讀性的 Groovy 四段式模板（Docblock + `filter` / `lookup` / `extractMetric` / `postCompute`）與 Doris Python 三段式離線模板生成器，以測試驗證支援多維度自由組合、HBase 熱查、歷史至今累加、同比/環比與標準差腳本生成
- [x] 2.3 實作代碼規範與安全沙箱預檢器（校驗標準分段結構、`BigDecimal` 精度規範，並以 `SecureASTCustomizer` / Python AST 攔截 `System.exit`、裸建連線與非法 I/O），以單測驗證違規代碼精準回報行號並阻斷
- [x] 2.4 實作「核心邏輯確認單 + Python/Groovy 源碼 Review」互動確認流程與確認後自動 Doris Python 回溯調度器（`/api/v1/features`），以測試驗證未確認前不寫入 `status = 0`、支援修改重檢、確認後自動入庫 `status = 0` 並完成 `<= T0` 基準回溯至 `READY`

## 3. Flink 2.3.1 免重啟雙熱加載與多維有狀態統計引擎

- [x] 3.1 實作 `EventFormatParser` 插件（`FlatJsonFormatParser` 按 `table_name` 路由、`CanalJsonFormatParser` 解析 `+I/-U/+U/-D`）與雙表順序輪詢 `MysqlMetadataPollingSource`（每 5~10 秒先廣播 `HBASE_LOOKUP` 數據源變更，再廣播就緒的 `status = 0` 特徵），以單測驗證解析與廣播時序
- [x] 3.2 實作 `DimensionLookupRegistry` 與 `HBaseLookupProvider`（集群級 `Connection` 複用 + 表級獨立 Caffeine LRU/TTL 與空值短緩存），以整合測試驗證常駐 Flink 作業不重啟即可熱加載新註冊的 HBase `3.0.1` 表並命中緩存
- [x] 3.3 實作動態複合維度自由組合扇出算子與版本化 `GroovySandboxEngine`（含單特徵異常熔斷隔離與舊版 ClassLoader 回收），以單測驗證同一數據流可同時按 `["user_id"]` 與 `["user_id", "currency"]` 分區計算且異常腳本互不干擾
- [x] 3.4 實作可插拔 `AccumulatorRegistry` 時間分桶狀態庫（`SUM`、`COUNT`、`MIN`、`MAX`、Welford `VARIANCE/STDDEV`、跨時間桶同比/環比查詢 + `StateTtlConfig`）與 `cutoff_ts (T0)` 離線基準拼接算子，以 Flink MiniCluster 測試驗證統計精度與跨 `T0` 無重算漏算
- [x] 3.5 實作 `FeatureStorageSink` 雙插件（`HBaseFeatureSink` 與 `DorisFeatureSink` Unique Key Stream Load）及多 Subtask ACK 冪等狀態回調客戶端，以測試驗證結果寫入與全部並行度激活後回調更新 `status = 1`

## 4. 大數據平臺前端控制台、對數校驗與 WSL 實境端到端驗收

- [x] 4.1 實作大數據平臺統一前端控制台（含「組件運維狀態」、「數據源資產管理」、「計算作業管理」、「實時特徵中心：AI 對話 + 核心邏輯與高可讀代碼 Review 面板 + 多維特徵查值」）及 Doris 離線重算容差對數校驗 API，驗證各模組頁面與對數介面正常工作
- [x] 4.2 基於本機 MySQL 與 WSL 四大組件（Kafka `4.4.0` + HBase `3.0.1` + Doris `4.2.0` + Flink `2.3.1`）完成全鏈路實境驗收：查看四大組件健康探針 → 註冊多格式流水源並啟動常駐 Job → 不重啟 Job 動態新增 HBase 幣價表 → AI 對話生成多維度 USD 出金總額/環比/標準差特徵 → Review 核心邏輯與代碼並確認上線 → 自動 Doris `T0` 回溯 → Flink 熱加載回調 `status = 1` → 抽樣對數校驗通過

## Workflow follow-up

- 全部任務實作並通過 WSL 實境端到端驗收後，執行 `openspec archive realtime-feature-platform` 將 4 份平臺與特徵能力規格沉澱至 `openspec/specs/` 長期知識庫。

## R72 AI 特徵預覽
- [x] R72.1 驗證單輪折算、條件修正、映射阻擋與預覽風險提示，保留既有對話測試。
- [x] R72.2 四語縮窗操作驗證清單失敗重試、空清單、失敗保稿和來源切換。隔離驗收見 docs/ux-review/r72/README.md。

## R76 AI 出金審稿
- [x] R76.1 合併單輪出金折算預覽、加入鍵盤導覽與可展開技術資訊，驗證四語手機及桌機、合成安全區、錯誤與改稿保護。複跑與截圖見 docs/ux-review/r76/README.md。

## R82 慢回覆、核對與重送
- [x] R82.1 驗證雙送、停止、延遲歷史與逾時復原。 見 docs/ux-review/r82/matrix.md。

## R85 出金折算的成功狀態更正
- [x] R85.1 驗證四語狀態更正、缺欄與未知值、舊稿撤銷及切換來源。 見 docs/ux-review/r85/matrix.md。

## R91 按各用戶最近合格出金日定窗
- [x] R91.1 重現跨 UTC 零點與閒置鍵反例，核對日桶、生成腳本、對話及四語審稿。 見 docs/ux-review/r91/matrix.md。

## R95 安全撤銷成功條件及回填
- [x] R95.1 驗證撤銷、保稿、僅填字、手動重送、單句成功限制及知識問答插入。 見 docs/ux-review/r95/matrix.md。

## R102 AI 審稿核對同環境可見特徵
- [x] R102.1 核對清單狀態、代碼衝突與相似候選，驗證唯讀比對、鍵盤返回、試跑衝突與原句補充撤銷。 見 docs/ux-review/r102/matrix.md。

## R106 即時特徵模型傳送範圍及單輪確認
- [x] R106.1 在合成模型及隔離瀏覽器驗證目的地、取消、改綁、衝突及規則草稿回歸。 見 docs/ux-review/r106/matrix.md。

## R133 知識清單問答後核對原需求
- [x] R133.1 重現問答後只取回補充語，驗證原文確認、取消保稿、確認零提交、另送新稿與相鄰及拒絕案例。見 docs/ux-review/r133/matrix.md。
