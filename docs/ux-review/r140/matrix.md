# R140 ｜ 資料瀏覽與資料源的回應來源核對

## 判定依據

R137 獨立 QA 已先在 R123 `6407ce4eeff029a06f1e64ef726e4768810d9f38` 留存原版紅測與畫面，提交 `a0e7d1b621ce73aaf2ed43d297d330e9d0beedcd`。R140 從 R131 `f7d96346980739cd68009f2002abec35e985b6cd` 新建 detached 樹，未合併其他開發線。R126 處理叢集編輯，R127 處理計算作業。比對 R123 與 R131 時，本次涉及的讀取邏輯未變。

在 R131 本地重建的 `index-DNfhy-lI.js`，原封重跑 [R137 腳本](../../../platform-ui/tests/explorer-qa137.browser.mjs) 仍有 **8 項失敗**，兩個尺寸各 4 項。腳本 Git blob 均為 `5be2a2597da0f423d95d0690660d8da767ba8ec5`。R140 最後一次重建為 `index-PSOacJjn.js`，同一腳本 **0 項失敗**。原有 HBase 掃描錯表檢查在基線即通過，未改掃描邏輯。

全部錯配均由合成 HTTP 200 注入。測試證明前端會採用或拒收這些內容，不能據此斷言線上服務曾送錯資料。

## 操作與結果

| 入口與動作 | 修正前 | 修正後與正常對照 |
| --- | --- | --- |
| 資料瀏覽 → Kafka，從 deposits 切至 withdrawals 後重查 | 回應主題或單筆主題標成 deposits，卻在出金下顯示 CREDIT_900 | 錯頁整批拒收，停止當次即時輪詢，提示重試。延遲的 deposits 回來後仍顯示 DEBIT_15。503 後重試、換叢集與環境皆通過 |
| Kafka 選 events 分區 0，兩筆中只有第二筆錯 | 第二筆異主題、第二筆分區 1，或回傳 EARLIEST 冒充 LATEST 都仍顯示 | 逐筆核對，錯配時無清單、無空頁提示。正確空頁與正常兩筆可分別重查。錯誤群組 ID 不顯示 lag，重新開啟可見正確 lag |
| Doris SQL 執行 `SELECT amount FROM totals`，從 ledger 切 books 後明確重綁 | 請求 books，回應 ledger，畫面混列 books、ledger 及 900 | 只顯示來源無法核對及已提交的條件，不顯示該批結果或複製入口，不新增成功歷史。保留 SQL，再執行恢復 15。503 後也能復原 |
| Doris 表清單及結構 | sales 下列出其他庫回傳的 totals | 清單核對每張表，錯庫後點重試。結構回應錯表則無結構卡，重開可見。預取套用相同條件後才快取 |
| HBase 表瀏覽，credits → debits | 原有掃描防護已拒收 credits | 保持原有行為，模擬 503 後重查可見 DEBIT_15 |
| HBase 表瀏覽，指定 lab 後重新整理 | 加強測試時在中間版重現，namespace 為 lab 而表名為 other:totals 仍被選中 | 命名空間或完整表名衝突均隱藏清單，未向異表發出結構或掃描請求。重新整理後恢復 lab:totals |
| HBase SQL 執行 `SELECT * FROM lab.debits LIMIT 1` | 計畫是 lab:credits，仍顯示 900 | 核對提交的 SQL 與執行計畫，保留輸入，核對失敗不列結果，重查恢復 15 |
| 資料源管理，qa_a → qa_b → 同步 | qa_b 清單混入 qa_a 的 A_ONLY_DEPOSITS | 有一筆環境 ID 或代碼明確衝突就拒收整批並清除清單，提示核對環境和重試。延遲的舊環境回應、503、正常重試均通過 |

群組、結構、命名空間的部分變體是補強驗收，未在原始 R131 逐項錄製。中間版 `index-CPJwxozh.js` 的命名空間反例另存。開發時曾因資料源替身漏接 GET /clusters 令驗收中斷，已補合成空清單並重跑，未放行未知 API。

## 後端合約與邊界

本輪僅核對倉庫 Java 與前端請求程式，沒有啟動後端。來源判定在原有請求順序與環境檢查之後進行。

