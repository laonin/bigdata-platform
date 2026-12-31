# R190 · 計算作業錯誤摘要的閱讀位置

以 R185 `0c5f313ef4f75c8f08a481ec7506dc683c358ba3` 為基線，重現獨立驗收 A 組 #12。值班工程師在 #79 展開失敗詳情，定位到第 27 行，再讀清單核對後續錯誤。原版手動更新時會先卸載詳情，另以整段文字作為元件識別，更新後從第 1 行重新開始。只移除文字識別仍會在手動更新時丟失位置。

## 契約和界線

- [作業 API](../../../platform-job-ops/src/main/java/com/bdp/jobops/service/ComputeJobService.java#L735) 取作業本身的 `errorMessage` 和 `activeAttemptId`，再由該次執行取 `attemptStatus`。標頭顯示環境、作業、目前執行與狀態，保留摘要未標明歸屬的提示。不能由這些欄位證明某行是 #7901 的引擎日誌。
- [計算作業](../../../platform-ui/src/pages/ComputeJobsPage.tsx) 和[概覽巡檢](../../../platform-ui/src/pages/ClusterOpsPage.tsx) 各保留當前展開項目的一份記憶體閱讀位置。[詳情元件](../../../platform-ui/src/pages/JobDiagnostic.tsx) 用環境、作業、目前執行及 Flink Job ID 比對範圍。摘要變動時，只有可辨識的同次執行且新內容以前文完整開頭才保留位置。頁面仍按本次清單結果顯示文字，重新讀取時不顯示舊內容，沒有寫入瀏覽器儲存。
- 沿用每段 20 行和跨段錯誤定位。預設原地閱讀。使用者可開啟「更新時跟到末行」，只在現有讀取返回新摘要時跟隨，沒有新增輪詢、全文搜尋或串流服務。向上捲動、換段或定位錯誤會退出跟隨。
- 對照 OpenSpec [R86.1 和 R103.1](../../../openspec/changes/track-platform-quality-acceptance/tasks.md)、[執行和詳情的審查基準](../../../openspec/changes/track-platform-quality-acceptance/review.md) 和 [R115 長行回歸](../r115/matrix.md)，沿用識別執行、等待新清單與返回原列的行為。執行 `openspec validate track-platform-quality-acceptance --strict` 通過。

## 瀏覽器記錄

Edge 159.0.4402.78 無頭瀏覽器，1366×850 鍵盤及滑鼠、375×812 觸控模擬。只讀合成 GET，沒有實機手機、後端、作業啟停、部署、實體引擎、真實權限異動或真日誌流測試。截圖將整個詳情置中，內層位置以 DOM 的 scrollTop、行號和標記斷言。手動重新讀取保留的是摘要內的位置，不強制將外層捲回詳情或搶走更新按鈕的焦點。

| 操作 | 基線 | 修正後 |
| --- | --- | --- |
| 第 27 行中日長行定位，#7901 從 43 行追加 ERROR NEXT_PART 成 44 行，手動更新 | 8/8 從 21–40 行、149px 回到 1–20 行、0px，標記消失 | 8/8 保持 21–40 行、149px 和第 27 行高亮。下次定位到第 44 行並能循環返回 |
| PageDown 手動瀏覽後再增至 79 行 | 未另量 | 桌面 347px、手機 360px，更新後各自保持不動 |
| 開啟跟隨、Home、再開啟、追加到 81 行 | 無此控制 | Home 取消跟隨，Enter 再開後到第 81 行。上一段取消跟隨，新增第 82 行仍在 61–80 |
| #7901 首行替換、內容相同換 #7902、轉 RUNNING、重新開啟、執行編號缺失時追加 | R115 覆蓋部分換次情境 | 舊標示清空，RUNNING 無摘要，Esc 返回原列。缺編號時不提供跟隨，內容改變後從首段開始 |
| 概覽巡檢兩尺寸，繁中。以 visibilitychange 觸發既有自動讀取 | 未另量 | 純追加後第 27 行保持焦點；跟到第 79 行後換 #7902 退回第 1 行，連同跟隨偏好一起清除 |
| 延遲與回歸 | 更新時清單載入 | R190 每次手動更新先攔住回覆，斷言舊詳情已卸載。R115 另驗晚到回覆、相同內容換次、超長詞、控制列可達，320/375/1366 × 四語共 12 組通過 |

以下每一格為同尺寸、語系和更新後時點的前後圖。繁中另有更新前的[桌面定位](before-1366-zh-TW-located.png)、[手機定位](before-375-zh-TW-located.png)，以及修後的[桌面](after-1366-zh-TW-located.png)、[手機](after-375-zh-TW-located.png)。概覽另見[桌面末行](after-1366-overview-tail.png)、[手機末行](after-375-overview-tail.png)。

| 語言 | 1366 亮色 | 375 深色 |
| --- | --- | --- |
| 繁中 | [前](before-1366-zh-TW-refresh.png) / [後](after-1366-zh-TW-refresh.png) | [前](before-375-zh-TW-refresh.png) / [後](after-375-zh-TW-refresh.png) |
| 簡中 | [前](before-1366-zh-CN-refresh.png) / [後](after-1366-zh-CN-refresh.png) | [前](before-375-zh-CN-refresh.png) / [後](after-375-zh-CN-refresh.png) |
| 英文 | [前](before-1366-en-refresh.png) / [後](after-1366-en-refresh.png) | [前](before-375-en-refresh.png) / [後](after-375-en-refresh.png) |
| 日文 | [前](before-1366-ja-refresh.png) / [後](after-1366-ja-refresh.png) | [前](before-375-ja-refresh.png) / [後](after-375-ja-refresh.png) |

## 重跑

在各自獨立的 platform-ui 目錄，使用已備妥的本機 npm 快取、Edge 和 Playwright。基線建置輸出相對於執行測試的隔離目錄。要重現修前，先將[本輪測試](../../../platform-ui/tests/job-logs-r190.browser.mjs)複製到 R185 隔離副本的 tests 下。修後以 after 讀取 dist，截圖預設保留在 target/r190/replay，使用 --record 才更新本輪修後證據。

```powershell
$env:GOMAXPROCS='2'
$env:NODE_PATH="$env:LOCALAPPDATA/npm-cache/_npx/a8a7eec953f1f314/node_modules"
npm.cmd ci --offline --ignore-scripts --no-audit --no-fund
# R185 隔離建置
npm.cmd run build -- --outDir ../target/r190/before
node tests/job-logs-r190.browser.mjs --before
# R190 獨立建置
npm.cmd run build
node --test --test-concurrency=1 tests/*.test.mjs
node tests/job-logs-r190.browser.mjs after
node tests/job-logs-r115.browser.mjs after --ephemeral
```

前後建置通過，Vite 提示有大於 500 kB 的既有共用分包。單測 226/226，無跳過。初版腳本在 PageDown 動畫途中抓值，改等瀏覽器 scrollend，再比對完整位置。最終每組作業頁 11 次 GET /jobs，共 88 次。概覽另跑 2 組。靜態站先停止再於同一隨機回環埠重啟，離開時一律關閉。基線 64501，最終作業與概覽 61148、49193，R115 回歸 53299，連同開發中間埠 63828、55844、50062，結束後查詢均無監聽。
