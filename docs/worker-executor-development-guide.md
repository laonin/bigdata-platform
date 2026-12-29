# 離線 Worker 開發與驗證

## 服務邊界

既有 `offline-backfill-runner/worker_server.py` 繼續服務同步特徵回補。非同步路徑為同一伺服器的 `POST /api/v1/worker/offline`，必須同時完成雙向 TLS、時間戳、一次性 nonce 及現有 HMAC 驗證。未設定獨立狀態目錄時，非同步路徑回傳 503。開發用明文 HTTP 也不能啟用此路徑。

`OfflineWorkerConfiguration` 使用 `bdp.backfill.worker` 下的 `url`、`shared-secret`、`ca-cert-path` 或 `ca-cert-pem`、`client-cert-path`、`client-key-path`。URL 指向固定 Worker 的 HTTPS 根位址，不加 API 路徑。禁止重新導向，不允許降級到本機執行。控制面對每次 HTTP 操作重新產生簽章，重試同一嘗試須保留原派發識別碼。

## 安裝與啟動

選用專屬 Python 3.10 或 3.11 虛擬環境。安裝命令及下列啟動命令從儲存庫根目錄執行。正式環境請以服務管理器注入敏感設定，禁止在命令列傳入金鑰。若已有單獨回補服務，應在維護窗口升級原服務。

```sh
python -m pip install -r offline-backfill-runner/requirements-offline.txt
python offline-backfill-runner/worker_server.py --require-tls
```

| Worker 設定 | 預設或要求 |
|---|---|
| `BDP_WORKER_TLS_CERT`、`BDP_WORKER_TLS_KEY`、`BDP_WORKER_TLS_CLIENT_CA` | 伺服器憑證、私鑰與受信任的控制面用戶端 CA 路徑 |
| `BDP_WORKER_SHARED_SECRET` | 由機密管理系統注入，與控制面同源 |
| `BDP_OFFLINE_STATE_DIR` | 無預設，使用每個節點專屬、受限且可持久寫入的本機絕對目錄 |
| `BDP_OFFLINE_WORKER_ID` | 與固定服務端點對應的唯一識別碼 |
| `BDP_OFFLINE_CAPACITY` | 預設 2，範圍 1 至 32，探針也佔用名額 |
| `BDP_OFFLINE_SOURCES_FILE` | 受保護來源清單絕對路徑。Linux 檔案權限設為 0600，Windows ACL 限 Worker 服務身分 |
| `BDP_OFFLINE_METADATA_UUID`、`BDP_OFFLINE_METADATA_DATABASE`、`BDP_OFFLINE_METADATA_USER` | MySQL 任務必填。僅提供控制面伺服器實際 UUID、庫名及帳號名，不提供控制面密碼 |
| `BDP_OFFLINE_PODMAN`、`BDP_OFFLINE_SCRIPT_IMAGE` | 腳本執行必填，受信任 Podman 絕對路徑及預先拉取的固定映像摘要 |
| `BDP_SCHEDULER_SHELL_ENABLED` | Worker 預設關閉。明確設定為 `true` 才可額外檢查簽署授權與隔離條件 |

Docker 組建已包含 Python 模組及依賴。既有 Compose 和 Helm 的回補容器沒有預設啟用新功能。上線前須配置私有狀態卷與唯讀來源掛載、分配固定端點，並獨立驗證出站規則。標準回補映像不附 Podman。請勿將主機容器管理 socket、控制面設定目錄或高權限掛載交給任務容器。

## 來源註冊與隔離

控制面 `bdp.scheduler.sources` 以環境主鍵映射來源清單。每筆設 `id`、`name`、`type`、`database`、`physicalClusterId`。Worker 的 JSON 頂層為陣列，每筆以 `environmentId`、`datasourceId` 對應環境主鍵與來源 ID。兩者為正整數。必須唯一匹配且 `type`、`physicalClusterId`、`database` 一致。請求不能覆蓋目標主機、連接埠與憑證。變更清單時採原子換檔，重新驗證來源後才恢復派發。

| 類型 | Worker 需額外提供的欄位與限制 |
|---|---|
| `MYSQL_SQL` | `host`、`port`、`user`、`password`、`caFile`。實體識別為 `@@server_uuid`，須與控制面不同。庫與服務帳號也必須獨立 |
| `DORIS_SQL` | 同上。實體識別為 `doris-cluster-` 加上 `SHOW FRONTENDS` 回傳的 ClusterId |
| `STARROCKS_SQL` | 同上。實體識別前綴改為 `starrocks-cluster-`。若無法讀取 ClusterId 則拒絕 |
| `HIVE_SQL` | `host`、`port`、`user`、`caFile`、`auth`。LDAP 或 CUSTOM 另需 `password`。KERBEROS 使用 `cache` 票據路徑與可選的 `service`，預設 hive，須另備系統 GSSAPI 與 SASL Kerberos 支援 |
| `PYTHON` | 不連外時可不指定來源。需要 HBase 等 ETL 連線時登記專用 `network` 和 `taskSecret`，限 `bdp-task-` 開頭的 Podman 網路與機密名稱 |

MySQL 使用受保護的伺服器識別、TLS 主機校驗、實際庫、`CURRENT_USER()`、`CURRENT_ROLE()` 及 `SHOW GRANTS` 共同驗證。僅接受直接授予該庫的 SELECT、INSERT、UPDATE、DELETE 子集。禁止角色繼承、跨庫、萬用庫名及授權轉授。庫名內底線需在授權語句中跳脫。即使 SQL 靜態判斷遺漏也要由資料庫阻止跨庫操作。拒絕無法核實的授權語法。部署時還須隔離伺服器與網路，禁止賦予任務帳號讀取管理庫的能力。

