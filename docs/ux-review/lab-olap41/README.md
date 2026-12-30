# R41 調度器到 Doris 的隔離驗收

實測結果與版本見 [R41.md](R41.md)。此目錄只含試驗與紀錄，重跑使用全新的一次性資料。請在專用 WSL Ubuntu-24.04 的 `qilin` 使用者下執行。腳本固定使用本機的唯讀 Doris 發行檔與 Maven 快取，不可替換為既有伺服器。

## 重跑

需要使用者命名空間、可用的 CPU 2 和 3、OpenSSL、Java 17、Python 3.12 與 venv。先確認約 3 GiB 記憶體空間。本機路徑與各版本 jar 清單在 [run.sh](run.sh)。WSL Bash 命令如下，暫存目錄若已存在就停止。安裝僅限新 venv。

```bash
(
set -eu
umask 077
cd /mnt/c/Users/qilin/.gemini/antigravity/scratch/bigdata-platform-offline-rbac/docs/ux-review/lab-olap41
lab=/home/qilin/bdp-lab-olap41
mkdir -m 700 "$lab"
trap 'if [[ ! -L $lab && $(realpath "$lab") == /home/qilin/bdp-lab-olap41 ]]; then rm -r --one-file-system -- "$lab"; fi' EXIT
mkdir "$lab/tmp"
export TMPDIR="$lab/tmp" PYTHONDONTWRITEBYTECODE=1
python3 -I -B -m venv "$lab/venv"
HOME="$lab" "$lab/venv/bin/python" -I -B -m pip --isolated install \
  --disable-pip-version-check --no-cache-dir --only-binary=:all: \
  --index-url https://pypi.org/simple PyMySQL==1.1.1 sqlparse==0.5.5
env -i PATH=/usr/bin:/bin LANG=C.UTF-8 HOME=/home/qilin bash run.sh
)
```

上面的 Bash 子程序退出時會觸發外層清理。請保持腳本為 LF 行尾。若工作樹並行變動，編譯後或結束時的 SHA-256 檢查可能失敗，需重新核對版本。腳本以非零結束表示本輪未通過。

## 覆蓋範圍

- [Gateway41.java](Gateway41.java) 以 Spring 容器取得 `OfflineWorkerConfiguration.offlineWorkerGateway`、真實 `LeaderLease`、`TaskService` 等 bean。Spring JDBC 交易管理器使用記憶體 H2 2.2.224 的 MySQL 模式。完整執行原始 V6 SQL，另建最小 `bdp_environment` 及 V3 所需的空 `bdp_system_state`。未套用完整平台遷移或啟動整個 Spring Boot。
- 合成 `OfflineAccess` 限環境 41，額外權限請求一律拒絕。以 `SourceCatalog.setSources` 註冊來源 1、`DORIS_SQL`、`olap41` 和本輪 FE 的實體叢集 ID。任務依次走 save、preflight、publish。唯一推進排程時間的操作是把已發佈任務的 next_fire 設為當下。單執行緒顯式呼叫產品 `SchedulerMaster.tick()`，未啟動自動計時器。沒有直接建立實例、派發、日誌或寫入結果狀態。
- [verify.py](verify.py) 在新命名空間啟動真正的 Worker。配置來源與短期金鑰放在私有 tmpfs。只有建立、查核與移除本輪資料的引導連線使用新 FE 的初始管理者。執行與讀回均使用新建的 `task41`，只有 `olap41.*` 的 SELECT_PRIV、LOAD_PRIV。每次讀回都重建 TLS 連線並驗證實體來源。
- 所有任務均為正式 v1，設定 `idempotent=true, maxRetries=1, retrySeconds=2, exponential=false`。特意把會保留重複列的合成 INSERT 標成可重試，以便在讀回時辨識重播。這不是生產冪等性保證。沒有測試 HTTP 使用者鑒權、多主接管、崩潰恢復、其他引擎或完整生產環境。
- `run.sh` 只用本機 javac 在私有目錄編譯，限制 CPU、低優先權、225 秒逾時及 2,840,000 KiB RSS 抽樣守衛。私有 PID、掛載與網路命名空間僅有回環和 dummy 介面，無預設路由。FE 34100、BE 心跳 34111、Worker 34641，均在該命名空間內。沿用先前試驗的 BE 行程資源預檢例外 `SKIP_CHECK_ULIMIT=true`，未改核心參數或 TLS 驗證。RSS 為抽樣值，非硬性 cgroup 限制。
