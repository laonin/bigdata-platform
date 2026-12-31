# R205　逐筆換算的自然語序

基準 `8385a174478c6cad3a434c237ae425c681beb415`。只用合成來源和 H2，未讀取獨立驗收題庫。測試未呼叫模型，未執行腳本或部署作業。

## 復現與修正

舊日窗規則只允許「分組＋期間」或反向起句。請求開場、分組來看、換算後取值與句尾交易篩選都可能使整句比對失敗。新路徑逐段消費同一份正規化文字，僅允許五個不同的已知條件，逐筆轉美元在聚合之前。未消費的字元或語義衝突都不能以這條路徑產稿。既有短句、時間確認、欄位及匯率核准流程繼續使用。

| 核對 | 修正前 | 修正後 |
| --- | --- | --- |
| 兩句通報例與四句獨立用語 | 6/6 未產生預期意圖 | 6/6 驗證分組、方向、秒數和 UTC 日單位，編譯 Groovy 與離線 Python SQL 的逐筆換算 |
| 24 種額外條件 | 0 誤產 | 0 誤產 |
| 2 方向 × 3 分組 × 3 聚合 × 3 語序 | 未另測 | 54 組意圖和驗證結果皆符合，單一測試迴圈 |
| 先聚合再折算、否定、混合及精確時長等 | 未另測 | 8 組未誤產 |
| Spring MockMvc 平台對話與 H2 持久化 | 僅跑規則層紅測 | 繁中短句與長句編譯欄位相同，258 日入金改出金保留 MAX 與 usd_rate。簡中 266 日提款 MIN 亦通過。追加成功狀態無稿 |

## 重跑

在 JDK 17、已備 Maven 快取及 Python 的乾淨測試環境以 H2 profile 執行，停用排程與外部連線。

```text
mvn -o -pl platform-server -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=TradeReview188Test,TradeHints199Test,TradeIntentCheckTest,TradeClarificationTest,UsdWithdrawalRuleTest,AiFeatureDialogueTest,FeatureHistory157Test,ProductionAiHistoryAndKnowledgeTest test
```

前五套 266 通過，平台 57 通過，兩者均無失敗。平台另有一項 opt-in `withdrawalBrowser` 未開啟。本輪未改 UI。上述 54 組為自建組合，不能據以宣稱獨立 48 對題庫通過。其他語種、未明確逐筆換算、非日窗、實體資料源與模型效果不在這次新增支援範圍。
