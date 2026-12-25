# 🟢 APPROVED FOR PHASE A DELIVERY

**OpenSpec v2.6 `configurable-multi-env-deployment`｜Round 5 最終唯讀終審**

**正式核准 Phase A 交付。**

經獨立複審，R4 唯一殘留項 `P1-02` 的四項結案條件均已滿足，統計一致性與 Flyway 嚴格型別問題正式清零。Stages 1～9 共 41 項任務全部通過 Phase A 簽核，未發現既有結案項目退化。

## 一、最終殘留統計

| 嚴重度 | R4 殘留 | R5 殘留 | 裁決 |
|---|---:|---:|---|
| 🔴 P0 | 0 | **0** | 無新增 |
| 🟠 P1 | 1 | **0** | P1-02 正式結案 |
| 🟡 P2 | 0 | **0** | 維持清零 |
| **合計** | **1** | **0** | **APPROVED** |

**審查日期**　2026-12-25（臺北時間）  
**審查範圍**　Wave 1～Wave 5、Tasks 1.1～9.3  
**審查模式**　純唯讀、獨立產物比對、記憶體反例驗證、既有真機證據交叉核驗。

---

## 二、P1-02 最終結案核驗

依據 [R4 終審報告第 469 行](./openspec/changes/configurable-multi-env-deployment/reviews/impl-review-wave5-r4-final-signoff.md#L469) 列出的四項結案條件逐一複審。

### 2.1 四項條件收斂核驗表

| 編號 | 結案條件 | R5 獨立核驗 | 裁決 |
|---|---|---|---|
| A | `2 <= preDistinctJobIds <= preAckCount` | 第 228 行實作完整上下限，13／13 反例遭拒 | ✅ 通過 |
| B | 固定備份六欄統計完全一致 | 第 232～239 行強制 `(12,12,2,2,6,6)` | ✅ 通過 |
| C | Flyway 嚴格型別及有序歷史 | 第 244～259 行逐筆檢查型別，無 `str()` 隱式轉換 | ✅ 通過 |
| D | 正式回歸測試涵蓋並實測通過 | 第 193～311 行涵蓋原始反例，正式測試獨立重跑 15/15 | ✅ 通過 |
| **合計** | **4 項** | **4/4** | **✅ 正式結案** |

### 2.2 統計一致性核驗

核對以下正式程式碼。

- [scripts/e2e_live_acceptance.py:222–243](./scripts/e2e_live_acceptance.py#L222)
- [scripts/verify_mysql97_v3_drill.py:162–189](./scripts/verify_mysql97_v3_drill.py#L162)
- [scripts/tests/test_bdp_http_client.py:273–283](./scripts/tests/test_bdp_http_client.py#L273)

目前消費端已明確強制：

```python
and 2 <= report["preDistinctJobIds"] <= report["preAckCount"]
and report["legacyAttemptCount"] == report["preDistinctJobIds"]
and 2 * report["multiJobIdSubtaskGroups"] <= report["preAckCount"]
and 2 * report["postMultiJobIdSubtaskGroups"] <= report["postAckCount"]
and (
    report["preAckCount"],
    report["postAckCount"],
    report["preDistinctJobIds"],
    report["legacyAttemptCount"],
    report["multiJobIdSubtaskGroups"],
    report["postMultiJobIdSubtaskGroups"],
) == (12, 12, 2, 2, 6, 6)
```

| 統計欄位 | 產生端預期 | 最新真機值 | 消費端強制值 |
|---|---:|---:|---:|
| `preAckCount` | 12 | 12 | 12 |
| `postAckCount` | 12 | 12 | 12 |
| `preDistinctJobIds` | 2 | 2 | 2 |
| `legacyAttemptCount` | 2 | 2 | 2 |
| `multiJobIdSubtaskGroups` | 6 | 6 | 6 |
| `postMultiJobIdSubtaskGroups` | 6 | 6 | 6 |

六項統計均先經過嚴格整數型別檢查，再進行數值及相互關係驗證。

**產生端、消費端、最新真機報告三者完全一致。**

### 2.3 Flyway 嚴格型別核驗

核對 [scripts/e2e_live_acceptance.py:244–259](./scripts/e2e_live_acceptance.py#L244)。

正式實作已包含：

```python
and type(r.get("version")) is str
and type(r.get("success")) is int
and type(r.get("checksum")) is str
```

以及：

```python
and [(r["version"], r["success"]) for r in flyway] == [
    ("2", 1), ("3", 1)
]
```

同時強制歷史長度為 2、V2 checksum 為 `"NULL"`、V3 checksum 為整數格式字串。

| 合成情境 | R4 | R5 |
|---|---|---|
| 正確 `[("2",1),("3",1)]` | 通過 | ✅ 通過 |
| JSON 整數 `version=2,3` | 錯誤接受 | ✅ 拒絕 |
| 單筆整數 version | — | ✅ 拒絕 |
| `success=true` | 拒絕 | ✅ 拒絕 |
| `success=1.0` | — | ✅ 拒絕 |
| `success="1"` | — | ✅ 拒絕 |
| checksum 非字串 | — | ✅ 拒絕 |
| V3、V2 倒序 | 拒絕 | ✅ 拒絕 |
| 額外失敗 V3 | 拒絕 | ✅ 拒絕 |
| 缺少必要欄位 | — | ✅ 拒絕 |

**R4 殘留的隱式型別轉換已完全移除。**

### 2.4 獨立記憶體反例實測

本輪以最新真機 JSON 為基準，直接呼叫正式 `verify_migration_report()`，僅在記憶體中替換指定欄位。正式備份、JAR、V3 SQL 及磁碟上的驗收報告均保持不變。

| 測試類別 | 反例數 | 正確拒絕 | 誤接受 |
|---|---:|---:|---:|
| 六項統計單欄異常及型別變造 | 48 | 48 | 0 |
| 關聯統計成對變造 | 8 | 8 | 0 |
| Flyway 逐筆欄位型別及缺失 | 45 | 45 | 0 |
| Flyway 順序、筆數與混合型別 | 6 | 6 | 0 |
| 三項 SHA-256 不一致 | 3 | 3 | 0 |
| MySQL 版本異常 | 2 | 2 | 0 |
| **合計** | **112** | **112** | **0** |

其中重點反例如下。

| 合成條件 | 實測結果 |
|---|---|
| `preDistinctJobIds=13, legacyAttemptCount=13` | ✅ 拒絕 |
| `preDistinctJobIds=3, legacyAttemptCount=3` | ✅ 拒絕 |
| `preDistinctJobIds=12, legacyAttemptCount=12` | ✅ 拒絕 |
| 遷移前後 ACK 同時改為 14 | ✅ 拒絕 |
| 遷移前後群組同時改為 5 | ✅ 拒絕 |
| 遷移前後群組同時改為 7 | ✅ 拒絕 |
| `version` 同時改為 JSON 整數 2、3 | ✅ 拒絕 |
| `success` 同時改為 JSON 布林 true | ✅ 拒絕 |
| 最新完整真機報告 | ✅ 通過 |

### 2.5 無條件驗證呼叫

核對 [scripts/e2e_live_acceptance.py:312–347](./scripts/e2e_live_acceptance.py#L312)。

本輪以記憶體 MySQL 回應替身，直接執行正式 `Acceptance.migration()`，監測正式驗證函式的呼叫次數。

| 主庫多 JobID 群組 | 完整報告 | 缺失報告 | 每次驗證呼叫 |
|---:|---|---|---:|
| 0 | ✅ 通過 | ✅ 拒絕 | 1 |
| 1 | ✅ 通過 | ✅ 拒絕 | 1 |
| 5 | ✅ 通過 | ✅ 拒絕 | 1 |
| 6 | ✅ 通過 | ✅ 拒絕 | 1 |

全部八種情境均符合契約。

### 2.6 正式回歸測試

[scripts/tests/test_bdp_http_client.py:193–311](./scripts/tests/test_bdp_http_client.py#L193) 已涵蓋 R4 指定反例。

- 第 265～268 行涵蓋整數版本及布林成功狀態。
- 第 273～281 行涵蓋 13／13、3／3 及七組多 JobID 反例。
- 第 282～283 行確認完整合法報告可通過。
- 第 285～311 行涵蓋四種主庫群組數與缺失報告。

本輪以記憶體檔案替代測試暫存目錄，獨立執行全部正式 HTTP Client 測試。

```text
Ran 15 tests
OK
```

與[最新正式測試報告](./target/wave5-evidence/http-client-test-report.txt)一致。

**P1-02 最終裁決：✅ 四項條件全部滿足，正式結案。**

---

## 三、前序已結案項目退化複審

| 編號 | 審查項目 | R5 核驗結果 | 裁決 |
|---|---|---|---|
| P1-01 | Browser QA 資源保護及清理 | 隨機名稱、碰撞停止、所有權確認、刪除後反查及清理錯誤處理維持 | ✅ |
| P1-02 | 遷移證據完整性 | 四項條件通過，112 組反例零誤接受 | ✅ |
| P1-03 | mTLS Worker 派發關聯 | 正式 UUID、executor、版本、T0、digest 跨端關聯一致 | ✅ |
| P1-04 | Docker 建置隔離 | `.dockerignore` 預設排除與明確建置清單維持 | ✅ |
| P1-05 | Worker 防火牆更新 | 預檢、雙鏈、終端 DROP、驗證及失敗回滾維持 | ✅ |
| P2-01 | 唯讀對數完整性 | 嚴格整數 `status=1` 與 `ONLINE` 同時成立 | ✅ |
| P2-02 | CLI 固定診斷 | 七組合成參數均無回顯 | ✅ |
| P2-03 | 逐卡 ONLINE 與 401 過濾 | 三卡逐一核對、首次未認證請求限定維持 | ✅ |
| P2-04 | Experimental 分期與座標長度 | Design、DDL、Entity 的 640 長度一致 | ✅ |
| P2-05 | Browser QA 完整性 | 必要案例 21/21，逐一移除均正確拒絕 | ✅ |

### 3.1 P1-03 Worker 正式派發 ID

核對：

- [worker_server.py:549–564](./offline-backfill-runner/worker_server.py#L549)
- [worker_server.py:799–807](./offline-backfill-runner/worker_server.py#L799)
- [e2e_live_acceptance.py:823–847](./scripts/e2e_live_acceptance.py#L823)
- [test_worker_server.py:828–845](./offline-backfill-runner/test_worker_server.py#L828)

正式 Worker handler 的八組非法 ID 記憶體測試全部回傳 HTTP 400 `INVALID_TASK_ID`，且均在 digest 與腳本校驗前拒絕。合法小寫 UUID 正常進入後續驗證階段。

[最新 E2E 報告第 33 行](./target/wave5-evidence/e2e-live-acceptance-report.txt#L33) 記錄如下。

| 欄位 | 實際值 |
|---|---|
| Task ID | `bf-8c72da57-f47e-43ef-88e6-d503d4375601` |
| Executor | `ISOLATED_WORKER` |
| Worker 成功計數 | 1 → 2 |
| Feature Version | 1 |
| T0 | `1798160674470` |
| dryRun | false |
| Template Digest | matched |
| Backfill | READY |

**維持正式結案。**

### 3.2 P2-02 CLI 固定診斷

核對 [bdp_http_client.py:48–71](./scripts/bdp_http_client.py#L48)。

本輪重新測試七組完全合成的未知參數及標記。

| 驗證項目 | 結果 |
|---|---|
| Exit Code 2 | 7/7 |
| stdout 為空 | 7/7 |
| stderr 完全一致 | 7/7 |
| 合成標記未回顯 | 7/7 |
| 正式脫敏測試 | 通過 |

**維持正式結案。**

---

## 四、最新一輪真機驗收證據

本輪核對 2026-12-25 臺北時間 **09:13:26～09:15:42** 的最新證據，均晚於兩份 R5 修正腳本的修改時間 09:13:07。

### 4.1 MySQL 9.7.1、Flyway V3 與 Hibernate

依據 [mysql97-v3-migration-and-hibernate-report.json](./target/wave5-evidence/mysql97-v3-migration-and-hibernate-report.json)。

| 核驗項目 | 實際結果 | 裁決 |
|---|---|---|
| MySQL | 9.7.1 | ✅ |
| 演練階段 | `complete` | ✅ |
| Flyway History | `[("2",1),("3",1)]` | ✅ |
| ACK 遷移 | 12 → 12 | ✅ |
| 相異 JobID | 2 | ✅ |
| Legacy Attempt | 2 | ✅ |
| 多 JobID 群組 | 6 → 6 | ✅ |
| ACK 身分保留 | true | ✅ |
| 空 Attempt／未映射 ACK | 0／0 | ✅ |
| `catchup_completed` 驗證 | true | ✅ |
| Connector/J | 8.4.0 | ✅ |
| Hibernate | 6.5.3.Final | ✅ |
| `ddlAuto` | `validate` | ✅ |
| Hibernate 初始化及應用啟動 | 成功 | ✅ |
| Health／啟動錯誤 | UP／0 | ✅ |
| Server Exit Code | 0 | ✅ |
| 演練資料庫清理 | true | ✅ |

#### 三項 SHA-256 獨立重算

| 產物 | SHA-256 | 結果 |
|---|---|---|
| 固定備份 SQL | `874889798667ba59cbd3ec892f738ba303289a81105349b5d8fdd3bd3538167b` | ✅ |
| 正式 Server JAR | `6f127ae8d5f04111a0fee482041d89beec4b5aed0a4d3ff63f6253eaf22b5258` | ✅ |
| JAR 內嵌 V3 SQL | `450607cc94416be489e09d604d67924ded8284883eec4f1c9ca897f2f3509807` | ✅ |

全部與最新演練報告及 R4 紀錄一致。

另獨立重算內嵌 V3 SQL 的 Flyway checksum，結果為 **`-1155210479`**，與本輪真機歷史紀錄完全一致。

**Stage 1 真機遷移成果正式簽認。**

### 4.2 WSL2 真機 E2E

[最新 E2E TXT](./target/wave5-evidence/e2e-live-acceptance-report.txt) 與 [E2E JSON](./target/wave5-evidence/e2e-live-acceptance-report.json) 起訖時間及退出狀態一致。

- 臺北時間 09:14:09～09:15:11。
- 執行時間 61.4229 秒。
- `returnCode=0`、`passed=true`。

| 步驟 | 真機驗收成果 | 裁決 |
|---|---|---|
| Step 0A | V3 READY、歷史 JobID、副本 ACK 完整驗證 | ✅ |
| Step 0A | 拒絕明文及匿名 TLS、認證 mTLS UP | ✅ |
| Step 0B | Kafka、HBase、Flink、Doris ACTIVE／UP | ✅ |
| Step 1 | CSRF、RBAC、Session 即時撤銷 | ✅ |
| Step 2 | 未驗證資產、跨環境碰撞、原子換鍵回滾 | ✅ 409 |
| Step 3 | 權威表名及自訂腳本限制 | ✅ 400／403 |
| Step 4 | SESSION_REST 提交及重新部署 | ✅ Attempt 22 → 23 |
| Step 4 | mTLS Worker 正式派發關聯 | ✅ |
| Step 4 | 分流重播、全分區追平及 Checkpoint | ✅ |
| Step 5 | Doris 對數及 Data Explorer | ✅ |

重播終端位點為分區 0 的 `5`、分區 1 的 `2`，`postCatchupCheckpointId=1`，三項特徵全部 ONLINE。

### 4.3 獨立唯讀對數

交叉比對 [E2E 驗收報告](./target/wave5-evidence/e2e-live-acceptance-report.txt) 與 [live-readonly-verify-report.txt](./target/wave5-evidence/live-readonly-verify-report.txt)。

| 特徵 | Samples | E2E 誤差筆數 | 唯讀驗收誤差筆數 |
|---|---:|---:|---:|
| `user_currency_usd_withdraw_sum` | 4 | 0 | 0 |
| `user_usd_withdraw_7d_stddev` | 2 | 0 | 0 |
| `user_channel_withdraw_dod` | 4 | 0 | 0 |
| **合計** | **10** | **0** | **0** |

四項組件健康，三項核心特徵全部 ONLINE，兩份驗收報告的特徵代碼、樣本數及誤差筆數完全一致。

### 4.4 Browser QA 與九張實機截圖

已讀取 [Browser QA JSON](<artifact-dir>/browser_evidence/wave5/wave5_browser_qa_report.json)，並逐張檢視全部九張最新實機截圖。

| 核驗項目 | 結果 |
|---|---|
| 必要案例 | **21/21** |
| 案例名稱及順序 | 完全一致 |
| Errors | 0 |
| 逐一移除必要案例 | 21/21 正確拒絕 |
| 臨時環境／Kafka 集群 ID | 25／52 |
| 環境切換中止舊請求 | 1 |
| 舊環境資料誤顯示 | 0 |
| 動態插件表單 | 4/4 |
| ONLINE 特徵卡 | 3/3 |
| 手機底部導航 | 5 項 |
| 登入頁水平溢出 | 0px |
| 六模組頁面水平溢出 | 全部 0px |
| Console errors／Page exceptions | 0／0 |

#### 實機截圖逐張核驗

| 截圖 | 畫面實際觀察 | 結果 |
|---|---|---|
| 01 | 登入頁、四語入口及日夜切換 | ✅ |
| 02 | 夜間雙 Kafka 集群獨立展示 | ✅ |
| 03 | 日間雙 Kafka 集群獨立展示 | ✅ |
| 04 | 管理中心動態插件 Schema 表單 | ✅ |
| 05 | 審計面板及本輪環境／集群建立紀錄 | ✅ |
| 06 | 三項特徵均已上線且核對通過 | ✅ |
| 07 | HBase SQL 執行及三筆查詢結果 | ✅ |
| 08 | 手機 Explorer 與五項底部導航 | ✅ |
| 09 | 手機 Admin 與集群管理 | ✅ |

七張桌面截圖均為 `1440×900`，兩張手機截圖均為 `780×1688`，九張檔案時間均落在本輪 Browser QA 執行區間。

**Stage 7、Task 9.3 正式簽認。**

---

## 五、全庫最終一致性核驗

### 5.1 Java Surefire XML 與正式 JAR

本輪獨立解析全部 50 份 Surefire XML，核對實際 testcase、failure、error、skipped 節點，並逐位元組比對各模組正式 JAR 與 `target/classes`。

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
- Class 缺失、內容差異及重複項目均為 0。

唯一跳過案例仍為：

`ComputeJobAndComponentOpsLiveTest.launchesMultiSourceFlinkJobAgainstLiveFlinkRestApi`

XML 堆疊確認停於 `ComputeJobAndComponentOpsLiveTest.java:109` 的 callback 連通前置檢查，與 R4 相同。

最新 SESSION_REST 真機 E2E 已提供額外成功證據。該 Surefire 案例仍如實計為 Skipped，未計入通過數。

#### 正式封裝附加核驗

| 項目 | 結果 |
|---|---|
| Server JAR `BOOT-INF/classes` | ✅ 44/44 |
| Server `.jar.original` | ✅ 44/44 |
| Server 原始資源 | ✅ 10/10 |
| Server 內嵌平台 JAR | ✅ 6/6 |
| Server JAR CRC | ✅ |
| Flink 正式與 shaded JAR | ✅ 完全一致 |
| Flink 內嵌 Common classes | ✅ 62/62 |
| V1／V2 SQL 與 classpath 資源 | ✅ |

### 5.2 前端四處正式資產

| 位置 | 數量 | 逐位元組核驗 |
|---|---:|---|
| `platform-ui/dist` | 3 | 基準 |
| `platform-server/src/main/resources/static` | 3 | ✅ 3/3 |
| `platform-server/target/classes/static` | 3 | ✅ 3/3 |
| Server JAR `BOOT-INF/classes/static` | 3 | ✅ 3/3 |

| 資產 | Bytes |
|---|---:|
| `index.html` | 1,589 |
| `assets/index-Dofnmg78.css` | 76,549 |
| `assets/index-r5HNMNg8.js` | 712,895 |

本輪獨立執行結果如下。

| 核驗項目 | 結果 |
|---|---|
| 前端契約測試 | ✅ **14/14** |
| TypeScript `--noEmit --incremental false` | ✅ Exit 0 |
| 繁體中文翻譯鍵 | ✅ 705 |
| 簡體中文翻譯鍵 | ✅ 705 |
| 英文翻譯鍵 | ✅ 705 |
| 日文翻譯鍵 | ✅ 705 |
| 四語鍵集合 | ✅ 完全一致 |

前端測試因執行環境限制子程序建立，改用 Node 單一程序模式執行相同正式測試檔，14 項全部通過。

### 5.3 Python 與部署測試

| 套件 | 最新報告 | R5 獨立核驗 |
|---|---:|---|
| [部署驗證](./target/wave5-evidence/deploy-verify-report.txt) | 15/15 | 另重跑 12 項唯讀靜態測試 |
| [HTTP Client](./target/wave5-evidence/http-client-test-report.txt) | 15/15 | 另重跑全部 15 項，含遷移反例 |
| [Python Worker](./offline-backfill-runner/target/python-test-report.txt) | 24/24 | 另核驗 Worker 接收端契約 |
| **合計** | **54/54** | **零失敗、錯誤、跳過** |

三套正式報告的 JSON、TXT、執行時間、測試方法名稱及數量均已交叉核實。

### 5.4 OpenSpec 一致性

本輪實際執行 OpenSpec CLI，結果如下。

| 項目 | 實際結果 |
|---|---|
| `openspec validate configurable-multi-env-deployment --strict` | ✅ Valid |
| completedTasks | 41 |
| totalTasks | 41 |
| remaining | 0 |
| state | `all_done` |
| `tasks.md` 實際勾選 | 41/41 |
| Delta specs | 7/7 |
| Requirements | 28 |
| Scenarios | 28 |

已完整對照 [proposal.md](./openspec/changes/configurable-multi-env-deployment/proposal.md)、[design.md](./openspec/changes/configurable-multi-env-deployment/design.md)、[tasks.md](./openspec/changes/configurable-multi-env-deployment/tasks.md) 及全部七份 delta specs。

| Capability | Requirements | Scenarios | Phase A |
|---|---:|---:|---|
| cluster-aware-modules | 5 | 5 | ✅ |
| component-plugin-extensibility | 3 | 3 | ✅ |
| deployment-packaging | 4 | 4 | ✅ |
| environment-cluster-registry | 5 | 5 | ✅ |
| flink-multi-mode-submission | 3 | 3 | ✅ |
| platform-auth-rbac | 4 | 4 | ✅ |
| secure-cluster-connectivity | 4 | 4 | ✅ |
| **合計** | **28** | **28** | **✅** |

### 5.5 R5 修改範圍核驗

| 檔案／範圍 | 最新修改時間（臺北） |
|---|---|
| R4 終審報告 | 09:11:46 |
| `scripts/e2e_live_acceptance.py` | 09:13:07 |
| `scripts/tests/test_bdp_http_client.py` | 09:13:07 |
| Java 原始碼及測試 | 08:36:22 |
| 前端原始碼及測試 | 07:11:32 |
| 正式 Server JAR | 08:38:45 |

在本輪檢查的原始碼、設定與測試檔案中，僅指定的兩份 Python 檔案晚於 R4 終審報告。正式 Server JAR 雜湊亦與 R4 完全相同。

工作目錄沒有 Git 儲存庫，因此無法使用 commit diff 額外證明逐檔變更歷史。現有檔案時間、正式產物、測試紀錄及內容比對均支持本輪修改範圍聲明。

---

## 六、Stages 1～9 最終簽核表

| Stage | Tasks | 完成 | R5 裁決 | 核驗依據 |
|---|---|---:|---|---|
| 1 | 1.1～1.4 | 4/4 | ✅ 通過 | 前置檢查、SOP、Flyway V3、ACK 無損遷移、Hibernate 真機演練 |
| 2 | 2.1～2.6 | 6/6 | ✅ 通過 | Plugin SPI、Schema、實體座標鎖、原子換鎖、Upgrade Runner |
| 3 | 3.1～3.5 | 5/5 | ✅ Phase A 通過 | Kafka PEM／JAAS、Keytab、HBase UGI 排空、Doris Redirect |
| 4 | 4.1～4.6 | 6/6 | ✅ 通過 | FeatureIsolation、MiniCluster、分流重播、mTLS Worker |
| 5 | 5.1～5.4 | 4/4 | ✅ Phase A 通過 | Attempt 獨立交易、防雙寫、SESSION_REST 真機閉環 |
| 6 | 6.1～6.4 | 4/4 | ✅ 通過 | RBAC、SPA CSRF、即時撤銷、ACK 鎖序與聚合 |
| 7 | 7.1～7.5 | 5/5 | ✅ 通過 | 前端契約 14/14、四語、TypeScript、四處資產、Browser QA |
| 8 | 8.1～8.4 | 4/4 | ✅ Phase A 通過 | 外部化設定、三種部署靜態驗證、15/15 正式報告 |
| 9 | 9.1～9.3 | 3/3 | ✅ 通過 | P1-02 完整結案、真機 E2E、零誤差對數、21/21 Browser QA |
| **合計** | **1.1～9.3** | **41/41** | **✅ APPROVED** | **Phase A 放行** |

### 核心架構契約退化檢查

| 關鍵契約 | R5 |
|---|---|
| `catchup_completed TINYINT(1) NOT NULL` | ✅ |
| `coordinate_key VARCHAR(640)` | ✅ |
| 六張業務表 `environment_id NOT NULL` | ✅ |
| 遠端 JobID 與 Legacy Attempt 1:1 映射 | ✅ |
| ACK 唯一鍵包含 `attempt_id` | ✅ |
| 未驗證資產禁止啟用及寫入 | ✅ |
| 原子換鎖、碰撞回滾與漂移封鎖 | ✅ |
| Kafka Launch Snapshot AdminClient 5000／10000 | ✅ |
| Job → Attempt → Feature 鎖序 | ✅ |
| LIFETIME `<= T_cutover` 忽略守衛 | ✅ |
| 視窗重建、Lookback、`L_skew` | ✅ |
| 全分區追平及後續 Checkpoint | ✅ |
| 權威 `sinkDatasourceId` 路由 | ✅ |
| 舊版 ACK 隔離及平行度核對 | ✅ |
| Spring Security SPA CSRF | ✅ |
| Worker 正式派發 ID 與跨端關聯 | ✅ |
| Docker 建置清單及部署分期 | ✅ |
| 日夜間模式、手機版與環境切換 | ✅ |

Stage 8.1 沿用前序審查範圍，排除明確標示 `@Profile("ai-sandbox")` 的 H2 測試 fixture。前端保留的 loopback 字串用於本機網址識別、提示及註解，未發現作為正式連線預設值使用。

**在本輪可核驗範圍內，Stages 1～8 未發現退化。Stage 9 的最後阻擋項已解除。**

---

## 七、殘留問題與具體反例

| 嚴重度 | 殘留數 | 檔案行號與反例 |
|---|---:|---|
| 🔴 P0 | **0** | 無 |
| 🟠 P1 | **0** | 無 |
| 🟡 P2 | **0** | 無 |

R4 殘留的兩組具體反例均已由正式程式拒絕，且具備可重複執行的正式回歸測試。

**本輪無須新增修復項目，亦無須進入 Round 6 修復循環。**

---

## 八、Phase B／Experimental 放行邊界

依據 [tasks.md 第 3 行](./openspec/changes/configurable-multi-env-deployment/tasks.md#L3) 及 [DEPENDENCY_MATRIX.md](./deploy/DEPENDENCY_MATRIX.md)，下列項目維持目標環境正式上線門檻。

| 項目 | Phase A | 目標環境狀態 |
|---|---|---|
| Docker DOCKER-USER／INPUT 四向連通 | 靜態及模擬驗證通過 | Experimental |
| Linux systemd／nftables | 靜態驗證通過 | Experimental |
| Kubernetes NetworkPolicy | 靜態驗證通過 | Experimental |
| YARN Application | 提交契約測試通過 | Experimental |
| Kubernetes Native Application | 提交契約測試通過 | Experimental |
| 外部 KDC／Kerberos／SASL／SSL | 單元及屬性契約通過 | Experimental |

上述範圍符合原始交付分期，不計入本次 Phase A 殘留。

本次簽核未解除 Experimental 標記，亦未執行 archive 或同步主規格。

---

## 九、最終放行決議

| 放行條件 | R5 |
|---|---|
| OpenSpec `validate --strict` | ✅ |
| Tasks 41/41、`all_done` | ✅ |
| 七份 delta specs、28 項 Requirement／Scenario | ✅ |
| P1-02 四項結案條件 | ✅ |
| 112 組遷移證據反例零誤接受 | ✅ |
| Java 50 XML 零 Failure／Error | ✅ |
| 正式 Class 534/534 | ✅ |
| 前端四處資產逐位元組一致 | ✅ |
| 前端契約 14/14、TypeScript | ✅ |
| 部署 15/15、HTTP 15/15、Worker 24/24 | ✅ |
| MySQL 9.7.1 副本遷移及 Hibernate validate | ✅ |
| 三項 SHA-256 與 Flyway V3 checksum | ✅ |
| mTLS Worker 正式 ID 接收及關聯 | ✅ |
| Flink 分流重播、追平與 Doris 零誤差 | ✅ |
| Browser QA 21/21、九張截圖、0px | ✅ |
| 前序已結案項目無確認退化 | ✅ |
| P0／P1／P2 全數清零 | ✅ |

### 唯讀遵循聲明

本輪未修改任何專案檔案、未寫入終審報告、未變更 OpenSpec 狀態、未讀取 `.env`，亦未執行會改寫產物或資料的 Maven build、Vite build、真機 E2E、資料庫遷移演練及 Browser QA。

真機成果依最新留存證據及九張截圖簽認。獨立實測涵蓋正式 HTTP 測試、記憶體反例、XML 解析、JAR 比對、雜湊重算、前端契約測試、TypeScript、部署靜態測試及 Worker 接收契約。

---

# 最終裁決：🟢 APPROVED FOR PHASE A DELIVERY

**P0＝0｜P1＝0｜P2＝0｜Tasks＝41/41**

- **P1-02：100% 滿足 R4 指定結案條件，正式清零。**
- **Stages 1～9：全部完成 Phase A 簽核。**
- **OpenSpec v2.6：正式核准 Phase A 交付。**
- **Phase B：維持既定目標環境實測門檻。**

**Round 5 最終唯讀終審完成，Phase A 放行。**