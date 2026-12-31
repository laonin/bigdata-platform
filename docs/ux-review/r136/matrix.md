# R136　只儲存、確認與重回補已核對的版本

2026-12-31。獨立 detached 工作樹基線 `f7d96346980739cd68009f2002abec35e985b6cd`。範圍限特徵草稿、審核、確認及既有特徵重回補。保留 R133 撤銷與 R135 外層導覽區域。未整合 R123。

## 使用者與驗收依據

業務審核者檢查最近 3 日出金最大折 U 金額，另一位編輯把同一份草稿改成 7 日。若照第一份畫面核准卻寫入第二份摘要，知識查詢與下游計算會使用未審口徑。回補人員根據 v1 填入的截止時間，也不能未重閱就用來替換 v2 的基線。

- [人工確認和雙腳本審核](../../../openspec/changes/realtime-feature-platform/specs/ai-feature-onboarding/spec.md)要求展示核心邏輯與程式，再得到明確批准。
- [對話審核介面](../../../openspec/changes/ai-feature-dialogue/specs/ai-dialogue-ui/spec.md)要求舊稿失效時停止確認。[特徵啟用與回補](../../../openspec/changes/unify-data-development-workspace/tasks.md)第 60 組要求區分作業、確認與重回補。
- 依專案 `.agents/skills/bdp-product-review`、[工作流程檢視](../development-workflow-review.md)檢查使用者實際審閱的物件、返回與重試。對照本庫 [FeatureOnboardingService](../../../platform-feature-center/src/main/java/com/bdp/feature/service/FeatureOnboardingService.java) 已有的特徵鎖定讀取與版本校驗。未連外查詢或呼叫模型。

## 先重現，再驗收

唯讀複製 R132 的 `AiCandidateR132IT.java` 和隔離 runner，在修改產品前跑原案例。Maven 126.8 秒，8 案中 5 通過、3 失敗、0 錯誤、0 跳過，網路攔截計數扣除自檢為 0。失敗值取自 MockMvc 以及 H2 查回。轉成 [AiCandidateR136IT](../../../platform-server/src/test/java/com/bdp/server/AiCandidateR136IT.java) 後保留原正例並加強反例。

| 反例 | 原始結果 | 修正後 |
|---|---|---|
| r1 預覽 259200 秒，另一編輯存成 r2 604800 秒，再送 r1 確認 | 200，特徵 604800 秒，知識 1 筆 | 409，特徵與知識均 0 筆，草稿仍 r2 |
| 用 3 日 Groovy 修改已更新的 7 日稿 | 200，升 r3，舊 Groovy 和新 Python 可一同入庫 | 409，仍 r2，兩份腳本與摘要均維持 7 日，未建立特徵與知識 |
| v1 先完成一次重回補到 v2，再送保留的 v1 舊截止值 | 200，退回舊截止值，特徵和知識升 v3 | 409，兩者均 v2，截止值仍為較新的值 |
| 沒帶版號、0、負數、小數、字串或超出整數範圍 | 基線沒有此契約 | 測試涵蓋缺漏與非法值。400，沒有覆寫或消耗草稿 |
| 兩個編輯、兩次確認、確認對編輯、兩個重回補 | 新增可重跑競態 | 每對 MockMvc 請求由同一屏障放行，恰有 1 次 200、1 次 409，檢查勝出內容、單筆數量與知識版本 |

## 寫入契約

| 方法 | 必填 JSON 正整數 | 缺漏或非法 | 過期 |
|---|---|---|---|
| PUT /api/v1/features/draft/{draftId} | expectedRevision | DRAFT_REVISION_REQUIRED | DRAFT_REVISION_CONFLICT |
| POST /api/v1/features/draft/{draftId}/confirm（含 dryRunBackfill） | expectedRevision | DRAFT_REVISION_REQUIRED | DRAFT_REVISION_CONFLICT |
| POST /api/v1/features/{id}/rebackfill | expectedVersion | FEATURE_VERSION_REQUIRED | FEATURE_VERSION_CONFLICT |

- 使用原有 revision、version，無遷移。草稿儲存、預覽、正式確認在交易內鎖定該草稿後比對，同一列的編譯寫入和未確認草稿清除也採鎖定讀。特徵依原順序鎖定環境、作業與特徵，在變更綁定、回收租約、重編譯及派發前核對版本。保留既有權限、所有者、環境、已確認、目標檢查、工作租約與重複代碼拒絕。
- AI 和手動頁把版號綁定畫面中的草稿。腳本有改動時先儲存為新修訂並要求重審，該次點擊不會接著確認。草稿衝突時保留編輯，手動載入可對照新版摘要與兩份腳本。讀取失敗不清稿，必須明確選擇放棄本機修改才載入新稿，回到預覽模式。清單與抽屜都使用原版本，過期後唯讀保留舊截止值，更新後明確清除舊輸入才能繼續。
- 未升級的寫入端將收到 400。同步調整兩處 Python 呼叫端與對應合成測試。沒有自動換成最新版本重送或自動合併。未變更資料庫、共用版面或共用語系檔。

## 實測結果

