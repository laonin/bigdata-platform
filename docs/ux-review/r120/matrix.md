# R120 ｜ Doris SQL 的送出內容、錯誤與歷史帶回

## 判定

建議將「確認帶回歷史後，舊請求仍能覆蓋結果」列為 Carbon 18 的合併阻斷案例。基線可重現，修後隔離驗收通過。Carbon 17 僅檢查探索器使用的來源識別與切換，未評估來源實體、映射、連通或實際查詢權限。沒有重現同環境跨來源、跨庫混入資料。

專用 detached 樹 `bdp-r71-qa` 原為 `86339a0cb25c25719cc3391d57e6de0d4762e64d`，確認乾淨、祖先關係成立後，以 ff-only 到 R116 `4ef53502df75a35201b7257dbbd33eca24f03313`。修前入口 `index-B9e0rhpV.js`，修後 `index-BsY1Wxv6.js`。先對照 [R88](../r88/matrix.md)、[R100](../r100/matrix.md) 的離頁、跨環境保稿與重綁，以及 [OpenSpec 工程工作區](../../../openspec/changes/enterprise-data-platform-ux-redesign/specs/engineering-workspace/spec.md) 的窄屏、取消與工作進度要求。本輪新案例固定在 lab。

## 實際操作

每次攔截 POST 都核對環境標頭、來源路徑、資料庫、SQL 原文和上限，以測試開關控制回應先後。A、B 是開頭相同、別名結尾分別為 `suffix_a`、`suffix_b` 的合成 SELECT。C 為 `SELECT 120 AS retry_c`。結果標記由替身指定，不模擬 SQL 引擎求值。

| 重現路徑與驗收條件 | 修前觀察 | 修後實測 |
| --- | --- | --- |
| east / ledger 送 A，上限 200。改成 B、100，再放行 A | 結果正確，但標籤裁掉唯一能區分 A、B 的結尾，也看不到送出上限 | 編輯器維持 B、100。結果列出 lab / east / ledger、200、完整 A 和 ROW_A |
| 送 B，手改為 C，等待後回 503 | 畫面只見 C、QA_ERROR 和通用錯誤，容易歸因到 C | 查詢中列 B、100，上次結果列 A、200。失敗清除結果，錯誤附實際送出的 B、100，保留 C |
| 失敗後選歷史 A，取消後再確認。另以按鈕送 C 失敗，按 Ctrl+Enter 重試 | 取消可保稿，但確認換成 A 後仍顯示 B 的錯誤。C 重試本來就有效 | 取消保留 C 和原錯誤。確認清錯，不送出。C 的兩次請求完全一致，成功後清錯，只有成功才入歷史 |
| B 待回時確認帶回同庫 A，再放行 B | 編輯器為 A，結果卻出現 LATE_B，歷史由 2 變 3 | 保留 A，顯示停止等待，沒有結果，歷史仍為 2。按執行前沒有自動查詢 |
| 刻意執行 B 成功，觀察 A、B 歷史並帶回 A | 兩項都裁成相同的前兩行 | 可辨識兩個結尾。超過 160 個 Unicode 碼點的預覽取前 96 與末 64，中段標省略。帶回完整原文與庫，保留當前上限 100 |
| ledger 查詢中改 books，按快捷鍵，確認後另送同文，再回舊 ledger。另帶回 ledger 的 C | 修後加驗 | 換庫未確認時按鈕停用、快捷鍵無送出。確認本身不執行。僅顯示 BOOK_ROW，歷史帶回還原 ledger / C 並清空結果 |
| east 等待 C 時選 west，Esc 後再切並確認。兩來源預設庫都為 ledger。west 編輯兩句，Ctrl+Home、Ctrl+Enter，再放行 east | 修後加驗 | Esc 保留 east、稿與等待狀態。確認清稿、結果與歷史。west 只送游標所在的第一句，結果來源 west，沒有 OLD_EAST。帶回歷史只有第一句 |

### 繁中瀏覽器截圖

| 畫面 | 375 修前 → 修後 | 1366 修前 → 修後 |
| --- | --- | --- |
| 改稿後的結果 | [前](before-375-result.png) → [後](after-375-result.png) | [前](before-1366-result.png) → [後](after-1366-result.png) |
| 延遲失敗 | [前](before-375-failure.png) → [後](after-375-failure.png) | [前](before-1366-failure.png) → [後](after-1366-failure.png) |
| 帶回歷史後放行舊查詢 | [前](before-375-restore.png) → [後](after-375-restore.png) | [前](before-1366-restore.png) → [後](after-1366-restore.png) |
| 歷史辨識 | [前](before-375-history.png) → [後](after-375-history.png) | [前](before-1366-history.png) → [後](after-1366-history.png) |
| 等待與上次結果 | [後](after-375-pending.png) | [後](after-1366-pending.png) |