- [KafkaExplorerService](../../../platform-data-explorer/src/main/java/com/bdp/explorer/kafka/KafkaExplorerService.java) 回傳 topic、partition、seek。[KafkaBrowsePage](../../../platform-data-explorer/src/main/java/com/bdp/explorer/kafka/KafkaBrowsePage.java) 使用每筆記錄本身的 topic、partition。-1 只表示請求全部分區，單筆必須是非負整數。指定分區時每筆都要吻合。群組明細核對 groupId。舊 kafka-states 替身補上原先省略的回傳欄位。
- [DorisExplorerService](../../../platform-data-explorer/src/main/java/com/bdp/explorer/doris/DorisExplorerService.java) 會回傳 selectedDb。省略 database 才可能套用預設庫，空字串代表已清除。[前端](../../../platform-ui/src/api/client.ts) 明確送出 database，與送出當時的值比較。不能從預設庫推論跨庫 SQL 實際讀取的所有表。
- [HBaseSqlTranslator](../../../platform-data-explorer/src/main/java/com/bdp/explorer/hbase/sql/HBaseSqlTranslator.java) 與 [HBaseQueryPlan](../../../platform-data-explorer/src/main/java/com/bdp/explorer/hbase/sql/HBaseQueryPlan.java) 提供單表及命名空間摘要。[核對程式](../../../platform-ui/src/pages/explorer/resultScope.ts) 依提交片段辨識 SELECT、COUNT、DESC、DESCRIBE、SHOW TABLES，處理註解、引號及 namespace.table 寫法。依 [HBaseCellCodec](../../../platform-data-explorer/src/main/java/com/bdp/explorer/hbase/HBaseCellCodec.java) 核對表清單與指定命名空間的 SHOW 列，default 省略前綴。這項核對只涵蓋單表語法，未覆蓋所有方言或複雜轉義。日後後端擴充語法或回傳格式時須同步核對。
- [DatasourceService](../../../platform-datasource/src/main/java/com/bdp/datasource/service/DatasourceService.java) 回傳 environmentId 和 environmentCode。清單由 App 的 readCatalog 共用，僅在此加採用前的衝突檢查，錯誤文案與重試留在資料源頁。為相容舊回應，缺省環境欄位不視為明確衝突。
- 無法識別未回傳的叢集、同名同標記但內容錯誤、錯誤資料行的真實來源或伺服器授權。未測真 Kafka、HBase、Doris、資料庫、代理、帳號權限或實際網路，亦未跑全站、舊固定埠 kafka-states、320、實機鍵盤、深色及輔助技術驗收。

## 實測與證據

Edge 159.0.4402.78 無頭模式。375×812 使用觸控模擬，1366×850 使用滑鼠。每次測試以獨立瀏覽器上下文開啟靜態站，監聽 127.0.0.1 系統配埠，先關閉再啟動，API 全數在 Playwright 攔截。未使用開發代理。截圖時檢查文件無水平外溢。

| 證據 | 臨時埠 | 實測 |
| --- | --- | --- |
| [R131 原腳本](before.txt) | 55693、58507 | 繁中 1366 與 375，8 個失敗，非零結束 |
| [R131 擴充反例](more-before.txt) | 59255 | 繁中 375，重現 Kafka 第二筆、分區、seek、HBase SQL、Doris SQL 與表清單錯配 |
| [中間版 HBase 反例](qualified-before.txt) | 52697 | 繁中 375，完整表名不符仍列出，斷言失敗 |
| [R140 原腳本](final-qa137.txt) | 61312、53638 | 繁中雙尺寸，0 個失敗 |
| [R140 擴充驗收](final140.txt) | 49853、50964 | [瀏覽器腳本](../../../platform-ui/tests/explorer-r140.browser.mjs) 繁中、簡中、英文、日文 × 雙尺寸，8 組瀏覽與 8 組管理流程通過 |
| [R97、R93、R104、R120](regression.txt) | 61826、52266、53263、51427 | 雙尺寸，Kafka 各 12 次讀取、資料源探測與重試。HBase 及 Doris 加跑四語，每組各 19 次掃描與 10 次 SQL |
| [單元及合約](checks.txt) | 無 | tsc --noEmit 通過，12 個來源及既有顯示、範圍測試和 4 個 Doris、字典測試通過。Vite 建置成功，有既有 500 kB 分塊警告 |

下列截圖均由合成案例產生，完整圖片見 [images](images)。日誌中的本機路徑已替換成 [R140]。命令列 after 代表讀取 dist，故 R131 日誌也會顯示 regression。

