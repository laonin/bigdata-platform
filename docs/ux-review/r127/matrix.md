# R127 ｜ Carbon 14 計算作業

## 結論

修前建議阻斷兩條易誤操作的路徑。其一，停止回覆未決時彈窗無法退出，傳輸失敗後又可直接再次送出。其二，舊同步回覆會在新嘗試畫面上宣稱舊狀態已同步。兩者在 1366、375 均已復現並通過修後驗收。本輪可合併前端修正。真實分散式停止與連續輸出仍未驗收。

- 僅在 `bdp-r71-qa`，乾淨 detached `5e4bbfb` 快進到 `6407ce4eeff029a06f1e64ef726e4768810d9f38`。讀取 scope123 與 Carbon 14，對照 [OpenSpec 的 Flink 嘗試狀態](../../../openspec/changes/configurable-multi-env-deployment/specs/flink-multi-mode-submission/spec.md)。
- [R98](../r98/matrix.md) 的 RETRY_WAIT 屬調度實例。[R115](../r115/matrix.md) 驗過計算作業錯誤摘要。這輪只處理計算作業頁的取消、狀態核對和讀取恢復，沒有重跑調度實例。
- 靜態核對 `ComputeJobController`、`ComputeJobService.cancelJob`、`refreshIdentity` 與 `AttemptPersistenceService.ACTIVE`。取消可先落為 CANCEL_REQUESTED，遠端未確認仍保留此狀態。已終結的作業可能只回傳原狀。同步也可能只回傳既有記錄。HTTP 成功不足以證明已送達 Flink 或引擎已停止。

## 瀏覽器實測

[專屬腳本](../../../platform-ui/tests/job-status-r127.browser.mjs) 真實點按、鍵盤 Esc、攔截並暫扣 HTTP 回覆。所有狀態、身分、權限、作業與請求目標都是測試替身。以下 #127 是作業，#1270 至 #1273 是不同嘗試。

| 操作 | 基線實際行為 | 修後依據與驗收 |
| --- | --- | --- |
| #1270 打開停止確認，Esc。再確認，暫扣 cancel | Esc 送出前有效。送出後兩鈕停用，Esc 無效 | 確認框列環境、作業與嘗試。送出後回到詳情顯示等待，不能重複送出。Esc 取消確認零 POST |
| 回覆及清單都為 CANCEL_REQUESTED | 宣稱已向 Flink 發送停止指令，選單仍是普通停止 | 提示停止尚未確認。保留後端支援的「再次請求停止」，必須另開確認框。按取消沒有多送 |
| 再次請求停止，按停止等待，放行遲到的 CANCELED | 無法停止等待 | 停止等待不觸發任何新請求。舊回覆不刷新畫面，仍顯示最後的 CANCEL_REQUESTED。手動重新查詢只送 1 次 GET，讀到 CANCELED 才顯示終止，停止入口消失 |
| #1271 停止回 503，另測同步回 503 | 停止失敗露出原始合成文字 RAW_QA127，原確認按鈕再次啟用 | 兩者都顯示結果未確認，沒有原始訊息。停止入口暫時隱藏。重新查詢只讀清單，沒有暗中重送 cancel 或 sync |
| 同步回傳非當次 #9999。另暫扣 #1271 同步，刷新至 #1272 FINISHED 後才放行 #1271 RUNNING | 舊同步顯示「運行中」通知，並多查一次清單。未觀察到清單本身倒退 | 身分不符要求重查，詳情不採用 #9999。已被更新取代的回覆無通知、無多餘 GET，維持 #1272 已完成 |
| 清單送出 HTTP 200 及部分 JSON，含假終態 #9999，尚未結束陣列時斷開 TCP。按重試 | 既有失敗與手動重試可用 | 不採用半筆，清單不顯示作業，重試讀回完整 #1272，不自動展開舊詳情 |
| 暫扣舊清單，重新整理先回 #1273，最後放行較舊 #1271 | 修後加驗 | 讀取中有提示，保留既有清單序號防護。仍在 #1273。同步後重查顯示 ONLINE，取消時模擬其自行 FINISHED，顯示已完成，無發送成功宣稱 |
| 375 繁中唯讀身分 | 修後加驗 | 無同步與停止入口，1 次作業 GET，0 次 POST |

[計算作業頁](../../../platform-ui/src/pages/ComputeJobsPage.tsx) 使用 [專屬動作狀態與四語](../../../platform-ui/src/pages/JobActionStatus.tsx)。以清單快照中的作業物件追蹤等待，清單更新、離頁或停止等待使舊回呼失效。成功回覆先核對作業、嘗試及有提供的環境識別，再走既有清單查詢。停止等待只解除介面等待，已送出的請求仍可能在處理。

