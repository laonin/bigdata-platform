# BDP 離線調度、SQL 血緣與環境授權驗收報告

**狀態　隔離環境已驗證，授權集群實測待辦。** 本紀錄不代表已具備正式切流條件。正式進度以 [OpenSpec 任務](../openspec/changes/offline-task-scheduler-and-fine-grained-rbac/tasks.md) 為準。

## 1. 成果摘要

以合成資料打通瀏覽器、Java 控制面、隔離的 MySQL 元數據庫、Python Worker 及另行啟動的 MySQL 任務庫。兩個已發佈任務完成兩輪 Cron 調度，級聯補算完成 2/2。權限更新、實際 API 拒絕、跨環境限制和管理員保護均有整合測試。

## 2. 架構

[架構與資料模型](offline-scheduler-architecture.md)說明呼叫鏈及容量限制。控制面持有快照和排程狀態，透過資料庫租約選出 Master。固定的 Python Worker 使用雙向 TLS 與簽章驗證，按派發碼受理、回報狀態和日誌。業務引擎連線與腳本執行留在 Worker。沿用既有環境、Session、CSRF、安全紀錄及同步回補入口。

## 3. 功能

- 工作台可管理目錄、複製與移動草稿、切換編輯頁籤、比較及還原版本、解析血緣、預覽參數、試跑、發佈、暫停與恢復。
- 運維支援 Cron、同週期與歷史依賴、外部表就緒、特徵關聯、DAG、嘗試日誌、取消、失敗重試、補算、原版本重跑與下游級聯。操作參見[使用指南](offline-scheduler-user-guide.md)。
- 治理支援角色編輯與複製、權限開關、資源樹、矩陣、按環境指派多角色、差異與有效權限預覽、撤權、稽核及管理員防自鎖。
- 執行器具備 Doris、StarRocks、Hive、MySQL、Python 和預設關閉的 Shell 適配器。各項驗證層次見第 9、18 節。

## 4. 模組

新增 platform-offline-scheduler，更新父 POM、platform-server、platform-ui、offline-backfill-runner、部署打包和 OpenSpec。platform-common 提供權限註解，platform-cluster、platform-datasource、platform-job-ops、platform-data-explorer 與 platform-feature-center 補上路由映射。既有 Flink 執行模組及兩個並行修改中的 SPI 均未編輯。

## 5. 遷移與資料表

| 版本 | 新增表 |
|---|---|
| V5__environment_roles.sql | bdp_rbac_meta、bdp_role、bdp_permission、bdp_role_permission、bdp_user_role |
| V6__offline_scheduler.sql | bdp_offline_task_folder、bdp_offline_task、bdp_offline_task_version、bdp_offline_task_dependency、bdp_offline_task_lineage、bdp_offline_backfill_batch、bdp_offline_task_instance、bdp_offline_task_attempt、bdp_offline_task_log、bdp_scheduler_leader_lock、bdp_scheduler_worker |

## 6. 介面與權限

[逐條 API 與預設角色矩陣](rbac-permission-matrix.md)列出 126 個映射與 144 個權限碼。新增 29 條 /api/v1/offline-tasks 路由及 7 條 /api/v1/rbac 路由。登入維持既有回應，auth/me 補充環境權限。映射測試枚舉 Spring 路由，驗證業務入口均引用已登記 API 權限。這項檢查不等同每個端點所有參數組合的行為測試。

## 7. 核心決策

- 優先使用 JSQLParser 4.9 分析語法樹與 CTE 作用域，逐句追蹤讀寫。環境、實體叢集、庫及表組成長度分隔的座標，用索引尋找生產者後比對完整名稱。方言降級時提示人工確認，保護人工決策。大圖檢查同週期環路與負週期邊，閉包去重。[血緣規則及限制](sql-lineage-design.md)
- 不可變版本、週期唯一鍵、交易內租約世代檢查及帶嘗試編號的條件更新共同防止重複領取和逾期回報覆寫。派發和網路請求分離。控制面重啟向原 Worker 對帳，結果不明時人工確認外部提交。
- 授權按請求讀主庫，寫入先鎖政策世代，重算有效全域超管與操作者權限後才提交。共用的資源編號必須同時核對環境。調度時序紀錄在交易提交後寫出，重試以同一實例追蹤。

