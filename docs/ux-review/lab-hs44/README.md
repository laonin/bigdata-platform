# R44 排程器到 Spark Thrift Server 的 HIVE_SQL 驗收

**第一句已提交，即使 affected 為 0，第二句缺表或逾時後都只派發一次。** 兩批均在首次終態、跨過 2 秒重試間隔並繼續 tick 後各讀回一次。每個新增的業務鍵都只出現一次，兩個尾句均未執行。單句缺表能正常重試，排除了整體禁用重試的解釋。

## 完整 run.sh 實測

2026-12-30 07:01:46 至 07:05:48 UTC，含全新準備和錯開其他 JVM 啟動的等待。隔離程序於 07:03:18 開始。5 個 CRON 實例、6 次派發、10 次獨立 TLS 讀回，退出碼 0。

| 實例與內容 | 終態與嘗試次數 | 台帳原因 | 兩次讀回均一致 |
|---|---|---|---|
| 1 建表、追加、求和 | SUCCESS / 1 | `affectedRows=0` | (1,14)、(2,27) |
| 2 追加、查缺表、尾句 | FAILED / 1 | `SQL_PARTIAL_EXECUTION:SQL_EXECUTION_FAILED` | 新增 (3,99) 一筆，無 id 30 |
| 3 單句查同一缺表 | FAILED / 2 | `SQL_EXECUTION_FAILED` | 仍為三筆 |
| 4 追加、慢查詢、尾句 | TIMEOUT / 1 | `SQL_PARTIAL_EXECUTION:SQL_CANCEL_UNCONFIRMED` | 新增 (4,77) 一筆，無 id 40 |
| 5 單句同一慢查詢 | TIMEOUT / 1 | `SQL_CANCEL_UNCONFIRMED` | 仍為四筆 |

```text
instance/attempt   dispatch ID                            ledger ms   Worker status/error
1/1                56806d3e-4433-4f0d-b071-e1e10c0719f0       17186   SUCCESS
2/1                f9c66561-a6fb-4d1c-a0e7-9680920c3bd3        3785   FAILED SQL_EXECUTION_FAILED
3/1                fa24b801-a088-43d5-9fc3-8cfdfec84b20        1621   FAILED SQL_EXECUTION_FAILED
3/2                6a65a17e-4817-4381-8a3a-37a34bd98b30        2054   FAILED SQL_EXECUTION_FAILED
4/1                6c9c548d-944c-443d-b673-2c2940e519e0        8475   TIMEOUT SQL_CANCEL_UNCONFIRMED
5/1                60dd6bb9-d1e6-4f2c-a784-e37fea23535e        8475   TIMEOUT SQL_CANCEL_UNCONFIRMED
TLS rows slow-final [(1, 14), (2, 27), (3, 99), (4, 77)]
```

- Worker SQLite 六次 affected 均為 0。實例 2 的日誌為 `statement 1 affected 0`、`SQL_EXECUTION_FAILED`。實例 3 第一次失敗後排程器轉 RETRY_WAIT，2067 ms 後更換派發 ID 重試。
- 實例 4 和 5 均設定 5 秒逾時。實例 4 多出首行 `statement 1 affected 0`，兩者均依序記錄 `QUERY_CANCELLED`、`SQL_CANCEL_UNCONFIRMED`。在停止 Spark 前，依執行順序核對兩個 8 分區查詢的 HS2 cancelOp 和 Spark job group。操作 `c9d8db3e-3f54-44aa-a381-1757f1d191c0` 對應 job 33、stage 40、task 34，操作 `7553c8a1-5188-44f6-9e0d-de17706a3c8f` 對應 job 42、stage 51、task 44。兩個 job 均為 cancelled，所列 task 均為 TaskKilled。
- **確認狀態有差異。** 遠端確已取消，Worker 仍採保守分類。依 `offline_sql.py` 的 Hive 路徑，`QUERY_CANCELLED` 表示輪詢取得 CANCELED_STATE。`offline_process.py` 還要求沒有未確認標記或管線錯誤才會追加 `SQL_CANCEL_CONFIRMED`。此輪未收集足以區分清理逾期和管線異常的證據。建議將兩者分開記錄。單句慢查詢已確認後的自動重試分支本輪未命中。
- Spark 停止前，session 22、operation 65、job 49、task 51 組 ID 全部閉合，倉庫無 `_temporary` 或 `.hive-staging*`。H2 執行 SHUTDOWN，Worker 退出 0，Spark 經 SIGTERM 退出 143。無 TCP 監聽或 attempt 暫存目錄。Spark VmHWM 495540 KiB，整個服務階段 RSS 取樣峰值 753768 KiB，約 736 MiB。校驗來源未變，退出後另查私有目錄已不存在。

