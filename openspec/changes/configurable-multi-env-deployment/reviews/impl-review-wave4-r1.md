# Wave 4 最終簽核結論：`NEEDS FIX`

**暫不簽核進入 Wave 5。** 核心 Session 撤銷、逐操作 RBAC、Flink 工作負載身分驗證、ACK 交易聚合及 Phase A 屬性外部化均已有實作與測試證據，但仍有兩項 P1 契約問題及四項 P2 審計與驗證問題需要收斂。

| 嚴重度 | 殘留數量 | 簽核判定 |
|---|---:|---|
| P0 | **0** | 本輪核對未確認 P0 |
| P1 | **2** | 阻擋 Wave 5 |
| P2 | **4** | 需修正或補足驗證證據 |
| **合計** | **6** | **NEEDS FIX** |

本次採純唯讀審查，未修改任何專案檔案、未開啟 `.env`、未執行 Maven 建置或會建立暫存檔的 Python 測試。安全部分涵蓋防護實作、規格一致性及既有測試證據，不包含攻擊性漏洞挖掘或繞過驗證。上述統計限於本輪可確認的問題。

---

# 一、OpenSpec 任務逐項核對

已讀取指定的 `design.md`、四份 `spec.md` 及 `tasks.md`。OpenSpec CLI 顯示目前進度為 **32/41**，本輪六項任務尚未勾選。

| Task | 核對項目 | 結果 | 實作與測試證據 |
|---|---|---|---|
| 4.6 | 集群驗證、切版重播、追平、撤銷、savepoint、TLS | ✅ PASS | `ClusterRegistryIntegrationTest.java:208–301`、`JobOpsIntegrationTest.java:520–534`、`V2CutoverSecurityAndRoutingMiniClusterTest.java:176,299,3222–3427`、`BackfillExecutorTest.java:48–55` |
| 6.1 | Spring Security、SPA CSRF、Session 撤銷、前後端契約 | ⚠️ NEEDS FIX | `SecurityConfig.java:24–83`、`UserService.java:35–68,97–114`、`AuthController.java:31–61`、`SessionEpochValidationFilter.java:27–59`。涉及 P1-01 |
| 6.2 | VIEWER／OPERATOR／ADMIN 授權矩陣 | ⚠️ NEEDS FIX | `SecurityConfig.java:84–107`、`ScriptAuthorization.java:9–24`、`FeatureOnboardingService.java:327,368,703–710`、`ComputeJobService.java:37–53,115`。涉及 P1-02 |
| 6.3 | 內部 Flink API、單交易 ACK、脫敏審計 | ⚠️ 部分通過 | `WorkloadAuthenticationFilter.java:31–58`、`InternalFlinkWorkloadController.java:23–46`、`FeatureOnboardingService.java:744–843,926–934`、`AuditFilter.java:42–160`。涉及 P2-01、P2-02 |
| 6.4 | 授權矩陣與安全回歸測試 | ⚠️ 證據待補 | Java 核心安全整合測試 10/10、啟動設定測試 2/2、前端契約測試 12/12。Python 執行報告缺失 |
| 8.1 | Phase A 屬性外部化 | ✅ PASS（靜態） | `application.yml:31–60,84–94`、`application-prod-ai.yml:15–32`、`PlatformSecurityStartupAndConfigurationTest.java:43–65`。299 個正式範圍檔案掃描零命中 |

---

# 二、Task 6.1 — Spring Security 6.3 與 Session

## 2.1 啟動安全與 Cookie

Surefire 測試 classpath 確認使用 **Spring Security 6.3.4**，Spring Boot 版本為 `3.3.5`（根目錄 `pom.xml:30`）。

| 核對項目 | 結果 | 證據 |
|---|---|---|
| 預設 `security.enabled=true` | ✅ | `application.yml:34`、`application-prod-ai.yml:17` |
| 預設 `dev-mode=false` | ✅ | `application.yml:35`、`application-prod-ai.yml:18` |
| 空用戶表且缺初始管理員密碼時拒絕啟動 | ✅ | `UserService.java:42–53` |
| BCrypt 儲存密碼 | ✅ | `UserService.java:33,93,127–130` |
| 排除 Spring Boot 自動建立預設帳號 | ✅ | `BigDataPlatformApplication.java:13` |
| Session Cookie `HttpOnly`、`SameSite=Lax` | ✅ | `application.yml:4–8`、`SecurityConfig.java:28–35` |
| 非開發模式強制 Secure | ✅ | `SecurityConfig.java:33,42` |
| 僅允許顯式測試 profile 關閉認證 | ❌ | P1-01 |

