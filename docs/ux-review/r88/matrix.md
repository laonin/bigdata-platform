# R88 獨立 QA ｜ Carbon 18 資料瀏覽 Doris SQL

工作樹 `bdp-r71-qa` 從乾淨的 detached `72d2259` 切至 `1238aa9f4a1d4a4794ecb088f81cbb00d0610b1a`。範圍限資料瀏覽頁、該頁測試與證據。未動後端、全站切換流程、離線開發或回歸腳本。

## 結論

基線有三項可重現的驗收缺口。環境切換缺少保稿選項，離開頁面後完成的查詢會在返回時出現，欄位截斷和回傳範圍未清楚標明。建議合併修正後再驗收第 18 項。基線的取消與明確放棄本來就有效，未重現未經確認的跨環境送出或 A 結果混入 B。

**實跑**　Node 24.21.0、Playwright 1.51.1、Edge 159.0.4402.78。兩個建置均用 `127.0.0.1:18184` 啟動、關閉、重啟再操作，測完關閉。靜態站只供應本機建置。新瀏覽器上下文攔截所有 API，使用合成身分、授權、清單與查詢回應，封鎖站外請求和 Service Worker。沒有 Vite dev、轉送、真實登入、連庫、部署或推送。兩個環境共用相同來源 ID、名稱、主機、連接埠和預設庫 `same / ledger`。舊版入口 `index-D4Iz-g4y.js`，修正版 `index-CeTpZEhB.js`。

| 實際操作與期望 | 基線觀察 | 修後結果 |
| --- | --- | --- |
| A 手寫 SQL，選 B，按取消，再次切換。應能選擇保留草稿 | 取消留在 A，只有取消與放棄。明確放棄後 B 回到範例 | 勾選後取消仍留 A，重開不沿用勾選。勾選並確認才保留 SQL。未勾選確認仍放棄 |
| A 執行後暫扣回應，點概覽，釋放後用瀏覽器返回，再從導覽重新進入 | 返回看見 `QA88_LATE`，歷史也新增 | 保留原稿，提示停止等待，不顯示晚到結果。歷史只剩先前完成的 1 筆 |
| A 查詢未完成時切 B，進入同名同庫後放行舊回應 | 明確放棄後無跨環境結果 | 顯示來源與目標，歷史 0、無結果。執行鈕、預覽、計數、建表 DDL 停用，Ctrl+Enter 無送出。確認綁定也不執行，另按執行才送至 `qa_b / same / ledger` |
| 查詢上限選 100，模擬尚有更多列，第二列 memo 超長 | 只有達上限標籤，沒有欄位警示 | 顯示僅前 100 筆、8192 UTF-16 單位和 `memo [2]`。一般短字串帶相同後綴不會觸發警示 |
| B 編輯未存內容後查詢，舊 B 請求暫扣，連續確認 B → A → B。A 清單空，B 回 503，按重試後釋放舊 B | 修後新增 | 待查期間舊 SQL 與舊結果一致。空與錯誤時唯讀保稿，復原後仍須重綁。晚到的同環境舊請求未新增結果或歷史 |
| 已綁來源換叢集按 Esc，在概覽切環境按取消再回來。待綁來源快速換 other → same → other，庫選空值、books → ledger → books | 修後新增 | Esc 與取消保留現狀。空庫不能確認，同名不自動綁定。確認後 Ctrl+Enter 的標頭、來源路徑、庫、SQL、上限均符合 `qa_b / other / books` 與最新稿 |
| 檢視權限缺 SQL 授權，輸入後按快捷鍵及切環境 | 修後新增 | 沒有執行鍵或跨環境保稿選項，取消仍保留稿，0 次 SQL |
| 檢查 localStorage、sessionStorage、history.state、URL | 修後新增 | 執行與切換後抽查未出現合成草稿或結果標記 |

