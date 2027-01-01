# flink-multi-mode-submission Specification

## Purpose

定義可擴展的 Flink 多部署模式提交器 SPI（Session REST、YARN 與 Kubernetes Application）、獨立交易 Attempt 防雙寫狀態機與無明文憑證命令契約。

## Requirements

### Requirement: 可擴展 Flink 多模式提交 SPI 與成熟度標記
系統 SHALL 定義 `FlinkJobSubmitter` SPI 支援 `SESSION_REST`、`YARN_APPLICATION` 與 `KUBERNETES_APPLICATION`：`SESSION_REST` 為本期完成活體閉環之正式模式；`YARN_APPLICATION` 與 `KUBERNETES_APPLICATION` 在完成目標叢集實測驗收前 MUST 於 API、UI 與文件明確標示為實驗性（Experimental）。`bdp_compute_job.flink_rest_url` 允許於 Application mode 尚未發現 REST URL 時為空。

#### Scenario: 依部署模式路由提交器並標示實驗性徽章
- **WHEN** 操作員於作業頁面選擇不同部署模式之 Flink 集群
- **THEN** `SESSION_REST` 顯示正式可用，YARN 與 K8s 模式明確顯示實驗性標記

### Requirement: 獨立交易 Commit 之 Attempt 狀態機與防雙寫護欄
系統 SHALL 在呼叫遠端 Flink 前，先於獨立交易（`REQUIRES_NEW`）commit `bdp_job_submission_attempt`（`status=SUBMITTING`、冪等鍵與遠端關聯識別），並追蹤 `SUBMITTING`、`UNKNOWN`、`RUNNING`、`CANCEL_REQUESTED`、`CANCELED`、`FAILED`。當同一作業存在 `SUBMITTING`/`RUNNING`/`UNKNOWN`/`CANCEL_REQUESTED` 之舊 attempt 時，系統 MUST 拒絕提交新 attempt 以防雙重寫入；`UNKNOWN` 不得盲目自動重送，未實際提交 JAR 不得標 `RUNNING`，取消失敗或逾時不得標 `CANCELED`。

#### Scenario: 遠端提交逾時轉 UNKNOWN 並阻擋重複提交雙寫
- **WHEN** 遠端提交回應逾時使 attempt 留於 `UNKNOWN`，操作員在未完成對帳停機前再次點擊啟動同一作業
- **THEN** 系統拒絕新提交（HTTP 409），避免新舊 attempt 同時寫入相同目標表

### Requirement: Flink 2.3 Application Mode 命令與資源契約
系統 SHALL 透過 `${flinkHome}/bin/flink run-application` 建構 `-t yarn-application` 與 `-t kubernetes-application` 命令（採 Flink 2.3 官方 `-Dkubernetes.container.image.ref`、`kubernetes.cluster-id`、`kubernetes.namespace`、`kubernetes.service-account`、`yarn.application.queue` 等），憑證透過 K8s Secret／YARN 容器環境變數注入而非 CLI 參數，並驗證叢集端可存取之 `jarUri` 與 `provided` connector 依賴。取消優先走 REST URL，失敗時回退 CLI cancel。

#### Scenario: 建構符合 Flink 2.3 規範且無明文憑證參數之提交命令
- **WHEN** 系統為 K8s 或 YARN 集群建構 Application mode 命令並解析輸出
- **THEN** 命令包含 `-Dkubernetes.container.image.ref` 等正確參數、CLI 參數不含敏感密鑰，並正確擷取 `external_app_id`
