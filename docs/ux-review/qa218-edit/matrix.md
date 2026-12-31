# 已核對草稿的日數及聚合追問

基線 40f1fc5。H2 MockMvc 改前新版日數、聚合兩案各自收到籠統澄清，改後 revisedDay* 4/4，包含既有撤銷路徑。63 日用戶出金 MAX 改 11 日，再改 SUM，保持同一草稿、逐筆折算及來源。17 日渠道入金 MIN 改 SUM 後再改 MAX。衝突指標、模糊要求、附加條件、1 日或未確認的 24 小時等 10 項均不產稿。

BoundTradeEditTest、TradeReview188Test、TradeIntentCheckTest 313/313，含自建兩方向 × 兩維度 × 兩指標 × 五種改期間與五種改指標，共 80 個正例，另 56 個反例。僅單項完整更正，未增加精確時窗能力。無外部模型、盲題或正式草稿操作。

重測使用 JDK 17、mvn.cmd -o -pl platform-server -am "-Dsurefire.failIfNoSpecifiedTests=false" "-Dtest=BoundTradeEditTest,TradeReview188Test,TradeIntentCheckTest,AiFeatureDialogueTest#revisedDay*" test。
