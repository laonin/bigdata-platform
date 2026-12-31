# persistent-ai-history Specification

## Purpose
定義基於 MySQL 事務持久化之多輪 AI 對話歷史、草稿快照保存、跨刷新／跨重啟續聊及擁有者隔離規範。

## ADDED Requirements

### Requirement: MySQL 事務持久化會話、各輪對話與草稿快照
系統 MUST 透過可重入 `CREATE TABLE IF NOT EXISTS` 之 MySQL InnoDB `utf8mb4` 資料表（`bdp_feature_ai_session`、`bdp_feature_ai_turn`、`bdp_feature_draft`）持久化 AI 對話清單、完整各輪訊息與時間戳、追問、約束、已校驗結構化意圖、來源偏好與必要草稿快照。

#### Scenario: 封存與待確認草稿的交易邊界
- **WHEN** 已開啟的 AI 草稿正在儲存或確認，原會話已封存或正由管理員封存
- **THEN** 系統 SHALL 在寫入交易內依序鎖定原會話與草稿，核對同環境、擁有者、活動狀態及當前草稿。先行提交的封存必須阻止後續草稿修改、正式確認與知識同步
- **AND** 已封存歷史在原讀權範圍內可查。無會話的手動草稿仍受原審核與版本規則保護

#### Scenario: 跨重啟與無時間／總輪數上限續聊
- **WHEN** 用戶進行多輪 AI 對話並產生草稿，隨後刷新頁面、切換分頁或重啟 Spring Boot 服務
- **THEN** 歷史對話與草稿快照 MUST 完整保留於 MySQL（不受 60 分鐘 TTL 或 12 輪總數上限清除）
- **AND** 用戶重開原會話時 MUST 可查看完整各輪記錄、繼續對話、開啟原草稿並執行 AST 預檢與審核
- **AND** 每次呼叫本地 Ollama 模型時，系統 MUST 仍維持有界上下文視窗（僅帶入最近 N 輪與已校驗意圖），且並發寫入 MUST 以樂觀鎖保護。

#### Scenario: 新對話保留舊歷史且不外洩敏感資訊
- **WHEN** 用戶在介面點擊「新對話」或建立新會話
- **THEN** 系統 MUST 建立新的活躍會話且不得刪除既有歷史對話記錄
- **AND** 資料庫與日誌中 MUST NOT 存放連線密鑰、憑證、連線字串或 raw datasource metadata。

### Requirement: 伺服端擁有者隔離與安全信任邊界
系統 MUST 在伺服端強制執行會話與草稿擁有者隔離，確保不同使用者或瀏覽器無法讀取或續寫他人對話。

#### Scenario: 無登入時以隨機 HttpOnly Cookie 隔離會話
- **WHEN** 用戶在無登入狀態下存取 `/api/v1/ai/*`
- **THEN** 伺服端 MUST 核發並驗證隨機 `HttpOnly` Cookie（`BDP_AI_OWNER`），於資料庫僅保存雜湊 `owner_key`
- **AND** 任何未攜帶相符擁有者憑證之請求存取他人會話 MUST 被拒絕（HTTP `403`），且系統 MUST NOT 信任任意用戶端轉傳標頭。

### Requirement: 需求與候選交易口徑一致
系統 SHALL 在產生可審稿件前核對使用者明示的分組、交易方向、窗口、聚合與折算。候選維度不能取代來源欄位映射。規則模式 MUST 僅接受完整吻合的需求，不得捨棄其他限定詞。

#### Scenario: 金額按原幣分組
- **WHEN** 要求原幣分組不換匯，模型未包含 currency，或提議折算
- **THEN** 系統要求釐清，不回傳可編譯稿件；符合需求時意圖及編譯結果都保留 currency、其餘分組與時間窗

#### Scenario: 筆數或條件修訂
- **WHEN** 明示不分幣別的筆數、增加分組或只修改天數
- **THEN** 不得自行換匯、增加幣別分組或遺失未要求變動的口徑；正金額判斷、事件時間或所需分組未映射時不得產稿

#### Scenario: 小時與分鐘不能靜默改用日曆分桶
- **WHEN** 使用者指定經過時長，服務只能按分桶邊界計算
- **THEN** 系統 MUST 說明時間基準，未明確接受時不得交付草稿
- **AND** 即使確認，分桶不能完整劃分窗口時也不得產稿。使用者原本明確指定的日口徑仍可核對和編譯。