## 8. 註釋與品質

人工核對租約、轉移、依賴、快照、來源圍欄、執行器生命週期、前端切換與授權聯集。輔以 Java 公開方法及類別、Python AST 公開類別與函式、TypeScript 核心模組和 V5/V6 COMMENT 檢查。補充治理、作業物件結構、輸入輸出管線、DAG 與批次操作說明。這是核心範圍審閱，未計算整庫註釋百分比。npm ls、pip check、Maven 模組編譯、差異空白及敏感內容檢查均通過。

## 9. 測試結果

| 範圍 | 結果 |
|---|---|
| Maven 離線隔離回歸 | 554 項，552 通過，2 項 MySQL 條件測試跳過，0 失敗、0 錯誤。其後兩項均以獨立 MySQL 庫實測通過 |
| 補充 Java | 真實 MySQL 升級與租約競爭各 1 項，提交後計時與回滾 1 項。調度模組最新重跑 107 項全過，不重複累計。合計 557 項通過 |
| Java 重點 | SQL 血緣 52 項、DAG 10 項、治理與工作負載 24 項、啟動配置 17 項、Java 與 Python 雙向 TLS 橋接 2 項，皆已計入上述數字 |
| Python | Worker unittest 48/48，含獨立真實 MySQL、Windows 進程清理、Git 隨附 sh 合成腳本、重播、增量日誌、取消及引擎契約 |
| 前端 | Node 測試 42/42，tsc 與 Vite 正式建置成功。最大輸出 JS 區塊 497.70 kB |
| 部署靜態檢查 | Docker 建置白名單、多階段非 root Worker、Linux 組裝清單 3/3。未執行實際容器部署 |

初輪 Java 驗證發現舊手動建表測試停在 V4。補齊 V5/V6、保留 V2 重入與既有斷言後，完整隔離回歸成功。Worker 在缺少 sh 的 PATH 下有一次跳過，最終指定本機 Git 的 sh 重新執行全部 48 項。未調低 TypeScript 檢查或測試斷言。

重現時使用 JDK 17、Maven 3.6.3、Node 24、Python 3.10 與專用虛擬環境。下面的篩選保留本次隔離範圍。請先依部署指引準備依賴，設定 MAVEN_REPO 和 BDP_PYTHON_EXE，讓虛擬環境及 sh 在本次終端可用。BDP_TEST_MYSQLD 指向可啟動獨立暫存執行個體的 mysqld。

```powershell
$tests = '*Test,!HBaseLookupProviderLiveTest,!FeatureStorageSinksAndAckLiveTest,!DorisLiveDualVersionVerificationTest,!BaselineFenceLiveTest,!ComputeJobAndComponentOpsLiveTest,!DatasourceAssetApiTest,!AiFeatureDialogueTest#multiTurnRevisionCompilesAlignedBucketAndFxSemanticsAndInvalidatesStaleDraftOnClarify'
mvn -o -fae "-Dmaven.repo.local=$env:MAVEN_REPO" -pl platform-server -am test "-Dtest=$tests" "-Dsurefire.failIfNoSpecifiedTests=false" "-DargLine=-XX:ActiveProcessorCount=2 -Xmx1050m"
python -m unittest discover -v -s offline-backfill-runner
Push-Location platform-ui
npm test
npm run build
Pop-Location
```

另以專用程序注入 BDP_OFFLINE_TEST_PORT、BDP_OFFLINE_TEST_USER、BDP_OFFLINE_TEST_PASSWORD 執行 OfflineSchemaTest 與 LeaderLeaseTest。AiModelRuntimeConfigTest 的兩個 liveMysql 方法使用已完成遷移的隨機測試庫，另行注入 BDP_TEST_MYSQL_URL、BDP_TEST_MYSQL_USER 及 BDP_TEST_MYSQL_PASSWORD。不得將這些設定提供給任務腳本或提交到版本庫。

## 10. 瀏覽器實測與截圖

