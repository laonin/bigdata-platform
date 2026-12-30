# 第 35 輪操作矩陣

隔離服務，獨立 Edge，1366×768。證據為本目錄 r35- 加末欄檔名的 PNG。外部集群未部署正式作業，沒有向 18080 寫測試資料。

|頁面與功能|操作|預期|實測與未驗原因|證據|
|---|---|---|---|---|
|概覽|展開運維探針|依集群展示狀態|可查看隔離節點，部分離線|ops|
|數據源|篩選 Doris 離線、結果庫，新增|分類正確、表單可達|找到 QA Ledger，可開表單。未註冊外部資產|sources、newsource|
|計算作業|新建作業|開啟 Flink 表單|可開啟，未啟動外部負載|jobs|
|實時特徵|知識庫、手動規則模板|可切換|顯示模板，未觸發回補|features|
|數據瀏覽|切換 HBase、Doris SQL|列庫或回報連線失敗|連線失敗 502 已呈現，未讀真庫|explorer|
|管理|角色矩陣搜尋發佈、變更記錄、集群註冊中心|顯示符合項目|可篩選及切換，未刪改集群|admin、clusters|
|調度|依賴拓撲、週期實例、執行節點|顯示任務與 Worker|可見依賴及心跳|dag、worker|
|巡檢到來源|QA Kafka → 作業 #1 → #5|只顯示目標，焦點可見|改前焦點落於 body 且寫入 qa_sink，改後焦點為 asset-name-5，僅一筆資產|arrive-before、arrive-after|
|切換分類|由 #5 切到 Doris 離線庫|保留真實搜尋，捨棄外部條件|未輸入時由 0 筆修正為 3 筆。曾手動輸入 qa_ 時恢復 1 筆。無結果清除僅移去搜尋，保留 Doris 分類及輸入焦點|switch-before、switch-fresh、switch-after、clear|
|返回|站內返回、重新進入再瀏覽器返回|焦點與篩選保留|兩種均聚焦 job-1，原組件與已關聯篩選保留|return、back-component|
|巡檢狀態|20 組件、12 作業、375 及 390 寬|時間、故障與綁定分開|9 異常 7 未知 4 正常，無耗時樣本時不留整欄空值。手機作業能分辨失敗與未知探測，頁面橫向溢出 0|status-before、status-after、small-before、small-after、ops-mobile|
|開發表單|以 #85 開新稿，檢視排程、重新整理|欄位提示及狀態範圍清楚|表達式順序和五欄相容說明、編碼例子及刷新頻率已顯示，375 寬無橫向溢出。未觸發排程|id-before、id-after、schedule-before、schedule-after、dev-phone-after|
|個別捨棄|#85 與 #89 分別填入手稿，關閉 #85|取消還原焦點、確認只移去 #85|原生確認阻礙複驗由獨立審查者回報。改後實測預設保留、Esc 回焦，375 寬確認後另一份 SELECT 3502 不變。合成 beforeunload 事件被阻止，未關閉使用者瀏覽器|confirm、discard-phone、retained|
|375×812 四語|同份 SQL 切換語言、主題，點關閉再 Esc|保留鍵獲焦、長名不溢出|簡中與英文亮色、日文與繁中暗色通過。四次均回到原按鈕，SELECT 3515 完整，確認框橫向溢出均 0|[簡中](r35-zh-CN.png)、[英文](r35-en.png)、[日文](r35-ja.png)、[繁中](r35-zh-TW.png)|
