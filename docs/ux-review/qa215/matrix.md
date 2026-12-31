# QA215　結算條件與日級口徑

基線 6ba7c19。先驗 20 個新增檢查，舊版全數未通過。修正後首輪仍有「貨幣等於人民幣」重複誤報原額門檻，已改為必須有金額或折算階段依據。

| 項目 | 最終驗證 |
|---|---|
| 條件 | 18 個來源幣別、折算前或折算後獨立條件，各以規則輸出與遺漏限制的完整提案驗證。12 種雙條件語序、同時 3 個限制、真歐元與日元目標均攔截。 |
| 語序 | 四種自然句驗到方向、分組、天數、聚合及即時與離線腳本的逐筆折算。另核對 18 種範圍、口徑、加總語序與 12 個隱藏限制。 |
| 平台 | MockMvc + H2 產生四份合成草稿，71 日渠道入金 MIN、37 日用戶出金 MAX、38 日用戶入金 MIN、134 日渠道入金 MIN。四次追加原始結算幣別、原始金額及折算後門檻均明列三項，未產稿。 |
| 範圍 | 432 項規則通過，平台 64 項通過，需另啟動的 withdrawalBrowser 1 項未執行。只核對已提供例句及自建變體，未讀取或重跑獨立題庫、外部模型及實體引擎。 |

```powershell
mvn.cmd -o -pl platform-server -am "-Dsurefire.failIfNoSpecifiedTests=false" "-Dtest=TradeReview188Test,TradeHints199Test,TradeIntentCheckTest,TradeClarificationTest,UsdWithdrawalRuleTest,AiFeatureDialogueTest,FeatureHistory157Test,ProductionAiHistoryAndKnowledgeTest" test
```
