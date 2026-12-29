# 驗收進度

基準 c3674b5，原交付保留。八輪依序記錄前後截圖、實測和限制。評分依序為視覺 15、架構 10、交互 15、效率 15、功能 10、一致性 10、響應式 5、效能 5、異常 5、工程 10。分數是設計檢視意見，不能取代實測。

每輪建置後核對 http://localhost:18080/ops 的擁有者、資產與 API。相容且無作業影響才重啟當輪版，核對新進程及實載 JS/CSS，異常回退。若須高風險遷移則保留原服務及記錄阻塞。此規則同樣適用追加輪次。


## 第 1 輪

七個模組審計見[檢視表](../../../docs/ux-review/README.md)。收斂操作列，手機底欄另占一列。1366 的編輯區 560×330 → 584×314，執行選單上移至 y=616，日誌進入首屏。390 的結果上緣 y=646。42/42、建置通過。初次切換因另一服務有閒置連線而回退 26868 → 123280，核對無寫入及心跳增量後復驗。舊庫保留。評分 10/7/10/10/9/6/4/3/3/9 = 71。抽屜焦點與多層裝飾未解，下輪處理。

[r1-before](../../../docs/ux-review/r1/r1-before.png) · [r1-after](../../../docs/ux-review/r1/r1-after.png) · [r1-mobile-before](../../../docs/ux-review/r1/r1-mobile-before.png) · [r1-mobile-after](../../../docs/ux-review/r1/r1-mobile-after.png) · [base-ops](../../../docs/ux-review/r1/base-ops.png) · [base-datasources](../../../docs/ux-review/r1/base-datasources.png) · [base-jobs](../../../docs/ux-review/r1/base-jobs.png) · [base-features](../../../docs/ux-review/r1/base-features.png) · [base-explorer](../../../docs/ux-review/r1/base-explorer.png) · [base-admin](../../../docs/ux-review/r1/base-admin.png)

18080 2026-12-29 22:51:56 +08:00 R1 123280 -> 126176 assets/index-DtWupfJN.js assets/index-DH6h1kVe.css gapMs=444 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 2 輪

日夜色階、表格、錯誤重試、載入回饋與可展開抽屜。歷史版本按 Escape 後焦點由 body 改為觸發按鈕，抽屜展開達 1366，SHA 可展開。42/42 及建置通過。12/7/11/10/9/8/4/3/4/9 = 77。任務搜尋與跨頁情境仍需補齊。

[r2-before](../../../docs/ux-review/r2/r2-before.png) · [r2-after](../../../docs/ux-review/r2/r2-after.png) · [r2-jobs-before](../../../docs/ux-review/r2/r2-jobs-before.png) · [r2-jobs-after](../../../docs/ux-review/r2/r2-jobs-after.png)

18080 2026-12-29 22:55:18 +08:00 R2 126176 -> 125228 assets/index-BPrXHB9I.js assets/index-Db2j9n65.css gapMs=1209 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 3 輪

Ctrl+K 以編碼尋找 daily_events，Enter 直達。鍵入未存文字後切至作業再返回，斷言原文保留。窄桌面預設圖示導覽，編輯寬度 788。隱藏期間停止定時刷新，環境世代替換清除緩衝。42/42、建置通過。12/9/12/12/9/8/4/3/4/9 = 82。手機低頻按鈕被裁，下一輪改選單。

[r3-before](../../../docs/ux-review/r3/r3-before.png) · [r3-after](../../../docs/ux-review/r3/r3-after.png) · [r3-return](../../../docs/ux-review/r3/r3-return.png)

18080 2026-12-29 22:57:31 +08:00 R3 125228 -> 121788 assets/index-CViHc7rg.js assets/index-_S9hHLVz.css gapMs=819 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 4 輪

工作台可拖曳或用方向鍵調整兩側欄和結果高度，按帳戶環境記憶。保留頁籤、草稿、版本比較與發佈入口，收合摘要，僅在試跑錯誤明示 line N 時提供行定位。手機低頻動作改為選單。
1366×768 實測 CodeMirror 初始 560×330（184800 px²），第 3 輪 788×314，本輪 820×351（287820，較初始 +55.7%）並可見執行歷史，專注 1276×501（639276，+245.9%）。390px 複查歷史版本完整，Enter 開選單、點版本及 Esc 返回通過。結果高度上調至 166、重載保持。前端 42/42、建置通過。
評估 13/9/14/14/9/9/5/4/4/9 = 90。長 SQL 行仍需橫捲，未覆蓋所有引擎錯誤格式及觸控真機。下一輪處理 DAG 放大與指標歧義。

