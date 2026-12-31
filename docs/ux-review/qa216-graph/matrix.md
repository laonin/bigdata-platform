# Graph · 發佈閉環（QA216）

基線 40f1fc5。TaskGraph.validate 讀取其他任務的 published_no，當前任務使用本次核對的同週期依賴。Dag.cycle 以任務指向上游，首項不必是本次發佈的任務。僅有草稿變更不會替換線上邊。

|Edge 隔離流程|結果|
|---|---|
|375、1366 繁中，alpha 已發佈依賴 beta，草稿已排除，beta 反向依賴 alpha|改前 52381 僅見路徑。改後 58758 分別標示已發佈與本次擬發佈，提示核對方向和變更順序。|
|繁簡英日各兩尺寸，手機觸控與桌面 Enter|8/8，均為單次合成 409，保留 SELECT 2。無自動排除、儲存或重新發佈。|
|有血緣讀權限但不能管理，或無讀權限|2/2，前者可核對且提示聯絡維護者，後者不展示節點。均不展示原始錯誤訊息。|
|既有 lineage-reload-qa204|50816，15 組通過。保留雙人衝突、草稿取消與還原、確認、無權及慢請求對照。|

在 platform-ui 使用離線 Playwright 執行 npm run build，再執行 node tests/graph-qa216.browser.mjs after --ephemeral 和 node tests/lineage-reload-qa204.browser.mjs after --ephemeral。舊版基線用 --before 代替 after。站點已關閉。只攔截合成 API，未連線實際任務或執行真發佈。非發佈的草稿驗證不推定已發佈版本。圖檔為 before/after 各兩種寬度。
