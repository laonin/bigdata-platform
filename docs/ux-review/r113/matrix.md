# R113　叢集連線表單底部操作

在 bdp-r74-state 確認乾淨 detached HEAD 928b3d1 且為指定提交祖先，快轉至 R111 基線 `9953fbec2fec402d6c62799af86bcac244862c36`。只改 AdminPage 叢集表單及 index.css 的叢集專用樣式。未改共用對話框、App、API、權限、送出邏輯或規格。

## 先紅後綠

375 寬編輯時，舊版測試鈕與反向排列的兩個動作垂直置中，中心比核對低 26 px、比取消高 26 px。改成測試獨占首列，下一列取消在左、核對在右。375 實測寬度依序 347、130、207 px，高度均 44 px。核對及捨棄對話框用叢集專屬標記選取，取消在主操作之前，位置與開啟核對的按鈕錯開。底部操作隨內容捲動。

|範圍|R111 失敗 / 檢查|R113 失敗 / 檢查|
|---|---:|---:|
|手機表單，測試鈕錯位|32 / 32|0 / 32|
|手機核對與捨棄，視覺和 Tab 順序相反|24 / 24|0 / 24|
|桌面表單，42 px 低於本次採用的 44 px 觸控目標|16 / 16|0 / 16|
|桌面核對與捨棄|0 / 24|0 / 24|

- [修前量測](evidence/before.json) 及 [修後量測](evidence/after.json)。以 layoutFailures 與指令退出碼判讀。沿用 R107 lab 的 passed 僅代表腳本走完該視窗。基線收齊資料後總斷言失敗，退出碼 1，修後 0。最終斷言重讀基線座標仍抓到相同 72 組問題。座標在主鍵捲入後、逐鍵 Tab 前量取，截圖為 Tab 後，絕對捲動位置可能有別。
- Chrome 159 無頭，繁中、簡中、英、日。每語新增及編輯測 320×360、360×480、375×812、390×664 觸控暗色與 1366×360、1366×768 亮色。核對測 320、375 及兩個桌面高度，捨棄測兩種短視窗。逐鍵檢查排版順序、文字溢出、Tab 焦點、捲入後四角內側命中。另測無單次探測權限時兩個短視窗的雙按鈕操作。
- 繁中 375 與 1366 暫停合成回覆，連按三次測試各只送一次 POST，Escape 取消離開和瀏覽器返回取消皆保稿。改值清除成功提示。手機再次點原核對位置沒有送出。連按三次確認各只送一次 PUT，處理中 Escape 和返回皆保留核對頁。409 後保留欄位，重新核對並用 Tab、Enter 主動重試才有第二次 PUT。兩次均保留 optVersion、verifyNow，沒有指定 ACTIVE。
- TypeScript、Vite 正式建置及既有 16 項測試通過，仍有大於 500 kB 的分塊警告。[另跑摘要](evidence/reruns.json) 含 R107 原瀏覽器案例（複製到臨時目錄，未改舊證據）和整合入口自測。後者由本輪另建的 127.0.0.1:64018 臨時站供應同一份靜態產物。各輪先檢查再獨占 127.0.0.1:18183，重建後重啟，兩個站均已關閉。

## 畫面對照

|畫面|基線|修正|
|---|---|---|
|375 新增|[修前](evidence/before-375-zh-TW-create-375x812.png)|[修後](evidence/after-375-zh-TW-create-375x812.png)|
|375 編輯|[修前](evidence/before-375-zh-TW-edit-375x812.png)|[修後](evidence/after-375-zh-TW-edit-375x812.png)|
|375 核對|[修前](evidence/before-375-zh-TW-review-375x812.png)|[修後](evidence/after-375-zh-TW-review-375x812.png)|
|320 × 360 英文編輯|[修前](evidence/before-375-en-edit-320x360.png)|[修後](evidence/after-375-en-edit-320x360.png)|
|1366 新增|[修前](evidence/before-1366-zh-TW-create-1366x768.png)|[修後](evidence/after-1366-zh-TW-create-1366x768.png)|
|1366 編輯|[修前](evidence/before-1366-zh-TW-edit-1366x768.png)|[修後](evidence/after-1366-zh-TW-edit-1366x768.png)|
|1366 核對|[修前](evidence/before-1366-zh-TW-review-1366x768.png)|[修後](evidence/after-1366-zh-TW-review-1366x768.png)|
|1366 × 360 英文編輯|[修前](evidence/before-1366-en-edit-1366x360.png)|[修後](evidence/after-1366-en-edit-1366x360.png)|

測試中 [手機](evidence/after-375-testing.png) / [桌面](evidence/after-1366-testing.png)。儲存中 [手機](evidence/after-375-saving.png) / [桌面](evidence/after-1366-saving.png)。

## 複跑

在此工作樹根目錄使用 PowerShell 7、Node 24、Chrome 與本機已快取的 npm 和 Playwright。沿用 [R107 建置腳本](../r107/run.ps1) 和 [離線替身](../r107/lab.mjs)。先後執行，避免共用臨時建置目錄。一般複跑會更新此處對應階段證據。第一條為預期失敗的紅測。

```powershell
pwsh -NoProfile -File docs/ux-review/r113/run.ps1 -Phase before
pwsh -NoProfile -File docs/ux-review/r113/run.ps1 -Phase after
```

本輪實跑將兩條各拆為先加 `-BuildOnly`、再加 `-SkipBuild`。在已授權的隔離整合站重跑時，下例的 64018 請換成當次實際靜態站埠。只接受純 HTTP 回環位址，只抓 /admin、/jobs 和打包 JS、CSS，不轉送 Cookie 或 API，不跟隨重新導向。產物另存 docs/ux-review/r83/.local/r113-integration/evidence。

```powershell
pwsh -NoProfile -File docs/ux-review/r113/run.ps1 -StaticOrigin http://127.0.0.1:64018
```

[驗收流程](browser.mjs) · [可單獨匯入的按鈕量測與斷言](../../../platform-ui/tests/cluster-actions.browser.mjs)

僅用全合成 Kafka 表單及回覆。未接觸其他整合站、真實叢集、登入或持久化資料。未測原生手機軟鍵盤、實體瀏海安全區、其他瀏覽器、全部外掛及字型組合。短視窗驗收採縮小瀏覽器可視高度。
