# 第 58 輪操作矩陣

隔離服務，獨立 Edge，1366×768。證據為本目錄 r58- 加末欄檔名的 PNG。外部集群未部署正式作業，沒有向 18080 寫測試資料。

|頁面與功能|操作|預期|實測與未驗原因|證據|
|---|---|---|---|---|
|概覽|展開運維探針|依集群展示狀態|四個合成元件均為未知，探針清單可展開|ops|
|數據源|篩選 Doris 離線、結果庫，新增|分類正確、表單可達|找到 QA Ledger，可開表單。未註冊外部資產|sources、newsource|
|計算作業|新建作業|開啟 Flink 表單|可開啟，未啟動外部負載|jobs|
|實時特徵|知識庫、手動規則模板|可切換|顯示模板，未觸發回補|features|
|數據瀏覽|切換 HBase、Doris SQL|列庫或回報連線失敗|連線失敗 502 已呈現，未讀真庫|explorer|
|管理|角色矩陣搜尋發佈、變更記錄、集群註冊中心|顯示符合項目|可篩選及切換，未刪改集群|admin、clusters|
|調度|依賴拓撲、週期實例、執行節點|空目錄可辨，分別呈現本機調度及平台回報|未建排程。執行節點顯示本機調度未啟用且平台尚無記錄，未觸發派發|dag、worker|
|桌面主導覽，繁中暗色 1366×768|展開側欄、建立空白頁籤、檢查產品名稱及編輯區|保留可用面積|舊產品名稱需要 135px，原可見 99px。新版 BDP 與完整本地化名稱分行、名稱可用 149px。編輯器前後均為 552×462，沒有儲存空白頁籤|desktop-before、desktop-after|
|桌面主導覽，英文亮色 1280×720|Segoe UI、Consolas，收放並重載|識別完整產品與管理入口|原標題 180px 僅能顯示 99px。改版完整顯示 Unified Data Platform，管理入口可換行。編輯區前後均 466×414|en-before、en-after|
|日文暗色及簡中亮色|Noto Sans JP 1366、微軟雅黑 1280，Enter 收合、重載、Space 展開|收放焦點不變、偏好生效|四語均通過 216→64→重載 64→216，檢查產品可存取名稱、七入口標籤，寬度均無溢出|ja-after、zh-CN-after|
|真實隔離站，概覽及節點|由開發切至調度，再用鍵盤開啟執行節點|共用狀態、無空表|API 回傳 enabled=false、workers=[]。分別說明本機設定及平台記錄，引導核對設定、服務、連線與重新整理|overview-before、overview-after、nodes-before、nodes-after|
|真實隔離站，375×812|四語切入節點並縮窄|不擠壓導覽及操作|側欄隱藏，調度頁的更新週期與具名重新整理按鈕獨立一列，頁面與內容無橫向溢出|mobile-before、mobile-after、mobile-en-after、mobile-zh-CN-after、mobile-ja-after|
|受控，延遲和停用|只延遲 workers，單獨回傳 runtime|保留設定並顯示載入|回應前沒有節點列。收到 5 筆後即使停用仍保留回報，兩個視圖都可見|loading、mixed|
|受控，時間及容量|固定時鐘 2026-12-30T08:20:00Z，前後移動 1 毫秒|精確區分界線|60,000 毫秒仍屬近期，60,001 毫秒為舊，超前 5,000 毫秒仍屬容差，5,001 毫秒顯示超前。時間不明及未知容量不補數字，可區分上限 0 與 3|mixed、mixed-phone|
|受控，手機長識別碼|展開說明並收合、捲到長識別碼與最後一列|無截斷或底欄遮擋|375 寬可以看到 end-9831 尾碼及完整時間，100 筆最後一筆可捲到導覽上方|long、runtime-error|
|受控，讀取失敗與恢復|workers 503 → Enter 刷新 → 成功空清單，再改 runtime 503|各端獨立處理|清除舊列，啟用設定仍可讀。恢復時顯示啟用且無記錄。反向失敗保留 100 筆，不誤判為停用|error、empty-on、runtime-error|
|受控，舊輪詢晚到|延遲背景輪詢、關自動更新、手動刷新，最後釋放舊回應|手動結果保持|最終只有 latest，無 outdated|workers.browser.mjs 的 pollRace 斷言|

## 驗收範圍

- 瀏覽器腳本位於 [sidebar.browser.mjs](../../../platform-ui/tests/sidebar.browser.mjs) 與 [workers.browser.mjs](../../../platform-ui/tests/workers.browser.mjs)。在隔離站已登入的獨立 Edge 環境各自執行 sidebarCheck、workerChecks 及 pollRace，截圖函式接收不含副檔名的檔名。未保存帳密或工作階段。
- 真實空態取自 56472，未向資料庫注入心跳。受控案例僅在該 Edge 頁面替換 runtime 和 workers 讀取回應，不證明實際叢集存活、容量或派發成功。RunStore.workers 依心跳降冪讀取平台最多 100 筆，非單一環境的全量節點。時效相對瀏覽器時鐘，未變更後端健康策略。
- 本輪僅前端。npm test 通過 86 項，TypeScript 及 Vite 建置成功。未修改或重建後端，也未啟動排程、執行任務或測試正式資料。
- 18080 於 17:10:52 由 PID 8452 切至 122020，38 份 JS/CSS 全部比對成功，入口 index-laU_B_6z.js、index-CgYsM00S.css，健康 UP。V6 身分與 #85、#89 來源核對正確，#5 排除，#13、#14 心跳於 17:11:08 皆更新。兩站均以 Edge 操作七模組，主站僅作唯讀檢查，截圖均來自隔離站。