- **瀏覽器**　修前 2 個情境成功重現，合計 6 次合成 SQL。修後 6 個情境通過，合計 24 次合成 SQL。繁中 1366×850 和 375×812 各 6 次，簡中、英文、日文 375 各 4 次，另有繁中 375 檢視權限 0 次。其他語系覆蓋到首次綁定並查詢，日文另有 Kafka 優先頁籤。無未預期 API、站外請求或頁面例外。以上是前端請求計數。
- **本機檢查**　TypeScript 與正式建置通過。兩個既有測試檔按名稱選取 7 項，通過 7，失敗、取消及跳過各 0。涵蓋 SQL 編輯器、多語句解析、自動完成、授權環境標頭、亂序回應、草稿守衛與歷史。未跑全站或後端回歸。
- **靜態審閱**　App 切換環境會更換請求訊號並重掛資料瀏覽，而同環境離頁會保留隱藏編輯器。保稿只借用新一代訊號在記憶體中交接一次，受 Doris 頁籤與操作權限限制。交接僅含 SQL 和提示用來源識別，不複用舊綁定、結果或歷史。等待確認時停用由 SQL 推導的表與欄位預取。離頁時中止等待並遞增請求序號。
- **邊界**　需在資料瀏覽頁主動保稿。在其他模組切換仍可取消並回資料瀏覽，或明確放棄。登出與切換共用確認框，登出一律清除，該分支僅審碼。整頁重載、關頁和權限變更不承諾復原。SQL 內寫死的庫名需自行核對，沒有自動改寫。合成延遲在瀏覽器取消後可能已被傳輸層攔下，另有既有測試直接完成亂序 Promise。未驗真機、真實 Doris、伺服器取消或查詢結果正確性。
- **截斷契約**　靜態核對 `DorisExplorerService.java`。列截斷由 `truncated` 提供，欄位只有 8192 個 UTF-16 單位加 `...[truncated]` 的文字標記。列號從 1 起算，依回傳順序。原文剛好完全符合此形狀時無法辨別，也無從得知總列數與原始長度。建議後端日後提供逐欄截斷資訊。

## 截圖

| 情境 | 桌面 | 375 |
| --- | --- | --- |
| 原確認框 | [1366](before-1366-dialog.png) | [375](before-375-dialog.png) |
| 明確放棄後 | [1366](before-1366-discard.png) | [375](before-375-discard.png) |
| 原返回狀態 | [1366](before-1366-late.png) | [375](before-375-late.png) |
| 原截斷顯示 | [1366](before-1366-cut.png) | [375](before-375-cut.png) |
| 保稿選項 | [1366](after-1366-dialog.png) | [375](after-375-dialog.png) |
| 同名庫待綁定 | [1366](after-1366-bind.png) | [375](after-375-bind.png) |
| 離頁後返回 | [1366](after-1366-late.png) | [375](after-375-late.png) |
| 截斷範圍 | [1366](after-1366-cut.png) | [375](after-375-cut.png) |
| 重試與重綁後執行 | [1366](after-1366-rebound.png) | [375](after-375-rebound.png) |

## PowerShell 複跑

在此獨立工作樹的 `platform-ui` 下執行。需已備妥本機依賴、Edge 與 Playwright。下列路徑為本次離線快取位置。每輪會重寫相應截圖。若 18184 已占用，腳本自行要求隨機回環埠並印出實際位址。不要用開發代理。

```powershell
$ErrorActionPreference = 'Stop'
[System.Diagnostics.Process]::GetCurrentProcess().ProcessorAffinity = 3
$env:GOMAXPROCS = '2'
$env:OMP_NUM_THREADS = '1'
$env:RAYON_NUM_THREADS = '2'
$env:UV_THREADPOOL_SIZE = '2'
$tmp = Join-Path (Get-Location) '../target/r88'
[void][IO.Directory]::CreateDirectory($tmp)
$env:TEMP = $env:TMP = (Resolve-Path $tmp).Path
$env:BDP_PW = "$env:LOCALAPPDATA\npm-cache\_npx\a8a7eec953f1f314\node_modules\playwright"
node --test --test-concurrency=1 --test-name-pattern="^Doris|^SQL consoles|^SQL draft guard|^multi-SQL splitter" tests/review-contracts.test.mjs tests/offline.test.mjs
if ($LASTEXITCODE) { throw 'test' }
node --max-old-space-size=1400 node_modules/typescript/bin/tsc --noEmit
if ($LASTEXITCODE) { throw 'tsc' }
node --max-old-space-size=1100 node_modules/vite/bin/vite.js build
if ($LASTEXITCODE) { throw 'build' }
node tests/explorer-r88.browser.mjs
if ($LASTEXITCODE) { throw 'browser' }
```

僅當全新隔離副本沒有依賴時，先完成上方環境設定，再執行以下離線安裝，接著執行測試與建置。

```powershell
$npm = Join-Path (Split-Path (Get-Command node.exe).Source) 'node_modules/npm/bin/npm-cli.js'
[IO.File]::WriteAllText("$tmp/u.ini",'')
[IO.File]::WriteAllText("$tmp/g.ini",'')
node $npm ci --offline --ignore-scripts --no-fund --no-audit --no-update-notifier --logs-max=0 "--userconfig=$tmp/u.ini" "--globalconfig=$tmp/g.ini"
if ($LASTEXITCODE) { throw 'offline install' }
```

比較原版可另跑 `node tests/explorer-r88.browser.mjs --before`。本次在修改前將基線建置的 `dist` 複製到本樹 `target/r88/baseline`，該目錄不上版。若需重建，僅在全新隔離目錄從上述基線 commit 匯出 platform-ui，依上方離線方式建置並將 dist 內容置於該目錄。不要切換或覆寫他人工作樹。
