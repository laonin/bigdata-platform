# 第 42 輪操作矩陣

隔離服務，獨立 Edge，1366×768。證據為本目錄 r42- 加末欄檔名的 PNG。外部集群未部署正式作業，沒有向 18080 寫測試資料。

|頁面與功能|操作|預期|實測與未驗原因|證據|
|---|---|---|---|---|
|概覽|展開運維探針|依集群展示狀態|可查看隔離節點，部分離線|ops|
|數據源|篩選 Doris 離線、結果庫，新增|分類正確、表單可達|找到 QA Ledger，可開表單。未註冊外部資產|sources、newsource|
|計算作業|新建作業|開啟 Flink 表單|可開啟，未啟動外部負載|jobs|
|實時特徵|知識庫、手動規則模板|可切換|顯示模板，未觸發回補|features|
|數據瀏覽|切換 HBase、Doris SQL|列庫或回報連線失敗|連線失敗 502 已呈現，未讀真庫|explorer|
|管理|角色矩陣搜尋發佈、變更記錄、集群註冊中心|顯示符合項目|可篩選及切換，未刪改集群|admin、clusters|
|調度|依賴拓撲、週期實例、執行節點|顯示任務與 Worker|可見依賴及心跳|dag、worker|
|390×844 作業 #1|篩選 #1、失敗、最近更新；展開|辨識兩個綁定|原為零個操作及空 ID，現在顯示兩個名稱、角色與探測狀態|job-before、job-after、bindings-before、bindings-source|
|鍵盤輸入 #92|Enter → 返回計算作業|單一指定資產並回焦|自動展開 QA Kafka events，回到原 #1 來源按鈕|asset-source、return-source|
|輸出 #5|Enter → 瀏覽器返回|只檢視原結果庫|QA Sink 一筆，#1、FAILED、time、輸出焦點均正確|asset-sink、return-sink|
|桌面、375×812|#5 明確返回、#92 瀏覽器返回|展開列及鍵盤焦點恢復|兩組通過，文件寬未超出螢幕|desktop-before、desktop-after、asset-wide、return-wide、asset-small、return-small|
|保留原資產查詢|預先搜尋 ledger，跨兩次指定資產回一般清單|保留手輸搜尋|仍為 ledger 和 #85|filter|
|環境隔離|#92 → scopeqa → default → 計算作業|不殘留舊目標、清單狀態|無返回按鈕，空搜尋、狀態全部、異常優先、#1 收合。撤權以元件及權限測試覆蓋，未改真實授權|scope、reset|
