# R192 原幣分組在跨輪修改後仍生效

本地父提交 5c9cef9（R187），上游 R185 0c5f313。R185 指定第 47 筆合成答覆及主審提供的 58、120 文句。未查看其他盲題。採用正式對話、驗證器、編譯器與 H2，模型由固定錯誤提案代替。測試先讓第一次回應確實缺 currency，再驗第二次。沒有直接操作資料庫中的使用者草稿。

## 原因與修正

舊流程在需要澄清時清掉未核准意圖。第二輪只有新增維度或更改天數，對照原需求時看不見原幣約束。紅測在結構化意圖重現預期 user_id、currency、channel，實際 user_id、channel。

新流程不把未核准的模型結果當作草稿。只有能完整解析的人員要求，才會在當輪內部記錄分組、時間、方向、金額處理及來源版本。遇明確增減維度、改時間或方向，沿用其他已知條件，重新驗證權限範圍與來源，並將驗證結果和目標逐項核對後再交給編譯器。既有草稿的修訂必須與上一輪編譯所記錄的一致，並在交易內加鎖核對。原幣改折算必須明示撤銷原幣分組並改用美元，且重新驗證映射。

| 操作 | 結果 |
|---|---|
| 提現 30 日 MIN 澄清後加渠道 | WITHDRAW，user_id、currency、channel，2592000 秒，無匯率依賴 |
| 入金 7 日 MIN 澄清後加渠道 | DEPOSIT，user_id、currency、channel，604800 秒，無匯率依賴 |
| 存入 1 天按渠道和原幣，改最近 7 天 | DEPOSIT，channel、currency，604800 秒，不新增用戶維度 |
| 已有原幣草稿，新增渠道、移除用戶、改方向、改天數、明確取消原幣改逐筆折 U | 最後一步前保留 currency，最後收斂為渠道與 usd_rate |
| 否定加渠道、矛盾限制、附加成功狀態、只撤銷原幣、來源升版與真正缺欄 | 不產生混幣稿，未採用推論服務替代條件 |

三個原始情境均核對 structuredIntent 與 compiledDraftRequest。未識別語序、歷史資料缺來源版本或新舊範圍不一致時，不保證能一鍵更正。未使用實際推論服務，未測正式資料、真實引擎、發布和多端同一毫秒的編輯競態。

## 測試紀錄

初次服務反例在澄清後遺失 currency。修正後第 47、58、120 組及 5 個時間方案案例通過。擴大至連續修改時，第二次修改遇到 HTTP 409，原因是只認第一版。改為核對每一輪實際編譯修訂後，六輪修改通過，另有外部分頁修改的反例維持 409，保留原草稿、修訂和輪次。

獨立樹以 JDK 17、Python 3.10、離線相依、空白 HOME 及隔離 H2 執行。142 項直接測試和 54 項服務測試成功，0 失敗。服務測試中的 1 項配對瀏覽器選配未在本組啟用，另見 R193 的版本驗證。OpenSpec 嚴格驗證通過。

```powershell
mvn -o -pl platform-server -am -DforkCount=1 -Dsurefire.failIfNoSpecifiedTests=false -Dtest=TradeIntentCheckTest,UsdWithdrawalRuleTest,TradeClarificationTest,AiFeatureDialogueTest,FeatureHistory157Test,ProductionAiHistoryAndKnowledgeTest test
openspec validate production-ai-history-knowledge --strict --no-interactive
```

### 與 R188 交叉回歸

在獨立暫存副本疊加 f8631df 的六個 Java 檔，加入 TradeReview188Test。174 個規則測試通過，服務層首次 53 個通過、1 個未啟用、1 個因暫存副本缺少 sql/V2__ai_dialogue_and_feature_knowledge.sql 讀檔失敗。補入原始 SQL 檔後重跑 ProductionAiHistoryAndKnowledgeTest 全部 3 項通過。去重後共 228 項通過，保留前述選配 1 項未啟用。未修改 V2 或測試斷言，未連線真實模型或重跑 120 題。
