# QA210　每日逐筆換算的自然語序

基線 `d73feb8`。只使用通報的三句和自行設計的繁簡對照。未讀獨立題庫，沒有測量原 48 對的新版成績。

舊規則把「統計」綁在分組之後，無法辨識後置的「統計過去…」，開頭缺新增與冒號，金額加總前的「將」及條件之間的「且」也未被消耗。修改後動詞依附時間或聚合片語，請求開頭與連接詞限於片語邊界。仍需剛好五個不同部分，逐筆換算先於聚合，所有文字須獲辨識。未改 UTC 日分桶、欄位授權、匯率唯一性與歷史資料。

| 驗收 | 結果 |
|---|---|
| 基線紅測 | 6 句改寫全未通過，20 個額外限制皆未產稿。|
| 三句通報例 | 渠道分組，233 日存款 SUM、271 日入金 MIN、235 天提款 MIN 均通過。另 3 句自建案例也通過。校驗時間秒數、分組、方向、逐筆換算、Groovy 及 Python 產生的彙總 SQL。|
| 詞組重排 | 繁簡各一套詞彙、3 種聚合、每套 60 種排列，共 360 次規則與意圖核對，全通過。60 來自 5 個位置選 2 個依次放換算和聚合，其他 3 項全排列。|
| 反例 | 新增 20 個限制不誤產。另驗來源 ID 不同、渠道未核准、匯率映射不存在。原先時長、否定、聚合順序衝突及短句測試保留。|
| 平台 | Spring MockMvc、H2、純規則，4 組各 3 輪。核對第一稿、改為 7 天保留渠道與交易方向、聚合和 usd_rate，追加成功狀態不得產稿。此案例若呼叫模型會失敗。|
| 範圍 | 五套規則測試最終 294 通過。三套平台測試 60 通過，既有 opt-in withdrawalBrowser 未啟用。沒有實體模型、MySQL、Flink 或 Doris 的重跑。|

## 重驗

JDK 17，限制兩核，已備 Maven 離線快取及預檢 Python，於庫根目錄執行。

```powershell
mvn.cmd -o -pl platform-server -am "-Dsurefire.failIfNoSpecifiedTests=false" "-Dtest=TradeReview188Test,TradeHints199Test,TradeIntentCheckTest,TradeClarificationTest,UsdWithdrawalRuleTest,AiFeatureDialogueTest,FeatureHistory157Test,ProductionAiHistoryAndKnowledgeTest" test
```
