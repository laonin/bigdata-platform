# R123　草稿比對的載入時序

基線 `4a25a0863d132849a876f12eb7a2387a58dc30d6`，只調整 [R112 瀏覽器案例](../../../platform-ui/tests/draft-recovery.browser.mjs)。產品程式、共用測試站、其他測試和 9,000 ms 預設逾時均未更動。

## 重現與修正

[ScriptDiff](../../../platform-ui/src/pages/offline/ScriptEditor.tsx) 在對話框顯示後才透過動態匯入建立 MergeView。用英文桌面合成資料還原兩份本機草稿，伺服器把 #9 升至 r10，按 Ctrl+S 比對。

|檢查點|實測|證據|
|---|---|---|
|改前，暫停 MergeView 回應|對話框已可見且有 r10、r9 兩標題。此刻讀取的同一份 innerText 缺少兩個識別字，原本的兩項比對均會失敗。|[標題已出現](before-en-1366-delay-blocked.png)|
|改前，放行原請求|無需再按儲存，兩欄出現正確 SQL，排除本次合成草稿遭覆蓋。|[同一次比對](before-en-1366-delay-compare.png)|
|改後，英文 1366 受控延遲|從本次 dist 找出唯一含 `cm-mergeViewEditors` 的 JS，只攔此本機資產一次。驗到請求已發出、對話框已開，兩個 SQL 識別字尚未出現，才放行。沒有固定等待。|[受控暫停](after-en-1366-delay-merge-pending.png)|
|改後，等候兩側內容|左欄精確等待 `SELECT 100 AS server_revision`，右欄精確等待 `SELECT 1129 AS qa112_local_b`，兩者並行且必須可見。接著仍執行兩項原始 assert.match。Esc 關閉後核對本機 B，再切換 A、B 核對未存稿。|[英文桌面](after-en-1366-delay-compare.png) · [繁中手機](after-zh-TW-375-delay-compare.png) · [簡中桌面](after-zh-CN-1366-delay-compare.png) · [日文手機](after-ja-375-delay-compare.png)|

若打包方式改為不分包、分包辨識不唯一、未收到指定請求、只渲染一側或退回純文字，這組測試會失敗。此處刻意要求兩個實際編輯欄位。

## 重跑

在 `platform-ui` 下使用本機 Edge、Node 24 與已安裝的 Playwright。若工作區已可解析 playwright，省略第一行，否則指定其本機套件目錄。

```powershell
$env:BDP_PW = Join-Path $env:LOCALAPPDATA 'npm-cache\_npx\a8a7eec953f1f314\node_modules\playwright'
npm.cmd run build
node tests/draft-recovery.browser.mjs after
```

[隔離站](../../../platform-ui/tests/selection-site.mjs) 僅服務本機靜態 dist 和合成回應，綁定 127.0.0.1 後先關閉再重啟。API 全部由合成替身處理，登入與登出為測試畫面操作。沒有接觸真實帳戶、會話、主站或資料庫。完整指令包含英文桌面受控延遲，`--quick` 只跑繁中。重跑截圖在 `../target/r112-shots`。

## 完整執行結果

重建成功，入口仍為 `index-DJrLN7Yk.js`，Vite 既有大於 500 kB 分包提示仍在。四語兩尺寸各執行 delay、dismiss、limited、scope、source，涵蓋延遲復原與比對、錯誤關閉與恢復、可見性縮減、身分與環境切換、資料源讀取失敗與重試。

|語系|1366×768 桌面|375×812 觸控模擬|
|---|---|---|
|繁中|5/5|5/5|
|簡中|5/5|5/5|
|英文|5/5，含一次受控延遲|5/5|
|日文|5/5|5/5|

共 40/40，退出碼 0。八次比對都等候兩欄，英文桌面額外確認分包實際攔截。控制台紀錄 `en 1366 MergeView held at visible dialog dist-B3ecj04Q.js` 恰好一次。改前與改後截圖在相同渲染階段外觀一致，變動僅在讀取時機。

18181 已有監聽，沿用既有測試站的隨機埠機制。改前 55436、改後 51698 均回報 `closed: true, writes: [], errors: []`，另核對兩埠已無監聽。未執行其他測試套件或主站驗收。
