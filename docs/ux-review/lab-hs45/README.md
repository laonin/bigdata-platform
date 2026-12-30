# R45 追查 Spark HS2 取消確認

**已重現同一派發先出現 `QUERY_CANCELLED`，再出現 `SQL_CANCEL_UNCONFIRMED`。** 在這筆重現中，HS2 已回報取消，主管程序也已收到子程序訊息，但等待子程序退出超過 3 秒。讀寫管線均未報錯。這能解釋 R44 的日誌組合，R44 當時沒有保留主管程序的分支證據，無法倒推那兩次必然同因。

## 同一查詢的臨界對照

2026-12-30 UTC，獨立 mTLS Worker 直接接收正常 HIVE_SQL submit、cancel 和 status。兩次皆在首個 `Cursor.poll()` 等待中取消，未改產品計時器、未暫停進程、未製造網路錯誤。以下為相對主管程序進入 `proc.wait(timeout=3)` 的毫秒數。Spark 事件使用毫秒級牆鐘，Python 內部間隔使用單調時鐘。完整對照見 [事件摘錄](evidence.md)。

| 事件 | edge0 | edge1 |
|---|---:|---:|
| 等待起點 UTC | 07:17:10.778 | 07:17:16.643 |
| 原有輪詢開始 | −2252.71 | −2273.31 |
| 原有輪詢返回 RUNNING | 2754.29 | 2747.80 |
| 子程序呼叫 cancel | 2854.49 | 2848.04 |
| HS2 cancelOp | 2854.95 | 2849.50 |
| 子程序判讀 CANCELED_STATE | 2857.53 | 2854.15 |
| Spark job cancelled | 2884.95（job 8） | 2881.50（job 10） |
| 子程序開始執行退出回呼 | 2906.86 | 2928.35 |
| 主管程序收到 QUERY_CANCELLED | 2913.20 | 2932.72 |
| 主管程序捕獲 TimeoutExpired | 無 | 3000.23 |
| 回收流程返回，子程序退出碼均為 1 | 2984.87 | 3035.09 |
| 讀寫執行緒匯合 | 2984.89，正常 | 3035.12，正常 |
| 最終 Worker 狀態 | KILLED，CONFIRMED | KILLED，UNCONFIRMED |

edge1 收到訊息時只剩約 67 毫秒。`atexit` 執行和子程序已退出是不同時間點。退出碼 1 是此 SQL 子程序處理分類錯誤的路徑，不能由回收時間推斷 OS 精確退出時刻。兩次清理後的 `query/uncertain/pipe` 分別是 `1/0/0` 和 `1/1/0`。直接觀察到後者走入 `except subprocess.TimeoutExpired`，沒有看到子程序發回未確認標記。

## 排程與逾時

- 完整 R44 Java 路徑於 07:12:44–07:15:39 重跑。5 個正式 CRON 實例，7 次派發，10 次 TLS 讀回。先寫入再逾時的 `20b698d8-8e48-4a54-9bd6-3ec44b8f6fb0` 在 07:15:13.383 開始等待。原輪詢又佔 1551.08 ms，1717.79 ms 取得取消狀態，1811.64 ms 收到子程序訊息，1943.28 ms 確認。首句 `statement 1 affected 0` 已提交，終態 `TIMEOUT/1`，原因 `SQL_PARTIAL_EXECUTION:TIMEOUT`。重試間隔後仍只有一筆 (4,77)，尾句未執行。單句慢查詢兩次皆確認，間隔 2335 ms 更換編號重試。
- 另一次直接 Worker 的 5 秒自動逾時呈現不同路徑。`timeout5` 於 07:17:00.413 開始等待，原輪詢沒有正常返回，約 5022 ms 後進入 Cursor.close。Spark job 4 結束為 cancelled，未見 cancelOp 或子程序 CANCELED_STATE。主管程序於 1024.25 ms 判斷 `0/0/0`，無寬限逾期，日誌為 `SQL_EXECUTION_FAILED` 和 `SQL_CANCEL_UNCONFIRMED`。此例缺乏確認依據。5 秒傳輸逾時與約 5 秒輪詢相近，未記錄底層例外類別，不能據此斷定是 socket 逾時。
- **自動逾時也重現兩行日誌。** timer 模式使用 8 秒逾時，對 2400 萬筆合成序列做同一雜湊聚合，無人工取消。第六次 timer5 於 07:19:36.496 開始等待。第二次輪詢跨越截止點，2731.66 ms 才回到 RUNNING，2831.91 ms 呼叫 cancel，2853.46 ms 取得 CANCELED_STATE，2856.29 ms Spark job 14 取消，2921.63 ms 主管程序讀到 QUERY_CANCELLED，3000.19 ms 等待逾期，3022.08 ms 回收返回碼 1，管線正常。Worker 終態 TIMEOUT，錯誤 SQL_CANCEL_UNCONFIRMED。前五次均未收到 QUERY_CANCELLED，回收返回碼 −9，其中 timer0 的 Spark cancelled 比主管程序分類晚約 102 ms。這說明無遠端回覆時仍須保守處理。

