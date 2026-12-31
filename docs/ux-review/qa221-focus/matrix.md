# QA221 · 直接新建作業的鍵盤焦點

基線 `8c568d973385001da2685021b395dee665e2073e`。R221 兩輪紀錄中的等待點分別是日文桌面的 `jobs-inspect` 與繁中桌面的 `job-recheck-bindings`。兩者在合成環境都能重現焦點被移走，無須等待原本的 9 秒逾時。

## 復現與修復

Edge 在 1366×768 開啟直接新建表單，合成 API 以 400 拒絕綁定，將輸出 #72 從 v1 換成 v2。作業名稱改為 Renamed。測試用 MutationObserver 在畫面首次允許操作時移動焦點，跨兩次繪製檢查 activeElement，再用鍵盤 Enter 操作，避免透過定位器重新聚焦掩蓋問題。

| 情境 | 修前 | 修後 |
| --- | --- | --- |
| 繁中，重新讀取目錄遇 503 | 已聚焦的重查按鈕被錯誤段落奪走焦點，仍只送出一次合成建立請求。[畫面](before-zh-TW-1366.png) | 錯誤段落先獲焦點，移往重查後保持。Enter 再次讀取目錄，保留編碼和名稱。失敗期間無法提交 |
| 日文，重新讀取成功 | 從來源 #71 被移至整個來源區塊，無法以 Enter 選取。[畫面](before-ja-1366.png) | 先定位來源區塊，移往 #71 後保持。Enter 只選 #71，再選 #72 v2，主動送出後可查看受理回執。[畫面](after-ja-1366.png) |
| 設計送出前預檢遇換版 | 既有測試檢查拒絕後快速移向核對 | 焦點停在核對按鈕，返回設計，零建立請求 |

原本 `focusArea` 把回焦排到下一個動畫幀。控制項已經可用，使用者卻可能在該幀被搶走焦點。改在對應狀態提交後的 React layout effect 處理一次，不留下延遲移焦。沒有更改授權、表單內容、版本校驗、重選規則或送出邏輯。保留原始斷言與等待上限。

## 實測紀錄

- 基線 54962 兩個定向案例均失敗，程序退出 1。修後 58394 定向驗證 3/3，退出 0。
- 55472 完整回歸 21/21，退出 0。包括繁簡英日 × 375 觸控、1366 鍵盤 × 設計與直接新建共 16 組，繁中兩尺寸預檢、原預檢快速移焦及新增兩例。18 組重新核對後各攔截兩次合成請求，3 組預檢未送出。未攔截寫入與頁面錯誤均為 0，三個埠均已關閉。
- TypeScript 和 Vite 建置通過，保留大分包提示。入口 `index-DgfwrhGD.js`。版本與綁定相關單測 3/3，OpenSpec `unify-data-development-workspace` 嚴格驗證通過。

## 重跑

以 `platform-ui` 為工作目錄，使用本機快取、Edge 及 Playwright。修前在基線建置並使用同一份新增測試。入口只供應本次建置，動態分配 127.0.0.1 埠，關閉重開後再測。所有建立請求都由頁面攔截。不使用真實帳戶或叢集，未提交 Flink 作業。此次未驗證實機鍵盤、行動裝置及後端。

```powershell
$env:NODE_PATH="$env:LOCALAPPDATA/npm-cache/_npx/a8a7eec953f1f314/node_modules"
$env:GOMAXPROCS='2'
npm.cmd ci --offline --no-audit --no-fund
npm.cmd run build
node tests/job-versions-r206.browser.mjs after --ephemeral --direct-focus-only
node tests/job-versions-r206.browser.mjs after --ephemeral
node --test --test-concurrency=1 --test-name-pattern='^launch sends|^create binds|^job ' tests/review-contracts.test.mjs
```
