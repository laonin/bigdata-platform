# R206 新建作業的來源與輸出版本核對

基線 `ab72947e`。Edge 使用本機靜態 dist、全合成目錄和攔截回應，375×812 觸控與 1366×768 鍵盤，繁中、簡中、英文、日文。未連真實 API、資料庫、Kafka 或 Flink。此記錄只驗 UI 行為與送出的 JSON，服務端是否拒絕競態需配合後端獨立測試。

| 操作 | 觀察與斷言 | 證據 |
|---|---|---|
| 基線，設計 r2 選 #71 v1 → #72 v1，通過最後一次讀取後來源的 region 由 STRING 改成 LONG | 兩尺寸送出的 JSON 均只有 ID。注入 409，舊提示可只改名稱解除，並未驗到真實啟動 | [原確認](before-zh-TW-1366-review.png) [原拒絕](before-zh-TW-375-stale.png) |
| 新版，讀取時已升版 | 繁中兩尺寸均在 POST 前攔下，0 次提交。回到設計待重選來源，保留輸出 | `changed before final catalog read` |
| 新版，最後讀取與提交之間升版 | `expectedSourceVersions={"71":1}` 及 `expectedSinkVersions={"72":1}`。409 後拒絕區可見且聚焦，隱藏後端任意訊息。改名、選叢集均不能解鎖，繁中另驗返回再前進仍攔下、503 留在原處可重讀 | [手機](after-zh-TW-375-stale.png) [桌面](after-zh-TW-1366-stale.png) |
| 手動重查設計、確認新欄位與維度、重新準備 | 舊版與新版差異可查。受影響的來源空選，使用者重新核對 LONG 與維度才可準備，保留原作業碼、編輯後名稱。到此仍只有第一次 POST。再次明確送出才帶 #71 v2 與 #72 v1 | [手機](after-zh-TW-375-reviewed.png) [桌面](after-zh-TW-1366-reviewed.png) |
| 直接新建，兩來源與兩輸出，注入 400 缺少綁定 | 核對四個 ID 和版本，請求不含原結構或連線組態。重新讀取後清空勾選，須手動重選。第二次僅含選取的 #71 v1 與 #72 v2 | [拒絕](after-en-375-direct.png) [重選](after-en-375-reselected.png) |
| 回執遺失、衝突、重複啟動及撤權 | 重開未知回執時原本焦點指向停用欄位，改聚焦安全關閉鍵。正常表單仍聚焦叢集。7 次攔截均 createOnly 且版本完整，撤權關閉、恢復權限無舊稿 | `stream-library.browser.mjs --checks` |

### 重跑

在 `platform-ui`，使用已安裝的離線依賴、Edge 和可由 NODE_PATH 解析的 Playwright。先在基線 dist 搭配新增測試執行 `node tests/job-versions-r206.browser.mjs --before`，再用新版執行下列命令。每支瀏覽器腳本自建、關閉獨立回環站。

```sh
npm run build
node --test --test-concurrency=1 tests/*.test.mjs
node tests/job-versions-r206.browser.mjs after
node tests/stream-library.browser.mjs --checks
node tests/job-replay-r151.browser.mjs
```

邊界為目錄版本契約。若後端容許同版異動，前端無法偵測最後一次讀取之後的同版異動。未更改既有重啟 API，也未測試真實派工。

本輪建置通過（Vite 大分包警告保留），單元 238/238。基線 61012 兩例，重建後 57112 18/18（四語雙尺寸兩條主線加兩例前置攔截），59374 既有提交及撤權，62011 另驗 40 例回放錯誤提示。測試站皆已關閉。
