# QA204-Clock · 試跑建立時間與業務時間

基線 `ab72947e5ac0f852f271947ab3823f8ce2e74e03`。對照 OpenSpec `unify-data-development-workspace` 的「排程時區與實例時刻核對」。以 R204 Daily 的跨日案例重建合成 #12。建立時間取 `Run.createdAt`，按瀏覽器時區顯示，業務時間取 `Run.bizTime`。只有 R201 已核對帳戶、權限範圍、任務、實例與修訂的本頁回執才提供原始排程時區。兩者各自套用當時的 UTC 偏移量。

| 驗收 | 操作與結果 | 截圖 |
| --- | --- | --- |
| 修前 4 組 | 繁中 × 375×812、1366×768 × UTC、Asia/Taipei。#12 下拉只顯示日期，缺建立時間名稱、時區及可直接核對的業務日 | [UTC 手機](before-zh-TW-375-UTC-live.png) · [台北桌面](before-zh-TW-1366-Asia-Taipei-live.png) |
| 修後 16 組 | 繁中、簡中、英文、日文 × 上述尺寸與時區。觸控或 Enter 確認。建立時間分別為 2027-01-01 16:15 UTC、01-02 00:15 台北，兩者均顯示業務時間 2026-12-31 00:15 UTC+08:00 Asia/Taipei | [UTC 手機](after-zh-TW-375-UTC-live.png) · [台北桌面](after-zh-TW-1366-Asia-Taipei-live.png) |
| 可讀性與切換 | 核對已選選項的建立時間、下拉框無障礙名稱中的兩個時刻與時區。手機原生選項可能截短，完整兩項可在下方直接讀取，並斷言未超出結果面板可見範圍。重載時將目前任務時區改為紐約，#12 仍顯示 2026-12-30 16:15 UTC 並說明原時區未提供。切換至時間缺漏的 #7 兩值都為「—」，再切回 #12 不帶入舊值 | [重載歷史](after-zh-TW-375-Asia-Taipei-history.png) |
| R201 回歸 | 原測試 8/8，攔截 16 次合成試跑與 18 次預覽。保留雙頁籤、修訂切換、撤權及預覽失敗重試。參數展開仍標示為伺服器預覽，未取得引擎實收 SQL | [原驗收](../r201/matrix.md) |

TypeScript 與 Vite 建置通過，保留大分包警告。相關單測 75/75，OpenSpec 嚴格驗證通過。瀏覽器只連 127.0.0.1 的靜態站，修前埠 53092、59649，最終版 52733、52738，R201 回歸 50904。各站啟動後關閉並同埠重開。新測試 16 組各攔截一次合成試跑，重載及切換未重送。沒有連真實帳戶、引擎、Worker 或資料庫。未用實體手機或讀屏器驗證。現有 `RunStore.Run` 沒有原始時區欄位，重載後無從還原當地業務日。

測試結束後核對所有上述埠及中間驗證的 50630、59251，剩餘監聽 0 個。

## 重跑

使用 Node 24、離線 npm 快取、已安裝的 Edge 與 Playwright。以 `platform-ui` 為工作目錄，可用 `BDP_PW` 指定本機 Playwright 模組。基線建置搭配同一份新腳本加 `--before`。修後執行以下命令，畫面在 `target/qa204-clock-shots`。

```powershell
$env:GOMAXPROCS='2'
npm.cmd ci --offline --ignore-scripts --no-audit --no-fund
npm.cmd run build
node --test --test-concurrency=1 tests/offline.test.mjs tests/studio-history.test.mjs
node tests/trial-clock.browser.mjs after
node tests/saved-receipt.browser.mjs after
```
