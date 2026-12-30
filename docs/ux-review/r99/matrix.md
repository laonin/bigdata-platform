# R99 數據開發的失敗提示與狀態回查

基線 9eed489。在本機靜態站以合成任務 #8（MySQL）和 #9（Doris）重現。基線全稿拒絕及讀取失敗直接顯示伺服器訊息。切到 #9 時，#8 的失敗仍停在頂部。原先的「重試」實際只重新讀取資料。

| 流程 | 操作與結果 | 影像 |
|---|---|---|
| 全稿明確拒絕 | 攔截 #8 已存全稿，回傳結構化 400 INVALID_EDITOR_SQL。提示核對已存 SQL 與來源，不顯示錯誤原文。之後刻意另按一次全稿並確認，請求編號有別。 | [手機前](before-zh-TW-375-denied.png) · [手機後](after-zh-TW-375-denied.png) · [桌面前](before-zh-TW-1366-denied.png) · [桌面後](after-zh-TW-1366-denied.png) |
| 任務界線 | #8 已拒絕再切 #9，及 #8 回覆前切 #9，兩者均無殘留。晚回覆組只點一次全稿。 | [舊版串頁](before-zh-TW-375-other.png) · [延遲拒絕手機](after-zh-TW-375-late.png) · [桌面](after-zh-TW-1366-late.png) |
| 查詢錯誤 | #9 的選取執行預覽後查詢回 503，原版已有安全文案，保留該行為。確認按鈕停用，Esc 回到 SELECT 9。每組只查詢 1 次。 | [原版](before-zh-TW-375-query.png) · [繁中](after-zh-TW-375-query.png) · [簡中](after-zh-CN-1366-query.png) |
| 清單讀取 | 模擬目錄 503，明示目前資料可能過期。以四語「重新讀取狀態」按鈕核對，目錄 GET 增加一次，回復後讀取警示清除。 | [原版](before-zh-TW-375-read.png) · [日文](after-ja-375-read.png) |
| 全稿結果未知 | #8 另一次已確認的全稿回 503。讀取不代替執行，再開全稿仍有原請求編號保護提示，取消不送。 | [原版](before-zh-TW-375-unknown.png) · [英文](after-en-375-unknown.png) · [再開確認](after-zh-TW-375-review.png) |
| 同時讀取失敗 | 提交結果未知時讓下一次實例讀取失敗，再次讀取成功。兩種警示各自保留或解除，未將清單的成功實例當作提交回執。日誌失敗後再讀仍為 #99 第 2 次嘗試，兩次 GET 均指定 attempt=2，全程只有首次全稿 1 次。 | [雙提示](after-zh-TW-375-both.png) · [日誌](after-zh-TW-375-logs.png) |
| 發佈拒絕回執 | 模擬 #8 發佈 403，切 #9 隱藏，返回 #8 顯示 r9 和相同合成請求編號，僅一次攔截。 | [回到原任務](after-zh-TW-375-receipt.png) |

## 重跑與限制

- platform-ui 本機依賴執行 `npm test` 通過 178 項，`npm run build` 產物 index-CHQ3T395.js。指定 BDP_PW 為本機 Playwright 路徑後執行 [node tests/action-feedback.browser.mjs](../../../platform-ui/tests/action-feedback.browser.mjs)。基線舊 dist 加 `--before`。可加 `--history` 單跑回執、實例及日誌。
- Edge 375×812 觸控和 1366×768 桌面，四語各兩尺寸，另繁中兩尺寸驗晚回覆、發佈拒絕、回查失敗。127.0.0.1 靜態站重啟後操作，基線 18181，改後主流程隨機 64135，追加回查 18181。
- [雙視窗儲存與發佈衝突](../../../platform-ui/tests/concurrent-drafts.browser.mjs) 56730，兩尺寸共四組，保留本機 SQL 和另存通過。[已存全稿和未存選區](../../../platform-ui/tests/execution-scope.browser.mjs) 61613，四語雙尺寸通過。各站均關閉，伺服器收到的非 GET 請求 0，頁面例外 0。
- 所有業務請求使用合成回應。提交及查詢次數計算瀏覽器攔截，沒有真的執行、發佈、調度、存取資料庫或測試外部服務。未確認的操作仍需由人核對，重新讀取不保證辨識哪個實例對應原請求。