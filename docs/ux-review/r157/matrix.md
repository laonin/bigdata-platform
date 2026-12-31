# R157 · 對話封存與知識引用

獨立開發樹起自 `89a0dc9`。第一筆 `e010027` 的封存交易、雙請求與前端證據見 [封存矩陣](archive.md)。追加執行 `node tests/ai-candidate-r143.browser.mjs --suite=all` 14 組通過，合成站已關閉。第二筆限定失效知識，不變更生成規則、模型或封存交易。

## B20 · 時序與資料來源

|合成 MockMvc 及 H2 操作|修正前|修正後|
|---|---|---|
|正式特徵與索引同版|問答回傳 1 筆|仍為 1 筆|
|主資料已 v2，索引仍為 v1|錯引 v1 一筆|問答 0 引用並提示核對清單。搜尋空，明細 404，索引仍在|
|明確重建|收斂至 v2|取回 v2|
|刪除主資料，保留 v2 索引|錯引已刪除的 v2 一筆|0 引用並提示核對清單。搜尋空，明細 404|
|再次明確重建|移除孤兒 1 筆|同樣移除 1 筆，問答 0 引用|

讀取時在同一查詢核對環境、特徵 ID、代碼、版本、狀態與回補狀態。問答與提示目錄共用已核對的讀取結果。同步仍可取得原始索引以修補及刪除孤兒。此設計不更改歷史對話，也不防範任意直接改庫且不變更版本與狀態的內容差異。未驗實體 MySQL 或超大索引效能。

## 測試

- JDK 17、隔離 H2、合成回應，無真實模型或資料。 `mvn -o -pl platform-server -am -DforkCount=1 -Dsurefire.failIfNoSpecifiedTests=false -Dtest=FeatureHistory157Test,ProductionAiHistoryAndKnowledgeTest,FeatureReviewGateAndBackfillTest,AiFeatureDialogueTest test`。
- 首次跨測試類共用固定 H2 庫名，升級維護閘門在後兩類正確阻擋 4 項初始化。改為每個 Spring 測試上下文獨立記憶體庫 `jdbc:h2:mem:r157_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1`，未略過閘門。共 39 項，38 通過、1 項原本需要 r72.browser 的條件測試未執行。最後另加核對導引文字的斷言，重跑 FeatureHistory157Test 4/4。
- `openspec validate production-ai-history-knowledge --strict --no-interactive` 通過。[合成測試輸出節錄](knowledge.txt)
