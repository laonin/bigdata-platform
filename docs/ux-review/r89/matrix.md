# R89 補算並發 · MySQL 9.7.1

基線 43e76c6。只改測試及證據，未發現新的產品缺陷。以 [獨立啟動器](isolated_batch.py) 執行 [MySQL 整合測試](../../../platform-offline-scheduler/src/test/java/com/bdp/offline/IsolatedBatchMysqlIT.java)，繼承 [BatchTest](../../../platform-offline-scheduler/src/test/java/com/bdp/offline/BatchTest.java) 的 17 項測試，每項套用 V6 到全新結構。另補兩項實體測試。

|情境|實測|
|---|---|
|兩個交易先讀空清單，再送同時刻|Spring 代理讀取實際註解。兩條 MySQL 連線 772、773，均 READ-COMMITTED，柵欄同步。一筆建立、一筆 BATCH_OVERLAP，批次表共一筆。同時刻另一任務可預覽。|
|取消與重試|CANCEL_REQUESTED 時相同補算被拒，KILLED 後可刻意補算。暫停的下游尚未建立也會擋重疊。其他批次佔用失敗時刻時不能再重試，解除後重複要求只沿用原重試批次。|
|可共存|同任務午夜換版仍衝突，改為 00:30、相鄰日期及另一環境均通過。批次內最後一個並行位置只允許一個執行緒取得。|
|檢查上限|4,096 筆不同時刻可預覽，加一筆再提交原預覽，回 BATCH_OVERLAP_UNVERIFIED 且零批次。該筆轉成功後再預覽通過。101 份計畫時僅該環境拒絕。|
|操作回歸|四語、375×812 深色及 1366×768 亮色。取消確認預設保留，Esc 退出。預覽由[已知重疊](after-zh-TW-375-conflict.png) 轉[未能核實](after-zh-TW-375-limit.png)，舊批次號消失。解除後回到[原選項](after-zh-TW-375-impact.png)，最終確認仍需使用者核對。[桌面超限](after-en-1366-limit.png) · [桌面恢復](after-en-1366-impact.png)。|

## 重跑與邊界

- Windows + JDK 17、Maven 離線快取、Python 3.10 和 psutil。從根目錄執行 `python docs/ux-review/r89/isolated_batch.py`。僅啟動指定 mysqld.exe --no-defaults，使用臨時資料目錄與回環獨佔埠，關閉 mysqlx，核對子程序、埠、TLS 臨時 CA、資料目錄及合成身分。首次 53362 共 18 項，加入 4096 邊界後 57946 共 19 項，均無失敗或跳過，兩次正常退出碼 0，臨時目錄均回收。H2 17 項另驗全過。
- 前端 npm run build，index-fra_-kfe.js。配置 BDP_PW 指向本機 Playwright 後，執行 [Edge 腳本](../../../platform-ui/tests/backfill-overlap.browser.mjs) 加 `--boundary`。合成 API 站 127.0.0.1:57960 先停止再重啟，8 組各三次預覽，零提交、零瀏覽器錯誤，結束關閉。三個埠皆已覆核無監聽。
- 畫面與 MySQL 服務層分開測試。執行狀態由合成記錄驅動，未連接真實 Worker、外部引擎、主站或既有資料庫。未測程序斷電、跨主機失聯或遠端回滾。