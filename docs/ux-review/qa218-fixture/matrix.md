# QA218 對話框測試環境回歸

基於 0b519bb，焦點行為沿用 40f1fc5。修正兩套測試 DOM 與實際頁面間的差異，未改產品程式。React 測試抽屜提供頂層對話框、焦點歸屬及第一個隱藏按鈕與下一個可見按鈕的幾何差異。兩個模型設定測試提供 DOM 包含關係及可見元素查詢。保留既有斷言。

|檢查|結果|
|---|---|
|node --test --test-concurrency=1 tests/*.test.mjs|238/238，零跳過。修前在本機 review-contracts 另見兩例 contains 缺失。|
|node tests/hive-interruption-r194.browser.mjs after --ephemeral|Edge 62178，四語 × 375/1366。補算鍵盤 Enter、觸控與防誤送均通過。|
|node tests/assistant-disclosure.browser.mjs after|Edge 18181，四語 × 375/1366 共 8 組。|
|node tests/assistant-scope.browser.mjs after|Edge 18181 重開，四語 × 375/390/1366 共 12 組。|

於 platform-ui 執行，瀏覽器使用本機 dist（同時含 #23 特徵腳本複核 UI，與本提交的測試夾具無程式相依）。合成攔截，未連線模型或資料庫。三次伺服器均已關閉，非預期寫入與頁面例外皆為零。最小 DOM 不模擬實際瀏覽器排版，焦點與視窗驗證另以 Edge 進行。
