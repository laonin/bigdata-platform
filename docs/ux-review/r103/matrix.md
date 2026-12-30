# R103 · Carbon 12　概覽失敗統計 → 作業巡檢 → 計算作業

工作樹 bdp-r74-state 從乾淨 detached 420c2acc767fcab05d66aef8164b7caa698dd999 接續。驗收依據為 carbon-30.md 第 12 點與 OpenSpec track-platform-quality-acceptance。沿用現有兩段導覽，統計先開巡檢，再從明示篩選狀態的入口前往計算作業。未修改後端或授權規則。

## 可重現結果

|操作|[420c2ac 紀錄](evidence/before.json)|[修正後紀錄](evidence/after.json)|
|---|---|---|
|預先在作業清單查詢 qa104，選 RUNNING 並展開 #104，回首頁點失敗統計|巡檢本身正確覆蓋舊條件，列出失敗 #103、#105|保留這段行為，顯示「前往計算作業 · 失敗」|
|鍵盤進入計算作業|沿用 qa104、RUNNING 與展開的 #104，清單 GET 0 次|獨立使用巡檢條件，查詢為空、FAILED，列出 #103、#105，無舊詳情。清單 GET 1 次|
|離開期間移除 #103，瀏覽器返回|清單 GET 0 次，仍見 2 / 3 與 #103 詳情|重驗後顯示 1 / 2，清除失效詳情。只提示可見筆數更新，沒有推定變動原因|
|第二次瀏覽器返回、再前進|跳到更早的 /jobs，略過原概覽|返回 /ops 原異常分類、搜尋 test，焦點回失敗統計。前進可重入兩層。另測頁內返回、焦點、Enter、Space、Escape|
|返回前撤回作業檢視權，無權限通知|仍可看到已失效的詳情|重讀身分後停止作業查詢，不顯示作業筆數、巡檢或明細。其他可見組件統計保留|
|清單途中撤權，先前權限檢查已成功|[舊清單仍顯示](race/evidence/before.json)|[顯示前再核對](race/evidence/after.json)，不呈現晚到的作業與筆數|
|亂序、失敗、復原|未逐項跑|扣住巡檢清單，先讓計算作業清單回來，再放舊資料。反向扣住清單後返回，等待期間顯示 —，新回應確認才顯示 0 / 1。503 後重讀保留 FAILED。撤權事件後舊回應不會取代 403|
|總數、手動搜尋及語系|未逐項跑|總數入口不繼承舊條件。巡檢內指定 qa105 與 FAILED 能傳遞。桌面選單與手機更多選單實際切換繁中、簡中、日文、英文，核對四個返回按鈕文字不同、無頁面橫向溢位|

## 前後畫面

|場景|1366×768|375×812 觸控模擬|
|---|---|---|
|巡檢入口|[前](evidence/before-1366-inspection.png) / [後](evidence/after-1366-inspection.png)|[前](evidence/before-375-inspection.png) / [後](evidence/after-375-inspection.png)|
|計算作業|[前](evidence/before-1366-jobs.png) / [後](evidence/after-1366-jobs.png)|[前](evidence/before-375-jobs.png) / [後](evidence/after-375-jobs.png)|
|瀏覽器返回|[前](evidence/before-1366-returned.png) / [後](evidence/after-1366-returned.png)|[前](evidence/before-375-returned.png) / [後](evidence/after-375-returned.png)|
|撤權後返回|[前](evidence/before-1366-revoked.png) / [後](evidence/after-1366-revoked.png)|[前](evidence/before-375-revoked.png) / [後](evidence/after-375-revoked.png)|
|讀取中撤權|[前](race/evidence/before-1366-mid-read.png) / [後](race/evidence/after-1366-mid-read.png)|[前](race/evidence/before-375-mid-read.png) / [後](race/evidence/after-375-mid-read.png)|
|等待、空結果與拒絕|[等待](evidence/after-1366-pending.png) / [空結果](evidence/after-1366-empty.png) / [拒絕](evidence/after-1366-denied.png)|[等待](evidence/after-375-pending.png) / [空結果](evidence/after-375-empty.png) / [拒絕](evidence/after-375-denied.png)|

## 複跑

請在這個工作樹根目錄以 PowerShell 7 執行。需要 Node 24、已安裝的 Chrome、離線 npm 快取及 Playwright，若快取位置不同請調整 run.ps1 中 BDP_PW。使用空白 npm 設定、白名單前端原始碼及靜態建置。重跑會覆寫本輪同名證據。before 的通過表示重現了指定缺陷。

```powershell
pwsh -NoProfile -File docs/ux-review/r103/run.ps1 -Phase before -Revision 420c2ac
pwsh -NoProfile -File docs/ux-review/r103/run.ps1 -Phase after -Revision HEAD
openspec validate track-platform-quality-acceptance --strict
```

[主劇本](browser.mjs) 和 [清單途中撤權](race/browser.mjs) 各自啟動及關閉 [回環靜態站](../r83/lab.mjs)。啟用前獨佔綁定預檢，忙碌時改用系統隨機回環埠。瀏覽器離線，僅允許 Node 從該站取靜態白名單資源，API 用合成回覆。實跑均為 127.0.0.1:18183，無 POST，JSON 有關站紀錄。未使用 Vite 開發代理或現場登入。

## 回歸及限制

- tsc、Vite 生產建置、9 項 access 及 6 項指定合約（含四語鍵集合）通過。Vite 警告部分分塊超過 500 kB。另以相同建置關站重啟，未修改的 [R86 詳情劇本](../r86/detail.mjs) 兩種尺寸均通過，見 [回歸紀錄](regression/after.json)。未跑整個平台測試集。
- 初期遇到測試機 UI 等待逾時，本輪讓隔離程序使用兩個不同的邏輯核心，Playwright 操作等待調至 30 秒。未調整產品輪詢間隔，也未移除資料或畫面斷言。上述時間不作效能結論。
- 檢視權限使用既有 /auth/me 與授權世代。巡檢及其計算作業下鑽在清單讀取前後核對，代價是多一次身分 GET。差異提示只比較同一範圍內可見總數和失敗數，沒有顯示先前筆數。單一操作權限移除不能證明清單縮小。伺服器未提供原子授權快照、逐列異動原因或即時撤權推送，畫面閒置期間仍受原通知與輪詢時點限制。
- 沿用原有同分頁記憶體，保留最近一次下鑽狀態與來源巡檢，普通作業頁的搜尋和作業草稿仍獨立保留。歷史標記不含搜尋、作業名稱或統計。重新載入、跨帳戶、跨環境、跨權限世代不復用原下鑽內容。未驗任意多層歷史、真實多帳戶授權、行動實機或其他瀏覽器。沒有接觸真實作業、後端權限或資料庫。
