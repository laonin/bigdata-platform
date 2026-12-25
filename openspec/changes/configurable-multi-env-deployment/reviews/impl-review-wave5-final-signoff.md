# 🔴 NEEDS FIX

**OpenSpec v2.6 全量實作最終唯讀簽核：暫不核准 Phase A 交付。**

本輪已對照 `proposal.md`、`design.md`、全部 7 份 delta specs（28 項 Requirement、28 項 Scenario）、41 項 Tasks，以及 Wave 1～3 R14、Wave 4 R3 前序簽核報告。

四項實機修復均已反映於原始碼及交付產物。主要阻擋原因集中在 Wave 5 驗收腳本的成功判定、測試資源保護，以及部署產物的安全邊界。

## 一、最終殘留統計

| 嚴重度 | 殘留數量 | 簽核判定 |
|---|---:|---|
| 🔴 P0 | **0** | 未發現本輪可確認的 P0 |
| 🟠 P1 | **5** | 阻擋交付 |
| 🟡 P2 | **4** | 需修正或補強 |
| **合計** | **9** | **NEEDS FIX** |

本輪採用實際唯讀核驗、既有測試報告、編譯位元碼、JAR 內容比對，以及記憶體模擬測試交叉判定。未將單純缺少執行權限的項目計入缺陷數量。

---

## 二、Wave 5 四項實機修復核驗

| 修復項目 | 核驗結果 | 判定 |
|---|---|---|
| MySQL `catchup_completed` | Entity、V3 DDL 一致，H2 Hibernate validate 通過，Connector/J 映射相容 | ✅ 程式通過，真機證據待補 |
| Kafka AdminClient timeout | `5000 / 10000` 配對符合 Kafka 3.8.0 實際驗證邏輯 | ✅ PASS |
| MySQL InnoDB AB-BA 鎖序 | ACK 與獨立交易狀態遷移均採 Job → Attempt | ✅ 指定鎖序修復通過 |
| Tailwind 夜間模式 | 三個指定檔案已清除 `/12`，CSS、JS、截圖及四處產物一致 | ✅ PASS |

### 2.1 MySQL Connector/J 與 H2 相容性

核對以下位置。