## 證據與次數

| 畫面 | 375 觸控模擬 | 1366 滑鼠 |
| --- | --- | --- |
| 等待 | [前](before-375-waiting.png) → [後](after-375-waiting.png) | [前](before-1366-waiting.png) → [後](after-1366-waiting.png) |
| 停止未確認 | [前](before-375-requested.png) → [後](after-375-requested.png) | [前](before-1366-requested.png) → [後](after-1366-requested.png) |
| 停止等待 | [後](after-375-detached.png) | [後](after-1366-detached.png) |
| 503 | [前](before-375-failed.png) → [後](after-375-failed.png) | [前](before-1366-failed.png) → [後](after-1366-failed.png) |
| 較舊同步 | [前](before-375-late.png) → [後](after-375-late.png) | [前](before-1366-late.png) → [後](after-1366-late.png) |
| 回應中斷 | [前](before-375-cut.png) → [後](after-375-cut.png) | [前](before-1366-cut.png) → [後](after-1366-cut.png) |
| 讀取恢復 | [後](after-375-recovered.png) | [後](after-1366-recovered.png) |

- Node 24.21.0、Playwright 1.51.1、Edge 159.0.4402.78。每次以 `127.0.0.1:0` 取得隨機埠，關閉再重啟。最終取證修前 65112 → 65113、修後 54036 → 54037。初輪修前 65193 → 65194、修後 65460 → 65461。已核對上述埠皆無監聽。僅回環站處理合成 API，封鎖其他來源及 Service Worker。
- 基線 `index-DJrLN7Yk.js`，繁中 1366×850、375×812 兩組重現。修後 `index-DY_hS3Zv.js`，兩尺寸各繁中、簡中、英、日 8/8，加唯讀 1/1。最終每個完整情境 14 次清單 GET、4 次合成 cancel、4 次合成 sync。含唯讀共 113 次清單 GET、32 次 cancel、32 次 sync。未累計開發中重跑，未計合成啟動資料。非預期請求與瀏覽器程式例外均為 0。
- TypeScript、Vite 通過，有大於 500 kB 的分塊警告。既有針對性 Node 測試 9 通過、0 失敗、0 跳過。

## 離線複跑

PowerShell 工作目錄為 `platform-ui`，使用現有本機 Edge、離線依賴及 Playwright。已有整合版 `dist` 可略過建置。若專案已能解析 Playwright，可省略 BDP_PW。

```powershell
[System.Diagnostics.Process]::GetCurrentProcess().ProcessorAffinity = 3
$env:GOMAXPROCS = '2'
$env:RAYON_NUM_THREADS = '2'
$env:UV_THREADPOOL_SIZE = '2'
$env:BDP_PW = "$env:LOCALAPPDATA\npm-cache\_npx\a8a7eec953f1f314\node_modules\playwright"
$tmp = Join-Path (Get-Location) '../target/r127'
[void][IO.Directory]::CreateDirectory($tmp)
$env:TEMP = $env:TMP = (Resolve-Path $tmp).Path
node --max-old-space-size=1400 node_modules/typescript/bin/tsc --noEmit
node --max-old-space-size=1300 --input-type=module -e "import {build} from 'vite'; await build({envFile:false,build:{outDir:'dist',emptyOutDir:false}})"
node --test --test-concurrency=1 --test-name-pattern="^job |^inspection and job|^incident and jobs|^triage uses|^cluster probes stay|^new job codes|^source selection stays" tests/offline.test.mjs tests/review-contracts.test.mjs
node tests/job-status-r127.browser.mjs after
```

預設截圖到 `../target/r127/replay/`。加 `--record` 才更新本目錄。舊版取證使用指定基線建置，將 outDir 改為 `../target/r127/before`，再執行 `node tests/job-status-r127.browser.mjs before`。舊版模式檢查缺陷存在，勿用於修後驗收。

## 邊界

作業 API 有清單快照、手動同步、核對和取消，無連續狀態訂閱、歷史嘗試列表或獨立重跑端點。本輪切斷的是狀態清單 HTTP 回應串流，恢復方式為手動重新查詢。沒有驗證 SSE、WebSocket、自動重連、連續指標、暫停日誌捲動或引擎重跑。未操作實驗部署模式的手動應用識別核對。取消 API 以作業 ID 定址，沒有前端可指定的預期嘗試，伺服器在確認至送達之間切換嘗試的競態仍需後端契約支援。沒有接真實叢集、主站、外部模型或帳戶，沒有新增輪詢或排程。
