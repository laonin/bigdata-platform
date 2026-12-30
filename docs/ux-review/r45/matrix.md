# 第 45 輪操作矩陣

隔離服務，獨立 Edge，1366×768。證據為本目錄 r45- 加末欄檔名的 PNG。外部集群未部署正式作業，沒有向 18080 寫測試資料。

|頁面與功能|操作|預期|實測與未驗原因|證據|
|---|---|---|---|---|
|概覽|展開運維探針|依集群展示狀態|可查看隔離節點，部分離線|ops|
|數據源|篩選 Doris 離線、結果庫，新增|分類正確、表單可達|找到 QA Ledger，可開表單。未註冊外部資產|sources、newsource|
|計算作業|新建作業|開啟 Flink 表單|可開啟，未啟動外部負載|jobs|
|實時特徵|知識庫、手動規則模板|可切換|顯示模板，未觸發回補|features|
|數據瀏覽|切換 HBase、Doris SQL|列庫或回報連線失敗|連線失敗 502 已呈現，未讀真庫|explorer|
|管理|角色矩陣搜尋發佈、變更記錄、集群註冊中心|顯示符合項目|可篩選及切換，未刪改集群|admin、clusters|
|調度|依賴拓撲、週期實例、執行節點|顯示任務與 Worker|可見依賴及心跳|dag、worker|
|手動規則|編輯 USD 模板、改一般需求及日環比|按實際引擎條件阻擋|追加 QA44 原可送出，修正後阻擋，另兩者可產稿，未送出|gate-before、gate-after、edit-before、edit-after|
|規則 → 維表|既有 ledger 篩選下查看維表及新增|只顯示 HBase 並預選類型|5/5 → 0/5，HBASE_LOOKUP，Esc 關閉未提交|assets-before、assets-after、prefill|
|恢復與返回|恢復清單、鍵盤回程及 375 瀏覽器返回|條件與焦點不丟|ledger 1/5；需求保留，焦點在維表連結，無寫入|restore、gate-phone、assets-phone|
