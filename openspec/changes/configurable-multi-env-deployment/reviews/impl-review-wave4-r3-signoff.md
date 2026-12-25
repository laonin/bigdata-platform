# Wave 4 Round 3 最終簽核結論：**`READY FOR WAVE 5`**

**正式簽核通過，准予進入 Wave 5。**

R2 唯一殘留問題 `P1-01` 已完整收斂。嚴格測試 Profile 全集合白名單、啟動拒絕測試、H2 相容模式、全模組回歸測試及封裝產物一致性均符合本輪放行條件。R2 §6.4 提及的 13 個歷史前端資產亦已清除。

| 嚴重度 | R1 殘留 | R2 殘留 | R3 殘留 | 簽核判定 |
|---|---:|---:|---:|---|
| P0 | 0 | 0 | **0** | ✅ 通過 |
| P1 | 2 | 1 | **0** | ✅ 全數收斂 |
| P2 | 4 | 0 | **0** | ✅ 全數收斂 |
| **合計** | **6** | **1** | **0** | **READY FOR WAVE 5** |

**R1 累計問題收斂率為 6/6（100%）。**

---

## 一、P1-01 收斂核驗

### 1.1 嚴格測試 Profile 白名單

**判定：✅ CLOSED**

審查依據為 `platform-auth-rbac/spec.md:4` 及 R2 §三結案要求。

