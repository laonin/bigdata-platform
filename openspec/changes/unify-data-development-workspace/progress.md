# 數據開發迭代

接續 [第 1–9 輪](../enterprise-data-platform-ux-redesign/progress.md) 與提交 c05f7fb。每輪先隔離測試再交接 18080，同一 V6 副本，保留 V4，雙心跳、資產及授權檢查成功才完成。


## 第 10 輪

開發來源由後端按環境、權限和用途投影。#85、#89 可選與保存，#5 排除，#90 不可選；Worker 未配置時試跑和發佈各被拒。空補算入口已收起。後端 34 項、前端 46 項測試和建置通過。真實 Doris 實體叢集 ID 已核對，另建隔離庫執行 INSERT SELECT，SUM=7，已清理。Doris 缺專用映射與 TLS，未用 Worker 執行。獨立 Edge 核對 36 份 JS/CSS，兩個既有心跳正常。按 10 項順序自評 12/8/12/12/8/8/4/4/4/9，81 分。扣分集中於欄位錯誤遠離表單、命名重複、混合可用性提示、無真實集成叢集及本輪手機效能覆蓋不足。下輪處理命名與鍵盤導正。

[七模組實測、範圍與限制](../../../docs/ux-review/r10/matrix.md)

[r10-dag](../../../docs/ux-review/r10/r10-dag.png) · [r10-worker](../../../docs/ux-review/r10/r10-worker.png) · [r10-ops](../../../docs/ux-review/r10/r10-ops.png) · [r10-sources](../../../docs/ux-review/r10/r10-sources.png) · [r10-newsource](../../../docs/ux-review/r10/r10-newsource.png) · [r10-jobs](../../../docs/ux-review/r10/r10-jobs.png) · [r10-features](../../../docs/ux-review/r10/r10-features.png) · [r10-explorer](../../../docs/ux-review/r10/r10-explorer.png) · [r10-admin](../../../docs/ux-review/r10/r10-admin.png) · [r10-clusters](../../../docs/ux-review/r10/r10-clusters.png) · [r10-source-before](../../../docs/ux-review/r10/r10-source-before.png) · [r10-source-85](../../../docs/ux-review/r10/r10-source-85.png) · [r10-source-89](../../../docs/ux-review/r10/r10-source-89.png) · [r10-review-85](../../../docs/ux-review/r10/r10-review-85.png) · [r10-review-89](../../../docs/ux-review/r10/r10-review-89.png) · [r10-empty-before](../../../docs/ux-review/r10/r10-empty-before.png) · [r10-empty-after](../../../docs/ux-review/r10/r10-empty-after.png) · [r10-scope](../../../docs/ux-review/r10/r10-scope.png) · [r10-granted](../../../docs/ux-review/r10/r10-granted.png) · [r10-denied](../../../docs/ux-review/r10/r10-denied.png)

18080 2026-12-30 00:13:04 +08:00 R10 34544 -> 124412 assets/index-BZoNdxUs.js assets/index-BQK57H8p.css jar=A447030BC585F333943ADAFC3D2A817E6212121DF81867F263043D0FC93E479F catalog=85,89 gapMs=818 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 11 輪

編輯器「用寫入表命名」由 AST 提供選項，只填空欄。新草稿依序編號，儲存後前後端固定編碼。折疊面板按 Ctrl+S 定位首項，修復即移除錯誤。實測 CTE、INSERT OVERWRITE、反引號及分區命中 result、daily，字串內寫入及純讀無建議。前端 47、後端 60 全過並建置。36 份資產核對和兩心跳正常。自評 13/9/14/13/9/9/4/4/4/9，88 分。手機來源提示仍重複、不明確區分外部表，作業尚預選全部目標，未驗證真實 Flink 啟動，下輪先處理入口及預選。

[七模組實測、範圍與限制](../../../docs/ux-review/r11/matrix.md)

[r11-dag](../../../docs/ux-review/r11/r11-dag.png) · [r11-worker](../../../docs/ux-review/r11/r11-worker.png) · [r11-ops](../../../docs/ux-review/r11/r11-ops.png) · [r11-sources](../../../docs/ux-review/r11/r11-sources.png) · [r11-newsource](../../../docs/ux-review/r11/r11-newsource.png) · [r11-jobs](../../../docs/ux-review/r11/r11-jobs.png) · [r11-features](../../../docs/ux-review/r11/r11-features.png) · [r11-explorer](../../../docs/ux-review/r11/r11-explorer.png) · [r11-admin](../../../docs/ux-review/r11/r11-admin.png) · [r11-clusters](../../../docs/ux-review/r11/r11-clusters.png) · [r11-before](../../../docs/ux-review/r11/r11-before.png) · [r11-after](../../../docs/ux-review/r11/r11-after.png) · [r11-validation-before](../../../docs/ux-review/r11/r11-validation-before.png) · [r11-validation-after](../../../docs/ux-review/r11/r11-validation-after.png) · [r11-phone-before](../../../docs/ux-review/r11/r11-phone-before.png) · [r11-phone-after](../../../docs/ux-review/r11/r11-phone-after.png) · [r11-choice](../../../docs/ux-review/r11/r11-choice.png) · [r11-reopen](../../../docs/ux-review/r11/r11-reopen.png) · [r11-deps](../../../docs/ux-review/r11/r11-deps.png)

18080 2026-12-30 00:18:18 +08:00 R11 124412 -> 124752 assets/index-3Tz7wf5t.js assets/index-BHiXcEwl.css jar=29DDB5EE3E17783B3F43A0515186CC9260295A6B004E201D42A5EF63969350BB catalog=85,89 gapMs=1018 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 12 輪

既有 /offline-tasks 改為數據開發，同環境返回保留腳本。既有 /jobs 表單明確選擇 Flink、Kafka、結果庫，移除資料源示例預填。四語切換及 390 實測，檢視後修復手機刷新圖示並複測。前端 47、後端調度回歸 60、打包與 36 個資產核對，兩個既有心跳正常。自評 13/9/13/14/9/9/4/4/4/9，88 分。未提交外部 Flink，未知健康及規則前提待說明，斷線復原待驗。前版表單見 [第 11 輪](../../../docs/ux-review/r11/r11-jobs.png)。

[七模組實測、範圍與限制](../../../docs/ux-review/r12/matrix.md)

[r12-dag](../../../docs/ux-review/r12/r12-dag.png) · [r12-worker](../../../docs/ux-review/r12/r12-worker.png) · [r12-ops](../../../docs/ux-review/r12/r12-ops.png) · [r12-sources](../../../docs/ux-review/r12/r12-sources.png) · [r12-newsource](../../../docs/ux-review/r12/r12-newsource.png) · [r12-jobs](../../../docs/ux-review/r12/r12-jobs.png) · [r12-features](../../../docs/ux-review/r12/r12-features.png) · [r12-explorer](../../../docs/ux-review/r12/r12-explorer.png) · [r12-admin](../../../docs/ux-review/r12/r12-admin.png) · [r12-clusters](../../../docs/ux-review/r12/r12-clusters.png) · [r12-clear](../../../docs/ux-review/r12/r12-clear.png) · [r12-chosen](../../../docs/ux-review/r12/r12-chosen.png) · [r12-return](../../../docs/ux-review/r12/r12-return.png) · [r12-phone](../../../docs/ux-review/r12/r12-phone.png) · [r12-search-before](../../../docs/ux-review/r12/r12-search-before.png) · [r12-search](../../../docs/ux-review/r12/r12-search.png) · [r12-jump](../../../docs/ux-review/r12/r12-jump.png) · [r12-type-before](../../../docs/ux-review/r12/r12-type-before.png) · [r12-type](../../../docs/ux-review/r12/r12-type.png) · [r12-sink](../../../docs/ux-review/r12/r12-sink.png)

18080 2026-12-30 00:23:52 +08:00 R12 124752 -> 95072 assets/index-BuMYZLAs.js assets/index-CdskSYg7.css jar=29DDB5EE3E17783B3F43A0515186CC9260295A6B004E201D42A5EF63969350BB catalog=85,89 gapMs=809 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 13 輪

對照 #85 讀表及未匹配上游，連線只列一次。空選單說明不可選數量、詳情可查 ID。Doris 依實例列異常和資產，切庫清除 SQL 結果及中止舊請求。Flink 註明特徵規則、健康和四個欄位標籤。前端 47、後端調度 60 全過、36 資產及兩心跳核對。隔離程序發生 Windows 檔案鎖後退出，原臨時資料庫自動清理，同埠重建合成帳號及資料，受限角色在第 14 輪補建，無法復原舊複驗者自建內容。原子觸發及重試鎖已實測。自評 13/9/14/13/9/9/4/4/4/9，88 分。切庫與混合健康採受控回應，實庫未驗，長名稱、容量及斷線待修。

[七模組實測、範圍與限制](../../../docs/ux-review/r13/matrix.md)

[r13-dag](../../../docs/ux-review/r13/r13-dag.png) · [r13-worker](../../../docs/ux-review/r13/r13-worker.png) · [r13-ops](../../../docs/ux-review/r13/r13-ops.png) · [r13-sources](../../../docs/ux-review/r13/r13-sources.png) · [r13-newsource](../../../docs/ux-review/r13/r13-newsource.png) · [r13-jobs](../../../docs/ux-review/r13/r13-jobs.png) · [r13-features](../../../docs/ux-review/r13/r13-features.png) · [r13-explorer](../../../docs/ux-review/r13/r13-explorer.png) · [r13-admin](../../../docs/ux-review/r13/r13-admin.png) · [r13-clusters](../../../docs/ux-review/r13/r13-clusters.png) · [r13-db-before](../../../docs/ux-review/r13/r13-db-before.png) · [r13-db-after](../../../docs/ux-review/r13/r13-db-after.png) · [r13-health-before](../../../docs/ux-review/r13/r13-health-before.png) · [r13-health-after](../../../docs/ux-review/r13/r13-health-after.png) · [r13-pick-before](../../../docs/ux-review/r13/r13-pick-before.png) · [r13-pick-after](../../../docs/ux-review/r13/r13-pick-after.png) · [r13-read-before](../../../docs/ux-review/r13/r13-read-before.png) · [r13-read-after](../../../docs/ux-review/r13/r13-read-after.png) · [r13-reasons](../../../docs/ux-review/r13/r13-reasons.png) · [r13-flow](../../../docs/ux-review/r13/r13-flow.png) · [r13-rules](../../../docs/ux-review/r13/r13-rules.png) · [r13-mixed](../../../docs/ux-review/r13/r13-mixed.png) · [r13-jump](../../../docs/ux-review/r13/r13-jump.png)

18080 2026-12-30 00:30:05 +08:00 R13 95072 -> 84524 assets/index-BUL0tODE.js assets/index-DA7tjecQ.css jar=29DDB5EE3E17783B3F43A0515186CC9260295A6B004E201D42A5EF63969350BB catalog=85,89 gapMs=995 /ops JS CSS hashes health csrf auth rbac jobs OK

第 14 輪指標先行驗收。無可用 Flink 的 QA 原為 0/8，現為「—」，首個真實觀測不再顯示合成曲線。額外受控容量 96、可用 30 正確顯示 66/96。


## 第 14 輪

舊版桌面清單 13 筆文字被截斷，調整換行及任務資訊後為 0，編輯區高仍為 351。390 寬顯示完整頁名、引擎、庫及映射狀態。真實 QA JVM 115276 → 126796，Ctrl K 開啟時斷線，原分頁重新驗證身份、環境和權限後還原 SQL 及 #85。主動登出及轉環境捨棄草稿，不寫瀏覽器持久儲存。前端 48、後端調度 60 通過，36 資產及兩心跳已核對。自評 14/9/14/14/9/9/5/4/4/9，91 分。首屏可達及草稿退路已有數據，真實 Doris Worker、外部 Flink、同時修改、長時間壓測及跨瀏覽器全組合尚未驗收。下一步由複驗站獨立複審，再安排專用叢集。

[七模組實測、範圍與限制](../../../docs/ux-review/r14/matrix.md)

[r14-dag](../../../docs/ux-review/r14/r14-dag.png) · [r14-worker](../../../docs/ux-review/r14/r14-worker.png) · [r14-ops](../../../docs/ux-review/r14/r14-ops.png) · [r14-sources](../../../docs/ux-review/r14/r14-sources.png) · [r14-newsource](../../../docs/ux-review/r14/r14-newsource.png) · [r14-jobs](../../../docs/ux-review/r14/r14-jobs.png) · [r14-features](../../../docs/ux-review/r14/r14-features.png) · [r14-explorer](../../../docs/ux-review/r14/r14-explorer.png) · [r14-admin](../../../docs/ux-review/r14/r14-admin.png) · [r14-clusters](../../../docs/ux-review/r14/r14-clusters.png) · [r14-capacity](../../../docs/ux-review/r14/r14-capacity.png) · [r14-no-slots](../../../docs/ux-review/r14/r14-no-slots.png) · [r14-default](../../../docs/ux-review/r14/r14-default.png) · [r14-qa_isolated](../../../docs/ux-review/r14/r14-qa_isolated.png) · [r14-scope](../../../docs/ux-review/r14/r14-scope.png) · [r14-granted](../../../docs/ux-review/r14/r14-granted.png) · [r14-denied](../../../docs/ux-review/r14/r14-denied.png) · [r14-desk-before](../../../docs/ux-review/r14/r14-desk-before.png) · [r14-desk-after](../../../docs/ux-review/r14/r14-desk-after.png) · [r14-phone-before](../../../docs/ux-review/r14/r14-phone-before.png) · [r14-phone-after](../../../docs/ux-review/r14/r14-phone-after.png) · [r14-list-before](../../../docs/ux-review/r14/r14-list-before.png) · [r14-list-after](../../../docs/ux-review/r14/r14-list-after.png) · [r14-find-before](../../../docs/ux-review/r14/r14-find-before.png) · [r14-find-after](../../../docs/ux-review/r14/r14-find-after.png) · [r14-replace](../../../docs/ux-review/r14/r14-replace.png) · [r14-memory](../../../docs/ux-review/r14/r14-memory.png) · [r14-recovered](../../../docs/ux-review/r14/r14-recovered.png) · [r14-logout](../../../docs/ux-review/r14/r14-logout.png) · [r14-network](../../../docs/ux-review/r14/r14-network.png) · [r14-retry](../../../docs/ux-review/r14/r14-retry.png) · [r14-sources-error](../../../docs/ux-review/r14/r14-sources-error.png) · [r14-sources-back](../../../docs/ux-review/r14/r14-sources-back.png) · [r14-size-1920](../../../docs/ux-review/r14/r14-size-1920.png) · [r14-size-1440](../../../docs/ux-review/r14/r14-size-1440.png) · [r14-size-1366](../../../docs/ux-review/r14/r14-size-1366.png) · [r14-size-1280](../../../docs/ux-review/r14/r14-size-1280.png) · [r14-size-768](../../../docs/ux-review/r14/r14-size-768.png) · [r14-size-390](../../../docs/ux-review/r14/r14-size-390.png)

18080 2026-12-30 00:37:10 +08:00 R14 84524 -> 96200 assets/index-B2bheHAx.js assets/index-yANAgmD-.css jar=29DDB5EE3E17783B3F43A0515186CC9260295A6B004E201D42A5EF63969350BB catalog=85,89 gapMs=818 /ops JS CSS hashes health csrf auth rbac jobs OK

## 複驗及收尾

獨立複驗者另回報亮色簡中 #89 命名存稿、重啟後原分頁復原與其他分頁不可見，18080 的 36 份資產均相符。複驗結束後關閉隔離站，確認 56472 無監聽、程序退出碼 0、合成元數據庫數量 1 → 0、臨時登入說明已刪除。保留 18080 的 V6 副本、舊版產物和原 V4。部署未在 18080 新增測試身分或測試任務。

分數依序為視覺、資訊架構、交互、效率、功能、一致性、響應式、效能、異常和工程。以操作矩陣及測試結果為驗收依據。已核對本輪程式提交 a2ea9b7、e8cc60f、9f74f42、c894987、ea5f10e、0695218。原範圍 9.4 仍需專用叢集。


## 第 15 輪

雙分頁同改，差異與複製不替換原修訂。409 可開啟唯讀對照及另存。前端 50 項、Java 60 項及建置通過。兩次另存、Unicode 長名、390 及離線復原已測。18080 資產 36 份、授權和雙心跳正常。分項 13/9/14/14/9/9/5/4/5/10，92 分。來源列仍需繞行工作台，IDE 空結果區與高資料量待修。9.4 檢查未找到可拋棄的 Doris、Hive、StarRocks 或 Linux Podman 安裝。保留待辦。

[七模組操作矩陣](../../../docs/ux-review/r15/matrix.md) · [before](../../../docs/ux-review/r15/r15-before.png) · [after](../../../docs/ux-review/r15/r15-after.png) · [compare](../../../docs/ux-review/r15/r15-compare.png) · [restored](../../../docs/ux-review/r15/r15-restored.png) · [names](../../../docs/ux-review/r15/r15-names.png) · [saved](../../../docs/ux-review/r15/r15-saved.png) · [reloaded](../../../docs/ux-review/r15/r15-reloaded.png) · [mobile](../../../docs/ux-review/r15/r15-mobile.png) · [mobile-copy](../../../docs/ux-review/r15/r15-mobile-copy.png) · [dark-datasources](../../../docs/ux-review/r15/r15-dark-datasources.png) · [dark-datasources-phone](../../../docs/ux-review/r15/r15-dark-datasources-phone.png) · [light-datasources](../../../docs/ux-review/r15/r15-light-datasources.png) · [light-datasources-phone](../../../docs/ux-review/r15/r15-light-datasources-phone.png) · [dark-offline-tasks](../../../docs/ux-review/r15/r15-dark-offline-tasks.png) · [dark-offline-tasks-phone](../../../docs/ux-review/r15/r15-dark-offline-tasks-phone.png) · [light-offline-tasks](../../../docs/ux-review/r15/r15-light-offline-tasks.png) · [light-offline-tasks-phone](../../../docs/ux-review/r15/r15-light-offline-tasks-phone.png) · [dark-ops](../../../docs/ux-review/r15/r15-dark-ops.png) · [dark-ops-phone](../../../docs/ux-review/r15/r15-dark-ops-phone.png) · [light-ops](../../../docs/ux-review/r15/r15-light-ops.png) · [light-ops-phone](../../../docs/ux-review/r15/r15-light-ops-phone.png)

18080 2026-12-30 10:14:15 +08:00 R15 96200 -> 128108 assets/index-BSy_PRqI.js assets/index-B0eNLHoT.css jar=29DDB5EE3E17783B3F43A0515186CC9260295A6B004E201D42A5EF63969350BB catalog=85,89 gapMs=827 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 16 輪

