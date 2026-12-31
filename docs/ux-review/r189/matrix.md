# R189 · 作業引用中的資產狀態

基準 `0c5f313ef4f75c8f08a481ec7506dc683c358ba3`，獨立樹 `bdp-fix-r189`。對照 R183 A #7、R154 與 OpenSpec `configurable-multi-env-deployment/environment-cluster-registry`。原環境授權、驗證與 R154 的版本比對仍生效。

## 從失敗重現到回歸

以 R183 相同順序建立合成 Kafka 來源。無引用時 v1 停用、v2 恢復，加入 RUNNING 作業後以 v3 明確改 Topic 與事件格式，取得 v4。在未修正程式執行 `referencedKafkaStatusRequiresVersionAndCannotDisableLiveJob`，只送 `DISABLED` 與 `verifyConnectivity=false`，斷言應拋出 BdpException，實際更新成功。JUnit 1 項失敗，0 項錯誤，退出碼 1。

| 範圍 | 修正後實測 |
|---|---|
| 在用來源，僅改狀態 | 不帶版本回 DATASOURCE_VERSION_REQUIRED，舊 v3 回 DATASOURCE_VERSION_CONFLICT，現行 v4 回 DATASOURCE_JOB_IN_USE。狀態仍 ACTIVE，版號仍為 v4，未停止作業 |
| 完整表單 | 帶 v4 停用時 MockMvc 回 409，保留新 Topic。作業已 FINISHED 後同份表單能停用至 v5，恢復仍須使用 v5。舊版或無版號恢復均遭拒絕 |
| 嘗試紀錄 | 主紀錄 FAILED，仍有 UNKNOWN 嘗試，現行指標為空、正常或失聯均不可降為待驗證。即使嘗試已取消，懸空指標仍阻擋。修復指標且已 CANCELED 才可停用 |
| 環境 | 跨環境更新同一 ID 被 CROSS_ENV_REFERENCE_DENIED 拒絕。同碼、不同環境及不同 ID 的無引用來源仍能由舊客戶端停用 |
| 角色 | PlatformSecurityRbacAndWorkloadIntegrationTest 的 activeKafkaBindingRejectsDisableAfterPermissionCheck 通過。VIEWER 停用回 403 FORBIDDEN。OPERATOR 與管理員均回 409 DATASOURCE_JOB_IN_USE，資產仍為 ACTIVE v1，嘗試仍為 RUNNING。合成作業與嘗試均轉為 CANCELED 後，OPERATOR 停用成功，管理員舊版回 409，OPERATOR 以 v2 恢復至 ACTIVE v3 |
| 舊版對照 | DatasourceMultiEnvIntegrationTest 13 項、DorisReadCheckTest 9 項均通過。包括原有 Kafka 改綁、同碼跨環境與 Doris 已發佈任務引用保護 |
| 提示 | Node 24 直接呼叫 referenceReason，繁中、簡中、英文、日文均有作業狀態提示，未知錯碼無匹配。未在瀏覽器操作 |

## 契約與界線

只有更新實際造成狀態轉換才新增作業核對，使用驗證後的最終狀態。來源與輸出以同環境的 ID 查核，不按名稱代換。已引用者必須提供現行版號，執行中、未明或現行嘗試資訊缺失時禁止停用和降級。處理方式為由有權人員核對作業、待確認執行結束後重讀資產，再明確重送。伺服器未代為停止或重啟作業，未回傳作業名稱或識別碼。

保留無作業引用的舊版更新相容性，不承諾無版號客戶端能偵測所有衝突。未改動 R154 允許有版號的 Kafka 改綁、離線來源引用保護、作業生命週期或歷史資料。核對時先鎖同環境作業，再讀關聯嘗試。大環境的鎖等待、MySQL 併發及實體 Flink、Kafka 連線未驗證。案例只用 H2 記憶體庫、假探測與 MockMvc，未派發任何工作負載。

## 離線重跑

修正後指定 23 項全部通過，零失敗、錯誤或跳過，Maven 退出碼 0。OpenSpec 嚴格驗證通過。三次測試 JVM 均已退出，回環埠 61082 無監聽。首次建置使用系統預設 JDK，無法編譯 target 17，切換本次命令環境至 JDK 17 後才進行上述紅測與回歸。

JDK 17、Maven 3.9.6，限兩核、一次一個測試 JVM。以下在乾淨的隔離樹執行，需有離線快取。

```powershell
$env:JAVA_HOME='<TOOL_ROOT>/jdk/jdk-17.0.10'
$env:PATH="<TOOL_ROOT>/maven/maven-3.9.6/bin;$env:JAVA_HOME/bin;$env:PATH"
$env:JAVA_TOOL_OPTIONS='-XX:ActiveProcessorCount=2 -Xmx512m -XX:+UseSerialGC -Dfile.encoding=UTF-8'
$env:SPRING_CONFIG_LOCATION='optional:classpath:/'
$env:SPRING_DATASOURCE_URL='jdbc:h2:mem:r189_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1'
$env:SPRING_DATASOURCE_DRIVERCLASSNAME='org.h2.Driver'
$env:BDP_SCHEDULER_ENABLED='false'
$env:BDP_OPS_BACKGROUNDPROBE_ENABLED='false'
$env:BDP_SEED_COMPONENTS_ENABLED='false'
$env:SERVER_ADDRESS='127.0.0.1'
$env:SERVER_PORT='0'
$work=New-Item -ItemType Directory -Force -Path './target/r189'
Set-Content -Value '<settings/>' -Encoding ascii -Path "$work/settings.xml"
mvn.cmd -o -B -ntp -gs "$work/settings.xml" -s "$work/settings.xml" "-Dmaven.repo.local=$work/repository" "-Dmaven.repo.local.tail=<TOOL_ROOT>/maven/repo" "-Dmaven.repo.local.tail.ignoreAvailability=true" -pl platform-server -am test "-Dtest=DatasourceMultiEnvIntegrationTest,DorisReadCheckTest,PlatformSecurityRbacAndWorkloadIntegrationTest#activeKafkaBindingRejectsDisableAfterPermissionCheck" "-Dsurefire.failIfNoSpecifiedTests=false" "-DforkCount=1" "-DreuseForks=true"
$env:OPENSPEC_TELEMETRY='0'
openspec validate configurable-multi-env-deployment --strict
```
