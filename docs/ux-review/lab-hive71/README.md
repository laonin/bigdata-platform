# R71 原生 Apache HiveServer2 與 HIVE_SQL

基線 `57c2319d38c2`，Windows 的獨立 detached worktree `bdp-r71-hive`，在 WSL Ubuntu-24.04 執行。R44、R45 使用 Spark Thrift Server。本輪直接啟動發行包的 `org.apache.hive.service.server.HiveServer2`，搭配本機檔案、內嵌 Derby 及程序內 Hadoop LocalJobRunner。選用 Hive 發行包保留的 MR 模式，Tez JAR 只提供類別依賴。未啟動 Spark、YARN、HDFS、獨立 Metastore 或平台排程器。

## 最終腳本實測

**14 次派發符合預期，含 8 次 SUCCESS、4 次預期 FAILED、1 次 TIMEOUT、1 次 KILLED。** 另有 1 次成功 probe。2026-12-30 UTC，隔離階段 15:13:03 至 15:15:15，PowerShell 退出碼 0。Hive 回傳 `4.2.1 r0f4761a83b40a279560359fa611a65774e42324b` 和目前庫 `lab71`。兩個端點的 TLS 抽查均取得 TLSv1.3、TLS_AES_256_GCM_SHA384。HS2 拒絕錯誤密碼，客戶端使用錯誤 CA 時驗證失敗，Worker 對缺少客戶端憑證回覆 TLS certificate required。

| 派發 | Worker 結果 | 獨立核對或觀察 |
|---|---|---|
| create、typed | SUCCESS | 樣本表兩列。比對 HS2 的 INT、BIGINT、DECIMAL、BOOLEAN、STRING、DATE、TIMESTAMP、DOUBLE 型別與實值。包含 `9007199254740993`、`10.25`、`合成甲`、閏日和微秒 `123456`。PyHive 將 DATE 解成字串。 |
| empty、nulls | SUCCESS | `id=99` 得空集合。另一查詢 `label IS NULL` 得 `(2, None, None)`。 |
| limit、cap | SUCCESS、FAILED | `ORDER BY id LIMIT 1` 得一列 `(1,)`。257 句超過產品上限 256，子程序回 `UNSAFE_SQL`。 |
| missing、syntax | FAILED | 查缺表與語法錯誤各回 `SQL_EXECUTION_FAILED`。 |
| insert | SUCCESS | 建表、寫入、求和三句全部回 affected 0，另查 id 為 1、2，總和 3。 |
| partial | FAILED | 寫入 3 後查缺表，記錄 `statement 1 affected 0` 與 `SQL_EXECUTION_FAILED`。讀回 1、2、3，無尾句的 4。已完成寫入保留。 |
| source、timeout、cancel、reuse | SUCCESS、TIMEOUT、KILLED、SUCCESS | 建立慢查詢來源，兩次中斷後再次提交短查詢，重讀兩張小表內容未變。 |

### HS2 確認取消後仍有本機計算

250 萬列合成文字在一個 30,000,000 byte 檔案。兩案均執行 `SELECT sum(length(sha2(concat(n,n,n,n),256))) FROM manyrows`。逾時由 Worker 6 秒時限觸發。人工案使用 30 秒上限，提交滿 3 秒且看見 LocalJobRunner 執行緒才送 cancel。兩案都有 `QUERY_CANCELLED`、`SQL_CANCEL_CONFIRMED`，HS2 也都記錄成功取消、移除與關閉。

| 案例 | 提交至觀察終態 | 觀察終態至未見該執行緒 | 其間至少新增 CPU 時間 | HS2 operation |
|---|---:|---:|---:|---|
| TIMEOUT | 6.61 s | 3.58 s | 3.28 s | `9ba3a67c-2582-483b-8d5d-43088dd450ee` |
| KILLED | 3.68 s | 7.16 s | 6.85 s | `13f43640-c4b0-4653-abd0-3320347c28a1` |

