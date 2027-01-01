# 技術設計：正式環境單一實例 AI 接入、MySQL 歷史對話持久化與特徵知識庫

## 1. 單一正式實例架構與部署模型

為消除測試環境（H2）與正式環境（MySQL）分離造成的狀態割裂與草稿跨進程問題，本設計採用**單一 Spring Boot 應用實例**同時承載：
- `/api/v1/ops/*`（組件健康探針）
- `/api/v1/datasources/*`（數據源元數據）
- `/api/v1/jobs/*`（計算作業管理）
- `/api/v1/features/*`（特徵草稿、AST 預檢、人工確認、查值、對數）
- `/api/v1/ai/*`（本地 Ollama 多輪對話、歷史列表、續聊、新對話）
- `/api/v1/knowledge/features/*`（已確認特徵知識庫檢索、詳情、冪等重建）

新增 `platform-server/src/main/resources/application-prod-ai.yml`（Profile：`prod-ai`）：
- `server.address: 127.0.0.1`、`server.port: ${BDP_SERVER_PORT:18580}`
- 沿用既有 MySQL / Doris / HBase / Kafka / Flink 環境變數，`spring.jpa.hibernate.ddl-auto: validate`
- `bdp.seed.components.enabled: false`（不寫入種子組件）
- `bdp.ai.provider: ollama`、`bdp.ai.ollama.base-url: http://127.0.0.1:11434`、`bdp.ai.ollama.model: qwen3.5:4b`、`bdp.ai.skill.resource-path: classpath:skills/bdp-feature-dev-skill-v1.1.json`
- `bdp.knowledge.sync-on-startup: true`（啟動時冪等同步既有 `bdp_feature_meta` 至 `bdp_feature_knowledge`）

## 2. MySQL V2 資料表設計與安全原則

