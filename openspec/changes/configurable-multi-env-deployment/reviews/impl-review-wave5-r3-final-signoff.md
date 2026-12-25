# 🔴 NEEDS FIX

**OpenSpec v2.6 `configurable-multi-env-deployment` — Round 3 最終唯讀終審**

**暫不核准 Phase A 正式交付。**

本輪已完成 Wave 1～5、41 項任務、7 份 delta specs、R2 五項殘留問題，以及最新真機驗收證據的交叉複審。

最新 MySQL 9.7.1 遷移、Hibernate validate、mTLS Worker 派發、Flink 重播、Doris 對數及 Browser QA 均有有效成功證據。然而，仍有三項可重現的驗收契約缺口，未達到本次要求的 100% 收斂標準。

## 一、最終殘留統計

| 嚴重度 | R2 殘留 | R3 殘留 | 裁決 |
|---|---:|---:|---|
| 🔴 P0 | 0 | **0** | 未確認新的 P0 |
| 🟠 P1 | 2 | **2** | 阻擋正式交付 |
| 🟡 P2 | 3 | **1** | 仍需修復 |
| **合計** | **5** | **3** | **NEEDS FIX** |

R2 五項問題中，**2 項完整結案、3 項部分收斂**。本輪沿用原問題編號及嚴重度，不重複計算同一問題下的多個反例。

---

## 二、R2 五項殘留問題收斂核驗表

| 編號 | 審查項目 | Round 3 核驗結果 | 裁決 |
|---|---|---|---|
| P1-02 | 遷移證據完整性與產物雜湊 | 三項 SHA-256 一致，主要欄位及既有反例通過。仍接受部分矛盾報告，且主庫存在少量多 JobID 群組時會略過報告驗證 | 🟠 部分收斂 |
| P1-03 | Worker 唯一派發 ID 與 executor | 正式控制面、派發回應、Proof、E2E 關聯已建立。Worker 接收端仍接受缺失及非規範 taskId | 🟠 部分收斂 |
| P2-01 | 唯讀驗收生命週期 | 同時強制整數 `status=1` 與 `lifecycleStage=ONLINE`，三種矛盾狀態反例均遭拒 | ✅ 結案 |
| P2-02 | CLI 錯誤輸出與診斷脫敏 | 一般舊參數及四類指定診斷均通過。部分具有選項外觀的合成輸入值仍被回顯 | 🟡 部分收斂 |
| P2-05 | Browser QA 21 項完整性與 0px | 必要案例集合、兩個原條件式案例、登入頁及六模組零溢出均已核實 | ✅ 結案 |

---

## 三、最新真機驗收與產物核驗

### 3.1 MySQL 9.7.1 遷移及 Hibernate validate

**本次實際演練證據通過。**

核對 [MySQL 遷移與 Hibernate 報告](./target/wave5-evidence/mysql97-v3-migration-and-hibernate-report.json)、[演練腳本](./scripts/verify_mysql97_v3_drill.py)及正式 Server JAR。

| 核驗項目 | 實際結果 |
|---|---|
| MySQL | 9.7.1 |
| 演練階段 | `complete` |
| 備份副本還原 | ✅ |
| Flyway Baseline 2、V3 | ✅ 均成功 |
| 遷移前後 ACK | **12 → 12** |
| 相異遠端 JobID | 2 |
| Legacy Attempt | 2 |
| 多 JobID 群組 | **6 → 6** |
| `ackIdentityPreserved` | `true` |
| `nullAttemptCount` | 0 |
| `unmappedAckCount` | 0 |
| Connector/J | 8.4.0 |
| Hibernate | 6.5.3.Final |
| `ddlAuto` | `validate` |
| Hibernate 初始化及應用啟動 | ✅ |
| 啟動錯誤 | 0 |
| Health | UP |
| Server Exit Code | 0 |
| 演練資料庫清理 | ✅ |

#### SHA-256 獨立重新計算

