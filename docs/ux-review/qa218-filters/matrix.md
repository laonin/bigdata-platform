# QA218 來源幣別與原額條件

合成對話的結算日元篩選、折算前原金額加歐元結算幣別，原先誤判目標或漏一項。兩例修正後都保留 USD 目標並阻擋產稿，後者同時指出折算前限制。沒有用數字或題目編號分流。

## 合併回歸

`mvn.cmd -o -pl platform-server -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=BoundTradeEditTest,TradeReview188Test,TradeHints199Test,TradeIntentCheckTest,TradeClarificationTest,UsdWithdrawalRuleTest,AiFeatureDialogueTest,FeatureHistory157Test,ProductionAiHistoryAndKnowledgeTest test`

qa218-edit、native、history、filters 合計 434 個單元案例與 71 個服務案例通過。另 1 個 opt-in withdrawalBrowser 未啟用。原有一日與 24 小時邊界測試保留。沒有重跑獨立盲測、外部模型或正式服務。