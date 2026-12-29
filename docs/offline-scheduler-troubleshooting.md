# 離線調度故障排查

## 先確認影響範圍

記錄環境、任務 ID、版號、業務時刻與時區、實例 ID、嘗試編號、批次 ID、Worker ID、派發碼及 API 請求識別碼。先在「調度運維 → 週期實例」查看詳情，核對指定版本與最近嘗試。**若存在寫入副作用，先確認外部引擎的提交結果，再決定是否重跑。**

不要在工單中貼出完整腳本、請求本文、連線字串、憑證、私鑰、會話 Cookie 或完整來源設定。控制面的請求稽核可沿 request_id 追查。非同步執行另使用實例與派發碼關聯，目前沒有把單一分散式追蹤 ID 傳遍所有引擎。

## 登入、開發與發佈

| 現象 | 先查什麼 | 處理 |
| --- | --- | --- |
| 401 | Session、帳戶狀態、登入憑證變更及轉送 HTTPS 是否正確 | 重新登入。若只有跨副本切換時發生，核對會話路由 |
| 403 或畫面無操作入口 | `GET /api/v1/auth/me` 的當前環境權限、實際資源環境、CSRF Cookie 與請求標頭 | 由管理員核對啟用角色與 ALL 聯集，重新載入。不要以停用 CSRF 或授予超管排錯 |
| 只有舊版畫面、深連結找不到 | 前端 dist、靜態目錄、反向代理及 HTML 快取 | 確認與後端相同版本的 UI 已提供服務，讓 /offline-tasks 回退到新 index.html |
| 來源清單空白或 INVALID_SOURCE | 任務類型、環境主鍵、控制面 `bdp.scheduler.sources` | 對照 Worker 來源 ID、實體識別與預設庫。平台原有資料源不會自動加入這份清單 |
| STALE_REVISION、DUPLICATE_TASK | 他人編輯、任務代碼、同層目錄名或重複上游與偏移 | 先保存未提交的編輯內容至合規工作區，再重讀最新版本合併差異。軟刪除不釋出代碼 |
| INVALID_TASK、SECRET_IN_SNAPSHOT | Cron、時區、參數名稱、未加引號的文字模板、疑似機密 | 在預覽中確認時間與參數。從腳本移除憑證，改用受保護的 Worker 來源 |
| LINEAGE_CONFIRMATION_REQUIRED、UNRESOLVED_UPSTREAM | 血緣可信度、候選差異、人工決策及是否已儲存 | 重做血緣分析，核對每個候選的任務和表座標，明確鎖定或排除後儲存 |
| DAG_CYCLE_DETECTED | 回應中的 path、names、同週期邊與正式圖 | 沿首尾重複的路徑找出錯誤依賴。只有確定讀取歷史資料時才能設定負偏移 |

## 從實例狀態定位

| 狀態或現象 | 判斷與處置 |
| --- | --- |
| 未產生實例 | 確認任務已發佈且 ACTIVE、環境啟用、下一次觸發時間及 Master 開關。預設關閉 Master，儲存草稿不會建立正式週期 |
| WAITING_DEPENDENCY | 逐一核對已發佈的有效邊、相同業務時刻、歷史 Cron、水位與同批次物化游標。負偏移按上游實際觸發點回溯。試跑成功不會解除正式依賴 |
| SKIPPED | 已有上游失敗、取消、逾時、失聯或跳過。先處理最早異常的上游，核對下游範圍再建立級聯重跑 |
| QUEUED | 檢查有效租約、Worker 心跳與容量、任務最大並行數、批次狀態及是否被更高優先級工作佔用。暫停批次不接受新派發 |
| DISPATCHED | 派發意圖已落庫，Worker 可能尚未回覆。沿原派發碼查受理記錄，保持原節點與狀態目錄穩定。不可另建派發碼去試探 |
| RUNNING | 比對最近心跳、日誌序號、外部查詢或容器狀態。日誌尚未變化不代表進程停止 |
| RETRY_WAIT | 核對失敗原因、嘗試編號與 ready_at。僅已標明冪等且有剩餘次數的正式任務在可重試失敗後進入退避 |
| CANCEL_REQUESTED | 控制面正在請 Worker 取消。若結果同時完成，以最後核實的狀態為準。不要透過全機進程清理中斷其他任務 |
| TIMEOUT、LOST | 核對外部引擎是否仍執行、是否已提交部分語句或分區。LOST 不自動重試，批次的失敗重跑亦不會選取 LOST |
| 批次 PAUSED | 確認是人工暫停或按日串行因前日異常暫停。人工恢復表示已審閱既有失敗，應先完成對帳 |
| BATCH_PREVIEW_CHANGED | 預覽與提交之間的版本、並發策略、時間或影響範圍不同。重新預覽並確認，不能沿用舊摘要 |

「今日概覽」與實例列表數量不同時，請先核對瀏覽器日期、已載入範圍、試跑與批次過濾條件。批次只顯示最近 100 筆。批次的失敗統計含多種非成功終態，但「重跑失敗實例」只選 FAILED 和 TIMEOUT；沒有可重跑項目會收到 NO_FAILED_INSTANCES。

## 控制面與 Worker 通道

