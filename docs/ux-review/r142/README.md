# R142 平臺與叢集管理時序修正

R137 原版紅測在獨立提交 `c14dae8e6e7259c5f5e03d707a407c10910b91e1`，父提交為 R123 `6407ce4eeff029a06f1e64ef726e4768810d9f38`。本工作樹從 R131 `f7d96346980739cd68009f2002abec35e985b6cd` 開始，沒有合併 R137。先建置未改的 R131，再用同一組時序複查。R126 已在叢集編輯確認前重讀物件和引用，因此補了合成 GET /clusters/12。R127 的作業取消流程未改。原有叢集編輯待確認時收權的保護仍生效，維持對照。

## 實測與判斷

[Playwright 程式](run.mjs) 對應 [R131 修改前](evidence/before/results.json)、[修正後](evidence/after/results.json)、[追加時序](evidence/extra/results.json)。每例用獨立 context，依請求或畫面狀態放行 Promise。每一輪 JSON 的 events 記錄先後，writes 是攔截到的合成 PUT 或 POST，shots 為同目錄 PNG。REPRODUCED 代表重現問題。FIXED 表示修正斷言通過，同一情境不同語言與尺寸會重複計數。CONTROL 是正常或錯誤對照。before 退出碼 0 表示成功觀察到預期反例。

| 情境 | 修改前 R131 | 本次結果 |
| --- | --- | --- |
| list-late / list-reduced | a 停用非預設 b，PUT 200 後扣住 GET，切到 c 或留在 a 收權，放行後仍顯示 ACTIVE 且可選 | 未同步時 b 隱藏，新清單在舊 GET 放行前已顯示 DISABLED。放行後卡片與頂欄仍不能選 b |
| list-serial | 先等讀取再切換，正確停用 | 維持正確 |
| late / serial | b 儲存中按取消，進入 c 編輯。b 成功時關閉 c，重開草稿遺失。先等 b 完成則正常 | 按關閉後仍可編輯 c。兩種次序均保留草稿，只有 b 的一次 PUT |
| probe-switch / probe-same | a 巡檢中切到 c，模擬回覆放行前已顯示中止失敗。留在 a 正常 | c 無舊錯誤或成功提示。留在 a 顯示對應成功 |
| review-reduced / review-same | 確認中收權會退出編輯。同權限取消確認保留草稿 | 兩例均維持，無 POST 或 PUT |
| list-failed / probe-reduced / probe-error | 未列入原版 | 清單 503 仍不提供 b，手動重試恢復。收權中止巡檢無誤報，同環境 503 仍指明 a / qa-a |
| put-switch / put-reduced | 未列入原版 | 先關閉儲存視窗，切換或收權完成後才放行 b 的 PUT。當前清單自動更新，無舊成功提示 |
| late-conflict | 未列入原版 | b 的 409 不影響 c 草稿。視窗內有 b 未確認提示，確認可見區域和中心點沒有被遮住 |

### 主要證據

- [停用後仍可選](evidence/before/375-list-late-after.png) → [等待同步](evidence/after/375-list-late-pending.png) → [新環境](evidence/after/375-list-late-after.png) · [只收權](evidence/after/1366-list-reduced-after.png) · [模擬讀取失敗](evidence/after/375-list-failed-failed.png) · [重試](evidence/after/375-list-failed-retried.png)
- [草稿丟失](evidence/before/1366-late-reopened.png) → [保留草稿](evidence/after/1366-late-retained.png) · [英文](evidence/after/en-375-late-retained.png) · [日文](evidence/after/ja-375-late-retained.png) · [簡中](evidence/after/zh-CN-375-late-retained.png) · [繁中衝突](evidence/extra/375-late-conflict-retained.png)
- [中止誤報](evidence/before/375-probe-switch-before-release.png) → [切換後](evidence/after/375-probe-switch-after.png) · [當前範圍失敗](evidence/after/375-probe-error-after.png) · [確認中收權](evidence/after/375-review-reduced-after.png)

## 修正邊界

- `platform-ui/src/App.tsx` 原本正確丟棄跨代 GET，卻沒有補讀。保留序號與環境檢查，在同一登入期間全域異動成功時使先前清單請求失效，先排除受影響 ID，直到有效 GET 回來。切換或收權使世代變更時，仍待同步才補讀。失敗保留重試提示，沒有定時重送。登入切換清除待同步狀態。清單和表單分別處理，不靠重載頁面。
- `platform-ui/src/pages/AdminPage.tsx` 每次開啟環境表單都分配新序號。只能關閉送出時的視窗。保留一次一筆的儲存限制，明示關閉不會取消。舊環境或權限的巡檢回覆以原 AbortSignal 判別，保留當前範圍的失敗。未變更 API 路徑、異動目標、權限判斷及後端。
- 新增四語的清單、儲存狀態與背景結果文案。初版補測 409 時發現原本提示在新視窗下方，改在表單內顯示含物件代碼的結果。窄屏表單可捲動。保留 ACTIVE / DISABLED 狀態代碼。

### 本機執行記錄

