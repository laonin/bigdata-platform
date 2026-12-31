# R201 · 已存全稿回執與參數核對

基線 `97d6cb83d550dd0553515fce4dc9a7c7d7f161d1`。依 ED28-1 的合成模板重建兩頁籤，另核對 #30 的成功摘要。這次以靜態 dist、Edge 和受控 API 驗前端。沒有執行 SQL、連接資料庫、登入其他站點或觸發真實試跑。

## 可證實的範圍

- `TaskController.trial` 收到任務 ID、修訂、請求 ID，回傳實例 ID。`TaskService.trial` 儲存試跑快照和業務時刻。`RunStore.Run` 提供時刻與試跑 slot，沒有快照本文。只解析現行已存試跑 `T<40 位小寫十六進位>:<正修訂>` 的修訂號，不顯示請求摘要。
- 已存全稿只保留本頁每個開啟任務最後一筆回執。核對已受理的實例、修訂、帳戶環境及授權範圍後，才展示送出當時該份已存的原始模板。選取、編輯器全文、Doris 唯讀查詢保留其原有已送 SQL 語義。
- 點「預覽當次參數」才調用原 `POST /offline-tasks/preview`。用該次伺服器目錄的已存模板、時區、Cron、被引用的一般參數和實例的 `bizTime`。`TaskController.preview` 與 `SchedulerMaster` 都使用 `Schedule.render`。畫面明示為伺服器展開預覽，無引擎實收證據。無權、參數缺失、遮罩、不合規或敏感參數名不提供展開，不將其他參數或任務描述傳至預覽。沒有將 SQL 或參數寫入持久化儲存。
- 重開或切至其他實例時，若缺少當次輸入，僅保留可核對的實例編號、修訂與 UTC 業務時刻。舊 slot 若無可驗證修訂就不給本頁回執。歷史試跑不從目前草稿逆推，沒有新增歷史快照權限或 API。完整歷史回放仍需獨立的伺服器讀權、遮罩與保存契約。

## 實測

| 案例 | 操作與實測 | 證據 |
| --- | --- | --- |
| 修前 | 繁中、簡中、英文、日文各 375×812、1366×768。兩頁以同一模板送出 r1、r2，8 組均標成已送 SQL，兩邊仍是 `${yyyy-MM-dd}`、`${hour}`、`${tag}` | [r1](before-zh-TW-375-r1.png) · [r2](before-zh-TW-375-r2.png) · [桌面](before-en-1366-r1.png) |
| 修後 | 同 8 組。觸控或 Enter 確認後先讀原始模板，無自動預覽。第二頁 #12 r2 為 Gamma。第一頁重新整理收到 r2 目錄後仍選 #7 r1，預覽仍為 Alpha | [r1](after-zh-TW-375-r1.png) · [r2](after-zh-TW-375-r2.png) · [桌面 r1](after-en-1366-r1.png) · [桌面 r2](after-en-1366-r2.png) |
| 跨日與回應 | 瀏覽器採 UTC，合成業務時間 2026-12-30 16:15Z，在 Asia/Taipei 為 12 月 31 日 00:15。確認傳輸原毫秒時刻、時區、模板與唯一被用到的 tag。合成回應為 12 月 31 日與 00 時。未捏造三列或精確總筆數，`affectedRows=0` 與查詢列數未知分開 | [簡中](after-zh-CN-375-r2.png) · [日文](after-ja-375-r1.png) |
| 重開與拒絕 | 切 #12、重開後改選 #7 都不顯示其他修訂的原文或預覽。撤掉試跑及日誌權仍能讀狀態，不見預覽。另在繁中兩尺寸前景檢查時撤編輯權，舊回執消失 | [重開 #7](after-zh-TW-1366-history.png) |
| 容錯與安全 | 兩個繁中場景以 503 拒絕第一筆 r1 預覽，原文保留、無原始錯誤文字，手動重試成功。8 組合共 16 筆攔截試跑、18 筆攔截預覽，無其他送出。單測覆蓋修訂不符、變更授權後再恢復、缺參數、敏感參數名、未使用參數和舊 slot | `saved-receipt.browser.mjs`、`offline.test.mjs`、`studio-history.test.mjs` |
| 既有流程 | `studio-mobile.browser.mjs` 四語 × 375、390、1366 選區送出、錯誤後回編輯位置與已存試跑確認。`execution-scope.browser.mjs` 四語 × 375、1366 驗證選區、未存全文、已存全文與取消、拒絕。兩套均回報零漏攔截寫入、零頁面錯誤 | 12 組及 8 組通過 |
| 工程 | TypeScript 與 Vite 建置通過，保留既有大分包警告。首次單測發現歷史測試將新元件替換成空模組，改為載入實際元件，原斷言保留。完整前端 230/230，0 跳過。OpenSpec `unify-data-development-workspace` 嚴格驗證通過 | 最終入口 `index-C-ZJ9PQb.js` |

靜態站啟動後關閉並同埠重開，測完關閉。修前 57272、修後 56161，既有 R69 和 R90 回歸分別 63078 和 51070。全部為專用 127.0.0.1 隨機埠。四語雙頁使用合成切換目錄修訂與攔截回覆，沒有真實並發寫入。此次未重跑 Java、引擎或 Worker，也未以真實服務驗證預覽的 HTTP 反序列化、參數展開或 MySQL 實收內容。運維與工作台摘要依現有計數契約處理，無表格不判為查無資料。

## 重跑

從 `platform-ui` 執行，Node 24、已快取 npm 依賴、已安裝 Edge 和可由 `NODE_PATH` 載入的 Playwright。修前在基線建置並使用同一份測試腳本加 `--before`，修後如下。截圖輸出在 `target/r201-shots`。

```powershell
$env:GOMAXPROCS='2'
npm.cmd ci --offline --ignore-scripts --no-audit --no-fund
npm.cmd run build
node --test --test-concurrency=1 tests/*.test.mjs
node tests/saved-receipt.browser.mjs after
node tests/studio-mobile.browser.mjs after
node tests/execution-scope.browser.mjs after
```
