# R36　回環 mTLS Worker 與 HIVE_SQL 取消驗收

**結果有兩個生產風險。** 手動取消時，首次讀到 `KILLED` 後 Spark task 又執行了 448 ms 才結束。手動取消和超時都保留了已成功的第一句寫入，換新派發 ID 重試整段 SQL 會重複寫入。最終觀察未發現未結束的工作或連線。這一批不能證明終態立即停止遠端運算，或跨語句重試具備冪等性。

## 最後一輪實測

呼叫端以用戶端憑證、每次新 nonce 和 HMAC 呼叫真正的 `worker_server.py`，經 `POST /api/v1/worker/offline` 送出 probe、submit、status、cancel。Worker 在 `localhost:18436` 要求雙向 TLS，SQL 子程序以驗證伺服器憑證的 TLS 和 CUSTOM SASL 連到 `localhost:19336`。兩端均驗證 TLS 1.3、`TLS_AES_256_GCM_SHA384`。測試端以獨立連線建立 `hs36` 資料庫及回讀資料。建表、預熱與案例 SQL 均由 Worker 派發。

伺服器是獨立 JVM 的 **Spark Thrift Server 3.2.4**，使用 HiveServer2 協定、Spark SQL、本機 Derby 與 Parquet。未重跑 standalone Apache HiveServer2，亦未涵蓋排程器自動重試、遠端叢集或故障轉移。

| 觀察 | 手動取消 | 超時 |
|---|---|---|
| Worker 終態與錯誤碼 | `CANCEL_REQUESTED → KILLED`，`KILLED` | `TIMEOUT`，`TIMEOUT` |
| 自送出至首見終態 | 6.453 s | 設定 5 s，實測 6.982 s |
| Worker 日誌 | `statement 1 affected 0`、`SQL_CANCEL_UNCONFIRMED` | `statement 1 affected 0`、`QUERY_CANCELLED` |
| Spark | job 10、stage 11 取消，1 個 TaskKilled | job 27、stage 28 取消，1 個 TaskKilled |
| 首見終態後立即取樣 | 仍有 1 session、1 operation、1 job、1 task，約 0.69 s 後歸零 | 上述四項皆為 0 |
| 重送相同 ID | 原 `KILLED`，無新事件 | 原 `TIMEOUT`，無新事件 |
| 新 ID 重試相同 SQL，時限 90 s | `SUCCESS`，16.609 s | `SUCCESS`，12.162 s |

下表以耗時語句的第一個 Spark task 啟動為零點，單位為毫秒。Spark job 和 task 採事件內建時間戳，Worker 採呼叫端首次收到終態的時間，含輪詢與傳輸延遲。兩者使用同一台 WSL 主機時鐘。

| 事件 | 手動取消 | 超時 |
|---|---:|---:|
| 送出 cancel POST | 444 | — |
| 首次收到 Worker 終態 | 3751 | 4510 |
| HS2 OperationCanceled | 未觀察到 | 4260 |
| Spark job cancelled | 4150 | 4274 |
| 最後一個 task 被終止 | 4199 | 4314 |

手動取消觀察到 session 斷開與 operation 關閉，沒有明確的 HS2 取消確認。超時案例有明確取消事件，task 比首次收到終態早 196 ms 結束。這些時間值是單次樣本。前一輪手動取消也曾出現 `SQL_CANCEL_UNCONFIRMED`。最初校準時事件解析漏掉換行，未送出手動取消，該輪不計入驗收。

## 寫入與殘留

每案串行執行三句。先向 `audit` 寫入 `before`，再將 `range(0,12000000,1,8)` 的筆數與逐列摘要字串長度總和寫入 `facts`，最後向 `audit` 寫入 `after`。觀察到八分區 stage 的 task 開始且 Worker 仍為 RUNNING 後才送出手動取消。超時案不送取消請求。

- 兩案中斷後皆為 `facts=[]`、`audit=['before']`。首次終態時 SQL 子程序、已建立的 HS2 TCP 連線、attempt 目錄和已檢查的 staging 目錄均為 0。
- 新 ID 重試後每案均為 `facts=[(12000000,768000000)]`、`audit=['after','before','before']`。再次重送成功的 ID 沒有多出結果。等候 3 s 後再讀，兩案合計仍只有兩筆 facts。正式重試前應核對已提交的前置寫入，或以業務鍵去重。
- 最終按 ID 配對的開始與結束事件為 HS2 session 19/19、operation 63/63、Spark job 44/44、task 60/60。停止 Worker 後唯讀核對 SQLite，setup 與兩個 retry 為 SUCCESS，原兩案仍為 KILLED、TIMEOUT。命名空間內無剩餘 TCP 監聽器，測試 JVM、Worker 與臨時目錄均已回收。

## 重現

在 Ubuntu-24.04 以 `qilin` 從儲存庫根目錄執行。需要 Java 17、Python 3.12、pip 與編譯標頭、OpenSSL、非特權 namespace、CPU 13 和現有的 `/mnt/d/service/spark-3.2.4-bin-hadoop3.2/jars`。

```bash
env -i PATH=/usr/bin:/bin USER=qilin LANG=C.UTF-8 taskset -c 13 nice -n 12 bash docs/ux-review/lab-hs36/run.sh
```

[run.sh](run.sh) 拒絕既有的 `/home/qilin/bdp-lab-hs36`，只從 PyPI 安裝 runner 的 Python 相依套件。偵測到最近 60 s 內啟動的 JVM 時延後啟動。私有網路僅有 loopback，服務以 UID 1000、零有效 capabilities 執行。Spark 使用 `local[1]`、800 MiB heap，最後一輪 JVM 常駐記憶體峰值 504,340 KiB。一次性密碼使用匿名管線或記憶體檔案，憑證、金鑰與服務日誌僅在私有 tmpfs。

[LabListener.java](LabListener.java) 提供合成認證及唯讀事件觀察。[check.py](check.py) 核對事件、HTTP 狀態、獨立 SQL 讀回與最終殘留。腳本成功代表重現上述行為，包括重試造成的重複前置寫入。若機器負載導致未觀察到運算中的 task，腳本會停止，不能算作取消通過。

本次分段執行安裝、隔離測試和清理，重用同一份本機 jar 副本與 venv，每輪建立新命名空間與資料庫。最後的事件配對與 SQLite 檢查已在同一輪停止後的測試資料上執行，再併入腳本。未另跑整套包裝腳本。測試前後 runner 檔案雜湊一致。

| 檔案 | SHA-256 |
|---|---|
| worker_server.py | `dbd742f16805d41a52ce9bee7ddd675c76ad2751f26d1a9ff6657a8ec8b3eb31` |
| offline_dispatch.py | `cb81543784c4ad2854bc327af14a1b59bf4c44dec7fdc9abd7da23ae94a5dc43` |
| offline_process.py | `428a4ac3f092dd9d2c99fe4bb272dee89e21ee504ccbf5421efa1c4394f0553c` |
| offline_sql.py | `f2eb7e69f614af44f1e7d2383f9f0999947222d3d75f7ba0a565fa2a02c9a83f` |
| spark-hive-thriftserver_2.12-3.2.4.jar | `dfb188e9028ec8ac67bb60ecdfd7e76f34a21ff3f7aaa4deb8895d0545eb7fe4` |
