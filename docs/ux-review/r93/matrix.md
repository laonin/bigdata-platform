# R93 ｜ Carbon 17 資料源清單與診斷

基線 `9ba8bb9`，啟動前為乾淨的 detached 工作樹。僅調整資料源頁、測試與本輪證據。桌面 Edge 1366×850 與 375×812 觸控模擬，繁中操作。以獨立靜態站 `127.0.0.1:18184` 重啟驗收。全部 API 均以 Playwright 在瀏覽器攔截，合成資料只存於測例記憶體，沒有資料庫或外部服務。封鎖站外請求、未列出的 API、Service Worker。未執行儲存、刪除及真正的網路探測。

修正前兩種尺寸皆重現。修正後兩種尺寸各 2 組身分情境通過，合計 8 次合成連線測試。TypeScript、Vite 與 2 項既有針對性測試通過，0 跳過。建置入口由 `index-CeTpZEhB.js` 變為 `index-t_NuiG8C.js`。

## 實際操作

| 動作 | 修前 | 修後 |
| --- | --- | --- |
| 展開 Events，叢集 UP、來源待驗證、欄位空、無瀏覽入口 | 最近探測正常、註冊待驗證，缺少映射與當前使用權資訊。未看到原頁明稱物件可讀 | 只在展開時顯示四行。上次叢集探測正常、實體存在性未確認、未提供型別映射、沒有該引擎入口且物件讀寫未確認 |
| 展開 Audit，叢集 DOWN、來源 ACTIVE、座標已鎖定、有合成欄位型別 | 註冊與探測原本已分列 | 仍保留離線狀態。座標已鎖定不等於物件存在，登記型別未核對實體 |
| 開啟編輯，測試 East 成功，改選 West | West 下仍顯示 East 的綠色成功與舊端點 | 立即清除。結果旁說明只測連線 |
| 測 West，暫扣回應，切回 East 才釋放 | 晚回的 West 成功又出現在 East | 不顯示。再測 East 先失敗再重試成功，切換後歸零 |
| 無編輯權、可開 Kafka 瀏覽頁，故意給不一致的叢集代碼 | 修後加驗 | 探測未知。可開頁仍未確認物件讀寫。沒有新增入口 |
| Doris 的 SQL 執行端為 MAPPED，另有目錄異常項目 | 修後加驗 | 開發欄明示執行端映射，欄位型別仍未核對。異常項目無開發入口，映射未知 |

## 證據依據與邊界

- Carbon 17 要求四項分開。核對 OpenSpec 的 `responsive-console-i18n/specs/responsive-console-ui/spec.md` 清單、手機與測試連線條款，以及 `realtime-feature-platform/specs/platform-foundation-and-datasource/spec.md` 的註冊、結構與查找表要求。這些驗收條款不能當成某個物件已驗證的證明。
- 靜態審閱 `DatasourceService.evaluateVerificationAndConnectivity`，已識別的 ACTIVE 叢集可給來源 physicalVerified。連線檢查器可走 TCP、Kafka 叢集描述或 Doris SELECT 1。這些都不能證明特定 Topic／資料表存在。欄位只取登記的 fields 型別。開頁能力只對應當前選單、頁籤和瀏覽 API 權限。執行端對應關係依 `SourceCatalog` 與既有 `developmentSource`，不作欄型或物件授權推論。
- 表單版本改變後忽略舊結果與舊錯誤，不保證伺服器取消探測。本輪不新增物件存取、不改後端。未驗真機、真實權限、帳號、資料庫、欄位比對、寫入、全站回歸。四語文案通過型別檢查，瀏覽器實跑繁中。

## 畫面

| 情境 | 桌面 | 375 |
| --- | --- | --- |
| 原清單 | [1366](before-1366-list.png) | [375](before-375-list.png) |
| 舊結果仍顯示 | [1366](before-1366-stale.png) | [375](before-375-stale.png) |
| 診斷 | [1366](after-1366-list.png) | [375](after-375-list.png) |
| 成功範圍 | [1366](after-1366-probe.png) | [375](after-375-probe.png) |
| 換目標後 | [1366](after-1366-changed.png) | [375](after-375-changed.png) |
| 執行端映射 | [1366](after-1366-worker.png) | [375](after-375-worker.png) |

## 本機重跑

工作目錄為獨立副本的 `platform-ui`，沿用本機離線依賴、Node 24、Edge 及 Playwright 1.51.1。設定 CPU 親和性與暫存目錄後執行。瀏覽器腳本每輪先在回環埠啟動、關閉並重新監聽，再開始操作，若埠被占用則改用系統指派埠。測完自動關閉，不需開發伺服器。

```powershell
$ErrorActionPreference = 'Stop'
[System.Diagnostics.Process]::GetCurrentProcess().ProcessorAffinity = 3
$env:GOMAXPROCS = '2'
$env:RAYON_NUM_THREADS = '2'
$env:UV_THREADPOOL_SIZE = '2'
$env:OMP_NUM_THREADS = '1'
$tmp = Join-Path (Get-Location) '../target/r93'
[void][IO.Directory]::CreateDirectory($tmp)
$env:TEMP = $env:TMP = (Resolve-Path $tmp).Path
$env:BDP_PW = "$env:LOCALAPPDATA\npm-cache\_npx\a8a7eec953f1f314\node_modules\playwright"
node --max-old-space-size=1400 node_modules/typescript/bin/tsc --noEmit
if ($LASTEXITCODE) { throw 'tsc' }
node --test --test-concurrency=1 --test-name-pattern="^cluster probes|^Doris quick start" tests/offline.test.mjs
if ($LASTEXITCODE) { throw 'test' }
node --max-old-space-size=1300 --input-type=module -e "import {build} from 'vite'; await build({envFile:false,build:{outDir:'../target/r93/after',emptyOutDir:false}})"
if ($LASTEXITCODE) { throw 'build' }
node tests/datasources-r93.browser.mjs
if ($LASTEXITCODE) { throw 'browser' }
```

原版比較用 `node tests/datasources-r93.browser.mjs --before`。本次先將修正前的靜態建置留在 `target/r93/before`，修正後放在 `target/r93/after`，兩者皆不上版。若要重建舊版，從本輪父提交的獨立副本以同一方式建置，將輸出位置指向本次測試副本的 before 目錄即可。腳本會更新相應截圖。
