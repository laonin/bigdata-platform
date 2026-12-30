# R87 補算重疊、依賴與取消 · Carbon 24

基線 dd7ce95。兩項新測試在原服務的 13 項 BatchTest 中失敗。暫停中還沒建立實例的下游、已送出取消仍在執行的時刻，都能被第二批重複排入。批次內唯一鍵無法涵蓋另一個批次。

|操作|期望與結果|
|---|---|
|兩次預覽、同時提交|預覽、提交及失敗重試都核對同環境、同任務、同業務時刻。兩條 H2 連線先讀空表再同時送出，只有一筆 CREATED，另一筆 BATCH_OVERLAP。預覽後被暫停批次下游佔用也拒絕。|
|邊界|同任務換版仍佔同時刻時拒絕。同日改在 00:30、相鄰日期、既有執行已終結可以再補算。獨立批次佔用失敗時刻時拒絕批次重試，解除後重試兩次沿用同一批。|
|依賴與並行|菱形關係 1→2→4 與 1→3→4，三日共 12 個時刻。批內上游未建立時不可用 CRON 成功替代。兩個執行緒競爭最後一格僅一個獲得。[原桌面](before-zh-TW-1366-impact.png) → [標示起點、下游與依賴](after-zh-TW-1366-impact.png) · [原手機](before-zh-TW-375-impact.png) → [手機](after-zh-TW-375-impact.png)。|
|衝突恢復|Edge 首次預覽攔截 409。顯示批次 #95、任務 #9、業務時刻 UTC，保留 #8 及包含下游。第二次受控預覽解除衝突，最終確認仍停用，Esc 返回。[繁中](after-zh-TW-375-conflict.png) · [日文](after-ja-375-conflict.png) · [英文](after-en-1366-conflict.png)。|
|取消|[原確認](before-zh-TW-375-cancel.png) → [明確動作](after-zh-TW-375-cancel.png) · [簡中](after-zh-CN-1366-cancel.png)。原 waiting 包含尚未建立、排隊及執行中，改列未完成。焦點預設保留批次，Esc 退出。H2 取消後依序為 CANCEL_REQUESTED、SUCCESS、KILLED、KILLED。第一筆尚未確認終止時仍擋重疊。|

## 執行與限制

- [Edge 操作腳本](../../../platform-ui/tests/backfill-overlap.browser.mjs) 載入建置產物，回環站每次先關閉再啟動。基線 63001，中間版 56953，最終 52855，均已關閉。最終 index-fra_-kfe.js，375×812 深色和 1366×768 亮色，各繁中、簡中、英文、日文。每組兩次預覽，零提交、零取消寫入、零頁面例外。瀏覽器使用合成 API，沒有連接主站或 Worker。
- [BatchTest](../../../platform-offline-scheduler/src/test/java/com/bdp/offline/BatchTest.java) 以 H2 跑 V6，17 項通過。離線 Maven 回歸 com.bdp.offline.**.*Test、DorisReadOnlySqlGuardTest、EditorQueryControllerTest 共 236 + 58 + 1，無失敗或跳過。前端 npm run build 及 npm test 170 項通過。
- 檢查範圍限補算與人工重跑，不阻止其他排程或試跑。超過同環境 100 份活動及暫停計畫、4,096 筆範圍內非終態實例或 100,000 次計畫時刻比對時，明示無法核實並拒絕入隊。以 101 份計畫驗證另一環境仍可預覽。計畫超量時同環境互不相關的請求也可能被拒絕。
- 目前僅支援整批未完成項目的取消，影響範圍列出任務與版本。任選部分取消、圖形預覽和跨批次依賴傳播仍待獨立設計，需補齊選取範圍、下游失效與並發更新契約。未驗證實體 MySQL 的鎖競爭、遠端停止或寫入回滾。
