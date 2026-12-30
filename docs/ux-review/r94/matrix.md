# R94 排程時區及實例時間 · Carbon 23

基線 2268b02，瀏覽器設為 UTC。實例 #109 使用歷史 v1，任務已發佈 v3，工作草稿設為東京。舊詳情的單一時間沒有標籤、時區與嘗試邊界，手機清單業務時間只露出開頭。

|核對|結果及截圖|
|---|---|
|375 觸控|[前](before-zh-TW-375-list.png) → [後](after-zh-TW-375-list.png)。直接可讀業務、建立及更新時間，清單明示瀏覽器時區。|
|紐約回撥|[原手機](before-zh-TW-375-run109.png) → [新版](after-zh-TW-375-run109.png)。#109 業務 05:30 UTC 與第二次嘗試派發 06:30 UTC 都是 01:30，逐一標 UTC-04:00、UTC-05:00。#108 後一次 01:30 亦通過。[原桌面](before-zh-TW-1366-run109.png) → [新版](after-zh-TW-1366-run109.png)。|
|紐約跳時|[英文](after-en-375-run107.png) 01:59 UTC-05:00 後一分鐘為 03:00 UTC-04:00，未出現不存在的 02:00。|
|台北跨年|[基準](before-zh-TW-375-run106.png) 的 12 月 31 日 16:15 UTC 對應 [v2 台北](after-zh-TW-375-run106.png) 1 月 1 日 00:15。派發和結束分跨兩個 UTC 日。|
|受限與試跑|[僅能看實例](after-zh-TW-375-viewer.png) 不讀版本、明示 UTC。[試跑未派發](after-zh-TW-375-trial.png) 僅呈現業務時間。沒有借用目前草稿或最新發布版本。|

## 驗收範圍

- [重跑腳本](../../../platform-ui/tests/schedule-time.browser.mjs) 搭配 [回環站](../../../platform-ui/tests/selection-site.mjs)，設定 BDP_PW 指向本機 Playwright，前端 npm run build 後以 Node 執行。基線加 `--before`。兩次使用 127.0.0.1:18181，均停止再啟動後操作並關閉，沒有寫請求或瀏覽器例外。
- Edge 繁中、簡中、英文、日文各 375×812 觸控和 1366×768 桌面，另繁中手機限制權限。四語每組五個實例、四次主動查閱發布版本。建置 index-1nYT8lda.js，npm test 177 項通過，含 [時間邊界](../../../platform-ui/tests/schedule-time.test.mjs)。
- 只用受控 API。既有版本 API 會回整個任務的歷史，故僅按需載入，使用當次詳情的確切版號。RunStore 只提供最新嘗試的時間，DispatchLedger 在派發時記錄開始。沒有歷次引擎內部執行時間，不以建立、更新或日誌時刻推測。未連實體調度或資料庫。