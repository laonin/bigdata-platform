# deterministic-feature-compiler Specification

## Purpose
定義經程式端校驗通過的結構化特徵意圖如何由確定性編譯器產出語義一致的 Groovy 即時腳本、Python 離線回溯腳本與可追蹤核心邏輯確認單。

## ADDED Requirements

### Requirement: 結構化意圖確定性編譯與可追蹤性
確定性特徵編譯器 MUST 僅依據通過白名單校驗之 `StructuredFeatureIntent` 與核准元數據產出標準化 4 段式 Groovy 腳本與 3 段式 Python 腳本，並於核心邏輯摘要記錄完整來源與版本追蹤資訊。

#### Scenario: 編譯產出可追蹤摘要與通過 AST 安全預檢的雙腳本
- **WHEN** 多輪 AI 對話產出合法的結構化特徵意圖並觸發確定性編譯
- **THEN** 系統 MUST 在 `CoreLogicSummary` 標示 `generationMode = "AI_STRUCTURED_COMPILER"`、核心公式、過濾條件、回溯策略、來源數據源、`providerId`、`modelName` 與 `skillVersion`
- **AND** 產出的 Groovy 與 Python 腳本 MUST 通過既有 `ScriptPreFlightValidator` 安全沙箱與模板規範預檢後，才寫入 `DRAFT_REVIEW` 草稿區。

### Requirement: API、視窗與腳本語義嚴格一致
確定性編譯器、草稿入庫流程與生成的 Groovy／Python 腳本 MUST 在時間視窗長度、多維度組合與外部匯率欄位名稱上保持嚴格語義一致。

#### Scenario: 滾動視窗與實際匯率維表欄位語義對齊
- **WHEN** 結構化意圖指定 7 天（`604800` 秒）或 30 天（`2592000` 秒）`ROLLING` 視窗、多維度 `["user_id", "channel"]` 並關聯 `dim_fx_rate`（qualifier 為 `usd_rate`）
- **THEN** `CoreLogicSummary` 與後續確認入庫之 `BdpFeatureMetaEntity` MUST 正確保存對應的 `windowSizeSeconds`
- **AND** Groovy 腳本、Python 離線 SQL 與獨立對數 SQL MUST 統一採用 `USD`/`USDT` 固定為 `1.0`、其餘幣種缺匯率時為 `0.0` 之規則並於摘要明示
- **AND** Python `build_baseline_sql` MUST 排除 `NULL`/空字串維度，並以與 Flink `TimeBucketWindowView` 完全一致的分桶起點公式（`min_bucket = floorDiv(cutoff_ts, bucket_duration_ms) * bucket_duration_ms - max(0, win_ms - bucket_duration_ms)` 且 `event_time >= min_bucket AND event_time <= cutoff_ts`）計算滾動視窗下界。

#### Scenario: 保留明示手動規則模板入口
- **WHEN** 用戶直接呼叫既有規則模板草稿介面 `POST /api/v1/features/draft`
- **THEN** 系統 MUST 維持原有規則模板生成行為並標示 `generationMode = "RULE_TEMPLATE_ENGINE"`，與真實 AI 對話編譯模式明確區隔。

#### Scenario: 排除純空白分組並保留既有非空鍵
- **WHEN** 新生成的模板或維度查詢遇到任一分組值，依既有 Java String.trim() 移除兩端 U+0000 至 U+0020 後為空或僅含 Unicode White_Space
- **THEN** 即時、離線與對數計算 MUST 一致排除該列，維度查詢 MUST 提示更正並停止送出
- **AND** 非空值的 Unicode 前後綴 MUST 保持原樣。U+00A0 後接 BTC 與 BTC 仍為兩個鍵，查詢介面須讓使用者辨別。此規則不重寫已發佈腳本或歷史鍵。
- **AND** 若幣別只用於換匯且未作分組，缺匯率仍遵循既有換匯規則，不據此推定原幣為美元。
