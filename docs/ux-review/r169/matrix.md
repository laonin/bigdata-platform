# R169　交易條件與幣別分組

以 R168 32772ee 為基線。僅用合成資料與 MockMvc、H2 及受控模型回應。沒有呼叫真實模型，也沒有在正式環境產稿。

## 重現和保護範圍

獨立 R149 輸出 qwen-20261231-112823 的兩筆紀錄均為 HTTP 200 READY_FOR_DRAFT，已產生草稿。以下只記錄結構欄位。兩例明示原幣分組、不換匯。漏掉 currency 會把不同貨幣放在一起比較。修復前最初 42 個單元案例有 27 個失敗。

|情境|既有 intent 與 compiledDraftRequest|修復後合成 API|
|---|---|---|
|#17 提現 MAX，3 小時|WITHDRAW、10800 秒，user_id、channel|漏幣別先澄清且沒有草稿。正確回覆在兩處均含 user_id、channel、currency，無匯率查表|
|#26 入金 MIN，30 天|DEPOSIT、2592000 秒，channel|漏幣別先澄清且沒有草稿。正確回覆在兩處均含 channel、currency，無匯率查表|
|每日入金次數|模型不應是必要條件|全句符合安全規則時走既有核准來源與編譯流程，測試中模型如被呼叫即失敗|
|條件改口及缺欄|模型可能忽略條件|驗方向、分組、換匯、否定、增量和欄位來源。候選維度無相應實際欄位不足以產稿。COUNT 不強制補幣別或換匯|

四語案例驗證具體條件，規則直接產稿僅限支援的中文全句、2 至 365 日及既有模板。其他語序仍需模型或澄清。小時範例檢查模型結果與編譯後條件，未跑作業或驗證精確逐毫秒截止時間。未對 120 題做全面準確率推論。

## 驗證

- 以離線 Maven 執行 `mvn -o -pl platform-server -am -DforkCount=1 -Dsurefire.failIfNoSpecifiedTests=false -Dtest=TradeIntentCheckTest,UsdWithdrawalRuleTest,FxQualifierTest,AiFeatureDialogueTest,ProductionAiHistoryAndKnowledgeTest,FeatureHistory157Test test`。直接測試 104/104，服務測試 39/40，唯一跳過為原選配瀏覽器測試。請用獨立 H2 與合成設定。
- R168 分支尚未包含 R167。擴大回歸時舊 FeatureIsolationIntegrationTest 的未綁定會話被拒絕，按預期未放寬所有權。另一次廣域測試包含會探測本機連接埠的 BaselineFenceLiveTest，兩項均跳過，不列進隔離成績。只重跑上述指定測試。
- 在臨時原始碼副本只替換 aa7274c 的 FeatureIsolationIntegrationTest，指定該類與三組直接測試重驗 188/188。此提交不含 R167，也不重複計算這 104 項。
- `openspec validate production-ai-history-knowledge --strict --no-interactive` 通過。未整合 R172、未驗正式資料庫或發布。