### 修正與邊界

- 靜態核對 `bdpApi.dorisExecuteSql` 與 `DorisExplorerService.executeRegisteredSql`。API 以路徑識別來源，資料庫空字串表示不指定預設庫。回應沒有 SQL 和來源識別碼。摘要來自這次送出的請求，無法據此確認物理連線或引擎最終執行內容。
- 原先只在資料庫改變時重置查詢，同庫帶回未使舊請求失效。現在確認帶回或替換範例時中止前端等待、使舊序號失效並清理舊畫面。一般手動編輯仍可對照舊結果。執行中、錯誤與成功各取其送出時的資訊。單句與編輯器相同時結果區不重複列 SQL。無新增持久化。
- 歷史預覽仍可能略過只在中段有差異的文字，應帶回核對後再執行。前端中止不能證明伺服器停止。沒有驗證真 Doris、網路、實際帳戶、裝置軟鍵盤、其他瀏覽器或完整後端。375 為 Edge 觸控模擬。未修改後端、App、共用產品設定或規格。

## 實跑紀錄與複跑

Node 24.21.0、Playwright 1.51.1、Edge 159.0.4402.78。靜態站每輪獨占 `127.0.0.1:18184`、關閉再啟動，測完關閉。全部 API 在獨立瀏覽器上下文攔截，拒絕非本站流量、停用 Service Worker。未啟動開發代理或接觸真實服務。

| 項目 | 結果 |
| --- | --- |
| R120 修前 | 繁中 1366×850、375×812 皆重現，每組 6 次合成 SQL |
| R120 修後 | 1366×850 滑鼠、375×812 觸控，各跑繁中、簡中、英文、日文，共 8/8，每組 10 次合成 SQL。另以整合複跑指令重驗同一批 8/8，不重複計數 |
| R88 與 R100 原腳本 | R88 6/6，含唯讀身分零送出。R100 8/8，僅合成 GET |
| TypeScript、Vite、針對性 Node 測試 | 型別檢查與建置通過，Vite 有大於 500 kB 的分塊警告。Node 7 項通過，0 失敗、0 跳過 |

PowerShell 以 `platform-ui` 為工作目錄。使用整合版本機已建好的 `dist`、已安裝的 Edge 與離線 Playwright。若專案已可解析 Playwright，可略過下面的 `BDP_PW` 設定。測試自建回環站，埠衝突時由系統分配，無須既有站台或登入。

```powershell
[System.Diagnostics.Process]::GetCurrentProcess().ProcessorAffinity = 3
$env:GOMAXPROCS = '2'
$env:RAYON_NUM_THREADS = '2'
$env:UV_THREADPOOL_SIZE = '2'
$env:BDP_PW = "$env:LOCALAPPDATA\npm-cache\_npx\a8a7eec953f1f314\node_modules\playwright"
$tmp = Join-Path (Get-Location) '../target/r120'
[void][IO.Directory]::CreateDirectory($tmp)
$env:TEMP = $env:TMP = (Resolve-Path $tmp).Path
node tests/doris-r120.browser.mjs after
```

[獨立測試](../../../platform-ui/tests/doris-r120.browser.mjs) 沿用 [隔離站](../../../platform-ui/tests/isolated-review-site.mjs)。明確傳入 `after` 時讀取 `platform-ui/dist`，複跑截圖寫入 `../target/r120/replay/`。加 `--record` 才會更新本目錄的修後截圖。未指定此位置參數的舊腳本保留原行為。

如需自行建置，在上面的 Node 指令之前執行以下兩行。請在自己的隔離整合樹使用，無需下載依賴或載入環境檔。

```powershell
node --max-old-space-size=1400 node_modules/typescript/bin/tsc --noEmit
node --max-old-space-size=1300 --input-type=module -e "import {build} from 'vite'; await build({envFile:false,build:{outDir:'dist',emptyOutDir:false}})"
```

相關回歸依序執行。

```powershell
node --test --test-concurrency=1 --test-name-pattern="^Doris|^SQL consoles|^SQL draft guard|^multi-SQL splitter" tests/review-contracts.test.mjs tests/offline.test.mjs
node tests/explorer-r88.browser.mjs
node tests/explorer-r100.browser.mjs after
```

重現舊版時需另備 R116 基線的靜態產物，將上述建置的 `outDir` 設為 `../target/r120/before`。本輪以 `node tests/doris-r120.browser.mjs --before` 讀取該版本並記錄修前截圖。此模式斷言原缺陷存在，僅供基線取證，整合驗收用 `after`。
