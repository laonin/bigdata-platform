# QA213　交易特徵自然語序

基線 `30a640eb9138d5a9df422b0e1f6e7ee2e725f816`，未讀盲題、未呼叫模型。

| 檢查 | 結果 |
|---|---|
| 修正前 | 四句通報與四個自建對照均未產生預期意圖。20 組隱性前置限制與 18 組附加條件未誤產。|
| 詞彙與語序 | 交易類型可由標題或條件指定一次，時間可帶範圍或覆蓋用語，換算可帶口徑標記。八句核對方向、分組、日秒數、聚合及編譯後的逐筆換算。12 種標題和順序組合、9 組錯序或標記殘缺，原有 360 次詞序檢查均通過。|
| 平台 | MockMvc + H2，繁簡各兩對。短句和自然句皆產生待審稿。核對 128 天、34 日、224 日、100 日的維度、方向、秒數、MAX 或 MIN、usd_rate。四次後續加入成功限制均無稿。|
| 邊界 | 只沿用已核准的逐筆折美元和 UTC 日語義，不變更來源、授權、時間和編譯器。無法由四組結果推定獨立 48 對通過率。|

五套規則 350 項通過，三套平台測試 61 項通過，另有 1 項需顯式啟用的 withdrawalBrowser 未執行。未跑實體引擎或外部模型。

在 JDK 17、兩核及已備 Maven 離線快取下從庫根重跑。

```powershell
mvn.cmd -o -pl platform-server -am "-Dsurefire.failIfNoSpecifiedTests=false" "-Dtest=TradeReview188Test,TradeHints199Test,TradeIntentCheckTest,TradeClarificationTest,UsdWithdrawalRuleTest,AiFeatureDialogueTest,FeatureHistory157Test,ProductionAiHistoryAndKnowledgeTest" test
```
