# R194 · Hive 取消回執與重跑核對

基準 `86cc5412629f8cdd7f0380cc697c00e6c620bc38`，獨立樹 `bdp-fix-r194`。本輪只改前端和驗證，不啟動真實引擎、不派發、不連業務環境。

## 回執的範圍

R185 的獨立實驗使用 HiveServer2 4.2.1、Hadoop 3.4.1 LocalJobRunner、單一 Worker 與合成資料。以下是對該組既有證據的判讀，本輪沒有執行 WSL 或重新量測。

| R185 證據 | 觀察 | 可以推論的範圍 |
|---|---|---|
| `03-ram-warm.log` 83–101 行 | TIMEOUT 後底層再花 39.18 秒才結束。KILLED 及 SQL_CANCEL_CONFIRMED 後超過 65 秒仍有 Map，該次檢查退出 1 | 確認的是 HS2 操作取消。不能承諾底層資源已釋放，也沒有可保證安全的固定等待秒數 |
| `04-overlap.log` 85–98 行 | 重送相同派發 ID，HS2 計數維持 20/62 和 22/68。新 ID 讀取成功時，舊 Map 分別再用 0.80 及 0.98 秒 CPU | 同 Worker 同帳本重讀終態沒有重派。新 ID 即使成功也不能證明前一次運算已停止。未證明重試寫入安全 |
| `results.json` | 寫入後讀回可見資料，受影響筆數仍可能為 0 | 取消不承諾回滾。應按執行時間及嘗試查 HS2 與底層作業，再核對目標分區 |

[R75](../r75/matrix.md) 的 [DispatchLedger](../../../platform-offline-scheduler/src/main/java/com/bdp/offline/DispatchLedger.java) 已在 Hive 的逾時、取消及收到中斷訊號時保留終態，先前語句完成時保留部分執行原因。[SchedulerTest](../../../platform-offline-scheduler/src/test/java/com/bdp/offline/SchedulerTest.java) 已有 `hiveInterruptedDoesNotResend` 與 `completedStatementStopsReplayEvenAtZero`。這是程式及既有證據核對，本輪未重跑 Java。未新增等待、強殺、跨派發去重、放寬重送或變更重試策略。

## 實際操作

| 場景 | 基準 | 修正後 |
|---|---|---|
| 週期實例 KILLED／TIMEOUT | 摘要只顯示技術碼 | 由服務端依執行快照提供的 `hiveInterrupted` 判定。清單提示底層可能仍在執行，保留展開代碼及部分寫入、取消未確認提示。一般成功、不同引擎及未派發的取消不標示 |
| 從實例開啟詳情 | 有日誌權時重跑按鈕在核對提示之前，另顯示通用引擎中斷文字。無日誌權時「補數據」仍排在警告前 | 提示與原實例同在詳情上方，先於任何補算及重跑操作，不以日誌權作前提。保留原始回執與無法確認取消時的警告 |
| 從 #1946 進「補數據」至最終核對 | 既有單筆重跑有提示，另一路一般補算卻遺失來源與專屬提醒 | 同任務保留來源實例、版本與業務時間，說明新舊運算可能重疊。改選另一任務後不帶舊警告。兩種路徑預覽均保持 `rerunId=null`，未核對不可提交，以 Esc 結束 |

不是每個補算都能推知歷史中斷。同任務提示只保留從已知 Hive 中斷實例開啟的上下文，不聲稱範圍重疊已獲證實。一般清單獨立新建補算沒有此來源，不額外抓取受限日誌。無法由瀏覽器驗證引擎工作或交易最終狀態。

## 畫面對照

| 場景 | 375×812 觸控、無日誌權 | 1366×768 鍵盤、可讀日誌 |
|---|---|---|
| 週期實例 | [修正前](before-zh-TW-375-list.png) · [修正後](after-zh-TW-375-list.png) | [修正前](before-zh-TW-1366-list.png) · [修正後](after-zh-TW-1366-list.png) |
| #1946 已取消 | [修正前](before-zh-TW-375-detail.png) · [修正後](after-zh-TW-375-detail.png) | [修正前](before-zh-TW-1366-detail.png) · [修正後](after-zh-TW-1366-detail.png) |
| 補算最終確認 | [修正前](before-zh-TW-375-range.png) · [修正後](after-zh-TW-375-range.png) | [修正前](before-zh-TW-1366-range.png) · [修正後](after-zh-TW-1366-range.png) |

對照第一版的畫面時，發現「重跑沿用原版本」容易讓人誤以為一般補算也會沿用原版。最終版加強為來源實例 v1、本次預覽 v2，檢查兩個版號分開顯示。改前截圖的合成資料兩者都是 v1。各次開站用相對當下時間產生測試時刻。

## 回歸結果

- [R194 瀏覽器案例](../../../platform-ui/tests/hive-interruption-r194.browser.mjs) 改前繁中 375 及 1366 各重現一次，埠 62921。首個定位器使用巢狀表格範圍而逾時，改以列內按鈕定位，失敗站點 60756 已關閉。
- 初版修正埠 59965，最終埠 61461。最終版繁中、簡中、英文、日文各兩尺寸，共 8 組，合成 6 筆實例。逐組開啟 3 筆中斷詳情，各走 2 次一般補算，合計 16 次攔截預覽。未提交、無頁面例外。手機無日誌權時請求日誌 0 次，桌面核對 SQL_CANCEL_CONFIRMED 和 SQL_CANCEL_UNCONFIRMED。
- [元件與控制組](../../../platform-ui/tests/offline.test.mjs) 和 Studio 歷史共 73/73，零略過。OpenSpec `unify-data-development-workspace` 嚴格驗證通過。最終前端 `index-6pgXbVvo.js`，建置通過，Vite 仍提示入口檔超過 500 kB。
- [R75 原回歸](../../../platform-ui/tests/clock-hive.browser.mjs) 埠 60115，四語各 390 和 1366，日期 8 組、Hive 8 組通過。核對 [單筆](after-zh-TW-390-rerun.png)、[含下游](after-zh-TW-390-cascade.png) 和 [505 筆批次](after-en-390-batch.png)，保留部分執行、遠端停止未確認及資源未確認三種訊息。批次顯示可重試 2 筆，其中 1 筆 Hive 中斷。使用者取消後無送出。
- [R124 快速回歸](../../../platform-ui/tests/instance-outcomes.browser.mjs) 埠 64034，繁中 375 與 1366 各有、無日誌權共 4 組通過，保留零筆、未知筆數、部分完成及失聯的差異。全部臨時站已關閉。

## 離線重跑

Node 24、已快取的 Playwright、npm 套件及 Edge。在 platform-ui 內執行。測試使用 [selection-site.mjs](../../../platform-ui/tests/selection-site.mjs) 的動態回環埠，先停止再重啟，讀取 dist、攔截 API，拒絕代理與未預期寫入。改前只適用舊版 dist 加 `--before`。截圖輸出到專用樹的 target/r194-shots。

```powershell
$env:BDP_PW="$env:LOCALAPPDATA/npm-cache/_npx/a8a7eec953f1f314/node_modules/playwright"
npm.cmd ci --offline --ignore-scripts --no-audit --no-fund
npm.cmd run build
node --test --test-concurrency=1 tests/offline.test.mjs tests/studio-history.test.mjs
node tests/hive-interruption-r194.browser.mjs
node tests/clock-hive.browser.mjs
node tests/instance-outcomes.browser.mjs --quick
```
