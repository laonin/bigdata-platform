# R148 · 驗收 41 同週期時刻

基線 0686ff9。提交 bd9f229 只有紅測與 [三項失敗摘錄](red.txt)。重現先取距當前約 12 小時的下一個 UTC 整點，用每日下游前五個星期幾構造上游。H2、實際 TaskService 交易、合成快照，未啟動 Worker 或服務。

|測項|觀察與判定|
|---|---|
|下游首發及反向上游改版|本次每日 14:00Z，12/31 至 1/4 週四至週一均對齊。原先兩方向都放行，現在兩者均回 DEPENDENCY_SLOT_MISMATCH，附雙方 ID 與第六點 2027-01-05T14:00Z。未改寫發佈版。|
|整點→每 15 分、每日 00:05、週一→每日|整點只對齊 :00，另三刻不匹配。00:05 與整點無交集。週一僅能滿足星期一。三者均拒絕。UTC 每週一零點接台北每日 08:00 通過。|
|高頻與週界|2024-01-07T23:59:59Z 之後每小時對工作日每小時，首 32 點對齊，1/13 00:00Z 首個週六被日界抽查攔下。發佈查 32 個真實觸發加最多 7 個日界樣本，畫面仍預覽 5 點。只保證樣本，不是全曆證明。|
|舊版跳時|合成舊版下游 07:30Z 等紐約 02:30。2024-03-10 缺該時刻，前日成功。重建 planner 並推進測試時鐘 30 日仍等待、嘗試 0，原因由空變 UPSTREAM_SLOT_MISMATCH。注入同刻 RUNNING 後原因清空，SUCCESS 才進 QUEUED。|
|對照|相符的遲到、T-1 缺失均無此警示。T-1 依原綁定放行。同批回歸覆蓋 V7 重建、批次分頁與已知失敗優先。|
|操作|從實例摘要開詳情，按「核對排程與版本」看該版 Cron 與時區。有權限時列該版同週期上游，可進入核對並返回。只看目前圖無法確定歷史依賴。無日誌權限仍有診斷。|

診斷只描述上次核對時的已發佈排程，無法證明歷史缺口永久不可補。保留原槽位等待，不重置時間，不因診斷改變派發。現行排程更正只影響未來。若舊時刻確實無法補齊，由有權者核實寫入與依賴後選擇是否終止等待，另行預覽包含必要上游的補算。批次成功不能冒充原 CRON。

## 複跑

- JDK 17，Maven 離線 `mvn -o -pl platform-offline-scheduler -am "-Dtest=com.bdp.offline.**.*Test" -Dsurefire.failIfNoSpecifiedTests=false test`，288/288。只跑新增案例可改用 `-Dtest=SlotWindow148Test`。
- platform-ui 下 `node --test tests/offline.test.mjs`，61/61，React 合成元件驗英文摘要與無日誌指引，四語鍵完整。另跑 `node node_modules/typescript/bin/tsc --noEmit` 通過。
- `openspec validate offline-task-scheduler-and-fine-grained-rbac --strict --no-interactive` 通過。
- 未連線 MySQL、正式環境或外部引擎，未做瀏覽器視覺測試、持續大圖效能測量或多主競爭。每頁僅快取至多 512 個上游排程，僅在缺同刻 CRON 時增加版本查詢。