對應 map 分別是 `attempt_local2105171343_0007_m_000000_0`、`attempt_local1018983878_0008_m_000000_0`。兩者都已開始，至執行緒消失均未見相同 attempt 的 Finishing task 訊息。**確認取消只證明當前 HS2 operation 的狀態，不能據此斷言本機算力已釋放或上一句已回滾。** 這支腳本等執行緒消失才送下一案，逾 65 秒則失敗。

停止後唯讀核對 Worker SQLite 的 14 個派發 ID、終態、affectedRows、錯誤及有序日誌，全部與 API 相符。25 個 session、77 個 operation 依 ID 各開關一次，倉庫無 `.hive-staging*` 和 `_temporary`。Worker 退出 0，HS2 經 SIGTERM 退出 143。namespace RSS 取樣峰值 763,664 KiB，停止後無 TCP 監聽或 attempt 目錄，六個 Worker 輸入檔雜湊未變，已刪除此輪私有目錄。

### 先前較大批次

同日 15:09:48 至 15:12:20 UTC 的開發版本另跑 500 萬列，退出 0。當時未加客戶端缺證測試，LIMIT 未排序，人工取消按時間發送。24 個 session、74 個 operation 閉合，RSS 取樣峰值 1,125,704 KiB。觀察到 TIMEOUT、KILLED 後分別再等 31.06、33.11 秒才未見相應執行緒，CPU 時間分別至少再增 30.46、32.67 秒。兩輪工作量和機器負載不同，不能從此推算固定取消延遲。

## 重跑

在 Windows PowerShell 執行下列命令。需要此機的非特權 WSL 帳戶、CPU 12 與 13、可用的 user namespace、約 5 GiB 可用磁碟，以及 bash、curl、tar、coreutils、util-linux、procps、iproute2、OpenSSL、Python 3.12、venv、pip、setuptools、wheel。無須管理員權限。

```powershell
Set-Location -LiteralPath 'C:\Users\qilin\.gemini\antigravity\scratch\bdp-r71-hive'
foreach ($phase in 'fetch', 'run') {
    wsl.exe -d Ubuntu-24.04 --exec /usr/bin/env -i PATH=/usr/bin:/bin USER=qilin HOME=/home/qilin LANG=C.UTF-8 /bin/bash --noprofile --norc docs/ux-review/lab-hive71/run.sh $phase
    if ($LASTEXITCODE -ne 0) { throw "Hive lab failed ($phase)" }
}
```

- `fetch` 僅補齊 [packages.lock](packages.lock) 中缺少的檔案，下載後比對固定雜湊。已存檔不符時停止，無降級或自動換站。快取齊全時可只跑 `run`。如 Apache 將舊版歸檔，須先核對官方歸檔及相同雜湊。
- `run` 重驗全部檔案，於全新私有目錄與 network、PID、mount、user namespace 中離線建 wheel 和 venv、解壓、編譯、初始化、測試與清理。使用 `env -i`，不需要提供密碼或任何現存設定。目錄固定為 `~/bigdata/lab-hive71`，常態保留僅供複跑的下載快取。每輪 `run.XXXXXXXX` 由 EXIT trap 移除，結束時檢查該目錄已消失。
- 只啟用 lo，啟動後清除 capabilities，私有 /tmp 及 keys tmpfs。HS2 綁定 `127.0.0.1:19371`，停用 Web UI、預熱 Tez 與 scheduled query executor。HS2 TLS 驗證 CA 和 IP，SASL PLAIN 使用 [Account71](Account71.java) 的單一合成帳戶。一次性 CA 分開簽發，Worker 綁定 `127.0.0.1:18471`，以 mTLS 和 HMAC 驗證，資料源映射經 0600 memfd 傳入。兩個服務都在同一私有 namespace。
- CPU affinity 為 12、13，nice 14。JVM 設定 2 個處理器、heap 1152 MiB、direct 192 MiB、metaspace 384 MiB、code cache 96 MiB。每約 350 ms 取樣 namespace RSS 和 TCP 監聽，超過 2,306,867 KiB 或看見非預期監聽則失敗。取樣不是硬性記憶體限制，也無法排除間隔內的瞬時變化。整個 namespace 限時 360 秒。