核對 [SecurityProfilePolicy.java:14–30](platform-server/src/main/java/com/bdp/server/security/SecurityProfilePolicy.java#L14)，目前實作為：

```java
private static final Set<String> TEST_PROFILES =
        Set.of("h2", "test", "ai-sandbox");
```

```java
if (active.isEmpty() || !active.stream().allMatch(TEST_PROFILES::contains)) {
    throw new IllegalStateException(...);
}
```

| 核驗條件 | 實作結果 | 判定 |
|---|---|---|
| 認證預設啟用 | `getProperty(..., Boolean.class, true)` | ✅ |
| 明確限制測試 Profile | `h2`、`test`、`ai-sandbox` | ✅ |
| 有效集合必須非空 | `active.isEmpty()` | ✅ |
| 所有有效成員均須符合白名單 | `allMatch(TEST_PROFILES::contains)` | ✅ |
| 非白名單混掛一律拒絕 | 任一成員不匹配即拋出例外 | ✅ |
| 啟動期執行 | 靜態 `BeanFactoryPostProcessor` | ✅ |
| 正式應用納入政策 | `scanBasePackages = "com.bdp"` | ✅ |
| 編譯產物與原始碼一致 | `javap` 確認 `isEmpty`、`allMatch` 及三個白名單常數 | ✅ |

已確認 R2 的集合判定缺口消除，政策不再依賴正式環境的命名規則。

### 1.2 全部拒絕啟動情境

核對以下兩份直接證據：

- [PlatformSecurityStartupAndConfigurationTest.java:65–96](platform-server/src/test/java/com/bdp/server/PlatformSecurityStartupAndConfigurationTest.java#L65)
- [最新 Surefire XML](platform-server/target/surefire-reports/TEST-com.bdp.server.PlatformSecurityStartupAndConfigurationTest.xml)

報告時間為 **2026-12-25 06:15:11（臺北時間）**。

逐案核對 XML 的 `testcase`、Spring 實際啟用的 Profile 及政策例外堆疊，結果如下。

| # | Active Profiles | `security.enabled` | 預期 | 實際 |
|---:|---|---|---|---|
| 1 | 未指定（空集合） | false | 拒絕啟動 | ✅ |
| 2 | `default` | false | 拒絕啟動 | ✅ |
| 3 | `dev` | false | 拒絕啟動 | ✅ |
| 4 | `staging` | false | 拒絕啟動 | ✅ |
| 5 | `prod` | false | 拒絕啟動 | ✅ |
| 6 | `prod-ai` | false | 拒絕啟動 | ✅ |
| 7 | `default,h2` | false | 拒絕啟動 | ✅ |
| 8 | `h2,default` | false | 拒絕啟動 | ✅ |
| 9 | `h2,dev` | false | 拒絕啟動 | ✅ |
| 10 | `test,staging` | false | 拒絕啟動 | ✅ |
| 11 | `prod-ai,h2` | false | 拒絕啟動 | ✅ |
| 12 | `h2,prod` | false | 拒絕啟動 | ✅ |
| 13 | `test,production` | false | 拒絕啟動 | ✅ |

**13/13 全部通過。**

13 組測試均確認由 `SecurityProfilePolicy.java:27` 拋出預期的 `IllegalStateException`，排除因其他初始化錯誤而意外通過的情形。

### 1.3 H2 相容性與既有測試

| 測試情境 | 實際結果 |
|---|---|
| H2＋認證啟用 | ✅ 正常啟動，建立初始管理員 |
| H2＋認證關閉 | ✅ 正常啟動，不建立初始管理員 |
| 安全模式缺少初始管理員密碼 | ✅ 拒絕啟動 |
| 正式程式外部化掃描 | ✅ 通過 |
| H2 開發身分與 Workload Bearer 隔離 | ✅ 1/1 |
| 啟動日誌合成敏感標記 | ✅ 零命中 |

| 測試類別 | R2 | R3 | 判定 |
|---|---:|---:|---|
| PlatformSecurityStartupAndConfigurationTest | 11/11 | **17/17** | ✅ 新增六例 |
| PlatformSecurityRbacAndWorkloadIntegrationTest | 16/16 | **16/16** | ✅ 無退化 |
| DisabledAuthenticationIntegrationTest | 1/1 | **1/1** | ✅ 無退化 |
| platform-server 全部測試 | 50 通過、1 跳過 | **56 通過、1 跳過** | ✅ 無新增跳過 |

補充說明，純白名單多 Profile 組合的允許行為已由集合判定邏輯及編譯位元碼確認。本批 XML 的正向啟動案例為 H2 開啟及關閉認證兩種模式。

**P1-01 最終簽核結果為 CLOSED。**

---

## 二、OpenSpec Tasks 最終簽核表

| Task | 核驗範圍 | 最終判定 | 主要證據 |
|---|---|---|---|
| **4.6** | 集群驗證、原子換鎖、切版重播、追平、撤銷、savepoint、TLS | ✅ PASS | Cluster 14/14、JobOps 33/33、MiniCluster 82/82、Backfill 8/8 |
| **6.1** | Spring Security、Session、CSRF、認證啟動政策 | ✅ PASS | 啟動測試 17/17、RBAC 16/16、H2 相容 1/1，P1-01 已結案 |
| **6.2** | 逐操作 RBAC、自訂 Python、執行產物限制、AI 歷史資料 | ✅ PASS | 三入口統一腳本授權、HTTP 403、FeatureIsolation 56/56 |
| **6.3** | Workload 身分、終止撤銷、ACK 單交易、脫敏審計 | ✅ PASS | 活躍 Attempt 鎖定、版本及並行度驗證、V3 遷移 2/2 |
| **6.4** | 授權矩陣與安全回歸檢查點 | ✅ PASS | VIEWER 零 SQL 寫入、OPERATOR 403、CSRF 刷新、過期 ACK 隔離 |
| **8.1** | Phase A 執行期屬性外部化 | ✅ PASS（靜態） | 301 個正式範圍檔案零指定硬編碼，八項屬性及 Worker TLS 接線完整 |

**本輪指定六項 Tasks 全數通過，簽核率 6/6（100%）。**

OpenSpec CLI 實際進度仍為 `32/41`，上述六項在 `tasks.md` 中維持未勾選。依純唯讀要求，本輪未修改任務狀態。

### 關鍵實作交叉核驗

| 項目 | 原始碼證據 | 結果 |
|---|---|---|
| Session Cookie、CSRF、授權矩陣 | `SecurityConfig.java:28–107` | ✅ |
| 登入／登出刷新 CSRF | `AuthController.java:37–60`、`client.ts:247–264` | ✅ |
| 角色、密碼、狀態變更撤銷 Session | `UserService.java:113–115` | ✅ |
| 三入口腳本授權 | `ScriptAuthorization.java:13–18`、`FeatureOnboardingService.java:269,329,370,658` | ✅ |
| Workload 動態驗證及終止撤銷 | `ServiceIdentityService.java:83–118`、`AttemptPersistenceService.java:175` | ✅ |
| ACK 同交易鎖定、驗證及聚合 | `FeatureOnboardingService.java:746–809,928–935` | ✅ |
| 歷史 JobID 遷移及 ACK 唯一鍵 | `V3__environments_clusters_security_rbac.sql:324–375` | ✅ |
| 審計僅保留核准欄位名稱 | `AuditFilter.java:149–161` | ✅ |

---

## 三、Wave 4 全模組 Surefire 核驗

本輪逐份解析全部 **50 份 XML**，交叉檢查 `testsuite` 統計、實際 `testcase` 數量及失敗、錯誤、跳過節點。

共確認 50 個相異測試套件、374 個相異測試案例，統計與節點數一致。

| 模組 | XML | Tests | Passed | Failures | Errors | Skipped |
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

報告時間範圍為 2026-12-25 **06:01:27～06:15:19**，臺北時間。

### R2／R3 回歸比較

| 指標 | R2 | R3 | 差異 |
|---|---:|---:|---:|
| XML | 50 | 50 | 0 |
| Tests | 368 | 374 | +6 |
| Passed | 367 | 373 | +6 |
| Failures | 0 | 0 | 0 |
| Errors | 0 | 0 | 0 |
| Skipped | 1 | 1 | 0 |

唯一跳過項目仍為：

`ComputeJobAndComponentOpsLiveTest.launchesMultiSourceFlinkJobAgainstLiveFlinkRestApi`

XML 確認原因為活體服務不可用，屬本輪明確排除的驗收範圍，不列入殘留缺陷。

**有效執行案例通過率為 373/373（100%）。**

---

## 四、Clean Repackage 與封裝產物一致性

### 4.1 platform-server JAR

核驗產物為 `platform-server-1.0.0-SNAPSHOT.jar`，建置時間為 **06:15:25**。

實際比對 JAR 的 `BOOT-INF/classes/` 與 `target/classes/` 全部檔案，包含 Java 位元碼、設定、SQL 遷移及前端資產。

| 類型 | target/classes | JAR | 位元組差異 |
|---|---:|---:|---:|
| `.class` | 34 | 34 | 0 |
| `.yml` | 4 | 4 | 0 |
| `.sql` | 3 | 3 | 0 |
| `.html` | 1 | 1 | 0 |
| `.js` | 1 | 1 | 0 |
| `.css` | 1 | 1 | 0 |
| **合計** | **44** | **44** | **0** |

| 額外核驗 | 結果 |
|---|---|
| JAR 缺失檔案 | ✅ 0 |
| JAR 多餘應用檔案 | ✅ 0 |
| JAR 重複路徑 | ✅ 0 |
| JAR CRC 完整性 | ✅ 通過 |
| `.jar.original` 與 `target/classes` | ✅ 44/44 一致 |
| `src/main/resources` 與編譯資源 | ✅ 10/10 一致 |
| server 內嵌六個平台依賴 JAR | ✅ 6/6 位元組一致 |
| 八個模組自身編譯產物與 JAR | ✅ 零差異 |
| Flink 內嵌 common 類別 | ✅ 零差異 |

八個模組的主程式及測試原始碼時間均早於各自對應的測試報告，正式編譯類別亦早於報告。

`platform-server` 與 `platform-feature-center` 的部分測試類別時間晚於 XML，符合後續封裝階段再次編譯測試類別的情形。未發現測試後修改原始碼的證據。

### 4.2 R2 §6.4 歷史前端資產清理

**判定：✅ CLOSED**

| 目錄／產物 | 實際檔案數 | 與 dist 比對 | 歷史殘留 |
|---|---:|---|---:|
| `platform-ui/dist` | 3 | 基準 | 0 |
| `src/main/resources/static` | 3 | 3/3 一致 | 0 |
| `target/classes/static` | 3 | 3/3 一致 | 0 |
| JAR `BOOT-INF/classes/static` | 3 | 3/3 一致 | 0 |

四處均僅包含：

```text
index.html
assets/index-D4wSDLwV.js
assets/index-BxvnpWZp.css
```

`index.html` 引用與實際 JS／CSS 檔名一致。

| 指標 | R2 | R3 |
|---|---:|---:|
| 最新有效資產 | 3 | 3 |
| 歷史殘留資產 | 13 | **0** |
| 內容不一致 | 0 | **0** |

**歷史資產清除率為 13/13（100%）。**

---

## 五、前端契約與 Python 可追溯報告

### 5.1 前端

本輪實際唯讀執行 Node 契約測試及 TypeScript 無輸出檢查。

| 核驗項目 | 結果 |
|---|---|
| [review-contracts.test.mjs](platform-ui/tests/review-contracts.test.mjs) | ✅ **14/14 PASS** |
| Failed／Skipped／Cancelled | 0／0／0 |
| TypeScript `--noEmit --incremental false` | ✅ exit 0 |
| 建置產物與後端同步 | ✅ 3/3 |
| 最新前端原始碼早於 dist | ✅ |

涵蓋審計搜尋與筆數控制、過期請求取消、環境切換、作業提交契約及回補狀態處理。

### 5.2 Python

已交叉核對：

- [python-test-report.json](offline-backfill-runner/target/python-test-report.json)
- [python-test-report.txt](offline-backfill-runner/target/python-test-report.txt)

| 核驗項目 | 結果 |
|---|---|
| Python 版本 | 3.10.10 |
| 執行時間 | 13.26 秒 |
| Tests | 23 |
| Passed | **23** |
| Failures／Errors／Skipped | 0／0／0 |
| `wasSuccessful` | true |
| TXT 與 JSON 統計 | ✅ 一致 |
| 原始碼測試定義與 TXT 逐案匹配 | ✅ 23/23 |
| 報告後 Python 原始碼異動 | ✅ 無 |

使用 AST 核對 `test_digest_java.py` 的 1 項及 `test_worker_server.py` 的 22 項測試定義，與 TXT 成功案例完全匹配。

**Python 可追溯測試結果為 23/23 PASS。**

---

## 六、Task 8.1 外部化複核

依 R2 相同範圍獨立掃描 298 個正式 Java 主程式及三份 YAML，排除已確認標註 `@Profile("ai-sandbox")` 的 fixture。

| 指定硬編碼 | 命中數 |
|---|---:|
| `/home/qilin` | 0 |
| `D:\service` 及斜線變體 | 0 |
| `*-wsl-local` | 0 |
| `127.0.0.1` | 0 |
| **掃描檔案總數** | **301** |

八項指定屬性與 Worker TLS 設定均確認存在外部化接線，包含 `bdp.home` 的衍生路徑及 `python3` 預設值。

依照保密要求，未開啟 `.env`，因此本項簽核限於正式程式及設定的靜態外部化契約。

---

## 七、最終放行決議

| Wave 5 放行條件 | 結果 |
|---|---|
| P0／P1／P2 全數清零 | ✅ |
| P1-01 嚴格全集合白名單 | ✅ |
| 13 組拒絕啟動案例 | ✅ 13/13 |
| 啟動與配置測試 | ✅ 17/17 |
| H2 相容模式 | ✅ |
| RBAC 與 Workload 安全整合 | ✅ 16/16 |
| 全模組 Surefire | ✅ 50 份、零 Failure、零 Error |
| Server JAR 位元組一致性 | ✅ 44/44 |
| 歷史前端資產清除 | ✅ 零殘留 |
| 前端契約 | ✅ 14/14 |
| Python 可追溯報告 | ✅ 23/23 |
| Phase A 外部化 | ✅ |
| 指定 OpenSpec Tasks | ✅ 6/6 |

### 審查邊界聲明

本輪遵守純唯讀要求，Java 與 Python 依現有報告及實際產物核驗，未重新執行 Maven、Python 測試或 clean repackage。前端契約及 TypeScript 無輸出檢查已實際執行。

未執行 Wave 5 的腳本改造、WSL2 活體 E2E、瀏覽器 QA，亦未執行 Docker／K8s／YARN／外部 KDC 目標環境實測。上述項目維持原定後續驗收範圍。

**專案檔案修改數：0。`.env` 內容讀取次數：0。**

---

# 最終簽核：`READY FOR WAVE 5`

**殘留缺陷為 0 P0／0 P1／0 P2。**

Wave 4 正式簽核通過，可進入 Tasks `9.1`～`9.3` 的 Phase A 整合回歸與本機活體驗收。