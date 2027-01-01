# 實作任務清單：production-ai-history-knowledge

## 1. 可重入 MySQL V2 DDL 與 JPA 持久化模型
- [x] 1.1 建立可重入 MySQL V2 DDL（`sql/V2__ai_dialogue_and_feature_knowledge.sql`），僅含 `CREATE TABLE IF NOT EXISTS` InnoDB `utf8mb4` 新表（`bdp_feature_ai_session`、`bdp_feature_ai_turn`、`bdp_feature_draft`、`bdp_feature_knowledge`），不觸動既有 V1 表與資料
- [x] 1.2 建立對應 JPA Entities（含樂觀鎖 `@Version`）與 Spring Data JPA Repositories，並透過 H2 載入 V1+V2 DDL 執行 `ddl-auto=validate` 驗證零型別偏差

## 2. 擁有者隔離、持久化 AI 會話與草稿服務
- [x] 2.1 實作 `AiOwnerIdentityResolver`（隨機 `HttpOnly` Cookie `BDP_AI_OWNER` + SHA-256 `owner_key` 伺服端驗證隔離；可選受限於 Loopback 的 Tailscale 標頭開關，預設關閉，絕不信任任意轉傳標頭）及 `preview_ui_server.py` Cookie 雙向轉發
- [x] 2.2 改造 `FeatureOnboardingService` 將草稿持久化至 `bdp_feature_draft`（不保存 raw metadata 或密鑰），支援服務重啟後續開草稿、編輯、AST 預檢與審核確認，同時保留既有 API 與測試相容
- [x] 2.3 改造 `AiFeatureDialogueService` 與 `AiFeatureDialogueController` 落實 MySQL 事務持久化歷史列表（`GET /api/v1/ai/sessions`）、完整各輪訊息與時間戳、無 60min/12 輪存儲上限（模型上下文維持有界）、非破壞性新對話與擁有者權限攔截（`403`）

## 3. MySQL 特徵知識庫與 AI 既有特徵檢索
- [x] 3.1 實作 `FeatureKnowledgeService` 與 `FeatureKnowledgeController`（`GET /api/v1/knowledge/features`、`GET /api/v1/knowledge/features/{featureCode}`、`POST /api/v1/knowledge/features/rebuild`），於啟動、確認上線與 Flink ACK 狀態變更時冪等同步既有與新增已確認特徵（絕不納入草稿、憑證、原始腳本或流水）
- [x] 3.2 整合 AI 對話知識庫檢索（`status = "KNOWLEDGE_ANSWER"`、`draft = null`），支援詢問既有特徵清單與按編碼查詢口徑，不臆造、不誤生成草稿、不送憑證／原始腳本／流水給模型
- [x] 3.3 新增正式單一實例設定檔 `platform-server/src/main/resources/application-prod-ai.yml`（`127.0.0.1`、`seed=false`、`ddl-auto=validate`、本機 Ollama `qwen3.5:4b` + `v1.1.0`）與獨立 Maven 打包 profile `ai-live-jar`（輸出 `platform-server-ai-live.jar`）

## 4. 四語響應式歷史清單、知識庫 UI、空清單修補與獨立建置
- [x] 4.1 修正 `App.tsx` 與 `ClusterOpsPage.tsx` 空組件清單誤顯示 `0/4` 問題，改以四語顯示「未設定／尚無組件資料」
- [x] 4.2 擴充前端型別、API 客戶端、四語字典與 `FeatureStudioPage.tsx`：新增桌機／手機（含 390px）AI 歷史列表、切換、繼續、新對話（不刪舊史）、刷新／切頁自動恢復、AI 知識庫回答卡片與獨立「特徵知識庫」四語搜尋與詳情分頁
- [x] 4.3 新增 `npm run build:live` 輸出至 `platform-ui/dist-live`，確認 `platform-ui/dist`、`platform-ui/dist-ai` 完全未改動

## 5. 隔離測試、獨立打包與 OpenSpec 嚴格校驗
- [x] 5.1 編寫並通過後端隔離 JUnit 測試（V1+V2 DDL `validate` 校驗、跨重啟持久化恢復草稿與預檢、擁有者 Cookie 隔離 `403`、並發更新、知識庫冪等同步／重建與草稿零污染、AI 知識庫問答與既有全部測試回歸）
- [x] 5.2 以 `-am` 獨立打包 `platform-server/target/platform-server-ai-live.jar` 並完成隔離 `127.0.0.1:18280/18281` 真實 Ollama 知識庫與續聊驗證 + 無頭 Edge 四語與 `390x844` 瀏覽器回歸（純 Mock 確認，零正式寫入）
- [x] 5.3 勾選全部任務並通過 `openspec validate production-ai-history-knowledge --strict --json`（不歸檔），核對所有既有服務、JAR、`dist`、`dist-ai` 完全未受影響並彙報部署資訊

