# R152 · 驗收 #5 · Doris 離線來源讀取驗證

基準為 0686ff95757e912903006d0828365f02424f5419。範圍是 DORIS 來源的測試連線、新增及更新。DORIS_SINK 等輸出不假設有讀權。對照 OpenSpec configurable-multi-env-deployment / environment-cluster-registry，保留環境、啟用狀態、實體身分和座標鎖條件，新增離線來源的讀取條件。未升級資料庫、未改現有來源。

## 後端紅測與結果

Spring 服務與資料儲存使用獨立 H2。另一個記憶體 H2 模擬 JDBC 目標，實際執行查詢、資料庫權限及交易。叢集身分為可控替身。沒有連接現場資料或使用真帳戶。首輪 5 例 4 失敗，1 通過。修正後原資料源整合 10 例及本輪 8 例共 18/18，跳過 0。

|實際操作|基準|修正後|
|---|---|---|
|已登記叢集，來源無自訂密碼，指定不存在表|探測成功，來源及座標鎖各 +1|DORIS_TABLE_MISSING，兩者各 +0|
|映射 user_id，實體只有 other_id|探測成功，兩者各 +1|DORIS_COLUMN_MISSING，兩者各 +0|
|表及欄位存在，reader 無讀權|探測成功，兩者各 +1|DORIS_READ_DENIED，兩者各 +0|
|已登記實體身分改變|探測仍稱連線成功|測試及儲存均拒絕，DORIS_IDENTITY_MISMATCH，不重綁|
|獲授權的空表|成功|ACTIVE，physicalVerified=true|
|更新目標表缺欄|新增回歸|原名稱、修訂、鎖數保留|
|候選維度與宣告欄名、遮罩密碼|新增回歸|缺欄、無效識別字、未指定映射、已指定映射分開判斷，遮罩不代替實際來源帳號測試|
|略過驗證|新增回歸|僅可待驗證或停用，無法明確指定 ACTIVE|

讀取查詢只用限制字元及長度、分段引用的庫表欄名，LIMIT 0 不取業務列。叢集身分依既有探測器核對，與讀取查詢分兩次取樣，非原子遠端快照。只核對欄名和讀取能力，不主張型別契合、可寫或永久可用。未連真實 Doris。無法從 JDBC 結構化訊號明確分類時拒絕且標為未確認，包括通用 1105。清單仍不把舊的 physicalVerified 當作持續可讀保證。

## 畫面

Edge 159.0.4402.78，靜態合成站重啟後 1366×850、375×812 觸控模擬。基準 61125、修正 52016、R93 回歸 64319 均回環，測後關閉。API 全攔截，使用前述實際服務結果的等價回應，未對真服務操作。繁中基準兩尺寸皆確認編輯後送出的測試請求丟失 fields。修正後繁中、簡中、英、日各兩尺寸執行缺表、缺欄、無權、身分不符、可讀共 40 次，皆保留原映射及維度，變更表名後清除結果，儲存請求 0 次。既有 R93 兩尺寸舊探測晚到與重試通過。建置通過，Vite 保留既有大區塊提醒。未測實機鍵盤或真伺服器 HTTP 端到端。

- [手機改前](before-375-read.png) → [手機改後](after-375-read.png)
- [桌面改前](before-1366-read.png) → [桌面改後](after-1366-read.png)

## 重跑

從專案根目錄使用 JDK 17、Maven 3.9.6、兩核心、離線快取，瀏覽器測試需設定 BDP_PW 指向本機 Playwright。

```powershell
mvn -o -B -ntp -pl platform-datasource -am test "-Dtest=DorisReadCheckTest,DatasourceMultiEnvIntegrationTest" "-Dsurefire.failIfNoSpecifiedTests=false"
Set-Location platform-ui
npm ci --offline --no-audit --no-fund --ignore-scripts
npm run build
node tests/doris-read-r152.browser.mjs after
node tests/datasources-r93.browser.mjs after --ephemeral
```
