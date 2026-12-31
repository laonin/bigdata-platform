# R180　以來源欄位和已指明條件核對幣別澄清

承接 R179 1a634c4。只取指定第 9 筆合成回覆的診斷欄位。真實模型否認可按原幣分組並建議合併，但核准測試映射及候選維度均有 currency。原 74 個直接案例新增後有 6 個失敗。只修復新請求，沒有覆寫舊回答或既有草稿。

|情境|驗收|
|---|---|
|提幣最小一筆金額、每人各原幣、不折算、近一分鐘|首輪不呼叫模型，明示 WITHDRAW、MIN、user_id、currency、不折算及 UTC 分鐘邊界。當前分鐘尚未完整經過，不能當作精確 60 秒|
|接受該邊界，受控模型仍聲稱 currency 不存在並要求合併|伺服器去除錯誤理由及問題，說明來源支援分組，不交付半成品。模型另回正確條件才可編譯，核對 60 秒、兩個維度、方向、MIN、無匯率映射|
|指定原幣但模型漏維度|保留 #17、#26 拒絕測試，未再反問是否要按 currency。按日及明確接受的小時分桶分別有正向對照|
|實際缺欄、欄位存在但沒有分組資格|分別指向來源映射及候選維度，沒有建議合併。四語驗證核准欄位，不使用模型文字作為欄位不存在的依據|
|未指定單位、只算 BTC、取消折算、要求合併、方向反轉|未指定不猜，幣種篩選不改成分組，取消折算不等同同意跨幣合併，明確不分幣別的 COUNT 對照仍可用|
|模型提供可編譯意圖卻同時要求改變幣別|先澄清且不得發回錯誤問題，既有拒絕狀態不升級|

第一版把內建時間提示中的 USD 字樣當成模型說法，造成兩個 API 回歸。現由服務端區分規則與模型的診斷來源，保留原時間確認和訂單、門檻、單幣篩選、授權、來源選擇等驗證。不新增自由文字模型能力。判斷覆蓋已識別的幣別語義，未宣稱任意自然語言均可驗證。

## 回歸明細

本樹直接測試 142 項、API 44 項通過，1 項選配 r72.browser 未啟用。以下命令加上 FeatureHistory157Test、ProductionAiHistoryAndKnowledgeTest 已覆蓋舊對話與封存。使用 server 測試的 H2、DorisJdbcFactory 與 ClusterPhysicalProber 替身，未使用本機現有服務。

僅合成資料、H2、模擬模型和本機離線 Maven。未操作正式服務、實際模型、Flink 或外部資料庫。未重跑盲題或評估模型整體準確率。回歸摘要見 [results.txt](results.txt)。

指定類別重跑（JDK 17、Python 3.10、合成測試設定）

`mvn -o -pl platform-server -am -DforkCount=1 -Dsurefire.failIfNoSpecifiedTests=false -Dtest=TradeIntentCheckTest,UsdWithdrawalRuleTest,TradeClarificationTest,AiFeatureDialogueTest test`

另取本樹程式與測試於隔離暫存副本，套用 99163fe 至 7ae142c 的 platform-feature-center/src 差異（R181、182），確認兩線相容。指定 TradeIntentCheckTest、TradeClarificationTest、UsdWithdrawalRuleTest、FxParityTest、FxQualifierTest、AiFeatureDialogueTest，167 + 37 項通過、1 項選配未執行。未合併或更動其他工作樹，未重複加總各輪成績。