SQL 腳本位於 [sql/V2__ai_dialogue_and_feature_knowledge.sql](file:///<repo-root>/sql/V2__ai_dialogue_and_feature_knowledge.sql)，全部採可重入 `CREATE TABLE IF NOT EXISTS ... ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci`：
1. **`bdp_feature_ai_session`**：持久化會話清單、擁有者雜湊 `owner_key`、標題、狀態（`ACTIVE`/`ARCHIVED`）、偏好來源、已校驗 `current_intent_json`、`current_draft_id`、`turn_count`、`last_message_at` 與樂觀鎖 `opt_version`。
2. **`bdp_feature_ai_turn`**：持久化完整各輪對話（`UNIQUE(session_id, turn_index)`），包含 `user_message`、`status`、`assistant_reply`、追問、約束、校驗問題、`structured_intent_json`、`draft_id`、模型與 Skill 版本、耗時與時間戳。持久化總輪數與保存時間無 60 分鐘／12 輪限制；送往本地 Ollama 的提示詞上下文仍維持有界滑動視窗（預設最近 6 輪）。
3. **`bdp_feature_draft`**：持久化 `DRAFT_REVIEW`/`CONFIRMED`/`DISCARDED` 草稿快照（僅保存校驗後的 `FeatureDraftRequest` 必要欄位、`CoreLogicSummary`、Groovy/Python 腳本與 `ScriptValidationResult`，**不保存** `CrossSourceMetadataContext` raw metadata 或連線密鑰），服務重啟後仍可直接開啟草稿、微調並執行 AST 預檢與人工確認。
4. **`bdp_feature_knowledge`**：以 `UNIQUE(feature_id)` 與 `UNIQUE(feature_code)` 確保冪等 Upsert，僅同步 `bdp_feature_meta` 已確認特徵之結構化摘要與檢索詞，**絕不**寫入未確認草稿、資料庫憑證、連線字串、原始腳本或業務流水。

## 3. 擁有者隔離與信任邊界（`AiOwnerIdentityResolver`）

1. **預設模式（無登入，同瀏覽器穩定隨機 Cookie）**：
   - 伺服端檢查請求 Cookie `BDP_AI_OWNER`（須符合安全格式 `[A-Za-z0-9_-]{24,64}`）。
   - 若缺失或無效，伺服端以 `SecureRandom` 產生 32-byte URL-safe 隨機權杖並下發 `Set-Cookie: BDP_AI_OWNER=<token>; Path=/; HttpOnly; SameSite=Lax; Max-Age=31536000`（HTTPS 請求附帶 `Secure`）。
   - 資料庫僅存放 `cookie:<SHA-256 前 32 hex>`，不存放明文權杖；所有會話讀取／續聊／列表／草稿載入均於伺服端比對 `owner_key`，不符即回傳 `403 AI_SESSION_FORBIDDEN`。
   - 反向代理腳本 [preview_ui_server.py](file:///<repo-root>/scripts/preview_ui_server.py) 同步轉發請求 `Cookie` 與回應 `Set-Cookie`。
2. **可選 Tailscale 身分信任邊界（預設關閉 `bdp.ai.owner.trust-tailscale-header=false`）**：
   - 僅當伺服端明確設定 `bdp.ai.owner.trust-tailscale-header=true` **且** TCP 來源 `remoteAddr` 嚴格為 Loopback（`127.0.0.1` 或 `::1`）時，才採信由本機 Tailscale Serve 注入的 `Tailscale-User-Login`（正規化為 `ts:<lowercase_login>`）。
   - **安全邊界**：絕不信任 `X-Forwarded-User`、`X-User-Id` 或來自非本機位址的任何轉傳標頭；若啟用 Tailscale 標頭模式，必須確保僅 Tailscale Serve 可連向該本機埠且外部不可直連覆寫標頭。

## 4. 特徵知識庫同步、重建與 AI 檢索

- **自動冪等同步**：
  - `FeatureOnboardingService.confirmDraft(...)` 與 `handleLoadAck(...)` 成功後自動呼叫 `FeatureKnowledgeService.syncFeature(entity)`；
  - 系統啟動（`ApplicationReadyEvent`，可透過 `bdp.knowledge.sync-on-startup` 控制）自動執行 `rebuildAll()`，將既有 3 筆正式特徵冪等同步至 `bdp_feature_knowledge`，不產生重複記錄亦不納入未確認草稿。
- **API 介面（`/api/v1/knowledge/features`）**：
  - `GET /api/v1/knowledge/features?q=&status=&limit=50`
  - `GET /api/v1/knowledge/features/{featureCode}`
  - `POST /api/v1/knowledge/features/rebuild`
- **AI 對話知識庫檢索（`status = "KNOWLEDGE_ANSWER"`）**：
  - 當用戶詢問既有特徵清單或指定特徵編碼口徑（如「目前有哪些特徵」「查看 `user_currency_usd_withdraw_sum` 口徑」「list existing features」），後端先檢索 `bdp_feature_knowledge` 真實記錄，直接組裝無幻覺、純文字四語回答並附帶 `referencedKnowledge` 清單，回傳 `status = "KNOWLEDGE_ANSWER"`、`draft = null`，不臆造不存在的特徵，亦不誤生成草稿。

## 5. 前端改造與隔離產物

- **空清單修正**：`ClusterOpsPage.tsx` 與 `App.tsx` 於 `components.length === 0` 時顯示四語「未設定組件／尚無資料」，不顯示 `0/4` 亦不誤報「所有組件運行正常」。
- **AI 歷史列表與知識庫 UI**：
  - 實時特徵頁提供四個分頁：「特徵清單」「AI 對話工作台」「特徵知識庫」「規則模板（手動）」。
  - AI 對話工作台支援桌機側欄／手機（含 iPhone 390px）歷史抽屜、切換歷史會話、繼續對話、點擊「新對話」保留舊歷史、刷新與切頁自動恢復上次會話與草稿（`localStorage` 僅記錄 `sessionId`，權限仍由後端 Cookie 驗證）。
  - 特徵知識庫分頁支援四語關鍵字搜尋、狀態篩選、詳情檢視（來源、維度、公式、視窗、過濾、回溯策略、版本與同步時間）與一鍵重建索引。
- **獨立打包**：
  - 後端 Maven profile `ai-live-jar`：`mvn -pl platform-server -am -Pai-live-jar package -DskipTests` → `platform-server/target/platform-server-ai-live.jar`
  - 前端：`npm run build:live` → `platform-ui/dist-live`

## 6. R228–R233 受控快速 CLI 模型路由、多輪追問收斂、預檢快取與無 DDL 特徵版本快照

1. **停用本機高功耗批次推理並全面打通受控快速 CLI 子模型（`#15`、`#31`）**：
   - 鑒於本機 GPU 連續執行 9B 模型批次推理易觸發主機溫控／功耗保護斷電，生產與驗收流程停用本機 Ollama 批次壓測（保留可插拔配置相容，`bdp.ai.local-cli.enabled` 預設 `false`），全面打通三類受控本機 CLI 快速子模型白名單（`^[a-zA-Z0-9._-]{1,64}$`，禁止 `-` 開頭旗標注入）：
     - `agy`：`gemini-4-neon-low`、`gemini-helium-low`、`gemini-4-hydrogen-low`、`claude-sonnet-5-5-low`、`gemini-4-neon-medium`（以 `--input-format stream-json --output-format stream-json --print= --model <model>` 空目錄無工具沙箱呼叫）。
     - `codex-cli`：`gpt-5.1-codex-mini`、`o4-mini`（支援 Windows `%LOCALAPPDATA%\OpenAI\Codex\bin\*` 自動探索與 `-m <model>`）。
     - `claude-cli`：`haiku`、`sonnet`（`--model <model>`）。
   - `AiRuntimeConfigService` 按環境持久化供應商與快速子模型設定；`ModelConsent` 同時綁定 `provider`、`modelName` 與來源／輸出／HBase 查找表之 Schema 及配置版本，任何漂移或子模型切換均強制回傳 `412 AI_MODEL_ROUTE_CHANGED` 要求重新確認外送範圍且零外呼。
2. **多輪追問語義、詞界消歧與三維度聯合分組對齊（`#14`）**：
   - 修正「提現在最近 N 日」中文詞界切分，避免「提現＋在」誤觸「現在」截止條件；統一首輪草稿 `@window-review-v1` 診斷綁定，使改天數、改總額／極值、取消換匯改按原幣分組三類追問達成 `60/60` 精確產稿且 `96/96` 越界限制具體說明攔截。
   - `JointDimensionReconciler` 補齊三維度（如 `user_id + channel + currency`）聯合聚合對齊，並於確認草稿時複核來源候選維度，若已被移除則回傳 `409 DIMENSION_INVALIDATED`。
3. **確定性 AST 預檢快取與 `bdp_system_state` 無 DDL 特徵歷史版本回退（`#21/#23`、`#24`）**：
   - `ScriptPreFlightValidator` 新增有界 256 筆 SHA-256 確定性 AST 校驗快取（不快取暫態執行失敗並回傳防禦性拷貝），消除 `confirmDraft` / `rollbackFeature` 持有 `bdp_environment` `FOR UPDATE` 鎖期間重跑外部 `python` 子進程造成的併發鎖超時。
   - 為維持 Flyway `V1..V7` 零 DDL 變更且確保 `bdp_feature_draft` 100% 僅存放純草稿列，特徵確認與重建之不可變歷史版本快照以 `state_key = FEAT_VER::{envId}::{featureId}::{version}`（`gz:<Base64 GZIP JSON>`）獨立儲存於 `bdp_system_state`，支援雙腳本與摘要差異比對、過期基版 `409`、審批理由必填 `400`、單調升版 `ROLLBACK (restoredFromVersion)` 及離線回補失敗 `502` 原子恢復前版。