- [BdpJobSubmissionAttemptEntity.java:105–109](./platform-job-ops/src/main/java/com/bdp/jobops/entity/BdpJobSubmissionAttemptEntity.java#L105)
- [V3__environments_clusters_security_rbac.sql:143](./platform-server/src/main/resources/db/migration/V3__environments_clusters_security_rbac.sql#L143)
- [V2SchemaHibernateValidateTest.java:25–70](./platform-server/src/test/java/com/bdp/server/V2SchemaHibernateValidateTest.java#L25)

實際映射為：

```java
@Column(name="catchup_completed", nullable=false, columnDefinition="TINYINT(1)")
private boolean catchupCompleted = false;
```

| 驗證項目 | 結果 |
|---|---|
| V3 DDL `TINYINT(1) NOT NULL DEFAULT 0` | ✅ |
| Connector/J 8.4.0 `tinyInt1isBit` 預設啟用 | ✅ 位元碼確認 |
| Hibernate 6.5.3.Final 型別匹配邏輯 | ✅ 位元碼確認 |
| H2 `MODE=MySQL` Hibernate validate | ✅ 1/1 |
| V3 Flyway H2 測試 | ✅ 2/2 |
| MySQL 9.7.1 真機 Hibernate validate | ⚠️ 未取得可獨立追溯的啟動報告 |

修復方式合理，未發現需要回退 Entity 修改的理由。

### 2.2 Kafka 3.8／4.4 timeout

[K​afkaLaunchSnapshotService.java:33–37](./platform-job-ops/src/main/java/com/bdp/jobops/service/KafkaLaunchSnapshotService.java#L33)

```java
p.putIfAbsent("request.timeout.ms", "5000");
p.putIfAbsent("default.api.timeout.ms", "10000");
```

直接檢查 Kafka 3.8.0 `KafkaAdminClient` 編譯位元碼，確認其要求：

```text
default.api.timeout.ms >= request.timeout.ms
10000 >= 5000
```

正式 Server JAR 內嵌 `kafka-clients-3.8.0.jar`，瀏覽器實機截圖亦顯示兩個 Kafka 4.4.0 實例健康。

**判定：PASS。**

### 2.3 MySQL AB-BA 死鎖修復

| 路徑 | 第一把鎖 | 第二把鎖 |
|---|---|---|
| `requireActiveAttempt` | `bdp_compute_job` | `bdp_job_submission_attempt` |
| `transitionInNewTx` | `bdp_compute_job` | `bdp_job_submission_attempt` |
| 特徵既有 Attempt 驗證 | `bdp_compute_job` | `bdp_job_submission_attempt` |

核對位置：

- [FeatureOnboardingService.java:746–770](./platform-feature-center/src/main/java/com/bdp/feature/service/FeatureOnboardingService.java#L746)
- [FeatureOnboardingService.java:928–941](./platform-feature-center/src/main/java/com/bdp/feature/service/FeatureOnboardingService.java#L928)
- [AttemptPersistenceService.java:143–175](./platform-job-ops/src/main/java/com/bdp/jobops/service/AttemptPersistenceService.java#L143)

已確認 `findJobId` 為普通查詢，後續才依序取得兩把悲觀寫入鎖。ACK 在取得 Job、Attempt 後才鎖定 Feature。

正式 class 的 SQL 常數與執行順序亦已核對。

**指定的兩條交易路徑已消除原有反向鎖序。** 本輪未執行 MySQL 並行壓力測試，因此不對所有可能的資料庫死鎖作絕對保證。

### 2.4 前端夜間模式及靜態資產

[App.tsx:835–856](./platform-ui/src/App.tsx#L835) 已使用：

- `dark:bg-emerald-950/85`
- `dark:hover:bg-emerald-900/75`
- `dark:border-emerald-500/40`
- `dark:text-emerald-200`

以上四個選擇器均存在於實際編譯 CSS。`App.tsx`、`AdminPage.tsx`、`LoginPage.tsx` 及正式 JS bundle 的無效透明度 `/12` 命中數為零。

本輪亦直接檢視了[夜間模式截圖](<artifact-dir>/browser_evidence/wave5/02_ops_multicluster_dark_desktop.png)與[日間模式截圖](<artifact-dir>/browser_evidence/wave5/03_ops_multicluster_light_desktop.png)，確認深色膠囊與文字具有清楚的視覺區隔。

#### 四處產物逐位元組比對

| 位置 | 檔案數 | 一致數 | 歷史殘留 |
|---|---:|---:|---:|
| `platform-ui/dist` | 3 | 基準 | 0 |
| `platform-server/src/main/resources/static` | 3 | 3/3 | 0 |
| `platform-server/target/classes/static` | 3 | 3/3 | 0 |
| Server JAR `BOOT-INF/classes/static` | 3 | 3/3 | 0 |

正式資產清單如下。

| 檔案 | Bytes |
|---|---:|
| `index.html` | 1,209 |
| `assets/index-Dofnmg78.css` | 76,549 |
| `assets/index-r5HNMNg8.js` | 712,895 |

`index.html` 的資產引用亦完全吻合。

**判定：PASS，四處正式資產零差異、零歷史殘留。**

---

## 三、Tasks 9.1～9.3 終審

| Task | 核驗項目 | 實際結果 | 判定 |
|---|---|---|---|
| 9.1 | HTTP Session、登入、CSRF、環境標頭 | Client 測試 8/8 | ✅ |
| 9.1 | 錯誤脫敏、密碼保護 | 核心測試通過，CLI 與瀏覽器錯誤輸出仍需補強 | ⚠️ |
| 9.1 | 唯讀對數腳本 | 可在僅 1/3 特徵 ONLINE 時成功 | ❌ |
| 9.2 | Maven 全模組回歸 | 50 XML，373 Passed、1 Skipped | ✅ 有保留 |
| 9.2 | 真機歷史多 JobID 遷移 | 缺少樣本仍可繼續完成驗收 | ❌ |
| 9.2 | 切版、追平、checkpoint、零誤差 | 實作及測試契約完整，缺完整真機執行紀錄 | ⚠️ |
| 9.2 | RBAC、409、400、403 | 測試及 E2E 斷言存在 | ✅ |
| 9.2 | TLS Worker | 協議測試通過，實機派發關聯證明不足 | ❌ |
| 9.2 | SESSION_REST、Data Explorer | 截圖及部分測試支持，活體提交測試跳過 | ⚠️ |
| 9.3 | 瀏覽器 QA | 既有報告 21/21，9 張截圖 | ✅ 有保留 |
| 9.3 | OpenSpec strict | 本輪實際執行成功 | ✅ |

### 3.1 五份腳本品質

| 檔案 | 核驗結果 |
|---|---|
| [bdp_http_client.py](./scripts/bdp_http_client.py) | CookieJar、禁止轉址、CSRF 旋轉、環境標頭、敏感錯誤遮蔽已實作 |
| [e2e_live_acceptance.py](./scripts/e2e_live_acceptance.py) | 具破壞性環境雙重確認、RBAC、重播及對數斷言，仍有兩項驗收判定缺口 |
| [live_readonly_verify.py](./scripts/live_readonly_verify.py) | 使用唯讀 API 和獨立 Doris SELECT，完整性判定不足 |
| [ui_wave5_browser_qa.py](./scripts/ui_wave5_browser_qa.py) | 具完整瀏覽器操作與報告產生能力，既有資源保護與錯誤輸出需修復 |
| [test_bdp_http_client.py](./scripts/tests/test_bdp_http_client.py) | 本輪實際執行 **8/8 PASS** |

HTTP Client 單元測試使用測試替身及合成資料，未載入實際 `.env`。

### 3.2 瀏覽器 QA 證據

已核對 [Wave 5 Browser QA JSON](<artifact-dir>/browser_evidence/wave5/wave5_browser_qa_report.json)，報告時間為 2026-12-25 07:16:23。

| 情境 | 既有報告結果 |
|---|---|
| 登入與未認證導向 | ✅ |
| 同類雙 Kafka 集群 | ✅ |
| 日夜間切換 | ✅ |
| 環境切換競態 | ✅ 中止 1 次，未顯示舊環境資料 |
| Admin 四分頁 | ✅ |
| 四個內建插件動態 Schema | ✅ |
| 三項實時特徵 | ✅ 截圖確認均已上線、核對通過 |
| Kafka Explorer、HBase SQL | ✅ |
| 手機底部導航 | ✅ 5 項 |
| 登入頁及六個模組水平溢出 | ✅ 全部 0px |
| Console／JS Exception | ✅ 報告記錄 0／0，存在過濾條件 |
| **總計** | **21/21** |

[特徵核對截圖](<artifact-dir>/browser_evidence/wave5/06_features_online_desktop.png)與[手機管理頁截圖](<artifact-dir>/browser_evidence/wave5/09_mobile_390x844_admin.png)均已實際檢視。

---

## 四、全模組測試與封裝產物

### 4.1 Maven Surefire 全量 50 份 XML

本輪逐份解析 XML，交叉檢查 `testsuite` 統計與實際 `testcase`、`failure`、`error`、`skipped` 節點。

| 模組 | XML | Tests | Passed | Failure | Error | Skipped |
|---|---:|---:|---:|---:|---:|---:|
| platform-common | 6 | 21 | 21 | 0 | 0 | 0 |
| platform-cluster | 4 | 25 | 25 | 0 | 0 | 0 |
| platform-datasource | 1 | 9 | 9 | 0 | 0 | 0 |
| platform-job-ops | 5 | 52 | 52 | 0 | 0 | 0 |
| platform-feature-center | 8 | 79 | 79 | 0 | 0 | 0 |
| platform-data-explorer | 4 | 23 | 23 | 0 | 0 | 0 |
| platform-server | 13 | 57 | 56 | 0 | 0 | 1 |
| flink-dynamic-runtime | 9 | 108 | 108 | 0 | 0 | 0 |
| **合計** | **50** | **374** | **373** | **0** | **0** | **1** |

**實際執行案例通過率為 373/373（100%）。**

唯一跳過：

`ComputeJobAndComponentOpsLiveTest.launchesMultiSourceFlinkJobAgainstLiveFlinkRestApi`

[ComputeJobAndComponentOpsLiveTest.java:103–109](./platform-server/src/test/java/com/bdp/server/ComputeJobAndComponentOpsLiveTest.java#L103) 的活體服務前置條件未滿足。Wave 5 已納入本機活體驗收，因此仍需由獨立 E2E 成功紀錄補足。

### 4.2 八模組正式 JAR

| 模組 | 自身 class 一致數 | 判定 |
|---|---:|---|
| platform-common | 62/62 | ✅ |
| platform-cluster | 63/63 | ✅ |
| platform-datasource | 16/16 | ✅ |
| platform-job-ops | 53/53 | ✅ |
| platform-feature-center | 121/121 | ✅ |
| platform-data-explorer | 72/72 | ✅ |
| platform-server | 34/34 | ✅ |
| flink-dynamic-runtime | 113/113 | ✅ |
| **合計** | **534/534** | **100%** |

額外核驗結果：

| 檢查項目 | 結果 |
|---|---|
| Server JAR `BOOT-INF/classes` 全部檔案 | ✅ 44/44 |
| Server `.jar.original` | ✅ 44/44 |
| Server 原始資源與編譯資源 | ✅ 10/10 |
| Server 內嵌六個平台 JAR | ✅ 6/6 完整位元組一致 |
| Server JAR CRC | ✅ |
| Flink 正式 JAR 與 shaded JAR | ✅ 完整位元組一致 |
| Flink 內嵌 Common class | ✅ 62/62 |
| 缺失、不同、重複的專案 class | ✅ 0 |

Flink 的 `original-*` 亦包含完整的專案 class，但其內容已包含 shaded 依賴，與本輪正式 JAR 的完整檔案位元組不同。正式交付 JAR 本身未發現不一致。

### 4.3 前端、Python 與部署檢核

| 驗證項目 | 結果 | 證據方式 |
|---|---|---|
| 前端契約測試 | ✅ **14/14** | 本輪實際執行 |
| TypeScript `--noEmit --incremental false` | ✅ exit 0 | 本輪實際執行 |
| 四語鍵值集合 | ✅ 各 705 個，集合一致 | 原始碼解析 |
| HTTP Client | ✅ **8/8** | 本輪實際執行 |
| Python Worker | ✅ **23/23** | JSON、TXT、AST 逐案核對 |
| Docker／Linux／Helm 靜態檢核 | ✅ **12/12** | 本輪實際執行 |
| Shell `sh -n` | ⚠️ 無法完成 | Git Bash signal pipe 權限遭拒 |
| Mock iptables | ⚠️ 未執行 | 原測試需要建立暫存檔 |
| OpenSpec strict | ✅ PASS | 本輪實際執行 |

Python Worker 的 [JSON 報告](./offline-backfill-runner/target/python-test-report.json)及 [TXT 報告](./offline-backfill-runner/target/python-test-report.txt)相互一致，23 個測試定義全部對應成功，報告後未發現相關 Python 原始碼異動。

**部署檢核無法獨立簽認 14/14。** Git Bash、Dash 均遭遇 Win32 error 5，WSL 亦回傳 `E_ACCESSDENIED`。另有一項測試需要寫入暫存腳本，本輪遵守純唯讀限制，未執行該項。

---

## 五、Stages 1～9 全量簽核總覽

| Stage | Tasks | 勾選 | 終審判定 | 主要依據 |
|---|---|---:|---|---|
| 1 | 1.1～1.4 | 4/4 | ⚠️ 保留 | V3 SQL、備份檔、H2 遷移通過，MySQL 副本證據待補 |
| 2 | 2.1～2.6 | 6/6 | ✅ 通過 | Plugin SPI、Schema、座標鎖、漂移封鎖、Upgrade Runner |
| 3 | 3.1～3.5 | 5/5 | ✅ Phase A 通過 | Kafka PEM/JAAS、HBase UGI、Doris Redirect |
| 4 | 4.1～4.6 | 6/6 | ✅ 實作通過 | FeatureIsolation 56/56、MiniCluster 82/82、Backfill 8/8 |
| 5 | 5.1～5.4 | 4/4 | ✅ 實作通過 | JobOps 33/33、Submitters 13/13、Attempt 狀態機 |
| 6 | 6.1～6.4 | 4/4 | ✅ 通過 | RBAC 16/16、啟動 17/17、ACK 新鎖序 |
| 7 | 7.1～7.5 | 5/5 | ✅ 通過 | 前端契約 14/14、四語、型別、正式 bundle |
| 8 | 8.1～8.4 | 4/4 | ❌ 需修復 | 8.1 通過，Docker 建置及防火牆腳本存在靜態缺口 |
| 9 | 9.1～9.3 | 3/3 | ❌ 需修復 | 真機驗收判定、QA 資源保護及證據完整性 |
| **合計** | **1.1～9.3** | **41/41** | **NEEDS FIX** | |

OpenSpec CLI 本輪實際結果：

```text
completedTasks: 41
totalTasks: 41
status: complete

Change 'configurable-multi-env-deployment' is valid
```

`tasks.md` 的 41 個勾選項目與 CLI 統計完全一致。

---

## 六、P1 殘留問題與修復要求

### 🟠 P1-01　瀏覽器 QA 會刪除既有同名資源

**位置**

- [ui_wave5_browser_qa.py:242–277](./scripts/ui_wave5_browser_qa.py#L242)
- [ui_wave5_browser_qa.py:531–546](./scripts/ui_wave5_browser_qa.py#L531)

腳本登入 ADMIN 後，會搜尋並刪除現存 `qa-preview` 環境及 `kafka-secondary-qa` 集群，甚至先將停用環境重新啟用。

未核對該資源是否由本次 QA 建立，也沒有與主 E2E 相同的隔離環境確認。清理失敗亦會被忽略。

**修復要求**

1. 採用每次執行唯一的測試資源識別。
2. 遇到既有同名資源時停止或改用新名稱。
3. 僅清理本次建立且已記錄 ID 的資源。
4. 清理失敗必須反映於驗收結果。

### 🟠 P1-02　缺少多 JobID 遷移樣本仍可完成驗收

**位置**

- [e2e_live_acceptance.py:187–223](./scripts/e2e_live_acceptance.py#L187)
- [e2e_live_acceptance.py:870–896](./scripts/e2e_live_acceptance.py#L870)
- [V3SchemaFlywayValidateTest.java:47–56](./platform-server/src/test/java/com/bdp/server/V3SchemaFlywayValidateTest.java#L47)

本輪以純記憶體替身執行原始 `migration()`，模擬歷史 JobID 數量與多 JobID ACK 群組均為零。

實際結果：

```text
Flyway V3 READY, legacy JobIDs=0, multi-JobID ACK groups=0
No historical multi-JobID fixture present.
```

函式正常返回，未阻止後續 PASS。

同時，現存 V3 Surefire XML 只有兩項 H2 測試。MySQL 動態測試在缺少指定 URL 時回傳空集合。

**修復要求**

- 完整 Phase A 驗收必須具有可追溯的多 JobID 遷移證明。
- 無樣本時回傳 `PARTIAL` 或非零退出碼，或引用獨立且可核驗的 MySQL 遷移報告。
- 補充備份還原、遷移前後 ACK 筆數、零未映射列與 MySQL Hibernate validate 證據。

### 🟠 P1-03　Worker 健康檢查未證明實際回補經過指定 Worker

**位置**

- [e2e_live_acceptance.py:110–152](./scripts/e2e_live_acceptance.py#L110)
- [e2e_live_acceptance.py:690–701](./scripts/e2e_live_acceptance.py#L690)
- [e2e_live_acceptance.py:891–896](./scripts/e2e_live_acceptance.py#L891)

目前分別核對 Worker mTLS `/healthz`、特徵回補 `READY` 和腳本端 `BDP_BACKFILL_MODE`。

這三項證據仍不足以將該次回補與實際接收工作的 Worker 關聯。腳本端未設定 mode 時又預設為 `ISOLATED_WORKER`。

**修復要求**

以同一個 backfill run ID 或 request ID，核對控制面實際 executor、Worker 接收與完成紀錄及特徵版本。缺少關聯證明時，完整驗收應維持 `PARTIAL`。

### 🟠 P1-04　Docker 建置範圍未排除敏感及非交付檔案

**位置**

- [docker-compose.yml:35–39、89–93](./deploy/docker/docker-compose.yml#L35)
- [Dockerfile:31–46](./deploy/docker/Dockerfile#L31)
- [verify_deploy_artifacts.py:104–111](./deploy/verify_deploy_artifacts.py#L104)

Compose 使用專案根目錄作為建置 context，Dockerfile 又使用 `COPY . /workspace-all`。本輪未找到根目錄 `.dockerignore` 或 Dockerfile 專用 ignore 檔。

此設計無法保證本機設定、備份、執行期憑證檔及其他非交付資料排除於建置範圍。後續刪除建置目錄也不能作為完整的建置資料隔離證明。

**修復要求**

- 改用明確的必要模組與來源檔案清單。
- 建立建置 context 排除規則。
- 補充部署靜態測試，驗證敏感檔案及歷史產物不納入建置。

本項依檔案名稱、目錄結構與 Dockerfile 判定，未讀取任何實際憑證內容。

### 🟠 P1-05　Docker Worker 防火牆更新未保持預設拒絕

**位置**

- [enforce-worker-egress.sh:117–140](./deploy/docker/enforce-worker-egress.sh#L117)
- [enforce-worker-egress.sh:158–211](./deploy/docker/enforce-worker-egress.sh#L158)
- [enforce-worker-egress.sh:219–253](./deploy/docker/enforce-worker-egress.sh#L219)

目前 `apply_rules()` 先移除原有兩條鏈的受管規則，後續才逐項驗證設定及建立新規則。

若設定驗證或規則安裝途中失敗，原有防護可能已被移除，新預設拒絕規則尚未完整生效。

這與 `deployment-packaging` 的外部強制預設拒絕契約不符。

**修復要求**

1. 變更現有規則前完成所有設定驗證。
2. 更新期間持續保有 Worker 的預設拒絕保障。
3. 更新失敗時維持原有有效政策。
4. 補充失敗情境及更新後政策完整性回歸測試。

此項屬部署腳本的靜態實作問題，與 Phase B 才進行的目標環境連通實測分開判定。

---

## 七、P2 殘留問題與修復要求

| 編號 | 檔案與行號 | 問題及修復要求 |
|---|---|---|
| P2-01 | [live_readonly_verify.py:95–113](./scripts/live_readonly_verify.py#L95) | 僅驗證目前 ONLINE 子集合。本輪記憶體模擬確認 1/3 ONLINE 仍回傳 `True`。完整驗收模式應核對預期特徵集合及全部就緒狀態。 |
| P2-02 | [bdp_http_client.py:33–40](./scripts/bdp_http_client.py#L33)、[ui_wave5_browser_qa.py:81–124](./scripts/ui_wave5_browser_qa.py#L81) | 仍提供命令列明文密碼選項，瀏覽器錯誤亦可能直接輸出原始診斷資料。應統一安全密碼輸入方式與錯誤脫敏，補充合成敏感標記測試。 |
| P2-03 | [ui_wave5_browser_qa.py:95–100、426–437](./scripts/ui_wave5_browser_qa.py#L426) | 三項 ONLINE 檢查僅核對特徵代碼，Console 401 過濾未限定首次未登入階段。應逐卡核對狀態並收窄過濾條件。 |
| P2-04 | [DEPENDENCY_MATRIX.md:38–42](./deploy/DEPENDENCY_MATRIX.md#L38)、[tasks.md:3](./openspec/changes/configurable-multi-env-deployment/tasks.md#L3) | Docker、Linux 與 Helm 部分成熟度標示為 GA，與目標環境尚待驗收的分期描述不完全一致。應明確區分本機靜態通過與目標環境 Experimental 狀態。 |

另有一項非阻擋性設計差異，`design.md:27` 記載座標鍵長度 512，V3 DDL 第 65 行及 Entity 第 23 行均為 640。實作與資料庫一致，建議後續同步設計文件。

---

## 八、Phase B 邊界與最終放行決議

依 `tasks.md` 交付分期，以下項目維持 **Experimental**，本輪未因尚未取得其目標環境實測結果而增加缺陷數量。

| 項目 | 狀態 |
|---|---|
| Docker 雙鏈防火牆四向實測 | Experimental |
| Kubernetes NetworkPolicy 實測 | Experimental |
| Linux systemd／nftables 實測 | Experimental |
| YARN Application 真實提交 | Experimental |
| Kubernetes Native 真實提交 | Experimental |
| 外部 KDC／Kerberos／SASL／SSL | Experimental |

### 最終簽核矩陣

| 放行條件 | 結果 |
|---|---|
| OpenSpec strict | ✅ |
| Tasks 41/41 | ✅ |
| 前序 R14、Wave 4 R3 核心修復 | ✅ 未發現指定項目退化 |
| Wave 5 四項實機修復落入正式產物 | ✅ |
| Maven 零 Failure、零 Error | ✅ |
| 八模組 class 一致性 | ✅ 534/534 |
| 四處正式前端資產一致性 | ✅ |
| 前端契約、HTTP Client、Python Worker | ✅ 14/14、8/8、23/23 |
| Browser QA 既有報告 | ✅ 21/21，判定邏輯有保留 |
| 部署檢核 14/14 獨立確認 | ⚠️ 未完成 |
| Phase A 真機驗收證據完整性 | ❌ |
| P0／P1 全數清零 | ❌ |

**唯讀遵循聲明：** 本輪未修改任何專案檔案、未建立簽核報告檔案、未變更 OpenSpec 任務狀態，亦未讀取或印出 `.env` 中的任何密碼或金鑰值。未重新執行會改寫產物或業務資料的 Maven 建置、Vite build、服務重啟、活體 E2E 與瀏覽器 QA。

---

# 最終裁決：🔴 NEEDS FIX

**殘留 P0＝0、P1＝5、P2＝4。**

Wave 1～4 的核心實作與 Wave 5 四項指定修復可以保留。待上述五項 P1 收斂並補齊 Phase A 驗收證據後，再進行最終放行複審。

目前不核准 Phase A 正式交付，不建議 archive 此變更。