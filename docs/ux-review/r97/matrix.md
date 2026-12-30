# R97 ｜ Carbon 19 Kafka 分區、位移與空內容

基線 `a9a8b00`。靜態站在 `127.0.0.1:18184` 每次啟停、重啟後操作，結束關閉。沿用 R93 靜態測試工具，獨立腳本只接受合成 GET。合成身分只有 Kafka 瀏覽權，無建立、發送或重設操作。所有回應來自記憶體測試替身，沒有真實 broker、帳號、資料庫或既有服務。

## 實測

- 修前和修後均以 Edge 159、繁中、1366×850 滑鼠與 375×812 觸控模擬操作，檢查頁面橫向溢位。修前每個尺寸 5 次合成訊息讀取，修後每個尺寸 12 次。TypeScript、Vite、3 項範圍單元測試及兩尺寸瀏覽器驗收通過。
- 對照 OpenSpec `changes/add-data-explorer/specs/data-explorer/spec.md` 的無狀態、有界瀏覽與多種定位。保留取樣預算、排序、重複標頭和原解碼，不更改消費組。靜態核對 `KafkaExplorerService` 的 leader 缺失值 −1 與欄位定義、`KafkaBrowsePage.read` 的保留下限及不含末端、`KafkaMessageDecoder` 的 NULL／TEXT。測試桩模擬指定 OFFSET 時將過期位移抬到保留下限的行為，未模擬整個 Kafka 協定。

| 操作 | 修前觀察 | 修後驗收 |
| --- | --- | --- |
| events 選 P0，OFFSET 輸入 4，範圍 [12, 16) | 查詢仍送 4，畫面直接列 P0@12，無變更提示 | 明示過期和不含末端，鎖定查詢。可填 12 或 15 再查，15 只回一列。位移差不作訊息筆數 |
| 輸入 16、負數、小數及超過 JS 安全整數的數字 | 修後新增 | 16 說明達到末端。無效數字不送出，不做四捨五入 |
| 查詢前將 P0 最早位移改為 14，再選全分區，跳 P1 | 修後新增 | 重新讀詳情，提示 [14, 16)，未送出舊位移。P1 可另填 30，仍需按查詢 |
| P1 消失、恢復、詳情回 503、重試 | 修後新增 | 保留 P1 作停用選項，舊訊息清除，不改查全部。重新核對後復原。503 重試可再見 P1@30 |
| offline 的 P1 無 Leader，missing 的分區明細空缺 | 原本一般讀取失敗 | 分別警示 P1 不可用與明細不足。無 Leader 時停用全分區讀取，仍可明選有效的 P0 |
| 展開 P0@12，對照 @13、@14 | 空字串與字面 null 都顯示 TEXT null。展開原有鍵與標頭 | 區分 TEXT 空內容 0 B、NULL、TEXT 字面 null。K12 與兩個同名 trace 標頭依序保留，空標頭值保留 null |
| empty 的 [42, 42)、無命中關鍵字、未完成取樣 | 原空頁僅寫查無符合條件的消息 | 分開顯示本次區間無回傳、取樣未匹配與取樣未完成。空區間沒有末筆跳轉 |

## 畫面

| 情境 | 桌面 | 375 |
| --- | --- | --- |
| 空訊息與標頭 | [原畫面](before-1366-record.png) · [修正後](after-1366-record.png) | [原畫面](before-375-record.png) · [修正後](after-375-record.png) |
| 過期位移 | [原畫面](before-1366-expired.png) · [修正後](after-1366-expired.png) | [原畫面](before-375-expired.png) · [修正後](after-375-expired.png) |
| 無 Leader | [原畫面](before-1366-unavailable.png) · [修正後](after-1366-unavailable.png) | [原畫面](before-375-unavailable.png) · [修正後](after-375-unavailable.png) |
| 空頁 | [原畫面](before-1366-empty.png) · [修正後](after-1366-empty.png) | [原畫面](before-375-empty.png) · [修正後](after-375-empty.png) |
| 已選分區消失 | [修正後](after-1366-removed.png) | [修正後](after-375-removed.png) |

## 限制

讀取前重新核對指定分區或 OFFSET，詳情與訊息仍是兩次讀取。其間保留範圍再變動，既有訊息回應沒有快照起訖，不能保證即時偵測。末端減一為候選位置，壓實後可能沒有對應紀錄。未指定分區與位移時，分區明細不完整仍容許有界讀取並警告，不能據此斷言整個 Topic 為空。未驗真機、即時追蹤長跑、真實保留策略、寫入或後端整合。其他三語僅經型別檢查。

## 本機重跑

工作目錄為獨立副本的 `platform-ui`，沿用本機離線依賴、Node 24、Edge 及 Playwright 1.51.1。設定 CPU 親和性與暫存目錄後執行。瀏覽器腳本每輪先在回環埠啟動、關閉並重新監聽，再開始操作，若埠被占用則改用系統指派埠。測完自動關閉，不需開發伺服器。

```powershell
$ErrorActionPreference = 'Stop'
[System.Diagnostics.Process]::GetCurrentProcess().ProcessorAffinity = 3
$env:GOMAXPROCS = '2'
$env:RAYON_NUM_THREADS = '2'
$env:UV_THREADPOOL_SIZE = '2'
$env:OMP_NUM_THREADS = '1'
$tmp = Join-Path (Get-Location) '../target/r97'
[void][IO.Directory]::CreateDirectory($tmp)
$env:TEMP = $env:TMP = (Resolve-Path $tmp).Path
$env:BDP_PW = "$env:LOCALAPPDATA\npm-cache\_npx\a8a7eec953f1f314\node_modules\playwright"
node --max-old-space-size=1400 node_modules/typescript/bin/tsc --noEmit
if ($LASTEXITCODE) { throw 'tsc' }
node --test --test-concurrency=1 tests/kafka-range-r97.test.mjs
if ($LASTEXITCODE) { throw 'test' }
node --max-old-space-size=1300 --input-type=module -e "import {build} from 'vite'; await build({envFile:false,build:{outDir:'../target/r97/after',emptyOutDir:false}})"
if ($LASTEXITCODE) { throw 'build' }
node tests/kafka-r97.browser.mjs
if ($LASTEXITCODE) { throw 'browser' }
```

原版比較用 `node tests/kafka-r97.browser.mjs --before`。本次先將修正前的靜態建置留在 `target/r97/before`，修正後放在 `target/r97/after`，兩者皆不上版。若要重建舊版，從本輪父提交的獨立副本以同一方式建置，將輸出位置指向本次測試副本的 before 目錄即可。腳本會更新相應截圖。