對照 R15 同名 datasources 截圖。1366 亮暗模式首屏完整列出 5 個來源，舊版第 5 筆只露出上半列。以同一列表呈現物件、實體連線及健康，Doris 開稿前重查最新授權目錄與來源身分。映射缺口可展開核對，未放寬 Worker 試跑及發布。390 以單欄列表操作。複驗後修復庫表折行、草稿分頁辨識及同環境篩選，參考 [Cloudscape](https://cloudscape.design/patterns/general/empty-states/) 將沒有資產與沒有匹配分流。實際撤權和結果見矩陣。前端 51、後端定向 60 通過，建置與獨立 Edge 驗收完成。

量表（視覺、資訊架構、交互、效率、功能、一致、響應、效能、異常、工程）13/9/14/14/9/9/5/4/5/10＝92。編輯器與概覽仍擁擠，尚未量大清單，Doris Worker 真機條件不齊，9.4 保留。下一輪採用 Carbon High 對桌機編輯區、結果面板與任務脈絡的建議，拒絕瀏覽器持久化 SQL。

[七模組操作矩陣](../../../docs/ux-review/r16/matrix.md) · [guide](../../../docs/ux-review/r16/r16-guide.png) · [task85](../../../docs/ux-review/r16/r16-task85.png) · [filter](../../../docs/ux-review/r16/r16-filter.png) · [phone](../../../docs/ux-review/r16/r16-phone.png) · [empty](../../../docs/ux-review/r16/r16-empty.png) · [blank](../../../docs/ux-review/r16/r16-blank.png) · [tabs](../../../docs/ux-review/r16/r16-tabs.png) · [prior](../../../docs/ux-review/r16/r16-prior.png) · [restricted](../../../docs/ux-review/r16/r16-restricted.png) · [revoked](../../../docs/ux-review/r16/r16-revoked.png) · [closed](../../../docs/ux-review/r16/r16-closed.png) · [preempt](../../../docs/ux-review/r16/r16-preempt.png) · [dark-datasources](../../../docs/ux-review/r16/r16-dark-datasources.png) · [dark-datasources-phone](../../../docs/ux-review/r16/r16-dark-datasources-phone.png) · [light-datasources](../../../docs/ux-review/r16/r16-light-datasources.png) · [light-datasources-phone](../../../docs/ux-review/r16/r16-light-datasources-phone.png)

18080 2026-12-30 10:26:33 +08:00 R16 128108 -> 84248 assets/index-coWK_Rwu.js assets/index-Dapw8C4J.css jar=29DDB5EE3E17783B3F43A0515186CC9260295A6B004E201D42A5EF63969350BB catalog=85,89 gapMs=1257 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 17 輪

採用 Carbon High、Databricks 編輯優先及 AWS Glue 可調輸出方向。設定按需開，保留自訂尺寸與明確開關，修正舊版自動開右欄偏好。執行控制、引擎、庫與映射合併，無實例時只留底欄，歷史按任務開啟，可回查日誌、最大化與返回，保留同頁游標，不保存 SQL。

僅隔離 MySQL 新增 500 筆未發佈草稿。517 筆時首批目錄含 title 按鈕由 519 降至 43，搜尋仍查全集。Edge 1366×768 搜尋 qa17_0500 至目標可見再兩次繪製回調，七次毫秒 66/73/68/73/67/70/69 → 45/43/44/44/43/45/52，中位 69 → 44，含自動化通訊，非伺服器延遲。前端 52、後端定向 60 通過，含 501 筆翻頁與全量搜尋測試。

量表 13/9/14/15/9/9/5/4/5/10＝93。仍有舊全局導覽和概覽多重樣式，目錄 API 仍傳全集，真實外部引擎 9.4 開放。下輪用本輪 ops 同內容截圖重做首頁及導覽。

[七模組操作矩陣](../../../docs/ux-review/r17/matrix.md) · [before](../../../docs/ux-review/r17/r17-before.png) · [after](../../../docs/ux-review/r17/r17-after.png) · [before-final](../../../docs/ux-review/r17/r17-before-final.png) · [after-final](../../../docs/ux-review/r17/r17-after-final.png) · [fields](../../../docs/ux-review/r17/r17-fields.png) · [small](../../../docs/ux-review/r17/r17-small.png) · [smallpreview](../../../docs/ux-review/r17/r17-smallpreview.png) · [tail](../../../docs/ux-review/r17/r17-tail.png) · [full](../../../docs/ux-review/r17/r17-full.png) · [preview](../../../docs/ux-review/r17/r17-preview.png) · [logs](../../../docs/ux-review/r17/r17-logs.png) · [history](../../../docs/ux-review/r17/r17-history.png) · [return](../../../docs/ux-review/r17/r17-return.png) · [before-dark-offline-tasks](../../../docs/ux-review/r17/r17-before-dark-offline-tasks.png) · [dark-offline-tasks](../../../docs/ux-review/r17/r17-dark-offline-tasks.png) · [before-dark-offline-tasks-phone](../../../docs/ux-review/r17/r17-before-dark-offline-tasks-phone.png) · [dark-offline-tasks-phone](../../../docs/ux-review/r17/r17-dark-offline-tasks-phone.png) · [before-light-offline-tasks](../../../docs/ux-review/r17/r17-before-light-offline-tasks.png) · [light-offline-tasks](../../../docs/ux-review/r17/r17-light-offline-tasks.png) · [before-light-offline-tasks-phone](../../../docs/ux-review/r17/r17-before-light-offline-tasks-phone.png) · [light-offline-tasks-phone](../../../docs/ux-review/r17/r17-light-offline-tasks-phone.png) · [dark-ops](../../../docs/ux-review/r17/r17-dark-ops.png) · [dark-ops-phone](../../../docs/ux-review/r17/r17-dark-ops-phone.png) · [light-ops](../../../docs/ux-review/r17/r17-light-ops.png) · [light-ops-phone](../../../docs/ux-review/r17/r17-light-ops-phone.png)

18080 2026-12-30 10:35:32 +08:00 R17 84248 -> 125336 assets/index-D0ismFky.js assets/index-D9w0AEiQ.css jar=29DDB5EE3E17783B3F43A0515186CC9260295A6B004E201D42A5EF63969350BB catalog=85,89 gapMs=1226 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 18 輪

重做全域導航和概覽，弱化側欄，移除重複同步與切換器。R17 同名 ops 圖首屏以四張摘要卡及連線示意為主，R18 同一 QA 環境 1366 與 390 首屏可見 3 台及真實判定。未知從異常拆出，顯示獨立採樣時間、耗時、容量，狀態行按需展開；二次複查移除行動版原始 JDBC 和探測 UUID，僅展開固定技術詞。無匹配任務有專用提示。作業巡檢以終態合成歷史資料驗證 UI，未發起任何外部派發。前端 54、後端定向 60、建置與真實前後端操作通過。

量表 14/10/14/15/9/9/5/4/5/9＝94。資產操作、瀏覽器出錯及跨頁一致性待收斂，缺獨立外部引擎與長時效能資料；9.4 及最終獨立複驗仍未完成。

[七模組操作矩陣](../../../docs/ux-review/r18/matrix.md) · [drill](../../../docs/ux-review/r18/r18-drill.png) · [edit](../../../docs/ux-review/r18/r18-edit.png) · [back](../../../docs/ux-review/r18/r18-back.png) · [none](../../../docs/ux-review/r18/r18-none.png) · [flow](../../../docs/ux-review/r18/r18-flow.png) · [watch](../../../docs/ux-review/r18/r18-watch.png) · [prefs](../../../docs/ux-review/r18/r18-prefs.png) · [watchphone](../../../docs/ux-review/r18/r18-watchphone.png) · [dark-ops](../../../docs/ux-review/r18/r18-dark-ops.png) · [dark-ops-phone](../../../docs/ux-review/r18/r18-dark-ops-phone.png) · [light-ops](../../../docs/ux-review/r18/r18-light-ops.png) · [light-ops-phone](../../../docs/ux-review/r18/r18-light-ops-phone.png)

18080 2026-12-30 10:44:03 +08:00 R18 125336 -> 117128 assets/index-C3g8h7-E.js assets/index-l4VdC65h.css jar=29DDB5EE3E17783B3F43A0515186CC9260295A6B004E201D42A5EF63969350BB catalog=85,89 gapMs=824 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 19 輪

R18 複驗在舊頁開新路由引發整頁白屏。本輪讓獨立路由、編寫、調度及 DAG 各自攔截錯誤，無自動刷新，明示另開與重載的資料影響。先以瀏覽器中斷指定 JS 請求驗證，未替換業務 API 回應。真實換版另在 R20 交叉核對。前端 55、後端定向 60、建置及七模組通過。

QA 巡檢時間追查：以 MySQL 本地預設值直接新增的合成紀錄，實際建檔 epoch 1798598431；API 卻回 10:40:31Z，晚八小時。應用以 Instant 寫入及 UTC 驅動讀取。只校正該筆測項，API 再讀 02:40:31Z，畫面 10:40:31。未改真實資料、連線時區或前端時間換算，混用 SQL 預設與應用寫入仍需留意。

量表 14/10/14/15/9/9/5/4/5/9＝94。保留真實換版、資產分欄、切庫與跨頁一致性驗收，9.4 未完成。

[七模組操作矩陣](../../../docs/ux-review/r19/matrix.md) · [before](../../../docs/ux-review/r19/r19-before.png) · [after](../../../docs/ux-review/r19/r19-after.png) · [warn](../../../docs/ux-review/r19/r19-warn.png) · [back](../../../docs/ux-review/r19/r19-back.png) · [subview](../../../docs/ux-review/r19/r19-subview.png) · [phone](../../../docs/ux-review/r19/r19-phone.png) · [clock](../../../docs/ux-review/r19/r19-clock.png)

18080 2026-12-30 10:48:49 +08:00 R19 117128 -> 121772 assets/index-CejirA1G.js assets/index-DQXUgPbv.css jar=29DDB5EE3E17783B3F43A0515186CC9260295A6B004E201D42A5EF63969350BB catalog=85,89 gapMs=1276 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 20 輪

R18 同名來源、瀏覽圖為改前基準。資產列表改為等高欄位、開發資格與健康分欄、就地展開與鍵盤返回，危險操作保留確認。瀏覽區收斂頁首與重試，Doris/HBase SQL 歷史改為元件記憶體，舊持久資料不讀不刪。HBase 從表進入只帶入 SQL，需明確執行。Doris 讀表快捷操作不替換手稿，範例及歷史可取消。舊分包已跨真實版本複驗。

R19→R20 另用獨立臨時瀏覽器在 18080 驗收，僅允許已註冊 WSL Doris 的內建版本與當前庫查詢和 fin_ledger 表定義。bdp_demo → onchain_analytics 兩次 current_db 均匹配，舊結果已清。舊表篩選由殘留變清除，本地歷史鍵從存在變無新增；保留手寫多行文字，DDL 回報實際查詢，切庫未確認時 Ctrl Enter 不執行。HBase 取消替換保留手寫稿，未操作真庫資料。前端 56、後端定向 60、建置和七模組通過。

量表 14/10/14/15/9/9/5/4/5/9＝94。外部引擎 9.4、HBase 真查詢、跨頁表單及獨立評估待驗。保留 R20 三個頁面同主題、尺寸供 R21 比較。

[七模組操作矩陣](../../../docs/ux-review/r20/matrix.md) · [existing](../../../docs/ux-review/r20/r20-existing.png) · [switch](../../../docs/ux-review/r20/r20-switch.png) · [retained](../../../docs/ux-review/r20/r20-retained.png) · [detail](../../../docs/ux-review/r20/r20-detail.png) · [phone](../../../docs/ux-review/r20/r20-phone.png) · [confirm](../../../docs/ux-review/r20/r20-confirm.png) · [doris](../../../docs/ux-review/r20/r20-doris.png) · [dorisphone](../../../docs/ux-review/r20/r20-dorisphone.png) · [preserve](../../../docs/ux-review/r20/r20-preserve.png) · [dark-datasources](../../../docs/ux-review/r20/r20-dark-datasources.png) · [dark-datasources-phone](../../../docs/ux-review/r20/r20-dark-datasources-phone.png) · [light-datasources](../../../docs/ux-review/r20/r20-light-datasources.png) · [light-datasources-phone](../../../docs/ux-review/r20/r20-light-datasources-phone.png) · [dark-features](../../../docs/ux-review/r20/r20-dark-features.png) · [dark-features-phone](../../../docs/ux-review/r20/r20-dark-features-phone.png) · [light-features](../../../docs/ux-review/r20/r20-light-features.png) · [light-features-phone](../../../docs/ux-review/r20/r20-light-features-phone.png) · [dark-jobs](../../../docs/ux-review/r20/r20-dark-jobs.png) · [dark-jobs-phone](../../../docs/ux-review/r20/r20-dark-jobs-phone.png) · [light-jobs](../../../docs/ux-review/r20/r20-light-jobs.png) · [light-jobs-phone](../../../docs/ux-review/r20/r20-light-jobs-phone.png) · [dark-admin](../../../docs/ux-review/r20/r20-dark-admin.png) · [dark-admin-phone](../../../docs/ux-review/r20/r20-dark-admin-phone.png) · [light-admin](../../../docs/ux-review/r20/r20-light-admin.png) · [light-admin-phone](../../../docs/ux-review/r20/r20-light-admin-phone.png)

18080 2026-12-30 10:57:22 +08:00 R20 121772 -> 127216 assets/index-BSSwDzUZ.js assets/index-CkBXU1tk.css jar=29DDB5EE3E17783B3F43A0515186CC9260295A6B004E201D42A5EF63969350BB catalog=85,89 gapMs=820 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 21 輪

與 [R20 同頁面](../../../docs/ux-review/r20/) 對照，手動規則由上下堆疊改為情境清單及主表單，生成鍵已在 1366×768 首屏 y=630。取消自動選入已失敗的唯一作業，明示模板維度與候選欄位，移除無資料時的預造維度。作業抽屜固定取消與提交，缺漏按鍵按順序帶到叢集、來源、目標，空選顯示數量。環境以代碼與編號識別，管理頁去除重複標題、二層膠囊。簡中亮色與繁中深色各三頁在 390 和 1366 均無文件水平溢出，390 操作列底端 y=830/844，權限搜尋命中 2 列。

獨立 Edge 實測 #92 無可選維度，Esc 保留需求。QA 生成實際回 503，輸入仍在且顯示維護處置。唯讀核對 56472 的維護閘為 LOCKED，七項診斷含 #90 未驗證，#85/#89/#92 缺儲存座標。18080 同項為 READY。沒有修改鎖、重綁來源或在使用中環境送出草稿。FeatureIsolationIntegrationTest 使用 H2，正常生成及拒絕路徑在內共 56 通過。另排程相關 60、前端 57 項通過，Maven package、TypeScript 和 Vite 通過。

量表 14/10/14/15/9/10/5/4/5/9＝95。扣分為長表單閱讀、跨頁手寫內容保留、真實產稿成功路徑尚未在 UI 核實、未壓測同步多人、外部 9.4 無專用叢集。內部評分不替代獨立驗收。下一輪修正 SQL 替換及輸出限定標示。

[七模組操作矩陣](../../../docs/ux-review/r21/matrix.md) · [dark-features](../../../docs/ux-review/r21/r21-dark-features.png) · [dark-features-phone](../../../docs/ux-review/r21/r21-dark-features-phone.png) · [light-features](../../../docs/ux-review/r21/r21-light-features.png) · [light-features-phone](../../../docs/ux-review/r21/r21-light-features-phone.png) · [dark-jobs](../../../docs/ux-review/r21/r21-dark-jobs.png) · [dark-jobs-phone](../../../docs/ux-review/r21/r21-dark-jobs-phone.png) · [light-jobs](../../../docs/ux-review/r21/r21-light-jobs.png) · [light-jobs-phone](../../../docs/ux-review/r21/r21-light-jobs-phone.png) · [dark-admin](../../../docs/ux-review/r21/r21-dark-admin.png) · [dark-admin-phone](../../../docs/ux-review/r21/r21-dark-admin-phone.png) · [light-admin](../../../docs/ux-review/r21/r21-light-admin.png) · [light-admin-phone](../../../docs/ux-review/r21/r21-light-admin-phone.png) · [preset](../../../docs/ux-review/r21/r21-preset.png) · [review](../../../docs/ux-review/r21/r21-review.png) · [focus](../../../docs/ux-review/r21/r21-focus.png) · [sticky](../../../docs/ux-review/r21/r21-sticky.png) · [mobileperm](../../../docs/ux-review/r21/r21-mobileperm.png)

18080 2026-12-30 11:11:30 +08:00 R21 127216 -> 128812 assets/index-BkEO3PJ3.js assets/index-C4GUMjAX.css jar=29DDB5EE3E17783B3F43A0515186CC9260295A6B004E201D42A5EF63969350BB catalog=85,89 gapMs=1015 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 22 輪

複現編輯 Doris SQL → 概覽 → 瀏覽後，手寫查詢變回 SELECT @@version_comment。已將正在使用的 SQL 元件限制在本頁同帳戶、環境代次與完整授權集合內，切模組保留狀態，非 SQL 訂閱在離開頁面時卸載。兩個編輯器以同一個確認框區分範例、歷史、資料表、切換與退出，移除全域切換事件，保留瀏覽器 beforeunload 保護。手機 #5 明示僅供輸出，沒有開稿鍵。

56472 獨立 Edge 實際切換概覽後返回、上／下一頁、取消及確認登出、切入受限環境。停留概覽至返回取樣約 3.8 秒，新增 explorer 請求 0。手寫查詢沒有進入 localStorage 或 sessionStorage。隔離角色降為 VIEWER，原對話框與 SQL 元件卸載，再授權不復現。390×844、768×1024、1280×720、1366×768、1440×900、1920×1080 各測繁中深色、簡中亮色、英文深色及日文亮色，共 24 組可 Escape 保稿，確認鍵皆在視窗內。Maven package 與 60 項排程、血緣、任務測試通過，前端 58 項、TypeScript、Vite 通過。

18080 新 PID 119376 的 40 份資產逐位元組匹配，健康 UP、授權和兩個作業心跳通過。獨立 Edge 在既有 WSL Doris 僅核對目前庫與表結構，跨庫清舊結果、保留多行手寫稿、快捷鍵阻擋及承認新庫通過。歷史取消保稿與原焦點、確認還原原庫，Doris 和 HBase 兩端均驗證概覽返回、上一頁、範例取消及焦點。替換流程 SQL POST 為 0，HBase 未執行真實查詢。獨立 Chrome 複驗同版跨七模組、環境與 #5 通過。

複驗結束依指示使用原 fixture 入口停止 56472，程序退出碼 0。確認 Java 73460、測試 Worker 25108 及 56472、62283 監聽均結束，專屬暫存 schema 剩餘數 0，合成身分隨之清除，臨時登入說明已刪。18080 保留，同一 V6 維護狀態 READY，原 V4 未升級，清理後再次核對 15 秒內活躍心跳 2。

量表 14/10/14/15/9/10/5/4/5/9＝95。長清單視覺、瀏覽器離頁仍受系統提示限制、HBase 歷史與帶表未走實機、未做長時並發測試及外部叢集 9.4 各保留 1 分。原任務 9.4 仍缺授權可拋棄的 TLS Doris、StarRocks、Hive 和 Linux Podman 執行環境。未以唯讀瀏覽、前端測試或內部評分替代獨立驗收。

[七模組操作矩陣](../../../docs/ux-review/r22/matrix.md) · [before](../../../docs/ux-review/r22/r22-before.png) · [after](../../../docs/ux-review/r22/r22-after.png) · [phone-before](../../../docs/ux-review/r22/r22-phone-before.png) · [phone-after](../../../docs/ux-review/r22/r22-phone-after.png) · [switch](../../../docs/ux-review/r22/r22-switch.png) · [sink-before](../../../docs/ux-review/r22/r22-sink-before.png) · [sink-after](../../../docs/ux-review/r22/r22-sink-after.png) · [nav-start](../../../docs/ux-review/r22/r22-nav-start.png) · [nav-before](../../../docs/ux-review/r22/r22-nav-before.png) · [nav-after](../../../docs/ux-review/r22/r22-nav-after.png) · [exit](../../../docs/ux-review/r22/r22-exit.png) · [revoked](../../../docs/ux-review/r22/r22-revoked.png) · [zh-TW](../../../docs/ux-review/r22/r22-zh-TW.png) · [zh-CN](../../../docs/ux-review/r22/r22-zh-CN.png) · [ja](../../../docs/ux-review/r22/r22-ja.png) · [en](../../../docs/ux-review/r22/r22-en.png)

18080 2026-12-30 11:19:19 +08:00 R22 128812 -> 119376 assets/index-BNf7MINC.js assets/index-C4GUMjAX.css jar=29DDB5EE3E17783B3F43A0515186CC9260295A6B004E201D42A5EF63969350BB catalog=85,89 gapMs=1063 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 23 輪

登入去除技術棧與口號，保留狀態與必填定位。登入和帳戶偏好分開設定 UI 與等寬字族。只探測列出的本機字體。缺少等寬字型時採系統 monospace，不把比例 CJK 字體置於其前。用本機受限選項儲存，保留原語言主題，模擬裝置拒絕寫入後取消復原成功。獨立 Edge 預覽、Esc、另頁持久化、手機還原，手寫 SQL 不丟稿；在 18080 另測 HBase 輸入、預覽 Courier New、Esc 及保留，未執行查詢。

比較同範圍具有可見直接文字的元素。1313×768 登入頁字重至少 600 的元素 6→2、小於 12px 3→0。1366×768 資產列表等寬 16→0，Doris 等寬 10→2、小字 15→0。前端 59 項、排程相關 60 項、TypeScript、Vite、Maven package 通過。41 份靜態資產一致，健康及兩心跳正常。部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

新 QA 以合成資料建立 503 筆任務、1 條依賴、2 次成功 MySQL 試跑和歷史終態作業，維護狀態 READY。非真實 Kafka / Flink / Doris，缺維表或腳本預檢會拒絕特徵產稿，後續追蹤。未做外部叢集 9.4。量表 14/10/14/15/9/10/5/4/5/9＝95，保留長表、搜尋、外部服務、壓測和平台字型差異。R24 已重現搜索無結果仍保留 3 個舊節點。

[七模組操作矩陣](../../../docs/ux-review/r23/matrix.md) · [login-before](../../../docs/ux-review/r23/r23-login-before.png) · [login-after](../../../docs/ux-review/r23/r23-login-after.png) · [phone-before](../../../docs/ux-review/r23/r23-phone-before.png) · [phone-after](../../../docs/ux-review/r23/r23-phone-after.png) · [table-before](../../../docs/ux-review/r23/r23-table-before.png) · [table-after](../../../docs/ux-review/r23/r23-table-after.png) · [studio-before](../../../docs/ux-review/r23/r23-studio-before.png) · [studio-after](../../../docs/ux-review/r23/r23-studio-after.png) · [sql-before](../../../docs/ux-review/r23/r23-sql-before.png) · [sql-after](../../../docs/ux-review/r23/r23-sql-after.png) · [preview](../../../docs/ux-review/r23/r23-preview.png) · [edited](../../../docs/ux-review/r23/r23-edited.png) · [required](../../../docs/ux-review/r23/r23-required.png) · [font-phone](../../../docs/ux-review/r23/r23-font-phone.png)

18080 2026-12-30 11:39:22 +08:00 R23 119376 -> 126212 assets/index-Cz1hAwno.js assets/index-CqwEqozm.css jar=29DDB5EE3E17783B3F43A0515186CC9260295A6B004E201D42A5EF63969350BB catalog=85,89 gapMs=824 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 24 輪

繁中深色 Edge 在 1366×768 和 390×844 對照。修正控制列初版每個輸入佔一行，畫布起點由 337 提前至 209px。503 筆任務僅一條邊，預設只畫兩個相依節點，全域仍能搜尋獨立任務。改用尾碼、編碼、ID 辨認。舊版查無結果仍留 3 筆，改後 0 筆。清除恢復兩筆。從探測異常查看綁定的 Kafka 作業與來源，失敗以作業終態為準。外掛改清單，今日正式實例和試跑、節點平行上限分開顯示，移除無關的補數據按鈕。

前端 60 項、後端排程專項 60 項和建置通過。部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。 41 份資產一致，兩作業有心跳。未啟動外部負載，9.4 不變。

按原量表順序 14/10/14/14/9/10/5/4/4/9，共 93。手機多列篩選，仍需跨頁排查，未實測真作業失敗恢復及高併發，隔離資料的事件時間仍有疑義，列入第 27 輪。下一輪檢查試跑語義、目錄和查詢操作。

[七模組操作矩陣](../../../docs/ux-review/r24/matrix.md) · [today-before](../../../docs/ux-review/r24/r24-today-before.png) · [today-after](../../../docs/ux-review/r24/r24-today-after.png) · [graph-before](../../../docs/ux-review/r24/r24-graph-before.png) · [graph-after](../../../docs/ux-review/r24/r24-graph-after.png) · [exact-before](../../../docs/ux-review/r24/r24-exact-before.png) · [exact-after](../../../docs/ux-review/r24/r24-exact-after.png) · [none-before](../../../docs/ux-review/r24/r24-none-before.png) · [none-after](../../../docs/ux-review/r24/r24-none-after.png) · [failed-before](../../../docs/ux-review/r24/r24-failed-before.png) · [failed-after](../../../docs/ux-review/r24/r24-failed-after.png) · [batch-before](../../../docs/ux-review/r24/r24-batch-before.png) · [batch-after](../../../docs/ux-review/r24/r24-batch-after.png) · [worker-before](../../../docs/ux-review/r24/r24-worker-before.png) · [worker-after](../../../docs/ux-review/r24/r24-worker-after.png) · [jobs-before](../../../docs/ux-review/r24/r24-jobs-before.png) · [jobs-after](../../../docs/ux-review/r24/r24-jobs-after.png) · [ops-before](../../../docs/ux-review/r24/r24-ops-before.png) · [ops-after](../../../docs/ux-review/r24/r24-ops-after.png) · [probe-before](../../../docs/ux-review/r24/r24-probe-before.png) · [probe-after](../../../docs/ux-review/r24/r24-probe-after.png) · [clear](../../../docs/ux-review/r24/r24-clear.png) · [impact](../../../docs/ux-review/r24/r24-impact.png) · [bound](../../../docs/ux-review/r24/r24-bound.png) · [graph-phone](../../../docs/ux-review/r24/r24-graph-phone.png) · [run-filter](../../../docs/ux-review/r24/r24-run-filter.png)

18080 2026-12-30 11:53:07 +08:00 R24 126212 -> 127192 assets/index-DI4ggUCN.js assets/index-CUEchCEt.css jar=29DDB5EE3E17783B3F43A0515186CC9260295A6B004E201D42A5EF63969350BB catalog=85,89 gapMs=826 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 25 輪

1366×768 對照，隱藏空歷史後 Doris 編輯器寬 585 → 903px。語法及範例按需展開，取消可退回，390px 連線失敗重試後可繼續編輯。375px 四語登入字體預覽無橫向溢位。目錄按來源、狀態與嚴格編碼篩選，可定位目前任務。來源座標僅含環境、來源與叢集識別及庫名。

RunStore.draft 以 versionNo=0 讀取試跑快照，DispatchLedger 記錄異動列數。工作台收起原始技術日誌，標明未傳回結果集。歷史紀錄未帶引擎時不猜現在的草稿，僅載入正式版快照並有 Doris 瀏覽與 SQL 操作權時特別指引。前端 61 項、排程後端 60 項與建置通過。部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。 另在 18080 HBase 編輯器輸入未提交的合成字串、展開及收回歷史後核對內容和焦點。隔離站沒有 HBase 叢集，驗收其空狀態。

量表 14/10/14/15/9/10/5/4/5/9，共 95。預覽時手機仍需捲動。未覆蓋真叢集結果集、長時間壓力及 9.4 外部條件。繼續特徵、權限、時間調查。

[七模組操作矩陣](../../../docs/ux-review/r25/matrix.md) · [result-before](../../../docs/ux-review/r25/r25-result-before.png) · [result-after](../../../docs/ux-review/r25/r25-result-after.png) · [tree-before](../../../docs/ux-review/r25/r25-tree-before.png) · [tree-after](../../../docs/ux-review/r25/r25-tree-after.png) · [source-before](../../../docs/ux-review/r25/r25-source-before.png) · [source-after](../../../docs/ux-review/r25/r25-source-after.png) · [doris-before](../../../docs/ux-review/r25/r25-doris-before.png) · [doris-after](../../../docs/ux-review/r25/r25-doris-after.png) · [phone-before](../../../docs/ux-review/r25/r25-phone-before.png) · [phone-after](../../../docs/ux-review/r25/r25-phone-after.png) · [confirm](../../../docs/ux-review/r25/r25-confirm.png) · [doris-history](../../../docs/ux-review/r25/r25-doris-history.png) · [examples-phone](../../../docs/ux-review/r25/r25-examples-phone.png) · [filter](../../../docs/ux-review/r25/r25-filter.png) · [login-en](../../../docs/ux-review/r25/r25-login-en.png) · [login-ja](../../../docs/ux-review/r25/r25-login-ja.png) · [login-zh-TW](../../../docs/ux-review/r25/r25-login-zh-TW.png) · [login-zh-CN](../../../docs/ux-review/r25/r25-login-zh-CN.png) · [logs](../../../docs/ux-review/r25/r25-logs.png) · [missing](../../../docs/ux-review/r25/r25-missing.png) · [verify](../../../docs/ux-review/r25/r25-verify.png)

18080 2026-12-30 12:02:11 +08:00 R25 127192 -> 123292 assets/index-B7heSRWy.js assets/index-Cilj2dUo.css jar=29DDB5EE3E17783B3F43A0515186CC9260295A6B004E201D42A5EF63969350BB catalog=85,89 gapMs=1073 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 26 輪

隔離站重現編寫 #85 SQL 並開啟血緣後按上一頁，舊畫面仍有一個對話框。修正保留工作區的 portal 生命週期，回到瀏覽對話框 0，焦點在 main。下一頁 SQL 逐字相同，無自動 POST，仍可手動開血緣。手動與 AI 文字只在同分頁、相同授權及環境的記憶體保留。將模板維度、匯率維表、產稿檢查和正式部署條件分開，未就緒模型不送出。權限矩陣改成全域狀態與動作，確認前列受影響角色、BUTTON 和 API 意義。註冊與連線分欄，列出依權限載入的直接綁定。無變更權限、模型或叢集。

前端 62、後端排程 60 及 FeatureIsolationIntegrationTest 56 項通過，建置完成。部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。 42 份資產一致，兩作業都有心跳。隔離環境缺匯率維表，手寫不依賴匯率的需求後真實產稿仍收到 400 SCRIPT_PREFLIGHT_FAILED。畫面保稿並顯示檢查建議，未當作成功，無部署。獨立測試環境 Python 驗證可跑通後端測試，尚未確認站點失敗細項。

量表 14/10/14/14/8/10/5/4/5/9，共 93。手機模板表單需捲動，跨頁只保留輸入文字，仍無真實模型及外部部署驗證，性能未壓測。下輪核對時間戳、篩選範圍與補算預覽。

[七模組操作矩陣](../../../docs/ux-review/r26/matrix.md) · [ai-before](../../../docs/ux-review/r26/r26-ai-before.png) · [ai-after](../../../docs/ux-review/r26/r26-ai-after.png) · [conditions-before](../../../docs/ux-review/r26/r26-conditions-before.png) · [conditions-after](../../../docs/ux-review/r26/r26-conditions-after.png) · [manual-before](../../../docs/ux-review/r26/r26-manual-before.png) · [manual-after](../../../docs/ux-review/r26/r26-manual-after.png) · [manual-phone-before](../../../docs/ux-review/r26/r26-manual-phone-before.png) · [manual-phone-after](../../../docs/ux-review/r26/r26-manual-phone-after.png) · [roles-before](../../../docs/ux-review/r26/r26-roles-before.png) · [roles-after](../../../docs/ux-review/r26/r26-roles-after.png) · [registry-before](../../../docs/ux-review/r26/r26-registry-before.png) · [registry-after](../../../docs/ux-review/r26/r26-registry-after.png) · [open-before](../../../docs/ux-review/r26/r26-open-before.png) · [open-after](../../../docs/ux-review/r26/r26-open-after.png) · [back-before](../../../docs/ux-review/r26/r26-back-before.png) · [back-after](../../../docs/ux-review/r26/r26-back-after.png) · [return](../../../docs/ux-review/r26/r26-return.png) · [generation](../../../docs/ux-review/r26/r26-generation.png) · [permission](../../../docs/ux-review/r26/r26-permission.png) · [usage](../../../docs/ux-review/r26/r26-usage.png)

18080 2026-12-30 12:09:39 +08:00 R26 123292 -> 87032 assets/index-DdpEjyAq.js assets/index-CVFy2yus.css jar=29DDB5EE3E17783B3F43A0515186CC9260295A6B004E201D42A5EF63969350BB catalog=85,89 gapMs=1044 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 27 輪

原始合成作業 #1 在隔離庫手動插入，未指定時間，使用 TIMESTAMP DEFAULT CURRENT_TIMESTAMP。原始 epoch 1798601907 是 03:38:27Z，API 1798630707 卻是 11:38:27Z。Connector/J 8.4.0 使用 serverTimezone=UTC，伺服器 session SYSTEM。單次連線臨時表實測，以現在為零，資料庫預設寫入的 DB/JDBC 差值為 0/+28800 秒，Java Timestamp 及 UTC Calendar 兩者為 -28800/0。僅該臨時連線強制 UTC 時三者都是 0/0。故不改正式連線、不回填歷史、不寫死時差。正常 AttemptPersistenceService.saveAndFlush 由 BdpComputeJobEntity 的 PrePersist/PreUpdate 寫入 Instant，API 取 entity 的時間，往返正確。UpgradeBackfillRunner 補綁 Flink 時也有使用資料庫當下值的路徑，已改用綁定 Timestamp 並補整合測試，未執行真實遷移。非平台直寫的時間仍須查來源，不能一概推算。

在保留超前的時間後先截警示圖，再只對 QA 這一筆以原始 epoch 用 UTC Calendar 重建合成時間。兩頁同顯 11:38:27 Asia/Taipei。作業顯示已篩選範圍與來源類型，補算空清單可進已發佈任務預覽，敏感 API、瀏覽列數及字體儲存範圍已釐清。前端 63 項、升級整合 5 項、後端調度 60 項及建置通過。部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。 42 份資產一致，心跳兩筆，18080 現有兩筆作業時間均未超前。

量表 14/10/14/15/9/10/5/4/5/9，共 95。時間警示無法取代來源追查，手動造數與外部寫入仍須依環境校驗。未測跨區高併發。下一輪追蹤真實規則產稿。

[七模組操作矩陣](../../../docs/ux-review/r27/matrix.md) · [incident-before](../../../docs/ux-review/r27/r27-incident-before.png) · [incident-after](../../../docs/ux-review/r27/r27-incident-after.png) · [filter-before](../../../docs/ux-review/r27/r27-filter-before.png) · [filter-after](../../../docs/ux-review/r27/r27-filter-after.png) · [time-before](../../../docs/ux-review/r27/r27-time-before.png) · [time-after](../../../docs/ux-review/r27/r27-time-after.png) · [batch-before](../../../docs/ux-review/r27/r27-batch-before.png) · [batch-after](../../../docs/ux-review/r27/r27-batch-after.png) · [incident-clock](../../../docs/ux-review/r27/r27-incident-clock.png) · [time-clock](../../../docs/ux-review/r27/r27-time-clock.png) · [preview](../../../docs/ux-review/r27/r27-preview.png) · [limit](../../../docs/ux-review/r27/r27-limit.png) · [sensitive](../../../docs/ux-review/r27/r27-sensitive.png)

18080 2026-12-30 12:15:28 +08:00 R27 87032 -> 107736 assets/index-zf3Ez3A-.js assets/index-I0h4RFbo.css jar=6034FF3A907A4D8AAC176F75772641112F361AB2F60B12ADE78435CFCD78DADE catalog=85,89 gapMs=1006 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 28 輪

重現 400 SCRIPT_PREFLIGHT_FAILED，回傳規則碼 PYTHON_AST_UNAVAILABLE。QA 採 default profile，預設 python3 不存在。ScriptPreFlightValidator 以 UTF-8 寫入 stdin，受限子行程的 PYTHONIOENCODING 亦固定 utf-8。本機 Python 3.10.10 可用。僅啟動隔離站時，透過工作樹暫時的 config/application-default.properties 設 bdp.python.executable 為已確認的絕對路徑。服務啟動後移除該臨時檔。18080 已有同路徑，沒有改全域環境、執行模式或預檢。重現時可在 QA 專用啟動程序設定 BDP_PYTHON_EXE 指向已安裝 Python 3，結束該程序即還原。

相同內建日環比模板、合成 #92 Kafka 與 #5 結果庫，預檢失敗時保稿，路徑正確後 HTTP 200，Groovy 及 Python 檢查通過，複查區取得焦點，手稿修改後防止過期確認。自測之前草稿、正式特徵、作業提交分別是 0/0/0，自測之後 1/0/0。僅產生 DRAFT_REVIEW，未確認、部署或回補。全域權限彈窗已分行列出名稱、代碼、影響角色和具體動作，實測 390 與 1366 鍵盤取消。前端 64 項、後端 118 項（特徵隔離 56、預檢 2、調度 60）及建置通過。部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

重啟後 42 份資產一致，兩作業心跳有效。原量表 14/10/14/15/9/10/5/4/5/9，共 95。手機仍需捲動，限合成來源和產稿驗證，未驗真實部署、長時間壓力或外部叢集 9.4。保留獨立複驗窗口，收到明確通知後再核數和清理。

[七模組操作矩陣](../../../docs/ux-review/r28/matrix.md) · [template-before](../../../docs/ux-review/r28/r28-template-before.png) · [template-after](../../../docs/ux-review/r28/r28-template-after.png) · [draft-before](../../../docs/ux-review/r28/r28-draft-before.png) · [draft-unavailable](../../../docs/ux-review/r28/r28-draft-unavailable.png) · [draft-after](../../../docs/ux-review/r28/r28-draft-after.png) · [review](../../../docs/ux-review/r28/r28-review.png) · [stale](../../../docs/ux-review/r28/r28-stale.png) · [mobile](../../../docs/ux-review/r28/r28-mobile.png) · [global](../../../docs/ux-review/r28/r28-global.png) · [global-phone](../../../docs/ux-review/r28/r28-global-phone.png)

18080 2026-12-30 12:21:45 +08:00 R28 107736 -> 127936 assets/index-hziZQitI.js assets/index-DABP3Fck.css jar=6034FF3A907A4D8AAC176F75772641112F361AB2F60B12ADE78435CFCD78DADE catalog=85,89 gapMs=1015 /ops JS CSS hashes health csrf auth rbac jobs OK


### 第 28 輪獨立驗收完成

獨立複驗另使用內建日環比產稿成功。清點為開發自測 1 份、複驗 1 份，兩份均為 DRAFT_REVIEW。無正式特徵、作業提交或載入確認。明細見[收尾核對表](../../../docs/ux-review/r28/matrix.md)。2026-12-30 12:24 +08:00 收到完成通知後，隔離服務與 Worker 正常結束，56472、51931 已停止監聽，專用資料庫及其合成登入、提示檔和臨時 Python 設定檔均不存在。未停止其他服務。

清理後 18080 PID 127936 仍在，/ops 登入頁可載入、健康 UP、42 份前端資產逐一一致，V4 保留，V6 預設環境、角色和保護檢查通過，兩筆既有身分最近 15 秒內都有心跳。功能提交 f947938，驗收索引 d963f6d。未推送、合併或歸檔。原調度變更 9.4 仍需獨立授權的 Doris、StarRocks、Hive 及 Linux Podman 隔離與出口實測。


## 第 29 輪

註冊中心改為可搜尋清單和可返回的詳情，區分設定、探測、直接引用與使用條件。權限不足、尚未取得與失敗不算零。管理操作先看到預設與引用風險，不展示任意連線配置。只用 QA 擴充到 20 個合成集群。相同三個預設集群面板高度桌面 784→312、390 手機 1282→601 px。獨立預驗指出 #1 命中 18 筆，第一版 12:38:35 PID 127936→123936（index-Csqz1i7r.js，間隔 1016ms）後修正為精確 ID，再驗 #1 只找到作業 #1 的 Flink。兩次重啟均 42/42、健康 UP、授權及兩心跳正常。UI 65、後端 60 通過。部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程 14/10/14/14/9/10/5/4/4/9。長名較高、關聯詳情需展開、僅直接引用、未量測大規模延遲或全角色斷線，未執行破壞操作。後續複查手動產稿。

[七模組操作矩陣](../../../docs/ux-review/r29/matrix.md) · [registry-before](../../../docs/ux-review/r29/r29-registry-before.png) · [registry-after](../../../docs/ux-review/r29/r29-registry-after.png) · [phone-before](../../../docs/ux-review/r29/r29-phone-before.png) · [phone-after](../../../docs/ux-review/r29/r29-phone-after.png) · [new-before](../../../docs/ux-review/r29/r29-new-before.png) · [new-after](../../../docs/ux-review/r29/r29-new-after.png) · [bindings](../../../docs/ux-review/r29/r29-bindings.png) · [empty](../../../docs/ux-review/r29/r29-empty.png) · [job-phone](../../../docs/ux-review/r29/r29-job-phone.png) · [three](../../../docs/ux-review/r29/r29-three.png) · [three-phone](../../../docs/ux-review/r29/r29-three-phone.png) · [long](../../../docs/ux-review/r29/r29-long.png) · [problem](../../../docs/ux-review/r29/r29-problem.png) · [id](../../../docs/ux-review/r29/r29-id.png)

18080 2026-12-30 12:40:46 +08:00 R29 123936 -> 31380 assets/index-DeKxchVg.js assets/index-Bwx_d_oK.css jar=6034FF3A907A4D8AAC176F75772641112F361AB2F60B12ADE78435CFCD78DADE catalog=85,89 gapMs=1020 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 30 輪

手動模板與複查改成兩步，腳本與要求只留本頁同使用者、權限和環境的記憶體。收斂目標、依賴與結果說明，去除產稿成功浮層。修正集群名稱表頭。桌面複查區 1132→946 px，375 手機 1640→1271 px，無橫向溢位。改前後各成功產一份隔離草稿，12:45 查 2 草稿、0 正式特徵、0 提交及 1 既有合成歷史作業。UI 66、Java 118 通過。41/41 資產、健康授權與雙心跳通過。首次 18080 讀測在預設環境斷言停下，未送出業務操作，原斷言完整重跑通過。部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程 13/10/14/14/9/9/5/4/4/9。固定標題透字、代碼裝飾與行動端操作換行尚需修正，未做正式部署、全角色及長時測試。R31 同步改善標題與拓撲。

[七模組操作矩陣](../../../docs/ux-review/r30/matrix.md) · [template-before](../../../docs/ux-review/r30/r30-template-before.png) · [template-after](../../../docs/ux-review/r30/r30-template-after.png) · [review-before](../../../docs/ux-review/r30/r30-review-before.png) · [review-after](../../../docs/ux-review/r30/r30-review-after.png) · [mobile-before](../../../docs/ux-review/r30/r30-mobile-before.png) · [mobile-after](../../../docs/ux-review/r30/r30-mobile-after.png) · [arrival](../../../docs/ux-review/r30/r30-arrival.png) · [replace](../../../docs/ux-review/r30/r30-replace.png) · [stale](../../../docs/ux-review/r30/r30-stale.png)

18080 2026-12-30 12:45:04 +08:00 R30 31380 -> 11584 assets/index-DbXQpzD6.js assets/index-YUmMOkNY.css jar=6034FF3A907A4D8AAC176F75772641112F361AB2F60B12ADE78435CFCD78DADE catalog=85,89 gapMs=998 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 31 輪

手機篩選收合，依賴改成縱向佈局，375／390 的畫布起點 433→247 px，高度 292→380 與 304→412 px。#2 搜尋 111→1，聚焦後能開上下游與實例，無橫溢。修正特徵頁 Esc 和跨模組子頁恢復，調整全域標題。UI 67、Java 60 通過，40/40 資產，健康、授權、雙心跳正常。部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程 14/10/14/14/9/10/5/4/4/9。桌面聚焦多一行關聯資訊、只展示可見範圍及已載入紀錄，未實測密集大圖及外部作業。後續驗證 Worker 清理。

[七模組操作矩陣](../../../docs/ux-review/r31/matrix.md) · [375-before](../../../docs/ux-review/r31/r31-375-before.png) · [375-after](../../../docs/ux-review/r31/r31-375-after.png) · [390-before](../../../docs/ux-review/r31/r31-390-before.png) · [390-after](../../../docs/ux-review/r31/r31-390-after.png) · [isolated-before](../../../docs/ux-review/r31/r31-isolated-before.png) · [isolated-after](../../../docs/ux-review/r31/r31-isolated-after.png) · [related-before](../../../docs/ux-review/r31/r31-related-before.png) · [related-after](../../../docs/ux-review/r31/r31-related-after.png) · [wide-before](../../../docs/ux-review/r31/r31-wide-before.png) · [wide-after](../../../docs/ux-review/r31/r31-wide-after.png) · [filters](../../../docs/ux-review/r31/r31-filters.png) · [empty](../../../docs/ux-review/r31/r31-empty.png) · [run](../../../docs/ux-review/r31/r31-run.png) · [upstream](../../../docs/ux-review/r31/r31-upstream.png) · [resumed](../../../docs/ux-review/r31/r31-resumed.png) · [arrival](../../../docs/ux-review/r31/r31-arrival.png) · [cancel](../../../docs/ux-review/r31/r31-cancel.png) · [light](../../../docs/ux-review/r31/r31-light.png) · [light-phone](../../../docs/ux-review/r31/r31-light-phone.png)

18080 2026-12-30 12:50:45 +08:00 R31 11584 -> 108984 assets/index-CMPVpKsj.js assets/index-m8MLwyrj.css jar=6034FF3A907A4D8AAC176F75772641112F361AB2F60B12ADE78435CFCD78DADE catalog=85,89 gapMs=1013 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 32 輪

Worker e484755 在實際容器內核對配額再讀腳本。清理核對本次唯一容器；HS2 空句柄清理及無法驗明 StarRocks 集群時提供分類。日誌呈現處理方向和搜尋筆數，保留現有權限。前端 68、Java 60、Python 52 通過，含獨立 MySQL。40/40 資產、健康、授權與雙心跳通過。部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。平台換版不會替換既有 Worker，原 QA 常駐 Worker 沿用啟動版本。新執行器以獨立測試驗證，真機重測以複驗者紀錄為準。原 9.4 [驗收分層](../../../docs/ux-review/r32/worker.md) 保持開放。

視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程 14/9/14/14/8/10/5/4/4/9。通用長日誌仍需捲動，未驗真實引擎完整分派、長時負載和所有錯誤畫面。下一輪為多集群巡檢與作業清單。

[七模組操作矩陣](../../../docs/ux-review/r32/matrix.md) · [logs-before](../../../docs/ux-review/r32/r32-logs-before.png) · [logs-after](../../../docs/ux-review/r32/r32-logs-after.png) · [logs-phone-before](../../../docs/ux-review/r32/r32-logs-phone-before.png) · [logs-phone-after](../../../docs/ux-review/r32/r32-logs-phone-after.png) · [no-log](../../../docs/ux-review/r32/r32-no-log.png)

18080 2026-12-30 12:57:57 +08:00 R32 108984 -> 113672 assets/index-CCxfdztz.js assets/index-m8MLwyrj.css jar=6034FF3A907A4D8AAC176F75772641112F361AB2F60B12ADE78435CFCD78DADE catalog=85,89 gapMs=1262 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 33 輪

對照圖以同 20 組件及 12 筆隔離終態作業驗收。概覽區分組件健康與失敗作業綁定，載入不完整提示。作業表格折疊單項明細及生命週期操作，375、390、1366 實測文件無橫溢。Doris 建立入口與狀態分層。獨立 R32 所見搜尋失焦、嘗試編號均已修正。前端 69、Java 60、38/38 資產，健康、授權與雙心跳通過。部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程 14/10/14/14/9/10/5/4/4/9。未操作正式作業控制，僅測 12 筆作業，長名稱換行，未測所有探測錯誤。下一輪重走 Doris 入門。

[七模組操作矩陣](../../../docs/ux-review/r33/matrix.md) · [ops-before](../../../docs/ux-review/r33/r33-ops-before.png) · [ops-after](../../../docs/ux-review/r33/r33-ops-after.png) · [jobs-before](../../../docs/ux-review/r33/r33-jobs-before.png) · [jobs-after](../../../docs/ux-review/r33/r33-jobs-after.png) · [jobs-phone-before](../../../docs/ux-review/r33/r33-jobs-phone-before.png) · [jobs-phone-after](../../../docs/ux-review/r33/r33-jobs-phone-after.png) · [sources-before](../../../docs/ux-review/r33/r33-sources-before.png) · [sources-after](../../../docs/ux-review/r33/r33-sources-after.png) · [bound-tested](../../../docs/ux-review/r33/r33-bound-tested.png) · [context-tested](../../../docs/ux-review/r33/r33-context-tested.png) · [watch-tested](../../../docs/ux-review/r33/r33-watch-tested.png) · [empty-tested](../../../docs/ux-review/r33/r33-empty-tested.png) · [long-tested](../../../docs/ux-review/r33/r33-long-tested.png) · [missing-tested](../../../docs/ux-review/r33/r33-missing-tested.png) · [source-create-tested](../../../docs/ux-review/r33/r33-source-create-tested.png) · [develop-tested](../../../docs/ux-review/r33/r33-develop-tested.png) · [no-log](../../../docs/ux-review/r33/r33-no-log.png) · [logs-phone-test](../../../docs/ux-review/r33/r33-logs-phone-test.png)

18080 2026-12-30 13:05:12 +08:00 R33 113672 -> 127908 assets/index-BPn8UJKG.js assets/index-BYFROBrV.css jar=6034FF3A907A4D8AAC176F75772641112F361AB2F60B12ADE78435CFCD78DADE catalog=85,89 gapMs=1013 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 34 輪

實測 #85 建稿、名稱與編碼分欄、重複修正、執行條件、跨模組返回。375 手機沒有橫溢。增加範圍行後 375／390 畫布起點 273 px（前版 247），加以區分符合、圖中、總量、獨立與跨範圍關聯。前端 70、Java 60，38/38 資產、健康、授權與雙心跳通過。部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程 14/10/14/14/9/10/5/4/4/9。代碼與名稱長內容需換行，新範圍行佔用高度；Doris 未經本機控制面完整派發，未做正式發佈。接續跨頁追查。

[七模組操作矩陣](../../../docs/ux-review/r34/matrix.md) · [target-before](../../../docs/ux-review/r34/r34-target-before.png) · [target-after](../../../docs/ux-review/r34/r34-target-after.png) · [duplicate-before](../../../docs/ux-review/r34/r34-duplicate-before.png) · [duplicate-after](../../../docs/ux-review/r34/r34-duplicate-after.png) · [help](../../../docs/ux-review/r34/r34-help.png) · [phone](../../../docs/ux-review/r34/r34-phone.png) · [saved](../../../docs/ux-review/r34/r34-saved.png) · [suffix](../../../docs/ux-review/r34/r34-suffix.png) · [trial](../../../docs/ux-review/r34/r34-trial.png) · [375-test](../../../docs/ux-review/r34/r34-375-test.png) · [390-test](../../../docs/ux-review/r34/r34-390-test.png) · [cross](../../../docs/ux-review/r34/r34-cross.png) · [related-test](../../../docs/ux-review/r34/r34-related-test.png) · [isolated-test](../../../docs/ux-review/r34/r34-isolated-test.png) · [worker-wide](../../../docs/ux-review/r34/r34-worker-wide.png) · [worker-phone](../../../docs/ux-review/r34/r34-worker-phone.png)

18080 2026-12-30 13:12:04 +08:00 R34 127908 -> 84248 assets/index-OpMcP_tL.js assets/index-BYFROBrV.css jar=6034FF3A907A4D8AAC176F75772641112F361AB2F60B12ADE78435CFCD78DADE catalog=85,89 gapMs=1038 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 35 輪

R34 的主站與隔離站經獨立複驗。R35 以相同來源和使用者條件重現、修復巡檢誤篩，切至離線庫由 0 筆恢復 3 筆。保留實際手輸搜尋、原作業、已展開組件與鍵盤焦點。20 組件概覽拆分診斷及作業欄，統一失敗狀態及實時集成作業用語。補足 Cron、編碼和輪詢範圍。對話框預設保留，新增 platform-ui/tests/workspace.browser.mjs 並於重啟後用全新隔離頁執行成功。QA 首版計數包含表頭，改數 article 資料列後核對 1 筆指定目標與 3 筆離線資產。

前端 71 項與建置、Maven 60 項與打包通過。重啟後 38 份 JS/CSS 一致，健康 UP、授權與雙心跳通過。部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程 14/10/14/14/9/10/5/4/4/9。長連線名在手機需換行，觸控時輪詢提示較難發現。未量測壓力下延遲，合成 Doris 無有效連線，沒有測試真實作業發佈。保留 9.4 和本版獨立複驗。

[七模組操作矩陣](../../../docs/ux-review/r35/matrix.md) · [arrive-before](../../../docs/ux-review/r35/r35-arrive-before.png) · [arrive-after](../../../docs/ux-review/r35/r35-arrive-after.png) · [switch-before](../../../docs/ux-review/r35/r35-switch-before.png) · [switch-fresh](../../../docs/ux-review/r35/r35-switch-fresh.png) · [switch-after](../../../docs/ux-review/r35/r35-switch-after.png) · [clear](../../../docs/ux-review/r35/r35-clear.png) · [return](../../../docs/ux-review/r35/r35-return.png) · [back-component](../../../docs/ux-review/r35/r35-back-component.png) · [status-before](../../../docs/ux-review/r35/r35-status-before.png) · [status-after](../../../docs/ux-review/r35/r35-status-after.png) · [list-before](../../../docs/ux-review/r35/r35-list-before.png) · [list-after](../../../docs/ux-review/r35/r35-list-after.png) · [small-before](../../../docs/ux-review/r35/r35-small-before.png) · [small-after](../../../docs/ux-review/r35/r35-small-after.png) · [ops-mobile](../../../docs/ux-review/r35/r35-ops-mobile.png) · [id-before](../../../docs/ux-review/r35/r35-id-before.png) · [id-after](../../../docs/ux-review/r35/r35-id-after.png) · [schedule-before](../../../docs/ux-review/r35/r35-schedule-before.png) · [schedule-after](../../../docs/ux-review/r35/r35-schedule-after.png) · [dev-phone-before](../../../docs/ux-review/r35/r35-dev-phone-before.png) · [dev-phone-after](../../../docs/ux-review/r35/r35-dev-phone-after.png) · [confirm](../../../docs/ux-review/r35/r35-confirm.png) · [discard-phone](../../../docs/ux-review/r35/r35-discard-phone.png) · [retained](../../../docs/ux-review/r35/r35-retained.png)

18080 2026-12-30 13:21:48 +08:00 R35 84248 -> 14568 assets/index-DUr-96mA.js assets/index-DCSYzlhY.css jar=6034FF3A907A4D8AAC176F75772641112F361AB2F60B12ADE78435CFCD78DADE catalog=85,89 gapMs=769 /ops JS CSS hashes health csrf auth rbac jobs OK

補驗 375×812 四語長名確認框。簡中、英文使用亮色，日文、繁中使用暗色，均能取消回焦，無橫向溢出或丟稿。詳見本輪矩陣。


### 第 29 至 35 輪獨立複驗及隔離站回收

獨立複驗者回報 R35 主站 38 檔、七模組、字體、#5 切至離線庫三筆、ledger 搜尋往返與清除、單稿預設保留與 Esc 回焦、#2 跨範圍提示及心跳通過。舊版 QA34 原生確認也已復原。以下回收及主站檢查由開發端執行。

2026-12-30 13:26（台北）核對本批專用環境、程序及連線後回收。最終合成資料為 2 環境、2 帳號、20 集群、5 資產、504 任務（502 草稿、2 啟用）、3 次成功試跑及 3 次嘗試、5 項特徵草稿待複查、12 筆合成終態作業（5 失敗、7 完成）。正式特徵、作業提交嘗試、補數據批次均 0。

使用本批測試框架自己的停止流程，正常退出碼 0。127.0.0.1 的 QA 56472、Worker 64878 及專用 MySQL 64863 均已停止，專用 schema 查得 0，合成帳號隨庫回收，臨時登入說明已刪除。保留驗收證據和原有服務。

主站 18080 保持 PID 14568，健康 UP，38 份 JS/CSS 一致，V6 遷移及角色、預設環境檢查通過。13:27:57 與 13:28:04 取樣，#13 及 #14 均 RUNNING 且兩次心跳時間有推進。原庫仍為 V4。另行執行的切庫前 ready 要求舊庫零連線，因 10 條 Sleep 未過，並未進行切庫。日常 verify 通過，未中斷其他連線。原規格 9.4 保持開放。


## 第 36 輪

R35 同版全新回環 QA。20 個組件、503 個離線任務、12 筆合成終態作業。收起流程與跨頁說明，行動版將綁定與探測放在作業詳情，清單優先顯示作業狀態、已知失敗類型、下一步與更新時間。375×812 首列上移 152px，第一列高度由 156 降至 117px，四語完整列 2 → 4（改前採繁中）。

前端 72 項、Maven 60 項、建置通過。38 份資產、健康、授權、#13 與 #14 心跳已核對。部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程 14/10/14/14/9/10/5/4/4/9。只歸類有明確訊息的故障，未知原因仍需查看原始詳情。手機查綁定需展開，未實測高負載或真實故障修復。保留 9.4，接續瀏覽集群故障及查詢上下文。

[七模組操作矩陣](../../../docs/ux-review/r36/matrix.md) · [mobile-before](../../../docs/ux-review/r36/r36-mobile-before.png) · [mobile-after](../../../docs/ux-review/r36/r36-mobile-after.png) · [wide-before](../../../docs/ux-review/r36/r36-wide-before.png) · [wide-after](../../../docs/ux-review/r36/r36-wide-after.png) · [detail-before](../../../docs/ux-review/r36/r36-detail-before.png) · [detail-after](../../../docs/ux-review/r36/r36-detail-after.png) · [long](../../../docs/ux-review/r36/r36-long.png) · [long-detail](../../../docs/ux-review/r36/r36-long-detail.png) · [en-after](../../../docs/ux-review/r36/r36-en-after.png) · [ja-after](../../../docs/ux-review/r36/r36-ja-after.png) · [zh-CN-after](../../../docs/ux-review/r36/r36-zh-CN-after.png) · [zh-TW-after](../../../docs/ux-review/r36/r36-zh-TW-after.png) · [create](../../../docs/ux-review/r36/r36-create.png) · [flow](../../../docs/ux-review/r36/r36-flow.png)

18080 2026-12-30 13:57:17 +08:00 R36 14568 -> 128060 assets/index-CySRmMf8.js assets/index-sUJd23oS.css jar=6034FF3A907A4D8AAC176F75772641112F361AB2F60B12ADE78435CFCD78DADE catalog=85,89 gapMs=877 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 37 輪

R36 獨立複驗通過。R37 重整清單時卸載舊連線與結果，保留相同授權範圍內的手寫內容和資料庫上下文；舊請求取消且不得覆蓋最新清單。手機收合庫表，分類標示重新整理與重試，Kafka 初次錯誤就地顯示。清單變更用 platform-ui/tests/explorer.browser.mjs 於獨立 QA 分頁模擬，未改真實配置。

前端 72、後端 60、建置通過，38 份資產一致，健康 UP、授權、#13 與 #14 心跳正常。部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程 14/10/14/14/9/10/5/4/4/9。清單刷新會清除查詢結果、頁內歷史與表結構。未驗實際撤銷帳號或分散式壓力，清單異序為受控前端回歸。接續手機角色授權查核。

[七模組操作矩陣](../../../docs/ux-review/r37/matrix.md) · [mobile-before](../../../docs/ux-review/r37/r37-mobile-before.png) · [mobile-after](../../../docs/ux-review/r37/r37-mobile-after.png) · [wide-before](../../../docs/ux-review/r37/r37-wide-before.png) · [wide-after](../../../docs/ux-review/r37/r37-wide-after.png) · [retry-before](../../../docs/ux-review/r37/r37-retry-before.png) · [retry-after](../../../docs/ux-review/r37/r37-retry-after.png) · [open](../../../docs/ux-review/r37/r37-open.png) · [missing](../../../docs/ux-review/r37/r37-missing.png) · [failed](../../../docs/ux-review/r37/r37-failed.png) · [restored](../../../docs/ux-review/r37/r37-restored.png) · [hbase](../../../docs/ux-review/r37/r37-hbase.png)

18080 2026-12-30 14:03:43 +08:00 R37 128060 -> 123464 assets/index-eyNQ6eBj.js assets/index-BxcEHjNa.css jar=6034FF3A907A4D8AAC176F75772641112F361AB2F60B12ADE78435CFCD78DADE catalog=85,89 gapMs=822 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 38 輪

R37 獨立複驗通過。R38 依角色檢視直接授權、角色是否啟用與全域資源狀態，手機合併同碼按鈕與 API 查核，管理動作收合，確認流程共用。全程未改動授權。前端 73 項及 Maven 60 項通過，建置與 38 份資產、健康、授權及 #13、#14 心跳已核對。部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程 14/10/14/14/9/10/5/4/4/9。手機逐角色切換，未壓測大型權限目錄、未用真實帳權送出或撤銷權限。接續 SQL 取消判定與重試風險。

[七模組操作矩陣](../../../docs/ux-review/r38/matrix.md) · [375-before](../../../docs/ux-review/r38/r38-375-before.png) · [375-after](../../../docs/ux-review/r38/r38-375-after.png) · [390-before](../../../docs/ux-review/r38/r38-390-before.png) · [390-after](../../../docs/ux-review/r38/r38-390-after.png) · [wide-before](../../../docs/ux-review/r38/r38-wide-before.png) · [wide-after](../../../docs/ux-review/r38/r38-wide-after.png) · [super](../../../docs/ux-review/r38/r38-super.png) · [global](../../../docs/ux-review/r38/r38-global.png) · [zh-TW-375](../../../docs/ux-review/r38/r38-zh-TW-375.png) · [zh-TW-390](../../../docs/ux-review/r38/r38-zh-TW-390.png) · [zh-CN-375](../../../docs/ux-review/r38/r38-zh-CN-375.png) · [zh-CN-390](../../../docs/ux-review/r38/r38-zh-CN-390.png) · [en-375](../../../docs/ux-review/r38/r38-en-375.png) · [en-390](../../../docs/ux-review/r38/r38-en-390.png) · [ja-375](../../../docs/ux-review/r38/r38-ja-375.png) · [ja-390](../../../docs/ux-review/r38/r38-ja-390.png)

18080 2026-12-30 14:08:05 +08:00 R38 123464 -> 88740 assets/index-tSllkXFW.js assets/index-DTxE6fhL.css jar=6034FF3A907A4D8AAC176F75772641112F361AB2F60B12ADE78435CFCD78DADE catalog=85,89 gapMs=1012 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 39 輪

R38 獨立複驗通過。R39 重建隔離站及臨時 Worker，終態不等同遠端停止。SQL 子程序需取消請求、控制連線送出及確認、目標查詢驅動中斷回報，Hive 另查操作狀態。監督程序不確定時保留 KILLED 或 TIMEOUT 及 SQL_CANCEL_UNCONFIRMED。本機隔離 MySQL #3 驗到前句及未確認警告。

Worker 55、前端 73、Maven 60 項通過。獨立真 Doris 兩次未通過，來源位址尾碼需另修，不能以測試數取代。獨立 Spark Thrift 曾於 KILLED 後仍執行 448ms。已將新舊節點重試保護列入 R40。原業務 Worker 未替換。38 份資產、健康及雙心跳通過。部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程 14/10/14/13/7/9/5/4/3/8。真機分類仍漏報，取消不能證明先前寫入已回滾，9.4 尚未結案。

[七模組操作矩陣](../../../docs/ux-review/r39/matrix.md) · [run-before](../../../docs/ux-review/r39/r39-run-before.png) · [run-after](../../../docs/ux-review/r39/r39-run-after.png) · [studio-before](../../../docs/ux-review/r39/r39-studio-before.png) · [studio-after](../../../docs/ux-review/r39/r39-studio-after.png) · [pair](../../../docs/ux-review/r39/r39-pair.png)

18080 2026-12-30 14:15:36 +08:00 R39 88740 -> 99524 assets/index-DKkIbeT7.js assets/index-DTxE6fhL.css jar=6034FF3A907A4D8AAC176F75772641112F361AB2F60B12ADE78435CFCD78DADE catalog=85,89 gapMs=977 /ops JS CSS hashes health csrf auth rbac jobs OK

## 第 40 輪 · Doris 訊息判讀

獨立實機兩次取消在 R39 均未認出 FE 的來源位址尾碼，詳見 [原始複驗](../../../docs/ux-review/lab-olap36/R39.md)。保留同次 KILL 發送、回應與引擎中斷三項檢查，僅增加精確數字 IP 與合法埠解析，不記錄位址。SQL 子集 12 項、完整 Worker 56 項通過。實機複跑另記。正式 Worker 未替換。

R40 後端先驗。獨立 [兩次 FE 實測](../../../docs/ux-review/lab-olap36/R40.md) 均正確區分取消與缺表。控制面收到 TIMEOUT 只採信同派發有序雙證據，明示未確認或紀錄衝突均停止自動重試。既有權限拒絕、版本、冪等、次數及取消狀態限制保留。Maven 74 項通過（調度 18、任務 4、血緣 52），含分頁、前次證據不可沿用、舊版空原因、負向對照及非 SQL。尚未解決已完成語句的重播風險，列入 R41。


## 第 40 輪

環境 56472 僅以專用 TLS MySQL 來源 #22 執行 SELECT 1 與 SELECT SLEEP(8)。#516 v1 經一次單日補算形成 #4，TIMEOUT 且無遠端中止確認，超過重試間隔仍只有一次派發。#3 原試跑保留。重跑與失敗批次確認均以 Esc 取消。設定增加重試上限及作者聲明，警示先前成功的寫入不保證回滾。前端 74、Java 74、Worker 56，建置完成。部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程 13/9/13/13/8/9/4/4/4/9。確認對話仍擠成單段，未重測手機全流程。獨立 V6 回放對照發現明確取消後仍有可能重播先前完成的語句，Hive affected 0 也有風險，R41 優先處理。外部全鏈路 9.4 未關閉。

[七模組操作矩陣](../../../docs/ux-review/r40/matrix.md) · [rules-before](../../../docs/ux-review/r40/r40-rules-before.png) · [rules-after](../../../docs/ux-review/r40/r40-rules-after.png) · [run-before](../../../docs/ux-review/r40/r40-run-before.png) · [run-after](../../../docs/ux-review/r40/r40-run-after.png) · [detail](../../../docs/ux-review/r40/r40-detail.png) · [review](../../../docs/ux-review/r40/r40-review.png) · [batch](../../../docs/ux-review/r40/r40-batch.png)

18080 2026-12-30 14:26:33 +08:00 R40 99524 -> 125780 assets/index-feWEzuLm.js assets/index-DTxE6fhL.css jar=4A50697B60772CAD03A8B802564A42ADEDD97D2189C915CDEA865E9DF5563868 catalog=85,89 gapMs=1023 /ops JS CSS hashes health csrf auth rbac jobs OK

R41 調度修正。R40 的獨立重播測試中 4 組多語句仍會第二次派發。改以同一派發的完整語句完成事件判斷，零列也記為可能已寫入。實例附 SQL_PARTIAL_EXECUTION 與原因，保留原日誌及終態。SchedulerTest 24、BatchTest 9 項通過。

R41 服務端。批次清單依當前環境統計 FAILED 和 TIMEOUT 的數量、最早與最晚業務時間、任務數、已知前序完成與停止未確認的數量，兩種風險可以重疊。預覽提供實際選用版本。送出重試時新介面傳入核對筆數，伺服器重算比對，舊客戶端無 expected 仍沿用原契約。沒有修改 V6 結構。Maven 90 項通過，獨立組另跑 128+8，6 組僅一次、2 組單句維持可重試。


## 第 41 輪

[實機對照](../../../docs/ux-review/lab-hs36/R39.md) 有完成語句、逾時確認後重送仍重複寫入。隔離站以兩條唯讀 SQL 驗證 #517 v1、#5、批次 #2，未執行手動重跑。批次縮排避免橫捲，集中風險及版本、業務時間，最後一步以新按鈕及核對勾選防連按。前端 75、Java 90 項通過。無日誌及部分資料範圍由元件和後端測試覆蓋，瀏覽器使用合成管理身份。部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程 14/9/14/14/9/9/5/4/4/9。歷史紀錄未回填前序風險，0 項標記無法推論已回滾。實例技術碼仍偏長，未以十萬筆量測聚合時間。下一輪處理作業與來源的定位和返回。

[七模組操作矩陣](../../../docs/ux-review/r41/matrix.md) · [list-before](../../../docs/ux-review/r41/r41-list-before.png) · [list-after](../../../docs/ux-review/r41/r41-list-after.png) · [review-before](../../../docs/ux-review/r41/r41-review-before.png) · [review-after](../../../docs/ux-review/r41/r41-review-after.png) · [batch-before](../../../docs/ux-review/r41/r41-batch-before.png) · [batch-after](../../../docs/ux-review/r41/r41-batch-after.png) · [detail-combined](../../../docs/ux-review/r41/r41-detail-combined.png) · [review-combined](../../../docs/ux-review/r41/r41-review-combined.png) · [batch-combined](../../../docs/ux-review/r41/r41-batch-combined.png) · [desktop](../../../docs/ux-review/r41/r41-desktop.png)

18080 2026-12-30 14:34:30 +08:00 R41 125780 -> 100832 assets/index-BmMtqqu6.js assets/index-Ci1_u7LP.css jar=811B1B0FFEBAF2367944CCC1A20C710FDF82987E4431ED5751F237935070F2C9 catalog=85,89 gapMs=997 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 42 輪

從計算作業依環境授權、ID、方向與資產類型建立檢視入口，資產頁再比對 ID 與編碼。無實例識別碼時移除空詳情。390、375、1366 實測 #1 → #92／#5 → 返回，保留失敗、最近更新與展開焦點。桌面初次斷言誤把表頭算作資料列，改計 article.asset-row 後四條往返均確認只有一筆。切換環境後清空。前端 76、Java 90 通過，沿用 R41 相同 JAR。部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

另核對 [兩次 Doris 真機調度](../../../docs/ux-review/lab-olap41/R41.md) 已提交第一筆後缺表只寫入一次，普通首句失敗仍重試。此為隔離單節點，不關閉 9.4。QA 目前 506 個任務、5 個實例、5 筆派發、2 個補算批次、12 個合成計算作業，無新增特徵或 Flink 提交。保留至獨立複驗通知。

視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程 14/9/14/14/9/9/5/4/4/9。已知資產頁仍顯示 UNKNOWN 及總數，下一輪應統一最近探測文案並展示符合數／總數。未測大規模併發或真實身分撤權。

[七模組操作矩陣](../../../docs/ux-review/r42/matrix.md) · [job-before](../../../docs/ux-review/r42/r42-job-before.png) · [job-after](../../../docs/ux-review/r42/r42-job-after.png) · [bindings-before](../../../docs/ux-review/r42/r42-bindings-before.png) · [bindings-source](../../../docs/ux-review/r42/r42-bindings-source.png) · [asset-source](../../../docs/ux-review/r42/r42-asset-source.png) · [return-source](../../../docs/ux-review/r42/r42-return-source.png) · [asset-sink](../../../docs/ux-review/r42/r42-asset-sink.png) · [return-sink](../../../docs/ux-review/r42/r42-return-sink.png) · [desktop-before](../../../docs/ux-review/r42/r42-desktop-before.png) · [desktop-after](../../../docs/ux-review/r42/r42-desktop-after.png) · [asset-wide](../../../docs/ux-review/r42/r42-asset-wide.png) · [return-wide](../../../docs/ux-review/r42/r42-return-wide.png) · [asset-small](../../../docs/ux-review/r42/r42-asset-small.png) · [return-small](../../../docs/ux-review/r42/r42-return-small.png) · [filter](../../../docs/ux-review/r42/r42-filter.png) · [scope](../../../docs/ux-review/r42/r42-scope.png) · [reset](../../../docs/ux-review/r42/r42-reset.png)

18080 2026-12-30 14:39:19 +08:00 R42 100832 -> 129112 assets/index-CPt3m4n4.js assets/index-DghLsigM.css jar=811B1B0FFEBAF2367944CCC1A20C710FDF82987E4431ED5751F237935070F2C9 catalog=85,89 gapMs=1001 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 43 輪

重現四語指定 #5、篩選 Doris 或查無資料仍只顯示 5 的問題。標題改以可見範圍的符合數／總數呈現。改用「指定資產」，探測和註冊分開，與作業頁共用探測狀態翻譯，保留技術碼、輸出用途及鍵盤定位。四語檢查 375 或 390 的符合數、輸入、輸出、明確返回、瀏覽器返回、原搜尋與文件寬。桌面空環境顯示 0/0，無匹配 0/5。前端 77、Java 90 項通過，沿用 R41 後端。部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程 14/9/14/14/9/10/5/4/4/9。日文窄屏返回清單按鈕換至次行，未被遮擋。實機走查以未知探測為主，其餘狀態使用單元測試，未變更真實集群。此批最後一版，依要求暫留隔離站供獨立複驗；9.4 仍開放。

[七模組操作矩陣](../../../docs/ux-review/r43/matrix.md) · [zh-TW-sink-before](../../../docs/ux-review/r43/r43-zh-TW-sink-before.png) · [zh-TW-sink-after](../../../docs/ux-review/r43/r43-zh-TW-sink-after.png) · [zh-TW-empty-before](../../../docs/ux-review/r43/r43-zh-TW-empty-before.png) · [zh-TW-empty-after](../../../docs/ux-review/r43/r43-zh-TW-empty-after.png) · [zh-TW-doris-before](../../../docs/ux-review/r43/r43-zh-TW-doris-before.png) · [zh-TW-doris-after](../../../docs/ux-review/r43/r43-zh-TW-doris-after.png) · [zh-TW-input-before](../../../docs/ux-review/r43/r43-zh-TW-input-before.png) · [zh-TW-input-after](../../../docs/ux-review/r43/r43-zh-TW-input-after.png) · [zh-TW-restore-after](../../../docs/ux-review/r43/r43-zh-TW-restore-after.png) · [zh-CN-sink-before](../../../docs/ux-review/r43/r43-zh-CN-sink-before.png) · [zh-CN-sink-after](../../../docs/ux-review/r43/r43-zh-CN-sink-after.png) · [zh-CN-empty-before](../../../docs/ux-review/r43/r43-zh-CN-empty-before.png) · [zh-CN-empty-after](../../../docs/ux-review/r43/r43-zh-CN-empty-after.png) · [zh-CN-doris-before](../../../docs/ux-review/r43/r43-zh-CN-doris-before.png) · [zh-CN-doris-after](../../../docs/ux-review/r43/r43-zh-CN-doris-after.png) · [zh-CN-input-before](../../../docs/ux-review/r43/r43-zh-CN-input-before.png) · [zh-CN-input-after](../../../docs/ux-review/r43/r43-zh-CN-input-after.png) · [zh-CN-restore-after](../../../docs/ux-review/r43/r43-zh-CN-restore-after.png) · [en-sink-before](../../../docs/ux-review/r43/r43-en-sink-before.png) · [en-sink-after](../../../docs/ux-review/r43/r43-en-sink-after.png) · [en-empty-before](../../../docs/ux-review/r43/r43-en-empty-before.png) · [en-empty-after](../../../docs/ux-review/r43/r43-en-empty-after.png) · [en-doris-before](../../../docs/ux-review/r43/r43-en-doris-before.png) · [en-doris-after](../../../docs/ux-review/r43/r43-en-doris-after.png) · [en-input-before](../../../docs/ux-review/r43/r43-en-input-before.png) · [en-input-after](../../../docs/ux-review/r43/r43-en-input-after.png) · [en-restore-after](../../../docs/ux-review/r43/r43-en-restore-after.png) · [ja-sink-before](../../../docs/ux-review/r43/r43-ja-sink-before.png) · [ja-sink-after](../../../docs/ux-review/r43/r43-ja-sink-after.png) · [ja-empty-before](../../../docs/ux-review/r43/r43-ja-empty-before.png) · [ja-empty-after](../../../docs/ux-review/r43/r43-ja-empty-after.png) · [ja-doris-before](../../../docs/ux-review/r43/r43-ja-doris-before.png) · [ja-doris-after](../../../docs/ux-review/r43/r43-ja-doris-after.png) · [ja-input-before](../../../docs/ux-review/r43/r43-ja-input-before.png) · [ja-input-after](../../../docs/ux-review/r43/r43-ja-input-after.png) · [ja-restore-after](../../../docs/ux-review/r43/r43-ja-restore-after.png) · [wide](../../../docs/ux-review/r43/r43-wide.png) · [zero](../../../docs/ux-review/r43/r43-zero.png)

18080 2026-12-30 14:45:35 +08:00 R43 129112 -> 116964 assets/index-Bugn3Mnu.js assets/index-DghLsigM.css jar=811B1B0FFEBAF2367944CCC1A20C710FDF82987E4431ED5751F237935070F2C9 catalog=85,89 gapMs=1005 /ops JS CSS hashes health csrf auth rbac jobs OK

### R43 獨立驗收與回收

2026-12-30 14:49（台北）。獨立審查完成，375px 篩選、無匹配、清除、指定 #85 與 #5、回程及焦點均通過。另執行離線調度模組全套 129 項，無失敗、無跳過。R39 至 R43 功能與矩陣分別見 6914ec6、86bd8ee、d848907、e179478、007a200。

回收前查得合成任務 506、實例及派發各 5、補算 2、活動實例 0、計算作業 12、正式特徵與計算作業提交均為 0。由原驗收程序正常結束（退出碼 0）。回環 QA 56472、測試 Worker 50902 及臨時 MySQL 50895 均無監聽，對應程序已退出。專用 schema 查詢為 0，含 R39 額外身分在內的三個合成身分隨庫移除。臨時資料及 TLS 目錄、登入說明與停止標記不存在。

保留本機 MySQL 3306、V4 與持久 V6。主站 R43 未再重啟，PID 116964，/ops 實際載入 index-Bugn3Mnu.js 與 index-DghLsigM.css，39 份檔案逐位元相符，健康 UP。#13、#14 均 RUNNING，心跳由 14:48:52 前進到 14:49:03。9.4 仍開放。


## 第 44 輪

R43 的日文來源需 75 px、只有 67 px，切換模組會替換第五項。R44 日文短標籤 38/38 px，固定入口加更多，375/390 第五格分別位於 x299/311，高 52 px。完整頁名留在頁首。移除選單難解讀的執行中計數。檢視前後圖確認桌面作業表與導覽空間不變。前端 77 項及建置、Java 129 項通過，含 128 種導航授權組合。隔離站有 20 組件、12 作業、503 任務。主站 #13、#14 心跳仍更新。部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程 14/9/14/14/9/9/5/4/4/9。短標籤仍需完整頁名，低頻入口多一步，尚缺低階實機、完整鍵盤讀屏與故障環境驗證。下一步修正特徵依賴跳轉及唯讀指引。原 9.4 保留。

[七模組操作矩陣](../../../docs/ux-review/r44/matrix.md) · [ja-before](../../../docs/ux-review/r44/r44-ja-before.png) · [ja-after](../../../docs/ux-review/r44/r44-ja-after.png) · [admin-before](../../../docs/ux-review/r44/r44-admin-before.png) · [admin-after](../../../docs/ux-review/r44/r44-admin-after.png) · [menu-after](../../../docs/ux-review/r44/r44-menu-after.png) · [wide-before](../../../docs/ux-review/r44/r44-wide-before.png) · [wide-after](../../../docs/ux-review/r44/r44-wide-after.png) · [en-before](../../../docs/ux-review/r44/r44-en-before.png) · [explorer-after](../../../docs/ux-review/r44/r44-explorer-after.png) · [zh-CN-after](../../../docs/ux-review/r44/r44-zh-CN-after.png) · [zh-TW-after](../../../docs/ux-review/r44/r44-zh-TW-after.png) · [more-current](../../../docs/ux-review/r44/r44-more-current.png)

18080 2026-12-30 15:00:17 +08:00 R44 116964 -> 125392 assets/index-Cy9GRADK.js assets/index-ClQIMbHd.css jar=811B1B0FFEBAF2367944CCC1A20C710FDF82987E4431ED5751F237935070F2C9 catalog=85,89 gapMs=1045 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 45 輪

對照 FeatureScriptGeneratorService 與 CrossSourceMetadataRetriever，精確模板全文比對改為引擎的匯率關鍵字，不再預綁全部維表。明確選取時檢查啟用、實體驗證及欄位。產稿和部署分開，探測未知已翻譯。重看手機截圖後補上停用按鈕及輔助說明。前端四語及回歸 79 項通過並建置，調度 129、特徵 92 通過，AiModelRuntimeConfigTest 的 2 項獨立 MySQL 測試因未提供測試 URL 跳過。重啟沿用 R44 後端，#13、#14 正常。 部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程 14/9/14/14/9/9/5/4/4/9。缺真實匯率表新增與正式部署驗收，沒有實測模型切換，字串比對仍受引擎限制。下一步修正唯讀與模型缺件時的動線。 原 9.4 維持開放。

[七模組操作矩陣](../../../docs/ux-review/r45/matrix.md) · [gate-before](../../../docs/ux-review/r45/r45-gate-before.png) · [gate-after](../../../docs/ux-review/r45/r45-gate-after.png) · [edit-before](../../../docs/ux-review/r45/r45-edit-before.png) · [edit-after](../../../docs/ux-review/r45/r45-edit-after.png) · [assets-before](../../../docs/ux-review/r45/r45-assets-before.png) · [assets-after](../../../docs/ux-review/r45/r45-assets-after.png) · [gate-phone](../../../docs/ux-review/r45/r45-gate-phone.png) · [assets-phone](../../../docs/ux-review/r45/r45-assets-phone.png) · [prefill](../../../docs/ux-review/r45/r45-prefill.png) · [restore](../../../docs/ux-review/r45/r45-restore.png)

18080 2026-12-30 15:08:46 +08:00 R45 125392 -> 68748 assets/index-MCVJ31sZ.js assets/index-DrFy44Dj.css jar=811B1B0FFEBAF2367944CCC1A20C710FDF82987E4431ED5751F237935070F2C9 catalog=85,89 gapMs=1170 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 46 輪

以隔離合成身分實際登入重現空狀態誘導編輯。依按鈕和 API 有效授權提供模板範例、知識庫、模型狀態、歷史紀錄，僅就緒且有權者可編輯對話。檢視前後圖，移除無模型時的編輯框及空操作。前端 79 項、建置、Java 調度 129 與特徵 92 項通過。兩項需指定獨立 MySQL 的模型設定案例跳過。JAR 沿用 R45，#13、#14 心跳更新。 部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程 14/9/14/14/9/9/5/4/4/9。模型就緒僅元件回歸，未送出真對話或正式審核，窄屏仍需捲動閱讀長範例。下一步 HBase 續頁與篩選。 原 9.4 維持開放。

[七模組操作矩陣](../../../docs/ux-review/r46/matrix.md) · [empty-before](../../../docs/ux-review/r46/r46-empty-before.png) · [empty-after](../../../docs/ux-review/r46/r46-empty-after.png) · [templates-before](../../../docs/ux-review/r46/r46-templates-before.png) · [templates-after](../../../docs/ux-review/r46/r46-templates-after.png) · [ai-before](../../../docs/ux-review/r46/r46-ai-before.png) · [ai-after](../../../docs/ux-review/r46/r46-ai-after.png) · [kb-after](../../../docs/ux-review/r46/r46-kb-after.png) · [empty-dev](../../../docs/ux-review/r46/r46-empty-dev.png) · [templates-dev](../../../docs/ux-review/r46/r46-templates-dev.png) · [ai-dev](../../../docs/ux-review/r46/r46-ai-dev.png) · [kb-dev](../../../docs/ux-review/r46/r46-kb-dev.png) · [model](../../../docs/ux-review/r46/r46-model.png)

18080 2026-12-30 15:13:21 +08:00 R46 68748 -> 127608 assets/index-CuFT44r-.js assets/index-BoCeAG19.css jar=811B1B0FFEBAF2367944CCC1A20C710FDF82987E4431ED5751F237935070F2C9 catalog=85,89 gapMs=1003 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 47 輪

整合 495113f。核對原始碼與成品內 8 個頂層 class，確認 RowPageResponse.nextCursor。隔離站 PID 125572 及主站 PID 111576 實際啟動目錄的 platform.jar SHA-256 均為 ca5301f71ab698f131e9d6f0534334dd68a8423a5322aa79077d6ebe20b67edb，保留 R46。QA 真 API 的三項游標錯誤均為 400 INVALID_ARGUMENT。獨立實驗見 [HBase 複驗](../../../docs/ux-review/lab-hbase44/R47.md)，兩次均將 6 修正為 4，續頁正確讀出後兩列。瀏覽器以受控回應檢查 10 次請求、篩選重置、晚到結果及失敗保頁。前端 79 通過，Java 311 通過，模型 MySQL 兩項及 Doris 雙版本一項本輪跳過，獨立審查另報兩個 MySQL 併發案例各跑三次通過。#13、#14 心跳更新。 部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程 13/9/13/13/9/9/4/4/4/9。實機與介面分層驗證，沒有從瀏覽器連通真 HBase。窄屏資訊層次與上一頁列 R50。下一步值班概覽。 原 9.4 維持開放。

[七模組操作矩陣](../../../docs/ux-review/r47/matrix.md) · [cursor-before](../../../docs/ux-review/r47/r47-cursor-before.png) · [cursor-after](../../../docs/ux-review/r47/r47-cursor-after.png) · [binary](../../../docs/ux-review/r47/r47-binary.png) · [error](../../../docs/ux-review/r47/r47-error.png) · [phone](../../../docs/ux-review/r47/r47-phone.png)

18080 2026-12-30 15:20:01 +08:00 R47 127608 -> 111576 assets/index-C3vVDdQS.js assets/index-BoCeAG19.css jar=CA5301F71AB698F131E9D6F0534334DD68A8423A5322AA79077D6EBE20B67EDB catalog=85,89 gapMs=1017 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 48 輪

四個狀態計數優先，沒有樣本就不展示容量、耗時及重複時間警告。作業關聯不推斷組件故障。1366 首版 y344 比基線多一行，複看截圖後把提示移至搜尋旁，回到 y317。375 繁中暗色及 390 日文亮色的首筆異常均上移 124px。前端 79、Java 調度 129、建置通過，JAR 沿用 R47。#13、#14 心跳正常。 部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程 14/9/14/14/9/9/5/4/4/9。樣本與作業 503 另用受控回應，未主動探測真實組件或壓測。下一步處理登出跨身分回跳。 原 9.4 維持開放。

[七模組操作矩陣](../../../docs/ux-review/r48/matrix.md) · [1366-before](../../../docs/ux-review/r48/r48-1366-before.png) · [1366-after](../../../docs/ux-review/r48/r48-1366-after.png) · [1366-unknown-before](../../../docs/ux-review/r48/r48-1366-unknown-before.png) · [1366-unknown-after](../../../docs/ux-review/r48/r48-1366-unknown-after.png) · [390-before](../../../docs/ux-review/r48/r48-390-before.png) · [390-after](../../../docs/ux-review/r48/r48-390-after.png) · [390-unknown-before](../../../docs/ux-review/r48/r48-390-unknown-before.png) · [390-unknown-after](../../../docs/ux-review/r48/r48-390-unknown-after.png) · [375-before](../../../docs/ux-review/r48/r48-375-before.png) · [375-after](../../../docs/ux-review/r48/r48-375-after.png) · [375-unknown-before](../../../docs/ux-review/r48/r48-375-unknown-before.png) · [375-unknown-after](../../../docs/ux-review/r48/r48-375-unknown-after.png) · [detail](../../../docs/ux-review/r48/r48-detail.png) · [back](../../../docs/ux-review/r48/r48-back.png) · [samples](../../../docs/ux-review/r48/r48-samples.png)

18080 2026-12-30 15:25:59 +08:00 R48 111576 -> 106608 assets/index-CAM2KWZy.js assets/index-BrPA1tuU.css jar=CA5301F71AB698F131E9D6F0534334DD68A8423A5322AA79077D6EBE20B67EDB catalog=85,89 gapMs=1018 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 49 輪

主動登出清除舊導向與提示，替換當前歷史項。過期重登只恢復同身分導向，主動開啟受限頁維持拒絕。前端 80、建置、調度 129 通過。主站自驗第一次在環境選單就緒前讀值而斷言失敗，等待概覽組件出現後重跑，保留 default 與原有斷言，七模組通過。沿用 R47 JAR。#13、#14 心跳正常。 部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程 14/9/14/14/9/9/5/4/4/9。會話失效以另一分頁登出驗證，未長時間等待自然到期，未驗外部身分提供者。下一步 HBase 工作區。 原 9.4 維持開放。

[七模組操作矩陣](../../../docs/ux-review/r49/matrix.md) · [home-before](../../../docs/ux-review/r49/r49-home-before.png) · [home-after](../../../docs/ux-review/r49/r49-home-after.png) · [deep](../../../docs/ux-review/r49/r49-deep.png) · [denied](../../../docs/ux-review/r49/r49-denied.png) · [phone](../../../docs/ux-review/r49/r49-phone.png)

18080 2026-12-30 15:30:07 +08:00 R49 106608 -> 124900 assets/index-tJy2BUfl.js assets/index-BrPA1tuU.css jar=CA5301F71AB698F131E9D6F0534334DD68A8423A5322AA79077D6EBE20B67EDB catalog=85,89 gapMs=883 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 50 輪

HBase 工作區改為分欄與窄屏折疊，修正綠色懸停、桌面跨欄與錯誤說明。頁碼、篩選標示、表頭、鍵值、查詢按鈕計算樣式對比暗色 8.52/8.52/10.33/13.64/8.17，亮色 7.14/7.14/13.58/15.39/6.24。沒有 HBase 的 QA 以兩種授權檢查註冊入口。三頁、二進位及複製以瀏覽器協議樣本與隔離剪貼簿檢驗，R47 十次請求回歸亦過。前端 80、建置、調度 129 通過，#13、#14 心跳正常。 部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程 14/9/14/14/9/9/5/4/4/9。真機分層證據見 R47，本輪未接長期 HBase、未改系統剪貼簿或新增叢集。下一步 Kafka 主題及標頭。 原 9.4 維持開放。

[七模組操作矩陣](../../../docs/ux-review/r50/matrix.md) · [none-before](../../../docs/ux-review/r50/r50-none-before.png) · [none-after](../../../docs/ux-review/r50/r50-none-after.png) · [view](../../../docs/ux-review/r50/r50-view.png) · [registry](../../../docs/ux-review/r50/r50-registry.png) · [work-before](../../../docs/ux-review/r50/r50-work-before.png) · [work-after](../../../docs/ux-review/r50/r50-work-after.png) · [phone-before](../../../docs/ux-review/r50/r50-phone-before.png) · [phone-after](../../../docs/ux-review/r50/r50-phone-after.png) · [page2](../../../docs/ux-review/r50/r50-page2.png) · [key](../../../docs/ux-review/r50/r50-key.png) · [failed](../../../docs/ux-review/r50/r50-failed.png) · [light](../../../docs/ux-review/r50/r50-light.png)

18080 2026-12-30 15:37:45 +08:00 R50 124900 -> 117344 assets/index-DA7KnBOo.js assets/index-C3Zl4ZKJ.css jar=CA5301F71AB698F131E9D6F0534334DD68A8423A5322AA79077D6EBE20B67EDB catalog=85,89 gapMs=1003 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 51 輪

整合 a291fd3，鎖定平台 JAR ADBF94B0，核對 3 主類及 kafka 套件所有 class 與編譯結果相符，含 headerEntries。前端 80/80 與建置通過，Maven 323 通過、3 跳過。真實隔離 Kafka 502 不再顯示假 0、建立或錯位的選擇指引，鍵盤重試返回焦點。讀取、消費組與查詢各自防止晚到回應，重複標頭與 null 保序，標示 4 秒及 5,000／200 的取樣界線和標頭截斷可能。隔離瀏覽器受控測試補足空結果、亂序及新舊格式。獨立驗收方另以 KRaft 通過 51 項斷言，見 [真實引擎紀錄](../../../docs/ux-review/lab-kafka49/R51.md)。R50 複驗另記管理跳入返回焦點及註冊術語待改善。下一輪處理金額換算欄位。 部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程 14/9/14/14/9/9/5/4/4/9。合計 91。標頭仍用 JSON，行動版多欄檢索及大資料量未全測，健康叢集的瀏覽器與 KRaft 分層驗證，未測正式發送。 原 9.4 維持開放。

[七模組操作矩陣](../../../docs/ux-review/r51/matrix.md) · [1366-before](../../../docs/ux-review/r51/r51-1366-before.png) · [1366-after](../../../docs/ux-review/r51/r51-1366-after.png) · [1366-error-before](../../../docs/ux-review/r51/r51-1366-error-before.png) · [1366-error-after](../../../docs/ux-review/r51/r51-1366-error-after.png) · [375-before](../../../docs/ux-review/r51/r51-375-before.png) · [375-after](../../../docs/ux-review/r51/r51-375-after.png) · [375-error-before](../../../docs/ux-review/r51/r51-375-error-before.png) · [375-error-after](../../../docs/ux-review/r51/r51-375-error-after.png) · [empty](../../../docs/ux-review/r51/r51-empty.png) · [headers](../../../docs/ux-review/r51/r51-headers.png) · [groups](../../../docs/ux-review/r51/r51-groups.png)

18080 2026-12-30 15:47:40 +08:00 R51 117344 -> 125928 assets/index-BV_uNNiD.js assets/index-DDkohZiS.css jar=ADBF94B0F423F141C057CEBDDB3C9B3738A465F5AF29C06C14D99C21C4A5ADCA catalog=85,89 gapMs=1077 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 52 輪

整合 570d786，B719D0F9 內嵌的 5 個變更主類逐檔核對，前端 81/81、建置及 Java 328 通過、3 跳過。真實隔離站 56472 新增合成元資料 #520 及 #521–523，模擬已登記欄位，回環位址無 HBase 服務。首次 503 由缺失的測試儲存座標造成，補足合成登錄後平台自行檢查 READY，未直接改維護閘。接著 400 OFFLINE_DATASOURCE_REQUIRED，為合成 #92 設定 #85 歷史來源後，產稿成功一次，尚無正式特徵，12 筆既有合成作業。多欄必選，單欄預填，換表及欄位失效不沿用。請求及摘要快照均為 usd_rate，Groovy、Python 同欄，改選後舊稿不可確認。已揭示即時缺值增量 0 與快取可能滯後。獨立實驗 [HBase 與 H2](../../../docs/ux-review/lab-lookup52/R52.md) 驗證欄位對調曾造成 39 變 130，修訂後四組均 39，沒有重算歷史資料。下一輪驗證工作區高度。 部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程 14/9/14/14/9/9/5/4/4/9。合計 91。欄位名稱仍需人工確認業務含義，未對實際業務介接部署或線上重算。 原 9.4 維持開放。

[七模組操作矩陣](../../../docs/ux-review/r52/matrix.md) · [1366-before](../../../docs/ux-review/r52/r52-1366-before.png) · [1366-after](../../../docs/ux-review/r52/r52-1366-after.png) · [375-before](../../../docs/ux-review/r52/r52-375-before.png) · [375-after](../../../docs/ux-review/r52/r52-375-after.png) · [review-phone](../../../docs/ux-review/r52/r52-review-phone.png) · [review](../../../docs/ux-review/r52/r52-review.png) · [stale](../../../docs/ux-review/r52/r52-stale.png)

18080 2026-12-30 15:54:44 +08:00 R52 125928 -> 54136 assets/index-eHUazs-j.js assets/index-DDkohZiS.css jar=B719D0F917293651F58643E47F9F0CF7F8C3E2E783FD762073FB00D5F85CEBD1 catalog=85,89 gapMs=1021 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 53 輪

Edge 在 56472 用 #85，輸入 INSERT 至 bdp_demo.qa49_sales_total，點用寫入表命名及採用，開全寬平台側欄、目錄、基本設定。舊版聚焦預覽時三種桌面文件高度 834、966、786，捲動 66px，模組按鈕 y=0 被 56px 頁首遮住。現在高度 768、900、720，捲動 0，導覽 y=66，預覽底緣 757、889、709。三種編輯器 552×450、626×582、466×402，1366 舊版 552×472 中 22px 改給可見導覽，減少操作列換行。1920 編輯器 1106×762。四種桌面收展、調整、專注與還原均保留未存 SQL。375 手機及側欄獨立捲動通過。前端 81 測試及建置、Java 調度 129 通過。R52 獨立複驗後兩筆合成草稿摘要與請求均 usd_rate，0 正式特徵、12 筆作業，留待本批回收。下一輪改善管理註冊流程。 部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程 14/9/14/15/9/9/5/4/4/9。合計 92。未測所有縮放比例與非常短視窗，手機維持切頁，長 SQL 可在編輯器內捲動。 原 9.4 維持開放。

[七模組操作矩陣](../../../docs/ux-review/r53/matrix.md) · [1366-before](../../../docs/ux-review/r53/r53-1366-before.png) · [1366-after](../../../docs/ux-review/r53/r53-1366-after.png) · [1440-before](../../../docs/ux-review/r53/r53-1440-before.png) · [1440-after](../../../docs/ux-review/r53/r53-1440-after.png) · [1280-before](../../../docs/ux-review/r53/r53-1280-before.png) · [1280-after](../../../docs/ux-review/r53/r53-1280-after.png) · [1920-after](../../../docs/ux-review/r53/r53-1920-after.png) · [resized](../../../docs/ux-review/r53/r53-resized.png) · [max](../../../docs/ux-review/r53/r53-max.png) · [sides](../../../docs/ux-review/r53/r53-sides.png) · [phone](../../../docs/ux-review/r53/r53-phone.png)

18080 2026-12-30 15:59:15 +08:00 R53 54136 -> 26728 assets/index-usWVGBKb.js assets/index-DDkohZiS.css jar=B719D0F917293651F58643E47F9F0CF7F8C3E2E783FD762073FB00D5F85CEBD1 catalog=85,89 gapMs=1004 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 54 輪

HBase 註冊保留原資料契約、授權、密鑰處理與驗證，環境與身份、主機清單優先。長版技術資料可展開，Kerberos 單獨標記為實驗性。註冊對話框先聚焦代碼，Esc 返回註冊，管理與瀏覽可雙向回焦。四語按鍵操作、未配置與已配置、兩種主題、超限提示均已驗。#520 為 R52 合成登錄，保持原狀。瀏覽端受控空清單與實際 QA 清單分開測試，不聲稱完成叢集實際連線。未註冊或更動真實集群。字體預覽跨斷點取消由 BODY 修為可見入口，還原 UI 與程式碼字體。前端 81 項、建置、Java 調度 129 項通過。 部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程 14/9/14/14/9/9/5/4/4/9。合計 91。其他插件仍保留各自描述，未實測實體行動鍵盤、KDC、註冊寫入或探測。 原 9.4 維持開放。

[七模組操作矩陣](../../../docs/ux-review/r54/matrix.md) · [375-before](../../../docs/ux-review/r54/r54-375-before.png) · [375-after](../../../docs/ux-review/r54/r54-375-after.png) · [390-after](../../../docs/ux-review/r54/r54-390-after.png) · [ja-after](../../../docs/ux-review/r54/r54-ja-after.png) · [1366-before](../../../docs/ux-review/r54/r54-1366-before.png) · [desktop-after](../../../docs/ux-review/r54/r54-desktop-after.png) · [1366-after](../../../docs/ux-review/r54/r54-1366-after.png) · [arrival-before](../../../docs/ux-review/r54/r54-arrival-before.png) · [arrival-after](../../../docs/ux-review/r54/r54-arrival-after.png) · [return](../../../docs/ux-review/r54/r54-return.png) · [advanced](../../../docs/ux-review/r54/r54-advanced.png)

18080 2026-12-30 16:09:32 +08:00 R54 26728 -> 125052 assets/index-DnsYnjKJ.js assets/index-CWHeUOnX.css jar=B719D0F917293651F58643E47F9F0CF7F8C3E2E783FD762073FB00D5F85CEBD1 catalog=85,89 gapMs=1073 /ops JS CSS hashes health csrf auth rbac jobs OK


## R44–54 隔離環境結案

R54 獨立七模組與 #520 的實際管理入口複驗完成。2026-12-30 16:13 台北時間，由本批啟動器回收 56472、52769、52766 及專用資料庫。已確認埠關閉、測試資料無殘留，主站 PID 125052、38 個資產、V6 與兩筆作業心跳正常。批次刪除建置快取遭自動核准審查拒絕，僅留下 17 組未啟動的套件，詳見[收尾紀錄](../../../docs/ux-review/r54/matrix.md)。保留 R54 等候後續排程，未啟動 R55。原 9.4 仍待授權真實集群完整驗收。


## 第 55 輪

R55 已完成。隔離服務層先重現 3 個拒絕失效，修正後 7 組回歸全過。b40ba98 在既有環境、擁有者與腳本授權下共用修改和確認檢查，防止舊多欄草稿在改腳本時把首欄誤當人工選擇。單欄吻合和明選欄位僅改順序仍可用，既有發佈與回補行為不變。2f2e3aa 將缺匯率時換算金額為 0 的影響前移，保留公式。375 四語警告下緣 314–383 px，鍵盤可返回原欄位。真實隔離 GET 與 PUT 409 後另產新稿，原稿仍 r1。確認拒絕介面採瀏覽器攔截，未對真服務送出確認。

前端 82 通過，後端 335 通過、3 跳過，建置成功。部署 JAR 內兩個變更類別與建置結果逐位元一致。16:31:35 只切換 18080 一次，38 份 JS/CSS 驗證相符。V4 保留、V6 健康 UP，#13、#14 持續 RUNNING，16:31:51 兩者心跳均在 15 秒內。56472 同版保留供獨立複驗，未啟動下一版。下一步等候跨引擎對照交接。 部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程 14/9/14/14/9/9/5/4/4/9。手機仍有英文生成名稱與技術條件，無可用模型的端到端驗證、正式負載量測及真實確認，跨引擎金額一致性仍待獨立回歸。 原 9.4 維持開放。

[七模組操作矩陣](../../../docs/ux-review/r55/matrix.md) · [375-before](../../../docs/ux-review/r55/r55-375-before.png) · [1366-before](../../../docs/ux-review/r55/r55-1366-before.png) · [375-after](../../../docs/ux-review/r55/r55-375-after.png) · [1366-after](../../../docs/ux-review/r55/r55-1366-after.png) · [zh-CN](../../../docs/ux-review/r55/r55-zh-CN.png) · [en](../../../docs/ux-review/r55/r55-en.png) · [ja](../../../docs/ux-review/r55/r55-ja.png) · [blocked](../../../docs/ux-review/r55/r55-blocked.png) · [legacy](../../../docs/ux-review/r55/r55-legacy.png) · [reselect](../../../docs/ux-review/r55/r55-reselect.png) · [regenerated](../../../docs/ux-review/r55/r55-regenerated.png)

18080 2026-12-30 16:31:35 +08:00 R55 125052 -> 87476 assets/index-C_bpXavs.js assets/index-B4A0VfDZ.css jar=C6CFD87ED016F9B22F23D43B09BE8EA96DE78DB91D18A2549D8ED43C1B8162EE catalog=85,89 gapMs=1028 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 56 輪

R56 已完成。525a83d 合入四個 Java 檔案，匯率比對先整理幣別、合併相同匯率，交易本身保留。缺幣別依分組處理，COUNT 按有效事件計數，遇到匹配匯率衝突停止。c64efc4 四語確認單依模板和分組顯示影響，舊版或已編輯腳本請使用者核對。對帳 409 顯示可追查欄位及腳本，與先前結果分列。Edge 實際產生 6 份合成草稿，375 寬四語衝突規則底緣 386–475 px。對帳介面用受控回應，沒有呼叫正式執行。另測負責人必填與未啟用調度空態。

前端 82 通過。後端 340 通過、3 跳過，FxParityTest 和 FxQualifierTest 共 10 項通過。已核對[獨立實驗紀錄](../../../docs/ux-review/lab-lookup52/R56.md)，整合後 24 例差異為 0，隔離 Doris 4.2.0 另驗 12 條查詢。新 JAR 內 3 個變更類別逐位元一致，主站 38 份資產符合建置，V4 保留、V6 健康 UP，#13、#14 持續 RUNNING。保留 56472 等候獨立覆核與回收通知。 部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程 14/9/14/14/9/9/5/4/4/9。多語介面仍有中文產生名稱和技術欄位，確認單較長。未驗真實模型、多版本切換、高負載與端到端正式回補，不以此分數取代驗收。 原 9.4 維持開放。

[七模組操作矩陣](../../../docs/ux-review/r56/matrix.md) · [before](../../../docs/ux-review/r56/r56-before.png) · [desktop-before](../../../docs/ux-review/r56/r56-desktop-before.png) · [desktop](../../../docs/ux-review/r56/r56-desktop.png) · [zh-TW](../../../docs/ux-review/r56/r56-zh-TW.png) · [zh-CN](../../../docs/ux-review/r56/r56-zh-CN.png) · [en](../../../docs/ux-review/r56/r56-en.png) · [ja](../../../docs/ux-review/r56/r56-ja.png) · [count](../../../docs/ux-review/r56/r56-count.png) · [channel](../../../docs/ux-review/r56/r56-channel.png) · [conflict-zh-TW](../../../docs/ux-review/r56/r56-conflict-zh-TW.png) · [conflict-zh-CN](../../../docs/ux-review/r56/r56-conflict-zh-CN.png) · [conflict-en](../../../docs/ux-review/r56/r56-conflict-en.png) · [conflict-ja](../../../docs/ux-review/r56/r56-conflict-ja.png) · [scripts](../../../docs/ux-review/r56/r56-scripts.png) · [owner](../../../docs/ux-review/r56/r56-owner.png) · [empty](../../../docs/ux-review/r56/r56-empty.png)

18080 2026-12-30 16:43:42 +08:00 R56 87476 -> 99324 assets/index-DBCrwDSe.js assets/index-DU2PzOlI.css jar=FA9FE82507BFB58990A1CF2559DB784B505CED108CA112C46A670F5DF817CB69 catalog=85,89 gapMs=1025 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 57 輪

R57 已完成。163b18a 將幣別首尾的正規式替換拆開，控制字元範圍與 Java trim 相同。b9a1e64 對齊手動和結構化意圖的 COUNT(1)、名稱、條件與兩份腳本，長名稱保留短標題及完整定義，穩定編碼與手填名稱不變。941f6d8 四語複查先看出金、正金額及每筆計 1，綁定的維表仍參與離線衝突檢查。Edge 在 375 和 1366 同情境對照，另測不綁維表的入金計數。16:55 部署前專用 QA 共 28 份未確認草稿，正式特徵及作業提交均 0。

前端 83 項通過，後端完整測試 343 通過、3 跳過。長名稱回退後重新建置並重跑 13 項特徵測試。JAR 兩個變更類別與建置結果逐位元一致。[獨立回歸](../../../docs/ux-review/lab-lookup52/R57.md) 涵蓋合成 Doris 和 StarRocks 各 24 條 SQL 及 HBase/H2 對照 24 項，均通過。沒有變動業務引擎或授權。 16:56:04 僅切換 18080 一次，PID 99324 → 8452，V4 保留、V6 健康 UP。主站與回環 QA 同版，38 份資產吻合，重啟後 Edge 兩站七模組實際操作完成。16:56:21 #13、#14 均 RUNNING 且心跳小於 15 秒。保留 QA 供複驗。 部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程 14/9/14/14/9/9/5/4/4/9。技術編碼沿用原有 usd 片段，需搭配計數說明。未驗真實模型、業務高負載及端到端回補。側欄及 Worker 頁的其他審查留待後續。 原 9.4 維持開放。

[七模組操作矩陣](../../../docs/ux-review/r57/matrix.md) · [before](../../../docs/ux-review/r57/r57-before.png) · [desktop-before](../../../docs/ux-review/r57/r57-desktop-before.png) · [desktop-after](../../../docs/ux-review/r57/r57-desktop-after.png) · [zh-TW](../../../docs/ux-review/r57/r57-zh-TW.png) · [zh-CN](../../../docs/ux-review/r57/r57-zh-CN.png) · [en](../../../docs/ux-review/r57/r57-en.png) · [ja](../../../docs/ux-review/r57/r57-ja.png) · [deposit](../../../docs/ux-review/r57/r57-deposit.png)

18080 2026-12-30 16:56:04 +08:00 R57 99324 -> 8452 assets/index-B2epaC6C.js assets/index-DU2PzOlI.css jar=EACFF3932800B6B33F3CF5814D8CF44D96C8119613E60015F4C927ED4DC66A09 catalog=85,89 gapMs=1018 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 58 輪

側欄使用登入頁的 BDP 字標及完整本地化產品名。舊繁中、英文標題 135、180px 原只分得 99px，現在獨立名稱列 149px。四語、兩種配色、Segoe UI、微軟雅黑、Noto Sans JP 與 Consolas 的 Edge 實測保留 216/64px 收放、重載偏好與焦點。1366×768、1280×720 的 SQL 編輯區前後各維持 552×462、466×414。初驗發現日文管理入口末字掉行及手機更新只留圖示，調整圖文間距與操作列後重拍。

概覽與節點頁共用本機調度及平台心跳，分別讀取與處理失敗。56472 真實狀態為停用且無回報，無空表。Edge 受控回應驗證 60 秒、超前 5 秒及跨界 1 毫秒、混合記錄、長識別碼、遲到輪詢、讀取失敗後刷新及 375px 末列。僅為相對瀏覽器的顯示提示，不推定連線健康或可用槽位。第一次建置發現分類型別過寬，改成明確聯合型別後 86 項前端測試及建置通過。實作提交 4ca3cde、4061e70。主站重啟一次，38 份資產相符，沿用 R57 JAR 及 V6，#13、#14 於 17:11:08 均 RUNNING 且心跳新鮮。原 V4、業務 Worker、授權及調度設定未變。保留 56472 和原合成身分供獨立複驗。 部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程 14/9/14/14/9/10/5/4/4/9。長名仍需多行，判讀依據需展開，無真實混合節點與跨時區長時間輪詢量測，故保留效能及異常驗收缺口。下一步等待隔離站獨立複驗。 原 9.4 維持開放。

[七模組操作矩陣](../../../docs/ux-review/r58/matrix.md) · [desktop-before](../../../docs/ux-review/r58/r58-desktop-before.png) · [desktop-after](../../../docs/ux-review/r58/r58-desktop-after.png) · [en-before](../../../docs/ux-review/r58/r58-en-before.png) · [en-after](../../../docs/ux-review/r58/r58-en-after.png) · [zh-CN-after](../../../docs/ux-review/r58/r58-zh-CN-after.png) · [ja-after](../../../docs/ux-review/r58/r58-ja-after.png) · [overview-before](../../../docs/ux-review/r58/r58-overview-before.png) · [overview-after](../../../docs/ux-review/r58/r58-overview-after.png) · [nodes-before](../../../docs/ux-review/r58/r58-nodes-before.png) · [nodes-after](../../../docs/ux-review/r58/r58-nodes-after.png) · [mobile-before](../../../docs/ux-review/r58/r58-mobile-before.png) · [mobile-after](../../../docs/ux-review/r58/r58-mobile-after.png) · [mobile-en-after](../../../docs/ux-review/r58/r58-mobile-en-after.png) · [mobile-zh-CN-after](../../../docs/ux-review/r58/r58-mobile-zh-CN-after.png) · [mobile-ja-after](../../../docs/ux-review/r58/r58-mobile-ja-after.png) · [loading](../../../docs/ux-review/r58/r58-loading.png) · [mixed](../../../docs/ux-review/r58/r58-mixed.png) · [mixed-phone](../../../docs/ux-review/r58/r58-mixed-phone.png) · [long](../../../docs/ux-review/r58/r58-long.png) · [error](../../../docs/ux-review/r58/r58-error.png) · [empty-on](../../../docs/ux-review/r58/r58-empty-on.png) · [runtime-error](../../../docs/ux-review/r58/r58-runtime-error.png)

18080 2026-12-30 17:10:52 +08:00 R58 8452 -> 122020 assets/index-laU_B_6z.js assets/index-CgYsM00S.css jar=EACFF3932800B6B33F3CF5814D8CF44D96C8119613E60015F4C927ED4DC66A09 catalog=85,89 gapMs=1408 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 59 輪

從實時集成經新建選擇 #92、QA Flink、#5，R58 可重現無名稱、非法編碼與過長名稱可送、三行重複警告及 Esc 丟稿。R59 先說明作業與規則順序，使用隨機編碼及修剪後欄位驗證，具名對話框、四種離開方式及防重送均實測。第一次手機英文畫面有編碼溢出，改用 16 位 base32 及短前綴，四語重測新編碼均完整。受控撤權關閉抽屜並清稿，恢復後不帶入原內容。

核對交接補丁 SHA-256 1ba8597700795da5b72f481aed963c23742bea6cc00b77826c5653776cba57c1，僅合入指定四個 Java 檔並移除單一傳遞檔。5b6d7da 保障 createOnly 新建在交易前或同時建檔碰撞時都不沿用既有作業。fd1c916 完成前端保護。舊 API 保留明確重啟相容性，但按編碼提交不能鎖定使用者核對過的 ID 和嘗試版本，公開設定也不完整，故未在 UI 暴露舊重啟途徑。舊分頁請先重新整理。後端 58/58、前端 87/87，Maven、TypeScript、Vite 成功，JAR 中三個新類別逐一比對正確。兩站均未實際提交 Flink。

主站只重啟一次，37 份 JS/CSS 逐檔相符，V6、健康與兩個作業心跳正常。保留 56472 與原複驗身分。 部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程 14/9/14/14/9/9/5/4/4/9。長欄位仍需捲動，未實測生產派發與真實網路中斷，沒有依作業版本核對的重啟契約。待獨立複驗。 原 9.4 維持開放。

[七模組操作矩陣](../../../docs/ux-review/r59/matrix.md) · [desktop-before](../../../docs/ux-review/r59/r59-desktop-before.png) · [desktop-after](../../../docs/ux-review/r59/r59-desktop-after.png) · [phone-before](../../../docs/ux-review/r59/r59-phone-before.png) · [phone-after](../../../docs/ux-review/r59/r59-phone-after.png) · [zh-CN-after](../../../docs/ux-review/r59/r59-zh-CN-after.png) · [en-after](../../../docs/ux-review/r59/r59-en-after.png) · [ja-after](../../../docs/ux-review/r59/r59-ja-after.png) · [invalid](../../../docs/ux-review/r59/r59-invalid.png) · [discard](../../../docs/ux-review/r59/r59-discard.png) · [existing](../../../docs/ux-review/r59/r59-existing.png) · [collision](../../../docs/ux-review/r59/r59-collision.png) · [rejected](../../../docs/ux-review/r59/r59-rejected.png) · [pending](../../../docs/ux-review/r59/r59-pending.png) · [running](../../../docs/ux-review/r59/r59-running.png) · [unknown](../../../docs/ux-review/r59/r59-unknown.png) · [failed](../../../docs/ux-review/r59/r59-failed.png) · [lost](../../../docs/ux-review/r59/r59-lost.png)

18080 2026-12-30 17:24:42 +08:00 R59 122020 -> 34968 assets/index-DA21q9M1.js assets/index-DMeIFN3V.css jar=0C6388B1B1DA10E39291C89314D13FEA824F64AC90A8A9386B600030907F2023 catalog=85,89 gapMs=1041 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 60 輪

核對交接補丁 SHA-256 025d39ee59b7966e6d1ea135d658be6df54c88c0ca433b6a55ffcb1e584217e3，審核兩個 Java 檔後套用並只移除該傳遞檔。4c44a55 在正式確認消耗草稿前檢查活動嘗試，保留回補後二次核對。未明、取消中會保留原草稿。回補途中才轉為未明仍按原保護流程轉為失敗，須查正式特徵，不能假定草稿可重送。H2 與 mock 的 FeatureIsolationIntegrationTest 81/81、ComputeJobCreateOnlyTest 6/6，核對可執行 JAR 內的服務類別。

3181da6 分開來源匹配、正式確認和重新回補。手動與 AI 複核固定原綁定，未綁定仍可預覽。清單和詳情共用相同規則，提交前重讀作業，變更則回焦核對。受控回應涵蓋 SUBMITTING、終態、重新部署、延遲覆蓋、503、撤權、原作業消失及特徵結果庫未列於作業輸出。實際隔離站無作業，375 與 1366 四語驗證缺項說明、#92/#5 帶入與返回，保留 usd_rate。歷史導覽不阻擋，名稱和選項只在同作用域記憶體中恢復，權限、資產變動與受理回執另以受控回應驗證。前端 89/89，TypeScript、Vite 及 Maven 建置通過。

18080 使用原 V6，單次重啟後 36 份 JS/CSS 與發行產物逐一相符，健康 UP，#13 與 #14 於 09:47:41 UTC 有新心跳且 RUNNING。保留上一版 R59 與回環站 56472，等待獨立複驗。未異動 V4、業務 Worker、權限與既有作業。 部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程 14/9/14/14/9/9/5/4/4/9。窄屏複核仍需捲動，草稿限本分頁。未實測外部引擎載入、真實回補及高併發，未以受控測試代替真實生效。 原 9.4 維持開放。

[七模組操作矩陣](../../../docs/ux-review/r60/matrix.md) · [desktop-before](../../../docs/ux-review/r60/r60-desktop-before.png) · [desktop-after](../../../docs/ux-review/r60/r60-desktop-after.png) · [phone-before](../../../docs/ux-review/r60/r60-phone-before.png) · [phone-after](../../../docs/ux-review/r60/r60-phone-after.png) · [en](../../../docs/ux-review/r60/r60-en.png) · [cn](../../../docs/ux-review/r60/r60-cn.png) · [ja](../../../docs/ux-review/r60/r60-ja.png) · [seed](../../../docs/ux-review/r60/r60-seed.png) · [resume](../../../docs/ux-review/r60/r60-resume.png) · [direct](../../../docs/ux-review/r60/r60-direct.png) · [changed-assets](../../../docs/ux-review/r60/r60-changed-assets.png) · [no-launch](../../../docs/ux-review/r60/r60-no-launch.png) · [missing](../../../docs/ux-review/r60/r60-missing.png) · [denied](../../../docs/ux-review/r60/r60-denied.png) · [submitting](../../../docs/ux-review/r60/r60-submitting.png) · [recheck](../../../docs/ux-review/r60/r60-recheck.png) · [redeploy](../../../docs/ux-review/r60/r60-redeploy.png) · [active](../../../docs/ux-review/r60/r60-active.png) · [terminal](../../../docs/ux-review/r60/r60-terminal.png) · [deploy](../../../docs/ux-review/r60/r60-deploy.png) · [ai](../../../docs/ux-review/r60/r60-ai.png)

18080 2026-12-30 17:47:20 +08:00 R60 34968 -> 80620 assets/index-6MFsp-Iw.js assets/index-BiBX7jPB.css jar=4D8E1D76551B0CD8708DDDFC6E2F22EE00F516B52358C5294B89D29A8D17FC52 catalog=85,89 gapMs=836 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 61 輪

核過交接補丁 SHA-256 66aa1724a655c45f10a6e42124388ce743623bc668f2cdaf0efb28f14437df47，正反向檢查通過，只移除該傳遞檔。主站換版前用 R60 的 Edge 隔離站重現三項問題。搜尋 fx_multi_no_match 且篩選載入失敗會建議重建。攔截測試裡 A 晚到覆蓋 B，503 留下 A 且誤報重建失敗。

8f9814a 在條件提交時淘汰前次讀取，含 220ms 輸入等待期間與離開頁籤。重新整理使用當下搜尋文字和狀態。四語欄名、清除後回焦、失敗重試與空狀態分開，無權或單純無結果不引導維護。搜尋列固定位置，另列同步時狀態和傳回筆數。保留介面原有 50 筆預設上限。

前端 104/104，含 15 項知識庫 React 測試。TypeScript 與 Vite 通過。本輪只變更前端，沿用 R60 已驗證的 JAR，未重跑後端測試。Edge 四語各 375×812、1366×768，實際空清單和篩選無結果、恢復、切換共 8 組。受控回應驗證延遲成功或失敗、狀態 0、重建後篩選、隱藏分頁、權限及鍵盤焦點。重建請求由瀏覽器直接攔截，沒有真實重建、發送 AI 訊息或啟動作業。

17:57:53 +08:00 依原入口單次更新 18080，V6、健康 UP、授權檢查與 36 份 JS/CSS 位元組一致。#13、#14 在 09:58:29 UTC 都是 RUNNING 且心跳更新。保留上一版與 127.0.0.1:56472 的原複驗身分，兩站 HTML 一致。待獨立複驗後另行通知回收。 部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程 14/9/14/14/9/9/5/4/4/9。索引只代表同步當時的狀態，每次仍只顯示前 50 筆，未驗真實重建或高流量索引效能。 原 9.4 維持開放。

[七模組操作矩陣](../../../docs/ux-review/r61/matrix.md) · [phone-before](../../../docs/ux-review/r61/r61-phone-before.png) · [phone-after](../../../docs/ux-review/r61/r61-phone-after.png) · [desktop-before](../../../docs/ux-review/r61/r61-desktop-before.png) · [desktop-after](../../../docs/ux-review/r61/r61-desktop-after.png) · [zh-CN-375](../../../docs/ux-review/r61/r61-zh-CN-375.png) · [zh-CN-1366](../../../docs/ux-review/r61/r61-zh-CN-1366.png) · [en-375](../../../docs/ux-review/r61/r61-en-375.png) · [en-1366](../../../docs/ux-review/r61/r61-en-1366.png) · [ja-375](../../../docs/ux-review/r61/r61-ja-375.png) · [ja-1366](../../../docs/ux-review/r61/r61-ja-1366.png) · [empty](../../../docs/ux-review/r61/r61-empty.png) · [first-error](../../../docs/ux-review/r61/r61-first-error.png) · [loading](../../../docs/ux-review/r61/r61-loading.png) · [race-before](../../../docs/ux-review/r61/r61-race-before.png) · [race-after](../../../docs/ux-review/r61/r61-race-after.png) · [error-before](../../../docs/ux-review/r61/r61-error-before.png) · [error-after](../../../docs/ux-review/r61/r61-error-after.png) · [rebuilt](../../../docs/ux-review/r61/r61-rebuilt.png) · [reader](../../../docs/ux-review/r61/r61-reader.png) · [race-desktop](../../../docs/ux-review/r61/r61-race-desktop.png) · [error-desktop](../../../docs/ux-review/r61/r61-error-desktop.png)

18080 2026-12-30 17:57:53 +08:00 R61 80620 -> 125816 assets/index-CRiNlWAJ.js assets/index-CmO7rO7M.css jar=4D8E1D76551B0CD8708DDDFC6E2F22EE00F516B52358C5294B89D29A8D17FC52 catalog=85,89 gapMs=826 /ops JS CSS hashes health csrf auth rbac jobs OK


## R55–61 隔離環境結案

獨立複驗已完成。2026-12-30 18:01:38 台北時間由本批原啟動器停止 56472、58933、58926，回收 29 份待複核草稿與 5 筆合成身分。正式特徵與作業提交均為 0。共用測試預期寫入一筆，受本批不派發限制，實際 0 筆，退出碼 1。未補寫或重跑。核實三埠、程序、專用 Schema、臨時 MySQL 與 TLS 目錄均已回收。未刪建置目錄。18:02:52 複驗主站 R61 PID 125816 未變，健康 UP，V6、36 份資產及 #13、#14 心跳正常。保留 V4、主站與業務 Worker。詳見[回收矩陣](../../../docs/ux-review/r61/matrix.md)。原 9.4 保持開放，本批止於 R61。


## 第 62 輪

R61 基準在 375 和 1366 更新作業後焦點落到 BODY，歷史往返並捨棄後返回入口消失。R62 分開記憶體表單和當前範圍的歷史來源，更新結果不搶焦點，關閉與繼續編輯有各自名稱。受信任 StarRocks 探測嚴格匹配 403、FAILED 和專用碼，保留拒絕與 SQL，不轉交底層訊息。Edge 四語五組與 R60 四個回歸流程通過，權限、環境及特殊錯誤採受控回應。npm 104 項、Maven 指定 97 項和前後端建置通過。獨立 UI 基準零寫入與原一筆寫入各自退出 0，新站留給複驗。主站單次重啟，36 份前端資產和 JAR 相符，V6、健康及 #13、#14 心跳正常。實機 StarRocks 由審查側驗證，未在使用中環境執行作業。 部署後以獨立 Edge 操作 18080。使用 default 原有管理權限，只開啟組件詳情、#85 詳情、作業表單及取消、手動模板、角色矩陣入口、執行節點、Doris 與 HBase SQL。禁止除必要登入登出以外的非 GET，沒有送出業務操作。七模組均通過，使用中環境不截取敏感資訊，另在 56472 同版本操作並截圖。

視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程 14/9/14/14/9/9/5/4/4/9，共 91。窄屏提示仍需捲動，作業往返仍有多步。Chrome 捨棄失焦在 Edge 基準未重現，實體引擎非本次直接驗收，未做大規模負載或全專案回歸。 原 9.4 維持開放。

[七模組操作矩陣](../../../docs/ux-review/r62/matrix.md) · [update-before](../../../docs/ux-review/r62/r62-update-before.png) · [dialog-before](../../../docs/ux-review/r62/r62-dialog-before.png) · [discard-before](../../../docs/ux-review/r62/r62-discard-before.png) · [update-desktop-before](../../../docs/ux-review/r62/r62-update-desktop-before.png) · [dialog-desktop-before](../../../docs/ux-review/r62/r62-dialog-desktop-before.png) · [discard-desktop-before](../../../docs/ux-review/r62/r62-discard-desktop-before.png) · [update-phone](../../../docs/ux-review/r62/r62-update-phone.png) · [dialog-phone](../../../docs/ux-review/r62/r62-dialog-phone.png) · [discard-phone](../../../docs/ux-review/r62/r62-discard-phone.png) · [identity-phone](../../../docs/ux-review/r62/r62-identity-phone.png) · [update-wide](../../../docs/ux-review/r62/r62-update-wide.png) · [dialog-wide](../../../docs/ux-review/r62/r62-dialog-wide.png) · [discard-wide](../../../docs/ux-review/r62/r62-discard-wide.png) · [identity-wide](../../../docs/ux-review/r62/r62-identity-wide.png) · [update-desktop](../../../docs/ux-review/r62/r62-update-desktop.png) · [dialog-desktop](../../../docs/ux-review/r62/r62-dialog-desktop.png) · [discard-desktop](../../../docs/ux-review/r62/r62-discard-desktop.png) · [identity-desktop](../../../docs/ux-review/r62/r62-identity-desktop.png) · [update-ja](../../../docs/ux-review/r62/r62-update-ja.png) · [dialog-ja](../../../docs/ux-review/r62/r62-dialog-ja.png) · [discard-ja](../../../docs/ux-review/r62/r62-discard-ja.png) · [identity-ja](../../../docs/ux-review/r62/r62-identity-ja.png) · [update-cn](../../../docs/ux-review/r62/r62-update-cn.png) · [dialog-cn](../../../docs/ux-review/r62/r62-dialog-cn.png) · [discard-cn](../../../docs/ux-review/r62/r62-discard-cn.png) · [identity-cn](../../../docs/ux-review/r62/r62-identity-cn.png) · [regression-no-launch](../../../docs/ux-review/r62/r62-regression-no-launch.png) · [regression-changed-assets](../../../docs/ux-review/r62/r62-regression-changed-assets.png)

18080 2026-12-30 18:22:27 +08:00 R62 125816 -> 74168 assets/index-AWDR6nU6.js assets/index-CmO7rO7M.css jar=EDA0273251A404ED55CAF2E9C9F45AF7CBC7C5257948584A1ACC0CF6A6495BA1 catalog=85,89 gapMs=833 /ops JS CSS hashes health csrf auth rbac jobs OK

### R62 複驗與回收（2026-12-30 18:30 台北）

獨立 Chrome 兩尺寸七模組、捨棄後返回和 #85 血緣目標命名通過。審查方在獨立 WSL 實機兩次取得 StarRocks 403 專用碼，未產生發佈或派發紀錄。正向身分核對尚缺，9.4 保持開放。Doris 部分寫入後未自動重試。

原啟動器退出 0，五項計數於起停皆為零。臨時站 56472、MySQL 50653、合成身分、TLS 與登入說明已回收。主站 18080 保留 R62 PID 74168，未再重啟。唯讀核對 V6、健康 UP、36 份資產、JAR 與 #13 / #14 新心跳正常。詳見[驗收矩陣](../../../docs/ux-review/r62/matrix.md)。

## 第 63 輪　AI 特徵手機工作區與舊對話恢復

核准結果庫決定落表。對話只補充欄位時，從同一綁定且僅有錯表問題的明確需求恢復時間窗及出金條件。原幣核對明示不換匯，額外成功或幣別限制不代猜。手機可先輸入，再展開來源與結果庫。375×470 受控就緒狀態下，送出鍵從 y458 移到 y336–376。兩個本機規則在隔離站產出 DRAFT_REVIEW，三天以 UTC 今日至今與前兩日計算。

[操作矩陣、測試範圍與服務記錄](../../../docs/ux-review/r63/matrix.md) · [手機改前](../../../docs/ux-review/r63/r63-ai-375-812-before.png) · [手機改後](../../../docs/ux-review/r63/r63-ai-375-812-after.png) · [鍵盤縮高](../../../docs/ux-review/r63/r63-keyboard.png) · [舊對話](../../../docs/ux-review/r63/r63-legacy.png) · [原幣核對](../../../docs/ux-review/r63/r63-original.png) · [桌面草稿](../../../docs/ux-review/r63/r63-draft-1366.png)

前端 110 項、指定 Java 118 項、建置及嚴格驗證通過。視覺／架構／交互／效率／功能／一致性／響應／效能／異常／工程自評 13/9/13/13/9/9/4/4/4/9，共 87。小畫面長訊息仍需捲動，原幣核對多一步，內建句型有限。未驗實體輸入法、完整負載及全專案測試，評分不替代實測。

Windows 重新開機後從 R62 停機狀態直接啟動一次 R63，保留回退。主站僅驗未登入頁面、版本、健康、V6 與心跳，兩站 36 份資產和 JAR 全等。#13、#14 最後心跳均停在台北 19:35，資料庫 RUNNING 不能證實運行。未操作 Worker、業務作業、主站帳戶或 #1–3 草稿。56472 等待獨立複驗，回收時需包含開機前中斷的本輪臨時資源。原 9.4 保持開放。

18080 2026-12-30 20:00:09 +08:00 R63 74168 -> 29768 assets/index-CgmEC2L7.js assets/index-utUQ2Nh3.css jar=F37FAC67D844397ED1EF46B8199D8A734E3E4DDA4CDC9B6E22019480A6DB84A1 coldStartAfterWindowsBoot bindMs=66 /ops JS CSS hashes health OK (unauthenticated assets/health only)

### R63 獨立複驗與回收（2026-12-30 20:09 台北）

審查方核對 Tailscale 已恢復，三站各 36 檔一致。375 px Chrome 實測 qwen3.5:9b 冷啟 25,328 ms，1 輪對話、1 份合成待審草稿，A=36、B=7。

重建後 56472 / 55915 由原啟動器關閉，五項檢查起停均為零，退出碼 0。該站臨時庫、TLS、登入說明及控制訊號已回收。舊 57977 無監聽，但自動審批阻擋其舊臨時庫及登入說明的移除，兩項仍待處理，未重試。主站保持 R63 PID 29768、V6、健康 UP，#13、#14 回報仍停在台北 19:35。R64 待辦為手機長等待回饋與執行狀態分辨，不自動重送。詳見[矩陣與回收紀錄](../../../docs/ux-review/r63/matrix.md)。

## R64 折算出金、舊輪重送與等待（2026-12-30）

96a31f0 與 2d6a71d。已驗證逐筆換算後取最大值、舊澄清補答、手動編輯重送、改期與數字不連接、無模型新對話、25 秒受控等待與 503 保稿。Java 分階段 150 項與 44 項，前端 112 項，建置通過。四語與七模組見[矩陣](../../../docs/ux-review/r64/matrix.md)。

20:41:40 依確認單次切換 R64，主站 PID 36448，V6、36 份資產與健康通過。專用測試節點容量 2 且有近期心跳，#13、#14 仍為資料庫 RUNNING、心跳過期。臨時調度經另行授權由主審監測，已準備保留 R64 停用調度的入口，未執行。接獲回收通知後 56472 及 53202 正常退出，五項零寫入，保留主審服務及本版產物。9.4 與過期心跳的使用者介面提示仍待追蹤。

## R65 調度、執行摘要及發佈診斷

1a5215c、74e54a5、aeb7b09、bc5c956、4bd0bf8、2366f34。S1–S3 隔離回歸，發佈核對與拒絕紀錄，Java 192 項、前端 117 項與建置通過。[測試矩陣](../../../docs/ux-review/r65/matrix.md)。未判定既有 403 根因。未部署或改變共用 QA，9.4 仍開放。

## R66 實時集成設計

75bd313、5a6a635、573fe52 與 2def5f9。實時集成獨立可直達，與批次互切保稿，支援按資產版本儲存和重開本機設計、維度映射、準備部署及觀測。修正手機頁籤文字和發佈時間顯示。前端 120 項、建置和四語兩尺寸 Edge 全攔截驗證通過。[矩陣與限制](../../../docs/ux-review/r66/matrix.md)。未部署、未執行真工作負載，未動主審工作樹或共享 QA。

## R67 · 工作區操作複驗

- [對照文件](../../../docs/ux-review/development-workflow-review.md) 和 [隔離操作紀錄](../../../docs/ux-review/independent-review-r67.md) 說明入站目的、操作副作用、拒絕與復原。
- R65、R66 的改動與 R67 共同建置，沿用 R64 的連續驗證環境不受影響。Kafka FLAT_JSON 正規化已按伺服器契約修復，重開、準備部署、觀測和帶入規則已分別操作。
- 本機 Ollama 提案與人工執行分離。單一目標的寫入確認、未知請求沿用編號、跟隨本次提交的歷史、未選取內容保護與失效檢查納入回歸。保留多草稿、模型語言不一致、真實引擎差異與連續驗證收尾。

## R68 具名設計及找回上次工作

獨立基準 b4d3923。2eb79cd、fd7951e、1769c80。具名設計清單、舊稿無損相容、交易內修訂檢查、跨分頁保護與資產失效提示已完成。作業導覽測試改走觀測入口。前端 124 項、Vite 建置、四語兩尺寸 Edge 與獨立回環重啟通過。[驗收與截圖](../../../docs/ux-review/r68/matrix.md)。未部署，未驗另一候選分支整合及外部執行器。

## R69 手機編輯、送出及結果回看

基準 8a145ec。375×460 的選區按鈕 y485 → 279，錯誤 y267，390×490 的錯誤 y283。可核對當前會話送出內容、返回原選區，編輯後保留新游標。首次派發前、最近一次派發至結束和總計分列。送出成功只代表取得實例，不提前提示作業完成。

補上單句改名與明確拒絕回歸。全稿 /testrun 需攜帶 requestId UUID，沿用環境列鎖，回覆遺失後同意圖不重複入隊。舊無編號客戶端需要更新。跨任務遲到與補查兩項原件案例均先失敗後通過。

Maven 219 項，前端 157 項，建置 index-BfIbAOTs.js，重啟後隔離 Edge 四語三尺寸 12 組。合成站 52507 已停。無真機、MySQL 或 Worker 端到端驗收。未操作主站及既有服務。[操作矩陣與限制](../../../docs/ux-review/r69/matrix.md)。

## R70 排程日期、來源診斷與 Doris 結果

已重現日期變數被當作單句不完整。新增排程預覽與確認複核，限定測試來源的跨庫提示和 MySQL 型別診斷。另開副本可保留原稿。Doris 選取 SELECT 使用已授權的資料瀏覽唯讀查詢，最多 200 列，不額外入隊，原 Worker 寫入確認維持有效。

基準 3a69c75。排程與 Explorer 相關 Java 測試 282 項、前端 160 項、Edge 合成站新流程 8 組和舊流程 12 組通過，JAR 及前端建置通過。測試站 51221、55141 已關閉。實體引擎和部署由主審另驗。[操作矩陣與前後圖](../../../docs/ux-review/r70/matrix.md)。

## R71 安全另存與業務日期復查

清潔基準 57c2319。以後端解析的單一庫名篩選有權讀取且已映射的 Doris 資產。保留完整 SQL，可另開未儲存、已清除依賴的副本。覆核時曾發現明選 #89 後清單縮為僅 #85 會改指另一目的地，補回歸後此情境會撤銷核對。零列可回到任務當地日期，保留條件且需重新展開與確認。預覽失敗不顯示為查詢失敗。

375×812 中四筆合成結果底部 y=868 → 730，1366×768 為 829 → 716。Java 283、前端 163、Edge 四語 9 組流程與 4 組邊界通過。JAR 與前端已在本工作樹建置。隔離測試站 51446 已關閉。未操作主站、真實 Doris、Worker 或其他環境。67.5 保持開放。[矩陣及前後圖](../../../docs/ux-review/r71/matrix.md)。

## R75 同日重選與 Hive 中斷

基準 45c8168。選區執行保留原時分，明確使用當日開始後須重展開，註明當地與 UTC 日期差並清除寫入確認。Hive 逾時及取消相關失敗原可自動重送，兩項 H2 重現均已修復。依執行快照辨識，於詳情及單筆、級聯、批次確認提醒核對 HS2、運算資源和先前寫入。一般失敗及其他引擎保留既有重試政策。

前端 164 項、Java 288 項及兩端建置通過。Edge 四語、390 和 1366 的日期與 Hive 共 16 組操作通過，另回歸 R71。測試站 54869、56635 已關閉。合成 API 與 H2 分層驗收，未操作真 Hive、主站或 Worker。67.5 保持開放。[矩陣及截圖](../../../docs/ux-review/r75/matrix.md)。

## R77 SQL 助手選區與切換環境

基線 8b1bdff，修正 b3d0d95。390 與 1366 寬重現助手僅取代中段卻選取整稿。改為只編輯指定範圍，立即輸入、復原與重做各自保留正確邊界。來源同名同庫但實體叢集更換會使舊建議失效。取消切環境保留未儲存 SQL，明確捨棄後不帶入原結果或選區。未調整共用切換邏輯。

四語 Edge 375／390／1366 共 12 組，另回歸 R75 的 16 組。前端 166 項及建置通過。回環站 64456、63099 已關閉，助手與查詢均為合成回應。未操作主站或實際引擎。Carbon 18 的獨立資料瀏覽工作區不在本輪範圍。[操作矩陣與證據](../../../docs/ux-review/r77/matrix.md)。

## R81 結果預覽

基準 1238aa9。200 列與 201 筆以上分開顯示，核對長欄值及單欄截短，最大化可見高度從 384 提高到 499 px（1366）。來源及任務切換不沿用舊結果，四語 Edge 8 組、前端 170 項通過，回環站 63045 已關閉。 [操作矩陣與證據](../../../docs/ux-review/r81/matrix.md)。

## R84 保存及發佈衝突

雙視窗重現過期發佈僅報錯，可重複點擊。遇到 409 STALE_REVISION 讀取最新草稿並打開比較，不重送。未保存內容保留與安全另存已驗。回環站 50438 已關閉，前端 170、Java 28 通過。 [操作矩陣與證據](../../../docs/ux-review/r84/matrix.md)。

## R87 補算重疊與取消核對

跨批次重疊的兩項失敗測試均已通過。預覽、鎖內送出、失敗重試驗證待處理時刻，超出檢查預算拒絕送出。補充依賴及取消風險，四語 Edge 八組，前端 170 項、Java 295 項通過，回環站 52855 已關閉。實體 MySQL 與 Worker 未測。 [操作矩陣與證據](../../../docs/ux-review/r87/matrix.md)。

## R89 實體 MySQL 補算並發

兩條真實連線同時提交僅一批成功，取消等待、重試、環境隔離及 4,096 筆邊界已驗。MySQL 19 項、H2 17 項、四語 Edge 八組通過，臨時庫與回環站均回收。 [操作矩陣與證據](../../../docs/ux-review/r89/matrix.md)。

## R90 編輯器與已存版本核對

未存單句、選取範圍與已存全稿區分內容及設定版本。混合腳本先走既有單句預檢，已存全稿增加風險核對。合成拒絕保稿，四語 Edge 八組、前端 174 項、Java 79 項通過。最終隔離埠 64863 已關閉。 [操作矩陣與證據](../../../docs/ux-review/r90/matrix.md)。

## R94 排程時區及實例時間

UTC 清單及歷史版本核對，逐時刻標示偏移量。跨年、夏令時間、未派發、無任務權限皆驗收，四語 Edge 八組加一組受限、177 項測試通過。回環 18181 已停止。 [操作矩陣與證據](../../../docs/ux-review/r94/matrix.md)。

## R98 等待重試與節點診斷

重試次數依實例計算，按需讀取已發佈版本上限。實例內核對節點，不將過期視為作業停止。四語雙尺寸及受限檢查通過，178 項前端測試通過。僅靜態合成回應，未驗實際派發。 [操作矩陣與證據](../../../docs/ux-review/r98/matrix.md)。

## R99 數據開發操作回饋

已區分全稿遭拒、查詢未取得結果、狀態讀取失敗與提交結果未知。切換任務隔離晚到回覆，發佈拒絕回執只在原任務顯示。四語雙尺寸、回查、日誌、雙視窗衝突、選區回歸與 178 項單測通過。僅合成回應，無真實寫入。 [操作矩陣與證據](../../../docs/ux-review/r99/matrix.md)。

## R105 排程與查詢列數判讀

成功實例依已記錄的異動計數提示，不從 0 或缺值判定實際產出。開發頁分開處理未回傳結果集、已知 0 列及截斷。前端建置及 179 項測試通過。Edge 四語雙尺寸、受限角色、R81、R90 及 R99 回歸通過。僅合成 API，未連服務或改派發。Carbon 25 的真實產出告警與依賴政策仍待可信計數契約。 [操作矩陣與證據](../../../docs/ux-review/r105/matrix.md)。

## R109 SQL 助手逐次核對送出範圍

改前清空修訂文字仍會附上前次候選。現預設只送需求，每次核對明示 BDP 與伺服器 Ollama 的接收範圍，選區、整稿或候選均須明確選擇。建置及 185 項測試通過，四語兩尺寸 24 個合成請求逐欄比對通過，另驗 12 組選區及環境回歸。僅攔截回覆，未連生成服務，隔離站已關閉。 [操作矩陣與證據](../../../docs/ux-review/r109/matrix.md)。

## R112 同分頁未存 SQL 的核對與復原

基線重現目錄延遲覆蓋新輸入、關閉讀取錯誤清掉待復原草稿，以及衝突提示擠出結果列。改為任務及來源成功讀取後才復原，部分復原另行提示，沿用授權限制與伺服器版本比較。建置與 201 項測試通過。四語兩尺寸 40 組合成驗收、雙視窗 4 組與選區跨環境 12 組通過。未連真實服務，未驗整頁重載或瀏覽器程序終止後的復原。 [操作矩陣與證據](../../../docs/ux-review/r112/matrix.md)。