| 階段 | 合成案例與截圖 | 動態埠 | 建置入口 |
| --- | --- | --- | --- |
| before | 18 例，8 重現、10 對照，40 PNG | 50083 | index-DNfhy-lI.js |
| after | 36 例，19 FIXED、17 CONTROL，81 PNG | 52888 | index-DKoZszwN.js |
| extra | 9 例，9 CONTROL，23 PNG | 54314 | index-DKoZszwN.js |

修改前入口 SHA-256 為 `ae2021e3223ebe339810668b2a7b5334c6b300584e3e62d2cce5434f22e9ccfa`。最終兩輪修正版均為 `4fcfa4dffeb2c82c40a9e31af19d4af15a39bd8830def126acca2f511864aaf8`。三輪皆已停止服務，無未預期路由或 pageerror。實測前版在未修改的 R131 工作樹完成，當時腳本只含繁中原始案例。其後同檔加入正向、追加和語言判斷，沿用原始前版輸出，故 before JSON 沒有 locale。下方封存方式供獨立複跑，未另外用封存副本重跑。

繁中 1366×768 滑鼠與 375×812 觸控各有 9 例前後對照，修正後各另驗 6 例。另以簡中、英文、日文各跑 5 個 375×812 情境。四語交集為 late、late-conflict、list-late、probe-switch、probe-error。修正後各截圖檢查頁面無水平溢位，late 與 late-conflict 加驗視窗內回覆文字與中心點可見。合計修改後 45 次觀察，只有 8 次直接對應繁中紅測，其他條件包含對照及擴充。

## 環境與複跑

Windows PowerShell 7，Node v24.21.0，Playwright 1.62.1，Chrome 159.0.8154.113。建置及測試程序繼承兩個邏輯處理器的親和性設定，npm ci 使用離線快取，tsc 和 Vite 建置完成。Vite 提示部分區塊超過 500 kB。沒有安裝外部依賴來源或開發伺服器。每輪只建立臨時 127.0.0.1:0 站供 Node 讀取限定靜態檔。瀏覽器離線，封鎖 service worker，所有 API 由 Playwright 記憶體 fixture 回覆，未預期請求會中止且記錯。只用程式內合成資料、.invalid 位址、模擬權限事件，沒有真實連線或授權操作。

在本提交的拋棄式本機副本根目錄執行。需已有本機 Chrome、Playwright 與 npm 快取。使用新 PowerShell 工作階段，複跑會覆寫本目錄對應階段的 evidence。下列 before 建置只將基線已追蹤的 platform-ui 匯出到本樹內新的暫存目錄，沒有操作原工作樹。若只驗修正版，可跳過匯出與 before。

```powershell
$ErrorActionPreference = 'Stop'
$proc = [System.Diagnostics.Process]::GetCurrentProcess()
$proc.ProcessorAffinity = 3
$env:GOMAXPROCS = '2'
$env:UV_THREADPOOL_SIZE = '2'
$env:npm_config_offline = 'true'
$env:BDP_PW = "$env:USERPROFILE/.cache/codex-runtimes/codex-primary-runtime/dependencies/node/node_modules/playwright"
function Build-AdminUI {
  Push-Location platform-ui
  try {
    npm.cmd ci --offline --no-audit --no-fund
    if ($LASTEXITCODE) { throw 'offline npm ci' }
    npm.cmd run build
    if ($LASTEXITCODE) { throw 'UI build' }
  } finally { Pop-Location }
}
$test = 'docs/ux-review/r142/run.mjs'
$base = 'f7d96346980739cd68009f2002abec35e985b6cd'
$tmp = New-Item -ItemType Directory -Path ('.r142-' + [guid]::NewGuid().ToString('N'))
git archive --format=tar --output="$($tmp.FullName)/baseline.tar" $base -- platform-ui
if ($LASTEXITCODE) { throw 'baseline export' }
tar.exe -xf "$($tmp.FullName)/baseline.tar" -C $tmp.FullName
if ($LASTEXITCODE) { throw 'baseline extract' }
New-Item -ItemType Directory -Force -Path "$($tmp.FullName)/docs/ux-review/r142" | Out-Null
Copy-Item -LiteralPath $test -Destination "$($tmp.FullName)/$test"
Push-Location $tmp.FullName
try {
  Build-AdminUI
  node $test before
  if ($LASTEXITCODE) { throw 'before' }
} finally { Pop-Location }
Build-AdminUI
foreach ($phase in @('extra','after')) {
  node $test $phase
  if ($LASTEXITCODE) { throw $phase }
}
```

## 未驗範圍

- 僅瀏覽器合成狀態。沒有查詢真實登入、授權後端或資料庫，沒有切入已停用的 b，無法據此判斷實際寫入、巡檢執行、跨環境存取或後端取消。沒有接觸主站、18123、外網或 GitHub。
- 測的是同一登入下的環境與動作權限變化。未測跨帳號、多分頁、實際斷線、權限輪詢延遲、環境新增刪除、預設與目前環境被停用、同物件多人競改、使用者／角色管理、完整 R126/R127 或全專案回歸。既有確認保護只核對一筆 Kafka 編輯，未實際提交叢集變更。
- 375×812 為 Chromium 行動觸控模擬。沒有實體手機、軟鍵盤或其他瀏覽器。四語交集限上述窄屏案例，不代表所有畫面翻譯驗收。未整合、部署或推送。
