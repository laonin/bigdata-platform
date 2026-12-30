# R36 Java WorkerGateway 到 Doris 隔離驗收

以下保留 R36 基準。現行測試入口已加入 R39 的普通 SQL 失敗對照及取消確認斷言。新版結果與重現指令見 [R39.md](R39.md)，不沿用基準的通過判定。

**兩次獨立執行均通過。** 正式 Java `WorkerGateway` 透過回環 mTLS Worker，完成探針、提交、狀態查詢、增量日誌、同一派發碼重播及取消。兩次都在獨立 TLS 連線核對了實際資料。這批驗證涵蓋 Gateway 至 SQL 引擎，9.4 整體驗收仍未完成。

[兩次輸出和 18 個原始檔雜湊](evidence.md) · [Java 入口](Gateway36.java) · [隔離啟動](run.sh) · [資料核對及清理](verify.py)

## 實測結果

| 2026-12-30 UTC | 第一批 | 第二批 |
| --- | --- | --- |
| 執行時段 | 05:56:10–05:57:12 | 05:57:42–05:58:45 |
| Doris FE 叢集 ID | 1116793 | 2015761619 |
| Worker 離線 POST，全部 HTTP 200 | 28 | 25 |
| 探針及取消後再探針 | 均成功 | 均成功 |
| 寫入及查詢 | `SUCCESS`，影響 2 筆 | `SUCCESS`，影響 2 筆 |
| 重播後及取消後的兩次讀回 | 均為 `[(1,14),(2,22)]` | 均為 `[(1,14),(2,22)]` |
| 取消請求及終態 | `CANCEL_REQUESTED` → `KILLED` | `CANCEL_REQUESTED` → `KILLED` |
| FE 稽核的目標查詢執行時間 | 364 ms | 553 ms |
| 隔離程序合計 RSS 抽樣峰值 | 2,054,308 KiB | 2,087,904 KiB |

POST 數包含狀態輪詢，會隨執行時間變動。表中的毫秒數是 FE 記錄的查詢執行時間，不能直接用作 Gateway 取消延遲。

## 如何核對

1. [OfflineWorkerConfiguration](../../../platform-server/src/main/java/com/bdp/server/config/OfflineWorkerConfiguration.java) 和測試用 `ObjectMapper` 在單獨的 Spring 容器中註冊。測試取得 `offlineWorkerGateway` Bean。所有離線請求都由 [IsolatedWorkerBackfillExecutor.sendOffline](../../../platform-feature-center/src/main/java/com/bdp/feature/service/IsolatedWorkerBackfillExecutor.java) 簽章並發送至 `https://127.0.0.1:34636/api/v1/worker/offline`。客戶端會核對主機名及使用客戶端憑證的 TLS 工作階段。
2. [worker_server.py](../../../offline-backfill-runner/worker_server.py) 以正式 CLI 獨立啟動，強制 TLS 和客戶端 CA 驗證。使用 `doris36`、容量 1、全新狀態目錄及模式 0600 的受信任資料來源檔。獨立的 `/healthz` mTLS 檢查回報 `tls=true`、`mtls=true`。健康檢查及 SQL 讀回都協商 TLS 1.3。沒有另外擷取 Java 連線的 TLS 協定版本。
3. Worker 對映的 `task36` 只有 `olap36.*` 的 `SELECT_PRIV` 和 `LOAD_PRIV`。Java 任務只引用環境 36、資料來源 1、測試庫及實際的 `doris-cluster-<ID>`。新建引擎的初始管理帳戶負責建置、觀察與清理，不用於派發。工作表採單分桶、單副本及重複鍵，重複插入會出現在讀回結果中。
4. `write36` 寫入兩筆並執行加總，收到兩條語句日誌。`after=1` 只返回序號 2。重送同一派發碼後，測試帳戶另開連線驗證叢集並讀回兩筆。這只證明同一 Worker 狀態下本次重播沒有重複寫入。
5. `pause36` 先執行有界的 `SLEEP(8)`，再插入標記 `(3,99)`。觀察到該帳戶的活動查詢後才經 Gateway 取消。FE 稽核顯示 `KILL QUERY` 成功，對應的查詢 ID 記錄 1105 及使用者取消。兩次都未出現標記，取消後的探針成功。

## 可重現的日誌差異