Hive 僅透過 TLS Thrift 連線。HS2 無通用實體 UUID，實體映射由管理設定、受信任端點憑證及 `current_database()` 一同約束。Kerberos 每次嘗試複製獨立票據，工作目錄回收時刪除。Hive、Doris、StarRocks 仍需在各自已授權環境確認服務版本、授權模型及取消行為。

## 派發、恢復與日誌

| action | 請求與效果 |
|---|---|
| `heartbeat` | 取得 Worker ID、容量、UTC 毫秒時間戳 |
| `probe` | 傳 `type` 及 `datasource`，核驗實際 SQL 連線，不接受業務腳本。上限 10 秒 |
| `submit` | 傳 `dispatchId`、`type`、`script`、`timeoutSeconds`，以及所需的 `datasource`。上限 86400 秒 |
| `status` | 傳 `dispatchId` 及已保存的最後序號 `after`，預設 0。依 `hasMore` 逐頁續取 |
| `cancel` | 只取消指定派發碼，等待終態再判定清理結果，禁止自動重放 |

`offline_dispatch.py` 在本機 SQLite 先保存唯一派發碼與請求摘要。相同識別碼與內容重送只回覆狀態，內容衝突回傳 409，容量不足回傳 429。日誌序號從 1 起算，每頁最多 32 段，每次嘗試最多 128 段，每段上限 1024 字元。過長內容、敏感欄位及金鑰區塊遮罩。含外部機密的 Python 任務不傳回原始輸出。SQL 只傳回語句序號、影響行數或固定錯誤碼，部分引擎只支援未知行數，摘要不等於資料一致性證明。

單一狀態目錄由作業系統檔案鎖保護，請勿以負載平衡器在不同 Worker 間輪詢同一嘗試。終態日誌保留七天，啟動與新派發時每次回收至多 32 個已到期嘗試。摘要持續保留以阻止重播，應監控磁碟容量。若終態無法落盤，節點應停止受理，修復儲存後重啟。重啟時未結案嘗試轉為 `LOST`。先查核外部 SQL 或容器是否仍執行及寫入是否已提交，再決定是否以新派發碼重跑。不可直接清空狀態庫來解除重複派發錯誤。

## 腳本與進程邊界

`offline_process.py` 採環境白名單與單次工作目錄。Windows 先綁定 Job Object 再交付輸入，限進程數、記憶體與 CPU 時間，最後句柄關閉時終止後代。Linux 以新進程組管理，受信任 SQL 子進程另外設定父進程死亡訊號、CPU 與記憶體限制。SQL 終止會先請求 Hive 取消或在已核驗連線上取消 MySQL 查詢，保留三秒清理時間。若失聯仍需在遠端確認查詢及交易結果。

環境白名單無法隔離任意腳本。Python 與 Shell 必須部署獨立、低權限的 Podman 執行環境。每個任務使用一次性容器、唯讀根檔案系統、非 root 使用者、無主機掛載、單 CPU、512 MiB 記憶體、32 個進程及 64 MiB 暫存工作區。預設無網路。需要 HBase 時在固定映像內預裝相容驅動，從 `/run/secrets/source` 讀取該任務最小權限設定，網路必須於部署層限制到指定服務。驗證容器引擎、資源控制器與防火牆均可強制執行後才能開啟。無隔離設定時拒絕，無主機直接執行的備援路徑。

Shell 還需控制面的 `bdp.scheduler.shell.enabled=true`、`scheduler:task:shell` 權限，以及 Worker 已開啟並收到簽署過的 `shellAuthorized=true`。控制面與 Worker 均預設關閉。

## 新增執行器

1. 在 `offline_executor.py` 的 `TaskTypeExecutor` 協定下實作新工廠。每次派發建立新物件，禁止共用驅動連線與可變狀態。
2. `validate` 只檢查設定，`prepare` 開始後即使失敗也會進入 `cleanup`。不可讀取整個主服務環境、以字串拼接命令或暴露驅動例外。
3. `execute` 定期檢查單調期限與取消事件。讓 `cancel` 可以從 HTTP 執行緒安全重入。禁止清理其他派發的資源。
4. 在 `build_registry` 加入工廠，補充控制面的來源型別、權限及前端選項。重複類型會被拒絕，未註冊的 Spark、Flink Batch 保持不可執行。
5. 以合成資料測試重複下發、憑證隔離、逾時、取消、清理失敗與重啟。執行下列命令前先備妥 OpenSSL 與 JDK 17，Java 串接測試可透過 `BDP_TEST_PYTHON` 指定獨立環境直譯器。

```sh
python -m unittest discover -v -s offline-backfill-runner
```

設定 `BDP_TEST_MYSQLD` 為獲准的本機伺服器執行檔時，測試才會建立獨立暫存資料目錄、私有 CA、合成帳戶和回環動態埠。沒有此設定時此項列為跳過，不可視為實機通過。另以 Maven 執行 `OfflineWorkerBridgeTest` 驗證控制面與 Python 實際通訊。合成執行器測試只證明協定和本機生命週期，不能替代實際 Podman、Linux、Kerberos 或外部服務驗收。
