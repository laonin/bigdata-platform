# R141　停止失聯後的重查與概覽統計

## 版本與判定

R137 的原版紅測保存在獨立提交 `bfe3049894b3fbafc6ec50572eda140c0c0ffc7e`，其父提交為 R123 `6407ce4eeff029a06f1e64ef726e4768810d9f38`。原始說明可用 `git show bfe3049:docs/ux-review/independent-qa137-ops/README.md` 讀取。本輪從 R131 `f7d96346980739cd68009f2002abec35e985b6cd` 新建 detached 工作樹，先建置及重驗，再改前端。R126 處理集群編輯。R127 已處理原確認框重送、失聯提示、自然完成與遲到回覆，保留其操作流程。

| 合成瀏覽器操作 | R131 實測 | R141 實測 |
| --- | --- | --- |
| 正常停止 #137 執行 #1371 | 1 POST，清單 GET 顯示 CANCELED | 同左 |
| 確認時已自然完成 | API 原樣回 FINISHED，模擬遠端取消 0 次，畫面已完成，無發送宣稱 | 同左 |
| 服務端轉 CANCELED 後回覆斷線 | 提示未確認，原確認框消失。按重新查詢，1 GET 顯示 CANCELED | 同左 |
| 轉 CANCEL_REQUESTED 後斷線，留在原頁 | 重查後可另開「再次請求停止」，取消確認合計 1 POST | 同左 |
| **斷線後切到概覽，瀏覽器返回作業** | 顯示舊 RUNNING，重查提示消失。手動重開確認可發出第 2 POST，兩次 POST 間 GET 為 0 | 仍顯示上次查到的 RUNNING，提示保留且無停止入口。按重查後 1 GET 讀到 CANCEL_REQUESTED，取消新確認合計 1 POST |
| **概覽開啟自動更新後讓 #137 失敗** | 真實等待 10 秒，組件 GET 1→2，作業 GET 1→1，時間前進但仍顯示失敗 0 | 組件與作業 GET 各 1→2，分別標時間，點擊前失敗數已由 0 變 1 |
| 點失敗、查看清單、切換執行及返回 | FAILED 命中 1/3。#1372 的 A_ONLY 第 1 行換為 #1373 的 B_ONLY 第 2 行。失敗筆數不變時更換為 #138，舊詳情清除 | 同左。清單 503 隱藏舊列及日誌，重試保留篩選。返回焦點依序回到清單入口及失敗數。點全部得 3 筆，#139 缺執行狀態顯示 UNKNOWN |

### 證據

- 修前繁中 [停止紀錄](evidence/before/zh-TW/cancel.json) · [概覽紀錄](evidence/before/zh-TW/overview.json) · [手機返回](evidence/before/zh-TW/cancel-375-returnLost.png) · [手機過期](evidence/before/zh-TW/overview-375-stale.png)
- 修後繁中 [停止紀錄](evidence/after/zh-TW/cancel.json) · [概覽紀錄](evidence/after/zh-TW/overview.json) · [手機返回](evidence/after/zh-TW/cancel-375-returnLost.png) · [手機更新](evidence/after/zh-TW/overview-375-updated.png) · [桌面更新](evidence/after/zh-TW/overview-1366-updated.png)
- 窄屏 [英文確認](evidence/after/en/cancel-320-pendingRetry.png) · [英文失聯重試](evidence/after/en/overview-320-poll503.png) · [簡中返回](evidence/after/zh-CN/cancel-320-returnLost.png) · [日文概覽](evidence/after/ja/overview-320-updated.png)

每份 JSON 記錄入口 JS、SHA-256、瀏覽器版本、隨機埠、請求、斷言和關站狀態。before 的 passed 表示重現預期現象，包含缺陷。修前入口 `index-DNfhy-lI.js`，修後 `index-DKLMTcKg.js`。桌面 1366×768 滑鼠與 375×812 觸控為繁中，修後另跑 320×568 觸控簡中、英文、日文。截圖檢查頁面無水平溢出，實際操作按鈕及取消，未對所有控件做逐像素審查。

## 修正範圍

