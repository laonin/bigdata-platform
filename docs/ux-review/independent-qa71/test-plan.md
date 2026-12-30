# QA71 操作前清單

基線 `57c2319`。依 [QA64](../independent-qa64/test-plan.md) 的分層取證與 [OpenSpec 2.1、3.1、4.1–4.3](../../../openspec/changes/track-platform-quality-acceptance/tasks.md) 選取下列子集。此表是設計，執行結果另列。資料開發僅取即時整合分頁，平台管理分權限與叢集兩條路徑。排除編輯器、AI、真實排程、實體探測與原站。

|編號／頁面|擬操作與驗收|靜態依據（platform-ui）|
|---|---|---|
|O 概覽 /ops|載入時不誤報零，依未知篩選，展開實例，失敗可重讀|tests/ops-overview.browser.mjs、ClusterOpsPage|
|D 資料源 /datasources|篩選無匹配後清除、開詳情，切同名異環境，無編輯權不可新增|DatasourcesPage、App、tests/access.test.mjs|
|J 計算作業 /jobs|讀取失敗再讀、開啟建立與取消，確認無提交|ComputeJobsPage、tests/create-job.browser.mjs|
|I 即時整合 /offline-tasks?view=integration|來源及輸出配對、保存、切換及還原，無效配置禁送|tests/integration.browser.mjs、stream-library.browser.mjs|
|E 資料瀏覽 /explorer|叢集清單失敗→重讀→空→恢復，切換頁籤，不送查詢|tests/explorer.browser.mjs、hbase-workspace.browser.mjs|
|A 平台權限 /admin|角色讀取失敗與恢復、唯讀操作範圍、切環境|access/AccessPanel、tests/access.test.mjs|
|C 叢集管理 /admin|讀取失敗重整、開詳情返回、無管理權不可驗證|ClusterRegistry、tests/cluster-registration.browser.mjs|

桌面 1366×768、手機視窗 375×812，繁中。依專案 integration.browser.mjs 全攔截，僅合成資料與前端事件，檢查 API 路徑、環境、重送、溢出及終態。讀取錯誤時不得把未知當成零或沿用舊內容。阻斷／誤導需記重現、期望、實際、盲點。P0 資料安全或錯寫、P1 核心中斷或診斷失真、P2 可繼續但易誤判。沒有後端或實機證據的項目維持待驗。