使用 Edge 無頭瀏覽器及合成帳戶。測試 ingest_events 的零列寫入與 daily_events 的讀取，確認 warehouse.events 血緣、版本、試跑成功及日誌，點選 DAG 節點並完成五步補算。管理頁複製角色、指派帳戶、檢閱稽核，再驗證全域開關可停用與恢復，治理入口受保護。工作台、概覽、拓撲、矩陣和環境授權以 1920×1080、1440×900、1366×768、390×844 檢查，頁面未水平溢出。另切換繁中、簡中、英文、日文和日夜主題。窄螢幕表格可在區塊內橫向捲動。手機 DAG 控制項移到上方後已複驗。

- [多頁籤開發與試跑](offline-acceptance/multitab.png)
- [寬螢幕工作台](offline-acceptance/studio-1920.png)
- [血緣識別](offline-acceptance/identified.png)
- [版本比較](offline-acceptance/versions.png)
- [調度概覽](offline-acceptance/overview-live.png)
- [已發佈任務拓撲](offline-acceptance/dag-live.png)
- [手機版拓撲](offline-acceptance/dag-mobile.png)
- [補算預覽](offline-acceptance/backfill-preview.png)
- [角色權限樹](offline-acceptance/tree.png)
- [權限矩陣](offline-acceptance/matrix-final-1366.png)
- [手機版矩陣](offline-acceptance/matrix-final-390.png)
- [環境繫結](offline-acceptance/grants-1440.png)

## 11. OpenSpec

變更 [offline-task-scheduler-and-fine-grained-rbac](../openspec/changes/offline-task-scheduler-and-fine-grained-rbac/proposal.md) 已有 proposal、design、兩項能力規格與 tasks。嚴格驗證通過。任務 9.4 留待獲授權的真實集群。全局 apply 指引已納入每個可驗證功能獨立提交的規範。

## 12–14. 分支、基準與歷史

