# R193 · 折 U 草稿恢復可核對的換算與時窗

## 缺陷與修正

基線 `86cc5412629f8cdd7f0380cc697c00e6c620bc38`。R191 獨立驗收的 withdrawal.log 和 retry/withdrawal.log 兩次均見繁中 READY_FOR_DRAFT 後找不到 usd-scope。[原畫面](before-zh-TW-result.png) 直接保存自 R191 的 first-r72 合成證據。R186 編譯器用 missingDimension 判斷 Unicode 空白，舊 UI 只識別 currency.isEmpty()。本輪把新增單測套回基線兩個工具函式，重現預期 3 卻得到 null，其餘 4 組仍通過。

- [產生器](../../../platform-feature-center/src/main/java/com/bdp/feature/service/FeatureScriptGeneratorService.java) 用已儲存摘要中的來源、維度、交易方向、維表及欄位重建公式與完整 Groovy，精確比對，沒有執行腳本或重查當下資產。綁定描述未知則不背書。
- [草稿服務](../../../platform-feature-center/src/main/java/com/bdp/feature/service/FeatureOnboardingService.java) 只在待審範本、單一維表、原預檢有成功紀錄且無違規、Python 摘要相符、Groovy 完整相符時提供唯讀 fxReviewPolicy。既有 templateDigest 只涵蓋 Python，單獨無法排除已保存的 Groovy 改動。沒有資料庫、授權、審批或編譯語義變更。
- [審查工具](../../../platform-ui/src/utils/featureConfirmation.ts) 與[時窗判定](../../../platform-ui/src/utils/aiWithdrawalReview.ts) 仍檢查本機腳本變更、換算保護、匯率欄位、Python 衝突檢查、來源、正額出金、逐用戶 MAX 與整日範圍。新規則須有已知政策與相符結構，舊語法仍沿用原有檢查。未配對的新稿沒有政策時仍保守顯示一般審稿。審稿標記不代表匯率本身已核實，也不授權發布。

## 驗收

| 層級 | 操作及實測 |
| --- | --- |
| [前端反例](../../../platform-ui/tests/feature-ai-withdrawal-review.test.mjs) | 舊稿、新稿 3 日及再生成 7 日正常。無政策、不明政策、非待審、未通過雙預檢、自訂、誤用註解、缺少換算分支、缺維表、缺衝突處理、換匯欄位錯配、改稿、非整日與方向改變均不沿用專用摘要。完整前端單測 227/227，無跳過。 |
| [原 R72 瀏覽器驗收](../../../platform-ui/tests/ai-withdrawal-r72.browser.mjs) | [MockMvc 測試](../../../platform-server/src/test/java/com/bdp/server/AiFeatureDialogueTest.java#L1086) 原方法與逾時不變。四語各 3 個真實合成對話回覆，共 12 個，另各攔截一次 503。選來源後用平台規則編譯，3 日改 7 日重新核對、先前勾選清空、失敗留原文、切來源後舊摘要失效。1 test，0 failures/errors/skips，88.44 秒。 |
| [繁中 375×812](after-zh-TW-result.png) | 真輸入「最近3天用戶出金的最大折U金額」，首屏顯示最近合格出金日向前 3 個 UTC 日、正額、逐筆折算、無狀態篩選、USD/USDT=1 與缺率計 0 風險。[更正至 7 日](after-zh-TW-edit.png)。 |
| [簡中 375×470](after-zh-CN-result.png)、[日文 320×568](after-ja-result.png)、[英文 1366×768](after-en-result.png) | 透過內建範例建立相同口徑，風險提示與可見審稿均通過原斷言。 |
| [OpenSpec](../../../openspec/changes/ai-feature-dialogue/specs/deterministic-feature-compiler/spec.md) | 匯率及時間語義核對。openspec validate ai-feature-dialogue --strict 通過。 |

## 重跑和限制

在專屬新樹、空白 HOME / USERPROFILE、專用 TEMP、僅本機 hosts、本機既有離線 Maven 與 npm 快取、Java 17、Python 3.10、Edge 159 與 Playwright 下執行。Maven 只用內存 H2 測試設定，關閉排程及背景探測。以兩顆邏輯處理器執行。重跑需先將 NODE_PATH 及 R72_CHROME 指向本機安裝，將 node、Python 放入獨立 PATH。前端候選輸出 dist-r193 建置後整份移至本樹 dist，以下直接建置至同一位置。

```powershell
$env:AI_TEST_BUILD='dist'
$env:AI_TEST_EPHEMERAL='1'
$env:GOMAXPROCS='2'
Set-Location platform-ui
npm.cmd ci --offline --ignore-scripts --no-audit --no-fund
npm.cmd run build
node --test --test-concurrency=1 tests/*.test.mjs
Set-Location ..
mvn.cmd -o -B -ntp -pl platform-server -am '-Dtest=AiFeatureDialogueTest#withdrawalBrowser' '-Dr72.browser=after' '-Dsurefire.failIfNoSpecifiedTests=false' '-DforkCount=1' test
```

本輪最初隔離 HOME 未備妥 Edge 所需的 AppData 子目錄，啟動失敗。補齊後，重跑舊 dist 遇首輪回覆逾 6 秒，未走到舊 UI 的審稿斷言，故瀏覽器紅測採上述既有 R191 兩次實證。本輪配對版改用負荷較低的兩核，未改原測試。回環 UI 63323、橋接 50351，及先前嘗試的 57705、57693，收尾均無監聽。只有合成建立會話和送出對話可進入 MockMvc，模型替身遇呼叫即失敗。未測實機手機、MySQL、真實匯率、Flink 或發佈流程。未啟用任何主站服務。
