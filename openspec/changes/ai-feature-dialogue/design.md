# 技術設計：本地真實大模型多輪 AI 對話與確定性特徵生成（ai-feature-dialogue）

## 1. 整體架構與安全邊界

本設計嚴格區分「**語意意圖理解層（Local LLM）**」與「**確定性校驗與腳本編譯層（Java Backend）**」，確保大模型永遠處於無副作用、無腳本執行權限、無直連業務資料庫的安全沙箱內：

```
[platform-ui (dist-ai, 4-Lang)]
       │
       │ POST /api/v1/ai/sessions/{id}/turns
       ▼
[AiFeatureDialogueController (/api/v1/ai/*)]
       │
       ▼
[AiFeatureDialogueService] ──► [CrossSourceMetadataRetriever (核准元數據白名單)]
       │                                    │
       ├──► [FeatureDevSkillRegistry (版本化 Skill + JSON Schema)]
       │                                    │
       ├──► [FeatureLlmProvider SPI] ──► [OllamaFeatureLlmProvider]
       │         (ollama | disabled)          │ HTTP Loopback ONLY (127.0.0.1:11434)
       │                                      │ POST /api/chat (stream:false, think:false, format:schema)
       │                                      ▼
       │                                [Local qwen3.5:4b]
       │
       ├──► [StructuredIntentValidator (程式端白名單 + 缺欄位/不支援口徑攔截)]
       │
       └──► [FeatureScriptGeneratorService.compileFromStructuredIntent(...)]
                 │ (確定性生成 4-Stage Groovy + 3-Stage Python + CoreLogicSummary)
                 ▼
            [ScriptPreFlightValidator (Groovy SecureAST + Python AST)]
                 │
                 ▼
            [FeatureOnboardingService.registerCompiledDraft(...) -> DRAFT_REVIEW]
                 │ (人工審核確認後才可呼叫 POST /api/v1/features/draft/{draftId}/confirm)
```

### 嚴格安全與隱私約束
1. **Loopback-only 強制檢查**：`OllamaFeatureLlmProvider` 啟動與呼叫前均驗證 `bdp.ai.ollama.base-url` 主機必須為 `127.0.0.1`、`localhost` 或 `::1`；任何非本機位址一律拋出 `NON_LOOPBACK_ENDPOINT_FORBIDDEN`，徹底杜絕雲端外洩。
2. **零外部金鑰與零自動下載**：程式不讀取任何雲端 API Key 環境變數，不呼叫 `/api/pull`，若目標模型未安裝則明確回報 `LLM_MODEL_NOT_FOUND`。
3. **不以模板冒充 AI**：當 Ollama 無法連線、逾時、模型不存在、Provider 為 `disabled` 或回應不合 JSON Schema 時，API 明確回傳錯誤狀態與錯誤碼，絕不靜默切換至關鍵字規則引擎。
4. **敏感資料隔離**：送往 Ollama 的上下文僅包含「已核准的 Schema 元數據結構（表名、欄位名、型別、候選維度、維表元資訊）」與「用戶對話文本」，不包含連線密碼、Token 或任何實際流水明細；日誌不記錄密鑰與原始事件資料。

## 2. 版本化特徵開發 Skill 契約

Skill 存放於 `platform-feature-center/src/main/resources/skills/bdp-feature-dev-skill-v1.json`，由 `FeatureDevSkillRegistry` 載入並計算 SHA-256 摘要供審計追蹤：

- **基本標識**：`skillId = "bdp-feature-dev"`、`skillVersion = "1.0.0"`、`contractVersion = "v1"`。
- **系統規則約束**：
  1. 模型只可輸出符合 `responseJsonSchema` 的 JSON，嚴禁輸出 Groovy、Python、SQL 程式碼。
  2. 只能選用系統提示中動態注入的核准 Kafka 數據源、欄位清單、`candidateDimensions` 與 `HBASE_LOOKUP` 維表。
  3. 多輪修訂時須以 `currentIntent` 為基準進行增量更新（例如：保留既有 `dimensions` 僅修改視窗天數，或在保留原有出金條件下增加 `channel` 與匯率換算）。
  4. 若用戶提及任何**不在核准欄位清單中的過濾條件或欄位**（例如要求排除失敗訂單／只要成功訂單，但 `fin_ledger` 僅有 `user_id, currency, channel, amount, biz_type, event_time` 而無狀態欄），**必須**輸出 `action = "CLARIFY"` 或 `"REJECT"`，並於 `unsupportedConstraints` 明列缺失欄位與原因，不得假裝已過濾或臆造欄位名稱。
