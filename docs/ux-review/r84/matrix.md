# R84 雙視窗保存及發佈衝突 · Carbon 05

基線 00a201d。以兩個獨立 Edge 瀏覽上下文 A、B 同時開啟 #9 r9，使用同一個記憶體 API。B 開啟發佈核對或輸入本機未存的 SELECT 11。A 先存 SELECT 10，修訂升至 r10。B 再確認發佈或保存。

|檢查|結果|
|---|---|
|過期發佈|[375 基線](before-375-publish-stale.png) 與 [1366 基線](before-1366-publish-stale.png) 只顯 STALE_REVISION 和重試，舊發佈按鈕可用。新版只讀回清單，顯示發佈未完成及 r10 和本頁 r9 的差異，舊發佈停用。[375](after-375-publish-compare.png) · [1366](after-1366-publish-compare.png)|
|未儲存的過期修改|[既有比較](before-375-save-compare.png) 保留。新版確認取消載入最新版後 SELECT 11 還在，可關閉再比對並建立本地副本。原伺服器只有 SELECT 10，仍為 r10。[對照](after-1366-save-compare.png) · [副本](after-375-save-copy.png)|
|不代替使用者提交|每組只攔截 A 一次保存和 B 一次舊修訂提交。無新版本自動提交，副本未保存。未引入自動合併。|
|交易與版本|[TaskServiceTest](../../../platform-offline-scheduler/src/test/java/com/bdp/offline/TaskServiceTest.java) 以獨立 H2 載入 V6。確認過期保存、預檢及版本寫入均拒絕，資料仍為 r10、版本表空白。單獨對照以最新修訂在 H2 建立一份正確快照。|

[重跑腳本](../../../platform-ui/tests/concurrent-drafts.browser.mjs) 使用 Edge 繁中 375×812 深色與 1366×768 亮色，每尺寸兩組。基線 62485 與新版 50438 回環站各重啟後操作並關閉，無未預期寫請求或頁面例外。四語有新提示，本次僅繁中操作。前端建置 index-GUN584Gc.js，170 項前端測試及 28 項 Java 測試通過。瀏覽器與交易層分開驗證，未使用真實帳號、主站或任何外部執行服務。