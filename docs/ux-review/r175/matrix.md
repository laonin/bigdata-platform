# R175　混合排序規則下的首輪對話與知識引用

基線為 R172 6031544388d45095a02118057479bc30e5638813。原始 V1、V2 和後續遷移檔保持不變。未設定 collation 或修改資料表。未連接 18183、主站、任何既有資料庫或模型。

## 核心證據

在 MySQL 9.7.1 以空資料目錄與原始 Flyway 建庫。兩次均讀取 information_schema.columns。主表 bdp_feature_meta 的 feature_code、backfill_status 皆為 utf8mb4_0900_ai_ci，知識表兩欄皆為 utf8mb4_unicode_ci。舊查詢在空表便會報 1267，與實際是否有過期知識無關。

|步驟|修正前|修正後|
|---|---|---|
|建立合成會話後送出第一輪|已建立會話，POST turns 回 500 INTERNAL_ERROR，MySQL 1267 HY000|HTTP 200，READY_FOR_DRAFT，turns、draft 各 1，meta、knowledge 各 0|
|模擬核對後的查詢|首輪錯誤中止|合成確認後列表、代碼大小寫查詢、對話引用各命中 1|
|修改索引內容，每次僅改一項|未達|代碼、回補狀態、版本、狀態和環境錯配都被排除，錯環境不可用。還原後可再查到 1|
|刪除合成主資料後繼續問答|未達|引用為空、詳情 404，查詢沒有順手刪掉孤兒索引|
|MySQL 退出與清理|127.0.0.1:54664，exit 0|127.0.0.1:54830，exit 0，兩次臨時目錄都已回收|

## 修復決策

兩個讀入口各用一個 SQL 敘述核對環境、特徵 ID、版本和數值狀態，並一併投影主表的代碼與回補狀態。在 Java 嚴格逐字核對這兩個欄位，空值或大小寫不一致均不採信。使用者輸入代碼的大小寫相容搜尋保留，與主表身分核對分開。重建仍可檢視原始孤兒資料。不新增逐筆讀取。若舊索引只有大小寫差異，須由既有授權的重建流程重新同步。

## 重跑

在此工作樹根目錄，使用 JDK 17、Maven 3.9.6、Python 3.10 與 psutil、本機 MySQL 9.7.1 程式和離線依賴快取。

```powershell
$env:JAVA_HOME='<TOOL_ROOT>/jdk/jdk-17.0.10'
$env:PATH="<TOOL_ROOT>/maven/maven-3.9.6/bin;"+$env:PATH
python.exe -I docs/ux-review/r175/mysql175.py
mvn.cmd -o -pl platform-server -am "-Dtest=FeatureHistory157Test,ProductionAiHistoryAndKnowledgeTest,AiFeatureDialogueTest" "-Dsurefire.failIfNoSpecifiedTests=false" "-DforkCount=1" test
```

啟動器只建立本次臨時 MySQL，限制兩核，隨機高埠、TLS 驗 CA、臨時帳戶。啟動器核對 PID 與監聽端點，Java 在 Flyway 啟動前再核對實際資料目錄、埠與身分。沿用 h2 測試 profile 的合成資產及 MockMvc 設定，動態覆蓋為 MySQL 驅動、方言及連線。測試中的核對與刪除只針對新建合成資料。未對真實模型、正式登入、外部服務、120 題或負載做複驗。

MySQL 1/1。另在獨立 H2 驗證 37 通過、0 失敗，1 項既有 r72.browser 未選。重現與回歸摘要見 [results.txt](results.txt)。