- **結構化輸出 Schema**：
  - `action`: `"PRODUCE_INTENT" | "CLARIFY" | "REJECT"`
  - `assistantReply`: 給用戶的回覆、追問或拒絕說明
  - `clarificationQuestions`: `string[]`
  - `unsupportedConstraints`: `{ requestedConcept, missingFieldOrCapability, reason }[]`
  - `intent`: `{ sourceDatasourceCode, sourceTable, dimensions[], metricType, amountField, windowType, windowValue, windowUnit, filterBizType, additionalFilterFields[], useFxConversion, fxLookupCode, targetCurrency, storageType, targetTable, featureName }`

## 3. 程式端雙重校驗（`StructuredIntentValidator`）

即使模型輸出合乎 JSON Schema，仍須通過確定性 Java 程式校驗：
1. **模型回報不支援約束檢查**：只要 `unsupportedConstraints` 非空或 `action != "PRODUCE_INTENT"`，直接進入 `NEEDS_CLARIFICATION` 或 `REJECTED`，絕不編譯草稿。
2. **缺欄位防呆雙重防線**：針對訂單成功／失敗狀態過濾等高風險語意（例如用戶輸入包含「排除失敗」「只要成功」「成功訂單」「failed」「order_status」等），若目標 Kafka 表的 `schemaMetadata.fields` 中不存在狀態類欄位（如 `status`、`order_status`、`tx_status`、`state`、`is_success`），即使模型誤回 `PRODUCE_INTENT`，伺服端校驗器仍強制攔截並轉為 `NEEDS_CLARIFICATION`，明確告知目前表缺少狀態欄位而無法過濾。
3. **資產與欄位白名單**：
   - `sourceDatasourceCode` 必須命中 ACTIVE `KAFKA` 資產；
   - `dimensions` 每一項均須在該資產 `candidateDimensions` 白名單內且至少 1 項；
   - `amountField` 與 `additionalFilterFields` 均須存在於 `schemaMetadata.fields`；
   - `metricType` 限 `{SUM, COUNT, MIN, MAX, VARIANCE, STDDEV, DOD, MOM, YOY}`；
   - `windowType` 限 `{LIFETIME, ROLLING, TUMBLING, PERIOD_COMPARE}`，換算後 `windowSizeSeconds` 在合法範圍內（`ROLLING`/`TUMBLING` 必須 `> 0` 且 `<= 365 * 86400`）；
   - `useFxConversion == true` 時必須命中 ACTIVE `HBASE_LOOKUP` 資產（如 `dim_fx_rate`），否則拒絕／追問；
   - `filterBizType` 僅允許核准業務類型（如 `WITHDRAW`、`DEPOSIT` 或空值）。

## 4. 確定性編譯器與語義一致性修補

針對既有 `FeatureScriptGeneratorService` 與 `FeatureOnboardingService` 盤點出的語義缺口，本設計一併修補：
1. **`windowSizeSeconds` 完整貫穿**：
   - `CoreLogicSummary` 新增 `windowSizeSeconds` 以及 AI 追蹤欄位（`providerId`、`modelName`、`skillVersion`、`dialogueSessionId`、`dialogueTurnIndex`）。
   - `GeneratedFeatureBundle` 攜帶解析後之 `windowSizeSeconds`，`FeatureOnboardingService.confirmDraft(...)` 優先採用已編譯值落庫，避免 `ROLLING` 7 天（`604800`s）或 30 天（`2592000`s）因未顯式傳入而落為 `null` 導致 Flink `TimeBucketWindowView` 回退成 1 天。
2. **Python 離線腳本 `ROLLING` 視窗與實際匯率欄位一致**：
   - `CONFIG_HEADER` 寫入 `"window_size_seconds"` 與實際 `"fx_lookup_table"`、`fx_qualifier`。
   - 當 `windowType == "ROLLING"` 且 `windowSizeSeconds > 0` 時，`build_baseline_sql` 自動加入 `AND t.event_time > {int(cutoff_ts) - int(CONFIG_HEADER['window_size_seconds']) * 1000}`，與 Flink `TimeBucketWindowView` 及 `FeatureInspectionService` 毫秒時間戳語義完全對齊。
   - `buildFormulaDescription` 與 Python SQL 均採用 HBase 維表實際 `qualifiers[0]`（例如真實環境為 `usd_rate`，測試環境為 `rate_usd`），不再硬編碼欄位名。
3. **確定性特徵編碼區分視窗**：
   - 經由 `compileFromStructuredIntent(...)` 產出之 `featureCode` 自動附加視窗後綴（如 `_7d`、`_30d`、`_lifetime`），便於區分 7 天與 30 天特徵草稿。