- [作業頁](../../../platform-ui/src/pages/ComputeJobsPage.tsx) 與 [操作狀態](../../../platform-ui/src/pages/JobActionStatus.tsx) 在使用者、權限及環境範圍內以 WeakSet 記住送出停止時的列物件。退出後不沿用舊等待回呼，同一舊列仍需重查。成功讀取清單後用新列的執行和狀態。重新查詢只讀取清單，未自動呼叫停止或同步。重查 503 時舊確認不可用，重試讀入 #1372，必須重新確認。
- [查詢與輪詢](../../../platform-ui/src/App.tsx) 僅在概覽可見、自動更新開啟且有概覽及作業讀取權時追加作業查詢，沿用 15 秒上限與讀取前後權限核對。每次正常輪詢增加 1 次列表、2 次身分 GET。手動讀取優先，離開概覽令舊輪詢失效。[概覽](../../../platform-ui/src/pages/ClusterOpsPage.tsx) 以四語分列組件與作業讀取時間。作業 503 時時間與數字顯示破折號，停用下鑽，可單獨重試。
- [概覽測試](overview.mjs) 另以合成 visibilitychange 觸發同一處理器，驗證 503、重試、關閉自動更新、較晚返回的舊資料不能覆寫新清單。第一輪統計使用實際計時器。

- [跨頁延遲及鍵盤測試](race.mjs) 在繁中桌面及手機暫扣停止前的概覽清單。停止回覆失聯、回到概覽才放行舊清單，再返回作業，重查限制仍有效。主動 GET 後看到 CANCEL_REQUESTED，Esc 關閉再次確認未送出。重新開啟連按兩次 Enter 只增加 1 POST，這次回讀 CANCELED。兩次有意確認之間各有 1 次 GET。另以無作業權限的合成身分重新開概覽並觸發更新，作業讀取 0 次。[兩尺寸請求紀錄](evidence/after/zh-TW/race.json)

## 離線重跑

使用 Windows PowerShell 7、Node 24、預裝 Chrome 和本機 Playwright。從這個獨立工作樹的根目錄執行，保留本輪 before 和 after，新的驗收寫入 `evidence/verify/`。依賴已備妥時可略過 npm ci。切勿把測試指向外站或既有服務。

```powershell
[System.Diagnostics.Process]::GetCurrentProcess().ProcessorAffinity = [IntPtr]3
$env:GOMAXPROCS = '2'
$env:UV_THREADPOOL_SIZE = '2'
$env:NODE_PATH = Join-Path $HOME '.cache/codex-runtimes/codex-primary-runtime/dependencies/node/node_modules'
Set-Location platform-ui
npm.cmd ci --offline --ignore-scripts --no-audit --no-fund
if ($LASTEXITCODE) { throw 'ci' }
node node_modules/typescript/bin/tsc --noEmit
if ($LASTEXITCODE) { throw 'tsc' }
node --input-type=module -e "import {build} from 'vite'; await build({envFile:false,build:{outDir:'dist'}})"
if ($LASTEXITCODE) { throw 'build' }
node --test --test-concurrency=1 --test-name-pattern="all four locale|job binding|uses the attempt over the job status" tests/review-contracts.test.mjs
if ($LASTEXITCODE) { throw 'contracts' }
foreach ($lang in 'zh-TW','en','zh-CN','ja') {
  foreach ($suite in 'cancel','overview') {
    node "../docs/ux-review/r141/$suite.mjs" $suite verify $lang
    if ($LASTEXITCODE) { throw "$suite $lang" }
  }
}
node ../docs/ux-review/r141/race.mjs race verify zh-TW
if ($LASTEXITCODE) { throw 'race' }
```

[測試站](lab.mjs) 只在 127.0.0.1 的系統分配埠提供本次 dist 靜態檔。瀏覽器離線、禁用 service worker，僅允許清單中的本地資源與模擬 API。[停止案例](cancel.mjs) 只攔截合成作業 #137 的停止請求。若另有乾淨 R131 測試副本，可搭配其 dist 在副本執行同一組 cancel 和 overview 的 before 模式，限定 zh-TW。不要在本輪樹覆蓋已存證據。

## 邊界

本輪檢查前端請求次數及顯示狀態。合成 API 的停止結果、執行批次、授權和日誌均為腳本設定。未連真實後端、Flink 或資料庫，未測多分頁或多人並發、服務端冪等性、長時間壓力、實機及其他瀏覽器。清單重查只反映服務端當下回報，仍可能有引擎回報延遲。使用者重查後仍可明確再次請求停止。畫面時間是瀏覽器讀取時間。未整合、未部署。
