# 第 62 輪操作矩陣

隔離服務，獨立 Edge，1366×768。證據為本目錄 r62- 加末欄檔名的 PNG。外部集群未部署正式作業，沒有向 18080 寫測試資料。

|頁面與功能|操作|預期|實測與未驗原因|證據|
|---|---|---|---|---|
|概覽|展開運維探針|依集群展示狀態|四個合成元件均為未知，探針清單可展開|ops|
|數據源|篩選 Doris 離線、結果庫，新增|分類正確、表單可達|找到 QA Ledger，可開表單。未註冊外部資產|sources、newsource|
|計算作業|新建作業|開啟 Flink 表單|可開啟，未啟動外部負載|jobs|
|實時特徵|知識庫、手動規則模板|可切換|顯示模板，未觸發回補|features|
|數據瀏覽|切換 HBase、Doris SQL|列庫或回報連線失敗|連線失敗 502 已呈現，未讀真庫|explorer|
|管理|角色矩陣搜尋發佈、變更記錄、集群註冊中心|顯示符合項目|可篩選及切換，未刪改集群|admin、clusters|
|調度|依賴拓撲、週期實例、執行節點|空目錄可辨，分別呈現本機調度及平台回報|未建排程。執行節點顯示本機調度未啟用且平台尚無記錄，未觸發派發|dag、worker|
|特徵 → 更新作業|#92、fx_multi、usd_rate、#5，延遲清單讀取，連按 Enter|不失焦、不重複請求、不搶焦點|基準兩種尺寸焦點落 BODY。新版每次只一個 GET，完成時有狀態文字，停在按鈕或使用者移入的欄位|update-before、update-desktop-before、update-phone、update-wide|
|特徵 → 作業 → 歷史返回再前進|編輯名稱、繼續新建、取消、Esc、再次取消、Tab、Enter|預設保留，明確捨棄後仍可返回|基準返回鍵 0 個，關閉和繼續編輯同名。新版三個名稱不同，捨棄後聚焦新建，#92 / #5 不再帶入空白新建，返回聚焦準備作業入口，usd_rate 保留。Edge 基準未重現 Chrome 捨棄後失焦|dialog-before、dialog-phone、discard-before、discard-phone、discard-desktop-before、discard-wide|
|邊界與回歸|資產版本變動、撤權再授權、空環境切回、一般作業入口|不復活舊選項或返回來源|`return-focus.browser.mjs` 的 `scope` 函式斷言通過，撤權再授權及切換環境後，作業暫存與返回入口均已清除。權限及環境為瀏覽器受控資料，未更改服務設定。R60 四組瀏覽器腳本通過，包含失效資產、晚到回應與模擬送出後清除|regression-changed-assets、regression-no-launch|
|StarRocks 預檢|攔截合成已存 SQL 的動作，回應 403 和專用代碼|保留輸入與鍵盤位置，顯示受信任來源指引|五組均保留 SELECT 62 AS retained_sql 與試跑鍵焦點，畫面不含測試驅動字串，所有寫入均在瀏覽器攔截|identity-phone、identity-wide、identity-ja、identity-cn、identity-desktop|
|主站唯讀|重啟後 Edge 登入並訪問七模組|原權限與業務狀態不變|概覽組件、#85 詳情、新建作業取消、手動模板、角色矩陣、執行節點、Doris 和 HBase SQL 均可操作。除登入登出僅 GET，主站未截圖，部署紀錄見 [progress.md](../../../openspec/changes/unify-data-development-workspace/progress.md)||

## 版本和測試範圍

