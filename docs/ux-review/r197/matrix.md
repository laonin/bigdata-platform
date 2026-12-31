# R197 AI 審稿的 UTC 分桶範例

本地基線 79722b3 已含 R187、R188，先後套入 R193 及 R192。另見 [日窗轉分鐘的規則修正](conversation.md)。本輪採用 Neon 提供的 utcWindowExample.ts 與六個時間測試，未改計算公式或重跑模型評測。

## 顯示條件

服務端只在待審的 AI 滾動模板通過預檢、Python 摘要與腳本相符、分桶可整除、Groovy 重建相符時回傳 reviewedUtcBucketMs。匯率模板沿用 R193 整體核對。前端核對來源、草稿、修訂、編輯狀態及實際桶長。欄位缺失、腳本已改、確認失效或無從確定時隱藏。僅顯示用途，不參與確認或執行。

假設最後一筆合格事件在 2026-12-31 12:34:56 UTC。3 個 UTC 日的範例從 12-29 00:00:00 開始，精確 72 小時會從 12-28 12:34:56 開始。展開不呼叫 API。畫面仍可讀到零匯率風險、核對原始腳本及變更條件，示例不代表線上資料或執行時間。

## 回歸

- 第一次配對測試切換來源後，原審稿仍存在。等到原 6 秒逾時仍未移除。診斷確認目前來源已經變為 #9001 且登記按鈕停用。新舊審稿的 React 同層識別值重複，改為獨立的時間範例識別值，移除臨時等待，保留原有立即斷言並增驗範例也消失。
- 前端 TypeScript 及 Vite 建置成功，既有大型分包提示。Node 234/234，含六組分桶邊界與元件拒絕過期、缺標記、改碼、非滾動、無效或不符期間。OpenSpec strict 通過。
- 最終配對回歸成功。H2 + MockMvc + Edge 在繁中 375×812、簡中 375×470、英文 1366×768、日文 320×568 分別覆核 3 日及 7 日、點按或鍵盤開關、503 保稿、切換來源後即時移除舊審稿與範例。未按確認登記。UI 與橋接埠 64662、64647 及前次暫存埠已無監聽。
- 32 項規則及 6 項對話測試全部通過，涵蓋 UTC 分鐘、小時、日桶、改口、澄清、跨輪原幣與不支援時長。未用真實手機、業務資料或模型。新舊版混用時缺少核對欄位會隱藏範例。

[繁中](after-zh-TW-example.png) · [簡中](after-zh-CN-example.png) · [English](after-en-example.png) · [日本語](after-ja-example.png)

## 重跑

需本地離線依賴、JDK 17、Python 3、Node 24、可解析的 Playwright 和 Edge。使用 H2 測試設定，主機不接入業務服務。

```powershell
Set-Location platform-ui
npm.cmd run build
node --test --test-concurrency=1 tests/*.test.mjs
Set-Location ..
$env:AI_TEST_BUILD='dist'
$env:AI_TEST_EPHEMERAL='1'
$env:R72_CHROME='C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
$env:R197_WINDOW='1'
mvn.cmd -o -pl platform-server -am '-DforkCount=1' '-Dsurefire.failIfNoSpecifiedTests=false' '-Dr72.browser=after' '-Dtest=TradeReview188Test,AiFeatureDialogueTest#withdrawalBrowser+proposalKeepsCountAndChangesDirectionOnlyBeforeAcceptance+rulesOnlyKeepsDayTermsWhenChangingToMinutes+approvedFxTermsCanBeRevisedEvenIfFirstTurnHasNoDraft+dailyRulesOnlyDoesNotCallProviderOrLoseDepositGrouping+proposalCannotClearFiltersOrUnsupportedTime+nativeRevisionCannotDropCurrencyAfterClarification' test
openspec validate production-ai-history-knowledge --strict --no-interactive
```