`PlatformSecurityStartupAndConfigurationTest.java:28–40` 已驗證缺少初始密碼的啟動失敗。

此次實作的初始化例外使用固定訊息，初始化完成後清除密碼欄位。50 份 Surefire XML 亦未命中 Spring Boot 自動產生安全密碼的日誌提示。

但尚缺完整的啟動日誌捕獲斷言，因此無法簽署所有日誌路徑均零密碼輸出的絕對保證。

## 2.2 SPA CSRF 與 Session Fixation

| 核對項目 | 結果 | 證據 |
|---|---|---|
| `CookieCsrfTokenRepository.withHttpOnlyFalse()` | ✅ | `SecurityConfig.java:38–44` |
| XOR 遮罩與 SPA Header 分流 | ✅ | `SpaCsrfTokenRequestHandler.java:8–24` |
| Deferred CSRF Token 實體化 | ✅ | `CsrfCookieFilter.java:16–26` |
| 登入清除舊 Session 並建立新 Session | ✅ | `AuthController.java:41–48` |
| 登入重新簽發 CSRF | ✅ | `AuthController.java:49–51` |
| 登出清除 SecurityContext、Session 並刷新 CSRF | ✅ | `AuthController.java:55–61` |
| 前端登入／登出後刷新 Cookie | ✅ | `client.ts:245–265` |
| SPA `/login`、`/admin` fallback | ✅ | `SpaWebConfig.java:31–35` |

實作符合 SPA CSRF 的核心行為，並包含 Session 與 CSRF token 的額外綁定。