4. **雙軌並存**：
   - `POST /api/v1/features/draft` 保持原有規則模板引擎行為（`generationMode = "RULE_TEMPLATE_ENGINE"`），不破壞既有 API 與測試；
   - `POST /api/v1/ai/sessions/{id}/turns` 經 LLM 意圖＋確定性編譯產出草稿（`generationMode = "AI_STRUCTURED_COMPILER"`），並寫入 `FeatureOnboardingService` `draftStore`（`DRAFT_REVIEW`），完全沿用既有 AST 預檢與人工確認上線閘門。

## 5. 多輪會話管理與 API 契約（`/api/v1/ai/*`）

- `GET /api/v1/ai/status`：回報目前 Provider、模型名稱、Loopback 狀態、連通性、Skill ID／版本／雜湊與每會話輪數上限。
- `POST /api/v1/ai/sessions`：建立隔離會話（UUID `sessionId`），互不串流上下文；記憶體會話表採用有界容量與 TTL 淘汰。
- `GET /api/v1/ai/sessions/{sessionId}`：取得該會話有界歷史、最新結構化意圖與草稿資訊。
- `POST /api/v1/ai/sessions/{sessionId}/turns`：執行單輪對話（超過有界輪數則拒絕或提示重置），回傳 `status`（`READY_FOR_DRAFT` | `NEEDS_CLARIFICATION` | `REJECTED`）、`assistantReply`、`clarificationQuestions`、`unsupportedConstraints`、`validationIssues`、`structuredIntent`、`compiledDraftRequest`、`draft`、模型與 Skill 追蹤資訊及耗時。模型不可用或輸出無效時回傳 HTTP `503`／`502` 與結構化 `ApiResponse` 錯誤碼。
- `POST /api/v1/ai/sessions/{sessionId}/reset`：清空該會話歷史、已累積意圖與草稿參考。

## 6. 平行隔離驗收環境與正式接入路由方案

### 6.1 本輪平行驗收環境（零干擾現有服務）
- **隔離後端 `127.0.0.1:18280`**：新增 `application-ai-sandbox.yml`（Profile: `ai-sandbox`），綁定 `127.0.0.1:18280`，使用記憶體 H2 資料庫，`bdp.seed.components.enabled=false`，由 `@Profile("ai-sandbox")` 的 `AiSandboxFixtureInitializer` 僅於 H2 植入與線上 `18080` 結構一致的 4 筆只讀元數據資產（`kafka_fin_ledger_rt`、`doris_demo_fin_ledger`、`hbase_rt_feature_store`、`dim_fx_rate` 含 `usd_rate`）。不連線 MySQL、不啟動實時探針、不影響 `18080` 與 Flink。
- **隔離前端建置與預覽 `127.0.0.1:18281`**：於 `platform-ui/package.json` 新增 `"build:ai": "tsc && vite build --outDir dist-ai"`，保留 `platform-ui/dist` 完全不動；擴充 `scripts/preview_ui_server.py` 支援 `--dist-dir` 與 `--ai-api-base`，以 `python scripts/preview_ui_server.py --port 18281 --dist-dir platform-ui/dist-ai --api-base http://127.0.0.1:18280` 供驗收。

### 6.2 正式環境安全接入與單實例閉環方案（本輪不切流）
為確保 AI 會話（`/api/v1/ai/*`）、草稿審核（`/api/v1/features/draft*`）、AST 手動預檢（`/api/v1/features/validate`）與確認上線（`/api/v1/features/draft/{id}/confirm`）在**同一個應用實例**閉環運作，且徹底移除任何跨進程降級模板重建的風險：
- **平行獨立實例（驗收與預演，零影響線上 `18080`／`18181`／Flink）**：
  - 透過 Maven profile `ai-sandbox-jar` 產出獨立 JAR `platform-server/target/platform-server-ai-sandbox.jar`（完全不觸碰 `18080` 正在執行的 `platform-server-1.0.0-SNAPSHOT.jar`）。
  - 使用 `scripts/start_ai_sandbox.ps1` 以隔離 H2 資料庫啟動 `127.0.0.1:18280` + `127.0.0.1:18281`（`dist-ai`），同一進程處理 AI 對話、草稿修訂、預檢與審核。
- **正式環境維護視窗部署（同一實例切流）**：
  - 待 Codex 驗收核准後，於維護視窗內將同源新版 `platform-server` JAR 部署至 `18080`（設定 `BDP_AI_PROVIDER=ollama`、`BDP_AI_OLLAMA_BASE_URL=http://127.0.0.1:11434`、`BDP_AI_OLLAMA_MODEL=qwen3.5:4b`），並將 `platform-ui/dist-ai` 發布為前端入口；回滾僅需將 `BDP_AI_PROVIDER=disabled` 或切回舊版 JAR 與 `dist`。