## 6. R175 混合排序規則下的知識引用
- [x] 6.1 使用全新 MySQL 和原始遷移重現首輪對話 1267。列表與單筆共用跨環境、版本、狀態和文字一致性檢查，保留重建入口。驗收見 docs/ux-review/r175/matrix.md。

- [x] R178 區分明確時長和實際分桶，未確認或起點無法對齊時攔截。證據見 docs/ux-review/r178/matrix.md。

- [x] R179 保留已明示的方向、分組及折算，澄清實際時間邊界。證據見 docs/ux-review/r179/matrix.md。

- [x] R180 用核准來源和實際分組核對模型幣別澄清。證據見 docs/ux-review/r180/matrix.md。

- [x] R187 以當輪確認代替重打完整時間條件，見 docs/ux-review/r187/matrix.md。

- [x] R192 保留已明示的原幣分組並核對後續修改與編譯結果，見 docs/ux-review/r192/matrix.md。

- [x] R197 核對日窗轉分鐘的純規則對話與 UTC 分桶範例。見 docs/ux-review/r197/matrix.md。

- [x] R205 核對逐筆折算的自然語序、時窗、限制與後續改口，見 docs/ux-review/r205/matrix.md。

- [x] QA204-Undo 區分原句與編譯日窗整理稿，見 docs/ux-review/qa204-undo/matrix.md。

- [x] QA210 每日逐筆折算的詞彙與語序，含規則、來源不符及 H2 平台多輪驗收，見 docs/ux-review/qa210-phrases/matrix.md。

- [x] QA213 核對交易標題、時間標籤和成對換算片語。驗收見 docs/ux-review/qa213-phrases/matrix.md。

- [x] QA213 核對來源幣別、原額門檻與額外條件的澄清訊息及攔截。驗收見 docs/ux-review/qa213-filters/matrix.md。

- [x] QA213 日窗列示、交易方向更正及單日邊界。驗收見 docs/ux-review/qa213-day/matrix.md。

- [x] QA215 原始結算幣、折算前後門檻及範圍語序。驗收見 docs/ux-review/qa215/matrix.md。

- [x] #23 草稿版本衝突時按腳本核對並支援複製本機內容，見 docs/ux-review/qa216-scripts/matrix.md。

- [x] QA218 沿用有效版本的分組、方向及金額單位，逐項修改日數或聚合，見 docs/ux-review/qa218-edit/matrix.md。

- [x] QA218 核對原幣分組與取消折算，見 docs/ux-review/qa218-native/matrix.md。

- [x] QA218 驗證明確撤銷的歷史範圍，見 docs/ux-review/qa218-history/matrix.md。

- [x] QA218 分離篩選和指定的換算目標，見 docs/ux-review/qa218-filters/matrix.md。

- [x] QA220 #23 核對已保存的即時、離線聚合與摘要。已識別的差異須在預覽與登記前阻擋，手動修訂仍需重新複核。見 docs/ux-review/qa220-aggregation/matrix.md。

- [x] QA221 聚合替換、撤銷折算及重述維度的多輪核對，見 docs/ux-review/qa221-followup/matrix.md。

- [x] QA222 日數追問捷徑僅套用同綁定已核定前稿並核對修訂、保留原幣及其他條件，見 docs/ux-review/qa222-days/matrix.md。

- [x] R228–R230 修正「提現＋在」中文詞界切分、統一首輪草稿綁定診斷與三類多輪追問（改天數、改總額／極值、改原幣分組 `60/60`）及越界條件具體說明（`96/96`），並於隔離 TLS MySQL 雙帳號併發驗證同名異碼雙 `200` 與同碼競態 `[200, 409 FEATURE_DUPLICATE_CODE]`（`#21`、`#23`）。

- [x] R230–R233 受控整合本機 `agy`、`codex-cli`、`claude-cli` 快速子模型選單、按環境持久化及 `MAY_LEAVE` + `modelName` + 來源／輸出／HBase 查找表版本漂移同意重簽（`412` 零外呼，`#14`、`#15`），修復三維度（`user_id + channel + currency`）聯合聚合與失效維度 `409 DIMENSION_INVALIDATED`，通過跨 `agy` 快速模型 32 題合成隨機特徵與四方言 SQL 壓測（正向 `20/20`、越界攔截 `8/8`、SQL `4/4`，全程零呼叫本機 Ollama）。

- [x] R232–R233 為 `ScriptPreFlightValidator` 加入有界 256 筆 SHA-256 確定性 AST 快取消除環境鎖內子進程競爭，並於 `bdp_system_state`（`FEAT_VER::*` + GZIP）實作不污染 `bdp_feature_draft` 的不可變特徵版本快照、雙腳本差異比對、審批回退 `ROLLBACK` 與回補失敗 `502` 原子恢復（`#24`）。
