# secure-cluster-connectivity Specification

## Purpose

規範集群與資料源密鑰之 AES-256-GCM 靜態加密、公私 API 分離、Kafka 內嵌 JAAS/PEM、HBase 獨立 UGI Kerberos 排空與 Doris 防降級轉址安全連線。

## Requirements

### Requirement: AES-256-GCM 憑證加密與公私 API 分離
系統 SHALL 使用 AES-256-GCM（`v1:<base64>`）加密 `secret_config`。當 `bdp.security.dev-mode=false`（安全部署預設，涵蓋 `prod-ai`）時，缺少外部 `BDP_MASTER_KEY`／金鑰檔 MUST fail-fast 拒絕啟動；僅 `dev-mode=true` 允許生成本地開發金鑰。公共管理 API 一律回傳 `"******"` 與 `secretKeys` 並於更新時保留原值；受限工作負載 API 於安全部署強制要求 HTTPS，僅針對有效作業 attempt 回傳其當前綁定資源之解密配置。

#### Scenario: 安全部署缺金鑰拒絕啟動且管理查詢全程遮蔽
- **WHEN** `dev-mode=false`（如 `prod-ai`）未提供主金鑰啟動，或管理員查詢集群與數據源詳情
- **THEN** 缺金鑰啟動立即失敗；管理查詢僅回傳 `"******"` 與 `secretKeys`

### Requirement: Kafka 3.8 inline JAAS 與 inline PEM SSL（含實驗性邊界）
系統 SHALL 支援 `PLAINTEXT`、`SSL`、`SASL_PLAINTEXT`、`SASL_SSL` 與 `PLAIN`/`SCRAM-SHA-256`/`SCRAM-SHA-512`/`GSSAPI`，使用 Kafka 3.8 `sasl.jaas.config` 內嵌設定，並支援 `ssl.truststore.type=PEM`、`ssl.truststore.certificates`、`ssl.keystore.certificate.chain`、`ssl.keystore.key` 內嵌 PEM 憑證（或將上傳之 JKS/PKCS12 轉換／於控制面具象化為受保護暫存檔），使遠端 Flink TaskManager 無需預先分發本地 JKS 檔。在未完成真實 SASL/SSL 外部叢集活體驗收前，對外說明 MUST 標記外部 SASL/SSL 叢集連線為實驗性（Phase A 強制通過單元與屬性契約測試）。

#### Scenario: 建構遠端 TaskManager 可直接使用的 inline JAAS 與 PEM 屬性
- **WHEN** 系統為 `SASL_SSL`＋`SCRAM-SHA-256`＋PEM 憑證之 Kafka 集群產生 Flink KafkaSource 屬性
- **THEN** 產出屬性含 `sasl.jaas.config` 與 `ssl.truststore.type=PEM` 內嵌憑證，不依賴全域 JAAS 檔或遠端節點本地檔案路徑

### Requirement: HBase 獨立 UGI Kerberos、引用計數排空與實驗性邊界
系統 SHALL 支援 HBase/ZK 之 `SIMPLE` 與 `KERBEROS` 模式：`KERBEROS` MUST 透過 `loginUserFromKeytabAndReturnUGI` 建立每集群獨立 UGI，於 `ugi.doAs(...)` 執行並以 `checkTGTAndReloginFromKeytab` 續期（禁止 `loginUserFromKeytab`）；快取鍵包含 `clusterCode + principal + configVersion`，換版排空時 MUST 保護在途請求，使連線、UGI 與受保護暫存 keytab 生命週期一致。不相容之多組 JVM 級 `krb5.conf`／ZK SASL 明確拒絕。未經真實 KDC 叢集驗收前對外標記為實驗性。

#### Scenario: 兩組 principal 並行隔離且換版排空不中斷在途請求
- **WHEN** 兩組不同 principal 之 HBase 上下文並行運作，且其中一組遞增 `config_version` 觸發換版
- **THEN** 兩組 UGI 互不覆蓋，且舊連線與 keytab 暫存檔待在途請求完成後方釋放清理

### Requirement: Doris Stream Load 防降級轉址與傳輸脫敏
系統 SHALL 對 Doris Stream Load 強制附加 `Expect: 100-continue`、支援 HTTPS，並在跟隨 FE→BE `307` 轉址前同時驗證目標 **scheme（嚴禁 HTTPS→HTTP 降級）、host 與 port** 屬於該集群允許清單後才重附 `Authorization`（或直連受信任 BE）；metadata JDBC 支援 TLS；數據源查詢與更新同樣遵守 `"******"` 遮蔽／保留規則，且審計、錯誤訊息與 `job_config_json` 嚴禁保存任何明文或密文憑證。

#### Scenario: 拒絕將 Authorization 轉送至非白名單或降級為 HTTP 的轉址目標
- **WHEN** HTTPS Stream Load 收到指向 `http://` 或未知主機／連接埠之 `307` 轉址回應
- **THEN** 客戶端立即中止請求並報錯，絕不重送 `Authorization` header
