# 離線調度部署與回滾

本文件供隔離驗收與獲批准的維護窗口使用。啟動控制面時 Flyway 會自動檢查並套用待執行遷移。**先確認 JDBC 指向專用測試庫，才可進行演練。** 首輪應保持調度與 Shell 關閉，避免把升級和實際派發混在同一步。

## 1. 準備可重現製品

使用 JDK 17、專案相容的 Maven、支援鎖檔的 Node 與 npm，以及受控的 Python 3.10 虛擬環境。本例在 PowerShell 的專案根目錄執行。請先由建置環境注入 `MAVEN_REPO`，指向既有本機倉庫；以下命令不改全域工具設定。

```powershell
mvn "-Dmaven.repo.local=$env:MAVEN_REPO" -pl platform-server -am package
if ($LASTEXITCODE) { throw '控制面建置或測試失敗' }
Push-Location platform-ui
try {
    npm ci
    if ($LASTEXITCODE) { throw '前端依賴安裝失敗' }
    npm test
    if ($LASTEXITCODE) { throw '前端測試失敗' }
    npm run build
    if ($LASTEXITCODE) { throw '前端建置失敗' }
} finally {
    Pop-Location
}
```

交付同一版的 `platform-server/target/platform-server-1.0.0-SNAPSHOT.jar`、`platform-ui/dist/` 與 `offline-backfill-runner/`。記錄提交 SHA、各製品摘要及不含機密的配置版本。UI 建置不會自動覆寫 server 原有的靜態資源。本例以外部唯讀目錄提供新 UI；也可由同源反向代理服務該目錄，將 `/api/` 轉送至控制面、SPA 路由回退至 `index.html`。避免舊 HTML 與新雜湊資源混用。

## 2. 檢查資料庫與身份

- 正式控制面使用專屬 MySQL 及最小權限服務帳戶，與所有任務資料庫實體、庫名和帳戶分離。既有開發 JDBC URL 含 `useSSL=false`，正式環境應由受保護設定覆寫 `spring.datasource.url`，使用受信任 CA、主機名驗證與 UTC 時區。不要沿用開發預設帳號。若採分離式遷移帳戶，在維護作業提供 DDL 權限，正常執行帳戶只取得必要 DML 權限。
- 沿用既有 `BDP_MASTER_KEY` 或 `bdp.security.master-key-file`，切勿因升級更換解密主密鑰。首次空庫初始化管理員需透過機密管理器提供 `BDP_ADMIN_PASSWORD`。維持 `bdp.security.enabled=true`、`bdp.security.dev-mode=false`、Session、CSRF 與 HTTPS。H2 測試 profile 有不同安全預設，不用於共享環境。
- 由資料庫管理人員建立一致性備份，保留 Flyway 歷史、帳戶、角色、稽核、環境與密鑰版本。先在隔離副本完成恢復演練。升級前後執行下列唯讀查詢並保存結果。查詢不包含使用者密碼、腳本或憑證。

```sql
SELECT version, description, success
FROM flyway_schema_history
ORDER BY installed_rank;

SELECT role, status, COUNT(*) AS accounts
FROM bdp_user
GROUP BY role, status;

SELECT id, env_code, status
FROM bdp_environment
ORDER BY id;
```

已在 V4 的庫應保留 `baseline-on-migrate=false`。V5 新增角色、權限、繫結及治理版本，V6 建立調度表與初始租約列。不得修改歷史檔或透過提高 baseline 跳過中間版本。早於 V4 的部署需先依[既有升級程序](V3_CUTOVER_AND_ROLLBACK_SOP.md)處理前置條件。

## 3. 設定固定 Worker

依 [Worker 開發與驗證](worker-executor-development-guide.md)以低權限身分準備依賴、專屬狀態目錄、唯讀來源清單、網路白名單及憑證。控制面與 Worker 共享相同的 HMAC 機密來源，使用不同 TLS 身份與私鑰。Worker 的 `BDP_WORKER_TLS_CLIENT_CA` 必須信任控制面身分，控制面也須驗證伺服器憑證與主機名。兩端時鐘應同步。

| 控制面設定 | 用途 |
| --- | --- |
| `BDP_BACKFILL_WORKER_URL` | 固定 HTTPS 根網址，例如 `https://worker-test.example.invalid:8443`，不可加 API 路徑 |
| `BDP_BACKFILL_WORKER_SHARED_SECRET` | 由機密管理系統注入，與 Worker 的 `BDP_WORKER_SHARED_SECRET` 同源 |
| `BDP_BACKFILL_WORKER_CA_CERT_PATH` | 控制面信任的 Worker CA 檔案 |
| `BDP_BACKFILL_WORKER_CLIENT_CERT_PATH`、`BDP_BACKFILL_WORKER_CLIENT_KEY_PATH` | 控制面客戶端憑證與私鑰檔案 |

Worker 預設埠為 8443，應將 `BDP_WORKER_BIND_HOST` 設為專屬服務介面並限制入站來源。非同步模式另需 `BDP_OFFLINE_STATE_DIR` 和 `BDP_OFFLINE_WORKER_ID`。如有 SQL 任務，還需配置 `BDP_OFFLINE_SOURCES_FILE`。每個狀態目錄只交給一個進程，固定端點與 Worker ID 應一一對應。請勿在多個獨立狀態庫間隨機分流。已啟用同步回補的部署應在維護時段升級既有服務，避免重複啟動。

