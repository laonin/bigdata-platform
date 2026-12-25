# 提案：正式環境單一實例 AI 接入、MySQL 歷史對話持久化與特徵知識庫（production-ai-history-knowledge）

## 變更背景與動機

目前 Tailscale 預覽指向隔離的 H2 AI 測試實例（`18481 -> 18480`），因此頁面空清單誤顯示為 `0/4` 且無正式組件／作業／特徵，且 AI 對話會話與草稿僅存於記憶體、受 60 分鐘與 12 輪上限約束，服務重啟或切頁後無法延續；同時平臺尚未將已確認特徵持久化為可檢索的特徵知識庫，導致用戶與 AI 無法查詢既有特徵清單與精確口徑。

本變更針對正式 MySQL 環境提供單一 Spring Boot 應用實例方案（AI 對話、草稿審核、元數據、運維探針同後端），新增可重入 MySQL V2 DDL，將 AI 對話歷史、草稿快照與已確認特徵知識庫持久化至 MySQL，並強化前端四語歷史續聊、知識庫檢索與空清單正確顯示，最後以獨立打包產物（`platform-server-ai-live.jar` 與 `platform-ui/dist-live`）交付給 Codex 審查與正式部署切流。

## 變更範圍

### 包含範圍
1. **單一正式 MySQL 實例就緒與空清單顯示修補**：
   - 新增正式 AI 啟動設定檔 `application-prod-ai.yml`（沿用既有 MySQL/Flink/Doris/HBase 環境變數，`server.address=127.0.0.1`、`bdp.seed.components.enabled=false`、`spring.jpa.hibernate.ddl-auto=validate`，僅用本機 Ollama `qwen3.5:4b` 與 `bdp-feature-dev@1.1.0`）。
   - 修正 `App.tsx` 與 `ClusterOpsPage.tsx` 空組件清單顯示邏輯：當無組件資產時顯示「未設定／尚無資料」，不再誤顯示 `0 / 4` 或「所有組件運行正常」。
2. **可重入 MySQL V2 Schema（`sql/V2__ai_dialogue_and_feature_knowledge.sql`）與事務持久化**：
   - 僅含 `CREATE TABLE IF NOT EXISTS` 之 InnoDB `utf8mb4` 新表（`bdp_feature_ai_session`、`bdp_feature_ai_turn`、`bdp_feature_draft`、`bdp_feature_knowledge`），絕不 `DROP`、`ALTER` 或修改任何既有表與資料。
   - AI 對話列表、完整各輪訊息與時間戳、追問、約束、已校驗結構化意圖、來源偏好與必要草稿快照全部事務持久化，含樂觀鎖（`@Version`）防並發覆寫。
   - 持久化歷史不受 60 分鐘／12 輪限制（模型上下文窗口仍維持有界最近 N 輪）；前端「重置」改為「新對話」，絕不刪除舊歷史；服務重啟、刷新或切頁後可自動恢復並續聊、開啟草稿與執行 AST 預檢。
   - 嚴格擁有者隔離：無登入時由後端核發隨機 `HttpOnly` Cookie（`BDP_AI_OWNER`，資料庫僅存 SHA-256 雜湊）驗證隔離，他人不可讀取或續寫；若啟用可信本機 Tailscale 身分標頭須明示開關且僅限 Loopback 來源，絕不信任任意轉傳標頭。資料庫與日誌絕不保存密鑰、連線字串或 raw datasource metadata。
3. **可查詢、可重建的特徵知識庫（MySQL `bdp_feature_knowledge`）**：
   - 僅同步已確認入庫（`bdp_feature_meta`）的特徵（含既有 3 筆與後續確認上線／狀態更新之特徵），冪等 Upsert、支援完整重建且絕不被未確認草稿污染。
   - 保存編碼、名稱、來源、維度、指標／公式、視窗、過濾、回溯策略、目標儲存、狀態、版本與時間等實際欄位；絕不保存憑證、原始腳本或業務流水。
   - 提供 `/api/v1/knowledge/features` 搜尋／詳情／重建 API、前端四語「知識庫」搜尋與詳情介面，以及 AI 檢索真實既有特徵摘要（詢問「有哪些特徵」或按編碼查詢口徑時回傳 `KNOWLEDGE_ANSWER` 真實結果，不臆造亦不誤生成草稿）。
4. **隔離打包產物與自動化驗證**：
   - 獨立產出 `platform-server/target/platform-server-ai-live.jar`（使用 Maven `-am` 確保依賴最新）與 `platform-ui/dist-live`，嚴禁修改 `dist`、`dist-ai`、`platform-server-1.0.0-SNAPSHOT.jar`、`platform-server-ai-sandbox.jar` 及任何運行中服務或正式資料庫。
   - 於 H2（含 V1+V2 DDL `ddl-auto=validate` 驗證）、Mock LLM 與隔離 `127.0.0.1:18280/18281` 完成後端 JUnit、真實本機 Ollama 與無頭 Edge 四語／手機回歸驗證。

### 不包含範圍
- 不連線或修改正式 MySQL、不執行正式部署／SQL／切流、不觸碰 `18080`/`18181`/`18480`/`18481`/`11434`/`18580`/`18581`、不改 Tailscale、不讀取 `.env` 或輸出密鑰、不執行正式 confirm 或動 Flink，不歸檔本次變更。