獨立分支 [feat/offline-scheduler-and-rbac](https://github.com/laonin/bigdata-platform/tree/feat/offline-scheduler-and-rbac)，基準 `5414a657975f1f1fc0968699ab3276f7e44ec1e5`。以下按時間列出本報告建立前的提交，報告本身及最後交付紀錄見[完整歷史](https://github.com/laonin/bigdata-platform/commits/feat/offline-scheduler-and-rbac)。可用 `git log --reverse --format="%H %s" 5414a65..HEAD` 取得完整 SHA。

```text
92e02fe docs(openspec): define offline scheduler and fine-grained RBAC
ec8b5fe feat(database): migrate legacy roles and add versioned scheduler tables
678be80 docs(openspec): require a scoped commit per verified feature
a6347f3 test(database): exercise isolated MySQL upgrades and rollback
f36d139 feat(scheduler): register standalone control plane module
b46c8a6 feat(worker): register isolated task executors
4227b76 feat(worker): handle authenticated dispatch and incremental status
65b229c feat(lineage): canonicalize environment-scoped physical table names
9793f00 feat(lineage): resolve scoped SQL ASTs and dialect fallbacks
51b9318 feat(scheduler): detect dependency cycles and merge lineage decisions
578178f feat(rbac): enforce environment permissions and transactional role governance
0741ae8 feat(scheduler): render business time and resolve zoned cron slots
cb78f19 feat(scheduler): protect terminal states and cap retry delays
9658c2e feat(scheduler): fence expired leaders using database lease generations
e260d02 feat(worker): isolate SQL adapters and verify physical MySQL boundaries
e661f50 feat(worker): constrain isolated processes and clean task trees
444c085 build(worker): package scheduler and executor adapters
2b83ac5 feat(scheduler): store scoped drafts and validate worker source coordinates
96a2b50 feat(scheduler): publish immutable task graphs and isolate trial runs
f335ddd feat(worker): connect master to signed mTLS dispatch channel
6b626c8 feat(scheduler): preview and throttle versioned backfill and rerun batches
c884216 fix(worker): bound credentials, execution resources and dispatch retention
393d8ff feat(scheduler): dispatch fenced slots and recover attempts after failover
ad1de8e feat(ui): add scoped permissions and role governance console
02ffba4 feat(ui): build offline studio and operations workspace
eeeb5cf feat(ui): apply live permissions to navigation and platform actions
5b22ccb feat(lineage): gate external tables and trace feature dependencies
28a0933 fix(worker): reject mismatched dispatch targets before execution
561ca31 fix(scheduler): resolve transactional stores through proxy methods
ea509f1 feat(ui): show upstream readiness, feature lineage and attempt logs
1612580 test(ui): verify role assignments, localization and operational metrics
2fe92bb fix(ui): keep DAG controls above mobile navigation
6970cd3 docs(scheduler): document setup, execution and recovery procedures
a36ca39 test(rbac): verify concurrent policy edits and rollback
f4b15fa test(database): validate security startup against migrations through V6
ef7a8ee test(rbac): deny unmapped routes and invalid batch scopes
392f492 fix(rbac): guard legacy account grants and password changes
fd28677 feat(rbac): manage global permission switches with recovery safeguards
e02f7dd fix(ui): require governance grants for sensitive account changes
e73ac64 feat(ui): confirm global permission changes and affected roles
02232d9 docs(rbac): map endpoint grants and record migration recovery drill
8f067ed test(ui): retain synthetic browser acceptance screenshots
07ffee8 docs: clarify process isolation, access checks and graph behavior
c6e2ecd test: confirm isolated Java, Worker and cross-service regression
836e292 feat(scheduler): trace committed waits, dispatches and attempt durations
```

## 15. 並行開發檢查

比對主工作樹已修改及未追蹤檔案，初次交付檢查共 45 個並行路徑，重疊為零。遠端 main 與基準一致，V5、V6 沒有同號競爭。未修改原樹、未進入受限 WSL 目錄、未變更全域 Git 設定。原樹未追蹤的調研文件僅供閱讀。

## 16–17. 啟動、升級與恢復

按[部署指南](offline-scheduler-deployment.md)準備相同提交的控制面、前端及 Worker。備份 V4 並凍結寫入，先起受保護的 Worker，再以單一控制面執行 Flyway 和 Hibernate 驗證。核對角色後登記控制面與 Worker 兩端來源，於測試節點啟用 bdp.scheduler.enabled。Shell 維持預設關閉。[角色遷移及還原演練](rbac-migration-guide.md)涵蓋 V4 備份、V6 升級、還原到空庫與再升級。退版先排空派發、核對外部寫入與權限增量。保留原始庫、版本和去重狀態。

## 18. 待驗證與限制

- 缺少獲授權的獨立 Doris、StarRocks、Hive 集群。相應適配器有契約測試，實際方言、服務端取消、權限、Kerberos 等仍待驗證。Python 與 Shell 尚未完成 Linux Podman 真正容器隔離及出口規則實測。
- 未跑依賴外部或受限服務的 HBaseLookupProviderLiveTest、FeatureStorageSinksAndAckLiveTest、DorisLiveDualVersionVerificationTest、BaselineFenceLiveTest、ComputeJobAndComponentOpsLiveTest、DatasourceAssetApiTest，以及 AiFeatureDialogueTest 中會確認非演練回補的 multiTurnRevision 案例。這些案例未列入通過數。
- Worker 使用固定端點與狀態卷，未驗收跨實體多機故障切換。來源需明確在控制面與 Worker 登記，平台資料源不自動同步。現有圖表取已載入資料，歷史歸檔與清理依運維流程執行。動態 SQL 和不支援方言需人工確認。外部資料寫入沒有跨系統恰好一次保證。
- 未部署至正式環境，未進行真實流量容量壓測、完整容器發布或生產退版。詳見[故障排查](offline-scheduler-troubleshooting.md)與[執行器擴展](worker-executor-development-guide.md)。

## 19. 合併前

再次比對 main、並行檔案與 Flyway 序號，審閱角色種子、全域權限開關和舊角色相容行為。用獲批准的專用集群逐引擎測試正常、取消、逾時和重試，補跑未執行的既有案例。完成受限網路、最小權限、容器資源、故障切換及備份恢復演練。由維護者決定合併與上線窗口。