## 第一批四案

2026-12-30 06:58:45 至 07:00:53 UTC，以已備妥的私有 venv 和 JAR 啟動 `isolated.sh`。四個正式 CRON 實例、五次派發、八次獨立讀回。下列耗時為台帳 finished_at 減 started_at，包含遠端處理和對帳等待。

| 案例 | 派發 ID | 耗時 ms | 實際結果 |
|---|---|---:|---|
| success | `637ab163-fa2d-4c07-b4c0-42444c359579` | 14364 | SUCCESS，三句均回報 affected 0，實際有 (1,14)、(2,27) |
| partial | `879dbeef-3963-42b4-b095-b6017a0051c0` | 3083 | FAILED，`SQL_PARTIAL_EXECUTION:SQL_EXECUTION_FAILED`，只新增一筆 (3,99) |
| control 1 | `2f6b927f-9a06-4677-a762-04525cc1b27b` | 1421 | Worker FAILED，台帳 RETRY_WAIT |
| control 2 | `7b44c390-5be9-41fb-a3c0-7c16ce70ba28` | 1332 | 等 2061 ms 後重試，FAILED，資料不變 |
| timed | `ed367f04-1703-4c13-8050-ece11bd3b320` | 7195 | TIMEOUT，`SQL_PARTIAL_EXECUTION:TIMEOUT`，只新增一筆 (4,77) |

timed 的 Worker 依序記錄 `statement 1 affected 0`、`QUERY_CANCELLED`、`SQL_CANCEL_CONFIRMED`。HS2 操作 `c157647e-03fe-40e1-bdd0-10eb08b02a5f` 有 cancelOp 和 closeOp，Spark job 33 結束於 cancelled，stage 40 的 task 35 為 TaskKilled。兩個部分提交案跨過重試間隔仍各一次，後續 INSERT 的 id 30 和 40 均不存在。

第一批停止後核對 session 18、operation 54、job 40、task 42 組 ID 全部閉合，無 TCP 監聽或 attempt 暫存目錄。RSS 取樣峰值 736164 KiB。驗收退出碼 0，輸入檔雜湊未變。已移除整個私有目錄，再從零啟動下一批。

## 如何重現

在 WSL Ubuntu-24.04 的 qilin 帳戶進入此工作樹根目錄，使用以下命令。此次機器使用 CPU 13，其他機器請選一顆可用的 CPU。腳本只接受全新的 `/home/qilin/bdp-lab-hs44`，若已存在會退出。

```bash
env -i PATH=/usr/bin:/bin USER=qilin LANG=C.UTF-8 taskset -c 13 nice -n 12 bash docs/ux-review/lab-hs44/run.sh
test ! -e /home/qilin/bdp-lab-hs44
```