官方文件的 SPA 處理原則可參考 [Spring Security CSRF — Single-Page Applications](https://docs.spring.io/spring-security/reference/6.5/servlet/exploits/csrf.html#csrf-integration-javascript-spa)。本次未能取得官方 6.3 歷史文件頁面，因此以實際 6.3.4 測試依賴、原始碼及整合測試交叉核對，不宣稱已完成官方 6.3 範例逐行比對。

## 2.3 Session 即時撤銷

**此項通過，包含角色變更後的舊權限清除。**

完整實作流程如下。

1. `UserService.java:111–112` 在角色、狀態或密碼異動時遞增 `sessionEpoch`。
2. `BdpUserRepository.java:16–18` 同時比對帳號 ID、epoch、角色及 ACTIVE 狀態。
3. `SessionEpochValidationFilter.java:38–50` 在驗證失敗時清除 SecurityContext、invalidate Session，回傳 HTTP 401 JSON。
4. `SessionEpochValidationFilter.java:27–32,51` 重新建立 Authentication 與目前角色對應的 GrantedAuthority。

撤銷過濾器位於 `CsrfFilter` 之前，見 `SecurityConfig.java:82`。

`PlatformSecurityRbacAndWorkloadIntegrationTest.java:178–196` 已涵蓋：

- 同帳號兩個存活 Session 在角色變更後均失效。
- 重設密碼後，原 Session 的變更請求回傳 401。
- 停用帳號後，原 Session 的讀取請求回傳 401。
- 最後一位 ACTIVE ADMIN 禁止降權及停用，回傳 409。

## 2.4 前後端契約

| API | 後端 | 前端 | 結果 |
|---|---|---|---|
| GET `/api/v1/auth/csrf` | `AuthController.java:31–32` | `client.ts:160–168` | ✅ |
| POST `/api/v1/auth/login` | `AuthController.java:37–52` | `client.ts:248–257` | ✅ |
| POST `/api/v1/auth/logout` | `AuthController.java:55–61` | `client.ts:259–265` | ✅ |
| GET `/api/v1/auth/me` | `AuthController.java:34–35` | `client.ts:247` | ✅ |
| GET／POST `/api/v1/users` | `UserController.java:20–28` | `client.ts:300–302` | ✅ |
| PUT `/api/v1/users/{id}` | `UserController.java:30–34` | `client.ts:303–304` | ✅ |
| GET `/api/v1/audit-logs` | `AuditLogService.java:28–48` | `client.ts:306–322` | ✅ |

DTO 欄位亦已核對：

- `UserService.java:19–28` ↔ `types/api.ts:11–23,151–175`
- `AuditLogService.java:14–20` ↔ `types/api.ts:177–191`
- `AdminPage.tsx:488–516` 的建立與修改欄位符合後端 DTO。
- `client.ts:190–213` 正確合併 Content-Type、CSRF、環境標頭及 AbortSignal。

另以禁止檔案寫入的 Node 執行環境進行記憶體內 mock 契約核對，**10 次 API 請求全部符合預期**。

基本傳輸契約通過。管理頁審計查詢的使用行為仍有 P2-03 所列限制。

---

# 三、Task 6.2 — RBAC 授權矩陣

## 3.1 角色矩陣核對

| 操作 | VIEWER | OPERATOR | ADMIN | 判定 |
|---|---|---|---|---|
| Ops components／health GET | 允許 | 允許 | 允許 | ✅ |
| Ops 主動 probe | 403 | 允許 | 允許 | ✅ |
| HBase 唯讀 SQL | 允許 | 允許 | 允許 | ✅ |
| Feature query-value | 允許 | 允許 | 允許 | ✅ |
| Feature verify | 403 | 允許 | 允許 | ✅ |
| 數據源及一般業務寫入 | 403 | 允許 | 允許 | ✅ |
| 手改 Python 草稿儲存／確認 | 403 | 403 | 允許 | ✅ |
| ADMIN_CUSTOM 重新回補 | 403 | 403 | 允許 | ✅ |
| 原模板摘要不一致時重新回補 | 403 | 待修正 | 允許 | ⚠️ |
| 四種執行期產物覆寫 | 403 | 403 | 允許 | ✅ |
| 環境／集群管理及連線測試 | 403 | 403 | 允許 | ✅ |
| 用戶與審計 API | 403 | 403 | 允許 | ✅ |
| AI 舊對話認領 | 403 | 驗證所有權 | 驗證所有權 | ✅ |
| AI 未認領對話封存 | 403 | 403 | 允許 | ✅ |

主要實作位於 `SecurityConfig.java:84–107`。

## 3.2 VIEWER 純唯讀

`ComponentOpsService.java:26–46` 的兩個 GET 路徑均使用 `@Transactional(readOnly=true)`，讀取集群健康快取或既有 legacy 健康資料。

主動巡檢獨立於 `ComponentOpsService.java:47–58`。

測試證據：

- `PlatformSecurityRbacAndWorkloadIntegrationTest.java:200–225` 比對讀取前後的集群資料及審計筆數。
- 同檔 `352–353` 驗證 VIEWER 可執行 query-value。
- `JobOpsIntegrationTest.java:303` 驗證 legacy fallback 不巡檢、不寫入。

此處已有重要資料表無變動的證據。若要證明整個請求期間完全沒有任何 SQL DML，仍需 SQL 層級計數斷言。

## 3.3 OPERATOR 自訂產物

`ComputeJobService.java:37–53,115` 對下列四項進行集中判定：

- `jarUri`
- `jarPath`
- `k8sContainerImage`
- `entryClass`

`PlatformSecurityRbacAndWorkloadIntegrationTest.java:277–281` 已覆蓋直接欄位及 `jobConfig` 兩種請求結構，共八組拒絕案例，確認回傳 `403 CUSTOM_RUNTIME_ARTIFACT_REQUIRES_ADMIN`。

## 3.4 ADMIN 防鎖死與 AI 遷移

- `BdpUserRepository.java:12–14` 使用悲觀寫鎖取得目標帳號及活躍管理員。
- `UserService.java:98–110` 保護最後一位活躍管理員。
- `AiMigrationController.java:26–36` 解析環境與目前使用者。
- `AiFeatureDialogueService.java:694–715` 核對舊所有權並同步轉移草稿。
- `AiFeatureDialogueService.java:719–731` 限 ADMIN 封存未認領資料。

對應整合測試 `PlatformSecurityRbacAndWorkloadIntegrationTest.java:319–337` 通過。

---

# 四、Task 6.3 — Flink 工作負載、ACK 與審計

## 4.1 內部工作負載 API

| 防護要求 | 結果 | 原始碼證據 |
|---|---|---|
| 獨立 Stateless SecurityFilterChain | ✅ | `SecurityConfig.java:50–59` |
| Bearer Header 驗證 | ✅ | `WorkloadAuthenticationFilter.java:39–45` |
| 非 dev 強制 HTTPS | ✅ | `WorkloadAuthenticationFilter.java:33–36` |
| 身分有效期、狀態及活躍 attempt 核對 | ✅ | `ServiceIdentityService.java:81–125` |
| bootstrap-spec attempt 一致性 | ✅ | `InternalFlinkWorkloadController.java:23–32` |
| metadata-snapshot attempt 一致性 | ✅ | 同檔 `35–39` |
| ACK attempt 一致性 | ✅ | 同檔 `42–46` |
| 終止狀態自動撤銷 | ✅ | `AttemptPersistenceService.java:175`、`ServiceIdentityService.java:129–144` |
| 舊版 callback 匿名請求拒絕 | ✅ | `SecurityConfig.java:84–107`、整合測試 `115–120` |

舊版 `FeatureOnboardingController.java:146–155` callback 仍保留相容實作。啟用認證時，匿名請求已有 401 測試，OPERATOR 亦已有 403 測試。

`PlatformSecurityRbacAndWorkloadIntegrationTest.java:345–396` 涵蓋三個工作負載端點、HTTPS、身分撤銷、attempt 範圍及 ACK 聚合結果。

## 4.2 ACK 單一交易

**通過。**

| 核對項目 | 證據 |
|---|---|
| 歷史遠端 JobID 一對一映射 | `V3__environments_clusters_security_rbac.sql:302–369` |
| `attempt_id NOT NULL` | V3 SQL `372` |
| 四欄唯一鍵 | V3 SQL `375` |
| ACK 交易入口 | `FeatureOnboardingService.java:744–745` |
| 活躍作業及 attempt 鎖定 | 同檔 `926–934` |
| Feature 悲觀寫鎖 | 同檔 `754`、`BdpFeatureMetaRepository.java:18–22` |
| 版本、attempt、parallelism、subtask 範圍 | `FeatureOnboardingService.java:757–767` |
| 按 attempt 與版本寫入、重新聚合 | 同檔 `769–807` |
| FAILED／ONLINE／REPLAYING／WARMING_UP | 同檔 `810–843` |

測試證據包括：

- `V3SchemaFlywayValidateTest.java:43`
- `FeatureIsolationIntegrationTest.java:173,191`
- `PlatformSecurityRbacAndWorkloadIntegrationTest.java:378–396`

其中已驗證重複 ACK、過期 FAILED ACK、非法 subtask、實際 parallelism 聚合及撤銷後拒絕。

## 4.3 脫敏審計

已確認下列設計：

- `AuditFilter.java:21–23` 在 Spring Security 前掛載。
- `AuditFilter.java:56–71` 記錄 403 `DENIED`、變更結果、環境與資源。
- `AuditFilter.java:138–160` 僅收集 DTO 已宣告的頂層欄位名稱，略過欄位值及巢狀內容。
- `AuditLogService.java:25–26` 使用 `REQUIRES_NEW` 獨立持久化。
- `GlobalExceptionHandler.java:50–59` 使用關聯 ID、例外類型與堆疊位置處理未預期例外。

`PlatformSecurityRbacAndWorkloadIntegrationTest.java:283–315,396,400–405` 已驗證集群密鑰、加密內容、密碼、attemptToken、執行產物及內部例外標記未出現在指定輸出中。

**尚不能簽署「所有管理操作審計語意正確、所有敏感資料零殘留」。** 詳見 P2-01、P2-02。

---

# 五、Task 8.1 — Phase A 屬性外部化

## 5.1 全範圍靜態掃描

實際枚舉 298 個 Java 主程式檔案，排除明確標記 `@Profile("ai-sandbox")` 的 `AiSandboxFixtureInitializer.java`，再加入兩份正式 YAML。

| 掃描項目 | 命中數 |
|---|---:|
| `/home/qilin` | **0** |
| `D:\service`，含斜線變體 | **0** |
| `*-wsl-local` | **0** |
| `127.0.0.1` | **0** |
| **正式範圍檔案總數** | **299** |

排除項目已確認：

- `AiSandboxFixtureInitializer.java:23,47,67,82,95` 為 sandbox fixture。
- `application-h2.yml:25–32` 仍有 loopback 測試設定，未納入本輪指定的兩份正式 YAML。

## 5.2 八項屬性接線

| 屬性 | 設定位置 | 實際消費位置 | 結果 |
|---|---|---|---|
| `bdp.home` | YAML `32` | YAML `45,52` 衍生 JAR 與 runner 路徑 | ✅ |
| `bdp.runtime.jar-path` | YAML `45` | `SessionRestFlinkJobSubmitter.java:35–40,68–79` | ✅ |
| `bdp.python.executable` | YAML `47` | `BackfillExecutorConfiguration.java:16`、`ScriptPreFlightValidator.java:144,331–332` | ✅ |
| `bdp.platform.public-url` | YAML `43` | `RuntimeArguments.java:10–30`、`BdpDynamicFeatureJob.java:98–112` | ✅ |
| `bdp.web.allowed-origins` | YAML `49` | `SpaWebConfig.java:17–28` | ✅ |
| `bdp.ai.ollama.allowed-hosts` | YAML `88`、prod-ai `28` | `AiProperties.java:36–38`、`OllamaFeatureLlmProvider.java:242` | ✅ |
| `bdp.security.dev-mode` | YAML `35`、prod-ai `18` | `SecurityConfig.java:25`、`BackfillExecutorConfiguration.java:12` | ✅ |
| `bdp.backfill.mode` | YAML `51` | `BackfillExecutorConfiguration.java:13–28` | ✅ |

另外，Worker TLS 設定位於 `application.yml:54–60`，已接入 `BackfillExecutorConfiguration.java:21–28`。

`IsolatedWorkerBackfillExecutor.java:37–68` 包含 HTTPS、信任憑證、TLS Context 與主機名稱驗證。`LocalDevSubprocessBackfillExecutor.java:22,32–40` 限制本機執行模式，支援 `python3` 的 PATH 解析。

**Task 8.1 靜態實作通過。** 真實環境變數啟動及完整回調閉環保留至 Wave 5。

---

# 六、Tasks 4.6、6.4 — 全模組測試證據

## 6.1 Maven Surefire

已逐份彙總全部 **50 份 XML**，報告日期均為 2026-12-25，時間介於 05:33:50 至 05:38:45。

| 模組 | XML | Tests | Passed | Failures | Errors | Skipped |
|---|---:|---:|---:|---:|---:|---:|
| platform-common | 6 | 21 | 21 | 0 | 0 | 0 |
| platform-cluster | 4 | 25 | 25 | 0 | 0 | 0 |
| platform-datasource | 1 | 9 | 9 | 0 | 0 | 0 |
| platform-job-ops | 5 | 52 | 52 | 0 | 0 | 0 |
| platform-feature-center | 8 | 70 | 70 | 0 | 0 | 0 |
| platform-data-explorer | 4 | 23 | 23 | 0 | 0 | 0 |
| platform-server | 13 | 36 | 35 | 0 | 0 | 1 |
| flink-dynamic-runtime | 9 | 108 | 108 | 0 | 0 | 0 |
| **合計** | **50** | **344** | **343** | **0** | **0** | **1** |

各模組受查 Java 原始碼及 YAML 的修改時間，均未晚於該模組最早一份測試報告。

唯一跳過項目為 `ComputeJobAndComponentOpsLiveTest.java:104` 的 `launchesMultiSourceFlinkJobAgainstLiveFlinkRestApi`。

對應 XML 第 469–470 行顯示本機活體服務不可用。此項屬使用者明確排除的 Wave 5 驗收，**不計為 Wave 4 缺陷**。

### 核心檢查點

| 測試類別 | 通過數 | 覆蓋重點 |
|---|---:|---|
| `PlatformSecurityRbacAndWorkloadIntegrationTest` | 10/10 | RBAC、Session、CSRF、Workload、ACK、Audit |
| `PlatformSecurityStartupAndConfigurationTest` | 2/2 | 空帳號啟動保護、外部化掃描 |
| `DisabledAuthenticationIntegrationTest` | 1/1 | H2 相容行為 |
| `FeatureIsolationIntegrationTest` | 47/47 | Template digest、ACK、重新回補及環境隔離 |
| `BackfillExecutorTest` | 8/8 | TLS、mTLS、派發與子程序 |
| `JobOpsIntegrationTest` | 33/33 | Attempt 狀態、撤銷及作業提交 |
| `ClusterRegistryIntegrationTest` | 14/14 | 原子換鎖、409 回滾、漂移封鎖 |
| `V2CutoverSecurityAndRoutingMiniClusterTest` | 82/82 | 混合視窗、追平、重啟、撤銷及恢復 |

特別確認 Task 4.6 的 MiniCluster 測試內容：

- 第 176 行涵蓋 LIFETIME 與 ROLLING 分流。
- 第 299 行涵蓋早期 checkpoint 與追平後 checkpoint。
- 第 3330–3333 行驗證模擬 TM 重啟重新取證。
- 第 3335–3358 行驗證 503 寬限及 401 立即關閉。
- 第 3364–3427 行驗證無敏感資料的 v2 savepoint 與恢復後繼續計算。

## 6.2 前端及 Python

| 測試 | 結果 | 證據 |
|---|---|---|
| 前端既有契約測試 | **12/12 PASS** | `platform-ui/tests/review-contracts.test.mjs:14–188`，本輪唯讀執行 |
| 前端 auth／users／audit 模擬契約 | **10 次請求 PASS** | 本輪記憶體內核對，未建立測試檔案 |
| Python digest | 未取得執行報告 | `test_digest_java.py:14–33` |
| Python Worker | 未取得執行報告 | `test_worker_server.py:237–747` |

Python 共找到 **23 個測試方法**。由於其中包含專案內暫存目錄、Java 編譯、測試憑證及子程序建立，本輪遵守唯讀要求，未重新執行。

---

# 七、殘留問題與修復要求

## P0 — 0 項

本輪規格一致性核對未確認 P0。此結果不等同完整安全性保證。

## P1 — 2 項

### P1-01　認證關閉的測試 profile 限制尚未完整落實

**規格依據：** `platform-auth-rbac/spec.md:4` 明訂僅顯式測試 profile 可以關閉認證。

目前正式設定與安全配置尚未形成可驗證的「僅限測試 profile」啟動約束。

證據：

- `application.yml:33–35`
- `application-prod-ai.yml:16–18`
- `SecurityConfig.java:24–26,69–70`
- `DisabledAuthenticationIntegrationTest.java:13–29`

既有測試證明 H2 相容模式正常，但沒有證明正式 profile 會拒絕違反認證政策的設定組合。

**修復要求**

- 增加啟動期設定一致性驗證。
- 僅允許明確列入測試用途的 profile 使用未啟用認證的設定。
- 增加 default、prod-ai、測試 profile 的啟動組合測試。

**結案標準：** 正式 profile 必須符合預設強制認證政策，測試相容模式維持正常。

### P1-02　重新回補與草稿儲存／確認的 digest 契約不完全一致

**規格依據：** `platform-auth-rbac/spec.md:10–15`、`design.md:41`，以及本輪要求的所有入口一致回傳 403。

證據：

- `FeatureOnboardingService.java:327` 草稿儲存。
- `FeatureOnboardingService.java:368–369` 草稿確認。
- `FeatureOnboardingService.java:695–710` 重新編譯及重新回補。
- `FeatureIsolationIntegrationTest.java:370–378,1212–1225`。

重新回補對已標記 `ADMIN_CUSTOM` 的腳本有授權檢查；一般模板分支則重新產生腳本與摘要。現有測試只能證明自訂來源重新回補遭拒，無法證明既存摘要不一致時也遵循相同的 403 契約。

這是**拒絕行為一致性問題**。目前證據沒有顯示重新編譯分支會執行原本不匹配的腳本。

**修復要求**

- 統一草稿儲存、確認與重新回補的既存腳本驗證政策。
- 補齊重新回補的摘要不一致、缺失及合法模板回歸測試。
- 確認拒絕時不產生新版本、不派發 Worker、不修改既有 baseline。

**結案標準：** 三個入口對相同不合規腳本均符合指定的 `403 CUSTOM_SCRIPT_REQUIRES_ADMIN` 契約。

---

## P2 — 4 項

### P2-01　已停用帳號的一般更新可能被錯誤記為 DISABLE

**位置**

- `AuditResponseAdvice.java:35`
- `AuditFilter.java:127–128`
- `AdminPage.tsx:488–507`

**具體反例：** 管理員修改一個原本已停用帳號的顯示名稱，帳號狀態仍為 DISABLED。現有審計分類依據回應的最終狀態，會把這次一般更新歸類為 DISABLE。

**修復要求：** 依變更前後的實際狀態判定動作。只有 ACTIVE → DISABLED 才記為 DISABLE，其他資料修改保留 UPDATE，並補回歸測試。

### P2-02　零敏感資料的測試證據尚未完整

**位置**

- `GlobalExceptionHandler.java:23–31,50–59`
- `AuditFilter.java:138–160`
- `PlatformSecurityRbacAndWorkloadIntegrationTest.java:283–315,400–405`

目前已有集群密鑰、密碼、attemptToken、作業配置與非預期例外回應的測試。

現有證據尚不足以完整證明：

- 啟動失敗時實際 logger 輸出零密碼。
- Kafka 成功生產後的審計紀錄不含訊息內容。
- 業務例外及其 details 均遵循統一的安全輸出政策。

**修復要求：** 補充使用合成標記的日誌捕獲、審計資料與例外回應斷言，明確區分允許記錄的欄位名稱及禁止記錄的欄位值。

### P2-03　AdminPage 審計搜尋只覆蓋最近 200 筆

**位置**

- `AdminPage.tsx:170–179,537–552`
- `client.ts:306–322`
- `AuditLogService.java:28–48`

**具體反例：** 目標 request ID 位於符合條件的第 201 筆紀錄。後端支援 `keyword` 查詢，但管理頁只取得最新 200 筆後進行本機篩選，使用者會看到無結果。

**修復要求：** 將搜尋條件傳給後端 `keyword`，或明確標示目前僅搜尋已載入資料並提供分頁。

### P2-04　Python 測試缺少本輪可追溯執行報告

**位置**

- `offline-backfill-runner/test_digest_java.py:14–33`
- `offline-backfill-runner/test_worker_server.py:237–747`

本輪已找到 23 個測試方法，但未取得對應的 Python 執行結果檔案。

**修復要求：** 在允許測試寫入的正常驗證流程中產生可追溯報告，列出測試總數、通過、失敗、跳過、執行時間及版本資訊。

Java 的 Worker 整合測試可作為交叉佐證，仍需獨立保存 Python 測試結果。

---

# 八、Wave 5 放行條件

| 放行條件 | 目前狀態 |
|---|---|
| P0 清零 | ✅ |
| P1-01 正式認證政策約束 | ❌ |
| P1-02 三個入口 digest 拒絕契約一致 | ❌ |
| Java 全模組零 Failure／Error | ✅ |
| 前端既有契約測試通過 | ✅ |
| Python 測試報告可追溯 | ⚠️ |
| 審計分類與脫敏證據完整 | ⚠️ |
| 正式主程式與 YAML 零指定硬編碼 | ✅ |

**最終決議維持 `NEEDS FIX`。**

建議先完成兩項 P1，並同步補齊四項 P2 的修正與驗證證據，再進行 Wave 4 複審。Wave 5 活體 E2E、瀏覽器 QA 及目標部署環境實測均未納入本次扣分，也未提前執行。

**本輪專案檔案修改數為 0，`.env` 內容讀取次數為 0。**