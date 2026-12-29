# 數據開發迭代

接續 [第 1–9 輪](../enterprise-data-platform-ux-redesign/progress.md) 與提交 c05f7fb。每輪先隔離測試再交接 18080，同一 V6 副本，保留 V4，雙心跳、資產及授權檢查成功才完成。


## 第 10 輪

開發來源由後端按環境、權限和用途投影。#85、#89 可選與保存，#5 排除，#90 不可選；Worker 未配置時試跑和發佈各被拒。空補算入口已收起。後端 34 項、前端 46 項測試和建置通過。真實 Doris 實體叢集 ID 已核對，另建隔離庫執行 INSERT SELECT，SUM=7，已清理。Doris 缺專用映射與 TLS，未用 Worker 執行。獨立 Edge 核對 36 份 JS/CSS，兩個既有心跳正常。按 10 項順序自評 12/8/12/12/8/8/4/4/4/9，81 分。扣分集中於欄位錯誤遠離表單、命名重複、混合可用性提示、無真實集成叢集及本輪手機效能覆蓋不足。下輪處理命名與鍵盤導正。

[七模組實測、範圍與限制](../../../docs/ux-review/r10/matrix.md)

[r10-dag](../../../docs/ux-review/r10/r10-dag.png) · [r10-worker](../../../docs/ux-review/r10/r10-worker.png) · [r10-ops](../../../docs/ux-review/r10/r10-ops.png) · [r10-sources](../../../docs/ux-review/r10/r10-sources.png) · [r10-newsource](../../../docs/ux-review/r10/r10-newsource.png) · [r10-jobs](../../../docs/ux-review/r10/r10-jobs.png) · [r10-features](../../../docs/ux-review/r10/r10-features.png) · [r10-explorer](../../../docs/ux-review/r10/r10-explorer.png) · [r10-admin](../../../docs/ux-review/r10/r10-admin.png) · [r10-clusters](../../../docs/ux-review/r10/r10-clusters.png) · [r10-source-before](../../../docs/ux-review/r10/r10-source-before.png) · [r10-source-85](../../../docs/ux-review/r10/r10-source-85.png) · [r10-source-89](../../../docs/ux-review/r10/r10-source-89.png) · [r10-review-85](../../../docs/ux-review/r10/r10-review-85.png) · [r10-review-89](../../../docs/ux-review/r10/r10-review-89.png) · [r10-empty-before](../../../docs/ux-review/r10/r10-empty-before.png) · [r10-empty-after](../../../docs/ux-review/r10/r10-empty-after.png) · [r10-scope](../../../docs/ux-review/r10/r10-scope.png) · [r10-granted](../../../docs/ux-review/r10/r10-granted.png) · [r10-denied](../../../docs/ux-review/r10/r10-denied.png)

18080 2026-12-30 00:13:04 +08:00 R10 34544 -> 124412 assets/index-BZoNdxUs.js assets/index-BQK57H8p.css jar=A447030BC585F333943ADAFC3D2A817E6212121DF81867F263043D0FC93E479F catalog=85,89 gapMs=818 /ops JS CSS hashes health csrf auth rbac jobs OK


## 第 11 輪

編輯器「用寫入表命名」由 AST 提供選項，只填空欄。新草稿分號，儲存後前後端固定編碼。折疊面板按 Ctrl+S 定位首項，修復即移除錯誤。實測 CTE、INSERT OVERWRITE、反引號及分區命中 result、daily，字串內寫入及純讀無建議。前端 47、後端 60 全過並建置。36 份資產核對和兩心跳正常。自評 13/9/14/13/9/9/4/4/4/9，88 分。手機來源提示仍重複、不明確區分外部表，作業尚預選全部目標，未驗證真實 Flink 啟動，下輪先處理入口及預選。

[七模組實測、範圍與限制](../../../docs/ux-review/r11/matrix.md)

[r11-dag](../../../docs/ux-review/r11/r11-dag.png) · [r11-worker](../../../docs/ux-review/r11/r11-worker.png) · [r11-ops](../../../docs/ux-review/r11/r11-ops.png) · [r11-sources](../../../docs/ux-review/r11/r11-sources.png) · [r11-newsource](../../../docs/ux-review/r11/r11-newsource.png) · [r11-jobs](../../../docs/ux-review/r11/r11-jobs.png) · [r11-features](../../../docs/ux-review/r11/r11-features.png) · [r11-explorer](../../../docs/ux-review/r11/r11-explorer.png) · [r11-admin](../../../docs/ux-review/r11/r11-admin.png) · [r11-clusters](../../../docs/ux-review/r11/r11-clusters.png) · [r11-before](../../../docs/ux-review/r11/r11-before.png) · [r11-after](../../../docs/ux-review/r11/r11-after.png) · [r11-validation-before](../../../docs/ux-review/r11/r11-validation-before.png) · [r11-validation-after](../../../docs/ux-review/r11/r11-validation-after.png) · [r11-phone-before](../../../docs/ux-review/r11/r11-phone-before.png) · [r11-phone-after](../../../docs/ux-review/r11/r11-phone-after.png) · [r11-choice](../../../docs/ux-review/r11/r11-choice.png) · [r11-reopen](../../../docs/ux-review/r11/r11-reopen.png) · [r11-deps](../../../docs/ux-review/r11/r11-deps.png)

18080 2026-12-30 00:18:18 +08:00 R11 124412 -> 124752 assets/index-3Tz7wf5t.js assets/index-BHiXcEwl.css jar=29DDB5EE3E17783B3F43A0515186CC9260295A6B004E201D42A5EF63969350BB catalog=85,89 gapMs=1018 /ops JS CSS hashes health csrf auth rbac jobs OK
