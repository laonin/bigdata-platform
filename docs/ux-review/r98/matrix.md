# R98 等待重試與節點診斷

基線 9a957b8。固定瀏覽器時鐘為 2026-12-31 14:00 UTC，使用 7 筆合成實例，關閉頁面自動刷新以便統計手動讀取。Edge 375 觸控和 1366 滑鼠，繁簡中、英、日共 8 組，另加 375 權限受限 1 組。

| 操作 | 基線 | 實測及證據 |
|---|---|---|
| 概覽找自動重試 | [手機](before-zh-TW-375-overview.png) 缺少重試下鑽 | [等待重試](after-zh-TW-375-overview.png) 篩出 #301 一筆 |
| 核對 #301 v1 重試上限 | [手機](before-zh-TW-375-retry.png)及[桌面](before-zh-TW-1366-retry.png) 無法辨認重試額度，另有補算入口 | [手機](after-zh-TW-375-retry.png)及[桌面](after-zh-TW-1366-retry.png) 第 2 次嘗試已重試 1 次。授權載入 v1 後上限為 3，沒有取草稿的 7。未提供下次派發時刻。無補算、重跑快捷鈕 |
| 展開節點並手動更新三次 | 心跳與實例分頁，無法在原處核對 | [61 秒](after-zh-TW-375-stale.png) → [503](after-zh-TW-375-error.png) → [空清單](after-zh-TW-375-empty.png) → [1 秒](after-zh-TW-375-recent.png)。每組含首次共讀 4 次，不修改 RETRY_WAIT |
| 分別打開其餘實例 | [LOST](before-zh-TW-375-lost.png) 難判斷能否重跑 | [LOST](after-zh-TW-375-lost.png) 要先核對遠端及寫入，保留原授權入口。[FAILED](after-en-1366-failed.png) 顯示 3/3。等待上游、排隊、取消中均無重跑。成功不顯示診斷警語 |
| 權限與判斷邊界 | 無日誌權限 | [再移除任務讀取與重跑權限](after-zh-TW-375-readonly.png) 無版本入口、無推測上限。[單測](../../../platform-ui/tests/recovery-signal.test.mjs) 60 秒含等號仍近期，超出 1 ms 才過期，快鐘、壞值、混合回報另驗 |

## 重跑與限制

在 platform-ui 使用已有離線依賴執行 `npm test`（178/178）和 `npm run build`（index-D6qWrS-d.js）。BDP_PW 指向本機 Playwright 模組，執行 [node tests/scheduler-recovery.browser.mjs](../../../platform-ui/tests/scheduler-recovery.browser.mjs)。基線以同一腳本對舊 dist 加 `--before`。127.0.0.1:18181 靜態站起停後重新監聽，無代理，非預期寫請求與瀏覽器錯誤均 0，結束關站。

只驗證收到的清單與已知版本。心跳是瀏覽器時鐘提示，不能推論本次執行的節點、剩餘容量、遠端終止或下一次派發時間。未接入真實服務，未執行重跑、補算、取消或修改調度策略。