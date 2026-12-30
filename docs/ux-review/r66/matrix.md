# R66 實時集成設計驗收

獨立目錄 bdp-r65，前端入口 /offline-tasks?view=integration。未部署。以實際建置檔、隔離 Edge 及全攔截合成 API 操作。沒有真實登入、讀取業務庫、呼叫模型、提交 Flink 或調整共用 QA。

| 操作 | 預期與實測 |
| --- | --- |
| 批次 → 實時集成 → 批次 → 瀏覽器返回 | 以鍵盤輸入 SELECT 6655。Enter 開啟設計，網址保留視圖，切回批次仍是原稿。回到設計保有映射 |
| 選 #92 與 #5，Space 選 channel，儲存，重新載入 | 起初無預選，排除 #85 離線庫。重新載入恢復兩個資產及 channel → dimensions.channel，未將未存 SQL 寫入瀏覽器 |
| 切換 #80，再重開 | 來源改變清空映射。Esc 保留 #80，明確重開恢復已存映射 |
| 準備部署 → 返回 → 帶入特徵規則 | 開新建作業表單只預填 ledger_events 和 daily_results。規則頁已選 #5 和 channel，返回後避免覆蓋已有規則草稿。沒有送出作業或生成規則 |
| 觀測 → 返回 → 更新目錄 | 只開作業清單，明確返回同一設計。升高來源版本後選擇失效並禁用部署 |
| 英文桌面 Ctrl+K、唯讀、撤權 | 搜尋 Streaming integration 可直達。唯讀無儲存、準備部署、規則帶入按鈕。撤銷資產檢視權後卸載工作區 |
| 正反測試 | flat-json 和 canal-json、Doris 和 HBase 結果庫、無效維度、錯環境、替換、停用、重複識別、暫存修訂不符及破損資料，見 integration.test.mjs |

## 各語系實拍

375×812 深色與 1366×768 亮色，八組均通過。第一版手機第三頁籤受原本圖示按鈕樣式影響沒有文字，已修正並加入三項頁籤字級、頁面寬度和底部按鈕位置斷言。

| 語言 | 手機 | 手機下捲 | 桌面 |
| --- | --- | --- | --- |
| zh-TW | [映射](zh-TW-375-saved.png) | [交接](zh-TW-375-handoff.png) | [工作區](zh-TW-1366-saved.png) |
| zh-CN | [映射](zh-CN-375-saved.png) | [交接](zh-CN-375-handoff.png) | [工作區](zh-CN-1366-saved.png) |
| en | [映射](en-375-saved.png) | [交接](en-375-handoff.png) | [工作區](en-1366-saved.png) |
| ja | [映射](ja-375-saved.png) | [交接](ja-375-handoff.png) | [工作區](ja-1366-saved.png) |

## 重現與限制

- platform-ui 內執行 npm test、npm run build。120 項通過，tsc 與 Vite 建置成功。使用安裝了 Playwright 與 Edge 的環境執行 node tests/integration.browser.mjs。BDP_PW 可指定本機 Playwright 套件。測試使用本地攔截，拒絕外連及未預期寫請求。英文桌面另含 [R65 的隔離拒絕測試](../r65/matrix.md)。
- 舊 create-job.browser.mjs 預期點實時集成直接進入作業清單。本輪依新需求改變此預期，舊腳本保留未執行。未測真實執行器和部署成功。額外的 AI 助手、非查詢執行及獨立驗收由主審另行處理。
- 手動儲存限本瀏覽器每帳號每環境一份，不同步到其他瀏覽器。跨頁籤檢查修訂，沒有伺服器鎖。目錄版本改變須重選。不支援自訂位點、目的欄位改名、任意整表同步、DDL 或資料庫 CDC。維度選擇需帶入規則並由使用者完成核對。作業啟動另依伺服器即時授權與預檢。
- [設計依據與採捨](../../../openspec/changes/unify-data-development-workspace/design.md)。
