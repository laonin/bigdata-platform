# 🔴 NEEDS FIX

**OpenSpec v2.6 `configurable-multi-env-deployment`｜Round 4 最終唯讀終審**

**暫不核准 Phase A 正式交付。**

R3 列出的具體反例均已修復，`P1-03`、`P2-02` 正式結案。惟 `P1-02` 經獨立複審，仍存在可重現的遷移證據統計矛盾及型別不一致問題，尚未達到要求的 100% 收斂標準。

最新真機驗收成果有效，Stages 1～8 核心實作及正式交付產物維持簽認。

## 一、最終殘留統計

| 嚴重度 | R3 殘留 | R4 殘留 | 裁決 |
|---|---:|---:|---|
| 🔴 P0 | 0 | **0** | 無新增 |
| 🟠 P1 | 2 | **1** | 阻擋交付 |
| 🟡 P2 | 1 | **0** | 全數結案 |
| **合計** | **3** | **1** | **NEEDS FIX** |

沿用 R3 問題編號，同一問題下的多個反例不重複計數。

---

## 二、R3 三項殘留問題收斂核驗表

| 編號 | 審查項目 | Round 4 核驗結果 | 裁決 |
|---|---|---|---|
| P1-02 | 遷移證據無條件驗證、有序歷史與統計一致性 | R3 原反例全部通過，三項 SHA-256 一致。仍接受不可能成立的 JobID 統計及非指定型別的 Flyway 版本 | 🟠 部分收斂 |
| P1-03 | Worker 正式派發 ID 與跨端關聯 | 接收端嚴格校驗、非法 ID 提前拒絕、控制面與 Worker 完成紀錄一致 | ✅ 正式結案 |
| P2-02 | CLI 未知參數固定診斷 | 七種合成輸入均不回顯，stdout 為空，stderr 固定一致 | ✅ 正式結案 |

### 2.1 P1-02 — 遷移證據閘門

