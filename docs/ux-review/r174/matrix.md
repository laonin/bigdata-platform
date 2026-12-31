# R174　特徵草稿的 Doris 來源驗證

基線 `6031544388d45095a02118057479bc30e5638813`，獨立工作樹 `bdp-fix-r174`。僅修正測試資料與斷言，未改動服務、授權、資料庫遷移或 API。

## 重現與根因

在原基線單獨執行安全整合測試，28 項中 3 項於 `POST /api/v1/features/draft` 取得 409 `DATASOURCE_VERIFICATION_REQUIRED`，Maven 退出碼 1。

- `operatorRebackfillRejectsInvalidPersistedDigestsAtHttpBoundary`
- `operatorTemplateAndAdminCustomScript`
- `scopedWorkloadAndTransactionalAcksRejectStaleFailures`

三案皆以 Kafka 明確綁定 `FeatureTestAssets.storage` 登記的 Doris 表。舊測試在已驗證的叢集上指定 `verifyConnectivity=false`。R152 的 `DatasourceService.evaluateVerificationAndConnectivity` 將這張表保留為 `PENDING_VERIFICATION`、`physicalVerified=false`，因此草稿被正確攔截。這條路徑沒有修改或刪除來源，未觸發 R154 版本衝突。另跑四個相關套件，未使用明確綁定的路徑也會遇到 `OFFLINE_DATASOURCE_REQUIRED` 或可用 Doris 表數為 0，共 7 項失敗及 1 項錯誤，退出碼 1。

## 修正及回歸

測試只替代對外的實體身分探測及 JDBC 連線。合成身分對應登記的 `test-DORIS`，每個 JDBC 連線建立私有 H2 資料庫，提供空表 `bdp_demo.fin_ledger` 及 `bdp_dw.dwd_fin_ledger`。正式身分比較、欄位映射與 `LIMIT 0` 查詢仍會執行，連線關閉即丟棄這份資料庫。正向案例明確要求驗證，原先的業務斷言均保留。

| 套件 | 基線 | 修正後 |
|---|---|---|
| PlatformSecurityRbacAndWorkloadIntegrationTest | 25 通過、3 失敗 | 原 28 及新增 2 項全部通過，無跳過 |
| FeatureInspectionAndReconciliationTest | 5 失敗 | 5 通過 |
| FeatureMetadataAndScriptGenTest | 1 失敗、1 錯誤 | 2 通過 |
| FeatureReviewGateAndBackfillTest | 1 失敗 | 1 通過 |
| AiFeatureDialogueTest | 30 通過、1 選配未啟用 | 30 通過、同一項未啟用 |
| DorisReadCheckTest | 未單跑 | 原 9 項全通過，包含錯誤身分、無讀權、缺表、缺欄及已發佈引用保護 |

新增對照使用與正向案例相同的 OPERATOR、綁定和草稿請求。僅略過表讀取驗證時，狀態仍為待驗證，HTTP 409、草稿與特徵主表皆 0 筆，回補執行器與儲存存取器均未被呼叫。另以已驗證叢集上的不存在表驗證 `DORIS_TABLE_MISSING`，未留下資料源。

## 隔離及重跑

JDK 17、Maven 3.9.6 離線快取，限制 2 核、每次單一測試 JVM。採新建暫存目錄及空 Maven 設定，僅載入 classpath 設定。測試使用 H2 記憶體庫、MockMvc、假模型及合成回補，僅安全整合套件開啟隨機回環埠。等效測試選擇如下，須在乾淨的離線測試環境執行。

```powershell
$env:JAVA_TOOL_OPTIONS = '-XX:ActiveProcessorCount=2 -Xmx640m -XX:+UseSerialGC -Dfile.encoding=UTF-8'
$env:SPRING_CONFIG_LOCATION = 'optional:classpath:/'
$env:SPRING_DATASOURCE_URL = 'jdbc:h2:mem:r174_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1'
$env:SPRING_DATASOURCE_DRIVERCLASSNAME = 'org.h2.Driver'
$env:BDP_PYTHON_EXE = (Get-Command python.exe).Source
$env:BDP_SCHEDULER_ENABLED = 'false'
$env:BDP_OPS_BACKGROUNDPROBE_ENABLED = 'false'
$env:BDP_SEED_COMPONENTS_ENABLED = 'false'
$env:SERVER_ADDRESS = '127.0.0.1'
$env:SERVER_PORT = '0'
mvn -B -o -ntp -pl platform-server -am '-DforkCount=1' '-DreuseForks=true' '-Dsurefire.failIfNoSpecifiedTests=false' '-Dtest=PlatformSecurityRbacAndWorkloadIntegrationTest,FeatureReviewGateAndBackfillTest,FeatureInspectionAndReconciliationTest,FeatureMetadataAndScriptGenTest,AiFeatureDialogueTest' test
mvn -B -o -ntp -pl platform-datasource -am '-DforkCount=1' '-Dsurefire.failIfNoSpecifiedTests=false' '-Dtest=DorisReadCheckTest' test
```

修正後兩次執行退出碼皆為 0。合計 77 項通過，1 項既有選配 `withdrawalBrowser` 未啟動，本輪未測瀏覽器、真實叢集或模型，未執行 live 測試。四次測試 JVM 已退出，回環埠 55875、55924、60538、59336 均無監聽。
