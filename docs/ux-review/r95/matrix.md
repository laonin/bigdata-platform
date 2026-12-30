# R95　只撤銷本次成功限制

基線 7315881。實時特徵 → AI 對話 → 核對來源 →「我需要统计最近3天用户出金的最大折U金额」→ 核對匯率風險 → 回到對話 →「只看成功」。在待核對回覆選「撤銷『只看成功』」，確認後只把原句放進輸入框。檢查文字後可選「不篩狀態，重新產稿」。

## 實測

| 驗收 | 前測 | 後測 |
|---|---|---|
| 375 繁中觸控 | [編輯只填回補充](images/before-zh-TW-status.png) | [撤銷入口](images/after-zh-TW-status.png) · [覆蓋確認](images/after-zh-TW-confirm.png) · [待手動送出](images/after-zh-TW-restored.png) |
| 1366 英文桌面 | [舊回覆](images/before-en-status.png) | [確認原句](images/after-en-confirm.png) · [待手動送出](images/after-en-restored.png) |
| 375 簡中、320 日文觸控 | 同樣只有編輯當輪文字 | [簡中確認](images/after-zh-CN-confirm.png) · [日文確認](images/after-ja-confirm.png) |
| 單句完整原需求加成功條件 | [原本已阻擋但只給泛用澄清](images/before-zh-TW-combined.png) | [保留三日與逐筆折算](images/after-zh-TW-combined.png)，不給撤銷捷徑，不產生稿、意圖或可編譯請求 |
| 問答中插 | 原句 → 只看成功 → 目前有哪些已上線特徵 → 改成 7 天，Mock provider 原本會回 READY_FOR_DRAFT，新增反例先紅 | 從最後一輪非問答指令核對待處理條件。未解除成功要求前仍為 NEEDS_CLARIFICATION，無有效稿 |
| 失效保護 | 既有舊稿撤銷 | R85 舊稿 GET 404 保留。重新送出新 ID，舊同意清空。已接受改 7 日再追加成功不提供 3 日捷徑。切換來源後撤掉捷徑 |

鍵盤 Enter 開啟、Escape 關閉。覆蓋前提示風險，取消保留原有換行與頭尾空格。確認只回填文字，從開啟至回填對話 POST 增量為 0。另行送出只增 1 次，expectedTurnCount 為 2。重送以當前綁定重新核驗。八種合成狀態欄名稱、未知代碼、排除失敗、額外門檻均不可充當成功值。

## 邊界

- 回填只提供上一輪完整原文。需要同一頁產生的未改動初稿、相鄰平台規則回覆、相同對話及綁定、正確日數和單一明確補充。歷史讀回不提供回填提示，不跨工作階段保存權限。此機制不保證所有外部映射均未漂移，重新送出須以新預覽為準。
- 「不篩狀態」可能包含未成功交易。無狀態值合約、未做成功版計算，未啟用服務。阻擋卡只處理可辨識的完整基句與成功後綴，無法確定的複合要求仍須人工核對。
- 使用四語合成觸控及桌面 Chrome，未覆蓋實機鍵盤、其他瀏覽器、跨裝置、線上作業或真實價格。

## 結果及環境

靜態 UI 獨占 127.0.0.1:18182，MockMvc 經回環橋接連到程序內 H2 和合成資料。最初橋接 58112 的測試未在新對話重新選擇 Kafka，已修正測試操作。四語完整前測 56410，後測 52136。前後各重啟 UI 與測試服務。Vite 建置、TypeScript、前端 12 項與 OpenSpec strict 通過。Maven 70 項全通過，含規則 48、換匯及時間反例 2、對話 20 含四語觸控與桌面驗收。另重跑 R82 四語中止、核對與重送，以及 R85 四語瀏覽器回歸（回環橋接 61470），均通過。

## 隔離複跑

由本輪工作樹根執行。需要本機 JDK 17、Maven 離線快取、Python 3、Node 及已裝好的 UI 相依套件，Chrome 和 NODE_PATH 可解析的 Playwright。前測使用上一輪產品碼加本輪測試腳本和測試橋接，將 r95-after 改為 r95-before，限定 AiFeatureDialogueTest#withdrawalBrowser。前後執行各自建置並重新啟停靜態站。

```powershell
Set-Location platform-ui
node --input-type=module -e "import {build} from 'vite'; await build({envFile:false,build:{outDir:'dist-r95'}})"
node node_modules/typescript/bin/tsc --noEmit
node --test tests/feature*.test.mjs
Set-Location ..
mvn -o -pl platform-server -am "-Dtest=AiFeatureDialogueTest,UsdWithdrawalRuleTest,FxParityTest#withdrawalDaysEndAtEachKeysLatestEligibleEvent+maximumUsesConvertedAmountPerEventBeforeAggregation" "-Dr72.browser=r95-after" "-Dsurefire.failIfNoSpecifiedTests=false" "-Dfile.encoding=UTF-8" test
```

以下改以 R95 建置執行舊流程，獨立關站後再跑下一個。只在本次測試用的 PowerShell 內設定 AI_TEST_BUILD。

```powershell
$env:AI_TEST_BUILD='r95'
mvn -o -pl platform-server -am "-Dtest=AiFeatureDialogueTest#withdrawalBrowser" "-Dr72.browser=r85-after" "-Dsurefire.failIfNoSpecifiedTests=false" test
Set-Location platform-ui
node tests/ai-recovery-r82.browser.mjs r95-regression
```
