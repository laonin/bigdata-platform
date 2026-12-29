# 數據開發迭代

接續 [第 1–9 輪](../enterprise-data-platform-ux-redesign/progress.md) 與提交 c05f7fb。每輪先隔離測試再交接 18080，同一 V6 副本，保留 V4，雙心跳、資產及授權檢查成功才完成。


## 第 10 輪

開發來源由後端按環境、權限和用途投影。#85、#89 可選與保存，#5 排除，#90 不可選；Worker 未配置時試跑和發佈各被拒。空補算入口已收起。後端 34 項、前端 46 項測試和建置通過。真實 Doris 實體叢集 ID 已核對，另建隔離庫執行 INSERT SELECT，SUM=7，已清理。Doris 缺專用映射與 TLS，未用 Worker 執行。獨立 Edge 核對 36 份 JS/CSS，兩個既有心跳正常。按 10 項順序自評 12/8/12/12/8/8/4/4/4/9，81 分。扣分集中於欄位錯誤遠離表單、命名重複、混合可用性提示、無真實集成叢集及本輪手機效能覆蓋不足。下輪處理命名與鍵盤導正。

[七模組實測、範圍與限制](../../../docs/ux-review/r10/matrix.md)

[r10-dag](../../../docs/ux-review/r10/r10-dag.png) · [r10-worker](../../../docs/ux-review/r10/r10-worker.png) · [r10-ops](../../../docs/ux-review/r10/r10-ops.png) · [r10-sources](../../../docs/ux-review/r10/r10-sources.png) · [r10-newsource](../../../docs/ux-review/r10/r10-newsource.png) · [r10-jobs](../../../docs/ux-review/r10/r10-jobs.png) · [r10-features](../../../docs/ux-review/r10/r10-features.png) · [r10-explorer](../../../docs/ux-review/r10/r10-explorer.png) · [r10-admin](../../../docs/ux-review/r10/r10-admin.png) · [r10-clusters](../../../docs/ux-review/r10/r10-clusters.png) · [r10-source-before](../../../docs/ux-review/r10/r10-source-before.png) · [r10-source-85](../../../docs/ux-review/r10/r10-source-85.png) · [r10-source-89](../../../docs/ux-review/r10/r10-source-89.png) · [r10-review-85](../../../docs/ux-review/r10/r10-review-85.png) · [r10-review-89](../../../docs/ux-review/r10/r10-review-89.png) · [r10-empty-before](../../../docs/ux-review/r10/r10-empty-before.png) · [r10-empty-after](../../../docs/ux-review/r10/r10-empty-after.png) · [r10-scope](../../../docs/ux-review/r10/r10-scope.png) · [r10-granted](../../../docs/ux-review/r10/r10-granted.png) · [r10-denied](../../../docs/ux-review/r10/r10-denied.png)

18080 2026-12-30 00:13:04 +08:00 R10 34544 -> 124412 assets/index-BZoNdxUs.js assets/index-BQK57H8p.css jar=A447030BC585F333943ADAFC3D2A817E6212121DF81867F263043D0FC93E479F catalog=85,89 gapMs=818 /ops JS CSS hashes health csrf auth rbac jobs OK
