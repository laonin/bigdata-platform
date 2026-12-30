# 第 28 輪操作矩陣

隔離服務，獨立 Edge，1366×768。證據為本目錄 r28- 加末欄檔名的 PNG。外部集群未部署正式作業，沒有向 18080 寫測試資料。

|頁面與功能|操作|預期|實測與未驗原因|證據|
|---|---|---|---|---|
|概覽|展開運維探針|依集群展示狀態|可查看隔離節點，部分離線|ops|
|數據源|篩選 Doris 離線、結果庫，新增|分類正確、表單可達|找到 QA Ledger，可開表單。未註冊外部資產|sources、newsource|
|計算作業|新建作業|開啟 Flink 表單|可開啟，未啟動外部負載|jobs|
|實時特徵|知識庫、手動規則模板|可切換|顯示模板，未觸發回補|features|
|數據瀏覽|切換 HBase、Doris SQL|列庫或回報連線失敗|連線失敗 502 已呈現，未讀真庫|explorer|
|管理|角色矩陣搜尋發佈、變更記錄、集群註冊中心|顯示符合項目|可篩選及切換，未刪改集群|admin、clusters|
|調度|依賴拓撲、週期實例、執行節點|顯示任務與 Worker|可見依賴及心跳|dag、worker|
|特徵產稿|#92、#5 內建日環比，原環境與指定 Python 路徑分別產稿|預檢不可用需引導。可用時產草稿|原 400 PYTHON_AST_UNAVAILABLE。換設定後 HTTP 200，DRAFT_REVIEW 1 份，正式特徵 0，提交 0|template-before、template-after、draft-before、draft-unavailable、draft-after|
|特徵複查|修改需求、復原、390px 查看，調整需求返回|防止誤提交舊稿|產稿定位成功，舊稿有警示，無執行作業無法正式確認，返回保留文字與焦點|review、stale、mobile|
|權限矩陣|桌機、手機發佈按鈕全域停用，按 Escape|可讀名稱、代碼及角色，預設取消|顯示 DATA_DEVELOPER、SUPER_ADMIN，焦點在取消，Esc 回原按鈕。觀察到 0 個變更請求，未實際變更授權|global、global-phone|