核對 [e2e_live_acceptance.py](./scripts/e2e_live_acceptance.py#L181) 第 181～252、287～321 行，以及 [verify_mysql97_v3_drill.py](./scripts/verify_mysql97_v3_drill.py#L154) 第 154～189 行。

#### 無條件呼叫驗證

本輪使用純記憶體 MySQL 回應替身，直接執行正式 `Acceptance.migration()`，並記錄 `verify_migration_report()` 呼叫次數。

| 主庫多 JobID 群組 | 完整報告呼叫次數 | 缺失報告呼叫次數 | 缺失報告判定 |
|---:|---:|---:|---|
| 0 | 1 | 1 | ✅ 拒絕 |
| 1 | 1 | 1 | ✅ 拒絕 |
| 5 | 1 | 1 | ✅ 拒絕 |
| 6 | 1 | 1 | ✅ 拒絕 |

第 321 行已移除原有條件分支，四種情境均正確執行證據驗證。

#### 遷移報告反例驗證

以最新真機 JSON 為基準，僅在記憶體中替換指定欄位，保留正式交付產物及其實際雜湊。

| 合成情境 | 實際結果 |
|---|---|
| 最新完整真機報告 | ✅ 通過 |
| Flyway V3 → V2 倒序 | ✅ 拒絕 |
| 成功 V2、V3 後另有失敗 V3 | ✅ 拒絕 |
| Flyway `success=true` 取代整數 1 | ✅ 拒絕 |
| 12 筆 ACK 宣稱 7 組多 JobID | ✅ 拒絕 |
| MySQL `9.7.` | ✅ 拒絕 |
| MySQL `9.7.2` | ✅ 拒絕 |
| 備份 SHA-256 不一致 | ✅ 拒絕 |
| Server JAR SHA-256 不一致 | ✅ 拒絕 |
| 內嵌 V3 SQL SHA-256 不一致 | ✅ 拒絕 |
| 12 筆 ACK 宣稱 13 個相異 JobID、13 筆 Legacy Attempt | **❌ 通過** |
| Flyway `version` 使用 JSON 整數 2、3 | **❌ 通過** |

另外，`9.7.1-commercial` 仍可通過，與演練產生端允許版本後綴的處理一致。若交付要求為完整字串精確等於 `9.7.1`，仍須同步收緊。

**裁決：R3 原始反例全部收斂，P1-02 整體保留。**

### 2.2 P1-03 — Worker 正式派發 ID

[worker_server.py 第 549～564 行](./offline-backfill-runner/worker_server.py#L549) 已強制要求字串型別及完整小寫 UUID 格式。

本輪直接呼叫正式 Worker handler，使用記憶體替身監測 digest、腳本安全校驗及執行器呼叫，未啟動 Worker 或執行回補腳本。

| taskId 情境 | HTTP／結果 | Digest／腳本校驗／執行器呼叫 |
|---|---|---|
| 缺失 | 400 `INVALID_TASK_ID` | 0／0／0 |
| `null` | 400 `INVALID_TASK_ID` | 0／0／0 |
| 整數 | 400 `INVALID_TASK_ID` | 0／0／0 |
| `task-unspecified` | 400 `INVALID_TASK_ID` | 0／0／0 |
| `different-request` | 400 `INVALID_TASK_ID` | 0／0／0 |
| 全大寫 ID | 400 `INVALID_TASK_ID` | 0／0／0 |
| 小寫前綴、大寫 UUID | 400 `INVALID_TASK_ID` | 0／0／0 |
| 非法字元 | 400 `INVALID_TASK_ID` | 0／0／0 |
| 正式 `bf-<lowercase-uuid>` | ✅ 接受 | 1／1／1 |

#### 跨端派發關聯

| 實作位置 | 核驗結果 |
|---|---|
| `FeatureOnboardingService.java:512–532` | ✅ 產生 UUID 與正式 taskId |
| `OfflineBackfillDispatcher.java:80–96` | ✅ 派發並核對 Worker 回應 ID |
| `IsolatedWorkerBackfillExecutor.java:78–80` | ✅ `ISOLATED_WORKER` |
| `FeatureOnboardingService.java:541–554` | ✅ 驗證結果並持久化 Proof |
| `FeatureOnboardingService.java:1265–1272` | ✅ 對外提供 taskId、executor |
| `worker_server.py:341–355、421–431` | ✅ 成功派發紀錄與 `/healthz` |
| `worker_server.py:799–807` | ✅ 回應同一 taskId |
| `e2e_live_acceptance.py:800–821` | ✅ 核對 executor、ID、版本、T0、digest |
| `test_worker_server.py:828–845` | ✅ 補齊接收端回歸案例 |

最新 [E2E 報告第 33 行](./target/wave5-evidence/e2e-live-acceptance-report.txt#L33) 的實際紀錄如下。

| 欄位 | 實際值 |
|---|---|
| taskId | `bf-ce8f1d39-4517-46c0-8a0e-0efd8368a575` |
| executor | `ISOLATED_WORKER` |
| Worker 成功計數 | 0 → 1 |
| Feature | `user_currency_usd_withdraw_sum` |
| Version | 1 |
| T0 | `1798159980066` |
| dryRun | `false` |
| Template Digest | matched |
| Backfill | READY |

`executor` 由控制面 Proof 提供，Worker 回應與 `/healthz` 提供同一 taskId 及完成資訊，E2E 負責交叉核對。Worker 的兩份回應本身未各自提供獨立 executor 欄位。

**裁決：P1-03 正式結案。**

### 2.3 P2-02 — CLI 固定診斷

核對 [bdp_http_client.py 第 48～71 行](./scripts/bdp_http_client.py#L48) 及 [test_bdp_http_client.py 第 158～191 行](./scripts/tests/test_bdp_http_client.py#L158)。

本輪使用完全合成的測試標記，分別捕捉 stdout 與 stderr。

| 合成輸入 | Exit | 標記回顯 |
|---|---:|---|
| `--password`＋一般標記 | 2 | ✅ 無 |
| `-p`＋一般標記 | 2 | ✅ 無 |
| `--password`＋雙連字號標記 | 2 | ✅ 無 |
| `-p`＋雙連字號標記 | 2 | ✅ 無 |
| `--password=--SYNTHETIC-CLI-MARKER` | 2 | ✅ 無 |
| `-p` 緊接標記 | 2 | ✅ 無 |
| 其他未知長選項＋雙連字號標記 | 2 | ✅ 無 |

七種輸入的 stderr 完全一致，stdout 全部為空。既有 Bearer、SESSION、JSESSIONID、JSON session 等診斷脫敏測試亦通過。

**裁決：P2-02 正式結案。**

---

## 三、最新真機驗收證據

### 3.1 MySQL 9.7.1、Flyway V3 與 Hibernate

已核對 [最新遷移報告](./target/wave5-evidence/mysql97-v3-migration-and-hibernate-report.json)。

| 項目 | 實際結果 | 裁決 |
|---|---|---|
| MySQL | 9.7.1 | ✅ |
| 演練階段 | `complete` | ✅ |
| Flyway History | `[("2",1),("3",1)]` | ✅ |
| 遷移前後 ACK | 12 → 12 | ✅ |
| 相異 JobID | 2 | ✅ |
| Legacy Attempt | 2 | ✅ |
| 多 JobID 群組 | 6 → 6 | ✅ |
| ACK 身分保留 | true | ✅ |
| 空 Attempt／未映射 ACK | 0／0 | ✅ |
| Connector/J | 8.4.0 | ✅ |
| Hibernate | 6.5.3.Final | ✅ |
| `ddlAuto` | `validate` | ✅ |
| Hibernate 初始化及應用啟動 | 成功 | ✅ |
| Health／啟動錯誤 | UP／0 | ✅ |
| Server Exit Code | 0 | ✅ |
| 演練資料庫清理 | true | ✅ |

#### 三項 SHA-256 獨立重算

| 產物 | 實際 SHA-256 | 結果 |
|---|---|---|
| 備份 SQL | `874889798667ba59cbd3ec892f738ba303289a81105349b5d8fdd3bd3538167b` | ✅ |
| 正式 Server JAR | `6f127ae8d5f04111a0fee482041d89beec4b5aed0a4d3ff63f6253eaf22b5258` | ✅ |
| JAR 內嵌 V3 SQL | `450607cc94416be489e09d604d67924ded8284883eec4f1c9ca897f2f3509807` | ✅ |

全部與 R3 及最新演練報告一致。

**Stage 1 真機遷移成果維持簽認。**

### 3.2 WSL2 真機 E2E 與獨立唯讀驗收

[E2E TXT](./target/wave5-evidence/e2e-live-acceptance-report.txt) 與 [E2E JSON](./target/wave5-evidence/e2e-live-acceptance-report.json) 時間及退出狀態一致。

- 臺北時間 2026-12-25 09:02:33～09:03:37。
- 執行時間 63.7603 秒。
- `returnCode=0`、`passed=true`。

| 步驟 | 驗收成果 | 裁決 |
|---|---|---|
| Step 0A | V3、歷史 ACK、副本遷移報告 | ✅ |
| Step 0A | 明文及匿名 TLS 拒絕、認證 mTLS UP | ✅ |
| Step 0B | Kafka、HBase、Flink、Doris ACTIVE／UP | ✅ |
| Step 1 | CSRF、RBAC、Session 撤銷 | ✅ |
| Step 2 | 未驗證資產、跨環境碰撞、原子換鍵回滾 | ✅ 409 |
| Step 3 | 權威表名及自訂腳本限制 | ✅ 400／403 |
| Step 4 | SESSION_REST 提交及重新部署 | ✅ Attempt 20 → 21 |
| Step 4 | mTLS Worker 派發關聯 | ✅ |
| Step 4 | 分流重播、全分區追平及 Checkpoint | ✅ |
| Step 5 | Doris 對數及 Data Explorer | ✅ |

重播終端位點分別為 `5`、`2`，`postCatchupCheckpointId=1`，三項特徵全部 ONLINE。

[獨立唯讀驗收報告](./target/wave5-evidence/live-readonly-verify-report.txt) 亦得到相同對數結果。

| 特徵 | Samples | Mismatches |
|---|---:|---:|
| `user_currency_usd_withdraw_sum` | 4 | 0 |
| `user_usd_withdraw_7d_stddev` | 2 | 0 |
| `user_channel_withdraw_dod` | 4 | 0 |
| **合計** | **10** | **0** |

R3 已結案的生命週期條件仍維持 `status` 為整數 1 且 `lifecycleStage=ONLINE`。

**P2-01 維持結案。**

### 3.3 Browser QA 與九張實機截圖

已讀取 [Browser QA JSON](<artifact-dir>/browser_evidence/wave5/wave5_browser_qa_report.json)，並逐張檢視全部九張實機截圖。

| 核驗項目 | 實際結果 |
|---|---|
| 必要案例 | **21/21** |
| 案例名稱及順序 | 完全一致 |
| Errors | 0 |
| 逐一移除必要案例的記憶體測試 | 21/21 正確拒絕 |
| 臨時環境／Kafka 集群 ID | 23／48 |
| 環境切換中止舊請求 | 1 |
| 舊環境資料誤顯示 | 0 |
| 動態插件表單 | 4/4 |
| ONLINE 特徵卡 | 3/3 |
| 手機底部導航 | 5 項 |
| 登入頁水平溢出 | 0px |
| 六模組水平溢出 | 全部 0px |
| Console errors／Page exceptions | 0／0 |

| 截圖 | 實際觀察 | 結果 |
|---|---|---|
| 01 | 登入頁 | ✅ |
| 02 | 夜間雙 Kafka 集群 | ✅ |
| 03 | 日間雙 Kafka 集群 | ✅ |
| 04 | 動態插件 Schema 表單 | ✅ |
| 05 | 審計面板及已載入的實際紀錄 | ✅ |
| 06 | 三項 ONLINE 特徵及核對通過 | ✅ |
| 07 | HBase SQL 三筆查詢結果 | ✅ |
| 08 | 手機 Explorer | ✅ |
| 09 | 手機 Admin | ✅ |

七張桌面截圖均為 `1440×900`，兩張手機截圖均為 `780×1688`。

**P2-05 維持結案。**

---

## 四、全庫最終一致性核驗

### 4.1 Java Surefire XML 與正式 JAR

本輪重新解析全部 50 份 XML，逐一核對實際 testcase、failure、error、skipped 節點，並逐位元組比對正式 JAR 與 `target/classes`。

| 模組 | XML | Tests | Passed | Skipped | Class 一致數 |
|---|---:|---:|---:|---:|---:|
| platform-common | 6 | 21 | 21 | 0 | 62/62 |
| platform-cluster | 4 | 25 | 25 | 0 | 63/63 |
| platform-datasource | 1 | 9 | 9 | 0 | 16/16 |
| platform-job-ops | 5 | 52 | 52 | 0 | 53/53 |
| platform-feature-center | 8 | 80 | 80 | 0 | 121/121 |
| platform-data-explorer | 4 | 23 | 23 | 0 | 72/72 |
| platform-server | 13 | 57 | 56 | 1 | 34/34 |
| flink-dynamic-runtime | 9 | 108 | 108 | 0 | 113/113 |
| **合計** | **50** | **375** | **374** | **1** | **534/534** |

- **Failures＝0、Errors＝0。**
- 實際執行通過率 **374/374**。
- 唯一跳過案例仍為 `ComputeJobAndComponentOpsLiveTest.launchesMultiSourceFlinkJobAgainstLiveFlinkRestApi`。
- 跳過位置仍為 [ComputeJobAndComponentOpsLiveTest.java:109](./platform-server/src/test/java/com/bdp/server/ComputeJobAndComponentOpsLiveTest.java#L109) 的 callback 前置檢查。

最新 SESSION_REST 真機 E2E 提供額外成功證據，該 Surefire 案例仍如實計為 Skipped。

#### 正式封裝附加核驗

| 核驗項目 | 結果 |
|---|---|
| Server JAR `BOOT-INF/classes` | ✅ 44/44 |
| Server `.jar.original` | ✅ 44/44 |
| Server 原始資源 | ✅ 10/10 |
| Server 內嵌平台 JAR | ✅ 6/6 |
| Server JAR CRC | ✅ |
| Flink 正式與 shaded JAR | ✅ 完全一致 |
| Flink 內嵌 Common classes | ✅ 62/62 |
| V1／V2 SQL 與 classpath 資源 | ✅ |
| Class 缺失、差異、重複 | ✅ 0 |

### 4.2 前端四處正式資產

| 位置 | 數量 | 結果 |
|---|---:|---|
| `platform-ui/dist` | 3 | 基準 |
| `platform-server/src/main/resources/static` | 3 | ✅ 3/3 |
| `platform-server/target/classes/static` | 3 | ✅ 3/3 |
| Server JAR `BOOT-INF/classes/static` | 3 | ✅ 3/3 |

| 正式資產 | Bytes |
|---|---:|
| `index.html` | 1,589 |
| `assets/index-Dofnmg78.css` | 76,549 |
| `assets/index-r5HNMNg8.js` | 712,895 |

本輪獨立實際執行結果如下。

- ✅ 前端契約測試 **14/14**。
- ✅ TypeScript `--noEmit --incremental false`，exit 0。
- ✅ 繁中、簡中、英文、日文各 **705** 個翻譯鍵，集合一致。
- ✅ 四處資產檔名集合及內容逐位元組一致。

### 4.3 Python 與部署測試

| 套件 | 最新報告 | 本輪核驗 |
|---|---:|---|
| [部署驗證](./target/wave5-evidence/deploy-verify-report.txt) | 15/15 | JSON、TXT、測試名稱一致，另重跑 12 項靜態測試 |
| [HTTP Client](./target/wave5-evidence/http-client-test-report.txt) | 15/15 | JSON、TXT、測試名稱一致，另重跑指定契約及記憶體反例 |
| [Python Worker](./offline-backfill-runner/target/python-test-report.txt) | 24/24 | JSON、TXT、測試名稱一致，另獨立核驗接收端 |
| **合計** | **54/54** | **既有報告零失敗、錯誤、跳過** |

三套報告的測試方法名稱、執行數及起訖時間均已交叉核實。

### 4.4 OpenSpec 一致性

本輪實際執行 OpenSpec CLI。

| 項目 | 結果 |
|---|---|
| `openspec validate configurable-multi-env-deployment --strict` | ✅ Valid |
| completedTasks | 41 |
| totalTasks | 41 |
| remaining | 0 |
| state | `all_done` |
| `tasks.md` 勾選 | 41/41 |
| Delta specs | 7/7 |
| Requirements | 28 |
| Scenarios | 28 |

已完整對照 [proposal.md](./openspec/changes/configurable-multi-env-deployment/proposal.md)、[design.md](./openspec/changes/configurable-multi-env-deployment/design.md)、[tasks.md](./openspec/changes/configurable-multi-env-deployment/tasks.md) 及七份 delta specs。

| Capability | Requirements | Scenarios |
|---|---:|---:|
| cluster-aware-modules | 5 | 5 |
| component-plugin-extensibility | 3 | 3 |
| deployment-packaging | 4 | 4 |
| environment-cluster-registry | 5 | 5 |
| flink-multi-mode-submission | 3 | 3 |
| platform-auth-rbac | 4 | 4 |
| secure-cluster-connectivity | 4 | 4 |
| **合計** | **28** | **28** |

---

## 五、Stages 1～9 最終簽核表

| Stage | Tasks | 勾選 | R4 裁決 | 核驗依據 |
|---|---|---:|---|---|
| 1 | 1.1～1.4 | 4/4 | ✅ 通過 | 前置檢查、SOP、V3、ACK 無損遷移、Hibernate 真機演練 |
| 2 | 2.1～2.6 | 6/6 | ✅ 通過 | Plugin SPI、Schema、實體座標鎖、原子換鎖、Upgrade Runner |
| 3 | 3.1～3.5 | 5/5 | ✅ Phase A 通過 | Kafka PEM/JAAS、HBase UGI 排空、Doris Redirect |
| 4 | 4.1～4.6 | 6/6 | ✅ 通過 | FeatureIsolation、MiniCluster、分流重播、Worker 接收契約 |
| 5 | 5.1～5.4 | 4/4 | ✅ Phase A 通過 | Attempt 獨立交易、防雙寫、SESSION_REST 真機提交 |
| 6 | 6.1～6.4 | 4/4 | ✅ 通過 | RBAC、CSRF、即時撤銷、ACK 鎖序與聚合 |
| 7 | 7.1～7.5 | 5/5 | ✅ 通過 | 前端 14/14、四語、TypeScript、正式資產與 Browser QA |
| 8 | 8.1～8.4 | 4/4 | ✅ Phase A 通過 | 外部化配置、三種部署靜態驗證、15/15 報告 |
| 9 | 9.1～9.3 | 3/3 | ❌ 需修復 | 真機驗收成功，遷移證據一致性仍保留 P1-02 |
| **合計** | **1.1～9.3** | **41/41** | **NEEDS FIX** | **Phase A 暫緩交付** |

### 前序核心實作退化檢查

| 關鍵契約 | R4 |
|---|---|
| `catchup_completed TINYINT(1)` | ✅ |
| `coordinate_key VARCHAR(640)` | ✅ |
| 六張業務表 `environment_id NOT NULL` | ✅ |
| Kafka AdminClient `5000 / 10000` | ✅ |
| Job → Attempt → Feature 鎖序 | ✅ |
| LIFETIME `<= T_cutover` 忽略守衛 | ✅ |
| 視窗重建、Lookback、`L_skew` | ✅ |
| 全分區追平及後續 Checkpoint | ✅ |
| 權威 `sinkDatasourceId` 路由 | ✅ |
| 舊版 ACK 隔離及平行度核對 | ✅ |
| Spring Security SPA CSRF | ✅ |
| Worker 正式派發 ID | ✅ |
| Docker 建置清單及部署分期 | ✅ |
| 日／夜間模式與手機版 | ✅ |

Java 原始碼目錄最新修改時間為 08:36:22，前端原始碼及測試最新修改時間為 07:11:32，均早於 R3 報告。正式 Server JAR 雜湊與 R3 完全相同。

在可核驗的原始碼、時間戳、測試紀錄及正式產物範圍內，**未確認 Stages 1～8 核心實作發生退化**。工作目錄未提供可直接比對的 Git 歷史，因此無法額外以 R3 commit diff 證明所有原始檔完全未變更。

Stage 8.1 沿用前序簽認範圍，排除明確標示 `@Profile("ai-sandbox")` 的 H2 fixture。

---

## 六、殘留問題與具體反例

### 🔴 P0 — 0 項

本輪未確認新增 P0。

### 🟠 P1-02 — 遷移證據仍接受統計矛盾及非指定型別

**位置**

- [scripts/e2e_live_acceptance.py:212–229](./scripts/e2e_live_acceptance.py#L212)
- [scripts/verify_mysql97_v3_drill.py:23–28](./scripts/verify_mysql97_v3_drill.py#L23)
- [scripts/verify_mysql97_v3_drill.py:162–173](./scripts/verify_mysql97_v3_drill.py#L162)
- [scripts/tests/test_bdp_http_client.py:233–264](./scripts/tests/test_bdp_http_client.py#L233)

#### 殘留 A：相異 JobID 數量可以超過 ACK 總筆數

演練產生端第 162～166 行使用同一張 `bdp_feature_load_ack` 表計算 ACK 筆數及相異 JobID 數量，且指定演練副本要求 `(12, 2, 6)`。

消費端第 212～219 行目前要求：

- `preAckCount >= 12`
- `preDistinctJobIds >= 2`
- `legacyAttemptCount == preDistinctJobIds`
- `2 * multiJobIdSubtaskGroups <= preAckCount`

仍缺少相異 JobID 數量與 ACK 總筆數之間的上限關係。

本輪使用最新真機報告，僅修改以下兩個欄位。

| 欄位 | 真機值 | 合成值 |
|---|---:|---:|
| `preAckCount` | 12 | 12 |
| `postAckCount` | 12 | 12 |
| `preDistinctJobIds` | 2 | **13** |
| `legacyAttemptCount` | 2 | **13** |
| `multiJobIdSubtaskGroups` | 6 | 6 |
| `postMultiJobIdSubtaskGroups` | 6 | 6 |
| 三項 SHA-256 | 正確 | 保持正確 |

**實際結果：正式 `verify_migration_report()` 通過。**

**預期結果：拒絕。**

12 筆 ACK 最多只能包含 12 個相異 JobID。這個矛盾可直接由演練產生端的 SQL 統計定義證明。

本輪另確認單獨修改 `preDistinctJobIds=13` 會被拒絕，同時將 `legacyAttemptCount` 修改為 13 才會通過。

#### 殘留 B：Flyway 版本欄位未嚴格遵循指定型別

第 229 行使用：

```python
[(str(r.get("version")), r["success"]) for r in flyway]
```

由於先執行 `str()`，JSON 整數會被正規化為字串。

| Flyway 歷史 | 實際判定 | 指定契約 |
|---|---|---|
| `[("2", 1), ("3", 1)]` | 通過 | 通過 |
| `[("3", 1), ("2", 1)]` | 拒絕 | 拒絕 |
| `[("2", 1), ("3", 1), ("3", 0)]` | 拒絕 | 拒絕 |
| `[(2, 1), (3, 1)]` | **通過** | 嚴格型別下應拒絕 |

本輪保留原始 checksum 及其餘全部真機報告欄位，僅替換 `version` 的 JSON 型別，已獨立重現。

此項與本次明確指定的有序字串二元組契約仍有差異。

#### P1-02 最終結案條件

1. 強制 `preDistinctJobIds <= preAckCount`。
2. 指定固定備份副本的驗收統計應與產生端 `(12, 2, 6)` 一致。
3. Flyway `version` 應符合指定字串型別，不接受隱式型別轉換。
4. 補充上述兩組記憶體反例的正式回歸測試。

**嚴重度維持 P1，統一計為一項殘留。** 最新真機遷移報告本身符合正確統計，問題集中於驗收證據的判定能力。

### 🟡 P2 — 0 項

R3 最後保留的 CLI 固定診斷問題已正式結案。

---

## 七、Phase B／Experimental 邊界

依據 [tasks.md 第 3 行](./openspec/changes/configurable-multi-env-deployment/tasks.md#L3) 及 [DEPENDENCY_MATRIX.md](./deploy/DEPENDENCY_MATRIX.md)，下列項目維持目標環境上線門檻，不計入本次 Phase A 殘留。

| 項目 | 狀態 |
|---|---|
| Docker DOCKER-USER／INPUT 四向連通實測 | Experimental |
| Linux systemd／nftables 實測 | Experimental |
| Kubernetes NetworkPolicy 實測 | Experimental |
| YARN Application 真實提交 | Experimental |
| Kubernetes Native 真實提交 | Experimental |
| 外部 KDC／Kerberos／SASL／SSL | Experimental |

---

## 八、最終放行決議

| 放行條件 | 結果 |
|---|---|
| OpenSpec `validate --strict` | ✅ |
| Tasks 41/41、`all_done` | ✅ |
| 七份 delta specs、28 項 Requirement 與 Scenario | ✅ |
| Java 50 XML 零 Failure／Error | ✅ |
| 正式 Class 534/534 | ✅ |
| 前端四處資產一致 | ✅ |
| 前端契約 14/14、TypeScript | ✅ |
| 部署 15/15、HTTP 15/15、Worker 24/24 | ✅ |
| MySQL 9.7.1 副本遷移及 Hibernate validate | ✅ |
| 三項產物 SHA-256 | ✅ |
| mTLS Worker 正式 ID 接收與關聯 | ✅ |
| Flink 分流重播、追平與 Doris 零誤差 | ✅ |
| Browser QA 21/21、九張截圖、0px | ✅ |
| CLI 未知參數固定診斷 | ✅ |
| 遷移報告無條件呼叫 | ✅ |
| 遷移報告完整統計及嚴格型別一致性 | ❌ P1-02 |
| P0／P1 全數清零 | ❌ |

**唯讀遵循聲明**

本輪未修改任何專案檔案、未寫入終審報告、未變更 OpenSpec 狀態、未讀取 `.env`，亦未執行 Maven build、Vite build、真機 E2E、資料庫演練或會改寫驗收產物的 Browser QA。

真機結果依最新留存證據及九張截圖簽認；獨立核驗包含正式產物比對、SHA-256 重算、XML 解析、前端測試、TypeScript 檢查、部署靜態測試及純記憶體契約驗證。

---

# 最終裁決：🔴 NEEDS FIX

**殘留 P0＝0、P1＝1、P2＝0。**

- **Stages 1～8：維持 Phase A 簽認。**
- **P1-03、P2-02：正式結案。**
- **P1-02：原始反例已修復，統計一致性與嚴格型別仍待收斂。**

待 P1-02 完成最後修復及回歸核驗後，即可再行評估 Phase A 正式放行。目前暫緩交付及 archive。