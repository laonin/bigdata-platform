# QA64 獨立測試發現與放行意見

2026-12-30 台北時間 · [驗收計畫與四小時記錄口徑](test-plan.md)

**調度連續性仍有兩項 P1 阻斷。** S1 在第 1 次嘗試的畫面混入第 2 次日誌，S2 在有空位時連續三輪漏派可執行的 B。F1、F2、F3 已通過本次離線複驗。正式環境是否漏跑、實際延誤多久、是否重複寫入均未驗證。

## 2026-12-30 20:38–20:41 複驗（台北時間）

|項目|離線結論|可核對結果|
|---|---|---|
|F1 續改|通過元件與 Java 規則層|模型停用，完整句後依序雙擊送出「修改為近30日」「修改为近30日」「改成近30日」。共 4 次 send，同 s1、來源 #1、結果庫 #2、rulesOnly=true。無前輪時三個短句均不觸發 requestsUsdCheck。Java 另驗「修改為近 30 日」，兩種 rulesOnly 均由 3 改為 30 UTC 日，原意圖仍是 3 日，MAX、WITHDRAW、user_id、amount、USD 和維表不變。|
|F2 新對話|通過元件層|一次點擊後 create 由 1 變 2，先清舊審核卡且沒有自動重送。下次雙擊完整句只有一筆 s2 請求。|
|F3 數字中插空白|通過函式與 Java 規則層|七種輸入為一般空格、換行、全形數字加全形空格、Tab、「三 0」、U+00A0、U+202F。localRule 皆拒絕，修改句仍送規則核對。Java 完整句與續改 × 7 種 × 2 模式共 28 次均 CLARIFY、無意圖，compact 均為空。合法「最近 3 天」「折 U」仍成功。|
|S1 日誌|**失敗，元件實測**|父頁停在 Attempt 1，第二次輪詢帶 after=1、attempt=0。回傳內容使畫面同時出現 A1 seq1 和 A2 seq2，父頁切換後才正常。兩次執行皆重現。|
|S2 候選截斷|**失敗，Java claim 與 H2 實測**|以既有 DispatchLedger.class 直接呼叫 claim，已確認截斷會阻止可執行任務取得派發記錄。結果如下。|

### S2 的位置邊界

每組全新 H2 2.2.224 記憶體庫，MySQL 相容模式，使用專案 V6 DDL。A 與 B 均 ACTIVE、已發佈 v1、maxParallel=1，同環境、同優先級、非批次 CRON，已到 ready_at。另有 1 筆 A 正在 RUNNING，有對應嘗試；容量 2。按較小 ID 在前插入 N 筆 A，再插入一筆 B。三次各自提交交易，傳入時間每輪加 3000ms，無實際睡眠或遠端派發。

|排在 B 前的 A 等候數|B 的候選序位（從 1 起）|B 三輪狀態|B 三輪累計嘗試數|各輪已用容量|
|---:|---:|---|---|---|
|255|256|每輪 DISPATCHED|1、1、1|2/2|
|256|257|每輪 QUEUED|0、0、0|1/2|
|257|258|每輪 QUEUED|0、0、0|1/2|

第 256 位仍能派發，第 257 位才是第一個被排除的位置。三組 A 等候數均未變。DispatchLedger.java 38–50 在檢查同任務並行限制前先取 256 筆，跳過後未補頁。建議保留既有排序及批次容量規則，掃到補滿空位或耗盡候選，避免重讀同一頁。通過要求三組首輪都僅新增一筆 B 嘗試，後兩輪不重複、A 不超限。

### 重跑

在專案根目錄執行。前端使用現有 Node v24.21.0 與 platform-ui/node_modules，TSX 僅在記憶體轉譯。Java 使用現有 JDK 17.0.10、專案 target/classes、<TOOL_ROOT>/maven/repo 內指定依賴。可用 --jdk、--repo 指定其他本機路徑。未讀取 Maven 設定。腳本只編譯本目錄中兩個測試類，停用註解處理、隱式編譯及 JVM 效能資料，工作暫存設在本目錄並於退出時釋放。H2 最後連線關閉即銷毀。

