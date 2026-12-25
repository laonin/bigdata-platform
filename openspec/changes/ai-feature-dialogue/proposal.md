# 提案：本地真實大模型多輪 AI 對話與確定性特徵生成（ai-feature-dialogue）

## 變更背景與動機

目前大數據平臺（BDP）實時特徵中心的 `FeatureScriptGeneratorService` 僅為關鍵字規則與模板引擎（`RULE_TEMPLATE_ENGINE`），雖已在先前變更中誠實標示限制，但尚未接入真實大語言模型（LLM）進行中文業務意圖理解與多輪增量修訂。用戶在實際建立特徵時，常以多輪自然語言逐步補充口徑（例如：「近7天按用戶出金金額」→「換算USD關聯既有匯率表、增加渠道分組」→「改30天保留維度」），同時亦需要平臺對不存在的欄位（如缺少訂單成功狀態欄位時要求「排除失敗訂單」）明確追問或拒絕，避免靜默忽略或幻覺造欄。

本變更在完全本地（Loopback-only）與零雲端資料外洩前提下，為 BDP 接入可插拔本地大模型能力（預設對接本機 Ollama `http://127.0.0.1:11434` 與 `qwen3.5:4b`），透過版本化特徵開發 Skill 與嚴格的結構化契約約束模型僅輸出結構化意圖與追問，再由確定性編譯器產出語義一致的 Groovy + Python 草稿並銜接既有 `FeatureDraft` 審核與人工確認閘門。

## 變更範圍

### 包含範圍
1. **本地可插拔 LLM Provider SPI 與 Ollama 原生整合**：
   - 建立 `FeatureLlmProvider` SPI 與 `OllamaFeatureLlmProvider`（呼叫原生 `/api/chat`，強制 `stream: false`、`think: false`、結構化 JSON Schema `format`、受控上下文與逾時）。
   - 嚴格強制 Loopback-only 端點校驗，禁止讀取外部雲端 API 金鑰、傳送業務資料至雲端或自動下載模型；支援透過伺服端設定切換 Provider（`ollama` / `disabled`）。
   - 嚴禁於模型離線、錯誤或輸出無效時以硬編碼範例或規則模板冒充 AI；保留既有規則模板工作台作為明確的手動入口。
2. **版本化特徵開發 Skill 與程式端白名單校驗**：
   - 以專案資源檔管理版本化、可追蹤的特徵開發 Skill（規則、提示詞與 JSON Schema 契約），輸出可追蹤之 `providerId`、`modelName` 與 `skillVersion`。
   - 模型僅輸出結構化意圖（`StructuredFeatureIntent`）、追問或拒絕原因，不得產出任意可執行 SQL/Groovy/Python 腳本或直接上線。
   - 伺服端依已批准 `bdp_datasource` 元數據白名單（Kafka Schema 欄位、`candidateDimensions`、`HBASE_LOOKUP` 維表、支援統計函數與時間視窗）嚴格校驗；對缺失欄位（如無訂單狀態欄位）或不支援口徑強制追問／拒絕，嚴禁默默忽略或臆造欄位。
3. **確定性特徵編譯器補強與多輪會話 API（`/api/v1/ai/*`）**：
   - 補強 `FeatureScriptGeneratorService` 與 `FeatureOnboardingService`，確保 `ROLLING` 視窗（如 7 天 / 30 天）、多維度分組、既有 HBase 匯率表（`dim_fx_rate` 實際 qualifier 如 `usd_rate`）在 `CoreLogicSummary`、Groovy 腳本、Python 回溯 SQL 與入庫 `windowSizeSeconds` 間語義完全一致。
   - 提供多輪會話隔離、有界歷史、重置與上下文保留修訂之 `/api/v1/ai/*` API；敏感資料與原始業務流水不送模型亦不寫入日誌。
   - 編譯後草稿透過既有 `ScriptPreFlightValidator` 與 `FeatureOnboardingService` 進入 `DRAFT_REVIEW` 審核流程，人工確認前絕不寫入 `bdp_feature_meta`。
4. **四語響應式 AI 對話前端介面（獨立輸出至 `platform-ui/dist-ai`）**：
   - 於既有一致深色響應式與四語架構（`zh-TW`、`zh-CN`、`ja`、`en`）中擴充多輪 AI 對話工作台（支援桌機與 320–1440px 手機端），同時保留明示「規則模板（手動）」分頁。
   - 清楚展示模型名稱、Skill 版本、核心公式、過濾條件、回溯策略、來源資產、追問／拒絕提示與安全錯誤態，並銜接既有程式碼預檢與人工確認上線流程。
   - 使用獨立建置輸出 `platform-ui/dist-ai`，絕不覆寫或清空既有 `platform-ui/dist`。
5. **平行隔離驗收環境與安全生產路由方案**：
   - 新增無副作用 H2 隔離設定檔（`ai-sandbox`，監聽 `127.0.0.1:18280`）與獨立靜態預覽（`127.0.0.1:18281` 讀取 `dist-ai`），不觸碰既有 `18080`、`18181`、Flink 作業、Tailscale 或真實資料庫。
   - 擴充 `scripts/preview_ui_server.py` 支援 `--dist-dir` 與可選 `--ai-api-base` 分流參數，並於 `design.md` 提供正式接入時 `/api/v1/ai/*` 路由與草稿審核一致性方案（本輪不切流）。

### 不包含範圍
- 不介入或中斷現有 `18080`、`18181`、WSL2 Flink 作業、HBase、Kafka、Doris 或 Tailscale 設定。
- 不覆蓋 `platform-ui/dist`，不執行清表、正式上線寫入或破壞性 `e2e_live_acceptance.py`。
- 不串接任何雲端 LLM API，不下載新模型權重，不歸檔本次 OpenSpec 變更。

## 驗收準則
- `openspec validate ai-feature-dialogue --strict --json` 通過且 `tasks.md` 全部完成勾選（不歸檔）。
- 真實本機 Ollama（`127.0.0.1:11434` / `qwen3.5:4b`）於隔離後端 `127.0.0.1:18280` 通過核心三輪驗收對話：「近7天按用戶出金金額」→「換算USD關聯既有匯率表、增加渠道分組」→「改30天保留維度」，以及缺欄位防呆（「排除失敗訂單」明確追問／拒絕，不得假裝過濾）。
- JUnit 自動化測試覆蓋多輪修訂、缺欄位攔截、Provider 切換與離線／無效 JSON 錯誤處理、會話隔離與重置、確定性編譯語義一致性與 AST 預檢。
- 無頭瀏覽器（Edge CDP）對 `127.0.0.1:18281`（`dist-ai`）通過 `320/390/430/768/1440` 無橫向溢出、四語切換、真實模型回合與 Mock 錯誤／拒絕／確認流程回歸測試，且既有 `platform-ui/dist` 完全未改動。