[r4-before](../../../docs/ux-review/r4/r4-before.png) · [r4-after](../../../docs/ux-review/r4/r4-after.png) · [r4-focus](../../../docs/ux-review/r4/r4-focus.png) · [r4-mobile](../../../docs/ux-review/r4/r4-mobile.png)

18080 2026-12-29 23:02:02 +08:00 R4 121788 -> 95824 assets/index-DiVezBM9.js assets/index-CMk3l3l4.css gapMs=835 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 5 輪

概覽區分去重任務、正式實例與試跑補算，指標和失敗原因開快照，趨勢有時間和秒刻度並可開詳情。補算失敗篩選、進度條、日誌搜尋、心跳秒數。DAG 移除點陣，兩節點自動縮放 2→1，Enter 聚焦、上下游路徑、重排、刷新保留視角。複看修正時間刻度距離和焦點外框。
Edge 1366×768 單次操作，點拓撲至首個節點可見再兩幀 / Enter 至目標節點可見（ms）。真實兩節點 206/80，瀏覽器隔離二元樹 20 個 275/84、100 個 339/101、500 個 1092/532，大圖僅掛載視區 8 節點。四組縮小後手動刷新 transform 相同。兩筆真實試跑未計入。瀏覽器另以合成 2 任務 6 實例核對 4 成功、2 失敗和點原因只回 2 筆。合成資料不入平台或資料庫。42/42、建置通過。
評估 13/9/14/13/9/9/4/4/4/9 = 88。大圖仍有約半秒焦點延遲，數字不代表後端吞吐。下一輪處理原始代碼及治理。

[r5-before](../../../docs/ux-review/r5/r5-before.png) · [r5-after](../../../docs/ux-review/r5/r5-after.png) · [r5-overview-before](../../../docs/ux-review/r5/r5-overview-before.png) · [r5-overview-after](../../../docs/ux-review/r5/r5-overview-after.png) · [r5-trend](../../../docs/ux-review/r5/r5-trend.png) · [r5-500](../../../docs/ux-review/r5/r5-500.png)

18080 2026-12-29 23:06:37 +08:00 R5 95824 -> 124572 assets/index-D3jtzAOS.js assets/index-_ELROtr5.css gapMs=1458 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 6 輪

血緣以 Warehouse 和自動確認取代預設 UUID 與列舉，詳情保留識別碼。呈現候選衝突和跨週期消費影響。權限樹、矩陣、有效權限提供業務路徑及原代碼，固定首欄，支援敏感篩選、增撤警示、稽核搜尋。未改後端鑑權。
隔離瀏覽器對照同一任務及矩陣，搜尋「發佈」加敏感操作篩選由 144 至 1 項，環境授權與變更紀錄可開啟。1366 依次載入系統概覽、數據源、計算作業、實時特徵、數據瀏覽、平臺管理，頁面水平溢出皆 0，未對外部服務執行寫入。血緣元件測試補齊當前任務與來源參數後 42/42，建置通過。
評估 13/9/13/13/9/9/4/4/4/9 = 87。部分非調度資源保留英文，行動矩陣仍需捲動。下一輪處理失敗實例至修正與補算。

[r6-lineage-before](../../../docs/ux-review/r6/r6-lineage-before.png) · [r6-lineage-after](../../../docs/ux-review/r6/r6-lineage-after.png) · [r6-matrix-before](../../../docs/ux-review/r6/r6-matrix-before.png) · [r6-matrix-after](../../../docs/ux-review/r6/r6-matrix-after.png) · [r6-risk](../../../docs/ux-review/r6/r6-risk.png) · [r6-bind](../../../docs/ux-review/r6/r6-bind.png)

18080 2026-12-29 23:09:22 +08:00 R6 124572 -> 107160 assets/index-DzlKjSP_.js assets/index-QeDFmhwQ.css gapMs=1022 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 7 輪

