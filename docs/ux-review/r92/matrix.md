# R92 · Carbon 21 實時集成部署核對

承接乾淨 detached 6bfb618，未切換工作樹。從實時集成建立 Alpha、Beta 兩份本機設計，再選回 Alpha，保存至 r2。以同一份合成資產在畫面載入後注入變更。資料僅在全新離線瀏覽器的 IndexedDB 與記憶體內。瀏覽器攔截所有 API，只允許合成 GET，非 GET 一律斷言失敗。按下啟動按鈕的案例均在唯讀核對階段拒絕。

|場景|[6bfb618](evidence/before.json)|[修正後](evidence/after.json)|
|---|---|---|
|已停用目標 #72|準備時資產 GET 為 0，作業表單仍開啟並帶入舊目標|重新讀取資產，阻擋跳轉並提示重選|
|來源 #71 v1 → v2|仍可準備舊來源|阻擋，顯示版本差異。相同版號但已選欄位型別不同也攔截|
|Alpha r2 → 作業|只有兩個已選端點，無設計與維度核對|顯示名稱、修訂、環境、格式、端點 ID 與版本、region 及 user_id，端點鎖定。未存版明示 Alpha WIP 與基準 r2|
|準備後目標停用或設計變版|未按啟動|各在送出前重讀後拒絕，維持未提交。以獨立 IndexedDB 交易模擬其他編輯者更新且沒有廣播，不依賴通知|
|設計 r3 → r4、服務失敗、撤權|未測|顯示版本衝突、503 不放行且可重新整理、失去啟動授權後回到唯讀狀態|

|寬度|停用|來源版本|核對表單|送出前攔截與衝突|
|---|---|---|---|---|
|1366|[前](evidence/before-1366-disabled.png) / [後](evidence/after-1366-disabled.png)|[前](evidence/before-1366-version.png) / [後](evidence/after-1366-version.png)|[前](evidence/before-1366-review.png) / [後](evidence/after-1366-review.png)|[停用](evidence/after-1366-recheck.png) / [設計變更](evidence/after-1366-race.png) / [衝突](evidence/after-1366-conflict.png)|
|375|[前](evidence/before-375-disabled.png) / [後](evidence/after-375-disabled.png)|[前](evidence/before-375-version.png) / [後](evidence/after-375-version.png)|[前](evidence/before-375-review.png) / [後](evidence/after-375-review.png)|[停用](evidence/after-375-recheck.png) / [設計變更](evidence/after-375-race.png) / [衝突](evidence/after-375-conflict.png)|

## 重跑與限制

在本工作樹根目錄使用 PowerShell 7、已安裝 Chrome、Node 24、離線 npm 快取與已快取的 Playwright。腳本沿用 [R83 建置器](../r83/run.ps1) 的來源白名單、空白 npm 設定及低優先級建置。若快取位置不同，需調整建置器內的 BDP_PW。未使用 Vite 開發伺服器或代理。前後樣本在同名位置重跑會覆寫。

```powershell
pwsh -NoProfile -File docs/ux-review/r92/run.ps1 -Phase before -Revision 6bfb618
pwsh -NoProfile -File docs/ux-review/r92/run.ps1 -Phase after -Revision <R92提交雜湊>
openspec validate track-platform-quality-acceptance --strict
```

- [瀏覽器腳本](browser.mjs) 與 [隔離站](lab.mjs) 預先獨占測試 127.0.0.1:18183，若衝突改綁隨機回環埠。前後各啟動及關閉一次，實測均為 18183。1366×768 滑鼠、375×812 觸控模擬，均以繁中操作。未跑實機及四語完整瀏覽器矩陣。
- 實跑前後 tsc、Vite build、9 項 access 及 6 項指定合約測試。修正後另外通過 8 項 integration、stream-library 測試。Vite 有大於 500 kB 的分塊警告。四語文字依原整合頁字典維護。
- 沿用現有部署契約。資料來源及結果庫 ID 是作業參數，維度供設計核對，需在特徵規則另行設定。未增加後端版本鎖，瀏覽器不能保證最後一次讀取與後端寫入間的原子性。舊版指偵測到修訂不符，不提供歷史庫。
- 沒有實際送出作業、操作 Worker 或驗證叢集。權限、失效回應及並行更新均為合成。