```powershell
$qa = 'docs/ux-review/independent-qa64'
$node = 'C:/nvm4w/nodejs/node.exe'
$env:NODE_DISABLE_COMPILE_CACHE = '1'
$env:NODE_OPTIONS = ''
& $node --test --test-name-pattern="^F" --test-reporter=spec "$qa/ui64.test.mjs"
& $node --test --test-reporter=spec "$qa/ui64.test.mjs"
& .venv/Scripts/python.exe -I -B -X utf8 "$qa/java64.py" rules
& .venv/Scripts/python.exe -I -B -X utf8 "$qa/java64.py" claim
```

[元件與函式測試](ui64.test.mjs) 的 F 組 3 項通過，含 S1 的整組為 3 通過、1 失敗。另執行既有 platform-ui/tests/feature-examples.test.mjs，7/7 通過。[Java 啟動器](java64.py) 可分開跑 [規則](Rule64.java) 與 [派發](Claim64.java)。當前 S1 和 S2 會以斷言失敗、退出碼 1 明示缺陷，修正後期望退出碼 0。Java 最小 classpath 沒有 SLF4J provider，出現 NOP 警告，判定依據是交易提交後回讀狀態及嘗試表。

**證據邊界**　畫面測試以 React 渲染器、合成回應與記憶體計時器執行，禁用 fetch。待審草稿為固定替身，30 日意圖由另一支測試直接驗證 Java 規則。未驗完整 API、模型、草稿儲存、歷史持久化或瀏覽器。S2 未啟動 Master、Worker、MySQL 或主站，未實際等候 4 小時。沒有建置主工程，未重新編譯產品類別，無法只憑時間戳保證二進位由目前源碼產出。

### 版本指紋

觀測期間 HEAD 從 `25d8cfd1c707e7459c723012d6d6b1994f01aee7` 變為 `96a31f0b2adb33162a3d6bec070f366a6edaac29`。後者核對時兩個 AI 前端檔仍有工作樹修改。20:42 核對提交 `2d6a71dd6e9e5f9ff567bdf430820b819ca58a83`，下列六個產品源碼檔的 Git blob 皆與實測工作樹相符。15 個 SHA-256 均已逐檔回驗。Java 啟動器亦會核對執行前後關鍵檔案是否改變。

```text
FeatureStudioPage.tsx     775313dbbb091c1520b1c019c6d90ceff9b4ffbe3534cfd3815c72ab6cfb075e
featureExamples.ts        728d45937c58261966c05ed7d0107e5e4f600d97925829934a39ecab33925024
RunLogs.tsx               5bf9228e4ebbd77c573da553bef8ae64c981b22d42006bdc0f59213c79ee701b
UsdWithdrawalRule.java    5de342a22e3351d67a2f353fdfd1163affed541612b34e126208287df97021aa
UsdWithdrawalRule.class   e69f5a0815a10881b229eb8c6ba1db9d144a3a4aa73186a95e17b4754045fa09
DispatchLedger.java       0f3cc5492eba9900e56872b449d3b89c7890101f98292a2d2436726ed8d42c8c
DispatchLedger.class      9911ecf7b6024a0012f15a7ca9da8c325706acd349fec96f7143dfca36cec4d1
RunStore.java             d41ebccafb334338b6840a63a8d8db718707f466639737b601492b026ca2369e
RunStore.class            9d3185f377f9f182bda62b031db9e0dc50278ce9dff26873d6dafaa370af0f22
V6__offline_scheduler.sql 0be4ebe94cfca5a891f6634b8d717a149f0efec119b25a36ff084917531d8f55
h2-2.2.224.jar            b9d8f19358ada82a4f6eb5b174c6cfe320a375b5a9cb5a4fe456d623e6e55497
ui64.test.mjs             f1436341a17f21eea4171a2be316a11041b14e0635df5dcf860b5444546577f8
java64.py                 e2d05981b62d14f1ab4cf57ea6a1fd94f0d1c6c8a8766f41ce002f84e6d2951f
Rule64.java               9666ce561d6d4bbb37196c3da30cca251fa9a78da6f6f331f121406edfabe571
Claim64.java              9ef61e632e47171caea3833b548ca96a3d8d38161952c9b5b2ac74d83b925730
```

