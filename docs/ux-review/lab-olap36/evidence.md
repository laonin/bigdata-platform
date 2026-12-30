# R36 隔離驗收輸出

2026-12-30 UTC，兩次執行均以狀態碼 0 結束。以下節錄測試程序標準輸出，移除 JVM 的臨時路徑提示，保留測試產生的查詢 ID。每次啟動均為 UID 1000、`CapEff=0000000000000000`、CPU 2–3。測試入口在執行前驗證 Worker 伺服器、客戶端和 Doris FE 三張憑證。

## 第一批，05:56:10 UTC 開始

```text
SQL TLSv1.3 TLS_AES_256_GCM_SHA384
FE doris-4.2.0-rc06-2eed2654dac 1116793 33600
BE doris-4.2.0-rc06-2eed2654dac 33611
Worker health mTLS TLSv1.3 TLS_AES_256_GCM_SHA384
GET /healthz 200 tls=true mtls=true
Java Spring OfflineWorkerConfiguration.offlineWorkerGateway ready
Java heartbeat doris36 capacity=1
Java probe SUCCESS
Java submit write36 RUNNING
Java status write36 SUCCESS affected=2 logs=2
Java after=1 seq=2 replay=SUCCESS
scoped fresh TLSv1.3 readback [(1, 14), (2, 22)]
FE active 5 230fbee4311d4665-b3656801775eacab
Java cancel pause36 CANCEL_REQUESTED
Java status pause36 KILLED affected=0 logs=1
Java cancel child log=SQL_EXECUTION_FAILED
Java probe SUCCESS
FE audit KILL QUERY OK, target 1105 cancelled by user, elapsed ms 364
scoped fresh TLSv1.3 readback [(1, 14), (2, 22)]
worker stopped 0 source removed
Worker offline POSTs 28
no task sessions, attempt directories or Python children
task36 dropped and olap36 absent
Peak sampled RSS 2054308 KiB
source hashes unchanged
2026-12-30T05:57:12Z
private run directory absent
```

## 第二批，05:57:42 UTC 開始

```text
SQL TLSv1.3 TLS_AES_256_GCM_SHA384
FE doris-4.2.0-rc06-2eed2654dac 2015761619 33600
BE doris-4.2.0-rc06-2eed2654dac 33611
Worker health mTLS TLSv1.3 TLS_AES_256_GCM_SHA384
GET /healthz 200 tls=true mtls=true
Java Spring OfflineWorkerConfiguration.offlineWorkerGateway ready
Java heartbeat doris36 capacity=1
Java probe SUCCESS
Java submit write36 RUNNING
Java status write36 SUCCESS affected=2 logs=2
Java after=1 seq=2 replay=SUCCESS
scoped fresh TLSv1.3 readback [(1, 14), (2, 22)]
FE active 5 92a07d2a46534aa3-bc0d984febc1ae74
Java cancel pause36 CANCEL_REQUESTED
Java status pause36 KILLED affected=0 logs=1
Java cancel child log=SQL_EXECUTION_FAILED
Java probe SUCCESS
FE audit KILL QUERY OK, target 1105 cancelled by user, elapsed ms 553
scoped fresh TLSv1.3 readback [(1, 14), (2, 22)]
worker stopped 0 source removed
Worker offline POSTs 25
no task sessions, attempt directories or Python children
task36 dropped and olap36 absent
Peak sampled RSS 2087904 KiB
source hashes unchanged
2026-12-30T05:58:45Z
private run directory absent
```

## 原始檔 SHA-256

兩次獨立啟動使用相同內容，`run.sh` 均於結束前以 `sha256sum -c` 重新核對。檔案清單與實際編譯路徑見 [run.sh](run.sh)。

```text
27a7ee0fd53591a8be2c4a23a2c5e1cb9a3c7e22973e3db34af0516de7f3e1a8 OfflineWorkerConfiguration.java
522f8703158eec02d546191271fa72ece50f60acc7872df2aac2ad4908b11224 WorkerGateway.java
6b0e22b6aaad07ac729b39638e32f2e61497f1f6ee42a1dbb10ec6b52e5c8efb BdpException.java
1de2af0de008def64d3a26a8c6770987d479a930b74c73df949a69a659bd71db PemSslContextHelper.java
d4ba5a892485a401e90ada18fd51642967227ff03c4897ca3603e26617212dd5 IsolatedWorkerBackfillExecutor.java
fbaa749703401778528ba85c58cd7a7c936532249bb6ecd49dec92a8eed53d7a BackfillExecutor.java
2a3594cc800e8ec60691a3c7f624fa9e74a1abdafd4e2a1c700e98e47e5df2a1 FeatureActorContext.java
eb2bfa6c5a1bfaf243fb412554295483d65fab705eee4dc8595244461bb2cad6 ScriptAuthorization.java
75e57e6f7c20712259bfc277ef33c4bb06e7ef4e8400e1bc7edc9c7123506bd0 ScriptDigestHelper.java
dbd742f16805d41a52ce9bee7ddd675c76ad2751f26d1a9ff6657a8ec8b3eb31 worker_server.py
cb81543784c4ad2854bc327af14a1b59bf4c44dec7fdc9abd7da23ae94a5dc43 offline_dispatch.py
428a4ac3f092dd9d2c99fe4bb272dee89e21ee504ccbf5421efa1c4394f0553c offline_process.py
63007bd50e7c9e0244e9f8d6189a4424b576b11172646507de1d710a3eca9772 offline_executor.py
f2eb7e69f614af44f1e7d2383f9f0999947222d3d75f7ba0a565fa2a02c9a83f offline_sql.py
e8b9efc033424084a62762c588282f672e8ef51f79c5afafa3d07feb83b452fb backfill_runner.py
426c8a60aabd2f917bed2e617dfc0eedd3967787f4e102d815e5ae3d48382cc2 Gateway36.java
bee51985357c3640653ee640a2ec3e47affd3063033c6cf1b267a08786fbedc8 run.sh
b410e8564f895575467c2014d1c3f6e139ee2236b690bd2b3663a84e88cff0ef verify.py
```
