# QA71 獨立驗收｜概覽的較舊正常回應會消除新異常

**暫緩概覽狀態正確性放行。** 同環境重疊讀取會把已顯示的異常從 1 改成 0。沒有證據顯示服務真的恢復。兩種視窗均重現。另有讀取失敗、載入中及權限提示問題。

基線 `57c2319d38c22dd03599c4037b21bc41d28c7e8a`，獨立 detached 工作樹。先製作[覆蓋清單](test-plan.md)，再執行 [Playwright 測試](qa71.mjs)。[原始紀錄](evidence/report.json) 含時間、前端主 JS/CSS SHA-256、環境、API 次序、回應及畫面讀值。以下時間取自測試機，開始於 2026-12-30 23:07:28 台北時間。健康樣本另用固定合成時間。

## 實際操作

Chrome 159.0.8154.113，繁中，桌面 1366×768 亮色，手機模擬 375×812 暗色、觸控能力開啟。每組一個全新離線瀏覽器情境。真實前端按鍵、點擊、篩選、對話框與瀏覽器本機儲存。API、登入、權限、健康樣本、作業與資產全部合成。每列在兩種尺寸均完成一次 503 及後續成功重讀。**14 條流程完成，4 個模組有發現**。64 個觀察點頁面水平溢出皆為 0。42 張 PNG。248 次合成 API GET，其中 14 次 503，無非 GET、未定義路由或 pageerror 紀錄。

|模組|操作及讀回|判定與代表證據|
|---|---|---|
|O 概覽|控制初讀停在載入中，失敗後重試得到 3 項。以 Enter 篩選未知並展開 Kafka，剩 1 列，關聯作業 #9 與資產 #71、#72。關閉自動更新後連續兩次手動同步。|P1、P2。[未知篩選](evidence/O-1366-unknown.png) · [較新](evidence/O-375-newer.png) · [晚到](evidence/O-375-late.png)|
|D 資料源|503 → 重試空清單 → 頂部重新整理得到 3 筆。搜尋不存在的詞得 0/3，清除後展開 #71。切 qa_b 後同名 in_71 換成 #171，舊列消失、詳情收合。|P2。未見沿用舊選取。[錯誤](evidence/D-1366-503.png) · [切換後](evidence/D-375-b.png)|
|J 計算作業|載入 → 503 → 重試得到空清單 → 重新整理得到 1 筆。展開 #9 見 QA_STOP、來源 #71 與輸出 #73。Esc 收起，開新建後取消，仍為 1/1，無提交。|P2。[載入](evidence/J-375-loading.png) · [錯誤](evidence/J-375-503.png) · [詳情](evidence/J-1366-inspect.png) · [取消後](evidence/J-375-cancel.png)|
|I 即時整合|未選時不能保存或部署。配 #71 → #73、勾 channel，存 pair71 r1。改選 #72 後映射清空，重開按 Esc 保留 #72，再確認還原 #71。刷新遇 503 時禁止保存與準備，重讀保留映射，開作業抽屜核對僅兩端預選。|指定檢查符合。[還原](evidence/I-1366-restored.png) · [禁止部署](evidence/I-375-503.png) · [帶入](evidence/I-1366-handoff.png)|
|E 資料瀏覽|清單 503 暫停查詢。重試空清單後切 Doris，無管理與 HBase 入口。重讀得 d71，換成只有 d72 的清單時原選項停用，沒有讀 d72，重試恢復 d71。|指定檢查符合。[空](evidence/E-1366-empty.png) · [原目標缺席](evidence/E-375-missing.png)|
|A 平台權限|政策 503 後重讀，開 QA_READ 唯讀樹，已呈現勾選框停用、無儲存。Esc 後矩陣搜尋 jobs:job:view 得 1，清除回 3。切 qa_b 移除權限，無 RBAC 頁籤、舊面板或該環境的 /rbac 請求。|指定檢查符合。[唯讀](evidence/A-1366-read-only.png) · [手機矩陣](evidence/A-375-matrix.png)|
|C 叢集管理|503 後重新整理，開 Flink #13，展開直接引用 #9 核對 qa_09。無新增與驗證按鈕。Esc 返回焦點落在 registry-row-13。|P2。[錯誤](evidence/C-375-503.png) · [引用](evidence/C-1366-detail.png)|

## 可重現問題與驗收條件

### P1　O-stale　正常舊樣本覆蓋離線新樣本

1. 在 qa_a 的概覽關掉自動更新。按 Ctrl+K，搜尋 sync 並點同步，暫扣該次 GET /api/v1/ops/components，stream71 樣本是 08:01 UP。
2. 再用同一指令同步，立即回 08:02 DOWN，另兩項 UP。確認畫面顯示離線，已確認異常 1。
3. 放行第一次回應。預期維持 08:02 離線及 1 項異常。實際顯示 08:01 正常，已確認異常 0、正常 3。[桌面新回應](evidence/O-1366-newer.png) · [舊回應覆寫](evidence/O-1366-late.png)。

|紀錄|第一次請求／準備回覆 ms|第二次請求／準備回覆 ms|畫面結果|
|---|---:|---:|---|
|O-1366|1553 / 2642|2025 / 2029|離線 → 正常|
|O-375|1403 / 1638|1538 / 1538|離線 → 正常|

