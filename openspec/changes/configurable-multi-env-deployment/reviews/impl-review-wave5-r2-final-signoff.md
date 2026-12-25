# 🔴 NEEDS FIX

**OpenSpec v2.6 `configurable-multi-env-deployment` Round 2 最終唯讀終審，暫不核准 Phase A 正式交付。**

本輪已完成 Wave 1～5、41 項 Tasks、7 份 delta specs（28 項 Requirement、28 項 Scenario）、R1 九項問題及指定驗收證據的交叉核驗。

真機驗收成果已有實質改善，MySQL 遷移副本、Hibernate validate、Flink 重播、Doris 對數、瀏覽器截圖及正式封裝產物均有有效證據。但驗收腳本仍存在可重現的錯誤放行條件，尚未達到 R1 要求的完整閉環。

## 一、最終殘留統計

| 嚴重度 | R1 | R2 殘留 | 判定 |
|---|---:|---:|---|
| 🔴 P0 | 0 | **0** | 未發現本輪可確認的 P0 |
| 🟠 P1 | 5 | **2** | 阻擋交付 |
| 🟡 P2 | 4 | **3** | 兩項原有問題及一項補充發現 |
| **合計** | **9** | **5** | **NEEDS FIX** |

R1 九項中，**5 項完整收斂、4 項部分收斂**。另發現一項瀏覽器驗收完整性問題。

本輪採純唯讀審查、既有真機報告核對、JAR 位元組比較、唯讀測試及純記憶體合成資料測試。未將沙盒限制本身計入缺陷。

---

## 二、R1 九項問題逐項收斂核驗

| 編號 | 審查項目 | Round 2 核驗結果 | 裁決 |
|---|---|---|---|
| P1-01 | Browser QA 資源保護及清理 | 隨機唯一名稱、碰撞停止、建立回應 ID 校驗、刪除前所有權確認、刪除後反查、清理失敗納入結果 | ✅ 結案 |
| P1-02 | 多 JobID 遷移及 Hibernate 證據 | 真機報告與三份 SHA-256 一致，但 E2E 仍接受內容矛盾或缺少追溯欄位的報告 | 🟠 保留 |
| P1-03 | 指定 mTLS Worker 派發關聯 | 已核對成功計數、版本、T0、digest、非 dry-run，仍缺跨端共用派發 ID | 🟠 保留 |
| P1-04 | Docker 建置隔離 | 根目錄 `.dockerignore` 採預設排除，Dockerfile 明確列舉模組、來源及 Worker 檔案 | ✅ 結案 |
| P1-05 | Worker 防火牆更新 | 全量預檢、新子鏈建置、終端 DROP、雙鏈掛載、驗證及失敗回滾均已落實，mock 報告通過 | ✅ Phase A 結案 |
| P2-01 | 唯讀對數特徵完整性 | 預設三項代碼及數量已核對，仍接受 `status=1` 與 `WARMING_UP` 等矛盾狀態 | 🟡 保留 |
| P2-02 | CLI 密碼與診斷脫敏 | 已移除明文密碼選項及縮寫，錯誤輸出仍有合成標記未遮蔽 | 🟡 保留 |
| P2-03 | 逐卡 ONLINE、401 過濾 | 已逐卡核對可見性、唯一代碼及狀態徽章，401 僅豁免首次登入前請求 | ✅ 結案 |
| P2-04 | Experimental 分期、640 長度 | Docker、Linux、Helm 分期已對齊，Design、DDL、Entity 均為 640 | ✅ 結案 |

---

## 三、真機驗收與正式產物核驗

### 3.1 MySQL 9.7.1 遷移與 Hibernate validate

**本次實際演練證據通過。**

已核對 [MySQL 遷移與 Hibernate 報告](./target/wave5-evidence/mysql97-v3-migration-and-hibernate-report.json)、[演練腳本](./scripts/verify_mysql97_v3_drill.py)及正式 Server JAR。

