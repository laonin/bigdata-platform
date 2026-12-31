# QA220 #50 失聯後人工核對原派發

基線 `e73710d`。原派發斷線超過 60 秒時，控制面可將實例標成 LOST。此時 `DispatchLedger.outstanding` 已排除該終態。舊畫面只讀到資料庫的四行，無法追回 Worker 在斷線後輸出的第五行。

## 安全邊界

操作員從該實例最後一次嘗試的日誌按「核對原派發」。`POST /api/v1/offline-tasks/instances/{id}/reconcile?attempt=N` 沒有請求正文。沿用 CSRF、環境驗證與日誌權限，服務再驗實例查看與日誌權限。POST 表示可能追加控制面的日誌；對 Worker 僅發一次 `status`，不支援由前端指定節點、派發碼、腳本、資料源或游標。

查詢只用最後一份已結束的嘗試，核對派發碼與原節點，按已保存的連續日誌末序號查一頁。網路期間不持有資料庫交易。每頁上限 32 行，總序號上限 4096，更多需再按一次。回來後重驗權限、環境，鎖定並重讀實例、嘗試與游標。只追加連續且脫敏的片段，不補心跳、不寫摘要、不改終態或批次、不解除下游等待、不重派。回應只含節點回報狀態、核對時間、補入行數及是否還有下一頁。查到 SUCCESS 也不代表業務資料已驗明。

## 驗收

| 操作 | 實測 | 證據 |
|---|---|---|
| 原版四行 LOST | 55504，繁中 375×812 與 1366×768，無核對入口 | [手機](before-zh-TW-375-disconnected.png) · [桌面](before-zh-TW-1366-disconnected.png) |
| H2 以正式調度台帳建立派發、先收到四行，再模擬 61 秒後 LOST | 重新核對只發 status，從 after=4 補入 `statement 1 affected 1`，再次核對從 5 開始，新增 0。實例與嘗試整列相同，未重新進入可派發清單 | `LostReconciliationTest` |
| 拒絕與競爭 | 32+1 分頁、遮罩、查無派發、錯誤節點與派發、次序跳號、重複、格式異常、非 LOST、缺權與中途撤權、跨環境、舊回覆、兩個操作者並發。新 17/17，既有取消 5/5、調度 28/28 | 隨機 H2，WorkerGateway 合成回應，離線 Maven 兩核，零跳過 |
| Edge 四語、兩尺寸 | 57647，8 組完整。打開、切換、關閉不自動核對。每組三次顯式操作均只送 attempt=2，無正文。503 保留四行，第二次補至五行，第三次不重複。舊嘗試與其他成功實例不顯示操作，重開保留日誌，不沿用舊報告 | [失聯重查](after-zh-TW-375-retry.png) · [手機](after-zh-TW-375-recovered.png) · [桌面](after-zh-TW-1366-recovered.png) · [簡中](after-zh-CN-1366-recovered.png) · [英文](after-en-375-recovered.png) · [日文](after-ja-375-recovered.png) |
| 無日誌權限 | 兩尺寸均隱藏核對，零日誌讀取。全部案例無未攔截寫入、無頁面錯誤，站已關閉 | `lost-reconcile-qa220.browser.mjs` |

前端建置與離線工作區單元 65/65 通過，Vite 保留大分包警告。OpenSpec 嚴格驗證通過。瀏覽器只讀靜態 dist，合成控制面，觸控模擬與桌面鍵盤。沒有接觸真 Worker、MySQL、TLS、帳號、業務 SQL 或實際服務。無法找回 Worker 已清除的紀錄、既有中間缺行、超出 Worker 保留界線的日誌，亦不修正已做出的調度決策。介面沿用最近 500 行限制，節點觀察為本次核對結果，不另存一份終態。

## 重跑

```sh
mvn -o -pl platform-offline-scheduler -am -DforkCount=1 -Dsurefire.failIfNoSpecifiedTests=false -Dtest=LostReconciliationTest,CancellationReceiptTest,SchedulerTest test
openspec validate offline-task-scheduler-and-fine-grained-rbac --strict
cd platform-ui
npm run build
node --test --test-concurrency=1 tests/offline.test.mjs
node tests/lost-reconcile-qa220.browser.mjs after
```

使用已備妥的離線依賴、JDK 17、空白測試 HOME、未設 R89_DIR、Edge 和 Playwright。對基線 dist 使用同一測試的 `--before`。