## 套件與查證

| 來源 | 本機核對方式 |
|---|---|
| [Apache Hive 4.2.1](https://hive.apache.org/general/downloads/) | 官方二進位包與 [SHA-256](https://downloads.apache.org/hive/hive-4.2.1/apache-hive-4.2.1-bin.tar.gz.sha256) 一致。連線設定參考 [Apache HS2 指南](https://hive.apache.org/docs/latest/admin/setting-up-hiveserver2/) 並核對該版 hive-default.xml.template。 |
| [Apache Hadoop 3.4.1](https://downloads.apache.org/hadoop/common/hadoop-3.4.1/hadoop-3.4.1.tar.gz.sha512)、[Apache Tez 0.10.5](https://downloads.apache.org/tez/0.10.5/apache-tez-0.10.5-bin.tar.gz.sha512) | 分別對照連結的官方 SHA-512。Hadoop 版本依據 [Hive 4.2.1 POM](https://github.com/apache/hive/blob/rel/release-4.2.1/pom.xml)。Tez 版本對照 Hive 發行包內的 tez-api JAR。 |
| [Eclipse Temurin 21.0.13.1+2](https://github.com/adoptium/temurin21-binaries/releases/tag/jdk-21.0.13.1%2B2) | WSL 原有 JDK 17，Hive 4.2.x 要求 JDK 21。[Adoptium API](https://api.adoptium.net/v3/assets/latest/21/hotspot?architecture=x64&image_type=jdk&os=linux&vendor=eclipse) 提供發行 URL 和 SHA-256，當次結果鎖在 packages.lock，不隨 latest 自動升版。 |
| Python 依賴 | 依專案 [requirements-offline.txt](../../../offline-backfill-runner/requirements-offline.txt) 從 PyPI 解析，含間接依賴共 10 個發行檔。固定 files.pythonhosted.org 檔案網址與 SHA-256，離線建置另以 [deps.txt](deps.txt) 的雜湊核驗。 |

來源驗證範圍為 HTTPS 官方端點與發布的雜湊，未做 PGP 簽章驗證。本機舊 `hadoop-3.3.3.tar.gz` 的 SHA-512 為 `8c8f4551…1448cccc`，與 [Apache 歸檔值](https://archive.apache.org/dist/hadoop/common/hadoop-3.3.3/hadoop-3.3.3.tar.gz.sha512) `1f576268…687f58b3` 不符，未採用，也未改動該包。此差異不能單憑雜湊判定成因。

## 測試邊界

- [verify.py](verify.py) 直接透過專案 mTLS Worker 的 probe、submit、status、cancel API，沿用產品驗證、隔離 SQL 子程序及 SQLite。Worker 的 Hive 路徑檢查 operation 狀態，沒有把 SELECT 結果列回傳。表格內容由另外的 `offline_sql.connect` 連線執行 `verify_connection` 後重查，不能解讀為 Worker 已核對每一列。
- [isolated.sh](isolated.sh) 使用一個 Worker 槽與本機 MR。SQL 操作與 map 的關聯依序列執行、每案的新日誌範圍及唯一 map 啟動紀錄判讀。Hive 的取消訊息與移除事件以 query ID 關聯到 operation。執行緒採樣只讀該次私有 HS2 PID 的 Linux task/stat，依 LocalJobRunner 名稱和 TID 追蹤。每 250 ms 採樣同一 TID 的 user 加 system CPU ticks，換算成秒。數值是採樣下界，不能推知處理了幾列或有無完成整份輸入。
- 取消測試使用 `hive.server2.long.polling.timeout=200ms`，保留產品原有取消寬限。本機 MR 已被標為 deprecated，本輪無法外推 Tez 叢集、預設長輪詢、外部 Metastore、Kerberos、排程重試或主站行為。未改產品，未做部署。前期整合有一次正在執行的 shell 腳本因改版在收尾報語法錯誤，該輪排除。上述實測使用重新啟動的獨立批次。