| 產物 | 實時計算 SHA-256 | 結果 |
|---|---|---|
| `bigdata_platform_pre_v3_wave5.sql` | `874889798667ba59cbd3ec892f738ba303289a81105349b5d8fdd3bd3538167b` | ✅ |
| `platform-server-1.0.0-SNAPSHOT.jar` | `6f127ae8d5f04111a0fee482041d89beec4b5aed0a4d3ff63f6253eaf22b5258` | ✅ |
| JAR 內嵌 V3 SQL | `450607cc94416be489e09d604d67924ded8284883eec4f1c9ca897f2f3509807` | ✅ |

另已確認原始碼目錄中的 V3 SQL 與 JAR 內嵌版本 SHA-256 完全一致。

**Stage 1 實際遷移成果維持簽認。**

### 3.2 WSL2 真機 E2E

已核對 [E2E TXT](./target/wave5-evidence/e2e-live-acceptance-report.txt) 及 [E2E JSON](./target/wave5-evidence/e2e-live-acceptance-report.json)。

- 執行時間為臺北時間 2026-12-25 08:44:02～08:45:09。
- 執行耗時 66.7609 秒。
- `ReturnCode=0`、`passed=true`。

| 步驟 | 實際驗收內容 | 結果 |
|---|---|---|
| Step 0A | Flyway V3、歷史 ACK、副本遷移報告 | ✅ |
| Step 0A | 拒絕明文、匿名 TLS，認證 mTLS UP | ✅ |
| Step 0B | Kafka、HBase、Flink、Doris | ✅ |
| Step 1 | CSRF、RBAC、Session 即時撤銷 | ✅ |
| Step 2 | 未驗證資產、跨環境碰撞、原子換鍵回滾 | ✅ 409 |
| Step 3 | 水位、權威表名、自訂腳本限制 | ✅ 400／403 |
| Step 4 | SESSION_REST 提交與重新部署 | ✅ Attempt 18 → 19 |
| Step 4 | mTLS Worker 派發關聯 | ✅ 本次證據成立 |
| Step 4 | 分流重播、全分區追平及 checkpoint | ✅ |
| Step 5 | Doris 零誤差及 Data Explorer | ✅ |
| 最終退出碼 | `0` | ✅ |

#### 本次 Worker 派發關聯