| 案例 | 修正前 | 修正後 | 對照 |
| --- | --- | --- | --- |
| Kafka 出金混入入金 | [桌面](images/before-1366-kafka-wrong-topic.png) | [桌面](images/after-1366-kafka-wrong-topic.png) | [正常](images/after-1366-kafka-normal.png) |
| Kafka 單筆標錯主題 | [手機](images/before-375-kafka-wrong-item.png) | [手機](images/after-375-kafka-wrong-item.png) | [正常](images/after-375-kafka-normal.png) |
| Kafka 第二筆衝突 | [手機](images/before-375-r131-zh-TW-kafka.png) | [手機](images/after-375-r140-zh-TW-kafka.png) | [英](images/after-375-r140-en-kafka.png) |
| Doris 回應錯庫 | [桌面](images/before-1366-doris-wrong-db.png) | [桌面](images/after-1366-doris-wrong-db.png) | [正常](images/after-1366-doris-normal.png) |
| Doris 來源提示 | [手機](images/before-375-r131-zh-TW-doris.png) | [手機](images/after-375-r140-zh-TW-doris.png) | [日](images/after-375-r140-ja-doris.png) |
| HBase SQL | [手機](images/before-375-r131-zh-TW-hbase.png) | [手機](images/after-375-r140-zh-TW-hbase.png) | [簡中](images/after-375-r140-zh-CN-hbase.png) |
| HBase 錯命名空間 | [中間版](images/intermediate-375-hbase-namespace.png) | [手機](images/after-375-r140-zh-TW-hbase-namespace.png) | [桌面](images/after-1366-r140-zh-TW-hbase-namespace.png) |
| HBase 既有錯表保護 | [手機](images/before-375-hbase-guard.png) | [手機](images/after-375-hbase-guard.png) | [恢復](images/after-375-hbase-retry.png) |
| 資料源混入其他環境 | [手機](images/before-375-assets-mixed.png) | [手機](images/after-375-r140-zh-TW-assets.png) | [正常](images/after-375-assets-normal.png) |

## 重跑

PowerShell 7，工作目錄為隔離樹的 platform-ui。Node 24.21.0，機器已安裝 Edge、本機 Playwright 及離線 npm 快取。整合驗收已有 dist 時只需第一及第三段。不要使用 --record，重跑截圖會留在 target 下。

```powershell
(Get-Process -Id $PID).ProcessorAffinity=[IntPtr]3
$env:GOMAXPROCS='2'
$env:UV_THREADPOOL_SIZE='2'
$env:RAYON_NUM_THREADS='2'
$env:NUMBER_OF_PROCESSORS='2'
$env:BDP_PW="$env:USERPROFILE\.cache\codex-runtimes\codex-primary-runtime\dependencies\node\node_modules\playwright"
```

若需重建，僅在獨立臨時樹中執行，npm ci 會替換該樹 node_modules。

```powershell
New-Item -ItemType Directory -Force ../target | Out-Null
$env:npm_config_userconfig="$PWD/../target/isolated-user.npmrc"
$env:npm_config_globalconfig="$PWD/../target/isolated-global.npmrc"
npm.cmd ci --offline --no-audit --no-fund --ignore-scripts --no-update-notifier
if($LASTEXITCODE){throw 'offline install failed'}
node --input-type=module -e "import {build} from 'vite';await build({envFile:false,build:{outDir:'dist'}})"
if($LASTEXITCODE){throw 'build failed'}
```

驗收 R140 或整合樹的 dist。

```powershell
foreach($case in @('explorer-qa137','explorer-r140','kafka-r97','datasources-r93','hbase-r104','doris-r120')){
  node "tests/$case.browser.mjs" after --ephemeral
  if($LASTEXITCODE){throw $case}
}
```

另需本地開發依賴的型別與單元檢查。

```powershell
node node_modules/typescript/bin/tsc --noEmit
node --test --test-concurrency=1 tests/kafka-range-r97.test.mjs tests/hbase-display-r104.test.mjs tests/explorer-scope-r140.test.mjs
node --test --test-name-pattern='Doris|four locale dictionaries' tests/review-contracts.test.mjs
```

僅當隔離副本 dist 放的是 R131 原版資產時，可用同一份 R140 測試檔執行以下兩個獨立命令。第一個應非零結束並列出 8 項失敗。第二個只記錄繁中 375 的既有錯誤顯示，明確要求反例重現，不能作為修正後的通過標準。

```powershell
node tests/explorer-qa137.browser.mjs after
node tests/explorer-r140.browser.mjs after --r131
```