| 核驗項目 | 結果 |
|---|---|
| MySQL 版本 | 9.7.1 |
| 備份副本還原 | ✅ |
| Flyway Baseline 2、V3 | ✅ 均成功 |
| 遷移前後 ACK | **12 → 12** |
| 相異遠端 JobID | 2 |
| 多 JobID 衝突群組 | **6 → 6** |
| Legacy Attempt | 2 |
| ACK 身分欄位保持一致 | ✅ |
| `nullAttemptCount` | 0 |
| `unmappedAckCount` | 0 |
| Connector/J | 8.4.0 |
| Hibernate | 6.5.3.Final |
| `ddl-auto=validate` | ✅ |
| Hibernate 初始化及 Spring Boot 啟動 | ✅ |
| 啟動錯誤 | 0 |
| Actuator Health | UP |
| 演練資料庫清理 | ✅ |

本輪另外獨立重新計算三項 SHA-256。

| 比對對象 | 結果 |
|---|---|
| `bigdata_platform_pre_v3_wave5.sql` | ✅ 完全一致 |
| `platform-server-1.0.0-SNAPSHOT.jar` | ✅ 完全一致 |
| `V3__environments_clusters_security_rbac.sql` | ✅ 完全一致 |

因此，**Stage 1 的真機遷移證據可以簽認**。P1-02 的剩餘問題位於 E2E 接受報告的判定邏輯。

### 3.2 WSL2 真機 E2E

已核對 [E2E 執行紀錄](./target/wave5-evidence/e2e-live-acceptance-report.txt)及對應 JSON。

執行時間為臺北時間 2026-12-25 08:12:16～08:13:24，耗時 68.3162 秒，`ReturnCode=0`。

| 步驟 | 驗收內容 | 結果 |
|---|---|---|
| Step 0A | Flyway V3、歷史 ACK、獨立副本報告 | ✅ 證據有效 |
| Step 0A | 明文拒絕、匿名 TLS 拒絕、mTLS UP | ✅ |
| Step 0B | Kafka、HBase、Flink、Doris | ✅ ACTIVE／UP |
| Step 1 | Session、CSRF、RBAC、停用撤銷 | ✅ |
| Step 2 | 未驗證閘門、跨環境碰撞、換鍵回滾 | ✅ 409 |
| Step 3 | Doris 水位、權威表名、自訂腳本限制 | ✅ 400／403 |
| Step 4 | SESSION_REST 熱載入與重新提交 | ✅ Attempt 14 → 15 |
| Step 4 | 指定 mTLS Worker 回補 | ⚠️ 成功計數 2 → 3，派發 ID 未閉合 |
| Step 4 | Replay、追平、checkpoint | ✅ |
| Step 5 | Doris 零誤差及 Data Explorer | ✅ |
| 最終退出碼 | `0` | ✅ 已記錄 |

另須更正證據範圍。實際 TXT 第 46～51 行止於 **Step 5**，腳本第 931～935 行亦直接輸出 PASS，沒有獨立的 `Step 6` 標記。因此無法簽認「Step 0A～Step 6」這項字面描述。由於 `tasks.md` 未另定 Step 6 的驗收內容，本輪未單獨計入缺陷。

#### 切版與對數

| 核驗項目 | 實際結果 |
|---|---|
| `T_cutover` | `1798156957452` |
| Kafka Partition 0 終端位點 | 5 |
| Kafka Partition 1 終端位點 | 2 |
| `postCatchupCheckpointId` | 1 |
| ONLINE 特徵 | 3/3 |
| LIFETIME 基線與增量 | ✅ |
| ROLLING STDDEV 重建 | ✅ |
| PERIOD_COMPARE | ✅ |

