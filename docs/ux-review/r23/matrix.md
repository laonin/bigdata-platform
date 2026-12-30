# 第 23 輪操作矩陣

隔離服務，獨立 Edge，1366×768。證據為本目錄 r23- 加末欄檔名的 PNG。外部集群未部署正式作業，沒有向 18080 寫測試資料。

|頁面與功能|操作|預期|實測與未驗原因|證據|
|---|---|---|---|---|
|概覽|展開運維探針|依集群展示狀態|可查看隔離節點，部分離線|ops|
|數據源|篩選 Doris 離線、結果庫，新增|分類正確、表單可達|找到 QA Ledger，可開表單。未註冊外部資產|sources、newsource|
|計算作業|新建作業|開啟 Flink 表單|可開啟，未啟動外部負載|jobs|
|實時特徵|知識庫、手動規則模板|可切換|顯示模板，未觸發回補|features|
|數據瀏覽|切換 HBase、Doris SQL|列庫或回報連線失敗|連線失敗 502 已呈現，未讀真庫|explorer|
|管理|角色矩陣搜尋發佈、變更記錄、集群註冊中心|顯示符合項目|可篩選及切換，未刪改集群|admin、clusters|
|調度|依賴拓撲、週期實例、執行節點|顯示任務與 Worker|可見依賴及心跳|dag、worker|
|登入|1313×768、390×844 切語言、主題、空白送出|鍵盤直達缺漏，無技術展示|分別定位帳號及密碼。兩尺寸小於 12px 的文字節點由 3 到 0|login-before/after、phone-before/after、required|
|排版|簡中亮色 1366、帳戶 Enter、預覽、Escape、儲存、另開頁與手機還原|介面及程式碼分離|實測裝置提供 TC、SC、JP、正黑、雅黑、等線等選項。無儲存權時取消不覆蓋舊設定|table-before/after、preview、font-phone|
|編輯器|已開稿切字，Doris 手寫切字|SQL 不變|CodeMirror 及 Doris 確認保留，日誌見實例 #2；HBase 另在 18080 開頁核對|studio-before/after、sql-before/after、edited|
