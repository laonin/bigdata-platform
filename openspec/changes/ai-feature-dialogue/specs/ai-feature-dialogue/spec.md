# ai-feature-dialogue Specification

## Purpose
定義大數據平臺本地真實大語言模型接入、版本化特徵開發 Skill 約束、多輪對話會話管理與程式端安全防呆校驗之核心行為規範。

## ADDED Requirements

### Requirement: 本地可插拔 LLM Provider 與 Ollama 原生整合
系統 MUST 提供可插拔的 `FeatureLlmProvider` SPI，支援透過伺服端配置切換模型提供者（如 `ollama` 與 `disabled`），並預設以原生 `POST /api/chat` 接入本機 Loopback Ollama 服務（優先 `qwen3.5:4b`）。

#### Scenario: 透過本機 Ollama 原生介面執行結構化對話
- **WHEN** 伺服端設定 `bdp.ai.provider=ollama` 且位址為 `http://127.0.0.1:11434`
- **THEN** 系統 MUST 呼叫原生 `/api/chat`，請求體包含 `stream: false`、`think: false`、來自版本化 Skill 的 JSON Schema `format`、受控上下文長度與逾時設定
- **AND** 系統 MUST 拒絕任何非 Loopback（非 `127.0.0.1`、`localhost`、`::1`）端點設定，且不得讀取外部雲端金鑰、傳送業務資料至雲端或自動下載模型。

#### Scenario: 模型不可用、逾時或輸出無效時誠實報錯
- **WHEN** Ollama 服務離線、目標模型不存在、請求逾時、Provider 設為 `disabled` 或模型輸出不合結構化 JSON Schema
- **THEN** 系統 MUST 回傳明確的錯誤碼與安全提示訊息
- **AND** 系統 MUST NOT 靜默回退至關鍵字規則或硬編碼模板冒充 AI 回應。

### Requirement: 版本化特徵開發 Skill 與程式端白名單護欄
系統 MUST 以專案資源檔維護版本化且可追蹤的特徵開發 Skill，限制模型僅輸出結構化意圖與追問，並以核准元數據白名單於程式端嚴格校驗所有欄位、指標、視窗、匯率關聯與過濾條件。

#### Scenario: 拒絕未定義欄位並禁止默默忽略或臆造
- **WHEN** 用戶在多輪對話中要求依不存在於核准 Kafka Schema 的欄位進行過濾或分組（例如在缺少訂單狀態欄位的 `fin_ledger` 表要求「排除失敗訂單」或「統計成功的出金總筆數」），或要求目前編譯器尚未支援的精確過濾條件（例如「只算 APP 渠道」、「只算 BTC」、「單筆金額大於 5000」）、非 USD 目標換算幣種（如 EUR、JPY）、非數值度量欄位、未授權 `targetTable`、`COUNT` 搭配匯率換算，或語義尚未對齊之 `PERIOD_COMPARE`/`TUMBLING`
- **THEN** 系統 MUST 透過版本化 Skill 與跨語種（繁簡中、英、日）程式端護欄攔截該請求並回傳 `NEEDS_CLARIFICATION` 或 `REJECTED`
- **AND** 回應 MUST 以對應語系之簡潔純文字（不含 Markdown 星號）明確說明缺失欄位或不支援能力，並清除／禁用舊有未確認草稿，不得將渠道篩選偷換成分組、不得以 USD 冒充 EUR/JPY，亦不得默默忽略該過濾條件。

#### Scenario: 模型不得輸出可執行腳本或繞過人工審核
- **WHEN** 模型完成一輪意圖解析
- **THEN** 模型輸出僅限於結構化意圖與追問欄位，系統 MUST NOT 接受模型直接產出的任意 SQL、Groovy 或 Python 執行碼
- **AND** 編譯後草稿僅進入 `DRAFT_REVIEW` 狀態，未經人工確認前 MUST NOT 寫入 `bdp_feature_meta` 或觸發上線。

### Requirement: 多輪會話隔離、上下文保留修訂與隱私保護
系統 MUST 提供 `/api/v1/ai/*` 多輪會話管理介面，支援會話隔離、有界歷史輪數、會話重置及跨輪上下文保留修訂，並保護敏感資料與業務流水不被外洩或寫入日誌。

#### Scenario: 跨三輪自然語言增量修訂特徵意圖
- **WHEN** 用戶在同一會話依序輸入「近7天按用戶出金金額」→「換算USD關聯既有匯率表、增加渠道分組」→「改30天保留維度」
- **THEN** 第一輪 MUST 解析為 `user_id` 維度、7 天 `ROLLING`、`WITHDRAW`、`SUM`
- **AND** 第二輪 MUST 保留出金與 7 天條件，新增 `channel` 維度與 `dim_fx_rate` USD 匯率換算
- **AND** 第三輪 MUST 將視窗替換為 30 天（`2592000` 秒）並完整保留 `["user_id", "channel"]` 維度與匯率關聯設定。

#### Scenario: 會話隔離、有界歷史與重置
- **WHEN** 不同會話同時進行對話或用戶呼叫會話重置介面
- **THEN** 各會話的對話歷史與結構化意圖 MUST 彼此完全隔離，單一會話歷史受有界輪數上限保護
- **AND** 重置後該會話歷史與累積意圖 MUST 清空且不影響其他會話；送往模型與寫入日誌的內容 MUST NOT 包含密鑰或原始業務流水記錄。