- **WORKER_NOT_CONFIGURED**　核對 HTTPS 根網址、用戶端憑證與私鑰、信任鏈和共享簽章設定。舊的同步回補可用不代表非同步 Worker 已啟用。
- **WORKER_FORBIDDEN、CONTROL_PLANE_DB_FORBIDDEN**　檢查憑證用途、主機名、兩端時間、來源對應及實體識別。MySQL 需核對伺服器 UUID、實際資料庫、帳戶、角色和直接授權。不可改用管理員帳戶或關閉 TLS 檢查繞過拒絕。
- **WORKER_UNAVAILABLE、WORKER_BUSY**　檢查 Worker 進程、專用狀態目錄與檔案鎖、磁碟空間、服務網路及容量。減少補算並發，避免同時發起大量探針。不要清空 SQLite 或刪除仍在使用的鎖檔。
- **WORKER_CHANGED、DISPATCH_NOT_FOUND、DISPATCH_CONFLICT**　檢查是否錯誤切換固定端點、遺失原狀態卷，或相同派發碼對應到不同內容。暫停擴大影響的操作，保存原始派發識別與外部工作記錄，不要自行重送調整過的請求。
- **STALE_LEADER**　舊控制面已失去租約，應由現任節點繼續。若持續發生，檢查資料庫等待、節點停頓、串行 Worker 查詢延遲及租期。不要手動回退 epoch 或直接修改持有人。
- **日誌中斷或 INVALID_LOG_CURSOR**　以已提交的最大序號繼續，核對有無缺口。狀態頁取完後才會提交終態。Worker 長輸出有上限，涉及外部機密時輸出可能刻意遮罩。不得為排查而關閉脫敏。

調度每輪會核對未結案嘗試。控制面在派發起點超過任務逾時另加五秒後會要求取消。依目前對帳邏輯，持續無法取得合法回應且距最後心跳超過 60 秒時可能進入 LOST；這是控制面判斷，不能代替外部提交證據。Worker 重啟時未結案嘗試亦可能標為 LOST。

## 唯讀診斷

以下僅供有權讀取指定測試或維運環境的管理人員使用。問號為 JDBC 綁定參數，請勿將請求參數直接拼入 SQL。第一組為全局治理資訊。其餘查詢按環境限定，禁止繞過平台授權向未獲授權人員提供跨環境資料。

```sql
SELECT id, epoch, expires_at, CURRENT_TIMESTAMP(3) AS db_now
FROM bdp_scheduler_leader_lock WHERE id = 1;

SELECT worker_id, heartbeat, capacity
FROM bdp_scheduler_worker ORDER BY heartbeat DESC LIMIT 20;

SELECT t.code, i.id, i.version_no, i.slot, i.biz_time, i.state,
       i.attempt_no, i.ready_at, i.created_at, i.updated_at,
       a.dispatch_id, a.worker_id, a.started_at, a.heartbeat, a.finished_at
FROM bdp_offline_task_instance i
JOIN bdp_offline_task t ON t.id = i.task_id
LEFT JOIN bdp_offline_task_attempt a ON a.instance_id = i.id
WHERE t.environment_id = ? AND i.id = ?
ORDER BY a.attempt_no;

SELECT a.attempt_no, COUNT(l.seq) AS segments, MAX(l.seq) AS last_seq
FROM bdp_offline_task_attempt a
JOIN bdp_offline_task_instance i ON i.id = a.instance_id
JOIN bdp_offline_task t ON t.id = i.task_id
LEFT JOIN bdp_offline_task_log l ON l.dispatch_id = a.dispatch_id
WHERE t.environment_id = ? AND i.id = ?
GROUP BY a.attempt_no;
```

`started_at - created_at` 是首次派發前的總等待，包含依賴等待、排隊與掃描延遲。`finished_at - started_at` 是單次派發至控制面結案的耗時。現有實例表沒有獨立保存所有狀態進出時間，不能從最後更新欄位精確還原每段等待。正式週期可用 `created_at - biz_time` 估算物化延遲，歷史補算不適用。

從控制面日誌依 `traceId=run-實例主鍵` 串聯同一實例的重試。查找 `offline.wait`，按 from 分組讀取 waitMs。WAITING_DEPENDENCY 代表等待上游與探針，QUEUED 代表已就緒等候容量，RETRY_WAIT 代表退避。scheduleLagMs 僅適用正式週期，同一實例取一次，勿跨狀態累加。查找 `offline.attempt` 的 dispatch 即可關聯 Worker，依 attempt 與 worker 核對執行節點。結案時 elapsedMs 為派發至狀態回報的毫秒數。這些事件在交易提交後才輸出，若日誌收集器中斷，應回到資料表核對結果。

## 保留與恢復

Worker 會分批回收過期終態日誌，持久化派發摘要仍用於去重。控制面目前沒有自動清除歷史實例的排程。請依組織留存期限定期檢查容量，規劃按已結案時間分頁匯出，核對記錄數、還原能力與授權後才進入獨立清理程序。避免刪除仍被歷史依賴、批次重試、稽核或版本對比引用的記錄。若事件涉及授權模型、資料完整性或跨版本回復，依[部署與回滾程序](offline-scheduler-deployment.md)處理。
