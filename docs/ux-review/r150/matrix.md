# R150 · 重複停止與高優先流量

獨立基線 0686ff9。D49 詳見 [停止對照](stop.md)。D46 和 D49 使用外部驗收的 Acceptance79TrafficTest.java 原檔副本（SHA-256 EC5B803ADBDA4AF1216C5D9818BDF56B3F702503644F08CD7DF34972A698C97B），未更改 QA 樹。測後移除工作樹內臨時副本，保留獨立回歸及 [摘要](traffic.txt)。

|D46 情境|實測|
|---|---|
|合成時鐘每輪 1 秒，持續注入兩筆優先 9，已有優先 1|修改前 64 輪 128 次派發全為優先 9。停止注入後低優先才派發，等待 64000ms。修改後第 10 輪派發，等待 9000ms。|
|不中斷及每輪重建|256 輪 512 次與每輪重建 64 輪 128 次派發，低優先均第 10 輪首次派發且只派發一次。同輪兩個不同任務，每任務上限 1，全局 2。|
|極端優先級|較晚 10001ms 的最大 int 優先級不能超越早先已就緒的 0。兩筆同刻同排序時間仍以原始優先級決勝。|
|補算與飽和|補算即使早 30 秒也不能搶走普通任務的保留容量。既有 255 至 800 筆分頁、跨頁游標、飽和上限與插隊 8 例通過。|

同一類隊列依 ready_at 減優先時間排序。每級 1 秒，限制 0 至 10 秒，再依原始優先級降冪、ID 升冪。這是本輪選定的插隊上限，不修改任務優先級、ready_at 或原始資料。不同調度節點使用相同持久化欄位。資料庫排序、翻頁條件及記憶體續查游標共用同一排序。仍為每輪最多兩頁、每頁 256 筆。

10 秒只限制較晚就緒工作靠優先級超車的時間差。既有積壓、無容量、暫停、並行限制、跨類隊列保留及調度間隔均可能延長實際等待，不能承諾十秒內派發。未增加跨類隊列的保證。

## 驗收範圍

- JDK 17、H2、實際服務交易，僅合成 Worker ID 和回報。未連 MySQL、實際 Worker、排程服務或目標引擎。雙 Worker 為順序請求，未量測大庫排序成本。
- `mvn -o -pl platform-offline-scheduler -am "-Dtest=com.bdp.offline.**.*Test" -Dsurefire.failIfNoSpecifiedTests=false test` 含外部原始對照共 294/294，倉庫自身 292 項。重點可用 `-Dtest=DispatchAgingTest,DispatchBoundaryTest,CancellationReceiptTest`。
- `openspec validate offline-task-scheduler-and-fine-grained-rbac --strict --no-interactive`。