```powershell
python -m pip install -r offline-backfill-runner/requirements-offline.txt
if ($LASTEXITCODE) { throw 'Worker 依賴安裝失敗' }
python offline-backfill-runner/worker_server.py --require-tls
```

上述 Worker 命令在專用服務終端與已啟用的獨立虛擬環境執行。若啟用 Python 或 Shell，另需具備受信任的 Podman、固定摘要映像和作業資源限制。標準回補容器沒有預裝所有腳本隔離工具，不能以直接執行主機腳本替代。

## 4. 登記來源與控制面設定

下列為外部 Spring YAML 的合成範例。數字 1 為實際環境主鍵的示意值，701 為該環境內的來源 ID。請以核實的資料替換，並確保所有控制面副本配置一致。此設定只保存無機密的座標。

```yaml
bdp:
  scheduler:
    enabled: false
    tick-ms: 3000
    lease-seconds: 30
    capacity: 8
    shell:
      enabled: false
    sources:
      "1":
        - id: 701
          name: warehouse-test
          type: DORIS_SQL
          database: sandbox_dw
          physicalClusterId: doris-cluster-12345
```

| 設定 | 預設 | 說明 |
| --- | --- | --- |
| `bdp.scheduler.enabled` | 未設定即不啟動 Master | 關閉時仍可管理草稿，新增實例不會由該節點主動執行 |
| `tick-ms` | 3000 毫秒 | 前一輪完成後的等待時間，並非固定每三秒必定完成一次 |
| `lease-seconds` | 30 秒 | 取資料庫時間。需涵蓋單輪負載及正常網路延遲，控制面請求逾時設定為 10 秒 |
| `capacity` | 8 | 控制面總上限，仍會取 Worker 宣告容量的較小值。Worker 預設 2 |
| `shell.enabled` | false | 還需使用者擁有 Shell 權限、Worker 顯式啟用與完整隔離 |
| `sources` | 空集合 | 支援 DORIS_SQL、STARROCKS_SQL、HIVE_SQL、MYSQL_SQL 與可選的 PYTHON 來源 |

Worker 來源的環境、ID、類型、庫與實體叢集必須對應。平台現有資料源登記不會自動同步為 Worker 可執行來源。對 MySQL，控制面會取得實際伺服器 UUID 與庫名比對，Worker 再核驗服務帳戶及實際授權。無法證明隔離時拒絕。切換實體時應登記新來源 ID，不可將舊版本引用的 ID 改指另一伺服器。

## 5. 啟動與灰度驗證

先停舊版寫入，避免新舊授權模型同時承接請求。只在確認專用測試庫、已備份並已注入所需環境設定後，由單個控制面節點執行下列命令。將外部 YAML 的檔案 URI 設在 `SPRING_CONFIG_ADDITIONAL_LOCATION`，將 `BDP_SERVER_PORT` 指向可用的專用埠。此範例從專案根目錄啟動，正式服務管理器請改用部署製品位置。

```powershell
$uiDirectory = (Resolve-Path 'platform-ui/dist').Path + [IO.Path]::DirectorySeparatorChar
$uiUri = ([Uri]$uiDirectory).AbsoluteUri
java -jar platform-server/target/platform-server-1.0.0-SNAPSHOT.jar "--spring.web.resources.static-locations=$uiUri"
```

1. 檢查 `/actuator/health`、Flyway 歷史及 Hibernate validate。確認 V5、V6 成功，保留可登入的全局超級管理員。核對舊帳戶權限及跨環境拒絕，確認沒有額外開放 Shell。
2. 登入後開啟 `/offline-tasks`，核對 UI 版號、可用來源與權限。先在測試環境只設定唯讀來源，確認 Worker 驗證可用。若尚未啟用調度，請勿累積大量試跑。
3. 在核准的測試節點把 `bdp.scheduler.enabled` 改為 true，透過該服務的部署程序重新載入。此開關作用於該節點可見的所有有效環境，不能單靠前端切換環境限制派發範圍。
4. 按[操作指南](offline-scheduler-user-guide.md)驗證單次試跑、發佈、週期結果、日誌與補算。核對 Worker 心跳及 Leader 世代。再啟用同版本其他副本，驗證只有一個有效 Leader、同一正式週期只有一個槽位。對共享會話部署，閘道需沿用既有會話路由或共享 Session 方案。
5. 在有授權的相容環境分別驗收各資料引擎、取消與逾時行為、容器限制及網路邊界。上述程序是操作步驟，實際通過項目以驗收紀錄為準。

## 6. 停止與回滾

1. 凍結新發佈、試跑、補算及授權修改。先暫停週期和進行中的補算，讓有效 Master 保持對帳。核對所有已派發工作，必要時從平台終止並等待 Worker 證實結案。
2. 保存實例、派發碼、Worker ID、最後序號與外部寫入證據。LOST 和逾時都需對帳。執行中的外部寫入不會因回滾控制面而消失。
3. 排空後停用所有本次調度副本的 Master，確認沒有新派發，保留 Worker 狀態卷與資料庫。若問題只在調度，可保持新版授權與 UI，單獨停用調度。
4. 整體退版前核查舊角色是否會重新授予已撤銷能力，以及舊版 Flyway 對較新歷史的處理。先在副本驗證舊版可啟動，無法證明相容時維持停寫，在隔離環境還原升級前一致備份並核對增量差異，經批准再切換。
5. 不直接刪除 V5、V6 表、不改寫歷史校驗值，也不清空 Worker 去重庫。恢復流量前再次驗證登入、授權、資料完整性與既有同步回補。
