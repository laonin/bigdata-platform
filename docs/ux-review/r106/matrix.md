# R106　即時特徵 AI 對話的模型傳送確認

父提交 `04290177d217dd9c2666029ebb75a923a2eeda52`。對照 Carbon 29、[AI 特徵 OpenSpec](../../../openspec/changes/realtime-feature-platform/specs/ai-feature-onboarding/spec.md)。本輪範圍為即時特徵 AI 對話、快速切換和模型設定。未修改 SQL 助手、共用權限或其他頁面。

## 重現與操作

1. 即時特徵 → AI 對話 → 展開模型。選擇模型及開啟模型配置，檢視目前環境與目的地。合成 Ollama 使用非回環位址，舊介面固定寫「本地 Ollama」。舊版按 Ctrl+Enter 後，替身立即記錄一次建立對話和一次含模擬 SQL 的輪次 POST。
2. 選事件來源與結果庫，輸入一般生成請求並送出。新頁在可能外送或目的地未核實時先列出模型、環境、來源和資料範圍。按 Esc 或取消保留文字。改選來源後重新送出需再確認。選「僅允許這次」才繼續。後續輪次不繼承同意。
3. 在合成匯率映射齊全時，輸入「我需要统计最近3天用户出金的最大折U金额」。即使可用模型標示可能外送，一輪即由平台規則出稿，無模型確認。R102 同代碼衝突與 R95 補充撤銷繼續生效。

## 送出路徑與證據

| 操作 | 程式行為 |
| --- | --- |
| 查狀態與模型 | GET /ai/status、/ai/models 可能探測已配置的服務，包含非作用中服務。一般狀態探測不帶對話。原有 localOnly 來自供應器的回環判斷或 SPI 宣告。endpointSummary、供應商名稱與模型名稱都不是目的地證明。 |
| 快速切換、測試與儲存 | 讀取管理設定後以環境和 optVersion 校驗。快速切換會更新該環境的特徵 AI 並驗證連線。設定 POST /ai/config/test 及要求驗證的 PUT /ai/config 可能發出模型目錄請求或固定的 ping 探測，不附對話。切換設定檔或編輯端點後須重新取得適用的狀態。 |
| 送出輪次 | POST /ai/sessions 只建立會話。POST /ai/sessions/{id}/turns 把本輪內容送至平台。伺服器先檢查知識庫直接回答、成功條件和出金規則。命中直接處理，不組裝模型提示。只有其餘分支可進入 chatStructured。 |
| 可能送至模型 | buildPromptMessages 包含本輪全文、同綁定的近期問答及回覆狀態、既有意圖、語系、系統指令及輸出格式。既有意圖移除 sinkDatasourceId、storageType 和 targetTable。近期不代表全部歷史。 |
| 其他隨附內容 | serializeApprovedMetadata 會加入 Kafka 來源代碼、表、候選維度和核准欄位，HBase 表、鍵規則、欄族及限定詞，Doris 庫表與來源代碼。知識庫摘要最多 20 筆，含特徵代碼、名稱、維度、指標、窗口及狀態。未見此分支自動查詢樣本資料列或抓取 SQL 編輯器內容。使用者貼入的 SQL、樣本或敏感文字可能隨本輪及歷史送出。 |

[服務分派與提示組裝](../../../platform-feature-center/src/main/java/com/bdp/feature/ai/service/AiFeatureDialogueService.java) · [供應器綁定](../../../platform-feature-center/src/main/java/com/bdp/feature/ai/provider/FeatureLlmProviderRouter.java) · [前端操作](../../../platform-ui/src/pages/FeatureStudioPage.tsx)

## 驗收矩陣

| 反例或路徑 | 結果 |
| --- | --- |
| 非回環 Ollama 與回環 OpenAI 相容服務 | 依伺服器分類分別顯示可能外送、伺服器回環。快速切換更新一次合成設定，不附帶輪次，確認過的回環路徑不多問。 |
| 缺目的地且 localOnly=true | 顯示未核實，仍需確認。編輯設定端點、改供應器均不沿用舊探測。未核實者不能據名稱當成本機。 |
| Ctrl+Enter、Esc、按鈕取消 | 焦點先在取消，Esc 回輸入框。新對話 POST 0 次，輪次 POST 0 次，前後空格和換行均保留。切換來源及變更文字重新核對。 |
| 單輪確認、版本衝突 | Tab → Enter 確認。替身收到當次環境、版本、模型、對話、輪數及來源綁定。下一輪再次詢問。模擬 412 保留文字，無自動重送，重試仍可取消。 |
| 伺服器未核實供應器 | H2 + MockMvc 原句直接出稿。一般要求缺同意及 10 種缺欄位各回 412，模型呼叫總數 0。完整同意後替身收到一次含合成文字與核准欄位的提示，刻意回非法 JSON，預期 502，未寫入該輪。 |
| 原句、同代碼、成功條件 | 使用 R106 建置及可能外送的狀態替身，R102、R95 原腳本各跑四語。原句一輪 READY_FOR_DRAFT，providerId 為 platform-rule，未帶同意且 rulesOnly=false。核對衝突、唯讀檢視、補充與撤銷通過。 |

## 畫面

