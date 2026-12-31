# R151 · 計算作業啟動前的 Kafka 回放與來源核對

基線 0686ff95757e912903006d0828365f02424f5419，驗收 A #9。純合成 H2、MockMvc、受控快照與提交器，以及回環靜態頁。未連 Kafka、Flink、業務資料庫或真實站台。

## 既有契約和決策

[OpenSpec](../../../openspec/changes/configurable-multi-env-deployment/specs/cluster-aware-modules/spec.md) 要求視窗重播留存不足時保持 WARMING_UP。追平啟動分區位點及完成 checkpoint 前不能宣稱 ONLINE。A #9 要求不足時不得啟動。這次將預設行為改成拒絕，保留授權操作員明確選擇既有純視窗作業暖機的例外。不更動角色、授權、位點算法、正式載入或上線閘門。

1. 若快照回報歷史不足或無法證實完整性，新建、混合、累計或無明確視窗證明的作業一律 409 KAFKA_RETENTION_INSUFFICIENT。先核對分區留存、回放起點與離線基線，延長留存無法找回已被刪除的資料。
2. 既有純視窗作業預設 409 KAFKA_WARMUP_CONFIRMATION_REQUIRED。已有啟動權限的 API 操作員核對環境、原作業 ID、規則和來源後，可決定等待補齊，或接受歷史不全、結果暫不可採信的風險。後者須在向原 POST /api/v1/jobs 端點重新提出同一份重啟要求時，加頂層整數欄位 confirmWindowWarmupForJobId，值必須為該作業 ID。每次重算並核對，確認值不存入 jobConfig。沒有新權限。重啟不是自動重送。網頁只提供新建，維持 createOnly，不提供繞過留存的按鈕。
3. 快照後重讀每一個來源，比對來源版本、叢集 ID 與設定版本、實體識別、Topic、事件格式及解析欄位。改變即拒絕。嘗試交易提交後、呼叫提交器前再查一次。若此時才變更則已建立的嘗試記 FAILED、撤銷服務識別，未呼叫提交器。保留啟動時的再次核對。
4. 現行實作只有回放起點存在時才會向 Kafka 取歷史範圍。無回放需求的一般新作業不會被當成缺歷史，9A 新建測試刻意注入不足旗標以驗證拒絕。未把沒有時間基準的情形說成已驗證全量歷史。

## 測試證據

| 合成情境 | 修前 | 修後 |
|---|---|---|
| 新建且快照標記不足 | MockMvc 預期 409 實為 200 | 409，作業、嘗試及服務識別 0，未提交 |
| 既有視窗重啟沒同意 | 未拋錯，原暖機對照可啟動 | 409，原名稱未變，嘗試與提交 0 |
| 快照期間同 ID 的 events 換成 changed79 | 未拋錯 | 409 ATTEMPT_SOURCE_MISMATCH，無作業、無嘗試、未提交 |
| 正確 ID 確認純視窗暖機 | 原測試可直接啟動 | MockMvc 200、1 次受控嘗試，保留原啟動時刻、60 秒回看、900 秒亂序與 bootstrap 不足標記斷言 |
| 錯誤 ID、字串、小數、布林、jobConfig、混合、累計 | 新增反例 | 全拒絕，無嘗試。另在特徵交易鎖內擋下新增累計規則 |
| 多來源第二項同 Topic 升版，或嘗試建立後來源改變 | 新增反例 | 前者 0 嘗試，主動重新核對後穩定來源通過。後者 1 次 FAILED、0 個有效服務識別，未提交 |
| 新建拒絕提示 | 原泛用提示只要求檢查設定及權限 | 375 觸控、1366 鍵盤，繁中／簡中／英／日，兩個 409 各保留原選項和編碼，聚焦恢復提示，無自動重送或透傳原始錯誤 |

基線針對 3 個缺陷與 1 個暖機對照共 4 項，3 失敗、1 通過。修正後 JobOpsIntegrationTest 39、KafkaLaunchSnapshotServiceTest 1、FeatureIsolationIntegrationTest 指定 2，共 42 通過，0 失敗、0 略過。開發中合成瀏覽器初次少配資料源頁籤權限，補齊測試授權後曾發生一次錯誤焦點逾時，改為在提示掛載時聚焦。TypeScript 與 Vite 離線建置，保留既有大分包警告。修後 Edge 回環埠 61856 與 51539 完整重跑兩次，各 16 個攔截回應、0 筆轉發，均通過並關閉。

[手機留存](375-KAFKA_RETENTION_INSUFFICIENT.png) · [桌面留存](1366-KAFKA_RETENTION_INSUFFICIENT.png) · [手機來源](375-ATTEMPT_SOURCE_MISMATCH.png) · [桌面來源](1366-ATTEMPT_SOURCE_MISMATCH.png)

## 重跑

根目錄，JDK 17、Maven 3.9.6、既有離線依賴。實測用兩核心、單測試 JVM、空白 Maven settings 及獨立本機快取疊加唯讀依賴。

~~~powershell
mvn -o -B -ntp -pl platform-job-ops,platform-feature-center -am "-Dtest=JobOpsIntegrationTest,KafkaLaunchSnapshotServiceTest,FeatureIsolationIntegrationTest#automaticReplayUsesLaunchForWindowsAndRequiresAllLifetimeProofsToAgree+bindingSnapshotRejectsOmissionParserAndTopicDriftAndResetsOnlineOnRetry" "-Dsurefire.failIfNoSpecifiedTests=false" "-DforkCount=1" "-DargLine=-XX:ActiveProcessorCount=2 -Xmx448m" test
Set-Location platform-ui
npm ci --offline --no-audit --ignore-scripts --no-fund
node node_modules/typescript/bin/tsc --noEmit
node --input-type=module -e "import {build} from 'vite'; await build({envFile:false,build:{outDir:'dist',emptyOutDir:false}})"
# BDP_PW 可指向已安裝的 Playwright。須有本機 Edge。
node tests/job-replay-r151.browser.mjs
~~~

## 邊界

來源漂移以服務替身按時序切換解析結果，不宣稱兩個資料庫交易與外部 Flink 之間有原子鎖。最後一次校驗至遠端受理仍存在時間窗，現有 bootstrap 校驗仍必要。未做真實暖機、跨程序故障、伺服器全套回歸或權限變更。未證實所有歷史不足均能被 Kafka 快照辨識。