## 歷史紀錄與其他風險（20:34 以前，F1／F2／F3／S2 以上方複驗為準）

工作樹 HEAD 25d8cfd，開發同時修改，非單一建置包。下列為 Git 檔案物件摘要前綴，行號對應觀察時點。20:31 與 20:32 複核 FeatureStudioPage.tsx cf5ed7ef31、RunLogs.tsx 7a7c1630c5、DispatchLedger.java 78bb17c8c2。後端 AiFeatureDialogueService 與 UsdWithdrawalRule 從 c7fb54f5／54413dd0 變為 35b87500／50e91da8，20:33 再讀續改及空白處理。前端早期僅 localRule 不匹配折 U，已看到新增的伺服器規則入口，故不將早期結果列為完整句失敗。

**實測** 指本次離線函式、React 元件、模擬單測或記憶體 SQL，逐項限定層級。**既有證據** 引用前輪紀錄。**靜態風險** 依源碼推導。**待驗** 仍需同版整合或授權環境證明。未操作瀏覽器、站點、外部服務、真實資料或憑證，初測未跑 Maven、建置、Java 測試或真模型，未執行四小時觀察。

### 20:34 中途複驗

開發中 FeatureStudioPage.tsx 更新至 76fb9dbb7c。沿用 F1 相同 READY_FOR_DRAFT 替身和雙擊步驟。**F1 部分修復，仍為 P1**。「改成近30日」已在 s1 新增一次 rulesOnly=true，無提示錯誤。改用「修改為近30日」則仍為 Review rule，send 總計只有首輪一次，出現格式不符及輸入已變兩條提示。1144 行前綴匹配「改」漏掉「修改」，後端 PERIOD_EDIT 明列「修改為／修改为」。補兩種字形與同義改期的前後端共用案例。**F2 元件複驗通過**，建立次數 1 → 2，提示開始新會話，舊 usd-scope 消失。真實歷史持久性與 30 日草稿內容待驗。最後一次更新僅重跑這些元件案例。

### 重現與通過口徑

**F1 · P1 · 初測，無模型時無法只改期間**

- 在 platform-ui 以 react-test-renderer 掛載 FeatureStudioPage、I18nProvider、PermissionContext。授予 AI 頁籤、view、dialogue 及 draft 的 API 與按鈕，單一 ACTIVE 已驗證 Kafka #1 和 Doris sink #2。狀態回傳模型停用，會話清單為空，create 回 s1。所有 API 為記憶體替身，fetch 禁用。首輪模擬 READY_FOR_DRAFT、草稿 #64、platform-rule、3 日、MAX／WITHDRAW／user_id、匯率 #3。
- 送「最近3天按用戶統計出金最大折 U 金額」，連點兩次只錄到一次 send，rulesOnly=true。輸入「改成近30日」，按鈕由 Check USD rule 變成 Review rule。點擊後 send 仍為一次，顯示只支援兩個本地格式及輸入已變的提示。換成首輪澄清回應也沒送出，該對照不要求一定能改稿。
- FeatureStudioPage.tsx 1141–45、1225–29 只看本句換算關鍵字，沒有走伺服器的 PERIOD_EDIT。UsdWithdrawalRule.java 36、104–111 支援同條件改期。使用者需整句重打，容易改錯口徑。建議同綁定且前輪為有效折 U 草稿時，把期間編輯送規則核對。通過要求同 s1 僅新增一次規則請求，30 日之外的維度、事件、匯率與結果表不變。換綁定或有歧義須明示澄清。

**F2 · 原 P1 · 初測，新對話可點卻保留舊會話**