隔離臨時 MySQL、mTLS Worker、Java API 及 Edge。日誌前置，從實例開草稿，保留頁籤。新增新版按日補算入口，依草稿時區預填、明示核對日期，保留逐步預覽和後端指紋。發現跳過也納入舊失敗數，改標未成功，另算可重跑數，載入不全不臆測。
1. 介面新增事件量監測、填四欄及 SQL、儲存試跑、成功、審核血緣、儲存及確認發佈 v1，14 項輸入/操作約 7.91 秒（含腳本等待）。
2. 瀏覽器 API 建立缺欄上游與下游，預覽並提交兩項。介面開 #3 日誌到可見編輯器，舊 Esc、工作台、找任務 3 步 148ms，新版 1 步 187ms。操作數下降，單筆自動化耗時無改善。改 SQL、核對、發佈 v2，返回仍為失敗列表。預填原業務日 12/20，勾下游預覽 2 筆，確認後 #5、#6 都 SUCCESS，舊紀錄保留。
3. 批次 #1 原始 1 FAILED、1 SKIPPED。介面重跑並確認 2 步 4.81 秒，批次 #3 僅產生 1 個原版 v1 嘗試 #8，正確重現缺欄失敗，未誤重跑跳過者。日誌僅有脫敏 SQL_EXECUTION_FAILED，沒有虛構行號。
4. 開生產任務、識別、展開影響，回到消費任務反查，6 步 2.59 秒。warehouse.events 影響每日彙總及事件量監測，反向可見清洗入庫。
5. 瀏覽器經隔離管理 API 建測試角色與綁定。先驗證缺少全域環境讀取會無可選環境，另賦 QA_NAV 環境檢視，限定 default 的 QA_STUDIO。核對兩個 scope 生效清單，再以獨立測試帳戶登入，切換 1 次至 qa_isolated 後任務 API 200→403，舊任務消失。含後端檢查、登入和切換約 7.05 秒。
42 前端、建置、Java Scheduler 4、Worker Bridge 2、Security RBAC 24 通過。評估 13/9/14/14/10/9/4/4/4/9 = 90。僅排障入口有前後同動作計時，其他流程為本次端到端觀測。下一輪修平板頂欄及空白導引。

[r7-before](../../../docs/ux-review/r7/r7-before.png) · [r7-after](../../../docs/ux-review/r7/r7-after.png) · [r7-options](../../../docs/ux-review/r7/r7-options.png) · [r7-preview](../../../docs/ux-review/r7/r7-preview.png) · [r7-resolved](../../../docs/ux-review/r7/r7-resolved.png) · [r7-retry](../../../docs/ux-review/r7/r7-retry.png) · [r7-impact](../../../docs/ux-review/r7/r7-impact.png) · [r7-create](../../../docs/ux-review/r7/r7-create.png) · [r7-scope](../../../docs/ux-review/r7/r7-scope.png) · [r7-granted](../../../docs/ux-review/r7/r7-granted.png) · [r7-denied](../../../docs/ux-review/r7/r7-denied.png)

18080 2026-12-29 23:13:29 +08:00 R7 107160 -> 120592 assets/index-cnBGoQQV.js assets/index-QeDFmhwQ.css gapMs=1067 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 8 輪

新使用者複查空工作區，移除重複提示與無作用的面板控制，提供鍵盤搜尋及建立入口。授權預覽提醒缺環境清單檢視權。設計複審修平板標題、手機頂欄壓縮、實例狀態逐字折行、底欄覆蓋矩陣及 DAG 可讀性。新增循環排除、跨週期影響與 500 節點單層聚焦測試，前端 44/44，建置通過。
獨立 Edge 對真實隔離後端。1920×1080、1440×900、1366×768、1280×720、768×1024、390×844 × 繁簡英日 × 日夜共 48 組切換，核對語言、主題、編輯器、頁面寬度、操作列與頁首邊界，0 失敗。手機六個其他模組主內容及頁面水平溢出 0，主內容滾動容器下緣與導航上緣相差 0。長 SQL、Enter/Escape、模擬 1.2 秒延遲後 503、重試保稿、取消切換保稿、確認切換及返回不帶舊內容均通過。
大圖搜尋沿用位置，隔離瀏覽器合成 2/20/100/500 節點首繪 198/278/196/612 ms，搜尋 46/51/25/62 ms，刷新視角一致。操作時間單次觀測，沒有 8 小時連續負載數據。評估 14/9/14/14/10/9/5/5/4/10 = 94。複查消費影響時看見未識別表及屬性仍有原始代碼，追加一輪。