- 需要本機 Spark 3.2.4 的 `/mnt/d/service/spark-3.2.4-bin-hadoop3.2/jars`、`/mnt/d/service/maven/repo` 中 `isolated.sh` 所列 JAR、OpenJDK 17、Python 3.12、venv、pip、OpenSSL、iproute2 和可用的非特權 user namespace。準備時從 PyPI 以正常 HTTPS 安裝 `requirements-offline.txt` 至臨時 venv。沒有執行 Maven 或寫入專案 target。
- `isolated.sh` 在私有 PID、mount、network 及 user namespace 內只啟用 lo，清除 capabilities，綁定私有 /tmp。Spark local[1] 與 Java 驗收程序的 heap 上限分別為 800、220 MiB。每 0.5 秒取樣 namespace 的 RSS 總和，超過 2,800,000 KiB 會終止。這是取樣保護，並非硬性記憶體上限。
- Spark Thrift Server 使用獨立 Derby、Parquet 倉庫和 `LabListener` 合成 CUSTOM 認證，另以同類別觀察原生 Spark 事件。兩個 CA 分別用於 Worker mTLS 與 HS2 TLS。金鑰和服務日誌只在 namespace 內的 tmpfs。來源配置使用匿名 memfd。合成憑證及共用密鑰每次重建，無須傳入任何既有密碼。
- `verify.py` 只預建空庫 hs44。表與資料全由排程任務建立。每次核對都用 `offline_sql.connect` 另開 TLS 連線執行 `SELECT id,n FROM events44 ORDER BY id`，逐列比對，不去重。Java 端等待核對完成才繼續。結束後以唯讀方式核對已停止的 Worker SQLite 每個 dispatch ID、狀態、affected、錯誤與依序日誌，排除多派發。
- `Gateway44.java` 使用產品 V6 migration 和兩張前置表，H2 記憶體庫採 MySQL 模式。使用合成 OfflineAccess、來源與環境 44。逐案經 TaskService 儲存、預檢、發布 v1，僅將 next_fire 調到當下，循環呼叫實際 SchedulerMaster.tick()。由 LeaderLease、SlotPlanner、DispatchLedger、正式 offlineWorkerGateway 與 Worker 處理，沒有直接送出 submit。每案聲明冪等、最多重試一次、固定間隔 2 秒、容量 1。追加寫入特意未設去重，若重放即可在讀回中看見。

## 版本與邊界

- 共享分支 `feat/offline-scheduler-and-rbac` 的 HEAD 從 `217c5a9e` 移到 `2a8e6031`。兩版之間用到的產品來源無差異。以實際檔案雜湊確認測試輸入，腳本在編譯後與退出前再次校驗。第二批輸入清單的 SHA-256 是 `04d549fe03e1ca5aeaca4d6cf082052ab88f1dbd39af1130f9857b84ff35c02d`，清單含本機絕對路徑。
- OpenJDK 17.0.21.1、Spring 6.1.14、H2 2.2.224、Python 3.12.3、BDPBackfillWorker/2.0、PyHive 0.7.0、thrift 0.22.0、Spark Thrift Server 3.2.4。Worker 127.0.0.1:18444 強制客戶端憑證，HS2 localhost:19344 校驗伺服器憑證並使用 SASL。兩個端點的獨立握手檢查均為 TLSv1.3 / TLS_AES_256_GCM_SHA384。
- 本批覆蓋單節點正常排程、自動重試與部分提交。使用手動 tick 和 H2，沒有驗收 Spring Boot 全站啟動、真實 MySQL、多主切換、人工重跑、獨立 Apache HiveServer2 或整體故障恢復。失敗或逾時沒有回滾前一句的寫入。此處的防重播只對本批已取得語句完成事件的自動重試路徑成立。

```text
SHA-256
d9a227662ef9037f5c3b3ae17a8c2276a6df018d0530451a4c4bc83e8b0bab3b SchedulerMaster.java
0f3cc5492eba9900e56872b449d3b89c7890101f98292a2d2436726ed8d42c8c DispatchLedger.java
27a7ee0fd53591a8be2c4a23a2c5e1cb9a3c7e22973e3db34af0516de7f3e1a8 OfflineWorkerConfiguration.java
d4ba5a892485a401e90ada18fd51642967227ff03c4897ca3603e26617212dd5 IsolatedWorkerBackfillExecutor.java
dbd742f16805d41a52ce9bee7ddd675c76ad2751f26d1a9ff6657a8ec8b3eb31 worker_server.py
b3757b91de52a49508e2a6a32ba912d38571a66ad583cd4459b9ce479c9be681 offline_sql.py
6a9f0b137c251cd0e0cf6022b480982edc4b1602224d3aaa1dd095983866adb9 offline_process.py
dfb188e9028ec8ac67bb60ecdfd7e76f34a21ff3f7aaa4deb8895d0545eb7fe4 spark-hive-thriftserver_2.12-3.2.4.jar
```
