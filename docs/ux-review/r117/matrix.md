# R117　調度運維實例定位

[OpenSpec 67.5](../../../openspec/changes/unify-data-development-workspace/tasks.md) 保持未完成。本輪只在隔離前端驗收實例清單，不涵蓋主站換版、七模組或 Doris 實機。基線為 R116 `4ef5350`，前端入口由 `index-B9e0rhpV.js` 變為 `index-DCRwasvi.js`。

## 資料與契約

- 對照 [前端 runs](../../../platform-ui/src/api/offline.ts)、[RunController.instances](../../../platform-offline-scheduler/src/main/java/com/bdp/offline/RunController.java) 與 [RunStore.list](../../../platform-offline-scheduler/src/main/java/com/bdp/offline/RunStore.java)。GET `/api/v1/offline-tasks/instances` 受 `scheduler:instance:view` 與目前環境限制。首頁省略 before，後端預設 Long.MAX_VALUE。下一頁用上一頁最小 ID，嚴格小於、ID 倒序、最多 500 筆。回應沒有總數、下一頁旗標或跨頁搜尋。
- [瀏覽器案例](../../../platform-ui/tests/instance-pages.browser.mjs) 按上述條件攔截。1,127 筆合成紀錄使用不連續 ID，每次減 2。三頁分別為 #4000–#3002、#3000–#2002、#2000–#1748。另測 500、0 筆及故意插入重複和越界的回應。沒有讀取帳密、連線外部服務或提交寫入。
- 標示本頁符合數，頁尾滿 500 筆只表示可能有更多。使用者逐頁讀取，搜尋會提示已讀其他頁的命中。任務編碼與名稱來自可見目錄，`#數字` 精確比對實例 ID。資料只保留在運維元件的記憶體內。自動輪詢仍只讀首頁，手動重新整理同時更新正在看的歷史頁。移動中的首頁與歷史快照若有斷點，不宣告查遍所有紀錄。

## 實操對照

|情境|改前與操作|重建重啟後觀察與斷言|
|---|---|---|
|第 501 筆|[舊手機](before-zh-TW-375-history-code.png) 已載入 1,000 筆但搜尋 east_unit_501 仍是 0，#3000 也找不到|[手機第 2 頁](after-zh-TW-375-history-code.png) 與 [桌面](after-zh-TW-1366-history-code.png) 均為 1 / 500。改搜 #3000，開 [East totals 詳情](after-zh-TW-375-history-details.png)，Esc 回到 #3000 按鈕。|
|更新歷史狀態|合成紀錄由 FAILED 改成 SUCCESS，舊版只重讀首頁，[詳情仍失敗](before-zh-TW-1366-history-stale.png)|[同一實例更新](after-zh-TW-1366-history-refreshed.png) 同時讀首頁與 before=3002，保留頁碼與搜尋。|
|第 1,001 筆與 503|[原本失敗](before-zh-TW-375-history-error.png) 後按頁首更新只讀首頁|[第 3 頁失敗](after-zh-TW-375-history-error.png) 隱藏底層訊息，不出現空態。重試再讀 before=2002，找到 [#2000](after-zh-CN-375-history-west.png) 並核對 West totals。上一頁保留 west_unit_1001，按已讀頁提示回到第 3 頁，再按名稱反向定位到第 2 頁。|
|恰好 500 筆|輸入 not_found，舊版[尚未查下一頁](before-zh-TW-375-boundary-unknown.png)與[確認空頁後](before-zh-TW-375-boundary-end.png)都稱無符合紀錄|新版分為[當頁無符合](after-zh-TW-375-boundary-unknown.png)、[仍在讀取](after-zh-TW-375-boundary-pending.png)、[已到最早一頁](after-zh-TW-375-boundary-end.png)。只多讀一次 before=3002，留在第 1 頁。清除後搜尋框有焦點，500 筆完整，末筆 #3002。|
|首查錯誤與真正空清單|延後首次回應，再回 503，重試回空陣列|[載入中](after-zh-TW-375-initial-loading.png) 和 [錯誤可重試](after-zh-TW-375-initial-error.png) 均不出現空態。第二次讀首頁才顯示[尚無實例](after-zh-TW-375-initial-empty.png)。|
|交錯與重複|延後第 2 頁，改搜尋後重新請求。額外注入重複首筆和前頁末筆|三頁 ID 順序逐筆核對，500 + 500 + 127 不重不漏。舊成功回應晚到仍停在[第 3 頁](after-zh-TW-1366-race-last.png)。再延後第 3 頁錯誤，退回第 1 頁不顯示舊錯誤。首頁新增 #4010 後下一頁改讀 before=3004，第一筆為 #3002。|
|語言與尺寸|繁中改前兩情境各 375 / 1366。改後繁中、簡中、英、日各四情境與兩尺寸|375×812 深色觸控，1366×768 亮色 Enter 操作，關閉詳情用 Esc。另見[英文手機](after-en-375-history-west.png)、[日文手機](after-ja-375-history-error.png)、[日文桌面](after-ja-1366-history-code.png)。|

## 重跑與範圍

從 `platform-ui` 執行。使用 Node 24、已安裝的依賴和本機 Edge。以下 PowerShell 路徑為此次本機已安裝的 Playwright 套件，其他隔離樹可把 `BDP_PW` 指向其本機套件目錄，或直接使用本機可解析的 `playwright`。

```powershell
$env:BDP_PW = Join-Path $env:LOCALAPPDATA 'npm-cache\_npx\a8a7eec953f1f314\node_modules\playwright'
npm.cmd run build
npm.cmd test
node tests/instance-pages.browser.mjs after
node tests/schedule-time.browser.mjs after
node tests/scheduler-recovery.browser.mjs after
node tests/run-output.browser.mjs after
```

- 新案例讀取 `dist`，經 [selection-site](../../../platform-ui/tests/selection-site.mjs) 綁定 127.0.0.1，關閉後在原埠重新啟動。僅回傳靜態檔和合成 API。瀏覽器拒絕其他 origin。截圖寫到 `../target/r117-shots`。若已另備基線 dist，可在其上用同一腳本參數 `before` 核對舊行為，勿對新版 dist 跑改前斷言。
- 建置成功，Vite 既有分包超過 500 kB 的提示仍在。單測 203/203。OpenSpec `unify-data-development-workspace` 嚴格驗證通過。
- 只驗合成回應與 Edge 觸控模擬、鍵盤，沒有測實體手機、實機分頁或長時間多端同時寫入。測試關閉 5 秒輪詢，以可控回應重現首頁新增和手動刷新。沒有自動掃描全部歷史，尚未讀取的頁面仍須翻頁。現有 API 不提供固定快照，跨頁查找期間若有新增紀錄，從首頁重新翻頁可沿最新邊界讀取。
- 執行結果為 R117 改前 4 組、改後 32 組通過。調度時間 R94、失敗恢復 R98、實例與結果 R105 既有腳本均以退出碼 0 結束。R105 的查詢與預覽請求由測試替身處理。R117 與 R94 先後使用 18181，R98、R105 在埠使用中時分別取得 61445、54051。各腳本均回報 closed=true，寫入及頁面錯誤清單為空。
