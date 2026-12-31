# R157 · B17 封存與確認

基線 89a0dc9。測試改寫自 B 組 Acceptance79BIT，使用合成來源、管理員封存服務、MockMvc、H2、模型替身與模擬儲存，未接現有資料或服務。

|驗收|結果|
|---|---|
|先封存舊制對話，持原 r1 再確認|原先追加被拒但確認 200，主表及知識各新增 1。修改後均 409，主表和知識均 0。重複封存不增加異動。|
|封存尚未提交，另一筆交易確認|實際鎖住會話，從 H2 測試庫確認第二連線已阻塞，再提交封存。確認回 AI_SESSION_ARCHIVED，兩表都無新增。|
|歷史檢視和修訂|同一擁有者仍可讀草稿，舊編輯 PUT 回 409，維持原修訂。|
|Edge 375 繁簡、1366 英日|攔截確認回 409。四組均顯示封存只讀、停用確認與預檢，無自動重試或載入最新版。|

在修改或確認交易內依序鎖定對話與草稿，核對環境、擁有者、狀態與草稿 ID。未綁會話的手動草稿仍依原流程。封存不撤銷已先行提交的結果。未測 MySQL 鎖競爭及實際部署。

- JDK 17 離線 `mvn -o -pl platform-server -am -Dtest=FeatureHistory157Test -Dsurefire.failIfNoSpecifiedTests=false test`。首次封存三項全過。
- 在 platform-ui 用本機 Playwright、Edge 及已安裝的離線依賴，`node node_modules/typescript/bin/tsc --noEmit`、`node node_modules/vite/bin/vite.js build`、`node tests/ai-candidate-r143.browser.mjs --suite=archive`。首兩次瀏覽器啟動因過度精簡 Windows 路徑而失敗，保留標準安裝及暫存目錄後使用獨立暫存瀏覽器成功。Vite 仍有大於 500 kB 的檔案提示。
- [測試輸出](archive.txt)