以各情境開始為零點，reply 為準備交付合成回應的記時，不代表伺服器延遲。前端 [App.tsx L483–507](../../../platform-ui/src/App.tsx#L483) 的 refreshOps 檢查環境世代，同一環境沒有比對請求先後。相鄰叢集與作業讀取有序號。建議保護資料、讀取時間、錯誤與 loading 的最後一次更新，補晚到成功和晚到錯誤兩種回歸。現場若懷疑狀態倒退，可待在途更新結束後單次重讀，核對最近探測時間。未量測真實環境發生率。

### P2　讀取未完成或失敗卻顯示確定計數

- **J-loading-zero、J-false-empty**。扣住 /jobs 時有骨架及 0/0。回 503 後同時顯示載入失敗、沒有已納管作業、啟動常駐引擎的引導。[成功空清單](evidence/J-375-empty.png)重用同一段。預期初讀未知顯示破折號，僅成功空清單提供新建引導。[ComputeJobsPage L299–341](../../../platform-ui/src/pages/ComputeJobsPage.tsx#L299)
- **D-false-empty、D-no-create**。無新增權的帳號首讀 /datasources 回 503，總數雖為破折號，仍顯示查無資產及點擊新增的提示。重試 [200 空陣列](evidence/D-375-empty.png)後仍建議新增，頁面沒有此按鈕。預期讀取失敗只給重試，空清單依能力提示聯絡管理員或新增。[DatasourcesPage L765–777](../../../platform-ui/src/pages/DatasourcesPage.tsx#L765)
- **O-false-zero、O-probe-message、C-false-zero**。概覽首次 GET 失敗後四個破折號全變 0，橫幅說控制面讀取失敗，通知卻說「組件健康探測失敗」。沒有主動探測請求。[概覽 503](evidence/O-375-503.png)／[ClusterOpsPage L268–274](../../../platform-ui/src/pages/ClusterOpsPage.tsx#L268)。叢集清單首次失敗時頁籤顯示 0，重讀成功後為 3。[叢集 503](evidence/C-1366-503.png)／[AdminPage L598–603](../../../platform-ui/src/pages/AdminPage.tsx#L598)。預期顯示未知並準確標記讀取失敗。這些失敗都有可用重試入口。

## 靜態審閱與盲點

- 參考 [QA64](../independent-qa64/test-plan.md)、[OpenSpec 品質驗收](../../../openspec/changes/track-platform-quality-acceptance/tasks.md) 及[操作清單](test-plan.md)列出的測試。沿用 [integration.browser.mjs](../../../platform-ui/tests/integration.browser.mjs) 的全路由攔截做法。上述平台既有測試只作閱讀對照，沒有執行整套測試或 tsc。
- [ops-overview.browser.mjs](../../../platform-ui/tests/ops-overview.browser.mjs) 有作業清單 503、關聯返回與樣本資訊，缺少本次同環境雙讀倒序。現有 [create-job.browser.mjs](../../../platform-ui/tests/create-job.browser.mjs#L173) 斷言 createOnly，而[請求建構](../../../platform-ui/src/utils/jobContracts.ts#L50)亦設為 true。空清單的「啟動常駐計算引擎」可能被理解為新建就會啟動。本次只開啟與取消，沒有提交，無法從此確認後端實際行為。
- 僅確認已述前端權限及資料切換，無後端拒絕、寫入持久性、審計、實體連線、跨帳戶、雙人衝突或真實工作負載證據。未操作 SQL 編輯器、AI、Worker 與排程。手機使用模擬視窗和鍵鼠事件，未驗證實機、軟鍵盤或所有遮擋。跨環境集中於 D、A，沒有對每一模組窮舉五種狀態。
- 開發測試時有一次 I 桌面首屏等待超過 6 秒。最終等待上限改為 20 秒。手機 A 改查可見卡片，E 讀取原生 option.disabled。只統計完整執行，不能據此宣稱效能達標。OpenSpec 2.1、3.1、4.1 僅部分相關，未代簽 4.2 評分或 4.3／9.4 授權實測。

## 本機複跑

在此工作樹根目錄用 Windows PowerShell 執行。需要 PowerShell 7、Node 24（實測 v24.21.0）、本機 Chrome、npm 離線依賴快取及 npm _npx 目錄內 Playwright 1.51.1。無需登入或設定連線。

```powershell
$q = 'docs/ux-review/independent-qa71'
node "$q/verify.mjs"
pwsh -NoProfile -File "$q/run.ps1"
$LASTEXITCODE
```

1. [verify.mjs](verify.mjs) 單獨執行會檢查原始紀錄、倒序樣本、503 後的成功讀取、截圖檔名及 PNG 尺寸。它驗證證據完整性，不代表產品通過。
2. [run.ps1](run.ps1) 以兩個邏輯處理器的親和遮罩 3、低於正常優先序執行，單一無頭 Chrome 依序跑各情境。只在本目錄的 .local/ui 複製建置用原始碼與清單，使用空 npm 設定、npm ci --offline --ignore-scripts、Vite production build。首次建置轉換 1916 個模組。已有該隔離建置時重用，核對 Git 的 platform-ui 樹版本。請以乾淨的指定版本複跑。
3. 瀏覽器為 offline，禁止 Service Worker。127.0.0.1:49471 僅作虛擬來源，文件、資產與 API 全部由 Playwright 回填，未開監聽埠。未列入的路由或非 GET 請求一律攔阻並記錯。未啟動開發代理、預覽服務或常駐排程。每條結束關閉情境，全部結束關閉瀏覽器。
4. 複跑資料在 `.local/replay/report.json` 及同層 PNG，與提交的 evidence 分開。回傳 2 代表跑完且有產品發現，1 代表執行或驗證未完成，0 才是執行完成且沒有檢出的產品問題。本輪 [第二次執行摘要](evidence/replay-summary.json)與原始執行的主資產摘要、各流程問題標記一致。複跑實測回傳 2。兩次各 248 次攔截，頁面背景重讀可能使次數變動。本輪提交前移除自建 .local，保留證據。