兩次取消的 Gateway 終態及錯誤碼都是 `KILLED`，子程序日誌都是 `SQL_EXECUTION_FAILED`。此次取消發生在查詢執行期間，FE 回報 1105。[offline_sql.py](../../../offline-backfill-runner/offline_sql.py#L219) 透過同帳戶第二條連線取消查詢，主執行路徑將驅動例外歸入一般 SQL 失敗。[offline_process.py](../../../offline-backfill-runner/offline_process.py#L219) 保留子程序錯誤日誌，並以已收到的中斷狀態決定終態。兩次都有伺服器端稽核佐證取消成功。

## 隔離及邊界

- Ubuntu 24.04、OpenJDK 17.0.21.1、Python 3.12.3、Doris `4.2.0-rc06-2eed2654dac`。FE SQL 33600、BE 心跳 33611，均在新的無預設路由網路命名空間中。Worker 只綁定回環。未使用 56472、既有引擎或 Podman。
- 啟動前 WSL 可用記憶體約 26,022 MiB。服務以 UID 1000 執行，移除 capabilities，限制在 CPU 2–3，nice 15。FE 堆上限 768 MiB，BE 記憶體設定 1856 MiB，Gateway 堆上限 96 MiB。每 0.5 秒檢查合計 RSS，超過 2,840,000 KiB 即結束命名空間。此為抽樣保護，沒有設置全域或 cgroup 配額。
- 沿用前批的 Doris BE 資源預檢例外。當時 WSL 的 `vm.max_map_count` 為 1,048,576，低於啟動腳本的 2,000,000。僅在測試 BE 設定 `SKIP_CHECK_ULIMIT=true`，本程序的檔案描述符上限為 65536。沒有修改核心參數或關閉任何 TLS、身份及簽章檢查。
- 憑證、私鑰、Worker 來源設定和 FE 設定僅於私有 tmpfs 使用。簽章密鑰在執行時產生，經匿名管線送至 Java。兩批都確認 Worker 結束碼為 0，沒有任務連線、SQL 子程序或嘗試目錄，刪除合成帳戶與資料庫，結束 PID 命名空間並回收執行目錄。
- 未啟動完整 Spring Boot 平台，未覆蓋控制面登入、排程器、正式部署環境、跨節點故障切換或 FE 與 BE 之間的通訊加密。

## 重現方式

使用 WSL Ubuntu 24.04 的 `qilin` 帳戶，在本目錄執行。需有 Java 17、Python 3.12、pip、OpenSSL、`ip`、`unshare`、`setpriv`、CPU 2–3 及非特權使用者命名空間。安裝路徑如下。

- `/home/qilin/bigdata/apache-doris-4.2.0-bin-x64` 提供 FE 與 BE。
- `/mnt/d/service/maven/repo` 提供 Spring Framework 6.1.14、Jackson 2.17.2、Micrometer 1.13.6。只用 `javac -proc:none` 編譯九個產品原始檔與測試入口。
- 臨時虛擬環境只從 [PyPI](https://pypi.org/) 安裝兩個指定版本的 wheel。安裝後的引擎和 Worker 在無預設路由的命名空間執行。

```bash
set -eu
umask 077
test "$(id -un)" = qilin
lab=/home/qilin/bdp-lab-olap36
mkdir -m 700 "$lab"
mkdir "$lab/tmp"
HOME="$lab" TMPDIR="$lab/tmp" taskset -c 2,3 nice -n 15 python3 -m venv --without-pip "$lab/venv"
env -i HOME="$lab" TMPDIR="$lab/tmp" PATH=/usr/bin:/bin PIP_CONFIG_FILE=/dev/null \
  taskset -c 2,3 nice -n 15 python3 -m pip --python "$lab/venv/bin/python" \
  --disable-pip-version-check install --index-url https://pypi.org/simple \
  --no-cache-dir --no-deps --only-binary=:all: PyMySQL==1.1.1 sqlparse==0.5.5
env -i PATH=/usr/bin:/bin LANG=C.UTF-8 HOME=/home/qilin bash run.sh
```

如需第二次驗證，再執行最後一行。每次都會重建 CA、網路命名空間、FE 中繼資料、BE 資料和 Worker 狀態。確認執行結束後，只回收本批新建的虛擬環境和暫存目錄。

```bash
test "$(realpath "$lab")" = /home/qilin/bdp-lab-olap36 &&
  rm -r --one-file-system -- /home/qilin/bdp-lab-olap36
```