- 接 F1 點 ai-new-chat-btn，disabled=false。建立次數仍為 1，原輸入「改成近30日」、舊 usd-scope 及兩條提示都在。FeatureStudioPage.tsx 1761–62 容許 allowLocal 顯示按鈕，781–83 卻因 !canChat 直接結束。使用者可能在舊上下文繼續。建議無模型也提供明確的新會話，保護未存修改。通過要求清楚切至空白狀態，下一次完整句不使用 s1，原稿可由歷史找回，失敗有原因。

**S1 · P1 · 實測，重試瞬間日誌被歸錯次**

- 以 tests/offline.test.mjs 的 TSX 載入方式掛載 RunLogs，固定 #64 v1 RUNNING、attemptNo=1，替換 offlineApi.logs 與計時器。按 RunStore.java 85–91 模擬 attempt=0 指向當下最新次。第一次只有 A1 seq1；父頁尚未更新時服務端切到 A2，有 seq1、seq2，觸發一次輪詢。
- 實際請求 (after,attempt) 依序 (0,0)、(1,0)、(0,0)。第二次畫面標為 Attempt 1，內容卻是 A1 seq1 和 A2 seq2，漏掉 A2 seq1。父頁更新到第 2 次後才顯示正確的兩行。RunLogs.tsx 22–52 使用動態最新次與前次游標，useOffline.ts 87 另按 5 秒刷新。取消確認或 SQL 部分執行訊息可能被誤讀。未證明持久日誌污染。
- 建議有嘗試號即明確傳入，無嘗試先等待，換次清游標並丟棄晚到頁。通過要求每一幀標籤、行、取消證據均來自同一次，手選歷史不跳回最新，強制回應倒序也不串行。

**S2 · 初測僅驗查詢，已由上方 H2 實測補證**

- 取 RunStore.java 22–25 的 SELECT 和 DispatchLedger.java 38–43 的 pending 原查詢，在 Python sqlite3 :memory: 建最小同名表。環境與任務 ACTIVE，A 有 1 筆 RUNNING，前方 N 筆 A 和末筆 B 都是同優先、已到期、非批次 CRON QUEUED。N=255／256／257 均返回 256 筆，B 入選依序為是／否／否。
- 設容量 2、A 最大並行 1，44–57 行在截斷後才跳過滿額任務，沒有補讀下一頁。若前方持續滿額，可能空著容量仍不派 B。未執行 Java claim 或 MySQL。建議按穩定排序分頁補足可派名額，保留批次配額。隔離驗收三種 N 下 B 均在有空位的首輪只派一次，A 不超限。

**S3 · P1 · 靜態風險，缺席上游遮蔽已知失敗**

SlotPlanner.java 76–102 遇第一個缺槽或非終態就返回等待。將同一業務時間的兩條有效依賴設成 [缺槽, FAILED] 和反序，推導前者等待、後者 SKIPPED。若前者一直缺席，運維看不到已確定的失敗。建議先掃描所有有效上游，終態失敗優先，列出失敗上游、槽與原因。通過要求交換順序結果相同，無失敗且未齊才等待，全部成功且基表就緒才釋放。

**F3 · 初測期間數字被空白拼接，已於本次複驗通過**

原幣 localRule 實測「近3 0天按用戶統計出金最大金額」得到 30 天。折 U 版相同空白在元件實測送出一次 rulesOnly 請求。後端 UsdWithdrawalRule.java 45–48 全部消空白再匹配，推導也可能當成 30，未驗實際產稿。建議數字間空白先要求確認，保留「近 3 天」「折 U」正常輸入。通過要求 3 空格 0、跨行數字都不靜默合併。

**F4 · P1 · 靜態風險，匯率精度可能改變最大值**

FeatureScriptGeneratorService.java 313–340 及 LookupContext.java 32–45 保留 BigDecimal 至乘後再取 8 位。FxSql.java 的 join 和 amount 先轉 DECIMAL(38,8)。用合成匯率 0.000000004、金額 100000000，Python Decimal 算術對照為 0.40000000 與先捨入後 0。再加同戶 USD 0.20，兩種最大值會不同。FxParityTest.java 109–110、183–184 的表限定 8 位。需先核准輸入是否可能超過 8 位，若不可達則降級。通過要求一致拒絕超精度或統一乘前與乘後精度，兩路同戶同值。沒有實跑引擎。

