# R32 HIVE_SQL 驗收紀錄

本次重跑通過。Spark Thrift Server 3.2.4（Spark SQL、內附 Hive 2.3.9 函式庫）的驗收使用工作樹中的 `offline_sql.py`。[Standalone Apache HiveServer2 4.2.1](standalone.md) 沿用先前獨立執行的結果。兩次修正後測試的 `offline_sql.py` SHA-256 相同。

## 修正前後對照

| 測項 | Spark 修正前 | Spark R32 本次重跑 | Standalone 4.2.1 既有結果 |
|---|---|---|---|
| 不受信任的 CA | `PROCESS_FAILED` | `HS2_CONNECTION_FAILED` | `HS2_CONNECTION_FAILED` |
| 憑證名稱與 IP 不符 | `PROCESS_FAILED` | `HS2_CONNECTION_FAILED` | `HS2_CONNECTION_FAILED` |
| 失敗時 SQL 子程序 | 結束碼 1、stdout 空白、stderr 出現 `AttributeError` | 結束碼 1、stdout 僅一行 `HS2_CONNECTION_FAILED` | 結束碼 1、stdout 為 `HS2_CONNECTION_FAILED` |
| 正常探針、建表、寫入、查詢 | 成功 | 成功 | 成功 |
| 同一 dispatch ID 重送後另開連線驗證 | 2 筆、總和 18 | 2 筆、總和 18 | 2 筆、總和 18 |
| 資料庫與儲存格式 | `hs29_lab`、Parquet | `hs29_lab`、Parquet | `hs29_native`、TEXTFILE |

表中前兩列是 `OfflineDispatcher` 的錯誤碼。兩項失敗在各次測試的 `TaskExecutionException.http` 都是 403。測試直接呼叫程序內的 dispatcher，沒有發送 HTTP 請求。

修正前兩種連線都遭拒絕。PyHive 在開啟失敗後呼叫 Thrift 的 `TSSLSocket.close()`，空的 handle 觸發 `AttributeError`，遮蔽了原始例外。R32 的 `SafeTlsSocket.close()` 先檢查 handle，並由 Hive 連線流程將錯誤分類為 `HS2_CONNECTION_FAILED`。新版 [run.sh](run.sh) 對每個案例都檢查子程序輸出、結束碼、stderr 無 traceback，以及 dispatcher 的精確錯誤碼與狀態。回傳 `PROCESS_FAILED` 或 `SQL_EXECUTION_FAILED` 都會使驗收失敗。

## Spark R32 實測

腳本結束碼為 0。OpenSSL 在連接埠 19229 驗證了 CA 憑證鏈和 `localhost`，協商結果為 TLS 1.3、`TLS_AES_256_GCM_SHA384`。腳本用 Python 的 TLS 連線另外確認兩種失敗的原因。替換 CA 時收到驗證碼 19，保留正確 CA 並把主機改成 `127.0.0.1` 時收到驗證碼 64。兩次子程序的 stderr 各有 51 bytes，均未出現 traceback 或 `AttributeError`。

```text
create_db child exit 0 stderr bytes 0
valid probe SUCCESS
dispatch SUCCESS 0 [{'seq': 1, 'message': 'statement 1 affected 0'}, {'seq': 2, 'message': 'statement 2 affected 0'}, {'seq': 3, 'message': 'statement 3 affected 0'}]
same dispatch ID replay SUCCESS
wrong_ca TLS verification 19 self-signed certificate in certificate chain
wrong_ca child exit 1 stderr bytes 51
wrong_ca child stdout HS2_CONNECTION_FAILED
wrong_ca dispatcher HS2_CONNECTION_FAILED 403
ip_mismatch TLS verification 64 IP address mismatch, certificate is not valid for '127.0.0.1'.
ip_mismatch child exit 1 stderr bytes 51
ip_mismatch child stdout HS2_CONNECTION_FAILED
ip_mismatch dispatcher HS2_CONNECTION_FAILED 403
valid probe after TLS failures SUCCESS
fresh session [(7, 'first;ok'), (11, 'second')] [('hs29_lab', 2, 18)]
```

JVM 常駐記憶體峰值為 601,868 KiB，CPU 親和性為 12–13。測試前後核對了 `offline_sql.py`、`offline_process.py` 與 `offline_dispatch.py` 的 SHA-256，均未變動。退出後確認測試 JVM 與目錄均已清除。

正向測試使用新建的 Derby metastore。SQL 子程序建立 `hs29_lab` 後，dispatcher 透過受保護的來源設定及 SQL 子程序執行下列三句。

```sql
CREATE TABLE events (id INT, label STRING) STORED AS PARQUET;
INSERT INTO events VALUES (7, 'first;ok'), (11, 'second');
SELECT count(*), sum(id) FROM events;
```

dispatcher 回報 `SUCCESS`，三句各有一筆執行紀錄。驅動回報 `affectedRows=0`，因此腳本用另一條通過 TLS 驗證的連線核對實際寫入的資料。舊版另一次探索測試也曾用 `INSERT INTO rollup SELECT count(*), sum(id) FROM events` 建立彙總資料並驗證重送後只有一筆 `(2, 18)`。本次只重送 events 任務。

## 重現方式

在 WSL Ubuntu-24.04 以 `qilin` 從儲存庫根目錄執行，保留腳本的 LF 換行。

```bash
env -i PATH=/usr/bin:/bin USER=qilin LANG=C.UTF-8 taskset -c 12,13 nice -n 12 bash docs/ux-review/lab-hs29/run.sh
```

需要 Java 17、Python 3.12、pip、Python 開發標頭、C++ 編譯器、OpenSSL、可用的 CPU 12–13、非特權命名空間，以及本機 `/mnt/d/service/spark-3.2.4-bin-hadoop3.2/jars`。腳本透過 HTTPS 從 PyPI 安裝 `requirements-offline.txt`，本次使用 PyHive 0.7.0、thrift 0.22.0、thrift-sasl 0.4.3 與 pure-sasl 0.6.2。

若 `/home/qilin/bdp-lab-hs29` 已存在，腳本會停止。它會產生一次性 CA、僅含 DNS 名稱 `localhost` 的憑證與 CUSTOM SASL 測試帳密。私有網路命名空間內只有 loopback，Spark 以 UID 1000、無有效 capabilities、`local[1]` 和 1,100 MiB heap 上限執行。退出時只停止該 JVM 並移除本次測試目錄。

- 修正前 `offline_sql.py` SHA-256 為 `f0dbb0209f320e67c4a8f0280e0fb65a4a87002569b08109889f28e7379db907`，當次 Spark JVM 峰值為 593,172 KiB。
- R32 `offline_sql.py` SHA-256 為 `f2eb7e69f614af44f1e7d2383f9f0999947222d3d75f7ba0a565fa2a02c9a83f`。
- Spark Thrift Server jar SHA-256 為 `dfb188e9028ec8ac67bb60ecdfd7e76f34a21ff3f7aaa4deb8895d0545eb7fe4`。

[Standalone 腳本](standalone.sh) 使用 Apache HiveServer2、Java 21、Derby 與本機 Hadoop MapReduce。這兩組測試都未涵蓋 HTTP worker 驗證、排程與控制面、Kerberos、LDAP 或分散式叢集。