- Maven 離線，最後一輪 270.4 秒，106 項，失敗、錯誤、跳過均為 0。專項 13、特徵隔離 82、對話選測 2、檢視與對帳 5、審核門檻 1、權限選測 3。H2 新建空庫正常初始化，隔離自檢以外的連線或監聽攔截計數 0。
- 中途曾在同一個 JVM 內跨 Spring context 共用合成 H2，升級步驟試圖探測前一套測試的假叢集，9 次均被 JVM 攔截。直接停用該步驟會使新庫停在維護鎖。最終逐類使用新 JVM 與記憶體庫，維持原本的正常初始化及網路阻擋，沒有放行探測或跳過維護檢查。
- UI TypeScript、Vite 建置通過，Vite 仍有壓縮後分塊超過 500 kB 的警告。前端單測 53 項全過，含缺版號時零 fetch。Python 合成呼叫端單測 1 項通過，未執行上線流程。
- Chrome 英文 1366 × 768 鍵盤、繁中 375 × 812 觸控模擬。舊版兩次 POST（預覽、確認）均缺 expectedRevision。修正後各執行 13 個帶版本的模擬請求，計數只包含編輯、預覽、確認及重回補。AI 依序檢查 r1 預覽及確認過期、讀取 r2 重審、編輯衝突、讀取 503 留稿、重閱 r3、儲存至 r4、另行預覽及確認。手動草稿檢查 r1 儲存、r2 預覽與衝突。抽屜檢查 v1 截止值保留、明確改用 v2、再次提交。清單檢查 v3 過期。缺版號停用按鈕，不增加請求。
- 原版靜態站 127.0.0.1:55558，最終靜態站 127.0.0.1:62728，已關閉。測試不使用既有瀏覽器狀態。Desktop 使用 Enter，手機使用 tap，均檢查頁面寬度及未捕捉錯誤。

| 畫面 | 桌面 | 手機 |
|---|---|---|
| 修正前沿用舊確認 | [接受](evidence/before-en-1366-accepted.png) | [接受](evidence/before-zh-TW-375-accepted.png) |
| 修正後拒絕舊確認 | [衝突](evidence/after-en-1366-conflict.png) | [衝突](evidence/after-zh-TW-375-conflict.png) |
| 讀取新版，保留本機編輯 | [對照](evidence/after-en-1366-retain.png) | [對照](evidence/after-zh-TW-375-retain.png) |
| 手動草稿 | [留稿](evidence/after-en-1366-manual.png) | [留稿](evidence/after-zh-TW-375-manual.png) |
| 重回補 | [截止時間](evidence/after-en-1366-rebuild.png) | [截止時間](evidence/after-zh-TW-375-rebuild.png) |

## 受控重跑

在專用樹根目錄開 PowerShell 7，以 Node 24、本機 Chrome、Python 3.10、JDK 17 和 Maven 3.9.6 執行。例示遮罩 3072 對應本機第 10、11 號邏輯處理器。其他機器請指定兩個可用核心。只使用離線依賴。

```powershell
(Get-Process -Id $PID).ProcessorAffinity = 3072
python -I -B -S docs/ux-review/r136/mockmvc.py <TOOL_ROOT>/jdk/jdk-17.0.10 <TOOL_ROOT>/maven/maven-3.9.6 <TOOL_ROOT>/maven/repo 'FeatureIsolationIntegrationTest' 'AiFeatureDialogueTest#multiTurnRevisionCompilesAlignedBucketAndFxSemanticsAndInvalidatesStaleDraftOnClarify+sameCodeRejectsEvenDryRunWithoutChangingTheExistingFeature' FeatureReviewGateAndBackfillTest FeatureInspectionAndReconciliationTest 'R136AuthMockIT#operatorTemplateAndAdminCustomScript+operatorRebackfillRejectsInvalidPersistedDigestsAtHttpBoundary+scopedWorkloadAndTransactionalAcksRejectStaleFailures'
python -I -B -c "import sys,unittest;sys.path.insert(0,'.');unittest.main(module=None,argv=['unittest','scripts.tests.test_bdp_http_client.ClientTest.test_worker_dispatch_task_id_and_executor_correlation_gate'])"
New-Item -ItemType Directory -Force target | Out-Null
$env:npm_config_offline='true'
$env:npm_config_userconfig="$PWD/target/blank"
$env:npm_config_globalconfig="$PWD/target/blank2"
Set-Content -Encoding ascii $env:npm_config_userconfig ''
Set-Content -Encoding ascii $env:npm_config_globalconfig ''
$env:BDP_PW="$env:LOCALAPPDATA/npm-cache/_npx/a8a7eec953f1f314/node_modules/playwright"
Set-Location platform-ui
npm.cmd ci --offline --ignore-scripts --no-fund --no-audit
node node_modules/typescript/bin/tsc --noEmit
node --test --test-concurrency=1 tests/feature*.test.mjs tests/review-contracts.test.mjs tests/access.test.mjs
node --input-type=module -e "import {build} from 'vite'; await build({envFile:false,build:{outDir:'dist'},logLevel:'warn'})"
node ../docs/ux-review/r136/browser.mjs after
```

單跑 13 案只需保留 Python runner 及前三個路徑參數。基線複現使用原本 R132 測試與原 runner 的副本，UI 的 `before` 參數只適用於原基線 dist。瀏覽器測試自行開關隨機回環埠，截圖會寫入本輪 evidence 目錄。

## 邊界

- 每類測試獨立 JVM、純記憶體 H2、合成作業與替身，JVM 禁止網路連線與監聽。授權套件以暫時副本改為 MockMvc，沒有啟動原隨機埠 servlet 容器。未執行真實上線、外部回補、實際模型或外部服務。
- 未驗證 MySQL/InnoDB 實機鎖等待、多節點負載、實機觸控、完整全庫測試或四小時長測。瀏覽器以攔截 API 驗證請求和介面，資料庫副作用由另一套 MockMvc 驗證。版本比對保護的是已審物件，不推測腳本語義正確，也不阻止使用者重新審閱最新版本後明確選擇較早截止時間。
- 本機輸入保留於當前頁面的編輯流程。沒有新增跨裝置、關閉頁面或撤權後的草稿保存機制。