| 語言與視窗 | 舊設定 | 舊直接送出 | 新設定 | 新確認 | 新取消 |
| --- | --- | --- | --- | --- | --- |
| zh-TW 375×812 | [舊設定](images/before-zh-TW-settings.png) | [直接送出](images/before-zh-TW-sent.png) | [新設定](images/after-zh-TW-settings.png) | [確認](images/after-zh-TW-confirm.png) | [取消](images/after-zh-TW-cancel.png) |
| en 1366×768 | [舊設定](images/before-en-settings.png) | [直接送出](images/before-en-sent.png) | [新設定](images/after-en-settings.png) | [確認](images/after-en-confirm.png) | [取消](images/after-en-cancel.png) |
| zh-CN 375×812 | [舊設定](images/before-zh-CN-settings.png) | [直接送出](images/before-zh-CN-sent.png) | [新設定](images/after-zh-CN-settings.png) | [確認](images/after-zh-CN-confirm.png) | [取消](images/after-zh-CN-cancel.png) |
| ja 320×568 | [舊設定](images/before-ja-settings.png) | [直接送出](images/before-ja-sent.png) | [新設定](images/after-ja-settings.png) | [確認](images/after-ja-confirm.png) | [取消](images/after-ja-cancel.png) |

[舊模型選擇](images/before-zh-TW-selection.png) · [新模型選擇](images/after-zh-TW-selection.png) · [未知](images/after-zh-TW-unknown.png) · [回環](images/after-zh-TW-local.png) · [衝突](images/after-zh-TW-stale.png)

## 實際結果與測試埠

- Vite 建置、TypeScript、15 項特徵測試、3 項模型設定與四語契約測試、OpenSpec strict 通過。Maven 離線指定測試 73 項通過，含 ModelDestinationTest 1、UsdWithdrawalRuleTest 48、FxParityTest 2、AiFeatureDialogueTest 22。瀏覽器橋接已包含在 JUnit 內，不另加總。
- R106 前後、R82 慢回應與重試、R102 防重及 R95 撤銷各通過繁中 375、英文 1366、簡中 375、日文 320。R102 與 R95 首次回歸及最後建置重跑均通過。R82 使用明示為本機的合成 SPI 狀態，R102 與 R95 使用可能外送的合成狀態。另有 AI workspace 腳本更新受控回環替身，因依賴其既有站點資料，本輪未執行。
- 18182 初查未見監聽，獨占綁定時出現衝突，後續確認已有監聽。未向它發請求或中斷程序。全程使用 127.0.0.1 隨機埠。前測 65003，首次後測 49654，回歸橋接 52147、靜態站 50502 與 53893。最後重建後 R106 為 60648、R82 為 51115、R102 為 58278、R95 為 54410，橋接 58272。結束後上述測試埠均無本輪監聽。

## 保護邊界

- 伺服器用推理所綁定的同一份設定判定第一站。原生兩種介面依端點判斷回環或可能外送。無法辨識時為 UNKNOWN。其他 SPI 只有明示 isLocalOnly 才標示本機。回環不能保證模型服務不再轉送，未核實網路歸屬、資料駐留或供應商保留政策。沒有自行推定企業內網為安全。
- UI 僅以提示辨認可能命中平台規則的語句，沒有因此授權呼叫模型。若未命中而實際路由需要同意，平台可先收到請求，但在呼叫模型前會拒絕並要求重新核對。一般生成取消時沒有建立會話或提交輪次。平台仍按既有設計保存已提交的對話。
- 非回環或未知路由要求該次請求附上明示同意及匹配的環境、版本、供應器、模型、目的地類別、會話、輪次、來源、結果庫與作業。既有客戶端若未附同意，這類請求將收到 412。沒有永久記住同意。UI 以本輪文字及上下文使待確認畫面失效。此機制無法證明任意自訂客戶端確有使用者點擊，也不是一次性簽章或併發請求去重服務。
- 這輪未新增全平台外送白名單、跨模組啟用策略或發布能力。未驗真實模型、連線設定、SQL 助手、真手機、所有瀏覽器、全專案整合或實際外送。所有頁面為 Chrome 模擬，375 和 320 開啟觸控。只測本機合成替身、合成設定及獨立記憶體 H2，沒有開發代理、外網或部署。

## 離線複跑

需本機已備好 JDK 17、Maven 快取、Python 3、Node、UI 相依套件、Chrome 與可由 NODE_PATH 解析的 Playwright。從本輪工作樹根執行。[瀏覽器案例](../../../platform-ui/tests/ai-disclosure-r106.browser.mjs) 會自行啟停靜態站，拒絕跨來源流量。前測使用父提交產品碼配本輪測試腳本與隔離站輔助檔，將 disclosure 腳本參數改成 before。其餘為本輪後測。

```powershell
$env:OPENSPEC_TELEMETRY='0'
$env:AI_TEST_EPHEMERAL='1'
$env:AI_TEST_BUILD='r106'
Set-Location platform-ui
node --input-type=module -e "import {build} from 'vite'; await build({envFile:false,build:{outDir:'dist-r106'}})"
node node_modules/typescript/bin/tsc --noEmit
node --test tests/feature*.test.mjs
node --test --test-name-pattern='AiModelConfigModal|four locale dictionaries' tests/review-contracts.test.mjs
node tests/ai-disclosure-r106.browser.mjs after
node tests/ai-recovery-r82.browser.mjs after
Set-Location ..
mvn -o -pl platform-server -am "-Dtest=ModelDestinationTest,AiFeatureDialogueTest,UsdWithdrawalRuleTest,FxParityTest#withdrawalDaysEndAtEachKeysLatestEligibleEvent+maximumUsesConvertedAmountPerEventBeforeAggregation" "-Dr72.browser=r102-after" "-Dsurefire.failIfNoSpecifiedTests=false" "-Dfile.encoding=UTF-8" test
openspec validate realtime-feature-platform --strict --no-interactive
```

Maven 中 R102 與 R95 由測試橋接傳入系統分配的埠與合成資料來源 ID。截圖位置為 target/r106、target/r82、target/r102 及 target/r95。