[主 E2E 對數斷言](./scripts/e2e_live_acceptance.py#L868)另有明確 `tolerance=0`、當前 attempt、checkpoint、樣本集合及逐筆 delta 校驗。

### 3.3 獨立唯讀 Doris 對數

[唯讀驗收報告](./target/wave5-evidence/live-readonly-verify-report.txt)已與 E2E 交叉核對。

| 特徵 | 樣本數 | Mismatches |
|---|---:|---:|
| `user_currency_usd_withdraw_sum` | 4 | 0 |
| `user_usd_withdraw_7d_stddev` | 2 | 0 |
| `user_channel_withdraw_dod` | 4 | 0 |
| **合計** | **10** | **0** |

四項組件均為 UP，`online features=3/3`，退出碼為 0。

**本次實際對數結果通過。**

### 3.4 瀏覽器 QA

已實際檢視 [Browser QA JSON](<artifact-dir>/browser_evidence/wave5/wave5_browser_qa_report.json)及全部九張截圖。

| 項目 | 結果 |
|---|---|
| QA 總檢查 | **21/21** |
| 錯誤清單 | 空 |
| 臨時環境 ID | 17 |
| 臨時 Kafka 集群 ID | 36 |
| 環境切換中止舊請求 | 1 次 |
| 舊環境資料誤顯示 | 0 |
| 四項動態插件表單 | 4/4 |
| 三張特徵卡 | 全部已上線、核對通過 |
| Console／JS exception | 0／0 |
| 手機底部導航 | 5 項 |
| 登入頁及六個模組水平溢出 | 全部 0px |

重要截圖核驗如下。

- [夜間雙 Kafka 集群](<artifact-dir>/browser_evidence/wave5/02_ops_multicluster_dark_desktop.png)
- [日間雙 Kafka 集群](<artifact-dir>/browser_evidence/wave5/03_ops_multicluster_light_desktop.png)
- [三項 ONLINE 特徵](<artifact-dir>/browser_evidence/wave5/06_features_online_desktop.png)
- [手機管理頁](<artifact-dir>/browser_evidence/wave5/09_mobile_390x844_admin.png)

另外，以純記憶體替身核驗修復後的資源清理及 401 行為。

| 合成情境 | 實際結果 |
|---|---|
| ID 相同、資源代碼不同 | 拒絕刪除 |
| DELETE 後資源仍存在 | 判定失敗 |
| 本次建立資源正常刪除 | 通過 |
| 首次未登入 `/auth/me` 401 | 正確豁免 |
| 第二次不同請求 ID 的 401 | 記錄錯誤 |
| 提交登入後的 401 | 記錄錯誤 |

**P1-01、P2-03 正式結案。**

### 3.5 部署、HTTP Client 與 Python Worker

| 測試套件 | 既有報告 | 本輪獨立核驗 |
|---|---:|---|
| [部署產物](./target/wave5-evidence/deploy-verify-report.txt) | 15/15 | 13 項靜態測試實際重跑通過 |
| [HTTP Client](./target/wave5-evidence/http-client-test-report.txt) | 13/13 | 12 項直接重跑、1 項改用記憶體檔案替身通過 |
| [Python Worker](./offline-backfill-runner/target/python-test-report.txt) | 24/24 | JSON、TXT 與 AST 測試定義完全一致 |
| **合計** | **52/52** | 報告均為零 Failure、Error、Skipped |

本輪重新嘗試 `sh -n` 時，Git Bash 仍受沙盒 `Win32 error 5` 限制。mock iptables 測試需要建立暫存檔，因此未重新執行。

已核對沙盒外 15/15 報告及其測試原始碼，包含：

- 全量配置驗證失敗時，既有規則保持不變。
- 新增儲存白名單規則失敗。
- 新增 INPUT 終端 DROP 失敗。
- 掛載 INPUT 新鏈失敗。
- 成功切換時，新雙鏈已完整生效才移除舊規則。

[防火牆腳本第 252～275 行](./deploy/docker/enforce-worker-egress.sh#L252)及[回歸測試第 293～330 行](./deploy/verify_deploy_artifacts.py#L293)符合 R1 指定修復方向。

**P1-04、P1-05 的 Phase A 靜態及既有測試證據可簽認。**

---

## 四、全庫最終一致性

### 4.1 Java Surefire XML

本輪重新解析全部 50 份 XML，逐份核對 `testsuite` 統計與實際 `testcase`、`failure`、`error`、`skipped` 節點。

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

**實際執行通過率 373/373。**

唯一跳過的是 `ComputeJobAndComponentOpsLiveTest.launchesMultiSourceFlinkJobAgainstLiveFlinkRestApi`。

XML 堆疊確認跳過於 [ComputeJobAndComponentOpsLiveTest.java:109](./platform-server/src/test/java/com/bdp/server/ComputeJobAndComponentOpsLiveTest.java#L109) 的 callback 活體服務前置檢查。本次 E2E 已另有 SESSION_REST 成功提交證據，但不能將此案例改計為 Passed。

### 4.2 八模組正式 JAR

本輪重新逐位元組比較正式 JAR 與 `target/classes`。

| 模組 | Class 一致數 | 結果 |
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

附加檢核亦通過。

| 檢核項目 | 結果 |
|---|---|
| Server JAR `BOOT-INF/classes` | 44/44 |
| Server `.jar.original` 對應檔案 | 44/44 |
| Server 原始資源與 JAR | 10/10 |
| Server 內嵌六個平台 JAR | 6/6 |
| Server JAR CRC | 通過 |
| Flink 正式及 shaded JAR | 完整位元組一致 |
| Flink 內嵌 Common classes | 62/62 |
| 正式 JAR 專案 class 缺失、差異、重複 | 0 |

### 4.3 前端四處資產

| 位置 | 資產數 | 一致性 |
|---|---:|---|
| `platform-ui/dist` | 3 | 基準 |
| `platform-server/src/main/resources/static` | 3 | 3/3 |
| `platform-server/target/classes/static` | 3 | 3/3 |
| Server JAR `BOOT-INF/classes/static` | 3 | 3/3 |

| 正式資產 | Bytes |
|---|---:|
| `index.html` | 1,209 |
| `assets/index-Dofnmg78.css` | 76,549 |
| `assets/index-r5HNMNg8.js` | 712,895 |

其他前端檢核：

- ✅ 前端契約測試本輪實際執行 **14/14**。
- ✅ TypeScript `--noEmit --incremental false`，exit 0。
- ✅ 繁中、簡中、英文、日文各 705 個翻譯鍵，集合一致。
- ✅ 四個指定夜間模式 CSS 選擇器均存在。
- ✅ 三個指定 TSX 與正式 JS 的無效 `/12` 透明度命中數為 0。

### 4.4 Wave 5 四項早期實機修復

| 項目 | Round 2 結果 |
|---|---|
| MySQL `catchup_completed TINYINT(1)` | ✅ 真機 Hibernate validate 證據補齊 |
| Kafka AdminClient `5000 / 10000` | ✅ 正式程式與 JAR 一致 |
| InnoDB AB-BA 鎖序 | ✅ 指定交易路徑均維持 Job → Attempt |
| Tailwind 夜間模式 | ✅ 原始碼、CSS、JS、截圖一致 |

未發現上述四項指定修復退化。

### 4.5 OpenSpec 一致性

本輪實際執行 OpenSpec CLI。

| 項目 | 結果 |
|---|---|
| `openspec validate configurable-multi-env-deployment --strict` | ✅ Valid |
| `completedTasks` | 41 |
| `totalTasks` | 41 |
| `remaining` | 0 |
| `state` | `all_done` |
| `tasks.md` 勾選 | 41/41 |
| Delta specs | 7/7 |
| Requirements | 28 |
| Scenarios | 28 |

---

## 五、Stages 1～9 最終簽核表

| Stage | Tasks | 勾選 | 終審裁決 | 核驗依據 |
|---|---|---:|---|---|
| 1 | 1.1～1.4 | 4/4 | ✅ 通過 | 備份、SOP、V3、12 筆 ACK、Hibernate 真機報告及雜湊 |
| 2 | 2.1～2.6 | 6/6 | ✅ 通過 | Plugin SPI、Schema、座標鎖、漂移封鎖、Upgrade Runner |
| 3 | 3.1～3.5 | 5/5 | ✅ Phase A 通過 | Kafka PEM/JAAS、HBase UGI 排空、Doris Redirect |
| 4 | 4.1～4.6 | 6/6 | ✅ 核心實作通過 | FeatureIsolation 56、MiniCluster 82、BackfillExecutor 8 |
| 5 | 5.1～5.4 | 4/4 | ✅ Phase A 通過 | JobOps 33、Submitters 13、SESSION_REST 真機提交 |
| 6 | 6.1～6.4 | 4/4 | ✅ 通過 | RBAC 16、啟動設定 17、ACK 聚合及新鎖序 |
| 7 | 7.1～7.5 | 5/5 | ✅ 通過 | 前端契約、四語、TypeScript、四處正式產物 |
| 8 | 8.1～8.4 | 4/4 | ✅ Phase A 通過 | 外部化、Docker 白名單、雙鏈切換、部署 15/15 |
| 9 | 9.1～9.3 | 3/3 | ❌ 需修復 | 遷移報告閘門、Worker 關聯、唯讀及 QA 判定 |
| **合計** | **1.1～9.3** | **41/41** | **NEEDS FIX** | **Phase A 暫緩放行** |

Stage 8.1 沿用前序審查的正式執行範圍，排除明確標註 `@Profile("ai-sandbox")` 的 H2 測試 fixture。

---

## 六、殘留問題與具體反例

### 🔴 P0 — 0 項

本輪未確認新的 P0。

### 🟠 P1-02 — E2E 仍可接受不具完整追溯性的遷移報告

**位置**

- [e2e_live_acceptance.py:168–181](./scripts/e2e_live_acceptance.py#L168)
- [e2e_live_acceptance.py:249–252](./scripts/e2e_live_acceptance.py#L249)
- [test_bdp_http_client.py:172–186](./scripts/tests/test_bdp_http_client.py#L172)
- [verify_mysql97_v3_drill.py:163–189](./scripts/verify_mysql97_v3_drill.py#L163)

`verify_migration_report()` 目前主要檢查通過旗標、Hibernate 旗標、前後 ACK 數量、未映射數量及多 JobID 群組數。

本輪直接以純記憶體替身執行該函式，得到以下結果。

| 合成報告情境 | 實際結果 | 預期 |
|---|---|---|
| 本次完整真機報告 | 通過 | 通過 |
| 只保留六個必要欄位 | **通過** | 拒絕完整簽核 |
| `ackIdentityPreserved=false` | **通過** | 拒絕 |
| `preDistinctJobIds=1`，仍宣稱六個多 JobID 群組 | **通過** | 拒絕 |
| `nullAttemptCount=1` | **通過** | 拒絕 |
| `phase=restore` | **通過** | 拒絕 |
| Server JAR 雜湊不一致 | **通過** | 拒絕 |
| `unmappedAckCount=1` | 正確拒絕 | 拒絕 |
| `hibernateValidatePassed=false` | 正確拒絕 | 拒絕 |

實際 E2E 報告第 10～11 行亦顯示主庫多 JobID ACK 群組為 0，本次正是依賴此報告分支完成驗收。

**修復要求**

完整驗收應核對演練完成狀態、MySQL 版本、ACK 身分保持、相異 JobID 與 Legacy Attempt 對應、NULL／未映射列、Hibernate 啟動證據，以及對應交付產物雜湊。證據缺失或互相矛盾時維持 `PARTIAL` 或非零退出碼。

**裁決：真機演練通過，驗收閘門尚未結案。**

### 🟠 P1-03 — 控制面與 Worker 尚未形成共用派發識別

**位置**

- [OfflineBackfillDispatcher.java:68–90](./platform-feature-center/src/main/java/com/bdp/feature/service/OfflineBackfillDispatcher.java#L68)
- [IsolatedWorkerBackfillExecutor.java:79–103](./platform-feature-center/src/main/java/com/bdp/feature/service/IsolatedWorkerBackfillExecutor.java#L79)
- [worker_server.py:341–355](./offline-backfill-runner/worker_server.py#L341)
- [worker_server.py:551](./offline-backfill-runner/worker_server.py#L551)
- [e2e_live_acceptance.py:719–741](./scripts/e2e_live_acceptance.py#L719)
- [E2E 報告第 33 行](./target/wave5-evidence/e2e-live-acceptance-report.txt#L33)

本次修復已具備相當強的派發關聯證據。

- mTLS Worker 成功計數由 2 增至 3。
- 特徵代碼、版本、T0、模板 digest 相符。
- `dryRun=false`。
- 控制面取得 `READY` 及有效 baseline。
- 實際 Doris 回補與後續對數通過。

然而，R1 第 349 行明確要求使用同一個 backfill run ID 或 request ID 關聯控制面、Worker 接收、完成紀錄及特徵版本。

目前 Java 派發 payload 未提供 `taskId`，Worker 缺值時採 `task-unspecified`，E2E 判定亦未比較該欄位。

**記憶體反例**

本輪使用合成控制面回應及 Worker 完成紀錄，保持其他驗收欄位符合要求，直接執行原始 `Acceptance.publish()`。

| Worker 完成紀錄 | 實際結果 |
|---|---|
| `taskId=task-unspecified` | **通過** |
| `taskId=different-request` | **通過** |

這表示目前判定無法嚴格區分同內容的不同派發，也未直接核對控制面實際選用的 executor。

**修復要求**

建立控制面產生的非敏感唯一派發 ID，貫穿派發、Worker 接收、成功完成、控制面確認及 E2E 報告。完整驗收須比較相同 ID、實際 executor、特徵版本與 T0。缺失或不一致時禁止輸出完整 PASS。

**裁決：真機回補成果可信，R1 指定的派發因果關聯契約仍未完整滿足。**

### 🟡 P2-01 — 唯讀驗收仍接受互相矛盾的生命週期

**位置**

- [live_readonly_verify.py:95–102](./scripts/live_readonly_verify.py#L95)
- [e2e_live_acceptance.py:821–828](./scripts/e2e_live_acceptance.py#L821)
- [FeatureStudioPage.tsx:767–791](./platform-ui/src/pages/FeatureStudioPage.tsx#L767)

原有 1/3 ONLINE 即成功的問題已修復，預設三項特徵缺少任一項均會失敗。

但目前唯讀腳本只要求數值 `status=1`，另外排除含 `FAILED` 的狀態，未明確要求 `lifecycleStage=ONLINE`。

**記憶體反例**

| 特徵 | status | lifecycleStage |
|---|---:|---|
| LIFETIME | 1 | ONLINE |
| ROLLING | 1 | WARMING_UP |
| DOD | 1 | ONLINE |

在四組件健康、三項合成對數均相符時，原始 `verify()` 回傳 **`True`**。

相同情境下，主 E2E 的 `caught_up()` 不會接受，前端亦優先顯示 `WARMING_UP`。

建議完整驗收統一要求 `status == 1` 且 `lifecycleStage == "ONLINE"`，並補充 `REPLAYING`、`WARMING_UP`、`PENDING_LOAD` 的矛盾狀態測試。

### 🟡 P2-02 — CLI 拒絕舊參數時仍可能回顯輸入

**位置**

- [bdp_http_client.py:14–24](./scripts/bdp_http_client.py#L14)
- [bdp_http_client.py:43–60](./scripts/bdp_http_client.py#L43)
- [test_bdp_http_client.py:152–170](./scripts/tests/test_bdp_http_client.py#L152)
- [ui_wave5_browser_qa.py:111–137](./scripts/ui_wave5_browser_qa.py#L111)

本輪確認 `--password` 已移除、參數縮寫已停用、`--password-env` 正常運作。

但使用純合成標記測試錯誤輸出時，仍得到以下結果。

| 測試情境 | 結果 |
|---|---|
| 舊明文密碼參數 | 正確拒絕，exit 2 |
| 舊參數後的合成敏感標記 | **stderr 仍回顯** |
| 完整 Authorization 標頭 | 已遮蔽 |
| 獨立 Bearer 診斷文字 | **未遮蔽** |
| 獨立 SESSION 診斷文字 | **未遮蔽** |

現有測試只驗證舊參數遭拒，未斷言標記不出現在 stderr。

建議統一使用不回顯原始參數值的 CLI 錯誤處理，並補充以合成資料驗證 stdout、stderr 及 JSON 診斷輸出的測試。

本項核驗未使用任何真實密碼或金鑰。

### 🟡 P2-05 — 補充發現：Browser QA 部分檢查可被靜默略過

**位置**

- [ui_wave5_browser_qa.py:508–540](./scripts/ui_wave5_browser_qa.py#L508)
- [ui_wave5_browser_qa.py:550–560](./scripts/ui_wave5_browser_qa.py#L550)
- [ui_wave5_browser_qa.py:619–635](./scripts/ui_wave5_browser_qa.py#L619)

目前以下兩項檢查均採條件式執行。

1. `feature_studio_derived_target_table`
2. `explorer_hbase_sql_executes`

若對應入口或按鈕不存在，程式可能直接略過 `record()`。最終 `passed` 由 `not errors` 決定，未檢查必要案例集合是否完整。

**靜態反例**

若上述兩個入口消失，其餘 19 項均成功，且沒有其他例外，最終報告仍可能產生 `19/19 PASS`。

另第 355、586 行將 1px 溢出視為通過，與「零水平溢出」的檢查名稱有落差。

建議將必要入口存在性及必要案例集合納入最終判定，並統一零溢出的驗收標準。

本次既有報告確實為 21/21，截圖及數值亦為 0px，因此本項屬後續回歸判定可靠性問題。

---

## 七、Phase B 邊界

以下項目依 [tasks.md](./openspec/changes/configurable-multi-env-deployment/tasks.md#L3) 與 [DEPENDENCY_MATRIX.md](./deploy/DEPENDENCY_MATRIX.md#L38) 保持 Experimental，本輪不計為 Phase A 缺陷。

| 項目 | 狀態 |
|---|---|
| Docker DOCKER-USER／INPUT 四向連通實測 | Experimental |
| Linux systemd／nftables 實測 | Experimental |
| Kubernetes NetworkPolicy 實測 | Experimental |
| YARN Application 真實提交 | Experimental |
| Kubernetes Native 真實提交 | Experimental |
| 外部 KDC／Kerberos／SASL／SSL | Experimental |

`design.md` 第 27 行、V3 DDL 第 65 行、`BdpStorageCoordinateLockEntity.java` 第 23 行均已對齊 `VARCHAR(640)`。

---

## 八、最終放行決議

| 放行條件 | 結果 |
|---|---|
| OpenSpec strict | ✅ |
| Tasks 41/41、`all_done` | ✅ |
| 七份 delta specs 全量對照 | ✅ |
| Java 零 Failure／Error | ✅ |
| 正式 class 534/534 一致 | ✅ |
| 四處前端資產一致 | ✅ |
| 前端契約 14/14 | ✅ |
| 部署 15/15、HTTP 13/13、Worker 24/24 報告 | ✅ |
| MySQL 9.7.1 副本遷移及 Hibernate validate | ✅ |
| 真機 Flink 切版與 Doris 對數 | ✅ |
| Browser QA 21/21 及九張截圖 | ✅ |
| 遷移證據完整性閘門 | ❌ |
| Worker 唯一派發 ID 因果關聯 | ❌ |
| P0／P1 全數清零 | ❌ |

**唯讀遵循聲明：** 本輪未修改任何專案檔案、未寫入終審報告、未變更 OpenSpec 狀態、未讀取 `.env`，亦未重新執行會改寫業務資料或正式產物的 Maven build、Vite build、真機 E2E、資料庫演練及 Browser QA。

---

# 最終裁決：🔴 NEEDS FIX

**殘留 P0＝0、P1＝2、P2＝3。**

Wave 1～4 的核心實作、真機 MySQL 遷移成果及本輪部署隔離修復均可保留。Round 3 應優先完成 **P1-02 遷移證據閘門**與 **P1-03 Worker 唯一派發關聯**，再收斂三項 P2。

目前不核准 Phase A 正式交付，暫不建議 archive `configurable-multi-env-deployment`。