**J1 · P1 · 函式實測，作業狀態與重建資格矛盾**

合成 status=RUNNING、activeAttemptId=null、無 attemptStatus。ComputeJobsPage.tsx 349 與 ClusterOpsPage.tsx 187 的顯示式得到 jobs.statusRunning；jobContracts.ts 6–17、34–44 得 NONE、idle、canUseJob(job,true)=true。改成 ID=3 但仍缺嘗試狀態則為 uncertain、false。風險是重建入口與列表給出相反指引，未證明後端會受理。建議矛盾資料標記待核對，核清前停用重建，展示最後回報。通過要求兩頁及特徵入口一致，舊版缺欄位與明確 null 分別測試。

**O1 · P2 · 函式實測，舊探針被當成新樣本**

measurements.ts 27–30、ClusterOpsPage.tsx 184–85。合成 00:00 UTC 900ms 和 04:00 UTC 10ms，sample 回傳 04:00 的 455ms。可能掩蓋恢復或惡化。建議依同一批次計算，混批則標明範圍與有效數。通過要求明確區分單點刷新與同期平均。

## 回歸紀錄與覆蓋差額

指定 D 槽 node.exe 不存在，改以 C:/nvm4w/nodejs/node.exe v24.21.0。在 platform-ui 兩次執行下列命令，均 110 通過、0 失敗／跳過，耗時 5890.1519、5203.8196 ms，不合併計數。第二次仍有 6 次 React 卸載 ReferenceError: window is not defined，關聯 tests/offline.test.mjs 56–65 清全域與 RunLogs.tsx 49 清計時器。P2 建議所有 root 卸載後再還原全域，通過要求零卸載警告。此項與 S1 分開。

```text
node --test --test-reporter=spec tests/access.test.mjs tests/feature-examples.test.mjs tests/knowledge.test.mjs tests/offline.test.mjs tests/review-contracts.test.mjs
```

專案 .venv Python 3.10.10，以 -I -B -X utf8、工作目錄 offline-backfill-runner、sys.path.insert(0,'.') 選 test_offline_sql.SqlContractTest 9 項，9 通過，0.677s。選取 test_offline_sql.py 物理身分、寬授權拒絕、跨庫限制、Hive 取消及未確認、Doris 中斷訊息、關聯取消、SQL 中斷狀態、受限 OLAP 身分。均為替身或純邏輯。

另以 Node 直接匯入源碼，原幣日數 1–366 × UTC 午夜前後各 1ms 與整點共 1098 組，邊界拒絕與 A=36、B=7 零差異。此為原幣試算。Worker 年齡 −5001、−5000、60000、60001ms 得 ahead、recent、recent、stale，不能推論計算作業心跳。

|其餘模組|本次離線實測|仍待驗|
|---|---|---|
|資料來源|offline/model.ts developmentSource 同環境未映射保留 UNMAPPED，換環境、結果庫、未驗證都拒絕|真實跨頁、撤權與保稿|
|數據瀏覽|dorisSqlEditor.ts 解析含引號分號的雙 SELECT，全選拒絕，選取與游標均得第二句。既有前端測試覆蓋亂序|真引擎結果與手機鍵盤|
|平台管理|policy.ts canAct 日誌權限以無、僅 API、僅按鈕、兩者得 false／false／false／true。access 測試含撤權晚回與環境合併|伺服器實際拒絕與審計|

**既有證據**　[R63 獨立驗收](../independent-review-r63.md) 記錄原幣六句成功、兩個限制澄清、冷啟 25.328 秒，#13／#14 當時 RUNNING 但心跳停在台北 19:35。[R63 矩陣](../r63/matrix.md) 調度為空目錄，手機為縮窗。上述均不能證明目前狀態、折 U 正確性或四小時連續性。[4.3](../../../openspec/changes/track-platform-quality-acceptance/tasks.md) 與 [9.4](../../../openspec/changes/offline-task-scheduler-and-fine-grained-rbac/tasks.md) 保留待驗。
