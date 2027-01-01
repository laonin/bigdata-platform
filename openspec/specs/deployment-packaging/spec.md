# deployment-packaging Specification

## Purpose

規範執行期完全外部化配置與多形態生產部署產物（Docker 三網隔離、Linux systemd 雙單元與出站白名單、Kubernetes Helm NetworkPolicy 及 YARN 指引）。

## Requirements

### Requirement: 執行期外部化配置（納入 Phase A）與依賴矩陣
系統 SHALL 於 Phase A 提供 `bdp.home`、`bdp.runtime.jar-path`、`bdp.python.executable`（預設 `python3`，支援 PATH 解析）、`bdp.platform.public-url`、`bdp.web.allowed-origins`、`bdp.ai.ollama.allowed-hosts`、`bdp.security.dev-mode` 與 `bdp.backfill.mode` 配置項，移除主程式與 `application.yml` 中所有 `/home/bdp`、`<TOOL_ROOT>`、`127.0.0.1` 硬編碼預設值，並建立各部署模式之產物與依賴矩陣（含 Flink 2.3 `provided` Kafka connector、filesystem plugin、作業映像與控制面映像分工及叢集端 checkpoint storage）。

#### Scenario: Phase A 本機與外部環境皆透過外部配置啟動無個人路徑殘留
- **WHEN** 靜態掃描主程式碼與 `application.yml` 並以環境變數啟動服務
- **THEN** 主程式與設定檔零個人路徑殘留，回調 URL、Python 與 JAR 路徑皆由外部配置驅動

### Requirement: 分離控制面出口並涵蓋 FORWARD 與 INPUT 雙鏈之 Docker 產物
系統 SHALL 在 `deploy/docker/` 拆分三組網路：`bdp-control-net`（`internal: true`，僅 `bdp-server`＋`mysql`）、`bdp-server-egress-net`（供 `bdp-server` 自由連向外部叢集）與固定 IP 之 `bdp-worker-egress-net`（`internal: false`，供 TLS 派發與 worker 受控外連），搭配主機 `enforce-worker-egress.sh` 僅鎖定 worker 固定來源 IP 同時於 `DOCKER-USER`（`FORWARD` 外連）與主機 `INPUT`（主機本地埠）雙鏈執行白名單放行／末尾預設 `DROP`（阻斷 `169.254.169.254` 與未授權本地埠）。

#### Scenario: 驗證控制面外連不受限、Worker 授權儲存可達且外部與主機本地埠均被拒
- **WHEN** 檢查 `docker-compose.yml`、`enforce-worker-egress.sh` 並於目標環境實測控制面外連、worker 授權儲存、主機本地埠與未授權外連
- **THEN** `bdp-server` 可自由新建外部叢集與 TLS 派發連線，worker 授權離線儲存可達，且 worker 對主機本地埠（`INPUT`）、控制面 DB 與 `169.254.169.254`（`DOCKER-USER`）皆被拒絕

### Requirement: 含雙單元隔離與主機出站白名單之 Linux Tar.gz 產物
系統 SHALL 在 `deploy/linux/` 提供含 `bin/{start,stop,status}.sh`、`conf/`、`lib/`、`runner/` 與雙單元 `systemd/{bdp-platform,bdp-backfill-worker}.service` 的 tar.gz 結構；worker 服務以獨立無特權 `bdp-worker` OS 帳號執行、強制 TLS 驗證，並透過 `IPAddressDeny=any`＋`IPAddressAllow` 及主機 nftables `skuid` 規則同時限制外連與主機本地埠存取。

#### Scenario: 驗證 Linux 啟動腳本與 systemd 出站白名單設定完整
- **WHEN** 執行 `sh -n` 並檢查 `bdp-backfill-worker.service`
- **THEN** 腳本語法正確，且 worker 單元含 `IPAddressDeny=any`、資源上限且未掛載 `BDP_MASTER_KEY`

### Requirement: 含預設拒絕 NetworkPolicy 之 Helm Chart 與 YARN/CDH/CDP 指引
系統 SHALL 在 `deploy/helm/bdp-platform/` 提供 Helm Chart，包含分離之 `bdp-server` 與 `bdp-backfill-worker` Deployment/Secret（worker 設定 `automountServiceAccountToken: false` 與 mTLS/HTTPS 派發）、預設拒絕出站之 `worker-networkpolicy.yaml`（僅放行 DNS 與顯式配置之離線儲存 CIDR/Port，阻斷控制面 DB、K8s API 與 `169.254.169.254`）、Native K8s 提交 Role/RoleBinding 與 `NOTES.txt`；並在 `deploy/yarn-cdh/README.md` 詳述 Edge Node、Kerberos、inline PEM 與主機防火牆出站白名單；保留 `scripts/start_platform.ps1` 供本機 `dev-mode=true` 開發。

#### Scenario: Helm Chart 渲染驗證包含預設拒絕出站 NetworkPolicy 與 Secret 分離
- **WHEN** 執行 `helm lint`/`helm template` 或模板結構檢核
- **THEN** 產出清單包含預設拒絕出站之 `NetworkPolicy`、`automountServiceAccountToken: false`、TLS 派發設定且控制面 Secret 未掛載於 `bdp-backfill-worker`
