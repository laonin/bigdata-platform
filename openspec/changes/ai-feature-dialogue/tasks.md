# 實作任務清單：ai-feature-dialogue

## 1. 版本化 Skill 與本地 LLM Provider SPI
- [x] 1.1 建立版本化特徵開發 Skill 資源檔（`platform-feature-center/src/main/resources/skills/bdp-feature-dev-skill-v1.json`）與 `FeatureDevSkillRegistry`，載入規則提示、JSON Schema 契約、版本號與 SHA-256 追蹤摘要
- [x] 1.2 實作可插拔 `FeatureLlmProvider` SPI、`AiProperties`、`DisabledFeatureLlmProvider` 與 `OllamaFeatureLlmProvider`（原生 `/api/chat`、`stream: false`、`think: false`、`format` JSON Schema、Loopback-only 強制檢查、逾時與誠實錯誤分類）

## 2. 結構化意圖校驗、確定性編譯器與多輪對話 API
- [x] 2.1 實作結構化意圖與多輪對話 DTO（`StructuredFeatureIntent`、`AiDialogueTurnRequest`、`AiDialogueTurnResponse`、`AiSessionResponse`、`AiStatusResponse` 等）及 `StructuredIntentValidator`（白名單欄位／維度／維表／指標／視窗校驗，對缺失欄位如訂單狀態強制追問或拒絕）
- [x] 2.2 補強 `FeatureScriptGeneratorService` 與 `FeatureOnboardingService`：新增 `compileFromStructuredIntent(...)` 與 `registerCompiledDraft(...)`，補齊 `CoreLogicSummary` 追蹤欄位與 `windowSizeSeconds` 貫穿、Python `ROLLING` 時間下界與實際匯率 qualifier 一致性，並保留原規則模板手動入口
- [x] 2.3 實作 `AiFeatureDialogueService` 與 `AiFeatureDialogueController`（`/api/v1/ai/status`、`/sessions`、`/sessions/{id}`、`/sessions/{id}/turns`、`/sessions/{id}/reset`），落實會話隔離、有界歷史、跨輪上下文保留修訂、重置與敏感資料零外洩
- [x] 2.4 新增無副作用平行驗收設定檔 `application-ai-sandbox.yml`（`127.0.0.1:18280` + H2 隔離元數據 Fixture）與 `PlatformSeedInitializer` 條件開關，並在 `scripts/preview_ui_server.py` 擴充向下相容之 `--dist-dir` 與 `--ai-api-base` 分流參數

## 3. 四語響應式多輪 AI 對話前端與隔離建置
- [x] 3.1 擴充前端型別（`platform-ui/src/types/api.ts`）、API 客戶端（`platform-ui/src/api/client.ts`）與四語字典（`zhTW.ts`、`zhCN.ts`、`ja.ts`、`en.ts`）
- [x] 3.2 改造 `platform-ui/src/pages/FeatureStudioPage.tsx`，新增桌機／手機響應式「AI 對話工作台」（多輪對話、模型與 Skill 版本追蹤、追問／拒絕／離線誠實提示、重置、草稿確認單與 AST 預檢銜接）並保留明確的「規則模板（手動）」分頁
- [x] 3.3 於 `platform-ui/package.json` 新增 `build:ai`（`tsc && vite build --outDir dist-ai`）並完成隔離建置，確認 `platform-ui/dist` 完全未受影響

## 4. 自動化測試、真實模型驗收與嚴格校驗
- [x] 4.1 編寫並通過後端隔離 JUnit 測試（Mock LLM 多輪三步修訂、缺狀態欄位攔截、Provider 切換與離線／無效 JSON 錯誤處理、會話隔離與重置、確定性編譯語義一致性與 AST 預檢）並確保全模組既有測試回歸通過
- [x] 4.2 啟動隔離 `127.0.0.1:18280` 後端並對真實本機 Ollama（`127.0.0.1:11434` / `qwen3.5:4b`）執行三輪驗收對話（「近7天按用戶出金金額」→「換算USD關聯既有匯率表、增加渠道分組」→「改30天保留維度」）及缺欄位防呆測試，留存請求／回應證據
- [x] 4.3 啟動隔離 `127.0.0.1:18281` 預覽（`dist-ai`）並執行無頭 Edge CDP 瀏覽器測試（`320/390/430/768/1440` 無橫滾、四語切換、真實模型回合 + Mock 錯誤／拒絕／確認流程回歸），產出截圖與驗收報告
- [x] 4.4 勾選完成所有任務並通過 `openspec validate ai-feature-dialogue --strict --json`（不歸檔），核對 `18080`、`18181`、`platform-ui/dist` 與 Flink 作業完全未受影響

## 5. Codex 獨立審查缺口修補與語義強化（Skill v1.1.0）
- [x] 5.1 升級版本化特徵開發 Skill 至 `bdp-feature-dev@1.1.0`（精簡純文字、禁止 Markdown 星號與長篇截斷、強化篩選 vs 分組與 USD 限定規則），並實作後端四語結構化純文字確認摘要產生器
- [x] 5.2 強化 `StructuredIntentValidator` 通用跨語種（中繁簡英日）程式端護欄：攔截未支援的精確欄位條件（渠道值篩選、單幣種篩選、金額門檻、成功/失敗狀態過濾）、非 USD 目標幣種（EUR/JPY 等）、非數值度量欄位、`targetTable` 白名單、`COUNT` 搭配匯率及語義不一致之 `PERIOD_COMPARE`/`TUMBLING`
- [x] 5.3 對齊即時與離線語義：統一 Groovy/Python/對數服務之 FX 規則（`USD`/`USDT` 為 `1.0`、非 USD 缺匯率統一按 `0.0` 且摘要明示）、Python 排除 `NULL` 維度、Python `ROLLING` 下界精確對齊 Flink `TimeBucketWindowView` 分桶起點（含等於）並補寫邊界單元測試
- [x] 5.4 修補草稿與會話生命週期：追問／拒絕／錯誤／送出中清除或禁用舊草稿、移除前端 `DRAFT_NOT_FOUND` 模板降級與 `reviseDraft` 吞錯誤報成功、於會話 reset/TTL/容量淘汰時清理關聯未確認草稿
- [x] 5.5 精簡手機端 `390x844` 首屏 AI 對話佈局（折疊技術詳情與範例，確保初始輸入框與發送鈕在底欄上方可見），重建 `platform-ui/dist-ai` 並確認 `platform-ui/dist` 未改動
- [x] 5.6 改進 `scripts/start_ai_sandbox.ps1`（使用獨立打包之 `platform-server-ai-sandbox.jar` 與 `-WindowStyle Hidden`，絕不覆寫 `18080` 使用中之 JAR），重跑 JUnit、真實本機 Ollama 全場景（含三項審查必修反例與金額門檻）及無頭 Edge 瀏覽器驗證（含 390 首屏幾何斷言、四語、追問清舊稿與純 Mock 確認），並通過 OpenSpec strict 驗證

## 6. R186 維度輸入與對數核對
- [x] 6.1 驗證新模板、離線與對數排除純空白分組，保留非空鍵與既有資料。見 docs/ux-review/r186。
- [x] 6.2 維度查詢在欄位旁提示、避免舊查詢誤認為新結果，驗收四語兩尺寸。見 docs/ux-review/r186-ui。
