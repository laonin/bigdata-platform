# R69 手機選取執行與結果回看

獨立工作樹基準 `8a145ec`。值班工程師在含 DELETE、SELECT 和另一條查詢的合成腳本中只想核對第二行事件量。誤跑全稿可能影響下游資料。瀏覽器內攔截所有執行，資料都是合成回應。後端另用 H2 與模擬 Worker 驗證入隊，兩種證據分開。

## 操作前後

從數據開發開啟任務 #8，來源 #85，庫 qa。選取第二行，開確認後先 Esc，再開啟核實內容，確認後查閱失敗原因與送出內容，返回編輯器。手機先開 375×812 和 390×844，再縮為 375×460 和 390×490 模擬鍵盤佔用。桌面 1366×768。Edge 上量按鈕、結果內容與錯誤距視窗頂部的 CSS 像素。繁中深色 375，其餘尺寸亮色。首屏以固定導覽未遮擋為準。

| 視窗 | 執行選取 y | 結果內容起點 y | 修後錯誤 y | 同情境截圖 |
| --- | --- | --- | --- | --- |
| 375×460 | 485 → 279 | 396 → 159 | 267 | [選取前](before-zh-TW-375-select.png) [選取後](after-zh-TW-375-select.png) [結果前](before-zh-TW-375-result.png) [結果後](after-zh-TW-375-result.png) |
| 390×490 | 485 → 279 | 426 → 174 | 283 | [選取前](before-zh-TW-390-select.png) [選取後](after-zh-TW-390-select.png) [結果前](before-zh-TW-390-result.png) [結果後](after-zh-TW-390-result.png) |
| 1366×768 | 689 → 203 | 606 → 606 | 705 | [選取前](before-zh-TW-1366-select.png) [選取後](after-zh-TW-1366-select.png) [結果前](before-zh-TW-1366-result.png) [結果後](after-zh-TW-1366-result.png) |

[375 首屏前](before-zh-TW-375-open.png) [375 首屏後](after-zh-TW-375-open.png) · [390 首屏前](before-zh-TW-390-open.png) [390 首屏後](after-zh-TW-390-open.png) · [回看本次 SQL](after-zh-TW-375-receipt.png) · [回選區](after-zh-TW-375-back.png) · [排隊](after-zh-TW-375-queued.png) · [成功摘要](after-zh-TW-1366-success.png)

參考專案 [開發流程復盤](../development-workflow-review.md)。Databricks 允許在多句中標出一條查詢執行並在結果面板核對輸出。[SQL 編輯器官方說明](https://docs.databricks.com/aws/en/sql/user/sql-editor/run-queries) BDP 沿用選取後核對目標、SQL 與實例。沒有新增直接送出快捷鍵。既有 Worker 沒有回傳查詢結果集，仍區分異動行數與查詢值。

## 驗收矩陣

| 情境 | 證據與結果 |
| --- | --- |
| 四語三尺寸 | 繁中、[簡中](after-zh-CN-375-result.png)、[英文](after-en-375-result.png)、[日文](after-ja-375-result.png) 共 12 組。用鍵盤選取、Esc、重新開啟、返回，按鈕與錯誤上下緣均以 elementFromPoint 核對，無橫向溢位。英日短視窗按鈕 y=304 / 317 |
| 確認邊界 | 12 組均先取消，零提交。再次核對後只攔截一條 SELECT，不含前後 SQL，confirmWrite 為 false。回原處再開確認仍是原句。另開已存全稿可見原三段，未核對選區警示不可提交，取消零全稿請求 |
| 回看和修訂 | SQL 僅取自本頁最後一次收到實例編號的送出內容，綁定任務及實例。編輯後再次返回，原游標能接續輸入，未把舊 SQL 套回。關閉分頁、解除授權或重新載入後不依賴此記憶體紀錄。歷史實例不從目前腳本猜測內容 |
| 排隊與嘗試 | 繁中三尺寸模擬 #50 排隊、執行、成功。排隊時無假日誌和完成提示。首次派發前 10 s、最新派發至結束 5 s、總計 15 s 是測試時戳。嘗試包含節點與通訊時間，無法量測 SQL 引擎純耗時。重試有間隔時兩段不保證加總為總計。沒有欄位或時鐘顛倒時不猜測 |
| 單句寫入 | 原件測試先重現改名後兩個編號、400 後仍一個未決。改後顯示名變化、斷線及 5xx 沿用編號且每次核對寫入，物理目標、庫或 SQL 改變分離。400 INVALID_EDITOR_SQL、WRITE_FILTER_REQUIRED 和 409 STALE_REVISION 清除未決。測試見 editor-run.test.mjs |
| 全稿重送 | 繁中三尺寸第一次攔截中斷，重新核對沿用原 UUID。H2 測同一操作並發兩次只入隊一次，回查已入隊實例不依賴二次探測。新意圖採新 UUID、不同使用者隔離、過期和錯誤編號拒絕。未對真實引擎執行 DELETE 或 INSERT |
| 跨任務與補查 | 沿用獨立審查兩個案例，修前 B #10 被 A 的回覆改為 #11，補查連續三次後仍空。修後均保留 #10，同筆查詢執行時不並行重啟。見 studio-history.test.mjs |
| 相容性 | POST /offline-tasks/{id}/testrun 需要查詢參數 revision 和 requestId UUID。缺少或錯誤編號拒絕，舊客戶端需更新。保留原權限、來源與預檢。重送保護限同一意圖與仍有紀錄的實例，未決編號僅限目前工作區記憶體。重新載入、切設備、改稿前需核對歷史，不保證外部業務寫入恰好一次 |

## 重跑及限制

- JDK 17，Maven 離線，`mvn -o -pl platform-offline-scheduler -am "-Dtest=com.bdp.offline.**.*Test" "-Dsurefire.failIfNoSpecifiedTests=false" test`。219 項通過，其中 EditorRunTest 18 項。第一次把可選 MySQL 租約測試的埠設為空字串，測試初始化解析失敗。改為不設定該環境變數後通過。未連接 MySQL，未跑可選真庫競爭案例。
- platform-ui 下 `npm test` 157 項通過，`npm run build` 通過。安裝 Edge 和 Playwright 後執行 `node tests/studio-mobile.browser.mjs`，可由 BDP_PW 指向本機 Playwright。基準模式 `--before` 使用舊版 dist。
- Edge headless 實際渲染本地 dist，獨立 HTTP 站只接受 GET，啟動、停止、原埠重啟後測試，外部流量阻擋。基準埠 62191，最終埠 52507，零寫入到站、零頁面例外，測後已停止。未驗真機軟鍵盤、真實引擎、mTLS Worker 或真庫端到端，沒有主站切換、外送、調度或既有服務操作。
