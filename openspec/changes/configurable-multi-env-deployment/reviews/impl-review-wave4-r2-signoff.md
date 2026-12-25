# Wave 4 Round 2 最終簽核結論：**`NEEDS FIX`**

**暫不簽核進入 Wave 5。** R1 的六項問題中，五項已完整收斂，剩餘 `P1-01` 的測試 Profile 白名單判定仍未完全符合規格。指定的七組拒絕啟動測試均已通過，但實作尚未完整落實僅允許測試 Profile 關閉認證的約束。

| 嚴重度 | R1 殘留 | R2 殘留 | 簽核判定 |
|---|---:|---:|---|
| P0 | 0 | **0** | 通過 |
| P1 | 2 | **1** | 阻擋 Wave 5 |
| P2 | 4 | **0** | 全數收斂 |
| **合計** | **6** | **1** | **NEEDS FIX** |

本輪已完整閱讀指定 R1 報告、`design.md`、四份 `spec.md` 及 `tasks.md`，並交叉核對原始碼、50 份 Surefire XML、JAR 內容、前端建置產物及 Python 執行報告。

全程採純唯讀模式，未修改專案檔案，未開啟 `.env`。

---

## 一、R1 問題收斂核驗表

| 編號 | 審查項目 | R2 結果 | 核驗摘要 |
|---|---|---|---|
| P1-01 | 關閉認證的測試 Profile 約束 | ❌ **部分收斂** | 11/11 啟動測試通過，但判定條件仍未形成嚴格測試白名單 |
| P1-02 | 三個腳本入口 digest 拒絕契約 | ✅ CLOSED | 統一授權，七組異常腳本零副作用，合法模板正常重新回補 |
| P2-01 | 帳號狀態轉換審計 | ✅ CLOSED | 依更新前後狀態分類，回歸測試通過 |
| P2-02 | 啟動日誌、Kafka、例外脫敏 | ✅ CLOSED | 合成敏感標記斷言及實際 XML 輸出核對通過 |
| P2-03 | AdminPage 後端搜尋與筆數控制 | ✅ CLOSED | 後端先查詢再限制筆數，前端契約及建置通過 |
| P2-04 | 全模組與 Python 可追溯報告 | ✅ CLOSED | Java 367 通過、1 項排除，Python 23/23，前端 14/14 |

**收斂率為 5/6（83.33%）。**

---

## 二、OpenSpec Tasks 最終狀態

OpenSpec CLI 顯示目前進度為 `32/41`。以下為本輪獨立審查判定，原始 `tasks.md` 維持未修改。

| Task | 核驗範圍 | 最終狀態 | 主要證據 |
|---|---|---|---|
| 4.6 | 集群驗證、原子換鎖、切版、追平、撤銷、savepoint、TLS | ✅ PASS | Cluster 14/14、JobOps 33/33、MiniCluster 82/82、Backfill 8/8 |
| 6.1 | Spring Security、Session、CSRF、啟動約束 | ❌ NEEDS FIX | Session 與 CSRF 通過，仍涉及 P1-01 |
| 6.2 | 逐操作 RBAC、Python 授權、執行產物限制、AI 遷移 | ✅ PASS | `ScriptAuthorization.java:13–18`、安全整合測試 16/16 |
| 6.3 | Workload 身分、ACK 單交易、脫敏審計 | ✅ PASS | `FeatureOnboardingService.java:746–809`、`AuditFilter.java:42–163` |
| 6.4 | 授權矩陣與安全回歸檢查點 | ✅ PASS | VIEWER 零 SQL 寫入、403、CSRF、過期 ACK、審計測試均通過 |
| 8.1 | Phase A 屬性外部化 | ✅ PASS（靜態） | 301 個正式範圍檔案零指定硬編碼，八項屬性與 Worker TLS 接線完整 |

---

## 三、唯一殘留問題

### P0 — 0 項

本輪指定規格與既有防護契約核對未確認 P0。

### P1 — 1 項

#### P1-01　測試 Profile 認證關閉政策仍未完全收斂

**規格依據**

- `platform-auth-rbac/spec.md:4`
- `impl-review-wave4-r1.md:342–363`