- 2026-12-30 18:22:27 +08:00 單次更新。PID 125816 → 74168。主站與 QA JAR 的 SHA-256 均為 `EDA0273251A404ED55CAF2E9C9F45AF7CBC7C5257948584A1ACC0CF6A6495BA1`，已比較 BOOT-INF 內 OfflineWorkerConfiguration.class 與編譯輸出。36 份 JS/CSS 逐檔相符，健康 UP，V6，#13 / #14 RUNNING 且有新心跳。未更新正式 Worker。
- npm test 104/104，TypeScript + Vite 完成。Maven 離線 reactor package 指定 97/97，FeatureIsolationIntegrationTest 81、ComputeJobCreateOnlyTest 6、TaskServiceTest 4、OfflineWorkerRejectionTest 4、OfflineWorkerBridgeTest 2，非全專案測試。拒絕映射單測涵蓋缺憑證、其他操作、引擎、狀態與代碼、非物件、重複欄位和尾隨資料。橋接通道測試與專用回應分類單測分開。實體 StarRocks 由獨立實驗覆核，不計作本輪開發站通過。
- 以獨立 Edge 已登入隔離站的 Page 依次執行 `platform-ui/tests/return-focus.browser.mjs` 的 flow、scope、identity（第二參數是接收證據名稱的截圖函式）。執行 `activation.browser.mjs` 的 handoff、activation、history、late 回歸。動作請求一律模擬或拒絕。截圖後綴 phone 和 wide 為深色繁中 375×812、1366×768，desktop 為亮色英文 1366，ja 為亮色日文 375，cn 為深色簡中 1366。基準 desktop-before 為深色繁中。第一次加測桌面時預設安全焦點攔下過早送出的 Enter，測試改為等候「繼續編輯」取得焦點，Tab 到「捨棄」並確認焦點後才按 Enter。
- `run_ui_only_fixture.py` 搭配 `ui_only_mysql.py`，每次新建回環 MySQL 與臨時 TLS，應用僅能存取合成元資料，Worker 位址為保留且不監聽的回環通訊端，排程關閉。R61 基準完整啟停退出 0。56472 和 52395 已關閉後才建立新站。基準啟動與關閉時，warehouse.events、作業、提交嘗試、離線實例及正式特徵五個計數均為零，TLS 和登入說明已隨之回收。另用模擬游標逐一將各計數設為 1，5/5 皆觸發拒絕。
- `test_offline_mysql.DedicatedMySQLTest.test_probe_execute_and_reject_drift` 原測試未改，使用另一個全新一次性 MySQL 執行 10.615 秒，退出 0，驗證一筆合成寫入、相同 ID 去重及來源漂移拒絕。這條測試與純 UI 模式互相獨立。
- R62 複驗站與資料庫僅綁定 127.0.0.1。開發驗收沒有啟動外部作業、真實試跑、發佈或回補。

## 獨立複驗與回收

- 審查方以 Chrome 在兩種尺寸核對七模組與手動規則捨棄後返回。從 #85 開發 SQL，識別血緣並採用目標 `bdp_demo.daily_orders`，編碼及名稱均已帶入，未儲存或執行。兩站 36 份靜態檔與 JAR 一致。
- 審查方另在 WSL 隔離環境以 StarRocks 4.1.2 唯讀帳戶讀取兩列。Java Gateway 經 mTLS Worker 的兩次探測均保留 403 並取得 `CLUSTER_IDENTITY_UNAVAILABLE`，發佈、實例、嘗試及 Worker 紀錄均為 0。這證實拒絕診斷，正向身分驗證仍缺，9.4 開放。Doris 4.2.0 的四個 CRON、五筆派發 ID 核對一致，部分寫入後未自動重試。
- 2026-12-30 18:30（台北）回收後覆核。停機前核實 Java 111380 與 MySQL 56436 同屬本批啟動器，再交由原啟動器結束，退出碼 0。啟動及關閉時各查一次，`warehouse.events`、`bdp_compute_job`、`bdp_job_submission_attempt`、`bdp_offline_task_instance`、`bdp_feature_meta` 均為 0。
- 56472 / 50653 無監聽，兩個服務及啟動器程序皆已退出。臨時庫、合成身分、TLS、登入說明與控制訊號已回收。保留建置與驗收證據。主站未再重啟，18080 仍為 PID 74168，V6、健康 UP、36 份 JS/CSS 與 R62 JAR 相符。#13、#14 均為 RUNNING，心跳更新至 10:29:56 UTC。