## 哪些行為要保留，哪些值得修

1. **保留保守語義。** 無 CANCELED_STATE、管線讀寫出錯或回收仍不確定時，不能以本機停止推斷遠端已停。確認取消只涵蓋當前查詢，不會回滾已完成 INSERT。保留 DispatchLedger 的部分提交阻止重試邏輯。
2. **修正資訊混合。** [offline_process.py](../../../offline-backfill-runner/offline_process.py) 第 241–252、306–313 行共用未確認旗標。等待退出超時會蓋過已驗證的遠端回覆，使用者看不出哪一層仍有疑問。建議分欄呈現遠端狀態、子程序回收與管線狀態，附固定原因碼和耗時。在重試規則分離前保留總體保守阻擋，勿僅憑 QUERY_CANCELLED 開放重播。
3. **縮短取消延遲。** [offline_sql.py](../../../offline-backfill-runner/offline_sql.py) 第 184–200 行在阻塞 poll 前檢查取消，返回 RUNNING 後還會 sleep 100 ms。本次一次輪詢可超過 5 秒，已超過主管程序給的 3 秒。建議返回時先複查取消，並驗證可支援的有界輪詢方案，讓已在進行的等待、取消 RPC、狀態確認和退出合計有時間上限。單純延長 3 秒只能移動臨界點。

## 重現

於 WSL Ubuntu-24.04 的工作樹根目錄，以 qilin 執行。三種模式可分開跑。需要 R44 所列 JAR、Spark、Java 17、Python 3.12 與 PyPI 依賴。CPU 13 是本次選擇。時間邊界會受機器負載影響，檢查 TRACE 和 EVIDENCE，不以腳本退出碼代替是否命中兩行日誌。

```bash
for mode in scheduler sweep timer; do
  env -i PATH=/usr/bin:/bin USER=qilin LANG=C.UTF-8 taskset -c 13 nice -n 12 bash docs/ux-review/lab-hs45/run.sh "$mode" || break
  test ! -e /home/qilin/bdp-lab-hs45 || break
done
```

- scheduler 唯讀重用 lab-hs44 的 Java、Listener 和 verify.py。sweep 與 timer 略過排程器，直接走 mTLS Worker。前者改變人工取消發送時點，後者只靠任務逾時。每次均為新 namespace、實例與合成憑證。此次分步準備一次 venv 和 JAR，在新目錄分別執行 isolated.sh，未逐次重裝。
- observe.py 只在該 venv 內用 CPython sys.monitoring，未替換函式、計時器或回傳值。行號對應 Worker 2.0，offline_process.py SHA-256 為 `6a9f0b137c251cd0e0cf6022b480982edc4b1602224d3aaa1dd095983866adb9`，offline_sql.py 為 `b3757b91de52a49508e2a6a32ba912d38571a66ad583cd4459b9ce479c9be681`。改版後需重新核對行號。使用單一 Worker 槽，依派發 ID 找 PID，依中斷時唯一在途且最終取消的 job 和 group ID 查 HS2 操作。量測會帶來少量開銷。
- 首次診斷載入因系統 sitecustomize 優先而失敗，該輪產品驗收退出 0、診斷斷言退出 1，不作根因證據。改用短期 venv 的專屬 .pth 並自檢後，正式排程和 sweep 均退出 0。排程輪 23 個 session、68 個 operation、51 個 job、58 個 task 全部配對，sweep 為 6、18、11、24。全批取樣 RSS 最高 1238456 KiB（含初次對照），單一 CPU。使用 Spark Thrift Server 3.2.4、OpenJDK 17.0.21.1、CPython 3.12.3、PyHive 0.7.0、thrift 0.22.0。未驗證獨立 Apache HiveServer2。

timer 輪退出 0，8 個 session、24 個 operation、15 個 job、39 個 task 全部配對。三輪均核對 namespace 監聽及 attempt 目錄清空。所有自建程序已停止，07:20:02 UTC 確認已移除整個私有 home。未修改舊實驗或產品。
