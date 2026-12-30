# R86 · Carbon 12、15 作業詳情與概覽

使用 R83 本機提交 `56a6def` 的產物關站後重啟，先在兩種尺寸復現，再以 R86 原始碼重新建置並啟動。沿用 [R83 合成實驗站](../r83/lab.mjs)。Chrome 159 離線環境、1366×768 滑鼠、375×812 觸控模擬，後者使用深色主題。獨佔綁定預檢 127.0.0.1:18183 可用，每輪重開、驗完關閉。沒有在真實服務操作作業。

## 驗收矩陣

|檢查|[56a6def 證據](evidence/before.json)|[R86 證據](evidence/after.json)|
|---|---|---|
|作業有當次 ID，狀態缺漏|#88 被列為運行中，顯示舊錯誤|清單、詳情、概覽統一為未知，提示缺少當次狀態。只保留同步核對的既有授權途徑|
|已恢復與過時資料|#87 運行中仍出現上次失敗文字，#86 消失再出現會自行展開|隱藏過時錯誤，消失或讀取失敗即清掉選取。503 不顯示原始錯誤，恢復後不自行展開。重新讀取時舊詳情隱藏，舊版 #861 遲到不會蓋過新版 #862|
|手機錯誤定位|65 行合成文字被折成一段，無定位|每頁 20 行，保留換行並折行 320 字元的長段。前後翻頁與跨段循環定位 30、56、30，驗證焦點、可見範圍、無水平溢位|
|切換環境|無詳情識別列|同名同碼從 a #86 執行 #861 切至 b #96 執行 #961，舊摘要不可見。收到混入另一環境 ID 的清單時整份拒用。固定識別列避開 56px 導覽列|
|概覽下鑽與返回|流程圖進入後原 qa87 / RUNNING 被清空，無來源返回，無作業失敗統計入口|流程圖、總數與失敗入口都覆蓋舊條件。總數顯示 3 筆，失敗篩選只見 #86，能定位錯誤。返回恢復來源焦點、組件關鍵字、異常分類與巡檢篩選|
|返回時撤權|未測|重讀 /auth/me 後發現權限改變，交回既有政策更新流程。無後續作業 GET，不顯示舊資料或作業總數，顯示權限收窄與舊筆數失效提示。兩種尺寸的 R86 劇本無 POST|

|對照|桌面|375 觸控|
|---|---|---|
|狀態缺漏|[前](evidence/before-1366-dangling.png) / [後](evidence/after-1366-dangling.png)|[前](evidence/before-375-dangling.png) / [後](evidence/after-375-dangling.png)|
|摘要與定位|[前](evidence/before-1366-detail.png) / [後](evidence/after-1366-detail.png) / [定位](evidence/after-1366-jump.png)|[前](evidence/before-375-detail.png) / [後](evidence/after-375-detail.png) / [定位](evidence/after-375-jump.png)|
|概覽與失敗|[前](evidence/before-1366-overview.png) / [後](evidence/after-1366-overview.png) / [下鑽](evidence/after-1366-failed.png)|[前](evidence/before-375-overview.png) / [後](evidence/after-375-overview.png) / [下鑽](evidence/after-375-failed.png)|
|隔離|[環境 b](evidence/after-1366-environment.png) / [撤權](evidence/after-1366-revoked.png)|[環境 b](evidence/after-375-environment.png) / [撤權](evidence/after-375-revoked.png)|

## 本機複跑

同 [R83 前置條件](../r83/matrix.md)，從本工作樹根目錄執行。覆寫本資料夾的同名報告與截圖。若機器有不同快取路徑，調整 R83 run.ps1 的 BDP_PW。預檢衝突會改用隨機回環埠，實際埠在各份 JSON。

```powershell
pwsh -NoProfile -File docs/ux-review/r86/run.ps1 -Phase before -Revision 56a6def
pwsh -NoProfile -File docs/ux-review/r86/run.ps1 -Phase after -Revision HEAD
openspec validate track-platform-quality-acceptance --strict
```

- R86 實跑 tsc、9 項 access、6 項指定合約測試及 Vite build。第一次 access 有一項因 Node 不直接載入 CSS 而失敗，改由 main.tsx 引入僅作用於 .job-diagnostic 的樣式後 9/9 通過。未改全域布局或測試載入器。
- [R83 回歸紀錄](evidence/r83-regression.json) 沿用 R86 建置，關站再開後重跑雙尺寸的合成新建流程，並補跑 source selection stays pinned 合約。查回與控制組均在合成路由內完成，沒有後端連線。
- 限制為 ComputeJobController 僅提供作業資料，沒有完整歷史日誌分頁 API。依既有 errorMessage 在前端分段呈現，僅在有效狀態為 FAILED 時顯示。無法核實後端文字屬於哪一次執行，亦不代表取回引擎完整日誌。定位依錯誤關鍵詞，不涵蓋所有錯誤格式。
- 只驗證應用內返回和焦點，沒有實機、瀏覽器歷史堆疊或真實服務驗證。撤權測整個作業檢視權限消失，未驗證真實逐列權限差異。未保存舊授權下的筆數。沒有啟動、同步、取消或重送實際作業，舊確認視窗的失效防護僅靜態核對。