[r8-empty-before](../../../docs/ux-review/r8/r8-empty-before.png) · [r8-empty-after](../../../docs/ux-review/r8/r8-empty-after.png) · [r8-tablet-before](../../../docs/ux-review/r8/r8-tablet-before.png) · [r8-tablet-after](../../../docs/ux-review/r8/r8-tablet-after.png) · [r8-wide-before](../../../docs/ux-review/r8/r8-wide-before.png) · [r8-wide-after](../../../docs/ux-review/r8/r8-wide-after.png) · [r8-en-before](../../../docs/ux-review/r8/r8-en-before.png) · [r8-en-after](../../../docs/ux-review/r8/r8-en-after.png) · [r8-390](../../../docs/ux-review/r8/r8-390.png) · [r8-1280](../../../docs/ux-review/r8/r8-1280.png) · [r8-1440](../../../docs/ux-review/r8/r8-1440.png) · [r8-1920](../../../docs/ux-review/r8/r8-1920.png) · [r8-mobileops](../../../docs/ux-review/r8/r8-mobileops.png) · [r8-mobileops-after](../../../docs/ux-review/r8/r8-mobileops-after.png) · [r8-phonegraph](../../../docs/ux-review/r8/r8-phonegraph.png) · [r8-phonegraph-after](../../../docs/ux-review/r8/r8-phonegraph-after.png) · [r8-mobilematrix](../../../docs/ux-review/r8/r8-mobilematrix.png) · [r8-mobilematrix-after](../../../docs/ux-review/r8/r8-mobilematrix-after.png) · [r8-delay](../../../docs/ux-review/r8/r8-delay.png) · [r8-error](../../../docs/ux-review/r8/r8-error.png) · [r8-clean](../../../docs/ux-review/r8/r8-clean.png) · [r8-500](../../../docs/ux-review/r8/r8-500.png)

18080 2026-12-29 23:21:00 +08:00 R8 120592 -> 124696 assets/index-CQ-SnF1V.js assets/index-DXUvbepV.css gapMs=1002 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 9 輪

追加檢視解決未識別來源、候選表、水位、屬性選單、決策標籤的內部代碼問題。對齊 Java 四段 UTF-8 長度格式，解析失敗保留原文，僅改呈現。草稿對照顯示歷史和當前腳本、設定差異、增撤依賴以及有變動的參數名。
Edge 同一生產任務抽屜三處顯示 warehouse.events，預設無 UUID，仍能展開座標及兩個消費者。切到月度任務比較 v1 腳本，另一個任務僅調整逾時 60 → 150，版本比較正確辨識且 Esc 後未存設定仍為 150。補多語位元組、錯誤座標及純設定差異測試。前端 46/46，建置通過，最終版本重跑 48 組工作台檢查皆通過。已停止臨時測試服務。
桌面 18080 以獨立未登入 Edge 實開 /ops，確認登入介面、載入入口與 36 個 JS/CSS 對本輪 dist 位元組完全相同。桌面不匯入測試身份，需登入的讀寫驗收均在隔離服務完成。
評估 14/10/14/14/10/10/5/5/4/9 = 95。此為設計檢視目標，未替代使用者驗收。保留單機瀏覽器效能樣本、長表格需局部捲動、脫敏錯誤未必有行號、未做真機與長班連續負載等限制。後續須在授權叢集補足原排程變更 9.4 的外部整合驗收。

[r9-lineage-before](../../../docs/ux-review/r9/r9-lineage-before.png) · [r9-lineage-after](../../../docs/ux-review/r9/r9-lineage-after.png) · [r9-properties-before](../../../docs/ux-review/r9/r9-properties-before.png) · [r9-properties-after](../../../docs/ux-review/r9/r9-properties-after.png) · [r9-version-before](../../../docs/ux-review/r9/r9-version-before.png) · [r9-version-after](../../../docs/ux-review/r9/r9-version-after.png) · [r9-config](../../../docs/ux-review/r9/r9-config.png)

18080 2026-12-29 23:24:15 +08:00 R9 124696 -> 34544 assets/index-BcPCeyOc.js assets/index-BQK57H8p.css gapMs=1072 /ops JS CSS hashes health csrf auth rbac jobs OK