**實作位置**

- [SecurityProfilePolicy.java:14–27](platform-server/src/main/java/com/bdp/server/security/SecurityProfilePolicy.java#L14)
- [SecurityConfig.java:69–70](platform-server/src/main/java/com/bdp/server/security/SecurityConfig.java#L69)
- [PlatformSecurityStartupAndConfigurationTest.java:65–92](platform-server/src/test/java/com/bdp/server/PlatformSecurityStartupAndConfigurationTest.java#L65)

**已通過的實際啟動測試**

| Profile | 認證設定 | 預期 | 實際 XML |
|---|---|---|---|
| default（未指定） | false | 拒絕啟動 | ✅ |
| dev | false | 拒絕啟動 | ✅ |
| prod | false | 拒絕啟動 | ✅ |
| prod-ai | false | 拒絕啟動 | ✅ |
| prod-ai,h2 | false | 拒絕啟動 | ✅ |
| h2,prod | false | 拒絕啟動 | ✅ |
| test,production | false | 拒絕啟動 | ✅ |
| h2 | false | 相容啟動 | ✅ |
| h2 | true | 正常啟動 | ✅ |

`PlatformSecurityStartupAndConfigurationTest` 實際報告為 **11/11 PASS**，另含初始管理員密碼缺失及外部化掃描測試。

**殘留判定**

`SecurityProfilePolicy.java:23–24` 採用「至少包含一個測試 Profile，並排除符合正式環境命名規則的 Profile」的判定方式。

這與 R1 要求的「僅允許明確列入測試用途的 Profile」仍有差距。

以本輪指定的正式與測試混掛契約為例，現有測試尚未涵蓋明確宣告的 `default` 與測試 Profile 混掛。依第 23–24 行靜態判定，未列入測試白名單的 Profile 不一定會被拒絕。

**此判定來自原始碼契約核對，未實際啟動該組合。**

**結案要求**

- 關閉認證時，要求有效 Profile 集合非空，且所有成員均屬明確核准的測試 Profile。
- 補齊正式與測試混掛、非白名單混掛的拒絕啟動回歸測試。
- 保留既有 11 項啟動測試及 H2 相容性測試。

此項仍維持 R1 的 **P1** 等級。

### P2 — 0 項

R1 四項 P2 均已有足夠的實作與執行證據，可予結案。

---

## 四、P1-02 腳本授權契約複審

### 4.1 三個入口一致性

[ScriptAuthorization.java:13–18](platform-feature-center/src/main/java/com/bdp/feature/service/ScriptAuthorization.java#L13) 已集中判定模板來源、摘要存在性、腳本有效性及正規化摘要匹配。

| 入口 | `FeatureOnboardingService.java` | 驗證結果 |
|---|---:|---|
| 草稿儲存 | 269、328–329 | ✅ 驗證既存腳本及修改後腳本 |
| 草稿確認 | 370–371 | ✅ 於 preflight 前拒絕不合規腳本 |
| 重新回補 | 654–658 | ✅ 鎖定持久化資料後、任何 baseline 或版本變更前驗證 |

三個入口使用一致的 `403 CUSTOM_SCRIPT_REQUIRES_ADMIN` 拒絕契約。

### 4.2 零副作用及合法模板測試

[FeatureIsolationIntegrationTest.java:1184–1235](platform-feature-center/src/test/java/com/bdp/feature/FeatureIsolationIntegrationTest.java#L1184) 已補齊以下情境。

| 情境 | HTTP／結果 | 版本不變 | Worker 零派發 | Baseline 不變 |
|---|---|---|---|---|
| digest 不一致 | 403 | ✅ | ✅ | ✅ |
| digest 為 null | 403 | ✅ | ✅ | ✅ |
| digest 空字串 | 403 | ✅ | ✅ | ✅ |
| digest 全空白 | 403 | ✅ | ✅ | ✅ |
| 腳本全空白 | 403 | ✅ | ✅ | ✅ |
| 腳本為 null | 403 | ✅ | ✅ | ✅ |
| ADMIN_CUSTOM | 403 | ✅ | ✅ | ✅ |
| 合法 COMPILER_TEMPLATE | 成功 | 正常升至 v2 | 正常派發 | 正常更新 |
| ADMIN 修復摘要 | 成功 | 正常升至 v2 | 正常派發 | 正常更新 |

關鍵斷言位於第 1211–1215 行，涵蓋完整資料列比對、Worker 與儲存介面零互動、版本及外部 baseline 驗證。

另有 `PlatformSecurityRbacAndWorkloadIntegrationTest.java:308–324` 的 HTTP 層整合測試。

**簽核結果：P1-02 CLOSED。**

---

## 五、P2 審計與脫敏複審

### P2-01　帳號狀態轉換

| 核驗位置 | 結果 |
|---|---|
| `UserService.java:104–115` | 保存原始狀態，判斷實際 ACTIVE → DISABLED |
| `UserController.java:36–38` | 僅於發生停用轉換時設定審計標記 |
| `AuditFilter.java:127–129` | 根據轉換標記將 UPDATE 分類為 DISABLE |
| `AuditResponseAdvice.java:23–38` | 已移除依回應最終狀態推斷停用的舊邏輯 |
| `PlatformSecurityRbacAndWorkloadIntegrationTest.java:207–220` | 實際驗證審計動作依序為 DISABLE、UPDATE |

**結果：CLOSED。**

### P2-02　零敏感資料與例外脫敏

| 檢查項目 | 證據 | 結果 |
|---|---|---|
| 啟動失敗日誌 | StartupTest `37–77` | ✅ |
| 正常啟動日誌 | StartupTest `80–92` | ✅ |
| Kafka 成功生產審計 | SecurityIntegrationTest `461–478` | ✅ |
| BdpException 巢狀 details | SecurityIntegrationTest `483–510` | ✅ |
| 未預期例外回應 | SecurityIntegrationTest `543–548` | ✅ |
| 例外統一脫敏 | `GlobalExceptionHandler.java:41–61,80–89` | ✅ |

Kafka 測試已驗證成功回應、實際呼叫生產服務及審計欄位名稱，並排除訊息內容、鍵值及巢狀 Header 標記。

未預期例外另經 Surefire XML 中該測試的實際輸出交叉核對，保留關聯 ID、例外型別與堆疊位置，未命中測試注入的連線字串及密碼標記。

**結果：CLOSED。** 此結論限於已核驗的輸出路徑及合成測試標記。

### P2-03　AdminPage 審計查詢

| 核驗項目 | 證據 | 結果 |
|---|---|---|
| 後端 keyword 查詢 | `AdminPage.tsx:177–210` | ✅ |
| 200／500／1000 筆控制 | `AdminPage.tsx:1155–1157` | ✅ |
| 顯示已載入及符合總數 | `AdminPage.tsx:1177–1179` | ✅ |
| URL 編碼、取消請求、總數 | `client.ts:307–328` | ✅ |
| 後端先篩選再限制筆數 | `AuditLogService.java:29–50` | ✅ |
| 跨來源總數 Header | `SpaWebConfig.java:23–29` | ✅ |
| 前端契約回歸 | `review-contracts.test.mjs:14–44` | ✅ |

後端整合測試第 514–540 行建立 **1,001 筆**審計資料，驗證搜尋能取得超出最近 200 筆的舊紀錄，並驗證上限 1,000 筆。

**結果：CLOSED。**

---

## 六、P2-04 全模組回歸與產物一致性

### 6.1 Maven Surefire 全量彙總

逐份解析全部 50 份 XML，並核對 `testsuite` 統計與實際 `testcase` 節點數。

| 模組 | XML | Tests | Passed | Failures | Errors | Skipped |
|---|---:|---:|---:|---:|---:|---:|
| platform-common | 6 | 21 | 21 | 0 | 0 | 0 |
| platform-cluster | 4 | 25 | 25 | 0 | 0 | 0 |
| platform-datasource | 1 | 9 | 9 | 0 | 0 | 0 |
| platform-job-ops | 5 | 52 | 52 | 0 | 0 | 0 |
| platform-feature-center | 8 | 79 | 79 | 0 | 0 | 0 |
| platform-data-explorer | 4 | 23 | 23 | 0 | 0 | 0 |
| platform-server | 13 | 51 | 50 | 0 | 0 | 1 |
| flink-dynamic-runtime | 9 | 108 | 108 | 0 | 0 | 0 |
| **合計** | **50** | **368** | **367** | **0** | **0** | **1** |

報告時間範圍為 **2026-12-25 06:01:27～06:06:28**，臺北時間。

相較 R1 的 344 例，本輪增加 **24 例**，全部通過。

唯一跳過項目為 `ComputeJobAndComponentOpsLiveTest.launchesMultiSourceFlinkJobAgainstLiveFlinkRestApi`，XML 第 469–470 行確認為活體服務不可用，依指定排除範圍不計入缺陷。

### 6.2 核心回歸測試

| 測試類別 | R1 | R2 |
|---|---:|---:|
| PlatformSecurityStartupAndConfigurationTest | 2/2 | **11/11** |
| PlatformSecurityRbacAndWorkloadIntegrationTest | 10/10 | **16/16** |
| DisabledAuthenticationIntegrationTest | 1/1 | **1/1** |
| FeatureIsolationIntegrationTest | 47/47 | **56/56** |
| BackfillExecutorTest | 8/8 | **8/8** |
| ClusterRegistryIntegrationTest | 14/14 | **14/14** |
| JobOpsIntegrationTest | 33/33 | **33/33** |
| V2CutoverSecurityAndRoutingMiniClusterTest | 82/82 | **82/82** |

### 6.3 JAR 時間戳及內容

| 產物 | 建置時間（12/25） | 核驗結果 |
|---|---|---|
| platform-common | 05:27:15 | ✅ |
| platform-cluster | 05:27:21 | ✅ |
| platform-datasource | 05:27:23 | ✅ |
| platform-job-ops | 05:27:27 | ✅ |
| platform-data-explorer | 05:27:48 | ✅ |
| flink-dynamic-runtime | 06:03:41 | ✅ |
| platform-feature-center | 06:04:33 | ✅ |
| platform-server | 06:06:34 | ✅ |

部分未變更模組沿用較早的 JAR。本輪進一步執行內容比對，確認：

- 八個模組的 Java 主程式及測試原始碼均未晚於對應編譯類別。
- 各模組 JAR 內自身 `.class` 與 `target/classes` 位元組差異為 **0**。
- server JAR 內六個平台依賴與各模組 JAR 完全一致。
- Flink JAR 內共用模組類別與目前 `platform-common` 一致。

### 6.4 前端建置與同步

| 項目 | 結果 |
|---|---|
| 本輪唯讀執行 Node 契約測試 | **14/14 PASS** |
| 本輪 TypeScript `--noEmit` | **exit 0** |
| 既有 `npm run build` 執行紀錄 | **exit 0** |
| dist 建置時間 | 06:01:23 |
| dist 與 resources/static | **3/3 SHA-256 完全一致** |
| server JAR 目前入口及引用資產 | **3/3 完全一致** |

最新入口引用：

- `assets/index-D4wSDLwV.js`
- `assets/index-BxvnpWZp.css`

`dist/index.html:22–23` 與 `resources/static/index.html:22–23` 一致。

**非阻擋觀察：** `target/classes/static` 與 server JAR 另保留 13 個舊版 JS／CSS 資產。當前入口沒有引用這些資產，故不列為 P2-03 退化。建議下次正式封裝採用 clean build 清除歷史產物。

本輪嘗試不落盤的 Vite 記憶體建置時，受限於環境的子程序權限，未能重新完成 Vite 打包。建置通過結論另由既有 npm 成功紀錄、實際產物及本輪 TypeScript 檢查佐證。

### 6.5 Python 可追溯測試報告

已核對：

- [python-test-report.json](offline-backfill-runner/target/python-test-report.json)
- [python-test-report.txt](offline-backfill-runner/target/python-test-report.txt)

| 項目 | 結果 |
|---|---|
| Python 版本 | 3.10.10 |
| 開始時間 | 2026-12-25 06:00:41 |
| 完成時間 | 2026-12-25 06:00:54 |
| 執行時間 | 13.26 秒 |
| Tests | 23 |
| Passed | **23** |
| Failures／Errors／Skipped | **0／0／0** |
| wasSuccessful | true |

TXT 逐項測試名稱與 `test_digest_java.py` 的 1 項及 `test_worker_server.py` 的 22 項完全匹配。

**P2-04 簽核結果：CLOSED。**

---

## 七、Wave 4 全量回歸補充核驗

| 檢查點 | 主要證據 | 結果 |
|---|---|---|
| PENDING_VERIFICATION 禁止啟用 | `ClusterRegistryIntegrationTest.java:153`、`JobOpsIntegrationTest.java:520` | ✅ |
| 實體座標碰撞 409 原子回滾 | `ClusterRegistryIntegrationTest.java:208–301` | ✅ |
| targetTable 不一致 400 | `FeatureIsolationIntegrationTest.java:122–124,361–364` | ✅ |
| LIFETIME／ROLLING 分流重播 | `V2CutoverSecurityAndRoutingMiniClusterTest.java:176` | ✅ |
| 追平後 checkpoint 才 ONLINE | 同檔 `299–308` | ✅ |
| TM 重啟重新取證 | 同檔 `3330–3333` | ✅ |
| 503 寬限、401 立即停止 | 同檔 `3335–3359` | ✅ |
| v2 savepoint 恢復 | 同檔 `3364–3427` | ✅ |
| Worker 強制 TLS／mTLS | `BackfillExecutorTest.java:48–86` | ✅ |
| VIEWER Ops 零 SQL 寫入 | SecurityIntegrationTest `224–238` | ✅ |
| Session 即時撤銷 | SecurityIntegrationTest `185–203` | ✅ |
| Workload 終止自動撤銷 | `AttemptPersistenceService.java:175` | ✅ |
| ACK 鎖定及同交易聚合 | `FeatureOnboardingService.java:746–809,928–935` | ✅ |
| 多 JobID 歷史 ACK 遷移 | `V3SchemaFlywayValidateTest.java:43` | ✅ |

### Task 8.1 外部化掃描

本輪獨立掃描 298 個正式 Java 主程式檔案及三份 YAML，排除明確標註 `@Profile("ai-sandbox")` 的 fixture。

| 指定硬編碼 | 命中數 |
|---|---:|
| `/home/qilin` | 0 |
| `D:\service` 及斜線變體 | 0 |
| `*-wsl-local` | 0 |
| `127.0.0.1` | 0 |
| **掃描檔案總數** | **301** |

八項外部化屬性及 Worker TLS 配置已核對 `application.yml:31–60,84–94`、`application-prod-ai.yml:15–32` 與對應 Java 消費位置。

前端原始碼中的 loopback 字串另經核對，屬提示文案、註解與本機位址辨識用途，未發現指定範圍內的執行期硬編碼預設端點。

---

## 八、最終放行決議

| Wave 5 放行條件 | 結果 |
|---|---|
| P0 清零 | ✅ |
| P1-01 僅測試 Profile 可關閉認證 | ❌ |
| P1-02 三入口腳本拒絕契約一致 | ✅ |
| 帳號審計分類正確 | ✅ |
| 指定敏感資料脫敏證據完整 | ✅ |
| AdminPage 搜尋及前端同步 | ✅ |
| Java 全模組零 Failure／Error | ✅ |
| Python 可追溯測試報告 | ✅ |
| Phase A 正式程式零指定硬編碼 | ✅ |

**最終簽核決議維持 `NEEDS FIX`，殘留 0 P0／1 P1／0 P2。**

下一輪可聚焦 `P1-01` 的白名單判定及對應啟動測試，完成後重新核對受影響的回歸報告與封裝產物，即可進行 Wave 5 放行複審。

本輪未執行 Wave 5 活體 E2E、瀏覽器 QA、Docker／K8s／YARN／外部 KDC 目標環境實測，亦未重新執行會寫入檔案的 Maven 或 Python 測試。

**專案檔案修改數：0。`.env` 內容讀取次數：0。**