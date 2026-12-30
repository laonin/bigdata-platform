# R100 ｜ Doris SQL 跨環境未存草稿

基線為本工作樹的 `4d5e58d`。核對 [R88 的 375 原圖](../r88/after-375-dialog.png) 與 OpenSpec [工程工作區](../../../openspec/changes/enterprise-data-platform-ux-redesign/specs/engineering-workspace/spec.md) 的窄屏操作、取消與焦點返回、同環境保稿及切換隔離。修前重新操作，未以靜態圖推論鍵盤結果。

## 重現及驗收

桌面 1366×850、375×812 觸控模擬，Edge 159.0.4402.78。修前兩尺寸繁中，修後兩尺寸各跑繁中、簡中、英文、日文。每次均啟動、關閉再重啟靜態站 `127.0.0.1:18184`，測完關閉。R100 測例只接受合成 GET，登入態、環境、權限、來源、庫表是記憶體替身。登出只開提示並取消。無真實帳號、資料庫或外部請求。

| 操作 | 修前觀察 | 修後實測 |
| --- | --- | --- |
| 在 qa_a / same / ledger 編輯，頁首選 qa_b | 亮紅「放棄並繼續」，保稿是未勾選的核取方塊。取消已有焦點，未重現直接 Enter 丟稿 | 顯示目標。「留在此頁」預設焦點，另列「保留草稿並切換（需重綁）」「放棄草稿並切換」。四語逐字比對，按鈕高至少 44 px 且在可見範圍內，頁面無橫向溢位 |
| 直接 Enter，重新開啟後 Esc，點留在此頁 | 皆保留 SQL 與原環境 | 同樣保留。另驗桌面方向鍵選環境、Shift+Tab 到末項、Tab 循環、移到保留後 Esc、點遮罩。取消後焦點回頁首選單 |
| 改選叢集、切到 Kafka 頁籤、進概覽後再切環境 | 這三條路徑原本都沒有保留 | 仍沒有。逐項取消、返回後原稿未變 |
| 有草稿時開啟登出提示 | 錯列可保留。375 的「更多」抽屜還遮住確認框，點擊取消超時，中心點命中抽屜，改按 Esc 可退出 | 取消與放棄兩項，沒有保留。確認框在抽屜上方，實點留在此頁成功，未發送登出 |
| 明確保留，目標清單也有 same，但排在 other 之後 | 修後加驗 | 顯示草稿來源和目標 qa_b / other / books，未沿用舊來源為綁定，歷史 0、無結果。執行鍵停用，Ctrl+Enter 不送出。進概覽後用瀏覽器返回仍須重綁。明確放棄回 A 不還原該稿 |

## 回歸結果

- 修前建置入口 `index-DLlfgSJE.js`，修後 `index-C27f1OWz.js`。TypeScript、Vite 與 7 項針對性 Node 測試通過，0 失敗、0 跳過。R100 瀏覽器修前 2 組重現，修後 8 組通過，0 次 SQL。
- R88 同一修後建置重跑 6 組通過，合成 SQL 共 24 次。繁中兩尺寸各 6 次，375 簡中、英文、日文各 4 次，375 繁中檢視者 0 次且無保留或執行入口。涵蓋同名環境、慢結果、返回、空清單及 503 復原、B → A → B、切換來源與庫、截斷提示、明確綁定後另按執行。腳本相容舊核取方塊和新按鈕，重播圖另存 `target/r100/r88-replay/`。R88 原圖不更新。

## 實作邊界

- 只調整探索器內的 Doris 提示與測試。沿用共用焦點管理。App 對登出與換環境都呼叫同一個 scope 回呼，因此只在頁首選單 change 同步冒泡、前景 Doris 有執行權與手寫 SQL 時提供保留。日後若主殼改選單或非同步流程，預設不提供保留，應重跑本腳本。這是辨識操作的相依點，沒有新增授權。
- 沿用 R88 單次環境切換的記憶體交接，確認前核對草稿和環境代次，切換後再核對目標代碼與新訊號。只移交 SQL 和供人辨識的來源說明，沒有可執行的舊綁定、歷史或結果。未改權限、App、API 或儲存方式。
- 未驗實體手機、螢幕閱讀器、其他瀏覽器、真實權限變更、登出完成、真實 SQL、後端或全站回歸。儲存檢查限 localStorage、sessionStorage、history.state 和網址的合成標記。未測真實服務端取消。

## 截圖

| 情境 | 桌面 | 375 |
| --- | --- | --- |
| 繁中切換 | [修前](before-1366-dialog.png) · [修後](after-1366-dialog.png) | [修前](before-375-dialog.png) · [修後](after-375-dialog.png) |
| 登出提示 | [修前](before-1366-logout.png) · [修後](after-1366-logout.png) | [修前](before-375-logout.png) · [修後](after-375-logout.png) |
| 返回後待重綁 | [桌面](after-1366-rebind.png) | [375](after-375-rebind.png) |
| 簡中切換 | [桌面](after-1366-dialog-zh-CN.png) | [375](after-375-dialog-zh-CN.png) |
| 英文切換 | [桌面](after-1366-dialog-en.png) | [375](after-375-dialog-en.png) |
| 日文切換 | [桌面](after-1366-dialog-ja.png) | [375](after-375-dialog-ja.png) |

## 本機重跑

工作目錄為獨立副本的 `platform-ui`，沿用本機離線依賴、Node 24、Edge 及 Playwright 1.51.1。設定 CPU 親和性與暫存目錄後執行。瀏覽器腳本每輪先在回環埠啟動、關閉並重新監聽，再開始操作，若埠被占用則改用系統指派埠。測完自動關閉，不需開發伺服器。

```powershell
$ErrorActionPreference = 'Stop'
[System.Diagnostics.Process]::GetCurrentProcess().ProcessorAffinity = 3
$env:GOMAXPROCS = '2'
$env:RAYON_NUM_THREADS = '2'
$env:UV_THREADPOOL_SIZE = '2'
$env:OMP_NUM_THREADS = '1'
$tmp = Join-Path (Get-Location) '../target/r100'
[void][IO.Directory]::CreateDirectory($tmp)
$env:TEMP = $env:TMP = (Resolve-Path $tmp).Path
$env:BDP_PW = "$env:LOCALAPPDATA\npm-cache\_npx\a8a7eec953f1f314\node_modules\playwright"
node --max-old-space-size=1400 node_modules/typescript/bin/tsc --noEmit
if ($LASTEXITCODE) { throw 'tsc' }
node --test --test-concurrency=1 --test-name-pattern="^Doris|^SQL consoles|^SQL draft guard|^multi-SQL splitter" tests/review-contracts.test.mjs tests/offline.test.mjs
if ($LASTEXITCODE) { throw 'test' }
node --max-old-space-size=1300 --input-type=module -e "import {build} from 'vite'; await build({envFile:false,build:{outDir:'../target/r100/after',emptyOutDir:false}})"
if ($LASTEXITCODE) { throw 'build' }
node tests/explorer-r88.browser.mjs --r100
if ($LASTEXITCODE) { throw 'R88' }
node tests/explorer-r100.browser.mjs
if ($LASTEXITCODE) { throw 'browser' }
```

原版比較用 `node tests/explorer-r100.browser.mjs --before`。本次先將修正前的靜態建置留在 `target/r100/before`，修正後放在 `target/r100/after`，兩者皆不上版。若要重建舊版，從本輪父提交的獨立副本以同一方式建置，將輸出位置指向本次測試副本的 before 目錄即可。腳本會更新相應截圖。