[E2E 報告第 33 行](./target/wave5-evidence/e2e-live-acceptance-report.txt#L33)已明確記錄以下資料。

| 欄位 | 實際值 |
|---|---|
| `taskId` | `bf-c2881df8-1017-4061-963e-ff63de559ec3` |
| `executor` | `ISOLATED_WORKER` |
| Worker 成功計數 | 1 → 2 |
| Feature | `user_currency_usd_withdraw_sum` |
| Version | 1 |
| T0 | `1798158868085` |
| `dryRun` | `false` |
| Template Digest | matched |
| Backfill | READY |

已逐段核對正式實作。

| 實作位置 | 核驗結果 |
|---|---|
| `BackfillExecutor.java:15–18` | ✅ 提供 `mode()` |
| `IsolatedWorkerBackfillExecutor.java:78–80` | ✅ 回傳 `ISOLATED_WORKER` |
| `FeatureOnboardingService.java:512–532` | ✅ 產生 UUID 並建立 `bf-<uuid>` |
| `OfflineBackfillDispatcher.java:80–96` | ✅ 帶入 ID 並核對 Worker 回應 |
| `BaselineEvidence.java:22–24、67–82` | ✅ Proof 包含 taskId、executorMode |
| `FeatureOnboardingService.java:541–554` | ✅ 核對結果並持久化 Proof |
| `FeatureOnboardingService.java:1265–1272` | ✅ 對外提供關聯欄位 |
| `FeatureMetaResponse.java:46–47、98–101` | ✅ DTO 欄位完整 |
| `worker_server.py:341–355、799–807` | ✅ 成功紀錄及回應包含 taskId |
| `e2e_live_acceptance.py:795–819` | ✅ 嚴格核對 ID、executor、版本、T0 及 digest |

**本次真機執行已建立有效的跨端派發關聯。** P1-03 剩餘問題位於 Worker 接收端的嚴格校驗，詳見第六節。

### 3.3 分流重播及獨立 Doris 對數

| 核驗項目 | 結果 |
|---|---|
| `T_cutover` | `1798158868085` |
| Partition 0 終端位點 | 5 |
| Partition 1 終端位點 | 2 |
| `postCatchupCheckpointId` | 1 |
| ONLINE 特徵 | 3/3 |
| LIFETIME 基線與增量 | ✅ |
| ROLLING STDDEV 重建 | ✅ |
| PERIOD_COMPARE | ✅ |

[主 E2E 第 946–960 行](./scripts/e2e_live_acceptance.py#L946)要求 `tolerance=0`、當前 Attempt、Checkpoint、樣本集合及逐筆 delta 全部符合。

[獨立唯讀驗收報告](./target/wave5-evidence/live-readonly-verify-report.txt)另確認以下結果。

| 特徵 | 樣本數 | Mismatches |
|---|---:|---:|
| `user_currency_usd_withdraw_sum` | 4 | 0 |
| `user_usd_withdraw_7d_stddev` | 2 | 0 |
| `user_channel_withdraw_dod` | 4 | 0 |
| **合計** | **10** | **0** |

四組件均為 UP，退出碼為 0。

[唯讀腳本第 95–103 行](./scripts/live_readonly_verify.py#L95)已強制要求：

- `status` 必須為整數且等於 1。
- `lifecycleStage` 必須等於 `ONLINE`。
- 預期特徵代碼不得缺失。
- 所有回傳特徵均須 ONLINE。
- 不得存在 FAILED 狀態。

本輪實際重跑 HTTP 契約測試，確認 `WARMING_UP`、`REPLAYING`、`PENDING_LOAD` 均遭拒絕。

**P2-01 正式結案。**

補充證據範圍：唯讀 TXT 僅列出 `online features=3/3`，未逐筆列印兩個生命週期欄位。其判定條件已由原始碼及合成測試交叉核實。

### 3.4 Browser QA 與九張截圖

已實際檢視 [Browser QA JSON](<artifact-dir>/browser_evidence/wave5/wave5_browser_qa_report.json) 及全部九張截圖。

| 核驗項目 | 結果 |
|---|---|
| 必要案例 | **21/21** |
| 必要案例名稱及順序 | 完全一致 |
| Errors | 空 |
| 臨時環境 ID | 21 |
| 臨時 Kafka 集群 ID | 44 |
| 環境切換中止舊請求 | 1 次 |
| 舊環境資料誤顯示 | 0 |
| 四種類型插件表單 | 4/4 |
| 三項特徵卡 ONLINE | 3/3 |
| Feature Studio 權威目標表 | ✅ |
| HBase SQL 執行 | ✅ |
| 手機底部導航 | 5 項 |
| 登入頁水平溢出 | 0px |
| 六個模組水平溢出 | 全部 0px |
| Console errors／Page exceptions | 0／0 |

#### 原始碼與反例核驗

| 檢查 | 位置 | 結果 |
|---|---|---|
| 21 項 `REQUIRED_CHECKS` | `ui_wave5_browser_qa.py:266–297` | ✅ |
| 登入頁 `<= 0` | 第 390–391 行 | ✅ |
| Studio 必要案例無條件判定 | 第 545–571 行 | ✅ |
| HBase SQL 必要案例無條件判定 | 第 581–594 行 | ✅ |
| 六模組 `<= 0` | 第 605–622 行 | ✅ |
| 最終完整性判定 | 第 653–661 行 | ✅ |

本輪另以記憶體資料逐一移除 21 個必要案例，**21/21 缺項情境均被拒絕**。

#### 截圖核驗

| 截圖 | 實際觀察 |
|---|---|
| 01 登入頁 | ✅ |
| 02 夜間雙 Kafka 集群 | ✅ |
| 03 日間雙 Kafka 集群 | ✅ |
| 04 動態插件表單 | ✅ |
| 05 管理審計面板 | ✅ 面板已顯示，資料仍在載入 |
| 06 三項 ONLINE 特徵 | ✅ 均顯示已上線及核對通過 |
| 07 HBase SQL | ✅ 三筆查詢結果 |
| 08 手機 Explorer | ✅ |
| 09 手機 Admin | ✅ |

七張桌面截圖為 `1440×900`，兩張手機截圖為 `780×1688`，符合 `390×844`、device scale factor 2 的設定。

**P2-05 正式結案。**

---

## 四、全庫最終一致性

### 4.1 Java Surefire XML

已重新解析全部 50 份 XML，並逐一比對 `testsuite` 統計與實際 `testcase`、`failure`、`error`、`skipped` 節點。

| 模組 | XML | Tests | Passed | Failure | Error | Skipped |
|---|---:|---:|---:|---:|---:|---:|
| platform-common | 6 | 21 | 21 | 0 | 0 | 0 |
| platform-cluster | 4 | 25 | 25 | 0 | 0 | 0 |
| platform-datasource | 1 | 9 | 9 | 0 | 0 | 0 |
| platform-job-ops | 5 | 52 | 52 | 0 | 0 | 0 |
| platform-feature-center | 8 | 80 | 80 | 0 | 0 | 0 |
| platform-data-explorer | 4 | 23 | 23 | 0 | 0 | 0 |
| platform-server | 13 | 57 | 56 | 0 | 0 | 1 |
| flink-dynamic-runtime | 9 | 108 | 108 | 0 | 0 | 0 |
| **合計** | **50** | **375** | **374** | **0** | **0** | **1** |

**實際執行通過率 374/374。**

相較 R2，新增一項 `StorageAndDispatcherTest` 派發關聯測試，已通過。

唯一跳過案例為 `ComputeJobAndComponentOpsLiveTest.launchesMultiSourceFlinkJobAgainstLiveFlinkRestApi`。

XML 堆疊仍指向 [ComputeJobAndComponentOpsLiveTest.java:109](./platform-server/src/test/java/com/bdp/server/ComputeJobAndComponentOpsLiveTest.java#L109) 的 callback 活體服務前置檢查。最新 E2E 已另外證明 SESSION_REST 成功提交，此案例仍如實計為 Skipped。

### 4.2 八模組正式 JAR

已重新逐位元組比對正式 JAR 與 `target/classes`。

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

| 附加核驗 | 結果 |
|---|---|
| Server JAR `BOOT-INF/classes` | 44/44 |
| Server `.jar.original` | 44/44 |
| Server 原始資源 | 10/10 |
| Server 內嵌平台 JAR | 6/6 |
| Server JAR CRC | 通過 |
| Flink 正式及 shaded JAR | 完全一致 |
| Flink 內嵌 Common classes | 62/62 |
| 專案 Class 缺失、差異、重複 | 0 |

### 4.3 前端四處正式資產

| 位置 | 資產數 | 結果 |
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

其他獨立核驗結果如下。

- ✅ 前端契約測試實際執行 **14/14**。
- ✅ TypeScript `--noEmit --incremental false`，exit 0。
- ✅ 繁中、簡中、英文、日文各 705 個翻譯鍵，集合一致。
- ✅ 正式 JS 指定無效 `/12` 透明度命中數為 0。
- ✅ 日／夜間模式截圖及正式資產一致。

前端測試首次以 `node --test` 啟動時受到子程序 `EPERM` 限制，已改以 Node 直接執行同一份測試檔，14 項均成功完成。

### 4.4 部署、HTTP Client 與 Python Worker

| 測試套件 | 最新既有報告 | 本輪獨立核驗 |
|---|---:|---|
| [部署產物](./target/wave5-evidence/deploy-verify-report.txt) | **15/15** | 12 項靜態測試及 Linux 生成設定 `--check` 通過 |
| [HTTP Client](./target/wave5-evidence/http-client-test-report.txt) | **15/15** | 14 項直接重跑，1 項使用純記憶體檔案替身通過 |
| [Python Worker](./offline-backfill-runner/target/python-test-report.txt) | **24/24** | JSON、TXT、AST 測試名稱完全一致，另核驗 Worker ID 判定 |
| **合計** | **54/54** | 既有報告零 Failure、Error、Skipped |

三套報告的測試名稱、執行數及起訖時間均已交叉核實。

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

完整對照之七份 delta specs 如下。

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

| Stage | Tasks | 勾選 | 終審裁決 | 核驗依據 |
|---|---|---:|---|---|
| 1 | 1.1～1.4 | 4/4 | ✅ 通過 | 前置檢查、SOP、V3、12 筆 ACK、Hibernate 實機演練及雜湊 |
| 2 | 2.1～2.6 | 6/6 | ✅ 通過 | Plugin SPI、Schema、實體座標鎖、漂移封鎖、Upgrade Runner |
| 3 | 3.1～3.5 | 5/5 | ✅ Phase A 通過 | Kafka PEM/JAAS、HBase UGI 排空、Doris Redirect |
| 4 | 4.1～4.6 | 6/6 | ⚠️ 核心實作維持簽認 | FeatureIsolation 56、MiniCluster 82、BackfillExecutor 8，Worker ID 接收契約仍保留 P1-03 |
| 5 | 5.1～5.4 | 4/4 | ✅ Phase A 通過 | JobOps 33、Submitters 13、SESSION_REST 真機提交 |
| 6 | 6.1～6.4 | 4/4 | ✅ 通過 | RBAC 16、啟動設定 17、ACK 聚合及鎖序 |
| 7 | 7.1～7.5 | 5/5 | ✅ 通過 | 前端契約 14、四語、TypeScript、四處正式資產 |
| 8 | 8.1～8.4 | 4/4 | ✅ Phase A 通過 | 外部化、Docker 白名單、雙鏈部署、部署測試 15/15 |
| 9 | 9.1～9.3 | 3/3 | ❌ 需修復 | 遷移證據閘門、Worker 接收契約及 CLI 錯誤輸出 |
| **合計** | **1.1～9.3** | **41/41** | **NEEDS FIX** | **Phase A 暫緩放行** |

### 前序已簽認核心退化檢查

| 核驗項目 | Round 3 |
|---|---|
| V1／V2 SQL 與 Flyway classpath 原始資源 | ✅ 一致 |
| `catchup_completed TINYINT(1)` | ✅ |
| `coordinate_key VARCHAR(640)` | ✅ Design、DDL、Entity 一致 |
| Kafka AdminClient `5000 / 10000` | ✅ |
| Job → Attempt → Feature 鎖序 | ✅ |
| LIFETIME `<= T_cutover` 忽略守衛 | ✅ |
| 視窗型重播、Lookback、`L_skew` | ✅ |
| 全分區追平及後續 Checkpoint | ✅ |
| 權威 `sinkDatasourceId` 路由 | ✅ |
| 舊版 ACK 隔離及平行度核對 | ✅ |
| Docker 建置清單及部署分期 | ✅ |
| 前端夜間模式 | ✅ |

在本輪可核驗的原始碼、測試及正式產物範圍內，**未確認上述前序核心實作發生退化**。

Stage 8.1 沿用前序正式執行範圍，排除明確標示 `ai-sandbox` 的 H2 fixture。

---

## 六、殘留問題與具體反例

### 🔴 P0 — 0 項

本輪未確認新的 P0。

### 🟠 P1-02 — 遷移證據仍存在不完整放行條件

**位置**

- [e2e_live_acceptance.py:181–248](./scripts/e2e_live_acceptance.py#L181)
- [e2e_live_acceptance.py:310–319](./scripts/e2e_live_acceptance.py#L310)
- [verify_mysql97_v3_drill.py:154–189](./scripts/verify_mysql97_v3_drill.py#L154)
- [test_bdp_http_client.py:189–253](./scripts/tests/test_bdp_http_client.py#L189)

#### 已完成修復

本輪直接呼叫正式 `verify_migration_report()`，以最新真機 JSON 作為基準，使用記憶體替身替換個別欄位。

| 合成情境 | 實際結果 |
|---|---|
| 最新完整真機報告 | ✅ 通過 |
| 僅保留原六個必要欄位 | ✅ 拒絕 |
| `phase=restore` | ✅ 拒絕 |
| `ackIdentityPreserved=false` | ✅ 拒絕 |
| `preDistinctJobIds=1` | ✅ 拒絕 |
| `legacyAttemptCount=1` | ✅ 拒絕 |
| `nullAttemptCount=1` | ✅ 拒絕 |
| `unmappedAckCount=1` | ✅ 拒絕 |
| Hibernate 未初始化或應用未啟動 | ✅ 拒絕 |
| `startupErrorCount=1` | ✅ 拒絕 |
| `databaseDropped=false` | ✅ 拒絕 |
| Flyway 歷史空集合 | ✅ 拒絕 |
| 備份 SHA-256 不一致 | ✅ 拒絕 |
| 正式 JAR SHA-256 不一致 | ✅ 拒絕 |
| 內嵌 V3 SHA-256 不一致 | ✅ 拒絕 |

上述修復均有效。

#### 殘留 A：主庫群組數大於 0 時略過副本報告

第 317–319 行只有在 `multi_groups == 0` 時呼叫 `verify_migration_report()`。

本輪以純記憶體資料執行正式 `Acceptance.migration()`，並將報告驗證替身設定為證據缺失時拒絕。

| 主庫多 JobID 群組 | 報告驗證呼叫次數 | 實際判定 |
|---:|---:|---|
| 0 | 1 | ✅ 拒絕缺失報告 |
| 1 | 0 | ❌ 通過 |
| 5 | 0 | ❌ 通過 |
| 6 | 0 | ⚠️ 未驗證交付產物雜湊 |

因此主庫即使只有一個多 JobID 群組，也無法保證完整驗收所需的六組、Hibernate 演練及三項交付產物雜湊均曾核對。

本次最新真機報告恰好為主庫 0 組，因此實際執行確實進入報告驗證分支，本次真機結果仍有效。

#### 殘留 B：矛盾的 Flyway 歷史及 ACK 統計仍被接受

第 221–226 行使用兩個獨立的 `any()` 尋找成功的 V2、V3 紀錄，未與演練產生端第 173 行的有序歷史條件一致。

以真機報告為基準，保留三項正確 SHA-256，實際得到以下結果。

| 合成情境 | 實際結果 | 預期 |
|---|---|---|
| Flyway 歷史順序為 V3 → V2 | **通過** | 拒絕 |
| 成功 V2、V3 後另有失敗 V3 | **通過** | 拒絕 |
| 12 筆 ACK 卻宣稱遷移前後各有 7 個多 JobID 群組 | **通過** | 拒絕 |
| MySQL 版本為不完整的 `9.7.` | **通過** | 拒絕 |

12 筆 ACK 最多只能形成六個各含至少兩筆不同 JobID 的群組，因此第三個情境存在可直接證明的統計矛盾。

另確認演練產生端要求 MySQL 9.7.1，消費端接受一般 MySQL 8／9 版本。若採用七份規格中的 MySQL 8／9 相容範圍，此差異本身不另計缺陷，但須明確區分通用相容性和指定 9.7.1 演練證據。

**結案要求**

1. 完整 Phase A 驗收必須涵蓋指定副本報告及三項產物雜湊核驗。
2. Flyway 歷史與演練產生端採一致的成功及順序條件。
3. ACK 統計須符合群組數與總筆數的基本關係。
4. 補充上述情境的契約測試。

**裁決：實際遷移成果通過，P1-02 保留。**

---

### 🟠 P1-03 — 正式派發因果關聯已建立，Worker 接收契約仍未完全收斂

**位置**

- [worker_server.py:549–564](./offline-backfill-runner/worker_server.py#L549)
- [worker_server.py:655–669](./offline-backfill-runner/worker_server.py#L655)
- [worker_server.py:799–807](./offline-backfill-runner/worker_server.py#L799)
- [test_worker_server.py:824–833](./offline-backfill-runner/test_worker_server.py#L824)
- [OfflineBackfillDispatcher.java:80–96](./platform-feature-center/src/main/java/com/bdp/feature/service/OfflineBackfillDispatcher.java#L80)
- [e2e_live_acceptance.py:795–819](./scripts/e2e_live_acceptance.py#L795)

#### 已完成修復

正式 Java 派發器會比對 Worker 回傳 taskId，E2E 亦已校驗正式 executor 及相同派發 ID。

本輪重跑既有關聯測試，結果如下。

| E2E 合成情境 | 判定 |
|---|---|
| Worker 回報 `task-unspecified` | ✅ 拒絕 |
| Worker 回報 `different-request` | ✅ 拒絕 |
| 控制面 executor 為 `LOCAL_DEV_SUBPROCESS` | ✅ 拒絕 |
| 控制面 taskId 為 `task-unspecified` | ✅ 拒絕 |
| 唯一 ID 相符且為 `ISOLATED_WORKER` | ✅ 通過 |

Java 新增的 `StorageAndDispatcherTest` 亦確認錯誤回應 ID 不得產生成功結果。

#### 殘留：Worker 接收端仍允許非正式派發 ID

`worker_server.py:551–564` 目前允許一般字串格式，並於缺少 taskId 時使用 `task-unspecified`。

本輪以純記憶體 Worker handler 與隔離執行器替身核對，未啟動 Worker、未執行回補程序。

| Worker 接收的 taskId | 實際結果 |
|---|---|
| 缺失 | ❌ 使用 `task-unspecified` 並進入執行器替身 |
| `task-unspecified` | ❌ 進入執行器替身 |
| `different-request` | ❌ 進入執行器替身 |
| 含空白及非法字元 | ✅ `INVALID_TASK_ID` |
| 正式 `bf-<uuid>` | ✅ 接受 |

現有 Worker 24/24 報告確實包含 `INVALID_TASK_ID` 校驗，但 [測試第 824–833 行](./offline-backfill-runner/test_worker_server.py#L824)僅覆蓋不合法字元情境。

目前控制面和 E2E 已足以拒絕不相符的完成紀錄，本次真機關聯證據亦有效。然而，本輪明確要求 Worker 接收端一併嚴格拒絕缺失及非正式 ID，因此不能宣告全鏈路 100% 收斂。

**結案要求**

- 正式 Worker 派發要求具備有效的 `bf-<uuid>`。
- 缺失、占位值及非正式格式應在進入執行器前拒絕。
- 保留控制面回應 ID、executor 及 E2E 完成紀錄的交叉核對。
- 補齊 Worker 接收端對應反例。

**裁決：本次真機派發關聯成立，P1-03 接收端契約保留。**

---

### 🟡 P2-02 — CLI 未知參數錯誤輸出仍有合成標記回顯

**位置**

- [bdp_http_client.py:15–29](./scripts/bdp_http_client.py#L15)
- [bdp_http_client.py:48–73](./scripts/bdp_http_client.py#L48)
- [test_bdp_http_client.py:158–187](./scripts/tests/test_bdp_http_client.py#L158)

#### 已完成修復

| 合成測試 | 結果 |
|---|---|
| `--password` 一般合成值 | ✅ 不回顯 |
| `--password=...` | ✅ 不回顯 |
| `-p` 一般合成值 | ✅ 不回顯 |
| `-p` 緊接合成值 | ✅ 不回顯 |
| 禁用 argparse 縮寫 | ✅ |
| 獨立 `Bearer` | ✅ 遮蔽 |
| `SESSION` | ✅ 遮蔽 |
| `JSESSIONID` | ✅ 遮蔽 |
| JSON `session` | ✅ 遮蔽 |

#### 殘留反例

`_install_safe_parser_error()` 第 54–59 行會將具有長選項外觀的輸入片段直接納入錯誤文字。

本輪使用完全合成的無敏感性標記，分別捕捉 stdout、stderr。

| 合成情境 | Exit | 標記是否回顯 |
|---|---:|---|
| `--password` 後接一般標記 | 2 | ✅ 否 |
| `-p` 後接一般標記 | 2 | ✅ 否 |
| `--password` 後接具有雙連字號前綴的標記 | 2 | ❌ 是 |
| `-p` 後接具有雙連字號前綴的標記 | 2 | ❌ 是 |

四項指定診斷脫敏已完整修復。CLI 錯誤處理仍依賴原始輸入的外觀，因此無法保證未知參數值絕不回顯。

**結案要求**

未知參數錯誤採固定診斷文字，或僅顯示由程式預先定義的選項名稱，並補充選項外觀合成標記的 stdout／stderr 回歸測試。

本項核驗全程未使用任何真實密碼或金鑰。

**裁決：診斷脫敏通過，CLI 不回顯契約仍保留 P2-02。**

---

## 七、Phase B／Experimental 邊界

依據 [tasks.md 第 3 行](./openspec/changes/configurable-multi-env-deployment/tasks.md#L3)及 [DEPENDENCY_MATRIX.md](./deploy/DEPENDENCY_MATRIX.md)，以下項目維持目標環境上線門檻，本輪未計入 Phase A 缺陷。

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
| 七份 delta specs 全量對照 | ✅ |
| Java 50 XML 零 Failure／Error | ✅ |
| 正式 Class 534/534 一致 | ✅ |
| 前端四處資產一致 | ✅ |
| 前端契約 14/14、TypeScript | ✅ |
| 部署 15/15、HTTP 15/15、Worker 24/24 | ✅ |
| MySQL 9.7.1 副本遷移及 Hibernate validate | ✅ |
| 三項產物 SHA-256 | ✅ |
| 本次真機 mTLS Worker 唯一派發關聯 | ✅ |
| Flink 切版、全分區追平及 Doris 對數 | ✅ |
| 唯讀驗收生命週期一致性 | ✅ |
| Browser QA 21/21、九張截圖、0px | ✅ |
| 遷移證據完整性閘門 | ❌ P1-02 |
| Worker 接收端正式 ID 嚴格校驗 | ❌ P1-03 |
| CLI 未知參數值絕不回顯 | ❌ P2-02 |
| P0／P1 全數清零 | ❌ |

**唯讀遵循聲明：** 本輪未修改任何專案檔案、未寫入終審報告、未變更 OpenSpec 狀態、未讀取 `.env`，亦未重新執行會改寫業務資料或建置產物的 Maven build、Vite build、真機 E2E、MySQL 演練及 Browser QA。真機成果依據最新留存報告、截圖、原始碼及獨立產物核驗簽認，未直接查詢線上資料庫中的 Proof 原始列。

---

# 最終裁決：🔴 NEEDS FIX

**殘留 P0＝0、P1＝2、P2＝1。**

Wave 1～5 的主要實作及本次真機驗收成果具有充分保留價值，R2 的 **P2-01、P2-05 正式結案**。

正式放行前仍須收斂 **P1-02、P1-03、P2-02**。目前暫不核准 Phase A 正式交付，亦不建議 archive `configurable-multi-env-deployment`。